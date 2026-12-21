package talq.core.repo

import talq.core.FileShareOptions
import kotlinx.coroutines.CancellationException
import talq.core.ClientRef
import talq.core.TalkError
import talq.core.files.ByteSource
import talq.core.model.NotificationLevel
import talq.core.model.PersonMatch
import talq.core.model.RoomType
import talq.core.org.DebugRoomRule
import talq.core.org.debugRoomName

/** The step of "Send debug log" that did not work (the app words it). */
enum class DebugLogStep {
    /** The conversation list could not be read: nothing is looked for or made on an old list. */
    Rooms,

    /** The room could not be made ([TalkError.Forbidden]: the server lets this user make no conversations). */
    Create,

    /**
     * A room's members could not be read, or a receiver is not in the room and could not be added: nothing is posted
     * into a room nobody reads.
     */
    Receivers,

    /** The file could not be uploaded or posted. */
    File,
}

/** What [debugLogRoom] or [postDebugLog] gave. */
sealed interface DebugLogResult {
    /** The room is ready ([token]); or, from [postDebugLog], the file is in it. */
    data class Done(val token: String) : DebugLogResult

    data class Failed(val step: DebugLogStep, val error: TalkError) : DebugLogResult
}

/**
 * The user's own debug-log room, found or made, with every receiver in it ("Send debug log"; the rules are in
 * `talq.core.org.DebugLog.kt`). On the FULL list (the hidden room included, [RoomsRepository.all]), read afresh first,
 * the candidates in this order: the room of [rule]'s stored token while it is still listed, then the groups the user
 * owns whose name starts with the room-name start (another device of the same user made one), lowest id first. Each is
 * CHECKED before anything is done in it: the first whose members are only the user and the receivers is the room. One
 * with anyone else in it (any other user, a guest, a group...) is skipped: never stored, muted, archived or posted
 * into; a stored one that fails is forgotten ([onForget]). None passes: a new group named [debugRoomName]
 * ([displayName]). Only then, in this order: [onToken] (to be stored for the account); for a user who is not a
 * receiver, best effort, notifications and calls off and the room archived (all per user in Talk: the receivers' copy
 * stays a normal conversation); each receiver but the user added when missing (any that cannot be, and the send fails).
 */
suspend fun debugLogRoom(
    session: TalkSession,
    rule: DebugRoomRule,
    displayName: String,
    onToken: suspend (String) -> Unit,
    onForget: suspend () -> Unit,
): DebugLogResult {
    if (!session.rooms.refresh()) {
        return DebugLogResult.Failed(DebugLogStep.Rooms, session.rooms.state.value.error ?: TalkError.Protocol("no conversation list"))
    }
    val all = session.rooms.all.value
    val stored = rule.storedToken?.let { token -> all.firstOrNull { it.token == token } }
    val candidates = (listOfNotNull(stored) + rule.namedCandidates(all)).distinctBy { it.token }
    // Only the user and the receivers, case-insensitive (as desktop).
    val allowed = (rule.receivers + rule.userId).mapTo(HashSet()) { it.lowercase() }
    var found: String? = null
    // A new room holds only the user.
    var present: Set<String> = setOf(rule.userId.lowercase())
    for (room in candidates) {
        val people = try {
            session.client.participants(room.token)
        } catch (e: TalkError) {
            return DebugLogResult.Failed(DebugLogStep.Receivers, e)
        }
        if (people.all { it.actorType == PersonMatch.USERS && it.actorId.lowercase() in allowed }) {
            found = room.token
            present = people.mapTo(HashSet()) { it.actorId.lowercase() }
            break
        }
        // Someone else is in it: skipped. The stored one is forgotten, so it is hidden by that token no more.
        if (room.token == rule.storedToken) onForget()
    }
    val token = found ?: try {
        session.client.createRoom(RoomType.GROUP, roomName = debugRoomName(rule.logRoom, displayName.ifBlank { rule.userId }))
    } catch (e: TalkError) {
        return DebugLogResult.Failed(DebugLogStep.Create, e)
    }
    onToken(token)
    // A sender who is not a receiver (the hide rule's compare), every send (all idempotent): what was undone elsewhere is
    // set again. A receiver's own room stays a normal conversation.
    if (rule.userId !in rule.receivers) {
        bestEffort { session.client.setNotificationLevel(token, NotificationLevel.NEVER) }
        if (session.capabilities.archivedConversations) bestEffort { session.client.setArchived(token, true) }
        bestEffort { session.client.setNotificationCalls(token, false) }
    }
    for (receiver in rule.receivers.filter { it != rule.userId && it.lowercase() !in present }) {
        try {
            session.client.addParticipant(token, receiver, PersonMatch.USERS)
        } catch (e: TalkError) {
            return DebugLogResult.Failed(DebugLogStep.Receivers, e)
        }
    }
    return DebugLogResult.Done(token)
}

/**
 * Upload [source] as [name] and post it into [token] with no caption: the attachment path every file of the app ends in
 * ([talq.core.TalkFiles.upload], then [talq.core.TalkFiles.share]: the conversation's own folder, or the attachment
 * folder and a share to the conversation). Not through a [FileOutbox]: no pending bubble, no retry later, and nothing
 * takes the room out of the archive ([RoomActions.wroteIn]).
 */
/** [note]: the user's own words on why, posted as the file's caption (blank = none). */
suspend fun postDebugLog(session: TalkSession, token: String, source: ByteSource, name: String, note: String = ""): DebugLogResult {
    val files = session.files
    val uploaded = try {
        files.upload(token, source, name)
    } catch (e: TalkError) {
        return DebugLogResult.Failed(DebugLogStep.File, e)
    }
    return try {
        files.share(token, uploaded, ClientRef.make(), FileShareOptions(caption = note.trim().take(2000)))
        DebugLogResult.Done(token)
    } catch (e: TalkError) {
        // A draft the server did not take is of no use; a file in the attachment folder may be shared after all.
        if (uploaded.draft) files.discardUpload(uploaded)
        DebugLogResult.Failed(DebugLogStep.File, e)
    }
}

private suspend fun bestEffort(block: suspend () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Never stops the send.
    }
}
