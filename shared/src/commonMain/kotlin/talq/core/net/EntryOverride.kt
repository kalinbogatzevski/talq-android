package talq.core.net

import talq.core.org.ORG_ENTRIES_MAX

/**
 * The test-only override of an account's entry points (spec 5.14): for trying a door before the organisation's signed
 * brand file lists it. Only a debug build ever reads one (the app decides that, never this core): an unsigned list of
 * hosts that would receive the app password must never reach a release install.
 *
 * The rules are TalQ for desktop's (EntryPointPolicy.h: readTestAddress, testValueHost, testEntryList and the override
 * log lines), value for value and reason for reason, so both apps take and leave out the same addresses for the same
 * reasons and write the same lines. Unlike the brand file's "entries" ([talq.core.org.orgEntries]) any https host is
 * taken (an IP address, a name of a test network): only the debug build of the person testing ever reads these.
 *
 * - [server]: the account's server it was set for. It applies to that account only, so another account signed in on
 *   the same phone never sends its password to these hosts (Android only: desktop's variables have one account).
 * - [entries]: the values as typed. An override that is kept at all supplies the list (desktop's TALQ_TEST_ENTRIES
 *   set): empty means home alone, as a variable set to nothing does on desktop (rule 26). With no override kept the
 *   organisation's taken doors apply, as with the variable unset. Only the list: it never widens the sign-in's mapping
 *   of a Login Flow answer (rule L3).
 * - [pin]: the one entry every request goes through, home or a listed door; the automatic choice is then off (no
 *   checks, no failover, no way back). Null: chosen automatically.
 */
class EntryOverride(val server: String, val entries: List<String>, val pin: String?) {
    /** Whether this override was set for the account on [accountServer] (same scheme, host and port). */
    fun isFor(accountServer: String): Boolean = EntryOrigin.of(server).let { it != null && it == EntryOrigin.of(accountServer) }

    /** The doors this override lists for an account on [accountServer] (none: home alone), and what it leaves out; null: not for it. */
    fun doorsFor(accountServer: String): EntryTestDoors? = if (!isFor(accountServer)) null else entryTestDoors(accountServer, entries)

    /**
     * The entry points this override puts in place for an account on [accountServer]; null: it is not for that account,
     * which keeps its organisation's list. Empty, or every value left out: home alone, as on desktop (the override decided
     * the list).
     */
    fun pointsFor(accountServer: String): EntryPoints? = doorsFor(accountServer)?.let { EntryPoints.of(accountServer, it.doors) }

    /** The entry this override pins for an account on [accountServer]; null: none (or one that is not an address). */
    fun pinFor(accountServer: String): EntryOrigin? =
        pin?.takeIf { isFor(accountServer) }?.let { readEntryTestAddress(it).url }?.let { EntryOrigin.of(it) }

    /**
     * The `[ENTRY] override` lines of a start of the account on [accountServer] whose list is [points], in desktop's order
     * (EntryController::applyEntries and applyTestPin): one `ignored` line per value left out and the `entries=` line;
     * then `pinned` for a pin the list holds or `ignored` for one it does not, home alone included (rule 26: a pin of
     * home is pinned there and changes nothing, any other is left out). Hosts only, never a value as typed: a refused one
     * may carry a password.
     */
    fun startLines(accountServer: String, points: EntryPoints): List<String> {
        if (!isFor(accountServer)) return emptyList()
        val lines = ArrayList<String>()
        val pinRead = pin?.let { readEntryTestAddress(it) }
        doorsFor(accountServer)?.let { d ->
            lines += d.ignored
            lines += entryOverrideLine(d.doors.map(::logHostOf), pinRead?.url?.let(::logHostOf))
        }
        if (pin != null && pinRead != null) {
            val index = pinRead.url?.let { points.indexOf(it) } ?: -1
            lines += if (index >= 0) {
                entryOverridePinnedLine(points.logHost(index))
            } else {
                entryOverrideIgnoredLine(entryTestValueHost(pin), pinRead.refused ?: "not-listed")
            }
        }
        return lines
    }
}

/** One value of the override as read (desktop's readTestAddress): [url], or null and [refused], the log line's reason. */
class EntryTestAddress(val url: String?, val refused: String?)

/**
 * [raw] as an address of the override: trimmed, without a trailing slash; https only, with a host, no user part, no
 * query or fragment. The reasons, checked in this order as on desktop: `not-an-address`, `not-https`, `user-info`,
 * `query`.
 */
fun readEntryTestAddress(raw: String): EntryTestAddress {
    var s = raw.trim()
    while (s.endsWith('/')) s = s.dropLast(1)
    val sep = s.indexOf("://")
    val scheme = if (sep > 0) s.substring(0, sep) else ""
    val authority = if (sep > 0) authorityOf(s.substring(sep + 3)) else ""
    val reason = when {
        // The host part is checked as https whatever the scheme, so another scheme reads as not-https, as on desktop.
        !SCHEME.matches(scheme) || s.any { it.code <= 0x20 || it == '\\' } ||
            EntryOrigin.of("https://" + authority.substringAfterLast('@')) == null -> "not-an-address"
        !scheme.equals("https", ignoreCase = true) -> "not-https"
        '@' in authority -> "user-info"
        '?' in s || '#' in s -> "query"
        else -> null
    }
    return if (reason == null) EntryTestAddress(s, null) else EntryTestAddress(null, reason)
}

/** The host of a value as typed, for a log line (desktop's testValueHost): never the value itself; `?` when it has none. */
fun entryTestValueHost(raw: String): String {
    val s = raw.trim()
    val sep = s.indexOf("://")
    if (sep <= 0) return "?"
    val authority = authorityOf(s.substring(sep + 3)).substringAfterLast('@')
    val host = if (authority.startsWith('[')) authority.substringBefore(']').removePrefix("[") else authority.substringBefore(':')
    return host.lowercase().takeIf { h -> h.isNotEmpty() && h.none { it.code <= 0x20 || it == '\\' } } ?: "?"
}

/** A value of the override left out: its place in the list typed (0 first), its host ([entryTestValueHost]) and why. */
class EntryTestRefusal(val index: Int, val host: String, val reason: String)

/** The doors the override's values make (home not included), and the values left out. */
class EntryTestDoors(val doors: List<String>, val refused: List<EntryTestRefusal>) {
    /** One `[ENTRY] override ignored` line per value left out. */
    val ignored: List<String> get() = refused.map { entryOverrideIgnoredLine(it.host, it.reason) }
}

/**
 * The doors [values] make for an account on [home] (desktop's testEntryList): each read by [readEntryTestAddress], then,
 * like the brand file's doors (5.2), on a host and port of its own (`home`: home's, `repeat`: an earlier one's), with
 * home's path (`other-path`), at most [ORG_ENTRIES_MAX] (`too-many`). A value left out does not stop the others.
 */
fun entryTestDoors(home: String, values: List<String>): EntryTestDoors {
    val homeOrigin = EntryOrigin.of(home)
    val homePath = pathWithoutSlash(home)
    val seen = HashSet<EntryOrigin>()
    val doors = ArrayList<String>()
    val refused = ArrayList<EntryTestRefusal>()
    for ((i, value) in values.withIndex()) {
        if (value.isBlank()) continue
        val read = readEntryTestAddress(value)
        val url = read.url
        val origin = url?.let { EntryOrigin.of(it) }
        if (url == null || origin == null) {
            refused += EntryTestRefusal(i, entryTestValueHost(value), read.refused ?: "not-an-address")
            continue
        }
        val reason = when {
            origin == homeOrigin -> "home"
            origin in seen -> "repeat"
            pathWithoutSlash(url) != homePath -> "other-path"
            doors.size >= ORG_ENTRIES_MAX -> "too-many"
            else -> null
        }
        if (reason != null) {
            refused += EntryTestRefusal(i, entryTestValueHost(value), reason)
            continue
        }
        doors += url
        seen += origin
    }
    return EntryTestDoors(doors, refused)
}

/** What [readEntryOverride] made of what was typed. */
sealed interface EntryOverrideInput {
    /** [override] null: both values empty, so no override. */
    data class Ok(val override: EntryOverride?) : EntryOverrideInput

    /** Not taken: [reason] says why, in words for the person who typed it. */
    data class Refused(val reason: String) : EntryOverrideInput
}

/**
 * [entriesText] (addresses separated by line breaks, spaces or commas) and [pinText], typed in Diagnostics, as an
 * override for the account on [server]. Each value by desktop's rules ([entryTestDoors], [readEntryTestAddress]);
 * nothing is stored while any of them would be left out (the person typing sees why at once, instead of a value that
 * silently does nothing). The pin is only read here: whether the list holds it is judged at start
 * ([EntryOverride.startLines] logs it when it does not; with no ways in typed the list is home alone).
 */
fun readEntryOverride(server: String, entriesText: String, pinText: String): EntryOverrideInput {
    val entries = entryOverrideValues(entriesText)
    val pin = pinText.trim().ifEmpty { null }
    if (entries.isEmpty() && pin == null) return EntryOverrideInput.Ok(null)
    entryTestDoors(server, entries).refused.firstOrNull()?.let { r ->
        val which = "Way in ${r.index + 1}" + if (r.host != "?") " (${r.host})" else ""
        return EntryOverrideInput.Refused("$which: ${reasonWords(r.reason)}.")
    }
    val pinRefused = pin?.let { readEntryTestAddress(it).refused }
    if (pin != null && pinRefused != null) {
        val which = "The pin" + entryTestValueHost(pin).let { if (it != "?") " ($it)" else "" }
        return EntryOverrideInput.Refused("$which: ${reasonWords(pinRefused)}.")
    }
    return EntryOverrideInput.Ok(EntryOverride(server, entries, pin))
}

/** The ways in of the override as stored or typed: separated by line breaks, spaces, tabs or commas; empty ones dropped. */
fun entryOverrideValues(text: String): List<String> =
    text.split('\n', '\r', ' ', '\t', ',').map { it.trim() }.filter { it.isNotEmpty() }

private fun reasonWords(reason: String): String = when (reason) {
    "not-https" -> "https:// only"
    "user-info" -> "no user name or password in the address"
    "query" -> "no ? or # part"
    "home" -> "that is the server itself"
    "repeat" -> "it is listed twice"
    "other-path" -> "it needs the server's own path"
    "too-many" -> "at most $ORG_ENTRIES_MAX ways in"
    else -> "not an address (https:// and a host name)"
}

private val SCHEME = Regex("[A-Za-z][A-Za-z0-9+.-]*")

/** The authority at the start of [rest] (what follows "://"): up to the path, query or fragment. */
private fun authorityOf(rest: String): String = rest.takeWhile { it != '/' && it != '?' && it != '#' }

/** [url]'s path without its query, fragment or trailing slashes ("" for none), as desktop compares paths. */
private fun pathWithoutSlash(url: String): String {
    val sep = url.indexOf("://")
    val rest = if (sep >= 0) url.substring(sep + 3) else url
    val start = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
    if (start < 0 || rest[start] != '/') return ""
    return rest.substring(start).takeWhile { it != '?' && it != '#' }.trimEnd('/')
}

/** A listed address's host as a log line names it; `?` for anything else, never the text itself. */
private fun logHostOf(url: String): String = EntryOrigin.of(url)?.logHost ?: "?"
