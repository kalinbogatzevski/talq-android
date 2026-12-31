package talq.app.call

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import talq.app.data.Accounts
import talq.core.call.CallScan
import talq.core.call.PastCall

/**
 * The account's calls, newest first (`appContainer.callLog`), made or answered on any device: [CallHistory] reads them from
 * the call notices in the chats ([take]). What happens on this phone is there at once ([add]) and gives way to the server's
 * word when that is read. No name is kept, only the conversation's token: who it is comes from the conversation list, so a
 * conversation that is gone or marked sensitive meanwhile shows nowhere. Goes with the account. Main thread.
 */
class CallLog(context: Context) {
    enum class Kind { PLACED, JOINED, ANSWERED, MISSED, DECLINED, UNANSWERED }

    /** [at]: when it began, milliseconds, UTC. [id]: the message it was read from, 0 = known from this phone only. [seconds]: how long, 0 = not known. */
    data class Entry(val token: String, val kind: Kind, val at: Long, val id: Long = 0L, val seconds: Long = 0L)

    private val appContext = context.applicationContext
    private var prefs = prefsOf("")
    private val _entries = MutableStateFlow(read())
    val entries: StateFlow<List<Entry>> = _entries.asStateFlow()

    private val _lookedAt = MutableStateFlow(prefs.getLong(KEY_LOOKED, 0L))

    /** When the list was last looked at (milliseconds, UTC): missed calls after that are new. */
    val lookedAt: StateFlow<Long> = _lookedAt.asStateFlow()

    private val readUpTo = HashMap<String, Long>().also { fillReadUpTo(it) }

    private fun fillReadUpTo(into: HashMap<String, Long>) {
        for (line in prefs.getString(KEY_READ, null).orEmpty().lines()) {
            val id = line.substringAfter(' ', "").toLongOrNull() ?: continue
            into[line.substringBefore(' ')] = id
        }
    }

    private fun prefsOf(slot: String) = appContext.getSharedPreferences(Accounts.prefsOf("call_log", slot), Context.MODE_PRIVATE)

    /** The calls of the account in [slot] from here on. */
    fun use(slot: String) {
        prefs = prefsOf(slot)
        readUpTo.clear()
        fillReadUpTo(readUpTo)
        _lookedAt.value = prefs.getLong(KEY_LOOKED, 0L)
        _entries.value = read()
    }

    /** A missed call of the account in [slot], which is not the one shown. */
    fun addMissed(slot: String, token: String) {
        val other = prefsOf(slot)
        val line = "${System.currentTimeMillis()} ${Kind.MISSED.name} $token 0 0"
        other.edit().putString(KEY, (listOf(line) + other.getString(KEY, null).orEmpty().lines().filter { it.isNotEmpty() }).take(MAX).joinToString("\n")).apply()
    }

    /** Up to which message [token] was read; 0 = never. */
    fun readUpTo(token: String): Long = readUpTo[token] ?: 0L

    fun add(token: String, kind: Kind) {
        if (token.isEmpty()) return
        keep(listOf(Entry(token, kind, System.currentTimeMillis())) + _entries.value)
    }

    /** What the server knew of [token]'s calls at [asOf] (milliseconds). [missed]: false in a conversation the user is not rung for. */
    fun take(token: String, scan: CallScan, missed: Boolean, asOf: Long) {
        // The calls of the past are no news the first time they are read.
        if (readUpTo.isEmpty() && _lookedAt.value == 0L) setLooked(System.currentTimeMillis())
        // This phone's own, but for a call that still runs: the server tells of that one when it is over.
        val told = if (scan.runningSince > 0) scan.runningSince * 1000 - SKEW_MS else asOf
        val (own, others) = _entries.value.partition { it.token == token && it.id == 0L && it.at < told }
        val ids = scan.calls.mapTo(HashSet()) { it.id }
        val new = scan.calls.mapNotNull { call ->
            val window = call.startedAt * 1000 - SKEW_MS..call.endedAt * 1000 + SKEW_MS
            val kind = when (call.kind) {
                PastCall.Kind.PLACED -> Kind.PLACED
                PastCall.Kind.UNANSWERED -> Kind.UNANSWERED
                PastCall.Kind.JOINED -> Kind.JOINED
                PastCall.Kind.ANSWERED -> Kind.ANSWERED
                // Only this phone knows that it was declined.
                PastCall.Kind.MISSED -> if (own.any { it.kind == Kind.DECLINED && it.at in window }) Kind.DECLINED else if (missed) Kind.MISSED else return@mapNotNull null
            }
            Entry(token, kind, call.startedAt * 1000, call.id, call.seconds)
        }
        readUpTo[token] = scan.upTo
        prefs.edit().putString(KEY_READ, readUpTo.entries.joinToString("\n") { "${it.key} ${it.value}" }).apply()
        if (own.isNotEmpty() || new.isNotEmpty()) keep(new + others.filterNot { it.token == token && it.id in ids })
    }

    /** The list is on the screen. */
    fun looked() {
        val newest = _entries.value.firstOrNull()?.at ?: return
        if (newest > _lookedAt.value) setLooked(newest)
    }

    private fun setLooked(at: Long) {
        _lookedAt.value = at
        prefs.edit().putLong(KEY_LOOKED, at).apply()
    }

    private fun keep(all: List<Entry>) {
        val sorted = all.sortedByDescending { it.at }.take(MAX)
        _entries.value = sorted
        prefs.edit().putString(KEY, sorted.joinToString("\n") { "${it.at} ${it.kind.name} ${it.token} ${it.id} ${it.seconds}" }).apply()
    }

    fun clear() {
        _entries.value = emptyList()
        _lookedAt.value = 0L
        readUpTo.clear()
        prefs.edit().clear().apply()
    }

    /** Lines of up to 0.29.7 end after the token. */
    private fun read(): List<Entry> = prefs.getString(KEY, null).orEmpty().lines().mapNotNull { line ->
        val parts = line.split(' ')
        val at = parts[0].toLongOrNull()
        val kind = parts.getOrNull(1)?.let { name -> Kind.entries.firstOrNull { it.name == name } }
        val token = parts.getOrNull(2)
        if (at == null || kind == null || token.isNullOrEmpty()) null
        else Entry(token, kind, at, parts.getOrNull(3)?.toLongOrNull() ?: 0L, parts.getOrNull(4)?.toLongOrNull() ?: 0L)
    }

    private companion object {
        const val KEY = "calls"
        const val KEY_LOOKED = "looked_at"
        const val KEY_READ = "read_up_to"
        const val MAX = 200

        /** Between the phone's clock and the server's, and a ring and its call. */
        const val SKEW_MS = 60_000L
    }
}
