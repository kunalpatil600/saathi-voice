package com.saathi.backend.task

import com.saathi.protocol.ActionErrorCodes
import com.saathi.protocol.ActionResult
import com.saathi.protocol.ActionStatus
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.MayaState
import com.saathi.protocol.ReadScreen
import com.saathi.protocol.RiskyActions
import com.saathi.protocol.ScreenElement
import com.saathi.protocol.ScreenState
import com.saathi.protocol.ScrollDirection
import com.saathi.protocol.ScrollScreen
import com.saathi.protocol.OpenApp
import com.saathi.protocol.TapElement
import com.saathi.protocol.TaskOutcome
import com.saathi.protocol.TypeText
import com.saathi.protocol.WhatsAppMessage
import com.saathi.protocol.YouTubeSearch
import com.saathi.protocol.normalizeSpeech
import kotlinx.coroutines.delay

/** What a running task can do: one action on the phone at a time, and say a line to the user. */
interface TaskScope {
    /** Sends [action] to the phone and waits for its result (an error result on timeout). */
    suspend fun act(action: DeviceAction): ActionResult

    /** The language the user speaks, e.g. `mr-IN`: what the screen agent writes its lines in. */
    val userLanguage: String get() = "hi-IN"

    /**
     * Shows and speaks one of Maya's lines while the task runs. A line written in Hindi (a recipe's) is put into
     * the user's language; one already written in it ([inUserLanguage], the screen agent's) is shown as it is.
     */
    suspend fun say(text: String, inUserLanguage: Boolean = false)

    /** Asks the user and waits for the spoken answer; null when there is none in time. Languages as in [say]. */
    suspend fun ask(question: String, inUserLanguage: Boolean = false): String? = null

    /** Maya's visible state while the task runs (drives the edge glow): doing, thinking… */
    suspend fun show(state: MayaState) = Unit

    /**
     * What the user said while the task ran ("ruko, dusra wala kholo", "aur awaaz bhi badhao"), oldest first,
     * each line handed out once. Only a screen-agent task gets these; others hear "busy".
     */
    fun userSaid(): List<String> = emptyList()
}

/**
 * A fixed, tested way to do one everyday job on the phone, without a model: fast, free and
 * predictable. Recipes use the same screen actions and the same phone-side safety rules as the
 * Claude screen agent will, so a send still needs the user's yes on the phone.
 */
interface Recipe {
    /** Short Hindi title shown next to the Stop button. */
    val title: String
    /** Short name for logs. */
    val name: String
    suspend fun run(task: TaskScope): TaskOutcome
}

object Recipes {
    /** The recipe that finishes [action], when there is one; otherwise the action is sent on its own. */
    fun forAction(action: DeviceAction): Recipe? = when (action) {
        is WhatsAppMessage -> if (action.text.isNotBlank()) WhatsAppSend(action) else null
        is YouTubeSearch -> YouTubePlay(action)
        else -> null
    }
}

/** Opens the chat with the text typed in (intent), finds Send, and taps it after the user's yes. */
class WhatsAppSend(
    private val message: WhatsAppMessage,
    private val appOpenMs: Long = APP_OPEN_MS,
) : Recipe {
    override val title = "${message.contactName} को व्हाट्सऐप संदेश"
    override val name = "whatsapp_send"

    override suspend fun run(task: TaskScope): TaskOutcome {
        // A failed intent (no such contact, WhatsApp missing) is already shown on the phone.
        if (task.act(message).status != ActionStatus.OK) return TaskOutcome.FAILED
        delay(appOpenMs) // the chat is still opening; an early read sees the previous screen
        repeat(ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_MS)
            when (val found = task.waitFor(::sendButton)) {
                Found.NoScreenAccess -> return task.end(TaskOutcome.FAILED, PRESS_IT_YOURSELF)
                Found.Missing -> return task.end(TaskOutcome.FAILED, NO_SEND_BUTTON)
                Found.Stopped -> return TaskOutcome.STOPPED
                is Found.At -> {
                    // Send is a risky button: the phone asks the user and taps only after their yes.
                    val tap = task.act(TapElement(found.screen.observationId, found.index))
                    when {
                        tap.status == ActionStatus.OK -> return task.end(TaskOutcome.DONE, "संदेश भेज दिया।")
                        tap.message == ActionErrorCodes.USER_DECLINED ->
                            return task.end(TaskOutcome.DECLINED, "ठीक है, नहीं भेजा। संदेश लिखा हुआ है।")
                        tap.status == ActionStatus.CANCELLED -> return TaskOutcome.STOPPED
                        tap.message == ActionErrorCodes.STALE_SCREEN -> Unit // the screen moved: look again
                        else -> return task.end(TaskOutcome.FAILED, PRESS_IT_YOURSELF)
                    }
                }
            }
        }
        return task.end(TaskOutcome.FAILED, PRESS_IT_YOURSELF)
    }

    companion object {
        val PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")
        private val SEND_LABELS = setOf("send", "भेजें", "भेजे", "भेजिए")
        private const val PRESS_IT_YOURSELF = "संदेश लिख दिया है। भेजने के लिए हरा बटन आप दबा दीजिए।"
        private const val NO_SEND_BUTTON = "भेजने का बटन नहीं मिला। संदेश देखकर हरा बटन आप दबा दीजिए।"

        /** The chat's Send button (it only appears once text is typed; before that it is the mic). */
        fun sendButton(screen: ScreenState): Int? {
            if (screen.packageName !in PACKAGES) return null
            return screen.elements.firstOrNull { it.clickable && it.enabled && normalizeSpeech(it.label) in SEND_LABELS }?.index
        }
    }
}

/** Opens YouTube search results (intent) and plays the first video that is not an ad. */
class YouTubePlay(
    private val search: YouTubeSearch,
    private val appOpenMs: Long = APP_OPEN_MS,
) : Recipe {
    override val title = "यूट्यूब पर \"${search.query}\""
    override val name = "youtube_play"

    override suspend fun run(task: TaskScope): TaskOutcome {
        if (task.act(search).status != ActionStatus.OK) return TaskOutcome.FAILED
        // YouTube may still show the last search's results: wait, and pick only from results whose
        // search box shows this query. If YouTube never shows it, fall back to any results.
        delay(appOpenMs)
        repeat(ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_MS)
            val forThisQuery = task.waitFor({ firstVideo(it, search.query) })
            val found = if (forThisQuery == Found.Missing) task.waitFor(::firstVideo, tries = 1) else forThisQuery
            when (found) {
                // The results are on screen either way; the user can pick one.
                Found.NoScreenAccess, Found.Missing -> return task.end(TaskOutcome.FAILED, PICK_ONE)
                Found.Stopped -> return TaskOutcome.STOPPED
                is Found.At -> {
                    val tap = task.act(TapElement(found.screen.observationId, found.index))
                    when {
                        tap.status == ActionStatus.OK -> return task.end(TaskOutcome.DONE, "चला दिया।")
                        tap.status == ActionStatus.CANCELLED -> return TaskOutcome.STOPPED
                        tap.message == ActionErrorCodes.STALE_SCREEN -> Unit
                        else -> return task.end(TaskOutcome.FAILED, PICK_ONE)
                    }
                }
            }
        }
        return task.end(TaskOutcome.FAILED, PICK_ONE)
    }

    companion object {
        const val PACKAGE = "com.google.android.youtube"
        private const val PICK_ONE = "नतीजे खुल गए हैं। जो वीडियो चाहिए, उस पर दबाइए।"
        private val AD = listOf("sponsored", "ad", "ads", "विज्ञापन", "प्रायोजित", "shorts", "short")
        private val PLAY_VIDEO = listOf("play video", "वीडियो चलाएं", "वीडियो चलाएँ")
        private val DURATION = Regex("""\b\d+ (?:minute|second|hour|मिनट|सेकंड|घंट)|\b\d{1,2}:\d{2}\b""")

        /**
         * The first video card in search results. On the phone (YouTube 2026) a card reads, in order:
         * Button "<title>" (clickable), then "9 minutes, 42 seconds" (not clickable), "9:42", "Go to channel …",
         * "<channel>, 5.9 billion views…", "Action menu". So a card is a clickable element directly followed
         * by a duration line. The mini player from last time also shows a duration, but inside its own
         * label, so it doesn't match. Older layouts put "… - play video" in the card's own description.
         */
        fun firstVideo(screen: ScreenState, query: String? = null): Int? {
            if (screen.packageName != PACKAGE) return null
            if (query != null) {
                val wanted = normalizeSpeech(query)
                if (screen.elements.none { normalizeSpeech(it.label) == wanted }) return null // not this search's results yet
            }
            val elements = screen.elements
            for ((i, e) in elements.withIndex()) {
                if (!e.clickable || !e.enabled || e.editable) continue
                val label = e.label.lowercase()
                if (isAdOrRisky(label)) continue
                if (PLAY_VIDEO.any { it in label }) return e.index
                val next = elements.getOrNull(i + 1) ?: continue
                if (next.clickable || !DURATION.containsMatchIn(next.label.lowercase())) continue
                // The rest of this card, up to its "Action menu": an ad is marked somewhere in it.
                val card = elements.drop(i + 1).take(CARD_LINES).takeWhile { !it.label.lowercase().startsWith("action menu") }
                if (card.none { isAdOrRisky(it.label.lowercase()) }) return e.index
            }
            return null
        }

        private const val CARD_LINES = 8

        private fun isAdOrRisky(label: String): Boolean {
            val words = normalizeSpeech(label).split(' ').toSet()
            return AD.any { it in words } || RiskyActions.needsConfirmation(label)
        }
    }
}

/**
 * "Yahan 'main aa raha hoon' likho": types into the field on screen. Picks the only text field, else
 * the lowest one (message boxes sit at the bottom). Password/PIN/OTP fields are refused by the phone.
 */
class TypeHere(private val text: String) : Recipe {
    override val title = "लिख रही हूँ"
    override val name = "type_here"

    override suspend fun run(task: TaskScope): TaskOutcome {
        repeat(ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_MS)
            val read = task.act(ReadScreen)
            if (read.message == ActionErrorCodes.NO_SCREEN_ACCESS) return task.end(TaskOutcome.FAILED, NO_SCREEN)
            val screen = read.screen ?: return task.end(TaskOutcome.FAILED, NO_FIELD)
            val field = screen.elements.filter { it.editable && it.enabled }.maxByOrNull { it.y }
                ?: return task.end(TaskOutcome.FAILED, NO_FIELD)
            if (field.sensitive) return task.end(TaskOutcome.FAILED, SECRET)
            val typed = task.act(TypeText(screen.observationId, field.index, text))
            when {
                typed.status == ActionStatus.OK -> return task.end(TaskOutcome.DONE, "लिख दिया। भेजना हो तो \"भेज दो\" बोलिए।")
                typed.status == ActionStatus.CANCELLED -> return TaskOutcome.STOPPED
                typed.message == ActionErrorCodes.SENSITIVE_FIELD -> return task.end(TaskOutcome.FAILED, SECRET)
                typed.message == ActionErrorCodes.STALE_SCREEN -> Unit
                else -> return task.end(TaskOutcome.FAILED, "लिख नहीं पाई। एक बार लिखने की जगह पर दबाइए, फिर बोलिए।")
            }
        }
        return task.end(TaskOutcome.FAILED, "लिख नहीं पाई। एक बार लिखने की जगह पर दबाइए, फिर बोलिए।")
    }

    private companion object {
        const val NO_FIELD = "इस स्क्रीन पर लिखने की जगह नहीं मिली।"
        const val NO_SCREEN = "लिखने के लिए मुझे स्क्रीन की अनुमति चाहिए।"
        const val SECRET = "ये पासवर्ड, पिन या OTP की जगह है। यहाँ आप खुद लिखिए।"
    }
}

/** "Bhej do": taps the Send button of whatever app is open. The phone asks the user first. */
class SendHere : Recipe {
    override val title = "भेज रही हूँ"
    override val name = "send_here"

    override suspend fun run(task: TaskScope): TaskOutcome {
        repeat(ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_MS)
            val read = task.act(ReadScreen)
            if (read.message == ActionErrorCodes.NO_SCREEN_ACCESS) return task.end(TaskOutcome.FAILED, "भेजने के लिए हरा बटन आप दबा दीजिए।")
            val screen = read.screen ?: return task.end(TaskOutcome.FAILED, NO_SEND)
            val send = screen.elements.lastOrNull { it.clickable && it.enabled && normalizeSpeech(it.label) in SEND_LABELS }
                ?: return task.end(TaskOutcome.FAILED, NO_SEND)
            val tap = task.act(TapElement(screen.observationId, send.index))
            when {
                tap.status == ActionStatus.OK -> return task.end(TaskOutcome.DONE, "भेज दिया।")
                tap.message == ActionErrorCodes.USER_DECLINED -> return task.end(TaskOutcome.DECLINED, "ठीक है, नहीं भेजा।")
                tap.status == ActionStatus.CANCELLED -> return TaskOutcome.STOPPED
                tap.message == ActionErrorCodes.STALE_SCREEN -> Unit
                else -> return task.end(TaskOutcome.FAILED, NO_SEND)
            }
        }
        return task.end(TaskOutcome.FAILED, NO_SEND)
    }

    private companion object {
        val SEND_LABELS = setOf("send", "send message", "भेजें", "भेजे", "भेजिए", "भेजो", "sms भेजें")
        const val NO_SEND = "भेजने का बटन नहीं मिला।"
    }
}

/**
 * "Scroll karte raho", "reels lagatar scroll karo": scrolls the feed on screen every [everyMs] until the user says
 * "ruko" or presses Stop. No model is involved, so it costs nothing however long it runs; a model would stop after
 * one scroll ("done") or spend a call on every one. Opens [openApp] first when the user named an app.
 */
class KeepScrolling(
    private val openApp: OpenApp? = null,
    private val everyMs: Long = EVERY_MS,
    private val maxScrolls: Int = MAX_SCROLLS,
    private val appOpenMs: Long = APP_OPEN_MS,
) : Recipe {
    override val title = "लगातार स्क्रॉल"
    override val name = "keep_scrolling"

    override suspend fun run(task: TaskScope): TaskOutcome {
        if (openApp != null) {
            if (task.act(openApp).status != ActionStatus.OK) return TaskOutcome.FAILED
            delay(appOpenMs)
        }
        var failedInARow = 0
        repeat(maxScrolls) { n ->
            if (n > 0) delay(everyMs)
            val scroll = task.act(ScrollScreen(ScrollDirection.DOWN))
            when {
                scroll.status == ActionStatus.OK -> failedInARow = 0
                scroll.status == ActionStatus.CANCELLED -> return TaskOutcome.STOPPED
                // Nothing to scroll here (or a money app): say so instead of trying forever.
                ++failedInARow >= MAX_FAILED -> return task.end(TaskOutcome.FAILED, CANT_SCROLL)
            }
        }
        return task.end(TaskOutcome.DONE, ENOUGH)
    }

    companion object {
        /** Time to watch each reel or read each part of the feed. */
        const val EVERY_MS = 8_000L
        /** About 30 minutes, then it stops on its own. */
        const val MAX_SCROLLS = 225
        private const val MAX_FAILED = 2
        private const val CANT_SCROLL = "यहाँ स्क्रॉल नहीं हो पा रहा, इसलिए रोक दिया।"
        private const val ENOUGH = "काफ़ी देर हो गई, इसलिए स्क्रॉल करना रोक दिया। फिर से चाहिए तो बोलिए।"
    }
}

/** Wait after an intent before the first read: the app is still opening (seen on a real phone). */
private const val APP_OPEN_MS = 1_200L
/** Tries when the screen moves under a tap (results still loading), and the pause between them. */
private const val ATTEMPTS = 3
private const val RETRY_MS = 600L

internal sealed interface Found {
    data class At(val screen: ScreenState, val index: Int) : Found
    /** Screen access (the accessibility service) is off. */
    data object NoScreenAccess : Found
    /** Looked for a while; not there. */
    data object Missing : Found
    data object Stopped : Found
}

/**
 * Reads the screen until [find] picks an element. Apps take a moment to open after an intent, so
 * it reads up to [tries] times, [gapMs] apart.
 */
internal suspend fun TaskScope.waitFor(
    find: (ScreenState) -> Int?,
    tries: Int = 8,
    gapMs: Long = 600,
): Found {
    repeat(tries) { attempt ->
        if (attempt > 0) delay(gapMs)
        val read = act(ReadScreen)
        when {
            read.status == ActionStatus.CANCELLED -> return Found.Stopped
            read.message == ActionErrorCodes.NO_SCREEN_ACCESS -> return Found.NoScreenAccess
            read.message == ActionErrorCodes.PROTECTED_APP -> return Found.Missing
        }
        val screen = read.screen ?: return@repeat
        find(screen)?.let { return Found.At(screen, it) }
    }
    return Found.Missing
}

private suspend fun TaskScope.end(outcome: TaskOutcome, line: String): TaskOutcome {
    say(line)
    return outcome
}
