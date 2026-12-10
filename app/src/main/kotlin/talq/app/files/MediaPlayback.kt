package talq.app.files

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import talq.core.TalkFiles
import talq.core.net.entryRoute
import talq.core.model.RichObject
import talq.core.repo.TalkSession

/**
 * HTTP for the in-app players. The account's header is decided per request ON THE WIRE (a
 * network interceptor sees every redirect hop): it is set for the account's own server over
 * https and removed for everything else. A redirect from https to http is not followed.
 *
 * An account with other ways in to its server (organisation key "entries") streams through the
 * one in use: its route rewrites each request, and follows the redirects itself (OkHttp's own
 * hops would leave without the rewrite). The header is added below, on the wire, so to the route
 * every stream carries the password (held back while a door's 401 waits, rule 10). Without doors
 * (each player is made when it starts) the client is the one it always was.
 */
fun mediaHttpClient(files: TalkFiles): OkHttpClient {
    val builder = OkHttpClient.Builder().followSslRedirects(false)
    val route = files.route
    if (route != null && route.points.hasDoors) {
        builder.followRedirects(false).entryRoute({ route }, followRedirects = true, authorizesOnWire = true)
    }
    return builder
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            val next = request.newBuilder().removeHeader("Authorization")
            files.authorizationFor(request.url.toString())?.let { next.header("Authorization", it) }
            chain.proceed(next.build())
        }
        .build()
}

/**
 * A player that streams the account's files (WebDAV, with Range) through [mediaHttpClient].
 * It takes the audio focus (pauses for a call, quiets other players) and pauses when the
 * headphones are pulled out.
 */
@OptIn(UnstableApi::class)
fun newMediaPlayer(context: Context, files: TalkFiles, speech: Boolean = false): ExoPlayer =
    ExoPlayer.Builder(context)
        .setMediaSourceFactory(DefaultMediaSourceFactory(context)
            .setDataSourceFactory(DefaultDataSource.Factory(context, OkHttpDataSource.Factory(mediaHttpClient(files)))))
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(if (speech) C.AUDIO_CONTENT_TYPE_SPEECH else C.AUDIO_CONTENT_TYPE_MOVIE)
                .build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

/**
 * Voice messages and audio files played inside the chat. ONE plays at a time: starting another
 * stops the first. [stop] (leaving the chat, the app going to the background, signing out)
 * releases the player. Main thread only.
 *
 * @param recording a voice message is being recorded: nothing starts (it would be in the message)
 * @param onFailed streaming did not work for this file (the caller falls back to download-and-open)
 * @param localFile the file already complete on the phone, played from there instead of streamed; null = stream it
 *
 * The speed (1x, 1.5x, 2x) is one stored value for the whole app.
 */
class VoicePlayer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val session: () -> TalkSession?,
    private val recording: () -> Boolean,
    private val onFailed: (RichObject) -> Unit,
    private val localFile: (RichObject) -> java.io.File? = { null },
) {
    /** [fileId] empty = nothing loaded. */
    data class State(
        val fileId: String = "",
        val playing: Boolean = false,
        val loading: Boolean = false,
        val positionMs: Long = 0,
        val durationMs: Long = 0,
    ) {
        val fraction: Float get() = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private val prefs = context.getSharedPreferences("voice_playback", Context.MODE_PRIVATE)
    private val _speed = MutableStateFlow(prefs.getFloat("speed", 1f))
    val speed: StateFlow<Float> = _speed.asStateFlow()

    private var player: ExoPlayer? = null
    private var current: RichObject? = null
    private var ticker: Job? = null
    private var pendingSeek: Float? = null

    private val listener = object : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) = publish()

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                // A seek asked for before the file was loaded (a tap on a resting card's bars).
                pendingSeek?.let { fraction ->
                    player?.takeIf { it.duration > 0 }?.let { p -> p.seekTo((p.duration * fraction).toLong()) }
                    pendingSeek = null
                }
            }
            if (playbackState == Player.STATE_ENDED) {
                // Back to the start, ready to be played again.
                player?.run {
                    pause()
                    seekTo(0)
                }
            }
            publish()
        }

        override fun onPlayerError(error: PlaybackException) {
            val file = current
            stop()
            if (file != null) onFailed(file)
        }
    }

    /** Play [file], or pause/resume it when it is the one loaded. */
    fun toggle(file: RichObject) {
        if (recording()) return
        val loaded = player
        if (loaded != null && current?.id == file.id) {
            if (loaded.isPlaying || (loaded.playWhenReady && loaded.playbackState == Player.STATE_BUFFERING)) loaded.pause() else loaded.play()
            publish()
            return
        }
        stop()
        val session = session() ?: return
        val cached = localFile(file)
        if (file.path.isEmpty() && cached == null) {
            onFailed(file)
            return
        }
        val created = newMediaPlayer(context, session.files, speech = true)
        created.addListener(listener)
        created.setPlaybackSpeed(_speed.value)
        created.setMediaItem(MediaItem.fromUri(cached?.let { Uri.fromFile(it) } ?: Uri.parse(session.files.davUrl(file.path))))
        created.prepare()
        created.play()
        player = created
        current = file
        publish()
        ticker = scope.launch {
            while (isActive) {
                delay(200)
                publish()
            }
        }
    }

    /** Jump to [fraction] (0..1), loading and playing a resting card before seeking it. */
    fun seek(file: RichObject, fraction: Float) {
        if (current?.id != file.id || player == null) {
            toggle(file)
            pendingSeek = fraction.coerceIn(0f, 1f)
            if (player?.playbackState == Player.STATE_READY) seek(file, fraction)
            return
        }
        val loaded = player ?: return
        if (loaded.duration <= 0) { pendingSeek = fraction.coerceIn(0f, 1f); return }
        pendingSeek = null
        loaded.seekTo((loaded.duration * fraction.coerceIn(0f, 1f)).toLong())
        publish()
    }

    fun cycleSpeed() {
        val next = when (_speed.value) { 1f -> 1.5f; 1.5f -> 2f; else -> 1f }
        setSpeed(next)
    }

    fun setSpeed(speed: Float) {
        val chosen = speed.takeIf { it == 1f || it == 1.5f || it == 2f } ?: return
        _speed.value = chosen
        prefs.edit().putFloat("speed", chosen).apply()
        player?.setPlaybackSpeed(chosen)
    }

    fun pause() {
        player?.pause()
    }

    fun stop() {
        ticker?.cancel()
        ticker = null
        player?.run {
            removeListener(listener)
            release()
        }
        player = null
        current = null
        pendingSeek = null
        _state.value = State()
    }

    private fun publish() {
        val loaded = player
        val file = current
        if (loaded == null || file == null) return
        _state.value = State(
            fileId = file.id,
            playing = loaded.isPlaying,
            loading = loaded.playbackState == Player.STATE_BUFFERING || loaded.playbackState == Player.STATE_IDLE,
            positionMs = loaded.currentPosition.coerceAtLeast(0),
            durationMs = loaded.duration.takeIf { it > 0 } ?: 0,
        )
    }
}
