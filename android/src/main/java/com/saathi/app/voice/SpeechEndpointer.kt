package com.saathi.app.voice

import kotlin.math.sqrt

/**
 * Decides, chunk by chunk, when the user has finished speaking. Energy-based and adaptive: the
 * background noise level is learned from quiet chunks, and speech must be clearly louder than it.
 *
 * Tuned for older speakers: a longer pause (1.5 s) is allowed before the turn ends.
 * Pure Kotlin, so it is unit-tested without a device.
 */
class SpeechEndpointer(
    private val chunkMs: Int = VoiceAudio.CHUNK_MS,
    private val endSilenceMs: Int = 1_500,
    private val noSpeechTimeoutMs: Int = 7_000,
    private val maxUtteranceMs: Int = 20_000,
    /** Two loud chunks in a row (200 ms) count as speech; a tap or a click does not. */
    private val speechStartMs: Int = 200,
    private val minSpeechRms: Double = 450.0,
    private val noiseRatio: Double = 2.5,
) {
    enum class Decision {
        /** Keep recording. */
        CONTINUE,
        /** The user spoke and then paused (or hit the length limit): send the utterance. */
        END,
        /** Nothing was said before the timeout. */
        NO_SPEECH,
    }

    private var elapsedMs = 0
    private var loudRunMs = 0
    private var quietRunMs = 0
    private var noiseRms = 150.0

    var heardSpeech = false
        private set

    fun accept(samples: ShortArray): Decision {
        elapsedMs += chunkMs
        val level = rms(samples)
        val loud = level > maxOf(minSpeechRms, noiseRms * noiseRatio)

        if (loud) {
            loudRunMs += chunkMs
            quietRunMs = 0
            if (loudRunMs >= speechStartMs) heardSpeech = true
        } else {
            loudRunMs = 0
            quietRunMs += chunkMs
            noiseRms = noiseRms * 0.9 + level * 0.1 // learn the room's background level
        }

        return when {
            heardSpeech && quietRunMs >= endSilenceMs -> Decision.END
            elapsedMs >= maxUtteranceMs -> if (heardSpeech) Decision.END else Decision.NO_SPEECH
            !heardSpeech && elapsedMs >= noSpeechTimeoutMs -> Decision.NO_SPEECH
            else -> Decision.CONTINUE
        }
    }

    companion object {
        fun rms(samples: ShortArray): Double {
            if (samples.isEmpty()) return 0.0
            var sum = 0.0
            for (s in samples) sum += s.toDouble() * s
            return sqrt(sum / samples.size)
        }
    }
}
