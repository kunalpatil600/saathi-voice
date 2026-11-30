package com.saathi.app.voice

import com.saathi.app.auth.AccessTokenProvider
import com.saathi.app.auth.AccessTokenResult
import com.saathi.protocol.ActionRequest
import com.saathi.protocol.ActionResult
import com.saathi.protocol.ActionStatus
import com.saathi.protocol.AudioCodec
import com.saathi.protocol.AudioFrame
import com.saathi.protocol.Cancel
import com.saathi.protocol.StopTask
import com.saathi.protocol.ForgetMemory
import com.saathi.protocol.Reauth
import com.saathi.app.auth.JwtExpiry
import com.saathi.protocol.TaskOutcome
import com.saathi.protocol.MayaState
import com.saathi.protocol.ClientMessage
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.Hello
import com.saathi.protocol.Reply
import com.saathi.protocol.ScreenState
import com.saathi.protocol.ServerError
import com.saathi.protocol.Transcript
import com.saathi.protocol.UtteranceEnd
import com.saathi.protocol.UtteranceStart
import com.saathi.protocol.UtteranceTrigger
import com.saathi.protocol.decodeServer
import com.saathi.protocol.encodeClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.TimeUnit

/** What the backend told us, or why the connection is gone. */
sealed interface LinkEvent {
    data class Heard(val utteranceId: String, val text: String, val language: String?) : LinkEvent
    /** Maya's answer to the utterance. */
    data class Replied(val utteranceId: String, val text: String) : LinkEvent
    /** Something for the phone to do; [taskId] is set when it is one step of a running task. */
    data class Act(val requestId: String, val action: DeviceAction, val taskId: String? = null) : LinkEvent
    /** Maya started a multi-step task; show Stop until [TaskEnded]. */
    data class TaskStarted(val taskId: String, val title: String) : LinkEvent
    data class TaskEnded(val taskId: String, val outcome: TaskOutcome) : LinkEvent
    /** The task asks the user something; listen for the answer without the wake word. */
    data class Question(val taskId: String, val text: String) : LinkEvent
    /** Maya's state on the backend (doing, thinking, asking…): colours the edge glow during a task. */
    data class State(val state: MayaState) : LinkEvent
    /** A `ServerError`; [code] is one of `SessionErrorCodes`. */
    data class Failed(val utteranceId: String?, val code: String) : LinkEvent
    data class Disconnected(val reason: LinkProblem) : LinkEvent
    /** Maya starts speaking line [sayId]; its audio (PCM16 at [sampleRateHz]) follows in [SayAudio]. */
    data class SayStart(val sayId: String, val sampleRateHz: Int, val text: String = "") : LinkEvent
    class SayAudio(val sayId: String, val pcm16: ByteArray) : LinkEvent
    /** All audio of [sayId] has arrived (or there is none: the backend has no voice). */
    data class SayDone(val sayId: String) : LinkEvent
}

enum class LinkProblem { NO_INTERNET, SIGNED_OUT, SERVER }

/** The voice connection to the backend; [MayaSocket] in the app, a fake in tests. */
interface VoiceLink {
    var onEvent: (LinkEvent) -> Unit
    /** Opens the connection ahead of time, so the first utterance doesn't wait for it. */
    fun connect()
    fun startUtterance(utteranceId: String, trigger: UtteranceTrigger)
    fun sendAudio(utteranceId: String, pcm16: ByteArray)
    fun endUtterance(utteranceId: String)
    fun actionResult(requestId: String, status: ActionStatus, code: String = "", screen: ScreenState? = null, text: String? = null)
    fun cancel()
    /** The user pressed Stop (or said "ruko") during task [taskId]. */
    fun stopTask(taskId: String)
    /** Signed out: the backend forgets this user's recent requests. */
    fun forgetMemory() = Unit
    /**
     * Asks Maya to say [text] (written in [textLanguage]) aloud as line [sayId], in the language the user speaks
     * (a line the phone shows itself); answered by [LinkEvent.SayDone].
     */
    fun sayThis(sayId: String, text: String, textLanguage: String = "hi-IN") = Unit
    fun close()
}

/**
 * `/v1/session` WebSocket with the access token in the upgrade request. Messages sent before the
 * socket exists are queued and flushed in order once it is created (OkHttp then queues until the
 * handshake completes), so recording never waits for the network. The connection opens lazily and
 * reopens on the next send after a drop.
 */
class MayaSocket(
    http: OkHttpClient,
    baseUrl: String,
    private val tokens: AccessTokenProvider,
    private val scope: CoroutineScope,
    private val hello: () -> Hello,
) : VoiceLink {

    override var onEvent: (LinkEvent) -> Unit = {}

    // No read/call timeout on a long-lived socket; pings detect dead connections instead.
    private val client = http.newBuilder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()
    private val url = "${baseUrl.trimEnd('/')}/v1/session"

    private val lock = Any()
    private var socket: WebSocket? = null
    private var connecting: Job? = null
    /** Renews the open session's token before it runs out (the server closes the socket at its expiry). */
    private var renewing: Job? = null
    /** Bumped for every new socket and on close(); callbacks from older sockets are ignored. */
    private var generation = 0
    private val pending = ArrayList<Any>() // String (JSON) or ByteString (audio)

    override fun connect() {
        synchronized(lock) {
            if (socket != null || connecting?.isActive == true) return
            val gen = generation
            connecting = scope.launch { open(gen) }
        }
    }

    private suspend fun open(gen: Int) {
        val token = when (val result = tokens.accessToken(rejected = null)) {
            is AccessTokenResult.Valid -> result.token
            AccessTokenResult.SignedOut -> return dropped(gen, LinkProblem.SIGNED_OUT)
            AccessTokenResult.NoInternet -> return dropped(gen, LinkProblem.NO_INTERNET)
            AccessTokenResult.ServerProblem -> return dropped(gen, LinkProblem.SERVER)
        }
        val request = Request.Builder().url(url).header("Authorization", "Bearer $token").build()
        synchronized(lock) {
            if (gen != generation) return // closed meanwhile
            val socketGen = ++generation
            val ws = client.newWebSocket(request, Listener(socketGen, token))
            ws.send(encodeClient(hello()))
            for (item in pending) if (item is String) ws.send(item) else ws.send(item as ByteString)
            pending.clear()
            socket = ws
            renewing?.cancel()
            renewing = scope.launch { keepRenewed(socketGen, token) }
        }
    }

    /**
     * A minute before [token] expires, gets a fresh one (the provider refreshes it then) and hands it to the open
     * session, so a task in progress isn't cut off when the first token runs out. Stops with its socket.
     */
    private suspend fun keepRenewed(gen: Int, first: String) {
        var token = first
        while (true) {
            val expires = JwtExpiry.of(token) ?: return
            val wait = (expires - System.currentTimeMillis() / 1000 - RENEW_BEFORE_SECONDS) * 1000
            delay(wait.coerceAtLeast(MIN_RENEW_GAP_MS))
            if (gen != generation) return
            val fresh = (tokens.accessToken(rejected = null) as? AccessTokenResult.Valid)?.token
            if (fresh == null || fresh == token) continue // no internet now, or not renewed yet: try again shortly
            synchronized(lock) {
                if (gen != generation) return
                socket?.send(encodeClient(Reauth(fresh)))
            }
            token = fresh
        }
    }

    override fun startUtterance(utteranceId: String, trigger: UtteranceTrigger) =
        sendJson(UtteranceStart(utteranceId, AudioCodec.PCM16, VoiceAudio.SAMPLE_RATE_HZ, trigger))

    override fun sendAudio(utteranceId: String, pcm16: ByteArray) =
        enqueue(AudioFrame(AudioFrame.Kind.MIC, utteranceId, pcm16).encode().toByteString())

    override fun endUtterance(utteranceId: String) = sendJson(UtteranceEnd(utteranceId))

    override fun actionResult(requestId: String, status: ActionStatus, code: String, screen: ScreenState?, text: String?) =
        sendJson(ActionResult(requestId, status, code, screen, text))

    override fun cancel() = sendJson(Cancel)

    override fun stopTask(taskId: String) = sendJson(StopTask(taskId))

    override fun forgetMemory() = sendJson(ForgetMemory)

    override fun sayThis(sayId: String, text: String, textLanguage: String) =
        sendJson(com.saathi.protocol.SayThis(sayId, text, textLanguage = textLanguage))

    override fun close() {
        synchronized(lock) {
            generation++
            renewing?.cancel()
            renewing = null
            connecting?.cancel()
            connecting = null
            socket?.close(1000, "bye")
            socket = null
            pending.clear()
        }
    }

    private fun sendJson(message: ClientMessage) = enqueue(encodeClient(message))

    private fun enqueue(item: Any) {
        synchronized(lock) {
            val ws = socket
            when {
                ws != null -> if (item is String) ws.send(item) else ws.send(item as ByteString)
                pending.size < MAX_PENDING -> {
                    pending += item
                    connect()
                }
                else -> Unit // ~30 s of audio already waiting: the backend would reject it anyway
            }
        }
    }

    private fun dropped(gen: Int, reason: LinkProblem) {
        synchronized(lock) {
            if (gen != generation) return
            socket = null
            pending.clear()
            renewing?.cancel()
            renewing = null
        }
        onEvent(LinkEvent.Disconnected(reason))
    }

    private inner class Listener(private val gen: Int, private val token: String) : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (gen != generation) return
            when (val message = runCatching { decodeServer(text) }.getOrNull()) {
                is Transcript -> onEvent(LinkEvent.Heard(message.utteranceId, message.text, message.language))
                is Reply -> onEvent(LinkEvent.Replied(message.utteranceId, message.text))
                is ActionRequest -> onEvent(LinkEvent.Act(message.requestId, message.action, message.taskId))
                is com.saathi.protocol.TaskStarted -> onEvent(LinkEvent.TaskStarted(message.taskId, message.title))
                is com.saathi.protocol.TaskEnded -> onEvent(LinkEvent.TaskEnded(message.taskId, message.outcome))
                is com.saathi.protocol.TaskQuestion -> onEvent(LinkEvent.Question(message.taskId, message.text))
                is com.saathi.protocol.StateChanged -> onEvent(LinkEvent.State(message.state))
                is ServerError -> onEvent(LinkEvent.Failed(message.utteranceId, message.code))
                is com.saathi.protocol.Say -> onEvent(LinkEvent.SayStart(message.sayId, message.sampleRateHz, message.text))
                is com.saathi.protocol.SayEnd -> onEvent(LinkEvent.SayDone(message.sayId))
                else -> Unit // hello.ack and state changes: the app drives its own state for now
            }
        }

        /** Maya's voice: binary frames of kind TTS. */
        override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) {
            if (gen != generation) return
            val frame = runCatching { AudioFrame.decode(bytes.toByteArray()) }.getOrNull() ?: return
            if (frame.kind == AudioFrame.Kind.TTS) onEvent(LinkEvent.SayAudio(frame.streamId, frame.payload))
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            dropped(gen, LinkProblem.SERVER)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (response?.code == 401) {
                // Token refused (expired early, server secret rotated): refresh now so the next try works.
                scope.launch { tokens.accessToken(rejected = token) }
            }
            dropped(gen, if (response == null) LinkProblem.NO_INTERNET else LinkProblem.SERVER)
        }
    }

    private companion object {
        const val MAX_PENDING = 320 // 32 s of 100 ms audio frames
        /** Renew this long before expiry: inside the token provider's own refresh margin (2 minutes). */
        const val RENEW_BEFORE_SECONDS = 60L
        /** Never retry faster than this (no internet at renewal time). */
        const val MIN_RENEW_GAP_MS = 15_000L
    }
}
