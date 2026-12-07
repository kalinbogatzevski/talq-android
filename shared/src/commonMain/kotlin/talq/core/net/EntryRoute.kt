package talq.core.net

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

/**
 * Where one account's requests go now, among its entry points (see [EntryPoints]): the active entry, the
 * entries held down, and the 401 rule ([Door401Check]). One per account, kept by the app across the session
 * and its re-opens (a failed start must not forget a door's unconfirmed 401). Every HTTP client of the account
 * that opts in reads it just before a request leaves (the platform's interceptor) and reports what came back;
 * the app's entry watch ([listener]) does the checks, the timing and the switching.
 *
 * Only made for an account that has doors, or that is on its organisation's server (then it is inert until a door is
 * listed and taken: nothing is rewritten, reported or checked while [EntryPoints.hasDoors] is false; spec 5.15 rule 2,
 * a door a refreshed file adds is used from its Use tap on). Without either no route exists and nothing of this runs.
 * Thread-safe: the state is one immutable [EntryState], swapped whole.
 */
class EntryRoute(
    points: EntryPoints,
    /**
     * Test builds only (the override's pin, spec 5.14): the one entry every request goes through while the list holds
     * it, whatever the checks find; a door's 401 is probed through it too ([door401ProbeVia]). Null, always in a release
     * build: the entry is chosen automatically. Kept as an origin, so a refreshed list cannot move it onto another entry.
     */
    private val pin: EntryOrigin? = null,
    private val logSink: (String) -> Unit = {},
) {
    private val _state = MutableStateFlow(EntryState(points, active = pinIn(points) ?: 0))

    /** The state as one snapshot: the list, the active entry and the holds always belong together. */
    val state: StateFlow<EntryState> = _state.asStateFlow()

    val points: EntryPoints get() = _state.value.points

    /**
     * The entry the test override pins, in the list as it is now; null: chosen automatically. While it is set the app
     * runs no choice of its own (no start race, no failover, no way back home); the 401 rule still holds, and its one
     * probe per hold-down goes through the pinned entry.
     */
    val pinned: Int? get() = pinIn(_state.value.points)

    /** The app's entry watch: told what the HTTP clients saw, and of a door taken at start. */
    @Volatile
    var listener: EntryListener? = null

    /** The phone has no network at all: nothing found dead now is held against an entry. Set by the app. */
    @Volatile
    var offline: Boolean = false

    /**
     * A call rings or runs, or a room join waits for its call join (D9). The one switch the route makes by itself, to
     * the entry that carried the password after a door's 401 (rule 13), waits for the call's end then, with the stop
     * kept on ([EntryState.heldMove]; the app's entry watch calls [endHeldMove] when the call ends). Set by the app.
     */
    @Volatile
    var callBusy: () -> Boolean = { false }

    /**
     * A start (restore) is choosing the entry itself and reads its own requests' outcomes: the app's entry watch
     * starts no round of its own on them meanwhile, so the two never probe and switch side by side.
     */
    @Volatile
    var starting: Boolean = false

    /**
     * The HTTP stack's own pool of connections, shared by the account's clients (OkHttp's on Android), and
     * what empties it. A switch closes the idle connections, so none to the entry left behind is used again.
     */
    @Volatile
    var connectionPool: Any? = null

    @Volatile
    var evictConnections: (() -> Unit)? = null

    private val prober = lazy { EntryProber() }

    /** Milliseconds on a clock that is never set back; every time in [state] is on it. */
    fun now(): Long = CLOCK.elapsedNow().inWholeMilliseconds

    fun log(line: String) {
        try {
            logSink(line)
        } catch (_: Throwable) {
        }
    }

    /** Releases the health checks' own HTTP client. */
    fun close() {
        if (prober.isInitialized()) prober.value.close()
    }

    // ---------------------------------------------------------------- what the interceptor asks and tells

    /**
     * Where a request to [url] goes: rule U3 (a door's URL back to home first), then U1 (home's origin swapped
     * for the active entry's). Null when [url] is not aimed at this account's server, or there are no doors:
     * then it leaves as it is and judges nothing. [EntryPlan.blocked]: a door's 401 is not confirmed yet, or it was
     * cleared through another entry while a call holds the move there ([EntryState.heldMove]), so a request that
     * carries the password may not go to the server now (rule 10: the interceptor holds back only those; a request
     * without credentials, a public page, goes as usual).
     */
    fun plan(url: String): EntryPlan? {
        val s = _state.value
        val points = s.points
        if (!points.hasDoors) return null
        val home = points.toHome(url)
        if (points.indexOf(home) != 0) return null
        val sent = points.toEntry(home, s.active)
        return EntryPlan(sent, points.indexOf(sent), s.door401.active || s.heldMove != null)
    }

    /**
     * What came back for a request sent through entry [index]. Answers that settle the 401 rule are applied here,
     * on the HTTP thread, BEFORE the answer reaches whoever asked: a screen that reads a 401 must already find
     * it recorded. Everything else goes to the [listener]. [authenticatedUser]: the request was GET cloud/user with
     * the Authorization header. Only such a 2xx shows the password works (rule 9): it ends every hold on [index]
     * (desktop's onAuthenticatedOk) and clears an open 401 check. A 2xx to anything else proves nothing, whenever it
     * was sent: a door that drops the header still gets 200 on a route the server serves without a login.
     */
    fun report(index: Int, reply: EntryReply, authenticatedUser: Boolean = false) {
        val points = _state.value.points
        if (!points.hasDoors || index !in 0 until points.size) return
        val reading = readEntryReply(reply, viaDoor = index > 0, hasDoors = true)
        val settled = when (reading) {
            EntryReading.Door401, EntryReading.Refused -> on401(index)
            EntryReading.Answered -> if (authenticatedUser && reply is EntryReply.Status && reply.code in 200..299) {
                release(index, points)
                authenticatedOk(index)
            } else {
                null
            }
            else -> null
        }
        tell { it.onReading(this, index, reading) }
        if (settled != null) tell { it.onDoor401(this, settled.outcome, settled.door, index) }
    }

    /**
     * Whether a 401 may be acted on (sign-out, wipe): always without doors; with doors, not while a door's 401 waits
     * for its check (D10, rule 8). Nothing sticks: a door's 401 reaches the app as a real one only through the
     * Confirmed outcome of the check it opened ([EntryListener.onDoor401]), which signs out by itself.
     */
    fun mayActOn401(): Boolean {
        val s = _state.value
        return !s.points.hasDoors || !s.door401.active
    }

    // ---------------------------------------------------------------- the app's side

    /**
     * Entry [index] (0 = home) is used from now on. False when it already was (no switch line then), or there is no
     * such entry. Taking a door still held for a 401 turns the 401 rule's stop on again (rule 11): it carries nothing
     * authenticated but one probe per hold-down, the first at once, until the password passes it.
     */
    fun switchTo(index: Int, reason: EntrySwitchReason): Boolean {
        var from = -1
        var points: EntryPoints? = null
        _state.update { s ->
            if (!canSwitch(s, index)) {
                from = -1
                points = null
                s
            } else {
                from = s.active
                points = s.points
                moved(s, index)
            }
        }
        val p = points ?: return false
        switched(p, from, index, reason)
        return true
    }

    /**
     * The call that held a move after a cleared 401 has ended (rule 13): the app goes to the entry that carried the
     * password, when the list still names it, and the stop kept on for that move is lifted either way. False when no
     * move was held: nothing changed.
     */
    fun endHeldMove(): Boolean {
        var held = false
        var from = -1
        var to = -1
        var points: EntryPoints? = null
        _state.update { s ->
            val target = s.heldMove
            if (target == null) {
                held = false
                from = -1
                to = -1
                points = null
                s
            } else {
                held = true
                points = s.points
                val index = s.points.indexOf(target)
                if (canSwitch(s, index)) {
                    from = s.active
                    to = index
                    moved(s, index)
                } else {
                    from = -1
                    to = -1
                    s.copy(heldMove = null)
                }
            }
        }
        val p = points
        if (from >= 0 && p != null) switched(p, from, to, EntrySwitchReason.Door401)
        return held
    }

    /** A door taken at start: [home] is home's first request when it is still on its way (a provisional door). */
    fun startedOnDoor(door: Int, home: Deferred<HomeAtStart>?) {
        tell { it.onStart(this, door, home) }
    }

    fun isHeld(index: Int): Boolean = _state.value.holds[index]?.isHeld(now()) == true

    /** Entry [index] answered 401 through it and the password has not passed it since (see [EntryHold.forDoor401]). */
    fun heldFor401(index: Int): Boolean = _state.value.holds[index]?.forDoor401 == true

    /** Entry [index] was found dead: not chosen for a while (60 s, doubling, at most 15 min). */
    fun hold(index: Int, reason: EntryHeldReason) = hold(index, reason, _state.value.points)

    /**
     * GET <entry>/status.php through entry [index], logged, and its hold set or ended by what it found. A
     * "maintenance" answer changes no hold: every entry would say the same. A healthy answer ends a dead or
     * trusted-domain hold, never a door-401 one (rule 11: status.php carries no password).
     */
    suspend fun check(index: Int, why: EntryProbeWhy): EntryProbeResult {
        val points = _state.value.points
        val url = points.urls.getOrNull(index) ?: return EntryProbeResult(EntryHealth.Dead, 0)
        val result = prober.value.health(url)
        log(entryProbeLine(points.logHost(index), result.health == EntryHealth.Healthy, result.ms, why))
        // For Diagnostics (spec 5.12): what each entry's last check found, and when. Keyed by its address, so a
        // refreshed list needs no remapping.
        val mark = EntryCheckMark(result.health, result.ms, now())
        _state.update { it.copy(checks = it.checks + (url to mark)) }
        when (result.health) {
            EntryHealth.Healthy -> release(index, points, keepDoor401 = true)
            EntryHealth.Dead -> hold(index, if (result.trustedDomain) EntryHeldReason.TrustedDomain else EntryHeldReason.Dead, points)
            EntryHealth.Maintenance -> Unit
        }
        return result
    }

    /**
     * The one probe of this hold-down after a door's 401, when it is due ([Door401Check.probeDue]): GET cloud/user
     * with [authorization], 5 s in all, through home, else another door that is not held, else the same door; while
     * the test override pins an entry, through that entry only (as desktop: a success elsewhere would clear the 401 and
     * send the pinned door's refused requests again, round after round). Null when none is due. A probe with no HTTP
     * answer holds its target dead, so the next one goes elsewhere (rule 12). A 2xx through another entry than the door
     * moves the app there in the same step, unless a call holds it (rule 13: then the stop stays on until the move, at
     * the call's end). Logs the `[ENTRY] door401` line when it settles the 401 either way.
     */
    suspend fun probeDoor401(authorization: String): Door401Probe? {
        val s = _state.value
        if (!s.door401.probeDue(now())) return null
        val door = s.door401.door
        // Rules 11 and 12: a door still held for an earlier 401 is passed over even after its hold-down has run out (its
        // own 401 would confirm this one and sign out). The entry whose last probe got no HTTP answer is passed over once:
        // its dead hold and the probe's wait both start at 60 s and double, so the hold has always run out when the next
        // probe is due, and every probe would go to that same unreachable entry (home, mostly) and never to the door,
        // which may work again (desktop's m_authProbeMissed).
        val via = door401ProbeTarget(s.door401, s.holds, s.points.size, now(), pinned = pinIn(s.points))
        val url = s.points.urls.getOrNull(via) ?: return null
        _state.update { it.copy(door401 = it.door401.probeSent()) }
        val reply = prober.value.user(url, authorization)
        if (reply !is EntryReply.Status) hold(via, EntryHeldReason.Dead, s.points)
        val callFree = !callBusy()
        var step: Door401Step? = null
        var probes = 0
        var movedFrom = -1
        _state.update { st ->
            if (!st.door401.active || st.door401.door != door) {
                step = null
                movedFrom = -1
                st
            } else {
                probes = st.door401.probes
                val next = st.door401.onProbeResult(via, reply, now())
                step = next
                val cleared = next.outcome == Door401Outcome.Cleared
                val move = cleared && movesTo(st, via)
                val to = if (move && callFree) via else -1
                movedFrom = if (to >= 0) st.active else -1
                st.copy(
                    door401 = next.check,
                    active = if (to >= 0) to else st.active,
                    heldMove = if (!cleared) st.heldMove else if (move && !callFree) st.points.origin(via) else null,
                )
            }
        }
        val outcome = step?.outcome ?: return null
        // The password went through [via]: every hold on it ends, a door-401 one included (desktop's onAuthenticatedOk).
        // Otherwise a door that cleared its own 401 would stay "set aside", and the app would leave the very way in that
        // just carried the password.
        if (outcome == Door401Outcome.Cleared) release(via, s.points)
        if (movedFrom >= 0) switched(s.points, movedFrom, via, EntrySwitchReason.Door401)
        if (outcome != Door401Outcome.Unconfirmed) {
            log(entryDoor401Line(s.points.logHost(door), if (outcome == Door401Outcome.Confirmed) s.points.logHost(via) else null, probes))
        }
        return Door401Probe(outcome, door, via)
    }

    /** What this network remembers (Android keeps the choice per network, in memory only). */
    fun memo(): EntryMemo = _state.value.let { EntryMemo(it.points, it.active) }

    /**
     * The phone moved to another network (rule 20): dead and trusted-domain holds end (they were about the network
     * left behind); a door-401 hold and an open 401 check stay, since a door that drops the password drops it on every
     * network. Then the entry [memo] remembered of the network moved to (null: nothing, start from home), when it was
     * made for the same list.
     */
    fun recall(memo: EntryMemo?, reason: EntrySwitchReason) {
        val points = _state.value.points
        val usable = memo?.takeIf { it.points.urls == points.urls }
        _state.update { s -> s.copy(holds = s.holds.filterValues { it.forDoor401 }) }
        switchTo(usable?.active ?: 0, reason)
    }

    /**
     * The organisation's list changed (a refreshed brand file, a tap that took a door). A door no longer listed is
     * never used again (rule 3): when it was the active entry, home takes over at once (logged as a start-up switch;
     * even during a call, the cookie keeps the session), its holds go, and a 401 check open for it ends with no verdict,
     * so nobody is signed out. Holds and an open 401 check of doors still listed are kept, by address.
     */
    fun replacePoints(next: EntryPoints): EntryListChange {
        if (_state.value.points.urls == next.urls) return EntryListChange(left = false, door401Ended = false)
        var before: EntryState? = null
        var after: EntryState? = null
        _state.update { s ->
            fun map(i: Int): Int = s.points.origin(i)?.let { next.indexOf(it) } ?: -1
            // A pinned entry stays in use while the new list holds it (test builds only).
            val active = pinIn(next) ?: map(s.active).coerceAtLeast(0)
            val holds = HashMap<Int, EntryHold>()
            for ((i, h) in s.holds) map(i).takeIf { it >= 0 }?.let { holds[it] = h }
            val door = if (s.door401.active) map(s.door401.door) else -1
            // A move a call holds (rule 13) stays while the app is still on the entry it would leave and the list still
            // has doors; leaving a dropped door, or home alone, ends it (then nothing goes through the door that refused
            // the password). A target the list no longer names is kept: the call's end then only lifts the stop.
            val stays = map(s.active) == active
            val n = s.copy(
                points = next,
                active = active,
                holds = holds,
                door401 = if (door > 0) s.door401.copy(door = door, missed = map(s.door401.missed)) else Door401Check(),
                heldMove = s.heldMove?.takeIf { next.hasDoors && stays && next.indexOf(it) != active },
            )
            before = s
            after = n
            n
        }
        val was = checkNotNull(before)
        val now = checkNotNull(after)
        val left = was.points.origin(was.active) != now.points.origin(now.active)
        if (left) {
            log(entrySwitchLine(was.points.logHost(was.active), now.points.logHost(now.active), EntrySwitchReason.Startup))
            evict()
        }
        val stopEnded = (was.door401.active && !now.door401.active) || (was.heldMove != null && now.heldMove == null)
        return EntryListChange(left, door401Ended = stopEnded)
    }

    // ---------------------------------------------------------------- inside

    private fun pinIn(points: EntryPoints): Int? = pin?.let { points.indexOf(it) }?.takeIf { it >= 0 }

    private fun hold(index: Int, reason: EntryHeldReason, points: EntryPoints) {
        // With no network at all nothing can be judged: no hold, no line (rule 25).
        if (offline) return
        var held: EntryHold? = null
        _state.update { s ->
            if (s.points !== points || index !in 0 until s.points.size) {
                held = null
                s
            } else {
                val h = holdEntry(s.holds[index], now(), reason)
                held = h
                s.copy(holds = s.holds + (index to h))
            }
        }
        held?.let { log(entryHeldLine(points.logHost(index), it.forMs, it.reason)) }
    }

    /** Entry [index]'s hold ends; with [keepDoor401], not a door-401 one. */
    private fun release(index: Int, points: EntryPoints, keepDoor401: Boolean = false) {
        _state.update { s ->
            val h = s.holds[index]
            if (s.points !== points || h == null || (keepDoor401 && h.forDoor401)) s else s.copy(holds = s.holds - index)
        }
    }

    private fun switched(points: EntryPoints, from: Int, to: Int, reason: EntrySwitchReason) {
        log(entrySwitchLine(points.logHost(from), points.logHost(to), reason))
        evict()
    }

    private fun evict() {
        try {
            evictConnections?.invoke()
        } catch (_: Throwable) {
        }
    }

    /** Whether entry [index] can become the active one in [s]: listed, not in use already, and allowed by a pin. */
    private fun canSwitch(s: EntryState, index: Int): Boolean {
        val pinnedHere = pinIn(s.points)
        return index in 0 until s.points.size && s.active != index && (pinnedHere == null || pinnedHere == index)
    }

    /**
     * [s] with entry [index] in use. Taking a door still held for a 401 turns the 401 rule's stop on again (rule 11); a
     * move a call held ends with any switch.
     */
    private fun moved(s: EntryState, index: Int): EntryState {
        val reopen = index > 0 && !s.door401.active && s.holds[index]?.forDoor401 == true
        return s.copy(
            active = index,
            door401 = if (reopen) Door401Check(door = index, nextProbeAtMs = now()) else s.door401,
            heldMove = null,
        )
    }

    /**
     * Whether a cleared 401 moves the app (rule 13) to [via], the entry that carried the password: when it is another
     * than the door that gave the 401 and than the one in use, and no pin forbids it. Through the door itself the door
     * just stays, its hold ended. A call that rings or runs only defers the move ([EntryState.heldMove]).
     */
    private fun movesTo(s: EntryState, via: Int): Boolean {
        val pinned = pinIn(s.points)
        return via != s.door401.door && via != s.active && via in 0 until s.points.size && (pinned == null || pinned == via)
    }

    /**
     * A 401 through entry [via]: what it settled about a door's 401 check, or null when it settled nothing (it opened
     * the check, came through the same door again, or came through home with no check open, which the screens act on
     * as they always did).
     */
    private fun on401(via: Int): Door401Settled? {
        var step: Door401Step? = null
        var before = Door401Check()
        _state.update { s ->
            before = s.door401
            val next = s.door401.on401(via, now())
            step = next
            s.copy(door401 = next.check)
        }
        val next = step ?: return null
        if (!before.active && next.check.active) {
            // The door is held down and authenticated traffic waits for the probe.
            hold(via, EntryHeldReason.Door401)
            return null
        }
        if (before.active && next.outcome == Door401Outcome.Confirmed) {
            log(entryDoor401Line(_state.value.points.logHost(before.door), _state.value.points.logHost(via), before.probes))
            return Door401Settled(Door401Outcome.Confirmed, before.door)
        }
        return null
    }

    /** A GET cloud/user with the password got a 2xx through [via]: an open 401 check ends Cleared (rule 9). */
    private fun authenticatedOk(via: Int): Door401Settled? {
        if (!_state.value.door401.active) return null
        val callFree = !callBusy()
        var cleared: Door401Check? = null
        var movedFrom = -1
        var points: EntryPoints? = null
        _state.update { s ->
            if (!s.door401.active) {
                cleared = null
                movedFrom = -1
                s
            } else {
                cleared = s.door401
                points = s.points
                // Rule 13: requests go where the password worked from this very update, so none goes through the door that
                // strips it first (each would count as a failed login). A call defers the move, and the stop stays on
                // until then (heldMove).
                val move = movesTo(s, via)
                val to = if (move && callFree) via else -1
                movedFrom = if (to >= 0) s.active else -1
                s.copy(
                    door401 = Door401Check(),
                    active = if (to >= 0) to else s.active,
                    heldMove = if (move && !callFree) s.points.origin(via) else null,
                )
            }
        }
        val was = cleared ?: return null
        val p = checkNotNull(points)
        if (movedFrom >= 0) switched(p, movedFrom, via, EntrySwitchReason.Door401)
        log(entryDoor401Line(p.logHost(was.door), null, was.probes))
        return Door401Settled(Door401Outcome.Cleared, was.door)
    }

    private inline fun tell(block: (EntryListener) -> Unit) {
        val l = listener ?: return
        try {
            block(l)
        } catch (_: Throwable) {
        }
    }

    /** What an ordinary answer settled about the 401 check of [door]. */
    private class Door401Settled(val outcome: Door401Outcome, val door: Int)

    private companion object {
        val CLOCK = TimeSource.Monotonic.markNow()
    }
}

/**
 * One account's entry state as one snapshot. [active]: the entry requests go through (0 = home). [holds]:
 * entries held down, by index. [door401]: the 401 check (D10), open while a door's 401 waits for its verdict.
 */
data class EntryState(
    val points: EntryPoints,
    val active: Int = 0,
    val holds: Map<Int, EntryHold> = emptyMap(),
    val door401: Door401Check = Door401Check(),
    /** Each entry's last health check, by its address (see [EntryCheckMark]). */
    val checks: Map<String, EntryCheckMark> = emptyMap(),
    /**
     * A door's 401 cleared through this entry while a call held the move there (rule 13); null: none. Until the move, at
     * the call's end ([EntryRoute.endHeldMove]), requests that carry the password keep waiting ([EntryPlan.blocked]), as
     * on desktop: lifted now, the app's reload would send the password through the door that refuses it, one failed
     * login each, for the whole call. By address, so a refreshed list keeps it.
     */
    val heldMove: EntryOrigin? = null,
)

/** One entry's last health check, as Diagnostics shows it: what it found, its round trip, and when ([EntryRoute.now]). */
data class EntryCheckMark(val health: EntryHealth, val ms: Long, val atMs: Long)

/** Where one request goes: [url] on the wire, through entry [index]; [blocked]: one that carries the password may not go now. */
class EntryPlan(val url: String, val index: Int, val blocked: Boolean)

/** What one network remembers: the entry used there, for the list it was chosen from. */
class EntryMemo(val points: EntryPoints, val active: Int)

/**
 * What [EntryRoute.replacePoints] changed: [left] the entry in use was dropped; [door401Ended] the stop of a door's 401
 * ended with it (the 401 check's door was dropped, or a move a call held no longer applies).
 */
class EntryListChange(val left: Boolean, val door401Ended: Boolean)

/** What a probe after a door's 401 showed ([outcome]), for the check of [door], sent through entry [via]. */
class Door401Probe(val outcome: Door401Outcome, val door: Int, val via: Int)

/** The app's entry watch, as an [EntryRoute] sees it. Every call may come on an HTTP thread: hand the work off. */
interface EntryListener {
    /** What one answer through entry [index] meant (see [readEntryReply]). */
    fun onReading(route: EntryRoute, index: Int, reading: EntryReading)

    /**
     * The 401 check of [door] ended by an ordinary answer through entry [via] (not by the probe, whose caller learns
     * it): Confirmed (sign out, as a 401 through home does) or Cleared (a "server answers again" edge; the route has
     * moved to [via] unless a call held it: then the stop stays on, and the edge waits, until [EntryRoute.endHeldMove]).
     */
    fun onDoor401(route: EntryRoute, outcome: Door401Outcome, door: Int, via: Int)

    /**
     * The start went on through [door]: provisionally while [home] (home's first request) is still on its way, or
     * for good when it is null (home had failed).
     */
    fun onStart(route: EntryRoute, door: Int, home: Deferred<HomeAtStart>?)
}
