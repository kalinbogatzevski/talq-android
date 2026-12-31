package talq.app.lock

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.activity.ComponentActivity
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val Context.appLockDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "app_lock",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/** The relock times offered, in seconds; 0 = as soon as the app leaves the screen. */
val APP_LOCK_TIMEOUTS = listOf(0, 60, 300, 900)

/** One minute: a quick look at another app does not ask again. */
const val APP_LOCK_DEFAULT_TIMEOUT = 60

/**
 * The app lock: the phone's own lock (fingerprint, face, or the phone's PIN, pattern or password)
 * guards the app's screens. There is no separate app PIN. The screens that show the app's content
 * call [guard] when they come to the front; while [locked] that puts [LockActivity] over them, which
 * covers everything they show (their dialogs and sheets too) and takes the keys. Calls are not
 * guarded: the call screen never calls [guard], so a call rings and can be answered while the rest
 * of the app is locked.
 *
 * "Away" is the whole app off screen (ProcessLifecycleOwner), not one of its screens. A call in its small window
 * (picture-in-picture) over other apps keeps the process "on screen" without end: then the app is away while none of its
 * guarded screens shows ([callInWindow], [screenShown], [screenGone]). [locked] is true
 * while the lock is on and the app was away for at least [timeout] seconds, or since it started.
 * On this device for every account; signing out keeps it. A phone without a screen lock cannot be
 * locked: the setting is then ignored. Main thread.
 */
class AppLock(context: Context, private val scope: CoroutineScope) {
    private val appContext = context.applicationContext
    private val store = appContext.appLockDataStore
    private val _enabled = MutableStateFlow(false)
    private val _timeout = MutableStateFlow(APP_LOCK_DEFAULT_TIMEOUT)
    private val _known = MutableStateFlow(false)
    private val _locked = MutableStateFlow(false)
    private val _returns = MutableStateFlow(0)

    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()
    val timeout: StateFlow<Int> = _timeout.asStateFlow()

    /** The setting was read (or could not be). */
    val known: StateFlow<Boolean> = _known.asStateFlow()

    /** The app's screens are covered and wait for the phone's lock. */
    val locked: StateFlow<Boolean> = _locked.asStateFlow()

    private val _splashOver = MutableStateFlow(true)

    /** The opening animation is not on the screen (any more): the lock and the first questions come after it. */
    val splashOver: StateFlow<Boolean> = _splashOver.asStateFlow()

    fun splash(on: Boolean) {
        _splashOver.value = !on
    }

    /** Counts the app's returns to the screen while locked: the lock screen asks again by itself. */
    val returns: StateFlow<Int> = _returns.asStateFlow()

    private val _shareCancels = MutableStateFlow(0)

    /** Counts Backs on the lock screen over the share screen: the share screen closes (only it). */
    val shareCancels: StateFlow<Int> = _shareCancels.asStateFlow()

    fun cancelShare() {
        _shareCancels.value++
    }

    /** The lock was set or lifted before the setting was read: the read does not undo it. */
    private var decided = false

    /** When the app left the screen (elapsedRealtime); -1 while it is on screen. */
    private var leftAt = -1L

    /** A call shows in the small window; the guarded screens on screen; the app is away although the window shows. */
    private var callWindow = false
    private var screens = 0
    private var awayBehindCall = false

    fun callInWindow(on: Boolean) {
        callWindow = on
        noteAwayBehindCall()
    }

    /** The small window is the whole call screen again: the app is back, and judged as on any return. */
    fun callExpanded() {
        callWindow = false
        if (awayBehindCall) backOnScreen()
    }

    /** A screen that calls [guard] was started, or stopped. */
    fun screenShown() {
        screens++
    }

    fun screenGone() {
        if (screens > 0) screens--
        noteAwayBehindCall()
    }

    private fun noteAwayBehindCall() {
        if (!callWindow || screens > 0) return
        awayBehindCall = true
        leftScreen()
    }

    /** Prompts open now: there can be two lock screens (TalQ's own, and one over the share screen). */
    private var promptsOpen = 0

    /**
     * A prompt is up. The screens it brings (the phone's PIN entry) are not the app leaving the
     * screen, and coming back from them must not lock it again.
     */
    val prompting: Boolean get() = promptsOpen > 0

    /** Bumped by every unlock: a prompt opened before it no longer counts when it closes. */
    private var round = 0

    /** A prompt opens; returns the round to hand to [promptClosed]. */
    fun promptOpened(): Int {
        promptsOpen++
        return round
    }

    fun promptClosed(openedIn: Int) {
        if (openedIn == round && promptsOpen > 0) promptsOpen--
    }

    init {
        scope.launch {
            val read = try {
                store.data.first()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "the app lock setting could not be read", e)
                emptyPreferences()
            }
            _enabled.value = read[ENABLED] ?: false
            _timeout.value = read[TIMEOUT]?.takeIf { it in APP_LOCK_TIMEOUTS } ?: APP_LOCK_DEFAULT_TIMEOUT
            if (!decided) _locked.value = _enabled.value && canLock()
            _known.value = true
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = backOnScreen()
            override fun onStop(owner: LifecycleOwner) = leftScreen()
        })
    }

    /**
     * Called by a screen that shows the app's content when it comes to the front: puts the lock screen
     * over it while locked (once the setting is read). [share]: the share screen, whose Back on the
     * lock screen cancels the share.
     */
    fun guard(activity: ComponentActivity, share: Boolean = false) {
        // The process never left the screen, so nothing else has judged this return. From the call straight into TalQ
        // (Back on the call screen) is no absence, whatever the time set.
        if (awayBehindCall) {
            if (leftAt >= 0 && SystemClock.elapsedRealtime() - leftAt >= SWITCH_MILLIS) backOnScreen() else leftAt = -1L
            awayBehindCall = false
        }
        activity.lifecycleScope.launch {
            known.first { it }
            // Only on the start it belongs to, and never long: not every start shows the animation. Later returns wait for nothing.
            if (_locked.value && withTimeoutOrNull(SPLASH_MILLIS) { splashOver.first { it } } == null) splash(false)
            if (!_locked.value || activity.isFinishing) return@launch
            // STARTED, not RESUMED: called from onResume, the lifecycle reaches RESUMED only after it returns.
            if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
            activity.startActivity(
                Intent(activity, LockActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                    .putExtra(LockActivity.EXTRA_SHARE, share),
            )
        }
    }

    /** The phone has a screen lock to ask for. */
    fun canLock(): Boolean = appContext.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** The app went off screen. Always counted: an open prompt must never keep the app from locking. */
    fun leftScreen() {
        // Away already, behind a call: since then.
        if (leftAt < 0) leftAt = SystemClock.elapsedRealtime()
    }

    /**
     * The app is back on screen: locks when it was away long enough. A prompt only opens while the app is
     * locked, so its own screens (the phone's PIN entry) cannot unlock anything; while one is open the
     * return is just not counted as one that asks again by itself.
     */
    fun backOnScreen() {
        val since = leftAt
        judgeReturn(since)
        // The phone woke up with only the call's small window to show: still away, since the same moment.
        val stillAway = callWindow && screens == 0
        awayBehindCall = stillAway
        leftAt = if (!stillAway) -1L else if (since >= 0) since else SystemClock.elapsedRealtime()
    }

    private fun judgeReturn(since: Long) {
        if (!_known.value) return
        if (!_enabled.value || !canLock()) {
            _locked.value = false
            return
        }
        if (since >= 0 && SystemClock.elapsedRealtime() - since >= _timeout.value * 1000L) _locked.value = true
        if (_locked.value && !prompting) _returns.value++
    }

    /** The phone's lock was passed. Prompts still open elsewhere (another lock screen) no longer count. */
    fun unlocked() {
        decided = true
        _locked.value = false
        leftAt = -1L
        promptsOpen = 0
        round++
    }

    fun setEnabled(on: Boolean) {
        decided = true
        _enabled.value = on
        if (!on) _locked.value = false
        write { it[ENABLED] = on }
    }

    fun setTimeout(seconds: Int) {
        if (seconds !in APP_LOCK_TIMEOUTS) return
        _timeout.value = seconds
        write { it[TIMEOUT] = seconds }
    }

    private fun write(change: (androidx.datastore.preferences.core.MutablePreferences) -> Unit) {
        scope.launch {
            try {
                store.edit { change(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "the app lock setting could not be written", e)
            }
        }
    }

    private companion object {
        const val TAG = "AppLock"

        /** One screen of the app giving way to another takes less (ProcessLifecycleOwner waits as long). */
        const val SWITCH_MILLIS = 700L
        const val SPLASH_MILLIS = 2_500L
        val ENABLED = booleanPreferencesKey("enabled")
        val TIMEOUT = intPreferencesKey("timeoutSeconds")
    }
}

/** How [seconds] reads in Settings. */
fun appLockTimeoutLabel(seconds: Int): String = when (seconds) {
    0 -> "Immediately"
    60 -> "After 1 minute"
    else -> "After ${seconds / 60} minutes"
}
