package com.saathi.backend.speech

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SarvamTtsProviderTest {

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val pcm = ByteArray(4_410) { (it % 50).toByte() }

    private fun provider(engine: MockEngine) =
        SarvamTtsProvider(HttpClient(engine), SarvamConfig(apiKey = "test-key", baseUrl = "https://sarvam.test"))

    @Test
    fun asksForMayasVoiceAndReturnsThePcm() = runBlocking {
        var body = ""
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("https://sarvam.test/text-to-speech", request.url.toString())
            assertEquals("test-key", request.headers["api-subscription-key"])
            body = String(request.body.toByteArray(), Charsets.UTF_8)
            val wav = Base64.getEncoder().encodeToString(pcm16ToWav(pcm, 22_050))
            respond("""{"request_id":"r1","audios":["$wav"]}""", HttpStatusCode.OK, json)
        }
        val audio = provider(engine).synthesize("ठीक है, व्हाट्सऐप खोल रही हूँ।", "ta-IN")
        assertContentEquals(pcm, audio.pcm16)
        assertEquals(22_050, audio.sampleRateHz)
        val sent = Json.parseToJsonElement(body).jsonObject
        assertEquals("ठीक है, व्हाट्सऐप खोल रही हूँ।", sent["text"]!!.jsonPrimitive.content)
        assertEquals("ta-IN", sent["language_code"]!!.jsonPrimitive.content)
        assertEquals("bulbul:v3", sent["model"]!!.jsonPrimitive.content)
        assertEquals("ishita", sent["speaker"]!!.jsonPrimitive.content)
        assertEquals("wav", sent["output_audio_codec"]!!.jsonPrimitive.content)
    }

    @Test
    fun anErrorIsATtsExceptionNotACrash() = runBlocking {
        val engine = MockEngine {
            respond("""{"error":{"message":"quota","code":"insufficient_quota_error"}}""", HttpStatusCode.TooManyRequests, json)
        }
        assertFailsWith<TtsException> { provider(engine).synthesize("नमस्ते", "hi-IN") }
        val garbage = MockEngine { respond("""{"audios":["not base64!!"]}""", HttpStatusCode.OK, json) }
        assertFailsWith<TtsException> { provider(garbage).synthesize("नमस्ते", "hi-IN") }
        Unit
    }

    @Test
    fun languagesMapToBulbuls() {
        assertEquals("hi-IN", SarvamLanguages.forTts("hi-IN"))
        assertEquals("od-IN", SarvamLanguages.forTts("or-IN"))
        assertEquals("ta-IN", SarvamLanguages.forTts("ta"))
        assertEquals("hi-IN", SarvamLanguages.forTts("fr-FR"))
        assertEquals("hi-IN", SarvamLanguages.forTts(null))
    }

    @Test
    fun wavWithExtraChunksIsRead() {
        val list = ByteBuffer.allocate(8 + 4).order(ByteOrder.LITTLE_ENDIAN)
            .put("LIST".toByteArray()).putInt(4).put("INFO".toByteArray()).array()
        val plain = pcm16ToWav(pcm, 16_000)
        // RIFF header + fmt chunk (36 bytes), then LIST, then data.
        val withList = plain.copyOfRange(0, 36) + list + plain.copyOfRange(36, plain.size)
        val read = wavToPcm16(withList)
        assertContentEquals(pcm, read.bytes)
        assertEquals(16_000, read.sampleRateHz)
        assertFailsWith<IllegalArgumentException> { wavToPcm16(ByteArray(10)) }
    }

    @Test
    fun longAnswersAreSpokenInPart() {
        assertEquals("ठीक है।", Speakable.of("  ठीक   है। "))
        val long = (1..30).joinToString(" ") { "यह वाक्य संख्या $it है।" }
        val spoken = Speakable.of(long)
        assertTrue(spoken.length <= 320 && spoken.endsWith("।"), spoken)
        assertTrue(long.startsWith(spoken))
    }

    @Test
    fun shortLinesAreSynthesisedOnce() = runBlocking {
        var calls = 0
        val inner = object : TtsProvider {
            override suspend fun synthesize(text: String, language: String): TtsAudio { calls++; return TtsAudio(pcm, 22_050) }
        }
        val cached = CachingTtsProvider(inner)
        repeat(3) { cached.synthesize("ठीक है।", "hi-IN") }
        cached.synthesize("ठीक है।", "mr-IN")
        assertEquals(2, calls, "once per language")
        val long = "क".repeat(200)
        repeat(2) { cached.synthesize(long, "hi-IN") }
        assertEquals(4, calls, "long one-off lines are not kept")
    }
}
