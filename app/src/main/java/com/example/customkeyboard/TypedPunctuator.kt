package com.example.customkeyboard

/**
 * Decides where typed text needs a comma, period or question mark. Pure text
 * in, edit out; [MyKeyboardIME] does the actual editing.
 *
 * [marker] gives the mark (or null) after each word, or null if it can't say.
 */
class TypedPunctuator(private val marker: (List<String>) -> List<Char?>?) {

    /** Put [mark] at [at] (an index in the text given) and capitalize the next word if [capital]. */
    class Edit(val at: Int, val mark: Char, val capital: Boolean) {
        fun applyTo(text: String): String {
            val rest = StringBuilder(text.substring(at))
            if (capital) {
                val i = rest.indexOfFirst { it.isLetter() }
                if (i >= 0) rest.setCharAt(i, rest[i].uppercaseChar())
            }
            return text.substring(0, at) + mark + rest
        }
    }

    /** Places already marked in this text box. One that comes up again was taken out by the person, so it's left alone. */
    private val done = HashSet<String>()

    fun reset() = done.clear()

    /** Call with the text before the cursor after each finished word (it ends in a space). */
    fun afterWord(before: String): Edit? {
        if (!before.endsWith(" ") || before.endsWith("  ")) return null
        val words = sentence(before) ?: return null
        val k = words.size - 1 - LOOKAHEAD
        if (k < 0) return null
        val end = words[k].range.last + 1
        // Only between two words with a single space, so a mark already there is never doubled.
        if (words[k + 1].range.first != end + 1 || before[end] != ' ') return null
        val mark = marker(words.map { it.value.lowercase() })?.getOrNull(k) ?: return null
        val place = words.subList(maxOf(0, k - 2), k + 2).joinToString(" ") { it.value.lowercase() }
        if (!done.add(place)) return null
        return Edit(end, mark, capital = mark != ',')
    }

    /** The mark that should end the sentence at the very end of [before], or null. */
    fun atEnd(before: String): Char? {
        val words = sentence(before) ?: return null
        if (words.size < MIN_WORDS || before.trimEnd(' ').length != words.last().range.last + 1) return null
        if (before.length - before.trimEnd(' ').length > 1) return null
        val plain = words.map { it.value.lowercase().replace('\u2019', '\'') }
        return if (soundsLikeQuestion(plain) || marker(plain)?.lastOrNull() == '?') '?' else '.'
    }

    /** "do you...", "what time is...", "hey can you...": the model misses many questions at the very end. */
    private fun soundsLikeQuestion(words: List<String>): Boolean {
        val w = words.dropWhile { it in OPENERS }
        if (w.size < 2) return false
        return (w[0] in ASKING && w[1] in VERBS_FIRST) || (w[0] in VERBS_FIRST && w[1] in SUBJECTS) ||
                (w[0] == "what" && w.size > 2 && w[2] in VERBS_FIRST) || (w[0] == "how" && w[1] in HOW)
    }

    /** The words since the last sentence end or line break. Null if there's something in there that isn't plain writing. */
    private fun sentence(before: String): List<MatchResult>? {
        val start = before.indexOfLast { it in ".!?\n" } + 1
        val words = WORD.findAll(before, start).toList()
        if (words.isEmpty()) return null
        for (c in before.substring(start)) {
            if (!c.isLetterOrDigit() && c !in " ,'\u2019") return null
        }
        return words
    }

    companion object {
        /** A mark is only decided once this many more words are there to judge it by. */
        const val LOOKAHEAD = 3
        /** Anything shorter is more likely a list item or a label than a sentence. */
        const val MIN_WORDS = 4
        private val OPENERS = setOf("hey", "so", "and", "but", "ok", "okay", "yeah", "oh", "babe", "bro", "well", "hi", "yo", "no")
        private val ASKING = setOf("what", "where", "who", "why", "how", "when", "which")
        private val VERBS_FIRST = setOf(
            "is", "are", "am", "was", "were", "do", "does", "did", "can", "could", "will", "would", "should",
            "have", "has", "had", "isn't", "aren't", "don't", "doesn't", "didn't", "can't", "won't", "wouldn't"
        )
        private val SUBJECTS = setOf("i", "you", "we", "he", "she", "they", "it", "that", "this", "there", "your", "my", "the")
        private val HOW = setOf("much", "many", "long", "far", "come", "often")
        private val WORD = Regex("[\\p{L}\\p{N}'\u2019]+")
    }
}
