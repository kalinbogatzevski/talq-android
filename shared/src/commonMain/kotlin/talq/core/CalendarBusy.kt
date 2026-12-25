package talq.core

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.content.TextContent
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Is the calendar's "In a meeting" a real meeting, or only an all-day entry (a public holiday, a birthday)? The server
 * does not tell the two apart when it sets the status. Reads the user's own calendars over CalDAV; follows no
 * redirect. TalQ for desktop's `core/CalendarBusy.h`. Get it from `TalkSession.calendarBusy`.
 */
class CalendarBusy internal constructor(private val client: TalkClient, private val userId: String) {

    private val raw: HttpClient = client.httpClient.config { followRedirects = false }

    /** True only when an all-day event is on now and none with a time. An answer that cannot be read throws. */
    suspend fun onlyAllDayNow(): Boolean {
        if (userId.isBlank()) return false
        val now = Clock.System.now()
        val query = eventsQuery(icalUtc(now), icalUtc(now + LOOK_AHEAD))
        val found = CalendarEvents()
        for (path in busyCalendars(dav("PROPFIND", "$CALENDARS${userId.encodeURLPathPart()}/", CALENDARS_QUERY))) {
            found.addAnswer(dav("REPORT", path, query))
            if (found.timed) return false
        }
        return found.allDay
    }

    private suspend fun dav(verb: String, path: String, body: String): String = try {
        val response = raw.request(client.serverUrl + path) {
            method = HttpMethod(verb)
            header("Authorization", client.authorizationHeader)
            header("Depth", "1")
            timeout { requestTimeoutMillis = TIMEOUT_MS }
            setBody(TextContent(body, ContentType.Application.Xml))
        }
        if (response.status.value != 207) throw IllegalStateException("$verb answered ${response.status.value}")
        response.bodyAsText().also { if ("multistatus" !in it) throw IllegalStateException("$verb: not a calendar answer") }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        throw TalkError.Network(e)
    }

    private companion object {
        /** As far as the server looks ahead when it sets the status. */
        val LOOK_AHEAD = 5.minutes
        const val TIMEOUT_MS = 20_000L
    }
}

private const val CALENDARS = "/remote.php/dav/calendars/"

private const val CALENDARS_QUERY =
    "<?xml version=\"1.0\"?><d:propfind xmlns:d=\"DAV:\" xmlns:c=\"urn:ietf:params:xml:ns:caldav\"><d:prop>" +
        "<d:resourcetype/><c:schedule-calendar-transp/></d:prop></d:propfind>"

private fun eventsQuery(from: String, to: String) =
    "<?xml version=\"1.0\"?><c:calendar-query xmlns:d=\"DAV:\" xmlns:c=\"urn:ietf:params:xml:ns:caldav\"><d:prop>" +
        "<c:calendar-data/></d:prop><c:filter><c:comp-filter name=\"VCALENDAR\"><c:comp-filter name=\"VEVENT\">" +
        "<c:time-range start=\"$from\" end=\"$to\"/></c:comp-filter></c:comp-filter></c:filter></c:calendar-query>"

/** `2026-12-25T08:50:04.44Z` as iCalendar writes it: `20261225T085004Z`. */
internal fun icalUtc(at: Instant): String =
    at.toString().substringBefore('.').removeSuffix("Z").replace("-", "").replace(":", "") + "Z"

private val RESPONSE = Regex("<(?:\\w+:)?response>(.*?)</(?:\\w+:)?response>", RegexOption.DOT_MATCHES_ALL)
private val HREF = Regex("<(?:\\w+:)?href>([^<]*)<")
private val IS_CALENDAR = Regex("<(?:\\w+:)?calendar\\s*/>")
private val IS_TRANSPARENT = Regex("<(?:\\w+:)?transparent\\s*/>")
private val CALENDAR_DATA = Regex("<(?:\\w+:)?calendar-data[^>]*>(.*?)</(?:\\w+:)?calendar-data>", RegexOption.DOT_MATCHES_ALL)

/** The paths of the calendars that can make the user busy: not those marked "Never show me as busy". */
internal fun busyCalendars(xml: String): List<String> = RESPONSE.findAll(xml).mapNotNull { r ->
    val one = r.groupValues[1]
    if (!IS_CALENDAR.containsMatchIn(one) || IS_TRANSPARENT.containsMatchIn(one)) return@mapNotNull null
    val href = HREF.find(one)?.groupValues?.get(1)?.replace("&amp;", "&") ?: return@mapNotNull null
    href.indexOf(CALENDARS).takeIf { it >= 0 }?.let { href.substring(it) }
}.toList()

/** What of the events that make the user busy was found. */
internal class CalendarEvents {
    /** An entry for whole days. */
    var allDay = false
        private set

    /** One with a time: a real meeting. */
    var timed = false
        private set

    fun addAnswer(xml: String) = CALENDAR_DATA.findAll(xml).forEach { add(it.groupValues[1]) }

    fun add(ics: String) {
        val lines = ics.replace("&#13;", "").replace("\r", "").replace("\n ", "").replace("\n\t", "").split('\n')
        var inEvent = false
        var start: String? = null
        var counts = true
        for (line in lines) {
            val l = line.trim().uppercase()
            when {
                l == "BEGIN:VEVENT" -> { inEvent = true; start = null; counts = true }
                !inEvent -> Unit
                l == "END:VEVENT" -> {
                    inEvent = false
                    // A whole day is a date alone: "DTSTART;VALUE=DATE:20261225".
                    if (counts) start?.let { if ('T' in it) timed = true else allDay = true }
                }
                l.startsWith("DTSTART:") || l.startsWith("DTSTART;") -> start = l.substringAfterLast(':')
                l == "TRANSP:TRANSPARENT" || l.startsWith("X-NEXTCLOUD-OUT-OF-OFFICE") -> counts = false
            }
        }
    }
}
