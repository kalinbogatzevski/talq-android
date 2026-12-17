package talq.app.ui.call

import kotlin.math.pow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.SideEffect
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.AnimationSpec
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.automirrored.outlined.ScreenShare
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.viewinterop.AndroidView
import org.webrtc.EglBase
import org.webrtc.EglRenderer
import org.webrtc.GlRectDrawer
import org.webrtc.VideoFrame
import org.webrtc.VideoSink
import org.webrtc.VideoTrack
import talq.app.call.CallController
import talq.app.theme.TalqTheme
import talq.app.ui.common.Avatar
import talq.core.call.CallParticipant
import talq.core.call.MediaConnection
import talq.core.call.StreamKind
import talq.core.call.SubscriberKey
import talq.core.call.substreamFor
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/*
 * The call screen's middle when more than one other person is in the call, or someone shares a
 * screen: tiles by count (2 stacked, 3-4 in two columns, 5 and more in a scrolling grid of two
 * columns), and a shared screen on top with the people as a strip under it (in landscape the
 * screen fills the whole window and the rest comes over it on a tap). Tiles and the screen
 * are drawn on TextureViews (libwebrtc's EglRenderer): unlike a SurfaceView they clip, scroll and
 * scale with the rest of the screen. Each camera tile asks for the simulcast layer its height
 * deserves (`substreamFor`); a tile that leaves the screen, and every camera while a screen is
 * shown, asks for the lowest.
 */

/** The newest person sharing a screen whose picture has arrived, by sid; null when nobody shares. */
fun shownScreen(participants: List<CallParticipant>, videos: Map<SubscriberKey, VideoTrack>, picked: String?): CallParticipant? {
    val sharing = participants.filter { it.sharing && videos[SubscriberKey(it.sid, StreamKind.Screen)] != null }
    return sharing.firstOrNull { it.sid == picked } ?: sharing.lastOrNull()
}

/** The tiles of everyone else in a group call (two or more people, nobody sharing). */
@Composable
fun PeopleGrid(call: CallController.ActiveCall, participants: List<CallParticipant>, videos: Map<SubscriberKey, VideoTrack>, modifier: Modifier) {
    val gap = 6.dp
    when (participants.size) {
        2 -> Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
            for (p in participants) PersonTile(call, p, videos, Modifier.weight(1f).fillMaxWidth())
        }
        3, 4 -> Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
            for (row in participants.chunked(2)) {
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    for (p in row) PersonTile(call, p, videos, Modifier.weight(1f).fillMaxSize())
                }
            }
        }
        else -> BoxWithConstraints(modifier) {
            val tileHeight = (maxHeight - gap * 2) / 3
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                verticalArrangement = Arrangement.spacedBy(gap),
                horizontalArrangement = Arrangement.spacedBy(gap),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(participants, key = { it.sid }) { p ->
                    PersonTile(call, p, videos, Modifier.fillMaxWidth().height(tileHeight))
                }
            }
        }
    }
}

/** One person: their camera, or their picture and name; their name, a mic-off mark, a frame while they speak. */
@Composable
fun PersonTile(call: CallController.ActiveCall, p: CallParticipant, videos: Map<SubscriberKey, VideoTrack>, modifier: Modifier) {
    val colors = TalqTheme.colors
    // The tile's size on the screen in the phone's own dp, which is what the layer is chosen for. Not this
    // composition's density: "Interface size" (TalqAppTheme) rescales that, and a bigger interface would then ask
    // the sender for a lower-quality picture of the same pixels.
    val phoneDensity = LocalContext.current.resources.displayMetrics.density
    val track = videos[SubscriberKey(p.sid, StreamKind.Camera)]
    val signal by call.engine.signalQuality.collectAsStateWithLifecycle()
    val levels by call.engine.audioLevels.collectAsStateWithLifecycle()
    var layer by remember(p.sid) { mutableIntStateOf(-1) }
    // Off the screen (scrolled away, or the grid gave way to a screen share): the lowest layer.
    DisposableEffect(p.sid) {
        onDispose { call.session.setSubstream(p.sid, 0) }
    }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier
            .clip(shape)
            .background(colors.bgSecondary)
            .then(if (p.speaking) Modifier.border(3.dp, colors.amber, shape) else Modifier)
            .onSizeChanged { size ->
                val heightDp = size.height / phoneDensity
                val next = substreamFor(heightDp, layer)
                if (next != layer) {
                    layer = next
                    call.session.setSubstream(p.sid, next)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (p.video && track != null) {
            VideoTexture(track, call.engine.eglBase, fill = true, modifier = Modifier.fillMaxSize())
        } else {
            PersonPicture(call, p, size = 72)
        }
        val waiting = (p.audio || p.video) && p.camera != MediaConnection.Connected
        if (waiting) {
            Text(
                if (p.camera == MediaConnection.Failed) "Reconnecting…" else "Connecting…",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary,
                modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp),
            )
        }
        if (p.handRaised) HandBadge(Modifier.align(Alignment.TopStart).padding(8.dp))
        NameLabel(p, signal[p.sid], levels[p.sid], Modifier.align(Alignment.BottomStart).padding(8.dp))
    }
}

/** A person's avatar (their account's picture, else their initials). */
@Composable
fun PersonPicture(call: CallController.ActiveCall, p: CallParticipant, size: Int) {
    val client = call.account.client
    val url = if (p.userId.isNotEmpty()) client.userAvatarUrl(p.userId, 256) else ""
    Avatar(url, client.authorizationHeader, p.displayName, size = size.dp)
}

@Composable
private fun NameLabel(p: CallParticipant, signal: Int?, level: Float?, modifier: Modifier) {
    val colors = TalqTheme.colors
    Row(
        modifier
            .clip(RoundedCornerShape(8.dp))
            .background(colors.bgPrimary.copy(alpha = 0.72f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (signal != null) {
            SignalBars(signal)
            Spacer(Modifier.width(6.dp))
        }
        if (!p.audio) {
            Icon(Icons.Filled.MicOff, contentDescription = "Microphone off", tint = colors.danger, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
        }
        Text(
            p.displayName, style = MaterialTheme.typography.labelMedium, color = colors.textPrimary, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
        )
        // Hidden while muted: the crossed microphone already says there is no sound.
        if (p.audio && level != null) {
            Spacer(Modifier.width(6.dp))
            MicMeter(level)
        }
    }
}

/**
 * TalQ for desktop's mic meter (CallStage's name plate): a short track with a green fill as long as the sound's
 * level, on a perceptual curve (level^0.6) so quiet speech still shows. It rises quickly and falls slowly, like a
 * VU meter. Green whoever speaks: who is speaking is the tile's frame, the meter is only the level.
 */
@Composable
internal fun MicMeter(level: Float, modifier: Modifier = Modifier) {
    val colors = TalqTheme.colors
    val target = level.coerceIn(0f, 1f).toDouble().pow(0.6).toFloat()
    val shown by animateFloatAsState(target, smoothedLevel(target), label = "mic level")
    Canvas(modifier.size(36.dp, 5.dp).clearAndSetSemantics { }) {
        val r = CornerRadius(size.height / 2)
        drawRoundRect(colors.textPrimary.copy(alpha = 0.18f), cornerRadius = r)
        if (shown > 0.02f) drawRoundRect(colors.online, size = Size(size.width * shown, size.height), cornerRadius = r)
    }
}

/** Up in 120 ms, down in 600 ms: desktop's fast attack and slow decay, over the 500 ms between readings. */
@Composable
private fun smoothedLevel(target: Float): AnimationSpec<Float> {
    var last by remember { mutableFloatStateOf(0f) }
    val up = target >= last
    SideEffect { last = target }
    return tween(if (up) 120 else 600, easing = LinearEasing)
}

/**
 * TalQ for desktop's signal bars: three rising bars, as many filled as [level] (SignalQuality: 0 lost
 * .. 3 good), green, amber or red; lost is all three dim grey ("no signal", not an alarm).
 */
@Composable
internal fun SignalBars(level: Int, modifier: Modifier = Modifier) {
    val colors = TalqTheme.colors
    val color = when {
        level >= 3 -> colors.online
        level == 2 -> colors.amber
        level == 1 -> colors.danger
        else -> colors.textSecondary
    }
    val word = when (level) {
        3 -> "good"
        2 -> "fair"
        1 -> "poor"
        else -> "lost"
    }
    Canvas(modifier.size(13.dp, 10.dp).semantics { contentDescription = "Signal $word" }) {
        val barW = 3.dp.toPx()
        val gap = 2.dp.toPx()
        for (b in 0 until 3) {
            val h = (4 + b * 3).dp.toPx()
            val alpha = if (b < level) 1f else if (level == 0) 0.30f else 0.22f
            drawRoundRect(
                color.copy(alpha = color.alpha * alpha),
                topLeft = Offset(b * (barW + gap), size.height - h),
                size = Size(barW, h),
                cornerRadius = CornerRadius(1.dp.toPx()),
            )
        }
    }
}

/** A shared screen's view, placed with a modifier and what a single tap does. */
typealias ScreenView = @Composable (Modifier, () -> Unit) -> Unit

/**
 * The view of a shared screen [track] (null without one), kept as long as the track: [ScreenStage]
 * (upright) and [FullScreenShare] (sideways) both place it, so turning the phone moves the view, and
 * the picture it shows, instead of building a new one that stays empty until the sharer's screen
 * changes (a still screen sends no new frames).
 */
@Composable
fun rememberScreenView(track: VideoTrack?, egl: EglBase): ScreenView? = remember(track, egl) {
    track?.let { t -> movableContentOf { modifier: Modifier, onTap: () -> Unit -> ZoomableScreen(t, egl, modifier, onTap) } }
}

/**
 * A shared screen on top, the people as a strip of small pictures under it. Pinch to zoom (up to
 * 4x) and drag; a double tap goes back to the whole screen. Several shares at once: chips above
 * switch between them. In landscape the call screen shows [FullScreenShare] instead. [screen]: the
 * sharer's [rememberScreenView].
 */
@Composable
fun ScreenStage(
    call: CallController.ActiveCall,
    sharer: CallParticipant,
    participants: List<CallParticipant>,
    videos: Map<SubscriberKey, VideoTrack>,
    screen: ScreenView?,
    onPick: (String) -> Unit,
    modifier: Modifier,
) {
    val colors = TalqTheme.colors
    LowestCameras(call, participants)
    Column(modifier) {
        SharerChips(sharer, participants, onPick, Modifier.padding(bottom = 4.dp))
        Box(
            Modifier.weight(1f).fillMaxWidth().clipToBounds().background(colors.bgPrimary),
            contentAlignment = Alignment.Center,
        ) {
            screen?.invoke(Modifier, {})
            ScreenLabel(sharer, Modifier.align(Alignment.TopStart).padding(8.dp))
        }
        PeopleStrip(call, participants, videos, Modifier.padding(top = 8.dp))
    }
}

/**
 * A shared screen over the whole window (landscape): fitted, with the zoom, drag and double tap
 * of [ScreenStage]. A tap shows or hides the call's controls over it on a scrim: [top] (the
 * call's name, state and notices) with the sharer chips (or whose screen it is), the people strip
 * and [bottom] (the call's buttons). [onTap] shows or hides them: on a tap, on Enter, Space or a
 * D-pad centre while the screen has the keyboard focus, and with `assisted` true when an
 * accessibility service asked for it (the screen's click action). [onTouch] hears every press and
 * key anywhere on it, also on the controls, without taking it. [screen]: the sharer's
 * [rememberScreenView].
 */
@Composable
fun FullScreenShare(
    call: CallController.ActiveCall,
    sharer: CallParticipant,
    participants: List<CallParticipant>,
    videos: Map<SubscriberKey, VideoTrack>,
    screen: ScreenView?,
    onPick: (String) -> Unit,
    controlsShown: Boolean,
    onTap: (assisted: Boolean) -> Unit,
    onTouch: () -> Unit,
    top: @Composable ColumnScope.() -> Unit,
    bottom: @Composable ColumnScope.() -> Unit,
) {
    val colors = TalqTheme.colors
    val touch by rememberUpdatedState(onTouch)
    LowestCameras(call, participants)
    Box(
        Modifier.fillMaxSize().background(colors.bgPrimary).pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    if (awaitPointerEvent(PointerEventPass.Initial).type == PointerEventType.Press) touch()
                }
            }
        }.onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown) touch()
            false
        },
        contentAlignment = Alignment.Center,
    ) {
        if (screen != null) {
            screen(
                Modifier.semantics {
                    contentDescription = "${sharer.displayName}'s screen"
                    onClick(label = if (controlsShown) "Hide call controls" else "Show call controls") {
                        onTap(true)
                        true
                    }
                }.onKeyEvent {
                    // Not clickable(): that would take the taps the zoom's own detector handles.
                    val activates = it.key == Key.Enter || it.key == Key.NumPadEnter ||
                        it.key == Key.Spacebar || it.key == Key.DirectionCenter
                    if (activates && it.type == KeyEventType.KeyUp) onTap(false)
                    activates
                }.focusable(),
                { onTap(false) },
            )
        }
        val featured = featuredCamera(participants, videos)
        if (!controlsShown) {
            // As in other meeting apps: with the controls hidden, the person speaking (else the
            // first camera that is on) floats small in a corner over the shared screen. It takes
            // no touches: a tap or a pinch on it reaches the screen under it.
            featured?.let { (person, camera) ->
                val shape = RoundedCornerShape(10.dp)
                Box(
                    Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(12.dp)
                        .size(160.dp, 90.dp).clip(shape).background(colors.bgSecondary)
                        .then(if (person.speaking) Modifier.border(3.dp, colors.amber, shape) else Modifier),
                ) {
                    VideoTexture(camera, call.engine.eglBase, fill = true, modifier = Modifier.fillMaxSize())
                    if (person.handRaised) HandBadge(Modifier.align(Alignment.TopStart).padding(4.dp), size = 28.dp)
                    Text(
                        person.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.align(Alignment.BottomStart).padding(4.dp)
                            .clip(RoundedCornerShape(6.dp)).background(colors.bgPrimary.copy(alpha = 0.72f))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
        }
        if (controlsShown) {
            // Nothing here handles touches but the controls themselves: a tap or a pinch
            // anywhere else reaches the screen under the scrim.
            Box(Modifier.fillMaxSize().background(colors.bgPrimary.copy(alpha = SCRIM_ALPHA)).safeDrawingPadding().padding(horizontal = 24.dp)) {
                Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    top()
                    Spacer(Modifier.height(8.dp))
                    if (participants.count { it.sharing } > 1) SharerChips(sharer, participants, onPick) else ScreenLabel(sharer, Modifier)
                }
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    PeopleStrip(call, participants, videos)
                    bottom()
                }
            }
        }
    }
}

/**
 * The camera to float over a full-window share: whoever speaks now, else whoever spoke last, else
 * the first person whose camera is on; null when no camera is on.
 */
@Composable
internal fun featuredCamera(participants: List<CallParticipant>, videos: Map<SubscriberKey, VideoTrack>): Pair<CallParticipant, VideoTrack>? {
    val withCamera = participants.mapNotNull { p -> videos[SubscriberKey(p.sid, StreamKind.Camera)]?.takeIf { p.video }?.let { p to it } }
    val speaking = withCamera.firstOrNull { it.first.speaking }?.first?.sid
    var lastSpeaker by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(speaking) { if (speaking != null) lastSpeaker = speaking }
    return withCamera.firstOrNull { it.first.sid == (speaking ?: lastSpeaker) } ?: withCamera.firstOrNull()
}

/**
 * The call in its small window (picture-in-picture): one picture and nothing to press, Android puts the microphone and
 * Hang up over it on a tap. The shared screen, else the [camera] of whoever speaks, else the picture of [peer] (or the
 * conversation's name). [line]: said only when the call is not plainly running. [handUp]: somebody raised a hand.
 */
@Composable
internal fun PipCall(
    call: CallController.ActiveCall,
    sharer: CallParticipant?,
    screen: ScreenView?,
    camera: Pair<CallParticipant, VideoTrack>?,
    peer: CallParticipant?,
    line: String?,
    muted: Boolean,
    handUp: Boolean,
) {
    val colors = TalqTheme.colors
    val phoneDensity = LocalContext.current.resources.displayMetrics.density
    var height by remember { mutableIntStateOf(0) }
    val shown = camera?.takeIf { sharer == null || screen == null }
    // The layer the small picture deserves; whoever it showed before goes to the lowest.
    DisposableEffect(shown?.first?.sid) {
        val sid = shown?.first?.sid
        onDispose { if (sid != null) call.session.setSubstream(sid, 0) }
    }
    LaunchedEffect(shown?.first?.sid, height) {
        val sid = shown?.first?.sid
        if (sid != null && height > 0) call.session.setSubstream(sid, substreamFor(height / phoneDensity, -1))
    }
    Box(Modifier.fillMaxSize().background(colors.bgPrimary).onSizeChanged { height = it.height }, contentAlignment = Alignment.Center) {
        when {
            sharer != null && screen != null -> screen(Modifier) {}
            shown != null -> VideoTexture(shown.second, call.engine.eglBase, fill = true, modifier = Modifier.fillMaxSize())
            peer != null -> PersonPicture(call, peer, size = 72)
            else -> Text(
                call.title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(12.dp),
            )
        }
        val label = Modifier.padding(6.dp).clip(RoundedCornerShape(8.dp)).background(colors.bgPrimary.copy(alpha = 0.72f))
        if (line != null) {
            Text(
                line, style = MaterialTheme.typography.labelMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomCenter).then(label).padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
        if (handUp) HandBadge(Modifier.align(Alignment.TopStart).padding(6.dp), size = 28.dp)
        if (muted) {
            Icon(
                Icons.Filled.MicOff, contentDescription = "Your microphone is off", tint = colors.danger,
                modifier = Modifier.align(Alignment.TopEnd).then(label).padding(3.dp).size(18.dp),
            )
        }
    }
}

/** Every camera at its lowest while a screen is shown: the strip and the corner show them small. */
@Composable
private fun LowestCameras(call: CallController.ActiveCall, participants: List<CallParticipant>) {
    LaunchedEffect(participants.map { it.sid }) {
        for (p in participants) call.session.setSubstream(p.sid, 0)
    }
}

/** One chip per person sharing a screen, to pick which one is shown; nothing when only one shares. */
@Composable
private fun SharerChips(sharer: CallParticipant, participants: List<CallParticipant>, onPick: (String) -> Unit, modifier: Modifier = Modifier) {
    val sharers = participants.filter { it.sharing }
    if (sharers.size < 2) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).then(modifier), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (s in sharers) {
            FilterChip(
                selected = s.sid == sharer.sid,
                onClick = { onPick(s.sid) },
                label = { Text(s.displayName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.AutoMirrored.Outlined.ScreenShare, contentDescription = null, modifier = Modifier.size(16.dp)) },
            )
        }
    }
}

/** "Name's screen", on a small dark label. */
@Composable
private fun ScreenLabel(sharer: CallParticipant, modifier: Modifier) {
    val colors = TalqTheme.colors
    Text(
        "${sharer.displayName}'s screen",
        style = MaterialTheme.typography.labelMedium,
        color = colors.textSecondary,
        modifier = modifier.clip(RoundedCornerShape(8.dp)).background(colors.bgPrimary.copy(alpha = 0.72f)).padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

/**
 * Everyone else as a scrolling row with names, a frame while they speak: a person whose camera is
 * on shows it, small (the lowest layer, see [LowestCameras]); anyone else shows their picture.
 */
@Composable
private fun PeopleStrip(
    call: CallController.ActiveCall,
    participants: List<CallParticipant>,
    videos: Map<SubscriberKey, VideoTrack>,
    modifier: Modifier = Modifier,
) {
    val colors = TalqTheme.colors
    val signal by call.engine.signalQuality.collectAsStateWithLifecycle()
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).then(modifier),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Bottom,
    ) {
        for (p in participants) {
            val camera = videos[SubscriberKey(p.sid, StreamKind.Camera)]?.takeIf { p.video }
            val shape = if (camera != null) RoundedCornerShape(10.dp) else RoundedCornerShape(26.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(if (camera != null) 128.dp else 64.dp)) {
                Box(
                    (if (camera != null) Modifier.size(128.dp, 72.dp) else Modifier.size(52.dp)).clip(shape)
                        .background(colors.bgSecondary)
                        .then(if (p.speaking) Modifier.border(3.dp, colors.amber, shape) else Modifier),
                    contentAlignment = Alignment.Center,
                ) {
                    if (camera != null) {
                        VideoTexture(camera, call.engine.eglBase, fill = true, modifier = Modifier.fillMaxSize())
                    } else {
                        PersonPicture(call, p, size = 48)
                    }
                    if (p.handRaised) HandBadge(Modifier.align(Alignment.TopStart), size = 24.dp)
                    if (!p.audio) {
                        Icon(
                            Icons.Filled.MicOff, contentDescription = "Microphone off", tint = colors.danger,
                            modifier = Modifier.align(Alignment.BottomEnd).size(16.dp).clip(RoundedCornerShape(8.dp)).background(colors.bgPrimary),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    signal[p.sid]?.let {
                        SignalBars(it)
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(p.displayName, style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * A screen fitted into the space (its own aspect ratio), with pinch to zoom, drag and double tap.
 * [onTap]: a single tap ([modifier] can describe it for accessibility services).
 */
@Composable
private fun ZoomableScreen(track: VideoTrack, egl: EglBase, modifier: Modifier = Modifier, onTap: () -> Unit = {}) {
    val tap by rememberUpdatedState(onTap)
    var aspect by remember(track) { mutableFloatStateOf(16f / 9f) }
    var scale by remember(track) { mutableFloatStateOf(1f) }
    var offset by remember(track) { mutableStateOf(Offset.Zero) }
    BoxWithConstraints(
        modifier.fillMaxSize()
            .pointerInput(track) {
                detectTapGestures(
                    onTap = { tap() },
                    onDoubleTap = {
                        scale = 1f
                        offset = Offset.Zero
                    },
                )
            }
            .pointerInput(track) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val next = (scale * zoom).coerceIn(1f, MAX_ZOOM)
                    scale = next
                    val maxX = size.width * (next - 1f) / 2f
                    val maxY = size.height * (next - 1f) / 2f
                    offset = if (next == 1f) Offset.Zero else Offset(
                        (offset.x + pan.x).coerceIn(-maxX, maxX),
                        (offset.y + pan.y).coerceIn(-maxY, maxY),
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // A new size (the phone turned, the people strip grew): the offset stays within the zoomed picture.
        LaunchedEffect(constraints.maxWidth, constraints.maxHeight) {
            val maxX = constraints.maxWidth * (scale - 1f) / 2f
            val maxY = constraints.maxHeight * (scale - 1f) / 2f
            offset = Offset(offset.x.coerceIn(-maxX, maxX), offset.y.coerceIn(-maxY, maxY))
        }
        VideoTexture(
            track, egl, fill = false,
            onFrameSize = { w, h -> if (w > 0 && h > 0) aspect = w.toFloat() / h },
            modifier = Modifier.aspectRatio(aspect, matchHeightConstraintsFirst = maxWidth / maxHeight > aspect)
                .graphicsLayer(scaleX = scale, scaleY = scale, translationX = offset.x, translationY = offset.y),
        )
    }
}

/**
 * A video track on a TextureView. [fill] crops to the view (tiles); otherwise the view is meant
 * to have the picture's own aspect ratio ([onFrameSize] tells it). The engine disposes a track
 * only a moment after it stops offering it, so the view lets go of it first.
 */
@Composable
fun VideoTexture(track: VideoTrack, egl: EglBase, fill: Boolean, modifier: Modifier, onFrameSize: (Int, Int) -> Unit = { _, _ -> }) {
    var view by remember { mutableStateOf<VideoTextureView?>(null) }
    AndroidView(
        factory = { ctx -> VideoTextureView(ctx, egl.eglBaseContext, fill).also { view = it } },
        update = { it.onFrameSize = onFrameSize },
        onRelease = { it.release() },
        modifier = modifier,
    )
    val v = view
    DisposableEffect(track, v) {
        if (v != null) runCatching { track.addSink(v) }
        onDispose { if (v != null) runCatching { track.removeSink(v) } }
    }
}

/**
 * libwebrtc's EglRenderer drawing into a TextureView. [fill] crops the picture to the view's
 * aspect ratio; otherwise the whole picture is drawn (the view has its aspect ratio). Frame sizes
 * are reported on the main thread. Taken off the window and put back (moved elsewhere on the
 * screen), it keeps its surface and the renderer's drawing surface on it: the surface still holds
 * the last picture, which a new one would not have until the next frame.
 */
@SuppressLint("ViewConstructor")
class VideoTextureView(context: Context, shared: EglBase.Context, private val fill: Boolean) : TextureView(context), TextureView.SurfaceTextureListener, VideoSink {
    private val renderer = EglRenderer("talq-tile")
    @Volatile var onFrameSize: (Int, Int) -> Unit = { _, _ -> }
    private var frameWidth = 0
    private var frameHeight = 0
    private var released = false

    // Main thread: the surface kept while the view is off the window.
    private var kept: SurfaceTexture? = null

    init {
        renderer.init(shared, EglBase.CONFIG_PLAIN, GlRectDrawer())
        surfaceTextureListener = this
    }

    override fun onFrame(frame: VideoFrame) {
        val w = frame.rotatedWidth
        val h = frame.rotatedHeight
        if (w != frameWidth || h != frameHeight) {
            frameWidth = w
            frameHeight = h
            post { onFrameSize(w, h) }
        }
        renderer.onFrame(frame)
    }

    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
        if (released) return
        aspect(width, height)
        renderer.createEglSurface(surface)
    }

    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = aspect(width, height)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val k = kept ?: return
        kept = null
        // The view's own surface comes from the window only once it is drawn: none yet here.
        if (!released && surfaceTexture == null) {
            setSurfaceTexture(k)
        } else {
            renderer.releaseEglSurface { k.release() }
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        if (!released) {
            // Off the window (only then does a TextureView let go of its surface): kept for a return.
            kept = surface
            return false
        }
        val done = CountDownLatch(1)
        renderer.releaseEglSurface { done.countDown() }
        done.await(SURFACE_RELEASE_WAIT_MS, TimeUnit.MILLISECONDS)
        return true
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}

    private fun aspect(width: Int, height: Int) {
        if (width > 0 && height > 0) renderer.setLayoutAspectRatio(if (fill) width.toFloat() / height else 0f)
    }

    fun release() {
        if (released) return
        released = true
        renderer.release()
        // After the renderer: its drawing surface was on it.
        kept?.release()
        kept = null
    }

    private companion object {
        const val SURFACE_RELEASE_WAIT_MS = 1_000L
    }
}

private const val MAX_ZOOM = 4f

/** How much the controls over a full-window share darken it. */
private const val SCRIM_ALPHA = 0.6f
