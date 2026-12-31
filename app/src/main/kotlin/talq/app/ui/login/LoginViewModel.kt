package talq.app.ui.login

import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java.net.URI
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import talq.app.AppContainer
import talq.app.CredentialStorageException
import talq.core.TalkClient
import talq.core.TalkError
import talq.core.auth.LOGIN_FLOW_MILLIS
import talq.core.auth.LoginFlow
import talq.core.auth.LoginFlowSession
import talq.core.auth.PasswordSignIn
import talq.core.auth.PendingSignIn
import talq.core.model.Credentials
import talq.app.ui.common.technical
import talq.core.org.orgFlowAllowed
import talq.core.org.sameServer

enum class LoginPhase {
    /** Waiting for the user to type an address. */
    Idle,

    /** Asking the server to start a sign-in. */
    Contacting,

    /** The browser is open; polling until the user finishes there. */
    WaitingForBrowser,

    /** The server handed over an app password; opening the session. */
    Finishing,
}

data class LoginUiState(
    val serverUrl: String = "",
    val phase: LoginPhase = LoginPhase.Idle,
    val error: String? = null,
    /** Set when the sign-in page should be opened; the screen opens it and calls `browserOpened`. */
    val browserUrl: String? = null,
    /** The user types name and password here instead of in the browser. */
    val byPassword: Boolean = false,
    val userName: String = "",
) {
    val busy: Boolean get() = phase != LoginPhase.Idle
}

/**
 * Login Flow v2 from the phone's side: start, open the browser, poll, open the session.
 *
 * While the browser is in front Android may close this app. The sign-in is therefore kept on the device until it is
 * answered, given up or too old, and a new screen goes on polling for it: without that the user came back to an empty
 * sign-in page although the server had already said yes.
 */
class LoginViewModel(private val container: AppContainer, private val appName: String) : ViewModel() {
    private val _state = MutableStateFlow(LoginUiState())
    val state: StateFlow<LoginUiState> = _state.asStateFlow()

    /** Not in the state, and kept nowhere: it is sent once. */
    var password by mutableStateOf("")
        private set

    private var job: Job? = null
    private var loginUrl: String? = null

    init {
        // The app with an organisation signs in to that server
        // only: there is no address to type or pick, and the remembered one is not read. Leaving the
        // organisation brings the remembered address back.
        viewModelScope.launch {
            container.organisation.state.map { orgServerNow() }.distinctUntilChanged().collect { orgServer ->
                if (orgServer != null) {
                    _state.update { it.copy(serverUrl = orgServer, error = null) }
                } else {
                    val last = try {
                        container.credentialStore.lastServerUrl()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        ""
                    }
                    _state.update { it.copy(serverUrl = last, error = null) }
                }
            }
        }
        viewModelScope.launch { resume() }
    }

    /** Go on with a sign-in that an earlier process, or an earlier screen, left in the browser. */
    private suspend fun resume() {
        val pending = try {
            container.credentialStore.pendingSignIn()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return
        // "Log in" was tapped meanwhile: that one counts, and is kept in its place.
        if (_state.value.busy) return
        val remaining = pending.remainingMillis(System.currentTimeMillis())
        val fixed = orgServerNow()
        val orgServer = orgServerNow()
        if (remaining == 0L || pending.orgServer != orgServer || (fixed != null && !sameServer(fixed, pending.serverUrl))) {
            forget()
            return
        }
        loginUrl = pending.session.loginUrl
        _state.update { it.copy(serverUrl = pending.serverUrl, phase = LoginPhase.WaitingForBrowser, error = null) }
        job = viewModelScope.launch {
            val flow = newFlow(pending.serverUrl)
            try {
                finish(flow, pending.session, fixed != null, orgServer, remaining)
            } finally {
                flow.close()
            }
        }
    }

    /** The organisation's server, the only one there is to sign in to; null without one, and for a further account, which may be anywhere. */
    private fun orgServerNow(): String? = if (container.addingBeside.value != null) null else container.organisation.state.value?.server

    private suspend fun keep(pending: PendingSignIn) {
        try {
            container.credentialStore.keepPendingSignIn(pending)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The sign-in works without it as long as the app stays open.
        }
    }

    private suspend fun forget() {
        try {
            container.credentialStore.dropPendingSignIn()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // It is too old in minutes.
        }
    }

    // The server lists the app password under this name ("Devices & sessions").
    // The organisation's other ways in to its server only map the answer back to it (the sign-in itself
    // only ever talks to the server's own address). Never the test override's (rule 26).
    private fun newFlow(url: String) =
        LoginFlow(url, deviceName = "$appName for Android", entries = container.entries.signInPoints(url))

    fun onServerUrlChange(value: String) {
        if (orgServerNow() != null) return
        _state.update { it.copy(serverUrl = value, error = null) }
    }

    fun onUserNameChange(value: String) = _state.update { it.copy(userName = value, error = null) }

    fun onPasswordChange(value: String) {
        password = value
        _state.update { it.copy(error = null) }
    }

    /** Type name and password here (true), or go back to the browser. */
    fun usePassword(on: Boolean) {
        if (_state.value.busy) return
        password = ""
        _state.update { it.copy(byPassword = on, error = null) }
    }

    fun browserOpened() {
        _state.update { it.copy(browserUrl = null) }
    }

    /** The phone has no browser that could show the sign-in page. */
    fun browserUnavailable() {
        cancel()
        _state.update { it.copy(error = "No browser app found to sign in with. Install one and try again.") }
    }

    /** The user closed the browser tab without finishing: show the sign-in page again. */
    fun reopenBrowser() {
        if (_state.value.phase == LoginPhase.WaitingForBrowser) _state.update { it.copy(browserUrl = loginUrl) }
    }

    fun cancel() {
        job?.cancel()
        job = null
        _state.update { it.copy(phase = LoginPhase.Idle, browserUrl = null) }
        viewModelScope.launch { forget() }
    }

    /** The address to sign in to, or null with the reason on the screen. */
    private fun serverToUse(): String? {
        val fixed = orgServerNow()
        val url = normalize(fixed ?: _state.value.serverUrl)
        if (url == null) {
            val empty = _state.value.serverUrl.isBlank()
            _state.update {
                it.copy(
                    error = when {
                        fixed != null -> "The organisation's server address is not valid."
                        empty -> "Enter the address of your Nextcloud server."
                        else -> "That isn't a valid server address."
                    },
                )
            }
        }
        return url
    }

    private suspend fun rememberServer(url: String) {
        if (orgServerNow() != null) return
        try {
            container.credentialStore.rememberServerUrl(url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Only a convenience for the next sign-in.
        }
    }

    /** Sign in with the name and password typed here; the server answers with an app password. */
    fun loginWithPassword() {
        if (_state.value.busy) return
        val url = serverToUse() ?: return
        val name = _state.value.userName.trim()
        val missing = when {
            !PasswordSignIn.isSafe(url) -> "A password is only sent over a secure connection (https)."
            name.isEmpty() -> "Enter your user name."
            password.isEmpty() -> "Enter your password."
            else -> null
        }
        if (missing != null) {
            _state.update { it.copy(error = missing) }
            return
        }
        _state.update { it.copy(serverUrl = url, phase = LoginPhase.Contacting, error = null) }
        val typed = password
        job = viewModelScope.launch {
            rememberServer(url)
            val signIn = PasswordSignIn(url, deviceName = "$appName for Android")
            val credentials = try {
                signIn.signIn(name, typed)
            } catch (e: TalkError) {
                fail(passwordError(e))
                return@launch
            } finally {
                signIn.close()
            }
            openAccount(credentials, url, browserOnTop = false)
        }
    }

    fun login() {
        if (_state.value.busy) return
        val fixed = orgServerNow()
        // In organisation mode every address of the sign-in must stay on this server (see signIn).
        val orgServer = orgServerNow()
        val url = serverToUse() ?: return
        _state.update { it.copy(serverUrl = url, phase = LoginPhase.Contacting, error = null) }
        job = viewModelScope.launch {
            rememberServer(url)
            val flow = newFlow(url)
            try {
                signIn(flow, fixed != null, orgServer)
            } finally {
                flow.close()
            }
        }
    }

    /**
     * [fixedServer]: the session keeps the server the sign-in started on, whatever the answer says.
     * [orgServer]: organisation mode; the browser page, the poll address and the answered server must
     * all be that server, or the sign-in stops before the person types a password anywhere else.
     */
    private suspend fun signIn(flow: LoginFlow, fixedServer: Boolean, orgServer: String?) {
        run {
            val session = try {
                flow.start()
            } catch (e: TalkError) {
                fail(startError(e))
                return
            }
            if (orgServer != null && !orgFlowAllowed(orgServer, session.loginUrl, session.pollEndpoint)) {
                fail(NOT_THE_ORGANISATION)
                return
            }
            loginUrl = session.loginUrl
            // Before the browser opens: from then on this app may be closed at any moment.
            keep(PendingSignIn(flow.serverUrl, session, orgServer, System.currentTimeMillis()))
            _state.update { it.copy(phase = LoginPhase.WaitingForBrowser, browserUrl = session.loginUrl) }
            finish(flow, session, fixedServer, orgServer, LOGIN_FLOW_MILLIS)
        }
    }

    /** Wait for the user in the browser, at most [timeoutMillis], and open the account. */
    private suspend fun finish(
        flow: LoginFlow,
        session: LoginFlowSession,
        fixedServer: Boolean,
        orgServer: String?,
        timeoutMillis: Long,
    ) {
        run {
            val answered = try {
                flow.await(session, timeoutMillis = timeoutMillis)
            } catch (e: TalkError) {
                forget()
                fail(
                    if (e is TalkError.Http && e.status == 408) "The sign-in wasn't finished in time. Try again."
                    else "The sign-in was interrupted. Try again.",
                    browserOnTop = true,
                )
                return
            }
            // The server gives its answer once.
            forget()
            if (orgServer != null && !sameServer(answered.server, orgServer)) {
                fail(NOT_THE_ORGANISATION, browserOnTop = true)
                return
            }
            // The server names its own canonical address in the answer, and the app
            // follows it. An organisation server stays whatever the answer says.
            val credentials = if (fixedServer) answered.copy(server = flow.serverUrl) else answered
            openAccount(credentials, flow.serverUrl, browserOnTop = true)
        }
    }

    /** The server at [serverUrl], where this sign-in started, gave [credentials]: open the account. */
    private suspend fun openAccount(credentials: Credentials, serverUrl: String, browserOnTop: Boolean) {
        // An organisation applied while this sign-in ran (a link, the transfer): its server only.
        val orgNow = orgServerNow()
        if (orgNow != null && !sameServer(orgNow, serverUrl)) {
            fail(NOT_THE_ORGANISATION, browserOnTop)
            return
        }
        _state.update { it.copy(phase = LoginPhase.Finishing, browserUrl = null) }
        // The browser tab is still on top of the app: come back to the front, which closes it. Before the account
        // is opened: Android may refuse the network to an app that is behind another one.
        if (browserOnTop) container.bringToFront()
        try {
            open(credentials)
        } catch (e: TalkError) {
            fail(
                when (e) {
                    is TalkError.NotFound -> "Signed in, but Talk isn't installed on this server."
                    is TalkError.Network -> "Signed in, but the server stopped answering. Try again."
                    else -> "Signed in, but the session couldn't be opened. Try again."
                },
                browserOnTop,
            )
            return
        } catch (e: CredentialStorageException) {
            fail("Signed in, but this phone couldn't store the account. Try again.", browserOnTop)
            return
        }
        password = ""
        _state.update { it.copy(phase = LoginPhase.Idle) }
    }

    /**
     * Open the account the server just gave. The answer cannot be fetched a second time, so a request that does not get
     * through at once is no reason to give it up: again every 2 s, but a server that lets each try hang is asked twice.
     */
    private suspend fun open(credentials: Credentials) {
        var tries = 0
        while (true) {
            val started = SystemClock.elapsedRealtime()
            try {
                container.signIn(credentials)
                return
            } catch (e: TalkError.Network) {
                tries++
                Log.w(TAG, "signed in, but the account did not open (try $tries): ${e.technical()}")
                val hung = SystemClock.elapsedRealtime() - started > 5_000
                if (tries >= (if (hung) 2 else 8)) throw e
                delay(2_000)
            }
        }
    }

    private fun fail(message: String, browserOnTop: Boolean = false) {
        _state.update { it.copy(phase = LoginPhase.Idle, browserUrl = null, error = message) }
        // Don't leave the user in the browser wondering: come back so the message is seen.
        if (browserOnTop) container.bringToFront()
    }

    private fun passwordError(e: TalkError): String = when {
        // The server does not say which of the two it is.
        e is TalkError.Unauthorized -> "Wrong user name or password. With two-factor sign-in, log in with the browser " +
            "or type an app password here."
        e is TalkError.Forbidden -> "This server doesn't allow logging in this way. Log in with the browser."
        e is TalkError.Http && e.status == 429 -> "Too many tries. Wait a few minutes and try again."
        e is TalkError.Http && e.status in 300..399 -> "This address leads to another one. Log in with the browser."
        else -> startError(e)
    }

    private fun startError(e: TalkError): String = if (orgServerNow() != null) fixedServerStartError(e) else when (e) {
        is TalkError.Network -> when (e.cause) {
            is UnknownHostException -> "Can't find that server. Check the address and your connection."
            is SSLException -> "Couldn't make a secure connection to that server."
            else -> "Can't reach that server. Check the address and your connection."
        }
        is TalkError.Server -> "The server reported an error (${e.status}). Try again in a moment."
        // 404, 403, HTML instead of JSON, other statuses: something answers there, but not Nextcloud.
        else -> "That address doesn't look like a Nextcloud server."
    }

    /** A fixed organisation server has no address the user could edit: say what is left to try. */
    private fun fixedServerStartError(e: TalkError): String = when (e) {
        is TalkError.Network -> when (e.cause) {
            is SSLException -> "Couldn't make a secure connection to the server."
            else -> "Can't reach the server. Check your connection."
        }
        is TalkError.Server -> "The server reported an error (${e.status}). Try again in a moment."
        else -> "The server can't start a sign-in right now. Try again later."
    }

    private companion object {
        const val TAG = "Login"

        /** "cloud.example.com " -> "https://cloud.example.com"; null when it can't be a server address. */
        fun normalize(input: String): String? {
            val typed = input.trim()
            if (typed.isEmpty() || typed.any { it.isWhitespace() }) return null
            val url = TalkClient.normalizeServerUrl(typed)
            val host = try {
                URI(url).host
            } catch (e: Exception) {
                null
            }
            return if (host.isNullOrEmpty()) null else url
        }
    }
}

/** Organisation mode: the server sent the sign-in somewhere other than the organisation's server. */
const val NOT_THE_ORGANISATION = "This server does not belong to the organisation"
