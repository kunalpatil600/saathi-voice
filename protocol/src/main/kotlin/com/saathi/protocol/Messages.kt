package com.saathi.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Wire protocol between the Saathi app and the backend over one WebSocket (`/v1/session`).
 *
 * The upgrade request must carry `Authorization: Bearer <access token>`; without a valid one the
 * server answers HTTP 401 and no WebSocket is opened.
 *
 * Text frames carry one JSON [ClientMessage] or [ServerMessage] (discriminator field `type`).
 * Binary frames carry audio and are encoded with [AudioFrame].
 *
 * Voice turn:
 * ```
 * app:  hello -> utterance.start -> binary MIC frames ... -> utterance.end
 * srv:  hello.ack, state(listening) ............ state(thinking) -> transcript, state(idle)
 *                                                               or error(code), state(oops)
 * ```
 *
 * Tasks (recipes and the Claude screen agent) run on the backend, one screen action at a time:
 * ```
 * srv:  task.started(taskId) -> action.request(taskId) ... reply(utteranceId = taskId) ... task.ended(taskId)
 * app:                          action.result ...                       (Stop button) -> task.stop(taskId)
 * ```
 *
 * Maya's voice: every line she shows (reply, task line, question, error) is also spoken when the backend has a voice:
 * ```
 * srv:  say(sayId) -> binary TTS frames (PCM16) ... -> say.end(sayId)
 * app:  say.this(sayId, text) for a line the phone shows itself (confirm card) -> the same answer
 * ```
 *
 * Bump [PROTOCOL_VERSION] on any breaking change; the server rejects a `hello` with another version.
 */
const val PROTOCOL_VERSION: Int = 4

/** The agent's name, as spoken and shown. The app itself is called Saathi. */
const val AGENT_NAME: String = "Maya"

/**
 * Maya's visible state. Drives the Saathi orb (colour + shape) and the state word under it.
 * Mirrors the seven states of the Saathi design system.
 */
@Serializable
enum class MayaState {
    @SerialName("idle") IDLE,
    @SerialName("listening") LISTENING,
    @SerialName("thinking") THINKING,
    @SerialName("doing") DOING,
    @SerialName("asking") ASKING,
    @SerialName("done") DONE,
    @SerialName("oops") OOPS,
}

@Serializable
enum class AudioCodec {
    /** 16-bit little-endian mono PCM. */
    @SerialName("pcm16") PCM16,
    @SerialName("wav") WAV,
}

/** How an utterance was started. */
@Serializable
enum class UtteranceTrigger {
    @SerialName("talk_button") TALK_BUTTON,
    @SerialName("wake_word") WAKE_WORD,
    /** Started by the phone itself to hear an answer, e.g. "हाँ" to a confirm card. */
    @SerialName("follow_up") FOLLOW_UP,
}

// App -> backend

@Serializable
sealed interface ClientMessage

/** First message on every connection. */
@Serializable
@SerialName("hello")
data class Hello(
    val protocolVersion: Int,
    val deviceId: String,
    val appVersion: String,
    val androidSdk: Int,
    /** BCP-47 tag of the user's chosen language, e.g. `hi-IN`; null before onboarding picks one. */
    val language: String? = null,
) : ClientMessage

/** Starts a spoken utterance. Its audio follows as binary [AudioFrame]s with the same id. */
@Serializable
@SerialName("utterance.start")
data class UtteranceStart(
    val utteranceId: String,
    val codec: AudioCodec,
    val sampleRateHz: Int,
    val trigger: UtteranceTrigger,
) : ClientMessage

/** The device's voice-activity detector decided the user stopped speaking. */
@Serializable
@SerialName("utterance.end")
data class UtteranceEnd(val utteranceId: String) : ClientMessage

/** Typed input (fallback when voice is not possible). */
@Serializable
@SerialName("user.text")
data class UserText(val text: String) : ClientMessage

/** Result of an [ActionRequest] executed on the phone. */
@Serializable
@SerialName("action.result")
data class ActionResult(
    val requestId: String,
    val status: ActionStatus,
    /** An [ActionErrorCodes] value when not OK. */
    val message: String = "",
    /** The screen after a screen action (or for [ReadScreen]). */
    val screen: ScreenState? = null,
    /** All the text of the page, for [ReadPage]. */
    val text: String? = null,
) : ClientMessage

/** Abandon the utterance in progress (the user pressed the button again, or the app went quiet). */
@Serializable
@SerialName("cancel")
data object Cancel : ClientMessage

/** The user signed out: forget the short-term memory of this user's recent requests. */
@Serializable
@SerialName("memory.forget")
data object ForgetMemory : ClientMessage

/**
 * The phone asks Maya to say [text] aloud (a line the phone itself shows, e.g. the confirm card's question), so
 * every line is in the same voice. [text] is written in [textLanguage]; Maya says it in [language] (blank: the
 * language the user is speaking), translated when they differ. The backend answers with [Say] + audio + [SayEnd]
 * using [sayId] ([Say.text] is the line as spoken, for the phone to show), or with [SayEnd] alone when it has no
 * voice, so the phone always learns when the line is over.
 */
@Serializable
@SerialName("say.this")
data class SayThis(
    val sayId: String,
    val text: String,
    val language: String = "",
    val textLanguage: String = "hi-IN",
) : ClientMessage

/** The user pressed Stop while task [taskId] was running. The phone also refuses its further actions. */
@Serializable
@SerialName("task.stop")
data class StopTask(val taskId: String) : ClientMessage

/**
 * A fresh access token for the open session, sent shortly before the one the socket was opened with runs out.
 * The session then lives until the new token's expiry, so a task in progress is not cut off. Without it the
 * server closes the socket at expiry with [SessionCloseCodes.TOKEN_EXPIRED].
 */
@Serializable
@SerialName("auth.refresh")
data class Reauth(val accessToken: String) : ClientMessage

/** WebSocket close codes the server uses (4000–4999 are for applications). */
object SessionCloseCodes {
    /** The session's access token expired (and no fresh one came): reconnect with a new token. */
    const val TOKEN_EXPIRED: Short = 4001
}

// Backend -> app

@Serializable
sealed interface ServerMessage

@Serializable
@SerialName("hello.ack")
data class HelloAck(
    val sessionId: String,
    val agentName: String = AGENT_NAME,
) : ServerMessage

/** Maya changed state. [word] is the state word in the user's language, e.g. "सुन रही हूँ…". */
@Serializable
@SerialName("state")
data class StateChanged(val state: MayaState, val word: String) : ServerMessage

/** What Maya heard (shown as the live caption). */
@Serializable
@SerialName("transcript")
data class Transcript(
    val utteranceId: String,
    val text: String,
    val language: String? = null,
) : ServerMessage

/**
 * Maya's answer to an utterance, as text shown on screen ([Say] carries it as speech).
 * Comes after the [Transcript]; an [ActionRequest] may follow.
 */
@Serializable
@SerialName("reply")
data class Reply(
    val utteranceId: String,
    val text: String,
    val language: String,
) : ServerMessage

/**
 * Maya speaks [text]. The audio follows as binary [AudioFrame]s with id [sayId], then [SayEnd]. A line the user
 * must answer (a task question) is spoken before its message arrives, so the phone listens only after it.
 */
@Serializable
@SerialName("say")
data class Say(
    val sayId: String,
    val text: String,
    val language: String,
    val codec: AudioCodec,
    val sampleRateHz: Int,
) : ServerMessage

/** All audio for [sayId] has been sent. */
@Serializable
@SerialName("say.end")
data class SayEnd(val sayId: String) : ServerMessage

/** Ask the phone to do something. [taskId] is set when the action is one step of a running task. */
@Serializable
@SerialName("action.request")
data class ActionRequest(val requestId: String, val action: DeviceAction, val taskId: String? = null) : ServerMessage

/**
 * Maya started a multi-step task (e.g. "send this WhatsApp message"). The phone shows a Stop button
 * until [TaskEnded]. Maya's lines during the task come as [Reply] with `utteranceId = taskId`.
 */
@Serializable
@SerialName("task.started")
data class TaskStarted(val taskId: String, val title: String) : ServerMessage

/**
 * The running task asks the user something ("कौन से Ramesh?"). The phone shows [text] and listens
 * for the answer without the wake word; the answer comes back as an ordinary utterance.
 */
@Serializable
@SerialName("task.question")
data class TaskQuestion(val taskId: String, val text: String) : ServerMessage

@Serializable
@SerialName("task.ended")
data class TaskEnded(val taskId: String, val outcome: TaskOutcome) : ServerMessage

@Serializable
enum class TaskOutcome {
    @SerialName("done") DONE,
    /** The user said no to a confirm card: nothing risky was done. */
    @SerialName("declined") DECLINED,
    @SerialName("failed") FAILED,
    /** The user pressed Stop or said "ruko". */
    @SerialName("stopped") STOPPED,
}

/**
 * Something went wrong. [code] is one of [SessionErrorCodes]; the app maps it to a message in the
 * user's language. [spokenText] is a Hindi fallback Maya can say (no error codes in it).
 */
@Serializable
@SerialName("error")
data class ServerError(
    val code: String,
    val spokenText: String,
    /** The utterance this error belongs to, when there is one. */
    val utteranceId: String? = null,
) : ServerMessage

object SessionErrorCodes {
    /** The app is too old for this server. */
    const val PROTOCOL_VERSION = "protocol_version"
    /** Audio format the server does not accept (codec or sample rate). */
    const val BAD_AUDIO = "bad_audio"
    /** The utterance was longer than [VoiceLimits.MAX_UTTERANCE_SECONDS]. */
    const val AUDIO_TOO_LONG = "audio_too_long"
    /** Nothing intelligible was said (too short, silence, or an empty transcript). */
    const val NO_SPEECH = "no_speech"
    /** Speech-to-text is down, overloaded or misconfigured. Try again later. */
    const val STT_UNAVAILABLE = "stt_unavailable"
    /** Speech-to-text failed for this one utterance. Try again. */
    const val STT_FAILED = "stt_failed"
    /** Too many utterances in a short time (a TV or a loop triggering the wake word): wait a moment. */
    const val RATE_LIMITED = "rate_limited"
    /** The same account connected again (another phone, or this one anew): this connection is closed. */
    const val SESSION_REPLACED = "session_replaced"
}

/** Audio limits both sides enforce. */
object VoiceLimits {
    /** Microphone audio is 16 kHz mono PCM16, the rate Sarvam STT works best with. */
    const val SAMPLE_RATE_HZ = 16_000
    /** Sarvam's synchronous STT is meant for clips under 30 s; the app stops recording well before. */
    const val MAX_UTTERANCE_SECONDS = 30
    const val MAX_UTTERANCE_BYTES = SAMPLE_RATE_HZ * 2 * MAX_UTTERANCE_SECONDS
}

// Device actions (screen actions are in Screen.kt)

@Serializable
sealed interface DeviceAction

/**
 * Open an installed app. [appKey] is a [KnownApps] key when the app was recognised; otherwise the
 * phone matches [appName] (as spoken) against installed app labels.
 */
@Serializable
@SerialName("open_app")
data class OpenApp(
    val appName: String,
    val packageName: String? = null,
    val appKey: String? = null,
) : DeviceAction

/** Open the dialer with this contact's number filled in (the user presses the green button). */
@Serializable
@SerialName("call_contact")
data class CallContact(val contactName: String) : DeviceAction

/** Start navigation to a place in the maps app. */
@Serializable
@SerialName("navigate")
data class Navigate(val destination: String) : DeviceAction

/** Search YouTube (videos, songs, bhajans). */
@Serializable
@SerialName("youtube_search")
data class YouTubeSearch(val query: String) : DeviceAction

/**
 * Open the contact's WhatsApp chat with [text] typed in. On its own this never sends; the
 * WhatsApp-send recipe then taps Send, which needs the user's yes on the phone.
 */
@Serializable
@SerialName("whatsapp_message")
data class WhatsAppMessage(val contactName: String, val text: String) : DeviceAction

/**
 * Open a web page in the browser. [url] must be http(s) (see [WebLinks.normalize]); the phone refuses others.
 * The phone also applies [UrlPolicy]: a site the user didn't name is opened only after their yes, without its
 * query string.
 */
@Serializable
@SerialName("open_url")
data class OpenUrl(val url: String) : DeviceAction

/**
 * Media and volume without touching the screen (works for whatever is playing: YouTube, music apps).
 * The phone sends the media key or changes the music volume.
 */
@Serializable
@SerialName("media")
data class MediaControl(val control: MediaCommand) : DeviceAction

@Serializable
enum class MediaCommand {
    @SerialName("play_pause") PLAY_PAUSE,
    @SerialName("play") PLAY,
    @SerialName("pause") PAUSE,
    @SerialName("next") NEXT,
    @SerialName("previous") PREVIOUS,
    @SerialName("forward") FORWARD,
    @SerialName("rewind") REWIND,
    @SerialName("volume_up") VOLUME_UP,
    @SerialName("volume_down") VOLUME_DOWN,
}

/** Machine-readable reasons in [ActionResult.message] when an action fails. */
object ActionErrorCodes {
    const val APP_NOT_FOUND = "app_not_found"
    const val CONTACT_NOT_FOUND = "contact_not_found"
    const val NO_CONTACTS_PERMISSION = "no_contacts_permission"
    const val FAILED = "failed"
    /** Maya's screen access (the accessibility service) is not turned on. */
    const val NO_SCREEN_ACCESS = "no_screen_access"
    /** The app in front is a money app: only opening it is allowed. */
    const val PROTECTED_APP = "protected_app"
    /** The field is a password/PIN/OTP field: Maya never types there. */
    const val SENSITIVE_FIELD = "sensitive_field"
    /** The button sends/calls/deletes/pays: the user must confirm on the phone first. */
    const val NEEDS_CONFIRMATION = "needs_confirmation"
    /** The screen changed since the observation the action refers to: read it again. */
    const val STALE_SCREEN = "stale_screen"
    /** No such element, or it could not be found on screen any more. */
    const val ELEMENT_NOT_FOUND = "element_not_found"
    /** The user said no (or didn't answer) to the confirm card. */
    const val USER_DECLINED = "user_declined"
    /** The task was stopped on the phone; the action was not run. */
    const val TASK_STOPPED = "task_stopped"
    /**
     * A screen action (tap, type, read, point) sent outside a running task: refused, because only a task shows
     * the Stop button while Maya works the screen.
     */
    const val NO_TASK = "no_task"
    /** [OpenUrl] to an address Maya may never open (an IP address, a redirect link): see [UrlPolicy]. */
    const val URL_NOT_ALLOWED = "url_not_allowed"
}

@Serializable
enum class ActionStatus {
    @SerialName("ok") OK,
    @SerialName("error") ERROR,
    @SerialName("refused") REFUSED,
    @SerialName("cancelled") CANCELLED,
}
