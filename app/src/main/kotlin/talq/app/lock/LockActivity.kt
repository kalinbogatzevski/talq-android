package talq.app.lock

import android.app.KeyguardManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import talq.app.appDisplayName
import talq.app.appContainer
import talq.app.theme.TalqAppTheme
import talq.app.theme.TalqTheme
import talq.app.theme.ThemedSystemBars

/**
 * The lock screen (see [AppLock]): its own screen over the app's, so it covers everything they show
 * and takes the keys. It asks for the phone's lock by itself when it opens and each time the app comes
 * back; cancelled, it waits for "Unlock". Back leaves the app (from the share screen: cancels the share).
 * Unlocked, it closes.
 */
class LockActivity : ComponentActivity() {
    private val lock get() = appContainer.appLock

    /** Ask by itself at the next resume. */
    private var autoPending = true

    /** This screen's prompt is up (kept over a rotation, when its answer comes to the new one). */
    private var promptedHere = false

    /** The unlock round this screen's prompt was opened in (see AppLock.promptOpened). */
    private var promptRound = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        autoPending = savedInstanceState?.getBoolean(KEY_AUTO, true) ?: true
        promptedHere = savedInstanceState?.getBoolean(KEY_PROMPTED, false) ?: false
        promptRound = savedInstanceState?.getInt(KEY_ROUND, 0) ?: 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) setRecentsScreenshotEnabled(false)
        val share = intent.getBooleanExtra(EXTRA_SHARE, false)
        // Back leaves the app; over the share screen it cancels the share (that screen only: the app's
        // own screens may be in the same task).
        onBackPressedDispatcher.addCallback(this) {
            if (share) {
                lock.cancelShare()
                finish()
            } else {
                moveTaskToBack(true)
            }
        }
        setContent {
            TalqAppTheme(appContainer) {
                ThemedSystemBars(this, TalqTheme.colors.isLight)
                LockScreen(onUnlock = ::prompt)
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                lock.locked.collect { if (!it) finish() }
            }
        }
        lifecycleScope.launch {
            var first = true
            lock.returns.collect {
                if (!first) autoPending = true
                first = false
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (!lock.locked.value) {
            finish()
            return
        }
        if (autoPending && !promptedHere) {
            autoPending = false
            prompt()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(KEY_AUTO, autoPending)
        outState.putBoolean(KEY_PROMPTED, promptedHere)
        outState.putInt(KEY_ROUND, promptRound)
    }

    override fun onDestroy() {
        super.onDestroy()
        // Gone for good with its prompt up: nothing will answer it any more.
        if (isFinishing && promptedHere) {
            promptedHere = false
            lock.promptClosed(promptRound)
        }
    }

    /** The phone's PIN, pattern or password screen, where no biometric prompt offers it. */
    private val confirmCredential = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        done(result.resultCode == RESULT_OK)
    }

    private fun done(passed: Boolean) {
        if (promptedHere) lock.promptClosed(promptRound)
        promptedHere = false
        if (passed) lock.unlocked()
    }

    /** Asks for the phone's own lock: fingerprint or face, or its PIN, pattern or password. */
    private fun prompt() {
        if (promptedHere || !lock.locked.value) return
        if (!lock.canLock()) {
            lock.unlocked()
            return
        }
        val title = "Unlock ${appDisplayName(this)}"
        promptRound = lock.promptOpened()
        promptedHere = true
        if (useBiometricPrompt()) {
            try {
                val builder = BiometricPrompt.Builder(this).setTitle(title)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    builder.setAllowedAuthenticators(
                        BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                    )
                } else {
                    @Suppress("DEPRECATION")
                    builder.setDeviceCredentialAllowed(true)
                }
                builder.build().authenticate(CancellationSignal(), mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) = done(true)
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) = done(false)
                })
                return
            } catch (e: RuntimeException) {
                // No prompt on this phone after all: the PIN screen below.
            }
        }
        @Suppress("DEPRECATION")
        val intent = getSystemService(KeyguardManager::class.java)?.createConfirmDeviceCredentialIntent(title, null)
        if (intent == null) done(false) else confirmCredential.launch(intent)
    }

    /**
     * Android 11 and later: always (it falls back to the PIN itself). Android 10 only with a biometric
     * to offer: without one its prompt cannot fall back to the PIN. Older: the PIN screen only.
     */
    private fun useBiometricPrompt(): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> true
        Build.VERSION.SDK_INT == Build.VERSION_CODES.Q -> {
            @Suppress("DEPRECATION")
            getSystemService(BiometricManager::class.java)?.canAuthenticate() == BiometricManager.BIOMETRIC_SUCCESS
        }
        else -> false
    }

    companion object {
        const val EXTRA_SHARE = "talq.lock.share"
        private const val KEY_AUTO = "autoPending"
        private const val KEY_PROMPTED = "promptedHere"
        private const val KEY_ROUND = "promptRound"
    }
}
