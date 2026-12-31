package talq.app.ui.call

import androidx.compose.material.icons.filled.StopScreenShare
import androidx.compose.material.icons.filled.ScreenShare
import android.media.projection.MediaProjectionManager
import androidx.compose.material.icons.filled.BackHand
import org.webrtc.VideoSink
import kotlin.math.abs
import android.os.Looper
import android.os.Handler
import talq.app.theme.ZoomedDropdownMenu
import talq.app.call.BackgroundMode
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.BlurOn
import androidx.compose.foundation.layout.BoxWithConstraints
import kotlin.math.pow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.SideEffect
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import android.os.Build
import androidx.compose.runtime.saveable.rememberSaveable
import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BluetoothAudio
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Headset
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.PhoneInTalk
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import talq.app.theme.ZoomedAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import talq.app.theme.ZoomedModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import org.webrtc.RendererCommon
import org.webrtc.SurfaceViewRenderer
import org.webrtc.VideoTrack
import talq.app.appContainer
import talq.app.call.AudioOutput
import talq.app.call.CallActivity
import talq.app.call.CallController
import talq.app.call.WebRtcEngine
import talq.app.theme.TalqTheme
import talq.app.net.NetTransport
import talq.app.ui.common.Avatar
import talq.app.ui.common.StatusDisc
import talq.core.call.CallEndReason
import talq.core.call.CallState
import talq.core.call.MediaConnection
import talq.core.call.StreamKind
import talq.core.call.SubscriberKey

/** Everything the call activity shows, by what it was opened for. It is drawn in the dark Vivid theme. */
@Composable
fun CallRoot(request: CallActivity.Request, onRequest: (CallActivity.Request) -> Unit, onDone: () -> Unit) {
    val container = LocalContext.current.appContainer
    val current by container.calls.current.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().background(TalqTheme.colors.bgPrimary)) {
        when (request) {
            is CallActivity.Request.Ring -> RingScreen(
                request,
                onAnswer = { onRequest(CallActivity.Request.Answer(request.token, request.nid, System.nanoTime())) },
                onAnswered = { onRequest(CallActivity.Request.Show) },
                onDone = onDone,
            )
            is CallActivity.Request.Outgoing, is CallActivity.Request.Answer -> Starter(request, onRequest, onDone)
            CallActivity.Request.Unlocking -> CenterText("Unlock the phone to call")
            CallActivity.Request.Show -> {
                val call = current
                val starting by container.calls.starting.collectAsStateWithLifecycle()
                when {
                    call != null -> InCallScreen(call, onDone)
                    // Back to a call that is still being set up (from its notification).
                    starting -> Connecting(onCancel = { container.calls.cancelStart(); onDone() })
                    else -> LaunchedEffect(Unit) { onDone() }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- ringing

@Composable
private fun RingScreen(request: CallActivity.Request.Ring, onAnswer: () -> Unit, onAnswered: () -> Unit, onDone: () -> Unit) {
    val container = LocalContext.current.appContainer
    val colors = TalqTheme.colors
    val ringing by container.ringer.ringing.collectAsStateWithLifecycle()
    val ring = ringing?.takeIf { it.nid == request.nid }
    KeepScreenOn()
    // Stopped ringing (the caller gave up, answered elsewhere, declined from the shade): close.
    // Answered from a car or a headset: this screen goes on with the call.
    LaunchedEffect(ring == null) {
        if (ring == null) { if (container.calls.busyWith(request.token)) onAnswered() else onDone() }
    }
    if (ring == null) return
    val session = if (ring.slot == container.slot.value) container.session else container.others.opened(ring.slot)
    val compact = landscape()
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(if (compact) 8.dp else 72.dp))
        val picture = when {
            session == null -> null
            ring.callerUserId.isNotEmpty() -> session.client.userAvatarUrl(ring.callerUserId, 256)
            // A group: the conversation's picture, as the call screen draws it.
            ring.oneToOne == false -> session.client.roomAvatarUrl(ring.token, session.rooms.room(ring.token)?.avatarVersion.orEmpty(), !colors.isLight)
            else -> null
        }
        if (session != null && picture != null) {
            Avatar(picture, session.client.authorizationHeader, ring.callerName, size = if (compact) 72.dp else 120.dp)
            Spacer(Modifier.height(if (compact) 8.dp else 20.dp))
        }
        Text(ring.callerName, style = MaterialTheme.typography.headlineSmall, color = colors.textPrimary, textAlign = TextAlign.Center)
        Spacer(Modifier.height(6.dp))
        Text((if (ring.oneToOne == false) "Group call" else "Incoming call") + if (ring.accountName.isEmpty()) "" else " · ${ring.accountName}", style = MaterialTheme.typography.bodyLarge, color = colors.textSecondary)
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            RoundButton(Icons.Filled.CallEnd, "Decline", colors.danger, size = 72) {
                container.ringer.decline(ring.nid)
                onDone()
            }
            RoundButton(Icons.Filled.Call, "Answer", colors.online, size = 72, onClick = onAnswer)
        }
        Spacer(Modifier.height(if (compact) 8.dp else 40.dp))
    }
}

// ---------------------------------------------------------------- starting

private sealed interface StartPhase {
    data object Asking : StartPhase
    data object Consent : StartPhase
    data object Starting : StartPhase
    data object Running : StartPhase

    /** Nothing was started: [message] for a moment; [settings] offers the app's settings (a denied permission). */
    data class Stopped(val message: String, val settings: Boolean = false, val showRunning: Boolean = false) : StartPhase
}

/**
 * The account, the permissions, recording consent where the server wants it, then the call:
 * asked of the controller, which runs the start in its own scope; this screen only shows how it
 * goes. Cancel and Back tell the controller not to place it.
 */
@Composable
private fun Starter(request: CallActivity.Request, onRequest: (CallActivity.Request) -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    val container = context.appContainer
    val calls = container.calls
    val (token, launch) = when (request) {
        is CallActivity.Request.Outgoing -> request.token to request.launch
        is CallActivity.Request.Answer -> request.token to request.launch
        else -> return
    }
    val wantsVideo = request is CallActivity.Request.Outgoing && request.video
    val nid = (request as? CallActivity.Request.Answer)?.nid ?: 0L
    var phase by remember(request) { mutableStateOf<StartPhase>(StartPhase.Asking) }
    var video by remember(request) { mutableStateOf(wantsVideo) }
    var notice by remember(request) { mutableStateOf<String?>(null) }
    // Given up here: nothing is asked of the controller any more (the screen goes a moment later).
    var cancelled by remember(request) { mutableStateOf(false) }

    fun cancel() {
        cancelled = true
        if (phase == StartPhase.Starting) calls.cancelStart()
        // Asked for and placed just now (begin() answers Running for a call already there, so a
        // call in this conversation while this screen is Starting is this screen's own): hang up.
        if (phase == StartPhase.Starting && calls.current.value?.token == token) calls.hangUp()
        // An answer given up before it was asked for is a missed call.
        if (request is CallActivity.Request.Answer && phase != StartPhase.Starting) container.ringer.answerSettled(nid, answered = false)
        onDone()
    }

    BackHandler(enabled = phase !is StartPhase.Running && phase !is StartPhase.Stopped) { cancel() }

    fun begin(consent: Boolean) {
        if (cancelled) return
        phase = StartPhase.Starting
        calls.begin(
            CallController.StartRequest(
                launch, token, video, incoming = request is CallActivity.Request.Answer, nid, consent,
                join = (request as? CallActivity.Request.Outgoing)?.join == true,
            ),
        )
    }

    fun stop(message: String, settings: Boolean = false) {
        if (request is CallActivity.Request.Answer) container.ringer.answerSettled(nid, answered = false)
        phase = StartPhase.Stopped(message, settings = settings)
    }

    fun afterPermissions() {
        if (cancelled) return
        if (!CallActivity.granted(context, Manifest.permission.RECORD_AUDIO)) {
            stop("Microphone permission is needed for calls.", settings = true)
            return
        }
        if (video && !CallActivity.granted(context, Manifest.permission.CAMERA)) {
            video = false
            notice = "No camera permission: the call goes on without video."
        }
        val session = container.session
        if (session != null && calls.recordingConsentNeeded(session, token)) phase = StartPhase.Consent else begin(consent = false)
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { afterPermissions() }
    LaunchedEffect(request) {
        if (request is CallActivity.Request.Answer && !container.ringer.answered(request.nid)) {
            stop("The account of this call is not ready. Call back in a moment.")
            return@LaunchedEffect
        }
        // Opened from a notification, the app may still be signing in.
        if (calls.awaitAccount() == null) {
            stop("You are not signed in, or the server can't be reached right now.")
            return@LaunchedEffect
        }
        val missing = CallActivity.permissionsFor(wantsVideo).filterNot { CallActivity.granted(context, it) }
        if (missing.isEmpty()) afterPermissions() else launcher.launch(missing.toTypedArray())
    }
    // The controller's answer to this request.
    val last by calls.lastStart.collectAsStateWithLifecycle()
    LaunchedEffect(last) {
        val (id, result) = last ?: return@LaunchedEffect
        if (id != launch || phase != StartPhase.Starting) return@LaunchedEffect
        phase = when (result) {
            CallController.StartResult.Started, CallController.StartResult.Running -> StartPhase.Running
            CallController.StartResult.Busy -> StartPhase.Stopped("You are in another call.", showRunning = true)
            is CallController.StartResult.Gone ->
                StartPhase.Stopped(if (result.answeredElsewhere) "Answered on another device." else "The call has ended.")
            CallController.StartResult.Cancelled -> StartPhase.Stopped("")
            is CallController.StartResult.Failed -> StartPhase.Stopped(result.message)
        }
    }

    when (val p = phase) {
        StartPhase.Running -> {
            val call by calls.current.collectAsStateWithLifecycle()
            val starting by calls.starting.collectAsStateWithLifecycle()
            val running = call
            when {
                running != null && running.token == token -> InCallScreen(running, onDone, notice)
                starting -> Connecting(onCancel = { calls.cancelStart(); onDone() })
                // The call is over (ended while this screen was away): nothing left to show.
                else -> LaunchedEffect(Unit) { onDone() }
            }
        }
        StartPhase.Consent -> ZoomedAlertDialog(
            onDismissRequest = { cancel() },
            title = { Text("This call may be recorded") },
            text = { Text("The server asks everyone to agree to a possible recording before joining a call.") },
            confirmButton = { TextButton(onClick = { begin(consent = true) }) { Text("Join") } },
            dismissButton = { TextButton(onClick = { cancel() }) { Text("Cancel") } },
        )
        is StartPhase.Stopped -> {
            if (p.message.isEmpty()) {
                LaunchedEffect(p) { onDone() }
                return
            }
            Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text(p.message, style = MaterialTheme.typography.titleMedium, color = TalqTheme.colors.textPrimary, textAlign = TextAlign.Center)
                if (p.settings) {
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = {
                        context.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                        onDone()
                    }) { Text("Open settings") }
                }
            }
            LaunchedEffect(p) {
                delay(if (p.settings) SETTINGS_SHOWN_MS else ENDED_SHOWN_MS)
                // "In another call": back to that call rather than closing its screen.
                if (p.showRunning && (calls.current.value != null || calls.starting.value)) onRequest(CallActivity.Request.Show) else onDone()
            }
        }
        StartPhase.Asking, StartPhase.Starting -> Connecting(onCancel = { cancel() })
    }
}

/** "Connecting…" with a button to give up; Back gives up too. */
@Composable
private fun Connecting(onCancel: () -> Unit) {
    BackHandler { onCancel() }
    Column(
        Modifier.fillMaxSize().navigationBarsPadding().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.weight(1f))
        Text("Connecting…", style = MaterialTheme.typography.titleMedium, color = TalqTheme.colors.textPrimary)
        Spacer(Modifier.weight(1f))
        RoundButton(Icons.Filled.CallEnd, "Cancel", TalqTheme.colors.danger, size = 64, onClick = onCancel)
        Spacer(Modifier.height(32.dp))
    }
}

// ---------------------------------------------------------------- the call

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InCallScreen(call: CallController.ActiveCall, onDone: () -> Unit, startNotice: String? = null) {
    val context = LocalContext.current
    val container = context.appContainer
    val calls = container.calls
    val colors = TalqTheme.colors
    val state by call.session.state.collectAsStateWithLifecycle()
    val participants by call.session.participants.collectAsStateWithLifecycle()
    val sessionNotice by call.session.notice.collectAsStateWithLifecycle()
    val mic by call.session.microphone.collectAsStateWithLifecycle()
    val hand by call.session.hand.collectAsStateWithLifecycle()
    val camera by call.session.camera.collectAsStateWithLifecycle()
    val videos by call.engine.remoteVideos.collectAsStateWithLifecycle()
    val front by call.engine.frontCamera.collectAsStateWithLifecycle()
    val hears by call.engine.audioArrives.collectAsStateWithLifecycle()
    val cameraFailed by call.engine.cameraFailed.collectAsStateWithLifecycle()
    val phoneNetwork by container.network.transport.collectAsStateWithLifecycle()
    val mediaNetwork by call.engine.mediaNetwork.collectAsStateWithLifecycle()
    val sendFps by call.engine.sendFps.collectAsStateWithLifecycle()
    val sending by call.engine.publisher.collectAsStateWithLifecycle()
    val signals by call.engine.signalQuality.collectAsStateWithLifecycle()
    // What the call's media goes over while it is connected (a broken path keeps naming the old
    // network); the phone's network otherwise, and "none" always wins.
    val network = when {
        phoneNetwork == NetTransport.None -> NetTransport.None
        sending == MediaConnection.Connected && mediaNetwork != null -> mediaNetwork!!
        else -> phoneNetwork
    }
    // One other person (or nobody yet): the one-to-one layout. More, or a shared screen: the stage.
    var pickedScreen by remember { mutableStateOf<String?>(null) }
    val sharer = shownScreen(participants, videos, pickedScreen)
    // One-to-one: only the session the call follows is the other person. Another device (this user's
    // own desktop while the call still rings, or theirs in the grace after the adopted one left) may
    // be the only participant, and must not be shown as the person called: their name, their camera
    // full screen, their microphone.
    val peer = if (call.isGroup) participants.singleOrNull() else participants.firstOrNull { it.peer }
    val remote = peer?.let { videos[SubscriberKey(it.sid, StreamKind.Camera)] }
    val receiving = peer?.camera ?: MediaConnection.New
    val audioProblem by call.engine.audioProblem.collectAsStateWithLifecycle()
    val outputs by calls.endpoints.collectAsStateWithLifecycle()
    val output by calls.endpoint.collectAsStateWithLifecycle()
    var choosingOutput by remember { mutableStateOf(false) }
    var choosingBackground by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf(startNotice) }
    val hasCamera = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var askingCamera by remember { mutableStateOf(false) }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        askingCamera = false
        if (granted) {
            notice = null
            calls.setCamera(true)
        } else {
            notice = "The camera permission is needed for video."
        }
    }
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            value = System.currentTimeMillis()
            delay(1_000)
        }
    }
    // Since when, in a running call, nothing is received (null while receiving or not running yet).
    val isActive = state is CallState.Active
    var receivingDownSince by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(receiving, isActive) {
        receivingDownSince = if (receiving == MediaConnection.Connected || !isActive) null else System.currentTimeMillis()
    }

    val ended = state is CallState.Ended
    val staged = !ended && (sharer != null || participants.size >= 2)
    // A running call with a picture goes on in a small window when the user leaves this screen (CallActivity.updatePip).
    // Not while the app itself opens another screen: the question for the camera, the picker of a background picture.
    val activity = remember(context) { context.findActivity() as? CallActivity }
    val inPip = activity?.inPip == true
    val pictures = camera || participants.any { it.video || it.sharing }
    val pipWanted = (state is CallState.Active || state is CallState.Reconnecting) && pictures && !choosingBackground && !askingCamera
    val pipCamera = featuredCamera(participants, videos)
    val pipTrack = sharer?.let { videos[SubscriberKey(it.sid, StreamKind.Screen)] } ?: pipCamera?.second
    val pipAspect = pictureAspect(pipTrack)
    LaunchedEffect(activity, pipWanted, pipAspect, mic) { activity?.updatePip(pipWanted, pipAspect, mic, call.isGroup) }
    DisposableEffect(activity) { onDispose { activity?.updatePip(false, 16f / 9f, mic = true, group = false) } }
    LaunchedEffect(inPip) { if (inPip) choosingOutput = false }
    LaunchedEffect(peer?.sid, staged, inPip) {
        val p = peer
        if (p != null && !staged && !inPip) call.session.setSubstream(p.sid, 2)
    }
    val remoteShown = !ended && !staged && peer?.video == true && remote != null
    val previewShown = !ended && camera
    if (remoteShown || camera || staged) KeepScreenOn()
    BackHandler(enabled = ended) { onDone() }
    BackHandler(enabled = !ended && pipWanted) { if (activity?.enterPip() != true) onDone() }
    LaunchedEffect(ended) {
        if (ended) {
            delay(ENDED_SHOWN_MS)
            onDone()
        }
    }
    val peerSends = peer?.let { it.audio || it.video } == true
    // One other person on screen (a one-to-one call, or a group call with one other): how their sound and
    // picture arrive, beside the network. With more people the tiles show it.
    val peerSignal = peer?.sid?.let { signals[it] }?.takeIf { !staged }
    val downSince = receivingDownSince
    val cantHear = !call.isGroup && state is CallState.Active && peerSends &&
        ((downSince != null && now - downSince > if (receiving == MediaConnection.New) NOTHING_OFFERED_MS else NOTHING_ARRIVES_MS) ||
            (receiving == MediaConnection.Connected && peer?.audio == true && !hears))
    val compact = landscape()
    val people = participants.size + 1
    // Answered, their sound or picture not here yet (about a second): said, not a running 0:00.
    val connecting = !call.isGroup && state is CallState.Active && peerSends &&
        receiving != MediaConnection.Connected && !cantHear
    val peerBusy by call.peerBusy.collectAsStateWithLifecycle()
    val line = when {
        peerBusy && state == CallState.WaitingForPeer -> "On another call"
        connecting -> if (call.incoming) "Connecting…" else "Answered · connecting…"
        else -> stateLine(state, peer?.displayName ?: call.title, now, call.isGroup) +
            if (call.isGroup && state is CallState.Active) " · $people people" else ""
    }
    // Problems (amber) first, then the plain notices.
    val problems = buildList {
        if (cantHear) add("Can't hear them")
        audioProblem?.takeIf { !ended }?.let { add(it) }
        if (camera && cameraFailed && !ended) add("The camera could not be used")
    }
    // Sharing is easy to forget once it runs: the call screen says so (and the others see this screen too).
    val sharingScreen by call.session.sharingScreen.collectAsStateWithLifecycle()
    val lines = problems.map { it to colors.amber } + buildList {
        if (sharingScreen && !ended) add("You're sharing your screen" to colors.accentText)
        if (!staged && peer?.audio == false && !ended) add("Their microphone is off" to colors.textSecondary)
        sessionNotice?.takeIf { !ended }?.let { add(it to colors.textSecondary) }
        notice?.let { add(it to colors.textSecondary) }
    }
    fun toggleCamera() {
        when {
            camera -> calls.setCamera(false)
            CallActivity.granted(context, Manifest.permission.CAMERA) -> calls.setCamera(true)
            else -> {
                askingCamera = true
                // At once: before Android 12 the question itself would send the call into the small window.
                activity?.updatePip(false, pipAspect, mic, call.isGroup)
                cameraPermission.launch(Manifest.permission.CAMERA)
            }
        }
    }
    // Landscape with a shared screen: the screen fills the window, the rest comes over it on a tap.
    val fullScreenSharer = sharer?.takeIf { staged && compact }
    // One view for the shared screen, upright and sideways: turning the phone moves it, with its picture.
    val screenView = rememberScreenView(sharer?.let { videos[SubscriberKey(it.sid, StreamKind.Screen)] }, call.engine.eglBase)
    if (inPip) {
        PipCall(
            call, sharer, screenView, pipCamera, peer,
            line = line.takeIf { state !is CallState.Active },
            muted = !mic && !ended,
            handUp = participants.any { it.handRaised },
        )
        return
    }
    // Shown when that starts, so it is clear they are there; only briefly then, so the screen is soon
    // in full view (a tap or a key since, or a new problem line, gives the usual time).
    var controlsShown by remember(fullScreenSharer != null) { mutableStateOf(true) }
    var firstShowing by remember(fullScreenSharer != null) { mutableStateOf(true) }

    Box(Modifier.fillMaxSize()) {
        if (fullScreenSharer != null) {
            HiddenSystemBars()
            var touches by remember { mutableIntStateOf(0) }
            // Shown through an accessibility service (a screen reader, Switch Access, Voice Access):
            // they stay until hidden the same way.
            var heldOpen by remember { mutableStateOf(false) }
            val readerOn = touchExplorationOn()
            val shownMs = if (firstShowing) CONTROLS_FIRST_SHOWN_MS else CONTROLS_SHOWN_MS
            val shownFor = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
                shownMs, containsIcons = true, containsText = true, containsControls = true,
            ) ?: shownMs
            // They go a while after they were shown or last touched; they stay while the audio outputs are
            // open, and while a screen reader is on or a service showed them: moving through them that way
            // is no touch, and they would go from under its focus. The screen's own action hides them then.
            LaunchedEffect(controlsShown, touches, choosingOutput, shownFor, readerOn, heldOpen) {
                if (controlsShown && !choosingOutput && !readerOn && !heldOpen) {
                    delay(shownFor)
                    controlsShown = false
                }
            }
            // A new problem line brings them up, so it is seen.
            var problemsSeen by remember { mutableStateOf(problems) }
            LaunchedEffect(problems) {
                if (problems.any { it !in problemsSeen }) {
                    controlsShown = true
                    firstShowing = false
                    touches++
                }
                problemsSeen = problems
            }
            FullScreenShare(
                call, fullScreenSharer, participants, videos, screenView, onPick = { pickedScreen = it },
                controlsShown = controlsShown,
                onTap = { assisted ->
                    controlsShown = !controlsShown
                    heldOpen = assisted && controlsShown
                    firstShowing = false
                },
                onTouch = {
                    touches++
                    firstShowing = false
                },
                top = {
                    Text(call.title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(line, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                    if (!ended) NetworkLine(network, peerSignal)
                    NoticeLines(lines)
                },
                bottom = {
                    Spacer(Modifier.height(12.dp))
                    CallButtons(call, mic, camera, hasCamera, output, canChooseOutput = outputs.size > 1, onCamera = { toggleCamera() }, onChooseOutput = { choosingOutput = true }, onBackground = { choosingBackground = true })
                    Spacer(Modifier.height(12.dp))
                },
            )
        } else {
            if (remoteShown) {
                VideoView(remote, egl = call.engine, mirror = false, fill = true, overlay = false, modifier = Modifier.fillMaxSize())
            }
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (staged) {
                    Spacer(Modifier.height(8.dp))
                    Text(call.title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 1)
                    Text(line, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                    if (!ended) NetworkLine(network, peerSignal)
                    Spacer(Modifier.height(8.dp))
                } else {
                    Spacer(Modifier.height(if (remoteShown || compact) 16.dp else 72.dp))
                    if (!remoteShown) {
                        when {
                            peer != null && call.isGroup -> Box {
                                PersonPicture(call, peer, size = if (compact) 72 else 120)
                                if (peer.handRaised) HandBadge(Modifier.align(Alignment.TopEnd), size = if (compact) 28.dp else 40.dp)
                            }
                            call.isGroup -> Avatar(
                                call.account.client.roomAvatarUrl(call.token, call.account.rooms.room(call.token)?.avatarVersion.orEmpty(), !colors.isLight),
                                call.account.client.authorizationHeader,
                                call.title,
                                size = if (compact) 72.dp else 120.dp,
                            )
                            else -> Avatar(
                                call.account.client.userAvatarUrl(call.peerUserId.orEmpty(), 256),
                                call.account.client.authorizationHeader,
                                call.title,
                                size = if (compact) 72.dp else 120.dp,
                            )
                        }
                        Spacer(Modifier.height(if (compact) 8.dp else 20.dp))
                    }
                    val name = if (call.isGroup) call.title else peer?.displayName?.takeIf { it.isNotBlank() } ?: call.title
                    Text(name, style = MaterialTheme.typography.headlineSmall, color = colors.textPrimary)
                    if (call.isGroup && peer != null) {
                        Text("with ${peer.displayName}", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(line, style = MaterialTheme.typography.bodyLarge, color = colors.textSecondary)
                    if (!ended) NetworkLine(network, peerSignal)
                }
                NoticeLines(lines)
                if (staged) {
                    Spacer(Modifier.height(8.dp))
                    val s = sharer
                    if (s != null) {
                        ScreenStage(call, s, participants, videos, screenView, onPick = { pickedScreen = it }, modifier = Modifier.weight(1f).fillMaxWidth())
                    } else {
                        PeopleGrid(call, participants, videos, Modifier.weight(1f).fillMaxWidth())
                    }
                    Spacer(Modifier.height(12.dp))
                } else {
                    Spacer(Modifier.weight(1f))
                }
                CallButtons(call, mic, camera, hasCamera, output, canChooseOutput = outputs.size > 1, onCamera = { toggleCamera() }, onChooseOutput = { choosingOutput = true }, onBackground = { choosingBackground = true })
                Spacer(Modifier.height(if (compact) 12.dp else 32.dp))
            }
        }
        if (!ended) {
            // Over the buttons, and over the tiles' name labels; over a full-window share at the bottom edge.
            val above = when {
                fullScreenSharer != null -> if (controlsShown) 196.dp else 12.dp
                staged -> if (compact) 128.dp else 148.dp
                else -> if (compact) 92.dp else 124.dp
            }
            HandPills(
                participants.filter { it.handRaised && (call.isGroup || it.peer) },
                own = hand && (fullScreenSharer == null || controlsShown),
                lasting = remoteShown, // a full-screen picture has no badge of its own
                onLower = { calls.setHand(false) },
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = above),
            )
        }
        // Over a full-window share only together with the controls: it would cover the screen.
        if (previewShown && (fullScreenSharer == null || controlsShown)) {
            Box(
                Modifier.align(Alignment.TopEnd)
                    .then(if (fullScreenSharer != null) Modifier.safeDrawingPadding() else Modifier.statusBarsPadding())
                    .padding(16.dp).width(96.dp).height(128.dp)
                    .clip(RoundedCornerShape(12.dp)),
            ) {
                VideoTexture(
                    call.engine.localVideo, call.engine.eglBase, fill = true,
                    modifier = Modifier.fillMaxSize().graphicsLayer(scaleX = if (front) -1f else 1f),
                )
                if (hand) HandBadge(Modifier.align(Alignment.TopStart).padding(6.dp), size = 28.dp)
                sendFps?.takeIf { it > 0 }?.let { fps ->
                    Text(
                        "$fps fps",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                            .clip(RoundedCornerShape(6.dp)).background(colors.bgPrimary.copy(alpha = 0.72f))
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                            .semantics { contentDescription = "Sending $fps frames per second" },
                    )
                }
            }
        }
    }
    // For the devices' names only, so asked here and not before a call; refused, the list says "Bluetooth".
    val namesPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var namesAsked by rememberSaveable { mutableStateOf(false) }
    val nameless = outputs.any { it.kind == AudioOutput.Kind.Bluetooth && it.name.isBlank() }
    LaunchedEffect(choosingOutput, nameless) {
        if (choosingOutput && nameless && !namesAsked && Build.VERSION.SDK_INT >= 31 &&
            !CallActivity.granted(context, Manifest.permission.BLUETOOTH_CONNECT)
        ) {
            namesAsked = true
            namesPermission.launch(Manifest.permission.BLUETOOTH_CONNECT)
        }
    }
    if (choosingOutput) {
        ZoomedModalBottomSheet(onDismissRequest = { choosingOutput = false }) {
            Column(Modifier.padding(bottom = 24.dp)) {
                for (o in outputs) {
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            calls.selectEndpoint(o)
                            choosingOutput = false
                        }.padding(horizontal = 24.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(outputIcon(o), contentDescription = null)
                        Spacer(Modifier.width(16.dp))
                        Text(outputName(o), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        if (o.id == output?.id) Text("In use", style = MaterialTheme.typography.labelMedium, color = colors.accentText)
                    }
                }
            }
        }
    }
    // Only while the camera is on: the background is drawn on its picture.
    LaunchedEffect(camera, ended) { if (!camera || ended) choosingBackground = false }
    if (choosingBackground && camera && !ended) {
        BackgroundSheet(call, onDismiss = { choosingBackground = false })
    }
}

/**
 * The network the call uses, on its own line under the state line: a painted disc in its colour and
 * its name, so a change from Wi-Fi to mobile data shows as it happens. Narrow, so it stays clear of
 * the own picture in the top corner.
 */
@Composable
private fun NetworkLine(net: NetTransport, signal: Int?) {
    val colors = TalqTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        StatusDisc(networkColor(net, colors))
        Spacer(Modifier.width(6.dp))
        Text(net.word, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary, maxLines = 1)
        if (signal != null) {
            Spacer(Modifier.width(12.dp))
            SignalBars(signal)
        }
    }
}

/** Wi-Fi and a cable green, mobile data amber, anything else the accent, no network red. */
private fun networkColor(net: NetTransport, colors: talq.app.theme.TalqColors) = when (net) {
    NetTransport.Wifi, NetTransport.Ethernet -> colors.online
    NetTransport.Mobile -> colors.amber
    NetTransport.Other -> colors.accent
    NetTransport.None -> colors.danger
}

private fun stateLine(state: CallState, peerName: String, now: Long, group: Boolean): String = when (state) {
    CallState.Connecting -> "Connecting…"
    CallState.WaitingForPeer -> if (group) "Waiting for others…" else "Calling…"
    is CallState.Active -> duration(now - state.since)
    CallState.Reconnecting -> "Reconnecting…"
    is CallState.Ended -> when (state.reason) {
        CallEndReason.HungUp -> "Call ended"
        CallEndReason.PeerHungUp -> "$peerName hung up"
        CallEndReason.NoAnswer -> "No answer"
        CallEndReason.Failed -> "The call failed"
        CallEndReason.Declined -> "Declined"
        CallEndReason.NoHpb -> "This server cannot make calls"
        CallEndReason.PermissionDenied -> "Microphone permission is needed for calls"
        CallEndReason.EndedForEveryone -> "The call was ended"
        CallEndReason.Alone -> "Nobody else is in the call"
    }
}

private fun duration(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

private fun outputIcon(o: AudioOutput?): ImageVector = when (o?.kind) {
    AudioOutput.Kind.Speaker -> Icons.AutoMirrored.Filled.VolumeUp
    AudioOutput.Kind.Bluetooth -> Icons.Filled.BluetoothAudio
    AudioOutput.Kind.Wired -> Icons.Filled.Headset
    else -> Icons.Filled.PhoneInTalk
}

private fun outputName(o: AudioOutput): String = when (o.kind) {
    AudioOutput.Kind.Earpiece -> "Phone"
    AudioOutput.Kind.Speaker -> "Speaker"
    AudioOutput.Kind.Wired -> o.name.ifBlank { "Headset" }
    AudioOutput.Kind.Bluetooth -> o.name.ifBlank { "Bluetooth" }
    AudioOutput.Kind.Other -> o.name.ifBlank { "Other" }
}

// ---------------------------------------------------------------- parts

/** The call's round buttons: microphone, camera, switch camera, audio output, hang up. */
@Composable
private fun CallButtons(
    call: CallController.ActiveCall,
    mic: Boolean,
    camera: Boolean,
    hasCamera: Boolean,
    output: AudioOutput?,
    canChooseOutput: Boolean,
    onCamera: () -> Unit,
    onChooseOutput: () -> Unit,
    onBackground: () -> Unit,
) {
    val calls = LocalContext.current.appContainer.calls
    val colors = TalqTheme.colors
    val background by LocalContext.current.appContainer.callBackgrounds.choice.collectAsStateWithLifecycle()
    // Every control in one row, the background's too (owner, 2026-12-12: "down on the line with the rest of the
    // controls"). Where more than five would not fit (under 400 dp), Switch camera and Audio output go into a More
    // menu, as common call apps do; the background stays in the row.
    BoxWithConstraints(Modifier.fillMaxWidth()) {
    // In a call of two there is nobody to wait for a turn behind.
    val canRaise = call.isGroup && call.account.capabilities.has("raise-hand")
    val hand by call.session.hand.collectAsStateWithLifecycle()
    // Share the screen: Android 10+ (the service type it needs), and only where the call lets us send video.
    val context = LocalContext.current
    val rights by call.session.rights.collectAsStateWithLifecycle()
    val sharing by call.session.sharingScreen.collectAsStateWithLifecycle()
    val canShare = Build.VERSION.SDK_INT >= 29 && rights.video
    val askScreen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val data = r.data
        if (r.resultCode == Activity.RESULT_OK && data != null) calls.shareScreen(context, data)
    }
    val onShare: () -> Unit = {
        if (sharing) {
            calls.stopScreen()
        } else {
            context.getSystemService(MediaProjectionManager::class.java)?.let { askScreen.launch(it.createScreenCaptureIntent()) }
        }
    }
    val count = 3 + (if (hasCamera) 1 else 0) + (if (camera) 2 else 0) + (if (canChooseOutput) 1 else 0) - 1 + (if (canRaise) 1 else 0) +
        (if (canShare) 1 else 0)
    // [count] buttons of 56 dp, Leave is 64; at a large interface size even five do not fit.
    val folded = (maxWidth < 400.dp && count > 5) || (count >= 5 && maxWidth < (56 * count + 8).dp)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        // While the microphone is on, a ring round its button shows its level (TalQ for desktop shows it on the
        // own tile's name plate; here there is no own tile while the camera is off).
        Box(contentAlignment = Alignment.Center) {
            RoundButton(
                if (mic) Icons.Filled.Mic else Icons.Filled.MicOff, if (mic) "Mute" else "Unmute",
                fill = if (mic) colors.bgSecondary else colors.textPrimary, iconTint = if (mic) colors.textPrimary else colors.bgPrimary,
            ) { calls.setMicrophone(!mic) }
            if (mic) {
                val own by call.engine.ownLevel.collectAsStateWithLifecycle()
                MicRing(own, Modifier.size(64.dp))
            }
        }
        if (hasCamera) {
            RoundButton(
                if (camera) Icons.Filled.Videocam else Icons.Filled.VideocamOff, if (camera) "Camera off" else "Camera on",
                fill = if (camera) colors.textPrimary else colors.bgSecondary, iconTint = if (camera) colors.bgPrimary else colors.textPrimary,
                onClick = onCamera,
            )
        }
        if (camera) {
            val on = background.mode != BackgroundMode.Off
            RoundButton(
                Icons.Filled.BlurOn, "Background: ${background.mode.label}",
                fill = if (on) colors.textPrimary else colors.bgSecondary, iconTint = if (on) colors.bgPrimary else colors.textPrimary,
                onClick = onBackground,
            )
        }
        // Stop stays reachable whatever changed meanwhile (rights taken away, a narrower window).
        if ((canShare && !folded) || sharing) {
            RoundButton(
                if (sharing) Icons.Filled.StopScreenShare else Icons.Filled.ScreenShare, if (sharing) "Stop sharing the screen" else "Share the screen",
                fill = if (sharing) colors.textPrimary else colors.bgSecondary, iconTint = if (sharing) colors.bgPrimary else colors.textPrimary,
                onClick = onShare,
            )
        }
        if (canRaise && !folded) {
            RoundButton(
                Icons.Filled.BackHand, if (hand) "Lower hand" else "Raise hand",
                fill = if (hand) colors.amber else colors.bgSecondary, iconTint = if (hand) colors.bgPrimary else colors.textPrimary,
            ) { calls.setHand(!hand) }
        }
        if (folded) {
            var more by remember { mutableStateOf(false) }
            Box {
                RoundButton(Icons.Filled.MoreVert, "More call controls", colors.bgSecondary) { more = true }
                ZoomedDropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    if (canShare && !sharing) DropdownMenuItem(
                        text = { Text("Share the screen") },
                        leadingIcon = { Icon(Icons.Filled.ScreenShare, contentDescription = null) },
                        onClick = { more = false; onShare() },
                    )
                    if (canRaise) DropdownMenuItem(
                        text = { Text(if (hand) "Lower hand" else "Raise hand") },
                        leadingIcon = { Icon(Icons.Filled.BackHand, contentDescription = null, tint = if (hand) colors.amber else colors.textPrimary) },
                        onClick = { more = false; calls.setHand(!hand) },
                    )
                    if (camera) DropdownMenuItem(
                        text = { Text("Switch camera") },
                        leadingIcon = { Icon(Icons.Filled.Cameraswitch, contentDescription = null) },
                        onClick = { more = false; call.engine.switchCamera() },
                    )
                    if (canChooseOutput) DropdownMenuItem(
                        text = { Text("Audio output") },
                        leadingIcon = { Icon(outputIcon(output), contentDescription = null) },
                        onClick = { more = false; onChooseOutput() },
                    )
                }
            }
        } else {
            if (camera) RoundButton(Icons.Filled.Cameraswitch, "Switch camera", colors.bgSecondary) { call.engine.switchCamera() }
            if (canChooseOutput) RoundButton(outputIcon(output), "Audio output", colors.bgSecondary, onClick = onChooseOutput)
        }
        RoundButton(Icons.Filled.CallEnd, if (call.isGroup) "Leave" else "Hang up", colors.danger, size = 64) { calls.hangUp() }
    }
    }
}

/**
 * The own microphone's level as a green arc round the mute button, clockwise from the top, as long as the level
 * on desktop's meter curve (level^0.6), on a faint full ring. Rises quickly, falls slowly (MicMeter's smoothing).
 */
@Composable
private fun MicRing(level: Float, modifier: Modifier) {
    val colors = TalqTheme.colors
    val target = level.coerceIn(0f, 1f).toDouble().pow(0.6).toFloat()
    var last by remember { mutableFloatStateOf(0f) }
    val shown by animateFloatAsState(target, tween(if (target >= last) 120 else 600, easing = LinearEasing), label = "own mic level")
    SideEffect { last = target }
    Canvas(modifier.clearAndSetSemantics { }) {
        val w = 3.dp.toPx()
        val inset = w / 2
        val arcSize = Size(size.width - w, size.height - w)
        drawArc(colors.textPrimary.copy(alpha = 0.18f), 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(w))
        if (shown > 0.02f) {
            drawArc(colors.online, -90f, 360f * shown, false, Offset(inset, inset), arcSize, style = Stroke(w, cap = StrokeCap.Round))
        }
    }
}

/** The lines under the call's state, each in its own colour. */
@Composable
private fun NoticeLines(lines: List<Pair<String, Color>>) {
    for ((text, ink) in lines) {
        Spacer(Modifier.height(4.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = ink, textAlign = TextAlign.Center)
    }
}

@Composable
private fun landscape(): Boolean = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

@Composable
private fun CenterText(text: String) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.titleMedium, color = TalqTheme.colors.textPrimary, textAlign = TextAlign.Center)
    }
}

@Composable
private fun RoundButton(
    icon: ImageVector,
    label: String,
    fill: Color,
    size: Int = 56,
    iconTint: Color = TalqTheme.colors.textPrimary,
    onClick: () -> Unit,
) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(fill).clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = label, tint = iconTint, modifier = Modifier.size((size * 0.45f).dp))
    }
}

/** Keeps the screen on while this is shown (ringing, video). */
@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/**
 * Hides the status and navigation bars while shown (a swipe from an edge brings them back for a
 * moment) and shows them again when it leaves.
 */
@Composable
private fun HiddenSystemBars() {
    val view = LocalView.current
    DisposableEffect(view) {
        val window = view.context.findActivity()?.window ?: return@DisposableEffect onDispose {}
        val bars = WindowCompat.getInsetsController(window, view)
        val behavior = bars.systemBarsBehavior
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        bars.hide(WindowInsetsCompat.Type.systemBars())
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            bars.systemBarsBehavior = behavior
        }
    }
}

/** Whether touch exploration (a screen reader such as TalkBack) is on; follows it being turned on or off. */
@Composable
private fun touchExplorationOn(): Boolean {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(AccessibilityManager::class.java) }
    var on by remember(manager) { mutableStateOf(manager?.isTouchExplorationEnabled == true) }
    DisposableEffect(manager) {
        if (manager == null) return@DisposableEffect onDispose {}
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { on = it }
        manager.addTouchExplorationStateChangeListener(listener)
        on = manager.isTouchExplorationEnabled
        onDispose { manager.removeTouchExplorationStateChangeListener(listener) }
    }
    return on
}

/** Width by height of what [track] shows, as it arrives; 16:9 until then and without one. */
@Composable
private fun pictureAspect(track: VideoTrack?): Float {
    var aspect by remember(track) { mutableFloatStateOf(16f / 9f) }
    DisposableEffect(track) {
        if (track == null) return@DisposableEffect onDispose {}
        val main = Handler(Looper.getMainLooper())
        var last = 0f
        val sink = VideoSink { frame ->
            val now = frame.rotatedWidth.toFloat() / frame.rotatedHeight.coerceAtLeast(1)
            // The sender changes the size all the time, the shape hardly ever.
            if (now > 0f && abs(now - last) > 0.02f) {
                last = now
                main.post { aspect = now }
            }
        }
        runCatching { track.addSink(sink) }
        onDispose { runCatching { track.removeSink(sink) } }
    }
    return aspect
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/**
 * A libwebrtc video track in a SurfaceView. [overlay] puts it above another video view (the
 * own preview over the other person's picture). The engine disposes a track only a moment
 * after it stops offering it, so this view lets go of it first.
 */
@Composable
private fun VideoView(track: VideoTrack?, egl: WebRtcEngine, mirror: Boolean, fill: Boolean, overlay: Boolean, modifier: Modifier) {
    var view by remember { mutableStateOf<SurfaceViewRenderer?>(null) }
    AndroidView(
        factory = { ctx ->
            SurfaceViewRenderer(ctx).apply {
                init(egl.eglBase.eglBaseContext, null)
                setEnableHardwareScaler(true)
                setScalingType(if (fill) RendererCommon.ScalingType.SCALE_ASPECT_FILL else RendererCommon.ScalingType.SCALE_ASPECT_FIT)
                if (overlay) setZOrderMediaOverlay(true)
                view = this
            }
        },
        update = { it.setMirror(mirror) },
        onRelease = { it.release() },
        modifier = modifier,
    )
    val v = view
    DisposableEffect(track, v) {
        if (track != null && v != null) runCatching { track.addSink(v) }
        onDispose {
            if (track != null && v != null) runCatching { track.removeSink(v) }
        }
    }
}

private const val ENDED_SHOWN_MS = 2_000L
private const val SETTINGS_SHOWN_MS = 6_000L
private const val NOTHING_ARRIVES_MS = 5_000L

/** How long the controls over a full-window share stay up after they were shown or last touched. */
private const val CONTROLS_SHOWN_MS = 4_000L

/** The first showing of the controls over a full-window share. */
private const val CONTROLS_FIRST_SHOWN_MS = 1_500L

/** Answered, their media not offered yet: a desktop callee needs 3-4 s to publish (measured 2026-11-28). */
private const val NOTHING_OFFERED_MS = 12_000L
