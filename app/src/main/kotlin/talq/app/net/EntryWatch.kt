package talq.app.net

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import talq.app.org.Organisation
import talq.core.model.Credentials
import talq.core.net.Door401Outcome
import talq.core.net.ENTRY_START_RACE_MS
import talq.core.net.EntryChoice
import talq.core.net.EntryHealth
import talq.core.net.EntryListener
import talq.core.net.EntryMemo
import talq.core.net.EntryOverride
import talq.core.net.EntryPoints
import talq.core.net.EntryProbeWhy
import talq.core.net.EntryReading
import talq.core.net.EntryRoute
import talq.core.net.EntrySample
import talq.core.net.EntryStartStep
import talq.core.net.EntrySwitchReason
import talq.core.net.HomeAtStart
import talq.core.net.HomeRow
import talq.core.net.ProvisionalStep
import talq.core.net.basicAuthorization
import talq.core.net.chooseEntry
import talq.core.net.entryCandidates
import talq.core.net.entryPointsFor
import talq.core.net.homeCheckDueMs
import talq.core.net.mayFailOver
import talq.core.net.mayGoHome
import talq.core.net.startDoorChecks
import talq.core.net.startStep
import talq.core.net.whileProvisional
import talq.core.org.sameServer

/**
 * The signed-in account's ways in to its server (`appContainer.entries`): home, its own address, and the doors
 * its organisation's signed brand file lists (key "entries") and the person took with a tap, the same Nextcloud
 * through other places. Beside [talq.app.call.NearestHpb], which does the same job for the signaling nodes. The
 * rules are the core's (`talq.core.net.EntryPolicy`, TalQ for desktop's, spec 5.15), the state is the account's
 * [EntryRoute]; this class does the checks, the timing and the switching. Quiet: no sound, no notice; `[ENTRY]`
 * lines in the log only.
 *
 * - Home alone (an account outside an organisation, an organisation without "entries", no door taken, a server that
 *   is not the organisation's): nothing here runs, but for one "Entry points: home only" line (rule 24). [routeFor]
 *   makes nothing for an account outside an organisation or on another server. An account on its organisation's server
 *   gets an inert route even with no door listed or taken: a refreshed brand file may add a door at any time, and its
 *   Use tap is used at once, with no sign-out and no restart (rule 2); the session's clients are made with the route,
 *   so without one a door taken later would wait for the next start. It rewrites, checks and times nothing until then.
 * - One route per account, kept across its re-opens (so a door's unconfirmed 401 is not forgotten by a retry) and
 *   dropped with the account ([clear]), a failed sign-in included. Its doors follow the organisation: a door it no
 *   longer lists is gone at once; with home alone again everything that ran stops.
 * - A 502, 503 or 504, a 400 through a door, or no answer, from the entry in use: that entry's health check at once;
 *   found dead, every other entry is checked (twice, the second right after the first; held ones too, last) and the
 *   best one is taken (home whenever it is healthy). A 502 to 504 or a 400 through a door from an entry NOT in use (a
 *   request still on its way when the app left it): that entry is checked too, one check at a time, and held when
 *   dead (rule 7). One round at a time; after a round where nothing was healthy,
 *   none for [ROUND_FLOOR_MS], and while the app is in front one then runs again by itself. Never while a call rings
 *   or runs (or is being set up): the gate is read again right before a switch, and what it held runs at the call's end.
 * - While on a door: home is checked 1, 2, 5 and 10 minutes after leaving it, then every 15 (marks missed asleep or
 *   offline are skipped, not caught up), and at once on a network change and when the app comes to the front; two
 *   healthy checks at least 30 s apart take the app home, when no call and no transfer runs and the last planned
 *   switch is 10 minutes old.
 * - A door taken at start while home's first request is still out ([onStart]): home answering takes the app back
 *   at once (unless a call holds it).
 * - Per network (Android's network handle), in memory only: the entry chosen there comes back when the phone returns
 *   to that network; a network never seen starts from home, with the start's race. Dead holds end on a move; a
 *   door-401 hold and an open 401 check stay.
 * - A start (restore) chooses the entry itself: no round of this class runs beside it.
 * - A 401 through a door (D10): nothing authenticated goes out but one probe per hold-down (through home, else
 *   another door, else that door; the pinned entry only while the test override pins one, as on desktop), and the
 *   requests that met it read as a failed connection, so nothing is refused for good meanwhile; a 401 from home or a
 *   second entry signs out as any 401 does ([onRefused]); a cloud/user 2xx clears it ([onChanged]: what waited goes
 *   again) and the app goes where the password worked. A call holds that move to its end, and the stop with it: no
 *   reload runs meanwhile, so nothing authenticated goes through the door that refused the password (rule 13).
 * - Nothing runs or is held without any network.
 * - Debug builds only, the test override ([testOverride], spec 5.14): its doors replace the organisation's for the account
 *   it was set for, and its pin, when set, is the one entry in use: no race, no failover, no way back home run then.
 *   Each start of the account with it writes desktop's `[ENTRY] override` lines (what it left out, the list, the pin).
 *
 * Main thread, but for [current], which every HTTP client of the account reads.
 */
class EntryWatch(
    private val scope: CoroutineScope,
    private val network: NetworkWatch,
    private val organisation: StateFlow<Organisation?>,
    /** A call rings, runs, or is being set up (between the conversation's join and the call's). */
    private val callBusy: () -> Boolean,
    /** An upload or a download is under way. */
    private val transferBusy: () -> Boolean,
    /** A session is open (signed in and checked); a start that is still running races the doors itself. */
    private val sessionOpen: () -> Boolean,
    /** The way in changed, or a door's 401 cleared: what the app does when the server answers again. */
    private val onChanged: () -> Unit,
    /** A door's 401 was confirmed by home or a second entry: the password is refused. */
    private val onRefused: () -> Unit,
    /**
     * The test-only override (spec 5.14), read once when the app starts; always null in a release build (the app's
     * EntryOverrideStore reads nothing there).
     */
    val testOverride: EntryOverride? = null,
) : EntryListener {
    /** The route of the account signed in (or being opened); null with home alone outside the organisation's server. */
    @Volatile
    var current: EntryRoute? = null
        private set

    private var account: String? = null
    private var server: String? = null
    private var authorization: String? = null
    private val memory = HashMap<Long, EntryMemo>()
    private var networkId = 0L
    private var lastPlannedAt: Long? = null
    private var roundFloorUntil = 0L
    private var inFront = false
    private var homeOnlyFor: String? = null

    /**
     * What a call held back (D9), done once it ends: a network's handling, a failover. (A move after a cleared 401 is
     * the route's own, [EntryRoute.endHeldMove].)
     */
    private var networkAfterCall = false
    private var failoverAfterCall = false

    private var orgWatch: Job? = null
    private var following: Job? = null
    private var round: Job? = null
    private var afterCall: Job? = null
    private var homeWatch: Job? = null
    private var door401: Job? = null
    private var recheck: Job? = null
    private val homeKick = Channel<EntryProbeWhy>(Channel.CONFLATED)

    /** The checks of entries not in use ([checkAside]), by entry: one at a time each, stopped with everything else. */
    private val aside = HashMap<Int, Job>()

    /**
     * The entry points of an account on [server]: the test override's (debug builds only), else its organisation's taken
     * doors, only when [server] is the organisation's.
     */
    fun pointsFor(server: String): EntryPoints {
        testOverride?.pointsFor(server)?.let { return it }
        return signInPoints(server)
    }

    /**
     * The organisation's taken doors for an account on [server], what a Login Flow's answer is mapped back with (rule
     * L3). Never the test override's: it builds the entry list only (rule 26).
     */
    fun signInPoints(server: String): EntryPoints {
        val org = organisation.value
        return entryPointsFor(server, org?.server, org?.entries.orEmpty())
    }

    /**
     * Whether an account on [server] may be given a door while its session runs: it is on its organisation's server
     * (compared as [entryPointsFor] does), where a refreshed brand file may list a door and a tap take it (rule 2), even
     * when the file lists none today. Not while the test override supplies the list (used from the next start only).
     */
    private fun mayGainDoors(server: String): Boolean {
        if (testOverride?.isFor(server) == true) return false
        val org = organisation.value ?: return false
        return sameServer(server, org.server)
    }

    /**
     * The route of the account of [credentials], made the first time (null with home alone, unless the account is on its
     * organisation's server: see [mayGainDoors]). Its HTTP clients must be made with it. Main thread.
     */
    fun routeFor(credentials: Credentials): EntryRoute? {
        val key = credentials.server + "|" + credentials.loginName
        val points = pointsFor(credentials.server)
        val kept = current
        if (kept != null && key == account) {
            listChanged(kept, points)
            authorization = basicAuthorization(credentials.loginName, credentials.appPassword)
            return kept
        }
        clear()
        // Each use of the test override is in the log, with desktop's lines (only ever set in a debug build). Before the
        // doors test: an override whose every value was left out makes home alone, and says so.
        testOverride?.startLines(credentials.server, points)?.forEach { Log.i(TAG, it) }
        if (!points.hasDoors) {
            logHomeOnly(key)
            // Nothing new without doors (rule 24): the clients are the ones they always were. On the organisation's server
            // an inert route is made all the same, so a door a later refresh adds is used from its Use tap on (rule 2).
            if (!mayGainDoors(credentials.server)) return null
        }
        val route = EntryRoute(points, testOverride?.pinFor(credentials.server)) { Log.i(TAG, it) }
        route.listener = this
        route.callBusy = callBusy
        route.offline = network.link.value == NetLink.None
        current = route
        account = key
        server = credentials.server
        authorization = basicAuthorization(credentials.loginName, credentials.appPassword)
        if (points.hasDoors) startFollowing(route)
        // The organisation's list for the account's whole life: a refreshed file or a tap changes it.
        val accountServer = credentials.server
        orgWatch = scope.launch { organisation.collect { listChanged(route, pointsFor(accountServer)) } }
        return route
    }

    /** The app came to the front: while on a door, home is checked now. */
    fun onForeground() {
        inFront = true
        val route = current ?: return
        if (following != null && route.state.value.active > 0 && route.pinned == null) homeKick.trySend(EntryProbeWhy.Home)
    }

    /** The app left the front: the rounds of an offline wait no longer run by themselves (rule 16). */
    fun onBackground() {
        inFront = false
    }

    /** The account is gone (signed out, refused, a sign-in that failed): its route, its memory and everything running for it. */
    fun clear() {
        val route = current
        current = null
        account = null
        server = null
        authorization = null
        orgWatch?.cancel()
        orgWatch = null
        stopFollowing()
        networkId = 0L
        lastPlannedAt = null
        route?.listener = null
        route?.close()
    }

    // ---------------------------------------------------------------- what the route tells (any thread)

    override fun onReading(route: EntryRoute, index: Int, reading: EntryReading) {
        when (reading) {
            // Read now, on the HTTP thread: by the time a launched block runs, the start that sent it may be over.
            EntryReading.CheckNow -> if (!route.starting) scope.launch { suspect(route, index, answered = true) }
            EntryReading.Miss -> if (!route.starting) scope.launch { suspect(route, index) }
            EntryReading.Door401 -> scope.launch { probeDoor401(route) }
            else -> Unit
        }
    }

    override fun onDoor401(route: EntryRoute, outcome: Door401Outcome, door: Int, via: Int) {
        scope.launch {
            if (current !== route) return@launch
            when (outcome) {
                Door401Outcome.Confirmed -> onRefused()
                Door401Outcome.Cleared -> cleared(route)
                Door401Outcome.Unconfirmed -> Unit
            }
        }
    }

    override fun onStart(route: EntryRoute, door: Int, home: Deferred<HomeAtStart>?) {
        scope.launch {
            // A pinned entry (test override) starts no race, so this cannot come; nothing moves it either way.
            if (current !== route || route.pinned != null) return@launch
            if (home == null) {
                watchHome(route)
                return@launch
            }
            val ended = try {
                home.await()
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                HomeAtStart.Failed
            }
            if (current !== route || route.state.value.active != door) return@launch
            when (whileProvisional(ended, callBusy())) {
                // Home answered: back at once, without checks or cooldown.
                ProvisionalStep.GoHome -> if (route.switchTo(0, EntrySwitchReason.ProvisionalHome)) switched(route)
                ProvisionalStep.KeepDoor, ProvisionalStep.Wait -> watchHome(route)
            }
        }
    }

    // ---------------------------------------------------------------- inside (main thread)

    /** The account's list changed, or was read again: applied at once, and what runs follows it (rules 3 and 24). */
    private fun listChanged(route: EntryRoute, points: EntryPoints) {
        if (current !== route) return
        val change = route.replacePoints(points)
        if (!points.hasDoors) {
            // Home alone now: everything that ran for the doors stops at once; the route stays, inert, for a later tap.
            if (following != null) {
                stopFollowing()
                logHomeOnly(account)
            }
        } else if (following == null) {
            startFollowing(route)
        }
        // Left a door no longer listed, or a 401 check ended with it: what the app does when the server answers again.
        if (change.left || change.door401Ended) switched(route)
    }

    private fun startFollowing(route: EntryRoute) {
        if (following != null) return
        networkId = network.networkId.value
        following = scope.launch {
            launch { network.link.collect { route.offline = it == NetLink.None } }
            launch { network.networkId.collect { networkChanged(route, it) } }
        }
        // On a door from an earlier list (a door taken again): home is looked at on the usual schedule.
        if (route.state.value.active > 0) watchHome(route)
    }

    private fun stopFollowing() {
        for (job in listOf(following, round, afterCall, homeWatch, door401, recheck)) job?.cancel()
        following = null
        round = null
        afterCall = null
        homeWatch = null
        door401 = null
        recheck = null
        for (job in aside.values) job.cancel()
        aside.clear()
        networkAfterCall = false
        failoverAfterCall = false
        memory.clear()
        roundFloorUntil = 0L
        // [lastPlannedAt] stays: the cooldown counts from the last planned switch across a change of the list (rule 21).
    }

    /** Rule 24: an account with home alone writes this one line, once (desktop's words). */
    private fun logHomeOnly(key: String?) {
        if (key == null || homeOnlyFor == key) return
        homeOnlyFor = key
        Log.i(TAG, "Entry points: home only")
    }

    private fun networkChanged(route: EntryRoute, id: Long) {
        if (current !== route || id == networkId) return
        if (networkId != 0L) memory[networkId] = route.memo()
        networkId = id
        // The test override's pin holds on every network: no choice of the app's own.
        if (route.pinned != null) return
        // A round under way, or the pause after one that found nothing, was about the network left behind.
        round?.cancel()
        roundFloorUntil = 0L
        if (id == 0L) return
        // No switch of any kind while a call rings or runs (D9): this network's handling runs once it ends (rule 20).
        if (callBusy()) {
            networkAfterCall = true
            afterTheCall(route)
            return
        }
        onNetwork(route)
    }

    /**
     * The phone is on network [networkId] now (rule 20): dead holds end, and the entry chosen there before comes back;
     * a network not seen before starts again from home, at once, and gets the start's race.
     */
    private fun onNetwork(route: EntryRoute) {
        if (current !== route || !route.points.hasDoors || route.pinned != null) return
        val before = route.state.value.active
        route.recall(memory[networkId], EntrySwitchReason.Startup)
        if (route.state.value.active != before) onChanged()
        if (route.state.value.active > 0) {
            watchHome(route)
            homeKick.trySend(EntryProbeWhy.Network)
        } else {
            homeWatch?.cancel()
            // A start that is still running races the doors itself, and a later one (Unreachable) will.
            if (sessionOpen() && !route.starting) round = scope.launch { networkRace(route) }
        }
        // A remembered door still held for a 401: the recall turned its stop on, and its probe goes first.
        if (route.state.value.door401.active) probeDoor401(route)
    }

    /**
     * After a move to another network, with the session on home (spec 5.5, "after a network change"): home first, as
     * without doors, and the doors' health checks beside it once home has had no answer for [ENTRY_START_RACE_MS], or
     * at once when it failed. An open session has no one first request there (many go, some of them long-polls that
     * answer late on purpose), so one health check of home stands in for it: without it, a network that silently
     * drops home would wait for the connect timeout, a miss and a failover round before any door is looked at.
     * - home answers first (healthy, or "maintenance"): home stays;
     * - a healthy door answers first (one not held, never one still held for a 401): the session goes on through it
     *   provisionally, and back home at once when home's check then says healthy (unless a call holds it);
     * - home dead and a door healthy: that door, under the back-home rules;
     * - nothing healthy: offline, as without doors.
     * Runs as the [round], so no failover round starts beside it. A call that begins meanwhile holds the switch; the
     * race then runs again once it ends.
     */
    private suspend fun networkRace(route: EntryRoute) {
        val points = route.points
        val began = route.now()
        val checks = Channel<Pair<Int, EntryHealth>>(Channel.UNLIMITED)
        coroutineScope {
            fun checkIn(index: Int) {
                launch { checks.send(index to route.check(index, EntryProbeWhy.Network).health) }
            }

            var home = HomeAtStart.Waiting
            // -1: the doors' checks have not started.
            var doorsPending = -1
            val healthy = ArrayList<Int>()

            fun note(event: Pair<Int, EntryHealth>) {
                val (index, health) = event
                if (index == 0) {
                    // Any answer of the server, "maintenance" included, keeps home; only a dead check is a failure.
                    home = if (health == EntryHealth.Dead) HomeAtStart.Failed else HomeAtStart.Answered
                } else {
                    doorsPending--
                    if (health == EntryHealth.Healthy && !route.isHeld(index) && !route.heldFor401(index)) healthy += index
                }
            }

            checkIn(0)
            var door = -1
            race@ while (door < 0) {
                if (doorsPending < 0 && startDoorChecks(route.now() - began, home)) {
                    val doors = entryCandidates(points.size, { route.isHeld(it) }, except = 0)
                    doorsPending = doors.size
                    for (i in doors) checkIn(i)
                }
                when (val step = startStep(home, healthy.firstOrNull(), doorsPending != 0)) {
                    EntryStartStep.Wait -> if (doorsPending < 0) {
                        val wait = (began + ENTRY_START_RACE_MS - route.now()).coerceAtLeast(1)
                        withTimeoutOrNull(wait) { checks.receive() }?.let { note(it) }
                    } else {
                        note(checks.receive())
                    }
                    EntryStartStep.StayHome -> break@race
                    EntryStartStep.Offline -> {
                        noneHealthy(route)
                        break@race
                    }
                    is EntryStartStep.Provisional -> door = step.door
                    is EntryStartStep.Confirmed -> door = step.door
                }
            }
            if (door < 0) return@coroutineScope
            // Moved on meanwhile (another list, a switch).
            if (current !== route || route.points !== points || route.state.value.active != 0) return@coroutineScope
            // The call gate again, at the moment of the switch (rule 15): no switch of any kind during a call (D9).
            if (callBusy()) {
                networkAfterCall = true
                afterTheCall(route)
                return@coroutineScope
            }
            val provisional = home == HomeAtStart.Waiting
            if (!route.switchTo(door, EntrySwitchReason.Startup)) return@coroutineScope
            onChanged()
            if (provisional) {
                while (home == HomeAtStart.Waiting) note(checks.receive())
                if (current !== route || route.state.value.active != door) return@coroutineScope
                if (whileProvisional(home, callBusy()) == ProvisionalStep.GoHome) {
                    if (route.switchTo(0, EntrySwitchReason.ProvisionalHome)) onChanged()
                    return@coroutineScope
                }
            }
            // The other doors' checks still under way end by themselves (5 s at most); they only set their holds.
            watchHome(route)
        }
    }

    /**
     * Entry [index] did not answer, or answered 502 to 504 (or 400 through a door: [answered]): checked, and when it is
     * dead and in use, left. Such an answer from an entry not in use has that entry checked too, and held when dead, so
     * later picks pass it over (rule 7); a miss from one is not looked at (rule 16 is about the entry in use).
     */
    private fun suspect(route: EntryRoute, index: Int, answered: Boolean = false) {
        if (current !== route || !route.points.hasDoors || route.pinned != null || route.offline || route.starting) return
        if (index != route.state.value.active) {
            if (answered) checkAside(route, index)
            return
        }
        // One check of an entry at a time (rule 7), and a pause after a round that found nothing.
        if (round?.isActive == true || route.now() < roundFloorUntil) return
        round = scope.launch {
            if (route.check(index, EntryProbeWhy.Failover).health != EntryHealth.Dead) return@launch
            failOver(route, index)
        }
    }

    /** One check of entry [index], not the one in use (rule 7): one at a time per entry; a round under way checks it itself. */
    private fun checkAside(route: EntryRoute, index: Int) {
        if (round?.isActive == true || aside[index]?.isActive == true) return
        // Its hold, when dead, is set by the check itself (reason dead or trusted-domain).
        aside[index] = scope.launch { if (current === route) route.check(index, EntryProbeWhy.Failover) }
    }

    private suspend fun failOver(route: EntryRoute, dead: Int) {
        if (current !== route || route.state.value.active != dead) return
        if (!mayFailOver(callBusy())) {
            failoverAfterCall = true
            afterTheCall(route)
            return
        }
        val points = route.points
        val found = coroutineScope {
            entryCandidates(points.size, { route.isHeld(it) }, except = dead)
                .map { i -> async { i to sampleTwice(route, i) } }
                .awaitAll()
                .toMap()
        }
        if (current !== route || route.starting || route.state.value.active != dead || route.points !== points) return
        // Read after this round's healthy checks ended their dead holds (rule 11): what is still held, a door that
        // answered 401 above all, is taken only when nothing else is healthy.
        when (val choice = chooseEntry(found) { route.isHeld(it) || route.heldFor401(it) }) {
            is EntryChoice.Use -> {
                // The call gate again, at the moment of the switch (rule 15): a call may have begun during the checks.
                if (!mayFailOver(callBusy())) {
                    failoverAfterCall = true
                    afterTheCall(route)
                    return
                }
                if (route.switchTo(choice.index, EntrySwitchReason.Dead)) switched(route)
            }
            // Nothing healthy ("maintenance" answers included: no switch, rule 14): offline, as without doors.
            EntryChoice.None -> noneHealthy(route)
        }
    }

    /**
     * No entry is healthy: the next round waits [ROUND_FLOOR_MS], and while the app is in front one then runs by itself
     * (rule 16: at least every 15 s; the feeds' own misses come up to 30 s apart).
     */
    private fun noneHealthy(route: EntryRoute) {
        roundFloorUntil = route.now() + ROUND_FLOOR_MS
        if (recheck?.isActive == true) return
        recheck = scope.launch {
            delay(ROUND_FLOOR_MS)
            if (current === route && inFront) suspect(route, route.state.value.active)
        }
    }

    /** Two samples of entry [index], the second right after the first answered (only a healthy first is worth one). */
    private suspend fun sampleTwice(route: EntryRoute, index: Int): List<EntrySample> {
        val first = route.check(index, EntryProbeWhy.Failover)
        if (first.health != EntryHealth.Healthy) return listOf(first.sample)
        return listOf(first.sample, route.check(index, EntryProbeWhy.Failover).sample)
    }

    /**
     * What a call held back (the route's move after a cleared 401, [networkAfterCall], [failoverAfterCall]) runs once the
     * call has ended.
     */
    private fun afterTheCall(route: EntryRoute) {
        if (afterCall?.isActive == true) return
        afterCall = scope.launch {
            while (callBusy()) delay(CALL_POLL_MS)
            if (current !== route) return@launch
            val net = networkAfterCall
            val fail = failoverAfterCall
            networkAfterCall = false
            failoverAfterCall = false
            // The move to where the password worked (rule 13), and the stop kept on for it lifted: what waited goes now,
            // also when the list no longer names that entry and nothing moves.
            if (route.endHeldMove()) switched(route)
            if (net) onNetwork(route)
            if (fail) suspect(route, route.state.value.active)
        }
    }

    /** The entry in use changed (or a 401 check settled): what the app does when the server answers again, and what follows. */
    private fun switched(route: EntryRoute) {
        onChanged()
        if (route.state.value.active > 0) watchHome(route) else homeWatch?.cancel()
        // A door still held for a 401 was taken (rule 11): its probe goes first.
        if (route.state.value.door401.active) probeDoor401(route)
    }

    /** The checks that take the app home again while it is on a door. */
    private fun watchHome(route: EntryRoute) {
        if (homeWatch?.isActive == true || route.pinned != null || following == null) return
        homeWatch = scope.launch {
            val leftAt = route.now()
            var done = 0
            var row = HomeRow()
            while (current === route && route.state.value.active > 0) {
                val now = route.now()
                // Home is back but a call, a transfer or the cooldown holds the app: look again in a while.
                val dueAt = if (row.confirmed) now + GATED_WAIT_MS else row.confirmDueAtMs ?: (leftAt + homeCheckDueMs(done))
                val kicked = withTimeoutOrNull((dueAt - now).coerceAtLeast(1)) { homeKick.receive() }
                if (current !== route || route.state.value.active == 0) break
                if (route.offline) {
                    withTimeoutOrNull(OFFLINE_WAIT_MS) { homeKick.receive() }
                    continue
                }
                row = row.after(route.check(0, kicked ?: EntryProbeWhy.Home).health, route.now())
                // Rule 21: the next scheduled check is at the next mark from leaving home, whatever check this was (a
                // mark, a kick, a confirming one). Marks missed while the phone slept or had no network are skipped,
                // never run back to back.
                val at = route.now()
                while (leftAt + homeCheckDueMs(done) <= at) done++
                if (row.confirmed && mayGoHome(callBusy(), transferBusy(), lastPlannedAt, route.now())) {
                    if (route.switchTo(0, EntrySwitchReason.HomeBack)) {
                        lastPlannedAt = route.now()
                        onChanged()
                    }
                    break
                }
            }
        }
    }

    /** One authenticated probe per hold-down after a door's 401, until it is confirmed or cleared (D10). */
    private fun probeDoor401(route: EntryRoute) {
        if (current !== route || door401?.isActive == true) return
        door401 = scope.launch {
            while (current === route && route.state.value.door401.active) {
                val wait = route.state.value.door401.nextProbeAtMs - route.now()
                if (route.offline || wait > 0) {
                    delay(if (route.offline) OFFLINE_WAIT_MS else wait)
                    continue
                }
                val auth = authorization ?: return@launch
                val probe = route.probeDoor401(auth)
                if (probe == null) {
                    delay(1_000)
                    continue
                }
                when (probe.outcome) {
                    Door401Outcome.Confirmed -> {
                        onRefused()
                        return@launch
                    }
                    Door401Outcome.Cleared -> {
                        cleared(route)
                        return@launch
                    }
                    // Settled nothing: the next probe waits one more hold-down (a target that gave no answer is held and
                    // passed over once, so the next probe goes elsewhere: rule 12).
                    Door401Outcome.Unconfirmed -> Unit
                }
            }
        }
    }

    /**
     * The password works after all (rule 13): a "server answers again" edge even with no switch (rule 8), so what waited
     * goes now. The route has moved to the entry that carried it already, unless a call held the move: then the stop
     * stays on and nothing is reloaded until the call ends (a reload now would go through the door that refuses the
     * password, one failed login each, for the whole call), and the move and the edge come then. Through the 401 door
     * itself nothing moves, and the door's hold has ended.
     */
    private fun cleared(route: EntryRoute) {
        if (route.state.value.heldMove != null) {
            if (callBusy()) {
                afterTheCall(route)
                return
            }
            // The route read a call as busy on the HTTP thread, and it has ended since: move now.
            route.endHeldMove()
        }
        switched(route)
    }

    private companion object {
        const val TAG = "TalqEntry"

        /** After a round that found nothing healthy, the next one waits this long at least. */
        const val ROUND_FLOOR_MS = 15_000L

        const val CALL_POLL_MS = 5_000L
        const val OFFLINE_WAIT_MS = 15_000L
        const val GATED_WAIT_MS = 60_000L
    }
}
