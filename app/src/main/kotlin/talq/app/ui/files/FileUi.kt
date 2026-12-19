package talq.app.ui.files

import android.content.ActivityNotFoundException
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import talq.app.theme.ZoomedModalBottomSheet
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import talq.app.appContainer
import talq.app.files.FileNotice
import talq.app.files.ReceivedFiles
import talq.app.theme.TalqTheme
import talq.app.ui.message.ImageViewer
import talq.app.ui.chat.copyToClipboard
import talq.app.ui.chat.sayAnywhere
import talq.core.model.RichObject
import talq.core.repo.TalkSession

/**
 * What a screen can do with a received file: open it (pictures in the viewer, videos in the
 * player, everything else downloaded and handed to a suitable app), save it, share it. One per
 * screen, from [rememberFileUi]; the screen must also place [FileOverlays].
 */
@Stable
class FileUi internal constructor(
    private val received: ReceivedFiles,
    private val open: FileOverlayModel,
    private val pickPlace: (RichObject) -> Unit,
) {
    /** The pictures the viewer swipes through and the one it shows first. */
    internal var viewer: Pair<List<RichObject>, Int>?
        get() = open.viewer
        set(value) {
            open.viewer = value
        }
    internal var video: RichObject?
        get() = open.video
        set(value) = open.show(value)
    internal val model: FileOverlayModel get() = open

    /** Messages shown over the viewer and the player, which cover the screen's own snackbar. */
    internal val overlaySnackbar = SnackbarHostState()

    /** Plays a video in its own message ([InlineVideo]); its corner button makes it full screen. */
    fun playInline(file: RichObject, messageId: Long) = open.show(file, messageId)

    /** Tap on a file that is not a picture and not audio. */
    fun open(file: RichObject) {
        if (file.isVideo && file.path.isNotEmpty()) video = file else received.open(file)
    }

    /**
     * Open the viewer on [file] as the message [messageId] shows it, with [among] (the screen's loaded pictures, each
     * with the id of its message, oldest first) to swipe through, as the screen shows them. The same file shared twice
     * (sent again, forwarded) is there twice, so the page is found by the message as well as the file: the viewer
     * opens on the copy that was tapped, between that message's own neighbours (its album's other pictures), not at
     * the other share's place.
     */
    fun openImage(file: RichObject, messageId: Long, among: List<Pair<Long, RichObject>>) {
        // Not among them (it should be): the file's first share stands in, as when only the file was known.
        val at = among.indexOfFirst { (id, f) -> id == messageId && f.id == file.id }.takeIf { it >= 0 }
            ?: among.indexOfFirst { (_, f) -> f.id == file.id }
        viewer = if (at >= 0) among.map { it.second } to at else listOf(file) to 0
    }

    /** Pictures go to Pictures, the rest to Downloads; before Android 10 the user picks the place. */
    fun save(file: RichObject) {
        if (received.savesThroughPicker) pickPlace(file) else received.save(file)
    }

    fun share(file: RichObject) = received.share(file)
}

/**
 * What is open over the screen. In a ViewModel (of the screen's back-stack entry), so turning
 * the phone does not close the video or the picture; the video plays on without loading again.
 */
internal class FileOverlayModel : ViewModel() {
    var viewer by mutableStateOf<Pair<List<RichObject>, Int>?>(null)
    var video by mutableStateOf<RichObject?>(null)
        private set

    /** The message the video plays in; 0 = in none (an album's tile, the shared files): full screen only. */
    var inMessage by mutableStateOf(0L)
        private set
    var fullScreen by mutableStateOf(false)
        private set

    private var player: ExoPlayer? = null

    /** Where the video was when its player was last taken down. */
    private var positionMs = 0L

    fun show(file: RichObject?, messageId: Long = 0L) {
        releasePlayer()
        positionMs = 0
        video = file
        inMessage = if (file == null) 0L else messageId
        fullScreen = file != null && messageId == 0L
    }

    fun makeFullScreen() {
        fullScreen = video != null
    }

    /** Back into its message, or over. */
    fun closeFullScreen() = if (inMessage != 0L) fullScreen = false else show(null)

    /** The open video's player: the one already playing (the phone was turned), or one from [make], given where to start. */
    fun player(make: (startAtMs: Long) -> ExoPlayer): ExoPlayer = player ?: make(positionMs).also { player = it }

    /** Takes the player down and remembers where it was: the next one goes on from there. */
    fun releasePlayer() {
        val old = player ?: return
        player = null
        positionMs = if (old.playbackState == Player.STATE_ENDED) 0L else old.currentPosition.coerceAtLeast(0)
        old.release()
    }

    override fun onCleared() = releasePlayer()
}

@Composable
fun rememberFileUi(snackbar: SnackbarHostState): FileUi {
    val context = LocalContext.current
    val received = context.appContainer.received
    val scope = rememberCoroutineScope()
    val model: FileOverlayModel = viewModel()

    // Saved (as the file's own JSON): the app may be recreated while the picker is in front.
    var placing by rememberSaveable { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val file = placing?.let { raw -> runCatching { RichObject("file", Json.parseToJsonElement(raw).jsonObject) }.getOrNull() }
        placing = null
        if (uri != null) {
            if (file != null) {
                received.saveTo(file, uri)
            } else {
                // The picker has already made an empty document: do not leave it behind.
                runCatching { DocumentsContract.deleteDocument(context.contentResolver, uri) }
                received.notice.value = FileNotice("The file couldn't be saved. Try again.")
            }
        }
    }
    val ui = remember(received, model) {
        FileUi(received, model) { file ->
            placing = file.raw.toString()
            try {
                picker.launch(file.name.ifBlank { "file" })
            } catch (e: ActivityNotFoundException) {
                placing = null
                received.notice.value = FileNotice("This phone has no file picker to save with.")
            }
        }
    }

    val notice by received.notice.collectAsStateWithLifecycle()
    LaunchedEffect(notice) {
        val shown = notice ?: return@LaunchedEffect
        received.notice.value = null
        // On the screen's scope: clearing the notice restarts this effect, which must not
        // take the message down with it.
        scope.launch {
            val toSave = shown.offerSave
            // The viewer and the player are windows of their own, above the screen's snackbar.
            val host = if (ui.viewer != null || ui.model.fullScreen) ui.overlaySnackbar else snackbar
            val result = host.showSnackbar(
                message = shown.text,
                actionLabel = if (toSave != null) "Save" else null,
                duration = if (toSave != null) SnackbarDuration.Long else SnackbarDuration.Short,
            )
            if (result == SnackbarResult.ActionPerformed && toSave != null) ui.save(toSave)
        }
    }
    return ui
}

/** Streaming did not work (codec, server, connection): the whole file instead. */
internal fun FileUi.videoFailed(file: RichObject, received: ReceivedFiles) {
    video = null
    received.notice.value = FileNotice("Couldn't play ${file.name.ifBlank { "the video" }} here. Downloading it to open in another app.")
    received.open(file)
}

/** The viewer and the player, over the screen. */
@Composable
fun FileOverlays(ui: FileUi, session: TalkSession) {
    val received = LocalContext.current.appContainer.received
    ui.viewer?.let { (images, start) ->
        ImageViewer(
            images, start, session,
            onClose = { ui.viewer = null },
            onSave = ui::save,
            onShare = ui::share,
            snackbar = ui.overlaySnackbar,
            // Remembered: where to open again after the phone was turned.
            onPage = { page -> ui.model.viewer?.let { if (it.second != page) ui.model.viewer = it.first to page } },
        )
    }
    ui.video?.takeIf { ui.model.fullScreen }?.let { file ->
        VideoPlayer(
            file = file,
            session = session,
            model = ui.model,
            snackbar = ui.overlaySnackbar,
            onClose = ui.model::closeFullScreen,
            onFailed = { ui.videoFailed(file, received) },
        )
    }
}

/** Save / Share (and "Show in chat") for one file, as a bottom sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FileActionsSheet(
    file: RichObject,
    ui: FileUi,
    onDismiss: () -> Unit,
    onShowInChat: (() -> Unit)? = null,
    transcript: String? = null,
) {
    val context = LocalContext.current
    ZoomedModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                text = file.name,
                style = MaterialTheme.typography.bodySmall,
                color = TalqTheme.colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 10.dp),
            )
            FileSheetAction("Save", { Icon(Icons.Outlined.FileDownload, contentDescription = null) }) {
                onDismiss()
                ui.save(file)
            }
            FileSheetAction("Share", { Icon(Icons.Outlined.Share, contentDescription = null) }) {
                onDismiss()
                ui.share(file)
            }
            if (transcript != null) FileSheetAction("Copy transcript", { Icon(Icons.Outlined.ContentCopy, contentDescription = null) }) {
                copyToClipboard(context, transcript, "Transcript")
                sayAnywhere(context, "Transcript copied")
                onDismiss()
            }
            if (onShowInChat != null) {
                FileSheetAction("Show in chat", { Icon(Icons.AutoMirrored.Outlined.Chat, contentDescription = null) }) {
                    onDismiss()
                    onShowInChat()
                }
            }
        }
    }
}

@Composable
private fun FileSheetAction(label: String, icon: @Composable () -> Unit, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon()
        Spacer(Modifier.width(16.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
