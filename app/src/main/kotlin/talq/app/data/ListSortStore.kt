package talq.app.data

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import talq.core.model.RoomFilter
import talq.core.model.RoomSort

private val Context.listSortDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "list_sort",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() },
)

/**
 * How the conversation list is sorted and what of it is shown, on this device for every account (as on
 * desktop): signing out keeps both. Read into memory once at start, without waiting for it; until then
 * ([known] is false) they are [RoomSort.Recent] and [RoomFilter.All]. Main thread. Still stored here per
 * device, but with "Keep my settings in sync" on, both follow the account's settings file.
 */
class ListSortStore(context: Context, private val scope: CoroutineScope) {
    private val store = context.applicationContext.listSortDataStore
    private val _sort = MutableStateFlow(RoomSort.Recent)
    private val _filter = MutableStateFlow(RoomFilter.All)
    private val _known = MutableStateFlow(false)
    private var sortPicked = false
    private var filterPicked = false

    // Whether a value is stored (read from the file, or picked): settings sync sends only a choice, never
    // the default shown while nothing was picked.
    private var sortStored = false
    private var filterStored = false

    // Bumped by every pick: settings sync's setter sees that a pick came while it waited for its write.
    private var sortPicks = 0
    private var filterPicks = 0

    // The view that was on when the list's Unread button turned "Unread" on: in memory only, so after a restart
    // the button goes back to All. Any other change of view forgets it, so a tap never returns to a view that was
    // picked long before.
    private var beforeUnread: RoomFilter? = null

    val sort: StateFlow<RoomSort> = _sort.asStateFlow()
    val filter: StateFlow<RoomFilter> = _filter.asStateFlow()

    /** Both were read (or could not be): until then the list is not drawn, so never in another way first. */
    val known: StateFlow<Boolean> = _known.asStateFlow()

    /** The stored sort, or null while none was ever picked. Settings sync reads it only once [known]. */
    val storedSort: RoomSort? get() = if (sortStored) _sort.value else null

    /** The stored filter, or null while none was ever picked. Settings sync reads it only once [known]. */
    val storedFilter: RoomFilter? get() = if (filterStored) _filter.value else null

    init {
        scope.launch {
            val read = try {
                store.data.first()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "the list's order could not be read", e)
                emptyPreferences()
            }
            // What was picked while the file was being read wins.
            if (!sortPicked) {
                _sort.value = RoomSort.fromId(read[SORT])
                sortStored = read[SORT] != null
            }
            if (!filterPicked) {
                _filter.value = RoomFilter.fromId(read[FILTER])
                filterStored = read[FILTER] != null
            }
            _known.value = true
        }
    }

    fun set(choice: RoomSort) {
        sortPicks++
        sortPicked = true
        sortStored = true
        _sort.value = choice
        write(SORT, choice.id)
    }

    fun set(choice: RoomFilter) {
        if (choice != _filter.value) beforeUnread = null
        filterPicks++
        filterPicked = true
        filterStored = true
        _filter.value = choice
        write(FILTER, choice.id)
    }

    /**
     * The list's Unread button: a shortcut to the menu's "Unread", stored and synced exactly as a pick there
     * ([set]). Off -> "Unread", remembering the view that was on; on -> back to that view (All when none is
     * remembered: "Unread" picked in the menu, by sync, or before a restart).
     */
    fun toggleUnread() {
        val now = _filter.value
        if (now == RoomFilter.Unread) {
            set(beforeUnread ?: RoomFilter.All)
        } else {
            set(RoomFilter.Unread)
            // After set, which forgets it on every change of view.
            beforeUnread = now
        }
    }

    /**
     * Settings sync's setter: written to the file FIRST, shown after. Sync records "this phone holds it"
     * right after an apply, and a record ahead of the file would read, after a restart, as a change made
     * here (and be sent over the newer value it came from). False, with nothing changed here, when the
     * write failed or the user picked a sort while it was written (their pick is written after this one,
     * so it is what stays).
     */
    suspend fun storeSort(choice: RoomSort): Boolean {
        val picks = sortPicks
        if (!persist(SORT, choice.id) || sortPicks != picks) return false
        sortPicked = true
        sortStored = true
        _sort.value = choice
        return true
    }

    /** [storeSort] for the filter. */
    suspend fun storeFilter(choice: RoomFilter): Boolean {
        val picks = filterPicks
        if (!persist(FILTER, choice.id) || filterPicks != picks) return false
        if (choice != _filter.value) beforeUnread = null
        filterPicked = true
        filterStored = true
        _filter.value = choice
        return true
    }

    // A pick is only a convenience here: if its write fails, the list is as before after a restart.
    private fun write(key: Preferences.Key<Int>, id: Int) {
        scope.launch { persist(key, id) }
    }

    private suspend fun persist(key: Preferences.Key<Int>, id: Int): Boolean = try {
        store.edit { it[key] = id }
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "the list's order could not be written", e)
        false
    }

    private companion object {
        const val TAG = "ListSortStore"

        /** Desktop's names for them (`Sidebar/sortMode`, `Sidebar/filterMode`). */
        val SORT = intPreferencesKey("sortMode")
        val FILTER = intPreferencesKey("filterMode")
    }
}
