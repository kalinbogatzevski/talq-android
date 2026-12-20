package talq.app.ui.chatlist

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import talq.app.status.OwnStatusUi
import talq.app.theme.TalqTheme
import talq.app.ui.call.CallInProgressBar
import talq.core.model.RoomFilter
import talq.core.repo.TalkSession

/**
 * What stands above the conversation list while it is a strip of icons, in two rows as high as those above the topics
 * beside it: the button that opens the whole list, with its name, and the search; without the folders' strip the own
 * picture in place of the search. Then a mark when the list is filtered, or [waiting] for the network or the server.
 */
@Composable
internal fun RailTop(
    session: TalkSession,
    status: OwnStatusUi,
    onSetStatus: (() -> Unit)?,
    /** The folders' strip is before it, with the own picture. */
    strip: Boolean,
    onOpen: () -> Unit,
    onSearch: () -> Unit,
    filter: RoomFilter,
    waiting: String?,
    offline: Boolean,
    /** Notifications do not come: the whole list says why, and has the way to change it. */
    silent: Boolean,
) {
    val colors = TalqTheme.colors
    val onExpand = onOpen
    Column(
        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            Modifier.height(64.dp).fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Show the whole list", onClick = onOpen),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            Icon(Icons.Filled.Menu, contentDescription = null, tint = colors.textSecondary)
            Text("Chats", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
        }
        if (strip) {
            IconButton(onClick = onSearch, modifier = Modifier.padding(bottom = 4.dp)) {
                Icon(Icons.Filled.Search, contentDescription = "Search chats", tint = colors.textSecondary)
            }
        } else {
            Box(Modifier.padding(bottom = 4.dp)) { OwnPicture(session, status, onSetStatus, MaterialTheme.colorScheme.background) }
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
            Column(
                Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Show the whole list", onClick = onOpen)
                    .semantics { contentDescription = waiting }.padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Filled.CloudOff, contentDescription = null, tint = colors.amber, modifier = Modifier.size(20.dp))
                if (offline) Text("Offline", style = MaterialTheme.typography.labelSmall, color = colors.amber, modifier = Modifier.clearAndSetSemantics { })
            }
        } else if (silent) {
            IconButton(onClick = onOpen) {
                Icon(Icons.Filled.NotificationsOff, contentDescription = "Notifications are off. Show the whole list", tint = colors.amber, modifier = Modifier.size(20.dp))
            }
        }
    }
}
