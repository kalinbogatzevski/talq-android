package talq.app.ui.topics

import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.runtime.remember
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import talq.app.theme.TalqTheme
import talq.app.ui.chatlist.Badge
import talq.app.ui.chatlist.unreadFill
import talq.app.ui.chatlist.unreadWords
import talq.app.ui.common.firstName
import talq.app.ui.common.onSecondaryClick
import talq.app.ui.message.previewText
import talq.app.ui.message.topicColor
import talq.core.model.ChatMessage
import talq.core.model.splitTopicTitle
import talq.core.repo.TalkSession

/** "Ana: text", "You: text", or the bare text of a system message. */
internal fun previewLine(session: TalkSession, m: ChatMessage): String {
    val text = previewText(m)
    if (m.isSystem) return text
    val who = if (session.isMe(m.actorType, m.actorId)) "You" else firstName(m.actorDisplayName)
    return if (who.isEmpty()) text else "$who: $text"
}

/** The disc of a topic's row: "#" for the main chat, the emoji its title starts with, else its first letter on its colour. */
internal data class TopicMark(val text: String, val topic: Long?, val emoji: Boolean) {
    companion object {
        val Main = TopicMark("#", null, emoji = false)

        fun of(id: Long, title: String): TopicMark {
            val t = splitTopicTitle(title)
            return if (t.icon.isNotEmpty()) TopicMark(t.icon, null, emoji = true) else TopicMark(t.name.take(1).uppercase(), id, emoji = false)
        }
    }
}

/**
 * One row of a topic list: disc, title, preview, time and unread marks. Used by the topics sheet and the column ([compact]). A
 * muted topic is quiet (its disc dimmed, its words in the softer inks), its unread marks are grey (except a mention of the user by name). [onMenu]
 * (touch and hold, a right-click): the topic's chip menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun TopicRow(
    mark: TopicMark,
    title: String,
    preview: String,
    time: String,
    unread: TabUnread,
    muted: Boolean,
    onClick: () -> Unit,
    onMenu: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    /** The tab on screen. */
    open: Boolean = false,
    /** A text of it that was not sent, in place of the last message: it waits for the user. */
    notSent: String? = null,
) {
    val themed = TalqTheme.colors
    // On the open one's ground the quietest inks would be hard to read.
    val colors = remember(themed, open) { if (open) themed.copy(textMuted = themed.textSecondary, accentText = themed.accentSoftInk) else themed }
    val bold = unread.count > 0 || unread.dot
    val dim = if (muted) Modifier.alpha(0.6f) else Modifier
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (open) Modifier.background(colors.accentSoft).semantics { stateDescription = "Open" } else Modifier)
            .onSecondaryClick(onMenu)
            .combinedClickable(onClick = onClick, onLongClick = onMenu)
            .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = if (compact) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fill = mark.topic?.let { topicColor(it) } ?: colors.bgSelected
        Box(dim.size(if (compact) 38.dp else 46.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
            Text(
                mark.text,
                color = if (mark.topic == null) colors.textSecondary else Color.White,
                fontSize = if (compact) 17.sp else 19.sp,
                fontWeight = if (mark.emoji) FontWeight.Normal else FontWeight.SemiBold,
                maxLines = 1,
            )
        }
        Spacer(Modifier.width(if (compact) 10.dp else 12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        // The icon is in the disc already.
                        text = if (mark.emoji) splitTopicTitle(title).name else title,
                        style = if (compact) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                        fontWeight = if (muted) FontWeight.Normal else if (bold) FontWeight.Bold else FontWeight.Medium,
                        color = if (muted) colors.textSecondary else colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (muted) {
                        Spacer(Modifier.width(5.dp))
                        Icon(Icons.Filled.NotificationsOff, contentDescription = "Muted", tint = colors.textMuted, modifier = Modifier.size(14.dp))
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = time,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (bold && !muted) colors.accentText else colors.textMuted,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(if (compact) 1.dp else 3.dp))
            // As tall with a number as without.
            Row(Modifier.heightIn(min = 22.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (notSent == null) AnnotatedString(preview) else buildAnnotatedString {
                        withStyle(SpanStyle(color = if (open && colors.isLight) colors.textPrimary else colors.danger, fontWeight = FontWeight.Medium)) { append("Not sent: ") }
                        append(notSent)
                    },
                    style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
                    color = if (muted) colors.textMuted else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                // The conversation list's marks and colours (its row's `unreadFill`).
                if (unread.mentioned || unread.count > 0) {
                    val badgeFill = colors.unreadFill(unread.mentioned, unread.direct)
                    Row(
                        Modifier.clearAndSetSemantics { contentDescription = unreadWords(unread.count, unread.mentioned, unread.direct) },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (unread.mentioned) {
                            Spacer(Modifier.width(6.dp))
                            Badge("@", muted = muted && !unread.direct, fill = badgeFill)
                        }
                        if (unread.count > 0) {
                            Spacer(Modifier.width(6.dp))
                            Badge(if (unread.count > 99) "99+" else unread.count.toString(), muted, fill = badgeFill)
                        }
                    }
                } else if (unread.dot) {
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (muted) colors.textMuted else colors.accent))
                }
            }
        }
    }
}
