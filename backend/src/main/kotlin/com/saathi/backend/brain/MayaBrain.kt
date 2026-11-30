package com.saathi.backend.brain

import com.saathi.protocol.DeviceAction

/** Decides what Maya says and does for one transcript. Rule-based for now; Claude later, same interface. */
interface MayaBrain {
    suspend fun reply(transcript: String, language: String?): BrainReply
}

data class BrainReply(
    /** What Maya says, in the user's language. */
    val text: String,
    val language: String,
    /** What the phone should do, if anything. */
    val action: DeviceAction? = null,
    /** Short label for logs (never the user's words), e.g. `open_app`, `fallback`. */
    val intent: String,
)
