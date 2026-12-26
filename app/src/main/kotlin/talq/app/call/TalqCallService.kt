package talq.app.call

import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import talq.app.appContainer
import talq.core.call.CallState

/**
 * Keeps a call running with the screen off or in another app, and shows it in the notification
 * shade (CallStyle: the peer, the duration, Hang up; a tap opens the call screen).
 *
 * Foreground service types: phoneCall always, microphone once the permission is granted, camera
 * while the camera is on (Android lets a call keep the microphone and camera in the background
 * only through these). It is started from the visible call screen as a call starts, goes to the
 * foreground at once ("Connecting…"), then follows the call by itself and stops itself when the
 * call is over or the start came to nothing. Nobody else stops it: stopping a service before it
 * went to the foreground makes Android end the app.
 */
class TalqCallService : CallHolderService(CallNotifications.ONGOING_ID) {
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Always to the foreground first, whatever follows.
        val call = appContainer.calls.current.value?.takeIf { it.session.state.value !is CallState.Ended }
        val forScreen = intent?.action == ACTION_SCREEN
        if (forScreen) screen = call != null
        val shown = if (call != null) {
            foreground(CallNotifications.ongoing(this, call.title, call.session.camera.value, null), call.session.camera.value)
        } else {
            foreground(CallNotifications.connecting(this), camera = false)
        }
        if (forScreen) appContainer.calls.screenServiceReady(shown && TYPE_PROJECTION != 0 && types and TYPE_PROJECTION != 0)
        if (!shown) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (watching == null) watching = scope.launch { follow() }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val ACTION_SCREEN = "talq.call.SCREEN"

        /** After the user's consent to share the screen, from the visible call screen: adds the mediaProjection type. */
        fun startForScreen(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, TalqCallService::class.java).setAction(ACTION_SCREEN))
            } catch (e: Exception) {
                Log.w(TAG, "the call service did not take the screen (${e::class.simpleName})")
                context.appContainer.calls.screenServiceReady(false)
            }
        }

        /** From the visible call screen only (Android refuses a microphone service from the background). */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, TalqCallService::class.java))
            } catch (e: Exception) {
                Log.w(TAG, "the call service did not start (${e::class.simpleName})")
            }
        }
    }
}
