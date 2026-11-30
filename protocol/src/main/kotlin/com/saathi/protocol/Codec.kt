package com.saathi.protocol

import kotlinx.serialization.json.Json
import java.nio.ByteBuffer

/** The one JSON configuration both sides use. */
val ProtocolJson: Json = Json {
    classDiscriminator = "type"
    ignoreUnknownKeys = true
    encodeDefaults = true
}

fun encodeClient(message: ClientMessage): String = ProtocolJson.encodeToString(ClientMessage.serializer(), message)
fun decodeClient(text: String): ClientMessage = ProtocolJson.decodeFromString(ClientMessage.serializer(), text)
fun encodeServer(message: ServerMessage): String = ProtocolJson.encodeToString(ServerMessage.serializer(), message)
fun decodeServer(text: String): ServerMessage = ProtocolJson.decodeFromString(ServerMessage.serializer(), text)

/**
 * A binary WebSocket frame carrying audio for one utterance (app -> backend) or one `say` (backend -> app).
 *
 * Layout: `[1 byte kind][1 byte id length N][N bytes UTF-8 id][audio payload]`.
 */
class AudioFrame(val kind: Kind, val streamId: String, val payload: ByteArray) {

    enum class Kind(val code: Byte) {
        /** Microphone audio, id = utteranceId. */
        MIC(1),
        /** Maya's speech, id = sayId. */
        TTS(2),
    }

    fun encode(): ByteArray {
        val id = streamId.toByteArray(Charsets.UTF_8)
        require(id.size in 1..255) { "stream id must be 1..255 bytes" }
        return ByteBuffer.allocate(2 + id.size + payload.size)
            .put(kind.code)
            .put(id.size.toByte())
            .put(id)
            .put(payload)
            .array()
    }

    companion object {
        fun decode(bytes: ByteArray): AudioFrame {
            require(bytes.size >= 3) { "frame too short" }
            val kind = Kind.entries.firstOrNull { it.code == bytes[0] }
                ?: throw IllegalArgumentException("unknown frame kind ${bytes[0]}")
            val idLength = bytes[1].toInt() and 0xFF
            require(idLength >= 1 && bytes.size >= 2 + idLength) { "bad stream id length" }
            val id = String(bytes, 2, idLength, Charsets.UTF_8)
            val payload = bytes.copyOfRange(2 + idLength, bytes.size)
            return AudioFrame(kind, id, payload)
        }
    }
}
