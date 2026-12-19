package talq.app.ui.files

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import talq.app.theme.ZoomedDialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import talq.app.appContainer
import talq.app.files.RecordingState
import talq.app.files.newMediaPlayer
import talq.core.model.RichObject
import talq.core.repo.TalkSession

/**
 * A video, full screen, streamed from the account's files (WebDAV with Range) with the
 * account's credentials, which go to the account's own server only (`mediaHttpClient`).
 * [onFailed] when it cannot be played this way.
 *
 * [model] holds the player, so it plays on while the phone is turned. The screen stays on while the
 * video plays (or loads in the middle of playing), and goes off as usual when it is paused or over.
 */
@Composable
internal fun VideoPlayer(
    file: RichObject,
    session: TalkSession,
    onClose: () -> Unit,
    onFailed: () -> Unit,
    model: FileOverlayModel,
    snackbar: SnackbarHostState? = null,
) {
    ZoomedDialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val (exo, awake) = rememberStreamedVideo(file, session, model, onFailed) { model.inMessage != 0L }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(
                factory = { PlayerView(it).apply { player = exo } },
                modifier = Modifier.fillMaxSize(),
                update = { it.keepScreenOn = awake },
                // The player may outlive this view: it must not keep hold of it.
                onRelease = { it.player = null },
            )
            Row(
                modifier = Modifier.fillMaxWidth().systemBarsPadding().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White) }
                Text(
                    file.name,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (snackbar != null) SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).systemBarsPadding())
        }
    }
}

/** The player of a video on screen, and whether the screen must stay on for it now. */
internal data class StreamedVideo(val player: ExoPlayer, val awake: Boolean)

/**
 * [model]'s player for [file], made and started when there is none yet. It pauses when the app is left (nothing plays
 * behind the lock screen or another app; turning the phone is neither). When this leaves the screen the player goes
 * with it, unless [keeps]: then it only pauses, or plays on where it is shown next.
 */
@Composable
internal fun rememberStreamedVideo(
    file: RichObject,
    session: TalkSession,
    model: FileOverlayModel,
    onFailed: () -> Unit,
    keeps: () -> Boolean,
): StreamedVideo {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val failed by rememberUpdatedState(onFailed)
    val exo = remember(file.id) {
        model.player { startAtMs ->
            // A voice message that is playing gives way.
            context.appContainer.voice.stop()
            newMediaPlayer(context.applicationContext, session.files).apply {
                setMediaItem(MediaItem.fromUri(session.files.davUrl(file.path)), startAtMs)
                prepare()
                // Not by itself while a voice message is recorded (it would be in the message).
                playWhenReady = context.appContainer.voiceMessages.state.value !is RecordingState.Recording
            }
        }
    }
    var awake by remember(exo) { mutableStateOf(exo.keepsScreenOn) }
    DisposableEffect(exo) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                awake = player.keepsScreenOn
            }

            override fun onPlayerError(error: PlaybackException) = failed()
        }
        exo.addListener(listener)
        // It may have failed while the phone was being turned, with nobody listening.
        if (exo.playerError != null) failed()
        onDispose {
            exo.removeListener(listener)
            if (activity?.isChangingConfigurations != true && !keeps()) model.releasePlayer()
        }
    }
    LifecycleStartEffect(exo) {
        onStopOrDispose { if (activity?.isChangingConfigurations != true && lifecycle.currentState < Lifecycle.State.STARTED) exo.pause() }
    }
    return StreamedVideo(exo, awake)
}

/** Playing, or loading in the middle of playing. */
private val Player.keepsScreenOn: Boolean
    get() = playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)
