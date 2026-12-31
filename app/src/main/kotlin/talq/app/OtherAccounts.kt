package talq.app

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import talq.core.TalkError
import talq.core.repo.TalkSession

/**
 * The signed-in accounts that are not on the screen. Nothing runs for them: a push (a message, a call) opens a session of
 * the account it is for, which is closed when nothing has asked for it for a while ([IDLE_MILLIS]). An account that comes
 * on the screen meanwhile takes that session over ([take]). They reach their server by its own address only. Main thread.
 */
class OtherAccounts(private val container: AppContainer) {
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
        } catch (e: TalkError) {
            // A refused password shows when the account is opened; nothing of it is deleted from here.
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
    }
}
