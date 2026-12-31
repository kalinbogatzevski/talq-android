package talq.core.smoke

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import talq.core.call.PastCall.Kind
import talq.core.call.callsIn
import talq.core.model.ChatMessage
import kotlin.system.exitProcess

/**
 * Offline checks of the calls read from a conversation's messages (call/CallHistory.kt), with the notices a Talk server writes:
 *
 *   ./gradlew :shared:callCheck
 */
object CallCheck {
    private var failures = 0

    private fun check(what: String, ok: Boolean) {
        println("  [${if (ok) "ok" else "FAIL"}] $what")
        if (!ok) failures++
    }

    private fun m(id: Long, at: Long, what: String, who: String = "me") = ChatMessage.fromJson(
        buildJsonObject {
            put("id", id)
            put("token", "abcd")
            put("timestamp", at)
            put("systemMessage", what)
            put("messageType", if (what.isEmpty()) "comment" else "system")
            put("actorType", "users")
            put("actorId", who)
            put("message", "")
        },
    )

    @JvmStatic
    fun main(args: Array<String>) {
        callsIn(listOf(m(5, 150, "call_ended"), m(4, 149, "call_left"), m(3, 110, "call_joined", "you"), m(2, 100, "call_started"), m(1, 90, "")), "abcd", true, "me").let {
            check("placed and answered, 50 s", it.calls.size == 1 && it.calls[0].kind == Kind.PLACED && it.calls[0].startedAt == 100L && it.calls[0].seconds == 50L)
            check("read to the end", it.upTo == 5L && it.runningSince == 0L)
        }
        callsIn(listOf(m(1, 100, "call_started"), m(2, 130, "call_left"), m(3, 130, "call_tried")), "abcd", true, "me").let {
            check("one-to-one without an answer", it.calls.size == 1 && it.calls[0].kind == Kind.UNANSWERED && it.calls[0].seconds == 0L)
        }
        callsIn(listOf(m(1, 100, "call_started", "you"), m(2, 130, "call_left", "you"), m(3, 130, "call_missed", "you")), "abcd", true, "me").let {
            check("one-to-one missed", it.calls.size == 1 && it.calls[0].kind == Kind.MISSED && it.calls[0].endedAt == 130L)
        }
        callsIn(listOf(m(1, 100, "call_started", "you"), m(2, 105, "call_joined"), m(3, 160, "call_ended", "you")), "abcd", true, "me").let {
            check("one-to-one answered", it.calls.size == 1 && it.calls[0].kind == Kind.ANSWERED && it.calls[0].seconds == 60L)
        }
        callsIn(
            listOf(
                m(1, 100, "call_started", "you"), m(2, 105, "call_joined"), m(3, 160, "call_ended", "you"),
                m(4, 200, "call_started", "you"), m(5, 260, "call_ended_everyone", "you"),
                m(6, 300, "call_started"), m(7, 310, "call_ended"),
            ),
            "abcd", false, "me",
        ).let { check("a group: joined, missed, nobody came", it.calls.map { c -> c.kind } == listOf(Kind.JOINED, Kind.MISSED, Kind.UNANSWERED)) }
        // It still runs: the next reading begins before its start, and then has all of it.
        callsIn(listOf(m(7, 90, ""), m(8, 100, "call_started", "you"), m(9, 105, "call_joined")), "abcd", true, "me", after = 6).let {
            check("a running call waits", it.calls.isEmpty() && it.upTo == 7L && it.runningSince == 100L)
        }
        callsIn(listOf(m(8, 100, "call_started", "you"), m(9, 105, "call_joined"), m(10, 130, "call_ended")), "abcd", true, "me", after = 7).let {
            check("and is whole then", it.calls.size == 1 && it.calls[0].id == 8L && it.upTo == 10L)
        }
        callsIn(listOf(m(3, 160, "call_ended", "you")), "abcd", false, "me").let { check("an end alone says nothing about us", it.calls.isEmpty()) }
        callsIn(listOf(m(2, 150, "call_left"), m(3, 160, "call_ended", "you")), "abcd", false, "me").let {
            check("but our leaving does", it.calls.size == 1 && it.calls[0].kind == Kind.JOINED && it.calls[0].seconds == 0L)
        }
        println(if (failures == 0) "call history: all checks passed" else "FAILED: $failures")
        exitProcess(if (failures == 0) 0 else 1)
    }
}
