package talq.app.ui.settings

import talq.app.ui.common.StatusDisc
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.heading
import androidx.compose.material3.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import talq.app.theme.TalqTheme
import talq.app.ui.chatlist.ChatSearchField
import talq.app.ui.chatlist.searchFold

/**
 * One page of Settings. [summary] is its line on the start page (what it holds, or how it stands); [words] are what
 * the search on the start page finds it by besides its title and summary. [attention]: its summary is a problem.
 */
internal class SettingsPage(
    val key: String,
    val title: String,
    val icon: ImageVector,
    val summary: String,
    val words: String = "",
    val attention: Boolean = false,
    val content: @Composable ColumnScope.() -> Unit,
)

/** A wide window shows the start page and the page side by side, as TalQ for desktop's Settings window. */
private val SideBySide = 720.dp

/**
 * Settings as a start page with a search and a row for each page, a tap opening it. [startAt] opens one at once (a
 * notice's Fix). Back on a page goes to the start page, Back there leaves ([onBack]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsPages(pages: List<SettingsPage>, subtitle: String, startAt: String?, onBack: () -> Unit) {
    var openKey by rememberSaveable { mutableStateOf(startAt) }
    var query by rememberSaveable { mutableStateOf("") }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= SideBySide
        val open = pages.firstOrNull { it.key == openKey } ?: pages.firstOrNull().takeIf { wide }
        BackHandler(enabled = !wide && open != null) { openKey = null }
        if (wide) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.width(340.dp).fillMaxHeight()) {
                    StartPage(pages, open?.key, subtitle, query, { query = it }, onBack) { openKey = it }
                }
                VerticalDivider(color = TalqTheme.colors.divider)
                Box(Modifier.weight(1f).fillMaxHeight()) { if (open != null) PageScreen(open, onBack = null) }
            }
        } else if (open == null) {
            StartPage(pages, null, subtitle, query, { query = it }, onBack) { openKey = it }
        } else {
            PageScreen(open, onBack = { openKey = null })
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StartPage(
    pages: List<SettingsPage>,
    openKey: String?,
    subtitle: String,
    query: String,
    onQuery: (String) -> Unit,
    onBack: () -> Unit,
    onOpen: (String) -> Unit,
) {
    val colors = TalqTheme.colors
    val needle = remember(query) { searchFold(query.trim()) }
    val shown = if (needle.isEmpty()) pages else pages.filter { searchFold("${it.title} ${it.summary} ${it.words}").contains(needle) }
    Scaffold(
        topBar = {
            TopAppBar(
                // The version is what a tester reads out first: under the title.
                title = {
                    Column {
                        Text("Settings", style = MaterialTheme.typography.titleLarge)
                        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary, maxLines = 1)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())) {
            ChatSearchField(query = query, onQueryChange = onQuery, placeholder = "Search settings", modifier = Modifier.padding(horizontal = 16.dp).padding(bottom = 8.dp))
            for (page in shown) {
                val on = page.key == openKey
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (on) colors.accentSoft else MaterialTheme.colorScheme.background)
                        .then(if (on) Modifier.semantics { stateDescription = "Open" } else Modifier)
                        .clickable(role = Role.Button) { onOpen(page.key) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // The icon bare, as everywhere in the app: no disc around it.
                    Icon(page.icon, contentDescription = null, tint = if (on) colors.accentSoftInk else colors.textSecondary, modifier = Modifier.size(24.dp))
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(page.title, style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            // A problem: the red disc says so, on the open row's soft ground too (red words are too
                            // faint there).
                            if (page.attention) {
                                StatusDisc(colors.danger)
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(
                                page.summary, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                color = if (page.attention && !on) colors.danger else if (page.attention) colors.textPrimary else colors.textSecondary,
                            )
                        }
                    }
                    if (!on) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = colors.textMuted)
                }
            }
            if (shown.isEmpty()) {
                Text(
                    "No setting matches \"${query.trim()}\".", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp).semantics { liveRegion = LiveRegionMode.Polite },
                )
                TextButton(onClick = { onQuery("") }, modifier = Modifier.padding(start = 4.dp)) { Text("Clear search") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PageScreen(page: SettingsPage, onBack: (() -> Unit)?) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(page.title, style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    if (onBack != null) IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to Settings") }
                },
            )
        },
    ) { padding ->
        // A page of its own: it starts at its top.
        key(page.key) {
            // Text buttons in the accent's text colour: the accent itself is too faint as words on Paper.
            MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = TalqTheme.colors.accentText)) {
                Column(Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
                    page.content(this)
                }
            }
        }
    }
}

/** A group's name inside a page. */
@Composable
internal fun SubLabel(text: String) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = TalqTheme.colors.textMuted,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 4.dp).semantics { heading() },
    )
}
