package talq.core.shift

// Colleague shift status: what the client does with the ERP's answer.
//
// The app knows nothing about rosters, working hours or breaks. The organisation's ERP
// resolves all of that and answers a closed state plus a display label:
//
//   {"statuses": {"<user id>": {"state": "on_shift", "label": "Working"}}}
//
// The ERP MAY add two optional things; an answer without them behaves exactly as it always did:
// for "on_break", "since" and "until" (UTC unix seconds, integers) say when the break started and
// when it is due to end; and the state "out_of_office", which the ERP ranks above every other state.
//
// Unknown is on purpose the same as "never asked": a refused request, a timeout and a
// colleague the ERP does not know all draw nothing.

enum class ShiftState {
    /** No ERP link, no permission, a state this build has never heard of, or any error. */
    Unknown,
    OnShift,
    OnBreak,
    OffShift,

    /** Away for the day or longer; the ERP ranks it above every other state. */
    OutOfOffice;

    /** Unknown draws nothing, anywhere. */
    val isKnown: Boolean get() = this != Unknown

    companion object {
        /**
         * Exact match only: no trimming, no case folding. A state a newer ERP adds must become
         * Unknown here, not a near miss.
         */
        fun fromWire(state: String?): ShiftState = when (state) {
            "on_shift" -> OnShift
            "on_break" -> OnBreak
            "off_shift" -> OffShift
            "out_of_office" -> OutOfOffice
            else -> Unknown
        }
    }
}

/**
 * What is known about one colleague, and when it was asked ([fetchedAtMs], wall clock).
 * [breakSinceSec] and [breakUntilSec] are UTC unix seconds, 0 when the ERP gave none (always 0
 * unless the state is OnBreak).
 */
data class ShiftEntry(
    val state: ShiftState,
    val label: String,
    val fetchedAtMs: Long,
    val breakSinceSec: Long = 0,
    val breakUntilSec: Long = 0,
) {
    /** The break's end to show at [nowSec], or 0 for "say nothing": see [shiftBreakUntilToShow]. */
    fun breakUntilToShow(nowSec: Long): Long = shiftBreakUntilToShow(state, breakUntilSec, nowSec)
}

/** 9999-12-31 in seconds: keeps the arithmetic far from overflow. */
const val MAX_SHIFT_UNIX_SECONDS = 253_402_300_799L

/**
 * One wire number as unix seconds. Anything but a positive whole number in range is "not given"
 * (0): a string, a fraction, zero, a negative, a boolean, null. [isNumber] is the JSON type check
 * the caller makes.
 */
fun shiftTimeFromWire(isNumber: Boolean, value: Double): Long {
    if (!isNumber) return 0
    if (!(value >= 1.0) || value > MAX_SHIFT_UNIX_SECONDS.toDouble()) return 0 // also false for NaN
    val whole = value.toLong()
    return if (whole.toDouble() == value) whole else 0
}

/** The two break times that are kept: only a break has them, and a pair that ends before it starts is not trusted. */
fun shiftBreakTimesFor(state: ShiftState, sinceSec: Long, untilSec: Long): Pair<Long, Long> {
    if (state != ShiftState.OnBreak) return 0L to 0L
    if (sinceSec > 0 && untilSec > 0 && untilSec <= sinceSec) return 0L to 0L
    return maxOf(sinceSec, 0L) to maxOf(untilSec, 0L)
}

/**
 * The end of a break to SHOW, in UTC seconds, or 0 for "say nothing". A time already past is not
 * shown: the break is over (or the answer is old), and "until 12:30" at 12:45 would be wrong.
 */
fun shiftBreakUntilToShow(state: ShiftState, untilSec: Long, nowSec: Long): Long =
    if (state == ShiftState.OnBreak && untilSec > 0 && untilSec > nowSec) untilSec else 0

/** A request never carries more names than this. */
const val MAX_SHIFT_BATCH = 100

/** Shift state moves in minutes. */
const val SHIFT_TTL_MS = 120_000L

const val MAX_SHIFT_LABEL_CHARS = 24

/**
 * Whether an entry must be asked again. A stamp in the future (the clock went backwards) is
 * stale, not "very fresh".
 */
fun shiftEntryIsStale(fetchedAtMs: Long, nowMs: Long): Boolean {
    if (fetchedAtMs <= 0) return true
    if (nowMs < fetchedAtMs) return true
    return nowMs - fetchedAtMs >= SHIFT_TTL_MS
}

/** Drops empty ids and repeats, keeps the first-seen order, stops at [MAX_SHIFT_BATCH]. */
fun buildShiftBatch(userIds: Iterable<String>): List<String> {
    val out = LinkedHashSet<String>()
    for (id in userIds) {
        if (id.isEmpty()) continue
        out.add(id)
        if (out.size >= MAX_SHIFT_BATCH) break
    }
    return out.toList()
}

/**
 * The ERP owns the wording; the client owns what can break the layout: control characters
 * become spaces (a newline would make the one-line chip two lines) and the length is capped.
 */
fun sanitizeShiftLabel(label: String?): String {
    if (label == null) return ""
    val out = StringBuilder()
    for (c in label) {
        if (out.length >= MAX_SHIFT_LABEL_CHARS) break
        out.append(if (c.code < 0x20 || c.code == 0x7f) ' ' else c)
    }
    return out.toString()
}

private val SHIFT_PUNCH = Regex("""^(.*\S)\s+-\s+(in|out)\s+(\d{1,2}:\d{2})$""", RegexOption.IGNORE_CASE)

/**
 * The label kept from the ERP's answer: [sanitizeShiftLabel], except that a clock-in or clock-out the ERP adds as
 * "- in 07:02" / "- out 16:05" (the fingerprint punch) becomes a part of its own, "On break · clocked in 07:02"
 * (desktop's `ShiftStatusService::applyReply`). Matched on the label as sent: the cap applies to the words before it,
 * never to the time.
 */
fun shiftLabelFromWire(raw: String?): String {
    val m = raw?.let { SHIFT_PUNCH.matchEntire(it) } ?: return sanitizeShiftLabel(raw)
    val (words, dir, time) = m.destructured
    val what = if (dir.equals("in", ignoreCase = true)) "clocked in" else "clocked out"
    return "${sanitizeShiftLabel(words)} \u00B7 $what $time"
}
