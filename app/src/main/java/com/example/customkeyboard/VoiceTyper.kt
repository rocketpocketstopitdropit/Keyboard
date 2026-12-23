package com.example.customkeyboard

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue

/**
 * Voice typing without the phone's speech service, which beeps every time it
 * starts and stops itself at every pause. The keyboard records the microphone
 * directly (nothing plays a sound) and keeps going until [stop], however long
 * the silences are. [VoiceTranscriber] does the listening, on the phone.
 *
 * Call from the main thread; the callbacks arrive there too.
 */
class VoiceTyper(context: Context, private val listener: Listener) {

    interface Listener {
        fun onVoiceText(text: String)
        /** The microphone is off and everything said has been delivered. */
        fun onVoiceEnded(error: String?)
    }

    private class Session {
        @Volatile var stopping = false
        @Volatile var cancelled = false
        val audio = LinkedBlockingQueue<FloatArray>()
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var session: Session? = null

    /** Only touched on [worker]. */
    private var transcriber: VoiceTranscriber? = null
    private val releaseRunnable = Runnable {
        worker.execute {
            transcriber?.release()
            transcriber = null
        }
    }

    /** Needs the RECORD_AUDIO permission. */
    fun start() {
        if (session != null) return
        main.removeCallbacks(releaseRunnable)
        val s = Session()
        session = s
        // Recording starts at once; what's said while the model loads just waits in line.
        Thread({ record(s) }, "voice-recorder").start()
        worker.execute { transcribe(s) }
    }

    /** Mic off; what was said so far is still written out. */
    fun stop() {
        session?.stopping = true
    }

    /** Mic off, and drop anything not written yet (the text box is gone). */
    fun cancel() {
        val s = session ?: return
        s.cancelled = true
        s.stopping = true
        session = null
        scheduleRelease()
    }

    fun destroy() {
        cancel()
        main.removeCallbacks(releaseRunnable)
        releaseRunnable.run()
        worker.shutdown()
    }

    @SuppressLint("MissingPermission")
    private fun record(s: Session) {
        var recorder: AudioRecord? = null
        var error: String? = null
        try {
            val rate = VoiceTranscriber.SAMPLE_RATE
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate * 2)
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("no microphone")
            recorder.startRecording()
            val buffer = ShortArray(VoiceTranscriber.WINDOW)
            var filled = 0
            while (!s.stopping) {
                val n = recorder.read(buffer, filled, buffer.size - filled)
                if (n < 0) throw IllegalStateException("microphone error $n")
                filled += n
                if (filled == buffer.size) {
                    s.audio.put(FloatArray(filled) { buffer[it] / 32768f })
                    filled = 0
                }
            }
        } catch (e: Exception) {
            error = "The microphone isn't available right now."
        } finally {
            try { recorder?.stop() } catch (e: Exception) { }
            recorder?.release()
        }
        if (error != null) end(s, error)
        s.stopping = true
        s.audio.put(END)
    }

    private fun transcribe(s: Session) {
        var error: String? = null
        try {
            val t = transcriber ?: VoiceTranscriber(app.assets, "voice").also { transcriber = it }
            t.reset()
            // Below 0.3 s the voice detector can't tell a pause from the gaps inside words.
            t.commaPause = KeyboardPrefs.getVoiceCommaPause(app).let { if (it < 3) 0f else it / 10f }
            t.periodPause = KeyboardPrefs.getVoicePeriodPause(app).let { if (it < 3) 0f else it / 10f }
            while (true) {
                val window = s.audio.take()
                if (window === END || s.cancelled) break
                t.accept(window)?.let { deliver(s, it) }
            }
            if (!s.cancelled) t.finish()?.let { deliver(s, it) }
        } catch (e: Throwable) {
            // Includes a missing native library (UnsatisfiedLinkError) and running out of memory.
            error = "Voice typing couldn't start: ${e.message ?: e.javaClass.simpleName}"
        }
        s.stopping = true
        end(s, error)
    }

    private fun deliver(s: Session, text: String) {
        main.post { if (session === s && !s.cancelled) listener.onVoiceText(text) }
    }

    private fun end(s: Session, error: String?) {
        main.post {
            if (session === s) {
                session = null
                scheduleRelease()
                listener.onVoiceEnded(error)
            }
        }
    }

    /** The model takes a fair amount of memory, so it's let go once voice typing has been idle a while. */
    private fun scheduleRelease() {
        main.removeCallbacks(releaseRunnable)
        main.postDelayed(releaseRunnable, IDLE_RELEASE_MS)
    }

    private companion object {
        val END = FloatArray(0)
        const val IDLE_RELEASE_MS = 120_000L
    }
}
