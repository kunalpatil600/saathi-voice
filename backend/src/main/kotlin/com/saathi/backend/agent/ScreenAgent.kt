package com.saathi.backend.agent

import com.saathi.backend.memory.ShortMemory
import com.saathi.backend.task.Found
import com.saathi.backend.task.Recipe
import com.saathi.backend.task.YouTubePlay
import com.saathi.backend.task.waitFor
import com.saathi.backend.task.TaskScope
import com.saathi.protocol.ActionErrorCodes
import com.saathi.protocol.ActionResult
import com.saathi.protocol.ActionStatus
import com.saathi.protocol.CallContact
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.KnownApps
import com.saathi.protocol.MayaState
import com.saathi.protocol.MediaCommand
import com.saathi.protocol.MediaControl
import com.saathi.protocol.Navigate
import com.saathi.protocol.OpenApp
import com.saathi.protocol.OpenUrl
import com.saathi.protocol.PointAt
import com.saathi.protocol.PressKey
import com.saathi.protocol.ReadPage
import com.saathi.protocol.ReadScreen
import com.saathi.protocol.ScreenState
import com.saathi.protocol.ScrollDirection
import com.saathi.protocol.ScrollScreen
import com.saathi.protocol.SecretCodes
import com.saathi.protocol.SystemKey
import com.saathi.protocol.TapElement
import com.saathi.protocol.TaskOutcome
import com.saathi.protocol.TypeText
import com.saathi.protocol.UrlPolicy
import com.saathi.protocol.WebLinks
import com.saathi.protocol.WhatsAppMessage
import com.saathi.protocol.YouTubeSearch
import com.saathi.protocol.normalizeSpeech
import com.saathi.protocol.render
import com.saathi.protocol.untrustedText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.slf4j.LoggerFactory

/** What one tool call produced: text for the model, or [finished] when the task is over. */
private class Result(val text: String, val isError: Boolean = false, val finished: TaskOutcome? = null)

/** Makes a Claude screen task for anything the rules and recipes don't cover. */
class ScreenAgent(
    private val model: AgentModel,
    private val notes: AppNotes,
    /** Actions per task. Generous: a stuck task is stopped earlier by the no-progress check instead. */
    private val maxSteps: Int = 40,
    /** Wait after an intent before reading the screen (the app is still opening). */
    private val appOpenMs: Long = 1_200,
    /** Wait after opening a web page (pages load slower than apps open). */
    private val pageLoadMs: Long = 2_500,
    /** How long [show_user] waits for the user to press the button, and how often it looks. */
    private val waitForUserMs: Long = 40_000,
    private val pollMs: Long = 1_500,
    /**
     * Prompt tokens one task may spend in all its calls. Every step re-sends the whole history, so cost grows
     * with each step; a task that reaches this stops with [AgentPrompt.TOO_LONG] instead of going on.
     */
    private val maxTaskPromptTokens: Long = 150_000,
    /**
     * A conversation whose last call was bigger than this is not continued by a follow-up (a fresh one starts,
     * with the short memory), so a thread can't grow call after call.
     */
    private val maxThreadPromptTokens: Long = 40_000,
) {
    /**
     * A task for [request]. [recent] is what Maya did in the last minutes (so "isko" can be understood);
     * [thread] continues an earlier Claude conversation instead of starting a new one. After the run,
     * [AgentTask.thread] is the conversation to keep for the next follow-up (null when it must not be reused).
     */
    fun task(request: String, recent: String? = null, thread: ShortMemory.Thread? = null): AgentTask =
        AgentTask(request, recent, thread)

    inner class AgentTask internal constructor(
        private val request: String,
        private val recent: String?,
        private val previous: ShortMemory.Thread?,
    ) : Recipe {
        override val title = request.take(40).let { if (request.length > 40) "$it…" else it }
        override val name = if (previous != null) "agent_followup" else "agent"

        /** The conversation to keep for a follow-up, set when the task ends cleanly. */
        var thread: ShortMemory.Thread? = null
            private set

        private var screen: ScreenState? = null
        private val notedApps = previous?.notedApps ?: mutableSetOf()

        override suspend fun run(task: TaskScope): TaskOutcome {
            val conversation = previous?.conversation ?: model.conversation(AgentPrompt.SYSTEM, AgentPrompt.TOOLS)
            val before = conversation.usage.copy()
            var steps = 0
            var clean = false
            val progress = Progress()
            try {
                task.show(MayaState.THINKING)
                val first = task.act(ReadScreen)
                val start = buildString {
                    if (previous != null) {
                        append("New request from the user (it may refer to what you just did):\n")
                    } else {
                        recent?.let { append("What happened just before (oldest first):\n").append(untrustedText(it)).append("\n\n") }
                        append("User said:\n")
                    }
                    append("<user_request>").append(untrustedText(request)).append("</user_request>\n")
                    append(AgentPrompt.replyIn(task.userLanguage)).append("\n\n")
                    if (first.message == ActionErrorCodes.NO_SCREEN_ACCESS) {
                        append("Screen access is off: you cannot see or tap. Use only the direct tools, ask_user and finish.")
                    } else {
                        append(observe(first))
                    }
                }
                var turn = if (previous != null) conversation.follow(start) else conversation.begin(start)
                while (true) {
                    val call = turn.call
                    // The user spoke while the model was about to end: not done yet, their words come first.
                    val late = if (call == null || call.name == "finish") task.userSaid() else emptyList()
                    if (late.isNotEmpty() && steps < maxSteps) {
                        task.show(MayaState.THINKING)
                        turn = if (call == null) conversation.follow(newWords(late)) else conversation.reply(call.id, "Not finished yet.\n" + newWords(late), false)
                        continue
                    }
                    if (call == null) {
                        clean = true
                        return turn.text?.let { finish(task, it, success = true) } ?: finish(task, AgentPrompt.CANT, success = false, fixed = true)
                    }
                    if (steps++ >= maxSteps) return finish(task, AgentPrompt.TOO_LONG, success = false, fixed = true)
                    if (conversation.usage.promptTokens - before.promptTokens >= maxTaskPromptTokens) {
                        log.info("agent task stopped: {} prompt tokens (budget {})", conversation.usage.promptTokens - before.promptTokens, maxTaskPromptTokens)
                        return finish(task, AgentPrompt.TOO_LONG, success = false, fixed = true)
                    }
                    val result = execute(task, call)
                    result.finished?.let {
                        clean = it != TaskOutcome.STOPPED
                        return it
                    }
                    var text = result.text
                    when (progress.after(call.name, screen?.let(::signature))) {
                        Progress.Verdict.GIVE_UP -> {
                            clean = true
                            return finish(task, AgentPrompt.STUCK, success = false, fixed = true)
                        }
                        Progress.Verdict.WARN -> text += "\n\n" + AgentPrompt.NO_PROGRESS
                        Progress.Verdict.OK -> Unit
                    }
                    task.userSaid().takeIf { it.isNotEmpty() }?.let { text += "\n\n" + newWords(it) }
                    task.show(MayaState.THINKING)
                    turn = conversation.reply(call.id, text, result.isError)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AgentModelException) {
                log.warn("agent model failed: {}", e.message)
                return finish(task, AgentPrompt.MODEL_DOWN, success = false, fixed = true)
            } finally {
                // Keep the conversation only when it ended in order (a stop or an error can leave it half-done).
                // ...and only while it is still small: a big one would make every follow-up call expensive.
                val small = conversation.usage.lastPromptTokens < maxThreadPromptTokens
                thread = if (clean && small) ShortMemory.Thread(conversation, (previous?.steps ?: 0) + steps, System.currentTimeMillis(), notedApps) else null
                val u = conversation.usage
                log.info(
                    "agent{} steps={} calls={} in={} out={} cacheRead={} cacheWrite={} ~usd={}",
                    if (previous != null) " (follow-up)" else "", steps, u.calls - before.calls, u.inputTokens - before.inputTokens,
                    u.outputTokens - before.outputTokens, u.cacheReadTokens - before.cacheReadTokens,
                    u.cacheWriteTokens - before.cacheWriteTokens,
                    "%.4f".format(u.estimatedUsd(ModelPrice.of(model.modelId)) - before.estimatedUsd(ModelPrice.of(model.modelId))),
                )
            }
        }

        private suspend fun execute(task: TaskScope, call: ToolCall): Result {
            val input = call.input
            fun str(key: String) = input[key]?.jsonPrimitive?.content?.trim().orEmpty()
            fun int(key: String) = input[key]?.jsonPrimitive?.intOrNull
            val note = str("note")
            if (note.isNotEmpty()) task.say(note, inUserLanguage = true)

            return when (call.name) {
                "tap" -> onScreen(task, int("index")) { obs, i -> TapElement(obs, i) }
                "type_text" -> onScreen(task, int("index")) { obs, i -> TypeText(obs, i, str("text")) }
                "scroll" -> {
                    val direction = if (str("direction") == "up") ScrollDirection.UP else ScrollDirection.DOWN
                    screenAction(task, ScrollScreen(direction, screen?.observationId))
                }
                "back" -> screenAction(task, PressKey(SystemKey.BACK))
                "home" -> screenAction(task, PressKey(SystemKey.HOME))
                "open_app" -> {
                    val name = str("app_name")
                    intent(task, OpenApp(name, appKey = KnownApps.find(normalizeSpeech(name))?.key))
                }
                "open_url" -> {
                    val url = WebLinks.normalize(str("url"))
                        ?: return Result("\"${str("url")}\" is not a web address I can open.", isError = true)
                    // The phone decides finally (it asks the user about sites they didn't name); refuse early what it
                    // would refuse anyway, so the model hears why.
                    if (UrlPolicy.decide(url, listOf(request)) == UrlPolicy.Decision.Refuse) {
                        return Result("error: url_not_allowed (IP addresses, local names and redirect links are never opened)", isError = true)
                    }
                    intent(task, OpenUrl(url), wait = pageLoadMs)
                }
                "read_page" -> readPage(task)
                "call_contact" -> intent(task, CallContact(str("name")))
                "whatsapp_chat" -> intent(task, WhatsAppMessage(str("name"), str("text")))
                "youtube_search" -> intent(task, YouTubeSearch(str("query")))
                "youtube_play" -> youTubePlay(task, str("query"))
                "navigate" -> intent(task, Navigate(str("destination")))
                "media" -> {
                    val command = runCatching { MediaCommand.valueOf(str("control").uppercase()) }.getOrNull()
                        ?: return Result("Unknown control \"${str("control")}\".", isError = true)
                    task.show(MayaState.DOING)
                    val result = task.act(MediaControl(command))
                    if (result.status == ActionStatus.CANCELLED) return Result("", finished = TaskOutcome.STOPPED)
                    if (result.status != ActionStatus.OK) return Result("error: ${result.message}", isError = true)
                    delay(MEDIA_SETTLE_MS)
                    Result("ok\n" + observe(task.act(ReadScreen)))
                }
                "show_user" -> showUser(task, int("index"), str("instruction"))
                "ask_user" -> {
                    val answer = task.ask(str("question"), inUserLanguage = true)
                    Result(if (answer.isNullOrBlank()) "The user did not answer." else "The user answered: \"$answer\"")
                }
                "finish" -> {
                    val success = input["success"]?.jsonPrimitive?.booleanOrNull ?: true
                    Result("", finished = str("message").takeIf { it.isNotEmpty() }?.let { finish(task, it, success) } ?: finish(task, AgentPrompt.CANT, success, fixed = true))
                }
                else -> Result("Unknown tool ${call.name}.", isError = true)
            }
        }

        /** An action on an element of the latest screen. */
        private suspend fun onScreen(task: TaskScope, index: Int?, action: (String, Int) -> DeviceAction): Result {
            val current = screen ?: return Result("No screen yet: you cannot tap or type.", isError = true)
            if (index == null || current.elements.none { it.index == index }) {
                return Result("There is no element [$index] on the current screen.", isError = true)
            }
            return screenAction(task, action(current.observationId, index))
        }

        private suspend fun screenAction(task: TaskScope, action: DeviceAction): Result {
            task.show(MayaState.DOING)
            val result = task.act(action)
            if (result.status == ActionStatus.CANCELLED) return Result("", finished = TaskOutcome.STOPPED)
            if (result.message == ActionErrorCodes.USER_DECLINED) {
                return Result("error: user_declined (the user said no; do not try again)\n" + observeOrRead(task, result), isError = true)
            }
            val head = if (result.status == ActionStatus.OK) "ok" else "error: ${result.message}"
            return Result(head + "\n" + observeOrRead(task, result), isError = result.status != ActionStatus.OK)
        }

        /** Direct tools (intents): the phone opens the app; then look at what opened. */
        private suspend fun intent(task: TaskScope, action: DeviceAction, wait: Long = appOpenMs): Result {
            task.show(MayaState.DOING)
            val result = task.act(action)
            if (result.status == ActionStatus.CANCELLED) return Result("", finished = TaskOutcome.STOPPED)
            if (result.status != ActionStatus.OK) return Result("error: ${result.message}", isError = true)
            delay(wait)
            return Result("ok\n" + observe(task.act(ReadScreen)))
        }

        /**
         * Search and start the first real video (not an ad or a Short), with the same tested finder as the
         * [YouTubePlay] recipe: picking a video card out of the results was where the model went wrong (it scrolled
         * instead of tapping).
         */
        private suspend fun youTubePlay(task: TaskScope, query: String): Result {
            val opened = intent(task, YouTubeSearch(query))
            if (opened.isError || opened.finished != null) return opened
            val found = task.waitFor({ YouTubePlay.firstVideo(it, query) }).let { if (it == Found.Missing) task.waitFor(YouTubePlay::firstVideo, tries = 1) else it }
            return when (found) {
                Found.Stopped -> Result("", finished = TaskOutcome.STOPPED)
                is Found.At -> {
                    val tap = screenAction(task, TapElement(found.screen.observationId, found.index))
                    if (tap.isError || tap.finished != null) tap
                    else Result("ok: the first video is playing (an ad may play first). The job is done: finish now.\n" + tap.text.substringAfter('\n'))
                }
                else -> Result(
                    "The search results are open, but no video was recognised automatically. Tap a video title yourself " +
                        "(not Sponsored, Ad or Shorts), then finish.\n" + opened.text.substringAfter('\n'),
                )
            }
        }

        /** All the page's text in one go (the phone scrolls if it must), then the screen it ended on. */
        private suspend fun readPage(task: TaskScope): Result {
            task.show(MayaState.DOING)
            val result = task.act(ReadPage())
            if (result.status == ActionStatus.CANCELLED) return Result("", finished = TaskOutcome.STOPPED)
            if (result.status != ActionStatus.OK) return Result("error: ${result.message}\n" + observeOrRead(task, result), isError = true)
            val text = result.text?.takeIf { it.isNotBlank() }?.let { untrustedText(SecretCodes.mask(it)) } ?: "(no text found on this page)"
            return Result("Page text (top to bottom):\n<page_text>\n$text\n</page_text>\n\n" + observeOrRead(task, result))
        }

        /** Arrow on the element for the user to press, then wait until the screen changes. */
        private suspend fun showUser(task: TaskScope, index: Int?, instruction: String): Result {
            val current = screen ?: return Result("No screen yet.", isError = true)
            if (index == null || current.elements.none { it.index == index }) {
                return Result("There is no element [$index] on the current screen.", isError = true)
            }
            if (instruction.isNotEmpty()) task.say(instruction, inUserLanguage = true)
            task.show(MayaState.ASKING)
            val pointed = task.act(PointAt(current.observationId, index, instruction))
            if (pointed.status == ActionStatus.CANCELLED) return Result("", finished = TaskOutcome.STOPPED)
            if (pointed.status != ActionStatus.OK) return Result("error: ${pointed.message}\n" + observeOrRead(task, pointed), isError = true)
            val before = signature(pointed.screen ?: current)
            var waited = 0L
            while (waited < waitForUserMs) {
                delay(pollMs)
                waited += pollMs
                val read = task.act(ReadScreen)
                if (read.status == ActionStatus.CANCELLED) return Result("", finished = TaskOutcome.STOPPED)
                val now = read.screen ?: continue
                if (signature(now) != before) return Result("The user did something; the screen changed.\n" + observe(read))
            }
            return Result("The user has not pressed it yet.\n" + observe(task.act(ReadScreen)))
        }

        private suspend fun observeOrRead(task: TaskScope, result: ActionResult): String =
            if (result.screen != null) observe(result) else observe(task.act(ReadScreen))

        /** The screen as the model sees it, with the app's notes the first time the task is in that app. */
        private fun observe(result: ActionResult): String {
            val state = result.screen ?: return "(screen unavailable: ${result.message.ifEmpty { "unknown" }})"
            screen = state
            if (state.protectedApp) {
                // Money apps: nothing on screen leaves the phone for the model.
                return "app: ${state.appLabel ?: state.packageName} | MONEY APP or banking website: only opening is allowed; its screen is hidden from you."
            }
            val note = notes.forPackage(state.packageName)?.takeIf { state.packageName?.let(notedApps::add) == true }
            // Codes are hidden on the phone already; again here, whatever the client.
            val shown = state.copy(elements = state.elements.map { it.copy(label = SecretCodes.mask(it.label)) })
            return buildString {
                append("Screen:\n<screen_content>\n").append(shown.render()).append("\n</screen_content>")
                if (note != null) append("\n\nNotes on ").append(note.name).append(":\n").append(note.text)
            }
        }

        /** The user's words said during the task, for the model: the newest request, marked as theirs. */
        private fun newWords(said: List<String>): String = buildString {
            append("While you were working, the user said (oldest first):\n")
            said.forEach { append("<user_request>").append(untrustedText(it)).append("</user_request>\n") }
            append("This is their newest request: it changes or adds to what they asked. Follow it now (it may point at ")
            append("what is on screen); if they want you to stop, finish.")
        }

        private fun signature(s: ScreenState) = s.packageName + "|" + s.elements.joinToString("|") { it.label }

        /** [fixed]: one of Maya's built-in Hindi lines, not the model's own words (already in the user's language). */
        private suspend fun finish(task: TaskScope, message: String, success: Boolean, fixed: Boolean = false): TaskOutcome {
            task.say(message, inUserLanguage = !fixed)
            task.show(if (success) MayaState.DONE else MayaState.OOPS)
            return if (success) TaskOutcome.DONE else TaskOutcome.FAILED
        }
    }

    /**
     * Notices a task going round in circles: actions after which the screen looks exactly as before. After
     * [WARN_AFTER] such actions in a row the model is told to change course; after [GIVE_UP_AFTER] the task ends.
     */
    internal class Progress {
        enum class Verdict { OK, WARN, GIVE_UP }

        private var last: String? = null
        private var unchanged = 0

        fun after(tool: String, screen: String?): Verdict {
            if (tool !in SCREEN_TOOLS || screen == null) return Verdict.OK
            unchanged = if (screen == last) unchanged + 1 else 0
            last = screen
            return when {
                unchanged >= GIVE_UP_AFTER -> Verdict.GIVE_UP
                unchanged >= WARN_AFTER -> Verdict.WARN
                else -> Verdict.OK
            }
        }

        companion object {
            /** Tools that are meant to change the screen (asking, reading and media keys are not). */
            val SCREEN_TOOLS = setOf("tap", "type_text", "scroll", "back", "home", "open_app", "open_url")
            const val WARN_AFTER = 3
            const val GIVE_UP_AFTER = 6
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(ScreenAgent::class.java)
        /** A media key takes a moment to show on screen. */
        const val MEDIA_SETTLE_MS = 500L
    }
}
