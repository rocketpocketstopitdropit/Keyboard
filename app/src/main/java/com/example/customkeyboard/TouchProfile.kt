package com.example.customkeyboard

import android.content.Context

/**
 * Where this person's finger lands on each key, compared with the middle of
 * it: learned from finished words, so the keys can meet the finger where it
 * really comes down. Offsets are in key widths and heights.
 */
class TouchProfile {

    private val n = FloatArray(27)
    private val x = FloatArray(27)
    private val y = FloatArray(27)
    var changed = false
        private set

    /** [dx], [dy]: how far from the middle of [letter]'s key the touch for it landed. */
    fun learn(letter: Char, dx: Float, dy: Float) {
        val i = letter - 'a'
        // Anything a full key away was a different kind of slip.
        if (i !in 0..25 || dx * dx + dy * dy > 0.8f) return
        add(i, dx, dy, KEEP)
        add(ALL, dx, dy, KEEP_ALL)
        changed = true
    }

    private fun add(i: Int, dx: Float, dy: Float, keep: Float) {
        n[i] = minOf(n[i] + 1f, keep)
        x[i] += (dx - x[i]) / n[i]
        y[i] += (dy - y[i]) / n[i]
    }

    fun dx(letter: Char): Float = offset(letter, x)
    fun dy(letter: Char): Float = offset(letter, y)

    /** A key's own habit once there's enough of it, the whole hand's until then, and nothing at first. */
    private fun offset(letter: Char, v: FloatArray): Float {
        val all = v[ALL] * n[ALL] / (n[ALL] + 60f)
        val i = letter - 'a'
        if (i !in 0..25) return all.coerceIn(-LIMIT, LIMIT)
        val trust = n[i] / (n[i] + 20f)
        return (v[i] * trust + all * (1 - trust)).coerceIn(-LIMIT, LIMIT)
    }

    fun save(): String {
        changed = false
        return (0..26).joinToString(";") { "${n[it]},${x[it]},${y[it]}" }
    }

    fun load(text: String) {
        val parts = text.split(';')
        if (parts.size != 27) return
        for ((i, p) in parts.withIndex()) {
            val v = p.split(',').map { it.toFloatOrNull() ?: return }
            if (v.size != 3) return
            n[i] = v[0]; x[i] = v[1]; y[i] = v[2]
        }
    }

    fun reset() {
        n.fill(0f); x.fill(0f); y.fill(0f)
        changed = true
    }

    private companion object {
        const val ALL = 26
        /** Older touches fade as new ones come in. */
        const val KEEP = 300f
        const val KEEP_ALL = 1500f
        /** Never shift a key by more than this, so its middle always types it. */
        const val LIMIT = 0.3f
    }
}

/** The profiles in use, one per keyboard layout, kept on the phone. */
object TouchProfiles {
    private const val PREFS = "touch_profiles"
    private val loaded = HashMap<String, TouchProfile>()

    fun get(context: Context, layout: String): TouchProfile = loaded.getOrPut(layout) {
        TouchProfile().also { p ->
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(layout, null)?.let { p.load(it) }
        }
    }

    fun save(context: Context) {
        val changed = loaded.filterValues { it.changed }
        if (changed.isEmpty()) return
        val edit = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
        for ((layout, p) in changed) edit.putString(layout, p.save())
        edit.apply()
    }

    fun clear(context: Context) {
        for (p in loaded.values) p.reset()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
