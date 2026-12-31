package talq.app.car

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.media.CarAudioRecord
import androidx.car.app.messaging.model.CarMessage
import androidx.car.app.messaging.model.ConversationCallback
import androidx.car.app.messaging.model.ConversationItem
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.car.app.model.CarText
import androidx.car.app.model.ForegroundCarColorSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.LongMessageTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.ParkedOnlyOnClickListener
import androidx.car.app.model.Row
import androidx.car.app.model.Tab
import androidx.car.app.model.TabContents
import androidx.car.app.model.TabTemplate
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.core.app.Person
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import talq.app.AppContainer
import talq.app.R
import talq.app.SessionState
import talq.app.appContainer
import talq.app.call.CallActivity
import talq.app.call.CallController
import talq.app.call.CallLog
import talq.app.files.RecordingState
import talq.app.files.VoiceInput
import talq.app.files.VoiceRecordException
import talq.app.ui.common.UiLocale
import talq.app.ui.common.clockPattern
import talq.app.ui.message.plainPreview
import talq.core.TalkError
import talq.core.call.callOffered
import talq.core.model.ChatMessage
import talq.core.model.Room
import talq.core.model.VoicePlace
import talq.core.repo.TalkSession
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * TalQ in Android Auto's app list: the latest calls, a tap calls back; and the latest chats, which the car reads out and
 * answers by voice. Android Auto shows an app's calls on its own call screen only when the app has a service of the
 * CALLING category; that screen covers this one while a call runs.
 */
class TalqCarService : CarAppService() {
    /** Only Google's own car hosts may connect. */
    override fun createHostValidator(): HostValidator =
        HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = HomeScreen(carContext)
    }
}

/**
 * Two tabs, Calls and Chats. Which rows a tab has and their order are picked when it comes up and then stay: the car allows
 * only a few changes of a list before the user does something. Names of chats marked sensitive never show, and none at
 * all while the app has a lock.
 */
private class HomeScreen(context: CarContext) : Screen(context) {
    private val container = context.appContainer
    private val texts = CarTexts(context, container)
    private var session: TalkSession? = null
    private var tab: String? = null
    private var calls: List<CallRow>? = null
    private var chats: List<ChatRow>? = null
    private var message: String? = null

    /** One row of Calls. Its name stays as it was picked; [text] follows (the car takes that as the same list). */
    private data class CallRow(val token: String, val name: String, val picture: CarIcon, val last: CallLog.Entry, val text: CharSequence)

    /** One row of Chats; [messages] are what the car reads out, oldest first, all of topic [topicId] (0 = none). */
    private class ChatRow(val token: String, val name: String, val group: Boolean, val picture: CarIcon, val seen: Seen, val topicId: Long, val messages: List<ChatMessage>)

    /** What a chat's messages were read for: the same again needs no new request. */
    private data class Seen(val last: Long, val unread: Int, val marker: Long)

    init {
        lifecycleScope.launch { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { load() } }
    }

    private suspend fun load() {
        combine(container.sessionState, container.appLock.enabled) { state, lock -> state to lock }.collectLatest { (state, lock) ->
            when {
                lock -> say("The app lock is on, so your chats don't show here. Calls and messages still come in.")
                state is SessionState.SignedIn -> pick(state.session)
                state is SessionState.SignedOut -> say("Sign in to TalQ on the phone first.")
                state is SessionState.Unreachable -> say("The server can't be reached right now.")
                else -> Unit
            }
        }
    }

    private suspend fun pick(account: TalkSession) {
        if (session !== account) {
            calls = null
            chats = null
        }
        if (!account.rooms.state.value.loaded) withTimeoutOrNull(LIST_WAIT_MS) { account.rooms.state.first { it.loaded } } else account.rooms.refresh()
        session = account
        message = null
        calls = pickCalls(account)
        if (tab == null) tab = if (calls.isNullOrEmpty()) CHATS else CALLS
        invalidate()
        chats = pickChats(account)
        invalidate()
        // Calls made on other devices; what is new comes through follow().
        container.callHistory.catchUp(account)
        follow(account)
    }

    private fun limit(): Int = carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)

    /** The latest call of each conversation that can still be called. */
    private suspend fun pickCalls(account: TalkSession): List<CallRow> {
        val now = System.currentTimeMillis() / 1000
        return container.callLog.entries.value.distinctBy { it.token }.mapNotNull { entry ->
            val room = account.rooms.room(entry.token)?.takeIf { it.showable && it.displayName.isNotBlank() && callOffered(it, hasHpb = true, nowSeconds = now) }
            room?.let { it to entry }
        }.take(limit()).map { (room, entry) -> CallRow(room.token, room.displayName, picture(account, room), entry, texts.call(entry, room)) }
    }

    private suspend fun pickChats(account: TalkSession): List<ChatRow> = coroutineScope {
        val old = chats.orEmpty().associateBy { it.token }
        account.rooms.rooms.value.filter { it.showable && it.displayName.isNotBlank() }.take(minOf(limit(), MAX_CHATS))
            .map { room -> async { chatRow(account, room, old[room.token]) } }.awaitAll()
    }

    /** [old] is the row as it stands: its name and picture stay, and its messages when nothing changed. */
    private suspend fun chatRow(account: TalkSession, room: Room, old: ChatRow?): ChatRow {
        val seen = Seen(room.lastMessage?.id ?: 0L, room.unreadMessages, room.lastReadMessage)
        if (old != null && old.seen == seen) return old
        val last = room.lastMessage?.takeIf { texts.told(it) }
        var messages = listOfNotNull(last)
        // The list has only the newest one, and that can be a notice such as "call ended".
        if (last == null || room.unreadMessages > 1) {
            val page = try {
                withTimeoutOrNull(REQUEST_MS) { account.client.history(room.token, limit = PAGE) }?.messages.orEmpty()
            } catch (_: TalkError) {
                emptyList()
            }
            val told = page.filter { texts.told(it) }
            // One topic: the answer, and what counts as read, are about that one.
            if (told.isNotEmpty()) messages = told.filter { it.topicId == told.last().topicId }.takeLast(READ_OUT)
        }
        return ChatRow(
            room.token, old?.name ?: room.displayName, !room.isOneToOne, old?.picture ?: picture(account, room), seen,
            messages.lastOrNull()?.topicId ?: 0L, messages,
        )
    }

    /** New messages, a call that starts or ends. */
    private suspend fun follow(account: TalkSession): Unit = coroutineScope {
        // A call of ours is over: the list does not know yet.
        launch { container.calls.current.drop(1).collect { if (it == null) account.rooms.refresh() } }
        launch {
            container.callLog.entries.drop(1).collectLatest {
                calls = pickCalls(account)
                invalidate()
            }
        }
        account.rooms.rooms.collectLatest { all ->
            // Gone, archived or marked sensitive since: its row goes too.
            val listed = all.filter { it.showable }.associateBy { it.token }
            val newCalls = calls?.mapNotNull { row -> listed[row.token]?.let { room -> texts.call(row.last, room).let { if (it.toString() == row.text.toString()) row else row.copy(text = it) } } }
            if (newCalls != calls) {
                calls = newCalls
                invalidate()
            }
            val old = chats ?: return@collectLatest
            val new = coroutineScope { old.mapNotNull { row -> listed[row.token]?.let { async { chatRow(account, it, row) } } }.awaitAll() }
            if (new != old) {
                chats = new
                invalidate()
            }
        }
    }

    private fun say(text: String) {
        session = null
        calls = null
        chats = null
        message = text
        invalidate()
    }

    override fun onGetTemplate(): Template {
        message?.let { return MessageTemplate.Builder(it).setTitle("TalQ").setHeaderAction(Action.APP_ICON).build() }
        val account = session
        val shown = tab
        if (account == null || shown == null) return TabTemplate.Builder(tabs).setHeaderAction(Action.APP_ICON).setLoading(true).build()
        return TabTemplate.Builder(tabs)
            .setHeaderAction(Action.APP_ICON)
            .addTab(Tab.Builder().setTitle("Calls").setIcon(icon(R.drawable.ic_car_calls)).setContentId(CALLS).build())
            .addTab(Tab.Builder().setTitle("Chats").setIcon(icon(R.drawable.ic_car_chats)).setContentId(CHATS).build())
            .setActiveTabContentId(shown)
            .setTabContents(TabContents.Builder(if (shown == CALLS) callList() else chatList(account)).build())
            .build()
    }

    private val tabs = object : TabTemplate.TabCallback {
        override fun onTabSelected(tabContentId: String) {
            tab = tabContentId
            invalidate()
            // The user did something: the rows may move now.
            val account = session ?: return
            lifecycleScope.launch {
                if (tabContentId == CALLS) calls = pickCalls(account) else chats = pickChats(account)
                if (session === account) invalidate()
            }
        }
    }

    private fun callList(): Template {
        val rows = calls ?: return ListTemplate.Builder().setLoading(true).build()
        val items = ItemList.Builder().setNoItemsMessage("No calls yet. The calls you make and get on this phone show here.")
        for (row in rows) {
            items.addItem(
                Row.Builder().setTitle(row.name).addText(row.text).setImage(row.picture, Row.IMAGE_TYPE_LARGE).setOnClickListener { callBack(row.token) }.build(),
            )
        }
        return ListTemplate.Builder().setSingleList(items.build()).build()
    }

    private fun chatList(account: TalkSession): Template {
        val rows = chats ?: return ListTemplate.Builder().setLoading(true).build()
        val items = ItemList.Builder().setNoItemsMessage("No chats yet.")
        for (row in rows) items.addItem(conversation(account, row))
        return ListTemplate.Builder().setSingleList(items.build()).build()
    }

    private fun conversation(account: TalkSession, row: ChatRow): ConversationItem {
        val me = Person.Builder().setName("You").setKey("me").build()
        val said = row.messages.map { m ->
            val own = account.isMe(m.actorType, m.actorId)
            CarMessage.Builder()
                // Nobody = the user.
                .setSender(if (own) null else Person.Builder().setName(texts.author(m)).setKey("${m.actorType}/${m.actorId}").build())
                .setBody(CarText.create(texts.body(m).replace(BREAKS, " ")))
                .setReceivedTimeEpochMillis(m.timestamp * 1000)
                .setRead(own || m.id <= row.seen.marker)
                .build()
        }.ifEmpty {
            // The car wants at least one.
            listOf(CarMessage.Builder().setSender(null).setBody(CarText.create("No messages yet")).setReceivedTimeEpochMillis(0L).setRead(true).build())
        }
        return ConversationItem.Builder(row.token, CarText.create(row.name), me, said, answers(account, row))
            .setIcon(row.picture)
            .setGroupConversation(row.group)
            .addAction(Action.Builder().setIcon(icon(R.drawable.ic_car_open)).setOnClickListener { open(row.token) }.build())
            .build()
    }

    private fun answers(account: TalkSession, row: ChatRow) = object : ConversationCallback {
        override fun onMarkAsRead() {
            val newest = row.messages.lastOrNull()?.id ?: return
            if (allowed(container, account, row.token) == null) return
            container.scope.launch { container.messageActions.heard(account, row.token, row.topicId, newest) }
        }

        override fun onTextReply(replyText: String) {
            val room = allowed(container, account, row.token)
            if (room == null || !room.takesPosts(account.capabilities, System.currentTimeMillis() / 1000)) return toast("You can't write in this chat.")
            // Beyond this screen's life: what was said must go out.
            container.scope.launch {
                if (!container.messageActions.say(account, row.token, row.topicId, replyText)) toast("Not sent yet. TalQ tries again.")
            }
        }
    }

    private fun toast(text: String) = CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()

    private fun callBack(token: String) {
        val account = session ?: return
        callOrAsk(carContext, container, account, token)
    }

    private fun open(token: String) {
        val account = session ?: return
        if (allowed(container, account, token) != null) screenManager.push(ChatPage(carContext, account, token, texts))
    }

    private fun icon(id: Int): CarIcon = CarIcon.Builder(IconCompat.createWithResource(carContext, id)).build()

    private suspend fun picture(account: TalkSession, room: Room): CarIcon {
        val picture = container.shortcuts.pictureOf(account, room)
        val out = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        val r = picture.width / 2f
        Canvas(out).drawCircle(r, r, r, paint)
        return CarIcon.Builder(IconCompat.createWithBitmap(out)).build()
    }

    private companion object {
        const val CALLS = "calls"
        const val CHATS = "chats"
        const val LIST_WAIT_MS = 15_000L
        const val REQUEST_MS = 8_000L

        /** Google asks for 5 to 10 chats, and for a few messages of each. */
        const val MAX_CHATS = 10
        const val PAGE = 30
        const val READ_OUT = 10

        /** The car shows a message in the list as it is: line breaks would leave room for two chats. */
        val BREAKS = Regex("\\s*\\n\\s*")
    }
}

/**
 * One chat to read: its messages, newest first (the car opens a page at its top). The car itself shows the text only while
 * parked, and "Older" works only then; Call, in the page's header, always does. Reading here marks nothing as read.
 */
private class ChatPage(context: CarContext, private val account: TalkSession, private val token: String, private val texts: CarTexts) : Screen(context) {
    private val container = context.appContainer
    private val messages = sortedMapOf<Long, ChatMessage>()

    /** Where the next older page starts; 0 = there is none. */
    private var next = 0L
    private var loading = true
    private var failed = false

    init {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(container.sessionState, container.appLock.enabled, account.rooms.rooms) { _, _, _ -> allowed(container, account, token)?.let { it.lastMessage?.id ?: 0L } }
                    .distinctUntilChanged()
                    .collectLatest { if (it == null) screenManager.remove(this@ChatPage) else load(0L) }
            }
        }
        lifecycleScope.launch { account.rooms.rooms.map { account.rooms.room(token)?.hasCall }.distinctUntilChanged().drop(1).collect { invalidate() } }
        // A call of ours is over: the list does not know yet (the screen below does not ask while this one is open).
        lifecycleScope.launch { container.calls.current.drop(1).collect { if (it == null) account.rooms.refresh() } }
    }

    /** The page before message [from], 0 = the newest one. Notices are left out, so one page can hold nothing to show. */
    private suspend fun load(from: Long) {
        loading = true
        failed = false
        val first = messages.isEmpty()
        val before = messages.size
        var at = from
        try {
            for (round in 1..ROUNDS) {
                val page = account.client.history(token, at, PAGE)
                page.messages.filter { texts.told(it) }.forEach { messages[it.id] = it }
                at = page.lastGiven ?: 0L
                if (from != 0L || first) next = at
                if (at == 0L || messages.size > before) break
            }
        } catch (_: TalkError) {
            failed = true
        }
        loading = false
        invalidate()
    }

    override fun onGetTemplate(): Template {
        val room = allowed(container, account, token)
            ?: return MessageTemplate.Builder("This chat doesn't show here.").setTitle("TalQ").setHeaderAction(Action.BACK).build()
        if (loading && messages.isEmpty()) return MessageTemplate.Builder("Loading").setTitle(room.displayName).setHeaderAction(Action.BACK).setLoading(true).build()
        val text = when {
            messages.isNotEmpty() -> texts.page(messages.values.reversed(), account)
            failed -> "The messages can't be loaded right now."
            else -> "No messages yet."
        }
        val page = LongMessageTemplate.Builder(text).setTitle(room.displayName).setHeaderAction(Action.BACK)
        val now = System.currentTimeMillis() / 1000
        val strip = ActionStrip.Builder()
        val speaks = account.capabilities.voiceMessages && account.capabilities.attachments.allowed && !room.isFederated && room.takesPosts(account.capabilities, now)
        if (speaks) {
            val mic = CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_car_mic)).build()
            strip.addAction(Action.Builder().setIcon(mic).setOnClickListener { speak() }.build())
        }
        val calls = callOffered(room, hasHpb = true, nowSeconds = now)
        if (calls) {
            strip.addAction(Action.Builder().setTitle(if (room.hasCall) "Join" else "Call").setOnClickListener { callOrAsk(carContext, container, account, token) }.build())
        }
        if (speaks || calls) page.setActionStrip(strip.build())
        if (failed || (next != 0L && messages.size < MOST)) {
            page.addAction(
                Action.Builder().setTitle(if (failed) "Try again" else "Older messages").setOnClickListener(
                    ParkedOnlyOnClickListener.create { if (!loading) lifecycleScope.launch { load(if (messages.isEmpty()) 0L else next) } },
                ).build(),
            )
        }
        return page.build()
    }

    /** A voice message, into the topic of the newest message, as an answer by voice goes. */
    private fun speak() {
        val room = allowed(container, account, token) ?: return
        val place = VoicePlace(token, messages.values.lastOrNull()?.topicId ?: 0L)
        val screen = VoiceScreen(carContext, account, room.displayName, place)
        val problem = screen.record()
        if (problem != null) CarToast.makeText(carContext, problem, CarToast.LENGTH_LONG).show() else screenManager.push(screen)
    }

    private companion object {
        const val PAGE = 40
        const val ROUNDS = 3

        /** The whole text goes to the car in one piece. */
        const val MOST = 300
    }
}

/**
 * A voice message with the car's microphone. While it records, Android Auto lays its own microphone sign over the screen and
 * any tap ends the recording; then this screen asks. It goes only on Send: leaving any other way drops it.
 */
private class VoiceScreen(context: CarContext, private val account: TalkSession, private val name: String, private val place: VoicePlace) : Screen(context) {
    private val container = context.appContainer
    private var done = false

    /** Its length once it is recorded, null while it records. */
    private var recorded: Long? = null

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                if (!done) {
                    drop()
                    say("The voice message was not sent.")
                }
            }
        })
        lifecycleScope.launch {
            combine(container.sessionState, container.appLock.enabled, account.rooms.rooms) { _, _, _ -> allowed(container, account, place.token) }.first { it == null }
            drop()
        }
    }

    /** Starts recording. Null = it runs, else why not. */
    fun record(): String? {
        if (!CallActivity.granted(carContext, Manifest.permission.RECORD_AUDIO)) return "Allow the microphone for TalQ on the phone first."
        val problem = container.voiceMessages.start(account, place, name, "", holding = false, input = { CarMicrophone(carContext) }, say = ::say)
        if (problem != null) return problem
        lifecycleScope.launch {
            // Idle: it failed, was too short, or the conversation is gone; that was said already.
            container.voiceMessages.state.first { state ->
                if (state is RecordingState.Recording && state.over && recorded == null) {
                    recorded = state.elapsedMillis
                    invalidate()
                }
                state is RecordingState.Idle
            }
            if (!done) {
                done = true
                screenManager.remove(this@VoiceScreen)
            }
        }
        return null
    }

    private fun drop() {
        if (done) return
        done = true
        container.voiceMessages.cancel()
        screenManager.remove(this)
    }

    private fun send() {
        if (done) return
        done = true
        container.voiceMessages.stop(place)
        say("Sending the voice message…")
        screenManager.remove(this)
    }

    private fun say(text: String) = CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()

    override fun onGetTemplate(): Template {
        val length = recorded
        val mic = CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_car_mic)).setTint(if (length == null) CarColor.RED else CarColor.DEFAULT).build()
        val page = MessageTemplate.Builder(if (length == null) "Speak now. Tap the screen when you are done." else "Voice message, ${length / 60_000}:${"%02d".format(length / 1000 % 60)}. Send it?")
            .setTitle(name).setIcon(mic).setHeaderAction(Action.BACK)
        if (length == null) {
            page.addAction(Action.Builder().setTitle("Done").setOnClickListener { container.voiceMessages.finish() }.build())
        } else {
            page.addAction(Action.Builder().setTitle("Send").setBackgroundColor(CarColor.PRIMARY).setFlags(Action.FLAG_PRIMARY).setOnClickListener { send() }.build())
        }
        return page.addAction(Action.Builder().setTitle("Cancel").setOnClickListener { drop() }.build()).build()
    }
}

/** The car's microphone, through Android Auto: the phone's own is not used, so it also works with the phone locked. */
@SuppressLint("MissingPermission")
private class CarMicrophone(context: CarContext) : VoiceInput {
    override val rate = CarAudioRecord.AUDIO_CONTENT_SAMPLING_RATE
    private val audio = try {
        CarAudioRecord.create(context).apply { startRecording() }
    } catch (e: RuntimeException) {
        throw VoiceRecordException("The car's microphone can't be used right now.", e)
    }

    override fun read(into: ByteArray): Int {
        // Negative: the user tapped the car's microphone sign.
        return try {
            audio.read(into, 0, minOf(into.size, CarAudioRecord.AUDIO_CONTENT_BUFFER_SIZE))
        } catch (e: RuntimeException) {
            throw VoiceRecordException("Recording stopped: the microphone failed.", e)
        }
    }

    override fun close() {
        runCatching { audio.stopRecording() }
    }
}

/** The words for calls and messages in the car. */
private class CarTexts(private val context: CarContext, private val container: AppContainer) {
    /** Something somebody wrote: no notices, nothing deleted. */
    fun told(m: ChatMessage): Boolean = !m.isSystem && !m.deleted && body(m).isNotBlank()

    fun author(m: ChatMessage): String = m.actorDisplayName.ifBlank { "Guest" }

    /** [m] in plain words, as they are also read out: line breaks stay, markdown does not. */
    fun body(m: ChatMessage): String {
        val sets = container.stickers.sets.value
        container.stickers.shown(m.referenceId, m.message, sets)?.let { key -> container.stickers.find(key, sets)?.let { return "Sticker: ${it.name}" } }
        val kind = when {
            m.isVoiceMessage -> "Voice message"
            m.isImage -> "Photo"
            m.isVideo -> "Video"
            m.file != null -> "File: ${m.fileName}"
            m.poll != null -> return "Poll: ${m.poll?.name}"
            m.location != null -> return "Location: ${m.location?.name}"
            else -> null
        }
        val text = plainPreview(if (kind != null) m.caption else m.message, m.parameters, m.markdown, oneLine = false)
        return listOfNotNull(kind, text.ifBlank { null }).joinToString("\n")
    }

    /** "Missed · 15:40". */
    fun call(entry: CallLog.Entry, room: Room): CharSequence {
        if (room.hasCall) return "Call in progress"
        val words = when (entry.kind) {
            CallLog.Kind.PLACED -> "↗ You called"
            CallLog.Kind.UNANSWERED -> "↗ No answer"
            CallLog.Kind.JOINED -> "↙ You joined"
            CallLog.Kind.ANSWERED -> "↙ Answered"
            CallLog.Kind.MISSED -> "↙ Missed"
            CallLog.Kind.DECLINED -> "↙ Declined"
        }
        val at = Instant.ofEpochMilli(entry.at).atZone(ZoneId.systemDefault())
        val today = LocalDate.now()
        val time = if (at.toLocalDate() == today) at.format(clock()) else day(at.toLocalDate(), today)
        val line = SpannableString("$words · $time")
        if (entry.kind == CallLog.Kind.MISSED) line.setSpan(ForegroundCarColorSpan.create(CarColor.RED), 0, words.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return line
    }

    /** [messages] newest first, under the day they were written. */
    fun page(messages: List<ChatMessage>, account: TalkSession): String = buildString {
        val today = LocalDate.now()
        var shown: LocalDate? = null
        for (m in messages) {
            val at = Instant.ofEpochSecond(m.timestamp).atZone(ZoneId.systemDefault())
            if (at.toLocalDate() != shown) {
                shown = at.toLocalDate()
                append("— ").append(day(at.toLocalDate(), today)).append(" —\n\n")
            }
            append(if (account.isMe(m.actorType, m.actorId)) "You" else author(m)).append(", ").append(at.format(clock())).append('\n')
            append(body(m)).append("\n\n")
        }
    }.trim()

    private fun clock() = DateTimeFormatter.ofPattern(clockPattern(context), UiLocale)

    private fun day(day: LocalDate, today: LocalDate): String = when (day) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "d MMM" else "d MMM yyyy", UiLocale))
    }
}

/** One person is called at once; a group is asked about first, because the call rings everyone in it. */
private fun Screen.callOrAsk(context: CarContext, container: AppContainer, account: TalkSession, token: String) {
    val room = allowed(container, account, token) ?: return
    if (room.isOneToOne) call(context, account, room) else screenManager.push(GroupScreen(context, account, room.token))
}

/** A chat's name may show in the car. */
private val Room.showable: Boolean get() = !isArchived && !isSensitive

/** The chat [token] as it is now; null when nothing of it may show (the app lock, signed out, sensitive, archived, gone). */
private fun allowed(container: AppContainer, account: TalkSession, token: String): Room? =
    if (container.appLock.enabled.value || container.session !== account) null else account.rooms.room(token)?.takeIf { it.showable }

private class GroupScreen(context: CarContext, private val account: TalkSession, private val token: String) : Screen(context) {
    private val container = context.appContainer

    init {
        // Not allowed any more while it shows: back to the list, which then says why.
        lifecycleScope.launch {
            combine(container.sessionState, container.appLock.enabled, account.rooms.rooms) { _, _, _ -> allowed(container, account, token) }
                .first { it == null }
            screenManager.remove(this@GroupScreen)
        }
    }

    override fun onGetTemplate(): Template {
        val room = allowed(container, account, token)
            ?: return MessageTemplate.Builder("This chat doesn't show here.").setTitle("TalQ").setHeaderAction(Action.BACK).build()
        val running = room.hasCall
        return MessageTemplate.Builder(if (running) "A call is in progress in this group." else "This rings everyone in the group.")
            .setTitle(room.displayName)
            .setHeaderAction(Action.BACK)
            .addAction(
                Action.Builder().setTitle(if (running) "Join" else "Call").setOnClickListener {
                    call(carContext, account, room, join = running)
                    screenManager.pop()
                }.build(),
            )
            .addAction(Action.Builder().setTitle("Cancel").setOnClickListener { screenManager.pop() }.build())
            .build()
    }
}

/** Places the call; the car's own call screen comes up by itself. What stands in the way is said in one line. */
private fun Screen.call(context: CarContext, account: TalkSession, room: Room, join: Boolean = false) {
    val calls = context.appContainer.calls
    fun say(text: String) = CarToast.makeText(context, text, CarToast.LENGTH_LONG).show()
    when {
        allowed(context.appContainer, account, room.token) == null -> return say("This chat can't be called from the car.")
        !CallActivity.granted(context, Manifest.permission.RECORD_AUDIO) -> return say("Allow the microphone for TalQ on the phone first.")
        calls.recordingConsentNeeded(account, room.token) -> return say("This call may be recorded. Start it on the phone.")
        calls.busy || calls.otherAppInCall -> return say("You are in another call.")
    }
    val launch = System.nanoTime()
    CarToast.makeText(context, "Calling ${room.displayName}…", CarToast.LENGTH_SHORT).show()
    calls.begin(CallController.StartRequest(launch, room.token, video = false, incoming = false, nid = 0L, recordingConsent = false, join = join))
    lifecycleScope.launch {
        when (val result = calls.lastStart.first { it?.first == launch }?.second) {
            is CallController.StartResult.Failed -> say(result.message)
            is CallController.StartResult.Gone -> say("The call has ended.")
            CallController.StartResult.Busy -> say("You are in another call.")
            else -> Unit
        }
    }
}
