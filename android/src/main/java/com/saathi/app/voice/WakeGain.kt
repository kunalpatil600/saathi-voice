package com.saathi.app.voice

/**
 * Automatic gain for the wake-word engine only (what goes to the server is not touched). A phone lying on a
 * table a metre away gives a quiet signal, and the keyword model then misses "Hey Maya" almost every time.
 *
 * The gain follows the loudest recent sample: it lifts quiet speech towards [targetPeak], at most [maxGain]
 * times, and never turns loud speech down. The current chunk's own peak counts at once, so a word that
 * starts after silence is not over-amplified; [noiseFloor] keeps room hiss from being blown up.
 */
class WakeGain(
    private val targetPeak: Float = 0.5f,
    private val maxGain: Float = 8f,
    private val noiseFloor: Float = 0.01f,
    /** How much of the recent peak is kept per chunk (0.93 per 100 ms ≈ halves in a second). */
    private val decay: Float = 0.93f,
) {
    private var envelope = 0f

    /** Writes [samples] (PCM16) as floats in -1..1, with the gain applied, into [out]. */
    fun apply(samples: ShortArray, out: FloatArray) {
        var peak = 0f
        for (s in samples) {
            val a = kotlin.math.abs(s / 32768f)
            if (a > peak) peak = a
        }
        envelope = maxOf(envelope * decay, peak, noiseFloor)
        val gain = (targetPeak / envelope).coerceIn(1f, maxGain)
        for (i in samples.indices) out[i] = (samples[i] / 32768f * gain).coerceIn(-1f, 1f)
    }

    fun reset() {
        envelope = 0f
    }
}
