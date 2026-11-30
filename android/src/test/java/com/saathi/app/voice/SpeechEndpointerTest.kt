package com.saathi.app.voice

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SpeechEndpointerTest {

    private val quiet = ShortArray(VoiceAudio.CHUNK_SAMPLES) { if (it % 2 == 0) 60 else -60 }
    private val speech = ShortArray(VoiceAudio.CHUNK_SAMPLES) { if (it % 2 == 0) 3000 else -3000 }

    private fun SpeechEndpointer.feed(chunk: ShortArray, times: Int): SpeechEndpointer.Decision {
        var last = SpeechEndpointer.Decision.CONTINUE
        repeat(times) { last = accept(chunk) }
        return last
    }

    @Test
    fun speechThenPauseEndsTheTurn() {
        val e = SpeechEndpointer()
        e.feed(quiet, 5)
        assertEquals(SpeechEndpointer.Decision.CONTINUE, e.feed(speech, 15))
        assertTrue(e.heardSpeech)
        assertEquals(SpeechEndpointer.Decision.CONTINUE, e.feed(quiet, 14), "a 1.4 s pause is not the end")
        assertEquals(SpeechEndpointer.Decision.END, e.accept(quiet), "1.5 s of quiet ends the turn")
    }

    @Test
    fun silenceTimesOutAsNoSpeech() {
        val e = SpeechEndpointer()
        assertEquals(SpeechEndpointer.Decision.CONTINUE, e.feed(quiet, 69))
        assertEquals(SpeechEndpointer.Decision.NO_SPEECH, e.accept(quiet))
        assertFalse(e.heardSpeech)
    }

    @Test
    fun aSingleClickIsNotSpeech() {
        val e = SpeechEndpointer()
        e.accept(speech) // 100 ms
        e.feed(quiet, 20)
        assertFalse(e.heardSpeech)
    }

    @Test
    fun longSpeechIsCutAtTheLimit() {
        val e = SpeechEndpointer(maxUtteranceMs = 3_000)
        assertEquals(SpeechEndpointer.Decision.CONTINUE, e.feed(speech, 29))
        assertEquals(SpeechEndpointer.Decision.END, e.accept(speech))
    }

    @Test
    fun steadyLoudBackgroundIsLearned() {
        // A fan/TV at a steady level above the absolute minimum: after learning it, only louder speech counts.
        val hum = ShortArray(VoiceAudio.CHUNK_SAMPLES) { if (it % 2 == 0) 500 else -500 }
        val e = SpeechEndpointer(noSpeechTimeoutMs = 60_000, speechStartMs = 200)
        e.feed(hum, 1) // first chunk counts as loud against the initial guess
        e.feed(quiet, 30) // then the room is learned from quiet chunks
        assertFalse(e.heardSpeech)
    }

    @Test
    fun pcmIsLittleEndian() {
        assertEquals(listOf<Byte>(0x34, 0x12, 0xFF.toByte(), 0xFF.toByte()), shortArrayOf(0x1234, -1).toLittleEndianBytes().toList())
    }
}
