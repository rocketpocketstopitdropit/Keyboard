package com.example.customkeyboard

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig

/**
 * Turns a continuous stream of microphone audio into text, entirely on the
 * phone. A small voice detector finds where speech starts and stops; each
 * thing said is transcribed (with its own punctuation) after a pause of
 * [PAUSE_SECONDS]. Pauses never end the session: it runs until [finish].
 *
 * Used from one thread only. With [assets] null, [dir] is a folder on disk.
 */
class VoiceTranscriber(assets: AssetManager?, dir: String) {

    private val vad = Vad(
        assets,
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "$dir/silero_vad.onnx",
                threshold = 0.5f,
                minSilenceDuration = 0.4f,
                minSpeechDuration = 0.2f,
                windowSize = WINDOW,
                maxSpeechDuration = 20f
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1
        )
    )

    private val recognizer = OfflineRecognizer(
        assets,
        OfflineRecognizerConfig(
            modelConfig = OfflineModelConfig(
                transducer = OfflineTransducerModelConfig(
                    encoder = "$dir/encoder.int8.onnx",
                    decoder = "$dir/decoder.int8.onnx",
                    joiner = "$dir/joiner.int8.onnx"
                ),
                tokens = "$dir/tokens.txt",
                modelType = "nemo_transducer",
                numThreads = 4
            )
        )
    )

    /** Stretches of speech not transcribed yet, with short gaps between them. */
    private val pending = ArrayList<FloatArray>()
    private var pendingSamples = 0
    /** Quiet samples since the last speech. */
    private var quiet = 0

    /** Feed the next [WINDOW] samples (-1..1). Returns text when something said is complete, else null. */
    fun accept(window: FloatArray): String? {
        vad.acceptWaveform(window)
        val ended = collect()
        quiet = if (vad.isSpeechDetected() || ended) 0 else quiet + window.size
        if (pendingSamples == 0) return null
        // Normally wait for a real pause, so a sentence isn't cut (and given a
        // period) at every breath. Someone talking non-stop gets text sooner.
        val long = ended && pendingSamples > LONG_SECONDS * SAMPLE_RATE
        val paused = quiet >= (PAUSE_SECONDS * SAMPLE_RATE).toInt()
        return if (long || paused) transcribe() else null
    }

    /** The mic was turned off: whatever was still being said. */
    fun finish(): String? {
        vad.flush()
        collect()
        val text = if (pendingSamples > 0) transcribe() else null
        reset()
        return text
    }

    fun reset() {
        vad.reset()
        vad.clear()
        pending.clear()
        pendingSamples = 0
        quiet = 0
    }

    fun release() {
        vad.release()
        recognizer.release()
    }

    private fun collect(): Boolean {
        var any = false
        while (!vad.empty()) {
            val samples = vad.front().samples
            vad.pop()
            if (pending.isNotEmpty()) add(FloatArray(GAP))
            add(samples)
            any = true
        }
        return any
    }

    private fun add(samples: FloatArray) {
        pending.add(samples)
        pendingSamples += samples.size
    }

    private fun transcribe(): String? {
        // A little silence at each end keeps the first and last words from being clipped.
        val all = FloatArray(pendingSamples + 2 * GAP)
        var at = GAP
        for (p in pending) {
            p.copyInto(all, at)
            at += p.size
        }
        pending.clear()
        pendingSamples = 0
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(all, SAMPLE_RATE)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim().ifEmpty { null }
        } finally {
            stream.release()
        }
    }

    companion object {
        const val SAMPLE_RATE = 16000
        /** The voice detector works on exactly this many samples at a time (32 ms). */
        const val WINDOW = 512
        const val PAUSE_SECONDS = 1.0f
        private const val LONG_SECONDS = 12
        private const val GAP = 4800
    }
}
