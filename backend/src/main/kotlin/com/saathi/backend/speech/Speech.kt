package com.saathi.backend.speech

/**
 * Speech providers: speech-to-text ([SarvamSttProvider]) and Maya's voice ([SarvamTtsProvider]), both Sarvam AI.
 */
interface SttProvider {
    /**
     * Transcribe one utterance of mono PCM16 audio.
     * [languageHint] is a BCP-47 tag (e.g. `hi-IN`) or null to let the provider detect the language.
     * Throws [SttException] on failure.
     */
    suspend fun transcribe(pcm16: ByteArray, sampleRateHz: Int, languageHint: String?): SttResult
}

/** [text] may be blank when nothing intelligible was said. [language] is the detected BCP-47 tag, if known. */
data class SttResult(val text: String, val language: String?)

enum class SttFailure {
    /** Provider unreachable, timing out, overloaded, out of quota, or our key is wrong. Not the user's fault. */
    UNAVAILABLE,
    /** The provider rejected this audio (format, length, content). Retrying the same audio won't help. */
    REJECTED_AUDIO,
}

class SttException(val failure: SttFailure, message: String, cause: Throwable? = null) : Exception(message, cause)

interface TtsProvider {
    /** Synthesise [text] in [language]. Returns 16-bit mono PCM at [TtsAudio.sampleRateHz]. Throws [TtsException]. */
    suspend fun synthesize(text: String, language: String): TtsAudio
}

class TtsAudio(val pcm16: ByteArray, val sampleRateHz: Int)

/** Maya's voice failed for one line (provider down, quota, bad answer): the line is shown without sound. */
class TtsException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Remembers the audio of short lines ("ठीक है।", "सुन रही हूँ…", the confirm questions): they come back often and
 * would cost a provider call every time. Longer, one-off lines are not kept.
 */
class CachingTtsProvider(
    private val inner: TtsProvider,
    private val maxEntries: Int = 300,
    private val maxChars: Int = 80,
) : TtsProvider {
    private val cache = object : LinkedHashMap<String, TtsAudio>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, TtsAudio>) = size > maxEntries
    }

    override suspend fun synthesize(text: String, language: String): TtsAudio {
        if (text.length > maxChars) return inner.synthesize(text, language)
        val key = "$language|$text"
        synchronized(cache) { cache[key] }?.let { return it }
        val audio = inner.synthesize(text, language)
        synchronized(cache) { cache[key] = audio }
        return audio
    }
}

/** What Maya says aloud of a line: the whole of a short one; the first sentences of a long answer (the card has the rest). */
object Speakable {
    private val sentenceEnd = Regex("(?<=[।.!?])\\s+")

    fun of(text: String, maxChars: Int = 320): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars) return clean
        val out = StringBuilder()
        for (sentence in clean.split(sentenceEnd)) {
            if (out.isNotEmpty() && out.length + sentence.length + 1 > maxChars) break
            if (out.isNotEmpty()) out.append(' ')
            out.append(sentence)
        }
        return if (out.length <= maxChars) out.toString() else out.take(maxChars).toString().substringBeforeLast(' ') + "…"
    }
}
