package talq.app.ui.topics

import talq.app.ui.chatlist.searchFold
import androidx.compose.ui.platform.LocalFocusManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import talq.app.theme.TalqTheme
import talq.app.ui.chatlist.ChatSearchField
import talq.app.ui.common.relativeTime
import talq.app.ui.room.DraftChipState
import talq.app.ui.room.MAIN_CHAT
import talq.app.ui.room.RoomTab
import talq.app.ui.room.StripChip
import talq.core.model.ChatMessage
import talq.core.model.TalkThreadInfo
import talq.core.model.heldOrder
import talq.core.repo.TalkSession

/**
 * The topics of the open conversation as a column beside its messages (a tablet, an unfolded phone), in place of the
 * strip above them: the main chat first, then the topics by their last message, muted ones after all others. The rows
 * keep their places while a finger is on them. On a ground of its own, so the two lists are easy to tell apart.
 *
 * @param chips every tab the strip would show, [topics] the same topics' last messages
 * @param chatName whose topics these are: under the title, so the column is not taken for a list of conversations
 * @param onUnpin this conversation's topics go to the bar above the messages
 * @param onNew "+"; null hides it (the user may not start a topic here)
 */
@Composable
fun TopicColumn(
    session: TalkSession,
    chatName: String,
    chips: List<StripChip>,
    topics: Map<Long, TalkThreadInfo>,
    generalLast: ChatMessage?,
    /** Topic id (0 = the main chat) to its text that was not sent, if one waits. */
    notSent: Map<Long, String>,
    selected: RoomTab?,
    onPick: (RoomTab) -> Unit,
    onMenu: (RoomTab) -> Unit,
    onNew: (() -> Unit)?,
    onUnpin: () -> Unit,
    onToList: () -> Unit,
    draft: DraftChipState?,
    onPickDraft: () -> Unit,
    onDiscardDraft: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = TalqTheme.colors
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    val needle = query.trim()
    val folded = remember(needle) { searchFold(needle) }
    val focus = LocalFocusManager.current
    // Back empties the field first, as in the conversations' search.
    BackHandler(enabled = query.isNotEmpty()) {
        query = ""
        focus.clearFocus()
    }
    val list = rememberLazyListState()
    var touched by remember { mutableStateOf(false) }
    val wanted = remember(chips, topics) {
        chips.filter { it.tab is RoomTab.Topic }.sortedWith(
            compareBy<StripChip> { it.muted }
                // One that is not in the server's list has no time: it is there for its unread messages.
                .thenByDescending { c -> topics[(c.tab as RoomTab.Topic).id]?.thread?.lastActivity ?: Long.MAX_VALUE },
        ).map { it.tab }
    }
    val last = remember { mutableListOf<RoomTab>() }
    val order = heldOrder(last, wanted, hold = touched || list.isScrollInProgress)
    val moved = last.isNotEmpty() && last.firstOrNull() != order.firstOrNull()
    SideEffect {
        // A topic that comes to the top is seen there, when the list is at its top.
        if (moved && list.firstVisibleItemIndex <= 2 && !list.isScrollInProgress) list.requestScrollToItem(0)
        last.clear()
        last.addAll(order)
    }
    val byTab = chips.associateBy { it.tab }
    val shown = order.mapNotNull { byTab[it] }.filter { needle.isEmpty() || searchFold(it.title).contains(folded) }
    val general = byTab[RoomTab.General]
    // What is open is in view, however it was opened (a notification, the "Next" button, "+").
    val openAt = when {
        needle.isNotEmpty() -> -1
        draft?.selected == true -> 1
        selected == RoomTab.General -> 0
        else -> order.indexOf(selected).let { if (it < 0) it else it + (if (draft != null) 2 else 1) }
    }
    LaunchedEffect(selected, draft?.selected, openAt >= 0) {
        if (openAt < 0) return@LaunchedEffect
        val info = list.layoutInfo
        val row = info.visibleItemsInfo.firstOrNull { it.index == openAt }
        when {
            info.visibleItemsInfo.isEmpty() -> list.scrollToItem(openAt, -OPEN_LEAD_PX)
            row == null || row.offset < 0 || row.offset + row.size > info.viewportEndOffset - info.afterContentPadding ->
                list.animateScrollToItem(openAt, -OPEN_LEAD_PX)
        }
    }
    val now = System.currentTimeMillis()

    Column(modifier.fillMaxHeight().background(colors.bgSecondary).imePadding()) {
        Row(
            Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .height(64.dp).padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Topics", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 1)
                if (chatName.isNotEmpty()) {
                    Text(chatName, style = MaterialTheme.typography.bodySmall, color = colors.textSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (onNew != null) IconButton(onClick = onNew) { Icon(Icons.Filled.Add, contentDescription = "New topic", tint = colors.textSecondary) }
            Box {
                var more by remember { mutableStateOf(false) }
                IconButton(onClick = { more = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More", tint = colors.textSecondary) }
                DropdownMenu(expanded = more, onDismissRequest = { more = false }) {
                    DropdownMenuItem(text = { Text("Show as tabs above the messages") }, onClick = { more = false; onUnpin() })
                    DropdownMenuItem(text = { Text("Show under the conversation in the list") }, onClick = { more = false; onToList() })
                }
            }
        }
        ChatSearchField(
            query = query, onQueryChange = { query = it }, placeholder = "Search topics",
            modifier = Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp),
        )
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f).pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touched = true
                    try {
                        do { val e = awaitPointerEvent(PointerEventPass.Final) } while (e.changes.any { it.pressed })
                    } finally {
                        touched = false
                    }
                }
            },
            state = list,
            contentPadding = PaddingValues(bottom = 16.dp + WindowInsets.systemBars.asPaddingValues().calculateBottomPadding()),
        ) {
            if (general != null && (needle.isEmpty() || searchFold(MAIN_CHAT).contains(folded))) {
                item(key = "general") {
                    TopicRow(
                        mark = TopicMark.Main,
                        title = MAIN_CHAT,
                        preview = generalLast?.let { previewLine(session, it) } ?: "Messages outside the topics",
                        time = generalLast?.let { relativeTime(context, it.timestamp, now) } ?: "",
                        unread = general.unread,
                        muted = false,
                        compact = true,
                        onClick = { onPick(RoomTab.General) },
                        onMenu = { onMenu(RoomTab.General) },
                        open = selected == RoomTab.General,
                        notSent = notSent[0L],
                    )
                }
            }
            if (draft != null && needle.isEmpty()) {
                item(key = "draft") { DraftRow(draft, onPickDraft, onDiscardDraft) }
            }
            items(shown, key = { it.tab.key }) { chip ->
                val info = topics[(chip.tab as RoomTab.Topic).id]
                TopicRow(
                    mark = TopicMark.of(chip.tab.id, chip.title),
                    title = chip.title,
                    preview = info?.preview?.let { previewLine(session, it) } ?: "",
                    time = info?.let { relativeTime(context, it.thread.lastActivity, now) } ?: "",
                    unread = chip.unread,
                    muted = chip.muted,
                    compact = true,
                    onClick = { onPick(chip.tab) },
                    onMenu = { onMenu(chip.tab) },
                    open = selected == chip.tab,
                    notSent = notSent[chip.tab.id],
                )
            }
            if (needle.isNotEmpty() && shown.isEmpty()) {
                item(key = "none") {
                    Text(
                        "No topic matches \"$needle\".",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                    )
                }
            }
        }
    }
}

/** The row before the open one stays in view when the list moves to it. */
private const val OPEN_LEAD_PX = 160

/** The topic being started, as the strip's draft chip. */
@Composable
private fun DraftRow(draft: DraftChipState, onPick: () -> Unit, onDiscard: (() -> Unit)?) {
    val colors = TalqTheme.colors
    Row(
        Modifier.fillMaxWidth()
            .then(if (draft.selected) Modifier.background(colors.accentSoft).semantics { stateDescription = "Open" } else Modifier)
            .clickable(role = Role.Button, onClick = onPick)
            .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val fill = if (draft.failed) colors.danger else colors.accent
        Box(Modifier.size(38.dp).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Edit, contentDescription = null, tint = colors.inkOn(fill), modifier = Modifier.size(18.dp))
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(draft.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when {
                    draft.failed -> "Not sent"
                    draft.sending -> "Sending…"
                    else -> "New topic"
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (draft.failed) colors.danger else colors.textSecondary,
                maxLines = 1,
            )
        }
        if (onDiscard != null && draft.selected) {
            IconButton(onClick = onDiscard) { Icon(Icons.Filled.Close, contentDescription = "Discard new topic", tint = colors.textSecondary, modifier = Modifier.size(18.dp)) }
        }
    }
}
