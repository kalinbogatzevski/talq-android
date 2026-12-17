package talq.app.ui.message

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import talq.app.theme.TalqTheme
import talq.app.ui.chat.sayAnywhere
import talq.core.model.GeoPoint

/** A shared location. No map is loaded for it: that would tell a map server where somebody is. A tap opens the map app. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LocationCard(name: String, at: GeoPoint, onLongPress: () -> Unit) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.accentSoft)
            .combinedClickable(onClickLabel = "Open the map", onClick = { openMap(context, name, at) }, onLongClick = onLongPress)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.LocationOn, contentDescription = "Location", tint = colors.accentSoftInk, modifier = Modifier.size(26.dp))
        Spacer(Modifier.width(10.dp))
        Column {
            Text(
                name.trim().ifEmpty { "Shared location" },
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                color = colors.accentSoftInk,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text("Tap to open the map", style = MaterialTheme.typography.labelMedium, color = colors.accentSoftInk)
        }
    }
}

/** The phone's map app with a pin there; without one, OpenStreetMap in the browser. */
private fun openMap(context: Context, name: String, at: GeoPoint) {
    val label = Uri.encode(name.trim().replace(Regex("[()]"), " ").take(80).ifBlank { "Shared location" })
    for (way in listOf("geo:0,0?q=${at.lat},${at.lon}($label)", at.mapUrl)) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(way)))
            return
        } catch (_: ActivityNotFoundException) {
            // The next one.
        }
    }
    sayAnywhere(context, "No app to show a map.")
}
