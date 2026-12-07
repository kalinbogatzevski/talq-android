package talq.core.model

/*
 * Albums: a run of photos and videos that one person posted in a row, drawn as one gallery. Talk has no album
 * type: every picture stays its own message on the server (other apps show them one by one), and reading, replies,
 * reactions, deleting, selecting and jumping still go to each message. Only the drawing of a run changes, and which
 * file of a send of several pictures carries its text. The same rule as TalQ for desktop's `src/core/AlbumLogic.h`.
 */

/** The fewest pictures that make an album. */
const val ALBUM_MIN = 2

/** The most pictures one album holds: the eleventh of a run starts a new album. */
const val ALBUM_MAX = 10

/** How long after the previous picture the next one may come and still join its album. */
const val ALBUM_GAP_SECONDS = 120L

/** The height a row of an album of 5 to 10 aims at, as a share of the album's width (see [albumLayout]). */
const val ALBUM_ROW_HEIGHT = 0.4

/** A picture or a video, by its mime type. */
fun isAlbumMime(mime: String): Boolean = mime.startsWith("image/") || mime.startsWith("video/")

/**
 * [m] may be part of an album: a single picture or video (the server's own `file` parameter only, as everywhere),
 * not deleted, not a reply. A reply is [ChatMessage.quoted], never the raw parent: every message in a topic has the
 * topic's root as its parent. Talk marks no forward: a forwarded file is the same file shared again and cannot be
 * told from any other share, so nothing here looks for one.
 */
fun mayJoinAlbum(m: ChatMessage): Boolean {
    val file = m.file ?: return false
    return !m.isSystem && !m.deleted && !m.isVoiceMessage && isAlbumMime(file.mimetype) &&
        m.quoted == null && !m.parentDeleted
}

/**
 * [next] may follow [prev] in one album: the same author, the same topic (the whole-chat view mixes topics), 0 to
 * [ALBUM_GAP_SECONDS] seconds later (timestamps need not rise with the ids: one that goes back ends the album), and
 * [prev] without a caption, as a caption belongs under the last picture and so closes its album.
 */
fun albumContinues(prev: ChatMessage, next: ChatMessage): Boolean =
    prev.caption.isEmpty() && prev.actorType == next.actorType && prev.actorId == next.actorId &&
        prev.topicId == next.topicId && next.timestamp - prev.timestamp in 0L..ALBUM_GAP_SECONDS

/**
 * The albums among [messages]: messages of one view, oldest first, with nothing drawn between neighbours (the
 * caller cuts the list at day lines, the "New messages" line and notices; what the view hides is not in it). Each
 * album is the index range of [ALBUM_MIN] to [ALBUM_MAX] messages that [mayJoinAlbum], each following the one
 * before it by [albumContinues]. A longer run is cut into albums of [ALBUM_MAX] from its oldest end; a single
 * picture left over is drawn as ever.
 *
 * [heldStarts]: ids of messages that began an album when the view was last drawn (empty: the shared rule as it is).
 * A run longer than [ALBUM_MAX] is first cut before each of them, then each piece from its oldest end. Without
 * that, a page of older messages that lengthens such a run re-cuts all of it from its new oldest end: an album on
 * screen changes its pictures, or loses its key (its newest message) and the list shows another album in its place.
 * A run that fits one album stays one whatever they say: it only grows upwards and keeps its key.
 */
fun albumRuns(messages: List<ChatMessage>, heldStarts: Set<Long> = emptySet()): List<IntRange> {
    val runs = ArrayList<IntRange>()
    var i = 0
    while (i < messages.size) {
        if (!mayJoinAlbum(messages[i])) {
            i++
            continue
        }
        // [i, end): one unbroken run, each message following the one before it.
        var end = i + 1
        while (end < messages.size && mayJoinAlbum(messages[end]) && albumContinues(messages[end - 1], messages[end])) end++
        val tooLong = end - i > ALBUM_MAX
        // The piece being cut starts here; it ends at the run's end or before a held start of a long run.
        var from = i
        for (k in i + 1..end) {
            if (k < end && !(tooLong && messages[k].id in heldStarts)) continue
            var at = from
            while (k - at >= ALBUM_MIN) {
                val stop = minOf(at + ALBUM_MAX, k)
                runs.add(at until stop)
                at = stop
            }
            from = k
        }
        i = end
    }
    return runs
}

/** How the tiles of an album are placed, oldest first. */
sealed interface AlbumLayout {
    /** Three: the first one big on the left, the other two stacked on the right. */
    data object BigAndTwo : AlbumLayout

    /** Rows across the whole width, top to bottom, each with this many tiles; the tiles of a row share its height. */
    data class Rows(val sizes: List<Int>) : AlbumLayout
}

/** A tile's width / height: the picture's own, kept between 0.6 and 2.2 (a bubble's picture limits), square when unknown. */
fun albumTileRatio(width: Int, height: Int): Float =
    if (width > 0 && height > 0) (width.toFloat() / height).coerceIn(0.6f, 2.2f) else 1f

/**
 * The layout of an album whose tiles have [ratios] (see [albumTileRatio]): 2 side by side, 3 as
 * [AlbumLayout.BigAndTwo], 4 as two rows of two, 5 to 10 as rows of 2 or 3 tiles in order. Of all the ways to cut
 * those into rows of 2 or 3, the one whose row heights (1 / the sum of the row's ratios, a share of the width) come
 * closest to [ALBUM_ROW_HEIGHT], by the least sum of squared differences; on a tie, the fewer tiles higher up. Every
 * row spans the whole width, the last one too, so nothing is left over and no "+N" tile is ever needed.
 */
fun albumLayout(ratios: List<Float>): AlbumLayout = when (ratios.size) {
    0 -> AlbumLayout.Rows(emptyList())
    1, 2 -> AlbumLayout.Rows(listOf(ratios.size))
    3 -> AlbumLayout.BigAndTwo
    4 -> AlbumLayout.Rows(listOf(2, 2))
    else -> AlbumLayout.Rows(justifiedRows(ratios))
}

private fun justifiedRows(ratios: List<Float>): List<Int> {
    val n = ratios.size
    // best[i]: the least cost of the rows that hold tiles i until n; size[i]: the size of the row that starts at i.
    val best = DoubleArray(n + 1) { Double.POSITIVE_INFINITY }
    val size = IntArray(n + 1)
    best[n] = 0.0
    for (i in n - 2 downTo 0) {
        for (k in 2..3) {
            if (i + k > n || best[i + k] == Double.POSITIVE_INFINITY) continue
            var sum = 0.0
            for (j in i until i + k) sum += ratios[j]
            val miss = 1.0 / sum - ALBUM_ROW_HEIGHT
            val cost = miss * miss + best[i + k]
            // Strictly better only: of equal ways, the one found first (a row of 2 here) stays.
            if (cost < best[i] - 1e-9) {
                best[i] = cost
                size[i] = k
            }
        }
    }
    val rows = ArrayList<Int>()
    var i = 0
    while (i < n) {
        val k = size[i]
        // Not for 2 tiles or more; a guard against looping, never a row of none.
        if (k == 0) {
            rows.add(n - i)
            break
        }
        rows.add(k)
        i += k
    }
    return rows
}

/**
 * Which of several files sent together carries the text (and the quote): the last only when the files will really
 * arrive as one album, so its text sits under it (a caption on an earlier one would close the album there): there
 * are [ALBUM_MIN] to [ALBUM_MAX] of them, all pictures or videos, and no quote will be drawn ([quoted] false, see
 * [sendShowsQuote]). In every other case the first, as a send of other files always did: a quoted picture is never
 * in an album, so the text would end up under a lone last picture after the others; and past [ALBUM_MAX] the album
 * closes before the last file, which would then stand alone with the text.
 */
fun captionCarrier(mimeTypes: List<String>, quoted: Boolean): Int =
    if (!quoted && mimeTypes.size in ALBUM_MIN..ALBUM_MAX && mimeTypes.all(::isAlbumMime)) mimeTypes.lastIndex else 0

/**
 * A send into topic [threadId] (0: General) that answers message [replyToId] (0: none) arrives with a quote drawn:
 * [ChatMessage.quoted]'s rule, seen from the sending side. Every post into a topic gets the topic's root as its
 * parent, so an answer to the root itself draws no quote and its pictures may still be an album ([mayJoinAlbum]).
 * The file outbox and the upload records must both decide by this, or a restart moves the caption.
 */
fun sendShowsQuote(threadId: Long, replyToId: Long): Boolean = replyToId != 0L && !(threadId > 0L && replyToId == threadId)
