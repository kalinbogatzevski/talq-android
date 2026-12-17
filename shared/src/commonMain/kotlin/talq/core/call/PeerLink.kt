package talq.core.call

import kotlinx.coroutines.Job
import kotlinx.serialization.json.JsonObject

/**
 * Someone else in the call, as [CallSession]'s loop keeps them: owned by the loop only (no locks).
 * One per signaling session in the call: in a group call one per person, in a one-to-one call the
 * adopted peer plus any other device in the call (of either person).
 */
internal class PeerLink(val sid: String) {
    var userId: String = ""
    var name: String = ""

    /** "person N" in the call log (names and ids stay out of it). */
    var number: Int = 0

    /** Their call flags as last reported; [flagsKnown] = the signaling server said so (not a REST guess). */
    var flags: Int = 0
    var flagsKnown: Boolean = false

    /** What they send, as flags, mute messages and data-channel status last said. */
    var audio: Boolean = false
    var video: Boolean = false
    var speaking: Boolean = false
    var handRaised: Boolean = false

    /** They share a screen now (a screen offer came, no `unshareScreen` since). */
    var sharing: Boolean = false

    /** A camera `requestoffer` is out and its retry runs: a second one would make a second handle. */
    var offerRequested: Boolean = false
    /** The pending request was sent before our own join was confirmed. */
    var earlyCameraRequest: Boolean = false
    var offerGeneration: Int = 0
    var offerRequests: Int = 0
    var retryJob: Job? = null

    /** Subscribers rebuilt for this person so far (each failure asks again, 8 times at most). */
    var rebuilds: Int = 0

    /**
     * Their camera asked for again because no sound came while their microphone was on
     * (CallSession.receivedSound), and when the last time was. Back to 0 once sound comes.
     */
    var silentAsks: Int = 0
    var silentAskAt: Long = 0L

    /**
     * Their camera asked for again because their picture froze (CallSession.receivedVideo), and when the
     * last time was. Back to 0 once frames are decoded again.
     */
    var frozenAsks: Int = 0
    var frozenAskAt: Long = 0L

    /** First seen (by CallSession.receivedSound): their microphone on, their camera connected, their silence. 0 = not now. */
    var audioOnAt: Long = 0L
    var cameraUpAt: Long = 0L
    var silentSince: Long = 0L

    /** Their camera subscriber has connected at least once (kept across rebuilds and a lost session). */
    var cameraArrived: Boolean = false

    /**
     * One-to-one: this session of the other person was passed over for another of theirs whose
     * media came while this one's never had, although the server said it sends some (see
     * CallSession.followMediaSender). It is not taken as the other person again, nor counted as a
     * device they are on, until its own camera connects.
     */
    var passedOver: Boolean = false

    /** This user's own other device: received, but its sound is not played (CallSession.silenceOwnDevices). */
    var ownDevice: Boolean = false

    /** The media server's handle id (the offer's `sid`) per kind, while a subscriber is set up. */
    val handle: HashMap<StreamKind, String> = HashMap()

    /** Each subscriber's connection as the engine reports it. */
    val state: HashMap<StreamKind, MediaConnection> = HashMap()

    /** A watchdog per kind for an offer whose media never connects. */
    val stallJobs: HashMap<StreamKind, Job> = HashMap()

    /** Candidates the media server trickled before their handle's offer, per handle id. */
    val early: LinkedHashMap<String, MutableList<JsonObject>> = LinkedHashMap()

    /** The camera substream the call screen wants, and the one last sent (-1 = none on this handle yet). */
    var wantedSubstream: Int = 1
    var sentSubstream: Int = -1

    fun cancelJobs() {
        retryJob?.cancel()
        retryJob = null
        stallJobs.values.forEach { it.cancel() }
        stallJobs.clear()
    }

    fun participant(peer: Boolean): CallParticipant = CallParticipant(
        sid = sid,
        userId = userId,
        displayName = name.ifEmpty { userId }.ifEmpty { "Guest" },
        audio = audio,
        video = video,
        speaking = speaking && audio,
        camera = state[StreamKind.Camera] ?: MediaConnection.New,
        sharing = sharing,
        screen = state[StreamKind.Screen] ?: MediaConnection.New,
        peer = peer,
        handRaised = handRaised,
    )
}
