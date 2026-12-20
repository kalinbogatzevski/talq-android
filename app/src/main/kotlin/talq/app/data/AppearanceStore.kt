package talq.app.data

import java.time.LocalDate
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs
import kotlin.math.roundToInt
import talq.core.folders.FolderIcon
import talq.core.model.ListMode
import talq.core.model.TopicView

/** The themes, as on desktop TalQ, plus following the phone's own light/dark setting. */
enum class ThemeChoice(val id: String, val label: String, val description: String) {
    System("system", "Follow phone", "Vivid when the phone is dark, Paper when it is light"),
    Ember("ember", "Ember", "Dark, deep and quiet"),
    Warm("warm", "Warm", "Dark, soft and warm"),
    Vivid("vivid", "Vivid", "Dark, bright accent"),
    Paper("paper", "Paper", "Light"),
    ;

    companion object {
        fun fromId(id: String?): ThemeChoice = entries.firstOrNull { it.id == id } ?: System
    }
}

/** The pattern behind a conversation's messages (ui/chat/ChatWallpaper.kt draws it). Plain = none. */
enum class ChatPattern(val id: String, val label: String, val description: String) {
    Festive("festive", "Festive", "Trees, gifts, snowflakes and candy canes"),
    Doodles("doodles", "Doodles", "Chats, headphones, cameras and hearts"),
    Nature("nature", "Nature", "Leaves, flowers, clouds and butterflies"),
    Shapes("shapes", "Shapes", "Spirals, rings, dots and squiggles"),
    Plain("plain", "Plain", "No pattern"),
    ;

    companion object {
        /** [id]'s pattern; until one is picked, the season's ([seasonal]). A picked pattern never changes by itself. */
        fun fromId(id: String?, today: LocalDate = LocalDate.now()): ChatPattern =
            entries.firstOrNull { it.id == id } ?: seasonal(today)

        /**
         * The default by the date: Festive from 1 December to 6 January (Christmas, New Year, Epiphany), Doodles
         * the rest of the year. Read when the app starts, so the change shows at the first start after the date.
         */
        fun seasonal(today: LocalDate): ChatPattern =
            if (today.monthValue == 12 || (today.monthValue == 1 && today.dayOfMonth <= 6)) Festive else Doodles
    }
}

/**
 * "Interface size": how much larger or smaller the whole app is drawn (text, icons and cards together), as a
 * factor. The steps, and the way they read ("125 %"), are TalQ for desktop's, so the same figure means the
 * same on both. Only these exact steps are ever stored or applied.
 */
object InterfaceScale {
    /** The sizes on offer, smallest first. */
    val steps: List<Float> = listOf(0.8f, 0.9f, 1.0f, 1.1f, 1.25f, 1.5f, 1.75f, 2.0f)

    /** 100 %: what the app is until a size is picked. */
    const val DEFAULT = 1.0f

    /**
     * The step closest to [scale]: a stored value that is no step (a damaged file, a later version's) is
     * pulled onto one. Everything below works from this, so a step is never judged by comparing floats.
     */
    fun nearest(scale: Float): Float {
        if (scale.isNaN()) return DEFAULT
        return steps.minByOrNull { abs(it - scale) } ?: DEFAULT
    }

    /** The step after [from], or [from]'s own step at the largest. */
    fun larger(from: Float): Float = steps[(indexOf(from) + 1).coerceAtMost(steps.lastIndex)]

    /** The step before [from], or [from]'s own step at the smallest. */
    fun smaller(from: Float): Float = steps[(indexOf(from) - 1).coerceAtLeast(0)]

    /** "125 %": how a step reads in the list and on the settings row. */
    fun label(scale: Float): String = "${(nearest(scale) * 100).roundToInt()} %"

    private fun indexOf(scale: Float): Int = steps.indexOf(nearest(scale))
}

/**
 * How the app looks, on this device. Not tied to an account: signing out keeps it. Read
 * synchronously at start (a small preferences file) so the first frame already has the theme
 * (and whether the list shows folders). Still stored here per device, but with "Keep my settings in
 * sync" on, the theme and the chat background follow the account's settings file (talq.app.settingssync).
 * The interface size is the exception: it follows the phone's screen and stays on this phone.
 */
class AppearanceStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    private val _theme = MutableStateFlow(ThemeChoice.fromId(prefs.getString(KEY_THEME, null)))
    val theme: StateFlow<ThemeChoice> = _theme.asStateFlow()

    private val _picked = MutableStateFlow(prefs.getString(KEY_THEME, null)?.let(ThemeChoice::fromId))

    /**
     * The theme the person picked, or null while they never did: then an organisation's default theme
     * applies (organisation mode), else following the phone. Never written for them.
     */
    val picked: StateFlow<ThemeChoice?> = _picked.asStateFlow()

    fun setTheme(choice: ThemeChoice) {
        _theme.value = choice
        _picked.value = choice
        prefs.edit().putString(KEY_THEME, choice.id).apply()
    }

    /** Width of the conversation list beside an open conversation (tablets, wide windows), in dp. */
    val listPaneWidthDp: Float
        get() = prefs.getFloat(KEY_LIST_WIDTH, DEFAULT_LIST_WIDTH_DP)

    fun setListPaneWidthDp(dp: Float) {
        prefs.edit().putFloat(KEY_LIST_WIDTH, dp).apply()
    }

    private val _showFolders = MutableStateFlow(prefs.getBoolean(KEY_SHOW_FOLDERS, false))

    /**
     * "Show folders": the conversation list is drawn in its folders. On this device for every
     * account, never synced (another device of the user may show its list flat). Creating the first
     * folder turns it on.
     */
    val showFolders: StateFlow<Boolean> = _showFolders.asStateFlow()

    fun setShowFolders(on: Boolean) {
        if (_showFolders.value == on) return
        _showFolders.value = on
        prefs.edit().putBoolean(KEY_SHOW_FOLDERS, on).apply()
    }

    private val _chatPattern = MutableStateFlow(ChatPattern.fromId(prefs.getString(KEY_CHAT_PATTERN, null)))

    /** The pattern behind the messages of a conversation; [ChatPattern.fromId]'s default until one is picked. */
    val chatPattern: StateFlow<ChatPattern> = _chatPattern.asStateFlow()

    /**
     * The pattern as stored, or null while none was ever picked (the season's default shows then). For
     * settings sync, where a default is nobody's choice and is never sent.
     */
    val storedChatPattern: ChatPattern?
        get() = prefs.getString(KEY_CHAT_PATTERN, null)?.let(ChatPattern::fromId)

    fun setChatPattern(pattern: ChatPattern) {
        // Stored BEFORE the flow changes: settings sync's collector runs on Main.immediate, inside this
        // call, and reads [storedChatPattern] from the prefs. Emitted first, it read the old pattern, took
        // the change for "back to the agreed value" and never scheduled the upload (found on a device).
        prefs.edit().putString(KEY_CHAT_PATTERN, pattern.id).apply()
        _chatPattern.value = pattern
    }

    private val _interfaceScale = MutableStateFlow(InterfaceScale.nearest(prefs.getFloat(KEY_INTERFACE_SCALE, InterfaceScale.DEFAULT)))

    /**
     * "Interface size", as one of [InterfaceScale.steps] (TalqAppTheme applies it to every screen as soon
     * as it changes). On this device only: it suits this phone's screen, so it is never synced (settings
     * sync does not list it) and signing out keeps it.
     */
    val interfaceScale: StateFlow<Float> = _interfaceScale.asStateFlow()

    /** Takes the step closest to [scale]. */
    fun setInterfaceScale(scale: Float) {
        val step = InterfaceScale.nearest(scale)
        if (_interfaceScale.value == step) return
        prefs.edit().putFloat(KEY_INTERFACE_SCALE, step).apply()
        _interfaceScale.value = step
    }

    /** One step larger (Ctrl+= on a keyboard); nothing past the largest. */
    fun zoomIn() = setInterfaceScale(InterfaceScale.larger(_interfaceScale.value))

    /** One step smaller (Ctrl+-); nothing past the smallest. */
    fun zoomOut() = setInterfaceScale(InterfaceScale.smaller(_interfaceScale.value))

    /** Back to 100 % (Ctrl+0). */
    fun zoomReset() = setInterfaceScale(InterfaceScale.DEFAULT)

    /** As stored, or null while never picked (settings sync sends no default). */
    val storedListMode: ListMode? get() = ListMode.fromId(prefs.getString(KEY_LIST_MODE, null))
    val storedTopicView: TopicView? get() = TopicView.fromId(prefs.getString(KEY_TOPIC_VIEW, null))

    private val _listMode = MutableStateFlow(storedListMode ?: ListMode.WithTopics)

    /** The conversation list beside an open conversation: whole, or icons and counters (tablets, wide windows). */
    val listMode: StateFlow<ListMode> = _listMode.asStateFlow()

    // These store first, then show: settings sync reads what is stored from inside the collector.
    fun setListMode(mode: ListMode) {
        prefs.edit().putString(KEY_LIST_MODE, mode.id).remove(KEY_PINNED_FROM_TOPICS).apply()
        _listMode.value = mode
    }

    /** The pin: the list stays whole beside every conversation until it is made icons again. */
    fun pinList() {
        val followed = _listMode.value == ListMode.WithTopics
        setListMode(ListMode.Full)
        if (followed) prefs.edit().putBoolean(KEY_PINNED_FROM_TOPICS, true).apply()
    }

    /** The end of that: the list goes on as before the pin. */
    fun unpinList() = setListMode(if (prefs.getBoolean(KEY_PINNED_FROM_TOPICS, false)) ListMode.WithTopics else ListMode.Icons)

    private val _shownFolder = MutableStateFlow(prefs.getString(KEY_SHOWN_FOLDER, null) ?: ALL_FOLDERS)

    /** Whose conversations stand beside the folders' strip: a folder's id, empty for "Other", or [ALL_FOLDERS]. */
    val shownFolder: StateFlow<String> = _shownFolder.asStateFlow()

    fun setShownFolder(id: String) {
        prefs.edit().putString(KEY_SHOWN_FOLDER, id).apply()
        _shownFolder.value = id
    }

    private val _folderIcons = MutableStateFlow(
        prefs.all.entries.filter { it.key.startsWith(KEY_FOLDER_ICON) }
            .mapNotNull { e -> FolderIcon.fromId(e.value as? String)?.let { e.key.removePrefix(KEY_FOLDER_ICON) to it } }.toMap(),
    )

    /** Folder id -> the icon chosen for it; without one it is guessed from the name. On this device only. */
    val folderIcons: StateFlow<Map<String, FolderIcon>> = _folderIcons.asStateFlow()

    fun setFolderIcon(id: String, icon: FolderIcon) {
        prefs.edit().putString(KEY_FOLDER_ICON + id, icon.id).apply()
        _folderIcons.value += id to icon
    }

    private val _topicView = MutableStateFlow(storedTopicView ?: TopicView.Column)

    /** Where topics are shown, for every conversation without a choice of its own ([topicViews]). */
    val topicView: StateFlow<TopicView> = _topicView.asStateFlow()

    fun setTopicView(view: TopicView) {
        prefs.edit().putString(KEY_TOPIC_VIEW, view.id).apply()
        _topicView.value = view
    }

    private val _topicViews = MutableStateFlow(
        prefs.all.entries.filter { it.key.startsWith(KEY_TOPIC_VIEW_FOR) }
            .mapNotNull { e -> TopicView.fromId(e.value as? String)?.let { e.key.removePrefix(KEY_TOPIC_VIEW_FOR) to it } }.toMap(),
    )

    /** Conversation token -> its own choice. On this device only, never synced. */
    val topicViews: StateFlow<Map<String, TopicView>> = _topicViews.asStateFlow()

    /** The same as the choice for all is no choice of its own: the conversation then follows when that one changes. */
    fun setTopicViewFor(token: String, view: TopicView) {
        val own = view != _topicView.value
        prefs.edit().apply { if (own) putString(KEY_TOPIC_VIEW_FOR + token, view.id) else remove(KEY_TOPIC_VIEW_FOR + token) }.apply()
        _topicViews.value = if (own) _topicViews.value + (token to view) else _topicViews.value - token
    }

    companion object {
        /** No folder's id: those are letters and digits. */
        const val ALL_FOLDERS = "*"
        private const val KEY_PINNED_FROM_TOPICS = "list_pinned_from_topics"
        private const val KEY_SHOWN_FOLDER = "shown_folder"
        private const val KEY_FOLDER_ICON = "folder_icon_"
        private const val KEY_LIST_MODE = "list_mode"
        private const val KEY_TOPIC_VIEW = "topic_view"
        private const val KEY_TOPIC_VIEW_FOR = "topic_view_for_"
        private const val KEY_THEME = "theme"
        private const val KEY_INTERFACE_SCALE = "interface_scale"
        private const val KEY_CHAT_PATTERN = "chat_pattern"
        private const val KEY_SHOW_FOLDERS = "show_folders"
        private const val KEY_LIST_WIDTH = "list_pane_width_dp"
        private const val DEFAULT_LIST_WIDTH_DP = 360f
    }
}
