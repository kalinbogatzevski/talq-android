package talq.app.ui.settings

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.selectable
import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import talq.app.theme.ZoomedAlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import talq.app.appContainer
import talq.app.sound.Sound
import talq.app.sound.SoundPreview
import talq.app.sound.SoundStore
import talq.app.sound.Tones
import talq.app.sound.Vibration
import talq.app.sound.previewVibration
import talq.app.theme.TalqTheme

/** Which sound a picker is for. */
private enum class SoundFor(val title: String) {
    /** The sound that was "Message sound" until the Group sound came: one-to-one chats, mentions and answers. */
    Direct("Direct messages and mentions"),
    Group("Group and other messages"),
    Ring("Call ringtone"),
}

private const val SAME_AS_DIRECT = "Same as direct messages"

/**
 * Settings > Sounds: the two message sounds and the ringtone, each with a picker and a preview. The Group sound
 * follows the Direct one ("Same as direct messages") until it is given its own, so nothing changes for anyone who
 * never picks it.
 */
@Composable
fun SoundsSection() {
    val context = LocalContext.current
    val store = context.appContainer.sounds
    val message by store.message.collectAsStateWithLifecycle()
    val group by store.group.collectAsStateWithLifecycle()
    val ring by store.ring.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf<SoundFor?>(null) }
    SoundRow(SoundFor.Direct.title, store.labelOf(message, ring = false)) { picking = SoundFor.Direct }
    SoundRow(SoundFor.Group.title, group?.let { store.labelOf(it, ring = false) } ?: SAME_AS_DIRECT) { picking = SoundFor.Group }
    SoundRow(SoundFor.Ring.title, store.labelOf(ring, ring = true)) { picking = SoundFor.Ring }
    VibrationRows(store)
    picking?.let { target ->
        // Read once when the picker opens: whether chats lose settings of their own is a look at Android's channels.
        val chatsLose = remember(target) {
            target != SoundFor.Ring && store.chatsWithOwnSettings(store.channelsRemadeBy(target == SoundFor.Group))
        }
        SoundPicker(
            target = target,
            current = when (target) {
                SoundFor.Direct -> message
                SoundFor.Group -> group
                SoundFor.Ring -> ring
            },
            note = { remakes -> pickNote(target, store, chatsLose && remakes) },
            onUse = { chosen ->
                picking = null
                if (target == SoundFor.Group) {
                    store.setGroup(chosen)
                } else if (chosen != null) {
                    if (target == SoundFor.Ring) store.setRing(chosen) else store.setMessage(chosen)
                }
            },
            onCancel = { picking = null },
        )
    }
}

/** How messages and calls vibrate; "Off in Android's settings" where the person switched it off on Android's own page. */
@Composable
private fun VibrationRows(store: SoundStore) {
    val messages by store.messageVibration.collectAsStateWithLifecycle()
    val calls by store.ringVibration.collectAsStateWithLifecycle()
    var messagesOff by remember { mutableStateOf(false) }
    var callsOff by remember { mutableStateOf(false) }
    // The ring: true for calls, false for messages.
    var picking by remember { mutableStateOf<Boolean?>(null) }
    // Read again on every return: the person may just have been on Android's page.
    LifecycleResumeEffect(messages, calls, picking) {
        messagesOff = store.turnedOffInAndroid(ring = false)
        callsOff = store.turnedOffInAndroid(ring = true)
        onPauseOrDispose { }
    }
    val off = "Off in Android's settings"
    SoundRow("Vibrate for messages", if (messagesOff) off else messages.label, "Choose a vibration") { picking = false }
    SoundRow("Vibrate for calls", if (callsOff) off else calls.label, "Choose a vibration") { picking = true }
    picking?.let { ring ->
        VibrationPicker(
            title = if (ring) "Vibrate for calls" else "Vibrate for messages",
            choices = if (ring) Vibration.calls else Vibration.messages,
            current = if (ring) calls else messages,
            ring = ring,
            onUse = {
                picking = null
                if (ring) store.setRingVibration(it) else store.setMessageVibration(it)
            },
            onCancel = { picking = null },
        )
    }
}

/** Picking one lets the phone vibrate that way once; "Use" keeps it. */
@Composable
private fun VibrationPicker(
    title: String,
    choices: List<Vibration>,
    current: Vibration,
    ring: Boolean,
    onUse: (Vibration) -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val store = context.appContainer.sounds
    var chosen by remember { mutableStateOf(current) }
    val loses = remember { store.losesOnVibration(ring) }
    DisposableEffect(Unit) { onDispose { previewVibration(context, Vibration.PhoneOnly, store, ring) } }
    ZoomedAlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (choice in choices) {
                    Choice(choice.label, chosen == choice) {
                        chosen = choice
                        previewVibration(context, choice, store, ring)
                    }
                }
                if (loses != null && store.remakes(chosen, ring)) {
                    Text(
                        loses,
                        style = MaterialTheme.typography.bodySmall,
                        color = TalqTheme.colors.textMuted,
                        modifier = Modifier.padding(top = 8.dp),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = { onUse(chosen) }) { Text("Use") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

/**
 * The line under a picker's choices: which of Android's settings a new sound resets (the alert is made anew), and,
 * with [chatsLose], that chats with settings of their own under it lose them. The caller passes [chatsLose] only for a
 * choice that makes the alert anew: "Use" on the sound already in effect, or on "Same as direct messages" while the
 * Group sound follows already, changes nothing, and the line must not say a chat loses anything then.
 */
private fun pickNote(target: SoundFor, store: SoundStore, chatsLose: Boolean): String {
    val resets = if (target == SoundFor.Direct && store.groupFollows) "Resets both message alerts' Android settings."
    else "Resets this alert's Android settings."
    return if (chatsLose) "$resets Chats lose their own settings." else resets
}

@Composable
private fun SoundRow(title: String, value: String, clickLabel: String = "Choose a sound", onClick: () -> Unit) {
    // The sound under its name: beside it, a long name and a long sound squeezed each other to three lines on a phone.
    Column(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = clickLabel, onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = TalqTheme.colors.textSecondary)
    }
}

/**
 * The choices: for the Group sound first "Same as direct messages" (null), then the phone's default, the app's own
 * tones, one from the phone's list, or none. Picking one plays it; "Use" keeps it ([onUse] with the choice), Cancel
 * keeps the old one. [note] is the line under the choices; its argument says whether the choice made now would make
 * the alert anew (it differs from [current]: the store's setters change nothing for the value in effect).
 */
@Composable
private fun SoundPicker(
    target: SoundFor,
    current: Sound?,
    note: (remakes: Boolean) -> String,
    onUse: (Sound?) -> Unit,
    onCancel: () -> Unit,
) {
    val ring = target == SoundFor.Ring
    val context = LocalContext.current
    val store = context.appContainer.sounds
    val preview = remember { SoundPreview(context) }
    DisposableEffect(preview) { onDispose { preview.stop() } }
    var chosen by remember { mutableStateOf(current) }
    // null ("Same as direct messages") plays what it stands for: the Direct sound.
    fun pick(sound: Sound?) {
        chosen = sound
        preview.play(store.uriOf(sound ?: store.message.value, ring), ring, store)
    }
    val phoneList = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        }
        if (uri != null) {
            val title = runCatching { RingtoneManager.getRingtone(context, uri)?.getTitle(context) }.getOrNull().orEmpty()
            pick(Sound.Picked(uri.toString(), title))
        }
    }
    val type = if (ring) RingtoneManager.TYPE_RINGTONE else RingtoneManager.TYPE_NOTIFICATION
    val tones = if (ring) Tones.rings else Tones.messages
    ZoomedAlertDialog(
        onDismissRequest = onCancel,
        title = { Text(target.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (target == SoundFor.Group) Choice(SAME_AS_DIRECT, chosen == null) { pick(null) }
                Choice(store.labelOf(Sound.PhoneDefault, ring), chosen == Sound.PhoneDefault) { pick(Sound.PhoneDefault) }
                for (tone in tones) {
                    val sound = Sound.Bundled(tone.id)
                    Choice(tone.label, chosen == sound) { pick(sound) }
                }
                val picked = chosen as? Sound.Picked
                Choice(picked?.let { "From the phone: ${store.labelOf(it, ring)}" } ?: "From the phone…", picked != null) {
                    preview.stop()
                    phoneList.launch(
                        Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, type)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, false)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                            .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, store.uriOf(chosen ?: store.message.value, ring)),
                    )
                }
                Choice("Silent", chosen == Sound.Silent) { pick(Sound.Silent) }
                Text(
                    note(chosen != current),
                    style = MaterialTheme.typography.bodySmall,
                    color = TalqTheme.colors.textMuted,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = { TextButton(onClick = { onUse(chosen) }) { Text("Use") } },
        dismissButton = { TextButton(onClick = onCancel) { Text("Cancel") } },
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(selected = selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null)
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
