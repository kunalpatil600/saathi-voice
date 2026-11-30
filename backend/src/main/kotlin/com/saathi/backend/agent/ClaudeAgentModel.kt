package com.saathi.backend.agent

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicException
import com.anthropic.models.messages.CacheControlEphemeral
import com.anthropic.models.messages.ContentBlockParam
import com.anthropic.models.messages.Message
import com.anthropic.models.messages.MessageCreateParams
import com.anthropic.models.messages.MessageParam
import com.anthropic.models.messages.OutputConfig
import com.anthropic.models.messages.StopReason
import com.anthropic.models.messages.TextBlockParam
import com.anthropic.models.messages.ThinkingConfigAdaptive
import com.anthropic.models.messages.Tool
import com.anthropic.models.messages.ToolChoiceAuto
import com.anthropic.models.messages.ToolResultBlockParam
import com.fasterxml.jackson.databind.JsonNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.time.Duration

data class ClaudeConfig(
    val apiKey: String,
    /** Cheapest model that handles the one-action-per-turn screen loop well. */
    val model: String = "claude-haiku-5-5",
    /** `low` keeps thinking (and cost) small; the model can skip thinking on easy steps. */
    val effort: String = "low",
    val maxStepsPerTask: Int = 40,
    /** Prompt tokens one task may use in all its calls (input + cache reads + cache writes); then it stops. */
    val maxTaskPromptTokens: Long = 150_000,
    /** A conversation whose last call took more prompt tokens than this is not continued by a follow-up. */
    val maxThreadPromptTokens: Long = 40_000,
)

/**
 * Claude through the official Anthropic Java SDK (Messages API, manual tool loop: the tools run on
 * the phone, so the backend sends each tool result back itself).
 *
 * - One tool call per turn (`disable_parallel_tool_use`): each action changes the screen.
 * - Adaptive thinking at [ClaudeConfig.effort]; thinking blocks go back unchanged with the history.
 * - The history is append-only, and the system prompt, the tools and each request's last block are
 *   cached, so every step re-reads earlier steps from the cache at a tenth of the input price.
 */
class ClaudeAgentModel(private val config: ClaudeConfig) : AgentModel {

    private val client: AnthropicClient = AnthropicOkHttpClient.builder()
        .apiKey(config.apiKey)
        .timeout(Duration.ofSeconds(60))
        .maxRetries(2)
        .build()

    override val modelId: String = config.model

    override fun conversation(system: String, tools: List<ToolSpec>): AgentConversation = Conversation(system, tools.map(::toTool))

    private inner class Conversation(system: String, private val tools: List<Tool>) : AgentConversation {
        private val systemBlocks = listOf(
            TextBlockParam.builder().text(system).cacheControl(CacheControlEphemeral.builder().build()).build(),
        )
        private val history = mutableListOf<MessageParam>()
        override val usage = AgentUsage()
        /** The model's last tool call, until it gets its result (every tool_use needs a tool_result). */
        private var openToolUseId: String? = null

        override suspend fun begin(userText: String): AgentTurn {
            history += MessageParam.ofUserOfContentBlockParams(listOf(ContentBlockParam.ofText(TextBlockParam.builder().text(userText).build())))
            return call()
        }

        override suspend fun follow(userText: String): AgentTurn {
            val open = openToolUseId ?: return begin(userText)
            return reply(open, userText, isError = false)
        }

        override suspend fun reply(toolUseId: String, result: String, isError: Boolean): AgentTurn {
            openToolUseId = null
            history += MessageParam.ofUserOfContentBlockParams(
                listOf(
                    ContentBlockParam.ofToolResult(
                        ToolResultBlockParam.builder().toolUseId(toolUseId).content(result).isError(isError).build(),
                    ),
                ),
            )
            return call()
        }

        private suspend fun call(): AgentTurn {
            val params = MessageCreateParams.builder()
                .model(config.model)
                .maxTokens(MAX_TOKENS)
                .systemOfTextBlockParams(systemBlocks)
                .tools(tools.map { com.anthropic.models.messages.ToolUnion.ofTool(it) })
                .toolChoice(ToolChoiceAuto.builder().disableParallelToolUse(true).build())
                .thinking(ThinkingConfigAdaptive.builder().build())
                .outputConfig(OutputConfig.builder().effort(OutputConfig.Effort.of(config.effort)).build())
                .cacheControl(CacheControlEphemeral.builder().build())
                .messages(history)
                .build()
            val message: Message = try {
                withContext(Dispatchers.IO) { client.messages().create(params) }
            } catch (e: AnthropicException) {
                throw AgentModelException("Claude request failed: ${e.javaClass.simpleName}", e)
            }
            count(message)
            history += message.toParam() // thinking blocks included, unchanged
            if (message.stopReason().orElse(null) == StopReason.REFUSAL) throw AgentModelException("refused")
            val text = message.content().flatMap { it.text().map { t -> listOf(t.text()) }.orElse(emptyList()) }
                .joinToString(" ").trim().ifEmpty { null }
            val call = message.content().firstNotNullOfOrNull { it.toolUse().orElse(null) }?.let { block ->
                ToolCall(block.id(), block.name(), inputOf(block._input()))
            }
            openToolUseId = call?.id
            return AgentTurn(text, call)
        }

        private fun count(message: Message) {
            val u = message.usage()
            usage.calls++
            usage.inputTokens += u.inputTokens()
            usage.outputTokens += u.outputTokens()
            usage.cacheReadTokens += u.cacheReadInputTokens().orElse(0L)
            usage.cacheWriteTokens += u.cacheCreationInputTokens().orElse(0L)
            usage.lastPromptTokens = u.inputTokens() + u.cacheReadInputTokens().orElse(0L) + u.cacheCreationInputTokens().orElse(0L)
        }
    }

    private fun toTool(spec: ToolSpec): Tool {
        val props = Tool.InputSchema.Properties.builder()
        spec.properties.forEach { (name, schema) -> props.putAdditionalProperty(name, JsonValue.from(schema)) }
        return Tool.builder()
            .name(spec.name)
            .description(spec.description)
            .inputSchema(Tool.InputSchema.builder().properties(props.build()).required(spec.required).build())
            .build()
    }

    private fun inputOf(value: JsonValue): JsonObject =
        runCatching { Json.parseToJsonElement(value.convert(JsonNode::class.java).toString()).jsonObject }
            .getOrElse { JsonObject(emptyMap()) }

    private companion object {
        /** Room for low-effort thinking plus one tool call, or a long answer (a whole job description in Hindi). */
        const val MAX_TOKENS = 8_000L
    }
}
