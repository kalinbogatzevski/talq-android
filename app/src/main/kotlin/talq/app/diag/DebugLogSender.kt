package talq.app.diag

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import talq.app.files.FileByteSource
import talq.app.files.Staging
import talq.app.org.Organisation
import talq.app.push.NotificationGate
import talq.core.TalkError
import talq.core.org.DebugRoomRule
import talq.core.org.debugLogFileName
import talq.core.org.sameServer
import talq.core.repo.DebugLogResult
import talq.core.repo.DebugLogStep
import talq.core.repo.TalkSession
import talq.core.repo.debugLogRoom
import talq.core.repo.postDebugLog
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** The line under "Send debug log" for [account]; [sending] while a send runs (the button is off then). */
data class DebugLogLine(val account: String, val text: String, val sending: Boolean, val failed: Boolean = false)

/**
 * "Send debug log" (`appContainer.debugLog`, Settings > Diagnostics; the contract is shared with TalQ for desktop):
 * the diagnostics report ([DiagReport]) as one file, posted into the user's own private group conversation with the
 * organisation's log receivers ([Organisation.logTo]). Rules:
 * - Offered only to an account on the organisation's own server, and only while the organisation names a receiver.
 * - The room's token is kept per account (prefs `debug_log`, key `server|user`) only once its members passed the check
 *   ([debugLogRoom]); forgotten when they fail it and at sign-out (the room is found again by its name and owner, and
 *   checked). With none kept, the one the list holds by name, owner and archive is kept ([opened]).
 * - The user's own room is hidden from every list of the app by [TalkSession.rooms] ([opened] hands it the rule, before
 *   the session's first list) and its pushes are dropped ([hidesToken], [talq.core.repo.RoomsRepository.hides]); a
 *   receiver sees every room.
 * - One send at a time; the line says "Sending…", "Sent." or "Couldn't send: <why>". No sound, no notification, no
 *   navigation. The work runs on the session's scope, so leaving the screen does not cut it off; a sign-out does.
 */
class DebugLogSender(
    context: Context,
    private val organisation: StateFlow<Organisation?>,
    /** The calls' own logs, for the report (see [DiagReport.text]). */
    private val calls: suspend () -> List<String>,
) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("debug_log", Context.MODE_PRIVATE)
    private val _line = MutableStateFlow<DebugLogLine?>(null)

    /** What the line under the button says, for whichever account; null = nothing. */
    val line: StateFlow<DebugLogLine?> = _line.asStateFlow()

    /** Whether "Send debug log" is there at all for [session] (signed in and checked) under [org]. */
    fun offered(session: TalkSession?, org: Organisation?): Boolean =
        session != null && session.checked && org != null && org.logTo.isNotEmpty() && sameServer(session.client.serverUrl, org.server)

    /** [session] is the one now: its list hides the user's own room from the first list on, and follows the organisation. */
    fun opened(session: TalkSession) {
        session.rooms.hide(ruleFor(session))
        session.launch { organisation.collect { session.rooms.hide(ruleFor(session)) } }
        session.launch { session.rooms.namedHidden.collect { token -> if (token != null) adopt(session, token) } }
    }

    /**
     * No token kept for [session]'s account: [token] (the list's room by name, owner and archive) is, so a later push
     * is dropped.
     */
    private suspend fun adopt(session: TalkSession, token: String) {
        val account = NotificationGate.accountKey(session)
        val kept = withContext(Dispatchers.IO) {
            prefs.getString(account, null).isNullOrEmpty() && prefs.edit().putString(account, token).commit()
        }
        if (kept) session.rooms.hide(ruleFor(session))
    }

    /** A push about [token] for [account] (`server|user`) is about the user's own hidden room: it shows nothing. */
    fun hidesToken(account: String, token: String): Boolean =
        ruleFor(account.substringBefore('|'), account.substringAfter('|'))?.hidesToken(token) == true

    /**
     * Sends the report of [checks] now, with [note] (the user's own words on why, optional) as the file's caption.
     * Main thread; does nothing while a send runs or where it is not offered.
     */
    fun send(session: TalkSession, checks: List<Check>, note: String = "") {
        if (_line.value?.sending == true) return
        if (!offered(session, organisation.value)) return
        val rule = ruleFor(session) ?: return
        val account = NotificationGate.accountKey(session)
        _line.value = DebugLogLine(account, SENDING, sending = true)
        val job = session.launch {
            var said: DebugLogLine? = null
            try {
                said = attempt(session, rule, checks, note)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "the debug log could not be sent (${e::class.simpleName})")
                said = failed(account, FILE_FAILED)
            } finally {
                // Cut off (signed out): nothing is left to say. Never over another account's line.
                _line.update { if (it?.account == account) said else it }
            }
        }
        // A session closed meanwhile runs nothing at all: the line must not stay on "Sending…".
        job.invokeOnCompletion { cause ->
            if (cause != null) _line.update { if (it != null && it.account == account && it.sending) null else it }
        }
    }

    /** Out of one of several accounts. */
    fun forget(account: String) {
        _line.value = null
        prefs.edit().remove(account).apply()
    }

    /** Every way out of an account: no token or line of it stays. */
    fun signedOut() {
        _line.value = null
        prefs.edit().clear().apply()
    }

    private suspend fun attempt(session: TalkSession, rule: DebugRoomRule, checks: List<Check>, note: String): DebugLogLine {
        val account = NotificationGate.accountKey(session)
        val room = debugLogRoom(
            session,
            rule,
            session.user.displayName,
            onToken = { token ->
                withContext(Dispatchers.IO) { prefs.edit().putString(account, token).commit() }
                // Hidden by its token too from now on, also if it is renamed.
                session.rooms.hide(ruleFor(session))
            },
            onForget = {
                withContext(Dispatchers.IO) { prefs.edit().remove(account).commit() }
                // Someone else is in it: no longer hidden by that token.
                session.rooms.hide(ruleFor(session))
            },
        )
        val token = when (room) {
            is DebugLogResult.Done -> room.token
            is DebugLogResult.Failed -> return failed(account, reason(room))
        }
        val name = debugLogFileName(session.user.userId, SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date()))
        // The diagnostics report as "Share report" makes it, off the main thread (the log can be large).
        val text = withContext(Dispatchers.Default) { DiagReport.text(checks, DiagReport.recentLog(), calls()) }
        val file = try {
            withContext(Dispatchers.IO) {
                val dir = File(Staging.outgoingDir(appContext), UUID.randomUUID().toString())
                if (!dir.mkdirs()) throw IOException("no folder for the log")
                File(dir, name).apply { writeText(text) }
            }
        } catch (e: IOException) {
            return failed(account, FILE_FAILED)
        }
        try {
            return when (val posted = postDebugLog(session, token, FileByteSource(file), name, note)) {
                is DebugLogResult.Done -> DebugLogLine(account, SENT, sending = false)
                is DebugLogResult.Failed -> failed(account, reason(posted))
            }
        } finally {
            withContext(NonCancellable + Dispatchers.IO) { Staging.delete(appContext, file.path) }
        }
    }

    private fun failed(account: String, why: String) = DebugLogLine(account, "Couldn't send: $why", sending = false, failed = true)

    /** One of the four reasons (no trailing period). */
    private fun reason(f: DebugLogResult.Failed): String =
        if (f.error is TalkError.Network) {
            NO_CONNECTION
        } else {
            when (f.step) {
                DebugLogStep.Rooms -> NO_CONNECTION
                DebugLogStep.Create -> "this account may not create conversations"
                DebugLogStep.Receivers -> "the receiver could not be added"
                DebugLogStep.File -> FILE_FAILED
            }
        }

    private fun ruleFor(session: TalkSession): DebugRoomRule? = ruleFor(session.credentials.server, session.user.userId)

    /**
     * The rule for the account `server|user`: none when the organisation names no receiver or the account is not on its
     * server (then nothing is hidden and nothing is offered).
     */
    private fun ruleFor(server: String, userId: String): DebugRoomRule? {
        val org = organisation.value ?: return null
        if (org.logTo.isEmpty() || userId.isEmpty() || !sameServer(server, org.server)) return null
        val stored = try {
            prefs.getString("$server|$userId", null)
        } catch (_: Exception) {
            null
        }
        return DebugRoomRule(org.logTo, org.logRoom, userId, stored?.takeIf { it.isNotEmpty() })
    }

    private companion object {
        const val TAG = "TalqDebugLog"
        const val SENDING = "Sending…"
        const val SENT = "Sent."
        const val NO_CONNECTION = "no connection"
        const val FILE_FAILED = "the file could not be sent"
    }
}
