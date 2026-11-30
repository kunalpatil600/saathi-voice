package com.saathi.app.voice

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig

/** Spots the wake phrase in a stream of 100 ms PCM16 chunks. Runs fully on the phone. */
interface WakeWordDetector {
    /** Feeds one chunk; returns true when the wake phrase was just heard. */
    fun process(samples: ShortArray): Boolean
    /** Forget buffered audio, e.g. after an utterance, so old speech can't trigger a wake. */
    fun reset()
    fun close()
}

/**
 * "Hey Maya" with sherpa-onnx keyword spotting (open source, Apache-2.0). The phrases are plain
 * BPE token lines in `assets/kws/keywords.txt`, so changing them needs no model training.
 * Model files come from `tools/fetch-wake-word.sh`.
 *
 * [threshold]: higher = fewer false wakes but harder to trigger. [boost]: favours the phrase over other words.
 * Both were tuned with `tools/wake-word-check.py`: with the phrase variants in keywords.txt (the model often hears
 * "Maya" as "MY A") and [WakeGain], about 9 in 10 test phrases woke, against about half before, and no
 * non-wake phrase did.
 */
class SherpaWakeWordDetector(
    assets: AssetManager,
    threshold: Float = 0.15f,
    boost: Float = 2.0f,
) : WakeWordDetector {

    private val spotter = KeywordSpotter(
        assets,
        KeywordSpotterConfig(
            featConfig = FeatureConfig(sampleRate = VoiceAudio.SAMPLE_RATE_HZ, featureDim = 80),
            modelConfig = OnlineModelConfig(
                transducer = OnlineTransducerModelConfig(
                    encoder = "$DIR/encoder.int8.onnx",
                    decoder = "$DIR/decoder.onnx",
                    joiner = "$DIR/joiner.int8.onnx",
                ),
                tokens = "$DIR/tokens.txt",
                numThreads = 1,
                provider = "cpu",
                // modelType left empty: read from the model's metadata (same as the desktop check).
            ),
            maxActivePaths = 4,
            keywordsFile = "$DIR/keywords.txt",
            keywordsScore = boost,
            keywordsThreshold = threshold,
            numTrailingBlanks = 1,
        ),
    )
    private val stream = spotter.createStream("")
    private val floats = FloatArray(VoiceAudio.CHUNK_SAMPLES)
    private val gain = WakeGain()

    override fun process(samples: ShortArray): Boolean {
        val input = if (samples.size == floats.size) floats else FloatArray(samples.size)
        gain.apply(samples, input)
        stream.acceptWaveform(input, VoiceAudio.SAMPLE_RATE_HZ)
        var heard = false
        while (spotter.isReady(stream)) {
            spotter.decode(stream)
            if (spotter.getResult(stream).keyword.isNotBlank()) {
                heard = true
                spotter.reset(stream) // required after each detection
            }
        }
        return heard
    }

    override fun reset() {
        spotter.reset(stream)
        gain.reset()
    }

    override fun close() {
        stream.release()
        spotter.release()
    }

    private companion object {
        const val DIR = "kws"
    }
}
