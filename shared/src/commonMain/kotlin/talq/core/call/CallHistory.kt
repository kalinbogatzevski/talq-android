package talq.core.call

import talq.core.model.ChatMessage

/** One call as a conversation's messages tell it. [startedAt], [endedAt]: seconds, UTC. [id]: the message it is known by. */
data class PastCall(
    val token: String,
    val kind: Kind,
    val startedAt: Long,
    val endedAt: Long,
    val id: Long,
    /** How long, 0 = nobody talked, or not known. */
    val seconds: Long,
) {
    enum class Kind {
        /** The user started it and somebody came. */
        PLACED,

        /** The user started it and nobody came. */
        UNANSWERED,

        /** A group call somebody else started, and the user was in it. */
        JOINED,

        /** A one-to-one call from the other person, and the user was in it. */
        ANSWERED,

        /** Somebody else's, and the user was not in it. */
        MISSED,
    }
}

/** [calls] oldest first. [upTo]: the next reading goes on after this message. [runningSince]: a call that still runs began then (seconds), 0 = none. */
class CallScan(val calls: List<PastCall>, val upTo: Long, val runningSince: Long)

/**
 * The calls in a stretch of a conversation's messages, as TalQ for desktop reads them (`CallHistoryLogic.h`). Talk has no
 * list of calls, but writes each one into the chat: call_started, call_joined and call_left with who it was, then
 * call_ended (call_ended_everyone), or in a one-to-one chat without an answer call_missed for the one side and call_tried
 * for the other. So these are the account's calls, whatever device they were made on. A call that still runs is not among
 * them: the next reading begins at its start again.
 *
 * [messages] in any order; [after]: the message the stretch begins after (0 = the newest page); [me]: the user's id.
 */
fun callsIn(messages: List<ChatMessage>, token: String, oneToOne: Boolean, me: String, after: Long = 0): CallScan {
    val calls = ArrayList<PastCall>()
    var upTo = after
    var start: ChatMessage? = null
    var beforeStart = after
    var byMe = false
    var mine = false
    var others = false
    for (m in messages.sortedBy { it.id }) {
        val own = m.actorType == "users" && m.actorId == me
        when (m.systemMessage) {
            "call_started" -> {
                start = m
                beforeStart = upTo
                byMe = own
                mine = own
                others = !own
            }
            // Also without a start: that one is on an older page.
            "call_joined", "call_left" -> if (own) mine = true else others = true
            "call_ended", "call_ended_everyone", "call_missed", "call_tried" -> {
                val nobody = m.systemMessage == "call_missed" || m.systemMessage == "call_tried"
                val kind = when {
                    m.systemMessage == "call_tried" -> PastCall.Kind.UNANSWERED
                    m.systemMessage == "call_missed" -> PastCall.Kind.MISSED
                    start != null && byMe -> if (others) PastCall.Kind.PLACED else PastCall.Kind.UNANSWERED
                    mine -> if (oneToOne) PastCall.Kind.ANSWERED else PastCall.Kind.JOINED
                    else -> PastCall.Kind.MISSED
                }
                val talked = start != null && kind != PastCall.Kind.UNANSWERED && kind != PastCall.Kind.MISSED
                // Without its start only what is certain is told.
                if (start != null || nobody || mine) {
                    val began = start?.timestamp ?: m.timestamp
                    calls.add(PastCall(token, kind, began, m.timestamp, start?.id ?: m.id, if (talked) (m.timestamp - began).coerceAtLeast(0) else 0))
                }
                start = null
                byMe = false
                mine = false
                others = false
            }
        }
        upTo = m.id
    }
    val running = start
    return CallScan(calls, if (running != null) beforeStart else upTo, running?.timestamp ?: 0L)
}
