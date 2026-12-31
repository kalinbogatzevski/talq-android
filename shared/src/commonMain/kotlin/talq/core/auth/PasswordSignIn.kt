package talq.core.auth

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import talq.core.TalkClient
import talq.core.TalkError
import talq.core.TalqCore
import talq.core.model.Credentials
import talq.core.net.TalkJson
import talq.core.net.asObject
import talq.core.net.basicAuthorization
import talq.core.net.newPasswordHttpClient
import talq.core.net.obj
import talq.core.net.str

/**
 * Signing in without a browser: the name and the password go to the server once, over https, and the server answers
 * with an app password. Only that one is kept. An account with two-factor sign-in is refused by the server (401), but
 * its owner can type an app password made on the server's website: that one is then used as it is.
 *
 * The browser ([LoginFlow]) stays the first choice: it also knows two-factor sign-in and single sign-on.
 */
class PasswordSignIn(
    serverUrl: String,
    /** Becomes the name of the app password in the user's "Devices & sessions" list. */
    deviceName: String = TalqCore.LOGIN_DEVICE_NAME,
    // No cookies: with one the server starts a browser session and names the app password after what was typed, also
    // when that was an e-mail address. No redirects: the password goes to the address the user gave and nowhere else.
    private val http: HttpClient = newPasswordHttpClient(userAgent = deviceName),
    /** Names the app and its version, as every request of an open account does: the sign-in itself names the device. */
    private val hello: HttpClient = newPasswordHttpClient(),
) {
    val serverUrl: String = TalkClient.normalizeServerUrl(serverUrl)

    /**
     * Throws [TalkError.Unauthorized] for a wrong name or password and for two-factor sign-in (the server does not say
     * which), [TalkError.Forbidden] when the server gives out no app passwords, [TalkError.Http] for a redirect (3xx)
     * and too many tries (429).
     */
    suspend fun signIn(name: String, password: String): Credentials {
        if (!isSafe(serverUrl)) throw TalkError.Protocol("a password is only sent over https")
        sayHello()
        val typed = basicAuthorization(name, password)
        val (status, text) = get("core/getapppassword", typed)
        if (status == 403 && isAppPassword(password, text)) return Credentials(serverUrl, name, password)
        if (status !in 200..299) throw TalkClient.errorFor(status, "password sign-in")
        val appPassword = data(text)?.str("apppassword").orEmpty()
        if (appPassword.isEmpty()) throw TalkError.Protocol("password sign-in: no app password")
        return Credentials(serverUrl, loginName(name, typed, appPassword), appPassword)
    }

    /** Release the HTTP client. Call when the sign-in ended, whichever way. */
    fun close() {
        http.close()
        hello.close()
    }

    /**
     * Ask for the server's public status page, without the name or the password, so that whoever runs the server can
     * see in its log which version a sign-in that failed came from. Its answer does not matter.
     */
    private suspend fun sayHello() {
        withTimeoutOrNull(HELLO_MILLIS) {
            try {
                hello.get("$serverUrl/status.php")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The sign-in itself says what is wrong.
            }
        }
    }

    /**
     * An app password only works with the login name it was made for. Signed in with an e-mail address, that is the
     * user id on some servers and the address on others: try the address, else ask who this is.
     */
    private suspend fun loginName(name: String, typed: String, appPassword: String): String {
        if ('@' !in name) return name
        val (status, _) = get("cloud/user", basicAuthorization(name, appPassword))
        if (status != 401) return name
        val (again, text) = get("cloud/user", typed)
        if (again !in 200..299) throw TalkClient.errorFor(again, "password sign-in")
        return data(text)?.str("id").orEmpty().ifEmpty { name }
    }

    private suspend fun get(path: String, authorization: String): Pair<Int, String> = try {
        val response = http.get("$serverUrl/ocs/v2.php/$path?format=json") {
            header("Accept", "application/json")
            header("OCS-APIRequest", "true")
            header("Authorization", authorization)
        }
        response.status.value to response.bodyAsText()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw TalkError.Network(e)
    }

    private fun ocs(text: String) = try {
        TalkJson.parseToJsonElement(text).asObject()?.obj("ocs")
    } catch (e: Exception) {
        null
    }

    private fun data(text: String) = ocs(text)?.obj("data")

    /**
     * The server let the name and [password] in, but refuses to make an app password because this already is one. It
     * says so in words only, so the shape must fit too: with any other 403 the user's real password would be kept.
     */
    private fun isAppPassword(password: String, text: String): Boolean {
        val said = ocs(text)?.obj("meta")?.str("message").orEmpty()
        return APP_PASSWORD.matches(password) &&
            ("with an apppassword" in said || said == "Password confirmation is required")
    }

    companion object {
        private const val HELLO_MILLIS = 3_000L

        /** As the server's website shows them (five groups of five), or as it hands them to apps (72 characters). */
        private val APP_PASSWORD = Regex("[A-Za-z0-9]{5}(-[A-Za-z0-9]{5}){4}|[A-Za-z0-9]{72}")

        /** https, or http to this device itself. */
        fun isSafe(serverUrl: String): Boolean {
            if (serverUrl.startsWith("https://", ignoreCase = true)) return true
            if ('@' in serverUrl) return false
            val host = serverUrl.substringAfter("://").substringBefore('/').substringBeforeLast(':')
            return host == "127.0.0.1" || host == "localhost"
        }
    }
}
