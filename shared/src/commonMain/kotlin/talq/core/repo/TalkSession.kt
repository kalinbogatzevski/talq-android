package talq.core.repo

import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import talq.core.CalendarBusy
import talq.core.TalkClient
import talq.core.TalkError
import talq.core.TalkFiles
import talq.core.folders.FolderDav
import talq.core.model.ChatMessage
import talq.core.model.CredentialStore
import talq.core.model.Credentials
import talq.core.model.Room
import talq.core.model.TalkCapabilities
import talq.core.model.UserInfo
import talq.core.net.EntryRoute
import talq.core.net.newTalkHttpClient
import talq.core.org.DebugRoomRule
import kotlin.concurrent.Volatile
import kotlin.time.TimeSource

/** Loading state shared by the list repositories. */
data class LoadState(
    val loading: Boolean = false,
    /** The last refresh failed with this; cleared by the next success. Old data stays visible. */
    val error: TalkError? = null,
    /** At least one refresh has succeeded, so an empty list really is empty. */
    val loaded: Boolean = false,
)

/**
 * A signed-in account: the client, what the server can do, who we are, and the repositories
 * the UI observes. Create with [open]; call [close] (or [logout]) when done.
 */
class TalkSession private constructor(
    val credentials: Credentials,
    val client: TalkClient,
    val capabilities: TalkCapabilities,
    val user: UserInfo,
    /** The server has answered for this account. False: see [unchecked]. */
    val checked: Boolean = true,
) {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Ends the waits of failed polls and loads when the network is usable again ([networkBack]). */
    internal val waker = Waker()

    val rooms = RoomsRepository(this)

    /** Voice-message transcripts, kept only while this account is signed in. */
    val transcripts = VoiceTranscripts(this)

    /** What the user does to a conversation from its row in the list. */
    val roomActions = RoomActions(this)

    /** Uploads, downloads and shared items of this account. */
    val files = TalkFiles(client, user.userId, capabilities.attachments)

    /**
     * The folder sync's WebDAV client (the user's own /.talq-folders.json). Made on first use: an
     * account that never turns folder sync on never builds it.
     */
    val folderDav: FolderDav by lazy { FolderDav(client, user.userId) }

    /** Tells the calendar's "In a meeting" from an all-day entry. */
    val calendarBusy: CalendarBusy by lazy { CalendarBusy(client, user.userId) }

    private val fileOutboxes = MutableStateFlow<Map<String, FileOutbox>>(emptyMap())

    /** The files being sent into one room (all its topics). Lives as long as the session. */
    fun fileOutbox(token: String): FileOutbox = getOrCreate(fileOutboxes, token) { FileOutbox(this, token) }

    internal fun fileOutboxIfCreated(token: String): FileOutbox? = fileOutboxes.value[token]

    // ---------------------------------------------------------------- unsent texts (see TextOutbox)

    private val textOutboxes = MutableStateFlow<Map<String, TextOutbox>>(emptyMap())

    /** The texts of one room the server has not confirmed: its one sender. */
    internal fun textOutbox(token: String): TextOutbox = getOrCreate(textOutboxes, token) { TextOutbox(this, token) }

    internal fun textOutboxIfCreated(token: String): TextOutbox? = textOutboxes.value[token]

    /** Sending texts again: one room at a time, and not while the server does not answer. */
    internal val resend = ResendGate()

    private val _unsent = MutableStateFlow<Map<String, OutboxMessage>>(emptyMap())

    /** Rooms with a text that is not sent (FAILED: waiting for a try, or for the user): token -> the newest one. */
    val unsent: StateFlow<Map<String, OutboxMessage>> = _unsent.asStateFlow()

    /** The unsent texts of [token] changed: every view of the room shows it at once. */
    internal fun outboxChanged(token: String) {
        for ((key, repo) in chats.value) if (key.first == token) repo.syncOutbox()
        noteUnsent(token)
    }

    private fun noteUnsent(token: String) {
        fun newest() = textOutboxIfCreated(token)?.shown?.lastOrNull { it.status == OutboxStatus.FAILED }
        do {
            val failed = newest()
            _unsent.update { if (failed == null) it - token else it + (token to failed) }
            // Changed meanwhile on another thread (its message arrived): what was just noted must not stay.
        } while (newest() != failed)
    }

    /** One of the user's texts is in the chat as [m]: the views take it in, its pending row goes with it. */
    internal fun arrivedOwn(token: String, m: ChatMessage) {
        for ((key, repo) in chats.value) if (key.first == token) repo.arrivedOwn(m)
        noteUnsent(token)
    }

    /**
     * The newest message id of the room known here, 0 = none: a message stored after now has a larger
     * one. The list's own last message only for a room on this server (elsewhere its id is not checked).
     */
    internal fun newestKnown(token: String): Long {
        val loaded = chats.value.maxOfOrNull { (key, repo) -> if (key.first == token) repo.newestHeld else 0L } ?: 0L
        val listed = rooms.room(token)?.takeIf { !it.isFederated }?.lastMessage?.id ?: 0L
        return maxOf(loaded, listed)
    }

    private val started = TimeSource.Monotonic.markNow()

    /** Milliseconds since this session was opened: never set back, unlike [wall]. */
    internal fun now(): Long = started.elapsedNow().inWholeMilliseconds

    /** The phone's clock, milliseconds. */
    @OptIn(kotlin.time.ExperimentalTime::class)
    internal fun wall(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()

    @Volatile
    private var keeper: UnsentKeeper? = null
    private val saving = Mutex()
    private var saved: List<UnsentText> = emptyList()

    /**
     * Keep the account's unsent texts in [keeper], and take up [kept], what an earlier run of the app
     * left there: they show as "Not sent" and go by the rules of [TextOutbox] (looked for in the chat
     * first). Once, before anything is sent with this session.
     */
    fun keepUnsent(keeper: UnsentKeeper, kept: List<UnsentText>) {
        saved = kept
        this.keeper = keeper
        for ((token, texts) in kept.groupBy { it.token }) textOutbox(token).restore(texts)
    }

    /** Write down what is unsent now; returns once it is written (or could not be). */
    internal suspend fun saveUnsent() {
        saving.withLock {
            val keeper = keeper ?: return
            val all = textOutboxes.value.values.flatMap { it.records() }
            if (all != saved && keeper.keep(all)) saved = all
        }
    }

    internal fun saveUnsentSoon() {
        if (keeper != null) scope.launch { saveUnsent() }
    }

    /** Sending may work now (the server answered again, the app came to the front): what waits is tried soon. */
    fun tryUnsent() {
        resend.open()
        for (outbox in textOutboxes.value.values) outbox.kick()
    }

    /** A text the server refused as gone, in a room no longer in the list, has nowhere to show: dropped. */
    internal fun dropUnsentOfGoneRooms(listed: List<Room>) {
        for ((token, outbox) in textOutboxes.value) {
            if (!outbox.isEmpty && listed.none { it.token == token }) outbox.roomGone()
        }
    }

    /** The account is being signed out: its unsent texts are dropped, nothing of them goes out or is written any more. */
    fun dropUnsent() {
        keeper = null
        for (outbox in textOutboxes.value.values) outbox.clear()
    }

    /** Hand messages fetched outside the live feed to every open view of the room. */
    internal fun absorb(token: String, messages: List<ChatMessage>) {
        for ((key, repo) in chats.value) if (key.first == token) repo.absorb(messages)
    }

    /** A message of the room changed (an edit or delete answer): every view of the room that holds it. */
    internal fun applyChange(token: String, updated: ChatMessage) {
        for ((key, repo) in chats.value) if (key.first == token) repo.applyChange(updated)
        savedChats.update(token, listOf(updated))
    }

    /** Messages of the room changed, as its feed or a page said to one view: the views not on screen, and what the phone keeps. */
    internal fun changedElsewhere(token: String, changes: List<ChatMessage>) {
        if (changes.isEmpty()) return
        for (repo in chatsOf(token)) if (!repo.isLive) changes.forEach { repo.applyChange(it) }
        savedChats.update(token, changes)
    }

    /**
     * The server refuses the chat of [token] to the user (or only its topic [scope], which it does not know): every view
     * of it lets go of its messages, and nothing of it stays on the phone. General and the topics hold the chat's own.
     */
    internal fun chatRefused(token: String, scope: ChatScope, error: TalkError) {
        val topic = (scope as? ChatScope.Topic)?.takeIf { error is TalkError.NotFound }
        for (repo in chatsOf(token)) if (topic == null || repo.chatScope == topic) repo.refused(error)
        if (topic == null) pinsIfCreated(token)?.clear()
        savedChats.refused(token, topic ?: ChatScope.All)
    }

    /** The room's history was deleted, as message [id] says: every view of it, also the ones not on screen. */
    internal fun historyCleared(token: String, id: Long) {
        for ((key, repo) in chats.value) if (key.first == token) repo.dropBefore(id)
        savedChats.cleared(token, id)
    }

    /** What the phone keeps of the conversations that are opened, for the next run of the app. */
    internal val savedChats = SavedChats(this)

    /** Keep the messages of this session's conversations in [keeper], and open them on what it has. Once, before any screen has the session. */
    fun keepMessages(keeper: MessageKeeper) = savedChats.start(keeper)

    /** The app leaves the screen: what waits to be kept is written now. */
    fun flushMessages() = savedChats.flush()

    /** The topics of [token] an earlier run kept messages of (id, title), for while the server's list cannot be had. */
    fun keptTopics(token: String): List<Pair<Long, String>> = savedChats.topics(token)

    private val feeds = MutableStateFlow<Map<String, RoomFeed>>(emptyMap())
    private val chats = MutableStateFlow<Map<Pair<String, ChatScope>, ChatRepository>>(emptyMap())
    private val topicRepos = MutableStateFlow<Map<String, TopicsRepository>>(emptyMap())
    private val pinRepos = MutableStateFlow<Map<String, PinsRepository>>(emptyMap())
    private val pollRepos = MutableStateFlow<Map<String, PollsRepository>>(emptyMap())
    private val unreadTrackers = MutableStateFlow<Map<String, UnreadTracker>>(emptyMap())

    private val _roomsWithTopics = MutableStateFlow<Set<String>>(emptySet())

    /**
     * Tokens of the rooms known to have topics. The room object does not say, so this is
     * collected from what passes by: a topic list that was loaded, a last message that is in
     * a topic, the topics the user follows. A room missing here may still have topics.
     */
    val roomsWithTopics: StateFlow<Set<String>> = _roomsWithTopics.asStateFlow()

    internal fun noteTopics(token: String, has: Boolean) {
        if (token.isEmpty()) return
        _roomsWithTopics.update { if (has) it + token else it - token }
    }

    /**
     * Told the user's notification level ([talq.core.model.NotificationLevel]) of topics
     * whenever the server reports them: a topic list that loaded, the followed topics, a level
     * the user just changed. Map: topic id -> level. Called on whatever thread the answer
     * arrived on. The app persists these so a push can be judged without asking the server.
     */
    var topicLevelListener: ((token: String, levels: Map<Long, Int>) -> Unit)? = null

    internal fun noteTopicLevels(token: String, levels: Map<Long, Int>) {
        if (token.isEmpty() || levels.isEmpty()) return
        topicLevelListener?.invoke(token, levels)
    }

    /** How much of each conversation's unread number sits in topics on Never (the grey badge). */
    val silencedUnread = SilencedUnread(this)

    /** Per-topic "seen" positions shared with the user's other devices (server app `talq_thread_read`). */
    val threadRead = ThreadReadSync(this)

    private val _unreadHere = MutableStateFlow<Map<String, UnreadState>>(emptyMap())

    /** What the unread trackers know, by room: the rooms opened (or looked through) in this session. */
    val unreadHere: StateFlow<Map<String, UnreadState>> = _unreadHere.asStateFlow()

    internal fun noteUnread(token: String, state: UnreadState) = _unreadHere.update { it + (token to state) }

    /** Topics are available on this server. When false, never show topic UI. */
    val supportsTopics: Boolean get() = capabilities.threads

    /** True when [actorId] is the signed-in user (for "my message" styling). */
    fun isMe(actorType: String, actorId: String): Boolean = actorType == "users" && actorId == user.userId

    /**
     * The chat of one room in one [scope]: the whole chat, one topic, or "General" (everything
     * that is in no topic). The same instance is returned for the same arguments, so state
     * survives navigation.
     */
    fun chat(token: String, scope: ChatScope = ChatScope.All): ChatRepository =
        getOrCreate(chats, token to scope) { ChatRepository(this, token, scope, feed(token)) }

    internal fun chatIfCreated(token: String, scope: ChatScope): ChatRepository? = chats.value[token to scope]

    internal fun chatsOf(token: String): List<ChatRepository> = chats.value.filterKeys { it.first == token }.values.toList()

    /** The topics of one room. */
    fun topics(token: String): TopicsRepository = getOrCreate(topicRepos, token) { TopicsRepository(this, token) }

    internal fun topicsIfCreated(token: String): TopicsRepository? = topicRepos.value[token]

    /** The pinned messages of one room. */
    fun pins(token: String): PinsRepository = getOrCreate(pinRepos, token) { PinsRepository(this, token) }

    internal fun pinsIfCreated(token: String): PinsRepository? = pinRepos.value[token]

    /** The polls of one room, as their cards show them. */
    fun polls(token: String): PollsRepository = getOrCreate(pollRepos, token) { PollsRepository(this, token) }

    internal fun pollsIfCreated(token: String): PollsRepository? = pollRepos.value[token]

    /** Per-topic unread counts of one room (the server only counts per room). */
    fun unread(token: String): UnreadTracker = getOrCreate(unreadTrackers, token) { UnreadTracker(this, token) }

    /** The room's unread tracker if something already made one; never creates it. */
    fun unreadIfCreated(token: String): UnreadTracker? = unreadTrackers.value[token]

    /** The rooms that have an unread tracker. */
    internal fun unreadTrackerTokens(): Set<String> = unreadTrackers.value.keys

    /**
     * A post is about to go into [token] while no screen shows it (a notification's Reply, the share sheet, a text
     * or file from earlier, an upload that outlived its screen): bring the room's unread tracker up to date first,
     * so [postedHere] knows what the post goes past. Waits [BEFORE_POST_MS] at most and never fails the post.
     * [fromScreen]: it was sent on a screen of the room; only that screen, still showing, keeps the tracker itself, and
     * only once the room's first scan has answered (a share opens the room before its file is up; a post right after
     * opening the room may go before that scan).
     */
    internal suspend fun beforePost(token: String, fromScreen: Boolean) {
        if (!supportsTopics) return
        if (fromScreen && onScreen(token) && unreadIfCreated(token)?.state?.value?.loaded == true) return
        // On the session's scope: what runs past the wait still finishes (a list reload cut off would stay "loading").
        val ready = scope.async {
            if (!rooms.refresh()) return@async
            val room = rooms.room(token) ?: return@async
            if (room.isFederated) return@async
            // Nothing unread: only a tracker that exists is looked at (no request), so it holds back nothing that
            // was read elsewhere since.
            val tracker = if (room.unreadMessages > 0) unread(token) else unreadIfCreated(token)
            tracker?.refresh()
            Unit
        }
        try {
            withTimeoutOrNull(BEFORE_POST_MS) { ready.await() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not known then: the post goes all the same.
        }
    }

    /** A post with outbox key [ref] goes out into [token] now: see [UnreadTracker.posting]. */
    internal fun posting(token: String, ref: String) {
        unreadIfCreated(token)?.posting(ref)
    }

    /**
     * The post with outbox key [ref] into [token] is in the chat as [m] (in the topic it was posted into) and the server
     * has it; [fromScreen]: it was made on a screen of the room, [knownNewest]: the room's newest message known then
     * ([newestKnown]). See [UnreadTracker.postedHere]. Null: it is not, or could not be read back.
     */
    internal fun postedHere(token: String, ref: String, m: ChatMessage?, fromScreen: Boolean, knownNewest: Long = 0L) {
        val tracker = unreadIfCreated(token) ?: return
        // Made on the room's screen only if that still shows the room as it lands: a text that waited for the network,
        // or a file that outlived its screen, may not pass what came while nobody looked.
        if (m == null) tracker.notPosting(ref) else tracker.postedHere(m, ref, fromScreen && onScreen(token), knownNewest)
    }

    /** A screen of [token] shows it now: a post made now is made there. */
    internal fun onScreen(token: String): Boolean = chatsOf(token).any { it.isLive }

    private fun feed(token: String): RoomFeed =
        getOrCreate(feeds, token) { RoomFeed(client, token, scope, waker, ::tryUnsent) { chatRefused(token, ChatScope.All, it) } }

    /**
     * The phone's network is usable again (the app's network watch). Every room feed that waits
     * after a failure polls now (a poll on its way is asked again), a first load that failed tries
     * again, and the conversation list's reload timer, while it runs, reloads now. Anything that
     * works carries on as it was. Texts that wait for a connection are tried again (see [TextOutbox]).
     */
    fun networkBack() {
        waker.wake()
        resend.open()
        for (outbox in textOutboxes.value.values) outbox.kick(networkBack = true)
    }

    /** Rooms being brought up to date by [prefetchChat]: token -> a push came meanwhile (go once more). */
    private val prefetching = MutableStateFlow<Map<String, Boolean>>(emptyMap())

    /**
     * A message for [token] is on its way to the user (a chat push): load the room's newest page
     * now, so a tap on the notification opens on it from memory instead of a spinner. Its tabs
     * loaded earlier that miss something of that page are brought up to date too (a tab not made
     * yet takes the whole chat's messages when it is made). A room on screen is live already and
     * is left alone. One run per room at a time; a push during it asks for one more after it.
     *
     * Every load goes through [ChatRepository.refresh], which pins the room's poll cursor before
     * its page (the no-gap rule in [RoomFeed]); opening the room pins it afresh.
     */
    fun prefetchChat(token: String) {
        if (token.isEmpty()) return
        var first = false
        prefetching.update { m ->
            first = token !in m
            m + (token to !first)
        }
        if (!first) return
        scope.launch {
            var done = false
            try {
                while (!done) {
                    bringUpToDate(token)
                    prefetching.update { m ->
                        done = m[token] != true
                        if (done) m - token else m + (token to false)
                    }
                }
            } finally {
                if (!done) prefetching.update { it - token }
            }
        }
    }

    private suspend fun bringUpToDate(token: String) {
        val whole = chat(token)
        if (whole.isLive || !whole.refresh()) return
        val fresh = whole.state.value.messages
        for ((key, repo) in chats.value) {
            if (key.first != token || key.second == ChatScope.All) continue
            if (!repo.isLive && repo.isBehind(fresh)) repo.refresh()
        }
    }

    private inline fun <K, V> getOrCreate(map: MutableStateFlow<Map<K, V>>, key: K, create: () -> V): V {
        while (true) {
            val current = map.value
            current[key]?.let { return it }
            val created = create()
            if (map.compareAndSet(current, current + (key to created))) return created
        }
    }

    /**
     * Sign out: drop the push subscription, revoke the app password on the server, clear the
     * stored credentials, stop everything. Server errors are ignored on purpose, signing out
     * must always work locally. False: the app password may still be good on the server.
     */
    suspend fun logout(store: CredentialStore? = null): Boolean {
        val revoked = client.signOff(pushMillis = 30_000)
        store?.clear()
        close()
        return revoked
    }

    /**
     * Run [block] for as long as the session lives, e.g. a write that must finish even though
     * the screen that started it is gone.
     */
    fun launch(block: suspend () -> Unit): Job = scope.launch { block() }

    /** Stop all polling and release the HTTP client. The session is unusable afterwards. */
    fun close() {
        scope.cancel()
        client.close()
    }

    companion object {
        /** How long a post waits for [beforePost]. */
        private const val BEFORE_POST_MS = 5_000L

        /**
         * Validate [credentials] against the server and build a session. Throws
         * [TalkError.Unauthorized] when the app password no longer works, [TalkError.Network]
         * when offline.
         *
         * [route]: the account's entry points (its organisation's other ways in to the same server); the
         * client's engine is made with it. Null: home only, exactly as without entry points. [race]: a restore
         * from the stored app password, whose first answer may come through a door ([firstAnswerThroughEntries])
         * while the route is on home; false for a fresh sign-in, which has just reached home through the Login
         * Flow (rule 17).
         */
        suspend fun open(
            credentials: Credentials,
            route: EntryRoute? = null,
            http: HttpClient = newTalkHttpClient(route = route),
            race: Boolean = true,
        ): TalkSession {
            val client = TalkClient(credentials, http, route)
            try {
                // No race on a door the route is already on (a re-open goes through it, with no switch line; the
                // back-home rules bring it home later), nor while the test override pins an entry (debug builds only).
                val (capabilities, user) =
                    if (race && route != null && route.points.hasDoors && route.pinned == null && route.state.value.active == 0) {
                        firstAnswerThroughEntries(client, route)
                    } else {
                        firstAnswer(client)
                    }
                return TalkSession(credentials.copy(server = client.serverUrl), client, capabilities, user)
            } catch (e: Throwable) {
                client.close()
                throw e
            }
        }

        /**
         * The account of [saved] before the server has answered for it: names, capabilities and addresses for
         * the screens that show the saved list, and [unsent], what an earlier run left unsent, for its rows.
         * It is nothing but that: its client sends nothing, its own list stays empty, and it takes up no unsent
         * text. The session [open] makes takes its place.
         */
        fun unchecked(credentials: Credentials, saved: SavedList, unsent: List<UnsentText>): TalkSession {
            val client = TalkClient(credentials, engine = null)
            val session = TalkSession(
                credentials.copy(server = client.serverUrl), client, saved.capabilities, saved.user, checked = false,
            )
            session._unsent.value = unsent.groupBy { it.token }.mapValues { (_, texts) -> texts.last().notSent() }
            return session
        }

        private fun UnsentText.notSent() = OutboxMessage(
            referenceId = referenceId,
            text = text,
            replyTo = null,
            threadId = threadId,
            status = OutboxStatus.FAILED,
            threadTitle = threadTitle,
            silent = silent,
            replyToId = replyTo,
        )

        /** [open] with whatever [store] holds; null when nobody is signed in. */
        suspend fun restore(store: CredentialStore): TalkSession? = store.load()?.let { open(it) }
    }
}

/** The conversation list. */
class RoomsRepository internal constructor(private val session: TalkSession) {
    /** Every conversation the server lists, as changed here: what [rooms] shows is this less what [hidden] hides. */
    private val _all = MutableStateFlow<List<Room>>(emptyList())
    private val _rooms = MutableStateFlow<List<Room>>(emptyList())
    /** The user's own debug-log room (see [DebugRoomRule]); null hides nothing. */
    private val hidden = MutableStateFlow<DebugRoomRule?>(null)
    private val _namedHidden = MutableStateFlow<String?>(null)
    private val _state = MutableStateFlow(LoadState())
    private var autoJob: Job? = null
    private var askedFollowedTopics = false

    // Reloads can be answered out of order (the auto refresh, push-triggered reloads, a pull), and
    // a "mark read" echoed while one is on its way is newer than its answer. One clock orders
    // them all: a reload's list is shown only if no later-sent reload's list is, and keeps the
    // read echoes made after it was sent; its error is shown only if nothing sent later has
    // answered, and a success clears only an error from a reload sent before it. Without this
    // the open conversation beside the list (wide layout) showed its unread badge again after
    // it had been read, and a stale answer could hide a newer failure (a 401) or show one.
    private val clock = MutableStateFlow(0L)
    /** Guards the step from "is this answer the newest" to showing it, and [shownFrom]/[errorFrom]. */
    private val publish = Mutex()
    /** [clock] when the reload whose list is shown was sent. */
    private var shownFrom = -1L
    /** [clock] when the reload whose error is in [state] was sent. */
    private var errorFrom = -1L
    /** Read echoes not yet known to be in a reload's answer, by token. */
    private val echoes = MutableStateFlow<Map<String, ReadEcho>>(emptyMap())
    /** What the user changed of a conversation here, not yet known to be in a reload's answer, oldest first. */
    private val changes = MutableStateFlow<List<OwnChange>>(emptyList())

    /**
     * All conversations, most recent activity first, but the user's own debug-log room ([hide]): THE source of every
     * list, count, picker, badge and shortcut of the app, so that room is shown nowhere.
     */
    val rooms: StateFlow<List<Room>> = _rooms.asStateFlow()
    val state: StateFlow<LoadState> = _state.asStateFlow()

    /**
     * Every conversation, the hidden one included, as the server listed it: only for finding the debug-log room
     * (DebugLogRoom.kt). Nothing that shows or counts rooms may read this.
     */
    internal val all: StateFlow<List<Room>> = _all.asStateFlow()

    /** A conversation as [rooms] has it: a hidden one is not found (so nothing, [RoomActions.wroteIn] included, acts on it). */
    fun room(token: String): Room? = _rooms.value.firstOrNull { it.token == token }

    /** [token] is in the full list and [hide]'s rule hides it (a push about it shows nothing). */
    fun hides(token: String): Boolean {
        val rule = hidden.value ?: return false
        return _all.value.any { it.token == token && rule.hides(it) }
    }

    /**
     * The token of the room [hide]'s rule hides by name, owner and archive ([DebugRoomRule.namedHiddenRoom]), else
     * null: for the app to keep when it has none stored, so a process a push started, with no list yet, drops it too.
     */
    val namedHidden: StateFlow<String?> = _namedHidden.asStateFlow()

    /**
     * What [rooms] leaves out from now on: the user's own debug-log room as [rule] tells it (null: nothing). The one
     * place where it is hidden; set by the app before the session's first list and again whenever the rule changes.
     */
    fun hide(rule: DebugRoomRule?) {
        hidden.value = rule
        show()
    }

    /**
     * [rooms] = [all] less what [hidden] hides. Written again until it matches what both hold after the write: two
     * threads changing the list at once never leave an older list (or an older rule) shown.
     */
    private fun show() {
        while (true) {
            val all = _all.value
            val rule = hidden.value
            _rooms.value = if (rule == null || !rule.hidesOwnRoom) all else all.filterNot { rule.hides(it) }
            _namedHidden.value = rule?.takeIf { it.hidesOwnRoom }?.namedHiddenRoom(all)?.token
            if (_all.value === all && hidden.value === rule) return
        }
    }

    /** Reload from the server. Returns false (and sets [state].error) on failure. */
    suspend fun refresh(): Boolean {
        val failing = _state.value.error is TalkError.Network
        _state.update { it.copy(loading = true) }
        val sentAt = clock.updateAndGet { it + 1 }
        return try {
            // With the other person's presence on one-to-one rooms (noStatusUpdate stays on:
            // loading the list must not make this account look online).
            val list = session.client.rooms(includeStatus = true).sortedByDescending { it.lastActivity }
            val newest = publish.withLock {
                if (sentAt < shownFrom) {
                    // A reload sent later has already been answered: this answer is older and
                    // has nothing to add (not even clearing an error).
                    _state.update { it.copy(loading = false) }
                    return@withLock false
                }
                shownFrom = sentAt
                // Echoes from before this reload was sent are in its answer; later ones are not.
                echoes.update { all -> all.filterValues { it.at > sentAt } }
                changes.update { all -> all.filter { it.at > sentAt } }
                _all.update {
                    val newer = echoes.value
                    val own = changes.value
                    list.mapNotNull { room ->
                        val read = newer[room.token]?.let { room.withEcho(it) } ?: room
                        own.fold<OwnChange, Room?>(read) { r, c -> if (r != null && r.token == c.token) c.change(r) else r }
                    }
                }
                show()
                // An error from a reload sent after this one is newer than this success: kept.
                _state.update { if (sentAt > errorFrom) LoadState(loaded = true) else it.copy(loaded = true, loading = false) }
                true
            }
            if (newest) {
                noteTopics(list)
                session.dropUnsentOfGoneRooms(list)
                session.threadRead.listShown()
            }
            // The server answers again: what could not be sent may go.
            if (failing) session.tryUnsent()
            true
        } catch (e: TalkError) {
            publish.withLock {
                if (sentAt > shownFrom && sentAt > errorFrom) {
                    errorFrom = sentAt
                    _state.update { it.copy(loading = false, error = e) }
                } else {
                    // A reload sent later has already answered (or failed): this failure is old news.
                    _state.update { it.copy(loading = false) }
                }
            }
            false
        }
    }

    /** Refresh now and then every [intervalMillis] until [stopAutoRefresh]. Idempotent. */
    fun startAutoRefresh(intervalMillis: Long = 30_000) {
        if (autoJob?.isActive == true) return
        autoJob = session.scope.launch {
            while (isActive) {
                val wakes = session.waker.mark()
                refresh()
                // At once when the network is usable again (also while the reload was on its way).
                session.waker.pause(intervalMillis, since = wakes)
            }
        }
    }

    /** Feed [TalkSession.roomsWithTopics] from the list, and once from the followed topics. */
    private fun noteTopics(list: List<Room>) {
        if (!session.supportsTopics) return
        for (room in list) if (room.lastMessageTopicId != 0L) session.noteTopics(room.token, true)
        session.silencedUnread.recheck()
        if (askedFollowedTopics) return
        askedFollowedTopics = true
        session.scope.launch {
            try {
                // One request for all rooms; a room per room question would be one each.
                val followed = session.client.subscribedThreads()
                followed.forEach { session.noteTopics(it.thread.roomToken, true) }
                followed.groupBy { it.thread.roomToken }.forEach { (token, list) ->
                    session.noteTopicLevels(token, list.associate { it.id to it.attendee.notificationLevel })
                }
            } catch (e: TalkError) {
                askedFollowedTopics = false
            }
        }
    }

    fun stopAutoRefresh() {
        autoJob?.cancel()
        autoJob = null
    }

    /**
     * Local echo of a successful "mark read", so the badge drops without a round trip. [left]: the
     * server's own unread numbers right after the move (its answer), for a room read only partly.
     */
    internal fun applyRead(token: String, lastReadMessage: Long, left: ReadLeft? = null) {
        val at = clock.updateAndGet { it + 1 }
        echoes.update { all ->
            val earlier = all[token]
            val echo = when {
                earlier == null || earlier.exactUpTo != null || lastReadMessage > earlier.marker -> ReadEcho(lastReadMessage, at, left)
                lastReadMessage == earlier.marker -> ReadEcho(lastReadMessage, at, left ?: earlier.left)
                else -> earlier.copy(at = at)
            }
            all + (token to echo)
        }
        _all.update { list -> list.map { if (it.token == token) it.withRead(lastReadMessage, left) else it } }
        show()
    }

    /**
     * The user's own "Mark as read" / "Mark as unread" in the list, as the server answered it: the marker
     * (it may have gone back) and the numbers as they are, true up to message [exactUpTo] (a row that
     * already shows a newer one keeps its own: the list knows more).
     */
    internal fun applyMarker(token: String, marker: Long, left: ReadLeft, exactUpTo: Long) {
        val echo = ReadEcho(marker, clock.updateAndGet { it + 1 }, left, exactUpTo)
        echoes.update { it + (token to echo) }
        _all.update { list -> list.map { if (it.token == token) it.withEcho(echo) else it } }
        show()
    }

    /**
     * The user changed something of conversation [token] here: shown at once, and kept over the answers of
     * reloads sent before this. Null from [change]: the conversation is no longer the user's.
     */
    internal fun applyOwn(token: String, change: (Room) -> Room?) {
        val own = OwnChange(token, clock.updateAndGet { it + 1 }, change)
        changes.update { it + own }
        _all.update { list -> list.mapNotNull { if (it.token == token) change(it) else it } }
        show()
    }

    private fun Room.withEcho(echo: ReadEcho): Room = when {
        echo.exactUpTo == null || echo.left == null -> withRead(echo.marker, echo.left)
        // Its numbers; the marker is where it was put, not where an older answer has it.
        (lastMessage?.id ?: 0L) > echo.exactUpTo -> if (lastReadMessage < echo.marker) copy(lastReadMessage = echo.marker) else this
        else -> copy(
            lastReadMessage = echo.marker,
            unreadMessages = maxOf(0, echo.left.unread),
            unreadMention = echo.left.mention,
            unreadMentionDirect = echo.left.direct,
        )
    }

    /**
     * Caught up: nothing unread. Partly read: the server's numbers from [left] where it gave them,
     * never more than shown (only ever lower; the next reload has the truth). Else only the marker.
     */
    private fun Room.withRead(marker: Long, left: ReadLeft? = null): Room {
        if (lastReadMessage >= marker) return this
        val caughtUp = marker >= (lastMessage?.id ?: 0L)
        return when {
            caughtUp -> copy(lastReadMessage = marker, unreadMessages = 0, unreadMention = false, unreadMentionDirect = false)
            left != null -> copy(
                lastReadMessage = marker,
                unreadMessages = minOf(unreadMessages, maxOf(0, left.unread)),
                unreadMention = unreadMention && left.mention,
                unreadMentionDirect = unreadMentionDirect && left.direct,
            )
            else -> copy(lastReadMessage = marker)
        }
    }
}

/** What is still unread in a room right after its read marker moved, as the server answered the move. */
internal data class ReadLeft(val unread: Int, val mention: Boolean, val direct: Boolean)

/**
 * A "mark read" echo: the marker, [RoomsRepository]'s clock when it was made, and the numbers after it.
 * [exactUpTo]: see [RoomsRepository.applyMarker]; null for the echo of reading.
 */
private data class ReadEcho(val marker: Long, val at: Long, val left: ReadLeft?, val exactUpTo: Long? = null)

/** See [RoomsRepository.applyOwn]. */
private class OwnChange(val token: String, val at: Long, val change: (Room) -> Room?)
