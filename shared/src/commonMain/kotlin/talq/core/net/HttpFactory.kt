package talq.core.net

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.UserAgent
import io.ktor.client.plugins.cookies.AcceptAllCookiesStorage
import io.ktor.client.plugins.cookies.CookiesStorage
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.http.Cookie
import io.ktor.http.Url
import talq.core.TalqCore

/** Platform engine (OkHttp on Android and on the JVM). */
internal expect fun platformHttpClient(config: HttpClientConfig<*>.() -> Unit): HttpClient

/**
 * The same engine for the clients of an account with entry points: every request to the account's server goes
 * through [route]'s active entry (the platform's interceptor rewrites its origin just before it leaves), and what
 * comes back is reported to [route]. Only for clients that talk to the account's own Nextcloud.
 */
internal expect fun platformEntryHttpClient(route: EntryRoute, config: HttpClientConfig<*>.() -> Unit): HttpClient

/**
 * The same engine for a long-lived WebSocket that pings every [pingMillis] (a missing pong
 * fails the socket). OkHttp takes the ping from its own configuration, not from Ktor's
 * WebSockets plugin.
 */
internal expect fun platformWebSocketHttpClient(pingMillis: Long, configure: HttpClientConfig<*>.() -> Unit): HttpClient

/**
 * [failure] (of a request that got no answer) came before anything could be sent: no address for the
 * host, or no connection to it. Only what is certain counts; a broken connection or a timeout after
 * the connection stood may have reached the server.
 */
internal expect fun neverLeftThePhone(failure: Throwable): Boolean

/**
 * [failure] is a door's 401 while its check is open (D10), as the account's HTTP clients hand it to the request's
 * owner (a failed connection, never a 401). The server refused the request, so it stored nothing: spec 5.15 rule 8
 * spends no give-up budget on it.
 */
internal expect fun refusedThroughDoor(failure: Throwable): Boolean

/**
 * The client for the call backend's signaling socket: WebSockets, a 30 s ping, a 10 s connect
 * timeout and no request timeout (the socket lives for the whole call and beyond). OkHttp drops
 * the socket when a pong is not back by the next ping; the server answers pings only between
 * the messages it handles, which can take up to its media-server timeout (25 s), so the ping
 * must not be shorter than 30 s.
 */
fun newHpbHttpClient(userAgent: String = TalqCore.userAgent): HttpClient = platformWebSocketHttpClient(30_000) {
    expectSuccess = false
    install(UserAgent) { agent = userAgent }
    install(WebSockets)
    install(HttpTimeout) { connectTimeoutMillis = 10_000 }
}

/**
 * The one HTTP client configuration used everywhere. Non-2xx answers are NOT exceptions here:
 * [talq.core.TalkClient] maps status codes to [talq.core.TalkError] itself.
 *
 * Cookies are kept in memory for the life of the client: Talk ties joining a call to the PHP
 * session that joined the conversation (`participants/active`), so both requests must carry the
 * same session cookie, or joining the call answers 404. They stay keyed by the account's own server
 * whichever entry carries the bytes: the cookie plugin sits above the engine and sees that address only.
 *
 * [route]: the account's entry points; null (an account with home alone, outside its organisation's server) builds
 * exactly the client of before. A route without doors (inert, on the organisation's server) rewrites nothing until a
 * door is taken.
 */
fun newTalkHttpClient(userAgent: String = TalqCore.userAgent, route: EntryRoute? = null): HttpClient {
    val setup: HttpClientConfig<*>.() -> Unit = {
        expectSuccess = false
        followRedirects = true
        install(UserAgent) { agent = userAgent }
        install(HttpCookies) { storage = OneSessionCookies() }
        install(HttpTimeout) {
            connectTimeoutMillis = 15_000
            requestTimeoutMillis = 30_000
            socketTimeoutMillis = 30_000
        }
    }
    return if (route == null) platformHttpClient(setup) else platformEntryHttpClient(route, setup)
}

/** The client that carries a typed password ([talq.core.auth.PasswordSignIn]): no cookies, no redirects. */
fun newPasswordHttpClient(userAgent: String = TalqCore.userAgent): HttpClient = platformHttpClient {
    expectSuccess = false
    followRedirects = false
    install(UserAgent) { agent = userAgent }
    install(HttpTimeout) {
        connectTimeoutMillis = 15_000
        requestTimeoutMillis = 30_000
        socketTimeoutMillis = 30_000
    }
}

/**
 * The client of the entry points' own checks ([EntryProber]): no cookies, no redirects, [ENTRY_CHECK_TIMEOUT_MS]
 * for everything. Never routed: a check names the entry it means.
 */
fun newEntryProbeHttpClient(userAgent: String = TalqCore.userAgent): HttpClient = platformHttpClient {
    expectSuccess = false
    followRedirects = false
    install(UserAgent) { agent = userAgent }
    install(HttpTimeout) {
        connectTimeoutMillis = ENTRY_CHECK_TIMEOUT_MS
        requestTimeoutMillis = ENTRY_CHECK_TIMEOUT_MS
        socketTimeoutMillis = ENTRY_CHECK_TIMEOUT_MS
    }
}

/**
 * The server's cookies, of ONE of its sessions. Opening an account sends two requests at once, both without
 * a cookie, and the server starts a session for each: the cookies of one belong together (its id, and the key
 * its data is sealed with), and those of two answers must not mix. Those of the answer to who the user is are
 * left out.
 */
private class OneSessionCookies(private val kept: CookiesStorage = AcceptAllCookiesStorage()) : CookiesStorage by kept {
    override suspend fun addCookie(requestUrl: Url, cookie: Cookie) {
        if (!requestUrl.encodedPath.endsWith("/cloud/user")) kept.addCookie(requestUrl, cookie)
    }
}
