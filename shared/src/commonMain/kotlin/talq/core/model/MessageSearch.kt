package talq.core.model

import kotlinx.serialization.json.JsonObject
import talq.core.net.long
import talq.core.net.obj
import talq.core.net.str

/** From how many characters, and how long after the last key, messages are searched (as TalQ for desktop). */
const val MESSAGE_SEARCH_MIN_CHARS = 2
const val MESSAGE_SEARCH_DEBOUNCE_MILLIS = 300L

/** The most the server gives at once (its `unified_search_max_results_per_request`, 25 unless changed). */
internal const val MESSAGE_SEARCH_PAGE = 25

/** One message the server found. */
data class MessageHit(
    val token: String,
    val messageId: Long,
    /** The topic it is in, or 0. */
    val topicId: Long,
    /** Who wrote it; in a search of all conversations "Maria in Sales", in the user's language. */
    val title: String,
    /** Part of the message around the match, plain text. The word itself may not be in it (a mention matches by id). */
    val snippet: String,
    val actorType: String,
    val actorId: String,
    /** Seconds, UTC. */
    val timestamp: Long,
) {
    val key: String get() = "$token:$messageId"

    companion object {
        /** Null for an entry that names no message. The attributes are all strings, the topic's only when there is one. */
        internal fun fromJson(o: JsonObject): MessageHit? {
            val a = o.obj("attributes") ?: return null
            val token = a.str("conversation")
            val id = a.long("messageId")
            if (token.isBlank() || id <= 0L) return null
            return MessageHit(
                token, id, a.long("threadId"), o.str("title"), o.str("subline").trim(), a.str("actorType"), a.str("actorId"), a.long("timestamp"),
            )
        }
    }
}

/**
 * One page of hits, newest first. [cursor] goes back to the server for the next page; it comes with every page, also an
 * empty one, so only an empty page (or no cursor, or the same one again) is the end.
 */
data class MessageHits(val hits: List<MessageHit>, val cursor: String?, val ended: Boolean) {
    /** These hits and then [next] ones. A message that came meanwhile moves the pages on by one: no hit twice. */
    fun plus(next: MessageHits): MessageHits {
        val known = hits.mapTo(HashSet()) { it.key }
        return MessageHits(hits + next.hits.filter { it.key !in known }, next.cursor, next.ended || next.cursor == cursor)
    }
}
