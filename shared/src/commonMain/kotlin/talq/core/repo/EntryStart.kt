package talq.core.repo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import talq.core.TalkClient
import talq.core.TalkError
import talq.core.model.TalkCapabilities
import talq.core.model.UserInfo
import talq.core.net.ENTRY_START_RACE_MS
import talq.core.net.EntryChoice
import talq.core.net.EntryHealth
import talq.core.net.EntryHeldReason
import talq.core.net.EntryProbeWhy
import talq.core.net.EntryReply
import talq.core.net.EntryRoute
import talq.core.net.EntrySample
import talq.core.net.EntryStartStep
import talq.core.net.EntrySwitchReason
import talq.core.net.HomeAtStart
import talq.core.net.chooseEntry
import talq.core.net.entryCandidates
import talq.core.net.startStep

/** An account's first answer: what the server can do, and who the user is. */
internal suspend fun firstAnswer(client: TalkClient): Pair<TalkCapabilities, UserInfo> = coroutineScope {
    // At once: neither needs the other's answer, and a 401 to either ends both.
    val user = async { client.currentUser() }
    client.capabilities() to user.await()
}

/**
 * [firstAnswer] for an account with doors, restored from its stored app password while the route is on home (spec
 * 5.5, rule 17; the caller checks both). The first request goes to home, as without doors, and a healthy network
 * never waits for anything else. When home has not answered after [ENTRY_START_RACE_MS] (or failed before), the
 * doors' health checks start beside it:
 * - home answers first (any HTTP status but 502, 503 or 504): home stays;
 * - a healthy door answers first: the request is sent again through it and the app goes on through that door
 *   PROVISIONALLY, while home's request (who the user is) stays on its way to its own end; the route's listener
 *   takes the app back home the moment it answers (a silently filtered path shows as a timeout, so waiting for
 *   home to fail would cost the whole timeout on exactly the networks the doors are for);
 * - home failed and a door is healthy: that door, for good (the back-home rules apply from here);
 * - the door's own request gets no answer, a 502 to 504 its check finds dead, or a 403 (a door may refuse a
 *   network): that door is held dead and the next healthy one gets the request (rule 18); none left: the race waits
 *   for home, which takes the app back whether it answers or fails;
 * - a 401 through the door is a door 401 (D10): the race never takes that door, home's own answer still counts,
 *   and without one the account is kept while the route's probe decides;
 * - nothing answers: home's error, as without doors. Home is held like a dead entry once it failed.
 * While a door's 401 waits for its probe, nothing authenticated goes out at all (D10).
 */
internal suspend fun firstAnswerThroughEntries(client: TalkClient, route: EntryRoute): Pair<TalkCapabilities, UserInfo> {
    if (route.state.value.door401.active) {
        throw TalkError.Network(IllegalStateException("held back until a 401 through another way in is confirmed"))
    }
    val points = route.points
    // Home's first request, in a scope of its own: a door that wins leaves it on its way to its own end.
    val outer = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    var homeGoesOn = false
    // This start reads what its own requests meet; the app's entry watch must not run a failover round beside it.
    route.starting = true
    try {
        val homeUser = outer.async { client.currentUser() }
        val homeCaps = outer.async { client.capabilities() }
        val home = outer.async { tryHome(route) { homeCaps.await() to homeUser.await() } }
        val early = withTimeoutOrNull(ENTRY_START_RACE_MS) { home.await() }
        if (early is HomeTry.Answered) return early.result.getOrThrow()

        var homeNow = if (early is HomeTry.Failed) HomeAtStart.Failed else HomeAtStart.Waiting
        var homeError: Throwable? = (early as? HomeTry.Failed)?.error
        var homeAnswer: Result<Pair<TalkCapabilities, UserInfo>>? = null
        val events = Channel<StartEvent>(Channel.UNLIMITED)
        if (early == null) outer.launch { events.send(StartEvent.Home(home.await())) }
        val doors = entryCandidates(points.size, { route.isHeld(it) }, except = 0)
        for (i in doors) {
            outer.launch {
                val checked = route.check(i, EntryProbeWhy.Startup)
                events.send(StartEvent.Door(i, checked.health, checked.ms))
            }
        }
        var pending = doors.size
        // Healthy doors so far, with their check's time.
        val healthy = LinkedHashMap<Int, Long>()

        // The door the request goes through next: only one not held after its check (a healthy check ended a dead
        // hold), never one still held for a 401, and among them rule 14's order (the fastest, an earlier-listed one
        // within 100 ms of it).
        fun nextDoor(): Int? {
            val usable = healthy.filterKeys { !route.isHeld(it) && !route.heldFor401(it) }
            val choice = chooseEntry(usable.mapValues { (_, ms) -> listOf(EntrySample(EntryHealth.Healthy, ms)) })
            return (choice as? EntryChoice.Use)?.index
        }

        suspend fun next() {
            when (val event = events.receive()) {
                is StartEvent.Home -> when (val tried = event.tried) {
                    is HomeTry.Answered -> {
                        homeNow = HomeAtStart.Answered
                        homeAnswer = tried.result
                    }
                    is HomeTry.Failed -> {
                        homeNow = HomeAtStart.Failed
                        homeError = tried.error
                    }
                }
                is StartEvent.Door -> {
                    pending--
                    if (event.health == EntryHealth.Healthy) healthy[event.index] = event.ms
                }
            }
        }

        while (true) {
            when (val step = startStep(homeNow, nextDoor(), pending > 0)) {
                EntryStartStep.Wait -> next()
                EntryStartStep.StayHome -> {
                    // Home answered while the app was on a door that had just failed its request: back home.
                    route.switchTo(0, EntrySwitchReason.ProvisionalHome)
                    return checkNotNull(homeAnswer).getOrThrow()
                }
                EntryStartStep.Offline -> {
                    // Left on a door whose request failed, and home failed too: no door is confirmed, so back home, as
                    // when no door was ever tried (a start-up switch, rule 25; desktop's NoEntry), and the next restore
                    // races again (rule 17). A door whose 401 waits for its probe is kept: the probe decides.
                    if (!route.state.value.door401.active) route.switchTo(0, EntrySwitchReason.Startup)
                    throw homeError ?: TalkError.Network(IllegalStateException("no way in answered"))
                }
                is EntryStartStep.Provisional, is EntryStartStep.Confirmed -> {
                    val door = when (step) {
                        is EntryStartStep.Provisional -> step.door
                        is EntryStartStep.Confirmed -> step.door
                        else -> error("unreachable")
                    }
                    healthy.remove(door)
                    route.switchTo(door, EntrySwitchReason.Startup)
                    val viaDoor = try {
                        Result.success(firstAnswer(client))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        Result.failure(e)
                    }
                    val answer = viaDoor.getOrNull()
                    if (answer != null) {
                        if (step is EntryStartStep.Provisional) {
                            // Only who the user is stays on its way: two answers that both set the session's cookies
                            // must not mix them.
                            homeCaps.cancel()
                            homeGoesOn = true
                            route.startedOnDoor(door, outer.async { atStart(tryHome(route) { homeUser.await() }) })
                        } else {
                            route.startedOnDoor(door, null)
                        }
                        return answer
                    }
                    val failure = checkNotNull(viaDoor.exceptionOrNull())
                    when {
                        // A 401 through the door (rule 18): while its check is open the door's client sees a failed
                        // connection, not a 401 (the route recorded it first), so the route tells the two apart. The race
                        // never takes that door, and the D10 probe is the next authenticated request. Home's own answer
                        // still counts; without one the account is kept, and the probe's verdict decides (rule 13).
                        failure is TalkError.Unauthorized || route.state.value.door401.active || route.heldFor401(door) -> {
                            while (homeNow == HomeAtStart.Waiting) next()
                            homeAnswer?.let { answer ->
                                // Home's cloud/user carried the password and got a 2xx: that clears the door's 401 check
                                // even when it landed before the 401 opened it (rule 9), and the app goes home (rule 13).
                                // Nothing when the check has cleared already.
                                if (answer.isSuccess) route.report(0, EntryReply.Status(200), authenticatedUser = true)
                                return answer.getOrThrow()
                            }
                            throw failure
                        }
                        // No answer, a 403 (a door may refuse a network: never "the password is refused"), or a 502 to 504
                        // whose check finds the door dead: held dead, and the next healthy door gets the request.
                        failure is TalkError.Network || failure is TalkError.Forbidden ||
                            (failure is TalkError.Server && failure.status in 502..504 &&
                                route.check(door, EntryProbeWhy.Startup).health == EntryHealth.Dead) -> {
                            // A dead check has held it already.
                            if (failure !is TalkError.Server) route.hold(door, EntryHeldReason.Dead)
                            // None left: the race waits for home where it is (rule 18), as desktop's does. Home answering
                            // brings the app back (provisional-home), home failing too (startup, above). Never reason=dead
                            // here: that names a failover round's pick (rule 25).
                        }
                        // The server answered through the door, as it would have through home.
                        else -> throw failure
                    }
                }
            }
        }
    } finally {
        route.starting = false
        if (!homeGoesOn) outer.cancel()
    }
}

/** How home's request at start ended. */
private sealed interface HomeTry<out T> {
    /** Any HTTP answer (an error status included), but a 502, 503 or 504 whose health check said dead. */
    class Answered<T>(val result: Result<T>) : HomeTry<T>

    /** No answer (a transport failure or its timeout), or a 502, 503 or 504 with home's health check dead. */
    class Failed(val error: Throwable) : HomeTry<Nothing>
}

private sealed interface StartEvent {
    class Home(val tried: HomeTry<Pair<TalkCapabilities, UserInfo>>) : StartEvent

    class Door(val index: Int, val health: EntryHealth, val ms: Long) : StartEvent
}

private suspend fun <T> tryHome(route: EntryRoute, block: suspend () -> T): HomeTry<T> = try {
    HomeTry.Answered(Result.success(block()))
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    val failed = when {
        // No answer (a transport failure or its timeout): home is held like any dead entry (rule 17), so the D10 probe
        // and a failover pass it over until the hold ends.
        e is TalkError.Network -> {
            route.hold(0, EntryHeldReason.Dead)
            true
        }
        // Maybe a door's own answer, maybe the server's: only a health check tells (a dead one holds home).
        e is TalkError.Server && e.status in 502..504 -> route.check(0, EntryProbeWhy.Startup).health == EntryHealth.Dead
        else -> false
    }
    if (failed) HomeTry.Failed(e) else HomeTry.Answered(Result.failure(e))
}

private fun atStart(tried: HomeTry<*>): HomeAtStart = if (tried is HomeTry.Answered<*>) HomeAtStart.Answered else HomeAtStart.Failed
