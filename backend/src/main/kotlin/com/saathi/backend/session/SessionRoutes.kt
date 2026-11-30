package com.saathi.backend.session

import com.saathi.backend.agent.ScreenAgent
import com.saathi.backend.brain.MayaBrain
import com.saathi.backend.brain.Quick
import com.saathi.backend.brain.QuickCommands
import com.saathi.backend.memory.ShortMemory
import com.saathi.backend.speech.SttException
import com.saathi.backend.speech.SttFailure
import com.saathi.backend.speech.SttProvider
import com.saathi.backend.speech.SarvamLanguages
import com.saathi.backend.speech.Translator
import com.saathi.backend.speech.TtsProvider
import com.saathi.backend.task.Recipe
import com.saathi.backend.task.Recipes
import com.saathi.backend.task.TaskScope
import com.saathi.protocol.ActionRequest
import com.saathi.protocol.ActionResult
import com.saathi.protocol.ActionStatus
import com.saathi.protocol.AudioCodec
import com.saathi.protocol.AudioFrame
import com.saathi.protocol.Cancel
import com.saathi.protocol.Hello
import com.saathi.protocol.HelloAck
import com.saathi.protocol.MayaState
import com.saathi.protocol.MediaControl
import com.saathi.protocol.PROTOCOL_VERSION
import com.saathi.protocol.Reauth
import com.saathi.protocol.Reply
import com.saathi.protocol.SayEnd
import com.saathi.protocol.SayThis
import com.saathi.protocol.SessionCloseCodes
import com.saathi.protocol.ServerError
import com.saathi.protocol.CallContact
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.OpenApp
import com.saathi.protocol.WhatsAppMessage
import com.saathi.protocol.YouTubeSearch
import com.saathi.protocol.FollowUp
import com.saathi.protocol.ForgetMemory
import com.saathi.protocol.ServerMessage
import com.saathi.protocol.SessionErrorCodes
import com.saathi.protocol.SpokenAnswers
import com.saathi.protocol.StateChanged
import com.saathi.protocol.StopTask
import com.saathi.protocol.TaskEnded
import com.saathi.protocol.TaskOutcome
import com.saathi.protocol.TaskQuestion
import com.saathi.protocol.TaskStarted
import com.saathi.protocol.Transcript
import com.saathi.protocol.UtteranceEnd
import com.saathi.protocol.UtteranceStart
import com.saathi.protocol.VoiceLimits
import com.saathi.protocol.decodeClient
import com.saathi.protocol.encodeServer
import com.saathi.protocol.normalizeSpeech
import com.auth0.jwt.JWTVerifier
import kotlinx.coroutines.delay
import java.time.Instant
import io.ktor.server.auth.jwt.JWTPrincipal
import io.ktor.server.auth.principal
import io.ktor.server.routing.Route
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicReference

private val log = LoggerFactory.getLogger("session")

/** Shortest audio worth sending to STT (0.3 s); anything shorter is treated as "nothing said". */
private const val MIN_UTTERANCE_BYTES = VoiceLimits.SAMPLE_RATE_HZ * 2 * 3 / 10

// Hindi state words and fallback lines (the app also shows its own bilingual text).
private const val WORD_LISTENING = "सुन रही हूँ…"
private const val WORD_THINKING = "समझ रही हूँ…"
private const val SAY_AGAIN = "माफ़ कीजिए, मैं ठीक से सुन नहीं पाई। एक बार फिर बोलिए।"
private const val NOT_NOW = "अभी मैं सुन नहीं पा रही हूँ। थोड़ी देर बाद फिर कोशिश कीजिए।"
private const val STOPPED = "ठीक है, रोक दिया।"
private const val BUSY = "अभी एक काम चल रहा है। रोकना हो तो \"रुको\" बोलिए या Stop दबाइए।"
private const val HINDI = "hi-IN"
private const val LOOKING = "ठीक है, देखती हूँ।"
private const val OKAY = "ठीक है।"
private const val FALLBACK_INTENT = "fallback"
private const val SLOW_DOWN = "थोड़ा रुककर बोलिए। अभी बहुत जल्दी-जल्दी बातें आ रही हैं।"
private const val TOO_MANY_TASKS = "अभी बहुत सारे काम हो गए। थोड़ी देर बाद फिर कहिए।"
private const val REPLACED = "साथी किसी दूसरे फ़ोन पर खुल गया है।"

/** How long a task waits for the user's spoken answer to its question. */
private const val ANSWER_TIMEOUT_MS = 30_000L

/** A Claude thread is continued for follow-ups until it has taken this many actions; then it starts fresh. */
private const val MAX_THREAD_STEPS = 80

/** Longest line the phone may ask Maya to say ([SayThis]): its own short questions. */
private const val MAX_SAY_THIS_CHARS = 300

/** Fewer words than this don't change the language Maya speaks in. */
private const val MIN_WORDS_FOR_LANGUAGE = 2

/** How long a task waits for one action's result. Covers the phone's confirm card (30 s) and a slow app. */
private const val ACTION_TIMEOUT_MS = 60_000L

/**
 * `/v1/session`: one WebSocket per connected phone. Must be mounted inside `authenticate(...)`,
 * so only requests with a valid access token get here.
 *
 * Voice loop: collect the utterance's PCM frames, send them to [stt] when the phone says the
 * utterance ended, return the transcript and [brain]'s reply. One utterance at a time; a new
 * `utterance.start` or a `cancel` abandons the previous one.
 *
 * When the reply's action has a recipe (send a WhatsApp message, play a YouTube video), the session
 * runs it as a task: screen actions go to the phone one at a time until the job is done, the user
 * presses Stop, or says "ruko". The phone enforces the safety rules on every step.
 */
fun Route.sessionRoutes(
    stt: SttProvider,
    brain: MayaBrain,
    agent: ScreenAgent? = null,
    memory: ShortMemory = ShortMemory(),
    limits: SessionLimits = SessionLimits(),
    /** Checks access tokens sent over the socket ([Reauth]); the same checks as the HTTP authentication. */
    accessVerifier: JWTVerifier? = null,
    /** Maya's voice; null: her lines are only shown. */
    tts: TtsProvider? = null,
    /** Puts Maya's built-in Hindi lines into the user's language; null: they stay in Hindi. */
    translator: Translator? = null,
) {
    val guard = SessionGuard(
        open = ConcurrentHashMap(),
        utterances = RateLimiter(limits.utterancesPerMinute, periodMs = 60_000),
        agentTasks = RateLimiter(limits.agentTasksPer10Minutes, periodMs = 10 * 60_000),
        says = RateLimiter(limits.saysPerMinute, periodMs = 60_000),
    )
    webSocket("/v1/session") {
        val principal = call.principal<JWTPrincipal>()
        val userId = principal?.subject ?: run {
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "unauthenticated"))
            return@webSocket
        }
        val expiresAt = principal.payload.expiresAt?.toInstant()
        VoiceSession(this, userId, stt, brain, agent, memory, guard, expiresAt, accessVerifier, tts, translator).run()
    }
}

/**
 * Limits shared by all of a server's sessions: one open session per user (a new one closes the old, so a
 * leaked token or a buggy reconnect can't run many sessions at once), and per-user rates for the paid calls.
 */
private class SessionGuard(
    val open: ConcurrentHashMap<String, VoiceSession>,
    val utterances: RateLimiter,
    val agentTasks: RateLimiter,
    val says: RateLimiter,
)

/** The task running in a session; at most one at a time. */
private class ActiveTask(
    val id: String,
    val name: String,
    val title: String,
    val said: String,
    /** A screen-agent task: what the user says meanwhile changes its plan, instead of hearing "busy". */
    val steerable: Boolean = false,
) {
    /** The user's words for the task, said while it runs (see [TaskScope.userSaid]). */
    val heard = ConcurrentLinkedQueue<String>()
    lateinit var job: Job
    /** Maya's last line and the app the task was last in, for the short-term memory. */
    @Volatile var lastLine: String? = null
    @Volatile var lastApp: String? = null
    /** Set while the task waits for the user's spoken answer (`ask_user`). */
    @Volatile var answer: CompletableDeferred<String>? = null
}

private class Utterance(val id: String, val sampleRateHz: Int) {
    val audio = ByteArrayOutputStream()
    var tooLong = false
}

private class VoiceSession(
    private val ws: DefaultWebSocketServerSession,
    private val userId: String,
    private val stt: SttProvider,
    private val brain: MayaBrain,
    private val agent: ScreenAgent?,
    private val memory: ShortMemory,
    private val guard: SessionGuard,
    /** When the access token the socket was opened with runs out (moved on by each [Reauth]). */
    private var expiresAt: Instant?,
    private val accessVerifier: JWTVerifier?,
    tts: TtsProvider?,
    private val translator: Translator?,
) {
    private val sessionId = UUID.randomUUID().toString()
    /** Maya's voice: speaks what [send] shows. Its own messages go straight to the socket. */
    private val voice = MayaVoice(
        scope = ws,
        tts = tts,
        allow = { guard.says.tryAcquire(userId) },
        sendText = { ws.send(it) },
        sendAudio = { ws.outgoing.send(Frame.Binary(true, it)) },
    )
    /** Closes the socket when [expiresAt] passes: a session lives no longer than its token. */
    private var expiry: Job? = null
    private var greeted = false
    private var languageHint: String? = null
    /** The language the user last spoke a request in: Maya answers, shows and speaks in it. */
    @Volatile private var language = HINDI

    /** The utterance currently receiving audio. */
    private var recording: Utterance? = null
    /** The STT call in flight, if any. */
    private var transcription: Job? = null
    private val activeTask = AtomicReference<ActiveTask?>(null)
    /** Task actions sent to the phone and not answered yet, by request id. */
    private val pendingActions = ConcurrentHashMap<String, CompletableDeferred<ActionResult>>()

    suspend fun run() {
        log.info("session {} opened user={}", sessionId, userId)
        guard.open.put(userId, this)?.replaced()
        watchExpiry()
        try {
            for (frame in ws.incoming) {
                when (frame) {
                    is Frame.Text -> if (!onText(frame.readText())) return
                    is Frame.Binary -> if (greeted) onAudio(frame.data)
                    else -> Unit
                }
            }
        } finally {
            voice.close()
            expiry?.cancel()
            guard.open.remove(userId, this)
            transcription?.cancel()
            activeTask.getAndSet(null)?.job?.cancel()
            log.info("session {} closed", sessionId)
        }
    }

    /**
     * The token is checked only when the socket opens; without this a session would outlive it (a leaked token, a
     * deleted user) as long as pings keep it up. The phone renews it in time ([Reauth]); else it reconnects.
     */
    private fun watchExpiry() {
        expiry?.cancel()
        val at = expiresAt ?: return
        expiry = ws.launch {
            delay(maxOf(0L, at.toEpochMilli() - System.currentTimeMillis()))
            log.info("session {} closed: access token expired", sessionId)
            ws.close(CloseReason(SessionCloseCodes.TOKEN_EXPIRED, "token_expired"))
        }
    }

    /** A fresh access token: valid, an access token, and the same user. Else ignored, and expiry stands. */
    private fun reauth(token: String) {
        val payload = runCatching { accessVerifier?.verify(token) }.getOrNull()
        if (payload == null || payload.subject != userId) {
            log.warn("session {} reauth refused", sessionId)
            return
        }
        expiresAt = payload.expiresAt?.toInstant()
        watchExpiry()
        log.info("session {} reauth ok", sessionId)
    }

    /** The same user opened a newer session: this one says why and closes (its task is cancelled with it). */
    fun replaced() {
        log.info("session {} replaced by a newer one of the same user", sessionId)
        ws.launch {
            runCatching { send(ServerError(SessionErrorCodes.SESSION_REPLACED, REPLACED)) }
            ws.close(CloseReason(CloseReason.Codes.NORMAL, "replaced"))
        }
    }

    /** Whether one more Claude task fits this user's rate; if not, says so and returns false. */
    private suspend fun mayStartAgentTask(utteranceId: String): Boolean {
        if (guard.agentTasks.tryAcquire(userId)) return true
        log.info("session {} agent task refused: rate limit", sessionId)
        say(utteranceId, TOO_MANY_TASKS)
        send(StateChanged(MayaState.IDLE, ""))
        return false
    }

    /** Returns false when the connection must end. */
    private suspend fun onText(text: String): Boolean {
        val message = runCatching { decodeClient(text) }.getOrElse {
            log.warn("session {}: undecodable message", sessionId)
            return true
        }
        if (!greeted && message !is Hello) {
            ws.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "hello first"))
            return false
        }
        when (message) {
            is Hello -> {
                if (message.protocolVersion != PROTOCOL_VERSION) {
                    send(ServerError(SessionErrorCodes.PROTOCOL_VERSION, "साथी को अपडेट करना होगा।"))
                    ws.close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "protocol version"))
                    return false
                }
                greeted = true
                languageHint = message.language
                send(HelloAck(sessionId))
                send(StateChanged(MayaState.IDLE, ""))
            }
            is UtteranceStart -> onUtteranceStart(message)
            is UtteranceEnd -> onUtteranceEnd(message.utteranceId)
            is ActionResult -> {
                log.info("session {} action {} -> {} {}", sessionId, message.requestId, message.status, message.message)
                pendingActions.remove(message.requestId)?.complete(message)
            }
            is StopTask -> {
                voice.quiet()
                stopTask(message.taskId)
            }
            is SayThis -> {
                if (message.text.length > MAX_SAY_THIS_CHARS) {
                    send(SayEnd(message.sayId))
                } else {
                    // The phone writes its lines in Hindi (or English); Maya says them in the user's language.
                    val to = if (message.language.isBlank()) language else SarvamLanguages.forTts(message.language)
                    val (text, spokenIn) = when {
                        SarvamLanguages.forTts(message.textLanguage) == to -> message.text to to
                        message.textLanguage == HINDI -> inUserLanguage(message.text, to)
                        else -> message.text to SarvamLanguages.forTts(message.textLanguage)
                    }
                    voice.sayFor(message.sayId, text, spokenIn)
                }
            }
            is Reauth -> reauth(message.accessToken)
            is ForgetMemory -> {
                memory.forget(userId)
                log.info("session {} memory forgotten", sessionId)
            }
            is Cancel -> {
                abandonCurrent()
                send(StateChanged(MayaState.IDLE, ""))
            }
            else -> log.info("session {}: {} not handled yet", sessionId, message::class.simpleName)
        }
        return true
    }

    private suspend fun onUtteranceStart(start: UtteranceStart) {
        abandonCurrent()
        voice.quiet() // the user is speaking: Maya stops talking
        if (start.codec != AudioCodec.PCM16 || start.sampleRateHz != VoiceLimits.SAMPLE_RATE_HZ) {
            fail(start.utteranceId, SessionErrorCodes.BAD_AUDIO, SAY_AGAIN)
            return
        }
        recording = Utterance(start.utteranceId, start.sampleRateHz)
        send(StateChanged(MayaState.LISTENING, WORD_LISTENING))
    }

    private fun onAudio(bytes: ByteArray) {
        val frame = runCatching { AudioFrame.decode(bytes) }.getOrNull() ?: return
        val utterance = recording ?: return
        if (frame.kind != AudioFrame.Kind.MIC || frame.streamId != utterance.id || utterance.tooLong) return
        if (utterance.audio.size() + frame.payload.size > VoiceLimits.MAX_UTTERANCE_BYTES) {
            utterance.tooLong = true // reported at utterance.end; keep memory bounded meanwhile
            return
        }
        utterance.audio.write(frame.payload)
    }

    private suspend fun onUtteranceEnd(utteranceId: String) {
        val utterance = recording?.takeIf { it.id == utteranceId } ?: return
        recording = null
        when {
            utterance.tooLong -> fail(utteranceId, SessionErrorCodes.AUDIO_TOO_LONG, SAY_AGAIN)
            utterance.audio.size() < MIN_UTTERANCE_BYTES -> fail(utteranceId, SessionErrorCodes.NO_SPEECH, SAY_AGAIN)
            // Each utterance is a paid speech-to-text call: a TV saying "Maya" all evening must not be.
            !guard.utterances.tryAcquire(userId) -> {
                log.info("session {} utterance refused: rate limit", sessionId)
                fail(utteranceId, SessionErrorCodes.RATE_LIMITED, SLOW_DOWN)
            }
            else -> {
                send(StateChanged(MayaState.THINKING, WORD_THINKING))
                val pcm = utterance.audio.toByteArray()
                transcription = ws.launch { transcribe(utteranceId, pcm, utterance.sampleRateHz) }
            }
        }
    }

    private suspend fun transcribe(utteranceId: String, pcm: ByteArray, sampleRateHz: Int) {
        val startedAt = System.nanoTime()
        try {
            val result = stt.transcribe(pcm, sampleRateHz, languageHint)
            // Never log what the user said; lengths and timings are enough to debug.
            log.info(
                "session {} stt ok audioMs={} sttMs={} chars={} lang={}",
                sessionId, pcm.size * 1000L / (sampleRateHz * 2), (System.nanoTime() - startedAt) / 1_000_000,
                result.text.length, result.language,
            )
            if (result.text.isBlank()) {
                fail(utteranceId, SessionErrorCodes.NO_SPEECH, SAY_AGAIN)
                return
            }
            send(Transcript(utteranceId, result.text, result.language))
            updateLanguage(result.text, result.language)
            val running = activeTask.get()
            if (running != null && answerDuringTask(utteranceId, running, result.text)) {
                send(StateChanged(MayaState.IDLE, ""))
                return
            }
            QuickCommands.match(result.text, memory.facts(userId))?.let { quick ->
                // Everyday one-step commands ("neeche scroll karo", "video roko", "usko call karo"): at once, no model.
                log.info("session {} quick {}", sessionId, quick.intent)
                say(utteranceId, quick.reply)
                when (quick) {
                    is Quick.Act -> {
                        send(ActionRequest(UUID.randomUUID().toString(), quick.action))
                        rememberFrom(quick.action)
                        memory.record(userId, result.text, quick.reply, "done", app = null) // a Claude thread stays open
                    }
                    is Quick.Run -> startTask(quick.recipe, said = result.text)
                    is Quick.Say -> Unit
                }
                send(StateChanged(MayaState.IDLE, ""))
                return
            }
            if (agent != null && memory.inFollowUpWindow(userId) && FollowUp.refersBack(result.text)) {
                // "isko full screen karo" right after a task: about what was just done, so not for the
                // rules (they would start something new). Claude gets the recent turns, or its own thread.
                if (!mayStartAgentTask(utteranceId)) return
                val thread = memory.thread(userId, MAX_THREAD_STEPS)
                log.info("session {} follow-up ({})", sessionId, if (thread != null) "same thread" else "with memory")
                say(utteranceId, LOOKING)
                startTask(agent.task(result.text, memory.describe(userId), thread), said = result.text)
                send(StateChanged(MayaState.IDLE, ""))
                return
            }
            val reply = brain.reply(result.text, result.language)
            log.info("session {} brain intent={} action={}", sessionId, reply.intent, reply.action?.let { it::class.simpleName })
            if (reply.intent == FALLBACK_INTENT && SpokenAnswers.isStop(result.text)) {
                // "ruko" with nothing running: nothing to stop, and nothing worth a model call.
                say(utteranceId, OKAY)
                send(StateChanged(MayaState.IDLE, ""))
                return
            }
            if (reply.intent == FALLBACK_INTENT && agent != null && worthAnAgent(result.text)) {
                // Not a command the rules know: Claude works it out on the phone's screen.
                if (!mayStartAgentTask(utteranceId)) return
                say(utteranceId, LOOKING)
                startTask(agent.task(result.text, memory.describe(userId)), said = result.text)
                send(StateChanged(MayaState.IDLE, ""))
                return
            }
            say(utteranceId, reply.text)
            val recipe = reply.action?.let(Recipes::forAction)
            when {
                recipe != null -> startTask(recipe, said = result.text)
                reply.action != null -> {
                    send(ActionRequest(UUID.randomUUID().toString(), reply.action))
                    rememberFrom(reply.action)
                    remember(result.text, reply.text, "done", app = null, thread = null)
                }
            }
            send(StateChanged(MayaState.IDLE, ""))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SttException) {
            log.warn("session {} stt failed ({}): {}", sessionId, e.failure, e.message)
            when (e.failure) {
                SttFailure.UNAVAILABLE -> fail(utteranceId, SessionErrorCodes.STT_UNAVAILABLE, NOT_NOW)
                SttFailure.REJECTED_AUDIO -> fail(utteranceId, SessionErrorCodes.STT_FAILED, SAY_AGAIN)
            }
        } catch (e: Exception) {
            log.error("session {} stt crashed", sessionId, e)
            fail(utteranceId, SessionErrorCodes.STT_FAILED, SAY_AGAIN)
        }
    }

    /**
     * While a task runs, what the user says is, in order:
     * - "ruko": stops the task. In a screen-agent task, a stop that goes on with a request ("ruko, dusra wala
     *   kholo") is a change of plan instead, which the agent gets at its next step;
     * - the answer to the task's question, or a short yes/no for the phone's confirm card (the phone handles
     *   it, so the reply is empty);
     * - in a screen-agent task, anything else is a change or an addition ("aur awaaz bhi badhao");
     * - in a recipe (which can't change its plan), a new request replaces it: "instagram kholo" while it scrolls
     *   stops the scrolling and opens Instagram. Volume and play/pause go alongside ("awaaz badhao" while
     *   scrolling). A half-heard word is not a request: the task goes on and the user hears it is busy.
     *
     * Returns false when the words are a new request to handle as usual (the running task has been stopped,
     * or goes on alongside a media command).
     */
    private suspend fun answerDuringTask(utteranceId: String, running: ActiveTask, transcript: String): Boolean {
        val shortWords = normalizeSpeech(transcript).split(' ').count { it.isNotEmpty() } <= 3
        when {
            SpokenAnswers.isStop(transcript) && (!running.steerable || SpokenAnswers.isOnlyStop(transcript)) -> {
                stopTask(running.id)
                say(utteranceId, STOPPED)
            }
            running.answer != null -> {
                running.answer?.complete(transcript)
                send(Reply(utteranceId, "", HINDI))
            }
            SpokenAnswers.yesOrNo(transcript) != null && (!running.steerable || shortWords) -> send(Reply(utteranceId, "", HINDI))
            running.steerable -> {
                running.heard.add(transcript)
                log.info("session {} task {} got new words", sessionId, running.id)
                say(utteranceId, OKAY)
            }
            else -> {
                val quick = QuickCommands.match(transcript, memory.facts(userId))
                if (quick is Quick.Act && quick.action is MediaControl) return false
                if (quick == null && !worthAnAgent(transcript)) {
                    say(utteranceId, BUSY)
                    return true
                }
                log.info("session {} task {} replaced by a new request", sessionId, running.id)
                stopTask(running.id)
                return false
            }
        }
        return true
    }

    /**
     * Whether a request the rules didn't know is worth a Claude task: not a lone word or a bare
     * yes/no (a stray "हाँ" or a half-heard word), which would only cost a model call.
     */
    private fun worthAnAgent(transcript: String): Boolean {
        val words = normalizeSpeech(transcript).split(' ').filter { it.isNotEmpty() }
        return words.size >= 2 && !(words.size <= 3 && SpokenAnswers.yesOrNo(transcript) != null)
    }

    /** The contact, video or app an action was about, for "usko call karo" and "wahi gaana lagao". */
    private fun rememberFrom(action: DeviceAction) {
        when (action) {
            is CallContact -> memory.rememberContact(userId, action.contactName)
            is WhatsAppMessage -> memory.rememberContact(userId, action.contactName)
            is YouTubeSearch -> {
                memory.rememberMedia(userId, action.query)
                memory.rememberApp(userId, "YouTube", "youtube")
            }
            is OpenApp -> memory.rememberApp(userId, action.appName, action.appKey)
            else -> Unit
        }
    }

    /** Notes what was done for the short-term memory; [thread] is the Claude conversation to keep, if any. */
    private fun remember(said: String, did: String, outcome: String, app: String?, thread: ShortMemory.Thread?) {
        memory.record(userId, said, did, outcome, app)
        memory.keepThread(userId, thread) // anything else done since makes an older Claude thread stale
    }

    private suspend fun startTask(recipe: Recipe, said: String) {
        val task = ActiveTask(UUID.randomUUID().toString(), recipe.name, recipe.title, said, steerable = recipe is ScreenAgent.AgentTask)
        send(TaskStarted(task.id, recipe.title)) // before the task's first action.request
        task.job = ws.launch(start = CoroutineStart.LAZY) {
            log.info("session {} task {} started ({})", sessionId, task.id, recipe.name)
            val outcome = try {
                recipe.run(TaskSteps(task))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.error("session {} task {} crashed", sessionId, task.id, e)
                TaskOutcome.FAILED
            }
            val thread = (recipe as? ScreenAgent.AgentTask)?.thread
            remember(task.said, task.lastLine ?: task.title, outcome.name.lowercase(), task.lastApp, thread)
            task.lastApp?.let { app -> if (app != memory.facts(userId).appName) memory.rememberApp(userId, app) }
            endTask(task, outcome)
        }
        activeTask.getAndSet(task)?.job?.cancel()
        task.job.start()
    }

    /** Stop pressed on the phone, or "ruko" said. The phone also refuses this task's further actions. */
    private suspend fun stopTask(taskId: String) {
        val task = activeTask.get()?.takeIf { it.id == taskId } ?: return
        remember(task.said, task.lastLine ?: task.title, "stopped by the user", task.lastApp, thread = null)
        endTask(task, TaskOutcome.STOPPED)
        task.job.cancel()
    }

    /** Sends [TaskEnded] once per task, whichever of "finished" and "stopped" comes first. */
    private suspend fun endTask(task: ActiveTask, outcome: TaskOutcome) {
        if (!activeTask.compareAndSet(task, null)) return
        log.info("session {} task {} ended {} ({})", sessionId, task.id, outcome, task.name)
        send(TaskEnded(task.id, outcome))
    }

    private inner class TaskSteps(private val running: ActiveTask) : TaskScope {
        private val taskId = running.id

        override suspend fun act(action: DeviceAction): ActionResult {
            rememberFrom(action)
            val requestId = UUID.randomUUID().toString()
            val result = CompletableDeferred<ActionResult>()
            pendingActions[requestId] = result
            try {
                send(ActionRequest(requestId, action, taskId))
                val answer = withTimeoutOrNull(ACTION_TIMEOUT_MS) { result.await() }
                    ?: ActionResult(requestId, ActionStatus.ERROR, "timeout")
                answer.screen?.let { running.lastApp = it.appLabel ?: it.packageName }
                return answer
            } finally {
                pendingActions.remove(requestId)
            }
        }

        override val userLanguage: String get() = language

        override suspend fun say(text: String, inUserLanguage: Boolean) {
            running.lastLine = text
            if (inUserLanguage) send(Reply(taskId, text, language)) else say(taskId, text)
        }

        override suspend fun ask(question: String, inUserLanguage: Boolean): String? {
            val task = activeTask.get()?.takeIf { it.id == taskId } ?: return null
            val answer = CompletableDeferred<String>()
            task.answer = answer
            try {
                val (text, spokenIn) = if (inUserLanguage) question to language else inUserLanguage(question)
                send(TaskQuestion(taskId, text), spokenIn)
                return withTimeoutOrNull(ANSWER_TIMEOUT_MS) { answer.await() }
            } finally {
                task.answer = null
            }
        }

        override suspend fun show(state: MayaState) = send(StateChanged(state, ""))

        override fun userSaid(): List<String> = buildList { while (true) add(running.heard.poll() ?: break) }
    }

    private fun abandonCurrent() {
        recording = null
        transcription?.cancel()
        transcription = null
    }

    private suspend fun fail(utteranceId: String, code: String, spokenText: String) {
        val (text, spokenIn) = inUserLanguage(spokenText)
        send(ServerError(code, text, utteranceId), spokenIn)
        send(StateChanged(MayaState.OOPS, ""))
    }

    /**
     * Shows [message] on the phone and speaks it when it is one of Maya's lines. A task question is sent after its
     * sound, so the phone starts listening for the answer only once Maya has finished asking.
     */
    private suspend fun send(message: ServerMessage, spokenIn: String = HINDI) {
        if (message is TaskQuestion && voice.enabled) return voice.sayThen(message.text, spokenIn, message)
        ws.send(message)
        when (message) {
            is Reply -> voice.say(message.text, message.language)
            is ServerError -> voice.say(message.spokenText, spokenIn)
            else -> Unit
        }
    }

    /** Shows and speaks one of Maya's built-in Hindi lines, in the user's language. */
    private suspend fun say(id: String, hindi: String) {
        val (text, spokenIn) = inUserLanguage(hindi)
        send(Reply(id, text, spokenIn))
    }

    /** [hindi] in the user's language, and the language it ended up in (Hindi when it could not be translated). */
    private suspend fun inUserLanguage(hindi: String, to: String = language): Pair<String, String> {
        if (to == HINDI || hindi.isBlank() || translator == null) return hindi to HINDI
        val out = translator.translate(hindi, HINDI, to)
        return if (out == hindi) hindi to HINDI else out to to
    }

    /**
     * Follows the language of what the user said. A word or two ("ok", "haan", a name) is too little to tell,
     * so it keeps the language Maya is already speaking.
     */
    private fun updateLanguage(transcript: String, detected: String?) {
        if (detected.isNullOrBlank() || transcript.trim().split(Regex("\\s+")).size < MIN_WORDS_FOR_LANGUAGE) return
        val next = SarvamLanguages.forTts(detected)
        if (next != language) log.info("session {} language {} -> {}", sessionId, language, next)
        language = next
    }
}

suspend fun DefaultWebSocketServerSession.send(message: ServerMessage) {
    outgoing.send(Frame.Text(encodeServer(message)))
}
