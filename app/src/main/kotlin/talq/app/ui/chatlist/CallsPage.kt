package talq.app.ui.chatlist

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CallMade
import androidx.compose.material.icons.automirrored.filled.CallReceived
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import talq.app.appContainer
import talq.app.call.CallActivity
import talq.app.call.CallLog
import talq.app.theme.TalqTheme
import talq.app.theme.ZoomedAlertDialog
import talq.app.ui.common.Avatar
import talq.app.ui.common.MessagePane
import talq.app.ui.common.StatusAvatar
import talq.app.ui.common.UiLocale
import talq.app.ui.common.clockPattern
import talq.app.ui.message.dayLabel
import talq.core.call.callOffered
import talq.core.model.Room
import talq.core.repo.TalkSession

/** Chats and Calls, under the list. [missed]: missed calls nobody has looked at yet. [low]: a phone held sideways, no words. */
@Composable
internal fun ListTabs(calls: Boolean, missed: Int, low: Boolean, onSelect: (calls: Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        HorizontalDivider(color = TalqTheme.colors.divider)
        Row(Modifier.fillMaxWidth().navigationBarsPadding().selectableGroup()) {
            ListTab("Chats", if (calls) Icons.AutoMirrored.Outlined.Chat else Icons.AutoMirrored.Filled.Chat, !calls, 0, low, Modifier.weight(1f)) { onSelect(false) }
            ListTab("Calls", if (calls) Icons.Filled.Call else Icons.Outlined.Call, calls, missed, low, Modifier.weight(1f)) { onSelect(true) }
        }
    }
}

@Composable
private fun ListTab(name: String, icon: ImageVector, selected: Boolean, missed: Int, low: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    Column(
        modifier
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = if (missed > 0) "$name, $missed missed" else name }
            .padding(vertical = if (low) 4.dp else 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box {
            Box(
                Modifier.clip(CircleShape).background(if (selected) colors.accentSoft else MaterialTheme.colorScheme.background).padding(horizontal = 20.dp, vertical = 4.dp),
            ) {
                Icon(icon, contentDescription = null, tint = if (selected) colors.accentSoftInk else colors.textSecondary, modifier = Modifier.size(22.dp))
            }
            if (missed > 0) {
                Box(Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-5).dp)) { Badge(countText(missed), muted = false, fill = colors.danger) }
            }
        }
        if (!low) {
            Text(
                name,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) colors.textPrimary else colors.textSecondary,
                maxLines = 1,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

/** Missed calls since the list was last looked at, of conversations that are still there. */
internal fun newMissedCalls(entries: List<CallLog.Entry>, lookedAt: Long, rooms: List<Room>): Int {
    val fresh = entries.filter { it.kind == CallLog.Kind.MISSED && it.at > lookedAt }
    if (fresh.isEmpty()) return 0
    val listed = rooms.mapTo(HashSet()) { it.token }
    return fresh.count { it.token in listed }
}

/** One row: [count] calls in a row that went the same way, with the newest one's time. */
private class CallRow(val room: Room, val entry: CallLog.Entry, val day: LocalDate, val count: Int)

private fun callRows(entries: List<CallLog.Entry>, rooms: List<Room>): List<CallRow> {
    val zone = ZoneId.systemDefault()
    val known = rooms.associateBy { it.token }
    val out = ArrayList<CallRow>()
    for (e in entries) {
        // Left, deleted: only its code is known, and there is nobody to call back.
        val room = known[e.token] ?: continue
        val day = Instant.ofEpochMilli(e.at).atZone(zone).toLocalDate()
        val last = out.lastOrNull()
        if (last != null && last.entry.token == e.token && last.entry.kind == e.kind && last.day == day) {
            out[out.lastIndex] = CallRow(last.room, last.entry, day, last.count + 1)
        } else {
            out.add(CallRow(room, e, day, 1))
        }
    }
    return out
}

/**
 * The account's calls ([CallLog]), newest first, by day. The button calls back (a group asks first: that rings everyone in
 * it), the row opens the conversation. [nowMillis] keeps "Today" honest.
 */
@Composable
internal fun CallsPage(session: TalkSession, rooms: List<Room>, nowMillis: Long, onOpenRoom: (token: String) -> Unit) {
    val context = LocalContext.current
    val container = context.appContainer
    val entries by container.callLog.entries.collectAsStateWithLifecycle()
    val reading by container.callHistory.reading.collectAsStateWithLifecycle()
    LifecycleResumeEffect(session, rooms.isEmpty()) {
        container.callHistory.catchUp(session)
        onPauseOrDispose { }
    }
    LifecycleResumeEffect(entries) {
        container.callLog.looked()
        onPauseOrDispose { }
    }
    val today = Instant.ofEpochMilli(nowMillis).atZone(ZoneId.systemDefault()).toLocalDate()
    val days = remember(entries, rooms) { callRows(entries, rooms).groupBy { it.day }.toList() }
    if (days.isEmpty()) {
        if (reading) MessagePane(title = "Looking for your calls…", detail = "They are read from your conversations.")
        else MessagePane(title = "No calls yet", detail = "The calls you make and get show up here, on whichever device.")
        return
    }
    // Known from the server a moment later; a call that is not possible says so itself.
    val available by produceState(true, session) { if (session.checked) value = container.calls.available(session) }
    var asking by rememberSaveable { mutableStateOf<String?>(null) }
    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(), contentPadding = PaddingValues(bottom = 16.dp)) {
        for ((day, rows) in days) {
            item(key = "day:$day") { DayHeader(dayLabel(day, today)) }
            items(rows, key = { "${it.entry.at}:${it.entry.id}:${it.entry.token}" }) { row ->
                CallRowView(
                    session, row,
                    canCall = session.checked && callOffered(row.room, available, nowMillis / 1000),
                    onOpen = { onOpenRoom(row.room.token) },
                    onCall = { if (row.room.isOneToOne) call(context, row.room) else asking = row.room.token },
                )
            }
        }
    }
    asking?.let { token ->
        val room = rooms.firstOrNull { it.token == token }
        if (room != null) {
            ZoomedAlertDialog(
                onDismissRequest = { asking = null },
                title = { Text(if (room.hasCall) "Join the call in ${room.displayName}?" else "Call ${room.displayName}?") },
                text = if (room.hasCall) null else ({ Text("This rings everyone in the group.") }),
                confirmButton = {
                    TextButton(onClick = {
                        asking = null
                        call(context, room)
                    }) { Text(if (room.hasCall) "Join" else "Call") }
                },
                dismissButton = { TextButton(onClick = { asking = null }) { Text("Cancel") } },
            )
        }
    }
}

private fun call(context: Context, room: Room) = context.startActivity(
    when {
        context.appContainer.calls.busy -> CallActivity.showIntent(context)
        room.hasCall && !room.isOneToOne -> CallActivity.joinIntent(context, room.token, video = false)
        else -> CallActivity.outgoingIntent(context, room.token, video = false)
    },
)

@Composable
private fun DayHeader(text: String) {
    Text(
        text.uppercase(UiLocale),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.6.sp,
        color = TalqTheme.colors.textSecondary,
        // Read as a word, not letter by letter.
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp).semantics {
            heading()
            contentDescription = text
        },
    )
}

/** "2:31", "1:02:31". */
private fun callLength(seconds: Long): String {
    val rest = (seconds % 60).toString().padStart(2, '0')
    val minutes = seconds / 60
    return if (minutes < 60) "$minutes:$rest" else "${minutes / 60}:${(minutes % 60).toString().padStart(2, '0')}:$rest"
}

@Composable
private fun CallRowView(session: TalkSession, row: CallRow, canCall: Boolean, onOpen: () -> Unit, onCall: () -> Unit) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    val room = row.room
    val missed = row.entry.kind == CallLog.Kind.MISSED
    val words = when (row.entry.kind) {
        CallLog.Kind.PLACED -> "You called"
        CallLog.Kind.UNANSWERED -> "No answer"
        CallLog.Kind.JOINED -> "You joined"
        CallLog.Kind.ANSWERED -> "Answered"
        CallLog.Kind.MISSED -> "Missed"
        CallLog.Kind.DECLINED -> "Declined"
    }
    val ownWay = row.entry.kind == CallLog.Kind.PLACED || row.entry.kind == CallLog.Kind.UNANSWERED
    val time = remember(row.entry.at) { Instant.ofEpochMilli(row.entry.at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern(clockPattern(context), UiLocale)) }
    Row(
        Modifier.fillMaxWidth().clickable(onClickLabel = "Open the conversation", onClick = onOpen).heightIn(min = 72.dp).padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val url = session.client.roomAvatarUrl(room.token, room.avatarVersion, !colors.isLight)
        if (room.isOneToOne) {
            StatusAvatar(url, session.client.authorizationHeader, room.displayName, ring = MaterialTheme.colorScheme.background, size = 48.dp, presence = room.status)
        } else {
            Avatar(url, session.client.authorizationHeader, room.displayName, size = 48.dp)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                room.displayName,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = if (missed) colors.danger else colors.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    if (ownWay) Icons.AutoMirrored.Filled.CallMade else Icons.AutoMirrored.Filled.CallReceived,
                    contentDescription = null, tint = if (missed) colors.danger else colors.textSecondary, modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    when {
                        row.count > 1 -> "$words (${row.count}) · $time"
                        row.entry.seconds > 0 -> "$words · ${callLength(row.entry.seconds)} · $time"
                        else -> "$words · $time"
                    },
                    style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (canCall) {
            Spacer(Modifier.width(8.dp))
            Box(
                Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onCall),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(42.dp).clip(CircleShape).background(colors.accentSoft), contentAlignment = Alignment.Center) {
                    Icon(Icons.Filled.Call, contentDescription = if (room.hasCall && !room.isOneToOne) "Join the call" else "Call ${room.displayName}", tint = colors.accentSoftInk, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}
