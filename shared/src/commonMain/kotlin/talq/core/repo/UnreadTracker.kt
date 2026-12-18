package talq.core.repo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import talq.core.TalkError
import talq.core.model.ChatMessage
import talq.core.model.Room
import talq.core.model.mentionsByName
import talq.core.threadread.cappedForUnread
import talq.core.threadread.mergeSeenMax

/**
 * Unread messages of one bucket (a topic, or General = 0). [mentioned]: the user or everyone is
 * mentioned in one of them; [direct]: the user by name.
 */
/** [newest] / [oldest]: the ids of the newest and oldest unread messages counted (0 = none). */
data class UnreadCount(
    val count: Int = 0,
    val mentioned: Boolean = false,
    val direct: Boolean = false,
    val newest: Long = 0L,
    val oldest: Long = 0L,
)

/** [own]: the user's own message. Talk counts it after the read marker like any other; it is never unread here. */
internal data class UnreadEntry(val id: Long, val topicId: Long, val mention: Boolean, val direct: Boolean, val own: Boolean = false)

/**
 * What is unread in one room, split by topic. Key 0 is "General" (messages in no topic).
 * See [UnreadTracker] for where the numbers come from.
 */
class UnreadState internal constructor(
    /** The messages past the read marker that Talk counts, the user's own included. */
    internal val entries: List<UnreadEntry> = emptyList(),
    /** Topic id -> newest message id the user has looked at in that bucket, this session. */
    internal val seen: Map<Long, Long> = emptyMap(),
    /** Newest message id looked at in the whole-chat view. */
    internal val seenAll: Long = 0L,
    /** False when unread messages reach further back than was scanned: counts are a minimum. */
    val complete: Boolean = true,
    val loaded: Boolean = false,
    /** Every message up to this one has been looked at (by a scan, or as it came in live after one). */
    internal val knownTo: Long = 0L,
    /**
     * A read marker put back on purpose ("Mark as unread", here or on another device): the user's own messages
     * after it are what the server counts as unread then, and the list keeps them ([readAhead]). MAX: none.
     */
    internal val unreadFrom: Long = Long.MAX_VALUE,
) {
    internal fun isLive(e: UnreadEntry): Boolean = !e.own && e.id > maxOf(seenAll, seen[e.topicId] ?: 0L)

    /** Unread per bucket; buckets with nothing unread are absent. */
    val byTopic: Map<Long, UnreadCount> = entries.filter { isLive(it) }.groupBy { it.topicId }
        .mapValues { (_, list) -> UnreadCount(list.size, list.any { it.mention }, list.any { it.direct }, list.maxOf { it.id }, list.minOf { it.id }) }

    fun of(topicId: Long): UnreadCount = byTopic[topicId] ?: UnreadCount()

    /** The oldest message of [topicId] (0 = General) that is unread here; 0 when none. Exact only when [complete]. */
    fun oldestUnread(topicId: Long): Long = entries.filter { it.topicId == topicId && isLive(it) }.minOfOrNull { it.id } ?: 0L

    /**
     * How many messages past the read marker [after] the tabs do not show as unread: those in [topicIds], and
     * those that are not unread (the user's own, or looked at this session). That part of the room's
     * server-side unread number.
     */
    fun notShownIn(topicIds: Set<Long>, after: Long): Int =
        entries.count { it.id > after && (it.topicId in topicIds || takenOff(it)) }

    /** Counted by the server but not unread: the user's own (unless marked unread), or looked at here. */
    private fun takenOff(e: UnreadEntry): Boolean = !isLive(e) && !(e.own && e.id > unreadFrom)

    /**
     * The messages that [room], as the conversation list has it, counts as unread although they are not: the
     * user's own (Talk counts them after the marker; not those after [unreadFrom]), and those looked at here while
     * something unread before them in another tab holds the server's marker. Empty where what is known here is not
     * what the server counts (a message was deleted, or not seen yet). When more came since, it still holds for the
     * ones before. [ownOnly]: only the user's own posts (a conversation on Never, where nothing else is taken off).
     */
    internal fun readAhead(room: Room, ownOnly: Boolean = false): List<Long> {
        val newest = room.lastMessage?.id ?: 0L
        if (!loaded || !complete || newest <= 0L) return emptyList()
        val counted = entries.filter { it.id > room.lastReadMessage && it.id <= newest }
        val fits = if (knownTo >= newest) counted.size == room.unreadMessages else counted.size < room.unreadMessages
        return if (fits) counted.filter { takenOff(it) && (!ownOnly || it.own) }.map { it.id } else emptyList()
    }

    /** Newest message id the user has looked at in this bucket during this session (0 = none). */
    fun seenUpTo(topicId: Long): Long = maxOf(seenAll, seen[topicId] ?: 0L)

    internal fun copy(
        entries: List<UnreadEntry> = this.entries,
        seen: Map<Long, Long> = this.seen,
        seenAll: Long = this.seenAll,
        complete: Boolean = this.complete,
        loaded: Boolean = this.loaded,
        knownTo: Long = this.knownTo,
        unreadFrom: Long = this.unreadFrom,
    ) = UnreadState(entries, seen, seenAll, complete, loaded, knownTo, unreadFrom)
}

/**
 * Per-topic unread counts for one room.
 *
 * The server keeps ONE read marker per room and no per-topic counts. So this scans the chat
 * from the newest message back to the marker ([MAX_PAGES] pages at a time, further back each
 * time the user finishes reading a bucket) and sorts what it finds into topics. What the user reads in one topic is remembered here ([markSeen]); the
 * server's marker is only moved as far as it can go WITHOUT skipping an unread message in
 * another topic. Reading topic A therefore never turns topic B "read". The local memory is
 * per session: after a restart, a topic read out of order shows as unread again (the safe
 * direction) until the marker has passed it. Where the server has the `talq_thread_read` app, what was looked at is
 * also shared with the user's other devices and taken back from them ([ThreadReadSync], [mergeSeen]).
 */
class UnreadTracker internal constructor(
    private val session: TalkSession,
    val token: String,
) {
    private val client get() = session.client
    private val _state = MutableStateFlow(UnreadState())
    private val scanMutex = Mutex()

    val state: StateFlow<UnreadState> = _state.asStateFlow()

    /** The read marker as it was listed last ([follow]). Changed under [scanMutex]. */
    @kotlin.concurrent.Volatile
    private var listed = Long.MIN_VALUE

    /**
     * The read marker where the user's reading has it: [listed], except where a post from here moved it past
     * something unread (see [postedHere]), which is put back to this. Changed under [scanMutex]; only lowered at once by
     * [postedHere] (a put-back on its way is also kept in [postings], which is what later posts go by).
     */
    @kotlin.concurrent.Volatile
    private var held = 0L

    /**
     * Messages posted from this device while a put-back is on its way, newest last (see [postedHere]): a list that shows
     * one of them is that post's move, not reading. Let go once no put-back is on its way ([over]): after that a list at
     * one of them is reading elsewhere.
     */
    private val postedIds = MutableStateFlow<List<Long>>(emptyList())

    /**
     * What was known here when a post from this device went out ([posting]). [back]: the post has landed and its
     * put-back is on its way ([holdBack]); [held] is where it puts the marker, [entries] what lies between.
     */
    private class Posting(val held: Long, val entries: List<UnreadEntry>, val complete: Boolean, val back: Boolean = false)

    /**
     * Posts from this device whose message is not known yet, and those whose put-back is on its way, by outbox key,
     * oldest first.
     */
    private val postings = MutableStateFlow<Map<String, Posting>>(emptyMap())

    /**
     * The read marker this device last set itself ([markSeen], [markRoomRead], [holdBack], [postingFromElsewhere]).
     * A list that shows it is that move, also when it comes after a reload that was behind, not "marked as unread on
     * another device" ([follow]). Forgotten once the marker is moved on elsewhere.
     */
    @kotlin.concurrent.Volatile
    private var ownMarker = Long.MIN_VALUE

    /**
     * A put-back after the post with outbox key [ref] ([holdBack]); [tries]: how often the server could not be told.
     * [also]: earlier posts' put-backs it stands for too (outbox key -> message id, see [joined]).
     */
    private class HoldBack(
        val ref: String,
        val own: UnreadEntry,
        val known: List<UnreadEntry>,
        val skipped: List<UnreadEntry>,
        val wasComplete: Boolean,
        val before: Long,
        val tries: Int = 0,
        val also: Map<String, Long> = emptyMap(),
    )

    /**
     * One put-back for both [a] and [b] (only one waits for the next list): after the newer post, so a list that shows
     * either post's move is still that move ([follow], [holdBack]), and below what either went past.
     */
    private fun joined(a: HoldBack, b: HoldBack): HoldBack {
        val (older, newer) = if (a.own.id < b.own.id) a to b else b to a
        return HoldBack(
            newer.ref, newer.own,
            known = (a.known + b.known + older.own).distinctBy { it.id }.sortedBy { it.id },
            skipped = (a.skipped + b.skipped).distinctBy { it.id }.sortedBy { it.id },
            wasComplete = a.wasComplete && b.wasComplete,
            before = minOf(a.before, b.before),
            tries = maxOf(a.tries, b.tries),
            also = a.also + b.also + (older.ref to older.own.id) - newer.ref,
        )
    }

    /** A put-back the server could not be told of: sent again with the next list ([follow]). */
    @kotlin.concurrent.Volatile
    private var retryHold: HoldBack? = null

    /** A Forward's put-back ([putBack]) to where [before] had the marker; [tries]: how often the server could not be told. */
    private class PutBack(val before: Room, val tries: Int)

    /** A Forward's put-back the server could not be told of: sent again with the next list ([follow]). */
    @kotlin.concurrent.Volatile
    private var retryPut: PutBack? = null

    init {
        // The conversation list takes off what was looked at here (listedRoom).
        session.launch { state.collect { if (session.unreadIfCreated(token) === this@UnreadTracker) session.noteUnread(token, it) } }
        // Marked as unread on another device: what was looked at here is unread again.
        session.launch {
            session.rooms.rooms.collect {
                val marker = session.rooms.room(token)?.lastReadMessage
                if (marker == null || (marker == listed && retryHold == null && retryPut == null)) return@collect
                // Found again among what is unread; only where something counts it (a room that was open).
                if (marker < listed && _state.value.loaded) refresh() else scanMutex.withLock { session.rooms.room(token)?.let(::follow) }
            }
        }
    }

    private fun marker(): Long = session.rooms.room(token)?.lastReadMessage ?: 0L

    /** Talk counts it in the room's unread number once it is past the read marker, the user's own too. */
    private fun counted(m: ChatMessage): Boolean = !m.isUpdateSignal && !m.isSystem && !m.deleted

    /** Unread for the user: counted, and not their own. */
    private fun countable(m: ChatMessage): Boolean = counted(m) && !session.isMe(m.actorType, m.actorId)

    /** The user by name (`user`) is a direct mention, `@all` (`call`) one of everyone, as the list's own flags. */
    private fun entry(m: ChatMessage): UnreadEntry {
        if (session.isMe(m.actorType, m.actorId)) return UnreadEntry(m.id, m.topicId, mention = false, direct = false, own = true)
        val direct = mentionsByName(m.parameters, session.user.userId)
        val everyone = m.parameters.values.any { it.key.startsWith("mention-") && it.type == "call" }
        return UnreadEntry(m.id, m.topicId, mention = direct || everyone, direct = direct)
    }

    /**
     * How far back the chat has been scanned: every message with an id of at least [floor] and
     * at most [top] has been looked at. `floor == 0`: nothing scanned yet. Guarded by [scanMutex].
     */
    private var floor = 0L
    private var top = 0L

    /** The newest message that came in live before anything was scanned: it was not taken in. */
    @kotlin.concurrent.Volatile
    private var missed = 0L

    /**
     * [room] as it is listed now. When its read marker went back ("Mark as unread", on any device) nothing past it counts
     * as looked at any more, and what was scanned down to the old one does not reach it. A marker that reading ahead in
     * another topic holds back never goes back; what is listed for a conversation on another server is not checked.
     * A marker this device set itself ([ownMarker]) only has the chat scanned again. Under [scanMutex].
     */
    private fun follow(room: Room) {
        val marker = room.lastReadMessage
        if (marker < listed && !room.isFederated) {
            floor = 0L
            top = 0L
            // A list reload that went out before it may show the post's marker first: still not "marked unread".
            val own = marker == ownMarker
            _state.update { s ->
                if (own) s.copy(complete = false, knownTo = 0L)
                else s.copy(
                    seenAll = minOf(s.seenAll, marker), seen = s.seen.mapValues { minOf(it.value, marker) },
                    complete = false, knownTo = 0L, unreadFrom = marker,
                )
            }
        }
        val s = _state.value
        val fromHere = marker in postedIds.value
        // Moved on by reading elsewhere: a move back to this device's marker later is not this device's.
        if (marker > ownMarker && !fromHere && s.entries.none { it.id == marker && it.own }) ownMarker = Long.MIN_VALUE
        // Moved on past a marker put back on purpose: the user's own messages are never unread again.
        if (marker > s.unreadFrom) _state.update { it.copy(unreadFrom = Long.MAX_VALUE) }
        // A move made anywhere else is what the user read there; only a post from here that went past
        // something unread is not reading.
        if (!fromHere || s.entries.none { it.id <= marker && s.isLive(it) }) held = marker
        listed = marker
        // A put-back the server could not be told of: again now that the list answers.
        retryHold?.let { again ->
            retryHold = null
            session.launch { markMutex.withLock { holdBack(again) } }
        }
        retryPut?.let { again ->
            // A list that does not show the posts' move yet (behind): kept for the next one.
            if (marker <= maxOf(again.before.lastMessage?.id ?: 0L, again.before.lastReadMessage)) return@let
            retryPut = null
            // Only while the marker is still where the posts left it: never back past what was read since, elsewhere
            // or here (this device's own marker).
            if (marker != ownMarker && movedByOwnPost(room)) session.launch { putBack(again.before, again.tries) }
        }
    }

    /** [room] lists the marker at one of the user's own messages (a post's move). */
    private fun movedByOwnPost(room: Room): Boolean {
        val marker = room.lastReadMessage
        val last = room.lastMessage
        return (last != null && last.id == marker && session.isMe(last.actorType, last.actorId)) ||
            _state.value.entries.any { it.id == marker && it.own }
    }

    /** The scan has reached the read marker: below 1 (the server's -2) that is before the first message. Under [scanMutex]. */
    private fun reached(marker: Long): Boolean = floor <= maxOf(marker, 1L)

    private class Scan(val found: List<UnreadEntry>, val newest: Long, val cursor: Long, val beginning: Boolean)

    /**
     * Read up to [MAX_PAGES] pages older than [from] (0 = newest), stopping once the read
     * [marker] or [knownTop] (the top of an earlier scan) is reached. A short page says nothing
     * about the end: the server drops comments this user may not see after cutting its window.
     */
    private suspend fun scan(from: Long, marker: Long, knownTop: Long, size: Int = PAGE_SIZE): Scan {
        val found = ArrayList<UnreadEntry>()
        var cursor = from
        var newest = 0L
        var pages = 0
        while (pages < MAX_PAGES) {
            val page = client.history(token, cursor, size)
            pages++
            for (m in page.messages) {
                if (m.id > newest) newest = m.id
                if (m.id > marker && counted(m)) found.add(entry(m))
            }
            val next = page.lastGiven ?: page.messages.firstOrNull()?.id
            if (next == null || next == cursor) return Scan(found, newest, cursor, beginning = true)
            cursor = next
            if (cursor <= marker || (knownTop > 0 && cursor <= knownTop)) break
        }
        return Scan(found, newest, cursor, beginning = false)
    }

    /**
     * Scan for unread messages. Returns false when the server could not be asked. [force]: also when the
     * conversation list, which may be behind, knows of nothing newer than the read marker.
     */
    suspend fun refresh(force: Boolean = false): Boolean = scanMutex.withLock {
        // The rooms list has not answered yet: the read marker is unknown, so nothing can be
        // said about what is unread. Not "nothing is unread".
        val room = session.rooms.room(token) ?: return false
        val marker = room.lastReadMessage
        follow(room)
        // Nothing newer than the marker: no request needed.
        if (!force && (room.lastMessage?.id ?: 0L) <= marker && room.unreadMessages == 0) {
            floor = 1L
            top = maxOf(top, marker)
            _state.update { it.copy(entries = it.entries.filter { e -> e.id > marker }, complete = true, loaded = true, knownTo = top) }
            return true
        }
        try {
            val knownTop = if (floor > 0) top else 0L
            val r = scan(0L, marker, knownTop)
            // The new scan met the old one: what the old one found further back still holds.
            val stitched = !r.beginning && r.cursor > marker && knownTop > 0 && r.cursor <= knownTop
            if (!stitched) floor = if (r.beginning) 1L else r.cursor
            top = maxOf(r.newest, if (stitched) top else 0L)
            // With no marker at all (0) everything would count as unread; treat as nothing known.
            val scanned = if (marker == 0L) emptyList() else r.found
            val complete = marker == 0L || reached(marker)
            _state.update { s ->
                val kept = s.entries.filter { it.id > marker && (it.id > r.newest || (stitched && it.id < r.cursor)) }
                s.copy(
                    entries = (scanned + kept).distinctBy { it.id }.sortedBy { it.id },
                    complete = complete,
                    loaded = true,
                    knownTo = top,
                )
            }
            true
        } catch (e: TalkError) {
            false
        }
    }

    /**
     * The last scan stopped before it reached the read marker: read further back from where it
     * stopped. Called each time the user finishes reading a bucket, and again and again once nothing
     * unread is known any more (see [markSeenLocked]), so even a long backlog becomes known completely
     * and the server's marker can move. False when that got nowhere.
     */
    private suspend fun extend(): Boolean = scanMutex.withLock {
        val marker = marker()
        if (floor <= 0L) return@withLock false
        if (reached(marker)) {
            _state.update { it.copy(complete = true) }
            return@withLock true
        }
        try {
            val r = scan(floor, marker, 0L)
            floor = if (r.beginning) 1L else r.cursor
            _state.update { s ->
                s.copy(
                    entries = (s.entries + r.found).distinctBy { it.id }.sortedBy { it.id },
                    complete = reached(marker),
                )
            }
            true
        } catch (e: TalkError) {
            // Still incomplete; the next read tries again.
            false
        }
    }

    /**
     * New messages from the room's live feed, which brings everything after message [from] (where it began).
     * Without it: messages from elsewhere, so nothing is known of what lies before them.
     */
    internal fun onLiveMessages(batch: List<ChatMessage>, from: Long = Long.MAX_VALUE) {
        val newest = batch.maxOfOrNull { it.id } ?: return
        if (!_state.value.loaded) {
            missed = maxOf(missed, newest)
            return
        }
        // The chat's history was deleted: nothing from before it is unread any more.
        val cleared = batch.lastOrNull { it.systemMessage == "history_cleared" }?.id ?: 0L
        val marker = maxOf(marker(), cleared)
        val fresh = batch.filter { it.id > marker && counted(it) }.map { entry(it) }
        // A topic's first post counted in no topic (it came before its topic was made, see ChatRepository.withBatch):
        // the topic's notice says where it is. The topic id is the root's id.
        val moved = batch.filter { it.isTopicCreatedNotice && it.topicId != 0L }.mapTo(HashSet()) { it.topicId }
        if (fresh.isNotEmpty() || cleared > 0L || moved.isNotEmpty()) _state.update { s ->
            val held = s.entries.filter { it.id > cleared }
                .map { e -> if (e.topicId == 0L && e.id in moved) e.copy(topicId = e.id) else e }
            val known = held.mapTo(HashSet()) { it.id }
            s.copy(entries = (held + fresh.filterNot { it.id in known }).sortedBy { it.id })
        }
        // It follows on what was scanned: no other scan needed for these. One that runs now sees to it itself.
        if (!scanMutex.tryLock()) return
        try {
            if (newest > top && top >= maxOf(from, missed)) {
                top = newest
                _state.update { it.copy(knownTo = newest) }
            }
        } finally {
            scanMutex.unlock()
        }
    }

    /**
     * "Mark as read" of the whole conversation, from its row in the list: up to its last entry as the list
     * shows it, whatever sits in between. A conversation on another server is asked for "everything" where
     * that is known (`chat-read-last`): the ids listed for it are not checked. Throws the server's refusal.
     * The list is reloaded first: the server writes an older marker too, and another device may have read on.
     */
    internal suspend fun markRoomRead(): Unit = markMutex.withLock {
        // What the user saw: a message that came since stays unread.
        val last = (session.rooms.room(token) ?: return).lastMessage?.id ?: 0L
        if (!session.rooms.refresh()) session.rooms.state.value.error?.let { throw it }
        val room = session.rooms.room(token) ?: return
        // Never back: the marker may be further on (read elsewhere, or the last message was deleted).
        val target = maxOf(last, room.lastReadMessage)
        val everything = session.capabilities.readLast && (last <= 0L || room.isFederated)
        if (target <= 0L && !everything) return
        val answer = client.markRead(token, if (everything) null else target)
        val marker = answer?.lastReadMessage ?: target
        remember(ChatScope.All, marker)
        _state.update { it.copy(entries = it.entries.filter { e -> e.id > marker }) }
        ownMarker = marker
        showMarker(answer, marker, last)
    }

    /**
     * "Mark as unread" of the conversation, from its row in the list (see [talq.core.TalkClient.markUnread]).
     * What this session remembers of having been looked at goes back with the marker, so the message shows as
     * unread in its topic too. A chat that is open stays unread until something new is seen in it or it is
     * opened again. Throws the server's refusal.
     */
    internal suspend fun markRoomUnread(): Unit = markMutex.withLock {
        val last = session.rooms.room(token)?.lastMessage?.id ?: 0L
        val answer = client.markUnread(token)
        if (answer != null) showMarker(answer, answer.lastReadMessage, last) else session.rooms.refresh()
        val back = answer?.lastReadMessage ?: marker()
        // At once; what is unread is found again because the list says so too (see init). The user's own last
        // message is what the server counts then: the list keeps it (UnreadState.unreadFrom).
        _state.update { s ->
            s.copy(seenAll = minOf(s.seenAll, back), seen = s.seen.mapValues { minOf(it.value, back) }, unreadFrom = back)
        }
    }

    /** The row at once: the server's own numbers when it sent them ([answer]), else nothing unread; true up to [last]. */
    private fun showMarker(answer: Room?, marker: Long, last: Long) = session.rooms.applyMarker(
        token, marker,
        answer?.let { ReadLeft(it.unreadMessages, it.unreadMention, it.unreadMentionDirect) } ?: ReadLeft(0, mention = false, direct = false),
        exactUpTo = maxOf(last, answer?.lastMessage?.id ?: 0L),
    )

    /**
     * The user has looked at everything in [scope] up to message [upTo] (a message of this
     * room). Clears those counts at once and moves the server's read marker as far as no
     * other bucket's unread message is skipped. Never moves the marker backwards.
     *
     * [upTo] may be any message (the chat screen passes the newest one that has been on screen,
     * also halfway through a backlog). One call at a time per room, every tab of it included: the
     * server writes the marker it is sent, also an older one, so two requests that overtake each
     * other could move it back.
     *
     * Returns false when the server could not be asked or told: then only this session knows.
     */
    suspend fun markSeen(scope: ChatScope, upTo: Long): Boolean {
        if (upTo <= 0) return true
        // At once: another tab's call may be reading the backlog.
        remember(scope, upTo)
        return markMutex.withLock { markSeenLocked(scope, upTo) }
    }

    private val markMutex = Mutex()

    /**
     * The post with outbox key [ref] goes out now. The server moves the read marker to it, and a list can show that
     * before the post's answer is here ([follow] takes it for reading elsewhere, a scan lets go of what it passed):
     * [postedHere] then goes by what was known before. A retry keeps the first; a post that goes out before an earlier
     * one is known, or while an earlier one's put-back is on its way, takes the lower marker and both lists.
     */
    internal fun posting(ref: String) {
        val s = _state.value
        if (!s.loaded) return
        postings.update { all ->
            if (ref in all) return@update all
            val open = all.values
            val p = Posting(
                held = open.fold(held) { h, o -> minOf(h, o.held) },
                entries = (s.entries + open.flatMap { it.entries }).distinctBy { it.id },
                complete = s.complete && open.all { it.complete },
            )
            (all + (ref to p)).entries.toList().takeLast(MAX_POSTED).associate { it.key to it.value }
        }
    }

    /** The post with outbox key [ref] is not in the chat (refused, given up), or its message could not be read back. */
    internal fun notPosting(ref: String) = postings.update { it - ref }

    /**
     * [m] was just posted from this device (outbox key [ref]; its topic as the post was made, not as its answer says).
     * [fromScreen]: made on a screen of the room that still shows it as it lands; [knownNewest]: the room's newest
     * message known when it was sent. The server moves its author's read marker to every message they post (Talk's
     * ChatManager::sendMessage), past whatever is unread: a reply in one topic made all the others "read", and their
     * counts went at the next scan, here and on every device (seen 2026-12-04). Put the marker back where the user's
     * reading had it ([held], as [markSeenLocked] leaves it). A post from the room's own screen may pass what was
     * unread in its own tab when it was sent (it was read there), nothing that came since; one made elsewhere (a
     * notification's Reply, the share sheet) passes nothing. Only for a post made here: a marker moved anywhere else is
     * what the user read there. Needs a tracker that knows the room ([TalkSession.beforePost]).
     */
    internal fun postedHere(m: ChatMessage, ref: String, fromScreen: Boolean, knownNewest: Long) {
        val reg = postings.value[ref]
        val s = _state.value
        if (m.id <= 0L || !s.loaded) {
            notPosting(ref)
            return
        }
        // Put-backs decided here and not finished: the marker goes back there, whatever a list shows meanwhile (it may
        // show their posts' moves, and a scan since may have let go of what those passed).
        val open = postings.value.filterKeys { it != ref }.values.filter { it.back }
        // At the post or past it: a list showed the post's own move first. Then the marker as it was before the post.
        val now = open.fold(held) { h, o -> minOf(h, o.held) }
        val before = if (now >= m.id) reg?.held ?: now else now
        // A scan since the list showed the post's own move has let go of what the post passed: what was known before.
        // Not what lies below the marker as the user's reading has it (read elsewhere since).
        val pool = (s.entries + reg?.entries.orEmpty() + open.flatMap { it.entries }).distinctBy { it.id }.sortedBy { it.id }
            .filter { it.id > before && it.id < m.id }
        val skipped = pool.filter { s.isLive(it) }
        val complete = s.complete && reg?.complete != false
        if (mayPass(m, fromScreen, knownNewest, skipped, complete)) {
            // Message ids are shared by all rooms, so a gap says nothing: the post's answer comes before the live feed
            // brings what was posted just before it, and a scan after a list showed the post's move let go of what
            // that passed. Unless everything up to the post is known here, the newest messages are read first.
            if (s.knownTo < m.id || maxOf(listed, marker()) > before) {
                // First, so a list that shows the post's move meanwhile is not taken for reading (follow).
                postedIds.update { (it + m.id).takeLast(MAX_POSTED) }
                postings.update { it + (ref to Posting(before, pool, complete, back = true)) }
                session.launch { markMutex.withLock { lookedOver(m, ref, fromScreen, knownNewest, before, pool) } }
                return
            }
            notPosting(ref)
            // A put-back is on its way: a list that shows this post's move is not reading either (follow).
            if (open.isNotEmpty()) postedIds.update { (it + m.id).takeLast(MAX_POSTED) }
            return
        }
        // First, so a list that shows the post's move from now on is not taken for reading (follow).
        postedIds.update { (it + m.id).takeLast(MAX_POSTED) }
        // At once for what goes out or lands next (posting, postedHere), until the put-back is over (holdBack, over).
        postings.update { it + (ref to Posting(before, pool, complete, back = true)) }
        if (held > before) held = before
        session.launch { markMutex.withLock { holdBack(HoldBack(ref, entry(m), pool, skipped, complete, before)) } }
    }

    /**
     * [m] may go past [skipped] (what is unread between the marker as the user's reading had it and the post): from the
     * room's screen what was unread in its own tab when it was sent, from elsewhere nothing. [complete]: nothing
     * unread lies further back.
     */
    private fun mayPass(m: ChatMessage, fromScreen: Boolean, knownNewest: Long, skipped: List<UnreadEntry>, complete: Boolean): Boolean {
        val passes = if (fromScreen) skipped.all { it.topicId == m.topicId && it.id <= knownNewest } else skipped.isEmpty()
        // Messages older than the scan reached are unread too, in a tab unknown. Only a post from the screen of a
        // room without topics may pass them.
        val whole = complete || (fromScreen && m.topicId == 0L && token !in session.roomsWithTopics.value)
        return passes && whole
    }

    /**
     * [postedHere] for the post [m] (outbox key [ref]) when not everything between [before] and it was known: the
     * newest messages back to [before] are read, then the same rule decides. Not read: the marker goes back to
     * [before], the safe side. Under [markMutex].
     */
    private suspend fun lookedOver(m: ChatMessage, ref: String, fromScreen: Boolean, knownNewest: Long, before: Long, known: List<UnreadEntry>) {
        val room = session.rooms.room(token)
        val r = if (room == null || room.isFederated) null else try {
            scan(0L, before, 0L, LOOK_SIZE)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not read: in doubt (and holdBack lets go of what postedHere put down for it).
            null
        }
        val s = _state.value
        // The server's copy first: it names the topic.
        val pool = (r?.found.orEmpty() + s.entries + known).distinctBy { it.id }.sortedBy { it.id }
            .filter { it.id > before && it.id < m.id }
        val complete = r != null && (r.beginning || r.cursor <= before)
        val skipped = pool.filter { s.isLive(it) }
        if (mayPass(m, fromScreen, knownNewest, skipped, complete)) {
            notPosting(ref)
            // As postedHere leaves it: kept while another put-back is on its way.
            postedIds.update { ids -> if (postings.value.values.none { it.back }) emptyList() else ids }
            return
        }
        postings.update { it + (ref to Posting(before, pool, complete, back = true)) }
        // Not when moved on past the post meanwhile: that was reading elsewhere (holdBack).
        scanMutex.withLock { if (held > before && held <= m.id) held = before }
        holdBack(HoldBack(ref, entry(m), pool, skipped, complete, before))
    }

    /**
     * Put the marker back below what the post went past ([HoldBack.skipped]; [HoldBack.known]: every entry between
     * [HoldBack.before] and the post then). Afterwards the tracker counts what the server counts again. Its [postings]
     * entry stays until this is over, also while it waits for the next list to go again.
     */
    private suspend fun holdBack(back: HoldBack) {
        // Waits for the next list: still on its way.
        var again = false
        try {
            val posted = back.own.id
            val room = session.rooms.room(token) ?: return
            if (room.isFederated) return
            val target = scanMutex.withLock {
                val s = _state.value
                // Read up to the post here since, in the whole chat (a reply from a notification in a room without topics).
                if (s.seenAll >= posted) return@withLock 0L
                // Below what the post went past and is still unread (a tab may have been read meanwhile); all of what
                // the scan did not reach when it was incomplete.
                val firstLive = if (back.wasComplete) back.skipped.firstOrNull { s.isLive(it) }?.id ?: return@withLock 0L else 0L
                // Past the post: moved on by reading elsewhere, nothing goes back. At the post or below it: a list may
                // have shown this post's move (or a later post's) before it was known here; never above what was
                // decided then, lower when the marker went back elsewhere since.
                val h = held
                if (h > posted) return@withLock 0L
                var t = minOf(h, back.before)
                // Only ids known to be messages of this room are sent as the marker.
                for (e in s.entries + back.known) if (e.id < firstLive && e.id > t && !s.isLive(e)) t = e.id
                // -2: before the first message (a cleared history not read since); the server takes it.
                if (t == -2L || t in 1L until posted) {
                    // So the list's copy of the move back is not taken for "marked unread on another device" (follow).
                    if (listed > t) listed = t
                    held = t
                    ownMarker = t
                }
                t
            }
            if ((target <= 0L && target != -2L) || target >= posted) return
            val answer = try {
                client.markRead(token, target)
            } catch (e: TalkError) {
                // The marker stays past what the post skipped until the server is told: again with the next list (follow).
                if (back.tries + 1 < MAX_HOLD_TRIES) {
                    again = true
                    val next = HoldBack(back.ref, back.own, back.known, back.skipped, back.wasComplete, back.before, back.tries + 1, back.also)
                    // One waits at a time: one already waiting goes into it. Given up, it took the newer post's id out
                    // of postedIds, and a list at that post's move then passed for reading elsewhere.
                    retryHold = retryHold?.let { joined(next, it) } ?: next
                }
                return
            }
            // The server counts again what lies past the marker, the post included; a scan since the post went by the
            // moved marker and let it go.
            _state.update { s ->
                s.copy(
                    entries = (s.entries + back.known.filter { it.id > target } + back.own).distinctBy { it.id }.sortedBy { it.id },
                    complete = s.complete && back.wasComplete,
                )
            }
            if (answer != null) showMarker(answer, answer.lastReadMessage, maxOf(posted, room.lastMessage?.id ?: 0L)) else session.rooms.refresh()
            // The newest messages (no live feed may run: a reply from a notification), and down to the marker when a
            // scan in between followed the moved one.
            if (refresh() && !_state.value.complete) extend()
        } finally {
            if (!again) over(back)
        }
    }

    /**
     * [back]'s put-back is over (done, not needed, or given up): what goes out or lands next goes by the marker as
     * it is listed again. Once none is on its way, a list at a post of this device is reading elsewhere ([follow]).
     */
    private fun over(back: HoldBack) {
        val refs = back.also.keys + back.ref
        postings.update { all -> all - refs.filterTo(HashSet()) { all[it]?.back == true } }
        postedIds.update { ids -> if (postings.value.values.none { it.back }) emptyList() else ids - back.also.values.toSet() - back.own.id }
    }

    /**
     * [posts] go into this room from another room's screen (Forward): nothing here is read by them. The server
     * moves the read marker to each (Talk's ChatManager::sendMessage; a file through its message), past
     * everything unread. Afterwards the marker goes back to where the server had it before the first, when
     * anything was unread then. The posts then count as unread on the server, as any own post past the marker.
     */
    suspend fun <T> postingFromElsewhere(posts: suspend () -> T): T {
        // Asked afresh: a list row that is behind would put the marker back past what another device read meanwhile.
        val before = try {
            client.room(token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            session.rooms.room(token)
        }
        try {
            return posts()
        } finally {
            // Signed out meanwhile: nothing goes out (the request is cancelled).
            if (before != null) putBack(before)
        }
    }

    /**
     * The marker back to where [before], the room as it was before the posts, had it. [tries]: how often the server
     * could not be told; it goes again with the next list while that still shows a post's move ([follow]).
     */
    private suspend fun putBack(before: Room, tries: Int = 0): Unit = markMutex.withLock {
        val marker = before.lastReadMessage
        if (before.isFederated || !session.capabilities.readMarker) return@withLock
        // -2: before the first message (a cleared history not read since); the server takes it.
        if (marker <= 0L && marker != -2L) return@withLock
        // Nothing was unread: only when someone else wrote while the posts went out (they went past it).
        if (before.unreadMessages <= 0 && !othersWroteBetween(before)) return@withLock
        scanMutex.withLock {
            if (listed > marker) listed = marker
            held = marker
            ownMarker = marker
        }
        val answer = try {
            client.markRead(token, marker)
        } catch (e: TalkError) {
            // The marker stays past what was unread until the server is told: again with the next list (follow).
            if (tries + 1 < MAX_HOLD_TRIES) retryPut = PutBack(before, tries + 1)
            return@withLock
        }
        if (answer != null) showMarker(answer, answer.lastReadMessage, 0L) else session.rooms.refresh()
        // What a scan let go while the marker was moved, and the posts, which the server counts now.
        if (refresh() && !_state.value.complete) extend()
    }

    /**
     * Someone else posted after [before]'s newest message and before the user's own newest (the posts just made), as
     * far as the newest page shows. False when it could not be read.
     */
    private suspend fun othersWroteBetween(before: Room): Boolean {
        val since = maxOf(before.lastMessage?.id ?: 0L, before.lastReadMessage)
        val page = try {
            client.history(token, 0L, PAGE_SIZE).messages
        } catch (e: TalkError) {
            return false
        }
        val lastOwn = page.filter { counted(it) && session.isMe(it.actorType, it.actorId) }.maxOfOrNull { it.id } ?: return false
        return page.any { it.id > since && it.id < lastOwn && countable(it) }
    }

    private suspend fun markSeenLocked(scope: ChatScope, upTo: Long): Boolean {
        // The read marker is unknown (the rooms list has not loaded): moving it now could
        // skip unread messages in other topics. Remembered locally only.
        if (session.rooms.room(token) == null) return false
        // Other topics' unread are unknown: remembered locally, the server marker left alone.
        if (!_state.value.loaded && !refresh() && scope != ChatScope.All) return false
        if (!_state.value.complete) extend()
        // Everything found so far is read and the scan has still not reached the marker: read on until
        // something unread turns up (its tab shows it) or the marker is reached. A room with topics has no
        // view of the whole chat that could pass it in one go: without this it kept its unread number.
        var rounds = MAX_EXTENDS
        while (scope != ChatScope.All && rounds-- > 0 && nothingFoundBeforeTheMarker()) {
            if (!extend()) break
        }
        // The rooms list, or the tab itself (a page loaded before the list answered), knows a newer entry than
        // any scan has seen: look at it before deciding what may be marked read (there may be a message before
        // it, in another topic, that nobody has seen yet).
        val last = session.rooms.room(token)?.lastMessage
        val scanned = scanMutex.withLock { top }
        // Not for a text sent here a moment ago: it is newer than the scan because it was just sent, not because
        // something came that nobody has seen, and the live feed brings what came before it.
        val sentHere = session.textOutboxIfCreated(token)?.sent?.value?.containsValue(upTo) == true
        val ahead = scope != ChatScope.All && upTo > scanned && !sentHere
        val looked = if (ahead || (last != null && last.id > scanned)) refresh(force = ahead) else true
        // Could not be looked at: as a scan that did not reach the marker.
        val s = _state.value.let { if (looked) it else it.copy(complete = false) }
        // Unread messages older than what was scanned may sit in another topic: don't skip them.
        if (!s.complete && scope != ChatScope.All) return looked
        val firstLive = s.entries.firstOrNull { s.isLive(it) }?.id ?: Long.MAX_VALUE
        // Only ids known to be messages of this room are sent as the marker.
        var target = if (upTo < firstLive) upTo else 0L
        for (e in s.entries) if (e.id < firstLive && e.id > target) target = e.id
        // Nothing unread is left anywhere: the room's last entry may be passed too when it is not
        // a message to read (a reaction, a system notice, an own message). In a one-to-one room
        // Talk makes a reaction the last message and counts it as unread; without this the
        // conversation stays "1 unread" after it was read to the bottom (seen live 2026-11-22).
        if (firstLive == Long.MAX_VALUE && last != null && last.id > target && !countable(last) &&
            last.id <= scanMutex.withLock { top }
        ) {
            target = last.id
        }
        if (target <= marker()) return true
        return try {
            val answer = client.markRead(token, target)
            // Before the list shows it (follow): this device's own marker.
            ownMarker = target
            // The server's unread numbers after the move (only with federation-v1, and only when the
            // answer is about this marker), so a room read halfway shows what is left at once.
            val left = answer?.takeIf { session.capabilities.has("federation-v1") && it.lastReadMessage == target }
                ?.let { ReadLeft(it.unreadMessages, it.unreadMention, it.unreadMentionDirect) }
            session.rooms.applyRead(token, target, left)
            _state.update { it.copy(entries = it.entries.filter { e -> e.id > target }) }
            true
        } catch (e: TalkError) {
            // Stays unread on the server; the local memory still hides it for this session.
            false
        }
    }

    /**
     * Everything in [scope] counts as read without it being opened ("Mark as read"): the same
     * as [markSeen] up to the newest message known in the room. [atLeast] is a message id of
     * the room that is known to be in [scope] (a topic's newest), for when no scan has answered.
     */
    suspend fun markAllSeen(scope: ChatScope, atLeast: Long = 0L) {
        if (!_state.value.loaded) refresh()
        val newest = scanMutex.withLock { maxOf(top, atLeast, _state.value.entries.lastOrNull()?.id ?: 0L) }
        markSeen(scope, newest)
    }

    private fun nothingFoundBeforeTheMarker(): Boolean = _state.value.let { s -> !s.complete && s.entries.none { s.isLive(it) } }

    private fun remember(scope: ChatScope, upTo: Long) {
        var rose = false
        _state.update { s ->
            val next = when (scope) {
                ChatScope.All -> s.copy(seenAll = maxOf(s.seenAll, upTo))
                ChatScope.General -> s.copy(seen = s.seen + (0L to maxOf(s.seen[0L] ?: 0L, upTo)))
                is ChatScope.Topic -> s.copy(seen = s.seen + (scope.id to maxOf(s.seen[scope.id] ?: 0L, upTo)))
            }
            rose = next.seenAll != s.seenAll || next.seen != s.seen
            next
        }
        // The user's other devices learn of it (when the server has the app for it).
        if (rose) session.threadRead.localRose(token)
    }

    /**
     * Floors the user's other devices reported ([ThreadReadSync]): each bucket is raised to the larger of the two,
     * never lowered. While the marker is put back on purpose ([UnreadState.unreadFrom]) nothing above that point is
     * taken: the server never moves a floor back, and it would hide again what was marked unread.
     */
    internal fun mergeSeen(server: Map<Long, Long>) {
        _state.update { s ->
            val merged = mergeSeenMax(s.seen, cappedForUnread(server, s.unreadFrom))
            if (merged === s.seen) s else s.copy(seen = merged)
        }
    }

    private companion object {
        const val PAGE_SIZE = 100
        const val MAX_PAGES = 3

        /** Scans further back in one go: 3000 messages. The next read goes on from there. */
        const val MAX_EXTENDS = 10

        /** A page of [lookedOver]: mostly only a few messages came between the marker and the post. */
        const val LOOK_SIZE = 20

        /** Posts from here remembered for [follow]: more than anyone sends between two list reloads. */
        const val MAX_POSTED = 50

        /** How often a put-back after a post or a Forward is sent before it is given up ([holdBack], [putBack]). */
        const val MAX_HOLD_TRIES = 5
    }
}
