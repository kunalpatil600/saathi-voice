package com.saathi.app.voice

import kotlin.math.abs
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WakeGainTest {

    private fun tone(peak: Float, n: Int = VoiceAudio.CHUNK_SAMPLES) =
        ShortArray(n) { i -> (kotlin.math.sin(i / 5.0) * peak * 32767).toInt().toShort() }

    private fun peakAfter(gain: WakeGain, chunk: ShortArray): Float {
        val out = FloatArray(chunk.size)
        gain.apply(chunk, out)
        return out.maxOf { abs(it) }
    }

    @Test
    fun quietSpeechIsLiftedTowardsTheTarget() {
        // A phone a metre away: peaks around 0.05.
        assertEquals(0.4f, peakAfter(WakeGain(), tone(0.05f)), 0.03f) // 8x, the most it lifts
    }

    @Test
    fun loudSpeechIsNeverTurnedDown() {
        assertEquals(0.9f, peakAfter(WakeGain(), tone(0.9f)), 0.01f)
    }

    @Test
    fun aWordAfterSilenceIsNotOverAmplified() {
        val gain = WakeGain()
        repeat(20) { peakAfter(gain, ShortArray(VoiceAudio.CHUNK_SAMPLES)) } // two seconds of silence
        // The word's own peak counts at once: no burst of 8x on a normal-volume word.
        assertTrue(peakAfter(gain, tone(0.3f)) <= 0.5f + 0.01f)
    }

    @Test
    fun roomHissIsNotBlownUp() {
        val hiss = tone(0.002f)
        assertTrue(peakAfter(WakeGain(), hiss) <= 0.002f * 8 + 0.001f)
    }

    @Test
    fun gainFallsBackAfterALoudSound() {
        val gain = WakeGain()
        peakAfter(gain, tone(0.9f)) // a door bangs
        val right = peakAfter(gain, tone(0.05f))
        repeat(30) { peakAfter(gain, tone(0.05f)) } // three seconds later
        assertTrue(peakAfter(gain, tone(0.05f)) > right * 3, "quiet speech is lifted again once the bang has passed")
    }
}
