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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import talq.app.theme.TalqTheme
import talq.core.TalkError
import talq.core.model.PEOPLE_SEARCH_DEBOUNCE_MILLIS
import talq.core.model.PEOPLE_SEARCH_MIN_CHARS
import talq.core.model.PersonMatch
import talq.core.model.Room
import talq.core.repo.TalkSession

// People in the conversation search, as TalQ for desktop's "Start a new chat" section
// (MainWindow.cpp `runPeopleSearch`, SidebarPainter.cpp `paintPeople`):
//  - from PEOPLE_SEARCH_MIN_CHARS characters, PEOPLE_SEARCH_DEBOUNCE_MILLIS after the last key,
//    the server's autocomplete is asked (TalkClient.searchPeople); a newer key cancels the request;
//  - only people (no groups or circles), not yourself, nobody you already have a one-to-one
//    conversation with; at most LIST_PEOPLE_MAX;
//  - listed after the conversations under "Start a new chat"; a tap opens the one-to-one
//    conversation through the "+" sheet's model (NewConversationModel.openOneToOne), which gets
//    the existing one if there is one.
// A failed search shows no people: the conversations are what was searched for first.

internal const val LIST_PEOPLE_MAX = 5

/** The people to offer for [query]; empty while [enabled] is false (no checked session yet). */
@Composable
internal fun rememberSearchPeople(
    session: TalkSession,
    query: String,
    rooms: List<Room>,
    enabled: Boolean,
): List<PersonMatch> {
    var found by remember(session) { mutableStateOf<List<PersonMatch>>(emptyList()) }
    val q = query.trim()
    LaunchedEffect(session, q, enabled) {
        if (!enabled || q.length < PEOPLE_SEARCH_MIN_CHARS) {
            found = emptyList()
            return@LaunchedEffect
        }
        delay(PEOPLE_SEARCH_DEBOUNCE_MILLIS)
        found = try {
            session.client.searchPeople(q)
        } catch (e: TalkError) {
            emptyList()
        }
    }
    val partners = remember(rooms) { rooms.mapNotNullTo(HashSet()) { r -> r.partnerUserId.ifEmpty { null } } }
    val self = session.user.userId
    return remember(found, partners, self) {
        found.asSequence()
            .filter { it.isUser && it.id != self && it.id !in partners }
            .take(LIST_PEOPLE_MAX)
            .toList()
    }
}

/** The section's header: a hairline, then the eyebrow label folders use (FolderHeader.kt). */
@Composable
internal fun StartChatHeader() {
    val colors = TalqTheme.colors
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), color = colors.divider)
        Text(
            text = "Start a new chat".uppercase(),
            style = MaterialTheme.typography.labelMedium,
            letterSpacing = 0.6.sp,
            color = colors.textSecondary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 4.dp),
        )
    }
}

/** A person as a conversation row looks: picture, name, and "No chat yet" with the user name. */
@Composable
internal fun StartChatRow(
    session: TalkSession,
    person: PersonMatch,
    running: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = TalqTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Start a chat", onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PersonAvatar(session, person, 52.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(person.name, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (person.name == person.id) "No chat yet" else "No chat yet · ${person.id}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (running) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
    }
}
