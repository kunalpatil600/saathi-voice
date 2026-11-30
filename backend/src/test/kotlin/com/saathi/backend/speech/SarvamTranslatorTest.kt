package com.saathi.backend.speech

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals

class SarvamTranslatorTest {

    private val json = headersOf(HttpHeaders.ContentType, "application/json")

    private fun translator(engine: MockEngine) =
        SarvamTranslator(HttpClient(engine), SarvamConfig(apiKey = "test-key", baseUrl = "https://sarvam.test"))

    @Test
    fun translatesAsAWomanSpeaking() = runBlocking {
        var body = ""
        val engine = MockEngine { request ->
            assertEquals("https://sarvam.test/translate", request.url.toString())
            assertEquals("test-key", request.headers["api-subscription-key"])
            body = String(request.body.toByteArray(), Charsets.UTF_8)
            respond("""{"request_id":"r1","translated_text":"ठीक आहे, बघते. ","source_language_code":"hi-IN"}""", HttpStatusCode.OK, json)
        }
        assertEquals("ठीक आहे, बघते.", translator(engine).translate("ठीक है, देखती हूँ।", "hi-IN", "mr-IN"))
        val sent = Json.parseToJsonElement(body).jsonObject
        assertEquals("hi-IN", sent["source_language_code"]!!.jsonPrimitive.content)
        assertEquals("mr-IN", sent["target_language_code"]!!.jsonPrimitive.content)
        assertEquals("mayura:v1", sent["model"]!!.jsonPrimitive.content)
        assertEquals("Female", sent["speaker_gender"]!!.jsonPrimitive.content)
    }

    @Test
    fun sameLanguageOrAFailureKeepsTheLine() = runBlocking {
        var calls = 0
        val failing = MockEngine { calls++; respond("""{"error":{"code":"quota"}}""", HttpStatusCode.TooManyRequests, json) }
        assertEquals("नमस्ते", translator(failing).translate("नमस्ते", "hi-IN", "hi-IN"))
        assertEquals(0, calls)
        assertEquals("नमस्ते", translator(failing).translate("नमस्ते", "hi-IN", "ta-IN"))
        assertEquals(1, calls)
    }

    @Test
    fun aLineIsTranslatedOnce() = runBlocking {
        var calls = 0
        val inner = object : Translator {
            override suspend fun translate(text: String, from: String, to: String): String { calls++; return "OK" }
        }
        val cached = CachingTranslator(inner)
        repeat(3) { assertEquals("OK", cached.translate("ठीक है।", "hi-IN", "en-IN")) }
        assertEquals(1, calls)
    }
}
