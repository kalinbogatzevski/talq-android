package talq.app.car

import android.Manifest
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Shader
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.Session
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.validation.HostValidator
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import talq.app.AppContainer
import talq.app.SessionState
import talq.app.appContainer
import talq.app.call.CallActivity
import talq.app.call.CallController
import talq.core.call.callOffered
import talq.core.model.Room
import talq.core.repo.TalkSession

/**
 * TalQ in Android Auto's app list: the latest chats, a tap calls. Android Auto shows an app's calls on its own call
 * screen only when the app has a service of the CALLING category; that screen covers this one while a call runs.
 */
class TalqCarService : CarAppService() {
    /** Only Google's own car hosts may connect. */
    override fun createHostValidator(): HostValidator =
        HostValidator.Builder(applicationContext).addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample).build()

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = ChatsScreen(carContext)
    }
}

/**
 * The latest chats that can be called. Which ones and their order are picked when the screen comes up and then stay: the
 * car allows only a few changes of a list before the user does something. Names of chats marked sensitive never show, and
 * none at all while the app has a lock.
 */
private class ChatsScreen(context: CarContext) : Screen(context) {
    private val container = context.appContainer
    private var session: TalkSession? = null
    private var rows: List<Chat>? = null
    private var message: String? = null

    /** One row. Its name stays as it was picked; [text] follows the chat (the car takes that as the same list). */
    private data class Chat(val token: String, val name: String, val picture: CarIcon, val text: String?)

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
        if (!account.rooms.state.value.loaded) withTimeoutOrNull(LIST_WAIT_MS) { account.rooms.state.first { it.loaded } } else account.rooms.refresh()
        if (!container.calls.available(account)) return say("Calls aren't possible with this account.")
        val now = System.currentTimeMillis() / 1000
        val limit = carContext.getCarService(ConstraintManager::class.java).getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
        val list = account.rooms.rooms.value
            .filter { it.showable && it.displayName.isNotBlank() && callOffered(it, hasHpb = true, nowSeconds = now) }
            .take(limit)
        if (list.isEmpty()) return say("No chats to call yet.")
        session = account
        rows = list.map { Chat(it.token, it.displayName, round(container.shortcuts.pictureOf(account, it)), textOf(it)) }
        message = null
        invalidate()
        follow(account)
    }

    /** New messages, a call that starts or ends: the texts under the names. */
    private suspend fun follow(account: TalkSession): Unit = coroutineScope {
        // A call of ours is over: the list does not know yet.
        launch { container.calls.current.drop(1).collect { if (it == null) account.rooms.refresh() } }
        account.rooms.rooms.collect { all ->
            val old = rows ?: return@collect
            // Gone, archived or marked sensitive since: its row goes too.
            val new = old.mapNotNull { row -> all.firstOrNull { it.token == row.token && it.showable }?.let { row.copy(text = textOf(it)) } }
            if (new.isEmpty()) {
                say("No chats to call yet.")
            } else if (new != old) {
                rows = new
                invalidate()
            }
        }
    }

    private fun textOf(room: Room): String? = when {
        room.hasCall -> "Call in progress"
        room.unreadMessages == 1 -> "1 new message"
        room.unreadMessages > 1 -> "${room.unreadMessages} new messages"
        !room.isOneToOne -> "Group"
        else -> null
    }

    private fun say(text: String) {
        rows = null
        message = text
        invalidate()
    }

    override fun onGetTemplate(): Template {
        message?.let { return MessageTemplate.Builder(it).setTitle(TITLE).setHeaderAction(Action.APP_ICON).build() }
        val builder = ListTemplate.Builder().setTitle(TITLE).setHeaderAction(Action.APP_ICON)
        val list = rows ?: return builder.setLoading(true).build()
        val items = ItemList.Builder()
        for (chat in list) {
            val row = Row.Builder().setTitle(chat.name).setImage(chat.picture, Row.IMAGE_TYPE_LARGE).setOnClickListener { tapped(chat.token) }
            chat.text?.let { row.addText(it) }
            items.addItem(row.build())
        }
        return builder.setSingleList(items.build()).build()
    }

    /** One person is called at once; a group is asked about first, because the call rings everyone in it. */
    private fun tapped(token: String) {
        val account = session ?: return
        val room = allowed(container, account, token) ?: return
        if (room.isOneToOne) call(carContext, account, room) else screenManager.push(GroupScreen(carContext, account, room.token))
    }

    private fun round(picture: Bitmap): CarIcon {
        val out = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP) }
        val r = picture.width / 2f
        Canvas(out).drawCircle(r, r, r, paint)
        return CarIcon.Builder(IconCompat.createWithBitmap(out)).build()
    }

    private companion object {
        const val TITLE = "Call"
        const val LIST_WAIT_MS = 15_000L
    }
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
