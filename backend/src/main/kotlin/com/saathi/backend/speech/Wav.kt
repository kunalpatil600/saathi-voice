package com.saathi.backend.speech

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Wraps raw 16-bit little-endian mono PCM in a 44-byte RIFF/WAVE header. */
fun pcm16ToWav(pcm16: ByteArray, sampleRateHz: Int): ByteArray {
    val channels = 1
    val bitsPerSample = 16
    val byteRate = sampleRateHz * channels * bitsPerSample / 8
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray(Charsets.US_ASCII))
        .putInt(36 + pcm16.size)
        .put("WAVE".toByteArray(Charsets.US_ASCII))
        .put("fmt ".toByteArray(Charsets.US_ASCII))
        .putInt(16)                       // fmt chunk size
        .putShort(1)                      // PCM
        .putShort(channels.toShort())
        .putInt(sampleRateHz)
        .putInt(byteRate)
        .putShort((channels * bitsPerSample / 8).toShort()) // block align
        .putShort(bitsPerSample.toShort())
        .put("data".toByteArray(Charsets.US_ASCII))
        .putInt(pcm16.size)
        .array()
    return header + pcm16
}

/** PCM16 mono audio read from a WAV file, with its sample rate. */
class Pcm16(val bytes: ByteArray, val sampleRateHz: Int)

/**
 * Reads 16-bit mono PCM out of a RIFF/WAVE file, walking its chunks (a provider may add chunks such as `LIST`
 * before `data`). Throws [IllegalArgumentException] when it is not 16-bit mono PCM.
 */
fun wavToPcm16(wav: ByteArray): Pcm16 {
    val b = ByteBuffer.wrap(wav).order(ByteOrder.LITTLE_ENDIAN)
    fun tag(at: Int) = String(wav, at, 4, Charsets.US_ASCII)
    require(wav.size >= 12 && tag(0) == "RIFF" && tag(8) == "WAVE") { "not a WAV file" }
    var at = 12
    var sampleRate = 0
    var fmtOk = false
    while (at + 8 <= wav.size) {
        val id = tag(at)
        val size = b.getInt(at + 4)
        val body = at + 8
        when (id) {
            "fmt " -> {
                val format = b.getShort(body).toInt()
                val channels = b.getShort(body + 2).toInt()
                sampleRate = b.getInt(body + 4)
                val bits = b.getShort(body + 14).toInt()
                require(format == 1 && channels == 1 && bits == 16) { "WAV is not 16-bit mono PCM" }
                fmtOk = true
            }
            "data" -> {
                require(fmtOk) { "WAV data before its format" }
                // Some encoders write 0 or a too-large size for a streamed file: take what is there.
                val end = if (size <= 0 || body + size > wav.size) wav.size else body + size
                return Pcm16(wav.copyOfRange(body, end), sampleRate)
            }
        }
        at = body + size + (size and 1) // chunks are padded to an even size
    }
    throw IllegalArgumentException("WAV has no data chunk")
}
