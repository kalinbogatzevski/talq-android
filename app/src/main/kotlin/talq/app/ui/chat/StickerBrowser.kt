package talq.app.ui.chat

import android.view.ViewGroup
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import talq.app.stickers.StickerStore
import talq.app.theme.TalqTheme
import talq.app.theme.ZoomedDialog
import talq.app.ui.chatlist.ChatSearchField
import talq.core.model.StickerKey

/** How to send, add and make stickers. */
private const val GUIDE = "https://github.com/kalinbogatzevski/talq-stickers#stickers-in-talq-a-short-guide"

/** As far as a search looks into sets that are not here yet. */
private const val SEARCH_BRINGS = 12

/** One sticker, large, with its name and Send. */
@Composable
internal fun StickerLarge(store: StickerStore, key: StickerKey, onSend: () -> Unit, onDismiss: () -> Unit) {
    val colors = TalqTheme.colors
    val sets by store.sets.collectAsStateWithLifecycle()
    ZoomedDialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.clip(RoundedCornerShape(24.dp)).background(colors.bgSurface).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AsyncImage(
                store.picture(key, sets),
                contentDescription = null,
                // Smaller on a phone held sideways: the buttons under it always have their place.
                modifier = Modifier.weight(1f, fill = false).sizeIn(maxWidth = 270.dp, maxHeight = 270.dp).aspectRatio(1f),
            )
            Text(
                store.find(key, sets)?.name.orEmpty(),
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary,
                modifier = Modifier.padding(top = 10.dp, bottom = 12.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(onClick = onDismiss) { Text("Close") }
                Button(onClick = onSend) { Text("Send") }
            }
        }
    }
}

/** A line of the list of sets. */
private class SetLine(val id: String, val name: String, val picture: String?, val count: Int)

/**
 * All stickers, as TalQ for desktop's `StickerBrowser`: the sets (one's own, the server's, the public collection), every
 * sticker of the chosen one also before it is added, a search over them, and a large look before sending. Both side by
 * side in a wide window, else the list first.
 */
@Composable
fun StickerBrowser(store: StickerStore, onPick: (StickerKey) -> Unit, onDismiss: () -> Unit) {
    val colors = TalqTheme.colors
    val sets by store.sets.collectAsStateWithLifecycle()
    val added by store.added.collectAsStateWithLifecycle()
    val collection by store.collection.collectAsStateWithLifecycle()
    val bringing by store.bringing.collectAsStateWithLifecycle()
    val offers = (collection as? StickerStore.Collection.Here)?.offers.orEmpty()
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var large by remember { mutableStateOf<StickerKey?>(null) }
    LaunchedEffect(Unit) {
        store.refreshIfDue()
        store.askCollection()
    }
    val searching = search.isNotBlank()
    LaunchedEffect(searching, offers) {
        if (searching && offers.size <= SEARCH_BRINGS) offers.forEach { store.bring(it.id) }
    }
    LaunchedEffect(chosen, offers) { chosen?.let(store::bring) }

    fun line(held: StickerStore.Held) =
        SetLine(held.set.id, held.set.name, held.base + held.set.stickers.first().id + ".png", held.set.stickers.size)

    ZoomedDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // The whole screen, with bar icons that read on the theme's ground.
        val view = LocalView.current
        val ground = colors.bgPrimary
        val light = ground.luminance() > 0.5f
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            window.setDimAmount(0f)
            // Behind the bars too: a dialog's window leaves them black unless it says it paints them.
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
            window.setBackgroundDrawable(ground.toArgb().toDrawable())
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(colors.bgPrimary).safeDrawingPadding()) {
            val wide = maxWidth >= 680.dp
            val current = chosen ?: if (wide) sets.firstOrNull()?.set?.id else null
            val inSet = !wide && (chosen != null || searching)
            BackHandler(enabled = searching || (!wide && chosen != null)) {
                if (searching) search = "" else chosen = null
            }

            @Composable
            fun list(modifier: Modifier) {
                LazyColumn(modifier, contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    fun group(name: String, lines: List<SetLine>, empty: String? = null) {
                        if (lines.isEmpty() && empty == null) return
                        item(key = "group $name") {
                            Text(
                                name,
                                style = MaterialTheme.typography.labelLarge,
                                color = colors.textSecondary,
                                modifier = Modifier.padding(start = 10.dp, top = 12.dp, bottom = 4.dp),
                            )
                            if (lines.isEmpty()) {
                                Text(empty.orEmpty(), color = colors.textSecondary, modifier = Modifier.padding(start = 10.dp))
                            }
                        }
                        for (l in lines) item(key = l.id) {
                            val on = !searching && l.id == current
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(if (on) colors.accentSoft else Color.Transparent)
                                    .selectable(selected = on, role = Role.Tab) { search = ""; chosen = l.id }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                AsyncImage(l.picture, contentDescription = null, modifier = Modifier.size(44.dp))
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    l.name,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(l.count.toString(), style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
                            }
                        }
                    }
                    group("Yours", sets.filter { it.own || (it.fromCollection && it.set.id in added) }.map(::line))
                    group("From your server", sets.filter { !it.own && !it.fromCollection }.map(::line))
                    group(
                        "More sets",
                        offers.filter { o -> o.id !in added || sets.none { it.set.id == o.id } }
                            .map { o -> SetLine(o.id, o.name, o.show.firstOrNull()?.let { store.offerPicture(o, it) }, o.count) },
                        empty = when (collection) {
                            StickerStore.Collection.Failed -> "Can't be reached right now."
                            is StickerStore.Collection.Here -> "You have them all."
                            else -> "Loading…"
                        },
                    )
                    item(key = "own") {
                        val browser = LocalUriHandler.current
                        OutlinedButton(onClick = { browser.openUri(GUIDE) }, modifier = Modifier.padding(start = 10.dp, top = 18.dp)) {
                            Text("Make your own stickers")
                        }
                    }
                }
            }

            @Composable
            fun stickers(modifier: Modifier) {
                val held = sets.firstOrNull { it.set.id == current }
                val offer = offers.firstOrNull { it.id == current }
                val word = search.trim()
                val keys = if (searching) sets.flatMap { s ->
                    s.set.stickers.filter {
                        it.name.contains(word, ignoreCase = true) || s.set.name.contains(word, ignoreCase = true) ||
                            it.id.contains(word, ignoreCase = true) || it.emoji == word
                    }.map { StickerKey(s.set.id, it.id) }
                } else held?.set?.stickers?.map { StickerKey(held.set.id, it.id) }.orEmpty()
                LazyVerticalGrid(
                    GridCells.Adaptive(104.dp),
                    modifier,
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 16.dp),
                ) {
                    item(key = "head", span = { GridItemSpan(maxLineSpan) }) {
                        Row(Modifier.padding(horizontal = 6.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                val author = held?.set?.author ?: offer?.author.orEmpty()
                                val count = if (searching) keys.size else held?.set?.stickers?.size ?: offer?.count ?: 0
                                Text(
                                    if (searching) "Search" else held?.set?.name ?: offer?.name.orEmpty(),
                                    style = MaterialTheme.typography.titleLarge,
                                    color = colors.textPrimary,
                                )
                                Text(
                                    (if (count == 1) "1 sticker" else "$count stickers") +
                                        if (searching || author.isBlank()) "" else " by $author",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.textSecondary,
                                )
                            }
                            val id = current
                            if (!searching && id != null && (offer != null || held?.fromCollection == true)) {
                                // Added, but its pictures could not be fetched: "Add" tries again.
                                if (id !in added || (held == null && id !in bringing)) Button(onClick = { store.add(id) }) { Text("Add") }
                                else OutlinedButton(onClick = { store.remove(id) }, enabled = held != null) {
                                    Text(if (held != null) "Remove" else "Adding…")
                                }
                            }
                        }
                    }
                    if (keys.isEmpty()) item(key = "note", span = { GridItemSpan(maxLineSpan) }) {
                        Text(
                            when {
                                searching -> "No sticker matches \"$word\"."
                                current in bringing -> "Loading…"
                                else -> "These stickers can't be reached right now."
                            },
                            color = colors.textSecondary,
                            modifier = Modifier.padding(6.dp),
                        )
                    }
                    items(keys, key = { it.toString() }) { key ->
                        AsyncImage(
                            store.picture(key, sets),
                            contentDescription = store.find(key, sets)?.name.orEmpty(),
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable(role = Role.Button) { large = key }
                                .padding(6.dp),
                        )
                    }
                }
            }

            Column(Modifier.fillMaxSize()) {
                Row(Modifier.padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = {
                        when {
                            inSet && searching -> search = ""
                            inSet -> chosen = null
                            else -> onDismiss()
                        }
                    }) {
                        Icon(
                            if (inSet) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.Close,
                            contentDescription = if (inSet) "Back" else "Close",
                            tint = colors.textPrimary,
                        )
                    }
                    ChatSearchField(search, { search = it }, Modifier.weight(1f).padding(end = 10.dp), placeholder = "Search stickers")
                }
                when {
                    wide -> Row(Modifier.fillMaxSize()) {
                        list(Modifier.width(290.dp).fillMaxHeight())
                        stickers(Modifier.weight(1f).fillMaxHeight())
                    }
                    inSet -> stickers(Modifier.fillMaxSize())
                    else -> list(Modifier.fillMaxSize())
                }
            }
        }
        large?.let { key -> StickerLarge(store, key, onSend = { large = null; onPick(key) }, onDismiss = { large = null }) }
    }
}
