package com.saathi.backend.memory

import com.saathi.backend.agent.AgentConversation
import java.util.concurrent.ConcurrentHashMap

/**
 * What Maya did for each user in the last few minutes, so "isko full screen karo" or "dusra wala"
 * can be understood. Kept only in this server's memory (never in the database or the logs), per
 * user, so a dropped and reopened connection still remembers. Forgotten after [keepMs], or at once
 * when the user signs out.
 */
class ShortMemory(
    private val keepMs: Long = 10 * 60_000L,
    /** How long after the last request a new one counts as a follow-up, and a Claude thread stays open. */
    private val followUpMs: Long = 3 * 60_000L,
    private val maxTurns: Int = 5,
    /** How long the last contact, video and app are remembered ("usko call karo", "wahi gaana lagao"). */
    private val factsMs: Long = 30 * 60_000L,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The things the user may point back at. Each is forgotten [factsMs] after it was last set. */
    data class Facts(
        val contact: String? = null,
        val media: String? = null,
        val appName: String? = null,
        val appKey: String? = null,
    ) {
        fun isEmpty() = contact == null && media == null && appName == null
    }

    private class Fact(val value: String, val key: String? = null, val at: Long)

    /** One request and what came of it. [said] is the user's words: memory only, never logged. */
    data class Turn(val at: Long, val said: String, val did: String, val outcome: String, val app: String?)

    /** A Claude conversation that can take the next request, with everything it already did. */
    class Thread(
        val conversation: AgentConversation,
        var steps: Int,
        var lastUsed: Long,
        /** Apps whose notes the model already has. */
        val notedApps: MutableSet<String> = mutableSetOf(),
    )

    private class UserMemory {
        val turns = ArrayDeque<Turn>()
        var thread: Thread? = null
        var contact: Fact? = null
        var media: Fact? = null
        var app: Fact? = null
    }

    private val users = ConcurrentHashMap<String, UserMemory>()

    fun record(userId: String, said: String, did: String, outcome: String, app: String?) {
        val memory = users.getOrPut(userId, ::UserMemory)
        synchronized(memory) {
            memory.turns.addLast(Turn(now(), said, did, outcome, app))
            while (memory.turns.size > maxTurns) memory.turns.removeFirst()
        }
    }

    /** Recent turns, oldest first, without the expired ones. */
    fun recent(userId: String): List<Turn> {
        val memory = users[userId] ?: return emptyList()
        synchronized(memory) {
            memory.turns.removeAll { now() - it.at > keepMs }
            return memory.turns.toList()
        }
    }

    /** True when the user's last request was moments ago, so a request pointing back is a follow-up. */
    fun inFollowUpWindow(userId: String): Boolean = recent(userId).lastOrNull()?.let { now() - it.at <= followUpMs } == true

    /** The open Claude thread, if it is fresh enough to continue. */
    fun thread(userId: String, maxSteps: Int): Thread? {
        val memory = users[userId] ?: return null
        synchronized(memory) {
            val t = memory.thread ?: return null
            if (now() - t.lastUsed > followUpMs || t.steps >= maxSteps) memory.thread = null
            return memory.thread
        }
    }

    fun keepThread(userId: String, thread: Thread?) {
        val memory = users.getOrPut(userId, ::UserMemory)
        synchronized(memory) {
            thread?.lastUsed = now()
            memory.thread = thread
        }
    }

    fun rememberContact(userId: String, name: String) = update(userId) { it.contact = Fact(name, at = now()) }

    fun rememberMedia(userId: String, query: String) = update(userId) { it.media = Fact(query, at = now()) }

    fun rememberApp(userId: String, name: String, key: String? = null) = update(userId) { it.app = Fact(name, key, now()) }

    fun facts(userId: String): Facts {
        val memory = users[userId] ?: return Facts()
        synchronized(memory) {
            fun Fact?.fresh() = this?.takeIf { now() - it.at <= factsMs }
            return Facts(memory.contact.fresh()?.value, memory.media.fresh()?.value, memory.app.fresh()?.value, memory.app.fresh()?.key)
        }
    }

    private fun update(userId: String, change: (UserMemory) -> Unit) {
        val memory = users.getOrPut(userId, ::UserMemory)
        synchronized(memory) { change(memory) }
    }

    /** Signed out: nothing of this user's requests stays. */
    fun forget(userId: String) {
        users.remove(userId)
    }

    /** The recent turns as lines for the model, e.g. `- 1 min ago: user said "…" → Maya: चला दिया। (done, in YouTube)`. */
    fun describe(userId: String): String? {
        val turns = recent(userId)
        val facts = facts(userId)
        if (turns.isEmpty() && facts.isEmpty()) return null
        val lines = turns.map { t ->
            val ago = ((now() - t.at) / 60_000L).let { if (it < 1) "just now" else "$it min ago" }
            val where = t.app?.let { ", in $it" }.orEmpty()
            "- $ago: user said \"${t.said}\" → Maya: ${t.did} (${t.outcome}$where)"
        }
        val remembered = listOfNotNull(
            facts.contact?.let { "last contact: $it" },
            facts.media?.let { "last video/song: \"$it\"" },
            facts.appName?.let { "last app: $it" },
        )
        return (lines + listOfNotNull(remembered.takeIf { it.isNotEmpty() }?.joinToString("; ", "Remembered: "))).joinToString("\n")
    }
}
