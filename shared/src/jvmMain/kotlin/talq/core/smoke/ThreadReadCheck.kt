package talq.core.smoke

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import talq.core.model.ChatMessage
import talq.core.model.ChatPage
import talq.core.model.NotificationLevel
import talq.core.model.Room
import talq.core.model.TalkCapabilities
import talq.core.net.TalkJson
import talq.core.repo.SilencedFigure
import talq.core.repo.listedRoom
import talq.core.repo.mutedUnread
import talq.core.repo.readUnreadRows
import talq.core.repo.walkPastMarker
import talq.core.threadread.MAX_SEEN_BUCKETS
import talq.core.threadread.cappedForUnread
import talq.core.threadread.localFloors
import talq.core.threadread.mergeSeenMax
import talq.core.threadread.parseAllSeen
import talq.core.threadread.parseRoomSeen
import talq.core.threadread.parseSeenMap
import talq.core.threadread.risenSince
import talq.core.threadread.seenBody
import kotlin.system.exitProcess

/**
 * Offline checks of two pieces of the unread counting, no network, nothing written:
 *
 *   ./gradlew :shared:threadReadCheck
 *
 *  - The muted part of a room's unread number (repo/SilencedUnread.kt): every message after the read marker is
 *    judged, the history read back in pages of up to 200 until the marker, at most 1000 unread messages. The case
 *    that was wrong: 96 unread, all in two topics on Never, showed mostly in the coloured number; it must be 0
 *    coloured and 96 grey.
 *  - The user's own posts past the read marker (written here or on another device): Talk counts them in the room's
 *    unread number, they are never unread here, coloured or grey.
 *  - The per-topic "seen" positions shared through the server app `talq_thread_read` (threadread/SeenFloors.kt):
 *    parsing the server's maps, merging by max, which buckets must be sent, and the capability.
 *
 * Prints one [ok]/[FAIL] line per check and exits non-zero on any failure.
 */
object ThreadReadCheck {
    private var failures = 0
    private var passes = 0

    @JvmStatic
    fun main(args: Array<String>) {
        val code = try {
            testMutedSplit()
            testOwnPosts()
            testSeenFloors()
            testCapability()
            if (failures == 0) 0 else 1
        } catch (e: Throwable) {
            println("THREAD READ CHECK ABORTED: " + e::class.simpleName + ": " + e.message)
            e.printStackTrace()
            2
        }
        println(
            if (code == 0) "\nTHREAD READ CHECK OK ($passes checks)"
            else "\nTHREAD READ CHECK FAILED ($failures of " + (passes + failures) + " checks failed)",
        )
        exitProcess(code)
    }

    private fun check(name: String, ok: Boolean, detail: String = "") {
        if (ok) passes++ else failures++
        println("  [" + (if (ok) "ok" else "FAIL") + "] " + name + (if (!ok && detail.isNotEmpty()) "  -- $detail" else ""))
    }

    // ------------------------------------------------------------------ the muted split

    private const val TOKEN = "room1"
    private const val ME = "me"

    private fun message(
        id: Long,
        topic: Long = 0L,
        system: Boolean = false,
        mine: Boolean = false,
        actorType: String = "users",
    ): ChatMessage =
        ChatMessage.fromJson(
            buildJsonObject {
                put("id", id)
                put("token", TOKEN)
                put("actorType", actorType)
                put("actorId", if (mine) ME else "alice")
                put("actorDisplayName", if (mine) "Me" else "Alice")
                put("timestamp", 1_700_000_000L + id)
                put("message", if (system) "{actor} did something" else "message $id")
                put("messageType", if (system) "system" else "comment")
                put("systemMessage", if (system) "conversation_renamed" else "")
                put("isThread", topic != 0L)
                put("threadId", if (topic != 0L) topic else id)
            },
        )

    private fun room(unread: Int, lastRead: Long, newest: ChatMessage, level: Int = NotificationLevel.ALWAYS): Room = Room.fromJson(
        buildJsonObject {
            put("id", 1)
            put("token", TOKEN)
            put("type", 2)
            put("name", "Room")
            put("displayName", "Room")
            put("unreadMessages", unread)
            put("lastReadMessage", lastRead)
            put("notificationLevel", level)
            put("actorType", "users")
            put("actorId", ME)
            put("lastMessage", newest.raw)
        },
    )

    /**
     * The history of a chat as the server pages it backwards: the [limit] newest rows older than `before` (0 = the
     * newest), oldest first, with `X-Chat-Last-Given` = the oldest row's id; nothing older is a 304 (no header).
     */
    private class History(val rows: List<ChatMessage>) {
        val asked = ArrayList<Pair<Long, Int>>()

        fun page(before: Long, limit: Int): ChatPage {
            asked.add(before to limit)
            val older = if (before <= 0L) rows else rows.filter { it.id < before }
            val got = older.takeLast(limit)
            return ChatPage(got, got.firstOrNull()?.id, null)
        }
    }

    private val isMine: (ChatMessage) -> Boolean = { m -> m.actorType == "users" && m.actorId == ME }

    /** The figure SilencedUnread makes from [rows] when the server confirms [never] as the topics on Never. */
    private fun figureOf(room: Room, rows: List<ChatMessage>, never: Set<Long>, own: List<Long> = emptyList()) = SilencedFigure(
        unread = room.unreadMessages,
        lastRead = room.lastReadMessage,
        newest = room.lastMessage?.id ?: 0L,
        topics = never,
        judged = rows.map { it.id },
        silenced = rows.filter { it.topicId in never }.map { it.id },
        confirmed = never,
        at = 0L,
        known = true,
        own = own,
    )

    /**
     * A chat of [before] General messages up to the read marker, then [unread] messages in the topics [topics] (in
     * turn) with a system notice after every fifth one (Talk does not count those).
     */
    private fun chat(before: Int, unread: Int, topics: List<Long>): Pair<List<ChatMessage>, Long> {
        val rows = ArrayList<ChatMessage>()
        var id = 0L
        repeat(before) { rows.add(message(++id)) }
        val marker = id
        for (i in 0 until unread) {
            rows.add(message(++id, topic = topics[i % topics.size]))
            if (i % 5 == 4) rows.add(message(++id, system = true))
        }
        return rows to marker
    }

    private fun judge(rows: List<ChatMessage>, marker: Long, unread: Int, history: History): List<ChatMessage> {
        val newest = rows.last { it.systemMessage.isEmpty() }
        return runBlocking {
            readUnreadRows(minOf(unread, 1000), marker, newest.id, isMine) { before, limit -> history.page(before, limit) }
        }
    }

    private fun testMutedSplit() {
        println("muted split")
        val topicA = 9001L
        val topicB = 9002L
        run {
            // 96 unread, all in two Never topics, with 19 system notices between them: 115 rows past the marker,
            // more than the one page of 100 the count used to read, and more than the 50 it used to judge.
            val (rows, marker) = chat(before = 400, unread = 96, topics = listOf(topicA, topicB))
            val history = History(rows)
            val judged = judge(rows, marker, 96, history)
            val r = room(96, marker, rows.last { it.systemMessage.isEmpty() })
            val figure = figureOf(r, judged, setOf(topicA, topicB))
            val muted = mutedUnread(r, figure)
            check("96 unread all in Never topics: all 96 judged", judged.size == 96, "judged ${judged.size}")
            check("96 unread all in Never topics -> 96 silenced", muted == 96, "muted $muted")
            val listed = listedRoom(r, figure, null)
            check(
                "96 unread all in Never topics -> 0 coloured + 96 grey",
                listed.room.unreadMessages - listed.muted == 0 && listed.muted == 96,
                "coloured ${listed.room.unreadMessages - listed.muted}, grey ${listed.muted}",
            )
            check("one request of 200 rows was enough", history.asked == listOf(0L to 200), "asked ${history.asked}")
        }
        run {
            // Half in a Never topic, half in General: only the topic's half is grey.
            val (rows, marker) = chat(before = 50, unread = 300, topics = listOf(topicA, 0L))
            val history = History(rows)
            val judged = judge(rows, marker, 300, history)
            val r = room(300, marker, rows.last { it.systemMessage.isEmpty() })
            val muted = mutedUnread(r, figureOf(r, judged, setOf(topicA)))
            check("300 unread, half in a Never topic: all 300 judged", judged.size == 300, "judged ${judged.size}")
            check("300 unread, half in a Never topic -> 150 silenced", muted == 150, "muted $muted")
            val oldestOfFirst = rows.takeLast(200).first().id
            check(
                "paged back from the newest, 200 a request, each from the oldest row of the one before",
                history.asked == listOf(0L to 200, oldestOfFirst to 200),
                "asked ${history.asked}",
            )
        }
        run {
            // Past the cap: 1000 judged, the 500 older ones stay in the coloured number.
            val (rows, marker) = chat(before = 10, unread = 1500, topics = listOf(topicA))
            val history = History(rows)
            val judged = judge(rows, marker, 1500, history)
            val r = room(1500, marker, rows.last { it.systemMessage.isEmpty() })
            val muted = mutedUnread(r, figureOf(r, judged, setOf(topicA)))
            check("1500 unread in a Never topic: 1000 judged (the cap)", judged.size == 1000, "judged ${judged.size}")
            check("1500 unread in a Never topic -> 1000 grey, 500 coloured", muted == 1000, "muted $muted")
            check("1500 unread: the newest 1000 judged", judged.minOf { it.id } > rows.filter { it.systemMessage.isEmpty() }.dropLast(1000).last().id)
            check("1500 unread: at most 8 requests", history.asked.size <= 8, "asked ${history.asked.size}")
        }
        run {
            // A few unread: one small request.
            val (rows, marker) = chat(before = 500, unread = 4, topics = listOf(topicA))
            val history = History(rows)
            val judged = judge(rows, marker, 4, history)
            check("4 unread: 4 judged", judged.size == 4, "judged ${judged.size}")
            check("4 unread: one request of 20 rows", history.asked == listOf(0L to 20), "asked ${history.asked}")
        }
        run {
            // The server counts more than the user may see: reading stops at the read marker, not at the count.
            val (rows, marker) = chat(before = 2000, unread = 96, topics = listOf(topicA))
            val history = History(rows)
            val judged = judge(rows, marker, 120, history)
            check("120 counted, 96 visible: 96 judged", judged.size == 96, "judged ${judged.size}")
            check("120 counted, 96 visible: stops at the read marker", history.asked.size == 1, "asked ${history.asked}")
            check("nothing at or before the read marker is judged", judged.all { it.id > marker })
        }
        run {
            // The user's own posts and rows newer than the list's newest message are never judged.
            val rows = ArrayList<ChatMessage>()
            for (id in 1L..10L) rows.add(message(id))
            rows.add(message(11, topic = topicA))
            rows.add(message(12, topic = topicA, mine = true))
            rows.add(message(13, topic = topicA))
            rows.add(message(14, topic = topicA))
            val history = History(rows)
            val judged = runBlocking { readUnreadRows(3, 10L, 13L, isMine) { b, l -> history.page(b, l) } }
            check("own posts and rows past the list's newest are left out", judged.map { it.id } == listOf(13L, 11L), "judged ${judged.map { it.id }}")
        }
    }


    // ------------------------------------------------------------------ the user's own posts

    /** The list's coloured and grey numbers of [r] with the figure the walk of [rows] makes ([never]: confirmed muted). */
    private fun listedAfterWalk(rows: List<ChatMessage>, r: Room, never: Set<Long>): Pair<Int, Int> {
        val history = History(rows)
        val walk = runBlocking {
            walkPastMarker(minOf(r.unreadMessages, 1000), r.lastReadMessage, r.lastMessage!!.id, isMine) { b, l -> history.page(b, l) }
        }
        val listed = listedRoom(r, figureOf(r, walk.unread, never, walk.own), null)
        return (listed.room.unreadMessages - listed.muted) to listed.muted
    }

    private fun testOwnPosts() {
        println("own posts")
        val topicA = 9001L
        val topicB = 9002L
        run {
            // Read marker far back, the user's own post from another device after it, nothing else unread.
            val rows = (1L..10L).map { message(it) } + message(11, mine = true)
            val r = room(1, 10L, rows.last())
            val (coloured, grey) = listedAfterWalk(rows, r, emptySet())
            check("own post after the marker, nothing else unread -> 0 coloured, 0 grey", coloured == 0 && grey == 0, "coloured $coloured, grey $grey")
            check("no figure: the server's number stands (nothing guessed)", listedRoom(r, null, null).room.unreadMessages == 1)
        }
        run {
            // The user's own post and one other message in no muted topic.
            val rows = (1L..10L).map { message(it) } + message(11, mine = true) + message(12)
            val r = room(2, 10L, rows.last())
            val (coloured, grey) = listedAfterWalk(rows, r, emptySet())
            check("own post + one other's message -> 1 coloured, 0 grey", coloured == 1 && grey == 0, "coloured $coloured, grey $grey")
        }
        run {
            // The case seen live: 96 unread in two muted topics hold the marker, then the user's own post from another
            // device: the server counts 97.
            val (before, marker) = chat(before = 400, unread = 96, topics = listOf(topicA, topicB))
            val rows = before + message(before.last().id + 1, mine = true)
            val r = room(97, marker, rows.last())
            val (coloured, grey) = listedAfterWalk(rows, r, setOf(topicA, topicB))
            check("own post + 96 in muted topics -> 0 coloured, 96 grey", coloured == 0 && grey == 96, "coloured $coloured, grey $grey")
        }
        run {
            // The own post in the middle of the muted ones, in a muted topic itself.
            val rows = ArrayList<ChatMessage>()
            for (id in 1L..10L) rows.add(message(id))
            for (id in 11L..60L) rows.add(message(id, topic = topicA))
            rows.add(message(61, topic = topicA, mine = true))
            for (id in 62L..107L) rows.add(message(id, topic = topicB))
            val r = room(97, 10L, rows.last())
            val (coloured, grey) = listedAfterWalk(rows, r, setOf(topicA, topicB))
            check("own post in a muted topic between 96 muted -> 0 coloured, 96 grey", coloured == 0 && grey == 96, "coloured $coloured, grey $grey")
        }
        run {
            // A guest (or a bridged actor) with the user's id is somebody else.
            val rows = (1L..10L).map { message(it) } + message(11, mine = true, actorType = "guests")
            val r = room(1, 10L, rows.last())
            val (coloured, _) = listedAfterWalk(rows, r, emptySet())
            check("a guest with the user's id is not the user -> 1 coloured", coloured == 1, "coloured $coloured")
        }
        run {
            // The figure's rules: what came since, and a number that no longer fits.
            val rows = (1L..10L).map { message(it) } + message(11, mine = true) + message(12, topic = topicA)
            val r = room(2, 10L, rows.last())
            val history = History(rows)
            val walk = runBlocking { walkPastMarker(2, 10L, 12L, isMine) { b, l -> history.page(b, l) } }
            val figure = figureOf(r, walk.unread, setOf(topicA), walk.own)
            check("the walk keeps the own post apart", walk.own == listOf(11L) && walk.unread.map { it.id } == listOf(12L), "own ${walk.own}")

            val ownAgain = room(3, 10L, message(13, mine = true))
            val l1 = listedRoom(ownAgain, figure, null)
            check(
                "one more own post since -> still 0 coloured, 1 grey",
                l1.room.unreadMessages - l1.muted == 0 && l1.muted == 1,
                "coloured ${l1.room.unreadMessages - l1.muted}, grey ${l1.muted}",
            )
            val otherSince = room(3, 10L, message(13))
            val l2 = listedRoom(otherSince, figure, null)
            check(
                "someone else's message since -> 1 coloured, 1 grey",
                l2.room.unreadMessages - l2.muted == 1 && l2.muted == 1,
                "coloured ${l2.room.unreadMessages - l2.muted}, grey ${l2.muted}",
            )
            val shrank = room(1, 10L, message(12, topic = topicA))
            val l3 = listedRoom(shrank, figure, null)
            check("a number that no longer fits takes nothing off", l3.room.unreadMessages == 1 && l3.muted == 0)
            val readOn = room(1, 11L, message(12, topic = topicA))
            val l4 = listedRoom(readOn, figure, null)
            check("read past the own post: it is not taken off twice", l4.room.unreadMessages == 1 && l4.muted == 1)
        }
        run {
            // A conversation on Never: all of it grey, the own post in neither number.
            val rows = (1L..10L).map { message(it) } + message(11) + message(12) + message(13, mine = true)
            val r = room(3, 10L, rows.last(), level = NotificationLevel.NEVER)
            val (coloured, grey) = listedAfterWalk(rows, r, emptySet())
            check("on Never: 2 others + own post -> 0 coloured, 2 grey", coloured == 0 && grey == 2, "coloured $coloured, grey $grey")
        }
    }

    // ------------------------------------------------------------------ seen floors

    private fun json(text: String) = TalkJson.parseToJsonElement(text)

    private fun testSeenFloors() {
        println("seen floors")
        check(
            "GET /seen/{token}: keys are buckets, values ids",
            parseRoomSeen(json("""{"token":"abc","seen":{"0":56010,"41263":56692}}""")) == mapOf(0L to 56010L, 41263L to 56692L),
        )
        check("an empty map sent as [] is empty", parseRoomSeen(json("""{"token":"abc","seen":[]}""")).isEmpty())
        check("no data is empty", parseRoomSeen(null).isEmpty())
        check(
            "bad keys and values are left out, numbers as text are read",
            parseSeenMap(json("""{"x":5,"-1":5,"7":0,"8":-3,"9":"12","10":1.5,"11":null,"12":{"a":1},"13":14}""")) ==
                mapOf(9L to 12L, 13L to 14L),
        )
        check(
            "GET /seen: room token -> map, empty ones left out",
            parseAllSeen(json("""{"rooms":{"abc":{"0":1,"41263":56692},"def":[],"ghi":{"5":7}}}""")) ==
                mapOf("abc" to mapOf(0L to 1L, 41263L to 56692L), "ghi" to mapOf(5L to 7L)),
        )
        check("GET /seen with rooms as [] is empty", parseAllSeen(json("""{"rooms":[]}""")).isEmpty())
        val body = seenBody(mapOf(41263L to 56692L, 0L to 56010L))
        check(
            "POST body",
            body == buildJsonObject { putJsonObject("seen") { put("0", 56010L); put("41263", 56692L) } },
            "got $body",
        )
        check("POST body reads back", parseRoomSeen(body) == mapOf(0L to 56010L, 41263L to 56692L))

        val local = mapOf(0L to 100L, 5L to 50L)
        check(
            "merge takes the larger per bucket and adds new buckets",
            mergeSeenMax(local, mapOf(0L to 90L, 5L to 70L, 6L to 3L)) == mapOf(0L to 100L, 5L to 70L, 6L to 3L),
        )
        check("merge never lowers a local value", mergeSeenMax(local, mapOf(0L to 1L, 5L to 2L)) === local)
        check("merge of nothing is the same map", mergeSeenMax(local, emptyMap()) === local)

        check(
            "risen: buckets above what the server holds",
            risenSince(mapOf(0L to 100L, 5L to 50L, 6L to 7L), mapOf(0L to 100L, 5L to 40L)) == mapOf(5L to 50L, 6L to 7L),
        )
        check("risen: nothing when the server holds as much or more", risenSince(mapOf(0L to 100L), mapOf(0L to 120L)).isEmpty())
        val many = (1L..(MAX_SEEN_BUCKETS + 20L)).associateWith { it * 10 }
        val first = risenSince(many, emptyMap())
        check("risen: at most 500 buckets a request", first.size == MAX_SEEN_BUCKETS)
        check("risen: the rest goes next", risenSince(many, first).size == 20)

        check("floors: the whole-chat view counts as General", localFloors(mapOf(5L to 9L), 40L) == mapOf(5L to 9L, 0L to 40L))
        check("floors: General keeps the larger", localFloors(mapOf(0L to 60L), 40L) == mapOf(0L to 60L))
        check("floors: nothing seen is nothing", localFloors(emptyMap(), 0L).isEmpty())

        check("marked unread at 300: nothing above it is taken", cappedForUnread(mapOf(0L to 500L, 5L to 200L), 300L) == mapOf(0L to 300L, 5L to 200L))
        check("not marked unread: all is taken", cappedForUnread(mapOf(0L to 500L), Long.MAX_VALUE) == mapOf(0L to 500L))
    }

    private fun caps(threadRead: String?): TalkCapabilities = TalkCapabilities.fromOcsData(
        buildJsonObject {
            put(
                "capabilities",
                JsonObject(
                    buildMap<String, JsonElement> {
                        put("spreed", buildJsonObject { put("features", JsonArray(listOf(JsonPrimitive("threads")))) })
                        if (threadRead != null) put("talq_thread_read", json(threadRead))
                    },
                ),
            )
        },
    )

    private fun testCapability() {
        println("capability")
        check("absent: off", !caps(null).threadRead)
        check("version 1: on", caps("""{"version":1,"push":true}""").threadRead)
        check("version 2: on", caps("""{"version":2}""").threadRead)
        check("version 0: off", !caps("""{"version":0}""").threadRead)
        check("push read", caps("""{"version":1,"push":true}""").threadReadPush && !caps("""{"version":1,"push":false}""").threadReadPush)
    }
}
