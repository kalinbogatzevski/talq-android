package talq.core.repo

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import talq.core.SharedItemType
import talq.core.TalkError
import talq.core.model.ChatMessage

/**
 * The pinned messages of one room, the one pinned last first. The server's list is the one source of truth: the copies in
 * the chat are not kept up to date. In memory only. Get instances from [TalkSession.pins].
 */
class PinsRepository internal constructor(private val session: TalkSession, val token: String) {
    private val client get() = session.client
    private val _pins = MutableStateFlow<List<ChatMessage>>(emptyList())
    private val loading = Mutex()

    val pins: StateFlow<List<ChatMessage>> = _pins.asStateFlow()

    /** The server refuses the conversation to the user: nothing of it is shown any more. */
    internal fun clear() {
        _pins.value = emptyList()
    }

    /** Load the list; a failure leaves it as it is. */
    suspend fun refresh(): Boolean = loading.withLock {
        if (!session.capabilities.pinnedMessages) return@withLock true
        try {
            // All at once: the server pages by message id but sorts by when each was pinned.
            _pins.value = session.files.sharedItems(token, SharedItemType.PINNED, limit = MAX_PINS).messages
                .filter { it.pinnedAt > 0L && !it.deleted }.sortedByDescending { it.pinnedAt }
            true
        } catch (e: TalkError) {
            false
        }
    }

    /** Throws [TalkError]; so do the next two. */
    suspend fun pin(messageId: Long, until: Long) {
        client.pinMessage(token, messageId, until)
        session.rooms.applyOwn(token) { it.copy(lastPinnedId = messageId, hiddenPinnedId = if (it.hiddenPinnedId == messageId) 0L else it.hiddenPinnedId) }
        refresh()
    }

    suspend fun unpin(messageId: Long) {
        client.unpinMessage(token, messageId)
        _pins.update { list -> list.filterNot { it.id == messageId } }
        refresh()
    }

    suspend fun hide(messageId: Long) {
        client.hidePin(token, messageId)
        session.rooms.applyOwn(token) { it.copy(hiddenPinnedId = messageId) }
    }

    /** The room's live feed: somebody pinned or unpinned, or a pinned message changed. Comes once per open view of the room. */
    internal fun onLiveMessages(batch: List<ChatMessage>) {
        val held = _pins.value.mapTo(HashSet()) { it.id }
        val pinned = batch.lastOrNull { it.systemMessage == "message_pinned" }?.parent?.id
        val changed = pinned != null || batch.any {
            it.systemMessage == "message_unpinned" || it.systemMessage == "history_cleared" ||
                ((it.systemMessage == "message_deleted" || it.systemMessage == "message_edited") && it.parent?.id in held)
        }
        if (!changed) return
        session.scope.launch {
            refresh()
            // The server tells of a pin before it has stored it.
            if (pinned != null && _pins.value.none { it.id == pinned }) {
                delay(STORED_MILLIS)
                refresh()
            }
        }
    }

    private companion object {
        /** The endpoint's own maximum. */
        const val MAX_PINS = 200
        const val STORED_MILLIS = 1_200L
    }
}
