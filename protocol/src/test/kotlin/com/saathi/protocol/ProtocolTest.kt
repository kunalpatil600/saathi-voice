package com.saathi.protocol

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProtocolTest {

    @Test
    fun clientMessagesRoundTrip() {
        val messages = listOf(
            Hello(PROTOCOL_VERSION, "dev-1", "0.1.0", 34, "hi-IN"),
            UtteranceStart("u1", AudioCodec.PCM16, 16_000, UtteranceTrigger.WAKE_WORD),
            UtteranceEnd("u1"),
            UserText("WhatsApp kholo"),
            ActionResult("r1", ActionStatus.OK),
            Cancel,
        )
        for (m in messages) assertEquals(m, decodeClient(encodeClient(m)))
    }

    @Test
    fun serverMessagesRoundTrip() {
        val messages = listOf(
            HelloAck("s1"),
            StateChanged(MayaState.LISTENING, "सुन रही हूँ…"),
            Transcript("u1", "व्हाट्सऐप खोलो", "hi-IN"),
            Say("say1", "ठीक है", "hi-IN", AudioCodec.PCM16, 22_050),
            SayEnd("say1"),
            Reply("u1", "ठीक है, व्हाट्सऐप खोल रही हूँ।", "hi-IN"),
            ActionRequest("r1", OpenApp("WhatsApp", appKey = "whatsapp")),
            ActionRequest("r2", CallContact("रमेश")),
            ActionRequest("r3", Navigate("रेलवे स्टेशन")),
            ActionRequest("r4", YouTubeSearch("किशोर कुमार के गाने")),
            ActionRequest("r5", WhatsAppMessage("Ramesh", "main aa raha hoon")),
            ServerError("stt_failed", "माफ़ कीजिए, एक बार फिर बोलिए"),
        )
        for (m in messages) assertEquals(m, decodeServer(encodeServer(m)))
    }

    @Test
    fun usesTypeDiscriminator() {
        val json = encodeServer(StateChanged(MayaState.DONE, "हो गया!"))
        assertTrue(json.contains("\"type\":\"state\""), json)
        assertTrue(json.contains("\"state\":\"done\""), json)
    }

    @Test
    fun audioFrameRoundTrip() {
        val payload = ByteArray(640) { it.toByte() }
        val decoded = AudioFrame.decode(AudioFrame(AudioFrame.Kind.MIC, "u-42", payload).encode())
        assertEquals(AudioFrame.Kind.MIC, decoded.kind)
        assertEquals("u-42", decoded.streamId)
        assertContentEquals(payload, decoded.payload)
    }

    @Test
    fun knownAppsAreFoundInEitherScript() {
        assertEquals("whatsapp", KnownApps.find(normalizeSpeech("व्हाट्सऐप खोलो"))?.key)
        assertEquals("whatsapp", KnownApps.find(normalizeSpeech("Open WhatsApp."))?.key)
        assertEquals("phonepe", KnownApps.find(normalizeSpeech("phone pe kholo"))?.key, "longest alias wins")
        assertEquals("phone", KnownApps.find(normalizeSpeech("फ़ोन खोलो"))?.key, "nukta ignored")
        assertEquals(null, KnownApps.find(normalizeSpeech("flipkart kholo")))
    }

    @Test
    fun voiceMessagesRoundTrip() {
        val ask = SayThis("s1", "व्हाट्सऐप में \"Send\" दबाऊँ?")
        assertEquals(ask, decodeClient(encodeClient(ask)))
        val say = Say("s1", "ठीक है", "hi-IN", AudioCodec.PCM16, 22_050)
        assertEquals(say, decodeServer(encodeServer(say)))
        val frame = AudioFrame(AudioFrame.Kind.TTS, "s1", byteArrayOf(1, 2, 3)).encode()
        val back = AudioFrame.decode(frame)
        assertEquals(AudioFrame.Kind.TTS, back.kind)
        assertEquals("s1", back.streamId)
    }
}
