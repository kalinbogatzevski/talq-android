package talq.app.files

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Local, per-account listen marks. Older history starts as played when this feature first runs. */
class PlayedVoiceStore(context: Context, private val clearVoiceCache: () -> Unit) {
    private val prefs = context.applicationContext.getSharedPreferences("played_voice", Context.MODE_PRIVATE)
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version.asStateFlow()

    fun begin(account: String) {
        if (prefs.contains("cutoff:$account")) return
        prefs.edit().putLong("cutoff:$account", System.currentTimeMillis() / 1000).apply()
        _version.value++
    }

    fun unplayed(account: String, messageId: Long, timestamp: Long): Boolean {
        val cutoff = prefs.getLong("cutoff:$account", Long.MAX_VALUE)
        return timestamp > cutoff && !prefs.getStringSet("heard:$account", emptySet()).orEmpty().contains(messageId.toString())
    }

    fun mark(account: String, messageId: Long) {
        val key = "heard:$account"
        prefs.edit().putStringSet(key, prefs.getStringSet(key, emptySet()).orEmpty() + messageId.toString()).apply()
        _version.value++
    }

    /** Signing out of one of several accounts. */
    fun forget(account: String) {
        prefs.edit().remove("cutoff:$account").remove("heard:$account").apply()
        _version.value++
        clearVoiceCache()
    }

    fun clear() {
        prefs.edit().clear().apply()
        _version.value++
        clearVoiceCache()
    }
}
