package talq.core.settingssync

// The merge of settings sync: per key, the newest entry wins (last writer wins). Pure, the same in TalQ
// for desktop (talq::settingssync::mergeSettings) and pinned by the shared merge vectors (V1-V14 in
// SettingsSyncCheck.kt). Settings are independent scalars, so there is no base and no three-way merge.
//
// Rules (C = this app's wire value of a key, E = its sidecar entry, R = the file's entry):
//  M1 the local claim: none while C is unset (a default is no choice, and defaults differ between the
//     apps); E itself while C == E.local (nothing changed here since the last agreement); otherwise a
//     new entry for C stamped max(time of the change, E.t + 1), so a change made after seeing a value
//     always beats that value, even on a device whose clock is behind.
//  M2 first contact (no sidecar): R wins where it exists, else the claim.
//  M3 otherwise: the newer of the claim and R (larger t, then larger device id; equal = the same write,
//     R taken).
//  M4 keys this app does not own are R's, unchanged; upload when the result differs from the file.
//  M5 R won and this app can show it: apply it when it differs from C (unset counts as different).
//  M6 R won and this app cannot show it: nothing applied, E = R with local = C, so this app's own value
//     is never written over the file's until the user changes that setting here.
//  M7 the claim won: E = claim, local = C.
//  M8 a held apply (not applied this cycle; settingsSidecarAfter), judged by the stored value when the
//     sidecar is recorded: while it still equals the snapshot's (a call rings, or the apply did not land),
//     the file's entry is recorded with local = the snapshot's value, old entry or not; when it moved (the
//     user changed it meanwhile), the old entry is kept, or none recorded. A re-read value that already
//     equals the one being applied is no hold: it counts as applied (once it is stored durably).

/** One cycle's view of this app, taken once and kept through every re-GET of that cycle. */
class SettingsSnapshot(
    /** The keys this app has a setting for. */
    val owned: Set<String>,
    /** The wire value of every owned key that is set; a missing key is unset. */
    val local: Map<String, SettingValue>,
    /** Null: no sidecar, so this cycle is a first contact (the file wins). */
    val sidecar: Map<String, SettingsSidecarEntry>?,
    /** M1, stamped once, so a re-GET after a 412 cannot restamp a change. */
    val claims: Map<String, SettingsEntry>,
    /** The wall clock when it was taken (ms): a change noted later keeps its time for the next cycle. */
    val wallMs: Long,
)

/**
 * The snapshot of one cycle. [changedAt] is when each key was last changed here, from the nudges (wall
 * clock, ms; in memory only); [deviceId] stamps this app's claims; [nowMs] is the wall clock now.
 */
fun takeSettingsSnapshot(
    owned: Set<String>,
    local: Map<String, SettingValue>,
    sidecar: Map<String, SettingsSidecarEntry>?,
    changedAt: Map<String, Long>,
    deviceId: String,
    nowMs: Long,
): SettingsSnapshot {
    val set = LinkedHashMap<String, SettingValue>()
    val claims = LinkedHashMap<String, SettingsEntry>()
    for (k in ownedAmong(owned, local.keys)) {
        val c = local[k] ?: continue
        set[k] = c
        val e = sidecar?.get(k)
        if (e != null && c == e.local) {
            claims[k] = e.entry
            continue
        }
        val after = (e?.entry?.t ?: 0L) + 1
        val t = maxOf(changedAt[k] ?: nowMs, after).coerceIn(MIN_SETTING_TIME, MAX_SETTING_TIME)
        claims[k] = SettingsEntry(c, t, deviceId)
    }
    return SettingsSnapshot(owned, set, sidecar, claims, nowMs)
}

/** [a] is newer than [b]: a larger time, or the same time and a larger device id. */
fun settingsEntryNewer(a: SettingsEntry, b: SettingsEntry): Boolean = a.t > b.t || (a.t == b.t && a.by > b.by)

class SettingsMerge(
    /** What the file should hold. */
    val output: Map<String, SettingsEntry>,
    /** The output differs from the file (and is not empty: a file with no keys is never sent). */
    val upload: Boolean,
    /** Values to apply here (M5), key to value. */
    val applies: Map<String, SettingValue>,
    /** The sidecar after this merge, before any hold (see [settingsSidecarAfter]). */
    val sidecar: Map<String, SettingsSidecarEntry>,
)

/**
 * The merge of [remote] (null: no file, or nothing in it) with [snap]. [canShow] says whether this app can
 * show a value of a key it owns (the checks pass desktop's to run the shared vectors as desktop).
 */
fun mergeSettings(
    remote: Map<String, SettingsEntry>?,
    snap: SettingsSnapshot,
    canShow: (String, SettingValue) -> Boolean,
): SettingsMerge {
    val r = remote ?: emptyMap()
    val firstContact = snap.sidecar == null
    val output = LinkedHashMap<String, SettingsEntry>()
    val applies = LinkedHashMap<String, SettingValue>()
    val sidecar = LinkedHashMap<String, SettingsSidecarEntry>()
    val owned = ownedAmong(snap.owned, r.keys, snap.claims.keys)
    var stickerKeys = r.keys.count(::isStickerKey)   // in the file already; a new one only while there is room
    // Nothing this app does not own is ever dropped or changed by it.
    for ((k, e) in r) if (k !in owned) output[k] = e
    for (k in owned) {
        val claim = snap.claims[k]
        val rem = r[k]
        val c = snap.local[k]
        if (rem != null && (claim == null || firstContact || !settingsEntryNewer(claim, rem))) {
            output[k] = rem
            if (canShow(k, rem.v)) {
                if (rem.v != c) applies[k] = rem.v
                sidecar[k] = SettingsSidecarEntry(rem, rem.v)
            } else {
                sidecar[k] = SettingsSidecarEntry(rem, c)
            }
        } else if (claim != null && (rem != null || !isStickerKey(k) || ++stickerKeys <= MAX_STICKER_KEYS)) {
            output[k] = claim
            sidecar[k] = SettingsSidecarEntry(claim, c)
        }
    }
    return SettingsMerge(output, output.isNotEmpty() && output != r, applies, sidecar)
}

/**
 * The sidecar to record after a cycle whose applies of [held] keys were held back (M8). [moved] are the
 * held keys whose stored value, read when the sidecar is recorded, is no longer the snapshot's: the user
 * changed them during the cycle.
 *
 *  - Not moved (a call rings, or the apply did not land; nothing here changed): the file's entry, with
 *    the setting as it was at the snapshot (null when unset), whether or not an old entry existed. The
 *    next cycle finds no change here, takes the file's entry again and applies it then. Leaving such a
 *    key out at a first contact would make the next cycle stamp this app's unchanged value as a new
 *    change and push it over the file's, where a first contact is meant to take the file's.
 *  - Moved: the old entry if there is one, else none, so the next cycle finds the user's change (the
 *    stored value differs from the entry's local, or there is no entry) and stamps it by M1.
 */
fun settingsSidecarAfter(
    merge: SettingsMerge,
    snap: SettingsSnapshot,
    held: Set<String>,
    moved: Set<String>,
): Map<String, SettingsSidecarEntry> {
    if (held.isEmpty()) return merge.sidecar
    val out = LinkedHashMap(merge.sidecar)
    for (k in held) {
        val old = snap.sidecar?.get(k)
        val now = merge.sidecar[k]
        if (k !in moved && now != null) {
            out[k] = SettingsSidecarEntry(now.entry, snap.local[k])
        } else if (old != null) {
            out[k] = old
        } else {
            out.remove(k)
        }
    }
    return out
}

/**
 * Whether leaving the front should push: derived, never stored. No sidecar yet, or an owned key set
 * here whose value differs from the one last agreed.
 */
fun settingsPushPending(owned: Set<String>, local: Map<String, SettingValue>, sidecar: Map<String, SettingsSidecarEntry>?): Boolean {
    if (sidecar == null) return true
    for (k in ownedAmong(owned, local.keys)) {
        val c = local[k] ?: continue
        if (c != sidecar[k]?.local) return true
    }
    return false
}
