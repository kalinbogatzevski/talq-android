package talq.core.model

import kotlinx.serialization.json.JsonObject
import talq.core.net.arr
import talq.core.net.asObject
import talq.core.net.asText
import talq.core.net.int
import talq.core.net.long
import talq.core.net.obj
import talq.core.net.str
import talq.core.net.strings

/** Who chose an answer; the server tells it only of an ended poll with open results. */
data class PollVoter(val actorType: String, val actorId: String, val name: String, val option: Int)

/**
 * A poll of a group conversation (Talk's PollController, capability `talk-polls`).
 *
 * The counts come only once the user may see them ([resultsShown]): with open results after the user's own vote, with
 * hidden results when the poll has ended. Until then the server sends none, which is not "no votes".
 */
data class Poll(
    val id: Long,
    val question: String,
    val options: List<String>,
    /** The results stay hidden from everyone until the poll ends. */
    val hiddenResults: Boolean,
    /** How many answers one person may choose; 0 = any number. */
    val maxVotes: Int,
    val ended: Boolean,
    val actorType: String,
    val actorId: String,
    val actorDisplayName: String,
    /** Answer index -> votes. An answer nobody chose is absent. */
    val votes: Map<Int, Int>,
    val numVoters: Int,
    /** The answers the user has chosen. */
    val votedSelf: Set<Int>,
    val voters: List<PollVoter>,
) {
    val singleChoice: Boolean get() = maxVotes == 1
    val resultsShown: Boolean get() = ended || (!hiddenResults && votedSelf.isNotEmpty())

    fun votesFor(option: Int): Int = votes[option] ?: 0

    /** Part of the people who voted that chose [option], 0..1. With several answers allowed these add up to over 1. */
    fun share(option: Int): Float = if (numVoters <= 0) 0f else (votesFor(option).toFloat() / numVoters).coerceIn(0f, 1f)

    fun votersFor(option: Int): List<String> = voters.filter { it.option == option }.map { it.name.ifBlank { "Guest" } }

    companion object {
        private const val STATUS_CLOSED = 1
        private const val RESULTS_HIDDEN = 1

        fun fromJson(o: JsonObject): Poll = Poll(
            id = o.long("id"),
            question = o.str("question"),
            options = o.strings("options"),
            hiddenResults = o.int("resultMode") == RESULTS_HIDDEN,
            maxVotes = o.int("maxVotes"),
            ended = o.int("status") == STATUS_CLOSED,
            actorType = o.str("actorType"),
            actorId = o.str("actorId"),
            actorDisplayName = o.str("actorDisplayName"),
            // "option-0": 3; an empty map arrives as [].
            votes = o.obj("votes")?.mapNotNull { (k, v) ->
                val option = k.removePrefix("option-").toIntOrNull() ?: return@mapNotNull null
                option to (v.asText()?.toIntOrNull() ?: 0)
            }?.toMap() ?: emptyMap(),
            numVoters = o.int("numVoters"),
            votedSelf = o.arr("votedSelf").mapNotNull { it.asText()?.toIntOrNull() }.toSet(),
            voters = o.arr("details").mapNotNull { it.asObject() }.map {
                PollVoter(it.str("actorType"), it.str("actorId"), it.str("actorDisplayName"), it.int("optionId"))
            },
        )
    }
}

enum class PollRequest { Show, Vote, End, Create }

/** Why a poll request failed, in one line. The reason words are the server's `error` field (PollController). */
fun pollRefusalText(request: PollRequest, status: Int, code: String, maxVotes: Int = 0): String = when {
    status == 0 -> when (request) {
        PollRequest.Show -> "Can't reach the server."
        PollRequest.Vote -> "Your vote wasn't sent: can't reach the server."
        PollRequest.End -> "Couldn't end the poll: can't reach the server."
        // The answer was lost, not necessarily the request.
        PollRequest.Create -> "No answer from the server. Look in the chat before you try again: the poll may be there."
    }
    request == PollRequest.Create -> when (code) {
        "room" -> "Polls are only possible in group conversations."
        "question" -> "The question is too long."
        "options" -> "The answers are too long."
        else -> "The poll couldn't be created."
    }
    status == 404 -> "This poll no longer exists."
    request == PollRequest.Vote && code == "options" && maxVotes > 1 -> "Choose at most $maxVotes answers."
    request == PollRequest.Vote -> "Your vote wasn't accepted."
    request == PollRequest.End && status == 403 -> "Only the poll's author or a moderator can end it."
    request == PollRequest.End -> "Couldn't end the poll."
    else -> "Couldn't load the poll."
}
