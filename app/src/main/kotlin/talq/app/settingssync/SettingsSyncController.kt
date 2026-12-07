package talq.app.settingssync

import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import talq.app.SessionState
import talq.app.folders.formatLastSynced
import talq.core.folders.FolderRemote
import talq.core.folders.FolderSyncPause
import talq.core.folders.FolderSyncState
import talq.core.folders.FolderSyncTiming
import talq.core.folders.SelfInconsistent412Tracker
import talq.core.folders.accountScopeKey
import talq.core.folders.folderSyncPauseName
import talq.core.folders.isScopeKey
import talq.core.folders.nextBackoffMs
import talq.core.repo.TalkSession
import talq.core.settingssync.SETTING_MESSAGE_SOUND
import talq.core.settingssync.SETTING_RINGTONE
import talq.core.settingssync.SettingValue
import talq.core.settingssync.SettingsCycleEnd
import talq.core.settingssync.SettingsLocal
import talq.core.settingssync.SettingsSidecarEntry
import talq.core.settingssync.androidCanShow
import talq.core.settingssync.decodeSettingsSidecar
import talq.core.settingssync.deviceIdFrom
import talq.core.settingssync.encodeSettingsSidecar
import talq.core.settingssync.isDeviceId
import talq.core.settingssync.runSettingsSyncCycle
import talq.core.settingssync.settingsPushPending
import talq.core.settingssync.settingsSyncCycleLine
import talq.core.settingssync.takeSettingsSnapshot
import java.security.SecureRandom
import kotlin.math.roundToLong
import kotlin.random.Random

/**
 * "Keep my settings in sync" (#67): the theme, the chat background, the list's order and filter, the
 * message sound and the ringtone, kept the same on every TalQ app of the user that has it on, through
 * ONE small hidden file in the user's own Nextcloud Files (/.talq-settings.json), shared with TalQ for
 * desktop. The file, the merge and the cycle are the shared core's (talq.core.settingssync); this class
 * is everything around them: the switch, the triggers and their gaps, the backoff, the pauses, the
 * sidecar, the device id and the status for Settings. It never shows anything, and it is independent of
 * folder sync (its own file, requests, timers and state), built from the same blocks.
 *
 * MAIN THREAD ONLY ([scope] is the container's). One chain at a time; [gen] is bumped by attach, detach,
 * disable and enable, and everything that comes back from a chain checks it.
 *
 * OFF BY DEFAULT, PER ACCOUNT, also in organisation mode. SharedPreferences `settings_sync`:
 * `<scopeKey>.enabled`, `<scopeKey>.sidecar` (what this device last agreed with the file), `device_id`
 * (16 random hex digits, the `by` of every change this phone writes into the file; only a tie-breaker).
 * The device id goes WITH the sidecar (sign-out, switch off or on, refused, another account attached) and a
 * new one is made when next needed, so one id never appears in two accounts' files: the same id in both
 * would show that the two accounts were used on one phone. A new id is harmless: a forgotten sidecar makes
 * the next cycle a first contact, where the file wins, and no rule but the tie-break reads `by`.
 * Nothing leaves the phone while the switch is off.
 *
 * THE RULES THAT KEEP A CHANGE FROM BEING LOST OR SENT WRONGLY:
 *  - Turning it on is a FIRST CONTACT: the sidecar is deleted, so the file wins for every key it has.
 *  - Turning it off, and signing out, delete the sidecar too (the next turn-on or sign-in is a first
 *    contact); quitting and process death keep it. A sidecar left from another account would turn the
 *    values taken from that account's file into changes made here, so none is kept for anyone else.
 *  - A change here is FOUND by comparing the stored setting with the sidecar, never by trusting the
 *    nudges alone; a nudge only arms the debounce and notes the time of the change.
 *  - Write order in a cycle: upload, then apply, then the sidecar; an apply counts only once it is
 *    stored no later than the sidecar (a failed write, or a sound whose channels still hold
 *    notifications or carry the person's own settings, is held for the next cycle; the last of these
 *    is named on the status line, see [SettingsSyncStatus.keptSounds]).
 *
 * THE TRIGGERS (folder sync's, with the platform's limits: nothing runs this app in the background):
 * 3 s after sign-in when in front; coming to the front (2 min gap); leaving it when a change is pending
 * (15 s gap); 10 s after the last change (60 s at most); the 10 min poll only while in front; the network
 * back (AppContainer's watch) when waiting or pending; the switch; "Sync now". While paused, no automatic
 * trigger starts a cycle (but the slow step of QuotaFull).
 */
class SettingsSyncController(
    context: Context,
    private val scope: CoroutineScope,
    private val native: SettingsNative,
) {
    private val prefs = context.applicationContext.getSharedPreferences("settings_sync", Context.MODE_PRIVATE)
    private val timing = FolderSyncTiming()

    /** What started a cycle: its log origin and its rules about pauses. */
    private enum class Origin { Button, Automatic, SwitchOn }

    private enum class Trigger(val logName: String) {
        Login("login"),
        Activation("activation"),
        Deactivation("deactivation"),
        Edit("edit"),
        Reachability("reachability"),
        Poll("poll"),
        Backoff("backoff"),
        SlowStep("slow-step"),
    }

    /** The cycle summary line the chain in flight owes (one per chain, whatever ends it). */
    private class CycleLog {
        var open = false
        var origin = Origin.Automatic
        var trigger = Trigger.Poll
        var startedAt = 0L
        var requests = 0
        var lastStatus = -1
        var applied = 0
        var held = 0
    }

    /** A single-shot (or repeating) timer that fires [trigger] on the main thread. */
    private inner class Timer(private val trigger: Trigger, private val repeating: Boolean = false) {
        private var armedJob: Job? = null

        fun start(ms: Long) {
            armedJob?.cancel()
            // At least 1 ms, so the body always suspends before it fires (never inside start()).
            val wait = ms.coerceIn(1L, Int.MAX_VALUE.toLong())
            armedJob = scope.launch(Dispatchers.Main) {
                while (true) {
                    delay(wait)
                    if (!repeating) armedJob = null
                    fire(trigger)
                    if (!repeating) break
                }
            }
        }

        fun stop() {
            armedJob?.cancel()
            armedJob = null
        }
    }

    // ------------------------------------------------------------------------------ state

    private val _status = MutableStateFlow(SettingsSyncStatus())

    /** What Settings shows. */
    val status: StateFlow<SettingsSyncStatus> = _status.asStateFlow()

    private var attachedSession: TalkSession? = null
    private var attached = false
    private var enabled = false
    private var scopeKey = ""
    /** The account's WebDAV client, made on first use. */
    private var remote: (() -> FolderRemote)? = null
    private var gen = 0L
    private var chain: Job? = null
    private var inFlight = false

    private var state = FolderSyncState.Off
    private var pause = FolderSyncPause.None
    private var accountNotReady = false
    /** The switch was just turned on: a 401/403 in the first cycle turns it back off. */
    private var firstAfterEnable = false
    private var refusalText = ""
    private var lastSyncedMs = 0L
    private var failures = 0
    private val tracker = SelfInconsistent412Tracker()
    private var log = CycleLog()

    /** What this device last agreed with the file (null: none, the next cycle is a first contact). */
    private var sidecar: Map<String, SettingsSidecarEntry>? = null

    /** When each key was last changed here (wall clock), from the nudges; in memory only. */
    private val changedAt = HashMap<String, Long>()

    /** The values this chain is applying: their setters nudge too, and that is no change made here. */
    private val applying = HashMap<String, SettingValue>()

    /** The sound keys this chain did not take, to keep the phone's own settings for their channels. */
    private val keptThisChain = HashSet<String>()

    /**
     * The keys this chain did not even try because the app holds them now (the ringtone while a call
     * rings or runs): their channels were not looked at, so what the last cycle found for them still stands.
     */
    private val appHeldThisChain = HashSet<String>()

    /**
     * The kept sound keys ([keptThisChain]) the last recorded cycle held: the status line says so while
     * there are any. Judged afresh by every cycle that ends synced, so it goes once the file no longer
     * asks for such a sound, the user picks one here (a pick makes the channels anew, so the settings kept
     * went with the old ones), or the apply lands. A key held only because the app holds it now keeps what
     * the cycle before found: a call must not take the sentence away while its reason is still there.
     */
    private var keptSounds: Set<String> = emptySet()

    private val loginTimer = Timer(Trigger.Login)
    private val pollTimer = Timer(Trigger.Poll, repeating = true)
    private val editTimer = Timer(Trigger.Edit)
    private val backoffTimer = Timer(Trigger.Backoff)
    private val slowStepTimer = Timer(Trigger.SlowStep)
    /** A reachability edge that came inside the backoff override gap, judged again when it has passed. */
    private val reachabilityTimer = Timer(Trigger.Reachability)
    private var backoff = false
    private var lastAttemptAt: Long? = null
    private var editClockStartedAt: Long? = null
    private var editDuringFlight = false
    private var foreground = false
    private val dueInFront = LinkedHashSet<Trigger>()

    init {
        // For the controller's whole life; the handler ignores everything while the switch is off.
        native.collectChanges(scope) { key -> onLocalChange(key) }
    }

    private fun now(): Long = SystemClock.elapsedRealtime()

    // ------------------------------------------------------------------------------ the account

    /** Follows the session for as long as the process lives (independently of the folder store). */
    suspend fun run(states: StateFlow<SessionState>) {
        states.collect { s ->
            when (s) {
                is SessionState.SignedIn -> attachTo(s.session)
                SessionState.SignedOut -> detach()
                // Being checked, or not reached: nothing to sync with yet.
                else -> Unit
            }
        }
    }

    private fun attachTo(session: TalkSession) {
        if (attached && attachedSession === session) return
        // The canonical user id, never the login name; no key means no sync rather than a guess.
        val key = accountScopeKey(session.credentials.server, session.user.userId)
        if (!isScopeKey(key)) {
            Log.w(TAG, "SettingsSync: no account identity yet; settings sync stays off")
            detach()
            return
        }
        attach(key) { session.folderDav }
        attachedSession = session
    }

    /** Reads the switch and the sidecar. Sends nothing itself: with the switch on, the login timer starts the first cycle. */
    private fun attach(key: String, remote: () -> FolderRemote) {
        resetSession()
        attached = true
        scopeKey = key
        this.remote = remote
        enabled = prefs.getBoolean(key + ENABLED, false)
        // Another account's sidecar still here = a way out of that account this class did not see: its device id
        // goes too, so it is never written into this account's file.
        if (forgetSidecarsOtherThan(key)) forgetDeviceId()
        sidecar = prefs.getString(key + SIDECAR, null)?.let { decodeSettingsSidecar(it, key) }
        if (enabled) {
            if (foreground) loginTimer.start(timing.loginDelayMs)
            armPoll()
            setState(FolderSyncState.Idle)
        } else {
            setState(FolderSyncState.Off)
        }
    }

    /** An account switch, the sign-out seen through the session's state: stop everything. No request. */
    fun detach() {
        resetSession()
        setState(FolderSyncState.Off)
    }

    /**
     * Both sign-out paths, BEFORE the app password is revoked: the chain is cancelled and waited for,
     * nothing is uploaded (a change not yet sent stays on this phone; the next sign-in is a first contact,
     * where the file wins), and the sidecar is forgotten. The switch stays as it is for that account.
     */
    suspend fun signedOut() {
        val running = chain
        detach()
        running?.join()
        forgetSidecars()
    }

    /**
     * Every sidecar goes, and the device id with them (the switches stay): what is left of a way out of an
     * account. The id goes even with no sidecar here: a cancelled cycle may have uploaded with it before it
     * could record one.
     */
    fun forgetSidecars() {
        forgetSidecarsOtherThan("")
        forgetDeviceId()
        sidecar = null
    }

    /** Removes every sidecar but [key]'s; true when it removed one. */
    private fun forgetSidecarsOtherThan(key: String): Boolean {
        val edit = prefs.edit()
        var removed = false
        for (name in prefs.all.keys) {
            if (name.endsWith(SIDECAR) && name != key + SIDECAR) {
                edit.remove(name)
                removed = true
            }
        }
        edit.apply()
        return removed
    }

    private fun resetSession() {
        logCycleEnd("cancelled")
        gen++
        chain?.cancel()
        chain = null
        stopTimers()
        lastAttemptAt = null
        inFlight = false
        attachedSession = null
        attached = false
        enabled = false
        scopeKey = ""
        remote = null
        firstAfterEnable = false
        refusalText = ""
        lastSyncedMs = 0
        failures = 0
        tracker.reset()
        sidecar = null
        changedAt.clear()
        applying.clear()
        keptThisChain.clear()
        appHeldThisChain.clear()
        keptSounds = emptySet()
    }

    private fun stopTimers() {
        loginTimer.stop()
        pollTimer.stop()
        editTimer.stop()
        backoffTimer.stop()
        slowStepTimer.stop()
        reachabilityTimer.stop()
        backoff = false
        editClockStartedAt = null
        editDuringFlight = false
        dueInFront.clear()
    }

    private fun armPoll() {
        if (attached && enabled && foreground) pollTimer.start(timing.pollMs)
    }

    // ------------------------------------------------------------------------------ the user's controls

    /**
     * The user turned the switch ON: kept on at once (there is no capability probe), the old sidecar
     * deleted with the old device id and a new id made, and the first cycle runs now as a FIRST CONTACT. Only a
     * 401/403 in that cycle turns the switch back off; any other failure leaves it on, waiting or paused.
     */
    fun enable() {
        if (!attached || remote == null) {
            // The Settings row is disabled then; this is the defensive answer.
            Log.w(TAG, "SettingsSync: the switch cannot be turned on without an account")
            publish()
            return
        }
        if (enabled) return
        prefs.edit().putBoolean(scopeKey + ENABLED, true).apply()
        // In this order: forgetting the sidecar drops the device id too.
        forgetSidecar()
        deviceId()
        gen++
        enabled = true
        firstAfterEnable = true
        refusalText = ""
        failures = 0
        tracker.reset()
        armPoll()
        startCycle(Origin.SwitchOn)
    }

    /** The user turned the switch OFF: nothing more is sent, the file stays, the settings here stay as they are. */
    fun disable() {
        if (isScopeKey(scopeKey)) prefs.edit().putBoolean(scopeKey + ENABLED, false).apply()   // first: the choice is kept
        refusalText = ""
        turnOff()
        forgetSidecar()
        setState(FolderSyncState.Off)
    }

    /** "Sync now": ignores the gaps and every pause but AuthRefused. */
    fun syncNow() {
        startCycle(Origin.Button)
    }

    /** The app came to the front, or left it. */
    fun setForeground(on: Boolean) {
        if (foreground == on) return
        foreground = on
        if (on) {
            armPoll()
            // What fired while the app was away is judged now, then the activation pull.
            val due = dueInFront.toList()
            dueInFront.clear()
            for (t in due) startFromTrigger(t)
            startFromTrigger(Trigger.Activation)
        } else {
            pollTimer.stop()
            startFromTrigger(Trigger.Deactivation)
        }
    }

    /** The phone's default network is usable again (AppContainer's watch). */
    fun onReachabilityRestored() {
        if (attached && enabled) fire(Trigger.Reachability)
    }

    private fun turnOff() {
        logCycleEnd("cancelled")
        gen++
        chain?.cancel()
        chain = null
        stopTimers()
        inFlight = false
        enabled = false
        firstAfterEnable = false
        tracker.reset()
        failures = 0
        changedAt.clear()
        applying.clear()
        keptThisChain.clear()
        appHeldThisChain.clear()
        keptSounds = emptySet()
    }

    // ------------------------------------------------------------------------------ the device's own state

    /**
     * The device id, made when first needed after the last forgotten sidecar (never from the device, the model
     * or the account), so it is only ever written into one account's file.
     */
    private fun deviceId(): String {
        prefs.getString(DEVICE_ID, null)?.let { if (isDeviceId(it)) return it }
        val bytes = ByteArray(8)
        SecureRandom().nextBytes(bytes)
        val id = deviceIdFrom(bytes)
        prefs.edit().putString(DEVICE_ID, id).apply()
        return id
    }

    /** This account's sidecar goes, and the device id with it (see the class header). */
    private fun forgetSidecar() {
        val edit = prefs.edit()
        if (isScopeKey(scopeKey)) edit.remove(scopeKey + SIDECAR)
        edit.remove(DEVICE_ID).apply()
        sidecar = null
    }

    private fun forgetDeviceId() {
        prefs.edit().remove(DEVICE_ID).apply()
    }

    /** Derived, never stored: no sidecar yet, or a setting here that differs from the value last agreed. */
    private fun pushPending(): Boolean = settingsPushPending(native.owned, native.read(), sidecar)

    /**
     * A nudge: a setting changed here (or its setter fired). Ignored when the value is the one this chain
     * is applying, or the one last agreed with the file (an apply's own echo, a pick of the value already
     * shown, a change back): what changed is found by the comparison at the next cycle anyway.
     */
    private fun onLocalChange(key: String) {
        if (!attached || !enabled) return
        val current = native.read()[key]
        if (applying.containsKey(key) && applying[key] == current) return
        if (current == sidecar?.get(key)?.local) return
        changedAt[key] = System.currentTimeMillis()
        if (editClockStartedAt == null) editClockStartedAt = now()
        if (inFlight) {
            editDuringFlight = true
            return
        }
        armEditDebounce()
    }

    private fun armEditDebounce() {
        val sinceFirst = editClockStartedAt?.let { now() - it } ?: 0L
        editTimer.start(minOf(timing.editDebounceMs, timing.editMaxWaitMs - sinceFirst))
    }

    /** The snapshot took every change made so far: the debounce starts again with the next one. */
    private fun tookSnapshot() {
        editTimer.stop()
        editClockStartedAt = null
        editDuringFlight = false
    }

    private fun endFlight() {
        inFlight = false
        applying.clear()
        if (editDuringFlight) {
            editDuringFlight = false
            armEditDebounce()
        }
    }

    // ------------------------------------------------------------------------------ triggers

    private fun fire(trigger: Trigger) {
        if (!foreground) {
            when (trigger) {
                // Never a pull because time passed while the app is away, nor a request because the
                // network came back meanwhile: judged when it comes back.
                Trigger.Login, Trigger.Backoff, Trigger.SlowStep, Trigger.Reachability -> {
                    dueInFront.add(trigger)
                    return
                }
                Trigger.Poll -> return
                Trigger.Edit, Trigger.Activation, Trigger.Deactivation -> Unit
            }
        }
        startFromTrigger(trigger)
    }

    private fun lastAttemptOlderThan(ms: Long): Boolean {
        val at = lastAttemptAt ?: return true
        return now() - at > ms
    }

    /** The ONE place an automatic trigger is judged: the backoff and the gaps here, the pause rule in startCycle. */
    private fun startFromTrigger(trigger: Trigger) {
        if (!attached || !enabled) return
        if (state != FolderSyncState.Paused) {
            if (backoff) {
                when (trigger) {
                    Trigger.Backoff -> Unit
                    Trigger.Activation -> if (!lastAttemptOlderThan(timing.backoffOverrideGapMs)) return
                    // The network is back: a retry now, held to the activation's override gap (the phone's
                    // network can flap); inside it, judged again once the gap has passed.
                    Trigger.Reachability -> {
                        val at = lastAttemptAt
                        if (at != null && now() - at <= timing.backoffOverrideGapMs) {
                            reachabilityTimer.start(at + timing.backoffOverrideGapMs + 1 - now())
                            return
                        }
                    }
                    Trigger.Login, Trigger.Deactivation, Trigger.Edit, Trigger.Poll, Trigger.SlowStep -> return
                }
            } else {
                when (trigger) {
                    Trigger.Activation -> if (!lastAttemptOlderThan(timing.activationGapMs)) return
                    Trigger.Deactivation -> if (!lastAttemptOlderThan(timing.pushGapMs) || !pushPending()) return
                    Trigger.Reachability ->
                        if ((state != FolderSyncState.Waiting && !pushPending()) || !lastAttemptOlderThan(timing.pushGapMs)) return
                    Trigger.Backoff, Trigger.SlowStep -> return   // their state is gone: a cycle ran since
                    Trigger.Login, Trigger.Edit, Trigger.Poll -> Unit
                }
            }
        }
        startCycle(Origin.Automatic, trigger)
    }

    private fun ladderWaitMs(failureCount: Int): Long {
        val ms = nextBackoffMs(failureCount, Random.nextDouble()).toDouble() * timing.backoffScale
        if (!(ms >= 1.0)) return 1   // also NaN
        if (ms >= Int.MAX_VALUE.toDouble()) return Int.MAX_VALUE.toLong()
        return ms.roundToLong()
    }

    // ------------------------------------------------------------------------------ one chain

    /** The guards, then the cycle. The one in-flight guard. */
    private fun startCycle(origin: Origin, trigger: Trigger = Trigger.Poll) {
        if (!attached || !enabled || inFlight) return
        val remoteOf = remote ?: return
        if (state == FolderSyncState.Paused) {
            when (origin) {
                Origin.Automatic -> if (!(trigger == Trigger.SlowStep && pause == FolderSyncPause.QuotaFull)) return
                Origin.Button -> {
                    if (pause == FolderSyncPause.AuthRefused) return   // only a sign-in again or the switch
                    if (pause == FolderSyncPause.ServerUnsupported) tracker.reset()
                }
                Origin.SwitchOn -> Unit   // the toggle clears every pause
            }
        }
        // This attempt answers whatever was waiting to start one.
        backoff = false
        backoffTimer.stop()
        slowStepTimer.stop()
        loginTimer.stop()
        reachabilityTimer.stop()
        dueInFront.clear()
        inFlight = true
        log = CycleLog().also {
            it.open = true
            it.origin = origin
            it.trigger = trigger
            it.startedAt = now()
        }
        val r = remoteOf()
        // Never a path built from a guess at whose home it is. Not an attempt: the next trigger looks again.
        if (!r.accountKnown) {
            endFlight()
            if (state == FolderSyncState.Waiting && accountNotReady) log.open = false else logCycleEnd("account-not-ready")
            setState(FolderSyncState.Waiting, accountNotReady = true)
            return
        }
        lastAttemptAt = now()
        val g = gen
        // Dispatched, never run inside this call: everything above has settled before the chain starts.
        chain = scope.launch(Dispatchers.Main) { runChain(g, r) }
    }

    private suspend fun runChain(g: Long, remote: FolderRemote) {
        if (g != gen) return
        setState(if (firstAfterEnable) FolderSyncState.SettingUp else FolderSyncState.Syncing)
        native.ready.first { it }
        if (g != gen) return
        keptThisChain.clear()
        appHeldThisChain.clear()
        val snap = takeSettingsSnapshot(
            owned = native.owned,
            local = native.read(),
            sidecar = sidecar,
            changedAt = HashMap(changedAt),
            deviceId = deviceId(),
            nowMs = System.currentTimeMillis(),
        )
        tookSnapshot()
        val result = runSettingsSyncCycle(
            remote = remote,
            local = cycleLocal(g),
            snapshot = snap,
            canShow = ::androidCanShow,
            tracker = tracker,
            timing = timing,
        )
        if (g != gen) return
        log.requests += result.requests
        if (result.requests > 0) log.lastStatus = result.lastStatus
        val first = firstAfterEnable
        if (result.end !is SettingsCycleEnd.AccountNotReady) firstAfterEnable = false
        when (val end = result.end) {
            is SettingsCycleEnd.Synced -> recordSuccess(end, snap.wallMs, result.outcomeName)
            is SettingsCycleEnd.Paused ->
                if (end.pause == FolderSyncPause.AuthRefused && first) refuseEnable() else endPaused(end.pause)
            is SettingsCycleEnd.Failed -> endTransient(end.why)
            is SettingsCycleEnd.Ended -> endQuietly(end.why)
            SettingsCycleEnd.AccountNotReady -> {
                endFlight()
                logCycleEnd("account-not-ready")
                setState(FolderSyncState.Waiting, accountNotReady = true)
            }
        }
    }

    /** The settings as this chain sees them: still this session's chain, and every apply noted first. */
    private fun cycleLocal(g: Long): SettingsLocal = object : SettingsLocal {
        override fun isAttached(): Boolean = g == gen && attached

        override fun readLocal(): Map<String, SettingValue> = native.read()

        override fun applyHeld(key: String): Boolean {
            val held = native.applyHeld(key)
            if (held && g == gen) appHeldThisChain.add(key)
            return held
        }

        override suspend fun apply(key: String, value: SettingValue): Boolean {
            applying[key] = value
            val result = native.apply(key, value)
            if (result == NativeApply.KeptPhoneSettings && g == gen) keptThisChain.add(key)
            return result == NativeApply.Stored
        }

        override suspend fun keepStored(key: String, value: SettingValue): Boolean = native.keepStored(key, value)
    }

    // ------------------------------------------------------------------------------ a cycle's ends

    /** After the upload and the applies, never before them: the sidecar, then the nudge times the snapshot took. */
    private fun recordSuccess(end: SettingsCycleEnd.Synced, snapshotWallMs: Long, outcomeName: String) {
        prefs.edit().putString(scopeKey + SIDECAR, encodeSettingsSidecar(scopeKey, end.sidecar)).apply()
        sidecar = end.sidecar
        // A change made during the cycle keeps its real time for the next one.
        for (k in end.sidecar.keys) {
            if (k in end.held) continue
            val at = changedAt[k] ?: continue
            if (at <= snapshotWallMs) changedAt.remove(k)
        }
        lastSyncedMs = System.currentTimeMillis()   // display only
        // Only keys still held at the end: one whose value showed up here anyway is no longer waiting. A key
        // the app held without trying it (a call) was not judged this time: it keeps the last cycle's word.
        val before = keptSounds
        keptSounds = end.held.filterTo(HashSet<String>()) { it in keptThisChain || (it in appHeldThisChain && it in before) }
        failures = 0
        log.applied = end.applied
        log.held = end.held.size
        logCycleEnd(outcomeName)
        endFlight()
        setState(FolderSyncState.Idle)
    }

    /** The first cycle after the switch was turned on met 401/403: the switch goes back off. */
    private fun refuseEnable() {
        Log.w(TAG, "SettingsSync: the switch was not turned on: the saved sign-in was refused")
        logCycleEnd("paused:" + folderSyncPauseName(FolderSyncPause.AuthRefused))
        turnOff()
        if (isScopeKey(scopeKey)) prefs.edit().putBoolean(scopeKey + ENABLED, false).apply()
        forgetSidecar()
        refusalText = SIGN_IN_REFUSED_TEXT
        setState(FolderSyncState.Off)
    }

    private fun endPaused(reason: FolderSyncPause) {
        endFlight()
        if (reason == FolderSyncPause.QuotaFull) slowStepTimer.start(ladderWaitMs(PAST_THE_LADDER))
        val name = folderSyncPauseName(reason)
        Log.w(TAG, "SettingsSync: paused: $name")
        logCycleEnd("paused:$name")
        setState(FolderSyncState.Paused, reason)
    }

    private fun endTransient(why: String) {
        endFlight()
        failures++
        Log.w(TAG, "SettingsSync: attempt failed: $why - failures in a row: $failures")
        backoff = true
        backoffTimer.start(ladderWaitMs(failures))
        logCycleEnd("failed")
        setState(FolderSyncState.Waiting)
    }

    /** Neither success nor failure: nothing applied or recorded, the next cycle starts over. */
    private fun endQuietly(why: String) {
        endFlight()
        Log.i(TAG, "SettingsSync: $why")
        logCycleEnd("cancelled")
        setState(FolderSyncState.Idle)
    }

    /** One summary line per chain: counts only, never a value, the account or the server. */
    private fun logCycleEnd(outcome: String) {
        if (!log.open) return
        log.open = false
        val origin = when (log.origin) {
            Origin.Button -> "sync-now"
            Origin.SwitchOn -> "switch-on"
            Origin.Automatic -> log.trigger.logName
        }
        Log.i(TAG, settingsSyncCycleLine(outcome, origin, log.lastStatus, log.requests, now() - log.startedAt, log.applied, log.held))
    }

    private fun setState(s: FolderSyncState, p: FolderSyncPause = FolderSyncPause.None, accountNotReady: Boolean = false) {
        state = s
        pause = if (s == FolderSyncState.Paused) p else FolderSyncPause.None
        this.accountNotReady = s == FolderSyncState.Waiting && accountNotReady
        publish()
    }

    private fun publish() {
        _status.value = SettingsSyncStatus(
            available = attached,
            switchOn = attached && enabled,
            state = state,
            pause = pause,
            accountNotReady = accountNotReady,
            lastSyncedMs = lastSyncedMs,
            refusalText = refusalText,
            keptSounds = keptSounds,
        )
    }

    private companion object {
        const val TAG = "SettingsSync"
        const val ENABLED = ".enabled"
        const val SIDECAR = ".sidecar"
        const val DEVICE_ID = "device_id"

        /** Past the end of the ladder: its slowest step, what Paused(QuotaFull) waits. */
        const val PAST_THE_LADDER = 1000
    }
}

/** What settings sync is doing, for Settings. */
data class SettingsSyncStatus(
    /** An account is attached: the switch can be used. */
    val available: Boolean = false,
    /** The switch as it should show: on from the moment it is turned on until it is off again. */
    val switchOn: Boolean = false,
    val state: FolderSyncState = FolderSyncState.Off,
    val pause: FolderSyncPause = FolderSyncPause.None,
    /** Waiting because the account's user id is not known yet. */
    val accountNotReady: Boolean = false,
    /** Wall clock, display only; 0 = not synced in this session. */
    val lastSyncedMs: Long = 0,
    /** Why the last attempt to turn the switch on did not work; empty when it did or nobody tried. */
    val refusalText: String = "",
    /**
     * The sound keys (message sound, ringtone) the last sync did not take from the file, so as not to undo
     * this phone's own settings for their notification channels; empty when none.
     */
    val keptSounds: Set<String> = emptySet(),
)

const val SIGN_IN_REFUSED_TEXT = "Not turned on: Nextcloud no longer accepts the saved sign-in."

/** The text beside "Keep my settings in sync" (the phone has no "Count muted chats" setting, so it is not named). */
const val SETTINGS_SYNC_DESCRIPTION =
    "Use the same theme, chat background, list order and filter, the sound for direct messages and mentions, and the " +
        "ringtone on every device where " +
        "you turn this on, for this account. They are saved in one small hidden file, .talq-settings.json, in your own " +
        "Nextcloud Files, and nothing else. While this is off, none of them leave this device. Turning it on takes the " +
        "settings already in that file, if there is one; if not, the file starts with this device's. A setting this " +
        "device cannot use, such as a computer's TalQ ringtone, stays in the file and is not changed here. A sound " +
        "picked from this phone's own sounds is not copied to your other devices; a sound chosen on another device " +
        "replaces it here. The sound for group and other messages and a chat's own settings stay on this device. " +
        "Turning it off stops syncing and leaves the file in place."

/** The line under the switch while it is on. Off is empty. */
fun settingsSyncStatusLine(s: SettingsSyncStatus, appName: String, nowMs: Long): String = when (s.state) {
    FolderSyncState.Off -> ""
    FolderSyncState.SettingUp, FolderSyncState.Syncing -> "Syncing..."
    FolderSyncState.Idle -> withKeptSounds(
        if (s.lastSyncedMs <= 0) "Not synced yet." else "Last synced: " + formatLastSynced(s.lastSyncedMs, nowMs),
        s.keptSounds,
        appName,
    )
    FolderSyncState.Waiting ->
        if (s.accountNotReady) "Waiting for your account." else "Could not reach your Nextcloud Files. Trying again soon."
    FolderSyncState.Paused -> when (s.pause) {
        FolderSyncPause.AuthRefused -> "Nextcloud no longer accepts the saved sign-in. Sign in again to resume."
        FolderSyncPause.RemoteNewer ->
            "The settings file was written by a newer $appName. Update $appName on this device to keep syncing."
        FolderSyncPause.RemoteUnreadable ->
            "The settings file in your Files looks damaged. To start again, turn this off on every device, then delete " +
                ".talq-settings.json in your Files."
        FolderSyncPause.ServerSizeLimit -> "Your Nextcloud refused the settings file as too large."
        FolderSyncPause.TooLarge -> "The settings file has too many entries to add this device's settings."
        FolderSyncPause.ServerUnsupported -> "Your Nextcloud does not save the settings file safely, so syncing stopped."
        FolderSyncPause.QuotaFull -> "Your Nextcloud storage is full. Trying again later."
        FolderSyncPause.Fatal, FolderSyncPause.StoreUnavailable, FolderSyncPause.RemoteShrank, FolderSyncPause.None ->
            "Syncing stopped after an unexpected answer from your Nextcloud. Press Sync now to try again."
    }
}

/**
 * [line], then one sentence when a sound from the file was not taken here ([SettingsSyncStatus.keptSounds]):
 * without it the switch's "a sound chosen on another device replaces it here" would be the only word, and
 * on such a phone it is not true. Not said for a sound that only waits for the shade to clear: that one
 * comes by itself.
 */
private fun withKeptSounds(line: String, kept: Set<String>, appName: String): String {
    val message = SETTING_MESSAGE_SOUND in kept
    val ring = SETTING_RINGTONE in kept
    val what = when {
        message && ring -> "Sounds chosen on your other devices are"
        message -> "The sound for direct messages chosen on another device is"
        ring -> "The ringtone chosen on another device is"
        else -> return line
    }
    val start = if (line.endsWith(".")) line else "$line."
    return "$start $what not used here, so this phone keeps its own notification settings for $appName."
}
