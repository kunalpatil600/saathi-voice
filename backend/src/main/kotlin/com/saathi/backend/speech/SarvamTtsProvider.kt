package com.saathi.backend.speech

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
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
import java.io.IOException
import java.util.Base64

/**
 * Maya's voice through Sarvam's text-to-speech REST API (`POST /text-to-speech`, Bulbul). Asks for a 16-bit WAV
 * and returns its PCM. Errors become [TtsException]; the caller then shows the line without sound.
 */
class SarvamTtsProvider(
    private val http: HttpClient,
    private val config: SarvamConfig,
) : TtsProvider {

    override suspend fun synthesize(text: String, language: String): TtsAudio {
        val request = SarvamTtsRequest(
            text = text.take(MAX_CHARS),
            languageCode = SarvamLanguages.forTts(language),
            model = config.ttsModel,
            speaker = config.ttsSpeaker,
            pace = config.ttsPace,
            temperature = config.ttsTemperature,
            speechSampleRate = config.ttsSampleRateHz,
        )
        val response = try {
            http.post("${config.baseUrl.trimEnd('/')}/text-to-speech") {
                header("api-subscription-key", config.apiKey)
                contentType(ContentType.Application.Json)
                setBody(json.encodeToString(request))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpRequestTimeoutException) {
            throw TtsException("Sarvam TTS timed out", e)
        } catch (e: IOException) {
            throw TtsException("Sarvam TTS unreachable: ${e.message}", e)
        }
        val body = response.bodyAsText()
        if (response.status != HttpStatusCode.OK) {
            val error = runCatching { json.decodeFromString<SarvamErrorBody>(body).error }.getOrNull()
            log.warn("Sarvam TTS {} code={} request={} message={}", response.status.value, error?.code, error?.requestId, error?.message)
            throw TtsException("Sarvam TTS HTTP ${response.status.value} ${error?.code.orEmpty()}")
        }
        val audio = try {
            val parsed = json.decodeFromString<SarvamTtsResponse>(body)
            val wav = Base64.getDecoder().decode(parsed.audios.first())
            wavToPcm16(wav)
        } catch (e: Exception) {
            throw TtsException("Unexpected Sarvam TTS response", e)
        }
        return TtsAudio(audio.bytes, audio.sampleRateHz)
    }

    private companion object {
        val log = LoggerFactory.getLogger(SarvamTtsProvider::class.java)
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
        /** Sarvam's limit per request. Maya's spoken lines are much shorter ([Speakable]). */
        const val MAX_CHARS = 2_500
    }
}

/** The languages Sarvam's Bulbul voices speak. Anything else is spoken as Hindi. */
object SarvamLanguages {
    private val supported = setOf("bn-IN", "en-IN", "gu-IN", "hi-IN", "kn-IN", "ml-IN", "mr-IN", "od-IN", "pa-IN", "ta-IN", "te-IN")

    fun forTts(language: String?): String {
        val tag = language?.trim().orEmpty()
        if (tag in supported) return tag
        // STT may say "or-IN" for Odia, or give only the language ("ta").
        val base = tag.substringBefore('-').lowercase()
        if (base == "or") return "od-IN"
        return supported.firstOrNull { it.startsWith("$base-") } ?: "hi-IN"
    }
}

@Serializable
internal data class SarvamTtsRequest(
    val text: String,
    @SerialName("language_code") val languageCode: String,
    val model: String,
    val speaker: String,
    val pace: Double,
    val temperature: Double,
    @SerialName("speech_sample_rate") val speechSampleRate: Int,
    @SerialName("output_audio_codec") val outputAudioCodec: String = "wav",
    /** Reads English words, numbers and dates the way people say them ("₹250", "10:30"). */
    @SerialName("enable_preprocessing") val enablePreprocessing: Boolean = true,
)

@Serializable
internal data class SarvamTtsResponse(
    val audios: List<String> = emptyList(),
    @SerialName("request_id") val requestId: String? = null,
)
