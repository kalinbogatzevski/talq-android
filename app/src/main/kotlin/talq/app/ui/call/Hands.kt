package talq.app.ui.call

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BackHand
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import talq.app.theme.TalqTheme
import talq.core.call.CallParticipant

/** How long a pill says who raised a hand where the badge on their tile stays. */
private const val HAND_TOLD_MS = 6_000L

/**
 * The mark of a raised hand on a person's picture: an amber disc that pops up, waves a moment and
 * then stays still until the hand goes down. TalQ for desktop draws the same (CallStage).
 */
@Composable
internal fun HandBadge(modifier: Modifier = Modifier, size: Dp = 40.dp) {
    val colors = TalqTheme.colors
    val scale = remember { Animatable(0.3f) }
    LaunchedEffect(Unit) { scale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMediumLow)) }
    Box(
        modifier.size(size).graphicsLayer { scaleX = scale.value; scaleY = scale.value }.clip(CircleShape).background(colors.amber),
        contentAlignment = Alignment.Center,
    ) {
        WavingHand(colors.inkOn(colors.amber), size * 0.56f, "Hand raised")
    }
}

/** A hand that waves three times when it appears (not with Android's animations switched off). */
@Composable
private fun WavingHand(ink: Color, size: Dp, label: String?) {
    val tilt = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        repeat(3) {
            tilt.animateTo(18f, tween(120))
            tilt.animateTo(-14f, tween(120))
        }
        tilt.animateTo(0f, tween(120))
    }
    Icon(
        Icons.Filled.BackHand, contentDescription = label, tint = ink,
        modifier = Modifier.size(size).graphicsLayer {
            rotationZ = tilt.value
            transformOrigin = TransformOrigin(0.5f, 1f)
        },
    )
}

/**
 * The pills over the call's buttons: who raised a hand, and the user's [own] with a way to take it
 * down. [lasting]: the pill stays while the hand is up (one other person as a full-screen
 * picture); otherwise it goes after a moment and the badge on their picture stays.
 */
@Composable
internal fun HandPills(raised: List<CallParticipant>, own: Boolean, lasting: Boolean, onLower: () -> Unit, modifier: Modifier = Modifier) {
    val colors = TalqTheme.colors
    val told = remember { mutableStateMapOf<String, Boolean>() }
    for (p in raised) key(p.sid) {
        LaunchedEffect(Unit) {
            delay(HAND_TOLD_MS)
            told[p.sid] = true
        }
        DisposableEffect(Unit) { onDispose { told.remove(p.sid) } }
    }
    val shown = if (lasting) raised else raised.filter { it.sid !in told }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (shown.isNotEmpty()) {
            val ink = colors.inkOn(colors.amber)
            Row(
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                    .clip(RoundedCornerShape(22.dp)).background(colors.amber).defaultMinSize(minHeight = 44.dp)
                    .padding(start = 14.dp, end = 18.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Keyed, so it waves again for the next person.
                key(shown.last().sid) { WavingHand(ink, 22.dp, null) }
                Spacer(Modifier.width(10.dp))
                Text(raisedLine(shown.map { it.displayName }), style = MaterialTheme.typography.titleSmall, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        if (own) {
            Row(
                Modifier.clip(RoundedCornerShape(24.dp)).background(colors.bgSecondary)
                    .clickable(onClickLabel = "Lower hand", role = Role.Button, onClick = onLower)
                    .defaultMinSize(minHeight = 48.dp).padding(start = 14.dp, end = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WavingHand(colors.amber, 22.dp, null)
                Spacer(Modifier.width(10.dp))
                Text("Your hand is up", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
                Spacer(Modifier.width(14.dp))
                Text("Lower", style = MaterialTheme.typography.titleSmall, color = colors.accentText)
            }
        }
    }
}

private fun raisedLine(names: List<String>): String = when (names.size) {
    1 -> "${names[0]} raised their hand"
    2 -> "${names[0]} and ${names[1]} raised their hands"
    else -> "${names[0]} and ${names.size - 1} others raised their hands"
}
