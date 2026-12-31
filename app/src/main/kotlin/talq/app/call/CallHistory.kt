package talq.app.call

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import talq.app.SessionState
import talq.core.TalkError
import talq.core.call.CallScan
import talq.core.call.callsIn
import talq.core.model.NotificationLevel
import talq.core.model.Room
import talq.core.model.RoomType
import talq.core.repo.TalkSession

/**
 * Reads the account's calls out of the chats into the [CallLog] (the how: `talq.core.call.callsIn`). A conversation whose
 * newest entry is about a call, or whose call has just ended, is read at once; all others only when the list of calls is
 * looked at ([catchUp]). Each from where the last reading stopped. It moves no read marker and takes no notification down.
 * Main thread.
 */
class CallHistory(private val scope: CoroutineScope, private val log: CallLog) {
    private val _reading = MutableStateFlow(false)

    /** Conversations are being read. */
    val reading: StateFlow<Boolean> = _reading.asStateFlow()

    private var session: TalkSession? = null
    private val jobs = HashMap<String, Job>()

    /** The newest entry a conversation was read for: a call without an end is not asked for again and again. */
    private val askedAt = HashMap<String, Long>()
    private val permits = Semaphore(AT_ONCE)

    suspend fun run(states: StateFlow<SessionState>): Unit = coroutineScope {
        states.collectLatest { state ->
            stop()   // another account, or none: what is on its way is not ours
            val now = (state as? SessionState.SignedIn)?.session
            session = now
            if (now == null) return@collectLatest
            var withCall = emptySet<String>()
            now.rooms.rooms.collect { rooms ->
                if (!now.checked) return@collect
                for (r in rooms) {
                    if (r.hasCall || !r.hasCalls() || (r.lastMessage?.id ?: 0L) <= log.readUpTo(r.token) || askedAt[r.token] == r.lastMessage?.id) continue
                    if (r.lastMessage?.systemMessage?.startsWith("call_") == true || r.token in withCall) read(now, r)
                }
                withCall = rooms.filter { it.hasCall }.mapTo(HashSet()) { it.token }
            }
        }
    }

    /** Before the account's things are cleared: no late answer brings its calls back, and nothing starts again for its session. */
    fun signedOut() = stop()

    private fun stop() {
        session = null
        jobs.values.toList().forEach { it.cancel() }
        jobs.clear()
        askedAt.clear()
        _reading.value = false
    }

    /** The list of calls is on the screen, or [session]'s conversations are there: everything not read yet. */
    fun catchUp(session: TalkSession) {
        if (session !== this.session || !session.checked) return
        val oldest = System.currentTimeMillis() / 1000 - OLDEST_S
        val rooms = session.rooms.rooms.value.filter { it.hasCalls() }.sortedByDescending { it.lastActivity }
        for (r in rooms.filter { log.readUpTo(it.token) == 0L && it.lastActivity > oldest }.take(MAX_ROOMS)) read(session, r)
        for (r in rooms) if (log.readUpTo(r.token) > 0L && (r.lastMessage?.id ?: 0L) > log.readUpTo(r.token)) read(session, r)
    }

    private fun Room.hasCalls() = !isFederated && !isSensitive && (type == RoomType.ONE_TO_ONE || type == RoomType.GROUP || type == RoomType.PUBLIC)

    private fun read(session: TalkSession, room: Room) {
        if (session !== this.session || jobs[room.token]?.isActive == true) return
        askedAt[room.token] = room.lastMessage?.id ?: 0L
        // Lazily: it takes itself out of [jobs] when it ends, so it has to be in there first.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                permits.withPermit { readNow(session, room) }
            } catch (_: TalkError) {
                askedAt.remove(room.token)   // the next look tries again
            } finally {
                if (session === this@CallHistory.session) {
                    jobs.remove(room.token)
                    _reading.value = jobs.isNotEmpty()
                }
            }
        }
        jobs[room.token] = job
        _reading.value = true
        job.start()
    }

    private suspend fun readNow(session: TalkSession, room: Room) {
        repeat(MAX_PAGES) {
            val after = log.readUpTo(room.token)
            val asOf = System.currentTimeMillis()
            val page = if (after == 0L) session.client.history(room.token, limit = PAGE) else session.client.newer(room.token, after, PAGE)
            if (session !== this.session) return
            var scan = callsIn(page.messages, room.token, room.isOneToOne, session.user.userId, after)
            // Only entries nobody is shown: what the list knows is read all the same.
            if (page.messages.isEmpty() && !room.hasCall) scan = CallScan(emptyList(), maxOf(after, room.lastMessage?.id ?: 0L), 0L)
            log.take(room.token, scan, missed = room.isOneToOne || (room.notificationCalls && room.notificationLevel != NotificationLevel.NEVER), asOf = asOf)
            if (after == 0L || page.messages.size < PAGE / 2 || scan.upTo <= after) return
        }
    }

    private companion object {
        const val PAGE = 200                       // the most the server gives
        const val MAX_PAGES = 10
        const val AT_ONCE = 4
        const val MAX_ROOMS = 60                   // of those never read, the liveliest
        const val OLDEST_S = 60L * 24 * 60 * 60    // and only when something happened there since
    }
}
