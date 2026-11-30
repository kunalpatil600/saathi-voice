package com.saathi.app.voice

import com.saathi.protocol.VoiceLimits

/** Microphone format shared by the wake-word engine, the endpointer and the backend: 16 kHz mono PCM16. */
object VoiceAudio {
    const val SAMPLE_RATE_HZ = VoiceLimits.SAMPLE_RATE_HZ
    const val CHUNK_MS = 100
    const val CHUNK_SAMPLES = SAMPLE_RATE_HZ * CHUNK_MS / 1000
}

/** PCM16 samples as little-endian bytes, the wire format of microphone audio frames. */
fun ShortArray.toLittleEndianBytes(): ByteArray {
    val out = ByteArray(size * 2)
    for (i in indices) {
        val v = this[i].toInt()
        out[2 * i] = (v and 0xFF).toByte()
        out[2 * i + 1] = ((v shr 8) and 0xFF).toByte()
    }
    return out
}
