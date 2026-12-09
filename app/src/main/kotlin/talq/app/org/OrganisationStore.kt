package talq.app.org

import android.content.Context
import android.util.Base64
import talq.app.data.KeystoreSeal
import talq.core.org.AddressChange
import talq.core.org.BrandPayload
import talq.core.org.DEBUG_ROOM_DEFAULT
import talq.core.org.Derived
import talq.core.org.acceptedEntries
import talq.core.org.entriesAwaitingTap
import talq.core.org.orgEntries
import talq.core.org.orgLogRoom
import talq.core.org.orgLogTo
import java.io.File

/** An organisation the phone is set up for: what the screens and the shift service read. */
data class Organisation(
    val brandId: String,
    val name: String,
    val welcome: String?,
    val server: String,
    val erp: String?,
    /** `0xRRGGBB`. */
    val accent: Int,
    val theme: String?,
    val logo: File,
    val issued: Long,
    /**
     * The other ways in to [server] that are USED: those the applied brand file lists (key "entries", in its order)
     * AND the person took with a tap that showed them (spec 5.15, rule 1). Empty: only [server] is ever used.
     */
    val entries: List<String> = emptyList(),
    /**
     * Ways in the applied file lists that the person has not taken: offered quietly in Settings with a Use button,
     * never used before that tap (rule 2).
     */
    val entriesToAccept: List<String> = emptyList(),
    /** Who receives the users' debug logs (key "logTo"); empty: no "Send debug log". */
    val logTo: List<String> = emptyList(),
    /** What the debug-log rooms' names start with (key "logRoom", else the default). */
    val logRoom: String = DEBUG_ROOM_DEFAULT,
)

/**
 * What the phone keeps of its organisation (spec: "Storage"). The code itself is never kept.
 * - Sealed under the Keystore alias `talq.org.v1`: the brand file's id and its AES key (48 bytes),
 *   all a refresh needs.
 * - Plain, not secret: the verified envelope (`filesDir/org/envelope.json`, checked again at every
 *   start), the logo (`filesDir/org/logo.png`), and the preferences `organisation` (name, welcome,
 *   addresses, accent, theme, issued, brand id; the ETag and the next refresh), read on the main
 *   thread at start so the first frame already has the look.
 * - A held address change: `filesDir/org/pending.json` (the newer envelope) and its addresses.
 * - The ways in (brand key "entries"): the applied file's list, and the record of the ones the person took
 *   with a tap that showed them (rule 1). A door is used only while both name it. No record (a brand stored
 *   by a build that did not know the key): none is used until a tap.
 * - The debug-log receivers and room-name start (brand keys "logTo", "logRoom"), as the applied file has them. Not
 *   there (a brand stored by a build that did not know the keys): read from the stored file at start.
 * Signing out keeps all of it; "Use without an organisation" removes all of it.
 */
internal class OrganisationStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("organisation", Context.MODE_PRIVATE)
    private val dir = File(context.applicationContext.filesDir, "org")
    private val seal = KeystoreSeal("talq.org.v1")

    val logoFile: File get() = File(dir, "logo.png")
    private val envelopeFile get() = File(dir, "envelope.json")
    private val pendingFile get() = File(dir, "pending.json")

    /** The organisation as last stored, from the preferences only (main thread, quick). */
    fun quick(): Organisation? {
        val id = prefs.getString(K_ID, null) ?: return null
        val server = prefs.getString(K_SERVER, null) ?: return null
        return Organisation(
            brandId = id,
            name = prefs.getString(K_NAME, null) ?: return null,
            welcome = prefs.getString(K_WELCOME, null),
            server = server,
            erp = prefs.getString(K_ERP, null),
            accent = prefs.getInt(K_ACCENT, 0),
            theme = prefs.getString(K_THEME, null),
            logo = logoFile,
            issued = prefs.getLong(K_ISSUED, 0),
            entries = acceptedEntries(fileEntries(), record()),
            entriesToAccept = entriesAwaitingTap(fileEntries(), record()),
            logTo = logTo(),
            logRoom = prefs.getString(K_LOG_ROOM, null)?.let { orgLogRoom(it) } ?: DEBUG_ROOM_DEFAULT,
        )
    }

    /** The stored receivers, checked again by the brand file's rule: all of them, or none. */
    private fun logTo(): List<String> =
        prefs.getString(K_LOG_TO, null)?.takeIf { it.isNotEmpty() }?.let { orgLogTo(it.split('\n')) }.orEmpty()

    /** False for a brand stored by a build that did not keep the file's debug-log keys. */
    fun knowsLog(): Boolean = prefs.contains(K_LOG_TO)

    /** The applied file's debug-log keys, read from the stored file by a newer build (see [knowsLog]). */
    fun setLog(logTo: List<String>, logRoom: String?) {
        // Written even when empty: "" is no receiver, a missing key a file not read yet.
        prefs.edit().putString(K_LOG_TO, logTo.joinToString("\n")).putString(K_LOG_ROOM, logRoom).commit()
    }

    /** The record: the ways in the person took (rule 1). Never the file's own list. */
    fun record(): List<String> = stored(K_ENTRIES)

    /** The ways in the applied file lists (less any that a held newer file already dropped, see [hold]). */
    fun fileEntries(): List<String> = stored(K_FILE_ENTRIES)

    /** False for a brand stored by a build that did not keep the file's list of ways in. */
    fun knowsFileEntries(): Boolean = prefs.contains(K_FILE_ENTRIES)

    /** The applied file's list of ways in, read from the stored file by a newer build (see [knowsFileEntries]). */
    fun setFileEntries(list: List<String>) {
        // Written even when empty: "" is a list with nothing in it, a missing key a list not read yet.
        prefs.edit().putString(K_FILE_ENTRIES, list.joinToString("\n")).commit()
    }

    /** A tap took a way in (rule 2): the record as it is now. */
    fun setRecord(record: List<String>) {
        prefs.edit().putString(K_ENTRIES, record.joinToString("\n").ifEmpty { null }).commit()
    }

    fun envelope(): ByteArray? = envelopeFile.takeIf { it.isFile }?.readBytes()

    fun pendingEnvelope(): ByteArray? = pendingFile.takeIf { it.isFile }?.readBytes()

    fun pendingChange(): AddressChange? {
        val newServer = prefs.getString(K_P_SERVER, null) ?: return null
        val oldServer = prefs.getString(K_SERVER, null) ?: return null
        return AddressChange(oldServer, newServer, prefs.getString(K_ERP, null), prefs.getString(K_P_ERP, null))
    }

    /** The brand file's id and key. Off the main thread; throws when the Keystore cannot open them. */
    fun keys(): Derived? {
        val sealed = prefs.getString(K_SEALED, null)?.let { Base64.decode(it, Base64.NO_WRAP) } ?: return null
        val plain = seal.open(sealed)
        if (plain.size != 48) return null
        return Derived(plain.copyOfRange(0, 16), plain.copyOfRange(16, 48)).also { plain.fill(0) }
    }

    /**
     * Stores a verified brand file's content (off the main thread). [keys] only when they change. [record]: the ways
     * in taken so far, or those a card just showed; only the ones this file lists are kept (rule 1: a door it adds
     * waits for a tap, one it drops is gone).
     */
    fun save(payload: BrandPayload, envelope: ByteArray, keys: Derived?, record: List<String>) {
        dir.mkdirs()
        writeWhole(envelopeFile, envelope)
        writeWhole(logoFile, payload.logoPng)
        val editor = prefs.edit()
        if (keys != null) {
            val sealed = seal.seal(keys.fileId + keys.aesKey)
            editor.putString(K_SEALED, Base64.encodeToString(sealed, Base64.NO_WRAP)).remove(K_ETAG)
        }
        editor
            .putString(K_ID, payload.id)
            .putString(K_NAME, payload.name)
            .putString(K_WELCOME, payload.welcome)
            .putString(K_SERVER, payload.server)
            .putString(K_ERP, payload.erp)
            // One string each, in the file's order (the order is the preference among them).
            .putString(K_FILE_ENTRIES, payload.entries.joinToString("\n"))
            .putString(K_ENTRIES, acceptedEntries(payload.entries, record).joinToString("\n").ifEmpty { null })
            .putString(K_LOG_TO, payload.logTo.joinToString("\n"))
            .putString(K_LOG_ROOM, payload.logRoom)
            .putInt(K_ACCENT, payload.accent)
            .putString(K_THEME, payload.theme)
            .putLong(K_ISSUED, payload.issued)
            .remove(K_P_SERVER).remove(K_P_ERP)
            .commit()
        pendingFile.delete()
    }

    /**
     * Holds a newer file whose addresses differ until the person takes it. Its removals apply now, in the same write
     * (rule 3): [record] and [fileEntries] are the taken and the listed ways in narrowed to those it still names, so a
     * door it dropped is neither used nor offered again meanwhile.
     */
    fun hold(envelope: ByteArray, change: AddressChange, record: List<String>, fileEntries: List<String>) {
        dir.mkdirs()
        writeWhole(pendingFile, envelope)
        prefs.edit()
            .putString(K_P_SERVER, change.newServer)
            .putString(K_P_ERP, change.newErp)
            .putString(K_ENTRIES, record.joinToString("\n").ifEmpty { null })
            .putString(K_FILE_ENTRIES, fileEntries.joinToString("\n"))
            .commit()
    }

    var etag: String?
        get() = prefs.getString(K_ETAG, null)
        set(value) = prefs.edit().putString(K_ETAG, value).apply()

    var nextRefreshAt: Long
        get() = prefs.getLong(K_NEXT, 0)
        set(value) = prefs.edit().putLong(K_NEXT, value).apply()

    /** The app version whose start already fetched the brand file: another one fetches at once (refreshIfDue). */
    var refreshedFor: String?
        get() = prefs.getString(K_REFRESHED_FOR, null)
        set(value) = prefs.edit().putString(K_REFRESHED_FOR, value).apply()

    fun clear() {
        prefs.edit().clear().commit()
        dir.listFiles()?.forEach { it.delete() }
    }

    /** A stored list of ways in, checked again by the brand file's rule against the stored server: all of it, or none. */
    private fun stored(key: String): List<String> {
        val server = prefs.getString(K_SERVER, null) ?: return emptyList()
        return prefs.getString(key, null)?.let { orgEntries(it.split('\n'), server) }.orEmpty()
    }

    private fun writeWhole(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.outputStream().use {
            it.write(bytes)
            it.fd.sync()
        }
        if (!tmp.renameTo(target)) {
            target.delete()
            check(tmp.renameTo(target)) { "could not store ${target.name}" }
        }
    }

    private companion object {
        const val K_ID = "brandId"
        const val K_NAME = "name"
        const val K_WELCOME = "welcome"
        const val K_SERVER = "server"
        const val K_ERP = "erp"
        const val K_ACCENT = "accent"
        const val K_THEME = "theme"
        const val K_ISSUED = "issued"
        const val K_SEALED = "sealed"
        const val K_ETAG = "etag"
        const val K_NEXT = "nextRefreshAt"
        const val K_REFRESHED_FOR = "refreshedFor"
        const val K_P_SERVER = "pendingServer"
        const val K_P_ERP = "pendingErp"
        /** The record (rule 1). */
        const val K_ENTRIES = "entries"
        const val K_FILE_ENTRIES = "fileEntries"
        /** The debug-log receivers, one per line ("" = none); [K_LOG_ROOM] absent = the default name. */
        const val K_LOG_TO = "logTo"
        const val K_LOG_ROOM = "logRoom"
    }
}
