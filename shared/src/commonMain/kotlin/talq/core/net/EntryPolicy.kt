package talq.core.net

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The rules for choosing which entry point (see [EntryPoints]) carries an account's traffic: how a health
 * check and an ordinary answer are read, which entry is chosen, how long a dead one is left alone, and when
 * the app goes back home. Meant to match TalQ for desktop's EntryPointPolicy.h rule for rule, number for
 * number and log line for log line (both follow the same design); a difference between the two is a bug.
 * Pure: no clock, no network, no threads; the caller measures and passes the time in.
 *
 * Home is the first choice and sticky: the app leaves it only when it is confirmed unreachable, and goes
 * back as soon as it is confirmed healthy again (with hysteresis). A door that answers is not enough: a
 * door whose own path to the server is down still answers (502), so only a Nextcloud answer through it
 * (GET /status.php) proves the whole way.
 */

/** At start, home's first request waits this long alone before the doors' health checks start beside it. */
const val ENTRY_START_RACE_MS = 1_500L

/** One health check's whole time (GET <entry>/status.php). */
const val ENTRY_CHECK_TIMEOUT_MS = 5_000L

/**
 * Among healthy doors, the earliest in the list wins when it is at most this much slower than the fastest:
 * the list order is the organisation's preference, and a few milliseconds should not override it.
 */
const val ENTRY_LIST_ORDER_MS = 100L

/** The first hold-down of an entry found dead. It doubles with each failure in a row, up to [ENTRY_HOLD_MAX_MS]. */
const val ENTRY_HOLD_MS = 60_000L

const val ENTRY_HOLD_MAX_MS = 15 * 60_000L

/** While on a door, home is checked this long after the switch: 1, 2, 5 and 10 minutes... */
val ENTRY_HOME_CHECKS_MS: List<Long> = listOf(60_000L, 120_000L, 300_000L, 600_000L)

/** ...then every 15 minutes. */
const val ENTRY_HOME_CHECK_EVERY_MS = 15 * 60_000L

/** Two healthy home checks in a row, at least this far apart, confirm that home is back. */
const val ENTRY_HOME_CONFIRM_MS = 30_000L

/** A planned switch (back home) waits at least this long after the last planned switch. */
const val ENTRY_SWITCH_COOLDOWN_MS = 10 * 60_000L

/**
 * A health check reads at most this much of the answer; status.php's is a few hundred bytes. The same figure as
 * TalQ for desktop's (rule 6 of the spec's 5.15), so both apps read a long hostile body the same way: dead.
 */
const val ENTRY_STATUS_BODY_MAX = 64 * 1024

// ------------------------------------------------------------------------------ the health check

/** What a health check found. */
enum class EntryHealth {
    /** The whole way works: through this entry to the server, its web server and PHP. */
    Healthy,

    /** The server answered that it is in maintenance: every entry would say the same, so no switch. */
    Maintenance,

    /** Dead for now. */
    Dead,
}

/**
 * Reads a health check: GET <entry>/status.php without Authorization or cookies, [ENTRY_CHECK_TIMEOUT_MS] in
 * all. [status] null: no answer at all (transport or TLS failure, timeout). Only a 200 whose body is a JSON object
 * (at most [ENTRY_STATUS_BODY_MAX] long, nested at most 4 deep) with `installed` the real JSON boolean true counts:
 * then `maintenance` false is healthy and true is [EntryHealth.Maintenance]. Anything else is dead for now: a
 * door's own 502 while its way to the server is down, a captive portal's 200 page, the "Trusted domain" 400 of a
 * door that sends the wrong Host, a "maintenance" without `installed` (desktop's readHealthCheck, rule 6).
 */
fun readStatusCheck(status: Int?, body: String?): EntryHealth {
    if (status != 200) return EntryHealth.Dead
    val o = smallJsonObject(body) ?: return EntryHealth.Dead
    fun flag(key: String): Boolean? = (o[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    if (flag("installed") != true) return EntryHealth.Dead
    return when (flag("maintenance")) {
        true -> EntryHealth.Maintenance
        false -> EntryHealth.Healthy
        null -> EntryHealth.Dead
    }
}

/**
 * Whether a status.php answer is Nextcloud's "Trusted domain error" (400, JSON code 15): a door that does not
 * send the server's own Host. Such a door is dead and held down like any other, with its own log reason.
 */
fun isTrustedDomainError(status: Int?, body: String?): Boolean {
    if (status != 400) return false
    val code = smallJsonObject(body)?.get("code") as? JsonPrimitive ?: return false
    return !code.isString && code.content == "15"
}

/** [body] as a JSON object when it is short and shallow enough to be one of status.php's answers. */
private fun smallJsonObject(body: String?): JsonObject? {
    if (body == null || body.length > ENTRY_STATUS_BODY_MAX || jsonDeeperThan(body, 4)) return null
    return try {
        Json.parseToJsonElement(body) as? JsonObject
    } catch (e: Exception) {
        null
    }
}

// ------------------------------------------------------------------------------ ordinary answers

/** What came back for one ordinary request, as the HTTP stack saw it. */
sealed interface EntryReply {
    /** No answer: DNS failure, connection refused, connect timeout, TLS failure, reset before any status line. */
    data object NoAnswer : EntryReply

    /** The request went out, then timed out (long-polls included): the server may just be slow. */
    data object TimedOut : EntryReply

    /**
     * An HTTP status. [fromNetwork] false: the HTTP stack made the answer itself (OkHttp answers an
     * only-if-cached miss with a 504 of its own), so it says nothing about any entry.
     */
    data class Status(val code: Int, val fromNetwork: Boolean = true) : EntryReply
}

/** What an ordinary answer means for the entry it came through. */
enum class EntryReading {
    /** The server answered: reachable, as always. */
    Answered,

    /** No answer: a miss, as always. With doors, the entry choice runs before the app calls itself offline. */
    Miss,

    /**
     * 502, 503 or 504 through an account with doors, or any 400 through a door: never "reachable" by itself; this
     * entry's health check runs at once (one at a time). A door that sends its own Host gets Nextcloud's 400 page on
     * every request, and only status.php names it (code 15): healthy = it was the server's own answer, nothing
     * changes; dead = the door is held (reason trusted-domain or dead) and, in use, left.
     */
    CheckNow,

    /** Slow, not gone (the server holds some requests for 90 s): never a switch by itself. */
    Slow,

    /** 401 through home: the password is refused, as always. */
    Refused,

    /**
     * 401 through a door: maybe the door dropped the Authorization header. No sign-out and nothing deleted; the
     * door is held down, and until a 401 is confirmed nothing authenticated goes out but one probe per hold-down
     * (see [door401ProbeVia]). Every 401 counts as a failed login against the person's address at the server.
     */
    Door401,

    /** Not an entry's answer: changes nothing. */
    Ignore,
}

/**
 * Reads [reply] for the active entry. [viaDoor]: it came through a door, not home. [hasDoors]: the account has
 * doors at all; without them every answer reads exactly as before entry points existed (a 503 is an answer).
 */
fun readEntryReply(reply: EntryReply, viaDoor: Boolean, hasDoors: Boolean): EntryReading = when (reply) {
    EntryReply.NoAnswer -> EntryReading.Miss
    EntryReply.TimedOut -> EntryReading.Slow
    is EntryReply.Status -> when {
        !reply.fromNetwork -> EntryReading.Ignore
        reply.code == 401 -> if (viaDoor) EntryReading.Door401 else EntryReading.Refused
        !hasDoors -> EntryReading.Answered
        reply.code == 502 || reply.code == 503 || reply.code == 504 -> EntryReading.CheckNow
        // Any 400 through a door, on any route, whatever its body (rule 7); the 400 itself still goes to its owner.
        viaDoor && reply.code == 400 -> EntryReading.CheckNow
        else -> EntryReading.Answered
    }
}

// ------------------------------------------------------------------------------ choosing

/** One health check of one entry: what it found and its whole round trip. */
data class EntrySample(val health: EntryHealth, val ms: Long)

/** What the entry choice found. */
sealed interface EntryChoice {
    /** Go on through entry [index] (0 = home). */
    data class Use(val index: Int) : EntryChoice

    /** No entry is healthy ("maintenance" answers included: no switch, 5.3): offline, as without entry points. */
    data object None : EntryChoice
}

/**
 * The entries to check, in order: every entry but [except] (the active entry just found dead), those not held
 * down first (home first, then the doors in list order), then the held ones. Held entries are checked too (rule
 * 11): a healthy check ends a dead or trusted-domain hold, and the pick ([chooseEntry]) takes a held entry only
 * when no other one is healthy.
 */
fun entryCandidates(count: Int, isHeld: (Int) -> Boolean, except: Int = -1): List<Int> {
    val (held, free) = (0 until count).filter { it != except }.partition(isHeld)
    return free + held
}

/**
 * The choice after the active entry was found dead ([samples]: the checks of this round per entry index, two
 * per entry, the second taken right after the first answered; entries not checked are absent). An entry counts
 * only when EVERY sample that landed was healthy (one dead sample makes it dead, rule 14); its time is its best
 * sample. "Maintenance" is never chosen: with another entry healthy the pick goes on without it, and with none
 * healthy there is no switch (5.3), which is [EntryChoice.None]. [isHeld]: read after this round's healthy checks
 * ended their holds; the entries it names count only when no other one is healthy (desktop's pickFailover, two
 * passes). In each pass:
 * - home wins whenever it is healthy;
 * - else among healthy doors the lowest time wins. The time is the whole round trip through the door to the
 *   server, not a connect to the door, since a near door may sit far from the server. The earliest door in the
 *   list whose time is within [ENTRY_LIST_ORDER_MS] of the fastest (that much slower at most, inclusive) is taken.
 */
fun chooseEntry(samples: Map<Int, List<EntrySample>>, isHeld: (Int) -> Boolean = { false }): EntryChoice {
    fun time(index: Int): Long? {
        val list = samples[index]?.takeIf { it.isNotEmpty() } ?: return null
        if (list.any { it.health != EntryHealth.Healthy }) return null
        return list.minOf { it.ms }
    }
    for (held in listOf(false, true)) {
        if (0 in samples && isHeld(0) == held && time(0) != null) return EntryChoice.Use(0)
        val healthy = samples.keys.filter { it > 0 && isHeld(it) == held }.sorted().mapNotNull { i -> time(i)?.let { i to it } }
        val fastest = healthy.minOfOrNull { it.second } ?: continue
        return EntryChoice.Use(healthy.first { it.second <= fastest + ENTRY_LIST_ORDER_MS }.first)
    }
    return EntryChoice.None
}

// ------------------------------------------------------------------------------ start

/** How far home's first request at start (restore, or after a network change) has come. */
enum class HomeAtStart {
    Waiting,

    /** Any HTTP answer but 502, 503 or 504 (those count only once home's health check says healthy). */
    Answered,

    /** A transport failure, its timeout, or a 502/503/504 whose health check said dead. */
    Failed,
}

/**
 * Whether the doors' health checks start now, beside home's first request (never cancelling it): once it has
 * had no answer for [ENTRY_START_RACE_MS], or at once when it failed. A healthy network never waits for them.
 */
fun startDoorChecks(elapsedMs: Long, home: HomeAtStart): Boolean =
    home == HomeAtStart.Failed || (home == HomeAtStart.Waiting && elapsedMs >= ENTRY_START_RACE_MS)

/** What the start does next. */
sealed interface EntryStartStep {
    data object Wait : EntryStartStep

    /** Home answered first: home stays, nothing else happens. */
    data object StayHome : EntryStartStep

    /**
     * A healthy door answered before home: go on through it for now (the first request is sent again through
     * it), while home's own request stays in flight. See [whileProvisional].
     */
    data class Provisional(val door: Int) : EntryStartStep

    /** Home failed and [door] is healthy: the door is the active entry; the back-home rules apply from here. */
    data class Confirmed(val door: Int) : EntryStartStep

    /** Home failed and no door is healthy: offline, as without entry points. */
    data object Offline : EntryStartStep
}

/**
 * One step of the start. [healthyDoor]: the first door whose check came back healthy, if any yet.
 * [doorChecksPending]: door checks still under way (or not started). A start-up switch is not a planned one:
 * it starts no cooldown.
 */
fun startStep(home: HomeAtStart, healthyDoor: Int?, doorChecksPending: Boolean): EntryStartStep = when {
    home == HomeAtStart.Answered -> EntryStartStep.StayHome
    healthyDoor != null && home == HomeAtStart.Waiting -> EntryStartStep.Provisional(healthyDoor)
    healthyDoor != null -> EntryStartStep.Confirmed(healthyDoor)
    home == HomeAtStart.Failed && !doorChecksPending -> EntryStartStep.Offline
    else -> EntryStartStep.Wait
}

/** What a provisional door does when home's first request moves on. */
enum class ProvisionalStep {
    Wait,

    /** Home answered: back home at once, without checks or cooldown. */
    GoHome,

    /** Home failed, or a call holds the app where it is: the door stays, under the ordinary back-home rules. */
    KeepDoor,
}

/**
 * While on a door won at start: home answering takes the app back at once, unless a call rings or runs (or a
 * room join waits for its call join, [callBusy]); then, and when home fails, the door stays as a normal one.
 * Winning a door before home has failed is on purpose: a silently filtered path shows as a timeout, not a
 * refusal, so waiting for home to fail would cost its whole timeout on exactly the networks this is for.
 */
fun whileProvisional(home: HomeAtStart, callBusy: Boolean): ProvisionalStep = when (home) {
    HomeAtStart.Waiting -> ProvisionalStep.Wait
    HomeAtStart.Answered -> if (callBusy) ProvisionalStep.KeepDoor else ProvisionalStep.GoHome
    HomeAtStart.Failed -> ProvisionalStep.KeepDoor
}

// ------------------------------------------------------------------------------ hold-down

/**
 * An entry found dead: not chosen before [untilMs]. [failures]: dead in a row so far; [forMs]: this hold's length;
 * [reason]: why, as the `[ENTRY] held` line names it.
 */
data class EntryHold(val failures: Int, val untilMs: Long, val forMs: Long, val reason: EntryHeldReason = EntryHeldReason.Dead) {
    fun isHeld(nowMs: Long): Boolean = nowMs < untilMs

    /**
     * Held, for choosing where to go (rules 11 and 12, desktop's HoldDowns::heldForChoice): held down now, or a door that
     * answered 401 and has let no authenticated request through since, a hold that outlives its time. Until then the door
     * may still drop the password, and each authenticated request through it costs a failed login: the failover pick takes
     * it last, no race takes it, and the 401 probe passes it over.
     */
    fun heldForChoice(nowMs: Long): Boolean = isHeld(nowMs) || forDoor401

    /**
     * A 401 came back through this door (D10). Only an authenticated 2xx through it ends such a hold (rule 11): a
     * healthy status.php carries no password, so it cannot show that the door passes one. Kept after its time runs out.
     */
    val forDoor401: Boolean get() = reason == EntryHeldReason.Door401
}

/** The length of the hold after [failures] in a row: 60 s, doubling each time, at most 15 min. */
fun entryHoldMs(failures: Int): Long =
    (ENTRY_HOLD_MS shl (failures - 1).coerceIn(0, 10)).coerceAtMost(ENTRY_HOLD_MAX_MS)

/**
 * The hold after one more failure, for [reason], of an entry held by [previous] (null: none). A door that answered 401
 * stays a door-401 case even when it later also looks dead (desktop's HoldDowns::hold). A healthy check ends a dead or
 * trusted-domain hold (null); see [EntryHold.forDoor401] for the other.
 */
fun holdEntry(previous: EntryHold?, nowMs: Long, reason: EntryHeldReason = EntryHeldReason.Dead): EntryHold {
    val failures = (previous?.failures ?: 0) + 1
    val forMs = entryHoldMs(failures)
    val why = if (previous?.forDoor401 == true) EntryHeldReason.Door401 else reason
    return EntryHold(failures, nowMs + forMs, forMs, why)
}

// ------------------------------------------------------------------------------ back home

/**
 * When home's next scheduled check is due while on a door, in ms after the switch to that door: 1, 2, 5 and
 * 10 minutes, then every 15 (25, 40, ...). [done]: scheduled checks already run since the switch. A network
 * change and the app coming to the front check home at once as well, outside this schedule.
 */
fun homeCheckDueMs(done: Int): Long {
    val first = ENTRY_HOME_CHECKS_MS
    if (done < first.size) return first[maxOf(done, 0)]
    return first.last() + (done - first.size + 1) * ENTRY_HOME_CHECK_EVERY_MS
}

/**
 * Home's healthy checks in a row while on a door. [healthySinceMs]: the first of them, null when the last
 * check was not healthy. [confirmed]: the latest healthy check came at least [ENTRY_HOME_CONFIRM_MS] after
 * the first one, so home is back (whether the app may go now is [mayGoHome]'s).
 */
data class HomeRow(val healthySinceMs: Long? = null, val confirmed: Boolean = false) {
    /** The row after a home check that found [health] at [nowMs]. Maintenance is not healthy: it breaks the row. */
    fun after(health: EntryHealth, nowMs: Long): HomeRow {
        if (health != EntryHealth.Healthy) return HomeRow()
        val since = healthySinceMs ?: nowMs
        return HomeRow(since, nowMs - since >= ENTRY_HOME_CONFIRM_MS)
    }

    /**
     * When the confirming check is due after a first healthy one: [ENTRY_HOME_CONFIRM_MS] after it, not at the
     * schedule's next slot, which can be 15 minutes away. Null when there is nothing to confirm.
     */
    val confirmDueAtMs: Long? get() = if (confirmed) null else healthySinceMs?.plus(ENTRY_HOME_CONFIRM_MS)
}

/**
 * Whether the app may go back home now that home is confirmed: no call rings or runs (nor waits between a room
 * join and its call join), no upload or download is under way, and the last planned switch was at least
 * [ENTRY_SWITCH_COOLDOWN_MS] ago ([lastPlannedSwitchMs] null: none yet). Going home is itself a planned switch;
 * a start-up switch or a failover is not.
 */
fun mayGoHome(callBusy: Boolean, transferBusy: Boolean, lastPlannedSwitchMs: Long?, nowMs: Long): Boolean =
    !callBusy && !transferBusy && (lastPlannedSwitchMs == null || nowMs - lastPlannedSwitchMs >= ENTRY_SWITCH_COOLDOWN_MS)

/**
 * Whether a failover away from a dead entry may run now: never while a call rings or runs, nor between a room
 * join and its call join (the server ties the call to the session that joined the room). It runs when the
 * call ends; the call itself runs on signaling and media, which fail over by themselves. No cooldown applies.
 */
fun mayFailOver(callBusy: Boolean): Boolean = !callBusy

// ------------------------------------------------------------------------------ a 401 through a door

/**
 * Where the one authenticated probe (GET cloud/user) of each hold-down goes after a 401 through [door]: home
 * when it is not held down, else another door that is not, else the same door. With the test override's pin
 * ([pinned], debug builds only) always the pinned entry, as on desktop: a success through another entry could not
 * move the app off the pin, so it would only clear the 401 and send the pinned door's refused requests again, each a
 * failed login against the user's address. Through the pin itself a door that drops the password stays unconfirmed
 * and waits one hold-down per probe, and never signs out.
 */
fun door401ProbeVia(door: Int, count: Int, isHeld: (Int) -> Boolean, pinned: Int? = null): Int {
    if (pinned != null) return pinned
    if (door != 0 && !isHeld(0)) return 0
    for (i in 1 until count) if (i != door && !isHeld(i)) return i
    return door
}

/**
 * Where the probe of [check] goes (rule 12), with the account's [holds] at [nowMs]: [door401ProbeVia], where an entry
 * counts as held as [EntryHold.heldForChoice] says. So a door still held for an EARLIER 401 is passed over also once its
 * hold-down has run out (desktop's DoorAuthCheck::probeTarget): if it drops the password too, its 401 would read as a
 * second entry confirming this one, and sign the user out. The entry whose last probe got no HTTP answer
 * ([Door401Check.missed]) is passed over once as well.
 */
fun door401ProbeTarget(check: Door401Check, holds: Map<Int, EntryHold>, count: Int, nowMs: Long, pinned: Int? = null): Int =
    door401ProbeVia(check.door, count, { i -> i == check.missed || holds[i]?.heldForChoice(nowMs) == true }, pinned)

/** What the probe after a door's 401 showed. */
enum class Door401Outcome {
    /** A 401 through home or another entry: the password really is refused; handle it as a 401 from home. */
    Confirmed,

    /** The password works: go on (the door stays held down if the probe went another way). */
    Cleared,

    /** Nothing learnt (no answer, another status, or a 401 through the same door): wait for the next hold-down. */
    Unconfirmed,
}

/** Reads the probe sent through [via] after a 401 through [door]. Only a 401 from another entry confirms one. */
fun readDoor401Probe(door: Int, via: Int, reply: EntryReply): Door401Outcome = when {
    reply !is EntryReply.Status || !reply.fromNetwork -> Door401Outcome.Unconfirmed
    reply.code == 401 -> if (via != door) Door401Outcome.Confirmed else Door401Outcome.Unconfirmed
    reply.code in 200..299 -> Door401Outcome.Cleared
    else -> Door401Outcome.Unconfirmed
}

/** One event of a [Door401Check]: the state after it, and what it settled. */
data class Door401Step(val check: Door401Check, val outcome: Door401Outcome)

/**
 * The 401 rule (D10) as state, TalQ for desktop's DoorAuthCheck rule for rule. A door that drops the
 * Authorization header gets the server's real 401, and a 401 at start signs this app out and wipes the account.
 * So a 401 through a door never signs out or deletes anything until home or a SECOND entry confirms it (one
 * through the same door never does). Until then nothing authenticated goes out on any entry but ONE probe
 * (GET cloud/user) per hold-down: every 401 also counts as a failed login against the person's address at the
 * server (behind a shared address, against the whole office). Immutable: every event returns the next state.
 *
 * [door]: the door whose 401 is unconfirmed, 0 = none (home is never a door). [probes]: probes sent since it
 * began (for the `[ENTRY] door401` line). [missed]: the entry whose last probe got no HTTP answer, -1 = none; the
 * next probe passes it over once (rule 12), since its dead hold has run out by then (desktop's m_authProbeMissed).
 */
data class Door401Check(
    val door: Int = 0,
    val probes: Int = 0,
    val probeInFlight: Boolean = false,
    val waitMs: Long = ENTRY_HOLD_MS,
    val nextProbeAtMs: Long = 0L,
    val missed: Int = -1,
) {
    /** Authenticated traffic waits (the probe aside) while this is true. */
    val active: Boolean get() = door > 0

    /** A 401 came back through entry [via] (0 = home) on an ordinary request. */
    fun on401(via: Int, nowMs: Long): Door401Step = when {
        // Through home: the password is refused, as always.
        via == 0 -> Door401Step(Door401Check(), Door401Outcome.Confirmed)
        // The first probe may go at once.
        !active -> Door401Step(Door401Check(door = via, nextProbeAtMs = nowMs), Door401Outcome.Unconfirmed)
        // A second entry says the same.
        via != door -> Door401Step(Door401Check(), Door401Outcome.Confirmed)
        // The same door again: requests that were already on their way.
        else -> Door401Step(this, Door401Outcome.Unconfirmed)
    }

    /**
     * A GET cloud/user that carried the password got a 2xx answer through some entry: the password works (rule 9).
     * Only that answer shows it: a door that drops the header still gets a 200 on a route the server serves without a
     * login (capabilities, status.php, avatars), and a 429 (the server's throttle), a 403, a 500 or a door's 400 must
     * not open authenticated traffic again.
     */
    fun onAuthenticatedOk(): Door401Step =
        if (active) Door401Step(Door401Check(), Door401Outcome.Cleared) else Door401Step(this, Door401Outcome.Unconfirmed)

    fun probeDue(nowMs: Long): Boolean = active && !probeInFlight && nowMs >= nextProbeAtMs

    fun probeSent(): Door401Check = if (active) copy(probeInFlight = true, probes = probes + 1, missed = -1) else this

    /**
     * The probe through [via] ended with [reply] (see [readDoor401Probe]). Nothing settled: wait one more
     * hold-down, doubling up to [ENTRY_HOLD_MAX_MS]; with no HTTP answer at all, the next probe goes elsewhere ([missed]).
     */
    fun onProbeResult(via: Int, reply: EntryReply, nowMs: Long): Door401Step {
        if (!active) return Door401Step(this, Door401Outcome.Unconfirmed)
        return when (val outcome = readDoor401Probe(door, via, reply)) {
            Door401Outcome.Unconfirmed -> Door401Step(
                copy(
                    probeInFlight = false,
                    nextProbeAtMs = nowMs + waitMs,
                    waitMs = minOf(waitMs * 2, ENTRY_HOLD_MAX_MS),
                    missed = if (reply is EntryReply.Status) -1 else via,
                ),
                outcome,
            )
            else -> Door401Step(Door401Check(), outcome)
        }
    }
}

// ------------------------------------------------------------------------------ log lines

/** Why a health check ran, as the `[ENTRY]` probe line names it. */
enum class EntryProbeWhy(val wire: String) { Startup("startup"), Failover("failover"), Home("home"), Network("network") }

/** Why the active entry changed, as the `[ENTRY]` switch line names it. */
enum class EntrySwitchReason(val wire: String) {
    Dead("dead"), HomeBack("home-back"), Startup("startup"), ProvisionalHome("provisional-home"),

    /** The move to the entry that carried the password after a door's 401 was cleared there (rule 13). */
    Door401("door401"),
}

/** Why an entry is held down, as the `[ENTRY]` held line names it. */
enum class EntryHeldReason(val wire: String) { Dead("dead"), Door401("door401"), TrustedDomain("trusted-domain") }

/** `[ENTRY] probe host=<h> ok=<0|1> ms=<n> why=<...>`; ok is 1 for a healthy check only. */
fun entryProbeLine(host: String, ok: Boolean, ms: Long, why: EntryProbeWhy): String =
    "[ENTRY] probe host=$host ok=${if (ok) 1 else 0} ms=$ms why=${why.wire}"

/** `[ENTRY] switch from=<h> to=<h> reason=<...>` */
fun entrySwitchLine(from: String, to: String, reason: EntrySwitchReason): String =
    "[ENTRY] switch from=$from to=$to reason=${reason.wire}"

/** `[ENTRY] held host=<h> forMs=<n> reason=<...>` */
fun entryHeldLine(host: String, forMs: Long, reason: EntryHeldReason): String =
    "[ENTRY] held host=$host forMs=$forMs reason=${reason.wire}"

/** `[ENTRY] door401 host=<h> confirmedVia=<h|none> probes=<n>` */
fun entryDoor401Line(host: String, confirmedVia: String?, probes: Int): String =
    "[ENTRY] door401 host=$host confirmedVia=${confirmedVia ?: "none"} probes=$probes"

/**
 * `[ENTRY] override entries=<h,h|none> pin=<h|none>`: the test-only override (spec 5.14, debug builds only) supplied
 * the list. Hosts only. The three override lines are desktop's (EntryPointPolicy.h), word for word.
 */
fun entryOverrideLine(doorHosts: List<String>, pinHost: String?): String =
    "[ENTRY] override entries=${doorHosts.joinToString(",").ifEmpty { "none" }} pin=${pinHost?.ifEmpty { null } ?: "none"}"

/**
 * `[ENTRY] override ignored value=<h|?> reason=<not-an-address|not-https|user-info|query|home|repeat|other-path|too-many|not-listed>`:
 * a value of the override left out, named by its host only (a refused one may carry a password in its user part).
 */
fun entryOverrideIgnoredLine(host: String, reason: String): String = "[ENTRY] override ignored value=$host reason=$reason"

/** `[ENTRY] override pinned host=<h>`: the override's pin is applied (no automatic choice). */
fun entryOverridePinnedLine(host: String): String = "[ENTRY] override pinned host=$host"
