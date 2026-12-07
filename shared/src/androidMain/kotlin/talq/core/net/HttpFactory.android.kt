package talq.core.net

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.okhttp.OkHttp
import okhttp3.ConnectionPool
import java.net.ConnectException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

internal actual fun platformHttpClient(config: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(OkHttp) { config() }

internal actual fun platformEntryHttpClient(route: EntryRoute, config: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(OkHttp) {
        engine {
            entryRoute { route }
            // One pool for all of the account's clients, emptied on a switch (see EntryRoute.evictConnections).
            val pool = poolOf(route)
            this.config { connectionPool(pool) }
        }
        config()
    }

internal actual fun platformWebSocketHttpClient(pingMillis: Long, configure: HttpClientConfig<*>.() -> Unit): HttpClient =
    HttpClient(OkHttp) {
        engine { config { pingInterval(pingMillis, TimeUnit.MILLISECONDS) } }
        configure()
    }

// Ktor's ConnectTimeoutException is a ConnectException.
internal actual fun neverLeftThePhone(failure: Throwable): Boolean =
    failure is UnknownHostException || failure is ConnectException

internal actual fun refusedThroughDoor(failure: Throwable): Boolean = failure is EntryDoor401Exception

private fun poolOf(route: EntryRoute): ConnectionPool =
    route.connectionPool as? ConnectionPool ?: ConnectionPool().also { pool ->
        route.connectionPool = pool
        // Closing a TLS connection may write to it: never on the thread that switched (often the main one).
        route.evictConnections = {
            thread(isDaemon = true, name = "TalQ entry switch") {
                try {
                    pool.evictAll()
                } catch (_: Throwable) {
                }
            }
        }
    }
