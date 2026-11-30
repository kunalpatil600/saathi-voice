package com.saathi.backend.agent

import kotlinx.serialization.json.JsonObject

/**
 * The language model behind Maya's screen agent, reduced to what the agent loop needs: one
 * conversation per task, one tool call per turn. [ClaudeAgentModel] is the real one; tests use a fake.
 */
interface AgentModel {
    /** Model id, for logs and cost estimates. */
    val modelId: String
    fun conversation(system: String, tools: List<ToolSpec>): AgentConversation
}

interface AgentConversation {
    /** Starts the conversation with the user's request and the screen. */
    suspend fun begin(userText: String): AgentTurn

    /** Answers the model's last tool call. */
    suspend fun reply(toolUseId: String, result: String, isError: Boolean): AgentTurn

    /**
     * A new request in a conversation that already ended (with `finish` or plain text): continues it,
     * so the model knows everything it did before. Answers a still-open tool call first if needed.
     */
    suspend fun follow(userText: String): AgentTurn = begin(userText)

    /** Tokens used so far in this conversation. */
    val usage: AgentUsage
}

/** One model turn: either a tool call, or (no call) the model ended with plain [text]. */
data class AgentTurn(val text: String?, val call: ToolCall?)

data class ToolCall(val id: String, val name: String, val input: JsonObject)

/** A tool the model may call. [properties] are JSON-schema property definitions. */
data class ToolSpec(
    val name: String,
    val description: String,
    val properties: Map<String, Map<String, Any>> = emptyMap(),
    val required: List<String> = emptyList(),
)

data class AgentUsage(
    var inputTokens: Long = 0,
    var outputTokens: Long = 0,
    var cacheReadTokens: Long = 0,
    var cacheWriteTokens: Long = 0,
    var calls: Int = 0,
    /** Prompt size of the latest call (input + cache reads + cache writes): how big the conversation has grown. */
    var lastPromptTokens: Long = 0,
) {
    /** Prompt tokens over all calls so far: what a task's budget counts. */
    val promptTokens: Long get() = inputTokens + cacheReadTokens + cacheWriteTokens

    /** Rough US-dollar cost, from per-million-token prices (input, output) of the model in use. */
    fun estimatedUsd(price: ModelPrice): Double =
        (inputTokens * price.input + cacheWriteTokens * price.input * 1.25 + cacheReadTokens * price.input * 0.1 +
            outputTokens * price.output) / 1_000_000.0
}

/** US dollars per million tokens (prompts up to 100K tokens). Check Anthropic's pricing page before budgeting. */
data class ModelPrice(val input: Double, val output: Double) {
    companion object {
        fun of(model: String): ModelPrice = when {
            "haiku" in model -> ModelPrice(0.10, 0.50)
            "sonnet" in model -> ModelPrice(2.0, 10.0)
            else -> ModelPrice(4.0, 20.0) // opus
        }
    }
}

/** The model could not be reached or refused the request; the task ends with a polite line. */
class AgentModelException(message: String, cause: Throwable? = null) : Exception(message, cause)
