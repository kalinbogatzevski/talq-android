package talq.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
        /** Until one is picked: the season's (Festive for Christmas, the owner's wish of 2026-12-06; Doodles again after it). */
        fun fromId(id: String?): ChatPattern = entries.firstOrNull { it.id == id } ?: Festive
    }
}

/**
 * How the app looks, on this device. Not tied to an account: signing out keeps it. Read
 * synchronously at start (a small preferences file) so the first frame already has the theme
 * (and whether the list shows folders). Still stored here per device, but with "Keep my settings in
 * sync" on, the theme and the chat background follow the account's settings file (talq.app.settingssync).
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

    private companion object {
        const val KEY_THEME = "theme"
        const val KEY_CHAT_PATTERN = "chat_pattern"
        const val KEY_SHOW_FOLDERS = "show_folders"
        const val KEY_LIST_WIDTH = "list_pane_width_dp"
        const val DEFAULT_LIST_WIDTH_DP = 360f
    }
}
