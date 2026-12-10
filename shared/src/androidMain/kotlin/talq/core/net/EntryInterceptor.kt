package talq.core.net

import io.ktor.client.engine.okhttp.OkHttpConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.ConnectException
import java.net.ProtocolException
import java.net.SocketTimeoutException

/**
 * Sends an OkHttp client's requests to the account's server through its route (see [EntryRoute]). Install
 * it only on clients that talk to the account's own Nextcloud for the session.
 *
 * [followRedirects]: this client follows its redirects here (the client itself must follow none): an application
 * interceptor never sees the hops OkHttp follows by itself, so they would leave without the rewrite. A Ktor
 * client follows them above the engine (GET and HEAD only, its HttpRedirect default), and each hop comes through
 * here anyway. [authorizesOnWire]: the client adds the Authorization header later, in a network interceptor (the
 * media players), so every request it sends to the account's server counts as one that carries the password.
 */
fun OkHttpClient.Builder.entryRoute(
    routeOf: () -> EntryRoute?,
    followRedirects: Boolean = false,
    authorizesOnWire: Boolean = false,
): OkHttpClient.Builder =
    addInterceptor(EntryInterceptor(routeOf, followRedirects, authorizesOnWire)).addNetworkInterceptor(EntryMarker)

/** The same for a Ktor client on OkHttp (which follows redirects itself, above the engine). */
fun OkHttpConfig.entryRoute(routeOf: () -> EntryRoute?) {
    addInterceptor(EntryInterceptor(routeOf, followRedirects = false, authorizesOnWire = false))
    addNetworkInterceptor(EntryMarker)
}

/**
 * The one hook per HTTP client (spec 5.1): a request aimed at the account's own server leaves through the active
 * entry (only its scheme, host and port change; path, query, headers and body stay), and what came back is told
 * to the route. A client without a route, or a route without doors, sends everything as it always did.
 *
 * Only an IOException ever leaves here: OkHttp rethrows anything else on its own thread, which ends the app.
 */
private class EntryInterceptor(
    private val routeOf: () -> EntryRoute?,
    private val followRedirects: Boolean,
    private val authorizesOnWire: Boolean,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val route = guard { routeOf() }
        if (!followRedirects) return send(chain, route, chain.request())
        var request = chain.request()
        var hops = 0
        while (true) {
            val response = send(chain, route, request)
            val next = followUp(route, request, response) ?: return response
            response.close()
            if (++hops > MAX_FOLLOW_UPS) throw ProtocolException("Too many follow-up requests: $hops")
            request = next
        }
    }

    private fun send(chain: Interceptor.Chain, route: EntryRoute?, request: Request): Response {
        val plan = route?.let { r -> guard { r.plan(request.url.toString()) } }
        val target = plan?.url?.toHttpUrlOrNull()
        if (route == null || plan == null || target == null) return chain.proceed(request)
        val authorized = authorizesOnWire || request.header("Authorization") != null
        // A door's 401 is not confirmed yet: nothing that carries the password goes to the server but the route's own
        // probe (D10, rule 10); a request without it goes as usual. The caller reads it as "no connection", and it
        // provably never left the phone, so no give-up budget is spent on it.
        if (plan.blocked && authorized) throw EntryHeldException()
        val mark = EntryMark()
        val response = try {
            chain.proceed(request.newBuilder().url(target).tag(EntryMark::class.java, mark).build())
        } catch (e: IOException) {
            // A call its owner gave up (a picture scrolled away, a poll woken early, a request timeout) says nothing
            // about the entry. A timeout once the connection stood is a slow server, not a dead way in.
            if (!chain.call().isCanceled()) {
                val reply = if (mark.connected && e is SocketTimeoutException) EntryReply.TimedOut else EntryReply.NoAnswer
                guard { route.report(plan.index, reply) }
            }
            throw e
        }
        // Only GET cloud/user with the password proves it works (rule 9): a door that drops the header still gets a 200
        // on a route the server serves without a login.
        val userCheck = authorized && request.method == "GET" && request.url.encodedPath.endsWith(CLOUD_USER_PATH)
        // A schedule 401 can mean that this user cannot read the input file; it says nothing about the password.
        val fileAccessRefusal = response.code == 401 && request.method == "POST" &&
            request.url.encodedPath.endsWith("/ocs/v2.php/taskprocessing/schedule")
        if (!fileAccessRefusal) guard { route.report(plan.index, replyOf(response), authenticatedUser = userCheck) }
        // A 401 through a door that neither home nor a second entry has confirmed (D10). No owner may read it as
        // "signed out": an outbox would refuse its texts for good, an upload would fail, a feed would stop. To them it
        // is a connection that failed after the request left, and what waits goes again when the 401 clears. The
        // route has recorded it just above, so its probe settles it.
        if (!fileAccessRefusal && plan.index > 0 && response.code == 401 && response.networkResponse != null && guard { route.mayActOn401() } == false) {
            response.close()
            throw EntryDoor401Exception()
        }
        return if (followRedirects) response else homeLocation(route, response)
    }

    /**
     * What came back, for the route. An answer OkHttp made itself (an only-if-cached miss is its own 504) has no
     * network response and judges no entry. The body is not read: a 400 through a door asks for a health check
     * whatever it says (rule 7), and status.php names the cause.
     */
    private fun replyOf(response: Response): EntryReply = EntryReply.Status(response.code, response.networkResponse != null)

    /**
     * Rule U4 for a client that follows redirects above the engine: a location on a door is put back on home, so
     * the next hop is built against home (keeping its credentials, which go to home's address only) and comes
     * through here like any other request. A location anywhere else stays as it is.
     */
    private fun homeLocation(route: EntryRoute, response: Response): Response {
        if (!response.isRedirect) return response
        val location = response.header("Location") ?: return response
        val absolute = if (location.startsWith("//")) response.request.url.scheme + ":" + location else location
        val mapped = guard { route.points.toHome(absolute) } ?: return response
        return if (mapped == absolute) response else response.newBuilder().header("Location", mapped).build()
    }

    /**
     * The next hop of a redirect this client follows itself, or null to hand the answer back as it is: only GET
     * and HEAD, never to another scheme (the client's followSslRedirects(false) refused that before), a location
     * on a door put back on home (U4), and the Authorization header only towards the account's own server.
     */
    private fun followUp(route: EntryRoute?, request: Request, response: Response): Request? {
        if (!response.isRedirect) return null
        if (request.method != "GET" && request.method != "HEAD") return null
        val location = response.header("Location") ?: return null
        val target = request.url.resolve(location) ?: return null
        if (target.isHttps != request.url.isHttps) return null
        val points = route?.let { r -> guard { r.points } }
        val next = points?.let { p -> guard { p.toHome(target.toString()) }?.toHttpUrlOrNull() } ?: target
        val builder = request.newBuilder().url(next)
        if (points == null || points.indexOf(next.toString()) < 0) builder.removeHeader("Authorization")
        return builder.build()
    }

    private companion object {
        /** OkHttp's own limit. */
        const val MAX_FOLLOW_UPS = 20

        /** The path a request proving the password ends with (`TalkClient.currentUser`, the D10 probe). */
        const val CLOUD_USER_PATH = "/ocs/v2.php/cloud/user"
    }
}

/** Set once the connection of a request stands, TLS included: a timeout after that may have reached the server. */
private class EntryMark {
    @Volatile
    var connected = false
}

/** A network interceptor: OkHttp runs it only once the connection stands, so it marks the request's [EntryMark]. */
private object EntryMarker : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        chain.request().tag(EntryMark::class.java)?.connected = true
        return chain.proceed(chain.request())
    }
}

/** A request held back by the 401 rule (D10). A ConnectException: it provably never left the phone. */
private class EntryHeldException : ConnectException("held back until a 401 through another way in is confirmed")

/**
 * A door's 401 that is not confirmed yet (D10), as the request's owner sees it. Not a ConnectException: the request
 * did leave the phone, so what it carried goes again only by its owner's check-then-resend rules. The server refused
 * it, though, so the text outbox counts no post for it ([refusedThroughDoor], rule 8).
 */
internal class EntryDoor401Exception : IOException("a 401 through another way in, not confirmed yet")

private inline fun <T> guard(block: () -> T): T? = try {
    block()
} catch (_: Throwable) {
    null
}
