package com.example.customkeyboard

/**
 * The forms of a word, always in the same order: play, plays, played,
 * playing, player... so the suggestion bar is predictable to scroll.
 */
object WordForms {

    /** Endings in the order they're shown, after the plain word itself. */
    private val ENDINGS = listOf(
        "s", "ed", "ing", "er", "ers", "est", "ly", "y", "ion", "ions", "ation", "ment", "able", "ive", "ful", "less", "ness"
    )
    private val CORE = listOf("s", "ed", "ing")
    private val SHORT_BASES = setOf("go", "do", "be")
    /** Look like a form of something shorter, but aren't. */
    private val OWN_WORDS = setOf("being", "evening", "during", "number", "bus", "need", "seed", "feed", "string", "bring", "spring", "wedding", "building", "meeting", "thing", "king", "ring", "wing", "sing", "united", "early", "only", "family", "business", "corner", "sever", "several", "news", "pants", "department", "apartment", "station", "nation", "mention", "portion", "question", "million", "section")

    /** [word]'s family, plain word first. Just [word] if it has no others. */
    fun of(word: String, exists: (String) -> Boolean): List<String> {
        val base = baseOf(word, exists)
        val out = ArrayList<String>()
        out.add(base)
        for (e in ENDINGS) with(base, e, exists)?.let { if (it !in out) out.add(it) }
        if (word !in out) out.add(word)
        return out
    }

    fun baseOf(word: String, exists: (String) -> Boolean): String {
        // Has its own s/ed/ing forms: it's the plain word ("number", not "numb" + er).
        if (word in OWN_WORDS || CORE.count { with(word, it, exists) != null } >= 2) return word
        var best: String? = null
        for (e in ENDINGS) {
            for (b in stems(word, e)) {
                if (b.length < 3 && b !in SHORT_BASES) continue
                if (!exists(b) || with(b, e, exists) != word) continue
                // A real family has more than this one member.
                if (CORE.count { with(b, it, exists) != null } < 2) continue
                if (best == null || b.length > best!!.length) best = b
            }
        }
        return best ?: word
    }

    private fun vowel(c: Char) = c in "aeiou"

    /** [base] with [ending], spelled the usual ways, or null if there's no such word. */
    private fun with(base: String, ending: String, exists: (String) -> Boolean): String? {
        val last = base.last()
        val options = ArrayList<String>()
        if (ending == "s") {
            if (last == 'y' && base.length > 1 && !vowel(base[base.length - 2])) options.add(base.dropLast(1) + "ies")
            else if (last in "sxz" || base.endsWith("ch") || base.endsWith("sh")) options.add(base + "es")
            else { options.add(base + "s"); if (last == 'o') options.add(base + "es") }
        } else if (vowel(ending[0])) {
            if (last == 'e' && base.endsWith("ee") && ending == "ing") options.add(base + ending)
            else if (last == 'e') { options.add(base.dropLast(1) + ending); if (ending == "ing" || ending == "able") options.add(base + ending) }
            else if (last == 'y' && base.length > 1 && !vowel(base[base.length - 2]) && !ending.startsWith("i")) {
                options.add(base.dropLast(1) + "i" + ending)
            } else {
                val doubles = base.length > 2 && !vowel(last) && last !in "wxy" &&
                        vowel(base[base.length - 2]) && !vowel(base[base.length - 3])
                if (doubles) options.add(base + last + ending)
                options.add(base + ending)
            }
        } else {
            if (last == 'y' && ending != "y" && base.length > 1 && !vowel(base[base.length - 2])) options.add(base.dropLast(1) + "i" + ending)
            if (ending == "y" && last == 'e') options.add(base.dropLast(1) + "y")
            if (ending == "ly" && base.endsWith("le")) options.add(base.dropLast(1) + "y")
            options.add(base + ending)
        }
        return options.firstOrNull { exists(it) }
    }

    /** What [word] could be [ending] added to. */
    private fun stems(word: String, ending: String): List<String> {
        val out = ArrayList<String>()
        fun cut(tail: String, add: String = "") { if (word.length > tail.length + 1 && word.endsWith(tail)) out.add(word.dropLast(tail.length) + add) }
        cut(ending)
        if (ending == "s") { cut("es"); cut("ies", "y") }
        if (vowel(ending[0])) { cut(ending, "e"); cut("i$ending", "y") }
        else if (ending != "s") cut("i$ending", "y")
        val rest = word.removeSuffix(ending)
        if (rest != word && rest.length > 3 && rest[rest.length - 1] == rest[rest.length - 2]) out.add(rest.dropLast(1))
        return out
    }
}
