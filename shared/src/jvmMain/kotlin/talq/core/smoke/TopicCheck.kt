package talq.core.smoke

import kotlin.system.exitProcess
import talq.core.model.ListMode
import talq.core.model.PaneLayout
import talq.core.model.heldOrder
import talq.core.model.PaneWidths
import talq.core.model.paneLayout
import talq.core.folders.FolderIcon
import talq.core.model.splitTopicTitle

/** The topic views' rules (model/TopicLayout.kt), offline. */
object TopicCheck {
    private var failed = 0

    private fun <T> same(what: String, want: T, got: T) {
        if (want != got) {
            failed++
            println("FAIL  $what: wanted $want, got $got")
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        fun title(s: String) = splitTopicTitle(s).let { it.icon to it.name }
        same("emoji", "🚗" to "Cars", title("🚗 Cars"))
        same("no space", "🚗" to "Cars", title("🚗Cars"))
        same("plain", "" to "Cars 🚗", title("Cars 🚗"))
        same("only an emoji", "🚗" to "🚗", title(" 🚗 "))
        same("flag", "🇧🇬" to "Sofia", title("🇧🇬 Sofia"))
        same("half a flag", "" to "🇧 x", title("🇧 x"))
        same("family", "👨‍👩‍👧" to "Home", title("👨‍👩‍👧 Home"))
        same("skin", "👍🏽" to "Done", title("👍🏽 Done"))
        same("picture form", "\u2764\uFE0F" to "Us", title("\u2764\uFE0F Us"))
        same("text form", "" to "\u2611\uFE0E Tasks", title("\u2611\uFE0E Tasks"))
        same("parking", "\uD83C\uDD7F\uFE0F" to "Parking", title("\uD83C\uDD7F\uFE0F Parking"))
        same("digit", "" to "1\uFE0F First", title("1\uFE0F First"))
        same("empty", "" to "", title("  "))

        fun at(w: Float, mode: ListMode, hand: Boolean?, topics: Boolean, keep: Boolean = false) = paneLayout(w, 360f, mode, hand, topics, keep)
        same("topics, upright tablet", PaneLayout(true, true), at(777f, ListMode.WithTopics, null, true))
        same("no topics", PaneLayout(false, false), at(777f, ListMode.WithTopics, null, false))
        same("list brought back, upright", PaneLayout(false, false), at(777f, ListMode.WithTopics, false, true))
        same("list brought back, sideways", PaneLayout(false, true), at(1164f, ListMode.WithTopics, false, true))
        same("narrow window", PaneLayout(false, false), at(600f, ListMode.WithTopics, null, true))
        same("whole list, sideways", PaneLayout(false, true), at(1164f, ListMode.Full, null, true))
        same("whole list, upright", PaneLayout(false, false), at(777f, ListMode.Full, null, true))
        same("icons", PaneLayout(true, false), at(777f, ListMode.Icons, null, false))
        same("icons, by hand", PaneLayout(false, false), at(777f, ListMode.Icons, false, true))
        same("searching", PaneLayout(false, false), at(777f, ListMode.Icons, null, true, keep = true))

        val railWithFolders = PaneWidths.RAIL + PaneWidths.STRIP
        same("folders and topics, upright tablet", true to PaneLayout(true, true),
            PaneWidths.stripFits(777f) to paneLayout(777f, 360f, ListMode.WithTopics, null, true, railWidth = railWithFolders))
        same("no room for the folders", false, PaneWidths.stripFits(700f))

        same("folder icon", FolderIcon.Support, FolderIcon.guess("Customers"))
        same("folder icon, Bulgarian", FolderIcon.Work, FolderIcon.guess("Офис Пловдив"))
        same("folder icon, whole short word", FolderIcon.Folder, FolderIcon.guess("Italy"))
        same("folder icon, short word", FolderIcon.Code, FolderIcon.guess("The IT"))

        same("held", listOf(1, 3, 4), heldOrder(listOf(1, 2, 3), listOf(4, 3, 1), true))
        same("not held", listOf(4, 3, 1), heldOrder(listOf(1, 2, 3), listOf(4, 3, 1), false))
        if (failed > 0) exitProcess(1)
        println("Topic views: all checks passed.")
    }
}
