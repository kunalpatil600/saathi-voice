package com.saathi.backend.speech

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.IOException

/**
 * Sarvam settings. Defaults follow Sarvam's docs (Nov 2026): speech-to-text `saaras:v4` in `transcribe` mode;
 * Maya's voice `bulbul:v3` with the female speaker `ishita`, which speaks all eleven of Bulbul's languages.
 */
data class SarvamConfig(
    val apiKey: String,
    val baseUrl: String = "https://api.sarvam.ai",
    val sttModel: String = "saaras:v4",
    val sttMode: String = "transcribe",
    /** False: Maya's lines are shown but not spoken (`MAYA_VOICE=off`). */
    val voice: Boolean = true,
    val ttsModel: String = "bulbul:v3",
    val ttsSpeaker: String = "ishita",
    /** Normal speed; below 1.0 Bulbul starts to sound drawn out and robotic. */
    val ttsPace: Double = 1.0,
    /** How expressive the voice is: Sarvam's default is 0.6; higher is livelier but can add glitches. */
    val ttsTemperature: Double = 0.75,
    val ttsSampleRateHz: Int = 22_050,
    /** Turns Maya's built-in Hindi lines into the user's language. */
    val translateModel: String = "mayura:v1",
)

/**
 * Speech-to-text with Sarvam's synchronous REST API (`POST /speech-to-text`, multipart).
 * The utterance is sent as a 16-bit mono WAV. Sarvam documents this endpoint for clips under 30 s.
 *
 * Errors are mapped to [SttException]: the user is told either "try again later" ([SttFailure.UNAVAILABLE])
 * or "please say it again" ([SttFailure.REJECTED_AUDIO]). Details go to the server log, never to the app.
 */
class SarvamSttProvider(
    private val http: HttpClient,
    private val config: SarvamConfig,
) : SttProvider {

    override suspend fun transcribe(pcm16: ByteArray, sampleRateHz: Int, languageHint: String?): SttResult {
        val wav = pcm16ToWav(pcm16, sampleRateHz)
        val response = try {
            http.submitFormWithBinaryData(
                url = "${config.baseUrl.trimEnd('/')}/speech-to-text",
                formData = formData {
                    append(
                        "file",
                        wav,
                        Headers.build {
                            append(HttpHeaders.ContentType, "audio/wav")
                            append(HttpHeaders.ContentDisposition, "filename=\"utterance.wav\"")
                        },
                    )
                    append("model", config.sttModel)
                    append("mode", config.sttMode)
                    append("language_code", languageHint ?: "unknown")
                },
            ) {
                header("api-subscription-key", config.apiKey)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: HttpRequestTimeoutException) {
            throw SttException(SttFailure.UNAVAILABLE, "Sarvam STT timed out", e)
        } catch (e: IOException) {
            throw SttException(SttFailure.UNAVAILABLE, "Sarvam STT unreachable: ${e.message}", e)
        }

        val body = response.bodyAsText()
        if (response.status != HttpStatusCode.OK) {
            val error = runCatching { json.decodeFromString<SarvamErrorBody>(body).error }.getOrNull()
            log.warn(
                "Sarvam STT {} code={} request={} message={}",
                response.status.value, error?.code, error?.requestId, error?.message,
            )
            val failure = when (response.status.value) {
                400, 413, 415, 422 -> SttFailure.REJECTED_AUDIO
                else -> SttFailure.UNAVAILABLE // 401/403 bad key, 429 quota, 5xx, 503 overloaded
            }
            throw SttException(failure, "Sarvam STT HTTP ${response.status.value} ${error?.code.orEmpty()}")
        }

        val parsed = try {
            json.decodeFromString<SarvamSttResponse>(body)
        } catch (e: Exception) {
            throw SttException(SttFailure.UNAVAILABLE, "Unexpected Sarvam STT response", e)
        }
        return SttResult(text = parsed.transcript.trim(), language = parsed.languageCode)
    }

    private companion object {
        val log = LoggerFactory.getLogger(SarvamSttProvider::class.java)
        val json = Json { ignoreUnknownKeys = true }
    }
}

@Serializable
internal data class SarvamSttResponse(
    val transcript: String = "",
    @SerialName("language_code") val languageCode: String? = null,
    @SerialName("request_id") val requestId: String? = null,
)

@Serializable
internal data class SarvamErrorBody(val error: SarvamError? = null)

@Serializable
internal data class SarvamError(
    val message: String? = null,
    val code: String? = null,
    @SerialName("request_id") val requestId: String? = null,
)

/** Used when `SARVAM_API_KEY` is not set: the server still starts, and voice turns get a clear error. */
object UnconfiguredSttProvider : SttProvider {
    override suspend fun transcribe(pcm16: ByteArray, sampleRateHz: Int, languageHint: String?): SttResult =
        throw SttException(SttFailure.UNAVAILABLE, "SARVAM_API_KEY is not set")
}
