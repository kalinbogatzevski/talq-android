package talq.core.call

import io.ktor.client.HttpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import talq.core.TalkClient
import talq.core.TalkError
import talq.core.net.EmptyJsonObject
import talq.core.net.bool
import talq.core.net.int
import talq.core.net.obj
import talq.core.net.str
import kotlin.concurrent.Volatile

/**
 * One call in the conversation [token], from [start] (outgoing) or [answer] (incoming / joining)
 * to its end, in [mode]: a one-to-one call with one user, or a group call with whoever is in it.
 * The wire sequence is the one in the call protocol map
 * (docs/superpowers/specs/2026-11-22-call-protocol-map.md):
 *
 * signaling settings, signaling connect, join the conversation (`participants/active`), join its
 * room on the signaling server and wait for the answer, then join the call. Joining counts once
 * the server answers 200 OR the signaling server lists our own session in the call, whichever
 * comes first (the join request can hang for a long time on a server whose call notifications
 * are slow). Then the publisher's offer goes to our OWN session (the backend's media server
 * takes it, also in a one-to-one call), and the media of everyone else in the call (participants
 * updates, or found by polling `GET call/{token}`) is requested with `requestoffer` and their
 * offers answered: one camera subscriber per person, and one screen subscriber per person who
 * shares a screen.
 *
 * Only what [rights] allow is published ([PublishRights]: the signaling server refuses an offer
 * with a video section without the video permission); without any right the user listens. The
 * own row's permissions in a participants update replace [rights] when they change.
 *
 * One coroutine (the loop) owns the call's state and takes everything in order: signaling
 * events, the media engine's candidates and connection states, REST answers, timers and the
 * user's actions. REST requests run beside it and post their answers back. Per-person state is a
 * [PeerLink]: one person's broken media is rebuilt for that person only and never ends the call.
 *
 * A dropped signaling socket that resumes the same session changes nothing. A NEW session
 * (the old one was lost) means joining the call again (silently), a new publisher and new
 * `requestoffer`s; so does media that failed. 45 s without getting back ends the call; in a group
 * call 2 minutes without the signaling (a tunnel), then 45 s more for the media. The call is not
 * joined again when nobody is in it any more: that would start a new one.
 *
 * One-to-one rules (only in [CallMode.OneToOne]): 60 s without the other person ends an outgoing
 * call; the other person's session leaving waits 28 s for them to come back; a hang-up hint ends
 * the call at once and one is sent on hanging up. These rules follow ONE session of the other
 * person (the adopted peer). Every other session in the call (the other person's second device,
 * this user's own other device) is received as in a group call, as TalQ desktop and the web client
 * do, but it never counts as the other person: it neither answers the call nor ends it. The rules
 * move to another session of theirs whose media comes while the adopted one's never has. In every
 * call this user's own other devices are received without their sound (see silenceOwnDevices). Group
 * rules: nobody else in the call for 60 s ends it ([CallEndReason.Alone]); a moderator ending it
 * for everyone ends it ([CallEndReason.EndedForEveryone]); people come and go without ending
 * anything.
 *
 * Every end (whoever ended it) leaves the call, the room and the conversation and closes the
 * signaling and the media; [hangUp] waits for that. Nothing logged carries an SDP, a ticket,
 * TURN credentials or a session id.
 *
 * [recordingConsent] is sent with the join (the user agreed to a possible recording). [log]
 * gets one line per step.
 */
class CallSession(
    private val client: TalkClient,
    private val http: HttpClient,
    val token: String,
    val mode: CallMode,
    rights: PublishRights,
    private val engine: MediaEngine,
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val recordingConsent: Boolean = false,
    /** Join without notifying the conversation (joining a call that runs, never starting one that rings). */
    private val joinSilently: Boolean = false,
    private val log: (String) -> Unit = {},
    /** Settings, and a connection that said hello, made ready before the call (see [PreparedSignaling]). */
    private val prepared: PreparedSignaling? = null,
    /** Which signaling node to use when the server lists several (see `HpbPick.kt`). */
    private val nodes: HpbNodes = HpbNodes.Named,
) {
    private val _state = MutableStateFlow<CallState>(CallState.Connecting)
    val state: StateFlow<CallState> = _state.asStateFlow()

    private val _participants = MutableStateFlow<List<CallParticipant>>(emptyList())

    /** Everyone else in the call, in the order they were seen (empty before anyone is). */
    val participants: StateFlow<List<CallParticipant>> = _participants.asStateFlow()

    private val _ownSessionId = MutableStateFlow("")

    /** This device's signaling session ("" before it has one). */
    val ownSessionId: StateFlow<String> = _ownSessionId.asStateFlow()

    private val _microphone = MutableStateFlow(true)

    /** Our microphone is on (a moderator can switch it off). */
    val microphone: StateFlow<Boolean> = _microphone.asStateFlow()

    private val _camera = MutableStateFlow(false)

    /** Our camera is on. */
    val camera: StateFlow<Boolean> = _camera.asStateFlow()

    private val _screen = MutableStateFlow(false)

    /** Our screen is shared (from the tap on Share until Stop, the end of the call, or the capture stopped). */
    val sharingScreen: StateFlow<Boolean> = _screen.asStateFlow()

    /** The screen publisher's offer sid, set while sharing; [screenAnswered], [screenUp]: its answer came, it connected. */
    private var screenSid: String? = null
    private var screenAnswered = false
    private var screenUp = false

    private val _hand = MutableStateFlow(false)

    /** Our hand is raised. Down again with every new call. */
    val hand: StateFlow<Boolean> = _hand.asStateFlow()

    /** When it was raised or lowered last (milliseconds, UTC). */
    private var handAt = 0L

    private val _rights = MutableStateFlow(rights)

    /** What may be published now; neither = the user only listens. */
    val rights: StateFlow<PublishRights> = _rights.asStateFlow()

    private val _notice = MutableStateFlow(noticeFor(rights))

    /** One line about what the user cannot send here, or null. */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val _sent = MutableSharedFlow<SentSignal>(replay = 64, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** What this call sent on the signaling socket, type and recipient only (the last 64). */
    val sent: SharedFlow<SentSignal> = _sent.asSharedFlow()

    private sealed interface Input {
        data class InRoom(val sessionId: String) : Input
        data class Hpb(val event: HpbInbound) : Input
        data class Signaling(val state: HpbState) : Input
        data class Local(val candidate: LocalCandidate) : Input
        data class Publisher(val connection: MediaConnection) : Input
        data class Subscribers(val connections: Map<SubscriberKey, MediaConnection>) : Input
        data class Status(val status: RemoteStatus) : Input
        data class Sound(val sound: ReceivedSound) : Input
        data class Video(val video: ReceivedVideo) : Input
        data object NetworkChanged : Input
        data object JoinOk : Input
        data class JoinError(val error: TalkError) : Input
        data object ReenteredRoom : Input
        data object Rejoin : Input
        data class JoinListed(val peers: List<CallPeer>) : Input
        data class OfferRetry(val sid: String, val generation: Int) : Input
        data class ScreenRetry(val sid: String, val generation: Int) : Input
        data class Stall(val sid: String, val kind: StreamKind, val handle: String) : Input
        data class Substream(val sid: String, val substream: Int) : Input
        data class Peers(val peers: List<CallPeer>) : Input
        data class Timer(val kind: TimerKind) : Input
        data class Mic(val on: Boolean) : Input
        data class Camera(val on: Boolean) : Input
        data class Hand(val up: Boolean) : Input
        data class Screen(val on: Boolean) : Input
        data class ScreenConnection(val connection: MediaConnection) : Input
        data class End(val reason: CallEndReason, val why: String) : Input
    }

    private enum class TimerKind {
        NoAnswer, Alone, JoinDeadline, JoinCheck, Poll, Reconnect, PublishDeadline, Republish, PeerGrace, PublishStall,
    }

    private val oneToOne: CallMode.OneToOne? = mode as? CallMode.OneToOne
    private val peerUserId: String = oneToOne?.peerUserId.orEmpty()

    private val inbox = Channel<Input>(Channel.UNLIMITED)
    private val lifecycle = Mutex()
    private val done = Job()

    /** Outside [scope]'s job: leaving the call must finish even when the caller's scope ends. */
    private val teardownScope = CoroutineScope(scope.coroutineContext.minusKey(Job) + SupervisorJob())
    @Volatile private var begun = false
    @Volatile private var work: Job? = null
    @Volatile private var callScope: CoroutineScope? = null
    @Volatile private var loopJob: Job? = null
    @Volatile private var setupJob: Job? = null
    @Volatile private var hpb: HpbConnection? = null
    @Volatile private var iceServers: List<IceServer> = emptyList()

    /**
     * This user's id as the signaling server names a session's user: the hello's from the settings,
     * then whatever our own roster row says ("" for a guest: then no session counts as our own).
     */
    @Volatile private var ownUser = ""
    @Volatile private var ncSession: String? = null
    @Volatile private var joinSent = false
    @Volatile private var joinJob: Job? = null
    @Volatile private var reenterJob: Job? = null
    @Volatile private var superseded = false

    // Owned by the loop.
    private var outgoing = true
    private var ownId = ""
    private var inRoom = false
    private var joined = false
    private var lastJoinSilent = false
    private var reenteredRoom = false
    private var awaitingRoomAck = false

    /** The signaling session was lost: the call is joined again (from the lost session to the confirmed join). */
    private var rejoining = false
    private var signalingUp = true
    private var reconnecting = false
    private var pubState = MediaConnection.New
    private var lastPublishAt = 0L
    private var pubAttempts = 0
    private var pubRebuildPending = false

    /** Publishing gave up (refused, or failed too often) in a group call: listening only from then on. */
    private var pubGivenUp = false
    private var postedFlags = 0
    private var signalingDropped = false
    private var rightsNow = rights

    /** After a lost signaling session: the first full roster drops the people who went meanwhile. */
    private var reconcileRoster = false

    /** One-to-one: the adopted peer's session went (left the call or the conversation): waiting for them back. */
    private var peerGone = false
    private var joinDeadlineExtended = false

    /** Sessions that left the room: never taken again from a stale list. */
    private val goneSessions = HashSet<String>()
    private var activeSince: Long? = null
    private var micOn = rights.audio
    private var camOn = false
    private var pubSid: String? = null
    private var lastPubSid = 0L
    private var pubAnswered = false

    /** The publisher's connection was restarted (same sid) and has not connected since: see restartPublisher. */
    private var pubRestart = false

    /** The phone changed network while the signaling was down: the call moves to it on the resume. */
    private var networkMoved = false
    /**
     * Publisher offers replaced before any answer came (new rights, a deadline): the server may still
     * refuse them, and its refusal names no offer. Such a refusal must not end the offer that replaced it.
     */
    private var supersededOffers = 0
    private val timers = HashMap<TimerKind, Job>()
    private val inCall = HashMap<String, Int>()
    private val sessionUser = HashMap<String, String>()
    private val sessionName = HashMap<String, String>()
    private val ncToHpb = HashMap<String, String>()

    /** Everyone else in the call, by signaling session, in the order they were seen. */
    private val links = LinkedHashMap<String, PeerLink>()
    private var linksMade = 0

    /** Our publisher was offered before the join was confirmed and has no answer yet. */
    private var earlyOffer = false

    /**
     * One-to-one: the adopted peer's session, the one the one-to-one rules follow. Not "the first
     * link": another device in the call has a link too, and may have had it first.
     */
    private var peerSid: String? = null

    /** Calls: in a one-to-one call rings the other person and waits up to 60 s for them. */
    suspend fun start(video: Boolean) = begin(video, outgoing = true)

    /** Joins a call someone else started (the same path, without waiting for a ring). */
    suspend fun answer(video: Boolean) = begin(video, outgoing = false)

    suspend fun setMicrophone(on: Boolean) {
        inbox.send(Input.Mic(on))
    }

    suspend fun setCamera(on: Boolean) {
        inbox.send(Input.Camera(on))
    }

    /** Raise the hand, or lower it: everybody in the call sees it (capability `raise-hand`). */
    suspend fun setHand(up: Boolean) {
        inbox.send(Input.Hand(up))
    }

    /** Shares our screen ([on]; the app has the user's consent to capture it) or stops sharing it. */
    suspend fun setScreen(on: Boolean) {
        inbox.send(Input.Screen(on))
    }

    /** The phone's default network changed (Wi-Fi to mobile data or back): see moveToNewNetwork. */
    suspend fun networkChanged() {
        inbox.send(Input.NetworkChanged)
    }

    /**
     * The camera substream [substream] (0-2, see [substreamFor]) wanted from [sid]: sent with
     * `selectStream` once that person's camera subscriber is connected and the value changed.
     */
    fun setSubstream(sid: String, substream: Int) {
        inbox.trySend(Input.Substream(sid, substream.coerceIn(0, 2)))
    }

    /**
     * A newer call in this conversation started on this account. Leaving (the call, the
     * conversation) goes through the account's one server session, so a leave this session sends
     * late, once a slow join is answered, would take the newer call down: it is skipped.
     */
    fun supersede() {
        superseded = true
    }

    /** Returns once this session has left everything (after [hangUp] or any other end). */
    suspend fun awaitClosed() {
        done.join()
    }

    /** Ends the call from this side and returns once everything is left and closed. */
    suspend fun hangUp() {
        end(CallEndReason.HungUp, "hung up")
        done.join()
    }

    private suspend fun begin(video: Boolean, outgoing: Boolean) {
        val setup = lifecycle.withLock {
            check(!begun) { "a CallSession is started once" }
            begun = true
            if (_state.value is CallState.Ended) return
            this.outgoing = outgoing
            camOn = video && rightsNow.video
            _camera.value = camOn
            _microphone.value = micOn
            val job = SupervisorJob(scope.coroutineContext[Job])
            val cs = CoroutineScope(scope.coroutineContext + job)
            work = job
            callScope = cs
            loopJob = cs.launch { runLoop() }
            cs.launch(start = CoroutineStart.UNDISPATCHED) { engine.localCandidates.collect { inbox.send(Input.Local(it)) } }
            cs.launch(start = CoroutineStart.UNDISPATCHED) { engine.publisher.collect { inbox.send(Input.Publisher(it)) } }
            cs.launch(start = CoroutineStart.UNDISPATCHED) { engine.screenPublisher.collect { inbox.send(Input.ScreenConnection(it)) } }
            cs.launch(start = CoroutineStart.UNDISPATCHED) { engine.subscribers.collect { inbox.send(Input.Subscribers(it)) } }
            cs.launch(start = CoroutineStart.UNDISPATCHED) { engine.remoteStatus.collect { inbox.send(Input.Status(it)) } }
            cs.launch(start = CoroutineStart.UNDISPATCHED) { engine.receivedSound.collect { inbox.send(Input.Sound(it)) } }
            cs.launch(start = CoroutineStart.UNDISPATCHED) { engine.receivedVideo.collect { inbox.send(Input.Video(it)) } }
            cs.launch { setup(cs) }.also { setupJob = it }
        }
        setup.join()
    }

    /**
     * Signaling and the room; the call itself is joined by the loop once [Input.InRoom] arrives.
     * The conversation is entered while the signaling connects: neither needs the other, and each
     * is a round trip or more to the server. With [prepared] the settings (and while a call rang,
     * the connection with its hello) are ready already.
     */
    private suspend fun setup(cs: CoroutineScope) {
        try {
            val ready = prepared
            val settings = ready?.settings ?: client.signalingSettings(now())
            log(if (ready != null) "signaling settings ready (prepared)" else "signaling settings read")
            if (!settings.hasHpb) {
                ready?.connection?.close(sayBye = true)
                inbox.send(Input.End(CallEndReason.NoHpb, "the server has no call backend"))
                return
            }
            iceServers = settings.iceServers
            ownUser = settings.helloUserId
            // Not with the settings request: on a server session that is new, two requests at once
            // can end in two sessions, and the call must be joined in the conversation's.
            val entered = cs.async { client.joinRoomSession(token) }
            val c = ready?.connection ?: HpbConnection(http, settings, client.serverUrl, cs, nodes = nodes) { client.signalingSettings(now()) }
            hpb = c
            // The events have no replay: listen before connecting (a prepared connection has not
            // joined a room yet, and nothing comes before that).
            cs.launch(start = CoroutineStart.UNDISPATCHED) { c.events.collect { inbox.send(Input.Hpb(it)) } }
            cs.launch(start = CoroutineStart.UNDISPATCHED) { c.state.collect { inbox.send(Input.Signaling(it)) } }
            // A prepared connection that is still up answers at once.
            val id = c.connect()
            log((if (ready?.connection != null) "signaling connected (prepared)" else "signaling connected") + " on " + hpbHost(c.node))
            val nc = entered.await()
            log("in the conversation")
            ncSession = nc
            c.joinRoom(token, nc)
            log("in the signaling room")
            c.announceClient()
            inbox.send(Input.InRoom(id))
        } catch (e: TalkError) {
            inbox.send(Input.End(CallEndReason.Failed, "setting up failed (${e::class.simpleName})"))
        }
    }

    private suspend fun runLoop() {
        for (input in inbox) {
            if (_state.value is CallState.Ended) return
            try {
                handle(input)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                end(CallEndReason.Failed, "unexpected ${e::class.simpleName}")
            }
        }
    }

    private suspend fun handle(input: Input) {
        when (input) {
            is Input.InRoom -> inRoom(input.sessionId)
            is Input.Hpb -> hpbEvent(input.event)
            is Input.Signaling -> signaling(input.state)
            is Input.Local -> localCandidate(input.candidate)
            is Input.Publisher -> publisherState(input.connection)
            is Input.Subscribers -> subscriberStates(input.connections)
            is Input.Status -> remoteStatus(input.status)
            is Input.Sound -> receivedSound(input.sound)
            is Input.Video -> receivedVideo(input.video)
            Input.NetworkChanged -> moveToNewNetwork()
            Input.JoinOk -> joinConfirmed("the server answered")
            is Input.JoinError -> joinError(input.error)
            Input.ReenteredRoom -> if (rejoining) rejoin() else postJoin(lastJoinSilent)
            Input.Rejoin -> if (rejoining) postJoin(silent = true)
            is Input.JoinListed -> joinListed(input.peers)
            is Input.OfferRetry -> offerRetry(input.sid, input.generation)
            is Input.ScreenRetry -> screenRetry(input.sid, input.generation)
            is Input.Stall -> links[input.sid]?.let { l ->
                // An offer whose media never connects (the backend may trickle no candidates at all).
                if (l.handle[input.kind] == input.handle && l.state[input.kind] != MediaConnection.Connected) {
                    if (input.kind == StreamKind.Screen) screenStalled(l, input.handle)
                    else resubscribe(l, input.kind, "receiving media did not connect")
                }
            }
            is Input.Substream -> links[input.sid]?.let { l ->
                l.wantedSubstream = input.substream
                if (l.state[StreamKind.Camera] == MediaConnection.Connected) selectStream(l)
            }
            is Input.Peers -> peers(input.peers)
            is Input.Timer -> timer(input.kind)
            is Input.Mic -> microphone(input.on)
            is Input.Hand -> hand(input.up)
            is Input.Screen -> if (input.on) shareScreen() else stopScreen("stopped sharing the screen")
            is Input.ScreenConnection -> screenConnection(input.connection)
            is Input.Camera -> camera(input.on)
            is Input.End -> end(input.reason, input.why)
        }
    }

    // ---------------------------------------------------------------- joining

    private suspend fun inRoom(sessionId: String) {
        if (ownId.isEmpty()) setOwn(sessionId)
        inRoom = true
        log("in the room; joining the call")
        if (oneToOne != null) startTimer(TimerKind.NoAnswer, NO_ANSWER_MS)
        postJoin(silent = joinSilently)
        // On an answer the caller is already publishing, even while our join is still pending.
        if (!outgoing) for (l in links.values) requestCamera(l)
        // Our media is offered while the join is on its way (its answer is the slowest step): the
        // signaling server takes a publisher from a session in the room. Refused that early, it is
        // offered again once the join is confirmed (see hpbError).
        if (!joined && pubSid == null) {
            earlyOffer = true
            publish()
        }
    }

    private fun postJoin(silent: Boolean) {
        if (callScope == null) return
        joinSent = true
        lastJoinSilent = silent
        joinDeadlineExtended = false
        val flags = flags()
        postedFlags = flags
        startTimer(TimerKind.JoinDeadline, JOIN_DEADLINE_MS)
        // The server writes the join before its slow part (telling the signaling server), so
        // `GET call/{token}` can show us in the call while the POST still waits.
        startTimer(TimerKind.JoinCheck, JOIN_CHECK_MS)
        // Outside the call's own jobs: a late leave in teardown waits for this answer.
        joinJob = teardownScope.launch {
            val answer = try {
                client.joinCall(token, flags, silent = silent, recordingConsent = recordingConsent)
                Input.JoinOk
            } catch (e: TalkError) {
                Input.JoinError(e)
            }
            inbox.send(answer)
        }
    }

    private fun joinError(e: TalkError) {
        if (joined) return
        when {
            // Not an answer: the join may still have gone through. Wait for the signaling server.
            e is TalkError.Network || e is TalkError.Server ->
                log("joining the call: no clear answer (${e::class.simpleName}); waiting for the signaling server")
            // Talk found no participant for this request's session. Seen when the conversation
            // was joined in a brand-new server session: that first join is not kept, a second
            // one is. Enter the conversation once more (a conversation that is really gone
            // answers 404 to that too) and join the call again.
            e is TalkError.NotFound && !reenteredRoom -> {
                reenteredRoom = true
                log("joining the call answered 404; entering the conversation again")
                // An early offer belonged to the room session that is left now: offered anew after the join.
                if (earlyOffer) {
                    earlyOffer = false
                    pubSid = null
                    cancelTimer(TimerKind.PublishDeadline)
                    engine.closePublisher()
                }
                reenterRoom()
            }
            else -> end(CallEndReason.Failed, "joining the call was refused (${e::class.simpleName})")
        }
    }

    /** Leaves the signaling room, joins the conversation again and the room with that session. */
    private fun reenterRoom() {
        val c = hpb ?: return
        reenterJob = callScope?.launch {
            try {
                c.leaveRoom()
                val nc = client.joinRoomSession(token)
                ncSession = nc
                c.joinRoom(token, nc)
                c.announceClient()
                inbox.send(Input.ReenteredRoom)
            } catch (e: TalkError) {
                inbox.send(Input.End(CallEndReason.Failed, "entering the conversation again failed (${e::class.simpleName})"))
            }
        }
    }

    /** Back in the room with a new session: into the call again, unless a group call ended meanwhile. */
    private fun rejoin() {
        if (oneToOne != null) return postJoin(silent = true)
        val own = ncSession
        callScope?.launch {
            val others = try {
                client.callPeers(token).any { it.ncSessionId != own }
            } catch (e: TalkError) {
                true // not known: the join is silent, and being alone ends the call soon
            }
            inbox.send(if (others) Input.Rejoin else Input.End(CallEndReason.Alone, "the call was over when the connection came back"))
        }
    }

    private suspend fun joinConfirmed(how: String) {
        if (joined) return
        joined = true
        rejoining = false
        cancelTimer(TimerKind.JoinDeadline)
        cancelTimer(TimerKind.JoinCheck)
        log("in the call ($how)")
        // A mute or camera switch made while the join was on its way.
        if (flags() != postedFlags) updateFlags()
        // Offered already while the join was on its way (inRoom): not twice. A mute or camera switch
        // meanwhile went to that publisher directly (engine.setLocalAudio / setLocalVideo).
        if (pubSid == null) publish()
        for (l in links.values) requestCamera(l)
        // A new signaling session is somebody new to the others.
        if (_hand.value) links.keys.forEach { tellHand(it) }
        if (pollWanted()) startTimer(TimerKind.Poll, FIRST_POLL_MS)
        // A group call: nobody else for a minute from the confirmed join (a slow join must not count).
        if (oneToOne == null && links.isEmpty()) startTimer(TimerKind.Alone, ALONE_MS)
        refreshState()
    }

    /**
     * A new publisher with what [rightsNow] allow; none without any right (listening). In a group
     * call a publisher that was refused or failed too often stays given up: listening.
     */
    private suspend fun publish() {
        if (pubSid != null && !pubAnswered) {
            supersededOffers++
            // A refusal of the replaced early offer is then "an earlier offer" (hpbError), not this one's.
            earlyOffer = false
        }
        if (!rightsNow.any || pubGivenUp) {
            pubSid = null
            pubRebuildPending = false
            cancelTimer(TimerKind.PublishDeadline)
            // Nothing is sent, and the microphone is let go (no recording indicator while listening).
            engine.closePublisher()
            log("listening only")
            return
        }
        val sid = maxOf(now(), lastPubSid + 1)
        lastPubSid = sid
        lastPublishAt = now()
        pubSid = sid.toString()
        pubAnswered = false
        pubRestart = false
        pubAttempts++
        pubRebuildPending = false
        // An offer that gets no answer (refused, or lost with a dropped socket) leaves the
        // connection NEW for ever: give it a deadline.
        startTimer(TimerKind.PublishDeadline, PUBLISH_DEADLINE_MS)
        val sdp = engine.createPublisherOffer(iceServers, rightsNow, camOn)
        engine.setLocalAudio(micOn)
        engine.setLocalVideo(camOn)
        send(ownId, "offer", signal(ownId, "offer", sid.toString(), payload = sdpPayload("offer", sdp), extra = publishExtra()))
        log("sending: offer sent")
    }

    private fun publishExtra(): Map<String, String> = buildMap {
        if (rightsNow.audio) put("audiocodec", "opus")
        if (rightsNow.video) put("videocodec", VIDEO_CODECS)
    }

    /**
     * What we send lost its path (most often the phone changed network: Wi-Fi to mobile data or back).
     * Its connection starts over with fresh ICE under the SAME sid, so the media server keeps the
     * stream and everyone who receives it keeps receiving. A new publisher (a new sid) leaves them on
     * a stream the server has closed, and nothing tells them (seen live: a call silent one way until
     * it was hung up). Once per break: refused, or not connected by its deadline, a new publisher is
     * made as before.
     */
    /**
     * The phone's default network changed (Wi-Fi to mobile data or back). The media paths were made on
     * the old one: they break, or stay on mobile data for as long as Android keeps it up. Instead of
     * waiting for ICE to fail (10 s and more), what we send restarts on the same stream and what we
     * receive is asked for again: now when the signaling is up, else as soon as it is back.
     */
    private suspend fun moveToNewNetwork() {
        if (!joined) return
        if (!signalingUp) {
            networkMoved = true
            return
        }
        networkMoved = false
        log("the phone changed network; moving the call to it")
        // A restart still waiting for its answer keeps its deadline.
        if (pubSid != null && pubAnswered) {
            pubRestart = false
            pubAttempts = 0
            republish("the phone changed network")
        }
        for (l in links.values.toList()) for (kind in StreamKind.entries) {
            if (l.handle[kind] != null) resubscribe(l, kind, "the phone changed network")
        }
        refreshState()
    }

    private suspend fun restartPublisher(why: String): Boolean {
        val sid = pubSid ?: return false
        if (!pubAnswered || pubRestart || !rightsNow.any || pubGivenUp) return false
        val sdp = try {
            engine.restartPublisher()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return false
        pubRestart = true
        pubAnswered = false
        startTimer(TimerKind.PublishDeadline, RESTART_DEADLINE_MS)
        enterReconnecting(why)
        send(ownId, "offer", signal(ownId, "offer", sid, payload = sdpPayload("offer", sdp), extra = publishExtra()))
        log("$why; restarting what we send on the same stream")
        return true
    }

    // ---------------------------------------------------------------- who is in the call

    private suspend fun roster(users: List<HpbUser>) {
        for (u in users) participant(u)
    }

    private suspend fun participant(u: HpbUser) {
        if (u.sessionId.isEmpty()) return
        if (u.userId.isNotEmpty()) sessionUser[u.sessionId] = u.userId
        if (u.ncSessionId.isNotEmpty()) ncToHpb[u.ncSessionId] = u.sessionId
        if (u.displayName.isNotEmpty()) sessionName[u.sessionId] = u.displayName
        inCall[u.sessionId] = u.inCall
        val inTheCall = u.inCall and CallFlags.IN_CALL != 0
        if (u.sessionId == ownId) {
            // Our own row names this user as the server names everyone's sessions: a device of ours
            // listed before this row is silenced now.
            if (u.userId.isNotEmpty() && u.userId != ownUser) {
                ownUser = u.userId
                silenceOwnDevices()
            }
            if (u.permissions != 0) ownPermissions(PublishRights.of(u.permissions))
            if (joinSent && inTheCall) joinConfirmed("the signaling server lists us")
            else if (joined && !inTheCall) end(CallEndReason.Failed, "the server took this phone out of the call")
            return
        }
        if (oneToOne != null) oneToOneRow(u, inTheCall) else groupRow(u, inTheCall)
    }

    private fun groupRow(u: HpbUser, inTheCall: Boolean) {
        val l = links[u.sessionId]
        if (!inTheCall) {
            if (l != null) dropLink(l, "someone left the call")
            return
        }
        if (u.sessionId in goneSessions) return
        val link = l ?: newLink(u.sessionId)
        flagsChanged(link, u.inCall, known = true)
    }

    /**
     * Someone new in a group call, the one-to-one peer adopted (set [peerSid] first), or another
     * device in a one-to-one call: a tile, our mute state, their media.
     */
    private fun newLink(sid: String): PeerLink {
        val l = PeerLink(sid)
        l.number = ++linksMade
        l.userId = sessionUser[sid].orEmpty()
        l.name = sessionName[sid].orEmpty()
        val peer = oneToOne != null && sid == peerSid
        l.wantedSubstream = if (peer) 2 else 1
        links[sid] = l
        cancelTimer(TimerKind.Alone)
        // Another device in a one-to-one call is no answer: only the other person ends the wait for them.
        if (oneToOne == null || peer) cancelTimer(TimerKind.NoAnswer)
        // Their client learns what is off here from the flags and from these.
        if (!micOn) send(sid, "mute", signal(sid, "mute", "", payload = buildJsonObject { put("name", "audio") }))
        if (!camOn) send(sid, "mute", signal(sid, "mute", "", payload = buildJsonObject { put("name", "video") }))
        // Talk on the web does not tell people who join later; here they see it.
        if (_hand.value) tellHand(sid)
        // Nothing else tells them a screen is shared (no flag, no event): ask them to subscribe.
        if (_screen.value && screenUp) tellScreen(sid)
        log(
            when {
                oneToOne == null -> "someone joined the call (${links.size} others)"
                peer -> "the other person is in the call"
                else -> "another device is in the call (${who(l)})"
            },
        )
        publishParticipants()
        // Answered: the state says so now (the ringing tone stops), not only once their media is offered.
        refreshState()
        return l
    }

    /** [l] left the call or the conversation: their subscribers go; a group call goes on. */
    private fun dropLink(l: PeerLink, why: String) {
        log(why)
        l.cancelJobs()
        // Leaving the call keeps the signaling session: a request still open to them must not take the
        // first offer of their next share as its answer (and that share's fresh budget with it).
        screenAsks.remove(l.sid)
        for (kind in l.handle.keys.toList()) engine.closeSubscriber(SubscriberKey(l.sid, kind))
        links.remove(l.sid)
        publishParticipants()
        if (oneToOne == null && links.isEmpty() && joined) startTimer(TimerKind.Alone, ALONE_MS)
        refreshState()
    }

    private fun flagsChanged(l: PeerLink, flags: Int, known: Boolean) {
        // Flags the REST poll assumed never overwrite flags the signaling server reported.
        if (!known && l.flagsKnown) return
        l.flagsKnown = l.flagsKnown || known
        val changed = l.flags xor flags
        l.flags = flags
        // Only a change of a bit says something: a muted browser keeps WITH_AUDIO (its track is only
        // disabled), so an unrelated roster row must not undo the "mute" it sent.
        if (changed and CallFlags.WITH_AUDIO != 0) l.audio = flags and CallFlags.WITH_AUDIO != 0
        if (changed and CallFlags.WITH_VIDEO != 0) l.video = flags and CallFlags.WITH_VIDEO != 0
        publishParticipants()
        if (joined || (joinSent && !outgoing)) requestCamera(l)
    }

    /** The REST rows of everyone in the call: people the signaling server has not reported yet. */
    private fun peers(list: List<CallPeer>) {
        if (oneToOne != null) {
            oneToOnePeers(list)
            return
        }
        for (row in list) {
            if (row.ncSessionId == ncSession) continue
            val sid = ncToHpb[row.ncSessionId]?.takeIf { it !in goneSessions && it != ownId } ?: continue
            if (row.displayName.isNotEmpty()) sessionName.getOrPut(sid) { row.displayName }
            if (row.actorType == "users" && row.actorId.isNotEmpty()) sessionUser.getOrPut(sid) { row.actorId }
            if (links.containsKey(sid)) continue
            val l = newLink(sid)
            // The poll has no flags: assume audio until the signaling server says otherwise.
            val flags = inCall[sid]?.takeIf { it != 0 } ?: (CallFlags.IN_CALL or CallFlags.WITH_AUDIO)
            flagsChanged(l, flags, known = inCall[sid]?.let { it != 0 } ?: false)
        }
        refreshState()
    }

    /** A person whose camera has not come yet although they send something. */
    private fun waitingForMedia(l: PeerLink): Boolean =
        l.handle[StreamKind.Camera] == null && l.flags and (CallFlags.WITH_AUDIO or CallFlags.WITH_VIDEO) != 0

    /** Nobody to be in the call with yet: one-to-one, the other person (another device does not count). */
    private fun nobodyYet(): Boolean = if (oneToOne != null) peerSid == null else links.isEmpty()

    /**
     * `GET call/{token}` is polled while nobody is there or someone's media has not come. One-to-one it
     * only ever finds the other person, so only they keep it going, not another device.
     */
    private fun pollWanted(): Boolean =
        if (oneToOne != null) peerSid.let { it == null || links[it]?.let { l -> waitingForMedia(l) } == true }
        else links.isEmpty() || links.values.any { waitingForMedia(it) }

    /**
     * The first full roster after a lost signaling session (this server sends everyone in the call
     * with each update): people who went meanwhile sent no leave this session could see. The
     * one-to-one peer goes by its own rules: moved to another session of theirs (followMovedPeer, run
     * before this), or gone, which [peerLeft] handles as any leave.
     */
    private fun reconcileAfterReset(users: List<HpbUser>) {
        if (!reconcileRoster || !joined || users.isEmpty()) return
        reconcileRoster = false
        val present = users.filter { it.inCall and CallFlags.IN_CALL != 0 }.map { it.sessionId }.toSet()
        for (l in links.values.toList()) if (l.sid != peerSid && l.sid !in present) dropLink(l, "someone left while the connection was lost")
        // Their hang-up hint, their leave and their row all went to the lost session: not in this list
        // means gone. Without this the link stayed, the call looked active (mediaUp only checks what we
        // send) and their media was asked for 60 times from a session that no longer exists. peerLeft
        // takes over another device of theirs still in the call, or waits the grace; a row only missing
        // for a moment is adopted again by the next update, within that grace.
        if (oneToOne != null) peerSid?.takeIf { it !in present }?.let { peerLeft("the other person left while the connection was lost") }
    }

    // ---------------------------------------------------------------- the one-to-one peer

    private fun oneToOneRow(u: HpbUser, inTheCall: Boolean) {
        if (sessionUser[u.sessionId] == peerUserId) {
            val peer = peerSid
            if (peer == null && inTheCall && mayAdopt(u.sessionId)) {
                adopt(u.sessionId, u.inCall, known = true)
                return
            }
            if (u.sessionId == peer) {
                if (inTheCall) links[peer]?.let { flagsChanged(it, u.inCall, known = true) }
                else peerLeft("the other person left the call")
                return
            }
        }
        // Every other session in the call (the other person's second device, this user's own other
        // device) is received as in a group call. Seen live: a phone that joined a one-to-one call
        // late showed one of the other person's two devices and never asked for the rest.
        groupRow(u, inTheCall)
    }

    /**
     * After an update whose `users` (everyone in the call) lists the other person on another
     * session but not on the adopted one: they moved (a second device, a new session), follow.
     */
    private fun followMovedPeer(users: List<HpbUser>) {
        val peer = peerSid ?: return
        if (users.isEmpty() || users.any { it.sessionId == peer }) return
        if (users.none { it.sessionId != peer && sessionUser[it.sessionId] == peerUserId && it.inCall and CallFlags.IN_CALL != 0 }) return
        peerLeft("the other person moved to another session")
    }

    /**
     * The adopted peer's session left the call or the conversation. That is also what a client
     * does that starts a new signaling session (the web app does on many changes), so wait 28 s
     * for the same person's next session in the call, as TalQ desktop does. A hangup hint ends
     * the call at once instead.
     */
    private fun peerLeft(why: String) {
        val old = peerSid ?: return
        val name = links[old]?.name.orEmpty()
        log("$why; waiting for them to come back")
        links[old]?.let { l ->
            l.cancelJobs()
            for (kind in l.handle.keys.toList()) engine.closeSubscriber(SubscriberKey(l.sid, kind))
        }
        links.remove(old)
        screenAsks.remove(old)
        peerSid = null
        peerGone = true
        startTimer(TimerKind.PeerGrace, PEER_GRACE_MS)
        // Already in the call on another session (a second device): take that one at once.
        val other = inCall.entries.firstOrNull { (sid, flags) ->
            sid != old && mayAdopt(sid) && sessionUser[sid] == peerUserId && flags and CallFlags.IN_CALL != 0
        }
        if (other != null) {
            if (name.isNotEmpty()) sessionName.getOrPut(other.key) { name }
            adopt(other.key, other.value, known = true)
        } else {
            publishParticipants()
            refreshState()
        }
    }

    /**
     * `GET call/{token}` while the join POST waits. Listed means the server wrote the join; it
     * may still be telling the signaling server (the slow part), and only that makes the call
     * work, so this is no confirmation: the wait for it is just extended once, to 95 s.
     */
    private fun joinListed(list: List<CallPeer>) {
        if (joined) return
        // The others may be listed too (their join is as slow): take them from the rows,
        // so the no-answer timer does not end a call that is only slow to confirm.
        peers(list)
        if (joinDeadlineExtended) return
        val own = ncSession ?: return
        if (list.none { it.ncSessionId == own }) return
        joinDeadlineExtended = true
        cancelTimer(TimerKind.JoinCheck)
        log("listed in the call; waiting for the signaling server")
        startTimer(TimerKind.JoinDeadline, LONG_JOIN_DEADLINE_MS)
        if (nobodyYet()) startTimer(TimerKind.Poll, POLL_MS)
    }

    /** The other person found by polling `GET call/{token}` (they were in the call before us). */
    private fun oneToOnePeers(list: List<CallPeer>) {
        if (peerSid != null) return
        val row = list.firstOrNull { it.actorType == "users" && it.actorId == peerUserId } ?: return
        // The row names a session we know: that one or none. A passed-over device is not taken back,
        // and no other session of theirs (perhaps not even in the call) is guessed in its place.
        val mapped = ncToHpb[row.ncSessionId]
        val sid = if (mapped != null) {
            mapped.takeIf { mayAdopt(it) } ?: return
        } else {
            sessionUser.entries.filter { it.value == peerUserId && mayAdopt(it.key) }.singleOrNull()?.key ?: return
        }
        if (row.displayName.isNotEmpty()) sessionName.getOrPut(sid) { row.displayName }
        // The poll has no flags: assume audio until the signaling server says otherwise.
        val flags = inCall[sid]?.takeIf { it != 0 } ?: (CallFlags.IN_CALL or CallFlags.WITH_AUDIO)
        adopt(sid, flags, known = inCall[sid]?.let { it != 0 } ?: false)
    }

    private fun adopt(sid: String, flags: Int, known: Boolean) {
        if (peerGone) {
            peerGone = false
            cancelTimer(TimerKind.PeerGrace)
        }
        cancelTimer(TimerKind.Poll)
        peerSid = sid
        // Received already as another device in the call: from now on the one the rules follow.
        val l = links[sid]?.also {
            cancelTimer(TimerKind.NoAnswer)
            log("the other person is in the call")
        } ?: newLink(sid)
        if (l.name.isEmpty()) l.name = peerUserId
        flagsChanged(l, flags, known)
        // The peer mark moved; flagsChanged does not publish when REST flags meet flags the server gave.
        publishParticipants()
        refreshState()
    }

    /**
     * [sid] may be taken as the other person (and counts as a device they are on): it did not leave
     * the room, and it was not passed over for never bringing media ([followMediaSender]) unless its
     * camera has connected since.
     */
    private fun mayAdopt(sid: String): Boolean = sid !in goneSessions && links[sid]?.passedOver != true

    /**
     * One-to-one: [l], another session of the other person, brings their camera while the adopted
     * session never has: an idle device whose flags claim media it never sends, or the half of a
     * reconnect that was left behind (TalQ desktop re-points the same way). From now on the rules
     * follow [l]: it counts as the answer, and its hang-up hint and its leaving end the call. The old
     * session stays as another device, passed over when it claimed media (see [mayAdopt]). The
     * caller publishes.
     */
    private fun followMediaSender(l: PeerLink) {
        if (oneToOne == null || sessionUser[l.sid] != peerUserId) return
        val old = peerSid
        if (old == null) {
            // In the grace after the device we followed went: their camera arriving from another of
            // their devices is them, before a roster row (which a quiet call may not send) says so.
            if (peerGone && l.sid !in goneSessions) adopt(l.sid, l.flags, known = l.flagsKnown)
            return
        }
        if (l.sid == old) return
        val adopted = links[old]
        if (adopted?.cameraArrived == true) return
        // Passed over only when the server said it sends something (an idle device's claim, never
        // made good): a session that honestly sends nothing (listening only) is still a device they
        // are on, and their hanging up on [l] follows them there as before.
        if (adopted != null && adopted.flagsKnown && adopted.flags and (CallFlags.WITH_AUDIO or CallFlags.WITH_VIDEO) != 0) {
            adopted.passedOver = true
        }
        peerSid = l.sid
        cancelTimer(TimerKind.NoAnswer)
        log("their media comes from another of their devices; following that one")
    }

    /** [sid] is the only session of the other person whose camera (and sound) arrive here now. */
    private fun onlyPeerMedia(sid: String): Boolean =
        links[sid]?.state?.get(StreamKind.Camera) == MediaConnection.Connected &&
            links.values.none { it.sid != sid && sessionUser[it.sid] == peerUserId && it.state[StreamKind.Camera] == MediaConnection.Connected }

    // ---------------------------------------------------------------- receiving

    /** Asks for [l]'s camera and microphone unless they are already coming or [l] sends none. */
    private fun requestCamera(l: PeerLink) {
        if (!waitingForMedia(l) || l.offerRequested) return
        l.offerRequests = 0
        sendRequestOffer(l)
    }

    private fun sendRequestOffer(l: PeerLink) {
        l.offerRequests++
        l.offerRequested = true
        l.earlyCameraRequest = !joined && !outgoing
        send(l.sid, "requestoffer", requestOffer(l.sid))
        log("asked for ${whose(l)} media (${l.offerRequests})")
        // The backend refuses it until the other side publishes: ask again until an offer comes.
        // A retry from an earlier request is recognised by its generation and dropped.
        retryOfferLater(l, ++l.offerGeneration)
    }

    private fun retryOfferLater(l: PeerLink, generation: Int, delayMs: Long = OFFER_RETRY_MS) {
        val cs = callScope ?: return
        l.retryJob?.cancel()
        l.retryJob = cs.launch {
            delay(delayMs)
            inbox.send(Input.OfferRetry(l.sid, generation))
        }
    }

    private fun offerRetry(sid: String, generation: Int) {
        val l = links[sid] ?: return
        if (generation != l.offerGeneration) return
        if (l.handle[StreamKind.Camera] != null || l.offerRequests >= MAX_OFFER_REQUESTS) {
            l.offerRequested = false
            return
        }
        // Signaling down: only the wait starts again, nothing is sent or counted. The socket keeps what
        // is sent for its resume, so every request made meanwhile would go out together on its return,
        // and each makes the media server build their subscriber anew.
        if (!signalingUp) retryOfferLater(l, generation) else sendRequestOffer(l)
    }

    /** Every offer is a new media-server handle: a new subscriber, answered with that offer's sid. */
    private suspend fun subscriberOffer(l: PeerLink, kind: StreamKind, s: HpbInbound.Signal) {
        val sdp = s.payload.str("sdp")
        if (!offerHasMedia(sdp)) {
            // Asked before their media was up: drop it and keep asking (the retry runs on).
            log("an offer without media; asking again")
            l.early.remove(s.sid)
            return
        }
        val key = SubscriberKey(l.sid, kind)
        l.handle[kind] = s.sid
        l.state[kind] = MediaConnection.New
        if (kind == StreamKind.Camera) {
            l.offerRequested = false
            l.earlyCameraRequest = false
            l.retryJob?.cancel()
            l.retryJob = null
            l.sentSubstream = -1
        } else {
            l.sharing = true
            // An offer this side asked for ends that request; any other one starts (or announces
            // again) a share, with a fresh budget of requests.
            val ask = screenAsks[l.sid]
            if (ask != null && ask.waiting) ask.waiting = false else screenAsks.remove(l.sid)
        }
        startStall(l, kind, s.sid)
        publishParticipants()
        val answer = try {
            engine.answerSubscriber(key, sdp, iceServers)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            resubscribe(l, kind, "their media could not be set up")
            return
        }
        send(l.sid, "answer", signal(l.sid, "answer", s.sid, roomType = kind.roomType, payload = sdpPayload("answer", answer)))
        log("${whose(l)} ${kind.name.lowercase()} offered, answered")
        if (kind == StreamKind.Screen && !takesMedia(answer)) {
            // libwebrtc turned the offer down: Android's hardware H264 decoders take packetization
            // mode 1 only, and the media server offers a screen without an H264 fmtp when its
            // sender's offer had none (TalQ desktop before 1.0.6). Asking again brings the same
            // offer, so nothing is asked until the share changes.
            l.stallJobs.remove(StreamKind.Screen)?.cancel()
            log("${whose(l)} screen comes in a format this phone cannot show")
        }
        l.early.remove(s.sid)?.forEach { remoteCandidate(key, it) }
        // Desktop's rejoin lesson: a screen offer from someone whose camera is not here asks for it too.
        if (kind == StreamKind.Screen) requestCamera(l)
    }

    /** The media server trickles a handle's candidates before its offer: keep a few until it comes. */
    private fun keepEarly(l: PeerLink, sid: String, payload: JsonObject) {
        if (sid.isEmpty()) return
        val list = l.early[sid] ?: run {
            if (l.early.size >= MAX_EARLY_SIDS) l.early.remove(l.early.keys.first())
            mutableListOf<JsonObject>().also { l.early[sid] = it }
        }
        if (list.size < MAX_EARLY_CANDIDATES) list += payload
    }

    // ---------------------------------------------------------------- sharing our screen
    //
    // The authority is TalQ for desktop (CallManager startScreenShare / stopScreenShare, Talk's web client): a second,
    // send-only publisher with roomType "screen", offered to our own session with `broadcaster` = our session; once
    // it is connected everyone in the call gets "sendoffer" (screen) and subscribes, and so does anyone who joins
    // later. Stopping says "unshareScreen" to everyone and to our own session (the server closes the publisher then).

    private suspend fun shareScreen() {
        if (_screen.value || !joined || ownId.isEmpty()) return
        // A screen is video: only where the call lets us send video.
        if (!rightsNow.video) {
            log("not sharing the screen: video is not allowed in this call")
            return
        }
        _screen.value = true
        screenAnswered = false
        screenUp = false
        val sid = maxOf(now(), lastPubSid + 1).toString()
        screenSid = sid
        val sdp = try {
            engine.createScreenOffer(iceServers)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            log("the screen could not be shared (${e::class.simpleName})")
            // Whatever the engine built before it failed (the capture itself) goes too.
            engine.closeScreen()
            _screen.value = false
            screenSid = null
            return
        }
        if (screenSid != sid) return
        send(
            ownId, "offer",
            signal(
                ownId, "offer", sid, roomType = StreamKind.Screen.roomType, payload = sdpPayload("offer", sdp),
                extra = mapOf("broadcaster" to ownId, "videocodec" to VIDEO_CODECS),
            ),
        )
        log("sharing the screen: offer sent")
    }

    /** [tell]: say so to everyone (not when the signaling session is gone and everything is rebuilt anyway). */
    private fun stopScreen(why: String, tell: Boolean = true) {
        if (!_screen.value) return
        _screen.value = false
        screenSid = null
        screenAnswered = false
        screenUp = false
        engine.closeScreen()
        if (tell && ownId.isNotEmpty()) {
            for (sid in links.keys + ownId) {
                send(sid, "unshareScreen", signal(sid, "unshareScreen", "", roomType = StreamKind.Screen.roomType, payload = EmptyJsonObject))
            }
        }
        log(why)
    }

    private suspend fun screenSignal(s: HpbInbound.Signal) {
        when (s.type) {
            "answer" -> if (screenSid != null && !screenAnswered) {
                screenAnswered = true
                try {
                    engine.setScreenAnswer(s.payload.str("sdp"))
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    stopScreen("the screen share was refused by the media server")
                }
            }
            "candidate" -> if (screenSid != null) {
                val c = s.payload.obj("candidate") ?: return
                val text = c.str("candidate")
                if (text.isNotEmpty()) engine.addScreenCandidate(text, c.str("sdpMid").ifEmpty { null }, c.int("sdpMLineIndex"))
            }
        }
    }

    private fun screenCandidate(c: LocalCandidate) {
        val sid = screenSid ?: return
        val roomType = StreamKind.Screen.roomType
        when (c) {
            is LocalCandidate.Candidate -> send(
                ownId, "candidate",
                signal(ownId, "candidate", sid, roomType = roomType, payload = buildJsonObject {
                    put("candidate", buildJsonObject {
                        put("candidate", c.candidate)
                        put("sdpMLineIndex", c.sdpMLineIndex)
                        put("sdpMid", c.sdpMid ?: "")
                    })
                }),
            )
            is LocalCandidate.End -> send(ownId, "endOfCandidates", signal(ownId, "endOfCandidates", sid, roomType = roomType, payload = EmptyJsonObject))
        }
    }

    private fun screenConnection(c: MediaConnection) {
        if (!_screen.value) return
        when (c) {
            MediaConnection.Connected -> if (!screenUp) {
                screenUp = true
                log("sharing the screen: connected")
                links.keys.forEach { tellScreen(it) }
            }
            MediaConnection.Failed -> stopScreen("the screen share ended")
            else -> Unit
        }
    }

    private fun tellScreen(sid: String) = send(sid, "sendoffer", sendOfferRequest(sid, StreamKind.Screen.roomType))

    private fun remoteCandidate(key: SubscriberKey?, payload: JsonObject) {
        val c = payload.obj("candidate") ?: return
        val text = c.str("candidate")
        if (text.isEmpty()) return
        engine.addRemoteCandidate(key, text, c.str("sdpMid").ifEmpty { null }, c.int("sdpMLineIndex"))
    }

    /**
     * Screen requests to one sharer: sent since their share started or their screen last connected,
     * the newest one's generation, an offer awaited; [held] = the handle already given a second wait.
     */
    private class ScreenAsk {
        var sent = 0
        var generation = 0
        var waiting = false
        var held: String? = null
    }

    /** Owned by the loop: screen requests per sharing session (see [askScreen]). */
    private val screenAsks = HashMap<String, ScreenAsk>()

    /** [l]'s screen share ended: its subscriber goes. */
    private fun screenEnded(l: PeerLink) {
        l.sharing = false
        l.stallJobs.remove(StreamKind.Screen)?.cancel()
        if (l.handle.remove(StreamKind.Screen) != null) engine.closeSubscriber(SubscriberKey(l.sid, StreamKind.Screen))
        l.state.remove(StreamKind.Screen)
        screenAsks.remove(l.sid)
        publishParticipants()
    }

    /**
     * Asks [l]'s publisher for their screen again, after its subscriber failed or never started (it
     * is closed by then). Without a `sid`: with the current offer's sid the server updates that
     * media-server handle in place (configure with update) and offers on it again, which only a
     * client that keeps its peer connection can take (the web client sends the sid only to
     * renegotiate a working connection); this engine answers every offer on a new peer connection,
     * whose ICE and DTLS that handle would not know. So each request makes the media server drop
     * the subscriber's handle and join on a new one: at most [MAX_SCREEN_REQUESTS] per share (renewed
     * when their screen connects or a share starts), and while no offer comes, asked again after
     * [OFFER_RETRY_MS] within that budget.
     */
    private fun askScreen(l: PeerLink, why: String) {
        if (!l.sharing) return
        val ask = screenAsks.getOrPut(l.sid) { ScreenAsk() }
        if (ask.sent >= MAX_SCREEN_REQUESTS) {
            ask.waiting = false
            log("$why; no more screen requests until their share starts again")
            return
        }
        ask.sent++
        ask.waiting = true
        send(l.sid, "requestoffer", requestOffer(l.sid, StreamKind.Screen.roomType))
        log("asked for ${whose(l)} screen (${ask.sent})")
        retryScreenLater(l, ++ask.generation)
    }

    private fun retryScreenLater(l: PeerLink, generation: Int) {
        val cs = callScope ?: return
        l.stallJobs.remove(StreamKind.Screen)?.cancel()
        l.stallJobs[StreamKind.Screen] = cs.launch {
            delay(OFFER_RETRY_MS)
            inbox.send(Input.ScreenRetry(l.sid, generation))
        }
    }

    /**
     * [l]'s screen ([handle]) did not connect within [SUBSCRIBER_STALL_MS] of its offer. Nothing under
     * way (the backend may trickle no candidates at all): asked again. ICE under way: one more wait
     * first, as each request rebuilds the subscriber on the media server and one torn down every 10 s
     * while still pairing may never connect (TalQ desktop's screen rebuild loop); libwebrtc mostly
     * reports Failed before the second wait ends, and that asks again by itself.
     */
    private fun screenStalled(l: PeerLink, handle: String) {
        if (l.state[StreamKind.Screen] == MediaConnection.Connecting) {
            val ask = screenAsks.getOrPut(l.sid) { ScreenAsk() }
            if (ask.held != handle) {
                ask.held = handle
                log("receiving ${whose(l)} screen: still connecting")
                startStall(l, StreamKind.Screen, handle)
                return
            }
        }
        resubscribe(l, StreamKind.Screen, "receiving their screen did not connect")
    }

    /** No screen offer came after a request: asked again, within the budget. */
    private fun screenRetry(sid: String, generation: Int) {
        val l = links[sid] ?: return
        val ask = screenAsks[sid] ?: return
        if (generation != ask.generation || !ask.waiting || l.handle[StreamKind.Screen] != null) return
        // Signaling down: as offerRetry, only the wait starts again. Requests queued for the resume would
        // come back as offers one after another, the later ones taken as a new share with a new budget:
        // the rebuild churn this budget is there to stop.
        if (!signalingUp) retryScreenLater(l, generation) else askScreen(l, "no screen offer came")
    }

    private fun startStall(l: PeerLink, kind: StreamKind, handle: String) {
        val cs = callScope ?: return
        l.stallJobs.remove(kind)?.cancel()
        l.stallJobs[kind] = cs.launch {
            delay(SUBSCRIBER_STALL_MS)
            inbox.send(Input.Stall(l.sid, kind, handle))
        }
    }

    /** The engine's connection states; a failed subscriber is rebuilt for that person only. */
    private fun subscriberStates(map: Map<SubscriberKey, MediaConnection>) {
        var changed = false
        for (l in links.values.toList()) {
            for (kind in StreamKind.entries) {
                if (l.handle[kind] == null) continue
                val c = map[SubscriberKey(l.sid, kind)] ?: continue
                if (l.state[kind] == c) continue
                l.state[kind] = c
                changed = true
                log("receiving ${kind.name.lowercase()} from ${who(l)}: ${c.name.lowercase()}")
                when (c) {
                    MediaConnection.Connected -> {
                        l.stallJobs.remove(kind)?.cancel()
                        // A working connection earns a fresh budget (desktop does the same): a long
                        // meeting must not use up a flaky person's rebuilds for good.
                        l.rebuilds = 0
                        if (kind == StreamKind.Camera) {
                            l.cameraArrived = true
                            l.passedOver = false
                            followMediaSender(l)
                            selectStream(l)
                        }
                        // Their screen arrived: its requests start over.
                        if (kind == StreamKind.Screen) screenAsks.remove(l.sid)
                    }
                    MediaConnection.Failed -> resubscribe(l, kind, "receiving media failed")
                    else -> Unit
                }
            }
        }
        if (changed) {
            publishParticipants()
            refreshState()
        }
    }

    /**
     * Their camera subscriber is connected and they say their microphone is on, yet no sound came for
     * 5 s: what it receives may be gone on the media server. A phone that changed network (Wi-Fi to
     * mobile data and back) publishes anew, and the server closes the old stream without telling
     * anyone who receives it, so the call stays silent one way until it is hung up (seen live).
     *
     * A silence counts from the latest of: the last packet, their microphone coming on (a browser
     * sends nothing while muted) and their camera connecting, and it must last [SILENCE_HELD_MS] past
     * the engine's 5 s, which leaves a sender that keeps its stream (a restart) time to come back by
     * itself. Then their camera is asked for again, ever less often ([SILENT_ASK_GAPS_MS]) and
     * [SILENT_ASK_GAPS_MS].size times at most, until sound comes again. The request waits until the
     * old subscriber has been let go, or the server would hand it to that one again. Nothing is done
     * while the signaling is down (the resume rebuilds what failed).
     */
    private fun receivedSound(sound: ReceivedSound) {
        val t = now()
        for (key in sound.heard) links[key.sid]?.silentAsks = 0
        for (l in links.values) {
            l.audioOnAt = if (!l.audio) 0L else l.audioOnAt.takeIf { it != 0L } ?: t
            l.cameraUpAt = if (l.state[StreamKind.Camera] != MediaConnection.Connected) 0L else l.cameraUpAt.takeIf { it != 0L } ?: t
            l.silentSince = if (SubscriberKey(l.sid, StreamKind.Camera) !in sound.silent) 0L else l.silentSince.takeIf { it != 0L } ?: t
        }
        if (!joined || !signalingUp) return
        for (l in links.values.toList()) {
            if (l.silentSince == 0L || l.audioOnAt == 0L || l.cameraUpAt == 0L) continue
            if (t - l.silentSince < SILENCE_HELD_MS || t - maxOf(l.audioOnAt, l.cameraUpAt) < SILENCE_COUNTS_MS) continue
            if (l.silentAsks >= SILENT_ASK_GAPS_MS.size || t - l.silentAskAt < SILENT_ASK_GAPS_MS[l.silentAsks]) continue
            l.silentAsks++
            l.silentAskAt = t
            l.silentSince = 0L
            resubscribe(l, StreamKind.Camera, "no sound from them although their microphone is on (ask ${l.silentAsks})", SILENT_ASK_DELAY_MS)
        }
    }

    /**
     * The engine's video statistics go to the call log (one line per round that has any, people as
     * "them" / "person N"). A person whose camera is on, whose picture froze (video packets come, nothing
     * is decoded), has their camera asked for again: once per [FROZEN_ASK_GAP_MS], [MAX_FROZEN_ASKS]
     * times in a row at most until frames are decoded again, as for a silence (the request waits until
     * the old subscriber has been let go). Nothing is done while the signaling is down.
     */
    private fun receivedVideo(video: ReceivedVideo) {
        val parts = buildList {
            video.sent?.let { add("sent $it") }
            for ((key, line) in video.received) links[key.sid]?.let { add("from ${who(it)} $line") }
        }
        if (parts.isNotEmpty()) log("video: ${parts.joinToString("; ")}")
        for (key in video.decoding) links[key.sid]?.frozenAsks = 0
        if (!joined || !signalingUp) return
        val t = now()
        for (key in video.frozen) {
            if (key.kind != StreamKind.Camera) continue
            val l = links[key.sid] ?: continue
            // Their camera is on, and their flags say they send: the request after the drop goes out.
            if (!l.video || l.flags and (CallFlags.WITH_AUDIO or CallFlags.WITH_VIDEO) == 0) continue
            if (l.handle[StreamKind.Camera] == null || l.frozenAsks >= MAX_FROZEN_ASKS) continue
            if (l.frozenAskAt != 0L && t - l.frozenAskAt < FROZEN_ASK_GAP_MS) continue
            l.frozenAsks++
            l.frozenAskAt = t
            resubscribe(l, StreamKind.Camera, "${whose(l)} picture froze: video comes but nothing is decoded (ask ${l.frozenAsks})", SILENT_ASK_DELAY_MS)
        }
    }

    /** Asks [l]'s publisher for the layer the call screen wants, once per change. */
    private fun selectStream(l: PeerLink) {
        val handle = l.handle[StreamKind.Camera] ?: return
        if (l.sentSubstream == l.wantedSubstream) return
        l.sentSubstream = l.wantedSubstream
        send(l.sid, "selectStream", signal(l.sid, "selectStream", handle, payload = buildJsonObject {
            put("substream", l.wantedSubstream)
            put("temporal", 2)
        }))
    }

    /**
     * Drops [l]'s [kind] subscriber and asks again (8 times per person at most). [askAfterMs]: the
     * camera is asked for only that long after the old subscriber was dropped, not at once.
     */
    private fun resubscribe(l: PeerLink, kind: StreamKind, why: String, askAfterMs: Long = 0) {
        l.stallJobs.remove(kind)?.cancel()
        if (l.handle[kind] == null) return
        if (l.rebuilds >= MAX_SUBSCRIBER_REBUILDS) {
            log("$why; no more attempts to receive from them")
            return
        }
        l.rebuilds++
        log("$why; asking for their media again")
        l.handle.remove(kind)
        l.state.remove(kind)
        engine.closeSubscriber(SubscriberKey(l.sid, kind))
        publishParticipants()
        when (kind) {
            StreamKind.Camera -> {
                l.offerRequested = false
                if (askAfterMs <= 0) {
                    requestCamera(l)
                } else if (waitingForMedia(l)) {
                    // As requestCamera, only later: the retry sends the first request.
                    l.offerRequested = true
                    l.offerRequests = 0
                    retryOfferLater(l, ++l.offerGeneration, askAfterMs)
                }
            }
            StreamKind.Screen -> askScreen(l, why)
        }
    }

    private fun remoteStatus(s: RemoteStatus) {
        val l = links[s.sid] ?: return
        when (s.type) {
            "audioOn" -> l.audio = true
            "audioOff" -> {
                l.audio = false
                l.speaking = false
            }
            "videoOn" -> l.video = true
            "videoOff" -> l.video = false
            "speaking" -> l.speaking = true
            "stoppedSpeaking" -> l.speaking = false
            else -> return
        }
        publishParticipants()
    }

    // ---------------------------------------------------------------- signaling in

    private suspend fun hpbEvent(e: HpbInbound) {
        when (e) {
            is HpbInbound.ParticipantsUpdate -> {
                // The edges first (a leaver is only there), then everyone in the call.
                roster(e.changed)
                roster(e.users)
                if (oneToOne != null) followMovedPeer(e.users)
                reconcileAfterReset(e.users)
            }
            is HpbInbound.RoomJoined -> for (j in e.entries) {
                goneSessions -= j.sessionId
                if (j.userId.isNotEmpty()) sessionUser[j.sessionId] = j.userId
                if (j.ncSessionId.isNotEmpty()) ncToHpb[j.ncSessionId] = j.sessionId
                if (j.displayName.isNotEmpty()) sessionName[j.sessionId] = j.displayName
                links[j.sessionId]?.let { l ->
                    if (l.name.isEmpty() && j.displayName.isNotEmpty()) l.name = j.displayName
                    if (l.userId.isEmpty() && j.userId.isNotEmpty()) l.userId = j.userId
                    publishParticipants()
                }
            }
            is HpbInbound.RoomLeft -> {
                // Gone for good first: the one-to-one failover must not take a session leaving in
                // the same event.
                for (sid in e.sessionIds) {
                    inCall.remove(sid)
                    goneSessions += sid
                }
                for (sid in e.sessionIds) {
                    if (sid == peerSid) peerLeft("the other person left the conversation")
                    else links[sid]?.let { dropLink(it, "someone left the conversation") }
                }
            }
            is HpbInbound.Signal -> signalIn(e)
            is HpbInbound.RoomAck -> if (awaitingRoomAck && e.roomId == token) {
                awaitingRoomAck = false
                log("back in the room; joining the call again")
                rejoin()
            }
            is HpbInbound.Error -> hpbError(e)
            is HpbInbound.ForceMute -> if (e.peerId == ownId && micOn) {
                log("a moderator muted the microphone")
                microphone(false)
            }
            is HpbInbound.CallEndedForEveryone -> if (e.roomId == token && joined) {
                if (oneToOne != null) end(CallEndReason.PeerHungUp, "the call was ended for everyone")
                else end(CallEndReason.EndedForEveryone, "the call was ended for everyone")
            }
            HpbInbound.Bye -> log("the signaling server ended the session")
            else -> Unit
        }
    }

    /**
     * `not_allowed` names no session: the pending requests are simply asked again by their own
     * retries (never counted against one person). A refused publisher in a group call leaves the
     * user listening, with a notice; it is never offered again in a loop.
     */
    private suspend fun hpbError(e: HpbInbound.Error) {
        log("signaling error: ${e.code}")
        if (awaitingRoomAck) {
            // The conversation's session on the server ran out while this phone was away: a new one.
            awaitingRoomAck = false
            reenteredRoom = true
            log("the room was refused; entering the conversation again")
            reenterRoom()
            return
        }
        if (e.message.contains("publish", ignoreCase = true) && pubSid != null && !pubAnswered) {
            if (pubRestart) {
                // The restart of a publisher the server had accepted: not a refusal of this user's sending.
                pubAnswered = true
                if (pubState == MediaConnection.Connected) {
                    pubRestart = false
                    cancelTimer(TimerKind.PublishDeadline)
                    log("restarting what we send was refused; sending goes on as it was")
                } else {
                    republish("restarting what we send was refused")
                }
                return
            }
            // The server answers offers in order: this refuses the oldest one still open. Seen live: a call
            // started with the conversation's old rights (video), the server's own rights (audio only) came
            // and the phone offered audio only; then the refusal of the first offer arrived.
            if (supersededOffers > 0) {
                supersededOffers--
                log("an earlier offer was refused; the current one waits for its answer")
                return
            }
            if (earlyOffer) {
                // The offer made before the join was confirmed: not a refusal of this user's sending.
                earlyOffer = false
                pubSid = null
                cancelTimer(TimerKind.PublishDeadline)
                log("the early offer was refused; offering again in the call")
                if (joined) publish()
                return
            }
            _notice.value = REFUSED_NOTICE
            if (oneToOne == null) {
                pubGivenUp = true
                stopSending()
                engine.closePublisher()
                pubSid = null
                cancelTimer(TimerKind.PublishDeadline)
                cancelTimer(TimerKind.Republish)
                pubRebuildPending = false
                if (reconnecting && signalingUp) {
                    reconnecting = false
                    cancelTimer(TimerKind.Reconnect)
                }
                refreshState()
            }
        }
        if (e.code == "not_allowed" && !e.message.contains("publish", ignoreCase = true)) {
            // The error has no peer id. Only attribute it when one early camera request is pending.
            val early = links.values.filter { it.offerRequested && it.earlyCameraRequest }
            if (early.size == 1) {
                val l = early.single()
                l.retryJob?.cancel()
                l.retryJob = null
                l.offerRequested = false
                l.earlyCameraRequest = false
                ++l.offerGeneration
                if (joined) requestCamera(l)
            }
        }
    }

    private suspend fun signalIn(s: HpbInbound.Signal) {
        val from = s.senderSessionId
        if (ownId.isNotEmpty() && from == ownId) {
            if (s.roomType == StreamKind.Screen.roomType) {
                screenSignal(s)
                return
            }
            when (s.type) {
                // Any sid: a stock backend keeps answering a rebuilt publisher with the first sid.
                "answer" -> if (pubSid != null && !pubAnswered) {
                    pubAnswered = true
                    earlyOffer = false
                    log("sending: answer arrived")
                    supersededOffers = 0
                    try {
                        engine.setPublisherAnswer(s.payload.str("sdp"))
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        republish("the media server's answer could not be used")
                    }
                }
                "candidate" -> remoteCandidate(null, s.payload)
            }
            return
        }
        if (from.isEmpty()) return
        if (oneToOne != null && s.type == "hangup") {
            oneToOneHangup(from)
            return
        }
        val l = links[from] ?: run {
            // A group call: someone the roster has not shown yet but who is in the call (a screen
            // offer can come first).
            if (oneToOne != null || from in goneSessions) return
            val flags = inCall[from]?.takeIf { it and CallFlags.IN_CALL != 0 } ?: return
            newLink(from).also { flagsChanged(it, flags, known = true) }
        }
        val kind = StreamKind.of(s.roomType) ?: return
        when (s.type) {
            "offer" -> subscriberOffer(l, kind, s)
            "candidate" -> {
                if (s.sid.isNotEmpty() && s.sid == l.handle[kind]) remoteCandidate(SubscriberKey(l.sid, kind), s.payload)
                else keepEarly(l, s.sid, s.payload)
            }
            "mute", "unmute" -> {
                val on = s.type == "unmute"
                when (s.payload.str("name")) {
                    "audio" -> {
                        l.audio = on
                        if (!on) l.speaking = false
                    }
                    "video" -> l.video = on
                }
                publishParticipants()
            }
            "unshareScreen" -> screenEnded(l)
            "raiseHand" -> {
                l.handRaised = s.payload.bool("state")
                publishParticipants()
            }
        }
    }

    private fun oneToOneHangup(from: String) {
        if (!isPeerSession(from)) return
        // Another session of theirs still in the call; one passed over for never bringing media is no
        // device they are on (without this the call followed it and stayed "active" with nobody).
        val elsewhere = inCall.entries.any { (sid, flags) ->
            sid != from && mayAdopt(sid) && sessionUser[sid] == peerUserId && flags and CallFlags.IN_CALL != 0
        }
        when {
            !elsewhere -> end(CallEndReason.PeerHungUp, "the other person hung up")
            // They hung up on one device but are still in the call on another: follow them.
            from == peerSid -> peerLeft("the other person left on one device")
            // Not the adopted session, but the only one of theirs whose media arrives here (the adopted
            // one brought media once and has none now: the half of a reconnect left behind). Taken as
            // from the other person, and nothing of theirs carries the call to follow. A device of theirs
            // still joining at that moment is not waited for; TalQ desktop ends on a hint from any of
            // their devices.
            onlyPeerMedia(from) -> end(CallEndReason.PeerHungUp, "the other person hung up on the device that carried the call")
        }
    }

    private fun isPeerSession(sid: String): Boolean = sid.isNotEmpty() && (sid == peerSid || sessionUser[sid] == peerUserId)

    // ---------------------------------------------------------------- signaling and media state

    private suspend fun signaling(st: HpbState) {
        when (st) {
            is HpbState.Ready -> {
                signalingUp = true
                // Back after an outage: the media gets its own time, however late it is.
                if (reconnecting && oneToOne == null) startTimer(TimerKind.Reconnect, RECONNECT_MS)
                // Every call goes through the media server: without one, an offer to our own
                // session is dropped without an answer.
                if (st.features.isNotEmpty() && "mcu" !in st.features) {
                    end(CallEndReason.NoHpb, "the signaling server has no media server")
                    return
                }
                when {
                    ownId.isEmpty() -> setOwn(st.sessionId)
                    st.sessionId != ownId -> sessionReset(st.sessionId)
                    else -> resumed()
                }
            }
            HpbState.Resuming, HpbState.Connecting -> if (inRoom) {
                val wasUp = signalingUp
                signalingUp = false
                signalingDropped = true
                // A join that was on its way is lost with the connection.
                if (rejoining) {
                    cancelTimer(TimerKind.JoinDeadline)
                    cancelTimer(TimerKind.JoinCheck)
                }
                // Reconnecting already (the media went first): from now on it is an outage.
                if (reconnecting && wasUp) startTimer(TimerKind.Reconnect, reconnectWindow())
                enterReconnecting("the signaling connection dropped")
            }
            is HpbState.Failed -> end(CallEndReason.Failed, "signaling failed")
            HpbState.Disconnected -> Unit
        }
    }

    /**
     * The same signaling session is back: the room and the call are still joined. A drop is
     * usually a network change, which breaks the media paths too: whatever is not connected now
     * is built again at once instead of waiting for ICE to give up.
     */
    private suspend fun resumed() {
        if (rejoining && !joined) {
            // Dropped again on the way back in: whatever was under way may be lost.
            signalingDropped = false
            if (awaitingRoomAck) {
                awaitingRoomAck = false
                reenterRoom()
            } else {
                rejoin()
            }
            return
        }
        if (signalingDropped && joined && networkMoved) {
            signalingDropped = false
            moveToNewNetwork()
        } else if (signalingDropped && joined) {
            signalingDropped = false
            // A restart that was answered is over: this drop is a new break and may restart again. One
            // still waiting may be answered on the resumed socket: it keeps its time (a deadline that
            // ran out meanwhile left pubRebuildPending, and the republish goes ahead).
            if (pubRestart && pubAnswered) pubRestart = false
            if (pubRestart && !pubRebuildPending && pubState != MediaConnection.Connected) {
                startTimer(TimerKind.PublishDeadline, RESTART_DEADLINE_MS)
            } else if (pubRebuildPending || (pubSid != null && pubState != MediaConnection.Connected)) {
                pubAttempts = 0
                republish("the signaling connection came back")
            }
            for (l in links.values.toList()) for (kind in StreamKind.entries) {
                if (l.handle[kind] != null && l.state[kind] != MediaConnection.Connected) resubscribe(l, kind, "the signaling connection came back")
            }
        }
        refreshState()
    }

    /** A new signaling session: the connection joins the room again; then the call, silently. */
    private fun sessionReset(newId: String) {
        setOwn(newId)
        enterReconnecting("the signaling session was lost")
        inCall.clear()
        joined = false
        rejoining = true
        reenteredRoom = false
        lastJoinSilent = true
        pubSid = null
        // Refusals of the old session's offers never reach the new one.
        supersededOffers = 0
        // Every person stays as a tile; what was received from them is built again after the re-join.
        for (l in links.values) {
            l.cancelJobs()
            l.handle.clear()
            l.state.clear()
            l.early.clear()
            l.offerRequested = false
            l.sentSubstream = -1
            l.silentAsks = 0
            l.silentSince = 0L
        }
        // The old session's screen requests are void.
        screenAsks.clear()
        publishParticipants()
        signalingDropped = false
        networkMoved = false
        pubRebuildPending = false
        pubRestart = false
        pubAttempts = 0
        cancelTimer(TimerKind.PublishDeadline)
        cancelTimer(TimerKind.Republish)
        cancelTimer(TimerKind.PublishStall)
        if (_screen.value) stopScreen("the call was reconnected; the screen share ended", tell = false)
        engine.rebuild()
        awaitingRoomAck = true
        reconcileRoster = true
    }

    /** What we send. A failed publisher is replaced (Reconnecting meanwhile, 45 s at most). */
    private suspend fun publisherState(c: MediaConnection) {
        if (pubState != c) log("sending: ${c.name.lowercase()}")
        // Connected, then not (ICE "disconnected"): the path is gone more often than not. Restarted
        // after a moment instead of after ICE gives up (10 s and more).
        if (pubState == MediaConnection.Connected && c == MediaConnection.Connecting) startTimer(TimerKind.PublishStall, PUBLISH_STALL_MS)
        pubState = c
        when (c) {
            MediaConnection.Connected -> {
                cancelTimer(TimerKind.PublishStall)
                // The old path came back before a restart was answered: the restart keeps its deadline.
                if (!pubRestart || pubAnswered) {
                    cancelTimer(TimerKind.PublishDeadline)
                    pubRestart = false
                }
                pubAttempts = 0
                pubRebuildPending = false
                refreshState()
            }
            // A restart under way has its own deadline.
            MediaConnection.Failed -> if (pubSid != null && !(pubRestart && !pubAnswered)) republish("sending media failed")
            else -> Unit
        }
    }

    /**
     * A new publisher. Not while the signaling is down (it is remembered and done on its
     * return), not twice within 5 s (done when the 5 s are up), and 4 tries in a row at most:
     * then a one-to-one call ends, a group call goes on with the user listening.
     */
    private suspend fun republish(why: String) {
        if (!joined) return
        if (!rightsNow.any || pubGivenUp) {
            publish()
            refreshState()
            return
        }
        if (!signalingUp) {
            pubRebuildPending = true
            enterReconnecting(why)
            return
        }
        if (restartPublisher(why)) {
            pubRebuildPending = false
            cancelTimer(TimerKind.Republish)
            return
        }
        val wait = REPUBLISH_GAP_MS - (now() - lastPublishAt)
        if (wait > 0) {
            pubRebuildPending = true
            startTimer(TimerKind.Republish, wait)
            return
        }
        if (pubAttempts >= MAX_PUBLISH_ATTEMPTS) {
            if (oneToOne != null) {
                end(CallEndReason.Failed, "sending media did not connect")
            } else {
                log("$why; sending gave up, listening")
                pubGivenUp = true
                _notice.value = GAVE_UP_NOTICE
                stopSending()
                publish()
                if (reconnecting && signalingUp) {
                    reconnecting = false
                    cancelTimer(TimerKind.Reconnect)
                }
                refreshState()
            }
            return
        }
        enterReconnecting(why)
        publish()
    }

    /**
     * Own permissions from a participants update: when they change, publish again with what is
     * left (or stop sending), once.
     */
    private suspend fun ownPermissions(r: PublishRights) {
        if (r == rightsNow) return
        log("what this phone may send changed")
        rightsNow = r
        _rights.value = r
        // A moderator took video away: a screen is video too, it stops at once.
        if (!r.video && _screen.value) stopScreen("no longer allowed to share the screen")
        _notice.value = noticeFor(r)
        if (!r.audio && micOn) {
            micOn = false
            _microphone.value = false
        }
        if (!r.video && camOn) {
            camOn = false
            _camera.value = false
        }
        pubGivenUp = false
        if (joined) {
            pubAttempts = 0
            updateFlags()
            publish()
            refreshState()
        }
    }

    /**
     * The call counts as up once what we send is connected (the others can hear us), or at once
     * when this phone only listens; the call screen tells when nothing arrives from someone.
     */
    private fun mediaUp(): Boolean = pubSid == null || pubState == MediaConnection.Connected

    private fun enterReconnecting(why: String) {
        if (reconnecting) return
        reconnecting = true
        log("reconnecting: $why")
        setState(CallState.Reconnecting)
        startTimer(TimerKind.Reconnect, reconnectWindow())
    }

    /** A group call goes on without this phone, so an outage may last; one other person gives up after 28 s. */
    private fun reconnectWindow(): Long = if (oneToOne == null && !signalingUp) OUTAGE_MS else RECONNECT_MS

    private fun refreshState() {
        if (reconnecting && signalingUp && joined && mediaUp()) {
            reconnecting = false
            cancelTimer(TimerKind.Reconnect)
            log("reconnected")
        }
        if (reconnecting || peerGone) {
            setState(CallState.Reconnecting)
            return
        }
        setState(
            when {
                !joined -> CallState.Connecting
                nobodyYet() -> if (outgoing || oneToOne == null) CallState.WaitingForPeer else CallState.Connecting
                mediaUp() -> CallState.Active(activeSince ?: now().also { activeSince = it })
                else -> CallState.Connecting
            },
        )
    }

    private fun publishParticipants() {
        silenceOwnDevices()
        _participants.value = links.values.map { it.participant(peer = it.sid == peerSid) }
    }

    /**
     * This user's own other devices in the call (desktop, web, a second phone) are received for their
     * picture, as TalQ desktop and the web client do, but their sound is not played: it is this user's
     * own microphone, mostly in the same room, and played here it closes an echo loop (that
     * microphone, this speaker, that microphone again) no echo canceller covers, as each knows only its
     * own playback. Run with every publish and when our own row names us, so a session whose user, or
     * this user, becomes known late is silenced then. Only a session of this user's is: never the
     * other person, and never one whose user is not known ("" never matches).
     */
    private fun silenceOwnDevices() {
        val me = ownUser
        if (me.isEmpty()) return
        for (l in links.values) {
            val user = sessionUser[l.sid].orEmpty()
            val own = user == me && user != peerUserId && l.sid != peerSid
            if (own == l.ownDevice) continue
            l.ownDevice = own
            engine.setSubscriberAudio(l.sid, !own)
            log(if (own) "${whose(l)} sound is not played: another device of this user" else "${whose(l)} sound is played")
        }
    }

    // ---------------------------------------------------------------- local side

    private fun localCandidate(c: LocalCandidate) {
        if (c.peerSessionId == null && c.kind == StreamKind.Screen) {
            screenCandidate(c)
            return
        }
        val to: String
        val sid: String
        if (c.peerSessionId == null) {
            to = ownId
            sid = pubSid ?: return
        } else {
            to = c.peerSessionId ?: return
            val l = links[to] ?: return
            sid = l.handle[c.kind] ?: return
        }
        val roomType = if (c.peerSessionId == null) StreamKind.Camera.roomType else c.kind.roomType
        when (c) {
            is LocalCandidate.Candidate -> send(
                to, "candidate",
                signal(to, "candidate", sid, roomType = roomType, payload = buildJsonObject {
                    put("candidate", buildJsonObject {
                        put("candidate", c.candidate)
                        put("sdpMLineIndex", c.sdpMLineIndex)
                        put("sdpMid", c.sdpMid ?: "")
                    })
                }),
            )
            is LocalCandidate.End -> send(to, "endOfCandidates", signal(to, "endOfCandidates", sid, roomType = roomType, payload = EmptyJsonObject))
        }
    }

    /** Listening from now on: the microphone and camera show off and the server is told. */
    private fun stopSending() {
        micOn = false
        camOn = false
        _microphone.value = false
        _camera.value = false
        engine.setLocalAudio(false)
        engine.setLocalVideo(false)
        if (joined) updateFlags()
    }

    private fun microphone(on: Boolean) {
        if (on && (!rightsNow.audio || pubGivenUp)) {
            _notice.value = if (pubGivenUp) _notice.value else noticeFor(rightsNow)
            return
        }
        micOn = on
        _microphone.value = on
        engine.setLocalAudio(on)
        engine.sendStatus(if (on) "audioOn" else "audioOff")
        announce(on, "audio")
    }

    private fun camera(on: Boolean) {
        if (on && (!rightsNow.video || pubGivenUp)) {
            if (!pubGivenUp) _notice.value = VIDEO_NOT_ALLOWED
            return
        }
        camOn = on
        _camera.value = on
        engine.setLocalVideo(on)
        engine.sendStatus(if (on) "videoOn" else "videoOff")
        announce(on, "video")
    }

    private fun hand(up: Boolean) {
        if (_hand.value == up) return
        _hand.value = up
        handAt = now()
        links.keys.forEach { tellHand(it) }
    }

    /** Once per change and per new person: Talk on the web says "... raised their hand" each time. Both fields are needed. */
    private fun tellHand(sid: String) = send(
        sid, "raiseHand",
        signal(sid, "raiseHand", "", payload = buildJsonObject {
            put("state", _hand.value)
            put("timestamp", handAt)
        }),
    )

    /** Tells everyone in the call (signaling) and the server (the call flags). */
    private fun announce(on: Boolean, name: String) {
        val type = if (on) "unmute" else "mute"
        for (sid in links.keys) send(sid, type, signal(sid, type, "", payload = buildJsonObject { put("name", name) }))
        if (joined) updateFlags()
    }

    private fun updateFlags() {
        val flags = flags()
        postedFlags = flags
        callScope?.launch {
            try {
                client.updateCallFlags(token, flags)
            } catch (e: TalkError) {
                log("updating the call flags failed (${e::class.simpleName})")
            }
        }
    }

    private fun flags(): Int = CallFlags.IN_CALL or
        (if (micOn && rightsNow.audio) CallFlags.WITH_AUDIO else 0) or
        (if (camOn && rightsNow.video) CallFlags.WITH_VIDEO else 0)

    // ---------------------------------------------------------------- timers

    private suspend fun timer(kind: TimerKind) {
        when (kind) {
            TimerKind.NoAnswer -> if (peerSid == null) {
                if (outgoing) end(CallEndReason.NoAnswer, "nobody answered")
                else end(CallEndReason.PeerHungUp, "the caller is not in the call")
            }
            TimerKind.Alone -> if (links.isEmpty()) end(CallEndReason.Alone, "nobody else was in the call")
            TimerKind.JoinDeadline -> if (!joined) end(CallEndReason.Failed, "joining the call got no answer")
            TimerKind.JoinCheck -> if (!joined) {
                callScope?.launch {
                    try {
                        inbox.send(Input.JoinListed(client.callPeers(token)))
                    } catch (e: TalkError) {
                        // The next check tries again.
                    }
                }
                startTimer(TimerKind.JoinCheck, POLL_MS)
            }
            TimerKind.Poll -> if ((joined || joinDeadlineExtended) && pollWanted()) {
                callScope?.launch {
                    try {
                        inbox.send(Input.Peers(client.callPeers(token)))
                    } catch (e: TalkError) {
                        // The next poll tries again.
                    }
                }
                startTimer(TimerKind.Poll, POLL_MS)
            }
            TimerKind.Reconnect -> if (reconnecting) end(CallEndReason.Failed, "could not reconnect")
            TimerKind.PublishDeadline -> when {
                pubSid != null && pubState != MediaConnection.Connected -> republish("sending media did not connect in time")
                pubRestart && !pubAnswered -> {
                    // Sending works on the old path; the restart got no answer and is let go.
                    pubAnswered = true
                    pubRestart = false
                    log("the restart got no answer; sending goes on as it was")
                }
            }
            TimerKind.Republish -> if (pubRebuildPending) republish("sending media failed")
            TimerKind.PeerGrace -> if (peerGone) end(CallEndReason.PeerHungUp, "the other person did not come back")
            TimerKind.PublishStall -> if (pubSid != null && pubState == MediaConnection.Connecting && pubAnswered && !pubRestart) {
                republish("sending media is interrupted")
            }
        }
    }

    private fun startTimer(kind: TimerKind, millis: Long) {
        val cs = callScope ?: return
        timers.remove(kind)?.cancel()
        timers[kind] = cs.launch {
            delay(millis)
            inbox.send(Input.Timer(kind))
        }
    }

    private fun cancelTimer(kind: TimerKind) {
        timers.remove(kind)?.cancel()
    }

    // ---------------------------------------------------------------- helpers and the end

    private fun setOwn(id: String) {
        ownId = id
        _ownSessionId.value = id
    }

    private fun send(to: String, type: String, text: String) {
        val c = hpb ?: return
        if (to.isEmpty()) return
        c.enqueue(text)
        _sent.tryEmit(SentSignal(type, to))
    }

    private fun setState(s: CallState) {
        while (true) {
            val cur = _state.value
            if (cur is CallState.Ended || cur == s) return
            if (_state.compareAndSet(cur, s)) {
                if (cur::class != s::class) log("state: " + stateName(s))
                return
            }
        }
    }

    /** Spelt out: a shrunk build renames the classes. */
    private fun stateName(s: CallState): String = when (s) {
        CallState.Connecting -> "connecting"
        CallState.WaitingForPeer -> "waiting for the other side"
        is CallState.Active -> "in the call with someone"
        CallState.Reconnecting -> "reconnecting"
        is CallState.Ended -> "ended"
    }

    /** Who a link is in the call log: never a name or an id. */
    private fun who(l: PeerLink): String = if (oneToOne != null && l.sid == peerSid) "them" else "person ${l.number}"
    private fun whose(l: PeerLink): String = if (oneToOne != null && l.sid == peerSid) "their" else "person ${l.number}'s"

    /** Ends the call once (the first reason wins) and tears everything down beside the caller. */
    private fun end(reason: CallEndReason, why: String) {
        while (true) {
            val cur = _state.value
            if (cur is CallState.Ended) return
            if (_state.compareAndSet(cur, CallState.Ended(reason))) break
        }
        log("call ended: $reason ($why)")
        // The capture itself ends with the engine (teardown closes it).
        _screen.value = false
        teardownScope.launch { teardown(hint = reason == CallEndReason.HungUp && oneToOne != null) }
    }

    /**
     * Leaves everything, in this order: the hangup hint to the other person (one-to-one only), the
     * media, the call (3 tries, 2 s apart, also when the join was never confirmed), the room, the
     * conversation, the signaling session.
     */
    private suspend fun teardown(hint: Boolean) {
        try {
            lifecycle.withLock {
                setupJob?.cancelAndJoin()
                loopJob?.cancelAndJoin()
                reenterJob?.cancelAndJoin()
            }
            timers.values.forEach { it.cancel() }
            timers.clear()
            links.values.forEach { it.cancelJobs() }
            val c = hpb
            val me = sessionUser[ownId]
            // We moved the call to another device of ours: the other person must not hang up.
            val ownElsewhere = me != null && inCall.entries.any { (sid, flags) ->
                sid != ownId && sid !in goneSessions && sessionUser[sid] == me && flags and CallFlags.IN_CALL != 0
            }
            if (hint && c != null && !ownElsewhere) {
                // The adopted session, and any other the other person has in the room (one that
                // came back during the grace and was not adopted yet).
                val targets = buildSet {
                    peerSid?.let { add(it) }
                    sessionUser.forEach { (sid, user) -> if (user == peerUserId && sid !in goneSessions) add(sid) }
                }
                for (peer in targets) {
                    c.enqueue(hangupHint(peer))
                    _sent.tryEmit(SentSignal("hangup", peer))
                }
            }
            runCatching { engine.close() }
            // Once a newer call in this conversation started, the leaves below would reach it
            // (they name no session: the server takes the account's current one); the room leave
            // on the signaling socket and its goodbye still end exactly this session.
            if (joinSent && !superseded) {
                leaveCall()
                // A join still on its way may land after the leave: leave again once it is answered.
                val pending = joinJob?.takeIf { it.isActive }
                if (pending != null) {
                    teardownScope.launch {
                        withTimeoutOrNull(LATE_JOIN_MS) { pending.join() }
                        if (!superseded) runCatching { client.leaveCall(token) }
                    }
                }
            }
            if (c != null) runCatching { c.leaveRoom() }
            if (ncSession != null && !superseded) {
                try {
                    client.leaveRoomSession(token)
                } catch (e: TalkError) {
                    log("leaving the conversation failed (${e::class.simpleName})")
                }
            }
            c?.close(sayBye = true)
            // Ended before the setup took the prepared connection over: it is this call's all the same.
            if (c == null) prepared?.connection?.let { runCatching { it.close(sayBye = true) } }
        } finally {
            work?.cancel()
            done.complete()
        }
    }

    private suspend fun leaveCall() {
        repeat(LEAVE_ATTEMPTS) { attempt ->
            if (superseded) return
            try {
                client.leaveCall(token)
                return
            } catch (e: TalkError) {
                if (e is TalkError.NotFound) return
                log("leaving the call failed (${e::class.simpleName})")
                if (attempt < LEAVE_ATTEMPTS - 1) delay(LEAVE_RETRY_MS)
            }
        }
    }

    private fun sdpPayload(type: String, sdp: String): JsonObject = buildJsonObject {
        put("type", type)
        put("sdp", sdp)
    }

    private companion object {
        /** H264 first, as TalQ desktop publishes (the media server picks from this list). */
        const val VIDEO_CODECS = "h264,vp8"
        const val NO_ANSWER_MS = 60_000L
        const val ALONE_MS = 60_000L
        const val JOIN_DEADLINE_MS = 45_000L
        const val FIRST_POLL_MS = 1_200L
        const val POLL_MS = 3_000L
        const val OFFER_RETRY_MS = 8_000L
        const val MAX_OFFER_REQUESTS = 60
        /** Long enough for a 30 s loss of network plus getting back in (resume or a new session). */
        const val RECONNECT_MS = 45_000L

        /** A group call without the signaling (a tunnel, a dead spot). */
        const val OUTAGE_MS = 120_000L
        const val LEAVE_ATTEMPTS = 3
        const val LEAVE_RETRY_MS = 2_000L
        const val LATE_JOIN_MS = 100_000L
        const val MAX_EARLY_SIDS = 8
        const val JOIN_CHECK_MS = 5_000L
        const val LONG_JOIN_DEADLINE_MS = 95_000L
        const val PUBLISH_DEADLINE_MS = 15_000L

        /** A restarted publisher (same sid) that has not connected by then is replaced by a new one. */
        const val RESTART_DEADLINE_MS = 8_000L

        /** What we send, connected and then not: restarted after this long (ICE gives up after 10 s and more). */
        const val PUBLISH_STALL_MS = 3_000L
        const val MAX_PUBLISH_ATTEMPTS = 4
        const val PEER_GRACE_MS = 28_000L
        const val SUBSCRIBER_STALL_MS = 10_000L
        const val MAX_SUBSCRIBER_REBUILDS = 8

        /**
         * receivedSound: how long the engine's silence must hold, how long after their microphone came on
         * or their camera connected a silence counts, the gap before each ask (the first needs none), and
         * the wait between dropping the old subscriber and the request.
         */
        const val SILENCE_HELD_MS = 2_000L
        const val SILENCE_COUNTS_MS = 7_000L
        val SILENT_ASK_GAPS_MS = longArrayOf(0L, 10_000L, 20_000L, 40_000L, 60_000L)
        const val SILENT_ASK_DELAY_MS = 1_500L

        /** receivedVideo: the least time between two asks for a frozen picture, and the asks in a row. */
        const val FROZEN_ASK_GAP_MS = 15_000L
        const val MAX_FROZEN_ASKS = 3
        /** Screen requests per share (each rebuilds the media server's subscriber). */
        const val MAX_SCREEN_REQUESTS = 3
        const val REPUBLISH_GAP_MS = 5_000L
        const val MAX_EARLY_CANDIDATES = 16

        const val VIDEO_NOT_ALLOWED = "Video isn't allowed here"
        const val REFUSED_NOTICE = "The server refused your audio and video"
        const val GAVE_UP_NOTICE = "Your audio and video couldn't be sent"

        /** [sdp] takes some audio or video: a section turned down has port 0 (`m=video 0 ...`). */
        fun takesMedia(sdp: String): Boolean = sdp.lineSequence().any { line ->
            (line.startsWith("m=audio ") || line.startsWith("m=video ")) && line.substringAfter(' ').substringBefore(' ') != "0"
        }

        fun noticeFor(r: PublishRights): String? = when {
            !r.any -> "You can only listen here"
            !r.video -> VIDEO_NOT_ALLOWED
            !r.audio -> "Your microphone isn't allowed here"
            else -> null
        }
    }
}
