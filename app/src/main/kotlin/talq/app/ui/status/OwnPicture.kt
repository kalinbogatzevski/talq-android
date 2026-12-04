package talq.app.ui.status

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import talq.app.AppContainer
import talq.app.status.OwnPictureController
import talq.app.status.PictureWork
import talq.app.theme.TalqTheme
import talq.app.ui.common.Avatar
import talq.core.repo.TalkSession

/** Opens the system photo picker for a new own picture; [say] gets a line when there is none. */
fun interface OwnPicturePicker {
    fun pick(say: (String) -> Unit)
}

val LocalOwnPicturePicker = staticCompositionLocalOf<OwnPicturePicker> { error("no picture picker") }

/**
 * The photo picker of "Change picture", registered once, above every screen (like the attach pickers): the photo
 * picked goes straight to [OwnPictureController.change], also when the screen that asked is gone, or Android ended
 * the app behind the picker. The picker hands out the one photo picked only: no storage permission.
 */
@Composable
fun rememberOwnPicturePicker(container: AppContainer): OwnPicturePicker {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) container.ownPicture.change(uri)
    }
    return remember(launcher) {
        OwnPicturePicker { say ->
            try {
                launcher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            } catch (e: ActivityNotFoundException) {
                say("No photo picker on this device.")
            }
        }
    }
}

/** The own picture at [size]; while a change or removal runs, a ring turns over it. */
@Composable
fun OwnPictureAvatar(session: TalkSession, controller: OwnPictureController, size: Dp, modifier: Modifier = Modifier) {
    val ui by controller.ui.collectAsStateWithLifecycle()
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Avatar(
            url = session.client.userAvatarUrl(session.user.userId, 128, !TalqTheme.colors.isLight),
            authorization = session.client.authorizationHeader,
            name = session.user.displayName.ifEmpty { session.user.userId },
            size = size,
        )
        if (ui.work != null) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)))
            CircularProgressIndicator(Modifier.size(size * 0.5f), color = Color.White, strokeWidth = 2.dp)
        }
    }
}

/**
 * "Change picture" (the system photo picker) and "Remove picture" (after a short question; offered unless the
 * picture is known to be the server's own), the step that runs, and one line with the outcome: that it worked, or why
 * not (a server that does not allow it, no connection, a picture that could not be read). TalkBack reads that line
 * when it appears, as the work ends while the focus may still be on the photo picker. Both are off while one runs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OwnPictureActions(controller: OwnPictureController, modifier: Modifier = Modifier) {
    val colors = TalqTheme.colors
    val ui by controller.ui.collectAsStateWithLifecycle()
    val picker = LocalOwnPicturePicker.current
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(controller) {
        controller.watching(true)
        onDispose { controller.watching(false) }
    }
    if (!ui.available) {
        if (ui.refused) {
            Text(
                "This server doesn't allow changing your picture.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 2,
                modifier = modifier.padding(horizontal = 12.dp, vertical = 2.dp),
            )
        }
        return
    }
    val idle = ui.work == null
    Column(modifier) {
        // The second button goes under the first where both do not fit (a large font size).
        FlowRow {
            TextButton(onClick = { picker.pick(controller::say) }, enabled = idle) {
                Text(if (ui.work == PictureWork.Changing) "Changing…" else "Change picture")
            }
            if (ui.custom != false || ui.work == PictureWork.Removing) {
                TextButton(onClick = { confirmRemove = true }, enabled = idle) {
                    Text(if (ui.work == PictureWork.Removing) "Removing…" else "Remove picture")
                }
            }
        }
        val outcome = ui.error ?: when (ui.done) {
            PictureWork.Changing -> "Picture changed."
            PictureWork.Removing -> "Picture removed."
            null -> null
        }
        outcome?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = if (ui.error != null) colors.danger else colors.textSecondary,
                maxLines = 2,
                modifier = Modifier
                    .padding(horizontal = 12.dp, vertical = 2.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove your picture?") },
            text = { Text("Your account goes back to the server's default picture.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    controller.remove()
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}
