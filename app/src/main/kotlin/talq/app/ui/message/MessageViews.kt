package talq.app.ui.message

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt
import talq.app.appContainer
import talq.app.theme.AvatarFills
import talq.app.theme.TalqTheme
import talq.app.theme.ZoomedDialog
import talq.app.ui.adaptive.LocalTwoPane
import talq.app.ui.chat.SelectMark
import talq.app.ui.common.Avatar
import talq.app.ui.common.BUBBLE_PREVIEW_PX
import talq.app.ui.common.UiLocale
import talq.app.ui.common.clockPattern
import talq.app.ui.common.onSecondaryClick
import talq.app.ui.common.rememberPicture
import talq.app.ui.common.thumbnailKey
import talq.app.ui.common.userMessage
import talq.core.TalkError
import talq.core.model.ChatMessage
import talq.core.model.RichObject
import talq.core.model.isSelectableMessage
import talq.core.model.place
import talq.core.model.stickerOf
import talq.core.repo.OutboxMessage
import talq.core.repo.OutboxStatus
import talq.core.repo.OutboxStop
import talq.core.repo.TalkSession

/** The topic a message belongs to, for the chip shown in the whole-chat view. */
data class TopicChip(val id: Long, val title: String, /** Set on the topic's first message. */ val replies: Int?)

/** Stable identity colour of a topic, shared by the topic list and the chips. */
fun topicColor(topicId: Long): Color = AvatarFills[((topicId % AvatarFills.size).toInt() + AvatarFills.size) % AvatarFills.size]

private val AvatarSize = 32.dp
/** How wide a bubble may get: wider in a tablet's conversation pane than on a phone. */
@Composable
@ReadOnlyComposable
internal fun bubbleMaxWidth(): Dp = if (LocalTwoPane.current) 480.dp else 310.dp

fun clockTime(context: android.content.Context, timestamp: Long): String =
    Instant.ofEpochSecond(timestamp).atZone(ZoneId.systemDefault()).format(
        DateTimeFormatter.ofPattern(clockPattern(context), UiLocale),
    )

@Composable
fun DaySeparator(label: String) {
    // A line across, not the pill alone: on the dark grounds a pill is barely lighter than the chat and read
    // like one more time stamp. Neutral ink, so it is never taken for "New messages" (accent).
    val line = TalqTheme.colors.textMuted.copy(alpha = 0.4f)
    Row(
        Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(Modifier.weight(1f), color = line)
        DayPill(label, Modifier.padding(horizontal = 8.dp))
        HorizontalDivider(Modifier.weight(1f), color = line)
    }
}

/**
 * A day's name ("Today", "Thursday, 3 December", "3 December 2025"): in the day's separator, and over the
 * list while it is scrolled. Desktop's fill and ink (`ChatPainter::paintDateSep`), with an edge: on Paper the
 * fill alone is the ground's colour.
 */
@Composable
fun DayPill(label: String, modifier: Modifier = Modifier) {
    val colors = TalqTheme.colors
    Text(
        label,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = colors.textSecondary,
        maxLines = 1,
        modifier = modifier
            .clip(CircleShape)
            .background(colors.bgSurface)
            .border(1.dp, colors.textMuted.copy(alpha = 0.35f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    )
}

@Composable
fun NewMessagesDivider() {
    val colors = TalqTheme.colors
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = colors.accentText.copy(alpha = 0.45f))
        Text(
            "New messages",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.accentText,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = colors.accentText.copy(alpha = 0.45f))
    }
}

@Composable
fun SystemMessageRow(message: ChatMessage) {
    Text(
        text = message.plainText,
        style = MaterialTheme.typography.labelSmall,
        color = TalqTheme.colors.textMuted,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 5.dp),
    )
}

/**
 * One chat message: avatar and name at the head of a group, the bubble (topic chip, quote,
 * images, files, text, time) and the reactions under it.
 */
@OptIn(ExperimentalFoundationApi::class)
/** The status of an own message, after its time, as on desktop: delivered ○, read by everyone ◉. */
enum class ReadMark { Delivered, Read }

@Composable
fun MessageRow(
    item: ChatItem.Message,
    session: TalkSession,
    /** Null for other people's messages. */
    readMark: ReadMark?,
    showSender: Boolean,
    topicChip: TopicChip?,
    highlighted: Boolean,
    canReply: Boolean,
    onReply: () -> Unit,
    onLongPress: () -> Unit,
    onQuoteClick: (Long) -> Unit,
    onOpenTopic: (Long) -> Unit,
    onOpenImage: (RichObject) -> Unit,
    onOpenFile: (RichObject) -> Unit,
    onReaction: (String) -> Unit,
    onOpenPoll: (RichObject) -> Unit,
    /** Messages are being picked: a tap (or touch and hold) anywhere on the row picks this one. */
    selecting: Boolean = false,
    selected: Boolean = false,
    onToggleSelect: () -> Unit = {},
    /** The message its quote stands for is being loaded: the quote turns and takes no tap meanwhile. */
    quoteLoading: Boolean = false,
) {
    val colors = TalqTheme.colors
    val m = item.message
    val mine = item.mine
    val selectable = isSelectableMessage(m)
    SwipeToReply(enabled = canReply && !m.deleted && !selecting, onReply = onReply) {
        // A right-click anywhere on the row opens the same menu as touch and hold.
        Box(Modifier.onSecondaryClick(if (selecting) null else onLongPress)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(if (highlighted || (selecting && selected)) colors.accentSoft.copy(alpha = 0.5f) else Color.Transparent),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selecting) SelectMark(selectable = selectable, selected = selected)
                val sticker = if (m.deleted || m.parameters.isNotEmpty()) null else stickerPicture(m.referenceId, m.message)
                MessageLane(m, mine, item.startsGroup, item.endsGroup, showSender, session) {
                    // A sticker stands on the chat's own ground; what it answers keeps its bubble above it.
                    var large by remember { mutableStateOf(false) }
                    if (large && sticker != null) StickerZoom(sticker, onDismiss = { large = false })
                    if (sticker != null) Column(
                        modifier = Modifier.combinedClickable(
                            interactionSource = null, indication = null, onClickLabel = "View large", onClick = { large = true },
                            onLongClick = onLongPress,
                        ),
                        horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
                    ) {
                        if (topicChip != null) TopicChipRow(topicChip, onOpenTopic)
                        m.quoted?.let {
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(if (mine) colors.bgMessageOwn else colors.bgSurface)
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                            ) { QuoteBlock(it, onClick = { if (!quoteLoading) onQuoteClick(it.id) }, onLongPress = onLongPress, loading = quoteLoading) }
                        }
                        StickerPicture(sticker)
                        BubbleFooter(m, readMark, Modifier.align(Alignment.End).padding(end = 4.dp))
                    } else Column(
                        modifier = Modifier
                            .clip(bubbleShape(mine, item.startsGroup, item.endsGroup))
                            .background(if (mine) colors.bgMessageOwn else colors.bgSurface)
                            .combinedClickable(onClick = {}, onLongClick = onLongPress)
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                    ) {
                        if (topicChip != null) TopicChipRow(topicChip, onOpenTopic)
                        BubbleBody(m, session, quoteLoading, onQuoteClick, onOpenImage, onOpenFile, onOpenPoll, onLongPress)
                        BubbleFooter(m, readMark, Modifier.align(Alignment.End).padding(top = 2.dp))
                    }
                    if (m.reactions.isNotEmpty()) ReactionChips(m, onReaction, onLongPress)
                }
            }
            // While picking, the whole row is one target: nothing inside it (a picture, a link, a
            // reaction) takes the tap.
            if (selecting) {
                Box(
                    Modifier
                        .matchParentSize()
                        .combinedClickable(
                            enabled = selectable,
                            role = Role.Checkbox,
                            onClick = onToggleSelect,
                            onLongClick = onToggleSelect,
                        )
                        .semantics { stateDescription = if (selected) "Selected" else "Not selected" },
                )
            }
        }
    }
}

@Composable
private fun BubbleBody(
    m: ChatMessage,
    session: TalkSession,
    quoteLoading: Boolean,
    onQuoteClick: (Long) -> Unit,
    onOpenImage: (RichObject) -> Unit,
    onOpenFile: (RichObject) -> Unit,
    onOpenPoll: (RichObject) -> Unit,
    onLongPress: () -> Unit,
) {
    val colors = TalqTheme.colors
    if (m.deleted) {
        Text(
            "Message deleted",
            style = MaterialTheme.typography.bodyMedium,
            fontStyle = FontStyle.Italic,
            color = colors.textMuted,
        )
        return
    }
    m.quoted?.let { QuoteBlock(it, onClick = { if (!quoteLoading) onQuoteClick(it.id) }, onLongPress = onLongPress, loading = quoteLoading) }
    if (m.quoted == null && m.parentDeleted) {
        Text("Replied to a deleted message", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
    }
    for (file in m.files) {
        when {
            file.isImage && file.previewAvailable -> ImageAttachment(file, session, onClick = { onOpenImage(file) }, onLongPress = onLongPress)
            file.isVideo -> VideoAttachment(file, m.id, session, onClick = { onOpenFile(file) }, onLongPress = onLongPress)
            file.isAudio || m.isVoiceMessage -> Column {
                RichVoiceCard(file, voiceMessage = m.isVoiceMessage, message = m, session = session, onLongPress = onLongPress)
            }
            else -> FileCard(file, onClick = { onOpenFile(file) }, onLongPress = onLongPress)
        }
    }
    val poll = m.poll
    if (poll != null) PollCard(poll, m.token, session, onClick = { onOpenPoll(poll) }, onLongPress = onLongPress)
    val place = remember(m) { m.place }
    if (place != null) LocationCard(m.location?.name.orEmpty(), place, onLongPress)
    // The card says what the placeholder stands for.
    if ((poll == null && place == null) || m.message.trim() != "{object}") MessageTextBlocks(m, session)
}

/** A sticker to draw: where its picture is, its name for a screen reader, and the set it is of. */
internal class ShownSticker(val picture: String, val name: String, val set: String)

/**
 * The sticker a message with this [referenceId] and [text] shows, or null: then it is drawn as the text it is. A set
 * that is not on this phone is looked for, and the picture takes the emoji's place when it is here.
 */
@Composable
internal fun stickerPicture(referenceId: String, text: String): ShownSticker? {
    val named = remember(referenceId) { stickerOf(referenceId) } ?: return null
    val store = LocalContext.current.appContainer.stickers
    val sets by store.sets.collectAsStateWithLifecycle()
    val known = sets.any { it.set.id == named.set }
    // No set at all: they are still being read.
    LaunchedEffect(named.set, known, sets.isEmpty()) { if (!known && sets.isNotEmpty()) store.lookFor(named.set) }
    return remember(named, text, sets) {
        val key = store.shown(referenceId, text, sets) ?: return@remember null
        ShownSticker(store.picture(key, sets) ?: return@remember null, store.find(key, sets)?.name.orEmpty(), key.set)
    }
}

/** The sticker [m] shows, for a quote of it. */
@Composable
internal fun quotedSticker(m: ChatMessage): ShownSticker? =
    if (m.deleted || m.parameters.isNotEmpty()) null else stickerPicture(m.referenceId, m.message)

@Composable
internal fun StickerPicture(sticker: ShownSticker, modifier: Modifier = Modifier) {
    AsyncImage(
        model = sticker.picture,
        contentDescription = "Sticker: ${sticker.name}",
        modifier = modifier.padding(vertical = 3.dp).size(160.dp),
    )
}

/**
 * A sticker of the chat, large over the darkened screen; a tap anywhere closes it. One of a public set that was not added
 * here can bring the whole set to the person's own stickers.
 */
@Composable
private fun StickerZoom(sticker: ShownSticker, onDismiss: () -> Unit) {
    val store = LocalContext.current.appContainer.stickers
    val sets by store.sets.collectAsStateWithLifecycle()
    val added by store.added.collectAsStateWithLifecycle()
    // All of the set is here: its sticker is on the screen.
    val held = sets.firstOrNull { it.set.id == sticker.set }?.takeIf { it.fromCollection }
    // Added before this look: nothing to say.
    val offered = remember { sticker.set !in added }
    ZoomedDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // Darker than other dialogs: the words stand on whatever the chat shows.
        val view = LocalView.current
        SideEffect { (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0.85f) }
        Column(
            Modifier.fillMaxSize().clickable(interactionSource = null, indication = null, onClickLabel = "Close", onClick = onDismiss).padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AsyncImage(
                model = sticker.picture,
                contentDescription = "Sticker: ${sticker.name}",
                modifier = Modifier.weight(1f, fill = false).sizeIn(maxWidth = 340.dp, maxHeight = 340.dp).aspectRatio(1f),
            )
            Text(
                sticker.name,
                style = MaterialTheme.typography.titleMedium,
                color = Color.White,
                modifier = Modifier.padding(top = 12.dp),
            )
            if (held != null && offered) {
                val count = held.set.stickers.size
                Text(
                    held.set.name + if (held.set.author.isBlank()) "" else " by ${held.set.author}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.8f),
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp),
                )
                // One place for both, so that nothing moves when it was tapped.
                Box(Modifier.heightIn(min = 48.dp), contentAlignment = Alignment.Center) {
                    if (sticker.set in added) {
                        Text("Added to your stickers", style = MaterialTheme.typography.titleSmall, color = Color.White)
                    } else {
                        Button(onClick = { store.add(sticker.set) }) {
                            Text(if (count == 1) "Add this sticker" else "Add all $count stickers")
                        }
                    }
                }
            }
        }
    }
}

/** What [m] says, as a bubble shows it: running text and code blocks (one emoji alone, large); nothing for a file alone. */
@Composable
internal fun MessageTextBlocks(m: ChatMessage, session: TalkSession) {
    val colors = TalqTheme.colors
    val richColors = remember(colors) { RichTextColors.from(colors) }
    val blocks = remember(m.message, m.parameters, richColors) { renderMessage(m, richColors, session.user.userId) }
    val big = blocks.size == 1 && m.parameters.isEmpty() && isEmojiOnly(m.message)
    for (block in blocks) {
        when (block) {
            is TextBlock.Rich -> Text(
                text = block.text,
                style = MaterialTheme.typography.bodyLarge,
                fontSize = if (big) 34.sp else 16.sp,
                lineHeight = if (big) 42.sp else 22.sp,
                color = colors.textPrimary,
            )
            is TextBlock.Code -> Text(
                text = block.code,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = colors.textPrimary,
                softWrap = false,
                modifier = Modifier
                    .padding(vertical = 4.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.codeBg)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
    }
}

/**
 * The sender's side of a message row: the avatar (others' messages, at the head of a group), the name over the
 * group's first bubble, the group's spacing, and [content] (the bubble and what goes under it) no wider than a
 * bubble may be. Shared by single messages and albums.
 */
@Composable
internal fun RowScope.MessageLane(
    m: ChatMessage,
    mine: Boolean,
    startsGroup: Boolean,
    endsGroup: Boolean,
    showSender: Boolean,
    session: TalkSession,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = TalqTheme.colors
    Row(
        modifier = Modifier
            .weight(1f)
            .padding(
                start = 10.dp, end = 10.dp,
                top = if (startsGroup) 6.dp else 1.5.dp,
                bottom = if (endsGroup) 2.dp else 0.dp,
            ),
        horizontalArrangement = if (mine) Arrangement.End else Arrangement.Start,
    ) {
        if (!mine) {
            if (startsGroup) {
                Avatar(
                    url = session.client.actorAvatarUrl(m.actorType, m.actorId),
                    authorization = session.client.authorizationHeader,
                    name = m.actorDisplayName,
                    size = AvatarSize,
                    modifier = Modifier.padding(top = if (showSender) 18.dp else 0.dp),
                )
            } else {
                Spacer(Modifier.width(AvatarSize))
            }
            Spacer(Modifier.width(8.dp))
        } else {
            Spacer(Modifier.width(40.dp))
        }
        Column(
            modifier = Modifier.weight(1f, fill = false).widthIn(max = bubbleMaxWidth()),
            horizontalAlignment = if (mine) Alignment.End else Alignment.Start,
        ) {
            if (!mine && showSender && startsGroup) {
                Text(
                    text = m.actorDisplayName.ifBlank { "Guest" },
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.authorInk(m.actorType + m.actorId),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp, bottom = 2.dp),
                )
            }
            content()
        }
        if (!mine) Spacer(Modifier.width(24.dp))
    }
}

/** A bubble's outline: tighter corners where it meets the bubble before or after it in its group. */
internal fun bubbleShape(mine: Boolean, startsGroup: Boolean, endsGroup: Boolean): RoundedCornerShape = RoundedCornerShape(
    topStart = if (!mine && !startsGroup) 6.dp else 14.dp,
    topEnd = if (mine && !startsGroup) 6.dp else 14.dp,
    bottomStart = if (!mine && !endsGroup) 6.dp else 14.dp,
    bottomEnd = if (mine && !endsGroup) 6.dp else 14.dp,
)

/** The last line of a bubble: the time ("edited" after it) and, on an own message, the read mark. */
@Composable
internal fun BubbleFooter(m: ChatMessage, readMark: ReadMark?, modifier: Modifier = Modifier) {
    val colors = TalqTheme.colors
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(
            text = clockTime(LocalContext.current, m.timestamp) + if (m.lastEditTimestamp > 0) " · edited" else "",
            style = MaterialTheme.typography.labelSmall,
            fontSize = 11.sp,
            color = colors.textMuted,
        )
        if (readMark != null) {
            val read = readMark == ReadMark.Read
            Text(
                text = if (read) "\u25C9" else "\u25CB",
                fontSize = 12.sp,
                color = if (read) colors.accentText else colors.textMuted,
                modifier = Modifier
                    .padding(start = 4.dp)
                    .semantics { contentDescription = if (read) "Read" else "Delivered" },
            )
        }
    }
}

@Composable
internal fun TopicChipRow(chip: TopicChip, onOpenTopic: (Long) -> Unit) {
    val colors = TalqTheme.colors
    Row(
        modifier = Modifier
            .padding(bottom = 5.dp)
            .clip(CircleShape)
            .background(colors.bgSelected)
            .clickable { onOpenTopic(chip.id) }
            .padding(start = 5.dp, end = 10.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(topicColor(chip.id)), contentAlignment = Alignment.Center) {
            Icon(Icons.Outlined.Forum, contentDescription = null, tint = Color.White, modifier = Modifier.size(9.dp))
        }
        Spacer(Modifier.width(6.dp))
        Text(
            text = chip.title.ifBlank { "Topic" },
            style = MaterialTheme.typography.labelMedium,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
        if (chip.replies != null) {
            Text(
                text = "  ·  " + if (chip.replies == 1) "1 reply" else "${chip.replies} replies",
                style = MaterialTheme.typography.labelMedium,
                color = colors.accentText,
                maxLines = 1,
            )
        }
    }
}

// The parts of a bubble that take taps of their own also pass a long press on to the message's
// actions; otherwise an image-only message could only be long-pressed on its thin padding.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun QuoteBlock(quoted: ChatMessage, onClick: () -> Unit, onLongPress: () -> Unit, loading: Boolean = false) {
    val colors = TalqTheme.colors
    Row(
        modifier = Modifier
            .padding(bottom = 5.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.bgPrimary.copy(alpha = 0.45f))
            .combinedClickable(onClick = onClick, onLongClick = onLongPress)
            .semantics { if (loading) stateDescription = "Loading" }
            .height(IntrinsicSize.Min),
    ) {
        Box(Modifier.width(3.dp).fillMaxHeight().background(colors.accent))
        // A quoted sticker: its picture and its name in place of the emoji.
        val sticker = quotedSticker(quoted)
        if (sticker != null) {
            AsyncImage(sticker.picture, contentDescription = null, modifier = Modifier.align(Alignment.CenterVertically).padding(start = 6.dp).size(38.dp))
        }
        Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    quoted.actorDisplayName.ifBlank { "Guest" },
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.accentText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (loading) {
                    Spacer(Modifier.width(6.dp))
                    CircularProgressIndicator(Modifier.size(12.dp), color = colors.accentText, strokeWidth = 1.5.dp)
                }
            }
            Text(
                text = sticker?.name ?: previewText(quoted),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** One line that stands for a message in previews and quotes: what the bubble says, unstyled. */
fun previewText(m: ChatMessage): String = when {
    m.deleted -> "Message deleted"
    else -> plainPreview(m.message, m.parameters, m.markdown, m.isSystem).ifEmpty { m.files.firstOrNull()?.name ?: "" }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImageAttachment(file: RichObject, session: TalkSession, onClick: () -> Unit, onLongPress: () -> Unit) {
    val url = session.client.filePreviewUrl(file.id, BUBBLE_PREVIEW_PX, BUBBLE_PREVIEW_PX)
    // An exact key: the viewer shows this copy at once while the sharp one loads.
    val request = rememberPicture(url, session.client.authorizationHeader, memoryKey = thumbnailKey(url))
    val ratio = if (file.width > 0 && file.height > 0) (file.width.toFloat() / file.height).coerceIn(0.6f, 2.2f) else 4f / 3f
    Box(contentAlignment = Alignment.Center) {
        AsyncImage(
            model = request,
            contentDescription = file.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .padding(vertical = 3.dp)
                .width(if (ratio < 1f) 190.dp else 260.dp)
                .aspectRatio(ratio)
                .clip(RoundedCornerShape(10.dp))
                .background(TalqTheme.colors.bgSecondary)
                .combinedClickable(onClick = onClick, onLongClick = onLongPress),
        )
        // Long-press Save / Share fetches the original.
        val fetching = downloadProgress(file.id)
        if (fetching != null) DownloadRing(file.id, fetching)
    }
}

/** The reactions under a bubble: a tap gives or takes back one's own, touch and hold opens the message's actions. */
@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun ReactionChips(m: ChatMessage, onReaction: (String) -> Unit, onLongPress: () -> Unit) {
    val colors = TalqTheme.colors
    FlowRow(
        modifier = Modifier.padding(top = 3.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        for ((emoji, count) in m.reactions) {
            val own = emoji in m.reactionsSelf
            Row(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(if (own) colors.accentSoft else colors.bgSecondary)
                    .then(if (own) Modifier.border(1.dp, colors.accentText.copy(alpha = 0.5f), CircleShape) else Modifier)
                    .combinedClickable(onClick = { onReaction(emoji) }, onLongClick = onLongPress)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(emoji, fontSize = 14.sp)
                Spacer(Modifier.width(4.dp))
                Text(
                    count.toString(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (own) colors.accentSoftInk else colors.textSecondary,
                )
            }
        }
    }
}

/** A message on its way out, or one that did not make it: never dropped, always retryable. */
@Composable
fun PendingRow(
    outbox: OutboxMessage,
    onRetry: () -> Unit,
    onDiscard: () -> Unit,
    text: String = outbox.text,
    discardLabel: String = "Delete",
    /** Puts it back into the box; null where that is not offered. */
    onEdit: (() -> Unit)? = null,
) {
    val colors = TalqTheme.colors
    val failed = outbox.status == OutboxStatus.FAILED
    val sticker = stickerPicture(outbox.referenceId, outbox.text)
    Column(
        modifier = Modifier.fillMaxWidth().padding(start = 50.dp, end = 10.dp, top = 3.dp, bottom = 2.dp),
        horizontalAlignment = Alignment.End,
    ) {
        Column(
            modifier = Modifier
                .widthIn(max = bubbleMaxWidth())
                .alpha(if (failed) 1f else 0.6f)
                .clip(RoundedCornerShape(14.dp))
                .background(if (sticker != null) Color.Transparent else colors.bgMessageOwn)
                .then(if (failed) Modifier.border(1.dp, colors.danger, RoundedCornerShape(14.dp)) else Modifier)
                .padding(horizontal = 10.dp, vertical = 7.dp),
        ) {
            outbox.replyTo?.let { QuoteBlock(it, onClick = {}, onLongPress = {}) }
            if (sticker != null) StickerPicture(sticker)
            else Text(text, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
            if (!failed) {
                Text(
                    "Sending…",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 11.sp,
                    color = colors.textMuted,
                    modifier = Modifier.align(Alignment.End).padding(top = 2.dp),
                )
            }
        }
        if (failed) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = colors.danger, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(5.dp))
                Text(
                    notSentLine(outbox),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.danger,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
            }
            Row {
                TextButton(onClick = onDiscard) { Text(discardLabel, color = colors.textSecondary) }
                if (onEdit != null && sticker == null) TextButton(onClick = onEdit) { Text("Edit") }
                TextButton(onClick = onRetry) { Text("Retry") }
            }
        }
    }
}

/** One line about a text that is not sent: whether it goes by itself, or why it does not. */
internal fun notSentLine(outbox: OutboxMessage): String = when {
    outbox.waiting && outbox.error is TalkError.Network -> "Not sent. Waiting for a connection."
    outbox.waiting -> "Not sent. Trying again soon."
    outbox.stop == OutboxStop.UNCLEAR -> "Not sure it was sent. Retry sends it again."
    outbox.stop == OutboxStop.SPENT -> "Not sent after several tries."
    outbox.quoteGone -> "Not sent: the quoted message is gone."
    else -> "Not sent. " + (outbox.error?.userMessage() ?: "")
}

/** Drag a message to the right to quote it. The reply arrow fades in under the finger. */
@Composable
private fun SwipeToReply(enabled: Boolean, onReply: () -> Unit, content: @Composable () -> Unit) {
    if (!enabled) {
        content()
        return
    }
    val threshold = with(LocalDensity.current) { 56.dp.toPx() }
    var drag by remember { mutableFloatStateOf(0f) }
    var dragging by remember { mutableStateOf(false) }
    val shown by animateFloatAsState(drag, animationSpec = if (dragging) snap() else spring(), label = "swipe")
    val haptics = LocalHapticFeedback.current
    val reply by rememberUpdatedState(onReply)
    Box(
        modifier = Modifier.pointerInput(threshold) {
            detectHorizontalDragGestures(
                onDragStart = { dragging = true },
                onDragEnd = {
                    if (drag >= threshold) reply()
                    dragging = false
                    drag = 0f
                },
                onDragCancel = {
                    dragging = false
                    drag = 0f
                },
                onHorizontalDrag = { change, amount ->
                    val next = (drag + amount).coerceIn(0f, threshold * 1.5f)
                    if (next != drag) {
                        if (drag < threshold && next >= threshold) haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        drag = next
                        change.consume()
                    }
                },
            )
        },
    ) {
        if (shown > 1f) {
            Icon(
                Icons.AutoMirrored.Filled.Reply,
                contentDescription = null,
                tint = TalqTheme.colors.accentText,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 14.dp)
                    .size(22.dp)
                    .alpha((shown / threshold).coerceIn(0f, 1f)),
            )
        }
        Box(Modifier.offset { IntOffset(shown.roundToInt(), 0) }) { content() }
    }
}
