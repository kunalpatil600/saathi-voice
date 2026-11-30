package com.saathi.backend.session

import com.saathi.backend.speech.TtsAudio
import com.saathi.backend.speech.TtsException
import com.saathi.backend.speech.TtsProvider
import com.saathi.protocol.AudioFrame
import com.saathi.protocol.Say
import com.saathi.protocol.SayEnd
import com.saathi.protocol.ServerMessage
import com.saathi.protocol.TaskQuestion
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MayaVoiceTest {

    private class Sent {
        val log = mutableListOf<String>()
        fun text(m: ServerMessage) {
            log += when (m) {
                is Say -> "say:${m.sayId}:${m.text}"
                is SayEnd -> "end:${m.sayId}"
                is TaskQuestion -> "question:${m.text}"
                else -> m::class.simpleName!!
            }
        }
        fun audio(bytes: ByteArray) {
            val frame = AudioFrame.decode(bytes)
            assertEquals(AudioFrame.Kind.TTS, frame.kind)
            log += "audio:${frame.streamId}:${frame.payload.size}"
        }
    }

    private val audio = TtsAudio(ByteArray(40_000), 22_050)
    private fun tts(fail: Boolean = false) = object : TtsProvider {
        override suspend fun synthesize(text: String, language: String): TtsAudio = if (fail) throw TtsException("down") else audio
    }

    private fun TestScope.voice(tts: TtsProvider?, sent: Sent, allow: Boolean = true): MayaVoice {
        var n = 0
        return MayaVoice(backgroundScope, tts, { allow }, { sent.text(it) }, { sent.audio(it) }, newId = { "s${++n}" })
    }

    @Test
    fun linesAreSpokenInOrderWithTheirAudio() = runTest {
        val sent = Sent()
        val voice = voice(tts(), sent)
        voice.say("एक", "hi-IN")
        voice.say("दो", "hi-IN")
        runCurrent()
        assertEquals(
            listOf("say:s1:एक", "audio:s1:16384", "audio:s1:16384", "audio:s1:7232", "end:s1", "say:s2:दो", "audio:s2:16384", "audio:s2:16384", "audio:s2:7232", "end:s2"),
            sent.log,
        )
    }

    @Test
    fun aQuestionComesAfterItsSound() = runTest {
        val sent = Sent()
        val voice = voice(tts(), sent)
        voice.sayThen("कौन से रमेश?", "hi-IN", TaskQuestion("t1", "कौन से रमेश?"))
        runCurrent()
        assertEquals("end:s1", sent.log[sent.log.size - 2])
        assertEquals("question:कौन से रमेश?", sent.log.last())
    }

    @Test
    fun withoutAVoiceNothingWaits() = runTest {
        val sent = Sent()
        val voice = voice(null, sent)
        voice.say("एक", "hi-IN")
        voice.sayThen("कौन?", "hi-IN", TaskQuestion("t1", "कौन?"))
        voice.sayFor("p1", "भेजूँ?", "hi-IN")
        runCurrent()
        assertEquals(listOf("question:कौन?", "end:p1"), sent.log, "the phone still hears say.end for its own line")
    }

    @Test
    fun aFailedOrRefusedLineIsOnlyShown() = runTest {
        val failed = Sent()
        voice(tts(fail = true), failed).apply { sayFor("p1", "भेजूँ?", "hi-IN"); say("एक", "hi-IN") }
        runCurrent()
        assertEquals(listOf("end:p1"), failed.log)

        val limited = Sent()
        voice(tts(), limited, allow = false).sayThen("कौन?", "hi-IN", TaskQuestion("t1", "कौन?"))
        runCurrent()
        assertEquals(listOf("question:कौन?"), limited.log)
    }

    @Test
    fun quietDropsWhatIsNotSpokenYet() = runTest {
        val sent = Sent()
        val voice = voice(tts(), sent)
        voice.say("एक", "hi-IN")
        voice.sayFor("p1", "भेजूँ?", "hi-IN")
        voice.sayThen("कौन?", "hi-IN", TaskQuestion("t1", "कौन?"))
        voice.quiet() // before the worker ran
        runCurrent()
        assertTrue(sent.log.none { it.startsWith("say:") }, sent.log.toString())
        assertEquals(listOf("end:p1", "question:कौन?"), sent.log)
    }
}
