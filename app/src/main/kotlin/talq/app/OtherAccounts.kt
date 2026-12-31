package talq.app

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import talq.app.data.Account
import talq.core.TalkError
import talq.core.model.Room
import talq.core.repo.TalkSession

/**
 * The signed-in accounts that are not on the screen. Nothing runs for them: a push (a message, a call) opens a session of
 * the account it is for, which is closed when nothing has asked for it for a while ([IDLE_MILLIS]). An account that comes
 * on the screen meanwhile takes that session over ([take]). They reach their server by its own address only. Main thread.
 */
class OtherAccounts(private val container: AppContainer) {
    /** The conversations of an account that is not on the screen. [session] may be closed by now: it names pictures and people. */
    class Listed(val account: Account, val session: TalkSession, val rooms: List<Room>)

    private val _lists = MutableStateFlow<Map<String, Listed>>(emptyMap())

    /** The other accounts' conversations by slot, as last known; kept up to date while [watch] is on. */
    val lists: StateFlow<Map<String, Listed>> = _lists.asStateFlow()

    private var watching: Job? = null
    private var watchers = 0

    /** A list that shows them is on the screen, or no more (counted: the wide and the narrow layout take turns). */
    fun watch(on: Boolean) {
        watchers = (watchers + if (on) 1 else -1).coerceAtLeast(0)
        if (watchers == 0) {
            watching?.cancel()
            watching = null
        } else if (watching == null) {
            watching = container.scope.launch {
                combine(container.accounts.all, container.slot) { all, here -> all.map { it.slot } - here }.distinctUntilChanged().collectLatest { slots ->
                    coroutineScope { for (slot in slots) launch { follow(slot) } }
                }
            }
        }
    }

    private suspend fun follow(slot: String): Unit = coroutineScope {
        var followed: TalkSession? = null
        var rooms: Job? = null
        while (true) {
            val session = session(slot)
            if (session != null && session !== followed) {
                followed = session
                rooms?.cancel()
                rooms = launch { session.rooms.rooms.collect { if (session.rooms.state.value.loaded) show(slot, session, it) } }
            }
            session?.rooms?.refresh()
            if (session?.rooms?.state?.value?.error is TalkError.Unauthorized) container.refusedElsewhere(slot)
            delay(FOLLOW_MILLIS)
        }
    }

    /** What [slot]'s list is from now on; also of the account that has just left the screen, so that its rows stay. */
    fun show(slot: String, session: TalkSession, rooms: List<Room>) {
        val account = container.accounts.of(slot) ?: return
        _lists.update { it + (slot to Listed(account, session, rooms)) }
    }

    /** Signed out: nothing of it is shown any more. */
    fun forget(slot: String) = _lists.update { it - slot }

    private class Open(val session: TalkSession) {
        var closing: Job? = null
        var levels: Job? = null
    }

    private val open = HashMap<String, Open>()
    private val opening = HashMap<String, Mutex>()

    /** The session of the account in [slot]; null when it is not here (any more), is the one on the screen, or its server cannot be reached. */
    suspend fun session(slot: String): TalkSession? = opening.getOrPut(slot) { Mutex() }.withLock {
        if (slot == container.slot.value || container.accounts.of(slot) == null) return@withLock null
        open[slot]?.let {
            keep(slot, it)
            return@withLock it.session
        }
        val session = try {
            val stored = container.credentialStore.load(slot) ?: return@withLock null
            withContext(Dispatchers.Default) { TalkSession.open(stored) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TalkError.Unauthorized) {
            container.refusedElsewhere(slot)
            return@withLock null
        } catch (e: TalkError) {
            Log.w(TAG, "another account could not be opened (${e::class.simpleName})")
            return@withLock null
        } catch (e: Exception) {
            Log.w(TAG, "another account could not be read (${e::class.simpleName})")
            return@withLock null
        }
        // It came on the screen, or was signed out, while its server was asked.
        if (slot == container.slot.value || container.accounts.of(slot) == null) {
            session.close()
            return@withLock null
        }
        container.remember(slot, session)
        val levels = container.notifyLevels
        val key = talq.app.push.NotificationGate.accountKey(session)
        session.topicLevelListener = { token, found -> levels.putTopics(key, token, found) }
        container.debugLog.opened(session)
        val now = Open(session)
        open[slot] = now
        now.levels = container.scope.launch { container.gate.keep(session) { open[slot] === now } }
        keep(slot, now)
        session
    }

    /** The session of [slot] if it is open just now; nothing is opened for it. */
    fun opened(slot: String): TalkSession? = open[slot]?.session

    /** The session of [slot] if it is open, to be the one on the screen from here on. */
    fun take(slot: String): TalkSession? = open.remove(slot)?.let {
        it.closing?.cancel()
        it.levels?.cancel()
        it.session
    }

    fun close(slot: String) {
        take(slot)?.close()
    }

    /** Asked for just now: it stays open a while longer. */
    private fun keep(slot: String, now: Open) {
        now.closing?.cancel()
        now.closing = container.scope.launch {
            delay(IDLE_MILLIS)
            // A call that rings (or is offered) in it still asks its server.
            while (container.ringer.uses(slot)) delay(IDLE_MILLIS)
            if (open[slot] === now) {
                open.remove(slot)
                now.levels?.cancel()
                now.session.close()
            }
        }
    }

    private companion object {
        const val TAG = "TalqAccounts"
        const val IDLE_MILLIS = 60_000L
        const val FOLLOW_MILLIS = 20_000L
    }
}
