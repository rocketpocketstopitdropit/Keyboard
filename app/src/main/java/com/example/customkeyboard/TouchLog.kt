package com.example.customkeyboard

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The latest letter touches and why each became the letter it did,
 * for working out what went wrong. Held in memory only: it's gone when the
 * keyboard restarts, and password and private boxes are never logged.
 */
object TouchLog {
    private const val MAX = 1500
    private val lines = ArrayDeque<String>()
    private val clock = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /**
     * [word] is what the keyboard believed had been typed so far, [under] the
     * key the finger was on, [typed] the letter that came out, and [expected]
     * the likeliest next letter with its chance ([steering] false = the
     * keyboard wasn't predicting at all).
     */
    fun touch(app: String?, word: String, under: Char?, typed: Char, prior: Map<Char, Double>, steering: Boolean, off: String) {
        val top = prior.maxByOrNull { it.value }
        val expected = when {
            !steering -> "prediction OFF here"
            top == null -> "no word fits"
            else -> "expected ${top.key} ${(top.value * 100).toInt()}%"
        }
        add("[$word] finger on ${under ?: "-"} $off -> $typed, $expected  (${app ?: "?"})")
    }

    fun note(text: String) = add("-- $text")

    private fun add(text: String) {
        lines.addLast(clock.format(Date()) + " " + text)
        while (lines.size > MAX) lines.removeFirst()
    }

    fun clear() = lines.clear()

    /** Newest first. */
    fun text(): String = lines.asReversed().joinToString("\n")
}
