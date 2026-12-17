package talq.app.ui.room

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import talq.app.appContainer
import talq.app.ui.chatlist.ChatSearchField
import talq.app.ui.chatlist.MessageHitRow
import talq.app.ui.chatlist.MessageSearch
import talq.app.ui.chatlist.MessageSearchEnd
import talq.core.TalkError
import talq.core.model.MessageHit
import talq.core.repo.TalkSession

/** What was searched in one conversation, kept as long as the conversation is open: the next hit is one tap away. */
class RoomSearchModel(session: TalkSession, token: String) : ViewModel() {
    var query by mutableStateOf("")
    val search = MessageSearch(session, token, viewModelScope)
}

/** How close to its end the list asks for the next page. */
private const val READ_AHEAD = 6

/**
 * "Search messages" of one conversation, all its topics together, newest first. [owner]: the conversation's own entry,
 * which keeps the text and the hits while a hit is looked at.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageSearchScreen(session: TalkSession, token: String, owner: ViewModelStoreOwner, onBack: () -> Unit, onOpen: (MessageHit) -> Unit) {
    val container = LocalContext.current.appContainer
    val vm: RoomSearchModel = viewModel(owner, key = "search-$token") { RoomSearchModel(session, token) }
    val search = vm.search
    val topics by session.topics(token).topics.collectAsStateWithLifecycle()
    val names = remember(topics) { topics.associate { it.id to it.title } }
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val list = rememberLazyListState()
    // The keyboard comes up for a new search, not over the hits of the last one.
    var asked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!asked && vm.query.isEmpty()) focus.requestFocus()
        asked = true
    }
    LaunchedEffect(search.error) { if (search.error is TalkError.Unauthorized) container.onUnauthorized() }
    val nearEnd by remember(search) {
        derivedStateOf { (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= list.layoutInfo.totalItemsCount - READ_AHEAD }
    }
    // Also again after a page that brought nothing to show.
    LaunchedEffect(nearEnd, search.found) { if (nearEnd && search.found != null) search.more() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") } },
                title = {
                    ChatSearchField(
                        query = vm.query,
                        onQueryChange = {
                            vm.query = it
                            search.search(it)
                        },
                        modifier = Modifier.padding(end = 12.dp).focusRequester(focus),
                        placeholder = "Search in this conversation…",
                    )
                },
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()) {
            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 16.dp)) {
                items(search.found?.hits.orEmpty(), key = { it.key }) { hit ->
                    MessageHitRow(session, hit, search.term, topic = names[hit.topicId]) {
                        focusManager.clearFocus()
                        onOpen(hit)
                    }
                }
                item(key = "end") { MessageSearchEnd(search, more = false) }
            }
        }
    }
}
