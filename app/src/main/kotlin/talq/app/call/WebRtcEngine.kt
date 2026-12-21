package talq.app.call

import org.webrtc.RtpParameters
import org.webrtc.ScreenCapturerAndroid
import android.os.Looper
import android.os.Handler
import android.media.projection.MediaProjection
import android.hardware.display.DisplayManager
import android.content.Intent
import talq.core.typing.clientHelloStatus
import talq.app.BuildConfig
import android.content.Context
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import org.webrtc.AudioSource
import org.webrtc.AudioTrack
import org.webrtc.Camera2Enumerator
import org.webrtc.CameraVideoCapturer
import org.webrtc.DataChannel
import org.webrtc.DefaultVideoDecoderFactory
import org.webrtc.DefaultVideoEncoderFactory
import org.webrtc.EncodedImage
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.JavaI420Buffer
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.MediaStreamTrack
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.RtpTransceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import org.webrtc.SurfaceTextureHelper
import org.webrtc.VideoCodecInfo
import org.webrtc.VideoCodecStatus
import org.webrtc.VideoEncoder
import org.webrtc.VideoEncoderFactory
import org.webrtc.VideoFrame
import org.webrtc.VideoSource
import org.webrtc.VideoTrack
import org.webrtc.WrappedNativeVideoEncoder
import org.webrtc.audio.JavaAudioDeviceModule
import kotlinx.coroutines.flow.update
import talq.core.call.IceServer
import talq.core.call.LocalCandidate
import talq.core.call.MediaConnection
import talq.core.call.MediaEngine
import talq.app.net.NetTransport
import talq.core.call.PublishRights
import talq.core.call.ReceivedSound
import talq.core.call.ReceivedVideo
import talq.core.call.SignalQuality
import talq.core.call.RemoteStatus
import talq.core.call.StreamKind
import talq.core.call.SubscriberKey
import talq.core.call.parseRemoteStatus
import java.nio.ByteBuffer
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.roundToInt

/**
 * [MediaEngine] on libwebrtc: the media of one call. Everything goes through the call backend's
 * media server, so there are two kinds of connection:
 *
 * - the PUBLISHER: what we send. Unified plan, max-bundle, rtcp-mux, no ICE over TCP (the media
 *   server has it off; TURN over TCP/TLS still works). A send-only audio section where audio is
 *   allowed, and a send-only video section where video is allowed, whether the camera is on or
 *   not (TalQ for desktop before 0.83 only took a stream that has video; the signaling server
 *   refuses a video section without the video permission). A data channel "status" carries
 *   audioOn/audioOff/videoOn/videoOff and speaking/stoppedSpeaking. Video codecs are offered as
 *   H264 Constrained Baseline first, then VP8 (desktop decodes only those two). The SDP is never
 *   edited.
 * - one SUBSCRIBER per [SubscriberKey]: what we receive from one person's camera and microphone,
 *   or from a screen they share, built from the media server's offer. Each subscriber's data
 *   channel brings that person's status messages ([remoteStatus]); every 500 ms the received audio
 *   level adds speaking / stoppedSpeaking for clients that do not send them, and our own level
 *   sends ours. The same statistics tell when a camera's picture froze, and give the video lines of
 *   the call log ([receivedVideo]).
 *
 * The camera (front first, 1280x720 at 30 fps where it can, else 640x480) runs only while it
 * is switched on; switching it off stops the device. While it is off, black frames go out for
 * 5 s (as TalQ desktop does) and then nothing. Each Java video encoder sends a key frame every 4 s,
 * when its input changes size or kind, and for the first camera frame after the camera comes on
 * ([PeriodicKeyFrameEncoder]). Echo cancellation and noise suppression are the
 * phone's own where it has them (libwebrtc then switches its own off), else libwebrtc's.
 *
 * Threads: libwebrtc runs its peer connections on its own signaling thread, and several of its
 * methods (creating a connection, adding a candidate) wait for that thread. Its callbacks run
 * on that thread too. So no libwebrtc method is ever called while [lock] is held, and the
 * callbacks never take [lock]: the fields they read are volatile. Nothing is disposed inside a
 * callback. Camera work, black frames, statistics and disposal run on one thread of our own.
 * Nothing here logs an SDP, a candidate or a TURN credential.
 *
 * [eglBase] is shared with the call screen's renderers.
 */
class WebRtcEngine(context: Context, val eglBase: EglBase, video: Boolean) : MediaEngine {
    private val appContext = context.applicationContext
    private val worker = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "talq-media") }
    private val lock = Any()

    private val adm: JavaAudioDeviceModule
    private val factory: PeerConnectionFactory
    private val audioSource: AudioSource
    private val audioTrack: AudioTrack
    private val videoSource: VideoSource
    private val encoders: PeriodicKeyFrameEncoderFactory

    /** Our camera picture (also while it is off: then it carries nothing). For the preview. */
    val localVideo: VideoTrack

    private val _remoteVideos = MutableStateFlow<Map<SubscriberKey, VideoTrack>>(emptyMap())

    /** The video track of every subscriber that has one (a camera, or a shared screen). */
    val remoteVideos: StateFlow<Map<SubscriberKey, VideoTrack>> = _remoteVideos.asStateFlow()

    private val _audioArrives = MutableStateFlow(true)

    /** False when camera subscribers are connected but no audio packet came from any in the last 5 s. */
    val audioArrives: StateFlow<Boolean> = _audioArrives.asStateFlow()

    private val _receivedSound = MutableSharedFlow<ReceivedSound>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    private val _mediaNetwork = MutableStateFlow<NetTransport?>(null)

    /**
     * The network what we send goes over, from the publisher's selected ICE pair (its local candidate's
     * network): what the call really uses, which can lag the phone's default network for a while after
     * Wi-Fi comes back. Null while unknown (no pair yet, a VPN, a kind libwebrtc does not name).
     */
    val mediaNetwork: StateFlow<NetTransport?> = _mediaNetwork.asStateFlow()

    private val _sendFps = MutableStateFlow<Int?>(null)

    /** Encoded frames per second from the publisher's busiest outbound video layer. */
    val sendFps: StateFlow<Int?> = _sendFps.asStateFlow()

    override val receivedSound: Flow<ReceivedSound> = _receivedSound.asSharedFlow()

    private val _receivedVideo = MutableSharedFlow<ReceivedVideo>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    override val receivedVideo: Flow<ReceivedVideo> = _receivedVideo.asSharedFlow()

    private val _signalQuality = MutableStateFlow<Map<String, Int>>(emptyMap())

    /**
     * The signal bars per session (SignalQuality's level, 0 lost .. 3 good) of what comes from each
     * person's camera subscriber (sound and picture), every 2 s; a person shows once their subscriber
     * has connected. As TalQ for desktop's tiles.
     */
    val signalQuality: StateFlow<Map<String, Int>> = _signalQuality.asStateFlow()

    private val _audioLevels = MutableStateFlow<Map<String, Float>>(emptyMap())

    /**
     * The received sound's level per session (0..1, WebRTC's audioLevel of the camera subscriber), every
     * stats round (500 ms), for the meter beside each person's name, as on TalQ for desktop's tiles.
     */
    val audioLevels: StateFlow<Map<String, Float>> = _audioLevels.asStateFlow()

    private val _ownLevel = MutableStateFlow(0f)

    /** Our own microphone's level (0..1, the media source's audioLevel), every stats round; 0 while muted. */
    val ownLevel: StateFlow<Float> = _ownLevel.asStateFlow()

    // Worker thread only: statistics rounds since they started (the bars move every 4th, 2 s).
    private var statsRounds = 0

    private val _frontCamera = MutableStateFlow(true)

    /** The camera in use faces the user (the preview is mirrored then). */
    val frontCamera: StateFlow<Boolean> = _frontCamera.asStateFlow()

    private val _cameraFailed = MutableStateFlow(false)

    /** The camera is switched on but could not be opened, or was taken away. */
    val cameraFailed: StateFlow<Boolean> = _cameraFailed.asStateFlow()

    private val _audioProblem = MutableStateFlow<String?>(null)

    /** The phone's microphone or speaker failed (what to tell the user), or null. */
    val audioProblem: StateFlow<String?> = _audioProblem.asStateFlow()

    private val candidates = Channel<LocalCandidate>(Channel.UNLIMITED)
    override val localCandidates: Flow<LocalCandidate> = candidates.receiveAsFlow()

    private val _publisher = MutableStateFlow(MediaConnection.New)
    override val publisher: StateFlow<MediaConnection> = _publisher.asStateFlow()

    private val _subscribers = MutableStateFlow<Map<SubscriberKey, MediaConnection>>(emptyMap())
    override val subscribers: StateFlow<Map<SubscriberKey, MediaConnection>> = _subscribers.asStateFlow()

    private val statusIn = Channel<RemoteStatus>(Channel.UNLIMITED)
    override val remoteStatus: Flow<RemoteStatus> = statusIn.receiveAsFlow()

    /** One subscriber: its connection, data channel and audio track; [remoteSet] / [pending] under lock. */
    private class Sub(val key: SubscriberKey, val pc: PeerConnection) {
        @Volatile var channel: DataChannel? = null
        @Volatile var audio: AudioTrack? = null
        var remoteSet = false
        val pending = ArrayList<IceCandidate>()

        // Worker thread only: the statistics.
        var lastPackets = -1L
        var lastGrowth = 0L
        var speaking = false
        var heard = false

        // The signal bars: the last stats read (all inbound streams), and the level over 2 s windows.
        val quality = SignalQuality()
        var rxLost = 0L
        var rxRecv = 0L
        var rxJitterMs = 0.0
        var rxValid = false
        var wasConnected = false

        // The video: the last stats read, when its packets last grew, since when packets come but no
        // frame is decoded (0 = not now), the frames decoded at the last read (-1 = not reported),
        // frames decoded since the last round, and the packets at the last line for the call log.
        var video: VideoIn? = null
        var videoPacketsAt = 0L
        var stuckSince = 0L
        var lastDecoded = -1L
        var decodedNow = false
        var reportedPackets = -1L
    }

    /** Steps for the call's timeline (the first sound received from each person). Any thread. */
    @Volatile var trace: ((String) -> Unit)? = null

    // Written under lock; read anywhere (volatile), in particular by the callbacks.
    @Volatile private var closed = false
    @Volatile private var pub: PeerConnection? = null
    @Volatile private var pubChannel: DataChannel? = null
    @Volatile private var pubHasVideo = false

    /** Every subscriber; replaced as a whole under lock, so the callbacks read it without the lock. */
    @Volatile private var subs: Map<SubscriberKey, Sub> = emptyMap()
    @Volatile private var playRemote = true

    /**
     * Sessions whose sound is not played ([setSubscriberAudio]); replaced as a whole under lock. Kept
     * across [rebuild]: the call keeps the same sessions, only their subscribers are new.
     */
    @Volatile private var silenced: Set<String> = emptySet()

    // Under lock.
    private var pubRemoteSet = false
    private val pubPending = ArrayList<IceCandidate>()

    /** Blur or a picture behind the user ([setBackground]); on the camera's frames only while one is chosen. */
    val background = CallBackground(appContext)

    // Worker thread only.
    private var capturer: CameraVideoCapturer? = null
    private var captureHelper: SurfaceTextureHelper? = null
    private var capturing = false
    private var captureFormat = Triple(640, 480, 30)
    private var cameraWanted = video
    private var backgroundOn = false
    private var cameraApply: ScheduledFuture<*>? = null
    private var black: ScheduledFuture<*>? = null
    private var blackBuffer: JavaI420Buffer? = null
    private var stats: ScheduledFuture<*>? = null
    private var localSpeaking = false
    private var sentVideo: VideoOut? = null
    private var sendFpsAt = 0L
    private var sendFpsEncoded: Long? = null
    private var reportedEncoded: Long? = -1L

    init {
        initialize(appContext)
        adm = JavaAudioDeviceModule.builder(appContext)
            .setUseHardwareAcousticEchoCanceler(JavaAudioDeviceModule.isBuiltInAcousticEchoCancelerSupported())
            .setUseHardwareNoiseSuppressor(JavaAudioDeviceModule.isBuiltInNoiseSuppressorSupported())
            .setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(message: String?) = microphoneFailed("init")

                override fun onWebRtcAudioRecordStartError(code: JavaAudioDeviceModule.AudioRecordStartErrorCode?, message: String?) =
                    microphoneFailed("start $code")

                override fun onWebRtcAudioRecordError(message: String?) = microphoneFailed("record")
            })
            .setAudioTrackErrorCallback(object : JavaAudioDeviceModule.AudioTrackErrorCallback {
                override fun onWebRtcAudioTrackInitError(message: String?) = playbackFailed("init")

                override fun onWebRtcAudioTrackStartError(code: JavaAudioDeviceModule.AudioTrackStartErrorCode?, message: String?) =
                    playbackFailed("start $code")

                override fun onWebRtcAudioTrackError(message: String?) = playbackFailed("play")
            })
            .createAudioDeviceModule()
        encoders = PeriodicKeyFrameEncoderFactory(DefaultVideoEncoderFactory(eglBase.eglBaseContext, true, false))
        factory = PeerConnectionFactory.builder()
            .setAudioDeviceModule(adm)
            .setVideoEncoderFactory(encoders)
            .setVideoDecoderFactory(DefaultVideoDecoderFactory(eglBase.eglBaseContext))
            .createPeerConnectionFactory()
        audioSource = factory.createAudioSource(MediaConstraints())
        audioTrack = factory.createAudioTrack("talq-audio", audioSource)
        videoSource = factory.createVideoSource(false)
        localVideo = factory.createVideoTrack("talq-video", videoSource)
        localVideo.setEnabled(video)
        if (video) onWorker { applyCamera() }
    }

    private fun microphoneFailed(what: String) {
        Log.w(TAG, "microphone: $what error")
        _audioProblem.value = "The microphone could not be used"
    }

    private fun playbackFailed(what: String) {
        Log.w(TAG, "playback: $what error")
        _audioProblem.value = "The sound could not be played"
    }

    // ---------------------------------------------------------------- publisher

    override suspend fun createPublisherOffer(iceServers: List<IceServer>, rights: PublishRights, video: Boolean): String {
        check(!closed) { "media closed" }
        // Built outside the lock: creating a connection waits for libwebrtc's signaling thread.
        val observer = Observer(key = null)
        val pc = factory.createPeerConnection(rtcConfig(iceServers), observer)
            ?: throw IllegalStateException("no peer connection")
        observer.pc = pc
        val old: PeerConnection?
        val oldChannel: DataChannel?
        synchronized(lock) {
            if (closed) {
                onWorker { runCatching { pc.dispose() } }
                throw IllegalStateException("media closed")
            }
            old = pub
            oldChannel = pubChannel
            _publisher.value = MediaConnection.New
            pub = pc
            pubChannel = null
            pubHasVideo = rights.video
            pubRemoteSet = false
            pubPending.clear()
        }
        retire(old, oldChannel, delayMs = 0)
        val streams = listOf(STREAM_ID)
        if (rights.audio) {
            pc.addTransceiver(audioTrack, RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, streams))
        }
        if (rights.video) {
            val videoTransceiver = pc.addTransceiver(
                localVideo,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, streams),
            )
            preferVideoCodecs(videoTransceiver)
        }
        val channel = pc.createDataChannel("status", DataChannel.Init())
        synchronized(lock) { if (pub === pc) pubChannel = channel }
        val offer = pc.awaitCreate(offer = true)
        pc.awaitSetLocal(offer)
        return offer.description
    }

    override suspend fun setPublisherAnswer(sdp: String) {
        val pc = pub ?: return
        pc.awaitSetRemote(SessionDescription(SessionDescription.Type.ANSWER, sdp))
        val pending = synchronized(lock) {
            if (pub !== pc) return
            pubRemoteSet = true
            pubPending.toList().also { pubPending.clear() }
        }
        pending.forEach { pc.addIceCandidate(it) }
    }

    override suspend fun restartPublisher(): String? {
        check(!closed) { "media closed" }
        val pc = synchronized(lock) {
            val p = pub ?: return null
            if (!pubRemoteSet) return null
            // The restart's remote candidates wait for its answer (their credentials are new).
            pubRemoteSet = false
            pubPending.clear()
            p
        }
        val offer = pc.awaitCreate(offer = true, iceRestart = true)
        pc.awaitSetLocal(offer)
        return offer.description
    }

    override fun closePublisher() {
        val old: PeerConnection?
        val oldChannel: DataChannel?
        synchronized(lock) {
            old = pub
            oldChannel = pubChannel
            pub = null
            pubChannel = null
            pubHasVideo = false
            pubRemoteSet = false
            pubPending.clear()
            _publisher.value = MediaConnection.New
        }
        runCatching { audioTrack.setEnabled(false) }
        onWorker {
            stopBlack()
            localSpeaking = false
            sentVideo = null
            resetSendFps()
        }
        retire(old, oldChannel, delayMs = 0)
    }

    // ---------------------------------------------------------------- subscriber

    override suspend fun answerSubscriber(key: SubscriberKey, offerSdp: String, iceServers: List<IceServer>): String {
        check(!closed) { "media closed" }
        val observer = Observer(key)
        val pc = factory.createPeerConnection(rtcConfig(iceServers), observer)
            ?: throw IllegalStateException("no peer connection")
        observer.pc = pc
        val sub = Sub(key, pc)
        val old: Sub?
        synchronized(lock) {
            if (closed) {
                onWorker { runCatching { pc.dispose() } }
                throw IllegalStateException("media closed")
            }
            old = subs[key]
            subs = subs + (key to sub)
            _remoteVideos.update { it - key }
            _subscribers.update { it + (key to MediaConnection.New) }
        }
        // Later than a publisher: the call screen first lets go of the old video track.
        old?.let { retire(it.pc, it.channel, delayMs = DISPOSE_DELAY_MS) }
        pc.awaitSetRemote(SessionDescription(SessionDescription.Type.OFFER, offerSdp))
        val pending = synchronized(lock) {
            if (subs[key] !== sub) emptyList() else {
                sub.remoteSet = true
                sub.pending.toList().also { sub.pending.clear() }
            }
        }
        pending.forEach { pc.addIceCandidate(it) }
        val answer = pc.awaitCreate(offer = false)
        pc.awaitSetLocal(answer)
        return answer.description
    }

    override fun setSubscriberAudio(sid: String, enabled: Boolean) {
        synchronized(lock) { silenced = if (enabled) silenced - sid else silenced + sid }
        for (s in subs.values) if (s.key.sid == sid) applyRemoteAudio(s)
        // A track arriving meanwhile (onTrack) may have read the old set: the worker applies it again
        // after both. Each change and each new track ends with such a pass, and the worker runs them
        // in order, so the last call on a track always reads the final state.
        onWorker { for (s in subs.values) if (s.key.sid == sid) applyRemoteAudio(s) }
    }

    /** [s]'s sound plays unless the call is on hold or it is a session the call silenced. */
    private fun applyRemoteAudio(s: Sub) {
        runCatching { s.audio?.setEnabled(playRemote && s.key.sid !in silenced) }
    }

    override fun closeSubscriber(key: SubscriberKey) {
        val old = synchronized(lock) {
            val s = subs[key] ?: return
            subs = subs - key
            _remoteVideos.update { it - key }
            _subscribers.update { it - key }
            s
        }
        runCatching { old.audio?.setEnabled(false) }
        retire(old.pc, old.channel, delayMs = DISPOSE_DELAY_MS)
    }

    override fun addRemoteCandidate(key: SubscriberKey?, candidate: String, sdpMid: String?, sdpMLineIndex: Int) {
        val ice = IceCandidate(sdpMid ?: "", sdpMLineIndex, candidate)
        // Decided under the lock, added after it (adding waits for libwebrtc's thread).
        val target: PeerConnection? = synchronized(lock) {
            if (key == null) {
                val pc = pub
                when {
                    pc == null -> null
                    pubRemoteSet -> pc
                    else -> {
                        pubPending += ice
                        null
                    }
                }
            } else {
                val s = subs[key]
                when {
                    s == null -> null
                    s.remoteSet -> s.pc
                    else -> {
                        if (s.pending.size < MAX_PENDING) s.pending += ice
                        null
                    }
                }
            }
        }
        target?.addIceCandidate(ice)
    }

    // ---------------------------------------------------------------- our screen
    //
    // A second, send-only connection with one video track from ScreenCapturerAndroid (MediaProjection); no sound.
    // CallSession signals it with roomType "screen". The capture needs the user's consent ([screenConsent], one use:
    // Android hands out a fresh projection per consent) and, from Android 14, a foreground service of type
    // mediaProjection already running (TalqCallService). The size follows the screen when the phone turns.

    /** The user's consent to capture the screen (the MediaProjection result), set by the app just before sharing. */
    @Volatile var screenConsent: Intent? = null

    private val _screenPub = MutableStateFlow(MediaConnection.New)
    override val screenPublisher: StateFlow<MediaConnection> = _screenPub.asStateFlow()

    @Volatile private var screenPc: PeerConnection? = null
    private var screenRemoteSet = false            // under lock
    private val screenPending = ArrayList<IceCandidate>()   // under lock
    @Volatile private var screenCapturer: ScreenCapturerAndroid? = null
    private var screenParts: ScreenParts? = null   // under lock

    private class ScreenParts(
        val source: VideoSource,
        val track: VideoTrack,
        val helper: SurfaceTextureHelper,
        val capturer: ScreenCapturerAndroid,
        val listener: DisplayManager.DisplayListener,
    )

    override suspend fun createScreenOffer(iceServers: List<IceServer>): String {
        check(!closed) { "media closed" }
        val consent = screenConsent ?: throw IllegalStateException("no consent to capture the screen")
        screenConsent = null
        closeScreen()
        val source = factory.createVideoSource(true)
        val track = factory.createVideoTrack("talq-screen", source)
        val helper = SurfaceTextureHelper.create("talq-screen", eglBase.eglBaseContext) ?: run {
            onWorker {
                runCatching { track.dispose() }
                runCatching { source.dispose() }
            }
            throw IllegalStateException("no capture surface")
        }
        lateinit var capturer: ScreenCapturerAndroid
        capturer = ScreenCapturerAndroid(consent, object : MediaProjection.Callback() {
            // The system's own "Stop sharing" (or another app took the projection): the share ends.
            override fun onStop() {
                if (screenCapturer === capturer) _screenPub.value = MediaConnection.Failed
            }
        })
        // Anything that fails from here on takes the capture down with it: never a screen captured for nobody.
        var listener: DisplayManager.DisplayListener? = null
        var pcMade: PeerConnection? = null
        try {
            var size = screenSize()
            capturer.initialize(helper, appContext, source.capturerObserver)
            capturer.startCapture(size.first, size.second, SCREEN_FPS)
            // The phone turned (or the window changed): capture the new shape, never a squeezed one.
            listener = object : DisplayManager.DisplayListener {
                override fun onDisplayChanged(displayId: Int) {
                    if (screenCapturer !== capturer) return
                    val now = screenSize()
                    if (now != size) {
                        size = now
                        runCatching { capturer.changeCaptureFormat(now.first, now.second, SCREEN_FPS) }
                    }
                }
                override fun onDisplayAdded(displayId: Int) {}
                override fun onDisplayRemoved(displayId: Int) {}
            }
            appContext.getSystemService(DisplayManager::class.java)?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
            val observer = ScreenObserver()
            val pc = factory.createPeerConnection(rtcConfig(iceServers), observer)
                ?: throw IllegalStateException("no peer connection")
            pcMade = pc
            observer.pc = pc
            synchronized(lock) {
                screenPc = pc
                screenRemoteSet = false
                screenPending.clear()
                screenParts = ScreenParts(source, track, helper, capturer, listener)
                screenCapturer = capturer
                _screenPub.value = MediaConnection.New
            }
            val transceiver = pc.addTransceiver(
                track,
                RtpTransceiver.RtpTransceiverInit(RtpTransceiver.RtpTransceiverDirection.SEND_ONLY, listOf(SCREEN_STREAM_ID)),
            )
            preferVideoCodecs(transceiver)
            // Text must stay readable: lower the frame rate before the resolution when the path is thin.
            runCatching {
                val sender = transceiver.sender
                val params = sender.parameters
                params.degradationPreference = RtpParameters.DegradationPreference.MAINTAIN_RESOLUTION
                sender.parameters = params
            }
            val offer = pc.awaitCreate(offer = true)
            pc.awaitSetLocal(offer)
            return offer.description
        } catch (e: Throwable) {
            val registered = synchronized(lock) { screenCapturer === capturer }
            if (registered) closeScreen()
            else disposeScreen(pcMade, ScreenParts(source, track, helper, capturer, listener ?: NO_DISPLAY_LISTENER))
            throw e
        }
    }

    override suspend fun setScreenAnswer(sdp: String) {
        val pc = screenPc ?: return
        pc.awaitSetRemote(SessionDescription(SessionDescription.Type.ANSWER, sdp))
        val pending = synchronized(lock) {
            if (screenPc !== pc) return
            screenRemoteSet = true
            screenPending.toList().also { screenPending.clear() }
        }
        pending.forEach { pc.addIceCandidate(it) }
    }

    override fun addScreenCandidate(candidate: String, sdpMid: String?, sdpMLineIndex: Int) {
        val ice = IceCandidate(sdpMid ?: "", sdpMLineIndex, candidate)
        val target = synchronized(lock) {
            val pc = screenPc
            when {
                pc == null -> null
                screenRemoteSet -> pc
                else -> {
                    if (screenPending.size < MAX_PENDING) screenPending += ice
                    null
                }
            }
        }
        target?.addIceCandidate(ice)
    }

    override fun closeScreen() {
        val pc: PeerConnection?
        val parts: ScreenParts?
        synchronized(lock) {
            pc = screenPc
            parts = screenParts
            screenPc = null
            screenParts = null
            screenCapturer = null
            screenRemoteSet = false
            screenPending.clear()
            _screenPub.value = MediaConnection.New
        }
        disposeScreen(pc, parts)
    }

    /** The connection first (it holds the track), then the capture and what it drew on; on our own thread. */
    private fun disposeScreen(pc: PeerConnection?, parts: ScreenParts?) {
        if (pc == null && parts == null) return
        parts?.let { appContext.getSystemService(DisplayManager::class.java)?.unregisterDisplayListener(it.listener) }
        onWorker {
            runCatching { pc?.dispose() }
            parts?.let {
                runCatching { it.capturer.stopCapture() }
                runCatching { it.capturer.dispose() }
                runCatching { it.track.dispose() }
                runCatching { it.source.dispose() }
                runCatching { it.helper.dispose() }
            }
        }
    }

    /** The screen's size in pixels, the long side at most [SCREEN_LONG_EDGE], both even (encoders need that). */
    private fun screenSize(): Pair<Int, Int> {
        val m = appContext.resources.displayMetrics
        var w = m.widthPixels
        var h = m.heightPixels
        val long = maxOf(w, h)
        if (long > SCREEN_LONG_EDGE) {
            w = w * SCREEN_LONG_EDGE / long
            h = h * SCREEN_LONG_EDGE / long
        }
        return (w and 1.inv()) to (h and 1.inv())
    }

    private inner class ScreenObserver : PeerConnection.Observer {
        @Volatile var pc: PeerConnection? = null

        private fun current(): Boolean = pc != null && pc === screenPc

        override fun onIceCandidate(candidate: IceCandidate) {
            if (!current()) return
            candidates.trySend(LocalCandidate.Candidate(null, candidate.sdp, candidate.sdpMid, candidate.sdpMLineIndex, StreamKind.Screen))
        }

        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState) {
            if (newState == PeerConnection.IceGatheringState.COMPLETE && current()) candidates.trySend(LocalCandidate.End(null, StreamKind.Screen))
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            if (newState == PeerConnection.PeerConnectionState.CLOSED || !current()) return
            Log.i(TAG, "sharing the screen: $newState")
            _screenPub.value = when (newState) {
                PeerConnection.PeerConnectionState.NEW -> MediaConnection.New
                PeerConnection.PeerConnectionState.CONNECTING -> MediaConnection.Connecting
                PeerConnection.PeerConnectionState.CONNECTED -> MediaConnection.Connected
                PeerConnection.PeerConnectionState.DISCONNECTED -> MediaConnection.Connecting
                else -> MediaConnection.Failed
            }
        }

        override fun onSignalingChange(newState: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        override fun onDataChannel(dataChannel: DataChannel) {}
        override fun onRenegotiationNeeded() {}
    }

    // ---------------------------------------------------------------- local media

    override fun setLocalAudio(enabled: Boolean) {
        audioTrack.setEnabled(enabled)
    }

    /** Plays (true) or silences (false) what everyone else sends, e.g. while on hold. */
    fun setRemoteAudio(enabled: Boolean) {
        playRemote = enabled
        // Back from hold, a silenced session stays silent.
        for (s in subs.values) applyRemoteAudio(s)
        // Once more on the worker, after any pass queued there (onTrack, setSubscriberAudio) that may
        // have read the old playRemote: the last pass on each track then reads the final state.
        onWorker { for (s in subs.values) applyRemoteAudio(s) }
    }

    /** Coalesced: only the last state 250 ms after the last switch reaches the camera. */
    override fun setLocalVideo(enabled: Boolean) {
        onWorker {
            cameraWanted = enabled
            cameraApply?.cancel(false)
            cameraApply = worker.schedule({ applyCamera() }, CAMERA_COALESCE_MS, TimeUnit.MILLISECONDS)
        }
    }

    /** "TalQ Android" and the version, on the status channel: TalQ for desktop shows it beside the name. */
    private fun sendHello() {
        val channel = pubChannel ?: return
        if (channel.state() != DataChannel.State.OPEN) return
        val bytes = clientHelloStatus(BuildConfig.VERSION_NAME).encodeToByteArray()
        channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }

    override fun sendStatus(type: String) {
        val channel = pubChannel ?: return
        if (channel.state() != DataChannel.State.OPEN) return
        val bytes = "{\"type\":\"$type\"}".encodeToByteArray()
        channel.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
    }

    /** Front to back camera and back (the opposite-facing one, not just the next one listed). */
    fun switchCamera() {
        onWorker {
            val c = capturer ?: return@onWorker
            val handler = object : CameraVideoCapturer.CameraSwitchHandler {
                override fun onCameraSwitchDone(isFrontCamera: Boolean) {
                    _frontCamera.value = isFrontCamera
                }

                override fun onCameraSwitchError(errorDescription: String?) {
                    Log.w(TAG, "switching the camera failed")
                }
            }
            val enumerator = Camera2Enumerator(appContext)
            val other = enumerator.deviceNames.firstOrNull { enumerator.isFrontFacing(it) != _frontCamera.value }
            if (other != null) c.switchCamera(handler, other) else c.switchCamera(handler)
        }
    }

    /** Off, Blur or a picture behind the user, live: from the next camera frame on, for others and the preview. */
    fun setBackground(choice: CallBackgroundChoice) {
        background.choose(choice)
        onWorker { applyBackground() }
    }

    /**
     * Worker thread. The background goes on the camera's frames while the camera is on and one is chosen (never on
     * the black frames of a camera that is off). Meanwhile the frames are kept at most 640 x 480 pixels (scaled, never
     * cut): the background is drawn on the CPU, and this keeps it at the camera's frame rate on a mid-range phone.
     */
    private fun applyBackground() {
        val on = cameraWanted && background.active
        if (on == backgroundOn) return
        backgroundOn = on
        videoSource.setVideoProcessor(if (on) background else null)
        val pixels: Int? = if (on) BACKGROUND_MAX_PIXELS else null
        videoSource.adaptOutputFormat(VideoSource.AspectRatio.UNDEFINED, pixels, VideoSource.AspectRatio.UNDEFINED, pixels, null)
    }

    /** Worker thread. Starts or stops the camera to match [cameraWanted]. */
    private fun applyCamera() {
        if (worker.isShutdown) return
        applyBackground()
        if (cameraWanted) {
            stopBlack()
            localVideo.setEnabled(true)
            // The first camera frame goes out as a key frame: the encoder has just seen black frames.
            encoders.keyFrameOnCamera()
            startCamera()
        } else {
            _cameraFailed.value = false
            localVideo.setEnabled(false)
            stopCamera()
            startBlack()
        }
    }

    private fun startCamera() {
        if (capturing) return
        try {
            if (capturer == null) {
                val enumerator = Camera2Enumerator(appContext)
                val names = enumerator.deviceNames
                val name = names.firstOrNull { enumerator.isFrontFacing(it) } ?: names.firstOrNull() ?: run {
                    Log.w(TAG, "no camera")
                    _cameraFailed.value = true
                    return
                }
                _frontCamera.value = enumerator.isFrontFacing(name)
                captureFormat = pickFormat(enumerator.getSupportedFormats(name))
                val helper = SurfaceTextureHelper.create("talq-camera", eglBase.eglBaseContext) ?: run {
                    Log.w(TAG, "no camera surface")
                    _cameraFailed.value = true
                    return
                }
                val c = enumerator.createCapturer(name, CameraEvents())
                c.initialize(helper, appContext, videoSource.capturerObserver)
                capturer = c
                captureHelper = helper
            }
            val (w, h, fps) = captureFormat
            capturer?.startCapture(w, h, fps)
            capturing = true
            _cameraFailed.value = false
        } catch (e: Exception) {
            Log.w(TAG, "the camera did not start (${e::class.simpleName})")
            _cameraFailed.value = true
        }
    }

    private fun stopCamera() {
        if (!capturing) return
        capturing = false
        try {
            capturer?.stopCapture()
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            Log.w(TAG, "the camera did not stop (${e::class.simpleName})")
        }
    }

    /** 1280x720 at 30 fps where the camera has it, else 640x480 at 30, else its first format. */
    private fun pickFormat(formats: List<org.webrtc.CameraEnumerationAndroid.CaptureFormat>?): Triple<Int, Int, Int> {
        if (formats.isNullOrEmpty()) return Triple(640, 480, 30)
        for ((w, h) in listOf(1280 to 720, 640 to 480)) {
            if (formats.any { it.width == w && it.height == h && it.framerate.max >= 30_000 }) return Triple(w, h, 30)
        }
        val f = formats.first()
        return Triple(f.width, f.height, (f.framerate.max / 1000).coerceIn(15, 30))
    }

    /** Worker thread. Black 640x480 frames at 10 fps for 5 s, then nothing. */
    private fun startBlack() {
        stopBlack()
        val buffer = blackBuffer ?: JavaI420Buffer.allocate(640, 480).also { b ->
            fill(b.dataY, 16)
            fill(b.dataU, 128)
            fill(b.dataV, 128)
            blackBuffer = b
        }
        val until = SystemClock.elapsedRealtime() + BLACK_GRACE_MS
        val observer = videoSource.capturerObserver
        black = worker.scheduleWithFixedDelay({
            if (SystemClock.elapsedRealtime() > until) {
                black?.cancel(false)
                return@scheduleWithFixedDelay
            }
            buffer.retain()
            val frame = VideoFrame(buffer, 0, System.nanoTime())
            observer.onFrameCaptured(frame)
            frame.release()
        }, 0, 100, TimeUnit.MILLISECONDS)
    }

    private fun stopBlack() {
        black?.cancel(false)
        black = null
    }

    private fun fill(b: ByteBuffer, value: Int) {
        val v = value.toByte()
        for (i in 0 until b.capacity()) b.put(i, v)
    }

    // ---------------------------------------------------------------- statistics

    /**
     * Worker thread. Every 500 ms once a connection is up: for each camera subscriber, did audio
     * packets come in, and is that person speaking (received level above 0.20)? And for our own
     * microphone, while it is on: are we speaking (level above 0.05)? Speaking changes go out as
     * status messages, as TalQ for desktop sends and reads them.
     */
    private fun startStats() {
        if (stats != null) return
        stats = worker.scheduleWithFixedDelay({
            for (s in subs.values) {
                if (s.key.kind != StreamKind.Camera) continue
                s.pc.getStats { report ->
                    var packets = 0L
                    var level = 0.0
                    var lost = 0L
                    var received = 0L
                    var jitter = 0.0
                    var video: VideoIn? = null
                    for (st in report.statsMap.values) {
                        if (st.type != "inbound-rtp") continue
                        if (st.members["kind"] == "video") {
                            val v = VideoIn(st.members)
                            if (v.packets > (video?.packets ?: -1L)) video = v
                        }
                        val got = (st.members["packetsReceived"] as? Number)?.toLong() ?: 0L
                        received += got
                        lost += (st.members["packetsLost"] as? Number)?.toLong() ?: 0L
                        jitter = maxOf(jitter, (st.members["jitter"] as? Number)?.toDouble() ?: 0.0)
                        if (st.members["kind"] == "audio") {
                            packets += got
                            level = maxOf(level, (st.members["audioLevel"] as? Number)?.toDouble() ?: 0.0)
                        }
                    }
                    onWorker {
                        subStats(s, packets, level)
                        s.rxLost = lost
                        s.rxRecv = received
                        s.rxJitterMs = jitter * 1000.0
                        s.rxValid = true
                        videoStats(s, video)
                    }
                }
            }
            val p = pub
            if (p != null) {
                p.getStats { report ->
                    var level = 0.0
                    var pairId: String? = null
                    var video: VideoOut? = null
                    for (st in report.statsMap.values) {
                        if (st.type == "outbound-rtp" && st.members["kind"] == "video") {
                            val v = VideoOut(st.members)
                            if ((v.encoded ?: 0L) >= (video?.encoded ?: 0L)) video = v
                        }
                        if (st.type == "media-source" && st.members["kind"] == "audio") {
                            level = maxOf(level, (st.members["audioLevel"] as? Number)?.toDouble() ?: 0.0)
                        }
                        if (st.type == "transport") (st.members["selectedCandidatePairId"] as? String)?.let { pairId = it }
                    }
                    val local = (pairId?.let { report.statsMap[it] }?.members?.get("localCandidateId") as? String)?.let { report.statsMap[it] }
                    val net = transportOfCandidate(local?.members?.get("networkAdapterType") as? String, local?.members?.get("networkType") as? String)
                    onWorker {
                        if (pub !== p) return@onWorker
                        ownStats(level)
                        sentVideo = video
                        updateSendFps(video)
                        if (net != _mediaNetwork.value) {
                            Log.i(TAG, "media network: ${net ?: "unknown"}")
                            _mediaNetwork.value = net
                        }
                    }
                }
            } else {
                sentVideo = null
                resetSendFps()
            }
            refreshAudioArrives()
            if (++statsRounds % 4 == 0) refreshSignalQuality()
            refreshVideo(report = statsRounds % VIDEO_REPORT_ROUNDS == 0)
        }, STATS_MS, STATS_MS, TimeUnit.MILLISECONDS)
    }

    /** Worker thread. */
    private fun subStats(s: Sub, packets: Long, level: Double) {
        if (subs[s.key] !== s) return
        val sid = s.key.sid
        if (_audioLevels.value[sid] != level.toFloat()) _audioLevels.value = _audioLevels.value + (sid to level.toFloat())
        val now = SystemClock.elapsedRealtime()
        if (s.lastPackets < 0 || packets > s.lastPackets) s.lastGrowth = now
        s.lastPackets = packets
        if (!s.heard && packets > 0) {
            s.heard = true
            trace?.invoke("first sound received (${subs.size} receiving)")
        }
        val speaking = level > REMOTE_SPEAKING_LEVEL
        if (speaking != s.speaking) {
            s.speaking = speaking
            statusIn.trySend(RemoteStatus(s.key.sid, if (speaking) "speaking" else "stoppedSpeaking"))
        }
    }

    /**
     * Worker thread. [v]: [s]'s received video this round. Its picture is frozen (see [refreshVideo])
     * once video packets have kept coming for over [VIDEO_FROZEN_MS] without a frame decoded: counted
     * from the first packets that brought none, so video that comes back after a pause (a camera
     * switched on again) starts from zero. Unreported decoded frames are never taken for none.
     */
    private fun videoStats(s: Sub, v: VideoIn?) {
        if (subs[s.key] !== s || v == null) return
        val now = SystemClock.elapsedRealtime()
        val packetsGrew = v.packets > (s.video?.packets ?: 0L)
        if (packetsGrew) s.videoPacketsAt = now
        s.video = v
        val decoded = v.decoded
        val decodedGrew = decoded != null && s.lastDecoded >= 0 && decoded > s.lastDecoded
        if (decodedGrew) s.decodedNow = true
        s.stuckSince = when {
            decoded == null || decodedGrew || s.lastDecoded < 0 -> 0L
            !packetsGrew -> if (now - s.videoPacketsAt > VIDEO_PACKETS_RECENT_MS) 0L else s.stuckSince
            s.stuckSince == 0L -> now
            else -> s.stuckSince
        }
        s.lastDecoded = decoded ?: -1L
    }

    /**
     * Worker thread, every round: which camera subscribers decoded frames, and whose picture froze;
     * with [report] (every 10 s) also the lines for the call log, for video that moved since the last.
     * Read one round late, as the signal bars.
     */
    private fun refreshVideo(report: Boolean) {
        val now = SystemClock.elapsedRealtime()
        val received = HashMap<SubscriberKey, String>()
        val decoding = HashSet<SubscriberKey>()
        val frozen = HashSet<SubscriberKey>()
        for (s in subs.values) {
            if (s.key.kind != StreamKind.Camera) continue
            val v = s.video ?: continue
            if (s.decodedNow) decoding += s.key
            s.decodedNow = false
            if (s.stuckSince != 0L && now - s.stuckSince > VIDEO_FROZEN_MS && now - s.videoPacketsAt <= VIDEO_PACKETS_RECENT_MS) {
                frozen += s.key
            }
            // By packets, not frames: a picture that froze still gets its line.
            if (report && v.packets != s.reportedPackets) {
                s.reportedPackets = v.packets
                received[s.key] = v.line()
            }
        }
        var sent: String? = null
        val out = sentVideo
        if (report && out != null && out.encoded != reportedEncoded) {
            reportedEncoded = out.encoded
            sent = out.line()
        }
        if (sent != null || received.isNotEmpty() || decoding.isNotEmpty() || frozen.isNotEmpty()) {
            _receivedVideo.tryEmit(ReceivedVideo(sent, received, decoding, frozen))
        }
    }

    /** Worker thread. */
    private fun ownStats(level: Double) {
        _ownLevel.value = if (audioTrack.enabled()) level.toFloat() else 0f
        val speaking = audioTrack.enabled() && level > OWN_SPEAKING_LEVEL
        if (speaking == localSpeaking) return
        localSpeaking = speaking
        sendStatus(if (speaking) "speaking" else "stoppedSpeaking")
    }

    /**
     * Worker thread. Audio "arrives" unless connected camera subscribers all went quiet for 5 s. A
     * silenced session is left out: its packets are not heard, and must not hide that nothing comes
     * from anyone who is.
     */
    private fun refreshAudioArrives() {
        val now = SystemClock.elapsedRealtime()
        val connected = subs.values.filter {
            it.key.kind == StreamKind.Camera && it.key.sid !in silenced && _subscribers.value[it.key] == MediaConnection.Connected
        }
        _audioArrives.value = connected.isEmpty() || connected.any { it.lastPackets < 0 || now - it.lastGrowth < AUDIO_SILENCE_MS }
        // For the call: per subscriber, silenced ones too (their packets still come, only unplayed).
        val measured = subs.values.filter {
            it.key.kind == StreamKind.Camera && it.lastPackets >= 0 && _subscribers.value[it.key] == MediaConnection.Connected
        }
        // Every round, also an empty one: the call stamps when microphones came on and cameras connected.
        val (recent, quiet) = measured.partition { now - it.lastGrowth < AUDIO_SILENCE_MS }
        _receivedSound.tryEmit(ReceivedSound(
            heard = recent.filter { it.lastPackets > 0 }.mapTo(HashSet()) { it.key },
            silent = quiet.mapTo(HashSet()) { it.key },
        ))
    }

    private fun stopStats() {
        stats?.cancel(false)
        stats = null
        _audioArrives.value = true
        _mediaNetwork.value = null
        resetSendFps()
        _signalQuality.value = emptyMap()
        _audioLevels.value = emptyMap()
        _ownLevel.value = 0f
        sentVideo = null
    }

    /** Worker thread. Publish at most every two seconds, using encoded-frame growth if the stats have no rate. */
    private fun updateSendFps(video: VideoOut?) {
        if (video == null) {
            resetSendFps()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (sendFpsAt == 0L) {
            sendFpsAt = now
            sendFpsEncoded = video.encoded
            return
        }
        val elapsed = now - sendFpsAt
        if (elapsed < 2_000L) return
        val encoded = video.encoded
        val previous = sendFpsEncoded
        val rate = video.fps ?: if (encoded != null && previous != null && encoded >= previous && elapsed > 0) {
            (encoded - previous) * 1_000.0 / elapsed
        } else null
        _sendFps.value = rate?.takeIf { it.isFinite() && it > 0.0 }?.roundToInt()?.takeIf { it > 0 }
        sendFpsAt = now
        sendFpsEncoded = encoded
    }

    private fun resetSendFps() {
        _sendFps.value = null
        sendFpsAt = 0L
        sendFpsEncoded = null
    }

    /** Worker thread, every 2 s: each camera subscriber's window, read one round late (as desktop). */
    private fun refreshSignalQuality() {
        val levels = HashMap<String, Int>()
        for (s in subs.values) {
            if (s.key.kind != StreamKind.Camera) continue
            val connected = _subscribers.value[s.key] == MediaConnection.Connected
            if (connected) s.wasConnected = true
            if (!s.wasConnected) continue
            if (!connected) s.rxValid = false
            levels[s.key.sid] = s.quality.onTick(connected, s.rxValid, s.rxLost, s.rxRecv, s.rxJitterMs)
        }
        if (levels != _signalQuality.value) _signalQuality.value = levels
    }

    /** A local ICE candidate's network ("networkAdapterType" first, then the older "networkType"). */
    private fun transportOfCandidate(adapter: String?, type: String?): NetTransport? {
        val kind = adapter?.takeIf { it.isNotEmpty() && it != "unknown" } ?: type
        return when {
            kind == null -> null
            kind == "wifi" -> NetTransport.Wifi
            kind.startsWith("cellular") -> NetTransport.Mobile
            kind == "ethernet" -> NetTransport.Ethernet
            else -> null
        }
    }

    // ---------------------------------------------------------------- rebuild and close

    override fun rebuild() {
        closeScreen()
        val oldPub: PeerConnection?
        val oldChannel: DataChannel?
        val oldSubs: Collection<Sub>
        synchronized(lock) {
            _remoteVideos.value = emptyMap()
            oldPub = pub
            oldChannel = pubChannel
            oldSubs = subs.values
            pub = null
            subs = emptyMap()
            pubChannel = null
            pubPending.clear()
            _publisher.value = MediaConnection.New
            _subscribers.value = emptyMap()
        }
        retire(oldPub, oldChannel, delayMs = 0)
        for (s in oldSubs) {
            runCatching { s.audio?.setEnabled(false) }
            retire(s.pc, s.channel, delayMs = DISPOSE_DELAY_MS)
        }
    }

    override fun close() {
        if (!closed) closeScreen()
        val oldPub: PeerConnection?
        val oldChannel: DataChannel?
        val oldSubs: Collection<Sub>
        synchronized(lock) {
            if (closed) return
            closed = true
            _remoteVideos.value = emptyMap()
            oldPub = pub
            oldChannel = pubChannel
            oldSubs = subs.values
            pub = null
            subs = emptyMap()
            pubChannel = null
        }
        candidates.close()
        statusIn.close()
        for (s in oldSubs) runCatching { s.audio?.setEnabled(false) }
        // Silent and dark at once; the objects themselves go a moment later.
        runCatching { audioTrack.setEnabled(false) }
        setRemoteAudio(false)
        onWorker {
            cameraWanted = false
            stopBlack()
            stopCamera()
        }
        val done = try {
            // A moment later: the call screen first lets go of the video tracks it shows.
            worker.schedule({
                cameraApply?.cancel(false)
                stopStats()
                stopBlack()
                runCatching { oldChannel?.dispose() }
                runCatching { oldPub?.dispose() }
                for (s in oldSubs) {
                    runCatching { s.channel?.dispose() }
                    runCatching { s.pc.dispose() }
                    s.audio = null
                }
                stopCamera()
                // The camera stops on its own thread: wait for that before its thread goes.
                captureHelper?.let { h ->
                    val stopped = CountDownLatch(1)
                    if (h.handler.post { stopped.countDown() }) stopped.await(CAMERA_STOP_WAIT_MS, TimeUnit.MILLISECONDS)
                }
                runCatching { capturer?.dispose() }
                runCatching { background.release() }
                runCatching { captureHelper?.dispose() }
                runCatching { audioTrack.dispose() }
                runCatching { localVideo.dispose() }
                runCatching { audioSource.dispose() }
                runCatching { videoSource.dispose() }
                runCatching { blackBuffer?.release() }
                runCatching { factory.dispose() }
                runCatching { adm.release() }
            }, DISPOSE_DELAY_MS, TimeUnit.MILLISECONDS)
        } catch (e: RejectedExecutionException) {
            null
        }
        try {
            done?.get(CLOSE_WAIT_S, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "closing the media took too long (${e::class.simpleName})")
        }
        worker.shutdown()
        _publisher.value = MediaConnection.New
        _subscribers.value = emptyMap()
    }

    /** Runs [block] on the worker thread; after [close] (a late tap, a late callback) it is dropped. */
    private fun onWorker(block: () -> Unit) {
        try {
            worker.execute(block)
        } catch (e: RejectedExecutionException) {
            // Closed already.
        }
    }

    /** Disposes [pc] (and its data channel) on the worker thread, never inside its own callbacks. */
    private fun retire(pc: PeerConnection?, channel: DataChannel?, delayMs: Long) {
        if (pc == null) return
        try {
            worker.schedule({
                if (pc === pub || subs.values.any { it.pc === pc }) return@schedule
                runCatching { channel?.dispose() }
                runCatching { pc.dispose() }
            }, delayMs, TimeUnit.MILLISECONDS)
        } catch (e: RejectedExecutionException) {
            // Closed already: close() disposes what was current.
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun rtcConfig(iceServers: List<IceServer>): PeerConnection.RTCConfiguration {
        val servers = iceServers.map { s ->
            PeerConnection.IceServer.builder(s.urls).apply {
                if (s.username.isNotEmpty()) setUsername(s.username)
                if (s.credential.isNotEmpty()) setPassword(s.credential)
            }.createIceServer()
        }
        return PeerConnection.RTCConfiguration(servers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            bundlePolicy = PeerConnection.BundlePolicy.MAXBUNDLE
            rtcpMuxPolicy = PeerConnection.RtcpMuxPolicy.REQUIRE
            // ICE over TCP is off on the media server; TURN over TCP/TLS is not affected.
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.DISABLED
            iceTransportsType = PeerConnection.IceTransportsType.ALL
            // Gathering ends once, so endOfCandidates can be sent.
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            keyType = PeerConnection.KeyType.ECDSA
        }
    }

    /** H264 Constrained Baseline (42e01f first), then VP8; other codecs are not offered. */
    private fun preferVideoCodecs(transceiver: RtpTransceiver) {
        val codecs = factory.getRtpSenderCapabilities(MediaStreamTrack.MediaType.MEDIA_TYPE_VIDEO)?.codecs ?: return
        val h264 = codecs.filter { c ->
            c.name.equals("H264", ignoreCase = true) &&
                c.parameters["packetization-mode"] == "1" &&
                c.parameters["profile-level-id"]?.lowercase()?.startsWith("42e0") == true
        }.sortedByDescending { it.parameters["profile-level-id"].equals("42e01f", ignoreCase = true) }
        val vp8 = codecs.filter { it.name.equals("VP8", ignoreCase = true) }
        if (h264.isEmpty() && vp8.isEmpty()) return
        val helpers = codecs.filter { it.name.uppercase() in setOf("RTX", "RED", "ULPFEC") }
        val result = transceiver.setCodecPreferences(h264 + vp8 + helpers)
        if (result.isError) Log.w(TAG, "the video codec order was refused")
        Log.i(TAG, "video codecs offered: h264=${h264.size} vp8=${vp8.size}")
    }

    /**
     * Callbacks on libwebrtc's signaling thread: they read volatile fields only, never [lock].
     * [key] null = the publisher.
     */
    private inner class Observer(private val key: SubscriberKey?) : PeerConnection.Observer {
        @Volatile var pc: PeerConnection? = null

        private fun sub(): Sub? {
            val p = pc ?: return null
            val k = key ?: return null
            return subs[k]?.takeIf { it.pc === p }
        }

        private fun current(): Boolean {
            val p = pc ?: return false
            return if (key == null) pub === p else sub() != null
        }

        private val kind: StreamKind get() = key?.kind ?: StreamKind.Camera

        override fun onIceCandidate(candidate: IceCandidate) {
            if (!current()) return
            candidates.trySend(LocalCandidate.Candidate(key?.sid, candidate.sdp, candidate.sdpMid, candidate.sdpMLineIndex, kind))
        }

        override fun onIceGatheringChange(newState: PeerConnection.IceGatheringState) {
            if (newState == PeerConnection.IceGatheringState.COMPLETE && current()) {
                candidates.trySend(LocalCandidate.End(key?.sid, kind))
            }
        }

        override fun onConnectionChange(newState: PeerConnection.PeerConnectionState) {
            if (newState == PeerConnection.PeerConnectionState.CLOSED || !current()) return
            val c = when (newState) {
                PeerConnection.PeerConnectionState.NEW -> MediaConnection.New
                PeerConnection.PeerConnectionState.CONNECTING -> MediaConnection.Connecting
                PeerConnection.PeerConnectionState.CONNECTED -> MediaConnection.Connected
                // A short loss of the path; ICE may come back by itself, FAILED follows if not.
                PeerConnection.PeerConnectionState.DISCONNECTED -> MediaConnection.Connecting
                else -> MediaConnection.Failed
            }
            Log.i(TAG, "${if (key == null) "sending" else "receiving ${key.kind}"}: $newState")
            if (key == null) {
                _publisher.value = c
                // The video section carries something at once, even with the camera off.
                if (c == MediaConnection.Connected) onWorker {
                    if (!cameraWanted && pubHasVideo) startBlack()
                    sendHello()
                    startStats()
                }
            } else {
                _subscribers.update { if (key in it) it + (key to c) else it }
                // Again once the other side's stream is up: it may have missed the first one (desktop does the same).
                if (c == MediaConnection.Connected) onWorker {
                    startStats()
                    sendHello()
                }
            }
        }

        override fun onTrack(transceiver: RtpTransceiver) {
            val s = sub() ?: return
            when (val track = transceiver.receiver.track()) {
                is VideoTrack -> _remoteVideos.update { if (subs[s.key] === s) it + (s.key to track) else it }
                is AudioTrack -> {
                    s.audio = track
                    applyRemoteAudio(s)
                    // Once more after any setSubscriberAudio that ran beside this callback (see there).
                    onWorker { if (subs[s.key] === s) applyRemoteAudio(s) }
                }
                else -> Unit
            }
        }

        override fun onSignalingChange(newState: PeerConnection.SignalingState) {}
        override fun onIceConnectionChange(newState: PeerConnection.IceConnectionState) {}
        override fun onIceConnectionReceivingChange(receiving: Boolean) {}
        override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>) {}
        override fun onAddStream(stream: MediaStream) {}
        override fun onRemoveStream(stream: MediaStream) {}
        // The media server opens one towards us: that person's status messages (camera subscribers only).
        override fun onDataChannel(dataChannel: DataChannel) {
            val s = sub() ?: return
            s.channel = dataChannel
            if (s.key.kind == StreamKind.Camera) dataChannel.registerObserver(StatusObserver(s))
        }
        override fun onRenegotiationNeeded() {}
        override fun onAddTrack(receiver: RtpReceiver, mediaStreams: Array<out MediaStream>) {}
    }

    /**
     * One person's status messages on their camera subscriber's data channel (libwebrtc's network
     * thread): text only, 4 KiB at most, read through [parseRemoteStatus] (anybody in the call
     * writes these).
     */
    private inner class StatusObserver(private val s: Sub) : DataChannel.Observer {
        override fun onBufferedAmountChange(previousAmount: Long) {}
        override fun onStateChange() {}

        override fun onMessage(buffer: DataChannel.Buffer) {
            if (buffer.binary || subs[s.key] !== s) return
            val data = buffer.data
            val size = data.remaining()
            if (size <= 0 || size > MAX_STATUS_BYTES) return
            val bytes = ByteArray(size)
            data.get(bytes)
            val type = parseRemoteStatus(bytes.decodeToString()) ?: return
            statusIn.trySend(RemoteStatus(s.key.sid, type))
        }
    }

    /** The camera stopped by itself (it failed, or another app took it): say so, send black. */
    private inner class CameraEvents : CameraVideoCapturer.CameraEventsHandler {
        override fun onCameraError(errorDescription: String?) {
            Log.w(TAG, "camera error")
            lost()
        }

        override fun onCameraDisconnected() {
            Log.w(TAG, "camera disconnected")
            lost()
        }

        override fun onCameraFreezed(errorDescription: String?) {
            Log.w(TAG, "camera froze")
        }

        override fun onCameraOpening(cameraName: String?) {}
        override fun onFirstFrameAvailable() {}
        override fun onCameraClosed() {}

        private fun lost() {
            onWorker {
                capturing = false
                if (cameraWanted) {
                    _cameraFailed.value = true
                    startBlack()
                }
            }
        }
    }

    companion object {
        private const val TAG = "TalqCall"
        private const val STREAM_ID = "talq"
        private const val SCREEN_STREAM_ID = "talq-screen"
        /** A shared screen: text stays sharp at this size; 15 frames a second are enough for slides and apps. */
        private const val SCREEN_LONG_EDGE = 1920
        private const val SCREEN_FPS = 15
        private val NO_DISPLAY_LISTENER = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {}
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
        }
        private const val CAMERA_COALESCE_MS = 250L
        private const val BLACK_GRACE_MS = 5_000L
        private const val STATS_MS = 500L
        private const val AUDIO_SILENCE_MS = 5_000L

        /**
         * Video lines for the call log every 20th round (10 s); a picture is frozen after 3 s of video
         * packets without a decoded frame, packets having come in the last second.
         */
        private const val VIDEO_REPORT_ROUNDS = 20
        // Over one periodic key frame interval (4 s, VideoEncoderWithKeyFrames) and then some: a key
        // frame from the sender is the cheap repair; a resubscribe also drops the person's sound for a moment.
        private const val VIDEO_FROZEN_MS = 6_000L
        private const val VIDEO_PACKETS_RECENT_MS = 1_000L

        /** TalQ for desktop's speaking thresholds (`CallParticipant.h`, `CallManager.cpp`). */
        private const val REMOTE_SPEAKING_LEVEL = 0.20
        private const val OWN_SPEAKING_LEVEL = 0.05
        private const val MAX_STATUS_BYTES = 4096
        private const val MAX_PENDING = 64
        private const val CLOSE_WAIT_S = 6L
        private const val DISPOSE_DELAY_MS = 500L
        private const val CAMERA_STOP_WAIT_MS = 2_000L

        /** The frame size cap while a call background is drawn (640 x 480; a 1280 x 720 camera gives 640 x 360). */
        private const val BACKGROUND_MAX_PIXELS = 640 * 480

        @Volatile private var initialized = false

        /** libwebrtc's process-wide set-up; once, before the first factory. */
        fun initialize(context: Context) {
            if (initialized) return
            synchronized(this) {
                if (initialized) return
                PeerConnectionFactory.initialize(
                    PeerConnectionFactory.InitializationOptions.builder(context.applicationContext).createInitializationOptions(),
                )
                initialized = true
            }
        }

        @Volatile private var sharedEgl: EglBase? = null

        /** One EGL context for the whole process: the engine's codecs and the call screen share it. */
        fun egl(): EglBase = sharedEgl ?: synchronized(this) { sharedEgl ?: EglBase.create().also { sharedEgl = it } }
    }
}

/**
 * The default factory's encoders (its codec choices, software fallback and encoder selection), each
 * Java one in a [PeriodicKeyFrameEncoder]. libwebrtc runs a native encoder (its software VP8, the
 * software/hardware fallback pair) without its Java methods, so those are passed on as they are: their
 * key frames are libwebrtc's own. [keyFrameOnCamera] reaches every wrapped encoder in use.
 */
private class PeriodicKeyFrameEncoderFactory(private val delegate: VideoEncoderFactory) : VideoEncoderFactory by delegate {
    private val live: MutableSet<PeriodicKeyFrameEncoder> = Collections.newSetFromMap(ConcurrentHashMap<PeriodicKeyFrameEncoder, Boolean>())

    override fun createEncoder(info: VideoCodecInfo): VideoEncoder? = when (val e = delegate.createEncoder(info)) {
        null, is WrappedNativeVideoEncoder -> e
        else -> PeriodicKeyFrameEncoder(e, live)
    }

    /** The camera came on: each encoder's next camera frame goes out as a key frame. */
    fun keyFrameOnCamera() {
        for (e in live) e.keyFrameOnCamera()
    }
}

/**
 * A key frame at least every [KEY_FRAME_INTERVAL_MS] (a receiver that lost one waits no longer), and
 * at once when the input changes size or kind: the camera taking over from the black frames (camera
 * textures instead of frames in memory, another size) makes a hardware encoder start again, and it
 * sends a key frame only when asked. [keyFrameOnCamera]: the next camera frame is one, asked again
 * every [KEY_FRAME_RETRY_MS] until a key frame has come out.
 */
private class PeriodicKeyFrameEncoder(
    private val delegate: VideoEncoder,
    private val live: MutableSet<PeriodicKeyFrameEncoder>,
) : VideoEncoder by delegate {
    @Volatile private var lastKeyFrameAt = 0L
    @Volatile private var cameraKeyWanted = false
    @Volatile private var cameraKeyAskedAt = 0L

    // Encoder thread only: the last input frame.
    private var lastWidth = 0
    private var lastHeight = 0
    private var lastTexture = false
    private var keyAskedAt = 0L   // when this wrapper last asked the encoder for a key frame

    fun keyFrameOnCamera() {
        cameraKeyAskedAt = 0L
        cameraKeyWanted = true
    }

    override fun initEncode(settings: VideoEncoder.Settings, callback: VideoEncoder.Callback): VideoCodecStatus {
        lastKeyFrameAt = 0L
        keyAskedAt = 0L
        live += this
        return delegate.initEncode(settings) { image, info ->
            if (image.frameType == EncodedImage.FrameType.VideoFrameKey) {
                lastKeyFrameAt = SystemClock.elapsedRealtime()
                // Asked for on a camera frame: this key frame is the camera's.
                if (cameraKeyAskedAt != 0L) cameraKeyWanted = false
            }
            callback.onEncodedFrame(image, info)
        }
    }

    override fun release(): VideoCodecStatus {
        live -= this
        return delegate.release()
    }

    override fun encode(frame: VideoFrame, info: VideoEncoder.EncodeInfo): VideoCodecStatus {
        val now = SystemClock.elapsedRealtime()
        val buffer = frame.buffer
        val texture = buffer is VideoFrame.TextureBuffer
        val changed = buffer.width != lastWidth || buffer.height != lastHeight || texture != lastTexture
        lastWidth = buffer.width
        lastHeight = buffer.height
        lastTexture = texture
        val camera = texture && cameraKeyWanted && (cameraKeyAskedAt == 0L || now - cameraKeyAskedAt >= KEY_FRAME_RETRY_MS)
        if (camera) cameraKeyAskedAt = now
        val key = EncodedImage.FrameType.VideoFrameKey
        // lastKeyFrameAt moves only when a key frame really comes out (initEncode's callback): a request
        // the encoder drops is asked again after KEY_FRAME_RETRY_MS, not after a whole interval.
        val due = lastKeyFrameAt == 0L || now - lastKeyFrameAt >= KEY_FRAME_INTERVAL_MS
        val retryOk = keyAskedAt == 0L || now - keyAskedAt >= KEY_FRAME_RETRY_MS
        val forced = changed || camera || (due && retryOk)
        if (forced) keyAskedAt = now
        val types = if (forced) Array(info.frameTypes.size.coerceAtLeast(1)) { key } else info.frameTypes
        return delegate.encode(frame, if (forced) VideoEncoder.EncodeInfo(types) else info)
    }

    // Java default methods: passed on by name, whatever the delegation does with them.
    override fun createNative(webrtcEnvRef: Long): Long = delegate.createNative(webrtcEnvRef)
    override fun isHardwareEncoder(): Boolean = delegate.isHardwareEncoder()
    override fun setRates(parameters: VideoEncoder.RateControlParameters): VideoCodecStatus = delegate.setRates(parameters)
    override fun getEncoderInfo(): VideoEncoder.EncoderInfo = delegate.getEncoderInfo()
    override fun getResolutionBitrateLimits(): Array<VideoEncoder.ResolutionBitrateLimits> = delegate.getResolutionBitrateLimits()

    private companion object {
        const val KEY_FRAME_INTERVAL_MS = 4_000L
        const val KEY_FRAME_RETRY_MS = 300L
    }
}

/** A counter of a statistics entry; null when libwebrtc does not report it. */
private fun Map<String, Any?>.counter(name: String): Long? = (this[name] as? Number)?.toLong()

private fun Long?.orUnknown(): String = this?.toString() ?: "?"

private fun frameSize(width: Long?, height: Long?): String = if (width == null || height == null) "?" else "${width}x$height"

/** One camera subscriber's received video, from its "inbound-rtp" statistics. */
private class VideoIn(m: Map<String, Any?>) {
    val packets = m.counter("packetsReceived") ?: 0L
    val received = m.counter("framesReceived")
    val decoded = m.counter("framesDecoded")
    private val keyFrames = m.counter("keyFramesDecoded")
    private val plis = m.counter("pliCount")
    private val freezes = m.counter("freezeCount")
    private val size = frameSize(m.counter("frameWidth"), m.counter("frameHeight"))

    fun line() = "$size, packets $packets, frames received ${received.orUnknown()} decoded ${decoded.orUnknown()} key ${keyFrames.orUnknown()}, " +
        "pli sent ${plis.orUnknown()}, freezes ${freezes.orUnknown()}"
}

/** Our camera's encoded video, from the publisher's "outbound-rtp" statistics. */
private class VideoOut(m: Map<String, Any?>) {
    val encoded = m.counter("framesEncoded")
    val fps = (m["framesPerSecond"] as? Number)?.toDouble()
    private val keyFrames = m.counter("keyFramesEncoded")
    private val plis = m.counter("pliCount")
    private val size = frameSize(m.counter("frameWidth"), m.counter("frameHeight"))
    private val encoder = m["encoderImplementation"] as? String
    private val limit = m["qualityLimitationReason"] as? String

    fun line() = "$size, frames encoded ${encoded.orUnknown()} key ${keyFrames.orUnknown()}, pli received ${plis.orUnknown()}, " +
        "encoder ${encoder ?: "?"}, limited by ${limit ?: "?"}"
}

internal suspend fun PeerConnection.awaitCreate(offer: Boolean, iceRestart: Boolean = false): SessionDescription =
    suspendCancellableCoroutine { cont ->
        val observer = object : SdpObserver {
            override fun onCreateSuccess(sdp: SessionDescription) {
                if (cont.isActive) cont.resume(sdp)
            }

            override fun onCreateFailure(error: String?) {
                if (cont.isActive) cont.resumeWithException(IllegalStateException("creating the ${if (offer) "offer" else "answer"} failed"))
            }

            override fun onSetSuccess() {}
            override fun onSetFailure(error: String?) {}
        }
        val constraints = MediaConstraints()
        if (iceRestart) constraints.mandatory.add(MediaConstraints.KeyValuePair("IceRestart", "true"))
        if (offer) createOffer(observer, constraints) else createAnswer(observer, constraints)
    }

internal suspend fun PeerConnection.awaitSetLocal(sdp: SessionDescription) = awaitSet { setLocalDescription(it, sdp) }

private suspend fun PeerConnection.awaitSetRemote(sdp: SessionDescription) = awaitSet { setRemoteDescription(it, sdp) }

private suspend fun awaitSet(call: (SdpObserver) -> Unit) = suspendCancellableCoroutine { cont ->
    call(object : SdpObserver {
        override fun onCreateSuccess(sdp: SessionDescription) {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetSuccess() {
            if (cont.isActive) cont.resume(Unit)
        }

        override fun onSetFailure(error: String?) {
            if (cont.isActive) cont.resumeWithException(IllegalStateException("setting a description failed"))
        }
    })
}
