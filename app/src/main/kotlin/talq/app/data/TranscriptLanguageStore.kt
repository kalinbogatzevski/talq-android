package talq.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import talq.core.model.TranscriptKey
import talq.core.repo.TalkSession

/** A voice message whose "Other languages…" list is open (see [TranscriptLanguageStore.picking]). */
data class TranscriptLanguagePick(val session: TalkSession, val account: String, val key: TranscriptKey, val fileId: Long)

/**
 * The language voice messages are transcribed in, chosen per conversation on this phone (nothing stored = Automatic,
 * the server's own default), and the two languages picked last in any conversation of the account, which the
 * "Transcribe again" menu offers first. Values are the server's own (`en`, `bg`, ...); one the server no longer lists
 * is sent as Automatic. A small preferences file, keyed `server|user`, cleared at sign-out. Main thread.
 */
class TranscriptLanguageStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("transcript_languages", Context.MODE_PRIVATE)
    private val _version = MutableStateFlow(0)

    /** Goes up with every change. */
    val version: StateFlow<Int> = _version.asStateFlow()

    /**
     * The searchable list of languages asked for by a voice message, drawn by the activity rather than by the chat
     * row: the keyboard of its search field can push that row off the screen, which would close a list it drew.
     */
    val picking = MutableStateFlow<TranscriptLanguagePick?>(null)

    /** The language chosen for the conversation [token]; null = Automatic. */
    fun chosen(account: String, token: String): String? = prefs.getString(chosenKey(account, token), null)

    /** Up to two languages picked before in this account, the most recent first. */
    fun recent(account: String): List<String> =
        prefs.getString(recentKey(account), null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    /** [language] (null = Automatic) for every later transcription in [token]; a language also goes first in [recent]. */
    fun choose(account: String, token: String, language: String?) {
        if (account.isEmpty() || token.isEmpty()) return
        val edit = prefs.edit()
        if (language == null) {
            edit.remove(chosenKey(account, token))
        } else {
            edit.putString(chosenKey(account, token), language)
            edit.putString(recentKey(account), (listOf(language) + recent(account)).distinct().take(RECENT).joinToString("\n"))
        }
        edit.apply()
        _version.value++
    }

    /** Signing out: nothing of the account's choices stays. */
    fun clear() {
        picking.value = null
        prefs.edit().clear().apply()
        _version.value++
    }

    private fun chosenKey(account: String, token: String) = "chosen|$account|$token"

    private fun recentKey(account: String) = "recent|$account"

    private companion object {
        const val RECENT = 2
    }
}
