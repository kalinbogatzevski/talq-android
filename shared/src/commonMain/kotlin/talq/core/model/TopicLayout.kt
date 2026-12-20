package talq.core.model

// Where a conversation's topics are shown and how the conversation list makes room for them, the same rules as TalQ for
// desktop's (core/TopicView.h, core/TopicTitle.h, core/TopicOrder.h). Pure; checked by :shared:topicCheck.

/**
 * A conversation's topics: in a column beside the messages (the default; where it fits), in the bar above them, or under
 * the open conversation in the conversation list (as icons, the list has no room: then in the column).
 */
enum class TopicView(val id: String) {
    Column("column"),
    Bar("bar"),
    List("list"),
    ;

    companion object {
        fun fromId(id: String?): TopicView? = entries.firstOrNull { it.id == id }
    }
}

/** The conversation list beside an open conversation: whole, icons and counters only beside open topics (the default), or always icons. */
enum class ListMode(val id: String) {
    Full("full"),
    WithTopics("topics"),
    Icons("icons"),
    ;

    companion object {
        fun fromId(id: String?): ListMode? = entries.firstOrNull { it.id == id }
    }
}

/** Widths in dp. */
object PaneWidths {
    const val RAIL = 84f

    /** The folders, before the icons. */
    const val STRIP = 76f
    const val COLUMN_MIN = 220f
    const val COLUMN = 290f

    /** The messages never get less than this because of the column. */
    const val CHAT_MIN = 340f

    /** Room for the folders, the icons, the topics and the messages side by side; else the folders are lines between the icons. */
    fun stripFits(total: Float): Boolean = columnFits(total, RAIL + STRIP)

    fun columnFits(total: Float, list: Float): Boolean = total - list - COLUMN_MIN >= CHAT_MIN

    fun column(total: Float, list: Float): Float = (total - list - CHAT_MIN).coerceIn(COLUMN_MIN, COLUMN)
}

/** [rail]: the list is the strip of icons. [column]: the topics stand beside the messages (else they are in the bar). */
data class PaneLayout(val rail: Boolean, val column: Boolean)

/**
 * What is on screen in a window [total] wide. [wantsColumn]: the open conversation has topics and its choice is the column.
 * [byHand]: what the user did with the list since this conversation was opened (true = icons), if anything.
 * [keepList]: the list stays whole whatever the setting says (a search is typed in it, or a hinge fixes its width).
 */
fun paneLayout(
    total: Float,
    fullList: Float,
    mode: ListMode,
    byHand: Boolean?,
    wantsColumn: Boolean,
    keepList: Boolean = false,
    /** The icons, with the folders before them where they stand there. */
    railWidth: Float = PaneWidths.RAIL,
): PaneLayout {
    fun fits(rail: Boolean) = PaneWidths.columnFits(total, if (rail) railWidth else fullList)
    if (keepList) return PaneLayout(rail = false, column = wantsColumn && fits(false))
    if (mode == ListMode.WithTopics && byHand == null) {
        val column = wantsColumn && fits(true)
        return PaneLayout(rail = column, column = column)
    }
    val rail = byHand ?: (mode == ListMode.Icons)
    return PaneLayout(rail, wantsColumn && fits(rail))
}

/**
 * The order to show: [wanted], or, while [hold] is set (a finger is on the list), the one already on screen: a topic that
 * is gone leaves and a new one joins at the end, so no other row moves under the finger.
 */
fun <T> heldOrder(current: List<T>, wanted: List<T>, hold: Boolean): List<T> {
    if (!hold || current.isEmpty()) return wanted
    val there = wanted.toSet()
    val out = current.filter { it in there }
    val known = out.toSet()
    return out + wanted.filter { it !in known }
}

/** A topic's title in two parts: the emoji it starts with ([icon], or empty) and the rest. */
data class TopicTitle(val icon: String, val name: String)

/**
 * Talk has no icon field for a topic, so an emoji the title STARTS with is its icon; other apps show it in the name.
 * A title that is nothing but an emoji keeps it as its name too.
 */
fun splitTopicTitle(title: String): TopicTitle {
    val t = title.trim()
    val end = leadingEmoji(t)
    if (end == 0) return TopicTitle("", t)
    val rest = t.substring(end).trim()
    return TopicTitle(t.substring(0, end), rest.ifEmpty { t })
}

private const val TEXT_FORM = 0xFE0E
private const val PICTURE_FORM = 0xFE0F
private const val JOINER = 0x200D

private fun codeAt(s: String, i: Int): Int {
    if (i >= s.length) return -1
    val a = s[i]
    if (a.isHighSurrogate() && i + 1 < s.length && s[i + 1].isLowSurrogate()) {
        return 0x10000 + ((a.code - 0xD800) shl 10) + (s[i + 1].code - 0xDC00)
    }
    return a.code
}

private fun sizeOf(code: Int): Int = if (code >= 0x10000) 2 else 1

private fun isFlagHalf(c: Int) = c in 0x1F1E6..0x1F1FF

private fun isPicture(c: Int) = c in 0x1F300..0x1FAFF || c in 0x2600..0x27BF || isFlagHalf(c) || c == 0xA9 || c == 0xAE

/** Where the emoji [t] starts with ends; 0 when it starts with none. */
private fun leadingEmoji(t: String): Int {
    val first = codeAt(t, 0)
    if (first < 0) return 0
    var i = sizeOf(first)
    val next = codeAt(t, i)
    if (next == TEXT_FORM) return 0
    // With the picture form after it, the writer asked for the picture (the parking sign is in no range above).
    val asked = next == PICTURE_FORM && first > 0x7F
    if (!isPicture(first) && !asked) return 0
    if (isFlagHalf(first)) return if (isFlagHalf(next)) i + sizeOf(next) else 0
    while (true) {
        val c = codeAt(t, i)
        when {
            c == PICTURE_FORM || c == 0x20E3 || c in 0x1F3FB..0x1F3FF || c in 0xE0020..0xE007F -> i += sizeOf(c)
            c == JOINER && codeAt(t, i + 1) > 0 -> i += 1 + sizeOf(codeAt(t, i + 1))
            else -> return i
        }
    }
}
