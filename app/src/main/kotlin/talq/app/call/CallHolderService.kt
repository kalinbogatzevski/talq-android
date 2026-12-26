package talq.app.call

import android.Manifest
import android.app.Notification
import android.app.Service
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import talq.app.appContainer
import talq.core.call.CallState

/**
 * What the two call services share: showing the running call as the foreground service's notification with the types
 * Android allows ([foreground]), and following the call until it is over ([follow]).
 */
abstract class CallHolderService(private val noteId: Int) : Service() {
    protected val scope = MainScope()
    protected var types = 0

    /** A screen share was asked for (and the call's screen is shared): the mediaProjection type is wanted. */
    protected var screen = false

    @OptIn(ExperimentalCoroutinesApi::class)
    protected suspend fun follow() {
        val calls = appContainer.calls
        combine(calls.current, calls.starting) { call, starting -> call to starting }.collectLatest { (call, starting) ->
            // An ended call (its end screen still showing) counts as none: a new start may be under way.
            if (call == null || call.session.state.value is CallState.Ended) {
                // Nothing to show once no start is under way any more.
                if (!starting) stopSelf()
                return@collectLatest
            }
            combine(
                call.session.state.map { (it as? CallState.Active)?.since to (it is CallState.Ended) },
                call.session.camera,
                call.session.sharingScreen,
            ) { (since, ended), camera, sharing -> listOf(since, ended, camera, sharing) }
                .distinctUntilChanged()
                .collect { (since, ended, camera, sharing) ->
                    // The type goes again once the share ended (and no new one is on its way).
                    if (sharing == false && !calls.screenPending) screen = false
                    if (ended == true) {
                        if (!calls.starting.value) stopSelf()
                    } else {
                        foreground(CallNotifications.ongoing(this, call.title, camera == true, since as Long?), camera == true)
                    }
                }
        }
    }

    /** startForeground with the types the permissions allow; at least phoneCall. */
    protected fun foreground(notification: Notification, camera: Boolean): Boolean {
        CallNotifications.ensureChannels(this)
        var wanted = TYPE_PHONE_CALL
        if (granted(Manifest.permission.RECORD_AUDIO)) wanted = wanted or TYPE_MICROPHONE
        if (camera && granted(Manifest.permission.CAMERA)) wanted = wanted or TYPE_CAMERA
        if (screen) wanted = wanted or TYPE_PROJECTION
        for (t in listOf(wanted, types, TYPE_PHONE_CALL).distinct()) {
            if (t == 0 && TYPE_PHONE_CALL != 0) continue
            try {
                ServiceCompat.startForeground(this, noteId, notification, t)
                types = t
                return true
            } catch (e: Exception) {
                // Adding a type from the background (or a revoked permission) is refused: fall
                // back to what was granted before, then to phoneCall alone.
                Log.w(TAG, "foreground service types $t refused (${e::class.simpleName})")
            }
        }
        return false
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    protected companion object {
        const val TAG = "TalqCall"
        val TYPE_PHONE_CALL = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_PHONE_CALL else 0
        val TYPE_MICROPHONE = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val TYPE_CAMERA = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
        val TYPE_PROJECTION = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
    }
}
