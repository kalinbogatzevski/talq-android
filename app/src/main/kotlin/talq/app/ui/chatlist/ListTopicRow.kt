package talq.app.ui.chatlist

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import talq.app.ui.topics.topicUnread
import talq.app.ui.topics.generalUnread
import talq.app.ui.room.MAIN_CHAT
import talq.core.model.NotificationLevel
import talq.core.model.TalkThreadInfo
import talq.core.model.Room
import talq.core.repo.TalkSession
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import talq.app.theme.TalqTheme
import talq.app.ui.adaptive.ListTopics
import talq.app.ui.common.onSecondaryClick
import talq.app.ui.room.RoomTab
import talq.core.model.splitTopicTitle

/**
 * The open conversation's topics under its row in the list (Settings > Topics > Under the conversation): the main chat,
 * then the topics as its screen orders them, then "New topic". Indented on a thin line under the picture, so they read
 * as the conversation's and not as conversations of their own; the open one has the open conversation's ground.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ListTopicRows(topics: ListTopics, onPicked: () -> Unit = {}) {
    for (chip in topics.chips) {
        val main = chip.tab == RoomTab.General
        val parts = splitTopicTitle(chip.title)
        val mark = when {
            main -> "\u2605"
            parts.icon.isNotEmpty() -> parts.icon
            else -> "#"
        }
        ListTopicRow(
            mark = mark, title = if (main || parts.icon.isEmpty()) chip.title else parts.name,
            unread = chip.unread.count, mention = chip.unread.mentioned, direct = chip.unread.direct, muted = chip.muted,
            dot = chip.unread.dot,
            open = chip.tab == topics.selected,
            onClick = { onPicked(); topics.onPick(chip.tab) }, onMenu = { topics.onMenu(chip.tab) },
        )
    }
    val new = topics.onNew
    if (new != null) ListTopicRow("+", "New topic", 0, false, false, false, open = false, action = true, onClick = { onPicked(); new() }, onMenu = null)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ListTopicRow(
    mark: String, title: String, unread: Int, mention: Boolean, direct: Boolean, muted: Boolean, open: Boolean,
    /** Unread, how many not known (beyond what was read of it). */
    dot: Boolean = false,
    action: Boolean = false, onClick: () -> Unit, onMenu: (() -> Unit)?,
) {
    val colors = TalqTheme.colors
    val line = colors.divider
    val accent = colors.accent
    Row(
        Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .background(if (open) colors.accentSoft else MaterialTheme.colorScheme.background)
            .drawBehind {
                // Under the middle of the conversation's picture (16 dp in, 52 dp wide): what joins its topics to it.
                val x = (16 + 26).dp.toPx()
                val rtl = layoutDirection == LayoutDirection.Rtl
                drawRect(line, Offset(if (rtl) size.width - x else x, 0f), Size(1.dp.toPx(), size.height))
                if (open) {
                    val w = 3.dp.toPx(); val h = 22.dp.toPx()
                    drawRoundRect(accent, Offset(if (rtl) size.width - w else 0f, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
                }
            }
            .then(if (open) Modifier.semantics { stateDescription = "Open" } else Modifier)
            .onSecondaryClick(onMenu)
            .combinedClickable(onClick = onClick, onLongClick = onMenu, onLongClickLabel = if (onMenu != null) "Topic menu" else null)
            .semantics(mergeDescendants = true) { contentDescription = listOf(title, if (dot && unread == 0 && !mention) "unread" else unreadWords(unread, mention, direct)).filter { it.isNotEmpty() }.joinToString(", ") }
            .padding(start = 52.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            mark, textAlign = TextAlign.Center, modifier = Modifier.width(24.dp).clearAndSetSemantics { },
            color = if (action) colors.accentText else colors.textMuted, style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.width(10.dp))
        Text(
            title, modifier = Modifier.weight(1f).clearAndSetSemantics { }, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (unread > 0 && !muted) FontWeight.SemiBold else FontWeight.Normal,
            color = when {
                action -> colors.accentText
                muted -> colors.textMuted
                open -> colors.textPrimary
                else -> colors.textSecondary
            },
        )
        if (dot && unread == 0 && !mention) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(if (muted) colors.textMuted else colors.accent).clearAndSetSemantics { })
        } else if (unread > 0 || mention) {
            Box(Modifier.clearAndSetSemantics { }) {
                Badge((if (mention && !(muted && !direct)) "@" else "") + if (unread > 0) countText(unread) else "", muted = muted && !direct,
                    fill = colors.unreadFill(mention, direct))
            }
        }
    }
}

/**
 * The topics of a conversation that is not open, unfolded under its row by its arrow (phones, and every other
 * conversation on a tablet): the main chat, then the topics, newest first and muted ones last, as they load.
 */
@Composable
internal fun UnfoldedTopics(session: TalkSession, room: Room, onOpen: (RoomTab) -> Unit) {
    val repo = remember(session, room.token) { session.topics(room.token) }
    val tracker = remember(session, room.token) { session.unread(room.token) }
    // Again whenever the conversation's line in the list changes: a closed one has no live messages to follow.
    var tries by remember { mutableIntStateOf(0) }
    LaunchedEffect(repo, tracker, room.lastMessage?.id, room.lastReadMessage, room.unreadMessages, tries) {
        repo.refresh()
        tracker.refresh(force = true)
    }
    val topics by repo.topics.collectAsStateWithLifecycle()
    val load by repo.state.collectAsStateWithLifecycle()
    val unread by tracker.state.collectAsStateWithLifecycle()
    val ordered = remember(topics) {
        topics.sortedWith(compareBy<TalkThreadInfo> { it.attendee.notificationLevel == NotificationLevel.NEVER }.thenByDescending { it.thread.lastActivity })
    }
    val main = generalUnread(unread)
    ListTopicRow("\u2605", MAIN_CHAT, main.count, main.mentioned, main.direct, false, open = false, onClick = { onOpen(RoomTab.General) }, onMenu = null)
    for (t in ordered) {
        val u = topicUnread(session, unread, room.lastReadMessage, t)
        val parts = splitTopicTitle(t.title)
        ListTopicRow(
            if (parts.icon.isNotEmpty()) parts.icon else "#", if (parts.icon.isNotEmpty()) parts.name else t.title,
            u.count, u.mentioned, u.direct, t.attendee.notificationLevel == NotificationLevel.NEVER, open = false, dot = u.dot,
            onClick = { onOpen(RoomTab.Topic(t.id)) }, onMenu = null,
        )
    }
    if (ordered.isEmpty() && !load.loaded && load.error != null) {
        Text(
            "Couldn't load the topics. Tap to try again", style = MaterialTheme.typography.bodySmall, color = TalqTheme.colors.accentText,
            modifier = Modifier.clickable(role = Role.Button) { tries++ }.padding(start = 86.dp, top = 8.dp, bottom = 10.dp, end = 16.dp),
        )
    } else if (ordered.isEmpty() && !load.loaded) {
        Text(
            "Loading topics…", style = MaterialTheme.typography.bodySmall, color = TalqTheme.colors.textSecondary,
            modifier = Modifier.padding(start = 86.dp, top = 8.dp, bottom = 10.dp),
        )
    }
}
