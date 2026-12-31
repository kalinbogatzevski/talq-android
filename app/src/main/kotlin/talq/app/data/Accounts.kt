package talq.app.data

import android.content.Context
import java.io.File
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One signed-in account. [slot]: its place on this phone, "" for the first one. [userId] is empty until the server has told it once. */
data class Account(val slot: String, val server: String, val loginName: String, val userId: String, val name: String) {
    /** `server|user`, what everything kept per account is filed under; "" while the user id is not known. */
    val key: String get() = if (userId.isEmpty()) "" else "$server|$userId"
    val shownName: String get() = name.ifEmpty { userId.ifEmpty { loginName } }
    val host: String get() = server.substringAfter("://").trimEnd('/')
}

/**
 * The accounts of this phone and which one is on the screen. The first one has the slot "": everything of it stays where
 * the app kept it before it knew several, so an update changes nothing for it. An added one has a random slot of 8 hex
 * digits, and its files are in `filesDir/accounts/<slot>`. No secret is in here (they are in [KeystoreCredentialStore]).
 * A plain preferences file, read at once: a push that starts the app has to know whose it is. Main thread.
 */
class Accounts(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("accounts", Context.MODE_PRIVATE)

    private val _all = MutableStateFlow(read())
    val all: StateFlow<List<Account>> = _all.asStateFlow()

    private val _together = MutableStateFlow(prefs.getBoolean(TOGETHER, true))

    /** The list shows the chats of all accounts, not only of the one on the screen. Of this phone alone. */
    val together: StateFlow<Boolean> = _together.asStateFlow()

    fun setTogether(on: Boolean) {
        if (_together.value == on) return
        prefs.edit().putBoolean(TOGETHER, on).apply()
        _together.value = on
    }

    /** The slot the app opens with. */
    var current: String
        get() = prefs.getString(CURRENT, "").orEmpty().takeIf { slot -> slot.isEmpty() || _all.value.any { it.slot == slot } } ?: ""
        set(value) = prefs.edit().putString(CURRENT, value).apply()

    /** The slot of an account being added, kept while the user signs in in the browser (Android may end the app meanwhile). */
    var adding: String?
        get() = prefs.getString(ADDING, null)
        set(value) = prefs.edit().apply { if (value == null) remove(ADDING) else putString(ADDING, value) }.apply()

    fun of(slot: String): Account? = _all.value.firstOrNull { it.slot == slot }

    fun withKey(key: String): Account? = if (key.isEmpty()) null else _all.value.firstOrNull { it.key == key }

    /** The other accounts than [slot]. */
    fun others(slot: String): List<Account> = _all.value.filter { it.slot != slot }

    fun put(account: Account) {
        if (of(account.slot) == account) return
        val rest = _all.value.filter { it.slot != account.slot }
        // The first one stays first, the others in the order they were added.
        store(if (account.slot.isEmpty()) listOf(account) + rest else _all.value.map { if (it.slot == account.slot) account else it }.let { if (account in it) it else it + account })
    }

    fun remove(slot: String) {
        store(_all.value.filter { it.slot != slot })
        forgetFiles(slot)
    }

    /** What a sign-in that was given up, or was of an account already here, left behind. At the start of the app. */
    fun sweep() {
        val dirs = File(appContext.filesDir, "accounts").list() ?: return
        for (slot in dirs) if (slot != adding) forgetFiles(slot)
    }

    /** The files of an added account's slot that nobody has any more. */
    fun forgetFiles(slot: String) {
        if (of(slot) != null) return
        // The first one's stand among the app's own: what the stores of one account keep there, by name.
        if (slot.isEmpty()) for (name in KEPT) File(appContext.filesDir, name).deleteRecursively()
        else dirOf(appContext, slot).deleteRecursively()
        appContext.deleteSharedPreferences(prefsOf("call_log", slot))
    }

    /** A slot for one more account: the first one's when it is free. */
    fun newSlot(): String {
        if (of("") == null) return ""
        while (true) {
            val slot = ByteArray(4).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            if (of(slot) == null) return slot
        }
    }

    private fun store(list: List<Account>) {
        val edit = prefs.edit()
        for (old in _all.value) for (field in FIELDS) edit.remove(field + "@" + old.slot)
        for (a in list) {
            edit.putString("server@" + a.slot, a.server).putString("login@" + a.slot, a.loginName)
                .putString("user@" + a.slot, a.userId).putString("name@" + a.slot, a.name)
        }
        edit.putString(SLOTS, list.joinToString(" ") { it.slot.ifEmpty { FIRST } }).apply()
        _all.value = list
    }

    private fun read(): List<Account> = prefs.getString(SLOTS, "").orEmpty().split(' ').filter { it.isNotEmpty() }.mapNotNull { word ->
        val slot = if (word == FIRST) "" else word
        val server = prefs.getString("server@$slot", null) ?: return@mapNotNull null
        Account(slot, server, prefs.getString("login@$slot", "").orEmpty(), prefs.getString("user@$slot", "").orEmpty(), prefs.getString("name@$slot", "").orEmpty())
    }

    /** What a tab or a tag calls [account]: the first name, with the server where two would be called the same. */
    fun shortName(account: Account): String {
        val first = account.shownName.substringBefore(' ')
        val same = _all.value.filter { it.slot != account.slot && it.shownName.substringBefore(' ') == first }
        return when {
            same.isEmpty() -> first
            same.none { it.shownName == account.shownName } -> account.shownName
            else -> first + " · " + account.host
        }
    }

    companion object {
        const val MOST = 5

        /** What an account's files are called ([SavedListStore], [UnsentStore], [MessageStore]). */
        private val KEPT = listOf("list.sealed", "unsent.json", "messages")
        private const val SLOTS = "slots"
        private const val CURRENT = "current"
        private const val ADDING = "adding"
        private const val TOGETHER = "together"
        private const val FIRST = "first"
        private val FIELDS = listOf("server", "login", "user", "name")

        /** Where the files of the account in [slot] are. */
        fun dirOf(context: Context, slot: String): File =
            context.applicationContext.filesDir.let { if (slot.isEmpty()) it else File(it, "accounts/$slot") }

        /** The name of a preferences file of the account in [slot]. */
        fun prefsOf(name: String, slot: String): String = if (slot.isEmpty()) name else "${name}_$slot"
    }
}
