package talq.app.ui.chat

import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import talq.app.appContainer
import talq.app.theme.TalqTheme
import talq.app.theme.ZoomedAlertDialog
import talq.app.theme.ZoomedModalBottomSheet
import talq.core.TalkError
import talq.core.model.Poll
import talq.core.model.PollRequest
import talq.core.model.pollRefusalText
import talq.core.model.statusAndCode
import talq.core.repo.TalkSession

/** How often an open poll is asked for again, so the others' votes show. */
private const val POLL_REFRESH_MILLIS = 8_000L
private const val MIN_ANSWERS = 2
private const val MAX_ANSWERS = 20

private val TextsSaver = listSaver<List<String>, String>(save = { it }, restore = { it })

/**
 * One open poll, kept while the phone is turned. A vote and "End poll" run on the session's scope: closing the sheet cuts
 * neither off, and a refusal is then said app-wide. Main thread only.
 */
class PollModel(
    private val session: TalkSession,
    private val token: String,
    private val pollId: Long,
    /** The application's context (never an activity's): for a line that comes after the sheet was closed. */
    private val appContext: Context,
) : ViewModel() {
    var poll by mutableStateOf<Poll?>(null)
        private set

    /** Why it can't be shown; only while there is nothing to show. */
    var loadProblem by mutableStateOf<String?>(null)
        private set

    /** Why a vote or the end was refused; stays until the user does something. */
    var problem by mutableStateOf<String?>(null)
        private set
    var gone by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set

    /** Null: nothing chosen here yet, the sheet shows the vote the server has. Empty: the vote is let go of. */
    var choosing by mutableStateOf<Set<Int>?>(null)
        private set

    /** Votes and ends so far: a refresh asked for before the newest one is older than what that brought. */
    private var changes = 0
    private var shown = false

    fun opened() {
        shown = true
    }

    fun closed() {
        shown = false
        choosing = null
        problem = null
    }

    override fun onCleared() {
        shown = false
    }

    fun choose(next: Set<Int>) {
        choosing = next
        problem = null
    }

    fun vote(options: Set<Int>) = ask(PollRequest.Vote) { session.client.votePoll(token, pollId, options) }

    fun end() = ask(PollRequest.End) { session.client.endPoll(token, pollId) }

    /** Ask for it now and then, until it has ended or is gone. */
    suspend fun follow() {
        while (!gone && poll?.ended != true) {
            val before = changes
            if (!busy) {
                try {
                    val now = session.client.poll(token, pollId)
                    if (!busy && before == changes) poll = now
                    loadProblem = null
                } catch (e: TalkError) {
                    // Once it is shown, a missed refresh is not worth a word.
                    if (poll == null || e is TalkError.NotFound) loadProblem = refusal(PollRequest.Show, e)
                    if (gone && poll != null) problem = loadProblem
                }
            }
            delay(POLL_REFRESH_MILLIS)
        }
    }

    private fun refusal(request: PollRequest, e: TalkError): String {
        if (e is TalkError.Unauthorized) appContext.appContainer.onUnauthorized()
        val (status, code) = e.statusAndCode()
        if (status == 404) gone = true
        return pollRefusalText(request, status, code, poll?.maxVotes ?: 0)
    }

    private fun ask(request: PollRequest, call: suspend () -> Poll) {
        if (busy) return
        busy = true
        changes++
        problem = null
        session.launch {
            var now: Poll? = null
            var failure: TalkError? = null
            try {
                now = call()
            } catch (e: TalkError) {
                failure = e
                // Ended by somebody else meanwhile: what it came to says more than the refusal.
                if (e.statusAndCode() == (400 to "poll")) now = try {
                    session.client.poll(token, pollId)
                } catch (e: TalkError) {
                    null
                }
            }
            withContext(Dispatchers.Main) {
                busy = false
                now?.let {
                    poll = it
                    choosing = null
                }
                val e = failure
                if (e != null && (now == null || !shown)) {
                    val line = if (now != null) "Your vote wasn't counted: the poll has ended.".takeIf { request == PollRequest.Vote } else refusal(request, e)
                    if (line != null) if (shown) problem = line else sayAnywhere(appContext, line)
                }
            }
        }
    }
}

/**
 * A poll: its answers to choose from, the results as bars once the server shows them ([Poll.resultsShown]), and
 * "End poll" for its author and [moderator]s. What the user is choosing stays when the poll is asked for again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PollSheet(session: TalkSession, token: String, pollId: Long, moderator: Boolean, canVote: Boolean, onDismiss: () -> Unit) {
    val colors = TalqTheme.colors
    val appContext = LocalContext.current.applicationContext
    val owner = LocalLifecycleOwner.current
    val vm: PollModel = viewModel(key = "poll-$token-$pollId") { PollModel(session, token, pollId, appContext) }
    val activity = LocalActivity.current
    var confirmEnd by rememberSaveable(pollId) { mutableStateOf(false) }
    DisposableEffect(vm) {
        vm.opened()
        // Turning the phone is not closing.
        onDispose { if (activity?.isChangingConfigurations != true) vm.closed() }
    }
    LaunchedEffect(vm, owner) { owner.repeatOnLifecycle(Lifecycle.State.RESUMED) { vm.follow() } }

    ZoomedModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp),
        ) {
            val p = vm.poll
            val busy = vm.busy
            val problem = vm.problem
            if (p == null) {
                val line = vm.loadProblem
                if (line != null) Text(line, color = colors.textSecondary, modifier = Modifier.padding(vertical = 24.dp))
                else Box(Modifier.fillMaxWidth().padding(vertical = 32.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.5.dp)
                }
                return@Column
            }
            Text(p.question, style = MaterialTheme.typography.titleLarge, color = colors.textPrimary)
            Text(
                pollLine(p),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
            )
            val open = !p.ended && !vm.gone && canVote
            val chosen = if (p.ended) p.votedSelf else vm.choosing ?: p.votedSelf
            p.options.forEachIndexed { index, answer ->
                PollAnswer(
                    poll = p,
                    index = index,
                    answer = answer,
                    chosen = index in chosen,
                    enabled = open && !busy,
                    onChoose = {
                        vm.choose(
                            when {
                                // A tap on the one chosen answer lets go of it: the vote can be taken back.
                                index in chosen -> chosen - index
                                p.singleChoice -> setOf(index)
                                else -> chosen + index
                            },
                        )
                    },
                )
            }
            problem?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.danger, modifier = Modifier.padding(top = 8.dp))
            }
            val tooMany = p.maxVotes > 1 && chosen.size > p.maxVotes
            if (tooMany && problem == null) {
                Text(
                    "Choose at most ${p.maxVotes} answers.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.danger,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (open && (moderator || session.isMe(p.actorType, p.actorId))) {
                    TextButton(onClick = { confirmEnd = true }, enabled = !busy) { Text("End poll", color = colors.danger) }
                }
                Spacer(Modifier.weight(1f))
                if (open) {
                    Button(
                        onClick = { vm.vote(chosen) },
                        enabled = !busy && !tooMany && chosen != p.votedSelf,
                    ) {
                        Text(
                            when {
                                p.votedSelf.isEmpty() -> "Vote"
                                chosen.isEmpty() -> "Take back vote"
                                else -> "Change vote"
                            },
                        )
                    }
                } else {
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            }
        }
    }
    if (confirmEnd) {
        ZoomedAlertDialog(
            onDismissRequest = { confirmEnd = false },
            title = { Text("End this poll?") },
            text = { Text("Nobody can vote after that, and everyone sees the results.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnd = false
                    vm.end()
                }) { Text("End poll", color = colors.danger) }
            },
            dismissButton = { TextButton(onClick = { confirmEnd = false }) { Text("Cancel") } },
        )
    }
}

/** What there is to know about the poll besides its answers, in one line. */
private fun pollLine(p: Poll): String {
    val voted = if (p.numVoters == 1) "1 person voted" else "${p.numVoters} people voted"
    return when {
        p.ended -> if (p.numVoters == 0) "Ended · nobody voted" else "Ended · $voted"
        p.hiddenResults -> listOfNotNull(voted.takeIf { p.numVoters > 0 }, "results show when the poll ends").joinToString(" · ").replaceFirstChar(Char::uppercase)
        p.resultsShown -> voted
        else -> (if (p.singleChoice) "Choose one answer" else "Choose one or more answers") + " · you see the results once you vote"
    }
}

/** One answer: its mark, and with the results known its share of the voters as a bar (and by whom, when the server tells). */
@Composable
private fun PollAnswer(poll: Poll, index: Int, answer: String, chosen: Boolean, enabled: Boolean, onChoose: () -> Unit) {
    val colors = TalqTheme.colors
    val choose =
        if (poll.singleChoice) Modifier.selectable(selected = chosen, enabled = enabled, role = Role.RadioButton, onClick = onChoose)
        else Modifier.toggleable(value = chosen, enabled = enabled, role = Role.Checkbox, onValueChange = { onChoose() })
    Row(Modifier.fillMaxWidth().then(choose).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        // The row is the target; an ended poll keeps the mark of one's own answer.
        if (poll.singleChoice) RadioButton(selected = chosen, onClick = null, enabled = enabled)
        else Checkbox(checked = chosen, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text(answer, style = MaterialTheme.typography.bodyLarge, color = colors.textPrimary, modifier = Modifier.weight(1f))
                if (poll.resultsShown) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "${poll.votesFor(index)} · ${(poll.share(index) * 100).roundToInt()}%",
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.textSecondary,
                    )
                }
            }
            if (poll.resultsShown) {
                val share by animateFloatAsState(poll.share(index), label = "share")
                val leads = poll.votesFor(index) > 0 && poll.votesFor(index) == poll.votes.values.maxOrNull()
                Box(Modifier.fillMaxWidth().padding(top = 5.dp).height(8.dp).clip(CircleShape).background(colors.bgHover)) {
                    Box(
                        Modifier.fillMaxWidth(share).fillMaxHeight().clip(CircleShape)
                            .background(if (leads) colors.accent else colors.accent.copy(alpha = 0.55f)),
                    )
                }
                val names = poll.votersFor(index)
                if (names.isNotEmpty()) {
                    Text(
                        names.joinToString(", "),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }
        }
    }
}

/** "Create poll" on its way: kept while the phone is turned, so the same poll is not sent twice. Main thread only. */
class NewPollModel(private val session: TalkSession, private val token: String, private val appContext: Context) : ViewModel() {
    var busy by mutableStateOf(false)
        private set
    var problem by mutableStateOf<String?>(null)
        private set

    /** The server has the poll: the sheet that is open closes. */
    var created by mutableStateOf(false)
        private set
    private var shown = false

    fun opened() {
        shown = true
    }

    fun closed() {
        shown = false
        problem = null
        created = false
    }

    override fun onCleared() {
        shown = false
    }

    fun create(question: String, answers: List<String>, hidden: Boolean, maxVotes: Int, topicId: Long) {
        if (busy) return
        busy = true
        problem = null
        session.roomActions.wroteIn(token)
        session.launch {
            var failure: TalkError? = null
            // The server moves the read marker to the poll: what was unread in another topic must stay unread.
            session.unread(token).postingFromElsewhere {
                try {
                    session.client.createPoll(token, question, answers, hidden, maxVotes, topicId)
                } catch (e: TalkError) {
                    failure = e
                }
                // Said at once, not when the marker is back.
                withContext(Dispatchers.Main) { answered(failure) }
            }
        }
    }

    private fun answered(e: TalkError?) {
        busy = false
        if (e == null) {
            if (shown) created = true
            return
        }
        if (e is TalkError.Unauthorized) appContext.appContainer.onUnauthorized()
        val (status, code) = e.statusAndCode()
        val line = pollRefusalText(PollRequest.Create, status, code)
        if (shown) problem = line else sayAnywhere(appContext, line)
    }
}

/**
 * Write a poll for this conversation, into the topic [topicId] when above 0: a question and at least two answers. What is
 * typed stays when the phone is turned. It closes when the server has the poll; a refusal keeps everything as typed.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NewPollSheet(session: TalkSession, token: String, topicId: Long, onDismiss: () -> Unit) {
    val colors = TalqTheme.colors
    val appContext = LocalContext.current.applicationContext
    var question by rememberSaveable { mutableStateOf("") }
    var answers by rememberSaveable(stateSaver = TextsSaver) { mutableStateOf(List(MIN_ANSWERS) { "" }) }
    var several by rememberSaveable { mutableStateOf(false) }
    var hidden by rememberSaveable { mutableStateOf(false) }
    val vm: NewPollModel = viewModel(key = "new-poll-$token") { NewPollModel(session, token, appContext) }
    val activity = LocalActivity.current
    DisposableEffect(vm) {
        vm.opened()
        // Turning the phone is not closing.
        onDispose { if (activity?.isChangingConfigurations != true) vm.closed() }
    }
    LaunchedEffect(vm.created) { if (vm.created) onDismiss() }
    val busy = vm.busy || vm.created
    val written = answers.map { it.trim() }.filter { it.isNotEmpty() }
    val complete = question.isNotBlank() && written.size >= MIN_ANSWERS

    ZoomedModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 20.dp).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("New poll", style = MaterialTheme.typography.titleMedium, color = colors.textPrimary)
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                label = { Text("Question") },
                enabled = !busy,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            answers.forEachIndexed { index, answer ->
                OutlinedTextField(
                    value = answer,
                    onValueChange = { text -> answers = answers.toMutableList().also { it[index] = text } },
                    label = { Text("Answer ${index + 1}") },
                    enabled = !busy,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                    trailingIcon = if (answers.size > MIN_ANSWERS) ({
                        IconButton(onClick = { answers = answers.filterIndexed { i, _ -> i != index } }, enabled = !busy) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove answer ${index + 1}")
                        }
                    }) else null,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (answers.size < MAX_ANSWERS) {
                TextButton(onClick = { answers = answers + "" }, enabled = !busy) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Add an answer")
                }
            }
            PollSwitch("Allow more than one answer", several, !busy) { several = it }
            PollSwitch("Hide results until the poll ends", hidden, !busy) { hidden = it }
            vm.problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.danger) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss, enabled = !busy) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { vm.create(question.trim(), written, hidden, if (several) 0 else 1, topicId) }, enabled = complete && !busy) { Text("Create poll") }
            }
        }
    }
}

@Composable
private fun PollSwitch(label: String, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = on, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge, color = TalqTheme.colors.textPrimary, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(checked = on, onCheckedChange = null, enabled = enabled)
    }
}
