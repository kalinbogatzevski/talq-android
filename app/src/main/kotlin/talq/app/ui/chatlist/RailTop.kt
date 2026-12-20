package talq.app.ui.chatlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import talq.app.status.OwnStatusUi
import talq.app.theme.TalqTheme
import talq.app.ui.call.CallInProgressBar
import talq.app.ui.common.StatusAvatar
import talq.core.model.RoomFilter
import talq.core.repo.TalkSession

/**
 * What stands above the conversation list while it is a strip of icons: the button that brings the whole list back and
 * the own picture with its status; a mark when the list is filtered, or [waiting] for the network or the server. As tall
 * as the header of the whole list (profile bar and search), so the pictures under it stay in their places.
 */
@Composable
internal fun RailTop(
    session: TalkSession,
    status: OwnStatusUi,
    onSetStatus: (() -> Unit)?,
    onExpand: () -> Unit,
    filter: RoomFilter,
    waiting: String?,
) {
    val colors = TalqTheme.colors
    Column(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.height(64.dp), contentAlignment = Alignment.Center) {
            IconButton(onClick = onExpand) { Icon(Icons.Filled.Menu, contentDescription = "Show the whole list") }
        }
        Box(
            Modifier.padding(bottom = 4.dp).size(48.dp).clip(CircleShape).then(
                if (onSetStatus == null) Modifier
                else Modifier.clickable(role = Role.Button, onClickLabel = "Set your status or picture", onClick = onSetStatus),
            ),
            contentAlignment = Alignment.Center,
        ) {
            StatusAvatar(
                url = session.client.userAvatarUrl(session.user.userId, 128, !colors.isLight),
                authorization = session.client.authorizationHeader,
                name = session.user.displayName.ifEmpty { session.user.userId },
                ring = MaterialTheme.colorScheme.background,
                size = 36.dp,
                presence = if (status.available && status.loaded) status.status.status else "",
                everyState = true,
            )
        }
        if (filter != RoomFilter.All) {
            IconButton(onClick = onExpand) {
                Icon(
                    Icons.Filled.FilterList, contentDescription = "Only some conversations are shown",
                    tint = colors.accentText, modifier = Modifier.size(20.dp),
                )
            }
        }
        CallInProgressBar(iconOnly = true)
        if (waiting != null) {
            Icon(
                Icons.Filled.CloudOff, contentDescription = waiting, tint = colors.amber,
                modifier = Modifier.padding(vertical = 8.dp).size(20.dp),
            )
        }
    }
}
