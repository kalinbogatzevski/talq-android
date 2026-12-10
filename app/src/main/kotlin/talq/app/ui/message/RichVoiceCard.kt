package talq.app.ui.message

import android.text.format.Formatter
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import talq.app.appContainer
import talq.app.push.NotificationGate
import talq.app.theme.TalqTheme
import talq.app.ui.chat.copyToClipboard
import talq.app.ui.chat.sayAnywhere
import talq.app.ui.common.LocalPicturesFromPhone
import talq.app.ui.common.WAITING_FOR_SERVER
import talq.core.model.ChatMessage
import talq.core.model.RichObject
import talq.core.model.Transcript
import talq.core.model.TranscriptFailure
import talq.core.model.TranscriptKey
import talq.core.repo.TalkSession

/**
 * A voice message or an audio file: the play disc, the loudness bars (tap or drag sideways to seek), the speed, the
 * length under them, and for a voice message its transcript. Every control passes touch and hold on to the
 * message's actions ([onLongPress]). [onBubble]: drawn on a chat bubble, with no ground of its own; elsewhere (the
 * Voice tab of shared files) the card has its own fill, so the transcript's well still shows.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RichVoiceCard(
    file: RichObject,
    voiceMessage: Boolean,
    message: ChatMessage?,
    session: TalkSession,
    onLongPress: () -> Unit,
    onBubble: Boolean = true,
) {
    val context = LocalContext.current
    val container = context.appContainer
    val colors = TalqTheme.colors
    val player by container.voice.state.collectAsStateWithLifecycle()
    val speed by container.voice.speed.collectAsStateWithLifecycle()
    val shapes by container.waveforms.shapes.collectAsStateWithLifecycle()
    val shape = shapes[container.waveforms.key(file)]
    val state = player.takeIf { it.fileId == file.id }
    val account = remember(session) { NotificationGate.accountKey(session) }
    val playedVersion by container.playedVoice.version.collectAsStateWithLifecycle()
    // Received voice messages only: the dot means "not heard yet", which an own message never is.
    val unplayed = playedVersion.let {
        voiceMessage && message != null && !session.isMe(message.actorType, message.actorId) &&
            container.playedVoice.unplayed(account, message.id, message.timestamp)
    }
    val waiting = LocalPicturesFromPhone.current
    // Only while the card is composed: leaving the screen cancels it, and that takes it out of the queue.
    LaunchedEffect(file.id, file.etag) { container.waveforms.load(file) }
    LaunchedEffect(state?.playing, message?.id) {
        if (state?.playing == true && message != null) container.playedVoice.mark(account, message.id)
    }
    // Play from a point; a resting card is loaded and starts there. Lifting the size limit is for voice messages only.
    val seekTo: (Float) -> Unit = { at ->
        if (waiting) sayAnywhere(context, WAITING_FOR_SERVER) else {
            container.voice.seek(file, at.coerceIn(0f, 1f))
            container.waveforms.request(file, played = voiceMessage)
        }
    }
    // The gesture handlers start once per file: they read these, never values captured then.
    val seekNow by rememberUpdatedState(seekTo)
    val longPressNow by rememberUpdatedState(onLongPress)
    var dragTo by remember(file.id) { mutableStateOf<Float?>(null) }
    val fraction = state?.fraction ?: 0f
    val bars = shape?.bars
    val duration = (state?.durationMs ?: 0L).takeIf { it > 0 } ?: shape?.durationMs ?: 0L
    // A download the user asked for (Save, Share, or the player's fall-back to another app); the card's own are quiet.
    val fetching = downloadProgress(file.id)
    Column(
        Modifier.width(272.dp).padding(vertical = 3.dp).clip(RoundedCornerShape(11.dp))
            .combinedClickable(onClick = {}, onLongClick = onLongPress)
            .then(if (onBubble) Modifier else Modifier.background(colors.bgSurface))
            .padding(horizontal = 8.dp, vertical = 5.dp),
    ) {
        Row(Modifier.fillMaxWidth().height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            if (fetching != null) {
                // Its ring takes the tap (cancel) in place of the disc while it runs.
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { DownloadRing(file.id, fetching, size = 44) }
            } else {
                val playing = state?.playing == true
                val active = playing || unplayed
                val fill = colors.countFill
                // A tap while it loads stops it, as one while it plays.
                val busy = playing || state?.loading == true
                Box(
                    Modifier.size(48.dp)
                        .combinedClickable(
                            onClick = {
                                if (waiting) sayAnywhere(context, WAITING_FOR_SERVER) else {
                                    container.voice.toggle(file)
                                    container.waveforms.request(file, played = voiceMessage)
                                }
                            },
                            onLongClick = onLongPress,
                        )
                        .semantics { contentDescription = if (busy) "Pause" else "Play" + if (unplayed) ", not played yet" else "" },
                    contentAlignment = Alignment.Center,
                ) {
                    // Filled while it waits to be heard or plays; once heard only a ring on the card's own ground, so old
                    // messages carry no colour.
                    Box(
                        Modifier.size(44.dp).clip(CircleShape).background(if (active) fill else Color.Transparent),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!active) Canvas(Modifier.size(44.dp)) { drawCircle(colors.textSecondary, style = Stroke(1.dp.toPx())) }
                        val ink = if (active) colors.inkOn(fill) else colors.textPrimary
                        if (state?.loading == true && !playing) {
                            CircularProgressIndicator(Modifier.size(20.dp), color = ink, strokeWidth = 2.dp)
                        } else {
                            Icon(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, contentDescription = null, tint = ink)
                        }
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            val playedInk = colors.textPrimary
            val futureInk = colors.textMuted
            Canvas(
                Modifier.weight(1f).height(48.dp)
                    // Its own node for TalkBack, a slider, apart from the card's.
                    .semantics(mergeDescendants = true) {
                        contentDescription = if (voiceMessage) "Seek voice message" else "Seek audio"
                        progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                        setProgress { value -> seekNow(value); true }
                    }
                    .pointerInput(file.id) {
                        // A tap plays from there. This takes the press, so touch and hold is answered here; the
                        // detector gives up when the list scrolls or the drag below takes the gesture.
                        detectTapGestures(
                            onLongPress = { longPressNow() },
                            onTap = { seekNow(it.x / size.width) },
                        )
                    }
                    .pointerInput(file.id) {
                        // A sideways drag that starts on the bars seeks on release; it passes its slop before swipe to
                        // reply does, so it wins here. A vertical move is the list's.
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                dragTo?.let { seekNow(it) }
                                dragTo = null
                            },
                            onDragCancel = { dragTo = null },
                        ) { change, _ ->
                            change.consume()
                            dragTo = (change.position.x / size.width).coerceIn(0f, 1f)
                        }
                    },
            ) {
                val shown = dragTo ?: fraction
                val count = 30
                val step = size.width / count
                for (i in 0 until count) {
                    val ink = if (i < shown * count) playedInk else futureInk
                    if (bars == null) {
                        // Length and loudness not known yet: a dotted line, not bars that would pass for a waveform.
                        drawCircle(ink, radius = 1.dp.toPx(), center = Offset(i * step + step * 0.28f, size.height / 2))
                    } else {
                        val amplitude = bars.getOrNull(i * 64 / count) ?: 0f
                        val height = size.height * (0.18f + 0.55f * amplitude)
                        drawRoundRect(
                            ink,
                            topLeft = Offset(i * step, (size.height - height) / 2),
                            size = Size(step * 0.56f, height),
                            cornerRadius = CornerRadius(step * 0.28f),
                        )
                    }
                }
                if (dragTo != null || state?.playing == true) {
                    drawLine(playedInk, Offset(size.width * shown, 5.dp.toPx()), Offset(size.width * shown, size.height - 5.dp.toPx()), 1.dp.toPx())
                }
            }
            Spacer(Modifier.width(6.dp))
            val speedText = speed.toString().removeSuffix(".0")
            VoiceAction("$speedText×", "Playback speed ${speedText}x", onLongPress, chip = true) { container.voice.cycleSpeed() }
        }
        if (!voiceMessage) {
            Text(
                file.name.ifBlank { "Audio" }, style = MaterialTheme.typography.labelSmall, color = colors.textPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 54.dp),
            )
        }
        Row(Modifier.padding(start = 54.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            val time = when {
                duration <= 0 -> AnnotatedString(
                    (if (voiceMessage) "Voice message" else "Audio") +
                        if (file.size > 0) " · ${Formatter.formatShortFileSize(context, file.size)}" else "",
                )
                state?.playing == true -> buildAnnotatedString {
                    append(playTime(state.positionMs))
                    withStyle(SpanStyle(color = colors.textMuted)) { append(" / " + playTime(duration)) }
                }
                else -> AnnotatedString(playTime(duration))
            }
            Text(time, style = MaterialTheme.typography.labelSmall, color = colors.textPrimary)
            if (unplayed) Box(Modifier.padding(start = 8.dp).size(8.dp).clip(CircleShape).background(colors.countFill))
        }
        message?.let { voiceTranscriptKey(session, it, file) }?.let { key ->
            RichVoiceTranscript(session, account, key, file.fileId, onLongPress)
        }
    }
}

/**
 * A text or icon button at least 48 dp square that grows with its text (large fonts). [chip]: the speed control's
 * faint fill; [icon] replaces the text, which then only TalkBack hears ([description]).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VoiceAction(
    label: String,
    description: String,
    onLongPress: () -> Unit,
    tint: Color? = null,
    icon: ImageVector? = null,
    chip: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = TalqTheme.colors
    val ink = tint ?: colors.textPrimary
    Box(
        Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp)
            .combinedClickable(onClick = onClick, onLongClick = onLongPress)
            .semantics { contentDescription = description }
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        when {
            icon != null -> Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(18.dp))
            chip -> Box(
                Modifier.sizeIn(minWidth = 40.dp, minHeight = 24.dp).clip(RoundedCornerShape(8.dp))
                    .background(colors.textPrimary.copy(alpha = 0.08f)).padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = ink)
            }
            else -> Text(label, maxLines = 1, softWrap = false, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = ink)
        }
    }
}

/** The transcript's well inside the card, in every state of the transcript. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RichVoiceTranscript(session: TalkSession, account: String, key: TranscriptKey, fileId: Long, onLongPress: () -> Unit) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    val languageStore = context.appContainer.transcriptLanguages
    val offered by session.transcripts.offered.collectAsStateWithLifecycle()
    val all by session.transcripts.states.collectAsStateWithLifecycle()
    val languages by session.transcripts.languages.collectAsStateWithLifecycle()
    if (!offered) return
    val state = all[key.customId]
    var copied by remember(key.customId) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(1500); copied = false } }
    // The conversation's language, read at the tap: a choice made on another message of it counts at once.
    val transcribe = { session.transcripts.transcribe(key, fileId, languageStore.chosen(account, key.token)) }
    val well = RoundedCornerShape(8.dp)
    Column(
        Modifier.fillMaxWidth().clip(well)
            .background(if (colors.isLight) colors.textPrimary.copy(alpha = 0.05f) else colors.bgPrimary.copy(alpha = 0.5f))
            // The fill alone is about 1.1:1 against the bubble; this edge is what shows the well: 4.5:1 or more
            // against either bubble and against the well itself, in all four themes (lowest 4.58, Paper's own bubble).
            .border(1.dp, colors.textMuted, well)
            .padding(horizontal = 7.dp, vertical = 2.dp),
    ) {
        when (state) {
            null -> VoiceActionRow(Icons.AutoMirrored.Filled.Notes, "Transcribe", "Transcribe this voice message on your server", onLongPress, transcribe)
            Transcript.Working -> {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.semantics { stateDescription = "Transcribing" }) {
                    Text("Transcribing…", modifier = Modifier.weight(1f), color = colors.textPrimary, style = MaterialTheme.typography.labelSmall)
                    VoiceAction("Cancel", "Cancel transcription", onLongPress) { session.transcripts.cancel(key.customId) }
                }
                // The server reports no progress: a line that moves, never a partial bar.
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp), color = colors.accentText)
            }
            is Transcript.Done -> {
                if (!state.expanded && state.text.isNotEmpty()) {
                    VoiceActionRow(Icons.Filled.ExpandMore, "Show transcript", "Show transcript", onLongPress) {
                        session.transcripts.setExpanded(key.customId, true)
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (state.refreshing) "Transcribing…" else "Transcript", modifier = Modifier.weight(1f).semantics { heading() },
                            color = colors.textPrimary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold,
                        )
                        if (!state.refreshing) {
                            Box {
                                var menu by remember { mutableStateOf(false) }
                                VoiceAction("", "Transcribe again", onLongPress, icon = Icons.Filled.Refresh) {
                                    // With no languages to choose from, the menu would hold Automatic alone.
                                    if (languages.isEmpty()) session.transcripts.transcribeAgain(key, fileId) else menu = true
                                }
                                TranscriptLanguageMenu(menu, session, account, key, fileId, languages, onDismiss = { menu = false })
                            }
                        }
                        if (state.text.isNotEmpty()) {
                            VoiceAction(
                                "", "Copy transcript", onLongPress, tint = if (copied) colors.online else null,
                                icon = if (copied) Icons.Filled.Check else Icons.Outlined.ContentCopy,
                            ) {
                                copyToClipboard(context, state.text, "Transcript")
                                sayAnywhere(context, "Transcript copied")
                                copied = true
                            }
                        }
                        // Not while it transcribes again: collapsed, its line, Cancel and any failure would be hidden.
                        if (state.text.isNotEmpty() && !state.refreshing) {
                            VoiceAction("", "Hide transcript", onLongPress, icon = Icons.Filled.ExpandLess) {
                                session.transcripts.setExpanded(key.customId, false)
                            }
                        }
                        if (state.refreshing) VoiceAction("Cancel", "Cancel transcription", onLongPress) { session.transcripts.cancel(key.customId) }
                    }
                    if (state.refreshing) LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp), color = colors.accentText)
                    if (state.text.isEmpty()) {
                        Text("No speech was recognised.", color = colors.textPrimary, style = MaterialTheme.typography.labelSmall)
                    } else {
                        // Its own node, so the polite announcement is the text alone, not the card's ticking time.
                        Box(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                            SelectionContainer { Text(state.text, color = colors.textPrimary, style = MaterialTheme.typography.bodyMedium) }
                        }
                    }
                    state.refreshFailure?.let {
                        Text(
                            state.refreshServerText ?: richTranscriptError(it), color = colors.textPrimary,
                            style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(vertical = 2.dp),
                        )
                    }
                }
            }
            is Transcript.Failed -> {
                // The reason has a line of its own (two at most), Retry the line below: no reason is cut short.
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(9.dp))
                    Text(
                        state.serverText ?: richTranscriptError(state.reason), color = colors.textPrimary,
                        style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    )
                }
                VoiceActionRow(Icons.Filled.Refresh, "Retry", "Retry transcription", onLongPress, transcribe)
            }
        }
    }
}

/** One full-width row of the well: an icon and a word, 48 dp high at least. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VoiceActionRow(icon: ImageVector, text: String, description: String, onLongPress: () -> Unit, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).combinedClickable(onClick = onClick, onLongClick = onLongPress)
            .semantics { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.padding(end = 9.dp).size(16.dp))
        Text(text, color = colors.textPrimary, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}

private fun richTranscriptError(reason: TranscriptFailure): String = when (reason) {
    TranscriptFailure.ACCESS -> "The server couldn't open this voice message's file."
    TranscriptFailure.UNAVAILABLE -> "Transcription isn't available on this server."
    TranscriptFailure.RATE -> "Too many transcriptions at once. Try again in a minute."
    TranscriptFailure.INPUT -> "The server couldn't read this voice message."
    TranscriptFailure.GENERIC -> "Couldn't transcribe this voice message."
    TranscriptFailure.CANCELLED -> "Transcription was cancelled."
    TranscriptFailure.SLOW -> "Still not finished. Try again later."
    TranscriptFailure.NETWORK -> "Couldn't reach the server."
}

fun voiceTranscriptKey(session: TalkSession, message: ChatMessage, file: RichObject): TranscriptKey? =
    if (message.isVoiceMessage && file.fileId > 0 && message.id > 0 &&
        session.rooms.room(message.token)?.isFederated != true
    ) TranscriptKey(message.token, message.id) else null
