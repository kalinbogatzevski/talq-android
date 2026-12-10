package talq.app.ui.message

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import talq.app.appContainer
import talq.app.data.TranscriptLanguagePick
import talq.app.theme.TalqTheme
import talq.core.model.SpeechLanguage
import talq.core.model.TranscriptKey
import talq.core.repo.TalkSession

/**
 * "Transcribe again"'s choice of language: Automatic, up to two languages picked before (most recent first), then
 * "Other languages…" (the server's whole list, searchable). The conversation's current choice has the check. A pick
 * is remembered for the conversation and transcribes again in that language at once. [languages]: the server's
 * (never empty here; with none the button transcribes again directly).
 */
@Composable
internal fun TranscriptLanguageMenu(
    open: Boolean,
    session: TalkSession,
    account: String,
    key: TranscriptKey,
    fileId: Long,
    languages: List<SpeechLanguage>,
    onDismiss: () -> Unit,
) {
    val store = LocalContext.current.appContainer.transcriptLanguages
    DropdownMenu(expanded = open, onDismissRequest = onDismiss) {
        val names = languages.associate { it.value to it.name }
        // A choice the server no longer lists is sent as Automatic, so it shows as that.
        val current = store.chosen(account, key.token)?.takeIf { it in names }
        val pick = { language: String? ->
            onDismiss()
            store.choose(account, key.token, language)
            session.transcripts.transcribeAgain(key, fileId, language)
        }
        LanguageMenuChoice("Automatic", picked = current == null) { pick(null) }
        for (value in (listOfNotNull(current) + store.recent(account)).distinct().filter { it in names }.take(2)) {
            LanguageMenuChoice(names.getValue(value), picked = value == current) { pick(value) }
        }
        DropdownMenuItem(
            text = { Text("Other languages…") },
            leadingIcon = { Box(Modifier.size(24.dp)) },
            onClick = {
                onDismiss()
                store.picking.value = TranscriptLanguagePick(session, account, key, fileId)
            },
        )
    }
}

/** One of several, a check on the one [picked]. */
@Composable
private fun LanguageMenuChoice(label: String, picked: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        leadingIcon = {
            Box(Modifier.size(24.dp)) {
                if (picked) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = TalqTheme.colors.accentText)
            }
        },
        onClick = onClick,
    )
}

/**
 * The searchable list of every language the server offers for a transcription, opened by "Other languages…". Put
 * once over the app's screens (not inside a chat row, which the keyboard of its search field could push off the
 * screen and so close it). A pick is remembered for the conversation and transcribes that message again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TranscriptLanguageSheetHost() {
    val store = LocalContext.current.appContainer.transcriptLanguages
    val asked by store.picking.collectAsStateWithLifecycle()
    val pick = asked ?: return
    val colors = TalqTheme.colors
    val languages by pick.session.transcripts.languages.collectAsStateWithLifecycle()
    var query by remember(pick) { mutableStateOf("") }
    val needle = query.trim()
    val current = store.chosen(pick.account, pick.key.token)
    val shown = languages.filter { needle.isEmpty() || it.name.contains(needle, ignoreCase = true) || it.value.equals(needle, ignoreCase = true) }
    val close = { store.picking.value = null }
    ModalBottomSheet(onDismissRequest = close) {
        Column(Modifier.fillMaxWidth().fillMaxHeight()) {
            Text(
                "Transcription language", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary,
                modifier = Modifier.padding(horizontal = 20.dp).padding(bottom = 8.dp),
            )
            OutlinedTextField(
                value = query,
                onValueChange = { query = it.replace('\n', ' ') },
                placeholder = { Text("Search languages") },
                leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 8.dp),
            )
            LazyColumn(Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.value }) { language ->
                    LanguageRow(language.name, picked = language.value == current) {
                        close()
                        store.choose(pick.account, pick.key.token, language.value)
                        pick.session.transcripts.transcribeAgain(pick.key, pick.fileId, language.value)
                    }
                }
                if (shown.isEmpty()) {
                    item(key = "none") {
                        Text(
                            if (languages.isEmpty()) "The server lists no languages." else "No language matches \"$needle\".",
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textSecondary,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LanguageRow(name: String, picked: Boolean, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp)
            .selectable(selected = picked, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(24.dp)) {
            if (picked) Icon(Icons.Filled.Check, contentDescription = null, tint = colors.accentText)
        }
        Spacer(Modifier.width(12.dp))
        Text(name, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary)
    }
}
