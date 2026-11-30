package talq.app.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import talq.app.appContainer
import talq.app.appName
import talq.app.lock.APP_LOCK_TIMEOUTS
import talq.app.lock.appLockTimeoutLabel
import talq.app.theme.TalqTheme

/**
 * Settings > App lock: on or off, and how long the app may be away before it asks again. Offered
 * only when the phone has a screen lock: the app asks for that one, it has none of its own.
 */
@Composable
fun AppLockSection() {
    val context = LocalContext.current
    val lock = context.appContainer.appLock
    val enabled by lock.enabled.collectAsStateWithLifecycle()
    val timeout by lock.timeout.collectAsStateWithLifecycle()
    // Re-read on every return: the screen lock may just have been set up in the phone's settings.
    var canLock by remember { mutableStateOf(lock.canLock()) }
    LifecycleResumeEffect(Unit) {
        canLock = lock.canLock()
        onPauseOrDispose { }
    }
    var choosing by remember { mutableStateOf(false) }
    val app = appName()

    Row(
        Modifier
            .fillMaxWidth()
            .toggleable(value = enabled && canLock, enabled = canLock, role = Role.Switch, onValueChange = { lock.setEnabled(it) })
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).alpha(if (canLock) 1f else 0.6f)) {
            Text("Lock $app", style = MaterialTheme.typography.bodyLarge)
            Text(
                if (canLock) "Ask for your fingerprint, face or phone PIN when $app comes back. Calls can still be answered."
                else "Needs a screen lock on this phone (fingerprint, face, PIN or pattern).",
                style = MaterialTheme.typography.bodySmall,
                color = TalqTheme.colors.textMuted,
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = enabled && canLock, onCheckedChange = null, enabled = canLock)
    }
    if (enabled && canLock) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { choosing = true }.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Lock", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Text(appLockTimeoutLabel(timeout), style = MaterialTheme.typography.bodyMedium, color = TalqTheme.colors.accentText)
        }
    }
    if (choosing) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Lock") },
            text = {
                Column {
                    for (seconds in APP_LOCK_TIMEOUTS) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .selectable(selected = seconds == timeout, role = Role.RadioButton) {
                                    lock.setTimeout(seconds)
                                    choosing = false
                                }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = seconds == timeout, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(appLockTimeoutLabel(seconds), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosing = false }) { Text("Close") } },
        )
    }
}
