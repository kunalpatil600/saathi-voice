package com.saathi.app.voice

import com.saathi.app.actions.ActionOutcome
import com.saathi.app.actions.ActionRunner
import com.saathi.protocol.ActionErrorCodes
import com.saathi.protocol.ActionStatus
import com.saathi.protocol.DeviceAction
import com.saathi.app.screen.Bounds
import com.saathi.protocol.KnownApps
import com.saathi.protocol.MayaState
import com.saathi.protocol.OpenUrl
import com.saathi.protocol.TaskOutcome
import com.saathi.protocol.PointAt
import com.saathi.protocol.PressKey
import com.saathi.protocol.ReadPage
import com.saathi.protocol.ReadScreen
import com.saathi.protocol.ScrollScreen
import com.saathi.protocol.SessionErrorCodes
import com.saathi.protocol.SpokenAnswers
import com.saathi.protocol.TapElement
import com.saathi.protocol.TypeText
import com.saathi.protocol.UrlPolicy
import com.saathi.protocol.UtteranceTrigger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.UUID

enum class VoicePhase {
    /** Microphone off: screen not visible, no permission, or the mic failed. */
    OFF,
    /** Waiting for "Hey Maya" or the talk button. */
    READY,
    /** Recording what the user says. */
    LISTENING,
    /** Utterance sent; waiting for the transcript and Maya's reply. */
    THINKING,
}

/** Every problem the voice screen can show: Hindi first, English echo. */
enum class VoiceProblem(val hindi: String, val english: String) {
    MIC_UNAVAILABLE("माइक चालू नहीं हो पाया। साथी को बंद करके फिर खोलिए।", "Couldn't start the microphone. Close and reopen Saathi."),
    NO_SPEECH("मुझे कुछ सुनाई नहीं दिया। फिर से बोलिए।", "I didn't hear anything. Please speak again."),
    NOT_UNDERSTOOD("माफ़ कीजिए, मैं ठीक से सुन नहीं पाई। एक बार फिर बोलिए।", "Sorry, I couldn't make that out. Please say it again."),
    MAYA_BUSY("अभी मैं सुन नहीं पा रही हूँ। थोड़ी देर बाद फिर कोशिश कीजिए।", "I can't listen right now. Please try again in a little while."),
    NO_INTERNET("इंटरनेट नहीं मिल रहा। इंटरनेट चालू करके फिर कोशिश कीजिए।", "No internet. Turn on mobile data or Wi-Fi and try again."),
    SERVER_PROBLEM("साथी के सर्वर में दिक़्क़त है। थोड़ी देर बाद फिर कोशिश कीजिए।", "Saathi's server has a problem. Please try again later."),
    UPDATE_APP("साथी को अपडेट करना होगा।", "Please update Saathi."),
    APP_NOT_FOUND("यह ऐप इस फ़ोन में नहीं मिला।", "That app isn't on this phone."),
    CONTACT_NOT_FOUND("इस नाम का कोई नंबर नहीं मिला। नाम फिर से बोलिए।", "No contact with that name. Please say the name again."),
    NEED_CONTACTS("नंबर ढूँढने के लिए संपर्क (Contacts) देखने की इजाज़त चाहिए।", "I need permission to see your contacts to find the number."),
    ACTION_FAILED("ये काम नहीं हो पाया। फिर से कोशिश कीजिए।", "That didn't work. Please try again."),
    SLOW_DOWN("थोड़ा रुककर बोलिए। अभी बहुत जल्दी-जल्दी बातें आ रही हैं।", "Please wait a moment before speaking again."),
    OTHER_PHONE("साथी किसी दूसरे फ़ोन पर खुल गया है।", "Saathi was opened on another phone."),
}

data class VoiceUiState(
    val phase: VoicePhase = VoicePhase.OFF,
    /** False if the wake-word engine couldn't load; the talk button still works. */
    val wakeWordReady: Boolean = false,
    /** The last thing Maya heard. */
    val heard: String? = null,
    /** Maya's answer to it. */
    val reply: String? = null,
    /** An action is waiting for the contacts permission; the screen should ask for it. */
    val needsContactsPermission: Boolean = false,
    val problem: VoiceProblem? = null,
    /** A multi-step task is running: show its title and a Stop button. */
    val task: TaskUi? = null,
    /** Maya is waiting for the user's yes/no before a send/call/delete… tap. */
    val confirm: ConfirmUi? = null,
    /** Maya's state on the backend during a task (doing, thinking, asking…), for the edge glow. */
    val mayaState: MayaState? = null,
    /** An arrow on an element the user should press themselves. */
    val pointer: PointerUi? = null,
    /** How the last task ended (the edge glows green for a moment after DONE). */
    val lastOutcome: TaskOutcome? = null,
)

data class TaskUi(val id: String, val title: String)

/** The question on the confirm card, Hindi first, English echo; [target] is the button it is about. */
/**
 * The confirm card. It shows [hindi], or [english] to a user who speaks English, until Maya says the question in
 * the user's own language ([spoken], e.g. Marathi), which then takes its place. [english] stays as the small echo.
 */
data class ConfirmUi(
    val hindi: String,
    val english: String,
    val target: Bounds? = null,
    val inEnglish: Boolean = false,
    val spoken: String? = null,
) {
    val main: String get() = spoken ?: if (inEnglish) english else hindi
    val echo: String? get() = english.takeUnless { it == main }
}

/** Arrow and ring on [target], with the instruction [text]. */
data class PointerUi(val target: Bounds, val text: String)

/**
 * Maya's listening loop on the phone. One microphone stream feeds either the wake-word detector
 * (READY) or the current utterance (LISTENING). Audio leaves the phone only after "Hey Maya" or a
 * talk-button press.
 *
 * Two queues on [scope], which must run one coroutine at a time (a single-thread dispatcher, e.g.
 * `limitedParallelism(1)`), so there are no locks:
 * - **events** (microphone, transcripts, Stop, confirm answers…), handled at once, never waiting for the screen;
 * - **actions** from the backend, run one after another in their order. An action can take a minute (a
 *   read_page scrolls a whole page): meanwhile the user can still say "Hey Maya, ruko" or "ye wala kholo".
 */
class VoiceController(
    private val scope: CoroutineScope,
    private val mic: Microphone,
    private val loadWakeWord: suspend () -> WakeWordDetector?,
    private val link: VoiceLink,
    private val cues: Cues,
    private val actions: ActionRunner,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val transcriptTimeoutMs: Long = 25_000,
    private val newEndpointer: () -> SpeechEndpointer = { SpeechEndpointer() },
    /** Grants one risky tap (see `ConfirmGate.allowOnce`); called only after the user's yes on the phone. */
    private val allowTap: (packageName: String?, label: String, target: Bounds?) -> Unit = { _, _, _ -> },
    /** Takes back an unused grant (see `ConfirmGate.clear`): its tap was refused or cancelled before it ran. */
    private val revokeTap: () -> Unit = {},
    private val confirmTimeoutMs: Long = 30_000,
    /** Diagnostics: event names only, never what was said or shown. */
    private val log: (String) -> Unit = {},
    /** Maya's voice. While it plays, the wake word is not listened for, and an answer is listened for only after it. */
    private val speaker: Speaker = Speaker.Silent,
    /** How long a line the phone asked Maya to say ([VoiceLink.sayThis]) may take to arrive before listening anyway. */
    private val sayWaitMs: Long = 8_000,
) {
    private sealed interface Event {
        data object Start : Event
        data object Stop : Event
        data object Talk : Event
        data object Dismiss : Event
        class ContactsPermission(val granted: Boolean) : Event
        class Chunk(val samples: ShortArray) : Event
        class Link(val event: LinkEvent) : Event
        class Timeout(val utteranceId: String) : Event
        class ConfirmAnswer(val yes: Boolean) : Event
        class ConfirmTimeout(val requestId: String) : Event
        data object StopTask : Event
        data object Forget : Event
        class PointerTimeout(val pointer: PointerUi) : Event
        /** Maya's voice has gone quiet (the last line finished or was stopped). */
        data object SpeechDone : Event
        class SayTimeout(val sayId: String) : Event
    }

    private class RunningAction(val job: Job, val taskId: String?)

    /**
     * An action waiting its turn; [delayMs] first (a confirmed tap waits for the card to leave the screen).
     * [grant] is the user's yes for this one tap: given only once the action is really about to run.
     */
    private class QueuedAction(
        val requestId: String,
        val action: DeviceAction,
        val taskId: String?,
        val delayMs: Long = 0,
        val grant: ActionOutcome.NeedsConfirmation? = null,
    )

    /** A risky tap ([tap]) or a website the user didn't name ([site]) waiting for the user's answer. */
    private class PendingConfirm(
        val requestId: String,
        val taskId: String?,
        val tap: ActionOutcome.NeedsConfirmation? = null,
        val site: UrlPolicy.Decision.Ask? = null,
    )

    private val _state = MutableStateFlow(VoiceUiState())
    val state: StateFlow<VoiceUiState> = _state.asStateFlow()

    private val events = Channel<Event>(Channel.UNLIMITED)
    private val actionQueue = Channel<QueuedAction>(Channel.UNLIMITED)
    private var detector: WakeWordDetector? = null
    private var detectorLoaded = false
    private var micOn = false
    private var utteranceId: String? = null
    private var endpointer: SpeechEndpointer? = null
    private var timeout: Job? = null
    /** An action waiting for the contacts permission. */
    private var pendingAction: Pair<String, DeviceAction>? = null
    private var pendingConfirm: PendingConfirm? = null
    private var confirmTimer: Job? = null
    private var pointerTimer: Job? = null
    /** Tasks the user stopped: their late actions are refused, not run. */
    private val stoppedTasks = ArrayDeque<String>()
    /** What the user said lately (transcripts): the sites named here open without a question ([UrlPolicy]). */
    private val spoken = ArrayDeque<String>()
    /** The action running now, so Stop can cut it short at once (a read_page can take a minute). */
    @Volatile private var running: RunningAction? = null
    /** Sites the user said yes to in the current task. */
    private val approvedHosts = HashSet<String>()
    /** Audio of Maya's lines still arriving: sample rate and bytes, by say id. */
    private val incomingSpeech = HashMap<String, Pair<Int, ByteArrayOutputStream>>()
    /** An answer is wanted (a question or a confirm card): listen once Maya has finished saying it. */
    private var listenWhenQuiet = false
    /** The line the phone asked Maya to say and whose audio has not arrived yet. */
    private var awaitedSay: String? = null
    /** The line Maya says for the confirm card: its words, as spoken, go on the card. */
    private var confirmSayId: String? = null
    /** The language the user last spoke a request in (from the backend's transcript), e.g. `en-IN`. */
    private var userLanguage = "hi-IN"

    init {
        link.onEvent = { event ->
            // The task ended on the backend ("ruko", or it finished): its action stops now, not after it.
            if (event is LinkEvent.TaskEnded) cancelRunning(event.taskId)
            events.trySend(Event.Link(event))
        }
        speaker.onIdle = { events.trySend(Event.SpeechDone) }
        scope.launch { for (event in events) handle(event) }
        scope.launch {
            for (queued in actionQueue) {
                if (queued.delayMs > 0) delay(queued.delayMs)
                perform(queued.requestId, queued.action, queued.taskId, queued.grant)
            }
        }
    }

    /** Screen visible and microphone permission granted. */
    fun start() { events.trySend(Event.Start) }

    /** Screen hidden: the microphone is released. */
    fun stop() { events.trySend(Event.Stop) }

    fun talkPressed() { events.trySend(Event.Talk) }

    fun dismissProblem() { events.trySend(Event.Dismiss) }

    /** The answer to the contacts permission request shown because of [VoiceUiState.needsContactsPermission]. */
    fun contactsPermissionResult(granted: Boolean) { events.trySend(Event.ContactsPermission(granted)) }

    /** The user's answer on the confirm card ([VoiceUiState.confirm]). */
    fun confirmAnswer(yes: Boolean) { events.trySend(Event.ConfirmAnswer(yes)) }

    /** The Stop button: ends the running task at once; no further action of it runs. */
    fun stopTask() {
        // At once, from the caller's thread: events wait in line behind the running action.
        running?.takeIf { it.taskId != null }?.job?.cancel()
        speaker.stop()
        events.trySend(Event.StopTask)
    }

    /** Signed out: microphone off and everything shown is cleared. */
    fun forget() {
        running?.job?.cancel()
        events.trySend(Event.Forget)
    }

    private fun cancelRunning(taskId: String) {
        running?.takeIf { it.taskId == taskId }?.job?.cancel()
    }

    /** Releases everything; call once, when the owner is destroyed. */
    fun close() {
        events.close()
        actionQueue.close()
        mic.stop()
        link.close()
        detector?.close()
        cues.close()
        speaker.close()
    }

    private suspend fun handle(event: Event) {
        when (event) {
            Event.Start -> startMic()
            Event.Stop -> { log("stop requested"); stopMic() }
            Event.Talk -> onTalk()
            Event.Dismiss -> _state.update { it.copy(problem = null) }
            is Event.ContactsPermission -> onContactsPermission(event.granted)
            is Event.Chunk -> onChunk(event.samples)
            is Event.Link -> onLink(event.event)
            is Event.Timeout -> if (event.utteranceId == utteranceId && phase == VoicePhase.THINKING) {
                link.cancel()
                endUtterance(VoiceProblem.SERVER_PROBLEM)
            }
            is Event.ConfirmAnswer -> answerConfirm(event.yes)
            is Event.ConfirmTimeout -> if (pendingConfirm?.requestId == event.requestId) answerConfirm(false)
            Event.StopTask -> stopRunningTask()
            Event.Forget -> {
                hush()
                spoken.clear()
                approvedHosts.clear()
                link.forgetMemory()
                stopMic()
                _state.value = VoiceUiState()
            }
            is Event.PointerTimeout -> if (_state.value.pointer == event.pointer) clearPointer()
            Event.SpeechDone -> {
                detector?.reset() // nothing Maya said may count towards "Hey Maya"
                listenIfQuiet()
            }
            is Event.SayTimeout -> if (awaitedSay == event.sayId) {
                awaitedSay = null
                listenIfQuiet()
            }
        }
    }

    private val phase get() = _state.value.phase

    private suspend fun startMic(): Boolean {
        if (micOn) return true
        if (!detectorLoaded) {
            detector = loadWakeWord()
            detectorLoaded = true
        }
        if (!mic.start { events.trySend(Event.Chunk(it)) }) {
            _state.update { it.copy(phase = VoicePhase.OFF, problem = VoiceProblem.MIC_UNAVAILABLE) }
            return false
        }
        micOn = true
        log("mic on, wake word ${if (detector != null) "ready" else "unavailable"}")
        link.connect()
        _state.update {
            it.copy(
                phase = VoicePhase.READY,
                wakeWordReady = detector != null,
                problem = it.problem.takeUnless { p -> p == VoiceProblem.MIC_UNAVAILABLE },
            )
        }
        return true
    }

    private fun stopMic() {
        hush()
        stopRunningTask()
        if (utteranceId != null) link.cancel()
        clearUtterance()
        mic.stop()
        if (micOn) log("mic off")
        micOn = false
        link.close()
        _state.update { it.copy(phase = VoicePhase.OFF) }
    }

    private suspend fun onTalk() {
        when (phase) {
            VoicePhase.OFF -> if (startMic()) begin(UtteranceTrigger.TALK_BUTTON)
            VoicePhase.READY, VoicePhase.THINKING -> begin(UtteranceTrigger.TALK_BUTTON)
            // Pressing again while listening means "I'm done".
            VoicePhase.LISTENING -> if (endpointer?.heardSpeech == true) finish() else abandon(problem = null)
        }
    }

    private fun onChunk(samples: ShortArray) {
        when (phase) {
            // Maya's own voice is not a wake word (the echo canceller doesn't catch all of it).
            VoicePhase.READY -> if (!speaker.busy && detector?.process(samples) == true) {
                log("wake word heard")
                begin(UtteranceTrigger.WAKE_WORD)
            }
            VoicePhase.LISTENING -> {
                val id = utteranceId ?: return
                link.sendAudio(id, samples.toLittleEndianBytes())
                when (endpointer?.accept(samples)) {
                    SpeechEndpointer.Decision.END -> finish()
                    SpeechEndpointer.Decision.NO_SPEECH -> abandon(VoiceProblem.NO_SPEECH)
                    else -> Unit
                }
            }
            else -> Unit
        }
    }

    private fun begin(trigger: UtteranceTrigger) {
        if (utteranceId != null) link.cancel() // a new press while thinking replaces the old question
        clearUtterance()
        // The user speaks now: Maya stops talking, and nothing more waits to listen.
        speaker.stop()
        listenWhenQuiet = false
        val id = newId()
        utteranceId = id
        endpointer = newEndpointer()
        link.startUtterance(id, trigger)
        log("listening ($trigger)")
        cues.listening()
        // A follow-up keeps Maya's question on screen while the answer is listened for.
        _state.update {
            it.copy(phase = VoicePhase.LISTENING, heard = null, reply = if (trigger == UtteranceTrigger.FOLLOW_UP) it.reply else null, problem = null)
        }
    }

    private fun finish() {
        val id = utteranceId ?: return
        link.endUtterance(id)
        log("utterance sent")
        cues.stoppedListening()
        detector?.reset()
        timeout = scope.launch {
            delay(transcriptTimeoutMs)
            events.trySend(Event.Timeout(id))
        }
        _state.update { it.copy(phase = VoicePhase.THINKING) }
    }

    /** Stop listening without asking the backend for a transcript. */
    private fun abandon(problem: VoiceProblem?) {
        log("listening abandoned (${problem ?: "by user"})")
        link.cancel()
        cues.stoppedListening()
        endUtterance(problem)
    }

    private suspend fun onLink(event: LinkEvent) {
        when (event) {
            is LinkEvent.Heard -> "heard ${event.text.length} chars"
            is LinkEvent.Replied -> "reply ${if (event.utteranceId == _state.value.task?.id) "(task)" else ""}"
            is LinkEvent.Act -> "act ${event.action::class.simpleName}${if (event.taskId != null) " (task)" else ""}"
            is LinkEvent.Failed -> "failed ${event.code}"
            is LinkEvent.Disconnected -> "disconnected ${event.reason}"
            is LinkEvent.TaskStarted -> "task started"
            is LinkEvent.TaskEnded -> "task ended ${event.outcome}"
            is LinkEvent.Question -> "task question"
            is LinkEvent.State -> "state ${event.state}"
            is LinkEvent.SayStart -> "say"
            is LinkEvent.SayAudio -> null // many per line
            is LinkEvent.SayDone -> "say done"
        }?.let(log)
        when (event) {
            // Show what was heard at once; stay THINKING until Maya's reply arrives.
            is LinkEvent.Heard -> if (event.utteranceId == utteranceId && phase == VoicePhase.THINKING) {
                _state.update { it.copy(heard = event.text, problem = null) }
                // A word or two ("ok", "haan") can't tell the language: Maya goes on in the one she speaks.
                if (event.language != null && event.text.trim().split(Regex("\\s+")).size >= 2) userLanguage = event.language
                spoken.addLast(event.text)
                if (spoken.size > MAX_SPOKEN) spoken.removeFirst()
                // A spoken answer to the confirm card. "ruko" is a no (the backend stops the task itself).
                // Any "no" declines. Only a plain yes ("haan", "haan bhej do") confirms, never a yes inside a longer
                // sentence; and pay/delete/install/permission taps take the hold button only, so a transcript
                // alone (it comes from the backend) can never approve them.
                pendingConfirm?.let { pending ->
                    when {
                        SpokenAnswers.isStop(event.text) || SpokenAnswers.yesOrNo(event.text) == false -> answerConfirm(false)
                        SpokenAnswers.isPlainYes(event.text) && pending.tap?.holdOnly == true ->
                            _state.update { it.copy(reply = if (speaksEnglish()) HOLD_TO_CONFIRM_EN else HOLD_TO_CONFIRM) }
                        SpokenAnswers.isPlainYes(event.text) -> answerConfirm(true)
                    }
                }
            }
            is LinkEvent.Replied -> when {
                event.utteranceId == utteranceId && phase == VoicePhase.THINKING -> {
                    clearUtterance()
                    // An empty reply means "nothing to say" (e.g. the "haan" to a confirm card).
                    _state.update { it.copy(phase = readyOrOff(), reply = event.text.ifBlank { it.reply }) }
                }
                event.utteranceId == _state.value.task?.id && event.text.isNotBlank() ->
                    _state.update { it.copy(reply = event.text) }
            }
            is LinkEvent.Act -> actionQueue.trySend(QueuedAction(event.requestId, event.action, event.taskId))
            is LinkEvent.TaskStarted -> {
                approvedHosts.clear()
                _state.update {
                    it.copy(task = TaskUi(event.taskId, event.title), lastOutcome = null, mayaState = MayaState.THINKING)
                }
            }
            is LinkEvent.TaskEnded -> if (_state.value.task?.id == event.taskId) {
                if (pendingConfirm?.taskId == event.taskId) clearConfirm()
                clearPointer()
                _state.update { it.copy(task = null, mayaState = null, lastOutcome = event.outcome) }
            }
            is LinkEvent.State -> if (_state.value.task != null) _state.update { it.copy(mayaState = event.state) }
            is LinkEvent.Question -> if (_state.value.task?.id == event.taskId) {
                clearPointer()
                _state.update { it.copy(reply = event.text) }
                // Listen for the answer without "Hey Maya", once Maya has finished asking (its audio came first).
                listenAfterSpeech()
            }
            is LinkEvent.SayStart -> {
                if (incomingSpeech.size < MAX_SPEECH_LINES) incomingSpeech[event.sayId] = event.sampleRateHz to ByteArrayOutputStream()
                if (event.sayId == confirmSayId && event.text.isNotBlank()) {
                    _state.update { s -> s.copy(confirm = s.confirm?.copy(spoken = event.text)) }
                }
            }
            is LinkEvent.SayAudio -> incomingSpeech[event.sayId]?.second?.let { buffer ->
                if (buffer.size() + event.pcm16.size <= MAX_SPEECH_BYTES) buffer.write(event.pcm16)
            }
            is LinkEvent.SayDone -> {
                val line = incomingSpeech.remove(event.sayId)
                // Not over the user's own voice: while they speak, Maya's lines are only shown.
                if (line != null && line.second.size() > 0 && phase != VoicePhase.LISTENING) {
                    speaker.play(line.second.toByteArray(), line.first)
                }
                if (awaitedSay == event.sayId) awaitedSay = null
                listenIfQuiet()
            }
            is LinkEvent.Failed -> if (event.utteranceId == null || event.utteranceId == utteranceId) {
                endUtterance(problemFor(event.code))
            }
            is LinkEvent.Disconnected -> {
                // The backend's side of any task is gone with the connection, and so is the Stop button with the
                // task: its action must not go on unseen.
                _state.value.task?.let { task ->
                    cancelRunning(task.id)
                    stoppedTasks.addLast(task.id)
                    if (stoppedTasks.size > MAX_STOPPED) stoppedTasks.removeFirst()
                }
                clearConfirm()
                clearPointer()
                _state.update { it.copy(task = null, mayaState = null) }
                if (utteranceId != null) disconnected(event)
            }
        }
    }

    private fun disconnected(event: LinkEvent.Disconnected) {
        endUtterance(
            when (event.reason) {
                LinkProblem.NO_INTERNET -> VoiceProblem.NO_INTERNET
                LinkProblem.SERVER -> VoiceProblem.SERVER_PROBLEM
                LinkProblem.SIGNED_OUT -> null // the app returns to the login screen by itself
            },
        )
    }

    private suspend fun perform(
        requestId: String,
        action: DeviceAction,
        taskId: String? = null,
        grant: ActionOutcome.NeedsConfirmation? = null,
    ) {
        // Rule 4, enforced here whatever the backend sends: Maya works the screen only inside the running task,
        // whose Stop button is on screen; a stopped, ended or unknown task's actions are not run.
        if (taskId != null && (taskId in stoppedTasks || taskId != _state.value.task?.id)) {
            link.actionResult(requestId, ActionStatus.CANCELLED, ActionErrorCodes.TASK_STOPPED)
            return
        }
        if (taskId == null && action.needsTask()) {
            log("refused ${action::class.simpleName} outside a task")
            link.actionResult(requestId, ActionStatus.REFUSED, ActionErrorCodes.NO_TASK)
            return
        }
        // A new action replaces the arrow; reading the screen (waiting for the user to press) keeps it.
        if (action != ReadScreen) clearPointer()
        // Web addresses: decided here, on the phone, whatever the backend or its model asks for.
        val runnable = if (action !is OpenUrl) action else when (val site = UrlPolicy.decide(action.url, spoken, approvedHosts)) {
            UrlPolicy.Decision.Refuse -> {
                link.actionResult(requestId, ActionStatus.REFUSED, ActionErrorCodes.URL_NOT_ALLOWED)
                return
            }
            is UrlPolicy.Decision.Ask -> {
                askConfirm(PendingConfirm(requestId, taskId, site = site))
                return
            }
            is UrlPolicy.Decision.Open -> OpenUrl(site.url)
        }
        // The user's yes becomes a grant only now, after every check above: a retry refused there (the task was
        // stopped, ended or the link dropped) leaves no grant behind for some later "Send".
        grant?.let { allowTap(it.screen.packageName, it.label, it.target) }
        val outcome = try {
            runStoppable(runnable, taskId)
        } finally {
            // Used up by the tap, or unused because the tap was cancelled or failed early: gone either way.
            if (grant != null) revokeTap()
        } ?: run {
            link.actionResult(requestId, ActionStatus.CANCELLED, ActionErrorCodes.TASK_STOPPED)
            return
        }
        when (outcome) {
            ActionOutcome.Done -> link.actionResult(requestId, ActionStatus.OK)
            is ActionOutcome.Screen -> link.actionResult(requestId, ActionStatus.OK, screen = outcome.screen, text = outcome.text)
            ActionOutcome.NeedsContacts -> {
                pendingAction = requestId to action
                _state.update { it.copy(needsContactsPermission = true) }
            }
            is ActionOutcome.NeedsConfirmation -> askConfirm(PendingConfirm(requestId, taskId, tap = outcome))
            is ActionOutcome.Pointed -> {
                link.actionResult(requestId, ActionStatus.OK, screen = outcome.screen)
                val pointer = PointerUi(outcome.target, outcome.text)
                _state.update { it.copy(pointer = pointer) }
                pointerTimer?.cancel()
                pointerTimer = scope.launch {
                    delay(POINTER_MS)
                    events.trySend(Event.PointerTimeout(pointer))
                }
            }
            is ActionOutcome.Failed -> {
                link.actionResult(requestId, ActionStatus.ERROR, outcome.code, outcome.screen)
                // Screen-action refusals (stale screen, no screen access…) are for the task to handle and
                // explain, not for the user. Failed intents (app or contact not found) are shown.
                if (outcome.screen == null && !action.isScreenAction()) {
                    _state.update { it.copy(problem = problemForAction(outcome.code)) }
                }
            }
        }
    }

    private fun askConfirm(pending: PendingConfirm) {
        clearConfirm()
        pendingConfirm = pending
        val confirm = pending.site?.let { site ->
            // The address itself, big and plain: the user decides whether this is the site they meant.
            ConfirmUi(
                hindi = "यह वेबसाइट खोलूँ: ${site.host.take(MAX_HOST)} ? हाँ या ना बोलिए।",
                english = "Open this website: ${site.host.take(MAX_HOST)}? Say yes or no.",
            )
        } ?: run {
            val ask = pending.tap ?: return
            val label = ask.label.take(MAX_LABEL).ifBlank { "यह बटन" }
            val app = ask.screen.appLabel
                ?: ask.screen.packageName?.let { pkg -> KnownApps.all.firstOrNull { pkg in it.packages }?.hindiName }
            val what = if (app != null) "$app में \"$label\" दबाऊँ?" else "\"$label\" दबाऊँ?"
            val whatEn = if (app != null) "Tap \"$label\" in $app?" else "Tap \"$label\"?"
            ConfirmUi(
                hindi = if (ask.holdOnly) "$what पक्का हो तो हरा बटन दबाकर रखिए।" else "$what हाँ या ना बोलिए।",
                english = if (ask.holdOnly) "$whatEn To confirm, press and hold the green button." else "$whatEn Say yes or no.",
                target = ask.target,
            )
        }
        val shown = confirm.copy(inEnglish = speaksEnglish())
        _state.update { it.copy(confirm = shown) }
        confirmTimer = scope.launch {
            delay(confirmTimeoutMs)
            events.trySend(Event.ConfirmTimeout(pending.requestId))
        }
        // Maya asks it aloud, in her own voice; the answer is listened for (without "Hey Maya") once she has.
        val sayId = "say-" + UUID.randomUUID()
        awaitedSay = sayId
        confirmSayId = sayId
        if (shown.inEnglish) link.sayThis(sayId, shown.english, ENGLISH) else link.sayThis(sayId, shown.hindi)
        scope.launch {
            delay(sayWaitMs)
            events.trySend(Event.SayTimeout(sayId))
        }
        listenAfterSpeech()
    }

    /** Listen for the user's answer now, or as soon as Maya has finished speaking. */
    private fun listenAfterSpeech() {
        listenWhenQuiet = true
        listenIfQuiet()
    }

    private fun listenIfQuiet() {
        if (!listenWhenQuiet || speaker.busy || awaitedSay != null) return
        listenWhenQuiet = false
        if (micOn && phase == VoicePhase.READY) begin(UtteranceTrigger.FOLLOW_UP)
    }

    /** Maya stops talking and nothing waits to be said or listened for. */
    private fun hush() {
        speaker.stop()
        incomingSpeech.clear()
        awaitedSay = null
        listenWhenQuiet = false
    }

    /** Yes: grant this one tap and run it again. No (or no answer): tell the task, nothing is tapped. */
    private suspend fun answerConfirm(yes: Boolean) {
        val pending = pendingConfirm ?: return
        clearConfirm()
        if (phase == VoicePhase.LISTENING) abandon(problem = null) // answered by button while we listened
        if (!yes) {
            link.actionResult(pending.requestId, ActionStatus.REFUSED, ActionErrorCodes.USER_DECLINED)
            return
        }
        pending.site?.let { site ->
            approvedHosts += site.host
            actionQueue.trySend(QueuedAction(pending.requestId, OpenUrl(site.url), pending.taskId)) // now approved: opens
            return
        }
        val ask = pending.tap ?: return
        // The card leaves the screen before the real tap lands. The grant goes with the retry, not ahead of it.
        actionQueue.trySend(QueuedAction(pending.requestId, ask.retry, pending.taskId, delayMs = CARD_GONE_MS, grant = ask))
    }

    private fun speaksEnglish() = userLanguage.startsWith("en")

    private fun clearConfirm() {
        confirmSayId = null
        if (pendingConfirm != null) {
            listenWhenQuiet = false
            awaitedSay = null
        }
        pendingConfirm = null
        confirmTimer?.cancel()
        confirmTimer = null
        _state.update { it.copy(confirm = null) }
    }

    private fun clearPointer() {
        pointerTimer?.cancel()
        pointerTimer = null
        if (_state.value.pointer != null) _state.update { it.copy(pointer = null) }
    }

    private fun stopRunningTask() {
        val task = _state.value.task ?: return
        hush()
        // Rule 4 on every path (Stop button, notification Stop, mic off, "ruko"): the task's action stops now,
        // not when it finishes on its own while no Stop button is on screen any more.
        cancelRunning(task.id)
        stoppedTasks.addLast(task.id)
        if (stoppedTasks.size > MAX_STOPPED) stoppedTasks.removeFirst()
        link.stopTask(task.id)
        pendingConfirm?.takeIf { it.taskId == task.id }?.let {
            link.actionResult(it.requestId, ActionStatus.CANCELLED, ActionErrorCodes.TASK_STOPPED)
        }
        clearConfirm()
        if (utteranceId != null) abandon(problem = null)
        clearPointer()
        _state.update { it.copy(task = null, mayaState = null, lastOutcome = TaskOutcome.STOPPED, reply = if (speaksEnglish()) "Okay, stopped." else "ठीक है, रोक दिया।") }
    }

    /**
     * Runs [action] so that Stop ([stopTask], or the task ending) can cancel it midway. Null when it was cancelled
     * that way. A failure inside the action propagates as before.
     */
    private suspend fun runStoppable(action: DeviceAction, taskId: String?): ActionOutcome? = coroutineScope {
        val job = async { actions.run(action) }
        running = RunningAction(job, taskId)
        try {
            job.await()
        } catch (e: CancellationException) {
            ensureActive() // this controller itself is going away: let that through
            log("action cancelled by stop")
            null
        } finally {
            running = null
        }
    }

    /**
     * Actions that read or work the screen: only inside a task. Scroll and Back/Home stay allowed on their own:
     * one visible step each ("neeche scroll karo"), nothing that reads, types or presses a button.
     */
    private fun DeviceAction.needsTask() =
        this == ReadScreen || this is ReadPage || this is TapElement || this is TypeText || this is PointAt

    private fun DeviceAction.isScreenAction() =
        this == ReadScreen || this is TapElement || this is TypeText || this is ScrollScreen || this is PressKey ||
            this is com.saathi.protocol.PointAt

    private suspend fun onContactsPermission(granted: Boolean) {
        val (requestId, action) = pendingAction ?: return
        pendingAction = null
        _state.update { it.copy(needsContactsPermission = false) }
        if (granted) {
            actionQueue.trySend(QueuedAction(requestId, action, taskId = null))
        } else {
            link.actionResult(requestId, ActionStatus.REFUSED, ActionErrorCodes.NO_CONTACTS_PERMISSION)
            _state.update { it.copy(problem = VoiceProblem.NEED_CONTACTS) }
        }
    }

    private fun problemForAction(code: String) = when (code) {
        ActionErrorCodes.APP_NOT_FOUND -> VoiceProblem.APP_NOT_FOUND
        ActionErrorCodes.CONTACT_NOT_FOUND -> VoiceProblem.CONTACT_NOT_FOUND
        ActionErrorCodes.NO_CONTACTS_PERMISSION -> VoiceProblem.NEED_CONTACTS
        else -> VoiceProblem.ACTION_FAILED
    }

    private fun endUtterance(problem: VoiceProblem?) {
        if (problem != null) log("problem $problem")
        clearUtterance()
        detector?.reset()
        _state.update { it.copy(phase = readyOrOff(), problem = problem) }
    }

    private fun clearUtterance() {
        utteranceId = null
        endpointer = null
        timeout?.cancel()
        timeout = null
    }

    private fun readyOrOff() = if (micOn) VoicePhase.READY else VoicePhase.OFF

    private companion object {
        const val ENGLISH = "en-IN"
        const val MAX_LABEL = 40
        const val MAX_HOST = 60
        const val HOLD_TO_CONFIRM = "इसके लिए हरा बटन दबाकर रखिए। बोलकर नहीं होगा।"
        const val HOLD_TO_CONFIRM_EN = "For this, press and hold the green button. Saying yes won't do it."
        /** Transcripts kept for [UrlPolicy]: the request and a few follow-ups. */
        const val MAX_SPOKEN = 6
        /** Lines of Maya's voice arriving at once, and the size of one (about 2 minutes at 22 kHz). */
        const val MAX_SPEECH_LINES = 8
        const val MAX_SPEECH_BYTES = 6_000_000
        const val MAX_STOPPED = 10
        const val CARD_GONE_MS = 300L
        /** The arrow goes away by itself after this long. */
        const val POINTER_MS = 45_000L
    }

    private fun problemFor(code: String) = when (code) {
        SessionErrorCodes.NO_SPEECH -> VoiceProblem.NO_SPEECH
        SessionErrorCodes.STT_FAILED, SessionErrorCodes.BAD_AUDIO, SessionErrorCodes.AUDIO_TOO_LONG -> VoiceProblem.NOT_UNDERSTOOD
        SessionErrorCodes.STT_UNAVAILABLE -> VoiceProblem.MAYA_BUSY
        SessionErrorCodes.PROTOCOL_VERSION -> VoiceProblem.UPDATE_APP
        SessionErrorCodes.RATE_LIMITED -> VoiceProblem.SLOW_DOWN
        SessionErrorCodes.SESSION_REPLACED -> VoiceProblem.OTHER_PHONE
        else -> VoiceProblem.SERVER_PROBLEM
    }
}
