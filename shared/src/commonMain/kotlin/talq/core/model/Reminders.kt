package talq.core.model

import kotlinx.serialization.json.JsonObject
import talq.core.net.asObject
import talq.core.net.long
import talq.core.net.obj
import talq.core.net.str

/** The most reminders `upcoming-reminders` lists (Talk's `Reminder::NUM_UPCOMING_REMINDERS`); it does not say when there are more. */
const val UPCOMING_REMINDERS_MAX = 10

/** A reminder the user set on a message: the server notifies every device of theirs at [at]. */
data class UpcomingReminder(
    val token: String,
    val messageId: Long,
    /** Seconds, UTC. */
    val at: Long,
    val actorName: String,
    /** The raw text with `{placeholders}`; empty for a message of a sensitive conversation. */
    val message: String,
    val parameters: Map<String, RichObject>,
) {
    val key: String get() = "$token:$messageId"

    companion object {
        fun fromJson(o: JsonObject): UpcomingReminder = UpcomingReminder(
            token = o.str("roomToken"),
            messageId = o.long("messageId"),
            at = o.long("reminderTimestamp"),
            actorName = o.str("actorDisplayName"),
            message = o.str("message"),
            parameters = o.obj("messageParameters")?.mapNotNull { (k, v) -> v.asObject()?.let { k to RichObject(k, it) } }?.toMap() ?: emptyMap(),
        )
    }
}

/** Why a reminder could not be set ([set]) or removed, in one line; [status] 0 = no connection. */
fun reminderRefusalText(set: Boolean, status: Int, code: String): String {
    val what = if (set) "Reminder not set" else "Reminder not removed"
    return when {
        status == 0 -> "$what: can't reach the server."
        status == 404 && code == "message" -> "$what: that message is gone."
        status == 429 -> "$what: too many set in the last hour. Try again later."
        else -> "$what: the server refused it."
    }
}
