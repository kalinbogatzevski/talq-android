package talq.core.folders

/**
 * The icon of a folder in the strip beside the conversations' pictures: a line drawing in one colour, so it never looks
 * like a person's or a group's picture. Guessed from the folder's name, the same words as TalQ for desktop's
 * (core/FolderIcons.h), unless one is chosen. The choice stays on the device: the folders' file is a frozen format.
 */
enum class FolderIcon(val id: String, val label: String, internal val words: String) {
    Folder("folder", "Folder", ""),
    Work("work", "Work", "work office project job раб офис проект"),
    People("people", "People", "team people group staff friend колег екип хора прият"),
    Support("support", "Support", "support customer client help клиент поддръж"),
    Home("home", "Home", "home family house дом семей"),
    Heart("heart", "Heart", "love private личн"),
    Star("star", "Star", "fav important vip любим важн"),
    Globe("globe", "Network", "net noc isp internet web network мреж интернет"),
    Repair("repair", "Tools", "tech service install repair field техн монт серв"),
    Code("code", "Code", "dev code test software it програм разраб"),
    Shop("shop", "Shop", "shop sale store продаж магаз"),
    Card("card", "Payments", "financ bill money account invoice финанс счет плащ"),
    School("school", "School", "school study class училищ уч курс"),
    Travel("travel", "Travel", "travel trip flight пътув екскурз почив"),
    Sport("sport", "Sport", "sport hike run gym football спорт поход тренир футбол"),
    Music("music", "Music", "music song band музик"),
    Games("games", "Games", "game игр"),
    Flag("flag", "Flag", ""),
    Idea("idea", "Idea", "idea иде"),
    Calendar("calendar", "Calendar", "event meeting събит срещ"),
    ;

    companion object {
        fun fromId(id: String?): FolderIcon? = entries.firstOrNull { it.id == id }

        fun guess(folderName: String): FolderIcon {
            val have = folderName.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
            // A very short one only as the whole word: "it" is not the start of "Italy".
            return entries.firstOrNull { icon ->
                icon.words.split(' ').any { w -> w.isNotEmpty() && have.any { if (w.length <= 3) it == w else it.startsWith(w) } }
            } ?: Folder
        }
    }
}
