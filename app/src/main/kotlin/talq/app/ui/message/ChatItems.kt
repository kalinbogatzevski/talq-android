package talq.app.ui.message

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import talq.app.ui.common.UiLocale
import talq.app.files.PendingUpload
import talq.core.model.ChatMessage
import talq.core.model.albumRuns
import talq.core.repo.OutboxMessage

/** One row of the message stream. [key] is stable across reloads. */
sealed interface ChatItem {
    val key: String

    data class Day(val label: String, override val key: String) : ChatItem

    data object NewMessages : ChatItem {
        override val key = "new-messages"
    }

    /**
     * @param startsGroup first of a run by one sender: shows the avatar and name
     * @param endsGroup last of the run: closes the group with a little air
     */
    data class Message(
        val message: ChatMessage,
        val mine: Boolean,
        val startsGroup: Boolean,
        val endsGroup: Boolean,
    ) : ChatItem {
        override val key = "m${message.id}"
    }

    /**
     * Pictures and videos one person posted in a row, drawn as one gallery (core `Albums.kt`): [messages] oldest
     * first, 2 to 10, each still its own message for reading, replies, reactions and selecting. Keyed by its NEWEST
     * message, so the list's reading (which takes a row's key for the newest message it shows, its bottom edge on
     * screen) counts the album seen to its last picture; a picture that joins it later makes it a new row at the
     * bottom, as a new message would.
     */
    data class Album(
        val messages: List<ChatMessage>,
        val mine: Boolean,
        val startsGroup: Boolean,
        val endsGroup: Boolean,
    ) : ChatItem {
        override val key = "m${messages.last().id}"
        val last: ChatMessage get() = messages.last()
    }

    data class System(val message: ChatMessage) : ChatItem {
        override val key = "m${message.id}"
    }

    data class Pending(val outbox: OutboxMessage) : ChatItem {
        override val key = "o${outbox.referenceId}"
    }

    /** A file on its way out (or one that did not make it). */
    data class PendingFile(val upload: PendingUpload) : ChatItem {
        override val key = "f${upload.id}"
    }
}

/** Messages from one sender closer together than this collapse into one group. */
private const val GROUP_SECONDS = 5 * 60

/**
 * The stream, oldest first: day separators, the "New messages" divider after the read marker,
 * grouped bubbles (a run of pictures as one album), then whatever is still on its way out (texts, then files).
 *
 * @param dividerAfter id of the last message that was read when the chat was opened (0 = no divider)
 * @param hideTopicNotices drop the "created topic" notice (inside the topic it says nothing new)
 * @param albumStarts the first message of each album as this view last drew it, kept by the caller for the view's
 *   life and brought up to date here (null: none kept). A run too long for one album is cut again at them, so an
 *   older page that lengthens it adds albums above the ones on screen instead of moving their pictures (core
 *   `albumRuns`).
 */
fun buildChatItems(
    messages: List<ChatMessage>,
    outbox: List<OutboxMessage>,
    isMe: (ChatMessage) -> Boolean,
    dividerAfter: Long,
    hideTopicNotices: Boolean,
    files: List<PendingUpload> = emptyList(),
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
    albumStarts: MutableSet<Long>? = null,
): List<ChatItem> {
    val shown = messages.filter { !it.isUpdateSignal && !it.isAutoUnpinNotice && !(hideTopicNotices && it.isTopicCreatedNotice) }
    val out = ArrayList<ChatItem>(shown.size + outbox.size + 8)
    var lastDay: LocalDate? = null
    var dividerPlaced = dividerAfter <= 0L
    var previous: ChatMessage? = null
    var previousIndex = -1

    for (m in shown) {
        var broke = false
        val day = Instant.ofEpochSecond(m.timestamp).atZone(zone).toLocalDate()
        if (day != lastDay) {
            // Keyed by the message under it: timestamps are not guaranteed to rise with the
            // ids, so the same day can come round twice, and list keys must be unique.
            out.add(ChatItem.Day(dayLabel(day, today), "d$day-${m.id}"))
            lastDay = day
            broke = true
        }
        if (!dividerPlaced && m.id > dividerAfter) {
            dividerPlaced = true
            // Only worth a divider when something of someone else's is below it.
            if (!isMe(m) && previous != null) {
                out.add(ChatItem.NewMessages)
                broke = true
            }
        }
        if (m.isSystem) {
            out.add(ChatItem.System(m))
            previous = null
            previousIndex = -1
            continue
        }
        val p = previous
        val continues = !broke && p != null && p.actorType == m.actorType && p.actorId == m.actorId &&
            m.timestamp - p.timestamp < GROUP_SECONDS && p.topicId == m.topicId
        if (continues && previousIndex >= 0) {
            out[previousIndex] = (out[previousIndex] as ChatItem.Message).copy(endsGroup = false)
        }
        out.add(ChatItem.Message(m, isMe(m), startsGroup = !continues, endsGroup = true))
        previous = m
        previousIndex = out.lastIndex
    }
    val rows = foldAlbums(out, albumStarts)
    for (o in outbox) rows.add(ChatItem.Pending(o))
    for (f in files) rows.add(ChatItem.PendingFile(f))
    return rows
}

/** True when this row draws the message [id]: an album draws several. */
fun ChatItem.holds(id: Long): Boolean = when (this) {
    is ChatItem.Message -> message.id == id
    is ChatItem.System -> message.id == id
    is ChatItem.Album -> messages.any { it.id == id }
    else -> false
}

/**
 * [rows] with each album folded into one row. Only neighbouring message rows can make one: a day line, the "New
 * messages" line or a notice between two pictures keeps them apart, and so stays where it is. The album begins its
 * sender's group as its first picture did and ends it as its last one did. [albumStarts]: see [buildChatItems].
 */
private fun foldAlbums(rows: List<ChatItem>, albumStarts: MutableSet<Long>?): ArrayList<ChatItem> {
    val out = ArrayList<ChatItem>(rows.size)
    var i = 0
    while (i < rows.size) {
        if (rows[i] !is ChatItem.Message) {
            out.add(rows[i])
            i++
            continue
        }
        var end = i
        while (end < rows.size && rows[end] is ChatItem.Message) end++
        val stretch = rows.subList(i, end).map { it as ChatItem.Message }
        var at = 0
        for (run in albumRuns(stretch.map { it.message }, albumStarts ?: emptySet())) {
            while (at < run.first) out.add(stretch[at++])
            val first = stretch[run.first]
            val last = stretch[run.last]
            // As drawn now: its first message begins an album again, the others no longer do (two albums that became
            // one, a short run that an older page lengthened). What is not drawn now keeps its mark.
            if (albumStarts != null) {
                albumStarts.add(first.message.id)
                for (k in run.first + 1..run.last) albumStarts.remove(stretch[k].message.id)
            }
            out.add(ChatItem.Album(stretch.subList(run.first, run.last + 1).map { it.message }, first.mine, first.startsGroup, last.endsGroup))
            at = run.last + 1
        }
        while (at < stretch.size) out.add(stretch[at++])
        i = end
    }
    return out
}

internal fun dayLabel(day: LocalDate, today: LocalDate): String {
    val locale = UiLocale
    return when {
        day == today -> "Today"
        day == today.minusDays(1) -> "Yesterday"
        day.year == today.year -> day.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", locale))
        else -> day.format(DateTimeFormatter.ofPattern("d MMMM yyyy", locale))
    }
}
