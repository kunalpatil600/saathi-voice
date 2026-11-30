package com.saathi.backend.memory

import com.saathi.backend.agent.AgentConversation
import com.saathi.backend.agent.AgentTurn
import com.saathi.backend.agent.AgentUsage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ShortMemoryTest {

    private var clock = 0L
    private val memory = ShortMemory(now = { clock })
    private val conversation = object : AgentConversation {
        override val usage = AgentUsage()
        override suspend fun begin(userText: String) = AgentTurn(null, null)
        override suspend fun reply(toolUseId: String, result: String, isError: Boolean) = AgentTurn(null, null)
    }

    @Test
    fun remembersRecentTurnsPerUserAndForgetsOldOnes() {
        memory.record("u1", "youtube par bhajan chalao", "चला दिया।", "done", "YouTube")
        memory.record("u2", "kuch aur", "x", "done", null)
        assertEquals(1, memory.recent("u1").size)
        assertTrue(memory.describe("u1")!!.contains("youtube par bhajan chalao") && memory.describe("u1")!!.contains("in YouTube"))
        clock += 11 * 60_000L
        assertTrue(memory.recent("u1").isEmpty(), "gone after 10 minutes")
        assertNull(memory.describe("u1"))
    }

    @Test
    fun followUpWindowIsThreeMinutes() {
        memory.record("u1", "a", "b", "done", null)
        clock += 2 * 60_000L
        assertTrue(memory.inFollowUpWindow("u1"))
        clock += 2 * 60_000L
        assertFalse(memory.inFollowUpWindow("u1"))
    }

    @Test
    fun keepsOnlyTheLastFiveTurns() {
        repeat(7) { memory.record("u1", "said $it", "did", "done", null) }
        assertEquals((2..6).map { "said $it" }, memory.recent("u1").map { it.said })
    }

    @Test
    fun claudeThreadStaysOpenForFollowUpsOnly() {
        memory.keepThread("u1", ShortMemory.Thread(conversation, steps = 4, lastUsed = 0))
        assertNotNull(memory.thread("u1", maxSteps = 30))
        assertNull(memory.thread("u1", maxSteps = 4), "too long: start fresh")
        memory.keepThread("u1", ShortMemory.Thread(conversation, steps = 1, lastUsed = 0))
        clock += 4 * 60_000L
        assertNull(memory.thread("u1", maxSteps = 30), "idle too long")
    }

    @Test
    fun signOutForgetsEverything() {
        memory.record("u1", "a", "b", "done", null)
        memory.keepThread("u1", ShortMemory.Thread(conversation, 1, 0))
        memory.forget("u1")
        assertTrue(memory.recent("u1").isEmpty())
        assertNull(memory.thread("u1", 30))
    }
}
