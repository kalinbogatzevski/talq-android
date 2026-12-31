package talq.app.ui.status

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import talq.app.appContainer
import talq.app.data.Accounts
import talq.app.theme.TalqTheme
import talq.app.ui.common.Avatar

/**
 * The accounts of this phone: a tap on another one brings it on the screen, the last row adds one. All stay signed in.
 * [onLeft]: the account on the screen is about to give way (the sheet closes).
 */
@Composable
fun AccountRows(onLeft: () -> Unit = {}) {
    val context = LocalContext.current
    val container = context.appContainer
    val colors = TalqTheme.colors
    val accounts by container.accounts.all.collectAsStateWithLifecycle()
    val here by container.slot.collectAsStateWithLifecycle()

    fun tried(why: String?) {
        if (why == null) onLeft() else Toast.makeText(context, why, Toast.LENGTH_SHORT).show()
    }

    Column(Modifier.fillMaxWidth()) {
        if (accounts.size > 1) for (account in accounts) {
            val shown = account.slot == here
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !shown, role = Role.Button, onClickLabel = "Change to this account") {
                        tried(container.changeTo(account.slot).also { why -> if (why == null) container.accounts.setTogether(false) })
                    }
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Its picture would need its own sign-in: the letter says enough.
                Avatar(url = "", authorization = "", name = account.shownName, size = 36.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(account.shownName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(account.host, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (shown) Icon(Icons.Filled.Check, contentDescription = "On the screen", tint = colors.accentText, modifier = Modifier.size(20.dp))
            }
        }
        if (accounts.size < Accounts.MOST) Row(
            Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { tried(container.addAccount()) }
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) { Icon(Icons.Filled.Add, contentDescription = null, tint = colors.textSecondary) }
            Spacer(Modifier.width(12.dp))
            Text("Add an account", style = MaterialTheme.typography.bodyLarge)
        }
    }
}
