package talq.app.ui.status

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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

/**
 * The own picture at [size]; while a change or removal runs, a ring turns over it.
 *
 * With [editable], where the server allows it, the picture itself is the control (a small pencil says so): a tap opens
 * "Change picture" (the system photo picker) and "Remove picture" (after a short question; offered unless the picture
 * is known to be the server's own). Both act at once; [OwnPictureOutcome] says how it went. Two buttons of their own
 * took a whole row under the name.
 */
@Composable
fun OwnPictureAvatar(
    session: TalkSession,
    controller: OwnPictureController,
    size: Dp,
    modifier: Modifier = Modifier,
    editable: Boolean = false,
) {
    val ui by controller.ui.collectAsStateWithLifecycle()
    val picker = LocalOwnPicturePicker.current
    var menu by remember { mutableStateOf(false) }
    var confirmRemove by rememberSaveable { mutableStateOf(false) }
    if (editable) {
        DisposableEffect(controller) {
            controller.watching(true)
            onDispose { controller.watching(false) }
        }
    }
    val canEdit = editable && ui.available
    val idle = ui.work == null
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .then(
                if (canEdit) {
                    Modifier
                        .clickable(enabled = idle, onClickLabel = "Change or remove picture", role = Role.Button) { menu = true }
                        .semantics { contentDescription = "Your picture" }
                } else {
                    Modifier
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Avatar(
            url = session.client.userAvatarUrl(session.user.userId, 128, !TalqTheme.colors.isLight),
            authorization = session.client.authorizationHeader,
            name = session.user.displayName.ifEmpty { session.user.userId },
            size = size,
        )
        if (!idle) {
            Box(Modifier.fillMaxSize().clip(CircleShape).background(Color.Black.copy(alpha = 0.35f)))
            CircularProgressIndicator(Modifier.size(size * 0.5f), color = Color.White, strokeWidth = 2.dp)
        } else if (canEdit) {
            // The pencil: a strip along the bottom of the circle, so it never covers the face.
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(size * 0.3f)
                    .background(Color.Black.copy(alpha = 0.45f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.Edit, contentDescription = null, tint = Color.White, modifier = Modifier.size(size * 0.2f))
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Change picture") }, onClick = {
                menu = false
                picker.pick(controller::say)
            })
            if (ui.custom != false) {
                DropdownMenuItem(text = { Text("Remove picture") }, onClick = {
                    menu = false
                    confirmRemove = true
                })
            }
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

/**
 * One line, only when there is something to say: that a change or removal worked, or why not (a server that does not
 * allow it, no connection, a picture that could not be read); and on a server that refuses own pictures, that it does.
 * TalkBack reads it when it appears, as the work ends while the focus may still be on the photo picker.
 */
@Composable
fun OwnPictureOutcome(controller: OwnPictureController, modifier: Modifier = Modifier) {
    val colors = TalqTheme.colors
    val ui by controller.ui.collectAsStateWithLifecycle()
    val line = when {
        !ui.available -> if (ui.refused) "This server doesn't allow changing your picture." else null
        ui.error != null -> ui.error
        ui.work == PictureWork.Changing -> "Changing…"
        ui.work == PictureWork.Removing -> "Removing…"
        ui.done == PictureWork.Changing -> "Picture changed."
        ui.done == PictureWork.Removing -> "Picture removed."
        else -> null
    } ?: return
    Text(
        line,
        style = MaterialTheme.typography.bodySmall,
        color = if (ui.available && ui.error != null) colors.danger else colors.textSecondary,
        maxLines = 2,
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
