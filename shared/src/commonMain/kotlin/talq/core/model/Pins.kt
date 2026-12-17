package talq.core.model

enum class PinRequest { Pin, Unpin, Hide }

/** The user may pin and unpin here: a moderator, a guest one too. Writing need not be allowed, the server does not ask for it. */
fun canPin(room: Room, capabilities: TalkCapabilities): Boolean =
    capabilities.pinnedMessages && (room.isModerator || room.participantType == ParticipantType.GUEST_MODERATOR)

/** Why a pin request was refused, in one line; [status] 0 = no connection. */
fun pinRefusalText(request: PinRequest, status: Int, code: String): String {
    val what = when (request) {
        PinRequest.Pin -> "Not pinned"
        PinRequest.Unpin -> "Not unpinned"
        PinRequest.Hide -> "Not hidden"
    }
    return when {
        status == 0 -> "$what: can't reach the server."
        status == 404 -> "$what: the message is gone."
        status == 400 && code == "until" -> "$what: that time has passed."
        status == 400 && code == "message" -> "$what: this message can't be pinned."
        status == 403 -> "$what: only moderators can do that."
        else -> "$what: the server refused it."
    }
}
