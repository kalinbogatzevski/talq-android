package talq.app.ui.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import talq.app.BuildConfig
import talq.app.appContainer
import talq.app.diag.Check
import talq.app.diag.DiagAction
import talq.app.diag.DiagReport
import talq.app.diag.Diagnostics
import talq.app.diag.Health
import talq.app.net.EntryOverrideStore
import talq.app.push.NotificationGate
import talq.app.theme.TalqTheme
import talq.core.net.EntryOverrideInput
import talq.core.net.readEntryOverride
import talq.core.repo.TalkSession

/** Holds one run of the checks across rotations; a new run replaces the old one. */
class DiagnosticsViewModel(private val diagnostics: Diagnostics) : ViewModel() {
    var checks by mutableStateOf<List<Check>>(emptyList())
        private set
    var running by mutableStateOf(false)
        private set
    private var job: Job? = null

    fun run(session: TalkSession?) {
        job?.cancel()
        running = true
        job = viewModelScope.launch {
            try {
                diagnostics.run(session) { list -> checks = list }
            } finally {
                running = false
            }
        }
    }
}

/**
 * Settings > Diagnostics: what the app can and cannot reach (server, push, call signaling, each
 * STUN/TURN address), with the system pages that fix a red line, and a report to share with
 * whoever supports the app. The checks run when the screen opens and on Run again, never in the
 * background.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(
    session: TalkSession?,
    onBack: () -> Unit,
    /** The signed-in account's server, also before it answered (debug builds: the test override is kept for it). */
    accountServer: String? = session?.client?.serverUrl,
) {
    val context = LocalContext.current
    val colors = TalqTheme.colors
    val vm: DiagnosticsViewModel = viewModel { DiagnosticsViewModel(Diagnostics(context.applicationContext, context.appContainer)) }
    val scope = rememberCoroutineScope()
    var sharing by remember { mutableStateOf(false) }
    LaunchedEffect(vm) { if (vm.checks.isEmpty()) vm.run(session) }
    // "Send debug log": only for an account of an organisation that names a log receiver; nothing otherwise.
    val debugLog = context.appContainer.debugLog
    val organisation by context.appContainer.organisation.state.collectAsStateWithLifecycle()
    val logLine by debugLog.line.collectAsStateWithLifecycle()
    val logSession = session?.takeIf { debugLog.offered(it, organisation) }
    val ownLine = logSession?.let { s -> logLine?.takeIf { it.account == NotificationGate.accountKey(s) } }
    // The user's own words on why: they go with the file, so the receivers know what to look for.
    var logNote by rememberSaveable { mutableStateOf("") }
    // Cleared once a send with it went through; a failed one keeps it for the retry.
    LaunchedEffect(ownLine) { if (ownLine != null && !ownLine.sending && !ownLine.failed) logNote = "" }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Diagnostics", style = MaterialTheme.typography.titleLarge) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
                },
                actions = {
                    TextButton(onClick = { vm.run(session) }, enabled = !vm.running) { Text(if (vm.running) "Checking…" else "Run again") }
                },
            )
        },
    ) { padding ->
        // The checks arrive one by one ABOVE the report buttons, and a keyed list keeps its first visible row (the
        // buttons, at first the only row) on screen, so it opened scrolled down. Until the person scrolls, stay at the top.
        val listState = rememberLazyListState()
        var followTop by rememberSaveable { mutableStateOf(true) }
        LaunchedEffect(listState) {
            snapshotFlow { listState.isScrollInProgress }.collect { if (it) followTop = false }
        }
        val rows = vm.checks.size
        SideEffect { if (followTop && rows > 0) listState.requestScrollToItem(0) }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 24.dp),
        ) {
            var group = ""
            for (check in vm.checks) {
                if (check.group != group) {
                    group = check.group
                    val label = group
                    item(key = "g-$label") {
                        Text(
                            label.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp, bottom = 4.dp),
                        )
                    }
                }
                item(key = "c-${check.group}-${check.title}") { CheckRow(check) { openFix(context, it) } }
            }
            item(key = "share") {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 20.dp)) {
                    Text(
                        "Everything above plus the recent log, without passwords.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                    )
                    Spacer(Modifier.height(12.dp))
                    if (logSession != null) {
                        OutlinedTextField(
                            value = logNote, onValueChange = { logNote = it.take(2000) },
                            enabled = ownLine?.sending != true,
                            label = { Text("What went wrong? (optional)") },
                            supportingText = { Text("Sent with the debug log") },
                            minLines = 2, maxLines = 5,
                            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                        )
                    }
                    // The report and the debug log side by side, each with its glyph; they wrap on a narrow screen.
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Button(
                            enabled = !sharing,
                            onClick = {
                                sharing = true
                                scope.launch {
                                    try {
                                        DiagReport.share(context, DiagReport.text(vm.checks, DiagReport.recentLog(), context.appContainer.calls.timeline.calls()))
                                    } finally {
                                        sharing = false
                                    }
                                }
                            },
                        ) { GlyphLabel(Icons.Outlined.Share, "Share report") }
                        if (logSession != null) {
                            FilledTonalButton(
                                enabled = ownLine?.sending != true,
                                onClick = { debugLog.send(logSession, vm.checks, logNote) },
                            ) { GlyphLabel(Icons.AutoMirrored.Filled.Send, "Send debug log") }
                        }
                    }
                    if (logSession != null) {
                        // Always there, so TalkBack reads each new outcome; empty until there is one.
                        Text(
                            ownLine?.text.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ownLine?.failed == true) colors.danger else colors.textSecondary,
                            maxLines = 2,
                            modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
            // Debug builds only (spec 5.14): never in what a release build shows.
            if (BuildConfig.DEBUG) item(key = "entry-override") { EntryOverrideEditor(accountServer) }
        }
    }
}

/** A button's content: Material's glyph size and gap before the label. */
@Composable
private fun GlyphLabel(icon: ImageVector, label: String) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
    Text(label)
}

/**
 * Debug builds only (spec 5.14): the test override of the ways in to the server, to try a door before the organisation's
 * signed brand file lists it. Two values, by TalQ for desktop's rules (talq.core.net.EntryOverride): the ways in (used in
 * place of the organisation's) and an optional pin (the one used, the automatic choice off). Kept for [accountServer]
 * only and used from the next start of the app (see EntryOverrideStore). Saving writes no log line: desktop has no such
 * step, and an `[ENTRY] override` line means a use. Each start with it writes desktop's lines.
 */
@Composable
private fun EntryOverrideEditor(accountServer: String?) {
    val context = LocalContext.current
    val colors = TalqTheme.colors
    val saved = remember { EntryOverrideStore.load(context) }
    // Only an override made for the account on screen is in use for it (rule 26).
    val inUse = context.appContainer.entries.testOverride?.takeIf { o -> accountServer != null && o.isFor(accountServer) }
    var entries by rememberSaveable { mutableStateOf(saved?.entries?.joinToString("\n").orEmpty()) }
    var pin by rememberSaveable { mutableStateOf(saved?.pin.orEmpty()) }
    var note by rememberSaveable { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("TEST OVERRIDE (DEBUG BUILD)", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
        Text(
            "In use now: " + (inUse?.let { o ->
                (o.entries.ifEmpty { listOf("the server alone") }).joinToString(", ") +
                    (o.pin?.let { ", pinned to $it" } ?: "")
            } ?: "none"),
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
        )
        OutlinedTextField(
            value = entries,
            onValueChange = {
                entries = it
                note = null
            },
            label = { Text("Ways in, one per line") },
            placeholder = { Text("https://door.example.org") },
            minLines = 2,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = pin,
            onValueChange = {
                pin = it
                note = null
            },
            label = { Text("Pin (optional): the server or a way in") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        Row {
            TextButton(
                enabled = accountServer != null,
                onClick = {
                    if (accountServer != null) {
                        when (val input = readEntryOverride(accountServer, entries, pin)) {
                            is EntryOverrideInput.Refused -> note = input.reason
                            is EntryOverrideInput.Ok -> {
                                val override = input.override
                                EntryOverrideStore.save(context, override)
                                note = when {
                                    override == null -> "Cleared. Next start."
                                    // Whether the list holds the pin is known only at start (the organisation's ways in count too).
                                    override?.pin != null -> "Saved. Next start."
                                    else -> "Saved. Next start."
                                }
                            }
                        }
                    }
                },
            ) { Text("Save") }
            TextButton(
                onClick = {
                    EntryOverrideStore.save(context, null)
                    entries = ""
                    pin = ""
                    note = "Cleared. Next start."
                },
            ) { Text("Clear") }
        }
        if (accountServer == null) {
            Text("Sign in first.", style = MaterialTheme.typography.bodySmall, color = colors.amber)
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.amber) }
    }
}

@Composable
private fun CheckRow(check: Check, onFix: (DiagAction) -> Unit) {
    val colors = TalqTheme.colors
    val disc: Color = when (check.health) {
        Health.Good -> colors.online
        Health.Warn -> colors.amber
        Health.Bad -> colors.danger
        Health.Info -> colors.accent
        Health.Running -> colors.textMuted
    }
    val word = when (check.health) {
        Health.Good -> "OK"
        Health.Warn -> "Warning"
        Health.Bad -> "Problem"
        Health.Info -> "Info"
        Health.Running -> "Checking"
    }
    val action = check.action
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (action != null) Modifier.clickable { onFix(action) } else Modifier)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.Top,
    ) {
        // A painted disc, a colour for every state (never a text bullet).
        Box(
            Modifier
                .padding(top = 6.dp)
                .size(10.dp)
                .clip(CircleShape)
                .background(disc)
                .semantics { contentDescription = word },
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(check.title, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
            Text(check.detail, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            if (action != null) {
                Text("Tap to open the system setting", style = MaterialTheme.typography.labelSmall, color = colors.accentText)
            }
        }
    }
}

private fun openFix(context: Context, action: DiagAction) {
    val intent = when (action) {
        DiagAction.Notifications -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        DiagAction.Battery -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        DiagAction.FullScreenCalls ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))
            } else {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            }
    }
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        // The app's details page is the last resort on phones without that page.
        runCatching {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
