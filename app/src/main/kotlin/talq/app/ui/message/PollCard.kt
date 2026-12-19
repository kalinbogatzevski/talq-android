package talq.app.ui.message

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlin.math.roundToInt
import talq.app.theme.TalqTheme
import talq.core.model.Poll
import talq.core.model.RichObject
import talq.core.repo.TalkSession

/** The row of a poll's card: [answer] leads or won; null = there is a vote to give (or nothing is known yet). */
private class Standing(
    val answer: String?,
    /** Null: the results are not to be seen yet. */
    val share: Float?,
    /** [answer] is (one of) the user's own. */
    val mine: Boolean,
    /** The line under the row. */
    val line: String,
)

private fun standing(p: Poll): Standing {
    val people = if (p.numVoters == 1) "1 person voted" else "${p.numVoters} people voted"
    fun names(of: Collection<Int>) = of.sorted().mapNotNull(p.options::getOrNull).joinToString(", ")
    if (!p.ended && p.votedSelf.isEmpty()) {
        return Standing(null, null, false, listOfNotNull("${p.options.size} answers", people.takeIf { p.numVoters > 0 }).joinToString(" · "))
    }
    if (!p.resultsShown) return Standing(names(p.votedSelf), null, true, "You voted · results when it ends")
    val most = p.votes.values.maxOrNull() ?: 0
    if (most == 0) return Standing("No votes", null, false, "Ended · nobody voted")
    val leaders = p.options.indices.filter { p.votesFor(it) == most }
    val mine = leaders.any { it in p.votedSelf }
    return Standing(
        names(leaders), p.share(leaders.first()), mine,
        when {
            p.ended -> "Ended · $people"
            mine -> people
            else -> "$people · you chose ${names(p.votedSelf)}"
        },
    )
}

/**
 * A poll in the chat: its question and one row, which is "Vote" until the user has voted and then the answer that leads
 * (or won) with its share. The row keeps its height whatever it says, so nothing moves when somebody votes; answers and
 * voting are in the sheet a tap opens (TalQ for desktop's `paintPollCard`).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PollCard(poll: RichObject, token: String, session: TalkSession, onClick: () -> Unit, onLongPress: () -> Unit) {
    val colors = TalqTheme.colors
    val id = poll.id.toLongOrNull() ?: 0L
    val repo = remember(session, token) { session.polls(token) }
    val polls by repo.polls.collectAsStateWithLifecycle()
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(repo, id, owner) { owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { repo.show(id) } }
    val known = polls[id]
    val now = remember(known) { known?.let(::standing) }
    val quiet = colors.textPrimary.copy(alpha = 0.72f)

    Column(
        modifier = Modifier
            .padding(vertical = 3.dp)
            .widthIn(max = 310.dp)
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (colors.isLight) colors.textPrimary.copy(alpha = 0.05f) else colors.bgPrimary.copy(alpha = 0.5f))
            .border(1.dp, colors.textMuted.copy(alpha = 0.4f), RoundedCornerShape(12.dp))
            .combinedClickable(onClickLabel = "Open the poll", onClick = onClick, onLongClick = onLongPress)
            .padding(12.dp),
    ) {
        Row(Modifier.heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
            PollIcon(Modifier.align(Alignment.Top))
            Spacer(Modifier.width(10.dp))
            Text(
                poll.name.ifBlank { "Poll" },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.textPrimary,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.size(10.dp))
        if (now?.answer == null) {
            Box(
                Modifier.fillMaxWidth().heightIn(min = 38.dp).clip(RoundedCornerShape(9.dp)).background(colors.accentSoft),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (now == null) "Open the poll" else "Vote",
                    style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = colors.accentSoftInk,
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 38.dp)
                    .shareFill(now.share ?: 0f, now.mine, colors.textPrimary.copy(alpha = 0.05f), 9.dp)
                    .padding(horizontal = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (now.mine) {
                    ChosenMark(18.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    now.answer,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (known?.ended == true) FontWeight.SemiBold else null,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (now.share != null) {
                    Text(
                        "${(now.share * 100).roundToInt()}%",
                        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = colors.textPrimary,
                        textAlign = TextAlign.End, modifier = Modifier.padding(start = 10.dp),
                    )
                }
            }
        }
        Text(
            now?.line ?: "Poll",
            style = MaterialTheme.typography.labelMedium,
            color = quiet,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 7.dp, start = 1.dp),
        )
    }
}

/** Three bars of a result, lying down, as on the desktop. */
@Composable
private fun PollIcon(modifier: Modifier) {
    val colors = TalqTheme.colors
    val ink = colors.accentSoftInk
    Box(
        modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(colors.accentSoft).drawBehind {
            val line = 2.4.dp.toPx()
            val left = 9.dp.toPx()
            listOf(12.5f to 13f, 18f to 18f, 23.5f to 8f).forEach { (y, long) ->
                drawRoundRect(ink, Offset(left, y.dp.toPx() - line / 2), Size(long.dp.toPx(), line), CornerRadius(line / 2))
            }
        },
    )
}

/** The tick of the user's own answer. */
@Composable
internal fun ChosenMark(size: Dp) {
    val colors = TalqTheme.colors
    Box(Modifier.size(size).clip(CircleShape).background(colors.accent), contentAlignment = Alignment.Center) {
        Icon(Icons.Filled.Check, contentDescription = "Your answer", tint = colors.onAccent, modifier = Modifier.size(size * 0.72f))
    }
}

/**
 * A row filled from the left by an answer's [share] of the voters. The user's own answer is the one in the accent;
 * the others are the ground, raised.
 */
@Composable
internal fun Modifier.shareFill(share: Float, mine: Boolean, ground: Color, corner: Dp): Modifier {
    val colors = TalqTheme.colors
    val shown by animateFloatAsState(share, label = "share")
    val fill = if (mine) colors.accent.copy(alpha = 0.24f) else colors.textPrimary.copy(alpha = 0.10f)
    return clip(RoundedCornerShape(corner)).background(ground).drawBehind {
        if (shown > 0f) drawRect(fill, size = Size(size.width * shown, size.height))
    }
}
