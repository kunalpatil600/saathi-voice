package com.saathi.app.voice

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log

/** Delivers 100 ms chunks of 16 kHz mono PCM16 on a background thread. */
interface Microphone {
    /** Returns false if the microphone could not be opened (permission revoked, busy, broken). */
    fun start(onChunk: (ShortArray) -> Unit): Boolean
    fun stop()
}

class AndroidMicrophone : Microphone {
    @Volatile private var running = false
    private var thread: Thread? = null
    private var effects: List<AudioEffect> = emptyList()

    /**
     * Echo cancelling and noise suppression where the phone offers them, so "Hey Maya" is still heard
     * while another app (YouTube, a call ringing) plays through the speaker.
     */
    private fun attachEffects(session: Int): List<AudioEffect> {
        val attached = mutableListOf<AudioEffect>()
        if (AcousticEchoCanceler.isAvailable()) {
            runCatching { AcousticEchoCanceler.create(session)?.apply { enabled = true } }.getOrNull()?.let(attached::add)
        }
        if (NoiseSuppressor.isAvailable()) {
            runCatching { NoiseSuppressor.create(session)?.apply { enabled = true } }.getOrNull()?.let(attached::add)
        }
        Log.i(TAG, "mic effects: echo cancel ${AcousticEchoCanceler.isAvailable()}, noise suppress ${NoiseSuppressor.isAvailable()}, attached ${attached.size}")
        return attached
    }

    private fun rms(samples: ShortArray): Double {
        var sum = 0.0
        for (s in samples) sum += s.toDouble() * s
        return Math.sqrt(sum / samples.size)
    }

    private fun dbfs(rms: Double) = if (rms <= 0.0) -99.0 else 20 * Math.log10(rms / Short.MAX_VALUE)

    @SuppressLint("MissingPermission") // the caller only starts the mic after RECORD_AUDIO is granted
    override fun start(onChunk: (ShortArray) -> Unit): Boolean {
        if (running) return true
        val minBuffer = AudioRecord.getMinBufferSize(
            VoiceAudio.SAMPLE_RATE_HZ, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuffer <= 0) return false
        val record = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, // tuned for speech recognition, no heavy AGC
                VoiceAudio.SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuffer, VoiceAudio.CHUNK_SAMPLES * 2 * 4),
            )
        } catch (e: Exception) {
            Log.w(TAG, "AudioRecord unavailable", e)
            return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }
        effects = attachEffects(record.audioSessionId)
        try {
            record.startRecording()
        } catch (e: Exception) {
            Log.w(TAG, "startRecording failed", e)
            record.release()
            return false
        }
        running = true
        thread = Thread({
            val buffer = ShortArray(VoiceAudio.CHUNK_SAMPLES)
            var chunks = 0
            var loudest = 0.0
            try {
                while (running) {
                    var filled = 0
                    while (filled < buffer.size && running) {
                        val n = record.read(buffer, filled, buffer.size - filled)
                        if (n < 0) {
                            running = false
                            break
                        }
                        filled += n
                    }
                    if (filled == buffer.size) {
                        onChunk(buffer.copyOf())
                        // Diagnostics only: the loudest level in each ~10 s, never the audio itself.
                        loudest = maxOf(loudest, rms(buffer))
                        if (++chunks % LEVEL_EVERY_CHUNKS == 0) {
                            Log.i(TAG, "mic level max %.0f dBFS over 10 s".format(dbfs(loudest)))
                            loudest = 0.0
                        }
                    }
                }
            } finally {
                runCatching { record.stop() }
                effects.forEach { runCatching { it.release() } }
                record.release()
            }
        }, "saathi-mic").apply { start() }
        return true
    }

    override fun stop() {
        running = false
        thread?.join(500)
        thread = null
    }

    private companion object {
        const val TAG = "SaathiMic"
        const val LEVEL_EVERY_CHUNKS = 100
    }
}
