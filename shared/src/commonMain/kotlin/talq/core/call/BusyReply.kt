package talq.core.call

import talq.core.model.ChatMessage
import talq.core.model.OwnStatus
import talq.core.model.StatusType

/**
 * The busy signal between TalQ apps. Talk has none, so whoever is called while in another call posts one line in the
 * one-to-one chat, marked with [REFERENCE]: a TalQ caller still ringing shows it as "on another call" and plays the
 * busy tone, any other app shows the line. TalQ for desktop sends and reads the same (`CallManager::maybeReplyBusy`).
 */
object BusyReply {
    const val REFERENCE = "talq/busy"
    const val TEXT = "\uD83D\uDCDE On another call right now \u2014 I'll get back to you."

    /** One reply per conversation in this time, however often the caller tries again (as desktop). */
    const val GAP_MS = 60_000L

    /**
     * Whether this phone may say "busy" for the user, whose [status] (null: none) the server just gave. Online means a
     * computer or browser of theirs is in use (only those report it; this app never does): that one rings, and the
     * user may answer there. Invisible: the reply would give them away. During a Talk call the server's status is the
     * call's own, so a second call is answered with "busy".
     */
    fun allowed(status: OwnStatus?): Boolean =
        status == null || (status.status != StatusType.ONLINE && status.status != StatusType.INVISIBLE)

    /**
     * [peer] said "busy" to the call the user is placing now: a marked line after the user's newest "call started"
     * in [messages] (oldest first). By order, not by time: the phone's clock may be off.
     */
    fun answered(messages: List<ChatMessage>, peer: String, isMe: (String, String) -> Boolean): Boolean {
        val started = messages.indexOfLast { it.systemMessage == "call_started" && isMe(it.actorType, it.actorId) }
        if (started < 0) return false
        return messages.subList(started + 1, messages.size)
            .any { it.referenceId == REFERENCE && it.actorType == "users" && it.actorId == peer }
    }
}
