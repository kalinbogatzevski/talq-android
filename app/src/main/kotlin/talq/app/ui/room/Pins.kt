package talq.app.ui.room

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.EditCalendar
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.ZonedDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import talq.app.appContainer
import talq.app.theme.TalqTheme
import talq.app.theme.ZoomedModalBottomSheet
import talq.app.ui.chat.DateTimePickerDialogs
import talq.app.ui.chat.OptionRow
import talq.app.ui.chat.sayAnywhere
import talq.app.ui.chat.scheduleTimeLabel
import talq.app.ui.message.previewText
import talq.core.TalkError
import talq.core.model.ChatMessage
import talq.core.model.PinRequest
import talq.core.model.pinRefusalText
import talq.core.model.statusAndCode
import talq.core.repo.PinsRepository
import talq.core.repo.TalkSession

// Pinned messages (talq.core.repo.PinsRepository): a bar with the one pinned last, the list of all, and "Keep pinned for".

/** Runs [request] for as long as the session lives; only a refusal is said, wherever the user is by then. */
internal fun TalkSession.pin(appContext: Context, token: String, kind: PinRequest, request: suspend PinsRepository.() -> Unit) {
    launch {
        try {
            pins(token).request()
        } catch (e: TalkError) {
            withContext(Dispatchers.Main) {
                if (e is TalkError.Unauthorized) appContext.appContainer.onUnauthorized()
                val (status, code) = e.statusAndCode()
                sayAnywhere(appContext, pinRefusalText(kind, status, code))
            }
        }
    }
}

/** "Pinned by Ana · until Mon 23 Nov, 15:40"; without [end] only who: the bar has no room for both. */
private fun pinnedLine(context: Context, session: TalkSession, m: ChatMessage, end: Boolean = true): String {
    val by = when {
        session.isMe(m.pinnedByType, m.pinnedById) -> "Pinned by you"
        m.pinnedByName.isNotBlank() -> "Pinned by ${m.pinnedByName}"
        else -> "Pinned"
    }
    return if (end && m.pinnedUntil > 0L) "$by · until ${scheduleTimeLabel(context, m.pinnedUntil)}" else by
}

/** Under the top bar: the message pinned last ([count] in all). A tap goes to it, the cross hides it for the user alone. */
@Composable
internal fun PinnedBar(session: TalkSession, pin: ChatMessage, count: Int, onOpen: () -> Unit, onHide: () -> Unit) {
    val colors = TalqTheme.colors
    Column(Modifier.fillMaxWidth().background(colors.bgSecondary)) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Show in the chat", onClick = onOpen).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Outlined.PushPin, contentDescription = "Pinned message", tint = colors.accentText, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(previewText(pin), style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val line = pinnedLine(LocalContext.current, session, pin, end = false)
                Text(
                    if (count > 1) "1 of $count · $line" else line,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = onHide) {
                Icon(Icons.Filled.Close, contentDescription = "Hide for me", tint = colors.textSecondary, modifier = Modifier.size(18.dp))
            }
        }
        HorizontalDivider(color = colors.divider)
    }
}

/** More > "Pinned messages": all of them, also one hidden from the bar. [onUnpin]: null for who may not. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PinnedMessagesSheet(
    session: TalkSession,
    pins: List<ChatMessage>,
    onOpen: (ChatMessage) -> Unit,
    onUnpin: ((ChatMessage) -> Unit)?,
    onDismiss: () -> Unit,
) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    ZoomedModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                "Pinned messages",
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp),
            )
            if (pins.isEmpty()) {
                Text(
                    "No pinned messages.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                )
            }
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                items(pins, key = { it.id }) { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Show in the chat") { onOpen(m) }
                            .padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(m.actorDisplayName.ifBlank { "Guest" }, style = MaterialTheme.typography.labelMedium, color = colors.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(previewText(m), style = MaterialTheme.typography.bodyMedium, color = colors.textPrimary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Text(pinnedLine(context, session, m), style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
                        }
                        if (onUnpin != null) TextButton(onClick = { onUnpin(m) }) { Text("Unpin") }
                    }
                    HorizontalDivider(color = colors.divider)
                }
            }
        }
    }
}

/** "Keep pinned for": [onPin] gets the end (Unix seconds), 0 for none. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PinForSheet(onPin: (until: Long) -> Unit, onDismiss: () -> Unit) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    var picking by remember { mutableStateOf(false) }
    if (picking) {
        DateTimePickerDialogs(
            initial = remember { ZonedDateTime.now().plusDays(1) },
            onPicked = { at ->
                if (at.isAfter(ZonedDateTime.now())) onPin(at.toEpochSecond()) else sayAnywhere(context, "Pick a time in the future.")
                onDismiss()
            },
            onDismiss = onDismiss,
        )
        return
    }
    ZoomedModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                "Keep pinned for",
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 6.dp),
            )
            for ((label, days) in listOf("24 hours" to 1L, "7 days" to 7L, "30 days" to 30L, "Until unpinned" to 0L)) {
                OptionRow(onClick = {
                    onPin(if (days == 0L) 0L else ZonedDateTime.now().plusDays(days).toEpochSecond())
                    onDismiss()
                }) { Text(label, style = MaterialTheme.typography.bodyLarge) }
            }
            OptionRow(onClick = { picking = true }) {
                Icon(Icons.Outlined.EditCalendar, contentDescription = null)
                Spacer(Modifier.width(16.dp))
                Text("Pick a time…", style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}
