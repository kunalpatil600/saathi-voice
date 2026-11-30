package com.saathi.app.voice

import android.media.AudioManager
import android.media.ToneGenerator

/** Short sounds so the user knows when Maya starts and stops listening (spoken replies come with TTS). */
interface Cues {
    fun listening()
    fun stoppedListening()
    fun close()
}

class ToneCues : Cues {
    private val tones = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 70) }.getOrNull()

    override fun listening() {
        tones?.startTone(ToneGenerator.TONE_PROP_BEEP, 120)
    }

    override fun stoppedListening() {
        tones?.startTone(ToneGenerator.TONE_PROP_ACK, 150)
    }

    override fun close() {
        tones?.release()
    }
}
