package talq.app

import android.animation.ValueAnimator
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import talq.app.ui.about.OpeningScreen
import talq.app.whatsnew.WhatsNewScreen
import talq.app.nav.DeepLink
import talq.app.push.TalqNotifications
import talq.app.net.NetLink
import talq.app.nav.TalqRoot
import talq.app.theme.ThemedSystemBars
import talq.app.theme.TalqTheme
import talq.app.theme.TalqAppTheme
import talq.app.ui.message.TranscriptLanguageSheetHost

class MainActivity : ComponentActivity() {
    /**
     * What an Esc does that nothing on screen took, while it must not become Back (a conversation is
     * open beside the list, see TalqNavHost). Null: Android makes Back of it, as ever.
     */
    var onEscape: (() -> Unit)? = null
    private var escapeTaken = false

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && !appContainer.appLock.locked.value) {
            // Held down: the first press decided.
            if (escapeTaken && event.repeatCount > 0) return true
            val escape = onEscape
            if (escape != null && event.hasNoModifiers()) {
                escapeTaken = true
                if (event.repeatCount == 0) escape()
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_ESCAPE && escapeTaken) {
            escapeTaken = false
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /** The key of an "Interface size" shortcut taken on its way down, so that its release is taken too; 0 = none. */
    private var zoomKeyTaken = KeyEvent.KEYCODE_UNKNOWN

    /**
     * "Interface size" from a keyboard, as on TalQ for desktop: Ctrl+= (also Ctrl+Plus and the keypad's +) one step
     * larger, Ctrl+- one step smaller, Ctrl+0 back to 100 %. Taken here, ahead of every view, so a text field with the
     * cursor in it (the message box) never gets to type them; a held key steps once. With a dialog or sheet in front
     * its window gets the keys, not this one, and nothing happens.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                val zoom = if (appContainer.appLock.locked.value) null else zoomKeyOf(event)
                if (zoom != null) {
                    zoomKeyTaken = event.keyCode
                    if (event.repeatCount == 0) {
                        val appearance = appContainer.appearance
                        when (zoom) {
                            ZoomKey.Larger -> appearance.zoomIn()
                            ZoomKey.Smaller -> appearance.zoomOut()
                            ZoomKey.Reset -> appearance.zoomReset()
                        }
                    }
                    return true
                }
            }
            KeyEvent.ACTION_UP -> if (zoomKeyTaken != KeyEvent.KEYCODE_UNKNOWN && zoomKeyTaken == event.keyCode) {
                zoomKeyTaken = KeyEvent.KEYCODE_UNKNOWN
                return true
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Only a fresh start carries a new deep link; a rotation would replay the old one.
        if (savedInstanceState == null) {
            handleDeepLink(intent)
            if (intent?.action == Intent.ACTION_MAIN) appContainer.opening.opened()
        }
        appContainer.showSaved()
        letTheMarkFinish(firstStart = savedInstanceState == null)
        setContent {
            TalqAppTheme(appContainer) {
                ThemedSystemBars(this, TalqTheme.colors.isLight)
                // While locked the lock screen (LockActivity) is over this one; this plain cover only keeps
                // the screens out of sight for the moment before it is. Read without the lifecycle, so it
                // is current on the first frame back.
                val locked by appContainer.appLock.locked.collectAsState()
                // "What's new" after an update: over the app, under its lock.
                val whatsNew by appContainer.whatsNew.text.collectAsStateWithLifecycle()
                val covered = locked || whatsNew != null
                val focus = LocalFocusManager.current
                LaunchedEffect(covered) { if (covered) focus.clearFocus() }
                Box(Modifier.fillMaxSize()) {
                    Box(if (covered) Modifier.fillMaxSize().clearAndSetSemantics { } else Modifier.fillMaxSize()) {
                        TalqRoot(appContainer)
                    }
                    // A voice message's list of transcription languages: here, so a chat row scrolled away keeps it open.
                    if (!covered) TranscriptLanguageSheetHost()
                    OpeningScreen(appContainer.opening, covered)
                    whatsNew?.let { if (!locked) WhatsNewScreen(it, onDone = appContainer.whatsNew::dismiss) }
                    if (locked) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(TalqTheme.colors.bgPrimary)
                                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
                        )
                    }
                }
            }
        }
        // With the lock on, the recent apps screen shows no picture of the app (Android 13 and later).
        lifecycleScope.launch {
            appContainer.appLock.enabled.collect { on ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(!on)
            }
        }
        holdFirstFrame()
    }

    /**
     * The first frame is the list, not a screen that gives way to it: it waits for what the phone itself keeps
     * (the account, the saved list, its order), which is read while the screen is made, so there is hardly
     * anything left to wait for. Never for the network, and never long; Android's start picture stays meanwhile.
     */
    private fun holdFirstFrame() {
        // The app lock's setting too: no frame of the list before the lock that covers it.
        val lockKnown = appContainer.appLock.known
        val newsKnown = appContainer.whatsNew.known
        if (appContainer.startKnown && lockKnown.value && newsKnown.value) return
        val content = findViewById<View>(android.R.id.content)
        val from = SystemClock.uptimeMillis()
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                val ready = appContainer.startKnown && lockKnown.value && newsKnown.value
                if (!ready && SystemClock.uptimeMillis() - from < FIRST_FRAME_MILLIS) return false
                content.viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
        })
    }

    /**
     * Android drops its start picture at the app's first frame, which would cut the animation off half drawn. It stays for
     * what is left of it and a moment more, while the app loads behind it, then goes at once (the mark is on a surface of
     * its own that ignores a fade). The app lock waits for it.
     */
    private fun letTheMarkFinish(firstStart: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val lock = appContainer.appLock
        if (firstStart) lock.splash(true)
        splashScreen.setOnExitAnimationListener { view ->
            val end = view.iconAnimationStart?.let { start -> view.iconAnimationDuration?.let(start::plus) }
            val left = end?.let { Duration.between(Instant.now(), it).toMillis() }?.coerceIn(0L, SPLASH_MOST_MILLIS)
            // Animations are off on this phone: the mark stands there finished.
            val wait = if (left == null || !ValueAnimator.areAnimatorsEnabled()) 0L else left + SPLASH_HOLD_MILLIS
            view.postDelayed({
                view.remove()
                lock.splash(false)
            }, wait)
        }
    }

    override fun onStop() {
        super.onStop()
        // Left under its animation: the lock never waits for that on the way back.
        appContainer.appLock.splash(false)
        appContainer.appLock.screenGone()
    }

    override fun onStart() {
        super.onStart()
        appContainer.appLock.screenShown()
        // A start in the background (a push) may have found no network. Now that the app is in
        // front, try again instead of leaving the user on the "can't reach the server" screen.
        appContainer.restoreIfUnreachable()
        // Organisation mode: the brand file again when it is due (every few days, in front, online).
        appContainer.scope.launch {
            appContainer.organisation.refreshIfDue(online = appContainer.network.link.value == NetLink.Usable)
        }
    }

    override fun onResume() {
        super.onResume()
        // Locked (away long enough, or since the start): the lock screen goes over this one.
        appContainer.appLock.guard(this)
        // Back from Android's page for one chat's notifications ("Chat sound"), or from anywhere else, also after the
        // process died meanwhile: a copy of an alert made for that page that nobody changed goes again. Marked here, not
        // in the background: the sweep may run after a tap on "Chat sound" in this resume, and must spare that chat.
        appContainer.sounds.resumed()
        appContainer.scope.launch(Dispatchers.IO) { appContainer.sounds.dropUnchangedChatChannels() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    /** Hands a notification tap to the nav host (see [DeepLink]); ordinary launches carry none. */
    private fun handleDeepLink(intent: Intent?) {
        if (intent == null) return
        // Reopened from the recents list: the intent is the old one, don't jump again.
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
        TalqNotifications.tapped(this, intent)
        // Organisation mode's link: it only offers a code, for the screen in front
        // to look up and show as a card. Kept nowhere else; never logged.
        val data = intent.data
        if (intent.action == Intent.ACTION_VIEW && data?.scheme == "talq" && data.host == "organisation") {
            val code = intent.getStringExtra(EXTRA_ORG_CODE) ?: data.getQueryParameter("code")
            if (!code.isNullOrBlank()) appContainer.organisation.pendingCode.value = code.take(40)
            return
        }
        DeepLink.fromIntent(this, intent)?.let { link ->
            // Of another account: that one comes on the screen, and the conversation opens once it is there.
            val slot = link.slot
            val why = if (slot == null) null else appContainer.changeTo(slot)
            if (why == null) appContainer.pendingDeepLink.value = link
            else Toast.makeText(this, why, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        /**
         * The invite code in a `talq://organisation` intent from another app (the transfer version):
         * an extra, not the address, so it stays out of anything that prints intents' addresses.
         */
        const val EXTRA_ORG_CODE = "talq.organisation.code"

        private const val FIRST_FRAME_MILLIS = 300L
        private const val SPLASH_MOST_MILLIS = 1_000L
        private const val SPLASH_HOLD_MILLIS = 300L
    }
}

private enum class ZoomKey { Larger, Smaller, Reset }

/**
 * The "Interface size" shortcut [event] presses, or null. Ctrl is needed; Shift may be there (the plus sign is Shift
 * and the equals key on many layouts); with Alt or the Meta (Windows) key it is some other shortcut.
 */
private fun zoomKeyOf(event: KeyEvent): ZoomKey? {
    if (!event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return null
    return when (event.keyCode) {
        KeyEvent.KEYCODE_EQUALS, KeyEvent.KEYCODE_PLUS, KeyEvent.KEYCODE_NUMPAD_ADD -> ZoomKey.Larger
        KeyEvent.KEYCODE_MINUS, KeyEvent.KEYCODE_NUMPAD_SUBTRACT -> ZoomKey.Smaller
        KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> ZoomKey.Reset
        else -> null
    }
}
