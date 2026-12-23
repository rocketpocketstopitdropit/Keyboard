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
    /** Keys whose middles are closer than this (squared) are neighbours. */
    private const val NEIGHBOUR_D2 = 1.4
    /** Under this share of the predicted letter's chance, a neighbour gives up its near half. */
    private const val UNLIKELY = 0.05
    /** The furthest the predicted letter reaches, in key widths from its middle. */
    private const val MAX_REACH = 1.14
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
    /**
     * The index in [keys] of the letter meant by a touch at ([x], [y]), or -1
     * if none is near.
     *
     * [prior] is how likely each letter is next (empty = no idea), [typed] how
     * many letters of the word are already there (all of them count towards
     * [prior], from the first), and [strength] 0-100. [plain] means the person
     * just used backspace: whatever was expected was wrong, so every key is
     * its ordinary size until the next letter.
     */
    fun choose(
        keys: List<Key>, x: Float, y: Float, prior: Map<Char, Double>, typed: Int,
        strength: Int, profile: TouchProfile?, plain: Boolean
    ): Int {
        if (keys.isEmpty()) return -1
        if (plain) return nearest(keys, x, y, null).first
        val (nearest, distance) = nearest(keys, x, y, profile)
        val near = keys[nearest]
        val most = prior.values.maxOrNull() ?: 0.0
        val weight = if (most > 0.0) 0.7 * strength / 100.0 else 0.0
        if (weight <= 0.0) return nearest
        val sure = typed >= SURE_AFTER

        // Only one letter can come next ("languag" + e): its key takes in the whole of every key touching it.
        if (sure && prior.size == 1) {
            val i = keys.indexOfFirst { prior.containsKey(it.letter) }
            if (i >= 0) {
                val dx = (near.cx - keys[i].cx) / near.w
                val dy = (near.cy - keys[i].cy) / near.h
                return if (dx * dx + dy * dy < NEIGHBOUR_D2) i else nearest
            }
        }

        // The predicted letter reaches to about the middle of every key around it,
        // except a key whose own letter is a real possibility here.
        if (typed >= 1) {
            val top = prior.maxByOrNull { it.value }
            val i = if (top == null) -1 else keys.indexOfFirst { it.letter == top.key }
            if (i >= 0 && (prior[near.letter] ?: 0.0) < most * UNLIKELY) {
                val reach = (0.5 + strength / 100.0).coerceAtMost(MAX_REACH)
                if (i == nearest || d2(keys[i], x, y, profile) < reach * reach) return i
            }
        }

        val fits = (prior[near.letter] ?: 0.0) > 0.0
        val core = if (fits || !sure) CORE else IMPOSSIBLE_CORE
        if (distance < core * core) return nearest

        var best = -1
        var bestScore = -Double.MAX_VALUE
        for (i in keys.indices) {
            val d2 = d2(keys[i], x, y, profile)
            if (d2 > MAX_D2) continue
            val p = prior[keys[i].letter] ?: 0.0
            var score = -d2 / (2.0 * SIGMA * SIGMA) + weight * ln(max(p, FLOOR) / most)
            if (p <= 0.0 && sure) score -= IMPOSSIBLE_COST * strength / 50.0
            if (score > bestScore) {
                bestScore = score
                best = i
            }
        }
        return if (best >= 0) best else nearest
    }

    private fun d2(k: Key, x: Float, y: Float, profile: TouchProfile?): Double {
        val dx = (x - k.cx) / k.w - (profile?.dx(k.letter) ?: 0f)
        val dy = (y - k.cy) / k.h - (profile?.dy(k.letter) ?: 0f)
        return (dx * dx + dy * dy).toDouble()
    }

    private fun nearest(keys: List<Key>, x: Float, y: Float, profile: TouchProfile?): Pair<Int, Double> {
        var at = 0
        var least = Double.MAX_VALUE
        for (i in keys.indices) {
            val d = d2(keys[i], x, y, profile)
            if (d < least) {
                least = d
                at = i
            }
        }
        return at to least
    }
}
