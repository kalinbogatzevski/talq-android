package talq.app.ui.files

import android.view.TextureView
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import kotlinx.coroutines.delay
import talq.app.appContainer
import talq.app.ui.message.playTime
import talq.core.model.RichObject
import talq.core.repo.TalkSession

/** Where a screen's videos play in their own messages; null = only full screen (the waiting room). */
val LocalInlineVideos = staticCompositionLocalOf<FileUi?> { null }

/**
 * The video playing in its message: the picture over the card's thumbnail, with the few controls a card has room for.
 * A tap shows and hides them; the corner button makes the video full screen, and closing that comes back here.
 * Scrolled away it pauses. [onRatio]: the picture's own shape, once known.
 */
@Composable
internal fun InlineVideo(file: RichObject, ui: FileUi, session: TalkSession, onRatio: (Float) -> Unit, onLongPress: () -> Unit) {
    val model = ui.model
    val received = LocalContext.current.appContainer.received
    val activity = LocalActivity.current
    val (exo, awake) = rememberStreamedVideo(file, session, model, onFailed = { ui.videoFailed(file, received) }) { true }

    var playing by remember(exo) { mutableStateOf(exo.playWhenReady) }
    var state by remember(exo) { mutableIntStateOf(exo.playbackState) }
    var muted by remember(exo) { mutableStateOf(exo.volume == 0f) }
    var shape by remember(exo) { mutableStateOf(exo.videoSize) }
    var firstPicture by remember(exo) { mutableStateOf(exo.currentPosition > 0) }
    var position by remember(exo) { mutableLongStateOf(exo.currentPosition) }
    var buffered by remember(exo) { mutableLongStateOf(exo.bufferedPosition) }
    var duration by remember(exo) { mutableLongStateOf(exo.duration.coerceAtLeast(0)) }
    /** Where the finger holds the bar; negative = it does not. */
    var held by remember(exo) { mutableFloatStateOf(-1f) }
    var controls by remember(exo) { mutableStateOf(false) }
    var touched by remember(exo) { mutableIntStateOf(0) }

    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                playing = player.playWhenReady
                state = player.playbackState
                position = player.currentPosition
                duration = player.duration.coerceAtLeast(0)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                shape = videoSize
            }

            override fun onRenderedFirstFrame() {
                firstPicture = true
            }
        }
        exo.addListener(listener)
        onDispose {
            exo.removeListener(listener)
            // Scrolled away, or another screen over the chat: it waits where it is. Full screen it plays on.
            // Turning the phone is neither.
            if (!model.fullScreen && activity?.isChangingConfigurations != true) exo.pause()
        }
    }
    LaunchedEffect(exo, playing) {
        while (playing) {
            position = exo.currentPosition
            buffered = exo.bufferedPosition
            delay(250)
        }
    }
    LaunchedEffect(shape) {
        if (shape.width > 0 && shape.height > 0) onRatio(shape.width * shape.pixelWidthHeightRatio / shape.height)
    }
    val over = state == Player.STATE_ENDED
    // Shown while paused or over; else for a moment after a tap.
    LaunchedEffect(touched, playing, over, held >= 0f) {
        if (playing && !over && held < 0f && controls) {
            delay(2500)
            controls = false
        }
    }
    val shown = controls || !playing || over

    // Over the thumbnail, which a picture of a little other shape would leave showing at its sides.
    Box(Modifier.fillMaxSize().background(if (firstPicture) Color.Black else Color.Transparent), contentAlignment = Alignment.Center) {
        val ratio = if (shape.width > 0 && shape.height > 0) shape.width * shape.pixelWidthHeightRatio / shape.height else 16f / 9f
        AndroidView(
            // A TextureView: it scrolls with the list and keeps the card's round corners.
            factory = { TextureView(it).also(exo::setVideoTextureView) },
            modifier = Modifier.aspectRatio(ratio),
            update = { it.keepScreenOn = awake },
            onRelease = { exo.clearVideoTextureView(it) },
        )
        Box(
            Modifier.fillMaxSize().combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClickLabel = "Show the controls",
                onLongClick = onLongPress,
                onDoubleClick = model::makeFullScreen,
                onClick = {
                    controls = !shown
                    touched++
                },
            ),
        )
        if (state == Player.STATE_BUFFERING || !firstPicture) {
            Box(Modifier.size(46.dp).background(Color.Black.copy(alpha = 0.55f), CircleShape), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(26.dp), color = Color.White, strokeWidth = 2.5.dp)
            }
        }
        AnimatedVisibility(shown, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f))))
                    .padding(top = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    over -> CardButton(Icons.Filled.Replay, "Play again") { exo.seekTo(0); exo.play() }
                    playing -> CardButton(Icons.Filled.Pause, "Pause") { exo.pause() }
                    else -> CardButton(Icons.Filled.PlayArrow, "Play") { exo.play() }
                }
                val at = if (held >= 0f) held else if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                val loaded = if (duration > 0) (buffered.toFloat() / duration).coerceIn(0f, 1f) else 0f
                SeekLine(at, loaded, Modifier.weight(1f), onHold = { held = it }) { to ->
                    held = -1f
                    if (duration > 0) {
                        position = (to * duration).toLong()
                        exo.seekTo(position)
                    }
                }
                Text(
                    playTime(if (held >= 0f) (held * duration).toLong() else position),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 8.dp),
                )
                CardButton(if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp, if (muted) "Sound on" else "Sound off") {
                    muted = !muted
                    exo.volume = if (muted) 0f else 1f
                    touched++
                }
                CardButton(Icons.Filled.Fullscreen, "Full screen", model::makeFullScreen)
            }
        }
    }
}

@Composable
private fun CardButton(icon: ImageVector, label: String, onClick: () -> Unit) {
    Box(Modifier.size(width = 36.dp, height = 40.dp).clickable(onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = label, tint = Color.White, modifier = Modifier.size(20.dp))
    }
}

/** A thin line to see and drag: [at] and [loaded] are fractions of the video. */
@Composable
private fun SeekLine(at: Float, loaded: Float, modifier: Modifier, onHold: (Float) -> Unit, onSeek: (Float) -> Unit) {
    Canvas(
        modifier.height(40.dp).pointerInput(Unit) {
            awaitEachGesture {
                fun fraction(x: Float) = (x / size.width).coerceIn(0f, 1f)
                val down = awaitFirstDown()
                // Taken at once: the list must not scroll away under a finger on the line.
                down.consume()
                var to = fraction(down.position.x)
                onHold(to)
                while (true) {
                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                    change.consume()
                    if (!change.pressed) break
                    to = fraction(change.position.x)
                    onHold(to)
                }
                onSeek(to)
            }
        },
    ) {
        val line = 3.dp.toPx()
        fun part(to: Float, alpha: Float) = drawRoundRect(
            Color.White.copy(alpha = alpha),
            topLeft = Offset(0f, (size.height - line) / 2),
            size = Size(size.width * to, line),
            cornerRadius = CornerRadius(line / 2),
        )
        part(1f, 0.3f)
        part(loaded.coerceAtLeast(at), 0.35f)
        part(at, 1f)
        drawCircle(Color.White, radius = 5.5.dp.toPx(), center = Offset(size.width * at, size.height / 2))
    }
}
