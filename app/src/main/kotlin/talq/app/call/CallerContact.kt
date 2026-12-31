package talq.app.call

import android.Manifest
import android.content.ContentProviderOperation
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.RawContacts
import android.util.Log
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * "Caller names on a watch or in the car" (off until turned on in Settings; per device).
 *
 * Some watches and cars ignore the name Android sends with a call and look the call's number up in the phone's
 * contacts. A TalQ call has no number, so they show "Unknown number". With this on, ONE contact is kept while a call
 * rings or runs: the caller's name with a made-up number, and that number goes with the call.
 *
 * The contact is under an account type of the app's own that is no account on the phone: contacts apps hide it, nothing
 * syncs it, and Android itself clears it away should the app not get to. It is never joined with a real contact. Only
 * writing is asked for: the app cannot read the user's contacts.
 */
class CallerContact(context: Context) {
    /** The contact of one call: [number] is what the call gives as its number. */
    class Entry(val number: String)

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("caller_contact", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private var current: Entry? = null

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY, false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    fun setEnabled(on: Boolean) {
        prefs.edit { putBoolean(KEY, on) }
        _enabled.value = on
    }

    /** The permission can be taken back in the phone's settings at any time. */
    fun allowed(): Boolean =
        appContext.checkSelfPermission(Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Makes the contact of a call from [name], in place of any earlier one. Null: turned off, not allowed, failed. */
    suspend fun put(name: String): Entry? {
        if (!_enabled.value || !allowed() || name.isBlank()) return null
        return withContext(Dispatchers.IO) {
            mutex.withLock {
                try {
                    val entry = Entry(numberFor(name))
                    appContext.contentResolver.applyBatch(ContactsContract.AUTHORITY, operations(name.trim(), entry.number))
                    current = entry
                    entry
                } catch (e: Exception) {
                    Log.w(TAG, "no contact for the call (${e::class.simpleName})")
                    null
                }
            }
        }
    }

    /** The call of [entry] is over. A later call's contact stays. */
    suspend fun remove(entry: Entry) = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            if (current !== entry) return@withLock
            current = null
            try {
                appContext.contentResolver.delete(own(RawContacts.CONTENT_URI), OWN, OWN_ARGS)
            } catch (e: Exception) {
                Log.w(TAG, "the call's contact was not removed (${e::class.simpleName})")
            }
        }
    }

    private fun operations(name: String, number: String) = arrayListOf(
        ContentProviderOperation.newDelete(own(RawContacts.CONTENT_URI)).withSelection(OWN, OWN_ARGS).build(),
        ContentProviderOperation.newInsert(own(RawContacts.CONTENT_URI))
            .withValue(RawContacts.ACCOUNT_TYPE, ACCOUNT_TYPE)
            .withValue(RawContacts.ACCOUNT_NAME, ACCOUNT_NAME)
            .withValue(RawContacts.AGGREGATION_MODE, RawContacts.AGGREGATION_MODE_DISABLED)
            .build(),
        ContentProviderOperation.newInsert(own(ContactsContract.Data.CONTENT_URI))
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 1)
            .withValue(ContactsContract.Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
            .withValue(StructuredName.DISPLAY_NAME, name)
            .build(),
        ContentProviderOperation.newInsert(own(ContactsContract.Data.CONTENT_URI))
            .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 1)
            .withValue(ContactsContract.Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
            .withValue(Phone.NUMBER, number)
            .withValue(Phone.TYPE, Phone.TYPE_MOBILE)
            .build(),
    )

    /** As the owner of those rows, so that a delete removes them at once instead of marking them for a sync. */
    private fun own(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(ContactsContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(RawContacts.ACCOUNT_NAME, ACCOUNT_NAME)
        .appendQueryParameter(RawContacts.ACCOUNT_TYPE, ACCOUNT_TYPE)
        .build()

    /** The same for the same name (a watch may remember it); +999 is no country's code, so it reaches nobody. */
    private fun numberFor(name: String): String =
        "+99900" + (name.trim().hashCode().toLong() and 0xffffffffL).rem(100_000_000L).toString().padStart(8, '0')

    private companion object {
        const val TAG = "TalqCall"
        const val KEY = "enabled"
        const val ACCOUNT_NAME = "TalQ"
        const val ACCOUNT_TYPE = "talq.app.call"
        const val OWN = "${RawContacts.ACCOUNT_TYPE} = ? AND ${RawContacts.ACCOUNT_NAME} = ?"
        val OWN_ARGS = arrayOf(ACCOUNT_TYPE, ACCOUNT_NAME)
    }
}
