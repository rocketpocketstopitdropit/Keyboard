package com.example.customkeyboard

import kotlin.math.ln
import kotlin.math.max

/**
 * Decides which letter a touch meant, from where the finger landed, where
 * this person's finger usually lands for each key ([TouchProfile]), and which
 * letters can come next in the word. Distances are in key widths and heights.
 */
object TouchModel {

    class Key(val letter: Char, val cx: Float, val cy: Float, val w: Float, val h: Float)

    /** Spread of touches around a key. */
    private const val SIGMA = 0.4
    /** A key further away than this is never picked (squared). */
    private const val MAX_D2 = 1.1
    /** The reach of a letter that is the only one possible. */
    private const val ONLY_D2 = 1.3
    /** How unlikely a possible-but-rare next letter can count as. */
    private const val FLOOR = 0.001
    /** This close to the middle, a key is typed however unlikely its letter, as long as some word has it there. */
    private const val CORE = 0.25
    /** The same for a letter that no word has there: the middle of W after "languag" still isn't a W. */
    private const val IMPOSSIBLE_CORE = 0.0
    /** What a letter no word has there costs against one that fits. */
    private const val IMPOSSIBLE_COST = 6.0
    /** Letters of the word needed before "no word has that" is taken at its word. */
    private const val SURE_AFTER = 3
    /** What a letter the person just deleted here costs. */
    private const val REJECTED_COST = 3.0

    /**
     * The index in [keys] of the letter meant by a touch at ([x], [y]), or -1
     * if none is near.
     *
     * [prior] is how likely each letter is next (empty = no idea), [typed] how
     * many letters of the word are already there, [strength] 0-100, and
     * [rejected] the letter the person just backspaced at this very spot.
     */
    fun choose(
        keys: List<Key>, x: Float, y: Float, prior: Map<Char, Double>, typed: Int,
        strength: Int, profile: TouchProfile?, rejected: Char?
    ): Int {
        val most = prior.values.maxOrNull() ?: 0.0
        val weight = if (most > 0.0) 0.7 * strength / 100.0 else 0.0
        val sure = weight > 0.0 && typed >= SURE_AFTER
        val d2 = DoubleArray(keys.size)
        var nearest = -1
        for (i in keys.indices) {
            val k = keys[i]
            val dx = (x - k.cx) / k.w - (profile?.dx(k.letter) ?: 0f)
            val dy = (y - k.cy) / k.h - (profile?.dy(k.letter) ?: 0f)
            d2[i] = (dx * dx + dy * dy).toDouble()
            if (nearest < 0 || d2[i] < d2[nearest]) nearest = i
        }
        if (nearest < 0) return -1
        val near = keys[nearest]
        // The person deleted what the model insisted on: go by the finger alone.
        val trustFinger = rejected != null && rejected != near.letter && (prior[rejected] ?: 0.0) >= most * 0.5
        val fits = (prior[near.letter] ?: 0.0) > 0.0
        val core = if (fits || !sure || trustFinger) CORE else IMPOSSIBLE_CORE
        if (near.letter != rejected && d2[nearest] < core * core) return nearest

        var best = -1
        var bestScore = -Double.MAX_VALUE
        for (i in keys.indices) {
            val only = sure && !trustFinger && prior.size == 1 && prior.containsKey(keys[i].letter)
            if (d2[i] > (if (only) ONLY_D2 else MAX_D2)) continue
            var score = -d2[i] / (2.0 * SIGMA * SIGMA)
            if (weight > 0.0 && !trustFinger) {
                val p = prior[keys[i].letter] ?: 0.0
                score += weight * ln(max(p, FLOOR) / most)
                if (p <= 0.0 && sure) score -= IMPOSSIBLE_COST * strength / 50.0
            }
            if (keys[i].letter == rejected) score -= REJECTED_COST
            if (score > bestScore) {
                bestScore = score
                best = i
            }
        }
        return best
    }
}
