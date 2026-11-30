package com.saathi.backend.web

import com.saathi.backend.agent.ScreenAgent
import com.saathi.backend.brain.MayaBrain
import com.saathi.backend.brain.Quick
import com.saathi.backend.brain.QuickCommands
import com.saathi.backend.memory.ShortMemory
import com.saathi.backend.speech.SttProvider
import com.saathi.backend.speech.TtsProvider
import com.saathi.backend.speech.UnconfiguredSttProvider
import com.saathi.protocol.DeviceAction
import com.saathi.protocol.ProtocolJson
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.ratelimit.RateLimitName
import io.ktor.server.plugins.ratelimit.rateLimit
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** Rate limit for the web page's "Try Maya" box (it costs nothing, but it is open to anyone). */
val TRY_RATE_LIMIT = RateLimitName("try")

@Serializable
data class WebStatus(
    val app: String = "Saathi",
    val agent: String = "Maya",
    /** Sarvam speech-to-text key set (voice from the phone works). */
    val speechToText: Boolean,
    /** Anthropic key set (Maya's AI screen agent works on the phone). */
    val screenAgent: Boolean,
    /** Maya speaks her lines (Sarvam text-to-speech). */
    val voice: Boolean = false,
)

@Serializable
data class TryRequest(val text: String)

@Serializable
data class TryResponse(
    val heard: String,
    /** What Maya says. */
    val reply: String,
    /** instant (word lists), recipe (ready-made steps), rules, agent (Claude on the phone). */
    val layer: String,
    val intent: String,
    /** What the phone would do, as the protocol's action, when there is one. */
    val action: JsonElement? = null,
    /** An extra line for the page, e.g. that a key is not set. */
    val note: String? = null,
)

/**
 * The web page served at `/`: what Saathi is, whether its keys are set, and a "Try Maya" box that shows what
 * Maya would say and do for a typed request. It uses only the free layers (quick commands and rules), so it
 * works with no keys at all; the phone app does the real work.
 */
fun Route.webRoutes(stt: SttProvider, brain: MayaBrain, agent: ScreenAgent?, tts: TtsProvider? = null) {
    val page = WebRoutes::class.java.getResource("/web/index.html")?.readText()
        ?: "<h1>Saathi</h1><p>The web page is missing from this build.</p>"

    get("/") { call.respondText(page, ContentType.Text.Html) }

    get("/api/status") {
        call.respond(WebStatus(speechToText = stt !== UnconfiguredSttProvider, screenAgent = agent != null, voice = tts != null))
    }

    rateLimit(TRY_RATE_LIMIT) {
        post("/api/try") {
            val text = runCatching { call.receive<TryRequest>().text.trim() }.getOrDefault("")
            if (text.isEmpty() || text.length > MAX_TRY_CHARS) {
                call.respond(HttpStatusCode.BadRequest, mapOf("error" to "Type a request of 1 to $MAX_TRY_CHARS characters."))
                return@post
            }
            call.respond(tryMaya(text, brain, agent != null))
        }
    }
}

private suspend fun tryMaya(text: String, brain: MayaBrain, agentReady: Boolean): TryResponse {
    QuickCommands.match(text, ShortMemory.Facts())?.let { quick ->
        return when (quick) {
            is Quick.Act -> TryResponse(text, quick.reply, "instant", quick.intent, json(quick.action))
            is Quick.Run -> TryResponse(text, quick.reply, "recipe", quick.intent, note = "Recipe: ${quick.recipe.title}")
            is Quick.Say -> TryResponse(text, quick.reply, "instant", quick.intent)
        }
    }
    val reply = brain.reply(text, "hi-IN")
    if (reply.intent == FALLBACK) {
        val note = if (agentReady) {
            "On the phone, Maya's AI agent (Claude) would now do this step by step on screen."
        } else {
            "Key not set: ANTHROPIC_API_KEY is needed for Maya's AI agent. Everyday commands still work."
        }
        return TryResponse(text, reply.text, "agent", reply.intent, note = note)
    }
    return TryResponse(text, reply.text, "rules", reply.intent, reply.action?.let(::json))
}

private fun json(action: DeviceAction): JsonElement = ProtocolJson.encodeToJsonElement(DeviceAction.serializer(), action)

private object WebRoutes

private const val MAX_TRY_CHARS = 300
private const val FALLBACK = "fallback"
