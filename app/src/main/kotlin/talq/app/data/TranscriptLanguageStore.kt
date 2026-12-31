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
 * The two languages picked last for "Transcribe again" in the account, which its menu offers first. A pick applies to
 * that one voice message only: a conversation can be in several languages, so nothing is kept per conversation and
 * every first Transcribe is Automatic (the server's own detection). Values are the server's own (`en`, `bg`, ...); one
 * the server no longer lists is left out of the menu. A small preferences file, keyed `server|user`, cleared at
 * sign-out. Main thread.
 */
class TranscriptLanguageStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("transcript_languages", Context.MODE_PRIVATE)

    init {
        // 0.16.0 kept a language per conversation ("chosen|..."): no longer read, so not kept either.
        val old = prefs.all.keys.filter { it.startsWith("chosen|") }
        if (old.isNotEmpty()) prefs.edit().apply { old.forEach { remove(it) } }.apply()
    }
    private val _version = MutableStateFlow(0)

    /** Goes up with every change. */
    val version: StateFlow<Int> = _version.asStateFlow()

    /**
     * The searchable list of languages asked for by a voice message, drawn by the activity rather than by the chat
     * row: the keyboard of its search field can push that row off the screen, which would close a list it drew.
     */
    val picking = MutableStateFlow<TranscriptLanguagePick?>(null)

    /** Up to two languages picked before in this account, the most recent first. */
    fun recent(account: String): List<String> =
        prefs.getString(recentKey(account), null)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    /** [language] was just picked for one message: it goes first in [recent]. Automatic (null) is always offered. */
    fun remember(account: String, language: String?) {
        if (account.isEmpty() || language == null) return
        prefs.edit().putString(recentKey(account), (listOf(language) + recent(account)).distinct().take(RECENT).joinToString("\n")).apply()
        _version.value++
    }

    /** Signing out of one of several accounts. */
    fun forget(account: String) {
        picking.value = null
        prefs.edit().remove(recentKey(account)).apply()
        _version.value++
    }

    /** Signing out: nothing of the account's choices stays. */
    fun clear() {
        picking.value = null
        prefs.edit().clear().apply()
        _version.value++
    }

    private fun recentKey(account: String) = "recent|$account"

    private companion object {
        const val RECENT = 2
    }
}
