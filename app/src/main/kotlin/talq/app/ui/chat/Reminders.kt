package talq.app.ui.chat

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.content.Context
import android.text.format.DateFormat
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.AlarmOff
import androidx.compose.material.icons.outlined.EditCalendar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import talq.app.appContainer
import talq.app.theme.TalqTheme
import talq.app.theme.ZoomedModalBottomSheet
import talq.app.ui.common.UiLocale
import talq.app.ui.message.plainPreview
import talq.core.TalkError
import talq.core.model.UPCOMING_REMINDERS_MAX
import talq.core.model.UpcomingReminder
import talq.core.model.reminderRefusalText
import talq.core.model.statusAndCode
import talq.core.repo.TalkSession

// "Remind me later" on a message and the list of what is to come, ported from TalQ for desktop (MainWindow.cpp
// `scheduleReminder`, UpcomingRemindersDialog.cpp). The server keeps the reminder and notifies all of the user's devices:
// no alarm of the phone's own is set beside it.

/** A reminder must be at least this far ahead: the server takes a past time too, and reminds at once. */
private const val MIN_REMINDER_LEAD_SECONDS = 60L

/** Desktop's choices, in its order. "Next Monday" is a week on when today is one. The hours follow the phone's clock style. */
internal fun reminderChoices(now: ZonedDateTime, is24Hour: Boolean): List<LaterChoice> {
    val clock = DateTimeFormatter.ofPattern(if (is24Hour) "H:mm" else "h:mm a", UiLocale)
    fun at(days: Long, hour: Int) = now.toLocalDate().plusDays(days).atTime(hour, 0).atZone(now.zone)
    return listOf(
        LaterChoice("In 20 minutes", now.plusMinutes(20)),
        LaterChoice("In 1 hour", now.plusHours(1)),
        LaterChoice("In 3 hours", now.plusHours(3)),
        LaterChoice("Tomorrow ${LocalTime.of(8, 0).format(clock)}", at(1, 8)),
        LaterChoice("Next Monday ${LocalTime.of(9, 0).format(clock)}", at(8L - now.dayOfWeek.value, 9)),
    )
}

/** Runs [request] for as long as the session lives and says in one line how it went, wherever the user is by then. */
private fun TalkSession.reminder(appContext: Context, set: Boolean, done: String, request: suspend () -> Unit, answered: (Boolean) -> Unit = {}) {
    launch {
        val failure = try {
            request()
            null
        } catch (e: TalkError) {
            e
        }
        withContext(Dispatchers.Main) {
            if (failure is TalkError.Unauthorized) appContext.appContainer.onUnauthorized()
            answered(failure == null)
            sayAnywhere(appContext, failure?.statusAndCode()?.let { (status, code) -> reminderRefusalText(set, status, code) } ?: done)
        }
    }
}

/**
 * When to be reminded of the message [messageId]. Asks first whether a reminder is set already: then it says when, offers to
 * remove it, and a choice moves it. That it could not be asked says nothing: the choices work all the same.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderSheet(session: TalkSession, token: String, messageId: Long, onDismiss: () -> Unit) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    val appContext = context.applicationContext
    var current by remember(messageId) { mutableStateOf<Long?>(null) }
    var picking by remember { mutableStateOf(false) }
    val choices = remember { reminderChoices(ZonedDateTime.now(), DateFormat.is24HourFormat(context)) }
    LaunchedEffect(messageId) {
        current = try {
            session.client.reminderAt(token, messageId)
        } catch (e: TalkError) {
            null
        }
    }
    fun set(at: Long) {
        onDismiss()
        // The sheet may have stood open for a while.
        if (at < System.currentTimeMillis() / 1000 + MIN_REMINDER_LEAD_SECONDS) {
            sayAnywhere(appContext, "Pick a time at least a minute ahead.")
            return
        }
        session.reminder(appContext, set = true, "You'll be reminded ${scheduleTimeLabel(appContext, at)}", { session.client.setReminder(token, messageId, at) })
    }
    if (picking) {
        DateTimePickerDialogs(
            initial = remember { ZonedDateTime.now().plusHours(1) },
            onPicked = { set(it.toEpochSecond()) },
            onDismiss = onDismiss,
        )
        return
    }
    ZoomedModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                current?.let { "Reminder set for ${scheduleTimeLabel(context, it)}" } ?: "Remind me later",
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 6.dp),
            )
            if (current != null) {
                OptionRow(onClick = {
                    onDismiss()
                    session.reminder(appContext, set = false, "Reminder removed", { session.client.deleteReminder(token, messageId) })
                }) {
                    Icon(Icons.Outlined.AlarmOff, contentDescription = null, tint = colors.danger)
                    Spacer(Modifier.width(16.dp))
                    Text("Remove reminder", style = MaterialTheme.typography.bodyLarge, color = colors.danger)
                }
                HorizontalDivider(Modifier.padding(vertical = 4.dp), color = colors.divider)
            }
            for (choice in choices) {
                OptionRow(onClick = { set(choice.at.toEpochSecond()) }) {
                    Text(choice.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Text(
                        scheduleTimeLabel(context, choice.at.toEpochSecond()),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            OptionRow(onClick = { picking = true }) {
                Icon(Icons.Outlined.EditCalendar, contentDescription = null)
                Spacer(Modifier.width(16.dp))
                Text("Pick a time…", style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** The reminders to come, of all conversations; kept while the phone is turned. Main thread only. */
class UpcomingRemindersModel(private val session: TalkSession, private val appContext: Context) : ViewModel() {
    /** Null until the first load has answered. */
    var items by mutableStateOf<List<UpcomingReminder>?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    /** The key of the one being cancelled. */
    var cancelling by mutableStateOf<String?>(null)
        private set
    private var shown = false

    fun opened() {
        if (shown) return
        shown = true
        items = null
        load()
    }

    fun closed() {
        shown = false
    }

    fun load() {
        loading = true
        failed = false
        viewModelScope.launch {
            try {
                items = session.client.upcomingReminders().distinctBy { it.key }.sortedBy { it.at }
            } catch (e: TalkError) {
                if (e is TalkError.Unauthorized) appContext.appContainer.onUnauthorized()
                failed = true
            } finally {
                loading = false
            }
        }
    }

    fun cancel(r: UpcomingReminder) {
        if (cancelling != null) return
        cancelling = r.key
        session.reminder(appContext, set = false, "Reminder removed", { session.client.deleteReminder(r.token, r.messageId) }) { done ->
            cancelling = null
            // The list holds the next few only: one may move up into it.
            if (done) {
                items = items?.filterNot { it.key == r.key }
                if (shown) load()
            }
        }
    }
}

/** "Upcoming reminders" from a conversation's menu: those of all conversations, soonest first. A tap goes to the message. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UpcomingRemindersSheet(session: TalkSession, onOpen: (UpcomingReminder) -> Unit, onDismiss: () -> Unit) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    val appContext = context.applicationContext
    val vm: UpcomingRemindersModel = viewModel(key = "reminders") { UpcomingRemindersModel(session, appContext) }
    val activity = LocalActivity.current
    DisposableEffect(vm) {
        vm.opened()
        // Turning the phone is not closing.
        onDispose { if (activity?.isChangingConfigurations != true) vm.closed() }
    }
    ZoomedModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 12.dp)) {
            Text(
                "Upcoming reminders",
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp),
            )
            val list = vm.items
            when {
                list == null && vm.failed -> Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Couldn't load reminders.", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::load) { Text("Try again") }
                }
                list == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.5.dp)
                }
                list.isEmpty() -> Text(
                    "No upcoming reminders.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textMuted,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                )
                else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                    items(list, key = { it.key }) { r ->
                        ReminderRow(
                            reminder = r,
                            room = session.rooms.room(r.token)?.displayName.orEmpty(),
                            cancelling = vm.cancelling == r.key,
                            enabled = vm.cancelling == null,
                            onOpen = { onOpen(r) },
                            onCancel = { vm.cancel(r) },
                        )
                        HorizontalDivider(color = colors.divider)
                    }
                    if (list.size >= UPCOMING_REMINDERS_MAX) {
                        item {
                            Text(
                                "Only the next $UPCOMING_REMINDERS_MAX are shown.",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textMuted,
                                modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReminderRow(reminder: UpcomingReminder, room: String, cancelling: Boolean, enabled: Boolean, onOpen: () -> Unit, onCancel: () -> Unit) {
    val colors = TalqTheme.colors
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Show in the chat", onClick = onOpen)
            .padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Alarm, contentDescription = null, tint = colors.accentText, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(scheduleTimeLabel(LocalContext.current, reminder.at), style = MaterialTheme.typography.labelMedium, color = colors.accentText)
            }
            val author = reminder.actorName.ifBlank { "Guest" }
            Text(
                if (room.isEmpty() || room == author) author else "$author · $room",
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp),
            )
            Text(
                // Nothing of a sensitive conversation is told.
                plainPreview(reminder.message, reminder.parameters).ifEmpty { "(message)" },
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TextButton(onClick = onCancel, enabled = enabled) {
            if (cancelling) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Remove")
        }
    }
}
