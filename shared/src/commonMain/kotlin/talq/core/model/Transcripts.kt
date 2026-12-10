package talq.core.model

const val TRANSCRIPT_APP_ID = "talq"
const val SPEECH_TO_TEXT_TYPE = "core:audio2text"

data class TranscriptKey(val token: String, val messageId: Long) {
    val customId: String get() = "voice/$token/$messageId"
}

data class SpeechTask(val id: Long, val status: String, val text: String?, val userError: String?)

/**
 * One value the server lists for the speech-to-text task's optional `language` input ([value] is sent, [name] is
 * shown). Leaving the input out means the provider's own default, shown as "Automatic".
 */
data class SpeechLanguage(val value: String, val name: String)

sealed interface ScheduleAnswer {
    data class Scheduled(val task: SpeechTask) : ScheduleAnswer
    data object NoFileAccess : ScheduleAnswer
    data object Unavailable : ScheduleAnswer
    data object RateLimited : ScheduleAnswer
    data class BadInput(val detail: String) : ScheduleAnswer
    data class Failed(val status: Int) : ScheduleAnswer
}

sealed interface Transcript {
    data object Working : Transcript
    data class Done(
        val text: String,
        val expanded: Boolean = true,
        val refreshing: Boolean = false,
        val refreshFailure: TranscriptFailure? = null,
        val refreshServerText: String? = null,
    ) : Transcript
    data class Failed(val reason: TranscriptFailure, val serverText: String? = null) : Transcript
}

enum class TranscriptFailure { ACCESS, UNAVAILABLE, RATE, INPUT, GENERIC, CANCELLED, SLOW, NETWORK }

fun pickExisting(tasks: List<SpeechTask>): SpeechTask? =
    tasks.filter { it.status == "STATUS_SUCCESSFUL" }.maxByOrNull { it.id }
        ?: tasks.filter { it.status in setOf("STATUS_SCHEDULED", "STATUS_RUNNING", "STATUS_UNKNOWN") }.maxByOrNull { it.id }

fun pollDelayMillis(elapsed: Long): Long? = when {
    elapsed >= 15 * 60_000L -> null
    elapsed < 30_000L -> 2_000L
    elapsed < 2 * 60_000L -> 5_000L
    else -> 15_000L
}
