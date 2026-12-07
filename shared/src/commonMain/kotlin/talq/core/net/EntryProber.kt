package talq.core.net

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeSource

/** One health check: what it found, its whole round trip, and whether the answer was the "Trusted domain" 400. */
data class EntryProbeResult(val health: EntryHealth, val ms: Long, val trustedDomain: Boolean = false) {
    val sample: EntrySample get() = EntrySample(health, ms)
}

/**
 * The requests that judge an entry point itself, on a client of their own ([newEntryProbeHttpClient]): no
 * cookies, no redirects, and never rewritten, since they name the entry they mean.
 */
class EntryProber(private val http: HttpClient = newEntryProbeHttpClient()) {
    /**
     * GET <entry>/status.php without Authorization or cookies, [ENTRY_CHECK_TIMEOUT_MS] in all (spec 5.3). Through
     * a door this proves the whole way: to the door, on to the server, its web server and PHP. Read with
     * [readStatusCheck]; at most [ENTRY_STATUS_BODY_MAX] bytes of the answer are read.
     */
    suspend fun health(entryUrl: String): EntryProbeResult {
        val started = TimeSource.Monotonic.markNow()
        val answer: Pair<Int, String?>? = try {
            withTimeoutOrNull(ENTRY_CHECK_TIMEOUT_MS) {
                http.prepareGet("$entryUrl/status.php") { header("Accept", "application/json") }
                    .execute { response -> response.status.value to readSmall(response) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            null
        }
        val ms = started.elapsedNow().inWholeMilliseconds
        val status = answer?.first
        val body = answer?.second
        return EntryProbeResult(readStatusCheck(status, body), ms, isTrustedDomainError(status, body))
    }

    /**
     * The one authenticated probe after a door's 401 (D10): GET cloud/user through [entryUrl] with
     * [authorization]. Only the status counts (see [readDoor401Probe]); no answer is [EntryReply.NoAnswer].
     */
    suspend fun user(entryUrl: String, authorization: String): EntryReply = try {
        withTimeoutOrNull(ENTRY_CHECK_TIMEOUT_MS) {
            http.prepareGet("$entryUrl/ocs/v2.php/cloud/user") {
                header("OCS-APIRequest", "true")
                header("Accept", "application/json")
                header("Authorization", authorization)
            }.execute { response -> EntryReply.Status(response.status.value) }
        } ?: EntryReply.TimedOut
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        EntryReply.NoAnswer
    }

    fun close() {
        http.close()
    }

    /** The body when it is at most [ENTRY_STATUS_BODY_MAX] bytes; null when it is longer (not a status.php answer). */
    private suspend fun readSmall(response: HttpResponse): String? {
        val channel = response.bodyAsChannel()
        val buffer = ByteArray(ENTRY_STATUS_BODY_MAX + 1)
        var size = 0
        while (size < buffer.size) {
            val n = channel.readAvailable(buffer, size, buffer.size - size)
            if (n < 0) break
            size += n
        }
        return if (size > ENTRY_STATUS_BODY_MAX) null else buffer.decodeToString(0, size)
    }
}

/** The `Authorization` header of an account (the same value `TalkClient.authorizationHeader` sends). */
fun basicAuthorization(loginName: String, appPassword: String): String =
    "Basic " + kotlin.io.encoding.Base64.Default.encode("$loginName:$appPassword".encodeToByteArray())
