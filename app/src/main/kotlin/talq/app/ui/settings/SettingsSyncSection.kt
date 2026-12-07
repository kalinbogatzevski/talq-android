package talq.app.ui.settings

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import talq.app.SessionState
import talq.app.appContainer
import talq.app.appName
import talq.app.folders.syncNowOffered
import talq.app.settingssync.SETTINGS_SYNC_DESCRIPTION
import talq.app.settingssync.settingsSyncStatusLine
import talq.app.theme.TalqTheme
import talq.app.ui.common.WAITING_FOR_SERVER
import talq.core.folders.FolderSyncState

/**
 * Settings > Sync: "Keep my settings in sync", per account and off by default (also in organisation
 * mode). Under it: the sync's state, and "Sync now" where that can do something. Everything here only
 * shows the controller's state and hands the taps to it, as the folder rows do. No notice is ever shown
 * for it: a synced theme or sound is itself the visible change.
 */
@Composable
fun SettingsSyncSection() {
    val container = LocalContext.current.appContainer
    val sync = container.settingsSync
    val status by sync.status.collectAsStateWithLifecycle()
    val session by container.sessionState.collectAsStateWithLifecycle()
    val appLabel = appName()
    val colors = TalqTheme.colors
    // "Last synced: today 14:32" becomes "yesterday 14:32" after midnight.
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(60_000)
            value = System.currentTimeMillis()
        }
    }
    // The account behind the saved list is being checked: nothing to change yet.
    val waiting = session !is SessionState.SignedIn && session !is SessionState.SignedOut

    FolderSwitchRow(
        title = "Keep my settings in sync",
        detail = SETTINGS_SYNC_DESCRIPTION,
        checked = status.switchOn,
        enabled = session is SessionState.SignedIn && status.available,
        onChange = { on -> if (on) sync.enable() else sync.disable() },
    )
    val line = when {
        waiting -> WAITING_FOR_SERVER
        // Off with a text: turning it on was refused.
        !status.switchOn -> status.refusalText
        // Never before the last sync (the ticker is up to a minute behind).
        else -> settingsSyncStatusLine(status, appLabel, maxOf(now, status.lastSyncedMs))
    }
    if (line.isNotEmpty()) {
        val problem = !waiting && (!status.switchOn || status.state == FolderSyncState.Paused)
        FolderStatusLine(line, if (problem) colors.danger else colors.textSecondary)
    }
    if (status.switchOn && syncNowOffered(status.state, status.pause)) {
        Row(Modifier.padding(horizontal = 8.dp)) {
            TextButton(onClick = { sync.syncNow() }) { Text("Sync now") }
        }
    }
}
