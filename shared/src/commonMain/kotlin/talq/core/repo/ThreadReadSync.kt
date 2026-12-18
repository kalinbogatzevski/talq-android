package talq.core.repo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import talq.core.TalkError
import talq.core.threadread.SeenMap
import talq.core.threadread.localFloors
import talq.core.threadread.mergeSeenMax
import talq.core.threadread.risenSince

/**
 * Per-topic "seen" positions shared between the user's devices through the server app `talq_thread_read`
 * (capability `talq_thread_read`, version 1 or later; without it nothing here does anything). The rules on the
 * wire and the pure parts are in `talq.core.threadread` (SeenFloors.kt).
 *
 *  - The local floors stay what the screens draw ([UnreadTracker]'s `seen` / `seenAll`). When one of them rises
 *    ([localRose]) the buckets that are above what the server holds are sent, 2 s after the last rise, one request
 *    per room at a time. A failure is sent again with the next rise or the next room-list reload.
 *  - What the server holds is fetched for all rooms with each conversation list that is shown, at most every 30 s
 *    ([listShown]), and merged into the floors by max (never lowering one). A room's unread tracker then counts its
 *    topics and the room's number again through the usual path (its state feeds [TalkSession.unreadHere]).
 *  - A room that has no tracker yet gets one only when it has unread messages and the server says something past
 *    its read marker was seen elsewhere: only then does a floor change a number.
 *  - Nothing is sent but the floors: the server knows the user from the session.
 *
 * The server can push `talq_thread_read {"token":"abc"}` over notify_push; this app has no notify_push listener,
 * so the list reloads are the only trigger ([refreshRoom] is there for one).
 */
class ThreadReadSync internal constructor(private val session: TalkSession) {
    private val enabled: Boolean get() = session.capabilities.threadRead

    private val lock = Mutex()

    /** Room token -> the floors the server is known to hold (its answers and what it took). Under [lock]. */
    private val held = HashMap<String, SeenMap>()

    /** Room token -> when ([TalkSession.now]) its POST is due. Under [lock]. */
    private val due = HashMap<String, Long>()

    /** Room token -> the job that sends its floors once due. Under [lock]. */
    private val senders = HashMap<String, Job>()

    @kotlin.concurrent.Volatile
    private var fetchedAt = Long.MIN_VALUE

    @kotlin.concurrent.Volatile
    private var fetching = false

    /** A floor of [token] rose here: its new buckets go to the server [DEBOUNCE_MS] after the last rise. Never blocks. */
    internal fun localRose(token: String) {
        if (!enabled || token.isEmpty()) return
        session.scope.launch { schedule(token) }
    }

    private suspend fun schedule(token: String) {
        lock.withLock {
            due[token] = session.now() + DEBOUNCE_MS
            if (senders[token]?.isActive != true) senders[token] = session.scope.launch { sendWhenDue(token) }
            Unit
        }
    }

    /** Waits until [token]'s floors stopped rising for [DEBOUNCE_MS], then sends them. One per room. */
    private suspend fun sendWhenDue(token: String) {
        while (true) {
            val wait = lock.withLock { (due[token] ?: 0L) - session.now() }
            if (wait <= 0L) break
            delay(wait)
        }
        try {
            send(token)
        } finally {
            lock.withLock {
                senders.remove(token)
                // Rose again while the request was on its way: another round.
                val again = (due[token] ?: 0L) > session.now()
                if (again) senders[token] = session.scope.launch { sendWhenDue(token) }
                if (!again) due.remove(token)
                Unit
            }
        }
    }

    private fun floorsOf(token: String): SeenMap? =
        session.unreadIfCreated(token)?.state?.value?.let { localFloors(it.seen, it.seenAll) }

    private suspend fun send(token: String) {
        val floors = floorsOf(token) ?: return
        val risen = lock.withLock { risenSince(floors, held[token].orEmpty()) }
        if (risen.isEmpty()) return
        val answer = try {
            session.client.postTopicSeen(token, risen)
        } catch (e: CancellationException) {
            throw e
        } catch (e: TalkError.NotFound) {
            // Not (or no longer) a participant: nothing to keep for it.
            lock.withLock { held.remove(token) }
            return
        } catch (e: TalkError) {
            // Sent again with the next rise or the next list reload.
            return
        }
        lock.withLock { held[token] = mergeSeenMax(mergeSeenMax(held[token].orEmpty(), risen), answer); Unit }
        // Other devices' floors came back with it.
        apply(token, answer)
    }

    /** A conversation list was shown: fetch every room's floors, at most every [FETCH_EVERY_MS]. Never blocks. */
    internal fun listShown() {
        if (!enabled) return
        val now = session.now()
        if (fetching || (fetchedAt != Long.MIN_VALUE && now - fetchedAt < FETCH_EVERY_MS)) return
        fetching = true
        fetchedAt = now
        session.scope.launch {
            try {
                fetchAll()
            } finally {
                fetching = false
            }
        }
    }

    private suspend fun fetchAll() {
        val all = try {
            session.client.allTopicSeen()
        } catch (e: CancellationException) {
            throw e
        } catch (e: TalkError) {
            // The next list reload asks again.
            fetchedAt = Long.MIN_VALUE
            return
        }
        lock.withLock { for ((token, map) in all) held[token] = mergeSeenMax(held[token].orEmpty(), map) }
        for ((token, map) in all) apply(token, map)
        // What could not be sent before goes now.
        for (token in session.unreadTrackerTokens()) {
            val floors = floorsOf(token) ?: continue
            if (lock.withLock { risenSince(floors, held[token].orEmpty()) }.isNotEmpty()) schedule(token)
        }
    }

    /** One room's floors (a push about [token], when there is a listener for it). Never blocks. */
    fun refreshRoom(token: String) {
        if (!enabled || token.isEmpty()) return
        session.scope.launch {
            val map = try {
                session.client.topicSeen(token)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TalkError) {
                return@launch
            }
            lock.withLock { held[token] = mergeSeenMax(held[token].orEmpty(), map); Unit }
            apply(token, map)
        }
    }

    /** Merge what the server holds for [token] into the room's floors; see the class comment for which rooms. */
    private suspend fun apply(token: String, map: SeenMap) {
        if (map.isEmpty()) return
        val existing = session.unreadIfCreated(token)
        if (existing != null) {
            existing.mergeSeen(map)
            return
        }
        val room = session.rooms.room(token) ?: return
        if (room.isFederated || room.unreadMessages <= 0 || map.values.none { it > room.lastReadMessage }) return
        val tracker = session.unread(token)
        tracker.mergeSeen(map)
        if (!tracker.state.value.loaded) tracker.refresh()
    }

    private companion object {
        const val DEBOUNCE_MS = 2_000L
        const val FETCH_EVERY_MS = 30_000L
    }
}
