package talq.app.call

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.telecom.DisconnectCause
import android.util.Log
import androidx.core.telecom.CallAttributesCompat
import androidx.core.telecom.CallControlResult
import androidx.core.telecom.CallEndpointCompat
import androidx.core.telecom.CallsManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** One audio output of a call. [id] identifies it to [CallTelecom.select]. */
data class AudioOutput(val id: String, val name: String, val kind: Kind) {
    enum class Kind { Earpiece, Speaker, Bluetooth, Wired, Other }
}

/**
 * The phone's own call handling (androidx core-telecom), for one call at a time: the call is
 * known to the system (Bluetooth headsets, cars and watches see it, a regular phone call puts it
 * on hold), the system picks and switches the audio output ([endpoints], [endpoint], [select]),
 * and sets the audio mode. A video call starts on the speaker unless a headset is connected.
 *
 * Where the system refuses the call, the call still runs: the audio mode is then set here and
 * the output is earpiece or speaker only.
 *
 * An incoming call is told to the system while it still rings ([ring]), so a car, a headset or a
 * watch can answer or decline it ([RingListener]); the running call then takes that same system
 * call over ([begin]). A ring the system refuses, or lets go of, rings on in the app alone.
 *
 * Main thread.
 */
class CallTelecom(context: Context, private val scope: CoroutineScope, private val callerContact: CallerContact) {
    /** What the system tells the call. */
    interface Listener {
        /** Hung up from outside the app (a headset button, a watch, the system). */
        fun onSystemHangUp()

        /** Put on hold (true) or taken off hold (false), e.g. around a regular phone call. */
        fun onHold(held: Boolean)

        /** Muted or unmuted from outside the app (a headset, a car, a watch). */
        fun onSystemMute(muted: Boolean)
    }

    /** What the system tells a call that rings ([ring]), until [begin] takes it over. */
    interface RingListener {
        /** Answered outside the app. False: it can't be answered any more. */
        fun onSystemAnswer(): Boolean

        /** Declined outside the app. */
        fun onSystemDecline()

        /** Hung up outside the app after it was answered, before the call ran. */
        fun onSystemHangUp()
    }

    /** The system call of a call that rings, or was answered and does not run yet. */
    private class Ring(val token: String, val listener: RingListener) {
        var answered = false
        var muted = false
        var held = false
    }

    private val appContext = context.applicationContext
    private val manager by lazy { CallsManager(appContext) }
    private var registered = false

    private val _endpoints = MutableStateFlow<List<AudioOutput>>(emptyList())
    val endpoints: StateFlow<List<AudioOutput>> = _endpoints.asStateFlow()

    private val _endpoint = MutableStateFlow<AudioOutput?>(null)
    val endpoint: StateFlow<AudioOutput?> = _endpoint.asStateFlow()

    private sealed interface Cmd {
        data object Answer : Cmd
        data object Active : Cmd
        data class Route(val endpoint: CallEndpointCompat) : Cmd
        data class End(val cause: Int) : Cmd
    }

    private var commands: Channel<Cmd>? = null
    private var job: Job? = null
    private var available: List<CallEndpointCompat> = emptyList()
    private var fallback = false
    private var savedMode = AudioManager.MODE_NORMAL
    private var ring: Ring? = null
    private var callListener: Listener? = null

    /** A call from [name] rings: the system gets to know it. Without video, which can follow in the call. */
    fun ring(name: String, token: String, listener: RingListener) {
        if (ring != null || commands != null) return
        ring = Ring(token, listener)
        add(name, incoming = true, video = false)
    }

    /** Answered in the app: the system's call stops ringing now, not only once the call runs. */
    fun answerRing(token: String) {
        val r = ring?.takeIf { it.token == token && !it.answered } ?: return
        r.answered = true
        commands?.trySend(Cmd.Answer)
    }

    /** The ring in [token] is over and no call took it over. */
    fun endRing(token: String, cause: Int) {
        if (ring?.token == token) end(cause)
    }

    fun begin(peerName: String, token: String, incoming: Boolean, video: Boolean, listener: Listener) {
        val rang = ring?.takeIf { incoming && it.token == token }
        if (rang != null) {
            answerRing(token)
            ring = null
            callListener = listener
            // What the car or headset did between the answer and now.
            if (rang.muted) listener.onSystemMute(true)
            if (rang.held) listener.onHold(true)
            return
        }
        end(DisconnectCause.LOCAL)
        callListener = listener
        add(peerName, incoming, video)
    }

    private fun add(peerName: String, incoming: Boolean, video: Boolean) {
        _endpoints.value = emptyList()
        _endpoint.value = null
        val rings = ring != null
        val cmds = Channel<Cmd>(Channel.UNLIMITED)
        commands = cmds
        val callType = if (video) CallAttributesCompat.CALL_TYPE_VIDEO_CALL else CallAttributesCompat.CALL_TYPE_AUDIO_CALL
        fun attributes(number: String?) = CallAttributesCompat(
            displayName = peerName.ifBlank { "Call" },
            // "sip:" is what Android 8 and 8.1 accept.
            address = Uri.fromParts("sip", number ?: callerId(peerName), null),
            direction = if (incoming) CallAttributesCompat.DIRECTION_INCOMING else CallAttributesCompat.DIRECTION_OUTGOING,
            callType = callType,
            callCapabilities = CallAttributesCompat.SUPPORTS_SET_INACTIVE,
        )
        job = scope.launch {
            var contact: CallerContact.Entry? = null
            try {
                register()
                contact = callerContact.put(peerName)
                manager.addCall(
                    attributes(contact?.number),
                    // Told only of what is done outside the app (a car, a headset, a watch, the system).
                    onAnswer = {
                        val r = ring
                        if (commands === cmds && r != null && !r.answered) {
                            r.answered = true
                            // The system ends its call when this throws.
                            if (!r.listener.onSystemAnswer()) throw IllegalStateException("no longer ringing")
                        }
                    },
                    onDisconnect = { cause -> if (commands === cmds) disconnected(cause) },
                    onSetActive = { if (commands === cmds) held(false) },
                    onSetInactive = { if (commands === cmds) held(true) },
                ) {
                    // Not a suspend block: everything that waits runs in a child. The flows never
                    // end on their own, so they are cancelled with the call, or addCall never returns.
                    var routedForVideo = !video
                    val outputs = launch {
                        availableEndpoints.collect { list ->
                            available = list
                            _endpoints.value = list.map(::output)
                        }
                    }
                    val inUse = launch {
                        currentCallEndpoint.collect { current ->
                            _endpoint.value = output(current)
                            val headset = available.any {
                                it.type == CallEndpointCompat.TYPE_BLUETOOTH || it.type == CallEndpointCompat.TYPE_WIRED_HEADSET
                            }
                            if (!routedForVideo && current.type == CallEndpointCompat.TYPE_EARPIECE && !headset) {
                                routedForVideo = true
                                available.firstOrNull { it.type == CallEndpointCompat.TYPE_SPEAKER }?.let { cmds.trySend(Cmd.Route(it)) }
                            } else if (current.type != CallEndpointCompat.TYPE_EARPIECE) {
                                routedForVideo = true
                            }
                        }
                    }
                    // The app's own mute is the truth; a mute from a headset or car is passed on, but
                    // only as a CHANGE of the system's mute state. The app never tells the system about
                    // its own mute, so the system keeps saying "unmuted", and on Android 14 and later
                    // core-telecom hands on every report the system makes without dropping repeats: a
                    // repeat of "unmuted" (as on a switch between speaker and earpiece) unmuted a call the
                    // user had muted here. The starting point is the system's state when the call starts,
                    // so a microphone mute left on by something else is not taken over either.
                    val muting = launch {
                        var last = audio?.isMicrophoneMute ?: false
                        isMuted.collect { muted ->
                            if (muted != last) {
                                last = muted
                                if (commands === cmds) ring?.let { it.muted = muted } ?: callListener?.onSystemMute(muted)
                            }
                        }
                    }
                    launch {
                        if (incoming && !rings) report("answer", answer(callType))
                        for (cmd in cmds) {
                            when (cmd) {
                                Cmd.Answer -> report("answer", answer(callType))
                                Cmd.Active -> report("set active", setActive())
                                is Cmd.Route -> report("route", requestEndpointChange(cmd.endpoint))
                                is Cmd.End -> {
                                    // Android 14 throws for any other cause than these.
                                    val cause = if (cmd.cause in CAUSES) cmd.cause else DisconnectCause.LOCAL
                                    report("disconnect", disconnect(DisconnectCause(cause)))
                                    break
                                }
                            }
                        }
                        outputs.cancel()
                        inUse.cancel()
                        muting.cancel()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Only for a call that is still this one (the refusal can come seconds later).
                if (commands === cmds && ring != null) {
                    // It rings on in the app; the call then asks the system again.
                    Log.w(TAG, "the system did not take the ringing call (${e::class.simpleName})")
                    ring = null
                    commands = null
                    cmds.close()
                } else if (commands === cmds) {
                    Log.w(TAG, "the system did not take the call (${e::class.simpleName}); routing audio here")
                    startFallback(video)
                }
            } finally {
                contact?.let { callerContact.remove(it) }
            }
        }
    }

    /** The system's call was ended outside the app, or by the system. */
    private fun disconnected(cause: DisconnectCause) {
        val r = ring
        when {
            r == null -> callListener?.onSystemHangUp()
            r.answered -> r.listener.onSystemHangUp()
            cause.code == DisconnectCause.REJECTED || cause.code == DisconnectCause.LOCAL -> r.listener.onSystemDecline()
            // Not the user's doing: it rings on in the app.
            else -> end(DisconnectCause.LOCAL)
        }
    }

    private fun held(on: Boolean) {
        ring?.let { it.held = on } ?: callListener?.onHold(on)
    }

    /** The media flows: the system may now treat the call as running. */
    fun setActive() {
        commands?.trySend(Cmd.Active)
    }

    fun select(output: AudioOutput) {
        if (fallback) {
            setSpeaker(output.kind == AudioOutput.Kind.Speaker)
            return
        }
        available.firstOrNull { it.identifier.toString() == output.id }?.let { commands?.trySend(Cmd.Route(it)) }
    }

    /** Ends the system's call ([cause]: a [DisconnectCause] code). Safe to call twice. */
    fun end(cause: Int) {
        if (fallback) stopFallback()
        ring = null
        callListener = null
        val cmds = commands ?: return
        commands = null
        cmds.trySend(Cmd.End(cause))
        cmds.close()
        val running = job
        job = null
        // The system answers a disconnect within a moment; never keep the call registered.
        scope.launch {
            delay(END_GRACE_MS)
            running?.cancel()
        }
        _endpoints.value = emptyList()
        _endpoint.value = null
    }

    /**
     * The "phone number" of a call from [name], which a watch, a headset or a car may show instead of the name:
     * Bluetooth passes the address on as the number, on one path with everything but the dialling characters taken
     * out (0-9 * # + , ; and a capital N). With the conversation's token here a watch showed "924". So: the name,
     * without those characters. With [CallerContact] on, its made-up number goes instead.
     */
    private fun callerId(name: String): String =
        name.replace('N', 'n').filterNot { it.isDigit() || it in "*#+,;" }.trim().ifEmpty { "TalQ" }

    private fun register() {
        if (registered) return
        manager.registerAppWithTelecom(CallsManager.CAPABILITY_BASELINE or CallsManager.CAPABILITY_SUPPORTS_VIDEO_CALLING)
        registered = true
    }

    private fun report(what: String, result: CallControlResult) {
        if (result is CallControlResult.Error) Log.w(TAG, "system call: $what failed (${result.errorCode})")
    }

    private fun output(e: CallEndpointCompat): AudioOutput = AudioOutput(
        id = e.identifier.toString(),
        name = e.name.toString(),
        kind = when (e.type) {
            CallEndpointCompat.TYPE_EARPIECE -> AudioOutput.Kind.Earpiece
            CallEndpointCompat.TYPE_SPEAKER -> AudioOutput.Kind.Speaker
            CallEndpointCompat.TYPE_BLUETOOTH -> AudioOutput.Kind.Bluetooth
            CallEndpointCompat.TYPE_WIRED_HEADSET -> AudioOutput.Kind.Wired
            else -> AudioOutput.Kind.Other
        },
    )

    // ---------------------------------------------------------------- without the system

    private val audio get() = appContext.getSystemService(AudioManager::class.java)

    private fun startFallback(video: Boolean) {
        fallback = true
        val am = audio ?: return
        savedMode = am.mode
        am.mode = AudioManager.MODE_IN_COMMUNICATION
        setSpeaker(video)
    }

    private fun stopFallback() {
        fallback = false
        val am = audio ?: return
        @Suppress("DEPRECATION")
        am.isSpeakerphoneOn = false
        am.mode = savedMode
    }

    private fun setSpeaker(on: Boolean) {
        val am = audio ?: return
        @Suppress("DEPRECATION")
        am.isSpeakerphoneOn = on
        val earpiece = AudioOutput("earpiece", "Phone", AudioOutput.Kind.Earpiece)
        val speaker = AudioOutput("speaker", "Speaker", AudioOutput.Kind.Speaker)
        _endpoints.value = listOf(earpiece, speaker)
        _endpoint.value = if (on) speaker else earpiece
    }

    private companion object {
        const val TAG = "TalqCall"
        const val END_GRACE_MS = 5_000L
        val CAUSES = setOf(DisconnectCause.LOCAL, DisconnectCause.REMOTE, DisconnectCause.REJECTED, DisconnectCause.MISSED)
    }
}
