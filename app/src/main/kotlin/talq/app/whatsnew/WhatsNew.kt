package talq.app.whatsnew

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import talq.app.BuildConfig

private val Context.whatsNewDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "whats_new",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * "What's new", once after an update: this version's CHANGELOG.md section (put into the app's assets
 * as whats_new.md when it is built). Not after a first install, not twice. Main thread.
 */
class WhatsNew(context: Context, private val scope: CoroutineScope) {
    private val appContext = context.applicationContext
    private val store = appContext.whatsNewDataStore
    private val _text = MutableStateFlow<String?>(null)
    private val _known = MutableStateFlow(false)

    /** The changes to show now (Markdown), or null. */
    val text: StateFlow<String?> = _text.asStateFlow()

    /** Whether there is anything to show was decided. */
    val known: StateFlow<Boolean> = _known.asStateFlow()

    init {
        scope.launch {
            try {
                decide()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "what's new could not be decided", e)
            }
            _known.value = true
        }
    }

    private suspend fun decide() {
        val current = BuildConfig.VERSION_NAME
        val seen = store.data.first()[SEEN]
        if (seen == current) return
        // Nothing seen yet: a first install has nothing new to tell; an update from a version
        // without this screen has.
        if (seen == null && !updated()) {
            remember(current)
            return
        }
        val body = withContext(Dispatchers.IO) {
            runCatching { appContext.assets.open(ASSET).bufferedReader().use { it.readText() } }.getOrDefault("")
        }.trim()
        if (body.isEmpty()) remember(current) else _text.value = body
    }

    private fun updated(): Boolean = try {
        val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        info.lastUpdateTime > info.firstInstallTime
    } catch (e: Exception) {
        false
    }

    /** Read: not shown again for this version. */
    fun dismiss() {
        _text.value = null
        remember(BuildConfig.VERSION_NAME)
    }

    private fun remember(version: String) {
        scope.launch {
            try {
                store.edit { it[SEEN] = version }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "what's new could not be remembered", e)
            }
        }
    }

    private companion object {
        const val TAG = "WhatsNew"
        const val ASSET = "whats_new.md"
        val SEEN = stringPreferencesKey("seenVersion")
    }
}
