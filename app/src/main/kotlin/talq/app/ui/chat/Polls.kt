package talq.app.ui.chat

import android.content.Context
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import talq.app.ui.message.ChosenMark
import talq.app.ui.message.shareFill
import talq.core.TalkError
import talq.core.model.Poll
import talq.core.model.PollRequest
import talq.core.model.pollRefusalText
import talq.core.model.statusAndCode
import talq.core.repo.TalkSession

/** How often an open poll is asked for again, so the others' votes show. */
private const val POLL_REFRESH_MILLIS = 8_000L
private const val MIN_ANSWERS = 2

/** Lines shown at least: two answers and the empty one after them. */
private const val MIN_LINES = 3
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
                    if (!busy && before == changes) show(now)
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

    /** Here, and on the poll's card in the chat. */
    private fun show(now: Poll) {
        poll = now
        session.polls(token).put(now)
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
                    show(it)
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
            Text(askedLine(p), style = MaterialTheme.typography.bodySmall, color = colors.textSecondary)
            Text(
                p.question,
                style = MaterialTheme.typography.titleLarge,
                color = colors.textPrimary,
                modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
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
            Text(
                pollLine(p),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                modifier = Modifier.padding(top = 6.dp),
            )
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
                // Once voted, the button is there only for another choice.
                if (open && (p.votedSelf.isEmpty() || chosen != p.votedSelf)) {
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

/** Who asks, and how many answers may be given. */
private fun askedLine(p: Poll): String = listOfNotNull(
    p.actorDisplayName.ifBlank { null }?.let { "$it asks" },
    when {
        p.ended -> "ended"
        p.singleChoice -> "choose one answer"
        p.maxVotes > 1 -> "choose up to ${p.maxVotes}"
        else -> "choose as many as you like"
    },
).joinToString(" · ").replaceFirstChar(Char::uppercase)

/** Who voted, and when the results are to be seen. */
private fun pollLine(p: Poll): String {
    val voted = when (p.numVoters) {
        // Of an open poll the server says 0 also when it only keeps the number to itself.
        0 -> if (p.ended) "Nobody voted" else null
        1 -> "1 person voted"
        else -> "${p.numVoters} people voted"
    }
    return when {
        p.ended -> listOf(voted)
        p.hiddenResults -> listOf(voted, "results show when the poll ends")
        p.votedSelf.isEmpty() -> listOf(voted, "you see the results once you vote")
        else -> listOf(voted, "you can change your answer")
    }.filterNotNull().joinToString(" · ").replaceFirstChar(Char::uppercase)
}

/**
 * One answer as a wide row, the whole of it the button: its result fills it from the left once the results are known
 * (and who chose it, when the server tells), and the user's own choice carries the accent.
 */
@Composable
private fun PollAnswer(poll: Poll, index: Int, answer: String, chosen: Boolean, enabled: Boolean, onChoose: () -> Unit) {
    val colors = TalqTheme.colors
    val mine = index in poll.votedSelf
    val votes = poll.votesFor(index)
    val leads = poll.resultsShown && votes > 0 && votes == poll.votes.values.maxOrNull()
    val choose =
        if (poll.singleChoice) Modifier.selectable(selected = chosen, enabled = enabled, role = Role.RadioButton, onClick = onChoose)
        else Modifier.toggleable(value = chosen, enabled = enabled, role = Role.Checkbox, onValueChange = { onChoose() })
    Row(
        Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .heightIn(min = 56.dp)
            .shareFill(if (poll.resultsShown) poll.share(index) else 0f, mine, colors.bgSecondary, 12.dp)
            .border(if (chosen) 1.5.dp else 1.dp, if (chosen) colors.accent else colors.divider, RoundedCornerShape(12.dp))
            .then(choose)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // An ended poll keeps the mark of one's own answer only, with every answer's words after it.
        if (!poll.ended || poll.votedSelf.isNotEmpty()) {
            when {
                chosen -> ChosenMark(22.dp)
                poll.ended -> Spacer(Modifier.size(22.dp))
                else -> Box(Modifier.size(22.dp).border(1.8.dp, colors.textSecondary, if (poll.singleChoice) CircleShape else RoundedCornerShape(6.dp)))
            }
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                answer,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (poll.ended && leads) FontWeight.SemiBold else null,
                color = colors.textPrimary,
            )
            val names = if (poll.resultsShown) poll.votersFor(index) else emptyList()
            if (names.isNotEmpty()) {
                Text(
                    names.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        if (poll.resultsShown) {
            Column(Modifier.padding(start = 12.dp), horizontalAlignment = Alignment.End) {
                Text(
                    "${(poll.share(index) * 100).roundToInt()}%",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (leads) FontWeight.Bold else FontWeight.SemiBold,
                    color = if (votes > 0) colors.textPrimary else colors.textSecondary,
                )
                Text(if (votes == 1) "1 vote" else "$votes votes", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary)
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
    var answers by rememberSaveable(stateSaver = TextsSaver) { mutableStateOf(List(MIN_LINES) { "" }) }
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

    // There is always an empty line after the last answer, so nothing has to be tapped to add one.
    fun lines(of: List<String>): List<String> {
        var next = of
        while (next.size < MIN_LINES || (next.last().isNotBlank() && next.size < MAX_ANSWERS)) next = next + ""
        return next
    }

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
                textStyle = MaterialTheme.typography.titleMedium,
                shape = RoundedCornerShape(12.dp),
                enabled = !busy,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.fillMaxWidth(),
            )
            answers.forEachIndexed { index, answer ->
                OutlinedTextField(
                    value = answer,
                    onValueChange = { text -> answers = lines(answers.toMutableList().also { it[index] = text }) },
                    label = { Text(if (index >= MIN_ANSWERS && index == answers.lastIndex && answer.isEmpty()) "Add another answer" else "Answer ${index + 1}") },
                    enabled = !busy,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Next),
                    shape = RoundedCornerShape(12.dp),
                    trailingIcon = if (answers.size > MIN_LINES && (index < answers.lastIndex || answer.isNotEmpty())) ({
                        IconButton(onClick = { answers = lines(answers.filterIndexed { i, _ -> i != index }) }, enabled = !busy) {
                            Icon(Icons.Filled.Close, contentDescription = "Remove answer ${index + 1}")
                        }
                    }) else null,
                    modifier = Modifier.fillMaxWidth(),
                )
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
