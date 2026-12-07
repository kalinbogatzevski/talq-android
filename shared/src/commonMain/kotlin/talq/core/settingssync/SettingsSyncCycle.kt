package talq.core.settingssync

import talq.core.folders.DavOutcome
import talq.core.folders.FolderRemote
import talq.core.folders.FolderSyncClock
import talq.core.folders.FolderSyncPause
import talq.core.folders.FolderSyncTiming
import talq.core.folders.MAX_PUT_ATTEMPTS
import talq.core.folders.MonotonicFolderSyncClock
import talq.core.folders.SelfInconsistent412Tracker
import talq.core.folders.classifyDav
import talq.core.folders.folderSyncHttpClass
import talq.core.folders.folderSyncPauseName
import kotlin.random.Random

// One settings-sync cycle, built from folder sync's blocks (the same WebDAV client, HTTP table, timings,
// retry ladder and 412 counter), but with its own file and its own state: the two features never share
// a request, a timer or a state. What the controller does around it (the switch, triggers, backoff,
// pauses, the sidecar) is the app's.
//
// The cycle: GET; decode (a newer or unreadable file pauses and is never written over); merge; PUT only
// when the merge says so, always conditional (If-None-Match: * to create after a 404, If-Match with the
// GET's ETag to replace, a zero-byte file included), a replace no sooner than replaceGapMs after the GET's
// answer; a 412, or a 404 on a replace, back to the GET with the SAME snapshot and claims, at most
// MAX_PUT_ATTEMPTS PUTs; then the applies, each re-read first and held when the setting changed since the
// snapshot, when the app holds it, or when the apply did not land (M8); a held key is judged (a) or (b) by
// one more read after the last apply. The caller records the sidecar after that. Write order: upload, then
// apply, then the sidecar: a crash anywhere only repeats an idempotent cycle (at worst an equal value is
// stamped and sent again).
//
// No capability probe, unlike folder sync: a lost update cannot lose a setting for good, because the
// device that made the change keeps its newer entry and writes it again at its next cycle. The second
// line of defence stays: two self-inconsistent 412s, or a server that refuses every create of a file
// that does not exist, pause as ServerUnsupported.

/** This app's settings as the cycle sees them. Called on the caller's dispatcher only. */
interface SettingsLocal {
    /** Still attached to the account this cycle started for. Checked after every wait. */
    fun isAttached(): Boolean

    /** The wire value of every owned key that is set now; a missing key is unset. */
    fun readLocal(): Map<String, SettingValue>

    /** True while [key] may not be applied now (the ringtone while a call rings or runs). */
    fun applyHeld(key: String): Boolean = false

    /**
     * Apply [value] through the app's own setter, as a pick would, minus the feedback meant for a
     * person's own pick, and STORED even when it equals the value in effect (a default shown is not a
     * choice stored; left unset, every cycle would apply it again).
     *
     * True only once the value is stored so that a restart reads it, written no later than the sidecar
     * that follows (queued ahead of it, or awaited on disk), because that sidecar says "this is what the
     * setting holds here". False when it could not be
     * applied now (a write that failed, or an apply that would cost the user something just now): the
     * key is then held (M8) and the next cycle tries again. A false return may suspend first.
     */
    suspend fun apply(key: String, value: SettingValue): Boolean

    /**
     * [key], read again after its apply did not happen, already holds [value] (the user picked exactly
     * it meanwhile): that counts as applied, so make it as durable as [apply] would have, no later than
     * the sidecar that follows (a pick may still be writing it in the background). False when that
     * failed: the key is then held (M8). True by default, for a store a pick writes on the same ordered
     * queue as the sidecar.
     */
    suspend fun keepStored(key: String, value: SettingValue): Boolean = true
}

sealed interface SettingsCycleEnd {
    /**
     * Success. The caller records [sidecar] (held keys already recorded by M8) AT ONCE, with no suspension
     * in between, because M8 was judged by the stored values as they are now; it then clears the nudge
     * times the snapshot took, sets "last synced" and resets the backoff.
     */
    class Synced(
        val sidecar: Map<String, SettingsSidecarEntry>,
        val uploaded: Boolean,
        val applied: Int,
        val held: Set<String>,
    ) : SettingsCycleEnd

    /** Needs attention; folder sync's pauses (StoreUnavailable and RemoteShrank are never raised). */
    class Paused(val pause: FolderSyncPause) : SettingsCycleEnd

    /** A transient failure: back off on the ladder. */
    class Failed(val why: String) : SettingsCycleEnd

    /** The account went during the cycle: nothing more was sent, nothing is recorded. */
    class Ended(val why: String) : SettingsCycleEnd

    /** The account's user id is not known: nothing was sent. */
    data object AccountNotReady : SettingsCycleEnd
}

/** [lastStatus] -1: no answer arrived. [requests] counts every request this cycle sent. */
class SettingsCycleResult(val end: SettingsCycleEnd, val requests: Int, val lastStatus: Int, val elapsedMs: Long) {
    /** The `outcome=` of the per-cycle log line. */
    val outcomeName: String
        get() = when (end) {
            is SettingsCycleEnd.Synced -> when {
                end.uploaded && end.applied > 0 -> "uploaded+applied"
                end.uploaded -> "uploaded"
                end.applied > 0 -> "applied"
                else -> "no-change"
            }
            is SettingsCycleEnd.Paused -> "paused:" + folderSyncPauseName(end.pause)
            is SettingsCycleEnd.Failed -> "failed"
            is SettingsCycleEnd.Ended -> "cancelled"
            SettingsCycleEnd.AccountNotReady -> "account-not-ready"
        }
}

/** One line per cycle: counts only, never a value, the account or the server. */
fun settingsSyncCycleLine(outcome: String, origin: String, lastStatus: Int, requests: Int, ms: Long, applied: Int, held: Int): String =
    "SettingsSync: cycle outcome=$outcome origin=$origin http=${folderSyncHttpClass(lastStatus)} requests=$requests ms=$ms applied=$applied held=$held"

/**
 * One cycle (see the top of this file). The caller has made the guards (switch on, account attached,
 * nothing in flight, the pause rules) and took [snapshot]. [canShow] is this app's (androidCanShow;
 * the checks pass desktop's). [tracker] outlives the cycle (one per attached account).
 */
suspend fun runSettingsSyncCycle(
    remote: FolderRemote,
    local: SettingsLocal,
    snapshot: SettingsSnapshot,
    canShow: (String, SettingValue) -> Boolean,
    tracker: SelfInconsistent412Tracker,
    timing: FolderSyncTiming = FolderSyncTiming(),
    clock: FolderSyncClock = MonotonicFolderSyncClock,
    random: Random = Random.Default,
): SettingsCycleResult {
    val started = clock.nowMs()
    var requests = 0
    var lastStatus = -1
    fun done(end: SettingsCycleEnd) = SettingsCycleResult(end, requests, lastStatus, clock.nowMs() - started)

    // Never a path built from a guess at whose home it is.
    if (!remote.accountKnown) return done(SettingsCycleEnd.AccountNotReady)

    var putAttempts = 0
    var uploaded = false
    // A server that answers 404 to every GET and 412 to every create refuses to make a file that does
    // not exist: backing off would wait for ever behind a line saying it could not be reached.
    var everyGet404 = true
    var everyPutARefusedCreate = true
    var settled: SettingsMerge? = null   // the merge whose result stands (nothing to send, or sent)
    while (true) {
        val got = remote.get(REMOTE_SETTINGS_FILE)
        val answeredAt = clock.nowMs()   // the replace gap counts from THIS answer
        requests++
        lastStatus = got.status
        if (!local.isAttached()) return done(SettingsCycleEnd.Ended("the account went while the download was out; nothing is used"))
        if (got.status != 404) everyGet404 = false
        // The size cap is the FILE's, so only a 2xx can be "too large to be a settings file". Any other
        // answer keeps the meaning of its status whatever its body (a proxy's 5 MB error page on a 503 is a
        // retry, not a damaged file): FolderDav stops reading such a body at its cap but keeps the status.
        if (got.oversize && got.status in 200..299) return done(SettingsCycleEnd.Paused(FolderSyncPause.RemoteUnreadable))

        var remoteEntries: Map<String, SettingsEntry>? = null
        var etag = ""
        var exists = false   // a 2xx, a zero-byte body included: replaced with If-Match, never created
        when (classifyDav(got.status, false)) {
            DavOutcome.Ok, DavOutcome.Created -> {
                // After a 412 this GET says whether the file changed (a race) or not (the server refused
                // the ETag it had just handed out).
                tracker.nextGet(got.etag)
                if (tracker.shouldPause) return done(SettingsCycleEnd.Paused(FolderSyncPause.ServerUnsupported))
                val decoded = decodeSettingsFile(got.body)
                when (decoded.kind) {
                    SettingsFileKind.Present -> remoteEntries = decoded.entries
                    SettingsFileKind.Absent -> Unit   // nobody wrote yet: merged as no file
                    SettingsFileKind.Newer -> return done(SettingsCycleEnd.Paused(FolderSyncPause.RemoteNewer))
                    SettingsFileKind.Unreadable -> return done(SettingsCycleEnd.Paused(FolderSyncPause.RemoteUnreadable))
                }
                etag = got.etag
                exists = true
            }
            DavOutcome.NotFound -> tracker.nextGet("")   // the file went: a race, never a broken server
            DavOutcome.AuthRefused -> return done(SettingsCycleEnd.Paused(FolderSyncPause.AuthRefused))
            DavOutcome.Transient, DavOutcome.Locked -> return done(SettingsCycleEnd.Failed("the download did not complete"))
            DavOutcome.QuotaFull -> return done(SettingsCycleEnd.Paused(FolderSyncPause.QuotaFull))
            DavOutcome.PreconditionFailed, DavOutcome.Conflict, DavOutcome.PayloadTooLarge,
            DavOutcome.Fatal, DavOutcome.Cancelled -> return done(SettingsCycleEnd.Paused(FolderSyncPause.Fatal))
        }

        val merge = mergeSettings(remoteEntries, snapshot, canShow)
        if (!merge.upload) {
            settled = merge
            break
        }

        // Only possible next to a hostile file full of unknown keys: never sent.
        if (merge.output.size > MAX_SETTINGS_KEYS) return done(SettingsCycleEnd.Paused(FolderSyncPause.TooLarge))
        val body = encodeSettingsFile(merge.output)
        if (body.size > MAX_SETTINGS_FILE_BYTES) return done(SettingsCycleEnd.Paused(FolderSyncPause.TooLarge))
        // Not in desktop's cycle: what goes up must read back as exactly what was merged, or nothing is
        // sent (Fatal). It never fires while the entries come from the decoder and this app's own tables;
        // if it ever does, sending a file other apps would refuse is the thing to avoid.
        val back = decodeSettingsFile(body)
        if (back.kind != SettingsFileKind.Present || back.entries != merge.output) {
            return done(SettingsCycleEnd.Paused(FolderSyncPause.Fatal))
        }
        // Never an unconditional write over a file someone else may have changed.
        if (exists && etag.isEmpty()) return done(SettingsCycleEnd.Paused(FolderSyncPause.Fatal))
        if (exists) {
            // The server keeps a file's ETag for a second write in the same whole second: without the
            // gap a stale If-Match could be accepted (a lost update). A create replaces nothing.
            val wait = timing.replaceGapMs - (clock.nowMs() - answeredAt)
            if (wait > 0) {
                clock.sleep(wait)
                if (!local.isAttached()) return done(SettingsCycleEnd.Ended("the account went before the upload; nothing is sent"))
            }
        }
        val ifMatch: String? = if (exists) etag else null
        putAttempts++
        val status = remote.put(REMOTE_SETTINGS_FILE, body, ifMatch)
        requests++
        lastStatus = status
        if (!local.isAttached()) return done(SettingsCycleEnd.Ended("the account went while the upload was out; nothing is applied"))
        val outcome = classifyDav(status, false)
        if (ifMatch != null || outcome != DavOutcome.PreconditionFailed) everyPutARefusedCreate = false
        when (outcome) {
            DavOutcome.Ok, DavOutcome.Created -> {
                uploaded = true
                tracker.reset()
                settled = merge
                break
            }
            DavOutcome.PreconditionFailed, DavOutcome.NotFound -> {
                // The file changed (or went) between the GET and the PUT: nothing is applied, and the
                // cycle reads it again with the same snapshot. A 404 never feeds the 412 count.
                if (outcome == DavOutcome.PreconditionFailed) tracker.putFailed412(ifMatch ?: "")
                if (putAttempts >= MAX_PUT_ATTEMPTS) {
                    if (everyGet404 && everyPutARefusedCreate) return done(SettingsCycleEnd.Paused(FolderSyncPause.ServerUnsupported))
                    return done(SettingsCycleEnd.Failed("the settings file kept changing on the server; the next cycle reads it again"))
                }
                // Jitter, so two devices that refused each other do not collide again in lockstep.
                val lo = timing.conflictRetryMinMs.coerceIn(0L, 60_000L)
                val hi = timing.conflictRetryMaxMs.coerceIn(lo, 60_000L)
                clock.sleep(random.nextLong(lo, hi + 1))
                if (!local.isAttached()) return done(SettingsCycleEnd.Ended("the account went during a conflict wait; nothing more is sent"))
            }
            DavOutcome.PayloadTooLarge -> return done(SettingsCycleEnd.Paused(FolderSyncPause.ServerSizeLimit))
            DavOutcome.AuthRefused -> return done(SettingsCycleEnd.Paused(FolderSyncPause.AuthRefused))
            DavOutcome.Transient, DavOutcome.Locked -> return done(SettingsCycleEnd.Failed("the upload did not complete"))
            DavOutcome.QuotaFull -> return done(SettingsCycleEnd.Paused(FolderSyncPause.QuotaFull))
            DavOutcome.Conflict, DavOutcome.Fatal, DavOutcome.Cancelled -> return done(SettingsCycleEnd.Paused(FolderSyncPause.Fatal))
        }
    }

    // The applies: only after the upload (or when none was needed). A setting the user changed since the
    // snapshot, one the app holds now, or one whose apply did not land, is not applied and is decided again
    // by the next cycle (M8).
    val merge = settled ?: return done(SettingsCycleEnd.Ended("no merge stood; nothing is applied"))
    if (!local.isAttached()) return done(SettingsCycleEnd.Ended("the account went before the applies; nothing is applied"))
    val held = LinkedHashSet<String>()
    var applied = 0
    for ((k, v) in merge.applies) {
        if (local.readLocal()[k] == snapshot.local[k] && !local.applyHeld(k) && local.apply(k, v)) {
            applied++
            continue
        }
        // Read again AFTER the attempt: an apply that waits for its write can meet a pick made meanwhile.
        // Already the value being applied (the user picked exactly it): that is the apply done, never a
        // hold, so nothing is sent again for it; but only once it is stored as durably as an apply (the
        // pick's own write may still be on its way), or the sidecar could get to disk ahead of the setting.
        if (local.readLocal()[k] == v && local.keepStored(k, v)) {
            applied++
            continue
        }
        held.add(k)
    }
    // M8 (a) or (b) is judged by the stored value WHEN THE SIDECAR IS RECORDED (as the spec and desktop
    // do), not by the read right after a key's own attempt: a later apply may wait for its write while
    // the user changes a key held before it. Read once more, here, after the last apply: the caller
    // records the sidecar with no suspension in between, so nothing can change in the meantime.
    val storedNow = local.readLocal()
    val moved = held.filterTo(LinkedHashSet<String>()) { storedNow[it] != snapshot.local[it] }
    return done(SettingsCycleEnd.Synced(settingsSidecarAfter(merge, snapshot, held, moved), uploaded, applied, held))
}
