package talq.core.repo

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import talq.core.TalkError
import talq.core.model.ScheduleAnswer
import talq.core.model.SpeechLanguage
import talq.core.model.SpeechTask
import talq.core.model.Transcript
import talq.core.model.TranscriptFailure
import talq.core.model.TranscriptKey
import talq.core.model.pickExisting
import talq.core.model.pollDelayMillis
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** In-memory transcript work for one signed-in session. The server owns completed tasks across app starts. */
class VoiceTranscripts(private val session: TalkSession) {
    private val _offered = MutableStateFlow(false)
    val offered: StateFlow<Boolean> = _offered.asStateFlow()

    /** The languages a transcription may be asked in (besides Automatic), as the last check found them. */
    private val _languages = MutableStateFlow<List<SpeechLanguage>>(emptyList())
    val languages: StateFlow<List<SpeechLanguage>> = _languages.asStateFlow()

    private val _states = MutableStateFlow<Map<String, Transcript>>(emptyMap())
    val states: StateFlow<Map<String, Transcript>> = _states.asStateFlow()

    private enum class Phase { LOOKUP, SCHEDULING, FOLLOWING }
    private data class Active(
        val job: Job,
        val phase: Phase,
        val taskId: Long? = null,
        val cancelRequested: Boolean = false,
        val language: String? = null,
    )
    private val active = MutableStateFlow<Map<String, Active>>(emptyMap())
    private val cancelling = MutableStateFlow<Map<String, Job>>(emptyMap())
    private val refreshing = MutableStateFlow(false)
    private var lastChecked: TimeMark? = null

    fun refreshOffered(force: Boolean = false) {
        if (!force && lastChecked?.elapsedNow()?.inWholeMilliseconds?.let { it < 10 * 60_000L } == true) return
        if (!refreshing.compareAndSet(false, true)) return
        session.launch {
            try {
                val languages = session.client.speechToTextLanguages()
                _languages.value = languages.orEmpty()
                _offered.value = languages != null
                lastChecked = TimeSource.Monotonic.markNow()
            } catch (_: TalkError) {
                _offered.value = false
                _languages.value = emptyList()
                lastChecked = null
            } finally {
                refreshing.value = false
            }
        }
    }

    /**
     * The value to send for [language]: itself while the server still lists it, else null (Automatic). A language
     * kept from an earlier check that the server dropped since would be refused with a 400 on every try.
     */
    private fun offeredLanguage(language: String?): String? =
        language?.takeIf { wanted -> _languages.value.any { it.value == wanted } }

    /**
     * Looks the task up first and schedules one only when there is none. [language]: one of [languages]' values, or
     * null for Automatic; used only if a task is scheduled.
     */
    fun transcribe(key: TranscriptKey, fileId: Long, language: String? = null) {
        if (fileId <= 0 || key.messageId <= 0 || !_offered.value) return
        val customId = key.customId
        if (_states.value[customId] == Transcript.Working) return
        val asked = offeredLanguage(language)
        val job = session.scope.launch(start = CoroutineStart.LAZY) { run(customId, fileId, language = asked) }
        while (true) {
            val old = active.value
            val current = old[customId]
            if (current != null) {
                // Only a schedule in the same language is taken back from a cancel that waits for its answer.
                if (current.phase != Phase.SCHEDULING || !current.cancelRequested || current.language != asked) { job.cancel(); return }
                _states.update { it + (customId to Transcript.Working) }
                if (active.compareAndSet(old, old + (customId to current.copy(cancelRequested = false)))) { job.cancel(); return }
                _states.update { if (it[customId] == Transcript.Working) it - customId else it }
                continue
            }
            if (active.compareAndSet(old, old + (customId to Active(job, Phase.LOOKUP, language = asked)))) break
        }
        _states.update { if (active.value[customId]?.job == job) it + (customId to Transcript.Working) else it }
        job.start()
    }

    fun cancel(customId: String) {
        var current: Active
        var deferred: Boolean
        var post: Job? = null
        while (true) {
            val old = active.value
            current = old[customId] ?: return
            deferred = current.phase == Phase.SCHEDULING && current.taskId == null
            post = if (!deferred) current.taskId?.let { id ->
                session.scope.launch(start = CoroutineStart.LAZY) {
                    try { session.client.cancelSpeechTask(id) } catch (_: TalkError) {}
                }
            } else null
            post?.let { pending -> cancelling.update { it + (customId to pending) } }
            val next = if (deferred) old + (customId to current.copy(cancelRequested = true)) else old - customId
            if (active.compareAndSet(old, next)) break
            post?.let { pending ->
                cancelling.update { if (it[customId] === pending) it - customId else it }
                pending.cancel()
            }
        }
        _states.update { old ->
            when (val state = old[customId]) {
                Transcript.Working -> old - customId
                is Transcript.Done -> if (state.refreshing) old + (customId to state.copy(refreshing = false)) else old
                else -> old
            }
        }
        if (deferred) return
        current.job.cancel()
        post?.let { pending ->
            pending.invokeOnCompletion { cancelling.update { m -> if (m[customId] === pending) m - customId else m } }
            pending.start()
        }
    }

    /** Schedules a new task at once, in [language] (null = Automatic); the old text stays until it is done. */
    fun transcribeAgain(key: TranscriptKey, fileId: Long, language: String? = null) {
        if (fileId <= 0 || key.messageId <= 0 || !_offered.value) return
        val customId = key.customId
        val previous = _states.value[customId] as? Transcript.Done ?: return
        val asked = offeredLanguage(language)
        val job = session.scope.launch(start = CoroutineStart.LAZY) { run(customId, fileId, again = true, language = asked) }
        while (true) {
            val old = active.value
            val current = old[customId]
            if (current != null) {
                if (current.phase != Phase.SCHEDULING || !current.cancelRequested || current.language != asked) { job.cancel(); return }
                _states.update { it + (customId to previous.copy(refreshing = true, refreshFailure = null, refreshServerText = null)) }
                if (active.compareAndSet(old, old + (customId to current.copy(cancelRequested = false)))) { job.cancel(); return }
                _states.update { states ->
                    val done = states[customId] as? Transcript.Done
                    if (done?.refreshing == true) states + (customId to done.copy(refreshing = false)) else states
                }
                continue
            }
            if (active.compareAndSet(old, old + (customId to Active(job, Phase.SCHEDULING, language = asked)))) break
        }
        _states.update {
            if (active.value[customId]?.job == job) it + (customId to previous.copy(refreshing = true, refreshFailure = null, refreshServerText = null)) else it
        }
        job.start()
    }

    fun setExpanded(customId: String, expanded: Boolean) {
        _states.update { old ->
            val done = old[customId] as? Transcript.Done ?: return@update old
            old + (customId to done.copy(expanded = expanded))
        }
    }

    private suspend fun run(customId: String, fileId: Long, again: Boolean = false, language: String? = null) {
        val ownJob = currentCoroutineContext()[Job]
        try {
            if (!again) cancelling.value[customId]?.join()
            val existing = if (again) null else pickExisting(session.client.speechTasksFor(customId))
            if (active.value[customId]?.job != ownJob) return
            val task = if (existing != null) existing else {
                val now = active.updateAndGet { old -> old[customId]?.takeIf { it.job == ownJob }?.let { old + (customId to it.copy(phase = Phase.SCHEDULING)) } ?: old }
                if (now[customId]?.job != ownJob) return
                when (val answer = session.client.scheduleSpeechToText(fileId, customId, language)) {
                    is ScheduleAnswer.Scheduled -> answer.task
                    ScheduleAnswer.NoFileAccess -> return fail(customId, TranscriptFailure.ACCESS)
                    ScheduleAnswer.Unavailable -> { refreshOffered(force = true); return fail(customId, TranscriptFailure.UNAVAILABLE) }
                    ScheduleAnswer.RateLimited -> return fail(customId, TranscriptFailure.RATE)
                    is ScheduleAnswer.BadInput -> {
                        // The language may have gone from the server's list: the next try checks a fresh one.
                        if (language != null) refreshOffered(force = true)
                        return fail(customId, TranscriptFailure.INPUT)
                    }
                    is ScheduleAnswer.Failed -> return fail(customId, TranscriptFailure.GENERIC)
                }
            }
            val mine = active.updateAndGet { old -> old[customId]?.takeIf { it.job == ownJob }?.let { old + (customId to it.copy(phase = Phase.FOLLOWING, taskId = task.id)) } ?: old }[customId]
            if (mine == null || mine.job != ownJob) return
            if (mine.cancelRequested) {
                try { session.client.cancelSpeechTask(task.id) } catch (_: TalkError) {}
                return
            }
            follow(customId, task)
        } catch (_: CancellationException) {
            // Leaving the session or cancelling a lookup ends its local work.
        } catch (e: TalkError) {
            fail(customId, if (e is TalkError.Network) TranscriptFailure.NETWORK else TranscriptFailure.GENERIC)
        } finally {
            active.update { old -> if (old[customId]?.job == ownJob) old - customId else old }
            // A revived state can outlive a failed request; release it when no flow owns it.
            _states.update { states ->
                if (active.value[customId] != null) states else when (val state = states[customId]) {
                    Transcript.Working -> states - customId
                    is Transcript.Done -> if (state.refreshing) states + (customId to state.copy(refreshing = false)) else states
                    else -> states
                }
            }
        }
    }

    private suspend fun follow(customId: String, first: SpeechTask) {
        val ownJob = currentCoroutineContext()[Job]
        val started = TimeSource.Monotonic.markNow()
        var task = first
        while (true) {
            when (task.status) {
                "STATUS_SUCCESSFUL" -> {
                    if (active.value[customId]?.job != ownJob) return
                    _states.update { old ->
                        if (active.value[customId]?.job == ownJob &&
                            (old[customId] == Transcript.Working || (old[customId] as? Transcript.Done)?.refreshing == true))
                            old + (customId to Transcript.Done(task.text.orEmpty(), true)) else old
                    }
                    return
                }
                "STATUS_FAILED" -> return fail(customId, TranscriptFailure.GENERIC, task.userError)
                "STATUS_CANCELLED" -> return fail(customId, TranscriptFailure.CANCELLED)
                "STATUS_SCHEDULED", "STATUS_RUNNING", "STATUS_UNKNOWN" -> Unit
                else -> return fail(customId, TranscriptFailure.GENERIC)
            }
            val wait = pollDelayMillis(started.elapsedNow().inWholeMilliseconds) ?: return fail(customId, TranscriptFailure.SLOW)
            delay(wait)
            task = session.client.speechTask(task.id) ?: return fail(customId, TranscriptFailure.GENERIC)
        }
    }

    private suspend fun fail(customId: String, reason: TranscriptFailure, text: String? = null) {
        val job = currentCoroutineContext()[Job]
        if (active.value[customId]?.job != job || active.value[customId]?.cancelRequested == true) return
        _states.update { old ->
            if (active.value[customId]?.job != job) old else when (val state = old[customId]) {
                Transcript.Working -> old + (customId to Transcript.Failed(reason, text?.takeIf { it.isNotBlank() }))
                is Transcript.Done -> if (state.refreshing) old + (customId to state.copy(refreshing = false,
                    refreshFailure = reason, refreshServerText = text?.takeIf { it.isNotBlank() })) else old
                else -> old
            }
        }
    }
}
