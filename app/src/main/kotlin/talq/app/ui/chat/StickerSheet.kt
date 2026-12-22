package talq.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import talq.app.stickers.StickerStore
import talq.app.theme.TalqTheme
import talq.app.theme.ZoomedModalBottomSheet
import talq.core.model.StickerKey

/** The tab of the stickers used last (a set's id has two characters at least). */
private const val RECENT_TAB = ""

/**
 * The stickers: a tab per set, first the ones used last; a tap sends one ([onPick]) and closes, touch and hold shows it
 * large first. The + after the sets opens the browser ([onBrowse]).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StickerSheet(store: StickerStore, onPick: (StickerKey) -> Unit, onBrowse: () -> Unit, onDismiss: () -> Unit) {
    val colors = TalqTheme.colors
    val sets by store.sets.collectAsStateWithLifecycle()
    val added by store.added.collectAsStateWithLifecycle()
    val offered = remember(sets, added) { store.offered(sets, added) }
    val used by store.recent.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { store.refreshIfDue() }
    // As it was when the sheet opened: nothing moves under the finger.
    val recent = remember(sets) { used.filter { store.find(it, sets) != null } }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var large by remember { mutableStateOf<StickerKey?>(null) }
    // The set that was open may have been removed.
    val tab = picked?.takeIf { (it == RECENT_TAB && recent.isNotEmpty()) || offered.any { s -> s.set.id == it } }
        ?: if (recent.isNotEmpty()) RECENT_TAB else offered.firstOrNull()?.set?.id.orEmpty()
    val open = offered.firstOrNull { it.set.id == tab }
    val shown = open?.set?.stickers?.map { StickerKey(open.set.id, it.id) } ?: recent
    ZoomedModalBottomSheet(onDismissRequest = onDismiss) {
        // They wrap: every set and the + are in sight, nothing has to be scrolled sideways.
        FlowRow(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (recent.isNotEmpty()) {
                Tab("Recent", selected = tab == RECENT_TAB, onClick = { picked = RECENT_TAB }) {
                    Icon(Icons.Outlined.Schedule, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(26.dp))
                }
            }
            for (held in offered) {
                Tab(held.set.name, selected = tab == held.set.id, onClick = { picked = held.set.id }) {
                    AsyncImage(held.base + held.set.stickers.first().id + ".png", contentDescription = null, modifier = Modifier.size(38.dp))
                }
            }
            Tab("More stickers", selected = false, onClick = onBrowse) {
                Icon(Icons.Filled.Add, contentDescription = null, tint = colors.textPrimary, modifier = Modifier.size(28.dp))
            }
        }
        Text(
            open?.set?.name ?: "Recent",
            style = MaterialTheme.typography.titleSmall,
            color = colors.textPrimary,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 4.dp),
        )
        LazyVerticalGrid(
            columns = GridCells.Adaptive(84.dp),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
            modifier = Modifier.fillMaxWidth().height(340.dp),
        ) {
            items(shown, key = { it.toString() }) { key ->
                val name = store.find(key, sets)?.name.orEmpty()
                AsyncImage(
                    store.picture(key, sets),
                    contentDescription = name,
                    modifier = Modifier
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(12.dp))
                        .combinedClickable(
                            role = Role.Button,
                            onClickLabel = "Send",
                            onLongClickLabel = "Look at it large",
                            onLongClick = { large = key },
                            onClick = { onPick(key) },
                        )
                        .padding(5.dp),
                )
            }
        }
    }
    large?.let { key -> StickerLarge(store, key, onSend = { large = null; onPick(key) }, onDismiss = { large = null }) }
}

@Composable
private fun Tab(name: String, selected: Boolean, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) TalqTheme.colors.accentSoft else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** A square with a turned-up corner and a smile, as TalQ for desktop draws it. */
internal val StickerIcon: ImageVector by lazy {
    fun ImageVector.Builder.line(block: androidx.compose.ui.graphics.vector.PathBuilder.() -> Unit) = path(
        stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
        pathBuilder = block,
    )
    ImageVector.Builder("Sticker", 24.dp, 24.dp, 24f, 24f).apply {
        line {
            moveTo(13.5f, 20.5f); horizontalLineTo(8f); arcTo(4.5f, 4.5f, 0f, false, true, 3.5f, 16f); verticalLineTo(8f)
            arcTo(4.5f, 4.5f, 0f, false, true, 8f, 3.5f); horizontalLineTo(16f)
            arcTo(4.5f, 4.5f, 0f, false, true, 20.5f, 8f); verticalLineTo(13.5f); close()
        }
        line { moveTo(13.5f, 20.5f); verticalLineTo(17f); arcTo(3.5f, 3.5f, 0f, false, true, 17f, 13.5f); horizontalLineTo(20.5f) }
        line { moveTo(8.7f, 9f); verticalLineTo(9.6f) }
        line { moveTo(14.8f, 9f); verticalLineTo(9.6f) }
        line { moveTo(8f, 12.8f); curveTo(9f, 14.3f, 10.6f, 14.8f, 12.3f, 14.3f) }
    }.build()
}
