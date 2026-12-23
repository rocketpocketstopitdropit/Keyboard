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
 * thing said is transcribed (with its own punctuation) after a pause.
 * Pauses never end the session: it runs until [finish].
 *
 * The model punctuates by ear and misses some, so a pause also counts: where
 * it wrote no mark, a pause of [commaPause] seconds adds a comma and one of
 * [periodPause] a period (0 turns either off).
 *
 * Used from one thread only. With [assets] null, [dir] is a folder on disk.
 */
class VoiceTranscriber(assets: AssetManager?, dir: String) {

    var commaPause = 0f
    var periodPause = 0f

    private val vad = Vad(
        assets,
        VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "$dir/silero_vad.onnx",
                threshold = 0.5f,
                minSilenceDuration = 0.25f,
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
    /** For each gap between those stretches: where it starts in the joined audio, and how long it really was (seconds). */
    private val gaps = ArrayList<Pair<Float, Float>>()
    /** Where the last stretch ended, in samples since [reset]. */
    private var lastEnd = 0L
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
        val wait = if (periodPause > 0f) periodPause else PAUSE_SECONDS
        val paused = quiet + SILENCE_SEEN >= (wait * SAMPLE_RATE).toInt()
        return if (long || paused) transcribe(endedByPause = paused) else null
    }

    /** The mic was turned off: whatever was still being said. */
    fun finish(): String? {
        vad.flush()
        collect()
        val text = if (pendingSamples > 0) transcribe(endedByPause = true) else null
        reset()
        return text
    }

    fun reset() {
        vad.reset()
        vad.clear()
        pending.clear()
        gaps.clear()
        pendingSamples = 0
        lastEnd = 0L
        quiet = 0
    }

    fun release() {
        vad.release()
        recognizer.release()
    }

    private fun collect(): Boolean {
        var any = false
        while (!vad.empty()) {
            val segment = vad.front()
            val samples = segment.samples
            vad.pop()
            if (pending.isNotEmpty()) {
                // The detector's stretches start a little before the voice does.
                val length = (segment.start - lastEnd + LEAD_IN).toFloat() / SAMPLE_RATE
                gaps.add((pendingSamples + GAP).toFloat() / SAMPLE_RATE to length)
                add(FloatArray(GAP))
            }
            add(samples)
            lastEnd = segment.start + samples.size
            any = true
        }
        return any
    }

    private fun add(samples: FloatArray) {
        pending.add(samples)
        pendingSamples += samples.size
    }

    private fun transcribe(endedByPause: Boolean): String? {
        // A little silence at each end keeps the first and last words from being clipped.
        val all = FloatArray(pendingSamples + 2 * GAP)
        var at = GAP
        for (p in pending) {
            p.copyInto(all, at)
            at += p.size
        }
        val pauses = ArrayList(gaps)
        pending.clear()
        gaps.clear()
        pendingSamples = 0
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(all, SAMPLE_RATE)
            recognizer.decode(stream)
            val result = recognizer.getResult(stream)
            return markPauses(result.tokens, result.timestamps, result.text, pauses, endedByPause).ifEmpty { null }
        } finally {
            stream.release()
        }
    }

    /** Adds the marks that pauses call for, wherever the model left none. */
    private fun markPauses(
        tokens: Array<String>, times: FloatArray, text: String, pauses: List<Pair<Float, Float>>, endedByPause: Boolean
    ): String {
        val out = StringBuilder()
        if (tokens.size == times.size && letters(tokens.joinToString("")) == letters(text)) {
            var next = 0
            var capital = false
            for (i in tokens.indices) {
                val piece = tokens[i]
                // A pause belongs at the first new word after it.
                var longest = 0f
                while (piece.startsWith(" ") && next < pauses.size && pauses[next].first <= times[i]) {
                    longest = maxOf(longest, pauses[next].second)
                    next++
                }
                val mark = markFor(longest)
                if (mark != null && out.isNotEmpty() && out.last().isLetterOrDigit()) {
                    out.append(mark)
                    capital = mark == '.'
                }
                if (capital && piece.any { it.isLetter() }) {
                    val at = piece.indexOfFirst { it.isLetter() }
                    out.append(piece, 0, at).append(piece[at].uppercaseChar()).append(piece, at + 1, piece.length)
                    capital = false
                } else {
                    out.append(piece)
                }
            }
        } else {
            out.append(text)
        }
        val written = out.toString().trim()
        val finished = endedByPause && periodPause > 0f && written.isNotEmpty() && written.last().isLetterOrDigit()
        return if (finished) "$written." else written
    }

    private fun letters(s: String) = s.filterNot { it.isWhitespace() }

    private fun markFor(pause: Float): Char? = when {
        periodPause > 0f && pause >= periodPause -> '.'
        commaPause > 0f && pause >= commaPause -> ','
        else -> null
    }

    companion object {
        const val SAMPLE_RATE = 16000
        /** The voice detector works on exactly this many samples at a time (32 ms). */
        const val WINDOW = 512
        const val PAUSE_SECONDS = 1.0f
        private const val LONG_SECONDS = 12
        private const val GAP = 4800
        /** How early the detector starts a stretch of speech. */
        private const val LEAD_IN = 1600
        /** Quiet that has already passed by the time the detector says speech ended. */
        private const val SILENCE_SEEN = 4000
    }
}
