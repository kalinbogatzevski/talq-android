package talq.core.net

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

internal actual fun platformHttpClient(config: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(OkHttp) { config() }

/**
 * The JVM build runs the offline checks and the smoke run against one server: it has no entry interceptor (that
 * lives with the app, in androidMain) and so may only be handed a route without doors, which rewrites nothing.
 */
internal actual fun platformEntryHttpClient(route: EntryRoute, config: HttpClientConfig<*>.() -> Unit): HttpClient {
    require(!route.points.hasDoors) { "entry points are not routed on the JVM" }
    return HttpClient(OkHttp) { config() }
}

internal actual fun platformWebSocketHttpClient(pingMillis: Long, configure: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(OkHttp) {
        engine { config { pingInterval(pingMillis, TimeUnit.MILLISECONDS) } }
        configure()
    }

// Ktor's ConnectTimeoutException is a ConnectException.
internal actual fun neverLeftThePhone(failure: Throwable): Boolean =
    failure is UnknownHostException || failure is ConnectException

// No entry interceptor on the JVM (see platformEntryHttpClient), so no door's 401 is ever handed on.
internal actual fun refusedThroughDoor(failure: Throwable): Boolean = false
