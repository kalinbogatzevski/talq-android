package talq.app.ui.chatlist

import androidx.compose.foundation.shape.RoundedCornerShape
import talq.core.model.TopicView
import androidx.compose.ui.draw.rotate
import androidx.compose.material.icons.filled.KeyboardArrowDown
import talq.app.ui.adaptive.LocalListTopics
import talq.app.ui.adaptive.TWO_PANE_MIN_HEIGHT_DP
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.mutableIntStateOf
import talq.core.folders.folderOf
import talq.core.folders.FolderIcon
import talq.app.ui.adaptive.FolderStripWidth
import talq.app.data.AppearanceStore.Companion.ALL_FOLDERS
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.WindowInsets
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.TextButton
import androidx.compose.runtime.MutableState
import androidx.compose.ui.platform.LocalFocusManager
import talq.app.shift.ErpLink
import talq.app.ui.call.CallInProgressBar
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuOpen
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.NotificationsOff
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.CircularProgressIndicator
import talq.app.theme.ZoomedAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import talq.app.SessionState
import talq.app.appContainer
import talq.app.appName
import talq.app.folders.folderResultText
import talq.app.status.OwnStatusUi
import talq.app.theme.TalqColors
import talq.app.theme.TalqTheme
import talq.app.ui.about.ReleaseChip
import talq.app.ui.adaptive.ListPane
import talq.app.ui.adaptive.LocalTwoPane
import talq.app.ui.adaptive.PANE_MILLIS
import talq.app.ui.common.Avatar
import talq.app.ui.common.ConnectionLine
import talq.app.ui.common.ConnectionState
import talq.app.ui.common.connectionState
import talq.app.ui.common.MessagePane
import talq.app.ui.common.SavedLine
import talq.app.ui.common.StatusAvatar
import talq.app.ui.common.WAITING_FOR_SERVER
import talq.app.ui.common.firstName
import talq.app.ui.common.onSecondaryClick
import talq.app.ui.common.relativeTime
import talq.app.ui.common.savedState
import talq.app.ui.common.userMessage
import talq.app.ui.message.previewText
import talq.app.ui.update.UpdateBanner
import talq.app.ui.update.showsUpdateBanner
import talq.app.ui.message.topicColor
import talq.app.ui.chat.ComposerDrafts
import talq.app.ui.chat.sayAnywhere
import talq.app.ui.room.RoomTab
import talq.app.ui.status.OwnStatusSheet
import talq.core.TalkError
import talq.core.model.NotificationLevel
import talq.core.model.Room
import talq.core.model.RoomFilter
import talq.core.model.RoomType
import talq.core.repo.OutboxMessage
import talq.core.repo.TalkSession
import talq.core.shift.ShiftState
import talq.core.folders.FolderRollup
import talq.core.folders.FolderSection
import talq.core.folders.addToRollup
import talq.core.folders.buildRoomSections
import talq.core.folders.roomFolderMember
import talq.core.model.MessageHit
import talq.core.repo.listedRoom

/** How often the list is reloaded while it is on screen. */
private const val REFRESH_MILLIS = 12_000L

/** A search row at least this wide has room for the release's name beside the field. */
private val NameOfReleaseMin = 480.dp

/** In a narrower one the field needs all of it. */
private val ReleaseMin = 320.dp

/** On a phone the list has made way for the conversation that was tapped by then. */
private const val LEAVING_MILLIS = 1_000L

/**
 * [search]: the search field's text, and [newChat]: the "+" sheet's model, both held by the caller
 * so both places that draw this list share them (see ChatSearch.kt, NewConversationSheet.kt).
 * [selectedToken]: the conversation open beside the list (wide layout), drawn selected.
 *
 * Until the server's list is there the rows are the saved ones (`AppContainer.saved`), also while [session] is
 * not checked yet: they sort, filter, search and open like any others, and nothing else is offered on them.
 * Their unread numbers, the presence and "Archived"'s and the folders' sums come with the server's list.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatListScreen(
    session: TalkSession,
    search: MutableState<String>,
    /** Calls are shown instead of the conversations (CallsPage.kt); held by the caller like [search]. */
    calls: MutableState<Boolean>,
    newChat: NewConversationModel,
    /** [draftTab]: the tab that holds the row's "Not sent:" or "Draft:" text (a `RoomTab` key or KEY_NEW_TOPIC); null without one. */
    onOpenRoom: (token: String, draftTab: Long?) -> Unit,
    onOpenTopic: (token: String, topicId: Long) -> Unit,
    /** A message the search found. */
    onOpenMessage: (MessageHit) -> Unit,
    onOpenSettings: () -> Unit,
    /** Settings, scrolled to its Notifications section (the notice's Fix when push is not set up). */
    onOpenPushSettings: () -> Unit,
    onUnauthorized: () -> Unit,
    /** The header's codename chip: "About this release". */
    onOpenAboutRelease: () -> Unit = {},
    selectedToken: String? = null,
    /** How the wide layout draws it beside a conversation (null: alone, whole). */
    pane: ListPane? = null,
) {
    // Icons and counters only. What has no room there (search, notices) waits for the whole list.
    val rail = pane?.rail == true
    val colors = TalqTheme.colors
    // The folders stand before the list: it shows the conversations of the one that is lit there, without headers.
    val inStrip = pane?.strip != null && (rail || pane.over)
    // It is drawn for a moment longer, while it slides away.
    val stripShare = pane?.strip
    val stripDrawn by remember(stripShare) { derivedStateOf { (stripShare?.value ?: 0f) > 0f } }
    val container = LocalContext.current.appContainer
    val listTopics = LocalListTopics.current
    // Topics > Under the conversation: the arrows that unfold a conversation's topics, and which are unfolded.
    val topicsUnder = container.appearance.topicView.collectAsStateWithLifecycle().value == TopicView.List
    var unfoldedRooms by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var foldedOpen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    // The chats of the other accounts among them (AllAccounts.kt), with two accounts or more.
    val accounts by container.accounts.all.collectAsStateWithLifecycle()
    val here by container.slot.collectAsStateWithLifecycle()
    val several = accounts.size > 1
    val wantsAll by container.accounts.together.collectAsStateWithLifecycle()
    val together = several && wantsAll
    val otherLists by container.others.lists.collectAsStateWithLifecycle()
    LifecycleResumeEffect(several) {
        if (several) container.others.watch(true)
        onPauseOrDispose { if (several) container.others.watch(false) }
    }
    val serverRooms by session.rooms.rooms.collectAsStateWithLifecycle()
    val load by session.rooms.state.collectAsStateWithLifecycle()
    val start by container.saved.collectAsStateWithLifecycle()
    val saved = start?.takeIf { !load.loaded && ComposerDrafts.accountOf(it.session) == ComposerDrafts.accountOf(session) }
    val live = saved == null
    val rooms = saved?.rooms ?: serverRooms
    val withTopics by session.roomsWithTopics.collectAsStateWithLifecycle()
    // What of a chat's unread sits in topics on Never: its grey number, beside the coloured one. What was
    // looked at here while a muted topic holds the read marker is in neither.
    val silenced by session.silencedUnread.figures.collectAsStateWithLifecycle()
    val unreadHere by session.unreadHere.collectAsStateWithLifecycle()
    // "Sort by" and "Show" (ListSort.kt, ListFilter.kt), kept on the device. The list waits for them.
    val listSort = LocalContext.current.appContainer.listSort
    val sort by listSort.sort.collectAsStateWithLifecycle()
    val filter by listSort.filter.collectAsStateWithLifecycle()
    val orderKnown by listSort.known.collectAsStateWithLifecycle()
    val beside = LocalTwoPane.current
    // A phone's list fades out under the conversation that was tapped: for that moment it is the open one.
    var leavingFor by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(leavingFor) {
        if (leavingFor == null) return@LaunchedEffect
        delay(LEAVING_MILLIS)
        leavingFor = null
    }
    // Shift state of colleagues, as the app-level service knows it. Reading only: the
    // service decides by itself when to ask the ERP.
    val shiftService = LocalContext.current.appContainer.shift
    val shifts by shiftService.statuses.collectAsStateWithLifecycle()
    // Organisation mode expects the phone to be paired with the ERP: say so while it is not.
    val erpLink by shiftService.link.collectAsStateWithLifecycle()
    val erpLinkKnown by shiftService.linkKnown.collectAsStateWithLifecycle()
    val pairReminder = rememberPairReminder()
    // Legacy update offer (disabled for store releases).
    val updates = LocalContext.current.appContainer.updates
    val update by updates.state.collectAsStateWithLifecycle()
    val updateDismissed by updates.dismissed.collectAsStateWithLifecycle()
    val updateBanner = !rail && updates.enabled && showsUpdateBanner(update, updateDismissed)
    // The update banner, like any new first row, is brought into view by the topKey rule below.
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    var pulling by remember { mutableStateOf(false) }
    // Conversation folders (TalQ for desktop's "Group by Folders"), from the app-level controller
    // like shift and updates, so both places that show this list have them without a parameter.
    val folders = LocalContext.current.appContainer.folders
    val folderUi by folders.ui.collectAsStateWithLifecycle()
    val overlays = rememberFolderOverlays()
    // Touch and hold (or right-click) a conversation: its menu (RoomMenu.kt).
    val roomMenu = rememberRoomMenu()
    val appLabel = appName()
    // Your own status, shown and set from the header (TalQ for desktop's profile bar).
    val ownStatus = LocalContext.current.appContainer.ownStatus
    val statusUi by ownStatus.ui.collectAsStateWithLifecycle()
    var editingStatus by rememberSaveable { mutableStateOf(false) }
    // "New conversation" (+): [newChat] is held by the caller (NewConversationSheet.kt).
    var startingChat by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val say: (String) -> Unit = { text -> if (rail) sayAnywhere(context, text) else scope.launch { snackbar.showSnackbar(text) } }

    // Reload while visible and at once on every return to the screen. Not before the account is checked.
    LifecycleResumeEffect(session) {
        if (session.checked) session.rooms.startAutoRefresh(REFRESH_MILLIS)
        onPauseOrDispose { session.rooms.stopAutoRefresh() }
    }
    LaunchedEffect(load.error) {
        if (load.error is TalkError.Unauthorized) onUnauthorized()
    }

    val listed = remember(rooms, silenced, unreadHere) { rooms.map { listedRoom(it, silenced[it.token], unreadHere[it.token]) } }
    val counted = remember(listed) { listed.map { it.room } }
    val mutedOf = remember(listed) { listed.associate { it.room.token to it.muted } }
    // Archived chats are left out of the list, as in TalQ for desktop and Talk on the web; an
    // "Archived" row at the end shows them on request (not saved: the list opens without them). It is there
    // while all conversations are shown; "Show" can show them alone.
    val listing = rememberRoomListing(counted, sort, filter, mutedOf, openToken = selectedToken ?: leavingFor, beside = beside)
    // Unread numbers are the server's: the saved ones only give a row its place.
    val sorted = remember(listing, live) { if (live) listing.main else listing.main.map { it.withoutUnread() } }
    val archived = remember(listing, live) { if (live) listing.archived else listing.archived.map { it.withoutUnread() } }
    val mutedShown = if (live) mutedOf else emptyMap()
    // The Unread button is lit while any chat (not archived) has a coloured number or an "@".
    val anyUnread = live && counted.any {
        !it.isArchived && (it.unreadMention || roomFolderMember(it, countMuted = false, mutedPart = mutedOf[it.token] ?: 0).unread > 0)
    }
    var showArchived by rememberSaveable { mutableStateOf(false) }
    // What is shown anew starts at its top, like a search.
    val show: (RoomFilter) -> Unit = {
        listSort.set(it)
        listState.requestScrollToItem(0)
    }
    // The search (rules in ChatSearch.kt): names only, the rooms already held, as you type.
    var query by search
    val needle = remember(query) { searchFold(query.trim()) }
    val searching = needle.isNotEmpty()
    val slide = rememberRowsSlide(sort, filter, searching)
    val foldedNames = remember(rooms) { rooms.associate { it.token to searchFold(it.displayName) } }
    val found = remember(sorted, foldedNames, needle) {
        if (needle.isEmpty()) sorted else sorted.filter { foldedNames[it.token]?.contains(needle) == true }
    }
    val foundArchived = remember(archived, foldedNames, needle) {
        if (needle.isEmpty()) archived else archived.filter { foldedNames[it.token]?.contains(needle) == true }
    }
    val focusManager = LocalFocusManager.current
    // What the sheet made or found opens here, once the screen is in front (a tap would count
    // for nothing before that).
    val lifeState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val inFront = lifeState.isAtLeast(Lifecycle.State.RESUMED)
    val newChatDone = newChat.done
    // A chat started from the search's people: the search is done with once it opens, as on desktop.
    var chatFromSearch by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(newChatDone, inFront) {
        if (newChatDone == null || !inFront) return@LaunchedEffect
        newChat.consumeDone()
        startingChat = false
        // Only for a chat started from the search: one made in the "+" sheet leaves the search as it is.
        if (chatFromSearch && !startingChat) query = ""
        chatFromSearch = false
        focusManager.clearFocus()
        pane?.onClose?.invoke()
        onOpenRoom(newChatDone.token, null)
        newChatDone.notice?.let { sayAnywhere(context, it) }
    }
    // The sheet shows its own failures; one started from the search's people is said here.
    // Said once and cleared: the model's error is state, and the list is composed anew on every return.
    val newChatError = newChat.error
    LaunchedEffect(newChatError, chatFromSearch, startingChat) {
        if (newChatError != null && chatFromSearch && !startingChat) {
            chatFromSearch = false
            newChat.consumeError()
            say(newChatError)
        }
    }
    // People without a chat yet, after the conversations (SearchPeople.kt).
    val people = rememberSearchPeople(session, query, rooms, enabled = live && session.checked)
    // Messages with the text, from the server, after everything else (SearchMessages.kt).
    // In a model: back from a found message the hits are still there, at their place.
    val messages = viewModel<ListSearchModel>(key = "list-search-${System.identityHashCode(session)}") { ListSearchModel(session) }.search
    val searchesMessages = live && session.checked && session.capabilities.messageSearch
    LaunchedEffect(messages, query, searchesMessages) { messages.search(if (searchesMessages) query else "") }
    LaunchedEffect(messages.error) { if (messages.error is TalkError.Unauthorized) onUnauthorized() }
    // Back empties the field first (the keyboard, when up, takes the first Back itself).
    BackHandler(enabled = query.isNotEmpty()) {
        query = ""
        focusManager.clearFocus()
    }
    // A changed search starts at the top; coming back to the list keeps its place.
    var listedFor by rememberSaveable { mutableStateOf(needle) }
    LaunchedEffect(needle) {
        if (needle != listedFor) {
            listedFor = needle
            listState.scrollToItem(0)
        }
    }
    // In folders only when "Show folders" is on and a folder exists; flat as before otherwise.
    // Each folder takes its chats in the flat list's order (favourites stay on top inside it).
    // countMuted = false is desktop's default ("Count muted chats and topics" off) and the rule of
    // the launcher number: what was muted adds nothing to its folder's coloured badge; it has a grey
    // one. A search shows every folder open; it and "Show" leave out the ones without a match.
    val filtering = searching || filter != RoomFilter.All
    val withStrip = inStrip || stripDrawn
    val stripSections = remember(withStrip, counted, live, folderUi.state, mutedShown) {
        // Their numbers are of all conversations, whatever a search or "Show" leaves in the list.
        if (!withStrip) emptyList() else buildRoomSections(
            counted.filter { !it.isArchived }.let { all -> if (live) all else all.map { it.withoutUnread() } },
            folderUi.state, countMuted = false,
        ) { mutedShown[it.token] ?: 0 }
    }
    val storedFolder by container.appearance.shownFolder.collectAsStateWithLifecycle()
    val litFolder = storedFolder.takeIf { id -> stripSections.any { it.section.stripId == id } } ?: ALL_FOLDERS
    // "Archived" is of all folders, as its row under "All".
    val everyFolder = searching || filter == RoomFilter.Archived
    val shownFolder = if (inStrip && !together && filter != RoomFilter.Archived) litFolder else ALL_FOLDERS
    val shown = remember(found, shownFolder, searching, folderUi.state) {
        if (shownFolder == ALL_FOLDERS || searching) found
        else found.filter { folderOf(folderUi.state, it.token) == shownFolder }
    }
    val everybody = remember(together, shown, mutedShown, otherLists, accounts, here, sort, filter, needle) {
        if (!together) null else allRooms(
            accounts, here, shown, mutedShown, otherLists, sort, filter,
        ) { needle.isEmpty() || searchFold(it.displayName).contains(needle) }
    }
    val sections = remember(shown, folderUi.state, folderUi.grouped, searching, filtering, mutedShown, inStrip, together) {
        if (folderUi.grouped && !inStrip && !together) {
            buildRoomSections(shown, folderUi.state, countMuted = false, searching = searching, filterActive = filtering) {
                mutedShown[it.token] ?: 0
            }
        } else {
            null
        }
    }
    // In the strip they belong to "All".
    val shownArchived = if (shownFolder == ALL_FOLDERS || searching) foundArchived else emptyList()
    // The one line in place of the rows: a search that found nothing, or nothing in what is shown.
    val nothing: String? = when {
        shown.isNotEmpty() || shownArchived.isNotEmpty() || !everybody.isNullOrEmpty() -> null
        searching -> "No conversations match \"${query.trim()}\""
        filter != RoomFilter.All -> emptyLine(filter) + if (shownFolder != ALL_FOLDERS && found.isNotEmpty()) " in this folder" else ""
        shownFolder != ALL_FOLDERS -> "No conversations in this folder"
        else -> null
    }
    // The "Archived" header counts like a folder's.
    val archivedRollup = remember(shownArchived, mutedShown) {
        shownArchived.fold(FolderRollup()) { r, room ->
            val m = roomFolderMember(room, countMuted = false, mutedPart = mutedShown[room.token] ?: 0)
            addToRollup(r, m.unread, m.mention, m.directMention, m.muted)
        }
    }
    val unpaired = erpLink is ErpLink.NotPaired || erpLink is ErpLink.Rejected
    // The reminder is for an ERP the organisation supplied, not one to type.
    val organisation by container.organisation.state.collectAsStateWithLifecycle()
    val erpGiven = organisation?.erp != null
    val pairShown = !rail && erpGiven && erpLinkKnown && unpaired && pairReminder.due && !searching
    // Under the header, one line at most: the connection (no network, or the server not answering;
    // the list's failed reloads say nothing else then), else "notifications are off". With no list
    // yet the empty pane says it instead. Offline, push looks broken too: its line waits.
    val network = LocalContext.current.appContainer.network
    val link by network.link.collectAsStateWithLifecycle()
    val networkFailing = load.error is TalkError.Network
    val connection = connectionState(link, networkFailing)
    // While the rows are the saved ones, what they wait for (the check of the account, then the list) says it all.
    val check by container.sessionState.collectAsStateWithLifecycle()
    val savedLine = if (live) null else savedState(link, (check as? SessionState.Unreachable)?.error ?: load.error)
    val notifyNotices = LocalContext.current.appContainer.notifyNotices
    val noticeAccount = remember(session) { ComposerDrafts.accountOf(session) }
    val push = container.pushRegistrar
    val googleOffer by push.googleOffer.collectAsStateWithLifecycle()
    val distributor = googleOffer?.distributor
    if (session.checked && live && distributor != null) {
        ZoomedAlertDialog(
            onDismissRequest = { push.dismissGoogleOffer() },
            title = { Text("Push through Google Play services instead?") },
            text = { Text("$distributor is not delivering notifications right now. Google Play services can deliver them instead.") },
            confirmButton = { TextButton(onClick = { push.answerGoogleOffer(true) }) { Text("Yes") } },
            dismissButton = { TextButton(onClick = { push.answerGoogleOffer(false) }) { Text("Keep $distributor") } },
        )
    }
    val notifyProblem = rememberNotifyProblem(LocalContext.current.appContainer.pushRegistrar, notifyNotices, noticeAccount)
    val notifyShown = notifyProblem != null && connection == null && live && !searching
    // Only an error the connection line does not already tell gets the row in the list.
    val listError = load.error?.takeIf { it !is TalkError.Network && live && !rail }
    val drawn = rooms.isNotEmpty() && orderKnown
    // The key of the list's first row, in the order the list below draws them (null: no list).
    val topKey: String? = when {
        !drawn -> null
        updateBanner && !searching -> "update"
        pairShown -> "pair"
        listError != null -> "error"
        nothing != null -> "x:nomatch"
        everybody != null -> everybody.firstOrNull()?.key
        sections == null -> shown.firstOrNull()?.token
        else -> sections.firstOrNull()?.let { sectionKey(it.section) }
    } ?: if (drawn && shownArchived.isNotEmpty()) "x:archived" else null
    // The first conversation the list draws (in folders: the first one of the first open folder).
    val topRoom: String? = when {
        !drawn -> null
        everybody != null -> everybody.firstOrNull()?.key
        sections == null -> shown.firstOrNull()?.token
        else -> sections.firstOrNull { !it.closed && it.members.isNotEmpty() }?.members?.first()?.token
    }
    // New arrivals at the top come into view. A keyed list holds the row it showed first, so a chat
    // that just got a message (or a notice, or the update banner) put above it would sit just above
    // the screen. When the first row or the first conversation changes while the list is at or near
    // its top (first visible row 0..2, the update banner's old rule), the list goes to its top
    // instead. Decided before the new list is measured (a SideEffect runs before the layout of its
    // frame), never against a finger or a fling. Scrolled further down: nothing moves. Saved, so
    // coming back to the list (or turning the phone) compares with what was shown before.
    val shownTop = rememberSaveable(saver = TopRow.Saver) { TopRow() }
    val rowsDrawn = remember(shown, sections, everybody) { everybody?.map { it.key } ?: rowKeys(shown, sections) }
    SideEffect {
        // In "Unread" the first one also goes because it was read. What moves up then is no arrival.
        val readAway = filter == RoomFilter.Unread && !searching
        fun moved(now: String?, before: String?): Boolean = now != before &&
            !(readAway && now != null && before != null && before !in rowsDrawn && now in shownTop.rows)
        val changed = moved(topKey, shownTop.key) || moved(topRoom, shownTop.room)
        val known = shownTop.key != null
        shownTop.key = topKey
        shownTop.room = topRoom
        shownTop.rows = rowsDrawn
        if (changed && known && topKey != null &&
            listState.firstVisibleItemIndex <= 2 && !listState.isScrollInProgress
        ) {
            listState.requestScrollToItem(0)
        } else {
            // ... nor does it go along with the row at the top of the screen when that one moves away.
            val lead = listOf(updateBanner && !searching, pairShown, listError != null).count { it }
            listState.keepRowsInPlace(rowsDrawn, lead)
        }
    }
    // The conversation open beside the list (wide layout) in a closed folder opens that folder,
    // as desktop does for a chat that is opened. Once per opening, not on the folders: closing
    // that folder afterwards keeps it closed, also when the device is turned (hence saved).
    var revealedFor by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(session, selectedToken, serverRooms.isEmpty()) {
        val token = selectedToken
        if (token == null) {
            revealedFor = null
            return@LaunchedEffect
        }
        if (token == revealedFor || session.rooms.room(token) == null) return@LaunchedEffect
        revealedFor = token
        // While searching every folder already shows open: nothing is toggled (desktop's
        // revealToken), so a pick from the results leaves the folders as they were. Nor for one that
        // is not in the list ("Show" hides it, or it is archived): it would show nothing.
        if (!searching && listShows(session, filter, token)) folders.reveal(token)
    }
    // In the strip its folder is lit, unless all are shown: once for a conversation that is opened, or that is open when
    // the strip comes. What is picked there afterwards holds.
    var litFor by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(session, selectedToken, inStrip, folderUi.attached, serverRooms.isEmpty()) {
        val token = selectedToken
        if (token == null) litFor = null
        if (token == null || !inStrip || token == litFor || !folderUi.attached || session.rooms.room(token) == null) return@LaunchedEffect
        litFor = token
        val its = folderOf(folderUi.state, token)
        if (litFolder == ALL_FOLDERS || litFolder == its) return@LaunchedEffect
        container.appearance.setShownFolder(its)
        listState.requestScrollToItem(0)
    }
    // "Chats" or the magnifier opened it: the second one is there to type.
    var typeNext by remember { mutableStateOf(false) }
    val searchFocus = remember { FocusRequester() }
    LaunchedEffect(typeNext, rail) {
        if (typeNext && !rail) {
            typeNext = false
            runCatching { searchFocus.requestFocus() }
        }
    }
    val folderIcons by container.appearance.folderIcons.collectAsStateWithLifecycle()
    // Unsent text waiting in a conversation: its row says "Draft:" instead of the last message.
    // Not for the one open beside the list (its box is on screen): typing there changes nothing here.
    val drafts = LocalContext.current.appContainer.drafts
    val draftAccount = remember(session) { ComposerDrafts.accountOf(session) }
    val draftLines by remember(drafts, draftAccount, selectedToken) {
        derivedStateOf { drafts.previews(draftAccount, except = selectedToken) }
    }
    // A text that was sent off and is not sent (waiting for the network, or for its Retry): the row says
    // "Not sent:". It wins over "Draft:", and shows beside its open room too (it may be in another tab).
    val unsent by session.unsent.collectAsStateWithLifecycle()
    // Keeps "12m" honest between reloads.
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(30_000)
            value = System.currentTimeMillis()
        }
    }

    // Under the list: Chats or Calls (CallsPage.kt). Among the icons there is no room for it.
    var showCalls by calls
    val tabs = !rail && session.capabilities.callsEnabled
    val callsShown = tabs && showCalls
    val callEntries by container.callLog.entries.collectAsStateWithLifecycle()
    val callsLookedAt by container.callLog.lookedAt.collectAsStateWithLifecycle()
    val missedCalls = remember(callEntries, callsLookedAt, rooms) { newMissedCalls(callEntries, callsLookedAt, rooms) }
    BackHandler(enabled = callsShown && !beside) { showCalls = false }
    // A phone held sideways: one row for all of the header, the conversations need the height.
    val short = pane == null && LocalConfiguration.current.screenHeightDp < TWO_PANE_MIN_HEIGHT_DP

    val setStatus: (() -> Unit)? = if (!statusUi.available) null else ({
        // Not read yet (or the presets are missing): ask again while the sheet opens.
        if (!statusUi.loaded || statusUi.predefined.isEmpty()) ownStatus.refresh()
        editingStatus = true
    })
    val newConversation = {
        newChat.reset()
        chatFromSearch = false
        startingChat = true
    }
    Row(Modifier.fillMaxSize()) {
    if (stripShare != null && stripDrawn) {
        Box(
            Modifier.fillMaxHeight().clipToBounds().layout { measurable, constraints ->
                val full = FolderStripWidth.roundToPx()
                val placed = measurable.measure(constraints.copy(minWidth = full, maxWidth = full))
                layout((full * stripShare.value).roundToInt(), placed.height) { placed.placeRelative(0, 0) }
            },
        ) {
            FolderStrip(
                session = session, status = statusUi, onSetStatus = setStatus,
                folders = listOf(
                    StripFolder(ALL_FOLDERS, "All", AllFoldersIcon, failed = false, rollup = stripSections.fold(FolderRollup()) { r, s -> addToRollup(r, s.rollup.unread, s.rollup.mention, s.rollup.directMention, s.rollup.muted) }),
                ) + stripSections.map { rows ->
                    when (val s = rows.section) {
                        is FolderSection.InFolder -> StripFolder(s.folder.id, s.folder.name, (folderIcons[s.folder.id] ?: FolderIcon.guess(s.folder.name)).image(), rows.rollup, rows.members.any { it.token in unsent })
                        FolderSection.Other -> StripFolder("", OTHER_SECTION_NAME, OtherFolderIcon, rows.rollup, rows.members.any { it.token in unsent })
                    }
                },
                shown = if (everyFolder || together) ALL_FOLDERS else litFolder,
                openIn = selectedToken?.let { folderOf(folderUi.state, it) },
                onPick = { id ->
                    // Its conversations open with their names; the same folder again puts them away.
                    val again = pane.over && id == litFolder && !searching && !together
                    // A folder is one account's.
                    container.accounts.setTogether(false)
                    container.appearance.setShownFolder(id)
                    query = ""
                    showCalls = false
                    listState.requestScrollToItem(0)
                    if (again) pane.onClose() else pane.onOpen()
                },
                onMenu = { id -> if (live) overlays.menuFor = id else say(WAITING_FOR_SERVER) },
                onOpenSettings = onOpenSettings,
            )
        }
    }
    Scaffold(
        modifier = Modifier.weight(1f),
        topBar = {
            if (rail) {
                RailTop(
                    session = session,
                    status = statusUi,
                    onSetStatus = setStatus,
                    strip = inStrip,
                    onOpen = { pane?.onOpen?.invoke() },
                    onSearch = {
                        typeNext = true
                        pane?.onOpen?.invoke()
                    },
                    filter = filter,
                    waiting = savedLine?.list ?: connection?.text ?: load.error?.takeIf { live }?.userMessage(),
                    offline = connection == ConnectionState.Offline,
                    silent = notifyShown,
                )
            } else Column {
                if (inStrip) {
                    // Whose conversations these are. The user's own picture and the settings are on the strip.
                    Row(
                        Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                            .height(64.dp).padding(start = 18.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (callsShown) "Calls" else stripSections.firstOrNull { !everyFolder && it.section.stripId == litFolder }?.section?.let { if (it is FolderSection.InFolder) it.folder.name else OTHER_SECTION_NAME } ?: "All chats",
                            style = MaterialTheme.typography.titleMedium, color = colors.textPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(enabled = session.checked, onClick = newConversation) { Icon(Icons.Outlined.Edit, contentDescription = "New conversation", tint = colors.textSecondary) }
                        IconButton(onClick = { pane?.onPin?.invoke() }) { Icon(Icons.Outlined.PushPin, contentDescription = "Keep the list open", tint = colors.textSecondary) }
                    }
                } else if (!short) ProfileBar(
                    session = session,
                    // Before the status is asked for: "…" where it will be, and nothing to tap.
                    status = if (statusUi.available) statusUi else OwnStatusUi(available = session.capabilities.userStatus),
                    onSetStatus = setStatus,
                ) {
                    pane?.onShrink?.let { shrink ->
                        IconButton(onClick = shrink) { Icon(Icons.AutoMirrored.Outlined.MenuOpen, contentDescription = "Show icons only") }
                    }
                    // A pencil: the plus is for topics, which can stand right beside this.
                    IconButton(enabled = session.checked, onClick = newConversation) {
                        Icon(Icons.Outlined.Edit, contentDescription = "New conversation")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Outlined.Settings, contentDescription = "Settings")
                    }
                    if (pane?.over == true) {
                        IconButton(onClick = pane.onPin) { Icon(Icons.Outlined.PushPin, contentDescription = "Keep the list open") }
                    }
                }
                // Always visible, as on desktop: one tap to type, and it shows that search exists.
                // Beside it the Unread button (a shortcut to "Show" > "Unread"), then "Sort by" and "Show", under the
                // gear; a changed order or view starts at the top, like a search.
                var rowWidth by remember { mutableIntStateOf(0) }
                val across = with(LocalDensity.current) { rowWidth.toDp() }
                val rowPlace = if (short) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).height(56.dp) else Modifier
                if (!callsShown || short) Row(rowPlace.fillMaxWidth().onSizeChanged { rowWidth = it.width }.padding(start = if (short) 8.dp else 16.dp, end = 12.dp, bottom = if (short) 0.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (short) OwnPicture(session, statusUi, setStatus, MaterialTheme.colorScheme.background)
                    ChatSearchField(query = query, onQueryChange = { query = it }, modifier = Modifier.weight(1f).focusRequester(searchFocus), placeholder = "Search chats")
                    UnreadButton(
                        on = filter == RoomFilter.Unread,
                        lit = anyUnread,
                        onClick = {
                            listSort.toggleUnread()
                            listState.requestScrollToItem(0)
                        },
                    )
                    SortButton(
                        sort = sort,
                        filter = filter,
                        filters = offeredFilters(session.capabilities, filter),
                        onSort = {
                            listSort.set(it)
                            listState.requestScrollToItem(0)
                        },
                        onFilter = show,
                    )
                    // The release's codename, as the pill on desktop's home screen: here and not in the bar above,
                    // where the user's name and an organisation's logo leave a folded or small phone no room for it.
                    if (!inStrip && across >= ReleaseMin) ReleaseChip(onClick = onOpenAboutRelease, small = across < NameOfReleaseMin)
                    if (short) {
                        IconButton(enabled = session.checked, onClick = newConversation) { Icon(Icons.Outlined.Edit, contentDescription = "New conversation", tint = colors.textSecondary) }
                        IconButton(onClick = onOpenSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings", tint = colors.textSecondary) }
                    }
                }
                if (several && !callsShown) AccountTabs(
                    container.accounts, accounts, here, together,
                    loud = { slot -> if (slot == here) counted.sumOf { if (it.isArchived || !live) 0 else roomFolderMember(it, countMuted = false, mutedPart = mutedOf[it.token] ?: 0).unread } else loudIn(otherLists[slot]) },
                ) { slot ->
                    val why = if (slot == null || slot == here) null else container.changeTo(slot)
                    if (why != null) say(why) else {
                        container.accounts.setTogether(slot == null)
                        listState.requestScrollToItem(0)
                    }
                }
                // Also during a search, which looks inside what is shown.
                if (filter != RoomFilter.All && !callsShown) FilterLine(filter, onShowAll = { show(RoomFilter.All) })
                CallInProgressBar()
                SavedLine(savedLine)
                if (live && connection != null && rooms.isNotEmpty()) {
                    ConnectionLine(connection)
                } else if (notifyShown) {
                    NotificationsNotice(
                        problem = notifyProblem,
                        onFix = { fixNotifications(context, notifyProblem, onOpenPushSettings) },
                        onDismiss = { notifyNotices.dismiss(noticeAccount, notifyProblem.state) },
                    )
                }
            }
        },
        bottomBar = {
            if (tabs) ListTabs(calls = callsShown, missed = missedCalls, low = short) { calls ->
                // Chats again while they show: to the top, as other apps do.
                if (!calls && !callsShown) scope.launch { listState.animateScrollToItem(0) }
                focusManager.clearFocus()
                if (calls) query = ""
                showCalls = calls
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        PullToRefreshBox(
            isRefreshing = pulling,
            onRefresh = {
                scope.launch {
                    pulling = true
                    if (session.checked) session.rooms.refresh() else container.checkNow().join()
                    pulling = false
                }
            },
            // Edge to edge, the keyboard does not shrink the window: the results end above it.
            modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding(),
        ) {
            val error = load.error
            when {
                // Typing in the sideways phone's search field looks for conversations.
                callsShown && !searching -> CallsPage(session, rooms, now) { token ->
                    pane?.onClose?.invoke()
                    if (!beside) leavingFor = token
                    onOpenRoom(token, null)
                }

                !orderKnown || (rooms.isEmpty() && !load.loaded && error == null) ->
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    }

                // Offline: it loads by itself once the network is back (the reload timer is woken).
                rooms.isEmpty() && error != null && connection == ConnectionState.Offline ->
                    MessagePane(title = "No connection", detail = "Your conversations load when you're back online.")

                rooms.isEmpty() && error != null ->
                    MessagePane(
                        title = "Couldn't load your conversations",
                        detail = error.userMessage(),
                        action = "Try again",
                        onAction = { scope.launch { session.rooms.refresh() } },
                    )

                // No conversations, but the search found people: the list below shows them.
                rooms.isEmpty() && !(searching && (people.isNotEmpty() || messages.term.isNotEmpty())) ->
                    MessagePane(
                        title = "No conversations yet",
                        detail = "Conversations you join on your server show up here.",
                    )

                else -> LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = 16.dp)) {
                    // While searching, only the results (and the stale-list notice).
                    // The order of these first rows is also [topKey]'s: keep the two together.
                    if (updateBanner && !searching) {
                        item(key = "update") { UpdateBanner(update, updates) }
                    }
                    if (pairShown) {
                        item(key = "pair") {
                            PairBanner(
                                rejected = erpLink is ErpLink.Rejected,
                                onPair = onOpenSettings,
                                onLater = pairReminder::snooze,
                            )
                        }
                    }
                    if (listError != null) {
                        item(key = "error") { StaleBanner(listError.userMessage()) }
                    }
                    if (nothing != null) {
                        // "x:" cannot meet a room token ([a-z0-9] only). At the top: the keyboard
                        // covers the middle of the list.
                        item(key = "x:nomatch") {
                            if (!rail) NothingShown(nothing, onShowAll = if (filter == RoomFilter.All) null else ({
                                // What "Show" looks for is in another folder: all of them, with it.
                                if (shownFolder != ALL_FOLDERS && found.isNotEmpty() && !searching) container.appearance.setShownFolder(ALL_FOLDERS)
                                else show(RoomFilter.All)
                            }))
                        }
                    }
                    // Opening a conversation puts the keyboard away (it would cover the room beside
                    // the list on a wide window).
                    val roomItem: @Composable (Room) -> Unit = { room ->
                        val failed = unsent[room.token]
                        val shownUnder = listTopics.value?.takeIf { it.token == room.token && room.token == selectedToken && !rail }
                        // The open one's topics are under it by themselves: its arrow folds them away.
                        val under = shownUnder?.takeIf { room.token !in foldedOpen }
                        // Any other conversation with topics: an arrow unfolds them (the open one's are there already).
                        val foldable = topicsUnder && !rail && shownUnder == null && live && session.checked &&
                            (room.token in withTopics || room.lastMessageTopicId != 0L)
                        Column {
                        RoomRow(
                            session, room, now,
                            hasTopics = room.token in withTopics || (!live && room.lastMessageTopicId != 0L),
                            shift = shifts[room.partnerUserId]?.state ?: ShiftState.Unknown,
                            mutedCount = mutedShown[room.token] ?: 0,
                            selected = room.token == selectedToken,
                            rail = rail,
                            draft = draftLines[room.token]?.text,
                            notSent = failed?.let { drafts.preview(it.text) },
                            account = if (together) accounts.firstOrNull { it.slot == here } else null,
                            onClick = {
                                focusManager.clearFocus()
                                pane?.onClose?.invoke()
                                if (!beside) leavingFor = room.token
                                // A row that says "Not sent:" or "Draft:" opens where that text waits.
                                onOpenRoom(
                                    room.token,
                                    failed?.let { unsentTab(it, drafts, draftAccount, room.token) } ?: draftLines[room.token]?.tab,
                                )
                            },
                            onOpenTopic = { id ->
                                focusManager.clearFocus()
                                pane?.onClose?.invoke()
                                if (!beside) leavingFor = room.token
                                onOpenTopic(room.token, id)
                            },
                            // All of it is the server's to do.
                            onLongClick = { if (live) roomMenu.menuFor = room.token else say(WAITING_FOR_SERVER) },
                            unfolded = when {
                                shownUnder != null -> room.token !in foldedOpen
                                foldable -> room.token in unfoldedRooms
                                else -> null
                            },
                            // One state for both: folded while open is folded when closed, and the other way round.
                            onUnfold = {
                                val open = if (shownUnder != null) room.token !in foldedOpen else room.token in unfoldedRooms
                                if (open) {
                                    foldedOpen = foldedOpen + room.token
                                    unfoldedRooms = unfoldedRooms - room.token
                                } else {
                                    foldedOpen = foldedOpen - room.token
                                    unfoldedRooms = unfoldedRooms + room.token
                                }
                            },
                        )
                        if (foldable && room.token in unfoldedRooms) {
                            UnfoldedTopics(session, room, onOpen = { tab ->
                                focusManager.clearFocus()
                                pane?.onClose?.invoke()
                                if (!beside) leavingFor = room.token
                                if (tab is RoomTab.Topic) onOpenTopic(room.token, tab.id) else onOpenRoom(room.token, RoomTab.KEY_GENERAL)
                            })
                        }
                        // Picked in a list opened over the icons: it goes, as for a conversation.
                        if (under != null) ListTopicRows(under, onPicked = { pane?.onClose?.invoke() })
                        }
                    }
                    if (everybody != null) {
                        items(everybody, key = { it.key }) { row ->
                            val from = row.from
                            if (from == null) roomItem(row.room) else {
                                fun open(topicId: Long) {
                                    focusManager.clearFocus()
                                    pane?.onClose?.invoke()
                                    container.openIn(from.account.slot, row.room.token, topicId)?.let(say)
                                }
                                RoomRow(
                                    from.session, row.room, now,
                                    hasTopics = row.room.lastMessageTopicId != 0L, shift = ShiftState.Unknown, mutedCount = row.muted,
                                    selected = false, rail = rail, draft = null, notSent = null, account = from.account,
                                    onClick = { open(0L) }, onOpenTopic = { open(it) },
                                    // Its menu is its own account's to work with.
                                    onLongClick = { say("Open it first: it is in the account ${container.accounts.shortName(from.account)}") },
                                )
                            }
                        }
                    } else if (sections == null) {
                        items(shown, key = { it.token }) { room ->
                            // Only here: in folders the rows would slide across the headers.
                            Box(if (slide) Modifier.animateItem(fadeInSpec = null, fadeOutSpec = null) else Modifier) { roomItem(room) }
                        }
                    } else {
                        // "folder:" keys cannot meet a room token ([a-z0-9] only). A key twice would
                        // crash the list; folder ids are unique in every state the store holds, so
                        // this only guards.
                        val keys = HashSet<String>()
                        for (rows in sections) {
                            val section = rows.section
                            val key = sectionKey(section)
                            if (!keys.add(key)) continue
                            item(key = key) {
                                when (section) {
                                    // While searching every folder shows open: a tap would change
                                    // a stored state nobody sees, so it does nothing (as on desktop).
                                    is FolderSection.InFolder -> FolderHeader(
                                        rail = rail,
                                        name = section.folder.name,
                                        icon = (folderIcons[section.folder.id] ?: FolderIcon.guess(section.folder.name)).image(),
                                        failed = rows.closed && rows.members.any { it.token in unsent },
                                        rollup = rows.rollup,
                                        closed = rows.closed,
                                        onToggle = if (searching) null else ({
                                            folderResultText(folders.toggle(section.folder.id), folderUi.readOnly, appLabel)?.let(say)
                                        }),
                                        onLongPress = { if (live) overlays.menuFor = section.folder.id else say(WAITING_FOR_SERVER) },
                                    )
                                    FolderSection.Other -> FolderHeader(
                                        rail = rail,
                                        name = OTHER_SECTION_NAME,
                                        icon = OtherFolderIcon,
                                        failed = rows.closed && rows.members.any { it.token in unsent },
                                        rollup = rows.rollup,
                                        closed = rows.closed,
                                        onToggle = if (searching) null else ({
                                            folderResultText(folders.toggleOther(), folderUi.readOnly, appLabel)?.let(say)
                                        }),
                                        onLongPress = null,
                                    )
                                }
                            }
                            if (!rows.closed) {
                                items(rows.members, key = { it.token }) { room -> roomItem(room) }
                            }
                        }
                    }
                    // While searching: only the archived conversations that match, behind the row
                    // as always (desktop leaves them out of a search unless asked for archived).
                    if (shownArchived.isNotEmpty()) {
                        // "x:" cannot meet a room token ([a-z0-9] only).
                        item(key = "x:archived") {
                            FolderHeader(
                                rail = rail,
                                name = "Archived",
                                icon = Icons.Outlined.Archive,
                                rollup = archivedRollup,
                                closed = !showArchived,
                                onToggle = { showArchived = !showArchived },
                                onLongPress = null,
                            )
                        }
                        if (showArchived) {
                            items(shownArchived, key = { "a:" + it.token }) { room -> roomItem(room) }
                        }
                    }
                    // "x:" and "p:" cannot meet a room token ([a-z0-9] only).
                    if (searching && people.isNotEmpty()) {
                        item(key = "x:people") { StartChatHeader() }
                        items(people, key = { "p:" + it.key }) { person ->
                            StartChatRow(
                                session, person,
                                running = newChat.work == NewChatWork.Person(person.key),
                                enabled = !newChat.busy,
                                onClick = {
                                    focusManager.clearFocus()
                                    chatFromSearch = true
                                    newChat.openOneToOne(session, person)
                                },
                            )
                        }
                    }
                    if (searching && messages.term.isNotEmpty()) {
                        item(key = "x:messages") { MessagesHeader() }
                        items(messages.found?.hits.orEmpty(), key = { "m:" + it.key }) { hit ->
                            MessageHitRow(session, hit, messages.term) {
                                focusManager.clearFocus()
                                pane?.onClose?.invoke()
                                onOpenMessage(hit)
                            }
                        }
                        item(key = "x:messages-end") { MessageSearchEnd(messages, more = true) }
                    }
                }
            }
        }
    }
    }

    // What was open over the list when the app was ended is back with the server's list.
    if (live) {
        RoomMenuHost(
            state = roomMenu,
            session = session,
            rooms = rooms,
            // In the flat list too: it is where the first folder is made.
            onMove = if (folderUi.attached) ({ token -> overlays.moveFor = token }) else null,
        )
        FolderOverlayHost(
            overlays = overlays,
            folders = folders,
            ui = folderUi,
            roomName = { token -> session.rooms.room(token)?.displayName },
            say = say,
        )
    }
    if (editingStatus && statusUi.available) OwnStatusSheet(ownStatus, session) { editingStatus = false }
    if (startingChat && session.checked) NewConversationSheet(session, newChat) { startingChat = false }
}

/** [this] as a saved row shows it. */
private fun Room.withoutUnread(): Room = copy(unreadMessages = 0, unreadMention = false, unreadMentionDirect = false)

/** The first row's key and the first conversation the list showed, as of the last composition. Not state. */
private class TopRow(var key: String? = null, var room: String? = null) {
    /** The rows it showed ([rowKeys]); not saved. */
    var rows: List<String> = emptyList()

    companion object {
        val Saver = listSaver<TopRow, String?>(save = { listOf(it.key, it.room) }, restore = { TopRow(it[0], it[1]) })
    }
}

/** A folder section in the strip ([StripFolder.id]). */
private val FolderSection.stripId: String get() = if (this is FolderSection.InFolder) folder.id else ""

/** A folder section's header key. "folder:" keys cannot meet a room token ([a-z0-9] only). */
internal fun sectionKey(section: FolderSection): String = when (section) {
    is FolderSection.InFolder -> "folder:${section.folder.id}"
    FolderSection.Other -> "folder:other"
}

/**
 * The organisation's "this phone is not paired with the ERP" notice: Pair opens Settings
 * (ERP pairing), Not now hides it for a week. Without pairing no shift light appears and
 * nothing else says why.
 */
@Composable
private fun PairBanner(rejected: Boolean, onPair: () -> Unit, onLater: () -> Unit) {
    val colors = TalqTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.bgSecondary)
            .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 2.dp),
    ) {
        Text("Shift status is off", style = MaterialTheme.typography.titleSmall, color = colors.textPrimary)
        Text(
            if (rejected) "The ERP no longer accepts this phone. Pair it again to see who is on shift."
            else "This phone is not paired with the ERP. Pair it once to see who is on shift.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textSecondary,
            modifier = Modifier.padding(top = 2.dp, end = 8.dp),
        )
        Row {
            TextButton(onClick = onPair) { Text("Pair") }
            TextButton(onClick = onLater) { Text("Not now", color = colors.textSecondary) }
        }
    }
}

/** "Not now" on the pairing notice, remembered on the phone for a week. */
private class PairReminder(private val prefs: android.content.SharedPreferences) {
    var due by mutableStateOf(System.currentTimeMillis() >= prefs.getLong(KEY, 0L))
        private set

    fun snooze() {
        prefs.edit().putLong(KEY, System.currentTimeMillis() + WEEK_MILLIS).apply()
        due = false
    }

    private companion object {
        const val KEY = "pair_notice_snoozed_until"
        const val WEEK_MILLIS = 7L * 24 * 60 * 60 * 1000
    }
}

@Composable
private fun rememberPairReminder(): PairReminder {
    val context = LocalContext.current
    return remember { PairReminder(context.applicationContext.getSharedPreferences("notices", android.content.Context.MODE_PRIVATE)) }
}

/** The list is old because the last reload failed. Quiet: the data is still useful. */
@Composable
private fun StaleBanner(message: String) {
    Text(
        text = "$message Showing the last list.",
        style = MaterialTheme.typography.bodySmall,
        color = TalqTheme.colors.textSecondary,
        modifier = Modifier
            .fillMaxWidth()
            .background(TalqTheme.colors.bgSecondary)
            .padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/**
 * [draft]: unsent text waiting in this conversation (one line), shown in place of the last message.
 * [notSent]: a text of it that was sent off and is not sent (one line); it wins over [draft].
 * [onLongClick]: the conversation's menu.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RoomRow(
    session: TalkSession,
    room: Room,
    nowMillis: Long,
    hasTopics: Boolean,
    shift: ShiftState,
    /** The part of the unread number that was muted: grey, the rest keeps the colours. */
    mutedCount: Int,
    selected: Boolean,
    /** Only the picture, with the unread number on it. */
    rail: Boolean,
    draft: String?,
    notSent: String?,
    /** In the one list of all accounts: whose it is. */
    account: talq.app.data.Account? = null,
    onClick: () -> Unit,
    onOpenTopic: (topicId: Long) -> Unit,
    onLongClick: () -> Unit,
    /** Its topics folded under it (Topics > Under the conversation): false folded, true open, null no arrow. */
    unfolded: Boolean? = null,
    onUnfold: () -> Unit = {},
) {
    val themed = TalqTheme.colors
    // On the open one's ground the quietest inks would be hard to read.
    val colors = remember(themed, selected) { if (selected) themed.copy(textMuted = themed.textSecondary, accentText = themed.accentSoftInk) else themed }
    val context = LocalContext.current
    val dark = !TalqTheme.colors.isLight
    val muted = room.notificationLevel == NotificationLevel.NEVER
    val unread = room.unreadMessages > 0
    val loudCount = room.unreadMessages - mutedCount
    // Nothing unread here that was not muted: a muted chat, or one with news in muted topics only.
    val quiet = muted || (mutedCount > 0 && loudCount <= 0)
    // The newest unread message sits in a topic: name the topic as a pill that opens it.
    val last = room.lastMessage
    val unreadTopic = last?.takeIf {
        unread && it.topicId != 0L && it.threadTitle.isNotBlank() && it.id > room.lastReadMessage &&
            !it.isSystem && !session.isMe(it.actorType, it.actorId) &&
            // Already read in that topic this session (the room's marker is held back by an
            // older unread message somewhere else): the pill would open a tab with nothing new.
            (session.unreadIfCreated(room.token)?.state?.value?.seenUpTo(it.topicId) ?: 0L) < it.id
    }
    val preview = remember(room.lastMessage, colors, unreadTopic != null, draft, notSent) {
        when {
            notSent != null -> labelled("Not sent:", if (selected && colors.isLight) colors.textPrimary else colors.danger, notSent)
            draft != null -> labelled("Draft:", colors.accentText, draft)
            else -> previewLine(session, room, colors, withTopic = unreadTopic == null)
        }
    }

    // The open conversation (wide layout) is highlighted; its pills then take the list's own
    // ground, which would otherwise be the same colour as the highlight. Under a mouse pointer
    // the row takes the hover ground (desktop's sidebar: bgSelected, else bgHover).
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val ground = when {
        selected -> colors.accentSoft
        hovered -> colors.bgHover
        else -> MaterialTheme.colorScheme.background
    }
    // The words fade as the list narrows; the picture stays where it is.
    val words = animateFloatAsState(if (rail) 0f else 1f, tween(PANE_MILLIS), label = "words")
    val wordsShown by remember { derivedStateOf { words.value > 0f } }
    val chipFill = if (selected) MaterialTheme.colorScheme.background else colors.bgSelected
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(ground)
            // The open one: a quiet ground and a short line at its start, as on desktop.
            .drawBehind {
                if (!selected) return@drawBehind
                val w = 3.dp.toPx()
                val h = 32.dp.toPx()
                drawRoundRect(colors.accent, Offset(if (layoutDirection == LayoutDirection.Rtl) size.width - w else 0f, (size.height - h) / 2), Size(w, h), CornerRadius(w / 2))
            }
            // Not `selected`: TalkBack would read every other row as an unchecked toggle.
            .then(if (selected) Modifier.semantics { stateDescription = "Open" } else Modifier)
            .then(
                if (!rail) Modifier else Modifier.semantics {
                    contentDescription = listOf(room.displayName, if (notSent != null) "Not sent" else if (draft != null) "Draft" else "", unreadWords(loudCount, room.unreadMention, room.unreadMentionDirect, muted = mutedCount))
                        .filter { it.isNotEmpty() }.joinToString(", ")
                },
            )
            .hoverable(hover)
            // A right-click opens what touch and hold opens.
            .onSecondaryClick(onLongClick)
            .combinedClickable(
                onLongClickLabel = "Conversation menu",
                onLongClick = onLongClick,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box {
        if (room.isOneToOne) {
            // Presence disc bottom right, shift square bottom left.
            StatusAvatar(
                url = session.client.roomAvatarUrl(room.token, room.avatarVersion, dark),
                authorization = session.client.authorizationHeader,
                name = room.displayName,
                ring = ground,
                size = 52.dp,
                presence = room.status,
                shift = shift,
            )
        } else {
            Avatar(
                url = session.client.roomAvatarUrl(room.token, room.avatarVersion, dark),
                authorization = session.client.authorizationHeader,
                name = room.displayName,
                size = 52.dp,
            )
        }
        // At the top: the shift light has the corner below. "Not sent" goes before it.
        if (rail && account != null && notSent == null) {
            Box(Modifier.align(Alignment.TopStart).offset(x = (-4).dp, y = (-2).dp).clip(RoundedCornerShape(5.dp)).background(ground).padding(2.dp).size(12.dp).clip(RoundedCornerShape(3.dp)).background(accountHue(context.appContainer.accounts.all.value, account)))
        }
        if (rail && notSent != null) {
            // "Not sent:" of the whole row: it waits for the user.
            Box(
                Modifier.align(Alignment.TopStart).offset(x = (-6).dp, y = (-4).dp).clearAndSetSemantics { }
                    .clip(CircleShape).background(ground).padding(2.dp).size(20.dp).clip(CircleShape).background(colors.danger),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Filled.PriorityHigh, contentDescription = null, tint = colors.inkOn(colors.danger), modifier = Modifier.size(13.dp))
            }
        }
        if (rail && (unread || room.unreadMention)) {
            val grey = quiet && !room.unreadMentionDirect
            // One number: what calls for you, else what was muted; "@" where only a mention is known.
            val count = if (loudCount > 0) loudCount else mutedCount
            Box(
                Modifier.align(Alignment.TopEnd).offset(x = 10.dp, y = (-6).dp).clearAndSetSemantics { }
                    .clip(CircleShape).background(ground).padding(2.dp),
            ) {
                Badge(
                    // "@" too: a colour alone does not say it to everyone.
                    (if (room.unreadMention && !grey) "@" else "") + if (count > 0) countText(count) else if (grey) "@" else "", muted = grey,
                    fill = colors.unreadFill(room.unreadMention, room.unreadMentionDirect),
                )
            }
        }
        }
        Spacer(Modifier.width(12.dp))
        if (wordsShown) Column(Modifier.weight(1f).graphicsLayer { alpha = words.value }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = room.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Medium,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (room.isFavorite) {
                        Spacer(Modifier.width(5.dp))
                        Icon(Icons.Filled.Star, contentDescription = "Favourite", tint = colors.amber, modifier = Modifier.size(14.dp))
                    }
                    if (muted) {
                        Spacer(Modifier.width(5.dp))
                        Icon(
                            Icons.Filled.NotificationsOff,
                            contentDescription = "Muted",
                            tint = colors.textMuted,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                if (account != null) {
                    Spacer(Modifier.width(8.dp))
                    AccountTag(context.appContainer.accounts.shortName(account), accountHue(context.appContainer.accounts.all.value, account))
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    text = relativeTime(context, room.lastActivity, nowMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (unread && !quiet) colors.accentText else colors.textMuted,
                    maxLines = 1,
                )
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The badges are measured first; the pill and the preview share the rest, so a
                // long topic title in a narrow list cannot squeeze the unread count away. The pill
                // takes at most PILL_SHARE of that line (its title ellipsized), so the message keeps
                // the larger part; a wide list gives both more room.
                Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                    if (unreadTopic != null) {
                        TopicPill(
                            unreadTopic.topicId, unreadTopic.threadTitle.trim(), chipFill,
                            modifier = Modifier.maxWidthShare(PILL_SHARE),
                        ) { onOpenTopic(unreadTopic.topicId) }
                        Spacer(Modifier.width(6.dp))
                    } else if (hasTopics) {
                        Icon(
                            Icons.Outlined.Forum,
                            contentDescription = "Has topics",
                            tint = colors.textMuted,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(5.dp))
                    }
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (muted) colors.textMuted else colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
                // Who needs you: "@" + the count in red-orange when you were named, amber for a
                // mention of everyone, the accent otherwise; then, in grey, the count of what was
                // muted (a muted chat, muted topics; only a direct "@" still shows its colour there).
                // Desktop shows no number for what was muted.
                if (room.unreadMention || unread) {
                    val fill = colors.unreadFill(room.unreadMention, room.unreadMentionDirect)
                    Row(
                        modifier = Modifier.clearAndSetSemantics {
                            contentDescription = unreadWords(loudCount, room.unreadMention, room.unreadMentionDirect, muted = mutedCount)
                        },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (room.unreadMention) {
                            Spacer(Modifier.width(6.dp))
                            Badge("@", muted = quiet && !room.unreadMentionDirect, fill = fill)
                        }
                        if (loudCount > 0) {
                            Spacer(Modifier.width(6.dp))
                            Badge(countText(loudCount), muted = false, fill = fill)
                        }
                        if (mutedCount > 0) {
                            Spacer(Modifier.width(6.dp))
                            Badge(countText(mutedCount), muted = true)
                        }
                    }
                }
            }
        }
        if (unfolded != null && !rail) {
            IconButton(onClick = onUnfold, modifier = Modifier.padding(start = 4.dp).size(40.dp)) {
                Icon(
                    Icons.Filled.KeyboardArrowDown,
                    contentDescription = if (unfolded) "Fold its topics" else "Show its topics",
                    tint = colors.textSecondary,
                    modifier = Modifier.rotate(if (unfolded) 180f else 0f),
                )
            }
        }
    }
}

/** The most of a row's second line the topic pill may take; the preview keeps the rest. */
private const val PILL_SHARE = 0.45f

/** At most [share] of the width this is offered (a Row offers its first child the whole line). */
private fun Modifier.maxWidthShare(share: Float): Modifier = layout { measurable, constraints ->
    val cap = if (constraints.hasBoundedWidth) {
        (constraints.maxWidth * share).roundToInt().coerceAtLeast(constraints.minWidth)
    } else {
        constraints.maxWidth
    }
    val placeable = measurable.measure(constraints.copy(maxWidth = cap))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** The topic of the newest unread message: tap it to open the conversation on that topic. */
@Composable
private fun TopicPill(topicId: Long, title: String, fill: Color, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = TalqTheme.colors
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(fill)
            .clickable(role = Role.Button, onClickLabel = "Open topic $title", onClick = onClick)
            .padding(start = 5.dp, end = 9.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(topicColor(topicId)))
        Spacer(Modifier.width(5.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = colors.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Unread pill: [fill] (see [unreadFill]; [TalqColors.countFill] when null) when it wants
 * attention, grey ([TalqColors.mutedFill]) for what was muted. The ink is chosen against the fill it
 * sits on ([TalqColors.inkOn]), so the number reads on every theme.
 */
@Composable
internal fun Badge(text: String, muted: Boolean, fill: Color? = null) {
    val colors = TalqTheme.colors
    val ground = if (muted) colors.mutedFill else fill ?: colors.countFill
    Box(
        modifier = Modifier
            .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
            .clip(CircleShape)
            .background(ground)
            .padding(horizontal = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = colors.inkOn(ground),
            maxLines = 1,
        )
    }
}

/** A count as its pill shows it: at most four characters, so a busy chat's number cannot widen its row's badges. */
internal fun countText(count: Int): String = if (count > 999) "999+" else count.toString()

/**
 * TalQ for desktop's three unread levels (SidebarPainter `paintUnreadBadge`): someone mentioned you
 * directly = danger, a mention of everyone = amber, plain unread = the accent (as
 * [TalqColors.countFill]). The one rule for the row badges and the folder headers. A server without
 * `direct-mention-flag` never sets [direct], so every mention stays amber there.
 */
internal fun TalqColors.unreadFill(mention: Boolean, direct: Boolean): Color = when {
    direct -> danger
    mention -> amber
    else -> countFill
}

/** What the unread pills say to a screen reader (the colour is not the only sign either: "@"); [muted]: the grey one. */
internal fun unreadWords(unread: Int, mention: Boolean, direct: Boolean, muted: Int = 0): String {
    val count = when {
        unread > 0 && muted > 0 -> "$unread unread, $muted muted"
        muted > 0 -> "$muted unread, muted"
        unread > 0 -> "$unread unread"
        else -> null
    }
    val who = when {
        direct -> "you are mentioned"
        mention -> "with a mention"
        else -> null
    }
    return listOfNotNull(count, who).joinToString(", ").replaceFirstChar { it.uppercase() }
}

/** "Draft: text" / "Not sent: text": the [label] in its own ink, the typed text as any preview. */
private fun labelled(label: String, ink: Color, text: String): AnnotatedString = buildAnnotatedString {
    withStyle(SpanStyle(color = ink, fontWeight = FontWeight.Medium)) { append(label) }
    append(" ")
    append(text)
}

/** The tab an unsent text is shown in: its topic, the topic it starts, else General (the whole chat in a room without topics). */
private fun unsentTab(o: OutboxMessage, drafts: ComposerDrafts, account: String, token: String): Long = when {
    o.threadId > 0 -> o.threadId
    drafts.newTopic(ComposerDrafts.Key(account, token, RoomTab.KEY_NEW_TOPIC))?.sending == o.referenceId -> RoomTab.KEY_NEW_TOPIC
    else -> RoomTab.KEY_GENERAL
}

/**
 * "Sender: text", or "Topic · Sender: text" when the last message sits in a topic (the server
 * repeats the topic title on its messages; [withTopic] false when the row shows the topic as a pill). One-to-one chats skip the other person's name.
 */
private fun previewLine(session: TalkSession, room: Room, colors: TalqColors, withTopic: Boolean = true): AnnotatedString {
    val last = room.lastMessage ?: return AnnotatedString("")
    val text = previewText(last)
    if (last.isSystem) {
        return buildAnnotatedString { withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { append(text) } }
    }
    val mine = session.isMe(last.actorType, last.actorId)
    val sender = when {
        mine -> "You"
        room.type == RoomType.ONE_TO_ONE || room.type == RoomType.NOTE_TO_SELF ||
            room.type == RoomType.FORMER_ONE_TO_ONE || room.type == RoomType.CHANGELOG -> ""
        else -> firstName(last.actorDisplayName)
    }
    return buildAnnotatedString {
        if (withTopic && last.topicId != 0L && last.threadTitle.isNotBlank()) {
            withStyle(SpanStyle(color = colors.textPrimary, fontWeight = FontWeight.Medium)) {
                append(last.threadTitle.trim())
            }
            append(" · ")
        }
        if (sender.isNotEmpty()) {
            append(sender)
            append(": ")
        }
        append(if (last.deleted) "Message deleted" else text)
    }
}
