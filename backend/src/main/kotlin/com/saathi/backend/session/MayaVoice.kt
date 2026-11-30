package com.saathi.backend.session

import com.saathi.backend.speech.Speakable
import com.saathi.backend.speech.TtsException
import com.saathi.backend.speech.TtsProvider
import com.saathi.protocol.AudioCodec
import com.saathi.protocol.AudioFrame
import com.saathi.protocol.Say
import com.saathi.protocol.SayEnd
import com.saathi.protocol.ServerMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.UUID

/**
 * Maya's voice in one session: her lines are spoken one after another, in the order they were shown, each as
 * `say` + PCM16 audio frames + `say.end`. Synthesis runs on its own queue, so showing a line never waits for its
 * sound. Without a [tts] provider, or past the user's rate ([allow]), lines are only shown.
 */
internal class MayaVoice(
    scope: CoroutineScope,
    private val tts: TtsProvider?,
    /** Whether one more spoken line fits the user's rate (each one is a paid call). */
    private val allow: () -> Boolean,
    private val sendText: suspend (ServerMessage) -> Unit,
    private val sendAudio: suspend (ByteArray) -> Unit,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    /**
     * [then]: a message to send once the line has been spoken (a question: the phone listens only after it).
     * [mustEnd]: the phone asked for this line ([com.saathi.protocol.SayThis]) and waits for its `say.end`.
     */
    private class Line(val sayId: String, val text: String, val language: String, val then: ServerMessage?, val mustEnd: Boolean)

    private val queue = Channel<Line>(Channel.UNLIMITED)
    private val worker = scope.launch { for (line in queue) speak(line) }

    val enabled: Boolean get() = tts != null

    /** Speaks [text] after the lines before it. */
    fun say(text: String, language: String) {
        if (tts == null || text.isBlank()) return
        queue.trySend(Line(newId(), text, language, then = null, mustEnd = false))
    }

    /** Speaks [text], then sends [message]; without a voice, sends [message] at once. */
    suspend fun sayThen(text: String, language: String, message: ServerMessage) {
        if (tts == null) return sendText(message)
        queue.send(Line(newId(), text, language, then = message, mustEnd = false))
    }

    /** A line the phone asked for under [sayId]; it always gets its `say.end`, with or without sound. */
    suspend fun sayFor(sayId: String, text: String, language: String) {
        if (tts == null || text.isBlank()) return sendText(SayEnd(sayId))
        queue.send(Line(sayId, text, language, then = null, mustEnd = true))
    }

    /** The user is speaking or stopped the task: lines not yet spoken are dropped (their messages still go). */
    suspend fun quiet() {
        while (true) {
            val line = queue.tryReceive().getOrNull() ?: break
            if (line.mustEnd) sendText(SayEnd(line.sayId))
            line.then?.let { sendText(it) }
        }
    }

    fun close() {
        queue.close()
        worker.cancel()
    }

    private suspend fun speak(line: Line) {
        val spoken = Speakable.of(line.text)
        var sent = false
        if (tts != null && spoken.isNotEmpty() && allow()) {
            try {
                val started = System.currentTimeMillis()
                val audio = tts.synthesize(spoken, line.language)
                sendText(Say(line.sayId, spoken, line.language, AudioCodec.PCM16, audio.sampleRateHz))
                var at = 0
                while (at < audio.pcm16.size) {
                    val end = minOf(at + CHUNK_BYTES, audio.pcm16.size)
                    sendAudio(AudioFrame(AudioFrame.Kind.TTS, line.sayId, audio.pcm16.copyOfRange(at, end)).encode())
                    at = end
                }
                sendText(SayEnd(line.sayId))
                sent = true
                log.info("say chars={} audioMs={} tookMs={}", spoken.length, audio.pcm16.size * 500L / audio.sampleRateHz, System.currentTimeMillis() - started)
            } catch (e: CancellationException) {
                throw e
            } catch (e: TtsException) {
                log.warn("say failed: {}", e.message)
            }
        }
        if (!sent && line.mustEnd) sendText(SayEnd(line.sayId))
        line.then?.let { sendText(it) }
    }

    private companion object {
        val log = LoggerFactory.getLogger(MayaVoice::class.java)
        /** About a third of a second of 22 kHz audio per frame: small frames, steady flow. */
        const val CHUNK_BYTES = 16 * 1024
    }
}
