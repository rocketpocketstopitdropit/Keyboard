package com.example.customkeyboard

import android.content.Context
import java.io.File
import java.util.concurrent.Executors

/**
 * Typos the keyboard changes, and how often: the ones that are built in and
 * the ones the person taught it by backspacing and typing the word right.
 *
 * Fixing the same typo into the same word [LEARN_AT] times makes the
 * keyboard do it from then on; undoing that takes one fix back. A typo is
 * only ever stored here, never as a word.
 */
object Swaps {
    class Swap(val typed: String, val word: String) {
        /** Times the keyboard changed it. */
        var made = 0
        /** Times that change was undone. */
        var undone = 0
        /** Times the person fixed it by hand. */
        var fixed = 0
        val learned: Boolean get() = fixed >= LEARN_AT
    }

    const val LEARN_AT = 2
    private const val MAX = 2000
    private const val FILE_NAME = "swaps.tsv"
    private val writer = Executors.newSingleThreadExecutor()
    private val swaps = LinkedHashMap<String, Swap>()
    private var file: File? = null
    private var changed = false

    /** Bumped when what gets corrected changes. */
    var version = 0
        private set

    fun load(context: Context) {
        val f = File(context.filesDir, FILE_NAME)
        file = f
        if (!f.exists()) return
        try {
            f.forEachLine { line ->
                val p = line.split('\t')
                if (p.size == 5) get(p[0], p[1]).apply {
                    made = p[2].toIntOrNull() ?: 0
                    undone = p[3].toIntOrNull() ?: 0
                    fixed = p[4].toIntOrNull() ?: 0
                }
            }
        } catch (e: Exception) {
            // A damaged file just means starting fresh.
        }
    }

    private fun get(typed: String, word: String): Swap = swaps.getOrPut("$typed\t$word") { Swap(typed, word) }

    /** The word the person has taught for [typed], if there is one. */
    fun learnedFor(typed: String): String? {
        val best = byTyped()[typed] ?: return null
        return best.word
    }

    private var index: Map<String, Swap>? = null
    private fun byTyped(): Map<String, Swap> = index ?: HashMap<String, Swap>().also { m ->
        for (s in swaps.values) if (s.learned && s.fixed > (m[s.typed]?.fixed ?: 0)) m[s.typed] = s
        index = m
    }

    fun made(typed: String, word: String) {
        get(typed, word).made++
        changed = true
    }

    fun undone(typed: String, word: String) {
        val s = swaps["$typed\t$word"] ?: return
        if (s.undone >= s.made) return
        s.undone++
        if (s.fixed > 0) {
            s.fixed = minOf(s.fixed, LEARN_AT) - 1
            index = null
            version++
        }
        changed = true
    }

    /** The person backspaced over [typed] and wrote [word] in its place. */
    fun fixed(typed: String, word: String) {
        get(typed, word).fixed++
        index = null
        version++
        changed = true
    }

    /** Most frequent first. */
    fun all(): List<Swap> = swaps.values.sortedByDescending { it.made + it.fixed }

    fun forget(swap: Swap) {
        swaps.remove("${swap.typed}\t${swap.word}")
        index = null
        version++
        changed = true
        save()
    }

    fun clear() {
        swaps.clear()
        index = null
        version++
        changed = true
        save()
    }

    fun save() {
        val f = file ?: return
        if (!changed) return
        changed = false
        if (swaps.size > MAX) {
            val drop = swaps.entries.sortedBy { it.value.made + 3 * it.value.fixed }.take(swaps.size - MAX).map { it.key }
            for (k in drop) swaps.remove(k)
            index = null
        }
        val text = swaps.values.joinToString("") { "${it.typed}\t${it.word}\t${it.made}\t${it.undone}\t${it.fixed}\n" }
        writer.execute {
            try {
                f.writeText(text)
            } catch (e: Exception) {
                // The next save will catch up.
            }
        }
    }
}
