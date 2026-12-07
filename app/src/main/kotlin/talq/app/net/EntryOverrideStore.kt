package talq.app.net

import android.content.Context
import talq.app.BuildConfig
import talq.core.net.EntryOverride
import talq.core.net.entryOverrideValues

/**
 * Where a debug build keeps the test override of the ways in to the server (spec 5.14), set from Diagnostics: the
 * preferences `entry_override` (the server it is for, the addresses as typed, the pin). Read once, when the app starts
 * (AppContainer hands it to [EntryWatch]), so a change is used from the next start: a session's HTTP clients take their
 * way in when they are made, and half a session on the old list would test nothing. Kept across a sign-out: it names
 * hosts, not anything of the account, and it only applies to the server it was set for.
 *
 * In a release build nothing here reads or writes anything, whatever a preferences file holds: an unsigned list of
 * hosts that would receive the app password must never reach a release install.
 */
internal object EntryOverrideStore {
    /**
     * The override saved for this start, as stored; null in a release build or when none is saved. Its values are not
     * judged here: the rules both apps share run at every start of the account, which logs each value they leave out
     * (`[ENTRY] override ignored`), so one stored by an older rule cannot slip through, nor go missing unsaid. Called
     * from the editor too: nothing is logged here.
     */
    fun load(context: Context): EntryOverride? {
        if (!BuildConfig.DEBUG) return null
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val server = prefs.getString(K_SERVER, null) ?: return null
        val entries = entryOverrideValues(prefs.getString(K_ENTRIES, null).orEmpty())
        val pin = prefs.getString(K_PIN, null)?.trim()?.ifEmpty { null }
        if (entries.isEmpty() && pin == null) return null
        return EntryOverride(server, entries, pin)
    }

    /** Keeps [override] for the next start; null removes it. Does nothing in a release build. */
    fun save(context: Context, override: EntryOverride?) {
        if (!BuildConfig.DEBUG) return
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear()
        if (override != null) {
            edit.putString(K_SERVER, override.server)
                .putString(K_ENTRIES, override.entries.joinToString("\n"))
                .putString(K_PIN, override.pin)
        }
        edit.commit()
    }

    private const val PREFS = "entry_override"
    private const val K_SERVER = "server"
    private const val K_ENTRIES = "entries"
    private const val K_PIN = "pin"
}
