package talq.core.settingssync

import kotlin.math.floor

// The shared settings file, version 1: ONE small hidden file, /.talq-settings.json, at the root of the
// user's own WebDAV home, read and written by every TalQ app of the user that has "Keep my settings in
// sync" on, TalQ for desktop included. Its bytes and its reading are an interop contract with desktop,
// pinned by a golden file and by hostile inputs both apps check (shared/src/jvmMain/.../SettingsSyncCheck.kt):
//
//   {
//       "keys": {
//           "theme": {
//               "by": "0123456789abcdef",
//               "t": 1796644800000,
//               "v": "paper"
//           }
//       },
//       "v": 1
//   }
//
// Every key carries its value, when the change was made (ms since 1970 UTC) and which device made it;
// the newest entry per key wins (SettingsMerge.kt). A key or a value this app does not know is carried
// back exactly as read, so a newer app can add some without older apps destroying them.
//
// Reading is STRICT (THE INTEROP RULE): a file with any malformed part is unreadable as a whole, and an
// unreadable or newer file is never written over. A value of the right type and alphabet that this app
// cannot show (a future theme) is NOT malformed: it is only "cannot show".

/** The shared file at the root of the user's own WebDAV home, beside the folders file. */
const val REMOTE_SETTINGS_FILE = ".talq-settings.json"

const val SETTINGS_FILE_VERSION = 1

/** A legal file is about 1 KB; the caps keep a hostile one cheap to refuse. A writer never sends more. */
const val MAX_SETTINGS_FILE_BYTES = 65_536
const val MAX_SETTINGS_KEYS = 64

/** An entry's `t`: 1 .. 2100-01-01 00:00 UTC, inclusive. */
const val MIN_SETTING_TIME = 1L
const val MAX_SETTING_TIME = 4_102_444_800_000L

/** An unknown key's whole-number value: within what a double holds exactly (both apps read JSON numbers as doubles). */
const val MAX_SETTING_WHOLE = 9_007_199_254_740_991L

const val SETTING_THEME = "theme"
const val SETTING_CHAT_BACKGROUND = "chat_background"
const val SETTING_LIST_SORT = "list_sort"
const val SETTING_LIST_FILTER = "list_filter"
const val SETTING_MESSAGE_SOUND = "message_sound"
const val SETTING_RINGTONE = "ringtone"
const val SETTING_COUNT_MUTED = "count_muted"

/**
 * The camera background in calls (added 2026-12-12, #225): `off`, `blur`, one of the eight pictures both apps
 * ship (the file name without its number and extension: `7_library.jpg` = `library`), or `custom`, the user's
 * own picture, which never leaves the device (so, like a phone's own sound, no app can show it).
 */
const val SETTING_CALL_BACKGROUND = "call_background"

/**
 * The conversation list beside an open conversation and where a conversation's topics are shown (added 2026-12-20;
 * `ListMode` and `TopicView` ids). A conversation's own choice of view is not synced.
 */
const val SETTING_CHAT_LIST = "chat_list"
const val SETTING_TOPIC_VIEW = "topic_view"

/**
 * A sound picked from a phone's own list. Its address and title never leave the phone, so no app can
 * play it from the file: every app "cannot show" it.
 */
const val WIRE_CUSTOM = "custom"

/** A value in the file: a token (`[a-z0-9_]{1,32}`), a boolean, or (unknown keys only) a whole number. */
sealed interface SettingValue {
    data class Token(val text: String) : SettingValue

    data class Flag(val on: Boolean) : SettingValue

    data class Whole(val number: Long) : SettingValue
}

/** One key's entry: its value [v], when the change was made [t] (ms, UTC) and the device that made it [by]. */
data class SettingsEntry(val v: SettingValue, val t: Long, val by: String)

enum class SettingType { Token, Flag }

/** A key this version knows: its type and every value any app may write for it. */
class SettingKeyDef(val name: String, val type: SettingType, val vocabulary: Set<String>)

/**
 * The keys of version 1 (seven at first, `call_background` added later without a version bump: an older app
 * carries it like any unknown key), with desktop's stored ids where desktop has the value.
 */
val SETTINGS_KEYS: List<SettingKeyDef> = listOf(
    SettingKeyDef(SETTING_THEME, SettingType.Token, setOf("ember", "warm", "vivid", "paper", "system")),
    SettingKeyDef(SETTING_CHAT_BACKGROUND, SettingType.Token, setOf("festive", "doodles", "nature", "shapes", "plain")),
    SettingKeyDef(SETTING_LIST_SORT, SettingType.Token, setOf("recent", "unread", "name")),
    SettingKeyDef(SETTING_LIST_FILTER, SettingType.Token, setOf("all", "unread", "favorites", "direct", "groups", "archived")),
    SettingKeyDef(
        SETTING_MESSAGE_SOUND,
        SettingType.Token,
        setOf("none", "system", "chime", "pop", "ding", "notify", "soft", "tone", WIRE_CUSTOM),
    ),
    SettingKeyDef(
        SETTING_RINGTONE,
        SettingType.Token,
        setOf("classic", "bright", "soft", "landline", "uk", "oldphone", "trill", "default", "none", "system", WIRE_CUSTOM),
    ),
    SettingKeyDef(SETTING_COUNT_MUTED, SettingType.Flag, emptySet()),
    SettingKeyDef(
        SETTING_CALL_BACKGROUND,
        SettingType.Token,
        setOf("off", "blur", "office", "home", "abstract", "beach", "park", "theater", "library", "space_station", WIRE_CUSTOM),
    ),
    SettingKeyDef(SETTING_CHAT_LIST, SettingType.Token, setOf("full", "topics", "icons")),
    SettingKeyDef(SETTING_TOPIC_VIEW, SettingType.Token, setOf("bar", "column", "list")),
)

/**
 * Added sticker sets (since 0.28.3 and desktop 1.14.0): one boolean key per set of the public collection, `stickers_<id>`,
 * true = added, false = removed again. One key each, so two devices that add different sets keep both. A set's id has
 * `-` where the key has `_` (an id never has `_`). An older app carries them like any unknown key.
 */
const val STICKER_KEY_PREFIX = "stickers_"

/** Stands in a set of owned keys for all of them; never a key itself. */
const val EVERY_STICKER_KEY = "stickers_*"

/** No more than these in the file, so they can never fill it ([MAX_SETTINGS_KEYS]) and stop the sync. */
const val MAX_STICKER_KEYS = 40

fun isStickerKey(name: String): Boolean {
    if (!name.startsWith(STICKER_KEY_PREFIX)) return false
    val id = name.removePrefix(STICKER_KEY_PREFIX)
    return id.length in 2..16 && id.first() != '_' && id.last() != '_' && id.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }
}

fun stickerKey(set: String): String = STICKER_KEY_PREFIX + set.replace('-', '_')

fun stickerSetOf(key: String): String = key.removePrefix(STICKER_KEY_PREFIX).replace('_', '-')

/** The owned keys, with [EVERY_STICKER_KEY] replaced by the sticker keys found in [among], in name order. */
internal fun ownedAmong(owned: Set<String>, vararg among: Set<String>): Set<String> {
    if (EVERY_STICKER_KEY !in owned) return owned
    return (owned - EVERY_STICKER_KEY) + among.flatMap { keys -> keys.filter(::isStickerKey) }.sorted()
}

fun settingKeyDef(name: String): SettingKeyDef? =
    SETTINGS_KEYS.firstOrNull { it.name == name } ?: if (isStickerKey(name)) SettingKeyDef(name, SettingType.Flag, emptySet()) else null

/**
 * The keys this app has a setting for. Not count_muted: the phone has no "Count muted chats" switch, and
 * adding one would change its unread numbers, a feature of its own; it is carried like an unknown key.
 */
val ANDROID_OWNED_KEYS: Set<String> = setOf(
    SETTING_THEME,
    SETTING_CHAT_BACKGROUND,
    SETTING_LIST_SORT,
    SETTING_LIST_FILTER,
    SETTING_MESSAGE_SOUND,
    SETTING_RINGTONE,
    SETTING_CALL_BACKGROUND,
    SETTING_CHAT_LIST,
    SETTING_TOPIC_VIEW,
    EVERY_STICKER_KEY,
)

/**
 * Whether this app can show [value] for [key]: everything in the key's vocabulary but desktop's own
 * synthesised ringtone ("default") and a phone's own picked sound ("custom"). A value from a future
 * app (outside the vocabulary) cannot be shown either: it stays in the file, the setting here stays as it is.
 */
fun androidCanShow(key: String, value: SettingValue): Boolean {
    if (isStickerKey(key)) return value is SettingValue.Flag
    if (key !in ANDROID_OWNED_KEYS) return false
    val def = settingKeyDef(key) ?: return false
    val token = (value as? SettingValue.Token)?.text ?: return false
    if (token == WIRE_CUSTOM) return false
    if (key == SETTING_RINGTONE && token == "default") return false
    return token in def.vocabulary
}

fun isSettingKeyName(s: String): Boolean =
    s.length in 1..32 && s[0] in 'a'..'z' && s.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }

fun isSettingToken(s: String): Boolean = s.length in 1..32 && s.all { it in 'a'..'z' || it in '0'..'9' || it == '_' }

/** A device id: 16 lowercase hex digits from a random source, nothing derived from the device or the account. */
fun isDeviceId(s: String): Boolean = s.length == 16 && s.all { it in '0'..'9' || it in 'a'..'f' }

private const val HEX = "0123456789abcdef"

/** The device id made from 8 random bytes (the caller's cryptographic source). */
fun deviceIdFrom(random: ByteArray): String {
    require(random.size == 8) { "a device id is made from 8 bytes" }
    val out = StringBuilder(16)
    for (b in random) {
        val x = b.toInt() and 0xFF
        out.append(HEX[x shr 4]).append(HEX[x and 0xF])
    }
    return out.toString()
}

// ---------------------------------------------------------------------------------------------
// Reading

enum class SettingsFileKind {
    /** Nothing written yet (zero bytes, or only whitespace): merged like a missing file. */
    Absent,
    Present,
    /** Written by a newer format: pause, never write. */
    Newer,
    /** Malformed in any part: pause, never write. */
    Unreadable,
}

/** [entries] is set only for Present. */
class SettingsDecode(val kind: SettingsFileKind, val entries: Map<String, SettingsEntry> = emptyMap())

private val ABSENT = SettingsDecode(SettingsFileKind.Absent)
private val NEWER = SettingsDecode(SettingsFileKind.Newer)
private val UNREADABLE = SettingsDecode(SettingsFileKind.Unreadable)

/** The reading rules of version 1, in their order (the first that fires decides). Never throws. */
fun decodeSettingsFile(bytes: ByteArray): SettingsDecode {
    if (bytes.size > MAX_SETTINGS_FILE_BYTES) return UNREADABLE
    // A hand edit in an old editor prepends a UTF-8 byte-order mark; that is not damage.
    val start = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
    if (isJsonBlank(bytes, start)) return ABSENT
    val text = try {
        bytes.decodeToString(start, bytes.size, throwOnInvalidSequence = true)
    } catch (e: Exception) {
        return UNREADABLE
    }
    val root = readStrictObject(text) ?: return UNREADABLE
    // The version first: a newer file may have any shape, and is left alone whatever it holds.
    val v = root.members["v"] as? StrictNumber ?: return UNREADABLE
    if (!isWhole(v.value) || v.value < 1.0) return UNREADABLE
    if (v.value > SETTINGS_FILE_VERSION.toDouble()) return NEWER
    // Any new root member needs a new version.
    for (name in root.members.keys) if (name != "keys" && name != "v") return UNREADABLE
    val keys = root.members["keys"] as? StrictObject ?: return UNREADABLE
    if (keys.members.size > MAX_SETTINGS_KEYS) return UNREADABLE
    val entries = LinkedHashMap<String, SettingsEntry>()
    for ((name, node) in keys.members) {
        if (!isSettingKeyName(name)) return UNREADABLE
        entries[name] = entryOf(name, node) ?: return UNREADABLE
    }
    return SettingsDecode(SettingsFileKind.Present, entries)
}

// Only JSON's own whitespace: a file of other blanks is not "nobody wrote yet", it is damage.
private fun isJsonBlank(bytes: ByteArray, from: Int): Boolean {
    for (k in from until bytes.size) {
        val b = bytes[k].toInt()
        if (b != 0x20 && b != 0x09 && b != 0x0A && b != 0x0D) return false
    }
    return true
}

private fun isWhole(d: Double): Boolean = d.isFinite() && d == floor(d)

/** An entry has exactly by, t and v. */
private fun entryOf(key: String, node: StrictNode): SettingsEntry? {
    val o = node as? StrictObject ?: return null
    if (o.members.size != 3) return null
    val by = (o.members["by"] as? StrictString)?.value ?: return null
    if (!isDeviceId(by)) return null
    val t = timeOf(o.members["t"]) ?: return null
    val v = valueOf(key, o.members["v"] ?: return null) ?: return null
    return SettingsEntry(v, t, by)
}

/** "Whole" is judged on the value, so 1796637600000.0 and 1.7966376e12 are read (and written back as digits). */
private fun timeOf(node: StrictNode?): Long? {
    val d = (node as? StrictNumber)?.value ?: return null
    if (!isWhole(d) || d < MIN_SETTING_TIME.toDouble() || d > MAX_SETTING_TIME.toDouble()) return null
    return d.toLong()
}

/** A known key's value must have that key's type; an unknown key's may be a token, a boolean or a whole number. */
private fun valueOf(key: String, node: StrictNode): SettingValue? {
    val def = settingKeyDef(key)
    if (def != null) {
        return when (def.type) {
            SettingType.Token -> (node as? StrictString)?.value?.takeIf { isSettingToken(it) }?.let { SettingValue.Token(it) }
            SettingType.Flag -> (node as? StrictBool)?.let { SettingValue.Flag(it.value) }
        }
    }
    return when (node) {
        is StrictString -> if (isSettingToken(node.value)) SettingValue.Token(node.value) else null
        is StrictBool -> SettingValue.Flag(node.value)
        is StrictNumber -> {
            val d = node.value
            if (isWhole(d) && d >= -MAX_SETTING_WHOLE.toDouble() && d <= MAX_SETTING_WHOLE.toDouble()) SettingValue.Whole(d.toLong()) else null
        }
        else -> null
    }
}

// ---------------------------------------------------------------------------------------------
// Writing

/**
 * The bytes TalQ for desktop writes for [entries] (QJsonDocument::Indented): members sorted by name,
 * four spaces per level, `"name": value`, LF line ends and a final LF. Strings need no escaping (the
 * allowed alphabets hold nothing that would need it). Whether to upload is decided on the entries,
 * never on these bytes.
 */
fun encodeSettingsFile(entries: Map<String, SettingsEntry>): ByteArray {
    val out = StringBuilder(48 + entries.size * 120)
    out.append("{\n    \"keys\": {\n")
    val names = entries.keys.sorted()
    for (i in names.indices) {
        val e = entries.getValue(names[i])
        out.append("        \"").append(names[i]).append("\": {\n")
        out.append("            \"by\": \"").append(e.by).append("\",\n")
        out.append("            \"t\": ").append(e.t.toString()).append(",\n")
        out.append("            \"v\": ")
        appendSettingValue(out, e.v)
        out.append("\n        }")
        out.append(if (i < names.size - 1) ",\n" else "\n")
    }
    out.append("    },\n    \"v\": ").append(SETTINGS_FILE_VERSION.toString()).append("\n}\n")
    return out.toString().encodeToByteArray()
}

private fun appendSettingValue(out: StringBuilder, v: SettingValue) {
    when (v) {
        is SettingValue.Token -> out.append('"').append(v.text).append('"')
        is SettingValue.Flag -> out.append(if (v.on) "true" else "false")
        is SettingValue.Whole -> out.append(v.number.toString())
    }
}

// ---------------------------------------------------------------------------------------------
// The sidecar: what this device last agreed with the file, per key it owns. Derived data, this
// device's own (not shared, so not byte-pinned): anything wrong with it reads as "none", and the next
// cycle is a first contact, where the file wins, which is the safe direction.
//
//   {"entries":{"theme":{"by":"...","local":"paper","t":1796644800000,"v":"system"}},"scope":"<scope key>","v":1}

/**
 * The entry this device last agreed with ([entry]: the file's, or its own that it uploaded) and
 * [local], the wire value of the setting here at that moment (null when it was unset). A change made
 * here is found by comparing the setting with [local], never by trusting a setter alone.
 */
data class SettingsSidecarEntry(val entry: SettingsEntry, val local: SettingValue?)

private const val SIDECAR_VERSION = 1

fun encodeSettingsSidecar(scope: String, entries: Map<String, SettingsSidecarEntry>): String {
    val out = StringBuilder(64 + entries.size * 96)
    out.append("{\"entries\":{")
    val names = entries.keys.sorted()
    for (i in names.indices) {
        val e = entries.getValue(names[i])
        if (i > 0) out.append(',')
        out.append('"').append(names[i]).append("\":{\"by\":\"").append(e.entry.by).append("\",\"local\":")
        val local = e.local
        if (local == null) out.append("null") else appendSettingValue(out, local)
        out.append(",\"t\":").append(e.entry.t.toString()).append(",\"v\":")
        appendSettingValue(out, e.entry.v)
        out.append('}')
    }
    out.append("},\"scope\":\"").append(scope).append("\",\"v\":").append(SIDECAR_VERSION.toString()).append('}')
    return out.toString()
}

/** Null (a first contact follows) when [text] is not exactly a sidecar of this version for [scope]. */
fun decodeSettingsSidecar(text: String, scope: String): Map<String, SettingsSidecarEntry>? {
    val root = readStrictObject(text) ?: return null
    if (root.members.size != 3) return null
    val v = root.members["v"] as? StrictNumber ?: return null
    if (v.value != SIDECAR_VERSION.toDouble()) return null
    if ((root.members["scope"] as? StrictString)?.value != scope) return null
    val entries = root.members["entries"] as? StrictObject ?: return null
    val out = LinkedHashMap<String, SettingsSidecarEntry>()
    for ((key, node) in entries.members) {
        if (settingKeyDef(key) == null) return null
        val o = node as? StrictObject ?: return null
        if (o.members.size != 4) return null
        val by = (o.members["by"] as? StrictString)?.value ?: return null
        if (!isDeviceId(by)) return null
        val t = timeOf(o.members["t"]) ?: return null
        val value = valueOf(key, o.members["v"] ?: return null) ?: return null
        val localNode = o.members["local"] ?: return null
        val local = if (localNode is StrictNull) null else (valueOf(key, localNode) ?: return null)
        out[key] = SettingsSidecarEntry(SettingsEntry(value, t, by), local)
    }
    return out
}
