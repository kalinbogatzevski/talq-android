package talq.app.ui.message

import android.text.format.Formatter
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import talq.app.theme.TalqTheme
import talq.app.ui.chat.SelectMark
import talq.app.ui.common.BUBBLE_PREVIEW_PX
import talq.app.ui.common.onSecondaryClick
import talq.app.ui.common.rememberPicture
import talq.app.ui.common.thumbnailKey
import talq.core.model.AlbumLayout
import talq.core.model.ChatMessage
import talq.core.model.albumLayout
import talq.core.model.albumTileRatio
import talq.core.repo.TalkSession

/*
 * An album: pictures and videos one person posted in a row (core Albums.kt), as one bubble with a gallery in it.
 * Every tile is still its own message: a tap opens that picture (the viewer then swipes on through the tab's
 * pictures, this album's first) or that video, touch and hold or a right-click opens that message's menu (reply,
 * react, copy, forward, delete act on it alone), its reactions sit small on its own tile, and while messages are
 * being picked a tap picks that one. The caption is the last message's, and so are the time and the read mark
 * under it. No swipe to reply here: it could not say which picture it answers.
 */

/** Between the tiles of an album. */
private val TileGap = 2.dp

/**
 * How many reactions a tile offers to draw: the user's own all count, even past this, and the most given others fill
 * up to it. Fewer are drawn where the tile has no room; the rest are counted, and the count opens the full list.
 */
private const val TILE_REACTIONS = 3

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AlbumRow(
    item: ChatItem.Album,
    session: TalkSession,
    /** Of the album's newest message; null for other people's albums. */
    readMark: ReadMark?,
    showSender: Boolean,
    topicChip: TopicChip?,
    /** The message whose tile is lit up (a jump to it), 0 for none. */
    highlighted: Long,
    /** Touch and hold (or a right-click) on one message of the album. */
    onLongPress: (ChatMessage) -> Unit,
    onOpenTopic: (Long) -> Unit,
    /** A tile was tapped: its message, a picture or a video (by the message: the same file may be in the chat twice). */
    onOpen: (ChatMessage) -> Unit,
    onReaction: (ChatMessage, String) -> Unit,
    selecting: Boolean = false,
    isSelected: (Long) -> Boolean = { false },
    onToggleSelect: (ChatMessage) -> Unit = {},
) {
    val colors = TalqTheme.colors
    val first = item.messages.first()
    val last = item.last
    val mine = item.mine
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // The picking marks are on the tiles; this keeps the row in line with the others meanwhile.
        if (selecting) SelectMark(selectable = false, selected = false)
        MessageLane(first, mine, item.startsGroup, item.endsGroup, showSender, session) {
            Column(
                modifier = Modifier
                    .clip(bubbleShape(mine, item.startsGroup, item.endsGroup))
                    .background(if (mine) colors.bgMessageOwn else colors.bgSurface)
                    // Outside the tiles the bubble is the last message's: the caption under them is its.
                    .combinedClickable(
                        onClick = { if (selecting) onToggleSelect(last) },
                        onLongClick = { if (selecting) onToggleSelect(last) else onLongPress(last) },
                    )
                    .padding(3.dp),
            ) {
                if (topicChip != null) {
                    Box(Modifier.padding(start = 7.dp, end = 7.dp, top = 4.dp)) {
                        TopicChipRow(topicChip) { id -> if (!selecting) onOpenTopic(id) }
                    }
                }
                AlbumGrid(item.messages, session, highlighted, selecting, isSelected, onOpen, onLongPress, onToggleSelect, onReaction)
                Box(Modifier.fillMaxWidth()) {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .onSecondaryClick(if (selecting) null else ({ onLongPress(last) }))
                            .padding(start = 7.dp, end = 7.dp, top = 4.dp, bottom = 3.dp),
                    ) {
                        MessageTextBlocks(last, session)
                        BubbleFooter(last, readMark, Modifier.align(Alignment.End))
                    }
                    // While picking, the caption is one target, as a single message's row is: a link in it would
                    // otherwise take the tap and open the browser instead of picking the last message. Not over the
                    // tiles, which pick their own messages.
                    if (selecting) {
                        Box(
                            Modifier
                                .matchParentSize()
                                .combinedClickable(onClick = { onToggleSelect(last) }, onLongClick = { onToggleSelect(last) }),
                        )
                    }
                }
            }
        }
    }
}

/**
 * The tiles, as wide as the bubble may be: one row of 2, one big beside two stacked, two rows of 2, or rows of 2 or 3
 * whose tiles share the row's height and divide its width by their pictures' shapes (core `albumLayout`). A tile
 * shows the middle of its picture.
 */
@Composable
private fun AlbumGrid(
    messages: List<ChatMessage>,
    session: TalkSession,
    highlighted: Long,
    selecting: Boolean,
    isSelected: (Long) -> Boolean,
    onOpen: (ChatMessage) -> Unit,
    onLongPress: (ChatMessage) -> Unit,
    onToggleSelect: (ChatMessage) -> Unit,
    onReaction: (ChatMessage, String) -> Unit,
) {
    val ratios = remember(messages) { messages.map { albumTileRatio(it.file?.width ?: 0, it.file?.height ?: 0) } }
    val layout = remember(ratios) { albumLayout(ratios) }
    val tile: @Composable (Int, Modifier) -> Unit = { i, modifier ->
        val m = messages[i]
        key(m.id) {
            AlbumTile(
                m, session,
                highlighted = m.id == highlighted,
                selecting = selecting,
                selected = selecting && isSelected(m.id),
                onOpen = onOpen,
                onLongPress = onLongPress,
                onToggleSelect = onToggleSelect,
                onReaction = onReaction,
                modifier = modifier,
            )
        }
    }
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))) {
        when (layout) {
            // The big one keeps its own shape (within limits); the two beside it are a third of the width each.
            AlbumLayout.BigAndTwo -> Row(
                Modifier.fillMaxWidth().aspectRatio(1.5f * ratios[0].coerceIn(0.75f, 1.33f)),
                horizontalArrangement = Arrangement.spacedBy(TileGap),
            ) {
                tile(0, Modifier.weight(2f).fillMaxHeight())
                Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(TileGap)) {
                    tile(1, Modifier.weight(1f).fillMaxWidth())
                    tile(2, Modifier.weight(1f).fillMaxWidth())
                }
            }
            is AlbumLayout.Rows -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(TileGap)) {
                var start = 0
                for (size in layout.sizes) {
                    val row = start until start + size
                    start += size
                    var sum = 0f
                    for (i in row) sum += ratios[i]
                    Row(Modifier.fillMaxWidth().aspectRatio(sum), horizontalArrangement = Arrangement.spacedBy(TileGap)) {
                        for (i in row) tile(i, Modifier.weight(ratios[i]).fillMaxHeight())
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AlbumTile(
    m: ChatMessage,
    session: TalkSession,
    highlighted: Boolean,
    selecting: Boolean,
    selected: Boolean,
    onOpen: (ChatMessage) -> Unit,
    onLongPress: (ChatMessage) -> Unit,
    onToggleSelect: (ChatMessage) -> Unit,
    onReaction: (ChatMessage, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    val file = m.file
    Box(
        modifier = modifier
            // Black behind a video's frame; a tile with no preview has the theme's ground, on which its name reads.
            .background(if (file != null && file.isVideo && file.previewAvailable) Color.Black else colors.bgSecondary)
            // Before the tap's own handler (see onSecondaryClick): a right-click is this picture's menu.
            .onSecondaryClick(if (selecting) null else ({ onLongPress(m) }))
            .combinedClickable(
                onClick = { if (selecting) onToggleSelect(m) else if (file != null) onOpen(m) },
                onLongClick = { if (selecting) onToggleSelect(m) else onLongPress(m) },
            )
            .semantics { if (selecting) stateDescription = if (selected) "Selected" else "Not selected" },
        contentAlignment = Alignment.Center,
    ) {
        if (file != null) {
            when {
                file.isImage && file.previewAvailable -> {
                    // The bubble's own size and key: the viewer shows this copy at once while the sharp one loads.
                    val url = session.client.filePreviewUrl(file.id, BUBBLE_PREVIEW_PX, BUBBLE_PREVIEW_PX)
                    val request = rememberPicture(url, session.client.authorizationHeader, memoryKey = thumbnailKey(url))
                    AsyncImage(model = request, contentDescription = file.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                file.isVideo && file.previewAvailable -> {
                    val url = session.client.filePreviewUrl(file.id, 720, 720)
                    val request = rememberPicture(url, session.client.authorizationHeader)
                    AsyncImage(model = request, contentDescription = file.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
                // A picture the server has no preview of (HEIC, TIFF, PSD on many servers), or a video it has no frame
                // of: its name and size, as a picture's file card showed them (desktop draws the name too), or such
                // tiles all look alike. A video's play mark stands in for the picture glyph. A tap opens it as before:
                // a picture is downloaded and opened, a video plays.
                else -> Column(
                    Modifier.fillMaxSize().padding(6.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (file.isVideo) PlayMark(size = 24)
                    else Icon(Icons.Outlined.Image, contentDescription = null, tint = colors.textMuted, modifier = Modifier.size(22.dp))
                    Text(
                        file.name.ifBlank { if (file.isVideo) "Video" else "Picture" },
                        fontSize = 11.sp,
                        color = colors.textSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        // The middle goes, so the type at the end stays readable on a narrow tile.
                        overflow = TextOverflow.MiddleEllipsis,
                    )
                    if (file.size > 0) {
                        Text(Formatter.formatShortFileSize(context, file.size), fontSize = 10.sp, color = colors.textMuted, maxLines = 1)
                    }
                }
            }
            // Save / Share from the menu fetch the original.
            val fetching = downloadProgress(file.id)
            // A video without a preview has its play mark above its name already.
            if (fetching != null) DownloadRing(file.id, fetching, size = 34) else if (file.isVideo && file.previewAvailable) PlayMark(size = 34)
        }
        if (highlighted || selected) {
            Box(Modifier.matchParentSize().background(colors.accentSoft.copy(alpha = 0.35f)).border(2.5.dp, colors.accent))
        }
        if (m.reactions.isNotEmpty()) {
            TileReactions(m, enabled = !selecting, onReaction, onLongPress, Modifier.align(Alignment.BottomStart).padding(4.dp))
        }
        if (selecting) TileMark(selected, Modifier.align(Alignment.TopEnd).padding(5.dp))
    }
}

/** The parts of [TileReactions]' layout. */
private enum class TileSlot { Pills, Widest, Count }

/**
 * The reactions of one picture, small on its tile: all of the user's own and the most given others, up to
 * [TILE_REACTIONS] of those, as many as the tile has room for; then how many reactions are not shown. A tap gives or
 * takes back one's own, touch and hold opens that picture's menu, and a tap on the count lists every reaction (as a
 * single picture's bubble shows them), where each can be given or taken back too. Light on a dark pill, as they sit
 * on the picture itself.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TileReactions(
    m: ChatMessage,
    enabled: Boolean,
    onReaction: (ChatMessage, String) -> Unit,
    onLongPress: (ChatMessage) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = TalqTheme.colors
    // The user's own are first in line: the menu offers only the quick reactions, so one's own is best seen and taken
    // back on the tile itself. Own ones are DRAWN first too (each group most given first): the layout below keeps the
    // first pills that fit, so a narrow tile drops someone else's before one's own.
    val shown = remember(m.reactions, m.reactionsSelf) {
        val (own, rest) = m.reactions.entries.partition { it.key in m.reactionsSelf }
        own.sortedByDescending { it.value } +
            rest.sortedByDescending { it.value }.take((TILE_REACTIONS - own.size).coerceAtLeast(0))
    }
    // Reactions, not kinds of emoji, as the counts on the pills are.
    val total = m.reactions.values.sum()
    var listOpen by remember { mutableStateOf(false) }
    Box(modifier) {
        // Measured, not a Row: a small tile (a third of a three-picture album) has room for two pills or fewer, and a
        // Row would squeeze the rest out of sight with nothing to say they are there. A pill is drawn whole or not at
        // all, and whenever one is left out the count shows, so every reaction can still be reached from the album.
        SubcomposeLayout { constraints ->
            val gap = 3.dp.roundToPx()
            val natural = Constraints(maxHeight = constraints.maxHeight)
            val pills = subcompose(TileSlot.Pills) {
                for ((emoji, count) in shown) {
                    val own = emoji in m.reactionsSelf
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(Color.Black.copy(alpha = 0.6f))
                            .then(if (own) Modifier.border(1.dp, colors.accent, CircleShape) else Modifier)
                            .combinedClickable(enabled = enabled, onClick = { onReaction(m, emoji) }, onLongClick = { onLongPress(m) })
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(emoji, fontSize = 12.sp)
                        Spacer(Modifier.width(3.dp))
                        Text(count.toString(), fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                }
            }.map { it.measure(natural) }
            fun pillsWidth(n: Int): Int = (0 until n).sumOf { pills[it].width } + gap * (n - 1).coerceAtLeast(0)
            var fit = pills.size
            if (total > shown.sumOf { it.value } || pillsWidth(fit) > constraints.maxWidth) {
                // The count will show: keep room for it as wide as it can get (every reaction hidden), so it is never
                // the one pushed off the tile.
                val widest = subcompose(TileSlot.Widest) { HiddenCount(total) }.first().measure(natural).width
                while (fit > 0 && pillsWidth(fit) + gap + widest > constraints.maxWidth) fit--
            }
            val hidden = total - (0 until fit).sumOf { shown[it].value }
            val count = if (hidden <= 0) null else subcompose(TileSlot.Count) {
                HiddenCount(
                    hidden,
                    Modifier.combinedClickable(
                        enabled = enabled,
                        onClickLabel = "All reactions",
                        onClick = { listOpen = true },
                        onLongClick = { onLongPress(m) },
                    ),
                )
            }.first().measure(natural)
            val drawn = pills.take(fit)
            val countWidth = when {
                count == null -> 0
                fit > 0 -> gap + count.width
                else -> count.width
            }
            val width = pillsWidth(fit) + countWidth
            val height = maxOf(drawn.maxOfOrNull { it.height } ?: 0, count?.height ?: 0)
            layout(width.coerceIn(constraints.minWidth, constraints.maxWidth), height.coerceIn(constraints.minHeight, constraints.maxHeight)) {
                var x = 0
                for (pill in drawn) {
                    pill.placeRelative(x, (height - pill.height) / 2)
                    x += pill.width + gap
                }
                if (count != null) count.placeRelative(x, (height - count.height) / 2)
            }
        }
        // Every reaction, as under a single picture: the message menu offers only the quick reactions, so this is the
        // one place in an album where the others (and one's own the tile had no room for) can be seen, given or taken
        // back. Anchored to the reactions, not inside the count: a tap here may leave nothing hidden, and the count
        // going must not close it. Stays open after a tap, so the new counts show; a tap outside closes it.
        DropdownMenu(expanded = listOpen && enabled, onDismissRequest = { listOpen = false }) {
            Box(Modifier.widthIn(max = 280.dp).padding(horizontal = 10.dp)) {
                ReactionChips(m, onReaction = { emoji -> onReaction(m, emoji) }, onLongPress = { listOpen = false; onLongPress(m) })
            }
        }
    }
}

/** How many reactions a tile does not show, on the same dark pill as the reactions themselves. */
@Composable
private fun HiddenCount(count: Int, modifier: Modifier = Modifier) {
    Text(
        "+$count",
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = Color.White,
        modifier = Modifier
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.6f))
            .then(modifier)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

/** While messages are being picked: whether this tile's is, in its corner. */
@Composable
private fun TileMark(selected: Boolean, modifier: Modifier = Modifier) {
    val colors = TalqTheme.colors
    if (selected) {
        Box(modifier.size(20.dp).clip(CircleShape).background(colors.accent), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Check, contentDescription = null, tint = colors.onAccent, modifier = Modifier.size(14.dp))
        }
    } else {
        Box(modifier.size(20.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.3f)).border(1.5.dp, Color.White, CircleShape))
    }
}
