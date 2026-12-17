package talq.core.call

/** Talk's participant call flags (`POST/PUT call/{token}` `flags`, `inCall` in signaling). */
object CallFlags {
    const val IN_CALL = 1
    const val WITH_AUDIO = 2
    const val WITH_VIDEO = 4
    const val WITH_PHONE = 8

    /** Joining an audio call: in the call, sending audio. */
    const val AUDIO_CALL = IN_CALL or WITH_AUDIO

    /** Joining a video call: in the call, sending audio and video. */
    const val VIDEO_CALL = IN_CALL or WITH_AUDIO or WITH_VIDEO
}

/** The attendee permission bits that matter for calls (Talk's constants.md, a room's `permissions`). */
object CallPermissions {
    const val START_CALL = 2
    const val IGNORE_LOBBY = 8
    const val PUBLISH_AUDIO = 16
    const val PUBLISH_VIDEO = 32
    const val PUBLISH_SCREEN = 64
}

/**
 * What this user may send in a call. The signaling server refuses a whole offer that has a video
 * section without the video permission, so the publisher carries only what is allowed.
 */
data class PublishRights(val audio: Boolean, val video: Boolean) {
    /** Something may be sent; without it the user only listens (no publisher at all). */
    val any: Boolean get() = audio || video

    companion object {
        val ALL = PublishRights(audio = true, video = true)

        /** From a room's or a roster row's `permissions`; 0 = not sent = everything allowed. */
        fun of(permissions: Int): PublishRights = if (permissions == 0) {
            ALL
        } else {
            PublishRights(
                audio = permissions and CallPermissions.PUBLISH_AUDIO != 0,
                video = permissions and CallPermissions.PUBLISH_VIDEO != 0,
            )
        }
    }
}

/** A one-to-one call (its rules: hang-up hint, waiting for the other person, failover) or a group call. */
sealed interface CallMode {
    data class OneToOne(val peerUserId: String) : CallMode

    data object Group : CallMode
}

/** What a subscriber receives from a person: their camera and microphone, or a screen they share. */
enum class StreamKind(val roomType: String) {
    Camera("video"),
    Screen("screen"),
    ;

    companion object {
        fun of(roomType: String): StreamKind? = entries.firstOrNull { it.roomType == roomType }
    }
}

/** One subscriber: a person's signaling session and what is received from it. */
data class SubscriberKey(val sid: String, val kind: StreamKind)

/**
 * Someone else in the call, as the call screen shows them. [audio] / [video] = what they send (their
 * flags, mute messages and data-channel status); [camera] / [screen] = the state of what we receive
 * from them ([MediaConnection.New] while there is nothing); [sharing] = they share a screen now.
 * [peer] = a one-to-one call's other person, the session its rules follow; every other session in a
 * one-to-one call is another device (theirs or this user's own) and never stands for them. Always
 * false in a group call.
 */
data class CallParticipant(
    val sid: String,
    val userId: String,
    val displayName: String,
    val audio: Boolean,
    val video: Boolean,
    val speaking: Boolean,
    val camera: MediaConnection,
    val sharing: Boolean,
    val screen: MediaConnection,
    val peer: Boolean = false,
    /** They raised their hand (Talk's `raiseHand`). */
    val handRaised: Boolean = false,
)

/** A status message one person's client sent on its data channel (audioOn, speaking, ...). */
data class RemoteStatus(val sid: String, val type: String)

/** One STUN or TURN server. [toString] never shows the TURN user or secret. */
data class IceServer(val urls: List<String>, val username: String = "", val credential: String = "") {
    override fun toString(): String =
        "IceServer(urls=$urls${if (username.isNotEmpty() || credential.isNotEmpty()) ", credentials=<hidden>" else ""})"
}

/**
 * What `signaling/settings` says for this user: the signaling server (HPB) to use, the hello
 * v1.0 credentials, and the STUN/TURN servers. [server] empty = the server has no HPB (internal
 * signaling only); calls are not offered then. [toString] never shows the ticket.
 */
data class SignalingSettings(
    val server: String,
    /** Further HPB nodes, when the server lists them (a patched Talk); empty otherwise. */
    val servers: List<String>,
    val helloUserId: String,
    val helloTicket: String,
    val iceServers: List<IceServer>,
    /** When these settings were fetched (TURN credentials age; refetch per call). */
    val fetchedAtMillis: Long,
) {
    val hasHpb: Boolean get() = server.isNotEmpty()

    override fun toString(): String =
        "SignalingSettings(server=$server, servers=$servers, helloUserId=$helloUserId, helloTicket=<hidden>, " +
            "iceServers=$iceServers, fetchedAtMillis=$fetchedAtMillis)"
}

/**
 * Signaling made ready before a call starts, so that starting it does not wait for it: the
 * [settings] (read while the conversation was open or the call rang) and, while a call rang, a
 * [connection] that has said hello already (none otherwise). A call given one owns it from then
 * on and closes it when it ends.
 */
class PreparedSignaling(val settings: SignalingSettings, val connection: HpbConnection? = null) {
    override fun toString(): String = "PreparedSignaling(settings=$settings, connection=${connection != null})"
}

/** One row of `GET call/{token}`: someone in the call, with their Nextcloud session id. */
data class CallPeer(
    val actorType: String,
    val actorId: String,
    val displayName: String,
    val ncSessionId: String,
    val lastPing: Long,
)

/** `GET call/{token}/notification-state`: whether a ringing phone should keep ringing. */
enum class NotificationState {
    /** 200: the call is on and this user has not joined: keep ringing. */
    Ringing,

    /** 201: there is no call any more: stop and show a missed call. */
    Missed,

    /** 404: this user joined on some device, or the room is gone: stop quietly. */
    Gone,

    /** 403: the session is no longer valid. */
    Forbidden,
}

/** Where a call is, as the call screen shows it. */
sealed interface CallState {
    /** Setting up: signaling, joining the call, or, once the other person is in, the media connecting. */
    data object Connecting : CallState

    /** In the call; nobody else is in it yet (an outgoing call that is ringing, or an empty group call). */
    data object WaitingForPeer : CallState

    /** Media flows. [since] is when it first did (the session's clock, ms); kept across a reconnect. */
    data class Active(val since: Long) : CallState

    /** The signaling or the media dropped; trying to get them back (45 s at most). */
    data object Reconnecting : CallState

    data class Ended(val reason: CallEndReason) : CallState
}

enum class CallEndReason {
    /** This side hung up. */
    HungUp,

    /** The other person hung up or left. */
    PeerHungUp,

    /** Nobody answered within 60 s. */
    NoAnswer,

    /** Signaling, joining or the media failed for good. */
    Failed,

    /** The call was declined. */
    Declined,

    /** The server has no call backend (HPB), which TalQ needs for every call. */
    NoHpb,

    /** The microphone (or camera) may not be used. */
    PermissionDenied,

    /** A moderator ended the call for everyone. */
    EndedForEveryone,

    /** A group call where nobody else was in the call for a minute. */
    Alone,
}

/** A message the call sent on the signaling socket: its type and the session it went to. No payload. */
data class SentSignal(val type: String, val to: String)
