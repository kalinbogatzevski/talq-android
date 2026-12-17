package talq.app.ui.message

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Poll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import talq.app.theme.TalqTheme
import talq.core.model.RichObject

/**
 * A poll in the chat: its question. Answers, votes and results are in the sheet a tap opens, so the row keeps its height
 * when somebody votes (TalQ for desktop's `paintPollCard`).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PollCard(poll: RichObject, onClick: () -> Unit, onLongPress: () -> Unit) {
    val colors = TalqTheme.colors
    Row(
        modifier = Modifier
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.accentSoft)
            .combinedClickable(onClickLabel = "Open the poll", onClick = onClick, onLongClick = onLongPress)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Poll, contentDescription = "Poll", tint = colors.accentSoftInk, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                poll.name.ifBlank { "Poll" },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.accentSoftInk,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
            Text("Tap to vote or see results", style = MaterialTheme.typography.labelMedium, color = colors.accentSoftInk)
        }
    }
}
