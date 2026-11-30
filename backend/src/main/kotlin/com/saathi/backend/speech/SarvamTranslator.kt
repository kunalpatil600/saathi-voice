package com.saathi.backend.speech

import io.ktor.client.HttpClient
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

/** Turns one of Maya's built-in lines (written in Hindi) into the user's language. */
interface Translator {
    /** [text] in [to]; the text unchanged when [from] is [to] or the translation fails. */
    suspend fun translate(text: String, from: String, to: String): String
}

/**
 * Sarvam's translate API (`POST /translate`, Mayura): spoken style, with a woman speaking, so Maya's lines keep
 * her feminine verbs ("देखती हूँ" → "बघते"). Any failure gives back the line as it was.
 */
class SarvamTranslator(
    private val http: HttpClient,
    private val config: SarvamConfig,
) : Translator {

    override suspend fun translate(text: String, from: String, to: String): String {
        val source = SarvamLanguages.forTts(from)
        val target = SarvamLanguages.forTts(to)
        if (source == target || text.isBlank()) return text
        val request = SarvamTranslateRequest(text.take(MAX_CHARS), source, target, config.translateModel)
        return try {
            val response = http.post("${config.baseUrl.trimEnd('/')}/translate") {
                header("api-subscription-key", config.apiKey)
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(request))
            }
            val body = response.bodyAsText()
            if (response.status != HttpStatusCode.OK) {
                val error = runCatching { json.decodeFromString<SarvamErrorBody>(body).error }.getOrNull()
                log.warn("Sarvam translate {} code={} request={}", response.status.value, error?.code, error?.requestId)
                return text
            }
            json.decodeFromString<SarvamTranslateResponse>(body).translatedText.trim().ifEmpty { text }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("Sarvam translate failed: {}", e.message)
            text
        }
    }

    private companion object {
        val log = LoggerFactory.getLogger(SarvamTranslator::class.java)
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        /** Mayura's limit per request. */
        const val MAX_CHARS = 1_000
    }
}

/** Keeps translated lines: Maya's fixed lines come back again and again, and each translation is a paid call. */
class CachingTranslator(
    private val inner: Translator,
    private val maxEntries: Int = 500,
) : Translator {
    private val cache = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > maxEntries
    }

    override suspend fun translate(text: String, from: String, to: String): String {
        val key = "$from|$to|$text"
        synchronized(cache) { cache[key] }?.let { return it }
        val out = inner.translate(text, from, to)
        if (out != text) synchronized(cache) { cache[key] = out }
        return out
    }
}

@Serializable
internal data class SarvamTranslateRequest(
    val input: String,
    @SerialName("source_language_code") val sourceLanguageCode: String,
    @SerialName("target_language_code") val targetLanguageCode: String,
    val model: String,
    val mode: String = "modern-colloquial",
    @SerialName("speaker_gender") val speakerGender: String = "Female",
)

@Serializable
internal data class SarvamTranslateResponse(
    @SerialName("translated_text") val translatedText: String = "",
)
