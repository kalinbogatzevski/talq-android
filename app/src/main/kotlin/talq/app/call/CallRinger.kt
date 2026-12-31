package talq.app.call

import android.annotation.SuppressLint
import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import android.telecom.DisconnectCause
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import coil3.SingletonImageLoader
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.transformations
import coil3.toBitmap
import coil3.transform.CircleCropTransformation
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import talq.app.AppContainer
import talq.app.SessionState
import talq.app.ui.common.authorizedImage
import talq.core.TalkError
import talq.core.call.BusyReply
import talq.core.call.NotificationState
import talq.core.model.Room
import talq.core.repo.TalkSession

/**
 * Incoming calls (`appContainer.ringer`). Main thread.
 *
 * A call push becomes a ringing CallStyle notification at once (full screen over the lock screen,
 * the ringtone, Answer and Decline), held up by [TalqRingService] so the app keeps running while
 * it rings; the caller's name and picture (a group call: the conversation's) follow once the
 * conversation list answers. The phone does not join the conversation or its signaling while it
 * rings: it joins only on Answer. The server sends no call push to a user who turned call
 * notifications off for that conversation.
 *
 * A GROUP call that was not answered (45 s, Decline, a failed answer) does not become "missed"
 * while it still runs: a quiet "Group call" notification with Join stays, `notification-state`
 * is asked every 15 s, and it goes when the call is over, the user joined (here or elsewhere), or
 * the user signs out.
 *
 * While it rings, `GET call/{token}/notification-state` is asked every 3 s: 200 keeps ringing,
 * 201 (the call is over) stops and leaves a missed call, 404 (answered on another device, or the
 * conversation is gone) and 403 stop quietly. A delete push for the notification stops it
 * quietly too. 45 s after the push it stops and leaves a missed call, also when the account
 * could not be reached all that time. Decline stops it and dismisses the server's notification,
 * so the user's other devices stop ringing as well (the caller keeps ringing until it gives up:
 * there is no way to decline towards the caller).
 *
 * Once the conversation is known the system is told too ([CallController.ringInSystem]): a car, a headset or a watch
 * can then answer ([answerOutside]) or decline, without the phone being touched.
 *
 * During a call (here, a regular phone call, or one in another app: [phoneInCall]), or while another call rings, a
 * new call does not ring: it becomes a notice "called while you were in another call". During a call the caller of a
 * one-to-one call is told too ([replyBusy]).
 */
class CallRinger(context: Context, private val container: AppContainer) {
    /** [oneToOne]: the conversation is known to be one-to-one (null: not known yet). */
    data class Ringing(val nid: Long, val token: String, val callerName: String, val callerUserId: String, val oneToOne: Boolean? = null,
        /** Whose call it is ([AppContainer.slot]), and the name of that account when it is not the one on the screen. */
        val slot: String = "", val accountName: String = "",
    )

    private val appContext = context.applicationContext
    private val scope = container.scope

    private val _ringing = MutableStateFlow<Ringing?>(null)

    /** The call ringing now (one at a time). */
    val ringing: StateFlow<Ringing?> = _ringing.asStateFlow()

    private var job: Job? = null
    private var refineJob: Job? = null
    private var avatar: Bitmap? = null
    private var deadline = 0L

    /** When the ringing notification was last shown (elapsed time; 0 = not yet). */
    private var shownAt = 0L

    /** The ring the user answered, until the answer is settled: a failed one becomes a missed call. */
    private var answeredRing: Ringing? = null

    /** The group call left as a "Join" notification, and its watch. */
    private var joinWatch: Job? = null
    private var joinNid = 0L
    private var joinSlot = ""

    /** When a caller was last told "busy", per conversation. */
    private val busyReplied = HashMap<String, Long>()

    /**
     * Rings for the call push [nid] in [token]. Returns false when this call is not one to ring:
     * the caller shows the push as an ordinary notification then (no conversation named).
     */
    fun ring(nid: Long, token: String, subject: String, slot: String = container.slot.value): Boolean {
        if (token.isEmpty()) return true
        // A call for an account that is not on the screen rings the same; answering it brings that account there.
        val other = slot != container.slot.value
        val accountName = if (other) container.accounts.of(slot)?.shownName.orEmpty() else ""
        val current = _ringing.value
        if (current?.nid == nid) return true
        val room = if (other) null else container.session?.rooms?.room(token)
        val name = room?.displayName?.ifBlank { null } ?: subject.ifBlank { "Incoming call" }
        val calls = container.calls
        val inCall = calls.busy || calls.otherAppInCall
        if (inCall || (current != null && current.token != token)) {
            // Already in (or setting up) a call, or another one rings: no ringing over it. A group
            // call is offered as Join (calling back would start a call that rings everyone).
            if (!calls.busyWith(token)) {
                if (current?.token == token) stopRinging()
                calls.timeline.step(if (inCall) "call push while in a call: not ringing" else "call push while another call rings")
                logMissed(token, slot)
                if (room?.isOneToOne == false) offerJoin(Ringing(nid, token, name, "", oneToOne = false, slot = slot))
                else {
                    CallNotifications.showMissed(appContext, nid, token, name, busy = true, slot = slot)
                    scope.launch { afterBusy(Ringing(nid, token, name, "", oneToOne = room?.isOneToOne, slot = slot, accountName = accountName), reply = inCall) }
                }
            }
            return true
        }
        stopRinging()
        if (joinNid != 0L) clearJoin()
        calls.timeline.begin("call push", token)
        val ring = Ringing(nid, token, name, room?.partnerUserId.orEmpty(), oneToOne = room?.isOneToOne, slot = slot, accountName = accountName)
        _ringing.value = ring
        avatar = null
        deadline = System.currentTimeMillis() + RING_TIMEOUT_MS
        // Shown once, by the service: see [postAgain].
        shownAt = 0L
        if (!TalqRingService.start(appContext)) showWithoutService()
        calls.timeline.step("ringing")
        job = scope.launch { follow(ring) }
        refineJob = scope.launch { refine(ring) }
        return true
    }

    /**
     * The rest of a call that did not ring because the phone is in one: a push that started the app did not know the
     * conversation yet, so a group call becomes a "Join" now; a one-to-one caller is told ([reply]).
     */
    private suspend fun afterBusy(ring: Ringing, reply: Boolean) {
        val session = sessionFor(ring) ?: return
        val room = session.rooms.room(ring.token) ?: run {
            session.rooms.refresh()
            session.rooms.room(ring.token)
        } ?: return
        if (!room.isOneToOne) {
            if (ring.oneToOne == null) offerJoin(ring.copy(callerName = room.displayName.ifBlank { ring.callerName }, oneToOne = false))
            return
        }
        if (reply) replyBusy(session, room)
    }

    /**
     * Tells the caller in [room] that the user is on another call: one line in the chat, Talk has no busy signal. Only
     * while the call still rings and [BusyReply.allowed]; anything not known, or not sent, is left: a late "busy" is
     * worse than none, so it is never tried again.
     */
    private suspend fun replyBusy(session: TalkSession, room: Room) {
        val token = room.token
        val now = SystemClock.elapsedRealtime()
        if (busyReplied[token]?.let { now - it < BusyReply.GAP_MS } == true) return
        if (!room.takesPosts(session.capabilities, System.currentTimeMillis() / 1000)) return
        busyReplied[token] = now
        var sent = false
        try {
            val say = withTimeoutOrNull(REQUEST_WAIT_MS) {
                val ringing = !session.capabilities.callNotificationState ||
                    session.client.callNotificationState(token) == NotificationState.Ringing
                ringing && (!session.capabilities.userStatus || BusyReply.allowed(session.client.ownStatus()))
            }
            if (say == true) {
                // The server moves the read marker to the user's own post: nothing there was read.
                session.unread(token).postingFromElsewhere {
                    session.client.sendMessage(token, BusyReply.TEXT, referenceId = BusyReply.REFERENCE)
                }
                sent = true
            }
        } catch (e: TalkError) {
            Log.w(TAG, "the busy reply was not sent (${e::class.simpleName})")
        }
        container.calls.timeline.step(if (sent) "the caller was told: busy" else "the caller was not told")
        // Nothing was said: a new try of the caller may be answered.
        if (!sent) busyReplied.remove(token)
    }

    /** A delete push for these server notifications: answered or dismissed elsewhere. */
    fun stop(nids: Collection<Long>, slot: String) {
        if (_ringing.value?.let { it.nid in nids && it.slot == slot } == true) {
            container.calls.timeline.step("ringing stopped: its notification was taken back")
            stopRinging()
        }
        nids.forEach { CallNotifications.cancel(appContext, it, slot) }
    }

    /** Everything was dismissed on the server. */
    fun stopAll(slot: String) {
        if (_ringing.value?.slot == slot) stopRinging()
    }

    /**
     * Declined here: stop, and take the server's notification down for the user's other
     * devices. A group call is declined here only and stays offered as a "Join" notification
     * while it runs. [done] runs once that is over (the notification button keeps the app up till then).
     */
    fun decline(nid: Long, slot: String? = null, done: () -> Unit = {}) {
        val ring = _ringing.value?.takeIf { it.nid == nid }
        if (ring != null) {
            stopRinging(cause = DisconnectCause.REJECTED)
            if (ring.slot == container.slot.value) container.callLog.add(ring.token, CallLog.Kind.DECLINED)
        }
        // A group call: declined here only. Dismissing the server's notification would reach this
        // phone too (a delete push) and take the Join notification down with it.
        if (ring?.oneToOne == false) {
            offerJoin(ring)
            return done()
        }
        if (nid == 0L) return done()
        scope.launch {
            try {
                // A decline can start the app (the ring outlived it): wait for the account.
                val whose = ring?.slot ?: slot
                val session = (if (whose == null || whose == container.slot.value) container.calls.awaitAccount() else container.others.session(whose))
                    ?: return@launch
                withTimeoutOrNull(REQUEST_WAIT_MS) { session.client.dismissNotification(nid) }
            } catch (e: TalkError) {
                Log.w(TAG, "dismissing the call notification failed (${e::class.simpleName})")
            } finally {
                done()
            }
        }
    }

    /** Answered here: stop ringing (the call screen joins the call). False: its account cannot come on the screen just now. */
    fun answered(nid: Long): Boolean {
        val ring = _ringing.value?.takeIf { it.nid == nid }
        if (ring != null) {
            answeredRing = ring
            stopRinging(keepPrep = true)
            // The call is set up with the account on the screen, so its own comes there first (files on their way go on after a
            // Retry). Refused only while a sign-in or sign-out runs: never answered as somebody else then.
            if (ring.slot != container.slot.value && container.changeTo(ring.slot, force = true) != null) return false
        }
        return true
    }

    /** Answered from a car, a headset or a watch: the call starts without a call screen. False: it does not ring any more. */
    fun answerOutside(nid: Long): Boolean {
        val ring = _ringing.value?.takeIf { it.nid == nid } ?: return false
        // Before Android 14 the call gets the microphone only with its screen in front (the system lets it open then).
        if (Build.VERSION.SDK_INT < 34 && !CallActivity.inFront) {
            try {
                appContext.startActivity(CallActivity.showIntent(appContext))
            } catch (e: Exception) {
                Log.w(TAG, "the call screen did not open (${e::class.simpleName})")
            }
        }
        if (!answered(nid)) {
            answerSettled(nid, answered = false)
            return false
        }
        container.calls.begin(
            CallController.StartRequest(System.nanoTime(), ring.token, video = false, incoming = true, nid = nid, recordingConsent = false),
        )
        return true
    }

    /**
     * The answer [nid] went through ([answered]) or not; a failed or cancelled one is a missed
     * call (a group call: offered as "Join" while it runs).
     */
    fun answerSettled(nid: Long, answered: Boolean) {
        val ring = answeredRing?.takeIf { it.nid == nid } ?: return
        answeredRing = null
        if (!answered) {
            container.calls.unprepare(ring.token)
            container.calls.ringOver(ring.token, DisconnectCause.LOCAL)
            logMissed(ring.token, ring.slot)
        }
        when {
            answered -> Unit
            ring.oneToOne == false -> offerJoin(ring)
            else -> CallNotifications.showMissed(appContext, ring.nid, ring.token, ring.callerName, busy = false, slot = ring.slot)
        }
    }

    private fun logMissed(token: String, slot: String) {
        if (slot == container.slot.value) container.callLog.add(token, CallLog.Kind.MISSED) else container.callLog.addMissed(slot, token)
    }

    /** The session of [ring]'s account: the one on the screen (waited for), or one opened for it. */
    private suspend fun sessionFor(ring: Ringing): TalkSession? =
        if (ring.slot == container.slot.value) container.calls.awaitAccount() else container.others.session(ring.slot)

    /** A call rings in the account in [slot], or is offered in it. */
    fun uses(slot: String): Boolean = _ringing.value?.slot == slot || (joinNid != 0L && joinSlot == slot)

    /** The account in [slot] is signed out while another one is on the screen. */
    fun accountGone(slot: String) {
        if (_ringing.value?.slot == slot) stopRinging()
        if (joinSlot == slot) clearJoin()
    }

    /** Another account comes on the screen: a call that rings goes on ringing, in its own account. */
    fun accountLeft() = busyReplied.clear()

    /**
     * A call is being placed: a call ringing meanwhile becomes a missed call, unless it rings in
     * [exceptToken] (the person being called is calling too: both join the same call).
     */
    fun missCurrent(exceptToken: String) {
        val ring = _ringing.value ?: return
        if (ring.token == exceptToken) stopRinging() else missed(ring)
    }

    fun signedOut() {
        // A call that rings in another account of the phone goes on ringing.
        if (_ringing.value?.slot == container.slot.value) stopRinging()
        if (joinSlot == container.slot.value) clearJoin()
        busyReplied.clear()
    }

    /** The ringing notification is up (the service showed it). */
    internal fun shown() {
        shownAt = SystemClock.elapsedRealtime()
    }

    /** The service cannot show it: it rings all the same. */
    internal fun showWithoutService() {
        post(_ringing.value ?: return)
        shown()
    }

    /**
     * The ringing notification with what became known since. Never within [ALERT_GAP_MS] of the last one: Android mutes
     * an app's alerts that follow each other that fast, and a muted update stops the ringtone and the vibration that
     * run (seen on a phone set to vibrate: posted twice in 30 ms, it buzzed for 80 ms and then stayed silent).
     */
    private suspend fun postAgain(ring: Ringing) {
        while (true) {
            val wait = if (shownAt == 0L) ALERT_GAP_MS else shownAt + ALERT_GAP_MS - SystemClock.elapsedRealtime()
            if (wait <= 0) break
            delay(wait)
        }
        if (_ringing.value?.nid != ring.nid) return
        post(_ringing.value ?: return)
        shown()
    }

    /** The ringing notification as it should show now (for [TalqRingService]). */
    fun notification(): Notification? = _ringing.value?.let { CallNotifications.incoming(appContext, it, avatar) }

    private suspend fun follow(ring: Ringing) {
        var lastRestore = 0L
        var lastState: NotificationState? = null
        var session: TalkSession? = null
        while (_ringing.value?.nid == ring.nid) {
            val now = System.currentTimeMillis()
            if (now >= deadline) return missed(ring)
            val here = ring.slot == container.slot.value
            // The account on the screen may change while it rings: then the session does, and the call goes on ringing.
            val current = if (here) container.session else container.others.session(ring.slot)
            if (here && session != null && container.sessionState.value is SessionState.SignedOut) return stopRinging() // signed out meanwhile
            if (container.accounts.of(ring.slot) == null && session != null) return stopRinging()
            session = current
            when {
                current == null -> if (here && container.sessionState.value is SessionState.Unreachable && now - lastRestore > RESTORE_GAP_MS) {
                    lastRestore = now
                    container.restoreIfUnreachable()
                }
                current.capabilities.callNotificationState -> {
                    val state = try {
                        // Bounded: a hanging request must not hold up the 45 s deadline.
                        withTimeoutOrNull(REQUEST_WAIT_MS) { current.client.callNotificationState(ring.token) }
                    } catch (e: TalkError) {
                        null // the next poll tries again
                    }
                    if (_ringing.value?.nid != ring.nid) return
                    if (state != lastState) {
                        lastState = state
                        container.calls.timeline.step("notification-state: ${state?.name ?: "no answer"}")
                    }
                    when (state) {
                        // A group call that is over leaves nothing (the server tells of missed group calls itself).
                        NotificationState.Missed -> return if (_ringing.value?.oneToOne == false) {
                            stopRinging()
                            logMissed(ring.token, ring.slot)
                        } else {
                            missed(ring)
                        }
                        NotificationState.Gone, NotificationState.Forbidden -> return stopRinging()
                        NotificationState.Ringing, null -> Unit
                    }
                }
            }
            delay(POLL_MS)
        }
    }

    /** The caller's name from the conversation list, and their picture (a group call: the conversation's). */
    private suspend fun refine(ring: Ringing) {
        val here = ring.slot == container.slot.value
        val session = (if (here) awaitSession() else container.others.session(ring.slot)) ?: return
        // While it rings, the call's signaling gets ready: an answer then only joins.
        if (here && _ringing.value?.nid == ring.nid) container.calls.prepare(ring.token, connect = true)
        // Tried again while it rings: a cold start may have no network for a moment.
        var room = session.rooms.room(ring.token)
        while (room == null) {
            if (_ringing.value?.nid != ring.nid) return
            session.rooms.refresh()
            room = session.rooms.room(ring.token)
            if (room == null) delay(REFINE_RETRY_MS)
        }
        if (_ringing.value?.nid != ring.nid) return
        val oneToOne = room.isOneToOne
        val named = ring.copy(
            callerName = room.displayName.ifBlank { ring.callerName },
            callerUserId = if (oneToOne) room.partnerUserId else "",
            oneToOne = oneToOne,
        )
        if (named != ring) {
            _ringing.value = named
            postAgain(named)
        }
        container.calls.ringInSystem(ring.nid, ring.token, named.callerName)
        val url = when {
            !oneToOne -> session.client.roomAvatarUrl(room.token, room.avatarVersion)
            room.partnerUserId.isNotEmpty() -> session.client.userAvatarUrl(room.partnerUserId, 256)
            else -> return
        }
        val picture = withTimeoutOrNull(AVATAR_WAIT_MS) { loadAvatar(session, url) } ?: return
        if (_ringing.value?.nid != ring.nid) return
        avatar = picture
        postAgain(_ringing.value ?: return)
    }

    private suspend fun loadAvatar(session: TalkSession, url: String): Bitmap? = try {
        val request = authorizedImage(appContext, url, session.client.authorizationHeader)
            .newBuilder()
            .size(256)
            .allowHardware(false)
            .transformations(CircleCropTransformation())
            .build()
        (SingletonImageLoader.get(appContext).execute(request) as? SuccessResult)?.image?.toBitmap()
    } catch (e: Exception) {
        null
    }

    private fun missed(ring: Ringing) {
        val now = _ringing.value?.takeIf { it.nid == ring.nid } ?: ring
        stopRinging(cause = DisconnectCause.MISSED)
        logMissed(now.token, now.slot)
        // A group call may still be running: offer it, don't call it missed.
        if (now.oneToOne == false) offerJoin(now) else CallNotifications.showMissed(appContext, now.nid, now.token, now.callerName, busy = false, slot = now.slot)
    }

    /**
     * A group call the user did not answer: a quiet "Join" notification, kept while the call runs
     * (`notification-state` every 15 s) and taken down when it is over, when the user is in it
     * (here or on another device), or after [JOIN_KEEP_MS] at most.
     */
    private fun offerJoin(ring: Ringing) {
        clearJoin()
        joinNid = ring.nid
        joinSlot = ring.slot
        CallNotifications.showGroupJoin(appContext, ring.nid, ring.token, ring.callerName, JOIN_KEEP_MS, ring.slot)
        joinWatch = scope.launch {
            val until = System.currentTimeMillis() + JOIN_KEEP_MS
            while (System.currentTimeMillis() < until) {
                delay(JOIN_POLL_MS)
                if (container.calls.current.value?.token == ring.token) break
                val session = (if (ring.slot == container.slot.value) container.session else container.others.session(ring.slot)) ?: continue
                if (container.accounts.of(ring.slot) == null) break
                if (!session.capabilities.callNotificationState) continue
                val state = try {
                    withTimeoutOrNull(REQUEST_WAIT_MS) { session.client.callNotificationState(ring.token) }
                } catch (e: TalkError) {
                    null
                }
                if (state == NotificationState.Missed || state == NotificationState.Gone || state == NotificationState.Forbidden) break
            }
            CallNotifications.cancel(appContext, ring.nid, ring.slot)
            if (joinNid == ring.nid) joinNid = 0L
        }
    }

    private fun clearJoin() {
        joinWatch?.cancel()
        joinWatch = null
        if (joinNid != 0L) CallNotifications.cancel(appContext, joinNid, joinSlot)
        joinNid = 0L
    }

    /** [keepPrep]: answered, the call takes over the signaling made ready while it rang, and the system's call; else that ends with [cause]. */
    private fun stopRinging(keepPrep: Boolean = false, cause: Int = DisconnectCause.REMOTE) {
        val ring = _ringing.value
        _ringing.value = null
        if (ring != null) container.calls.timeline.step(if (keepPrep) "ringing stopped: answered" else "ringing stopped")
        if (ring != null && !keepPrep) {
            container.calls.unprepare(ring.token)
            container.calls.ringOver(ring.token, cause)
        }
        job?.cancel()
        job = null
        refineJob?.cancel()
        refineJob = null
        avatar = null
        CallNotifications.cancelRing(appContext)
    }

    // The ringing notification is a CallStyle one with a full-screen intent, which Android shows
    // even where ordinary notifications are off for the app.
    @SuppressLint("MissingPermission")
    private fun post(ring: Ringing) {
        CallNotifications.ensureChannels(appContext)
        try {
            NotificationManagerCompat.from(appContext).notify(CallNotifications.RING_ID, CallNotifications.incoming(appContext, ring, avatar))
        } catch (e: Exception) {
            Log.w(TAG, "the ringing notification was refused (${e::class.simpleName})")
        }
    }

    private suspend fun awaitSession(): TalkSession? {
        val state = withTimeoutOrNull(SESSION_WAIT_MS) { container.sessionState.first { it is SessionState.SignedIn || it is SessionState.SignedOut } }
        return (state as? SessionState.SignedIn)?.session
    }

    companion object {
        private const val TAG = "TalqCall"
        const val RING_TIMEOUT_MS = 45_000L
        private const val POLL_MS = 3_000L
        private const val ALERT_GAP_MS = 2_000L
        private const val SESSION_WAIT_MS = 40_000L
        private const val RESTORE_GAP_MS = 10_000L
        private const val AVATAR_WAIT_MS = 10_000L
        private const val REQUEST_WAIT_MS = 5_000L
        private const val REFINE_RETRY_MS = 5_000L
        private const val JOIN_POLL_MS = 15_000L
        private const val JOIN_KEEP_MS = 4 * 60 * 60 * 1000L
    }
}
