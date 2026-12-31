package talq.app.theme

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/*
 * The app's dialogs, sheets and menus, with "Interface size" applied.
 *
 * Each of these opens a window of its own, and a window starts its composition with the platform's density
 * again, so the zoom [TalqAppTheme] sets for a screen does not reach into it. These take the place of the
 * Material components of the same name, with the parts the app uses, and draw what is IN the window at the
 * screen's size ([InterfaceZoom]). The window's own frame (a dialog's padding and minimum width, a sheet's
 * handle and rounded corners, a menu's margins) stays at the phone's size. Use these, not the Material
 * ones, wherever a screen opens a window.
 */

/** [AlertDialog] with its buttons, title and text at the interface size. */
@Composable
fun ZoomedAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = { InterfaceZoom { confirmButton() } },
        dismissButton = dismissButton?.let { slot -> { InterfaceZoom { slot() } } },
        title = title?.let { slot -> { InterfaceZoom { slot() } } },
        text = text?.let { slot -> { InterfaceZoom { slot() } } },
    )
}

/** [ModalBottomSheet] with its content at the interface size. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ZoomedModalBottomSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    // Said here: the sheet's ground is also that of an error box on the dark themes, and Material then takes the red words of that.
    ModalBottomSheet(onDismissRequest = onDismissRequest, sheetState = sheetState, contentColor = MaterialTheme.colorScheme.onSurface) {
        val sheet = this
        InterfaceZoom { sheet.content() }
    }
}

/** [DropdownMenu] with its items at the interface size. */
@Composable
fun ZoomedDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest) {
        val menu = this
        InterfaceZoom { menu.content() }
    }
}

/** [Dialog] (the picture and video overlays) with its content at the interface size. */
@Composable
fun ZoomedDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        InterfaceZoom { content() }
    }
}
