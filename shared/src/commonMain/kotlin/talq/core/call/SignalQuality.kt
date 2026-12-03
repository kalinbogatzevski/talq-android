package talq.core.call

/**
 * How well what comes from one person arrives, for the call screen's signal bars: TalQ for desktop's
 * SignalQualityPolicy.h, ported. Fed once per stats window (2 s) with the CUMULATIVE inbound packets
 * lost and received and the latest jitter; it keeps the previous window's counters, so the loss is
 * that of the last window only (an old loss must not taint the bars for good).
 *
 * Loss and jitter are bucketed alone, and the level is the WORSE of the two:
 *   [GOOD] loss < 1 % and jitter < 30 ms, [FAIR] < 3 % / < 60 ms, [POOR] < 8 % / < 120 ms, [LOST] worse,
 *   or not connected. A worse level shows at once; a better one only after [holdTicks] windows in a
 *   row at that level, so one clean window after a blip does not flicker the bars.
 */
class SignalQuality(private val holdTicks: Int = 2) {
    /** The level shown (after hysteresis). Optimistic until proven otherwise. */
    var committed: Int = GOOD
        private set

    private var pendingRaw = GOOD
    private var holdCount = 0
    private var havePrev = false
    private var prevLost = 0L
    private var prevRecv = 0L

    /**
     * One window. [connected]: the subscriber is up (false = [LOST] at once, and the counters start
     * over). [statsValid]: stats were read since it connected (false holds the level shown).
     */
    fun onTick(connected: Boolean, statsValid: Boolean, packetsLost: Long, packetsReceived: Long, jitterMs: Double): Int {
        val raw = when {
            !connected -> {
                havePrev = false
                LOST
            }
            !statsValid -> committed
            else -> {
                var dLost = 0L
                var dRecv = 0L
                // Counters that went backwards (a rebuilt stream) count as "no loss data" this window.
                if (havePrev && packetsLost >= prevLost && packetsReceived >= prevRecv) {
                    dLost = packetsLost - prevLost
                    dRecv = packetsReceived - prevRecv
                }
                prevLost = packetsLost
                prevRecv = packetsReceived
                havePrev = true
                val total = dLost + dRecv
                bucketFor(if (total > 0) dLost.toDouble() / total else 0.0, jitterMs)
            }
        }
        commit(raw)
        return committed
    }

    private fun commit(raw: Int) {
        when {
            raw == committed -> holdCount = 0
            raw < committed -> {
                committed = raw
                holdCount = 0
            }
            else -> {
                if (raw == pendingRaw) holdCount++ else {
                    pendingRaw = raw
                    holdCount = 1
                }
                if (holdCount >= holdTicks) {
                    committed = raw
                    holdCount = 0
                }
            }
        }
    }

    companion object {
        const val LOST = 0
        const val POOR = 1
        const val FAIR = 2
        const val GOOD = 3

        /** The worse of the loss tier and the jitter tier. */
        fun bucketFor(lossFraction: Double, jitterMs: Double): Int =
            minOf(tier(lossFraction, 0.01, 0.03, 0.08), tier(jitterMs, 30.0, 60.0, 120.0))

        private fun tier(v: Double, goodMax: Double, fairMax: Double, poorMax: Double): Int = when {
            v < goodMax -> GOOD
            v < fairMax -> FAIR
            v < poorMax -> POOR
            else -> LOST
        }
    }
}
