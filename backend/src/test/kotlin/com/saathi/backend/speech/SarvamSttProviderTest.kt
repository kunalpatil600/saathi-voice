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
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SarvamSttProviderTest {

    private val json = headersOf(HttpHeaders.ContentType, "application/json")
    private val pcm = ByteArray(16_000) { it.toByte() } // 0.5 s

    private fun provider(engine: MockEngine) =
        SarvamSttProvider(HttpClient(engine), SarvamConfig(apiKey = "test-key", baseUrl = "https://sarvam.test"))

    @Test
    fun sendsWavMultipartAndParsesTranscript() = runBlocking {
        var body = ""
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("https://sarvam.test/speech-to-text", request.url.toString())
            assertEquals("test-key", request.headers["api-subscription-key"])
            body = String(request.body.toByteArray(), Charsets.ISO_8859_1)
            respond(
                """{"request_id":"r1","transcript":" यूट्यूब पर गाना चलाओ ","language_code":"hi-IN","language_probability":0.97}""",
                HttpStatusCode.OK, json,
            )
        }
        val result = provider(engine).transcribe(pcm, 16_000, languageHint = null)

        assertEquals("यूट्यूब पर गाना चलाओ", result.text)
        assertEquals("hi-IN", result.language)
        assertTrue("name=\"file\"" in body && "filename=\"utterance.wav\"" in body, "audio sent as a file part")
        assertTrue("RIFF" in body && "WAVE" in body, "audio is WAV")
        assertTrue(body.contains("name=\"model\"") && body.contains("saaras:v4"))
        assertTrue(body.contains("name=\"language_code\"") && body.contains("unknown"), "auto-detect without a hint")
    }

    @Test
    fun languageHintIsPassedThrough() = runBlocking {
        var body = ""
        val engine = MockEngine { request ->
            body = String(request.body.toByteArray(), Charsets.ISO_8859_1)
            respond("""{"transcript":"ok","language_code":"mr-IN"}""", HttpStatusCode.OK, json)
        }
        provider(engine).transcribe(pcm, 16_000, languageHint = "mr-IN")
        assertTrue("mr-IN" in body)
    }

    @Test
    fun errorsAreMappedToFailureKinds() = runBlocking {
        suspend fun failureFor(status: HttpStatusCode): SttFailure {
            val engine = MockEngine {
                respond("""{"error":{"message":"m","code":"c","request_id":"r"}}""", status, json)
            }
            return assertFailsWith<SttException> { provider(engine).transcribe(pcm, 16_000, null) }.failure
        }
        assertEquals(SttFailure.REJECTED_AUDIO, failureFor(HttpStatusCode.BadRequest))
        assertEquals(SttFailure.REJECTED_AUDIO, failureFor(HttpStatusCode.UnprocessableEntity))
        assertEquals(SttFailure.UNAVAILABLE, failureFor(HttpStatusCode.Forbidden))
        assertEquals(SttFailure.UNAVAILABLE, failureFor(HttpStatusCode.TooManyRequests))
        assertEquals(SttFailure.UNAVAILABLE, failureFor(HttpStatusCode.ServiceUnavailable))
    }

    @Test
    fun networkFailureIsUnavailable() = runBlocking {
        val engine = MockEngine { throw IOException("no route") }
        val e = assertFailsWith<SttException> { provider(engine).transcribe(pcm, 16_000, null) }
        assertEquals(SttFailure.UNAVAILABLE, e.failure)
    }

    @Test
    fun unexpectedBodyIsUnavailable() = runBlocking {
        val engine = MockEngine { respond("<html>gateway</html>", HttpStatusCode.OK) }
        val e = assertFailsWith<SttException> { provider(engine).transcribe(pcm, 16_000, null) }
        assertEquals(SttFailure.UNAVAILABLE, e.failure)
    }

    @Test
    fun wavHeaderDescribes16kMonoPcm16() {
        val wav = pcm16ToWav(pcm, 16_000)
        assertEquals(44 + pcm.size, wav.size)
        val header = ByteBuffer.wrap(wav, 0, 44).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals("RIFF", String(wav, 0, 4))
        assertEquals(36 + pcm.size, header.getInt(4))
        assertEquals(1.toShort(), header.getShort(20))     // PCM
        assertEquals(1.toShort(), header.getShort(22))     // mono
        assertEquals(16_000, header.getInt(24))
        assertEquals(32_000, header.getInt(28))            // byte rate
        assertEquals(16.toShort(), header.getShort(34))    // bits
        assertEquals(pcm.size, header.getInt(40))
    }
}
