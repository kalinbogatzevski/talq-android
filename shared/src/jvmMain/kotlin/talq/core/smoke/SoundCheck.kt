package talq.core.smoke

import talq.core.sound.MessageChannelPlan
import talq.core.sound.MessageChannelVersions
import talq.core.sound.MessageSoundPick
import talq.core.sound.planMessageChannels
import talq.core.sound.versionedChannelId
import kotlin.system.exitProcess

/**
 * Offline check of which message channels a new message sound makes anew (talq.core.sound). No network,
 * nothing written:
 *
 *   ./gradlew :shared:soundCheck
 *
 * The cases are V1-V7 of the chat sounds design shared with TalQ for desktop. V7 is the one that guards the phone:
 * Android brings a deleted channel id back with its old settings, so a new sound must always land on an id
 * that was never made before, and the channel a pick does not touch must keep its id.
 * Prints one [ok]/[FAIL] line per check and exits non-zero on any failure.
 */
object SoundCheck {
    private var failures = 0
    private var passes = 0

    /** The ids' bases as the app has them on a phone whose Direct channel is the old "mentions" one. */
    private const val DIRECT = "mentions"
    private const val OTHER = "messages"

    @JvmStatic
    fun main(args: Array<String>) {
        val code = try {
            testVectors()
            testNoIdTwice()
            if (failures == 0) 0 else 1
        } catch (e: Throwable) {
            println("SOUND CHECK ABORTED: " + e::class.simpleName + ": " + e.message)
            e.printStackTrace()
            2
        }
        println(
            if (code == 0) "\nSOUND CHECK OK ($passes checks)"
            else "\nSOUND CHECK FAILED ($failures of " + (passes + failures) + " checks failed)",
        )
        exitProcess(code)
    }

    private fun check(name: String, ok: Boolean, detail: String = "") {
        if (ok) passes++ else failures++
        println("  [" + (if (ok) "ok" else "FAIL") + "] " + name + (if (!ok && detail.isNotEmpty()) "  -- $detail" else ""))
    }

    private fun v(m: Int, o: Int?) = MessageChannelVersions(m, o)

    /** One pick; checks the plan against what the design says and returns the versions it stores. */
    private fun step(
        name: String,
        now: MessageChannelVersions,
        pick: MessageSoundPick,
        follows: Boolean,
        want: MessageChannelVersions,
        direct: Boolean,
        other: Boolean,
    ): MessageChannelVersions {
        val plan = planMessageChannels(now, pick, follows)
        val expected = MessageChannelPlan(want, remakeDirect = direct, remakeOther = other)
        check(name, plan == expected, "got $plan, want $expected")
        return plan.versions
    }

    private fun testVectors() {
        println("vectors V1-V6")
        step("V1 Direct pick, m=0, no o, follows: both, m=1, o still absent", v(0, null), MessageSoundPick.Direct, true, v(1, null), true, true)
        val v2 = step("V2 Group pick, m=2, no o: o=3, Other only", v(2, null), MessageSoundPick.GroupOwn, true, v(2, 3), false, true)
        check(
            "V2 the Direct id is unchanged",
            versionedChannelId(DIRECT, v2.m) == versionedChannelId(DIRECT, 2),
        )
        val v3 = step("V3 then a Direct pick: m=3, Direct only, o=3", v2, MessageSoundPick.Direct, false, v(3, 3), true, false)
        val v4 = step("V4 then Same as direct messages: o=4, Other only", v3, MessageSoundPick.GroupSame, false, v(3, 4), false, true)
        step("V5 then a Direct pick (follows, o stored): m=4, o=5, both", v4, MessageSoundPick.Direct, true, v(4, 5), true, true)
        step("V6 Same as direct messages while following, o absent: nothing made", v(1, null), MessageSoundPick.GroupSame, true, v(1, null), false, false)
        step("Vibration, no o: both, o still absent", v(0, null), MessageSoundPick.Vibration, true, v(1, null), true, true)
        step("Vibration beside a Group sound of its own: both", v(3, 4), MessageSoundPick.Vibration, false, v(4, 5), true, true)
    }

    /**
     * V7: every sequence of picks (up to [DEPTH] long, from a few starting points) makes no channel id twice, and
     * a channel a pick does not make anew keeps its id.
     */
    private fun testNoIdTwice() {
        println("V7 no channel id is made twice")
        val starts = listOf(v(0, null), v(2, null), v(3, 3), v(3, 4))
        var walked = 0
        var first: String? = null
        fun walk(now: MessageChannelVersions, follows: Boolean, made: Set<String>, path: String, depth: Int) {
            if (depth == 0) {
                walked++
                return
            }
            val direct = versionedChannelId(DIRECT, now.m)
            val other = versionedChannelId(OTHER, now.other)
            for (pick in MessageSoundPick.entries) {
                val plan = planMessageChannels(now, pick, follows)
                val newDirect = versionedChannelId(DIRECT, plan.versions.m)
                val newOther = versionedChannelId(OTHER, plan.versions.other)
                val okDirect = if (plan.remakeDirect) newDirect !in made else newDirect == direct
                val okOther = if (plan.remakeOther) newOther !in made else newOther == other
                // Both counters only go up, and a stored o is never dropped.
                val okUp = plan.versions.m >= now.m && now.o.let { it == null || (plan.versions.o ?: -1) >= it }
                val here = "$path > $pick"
                if (!okDirect || !okOther || !okUp) {
                    if (first == null) first = "$here: $now -> $plan"
                    continue
                }
                val followsAfter = when (pick) {
                    MessageSoundPick.Direct -> follows
                    MessageSoundPick.GroupOwn -> false
                    MessageSoundPick.GroupSame -> true
                    MessageSoundPick.Vibration -> follows
                }
                walk(plan.versions, followsAfter, made + newDirect + newOther, here, depth - 1)
            }
        }
        for (start in starts) {
            for (follows in listOf(true, false)) {
                val made = setOf(versionedChannelId(DIRECT, start.m), versionedChannelId(OTHER, start.other))
                walk(start, follows, made, "$start follows=$follows", DEPTH)
            }
        }
        check("V7 over $walked sequences of $DEPTH picks", first == null, first.orEmpty())
    }

    private const val DEPTH = 7
}
