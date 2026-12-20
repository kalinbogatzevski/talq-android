package talq.app.ui.chatlist

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import talq.app.theme.TalqTheme
import talq.app.ui.common.Avatar
import talq.app.ui.common.relativeTime
import talq.core.TalkError
import talq.core.model.MESSAGE_SEARCH_DEBOUNCE_MILLIS
import talq.core.model.MESSAGE_SEARCH_MIN_CHARS
import talq.core.model.MessageHit
import talq.core.model.MessageHits
import talq.core.repo.TalkSession

// Searching messages, as TalQ for desktop does it (MainWindow.cpp `runSearchQuery`): the server's search, asked
// MESSAGE_SEARCH_DEBOUNCE_MILLIS after the last key from MESSAGE_SEARCH_MIN_CHARS characters on. Used by the conversation
// list (a "Messages" section under the conversations) and by one conversation's own search (MessageSearchScreen.kt).
// Unlike the people search a failure is said: silence would read as "not found". Neither the text nor what was found is
// logged or kept.

/** What was searched and found, in the conversation [token] or in all (null). Main thread only. */
class MessageSearch(private val session: TalkSession, private val token: String?, private val scope: CoroutineScope) {
    /** The text the state below is about; empty when too short to search. */
    var term by mutableStateOf("")
        private set

    /** Null until the first page of [term] is here. */
    var found by mutableStateOf<MessageHits?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var error by mutableStateOf<TalkError?>(null)
        private set
    private var job: Job? = null

    fun search(text: String) {
        val next = text.trim().takeIf { it.length >= MESSAGE_SEARCH_MIN_CHARS }.orEmpty()
        if (next == term) return
        term = next
        found = null
        error = null
        load(wait = true)
    }

    fun more() {
        if (!loading && error == null && found?.ended == false) load()
    }

    fun retry() {
        if (!loading) load()
    }

    /** The next page of [term]; a newer text stops the one that is on its way. */
    private fun load(wait: Boolean = false) {
        job?.cancel()
        loading = term.isNotEmpty()
        error = null
        if (!loading) return
        val asked = term
        job = scope.launch {
            if (wait) delay(MESSAGE_SEARCH_DEBOUNCE_MILLIS)
            try {
                val before = found
                val page = session.client.searchMessages(asked, token, before?.cursor)
                // The user's own debug log conversation is hidden everywhere.
                val shown = page.copy(hits = page.hits.filterNot { session.rooms.hides(it.token) })
                found = before?.plus(shown) ?: shown
                loading = false
            } catch (e: TalkError) {
                error = e
                loading = false
            }
        }
    }
}

/** The conversation list's search in all conversations. */
internal class ListSearchModel(session: TalkSession) : ViewModel() {
    val search = MessageSearch(session, token = null, viewModelScope)
}

/** The "Messages" section's header in the list: a hairline, then the eyebrow label the other sections use. */
@Composable
internal fun MessagesHeader() {
    val colors = TalqTheme.colors
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = colors.divider)
        Text(
            text = "Messages".uppercase(),
            style = MaterialTheme.typography.labelMedium,
            letterSpacing = 0.6.sp,
            color = colors.textSecondary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        )
    }
}

/** What comes after the hits: the search running, why it failed, that there is nothing, or [more] for the next page. */
@Composable
internal fun MessageSearchEnd(search: MessageSearch, more: Boolean) {
    val colors = TalqTheme.colors
    val found = search.found
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        when {
            search.loading -> CircularProgressIndicator(Modifier.padding(8.dp).size(22.dp), strokeWidth = 2.dp)
            search.error != null -> TextButton(onClick = search::retry) { Text("Couldn't search messages. Try again", color = TalqTheme.colors.accentText) }
            found == null -> Unit
            found.hits.isEmpty() && found.ended -> Text("No messages match", style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary)
            more && !found.ended -> TextButton(onClick = search::more) { Text("More messages", color = TalqTheme.colors.accentText) }
        }
    }
}

/** A found message: who wrote it, the words around the match (in bold where they show it), when. [topic]: its topic's name. */
@Composable
internal fun MessageHitRow(session: TalkSession, hit: MessageHit, term: String, topic: String? = null, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    val text = remember(hit.snippet, term) {
        val line = hit.snippet.replace('\n', ' ')
        val at = if (term.isEmpty()) -1 else line.indexOf(term, ignoreCase = true)
        buildAnnotatedString {
            append(line)
            if (at >= 0) addStyle(SpanStyle(color = colors.accentText, fontWeight = FontWeight.SemiBold), at, at + term.length)
        }
    }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "Show in the chat", onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Avatar(session.client.actorAvatarUrl(hit.actorType, hit.actorId, 128), session.client.authorizationHeader, hit.title, size = 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    hit.title.ifBlank { "Guest" },
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(relativeTime(LocalContext.current, hit.timestamp), style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
            }
            if (!topic.isNullOrBlank()) {
                Text(topic, style = MaterialTheme.typography.labelSmall, color = colors.accentText, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.textSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}
