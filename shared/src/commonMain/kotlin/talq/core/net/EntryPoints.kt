package talq.core.net

import talq.core.org.sameServer

/**
 * The ways in to one account's Nextcloud, and the URL rules that keep the account ONE account however its
 * bytes travel.
 *
 * Entry 0 is home: the account's own (canonical) server address. It stays the identity everywhere: every
 * key, cache and stored credential, the signaling hello, every link for people. The others are "doors":
 * reverse proxies at other places that forward to the very same Nextcloud, listed by the organisation's
 * signed brand file (key "entries") in its order of preference. A door only carries bytes. Requests are
 * built against home as always, and only their origin (scheme, host, port) is swapped for the active
 * entry's just before they leave; path, query, headers and body stay as they are.
 *
 * With no doors (every account outside an organisation, and every organisation without "entries") all of
 * this is inert: nothing is rewritten, checked or scheduled.
 */

/**
 * The origin of an absolute http(s) URL: the lower-case scheme and host, and the port (the scheme's default
 * when none is written, so `https://a.example.org` and `https://a.example.org:443` are one origin).
 */
data class EntryOrigin(val scheme: String, val host: String, val port: Int) {
    /** `scheme://host`, with `:port` only when it is not the scheme's default. */
    val text: String get() = "$scheme://$logHost"

    /** The host as a log line names it, with `:port` only when it is not the scheme's default. */
    val logHost: String get() = if (port == defaultPort(scheme)) host else "$host:$port"

    companion object {
        /** [url]'s origin, or null when [url] is not an absolute http(s) URL with a plain host part. */
        fun of(url: String): EntryOrigin? = splitOrigin(url)?.first
    }
}

private fun defaultPort(scheme: String): Int = if (scheme == "http") 80 else 443

/**
 * [url]'s origin and the index where its path, query or fragment starts. Null for anything that is not
 * plainly an absolute http(s) URL: another scheme, a user part, a backslash, a space or control character
 * in the host part, a port that is not a number from 1 to 65535. Such a URL is never matched to an entry.
 */
private fun splitOrigin(url: String): Pair<EntryOrigin, Int>? {
    val sep = url.indexOf("://")
    if (sep <= 0) return null
    val scheme = url.substring(0, sep).lowercase()
    if (scheme != "https" && scheme != "http") return null
    val start = sep + 3
    var end = start
    while (end < url.length && url[end] != '/' && url[end] != '?' && url[end] != '#') end++
    val authority = url.substring(start, end)
    if (authority.isEmpty() || authority.any { it == '@' || it == '\\' || it.code <= 0x20 }) return null
    val host: String
    val portText: String?
    if (authority.startsWith('[')) {
        val close = authority.indexOf(']')
        if (close < 0) return null
        host = authority.substring(0, close + 1)
        val rest = authority.substring(close + 1)
        portText = when {
            rest.isEmpty() -> null
            rest.startsWith(':') -> rest.substring(1)
            else -> return null
        }
    } else {
        host = authority.substringBefore(':')
        portText = if (':' in authority) authority.substringAfter(':') else null
    }
    if (host.isEmpty()) return null
    val port = if (portText == null) {
        defaultPort(scheme)
    } else {
        if (portText.isEmpty() || portText.length > 5 || !portText.all { it in '0'..'9' }) return null
        portText.toInt().takeIf { it in 1..65535 } ?: return null
    }
    return EntryOrigin(scheme, host.lowercase(), port) to end
}

/** Where a redirect may go (URL rule U4). */
sealed interface EntryRedirect {
    /**
     * On this account's server: home, a door (its origin put back to home's, so the next hop is built
     * against home and rewritten like any other request), or a relative location from a request that went
     * to home or a door, which the caller resolves against the home URL it sent.
     */
    data class Own(val url: String) : EntryRedirect

    /** Any other host, or a location that cannot be read plainly: never followed with credentials. */
    data class Foreign(val url: String) : EntryRedirect
}

/** A URL scheme at the start of a location (`https:`, `javascript:`). */
private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")

/**
 * The entry points of one account: [urls] holds home first, then the doors in the brand file's order.
 * Build it with [entryPointsFor] (or [homeOnly] / [of]). Immutable; which entry is active is the caller's state.
 */
class EntryPoints private constructor(
    val urls: List<String>,
    private val homeOrigin: EntryOrigin?,
    private val doorOrigins: List<EntryOrigin>,
) {
    /** The account's canonical server address. */
    val home: String get() = urls[0]

    val size: Int get() = urls.size

    /** False when there is only home: then nothing about entry points may run (no checks, no timers). */
    val hasDoors: Boolean get() = doorOrigins.isNotEmpty()

    /** Entry [index]'s origin (0 = home), or null. */
    fun origin(index: Int): EntryOrigin? = if (index == 0) homeOrigin else doorOrigins.getOrNull(index - 1)

    /** The host an `[ENTRY]` log line names for entry [index]. */
    fun logHost(index: Int): String = origin(index)?.logHost ?: urls.getOrElse(index) { "?" }

    /** The entry whose origin [url] has exactly (scheme, host and port): 0 home, 1 and up a door, -1 none. */
    fun indexOf(url: String): Int = EntryOrigin.of(url)?.let { indexOf(it) } ?: -1

    fun indexOf(origin: EntryOrigin): Int = when {
        origin == homeOrigin -> 0
        else -> doorOrigins.indexOf(origin).let { if (it < 0) -1 else it + 1 }
    }

    /**
     * Whether [url] is on this account's server (rule C2): home or one of the doors, exact scheme, host and
     * port, never a suffix. Every "may the app password go there" check asks this, so a door that carries a
     * stream or a preview still gets the Authorization header and nothing else does.
     */
    fun isOwn(url: String): Boolean = indexOf(url) >= 0

    /**
     * Rule U1: [url] sent through entry [active]. Only a URL aimed exactly at home's origin is rewritten, and
     * only its origin; path, query and fragment stay byte for byte. Everything else (signaling, TURN, ERP,
     * updates, brand files, links) leaves unchanged, and so does every URL while home is active.
     */
    fun toEntry(url: String, active: Int): String {
        if (active <= 0 || active > doorOrigins.size) return url
        val (origin, rest) = splitOrigin(url) ?: return url
        if (origin != homeOrigin) return url
        return doorOrigins[active - 1].text + url.substring(rest)
    }

    /**
     * Rule U3: [url] with a door's origin put back to home's (a reply's own URL after the rewrite, or an
     * absolute URL the server made through a misconfigured door). Anything else is returned unchanged.
     */
    fun toHome(url: String): String {
        val home = homeOrigin ?: return url
        if (doorOrigins.isEmpty()) return url
        val (origin, rest) = splitOrigin(url) ?: return url
        if (origin !in doorOrigins) return url
        return home.text + url.substring(rest)
    }

    /**
     * Rule U4: what to do with a redirect's [location] from a request sent to [from]. A location on home or
     * on a door is [EntryRedirect.Own], mapped to home; so is a relative one, but only when [from] itself was
     * home or a door (after a hop to another host, its relative locations stay on that host). Anything else
     * is [EntryRedirect.Foreign] and is never followed with credentials. A location with a backslash or a space or control character inside is read
     * as foreign too: URL parsers disagree about those (`/\evil.example` is a host to some), and a wrong
     * guess would send the password to another host.
     */
    fun redirect(location: String, from: String): EntryRedirect {
        val loc = location.trim { it.code <= 0x20 }
        if (loc.isEmpty() || loc.any { it.code <= 0x20 || it == '\\' }) return EntryRedirect.Foreign(location)
        val relative: EntryRedirect = if (indexOf(from) >= 0) EntryRedirect.Own(loc) else EntryRedirect.Foreign(loc)
        val absolute = when {
            loc.startsWith("//") -> (EntryOrigin.of(from)?.scheme ?: return EntryRedirect.Foreign(location)) + ":" + loc
            loc.startsWith("/") -> return relative
            SCHEME_PREFIX.containsMatchIn(loc) -> loc
            else -> return relative
        }
        val (origin, rest) = splitOrigin(absolute) ?: return EntryRedirect.Foreign(absolute)
        val home = homeOrigin ?: return EntryRedirect.Foreign(absolute)
        return if (indexOf(origin) < 0) EntryRedirect.Foreign(absolute) else EntryRedirect.Own(home.text + absolute.substring(rest))
    }

    override fun toString(): String = "EntryPoints(home + ${doorOrigins.size} doors)"

    companion object {
        /** Home alone: every account outside an organisation, and every organisation without "entries". */
        fun homeOnly(server: String): EntryPoints = EntryPoints(listOf(server), EntryOrigin.of(server), emptyList())

        /**
         * [server] and its [doors]. The doors are taken whole or not at all: each must be https on an origin
         * of its own (not home's, not another door's). The brand file's rules already refuse such a list;
         * this is the last line, so that a bad list can only ever mean "home alone".
         */
        fun of(server: String, doors: List<String>): EntryPoints {
            val home = EntryOrigin.of(server)
            if (home == null || doors.isEmpty()) return homeOnly(server)
            val seen = HashSet<EntryOrigin>().apply { add(home) }
            val origins = ArrayList<EntryOrigin>(doors.size)
            for (door in doors) {
                val o = EntryOrigin.of(door)
                if (o == null || o.scheme != "https" || !seen.add(o)) return homeOnly(server)
                origins += o
            }
            return EntryPoints(listOf(server) + doors, home, origins)
        }
    }
}

/**
 * The entry points of an account signed in on [accountServer] (spec 5.2): its organisation's [orgEntries]
 * only while the account's server IS the organisation's server ([orgServer], compared as [sameServer] does:
 * https, the same host and port, and the same path); home alone otherwise. The app password of an account on
 * another server must never reach an organisation's doors, and the path counts too (rule 5): the origin swap
 * keeps a request's path, so an account on another path of the same host would reach another Nextcloud
 * through a door.
 */
fun entryPointsFor(accountServer: String, orgServer: String?, orgEntries: List<String>): EntryPoints {
    if (orgServer == null || orgEntries.isEmpty()) return EntryPoints.homeOnly(accountServer)
    if (!sameServer(accountServer, orgServer)) return EntryPoints.homeOnly(accountServer)
    return EntryPoints.of(accountServer, orgEntries)
}
