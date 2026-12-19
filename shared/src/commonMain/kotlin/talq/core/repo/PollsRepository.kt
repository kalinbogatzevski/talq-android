package talq.core.repo

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import talq.core.TalkError
import talq.core.model.ChatMessage
import talq.core.model.Poll

/**
 * The polls of one room whose cards are on screen: a poll's message holds only its question. Asked for when the card
 * shows ([show]) and again when the room's own notice says that somebody voted or that it ended. In memory only. Get
 * instances from [TalkSession.polls].
 */
class PollsRepository internal constructor(private val session: TalkSession, val token: String) {
    private val _polls = MutableStateFlow<Map<Long, Poll>>(emptyMap())
    private val asking = Mutex()

    /** Poll id -> when it was last asked for. Guarded by [asking]. */
    private val asked = HashMap<Long, Long>()

    val polls: StateFlow<Map<Long, Poll>> = _polls.asStateFlow()

    /** The card of [id] is on screen: ask, unless what is held is fresh (a notice may have been missed) or final. */
    suspend fun show(id: Long) = ask(id) { last -> _polls.value[id]?.ended != true && session.wall() - last >= FRESH_MILLIS }

    /** What an answer of the server says about a poll (a vote, the open sheet's refresh). */
    fun put(poll: Poll) = _polls.update { it + (poll.id to poll) }

    private suspend fun ask(id: Long, due: (last: Long) -> Boolean) = asking.withLock {
        if (id <= 0L || !due(asked[id] ?: 0L)) return@withLock
        asked[id] = session.wall()
        try {
            put(session.client.poll(token, id))
        } catch (e: TalkError) {
            // What was known stays; the card opens the poll either way, and that says what is wrong.
        }
    }

    /** The room's live feed. Comes once per open view of the room. */
    internal fun onLiveMessages(batch: List<ChatMessage>) {
        val changed = batch.filter { it.systemMessage == "poll_voted" || it.systemMessage == "poll_closed" }
            .mapNotNullTo(HashSet()) { it.parameters["poll"]?.id?.toLongOrNull() }
        if (changed.isEmpty()) return
        val began = session.wall()
        // Several views of the room bring the same notice: one answer newer than it serves them all.
        session.scope.launch { for (id in changed) ask(id) { last -> last in 1 until began } }
    }

    private companion object {
        const val FRESH_MILLIS = 60_000L
    }
}
