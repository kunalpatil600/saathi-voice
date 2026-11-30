package com.saathi.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger

/** Plays Maya's voice (PCM16 mono from the backend), one line after another. A fake in tests. */
interface Speaker {
    /** True while a line is playing or waiting to play. */
    val busy: Boolean

    /** Called (on a background thread) each time the last queued line has finished or was stopped. */
    var onIdle: () -> Unit

    /** Plays [pcm16] after the lines already queued. */
    fun play(pcm16: ByteArray, sampleRateHz: Int)

    /** Silence at once: the playing line stops and the queued ones are dropped. */
    fun stop()

    fun close() = Unit

    /** No sound at all (no audio output, or tests that don't care). */
    object Silent : Speaker {
        override val busy = false
        override var onIdle: () -> Unit = {}
        override fun play(pcm16: ByteArray, sampleRateHz: Int) = Unit
        override fun stop() = Unit
    }
}

/**
 * [Speaker] on an [AudioTrack], as the assistant's voice: other sound (a YouTube video) is ducked while Maya
 * speaks and comes back after. Lines play on one worker thread, in order.
 */
class AudioTrackSpeaker(context: Context) : Speaker {

    private class Clip(val pcm16: ByteArray, val sampleRateHz: Int, val generation: Int)

    private val audio = context.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .build()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "maya-voice") }
    private val clips = LinkedBlockingQueue<Clip>()
    /** Lines queued or playing. */
    private val pending = AtomicInteger(0)
    /** Bumped by [stop]: clips of an older generation are skipped. */
    @Volatile private var generation = 0
    @Volatile private var track: AudioTrack? = null

    override val busy: Boolean get() = pending.get() > 0
    override var onIdle: () -> Unit = {}

    override fun play(pcm16: ByteArray, sampleRateHz: Int) {
        if (pcm16.isEmpty()) return
        pending.incrementAndGet()
        clips.add(Clip(pcm16, sampleRateHz, generation))
        worker.execute { playNext() }
    }

    override fun stop() {
        generation++
        val dropped = clips.size
        clips.clear()
        track?.let { runCatching { it.pause(); it.flush() } }
        // The playing clip ends on its own thread; the dropped ones never start.
        if (dropped > 0 && pending.addAndGet(-dropped) <= 0) {
            pending.set(0)
            onIdle()
        }
    }

    override fun close() {
        stop()
        worker.shutdownNow()
    }

    private fun playNext() {
        val clip = clips.poll() ?: return
        try {
            if (clip.generation == generation) playClip(clip)
        } catch (e: RuntimeException) {
            Log.w(TAG, "voice line not played", e)
        } finally {
            if (pending.decrementAndGet() <= 0) {
                pending.set(0)
                audio.abandonAudioFocusRequest(focus)
                onIdle()
            }
        }
    }

    private fun playClip(clip: Clip) {
        audio.requestAudioFocus(focus)
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(clip.sampleRateHz)
            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
            .build()
        val minBuffer = AudioTrack.getMinBufferSize(clip.sampleRateHz, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minBuffer * 2, 8_192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        try {
            t.play()
            var at = 0
            while (at < clip.pcm16.size && clip.generation == generation) {
                val n = t.write(clip.pcm16, at, minOf(WRITE_BYTES, clip.pcm16.size - at))
                if (n <= 0) break
                at += n
            }
            // Writing returns before the sound is out: wait for the last frame to be played.
            val frames = at / 2
            val limit = System.currentTimeMillis() + frames * 1000L / clip.sampleRateHz + END_SLACK_MS
            while (clip.generation == generation && t.playbackHeadPosition < frames && System.currentTimeMillis() < limit) {
                Thread.sleep(POLL_MS)
            }
        } finally {
            track = null
            runCatching { t.stop() }
            t.release()
        }
    }

    private companion object {
        const val TAG = "MayaVoice"
        const val WRITE_BYTES = 8_192
        const val POLL_MS = 20L
        const val END_SLACK_MS = 500L
    }
}
