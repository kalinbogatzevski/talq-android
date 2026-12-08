package talq.core.org

import talq.core.model.ParticipantType
import talq.core.model.Room
import talq.core.model.RoomType

// "Send debug log": the organisation's brand file names who receives the logs (key "logTo") and the name its rooms
// start with (key "logRoom"). Every user gets a private group conversation of their own with the receivers; TalQ hides
// it from the user's own lists (see [DebugRoomRule]). TalQ for desktop reads the two keys by the same rules.

/** At most this many receivers in a brand file's "logTo". */
const val ORG_LOG_TO_MAX = 4

/** The longest Nextcloud user id "logTo" takes. */
const val LOG_USER_ID_MAX = 64

/** The room-name start when the brand file has no usable "logRoom". */
const val DEBUG_ROOM_DEFAULT = "TalQ Debug"

/** The longest "logRoom", in code points (as "name"). */
const val LOG_ROOM_MAX = 40

/** The longest name of a debug-log room, in code points: the display name is cut to fit. */
const val DEBUG_ROOM_NAME_MAX = 200

/**
 * [list] when it is a valid "logTo" value: 1 to [ORG_LOG_TO_MAX] user ids, each by [isLogUserId], no two the same
 * (case-sensitive). Null otherwise: the list is taken whole or not at all.
 */
fun orgLogTo(list: List<String>): List<String>? {
    if (list.isEmpty() || list.size > ORG_LOG_TO_MAX) return null
    if (list.any { !isLogUserId(it) }) return null
    if (list.toSet().size != list.size) return null
    return list
}

/**
 * A Nextcloud user id as "logTo" takes it: 1 to [LOG_USER_ID_MAX] characters, each an ASCII letter or digit or one of
 * space, `_`, `.`, `@`, `'`, `-`, and no space at either end.
 */
fun isLogUserId(id: String): Boolean {
    if (id.isEmpty() || id.length > LOG_USER_ID_MAX) return false
    if (id.first() == ' ' || id.last() == ' ') return false
    return id.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in " _.@'-" }
}

/** [text] when it is a valid "logRoom" value: checked like "name" ([cleanOrgText], [LOG_ROOM_MAX], not blank). */
fun orgLogRoom(text: String): String? = cleanOrgText(text, LOG_ROOM_MAX)?.takeIf { it.isNotBlank() }

/** What every debug-log room's name starts with: [logRoom], then " · " (U+00B7 with a space either side). */
fun debugRoomPrefix(logRoom: String): String = "$logRoom \u00B7 "

/**
 * The name of the user's debug-log room: [debugRoomPrefix] and the user's [displayName], at most [DEBUG_ROOM_NAME_MAX]
 * code points; the display name is cut, never in the middle of a character.
 */
fun debugRoomName(logRoom: String, displayName: String): String {
    val prefix = debugRoomPrefix(logRoom)
    val room = DEBUG_ROOM_NAME_MAX - codePoints(prefix)
    return prefix + takeCodePoints(displayName, room.coerceAtLeast(0))
}

/** [userId] for a file name: every character outside `[A-Za-z0-9._-]` becomes `_`. */
fun debugLogFileUser(userId: String): String =
    userId.map { if (it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "._-") it else '_' }.joinToString("")

/** The log file's name: `talq-log-<user>-<stamp>.txt`, [stamp] the local time as `yyyyMMdd-HHmmss`. */
fun debugLogFileName(userId: String, stamp: String): String = "talq-log-${debugLogFileUser(userId)}-$stamp.txt"

/**
 * Which conversation is the user's own debug-log room. [receivers]: the organisation's "logTo" (empty: it has none),
 * [logRoom]: its room-name start, [userId]: the account's user id, [storedToken]: the room this account stored, if any.
 */
data class DebugRoomRule(
    val receivers: List<String>,
    val logRoom: String,
    val userId: String,
    val storedToken: String?,
) {
    /**
     * [room] is the user's debug-log room, to hide: the one stored for this account (it passed the members check), or
     * one [hiddenByName] takes (made by another device of the same user).
     */
    fun isOwnRoom(room: Room): Boolean = (storedToken != null && room.token == storedToken) || hiddenByName(room)

    /**
     * [room] is a group whose name starts with [debugRoomPrefix] and that the user owns: only a candidate (another
     * moderator may rename a group), taken once its members are checked (DebugLogRoom.kt).
     */
    fun ownsByName(room: Room): Boolean =
        room.type == RoomType.GROUP && room.participantType == ParticipantType.OWNER && room.name.startsWith(debugRoomPrefix(logRoom))

    /** Of [rooms], those [ownsByName] takes, lowest id first (as desktop): every device of the user tries them alike. */
    fun namedCandidates(rooms: List<Room>): List<Room> = rooms.filter { ownsByName(it) }.sortedBy { it.id }

    /**
     * [room] is hidden by its name: [ownsByName] and archived for this user. Archive is the user's own setting, which
     * no other member can change, so a rename alone never hides a room.
     */
    fun hiddenByName(room: Room): Boolean = ownsByName(room) && room.isArchived

    /** Of [rooms], the one [hiddenByName] takes with the lowest id. */
    fun namedHiddenRoom(rooms: List<Room>): Room? = rooms.filter { hiddenByName(it) }.minByOrNull { it.id }

    /** The user sends logs and receives none: their own room is shown nowhere in TalQ. A receiver sees every room. */
    val hidesOwnRoom: Boolean get() = receivers.isNotEmpty() && userId !in receivers

    /** [room] must not be shown anywhere for this user (see [hidesOwnRoom]). */
    fun hides(room: Room): Boolean = hidesOwnRoom && isOwnRoom(room)

    /** [token] is the stored room and must not be shown (a push about it, before any list). */
    fun hidesToken(token: String): Boolean = hidesOwnRoom && token.isNotEmpty() && token == storedToken
}

private fun codePoints(text: String): Int {
    var n = 0
    var i = 0
    while (i < text.length) {
        i += if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
        n++
    }
    return n
}

private fun takeCodePoints(text: String, max: Int): String {
    var n = 0
    var i = 0
    while (i < text.length && n < max) {
        i += if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
        n++
    }
    return text.substring(0, i)
}
