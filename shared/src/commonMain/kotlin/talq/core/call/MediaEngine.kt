package talq.core.call

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow

/** The state of one media connection (the publisher, or one subscriber). */
enum class MediaConnection { New, Connecting, Connected, Failed }

/**
 * A local ICE candidate to signal. [peerSessionId] null = the publisher (sent to our own
 * session), otherwise the subscriber of that peer's [kind] of media.
 */
sealed interface LocalCandidate {
    val peerSessionId: String?
    val kind: StreamKind

    data class Candidate(
        override val peerSessionId: String?,
        val candidate: String,
        val sdpMid: String?,
        val sdpMLineIndex: Int,
        override val kind: StreamKind = StreamKind.Camera,
    ) : LocalCandidate

    /** That connection has no more candidates (`endOfCandidates`). */
    data class End(override val peerSessionId: String?, override val kind: StreamKind = StreamKind.Camera) : LocalCandidate
}

/**
 * One statistics round over the camera subscribers that are connected (a shared screen carries no
 * sound): [heard] = audio packets came from it in the last 5 s, [silent] = none came in that time (also
 * one that never had any). A subscriber not measured yet is in neither.
 */
data class ReceivedSound(val heard: Set<SubscriberKey>, val silent: Set<SubscriberKey>)

/**
 * One statistics round over the camera subscribers' video, for the call log and for a picture that
 * froze. [sent] (what our camera's encoder did) and [received] (per camera subscriber) are short lines
 * of counters, only every 10 s and only for video that moved since the last ones; null and empty
 * otherwise. [decoding] = frames were decoded since the last round; [frozen] = video packets keep
 * coming but no frame was decoded for over 3 s.
 */
data class ReceivedVideo(
    val sent: String?,
    val received: Map<SubscriberKey, String>,
    val decoding: Set<SubscriberKey>,
    val frozen: Set<SubscriberKey>,
)

/**
 * The media of one call (WebRTC on Android), driven by [CallSession]: one publisher that sends
 * our microphone and camera to the call backend, and one subscriber per person and kind
 * ([SubscriberKey]: their camera, or a screen they share) that receives theirs. Every connection
 * goes through the backend's media server, also in a one-to-one call.
 *
 * The publisher carries only what [PublishRights] allow (a disabled video track while the camera
 * is off, when video is allowed) and always a data channel named "status". Offers and answers are
 * SDP text; the engine never logs them.
 */
interface MediaEngine {
    /**
     * Builds a new publisher and returns its offer: an audio section only with [rights].audio, a
     * video section only with [rights].video. [video] = start with the camera on. Never called
     * without any right (the user only listens then).
     */
    suspend fun createPublisherOffer(iceServers: List<IceServer>, rights: PublishRights, video: Boolean): String

    suspend fun setPublisherAnswer(sdp: String)

    /**
     * A new offer for the SAME publisher with fresh ICE (an ICE restart), for a path that broke, e.g.
     * after the phone changed network: the media server keeps the stream, so whoever receives it keeps
     * receiving. Answered with [setPublisherAnswer]. Null when there is no publisher with an answer.
     */
    suspend fun restartPublisher(): String?

    /** Drops the publisher: nothing is sent and the microphone is let go (the user only listens). */
    fun closePublisher()

    /**
     * Builds a NEW subscriber for [key] from the backend's offer (dropping an earlier one for that
     * key) and returns its answer.
     */
    suspend fun answerSubscriber(key: SubscriberKey, offerSdp: String, iceServers: List<IceServer>): String

    /** Drops the subscriber of [key] (the person left, stopped sharing, or a new offer is awaited). */
    fun closeSubscriber(key: SubscriberKey)

    /**
     * Plays ([enabled], as every session starts) or silences the sound of [sid]'s subscribers: those there now
     * and those made later (every offer is a new subscriber), also after [rebuild]. Their video is
     * not touched.
     */
    fun setSubscriberAudio(sid: String, enabled: Boolean)

    /**
     * A candidate from the backend. [key] null = for the publisher. A candidate can arrive before
     * its connection's remote description: the engine keeps it until then.
     */
    fun addRemoteCandidate(key: SubscriberKey?, candidate: String, sdpMid: String?, sdpMLineIndex: Int)

    fun setLocalAudio(enabled: Boolean)

    fun setLocalVideo(enabled: Boolean)

    /** Sends `{"type": [type]}` on the "status" data channel: audioOn, audioOff, videoOn, videoOff. */
    fun sendStatus(type: String)

    val localCandidates: Flow<LocalCandidate>

    /** The publisher's connection (what we send). New again after [rebuild]. */
    val publisher: StateFlow<MediaConnection>

    /** Every subscriber's connection (what we receive); a key leaves when its subscriber is closed. */
    val subscribers: StateFlow<Map<SubscriberKey, MediaConnection>>

    /**
     * What the others' clients say on their data channels (audioOn, audioOff, videoOn, videoOff,
     * speaking, stoppedSpeaking), plus speaking / stoppedSpeaking the engine derives from the
     * received audio level for clients that do not send them.
     */
    val remoteStatus: Flow<RemoteStatus>

    /**
     * [ReceivedSound] every statistics round (twice a second) while a camera subscriber is connected,
     * also when nothing changed.
     */
    val receivedSound: Flow<ReceivedSound>

    /** [ReceivedVideo] for each statistics round that has something in it; never from an engine without video. */
    val receivedVideo: Flow<ReceivedVideo> get() = emptyFlow()

    /**
     * Drops every connection (to build them again after a lost signaling session); the engine
     * stays usable. A new publisher or subscriber alone needs no rebuild: [createPublisherOffer]
     * and [answerSubscriber] replace the old one.
     */
    fun rebuild()

    /** Ends all media for good. */
    fun close()

    // ------------------------------------------------------------ sharing our screen

    /**
     * Builds the screen publisher (send-only video of the phone's screen, no sound) and returns its offer. The app
     * must have the user's consent to capture the screen first; without it this throws. Its candidates come on
     * [localCandidates] with no peer and [StreamKind.Screen].
     */
    suspend fun createScreenOffer(iceServers: List<IceServer>): String = throw UnsupportedOperationException("no screen sharing")

    suspend fun setScreenAnswer(sdp: String) {}

    /** A candidate from the backend for the screen publisher; kept until its answer is set. */
    fun addScreenCandidate(candidate: String, sdpMid: String?, sdpMLineIndex: Int) {}

    /** Stops capturing the screen and drops its publisher. */
    fun closeScreen() {}

    /**
     * The screen publisher's connection. [MediaConnection.Failed] also when the capture ended outside the app (the
     * system's own "stop sharing").
     */
    val screenPublisher: StateFlow<MediaConnection> get() = NO_SCREEN
}

private val NO_SCREEN: StateFlow<MediaConnection> = kotlinx.coroutines.flow.MutableStateFlow(MediaConnection.New)
