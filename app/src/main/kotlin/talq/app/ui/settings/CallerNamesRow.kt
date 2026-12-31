package talq.app.ui.settings

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import talq.app.appContainer

/** The switch of [talq.app.call.CallerContact]; turning it on asks for access to the contacts. */
@Composable
internal fun CallerNamesRow() {
    val names = LocalContext.current.appContainer.callerContact
    val on by names.enabled.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(names.allowed()) }
    var refused by remember { mutableStateOf(false) }
    // The permission may have been given or taken back in the phone's settings.
    LifecycleResumeEffect(Unit) {
        allowed = names.allowed()
        onPauseOrDispose { }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        refused = !granted
        names.setEnabled(granted)
    }
    FolderSwitchRow(
        title = "Caller names on a watch or in the car",
        detail = if (refused) "Not allowed. Allow Contacts for this app in the phone's settings." else
            "For devices that show \"Unknown number\". Keeps one hidden contact with the caller's name while a call lasts.",
        checked = on && allowed,
    ) { turnOn ->
        when {
            !turnOn -> names.setEnabled(false)
            allowed -> names.setEnabled(true)
            else -> ask.launch(Manifest.permission.WRITE_CONTACTS)
        }
    }
}
