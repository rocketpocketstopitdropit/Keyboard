package com.example.customkeyboard

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.util.concurrent.Executors

/**
 * What the keyboard has learned from the person's own typing: how often
 * they use each word, and which word tends to follow which. Only real
 * words count (the built-in dictionary plus words the person has chosen to
 * add), and everything stays on the device. Counts decay over time so old
 * habits fade, and the tables are capped so the file can't grow without
 * bound.
 *
 * Only ever touched from the keyboard's main thread; the file write is
 * handed a finished string and runs on a background thread. Saving waits
 * for a pause in typing (see [flush]) so it never lands between keystrokes.
 */
class UserLanguageModel {

    private val unigrams = HashMap<String, Float>()
    private val bigrams = HashMap<String, HashMap<String, Float>>()
    /**
     * Several words in a row -> what this person says next, learned from
     * finished messages. Runs start at two words and only get longer where
     * the person repeats themselves; see [learnSequence].
     */
    private val sequences = HashMap<String, HashMap<String, Float>>()
    private var unigramTotal = 0f
    private var eventsSinceMaintenance = 0
    private var eventsSinceSave = 0

    /** Words the person chose to add. They count as real words everywhere. */
    private val addedWords = LinkedHashSet<String>()

    /** Dictionary words the person took out. They are never suggested or used as corrections. */
    private val blockedWords = HashSet<String>()
    private var dictPrefs: SharedPreferences? = null

    /** Bumped whenever the set of usable words changes, so caches can rebuild. */
    var vocabularyVersion = 0
        private set

    /** Bumped on every change to the counts, so cached probabilities can be refreshed. */
    var dataVersion = 0
        private set

    /** Set by [WordPredictor]: whether a word is in the word list. */
    var inDictionary: (String) -> Boolean = { true }

    private var file: File? = null

    fun load(context: Context) {
        val f = File(context.filesDir, FILE_NAME)
        file = f
        dictPrefs = context.getSharedPreferences(DICT_PREFS, Context.MODE_PRIVATE)
        reloadAddedWords()
        if (!f.exists()) return
        try {
            f.forEachLine { line ->
                val parts = line.split('\t')
                when {
                    parts.size == 3 && parts[0] == "U" -> {
                        val c = parts[2].toFloatOrNull() ?: return@forEachLine
                        unigrams[parts[1]] = c
                    }
                    parts.size == 4 && parts[0] == "B" -> {
                        val c = parts[3].toFloatOrNull() ?: return@forEachLine
                        bigrams.getOrPut(parts[1]) { HashMap() }[parts[2]] = c
                    }
                    parts.size == 4 && parts[0] == "T" -> {
                        val c = parts[3].toFloatOrNull() ?: return@forEachLine
                        sequences.getOrPut(parts[1]) { HashMap() }[parts[2]] = c
                    }
                }
            }
        } catch (e: Exception) {
            // A damaged file just means starting fresh.
            unigrams.clear()
            bigrams.clear()
            sequences.clear()
        }
        unigramTotal = unigrams.values.sum()
        vocabularyVersion++
        dataVersion++
    }

    // ---------- the person's own words ----------

    fun isAdded(word: String): Boolean = addedWords.contains(word)

    fun addedWordList(): List<String> = addedWords.sorted()

    /** Reads the added words back from storage (after a restore from backup). */
    fun reloadAddedWords() {
        addedWords.clear()
        val stored = dictPrefs?.getStringSet(DICT_KEY, null)
        if (stored != null) addedWords.addAll(stored)
        blockedWords.clear()
        dictPrefs?.getStringSet(BLOCKED_KEY, null)?.let { blockedWords.addAll(it) }
        vocabularyVersion++
        dataVersion++
    }

    fun addWord(word: String): Boolean {
        val unblocked = blockedWords.remove(word)
        if (!addedWords.add(word) && !unblocked) return false
        persistAdded()
        vocabularyVersion++
        dataVersion++
        return true
    }

    fun removeWord(word: String): Boolean {
        if (!addedWords.remove(word)) return false
        persistAdded()
        vocabularyVersion++
        dataVersion++
        return true
    }

    fun clearAddedWords() {
        if (addedWords.isEmpty()) return
        addedWords.clear()
        persistAdded()
        vocabularyVersion++
        dataVersion++
    }

    private fun persistAdded() {
        dictPrefs?.edit()
            ?.putStringSet(DICT_KEY, HashSet<String>(addedWords))
            ?.putStringSet(BLOCKED_KEY, HashSet<String>(blockedWords))
            ?.apply()
    }

    fun isBlocked(word: String): Boolean = blockedWords.contains(word)

    fun blockedWordList(): List<String> = blockedWords.sorted()

    /** Takes a word out completely: not added, not learned, never suggested. */
    fun blockWord(word: String): Boolean {
        val wasAdded = addedWords.remove(word)
        val newlyBlocked = blockedWords.add(word)
        if (!wasAdded && !newlyBlocked) return false
        persistAdded()
        vocabularyVersion++
        retainWords { it != word }
        dataVersion++
        save()
        return true
    }

    /** Puts a dictionary word the person took out back in. */
    fun unblockWord(word: String): Boolean {
        if (!blockedWords.remove(word)) return false
        persistAdded()
        vocabularyVersion++
        dataVersion++
        return true
    }

    // ---------- counts ----------

    fun unigramCount(word: String): Float = unigrams[word] ?: 0f
    fun unigramTotal(): Float = unigramTotal
    fun bigramRow(previous: String): Map<String, Float>? = bigrams[previous]

    /** The words most often typed right before [word]. */
    fun wordsBefore(word: String, count: Int): List<String> {
        val found = ArrayList<Pair<String, Float>>()
        for ((prev, row) in bigrams) row[word]?.let { found.add(prev to it) }
        return found.sortedByDescending { it.second }.take(count).map { it.first }
    }

    private fun inListOrMarker(word: String): Boolean = word == WordPredictor.START || inDictionary(word)

    fun sequenceRow(words: String): Map<String, Float>? = sequences[words]

    /**
     * [word] came after [before] (the sentence so far) in a finished message.
     *
     * How far back it remembers is up to what the person actually repeats:
     * the first time, only the two words before. Each time the same thing
     * comes round again it reaches about twice as far, up to the whole
     * sentence, but it stops once a shorter run already settles what's next.
     */
    fun learnSequence(before: List<String>, word: String) {
        if (before.size < 2) return
        fun key(depth: Int) = before.subList(before.size - depth, before.size).joinToString(" ")
        var known = 1
        var settled = false
        while (known < before.size && !settled) {
            val row = sequences[key(known + 1)] ?: break
            val seen = row[word] ?: break
            known++
            settled = seen >= SETTLED_AT && seen >= 0.9f * row.values.sum()
        }
        val depth = when {
            known == 1 -> 2
            settled -> known
            else -> minOf(before.size, 2 * known + 1)
        }
        for (d in 2..depth) {
            val row = sequences.getOrPut(key(d)) { HashMap() }
            row[word] = (row[word] ?: 0f) + 1f
        }
        dataVersion++
        eventsSinceSave++
    }

    fun wordsUsedAtLeast(count: Float): List<String> =
        unigrams.entries.filter { it.value >= count }.map { it.key }

    /** A word outside the dictionary starts (or stops) being offered as its count passes [OFFER_AT]. */
    private fun noteCount(word: String, before: Float, after: Float) {
        if ((before >= OFFER_AT) != (after >= OFFER_AT) && !inDictionary(word)) vocabularyVersion++
    }

    fun learn(previous: String, word: String, weight: Float) {
        dataVersion++
        val before = unigrams[word] ?: 0f
        unigrams[word] = before + weight
        noteCount(word, before, before + weight)
        unigramTotal += weight
        if (previous.isNotEmpty()) {
            val row = bigrams.getOrPut(previous) { HashMap() }
            row[word] = (row[word] ?: 0f) + weight
        }
        eventsSinceMaintenance++
        eventsSinceSave++
    }

    /** Reverse a learn() — used when the person undoes an autocorrection. */
    fun unlearn(previous: String, word: String, weight: Float) {
        dataVersion++
        val c = unigrams[word]
        if (c != null) {
            val left = c - weight
            // A word that's in no list would be forgotten for good at zero, so it keeps a trace.
            if (left > 0f) unigrams[word] = left
            else if (inListOrMarker(word)) unigrams.remove(word)
            else unigrams[word] = MIN_KEEP
            noteCount(word, c, left)
            unigramTotal = (unigramTotal - minOf(c, weight)).coerceAtLeast(0f)
        }
        val row = bigrams[previous]
        if (row != null) {
            val b = row[word]
            if (b != null) {
                val left = b - weight
                if (left <= 0f) row.remove(word) else row[word] = left
            }
            if (row.isEmpty()) bigrams.remove(previous)
        }
        eventsSinceSave++
    }

    // ---------- export / import ----------

    /** A copy of how often each word has been used. */
    fun wordCounts(): Map<String, Float> = HashMap(unigrams)

    /** A copy of which word followed which, and how often. */
    fun pairCounts(): Map<String, Map<String, Float>> =
        bigrams.mapValues { HashMap(it.value) }

    /** Replace the added words with [words] (already checked by the caller). */
    fun replaceAddedWords(words: Collection<String>) {
        addedWords.clear()
        addedWords.addAll(words)
        persistAdded()
        vocabularyVersion++
        dataVersion++
    }

    /** Replace everything learned with these counts, and save right away. */
    fun replaceCounts(words: Map<String, Float>?, pairs: Map<String, Map<String, Float>>?) {
        if (words != null) {
            unigrams.clear()
            unigrams.putAll(words)
            unigramTotal = unigrams.values.sum()
        }
        if (pairs != null) {
            bigrams.clear()
            for ((p, row) in pairs) if (row.isNotEmpty()) bigrams[p] = HashMap(row)
        }
        vocabularyVersion++
        dataVersion++
        save()
    }

    /** Removes a word everywhere: from the added words and from everything learned. */
    fun forget(words: Set<String>) {
        var changed = false
        for (w in words) if (addedWords.remove(w)) changed = true
        if (changed) {
            persistAdded()
            vocabularyVersion++
        }
        retainWords { it !in words }
        save()
    }

    /** Drop anything learned about words that [keep] rejects (earlier versions stored non-words). */
    fun retainWords(keep: (String) -> Boolean) {
        var changed = false
        val uIt = unigrams.entries.iterator()
        while (uIt.hasNext()) {
            if (!keep(uIt.next().key)) {
                uIt.remove()
                changed = true
            }
        }
        val rowIt = bigrams.entries.iterator()
        while (rowIt.hasNext()) {
            val e = rowIt.next()
            if (!keep(e.key)) {
                rowIt.remove()
                changed = true
                continue
            }
            val cellIt = e.value.entries.iterator()
            while (cellIt.hasNext()) {
                if (!keep(cellIt.next().key)) {
                    cellIt.remove()
                    changed = true
                }
            }
            if (e.value.isEmpty()) rowIt.remove()
        }
        val tIt = sequences.entries.iterator()
        while (tIt.hasNext()) {
            val e = tIt.next()
            if (!e.key.split(' ').all(keep) || (e.value.keys.removeAll { !keep(it) } && e.value.isEmpty())) {
                tIt.remove()
                changed = true
            }
        }
        if (changed) {
            unigramTotal = unigrams.values.sum()
            vocabularyVersion++
            dataVersion++
            eventsSinceSave++
        }
    }

    fun clear(context: Context) {
        unigrams.clear()
        bigrams.clear()
        sequences.clear()
        unigramTotal = 0f
        vocabularyVersion++
        dataVersion++
        val f = file ?: File(context.filesDir, FILE_NAME)
        writer.execute { try { f.delete() } catch (e: Exception) { } }
    }

    /** Saves what's new. Call during a pause in typing, never between keystrokes. */
    fun flush() {
        if (eventsSinceSave > 0) save()
    }

    /** Housekeeping and saving, for when the keyboard is closed. */
    fun tidyUp() {
        if (eventsSinceMaintenance >= MAINTENANCE_EVERY) {
            // Closed rarely enough to be several rounds behind: catch up.
            repeat(minOf(eventsSinceMaintenance / MAINTENANCE_EVERY, 5)) { decayAndPrune() }
            eventsSinceMaintenance = 0
            save()
        }
        flush()
    }

    /** How often each word has been used. Not a copy: don't keep or change it. */
    fun counts(): Map<String, Float> = unigrams

    /** Fade old counts a little, drop what has faded away, and enforce the caps. */
    private fun decayAndPrune() {
        val uIt = unigrams.entries.iterator()
        while (uIt.hasNext()) {
            val e = uIt.next()
            e.setValue(e.value * DECAY)
            if (e.value < MIN_KEEP) {
                // Names and slang that are in no list stay known, just faintly.
                if (inListOrMarker(e.key)) uIt.remove() else e.setValue(MIN_KEEP)
            }
        }
        val rowIt = bigrams.entries.iterator()
        while (rowIt.hasNext()) {
            val row = rowIt.next().value
            val cellIt = row.entries.iterator()
            while (cellIt.hasNext()) {
                val e = cellIt.next()
                e.setValue(e.value * PAIR_DECAY)
                if (e.value < MIN_KEEP_PAIR) cellIt.remove()
            }
            if (row.isEmpty()) rowIt.remove()
        }
        for (row in sequences.values) {
            for (e in row.entries) e.setValue(e.value * PAIR_DECAY)
            row.entries.removeAll { it.value < MIN_KEEP_PAIR }
        }
        sequences.entries.removeAll { it.value.isEmpty() }
        val runs = sequences.values.sumOf { it.size }
        if (runs > MAX_SEQUENCES) {
            val all = ArrayList<Float>(runs)
            for (row in sequences.values) all.addAll(row.values)
            all.sort()
            val cutoff = all[runs - MAX_SEQUENCES]
            for (row in sequences.values) row.entries.removeAll { it.value < cutoff }
            sequences.entries.removeAll { it.value.isEmpty() }
        }
        if (unigrams.size > MAX_UNIGRAMS) {
            val cutoff = unigrams.values.sorted()[unigrams.size - MAX_UNIGRAMS]
            unigrams.entries.removeAll { it.value < cutoff && inListOrMarker(it.key) }
        }
        val pairs = bigrams.values.sumOf { row -> row.size }
        if (pairs > MAX_BIGRAMS) {
            val all = ArrayList<Float>(pairs)
            for (row in bigrams.values) all.addAll(row.values)
            all.sort()
            val cutoff = all[pairs - MAX_BIGRAMS]
            for (row in bigrams.values) row.entries.removeAll { it.value < cutoff }
            bigrams.entries.removeAll { it.value.isEmpty() }
        }
        unigramTotal = unigrams.values.sum()
        vocabularyVersion++
        dataVersion++
    }

    private fun save() {
        val f = file ?: return
        eventsSinceSave = 0
        val sb = StringBuilder()
        for ((w, c) in unigrams) sb.append("U\t").append(w).append('\t').append(c).append('\n')
        for ((p, row) in sequences) {
            for ((w, c) in row) sb.append("T\t").append(p).append('\t').append(w).append('\t').append(c).append('\n')
        }
        for ((p, row) in bigrams) {
            for ((w, c) in row) {
                sb.append("B\t").append(p).append('\t').append(w).append('\t').append(c).append('\n')
            }
        }
        val text = sb.toString()
        writer.execute {
            try {
                val tmp = File(f.parentFile, FILE_NAME + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(f)) {
                    f.writeText(text)
                    tmp.delete()
                }
            } catch (e: Exception) {
                // Losing one save is fine; the next one will catch up.
            }
        }
    }

    companion object {
        /** Used more than once: a word outside the everyday dictionary may now be suggested. */
        const val OFFER_AT = 1.5f
        private const val FILE_NAME = "learned_words.tsv"
        private const val DICT_PREFS = "user_dictionary"
        private const val DICT_KEY = "words"
        private const val BLOCKED_KEY = "blocked_words"
        private const val MAINTENANCE_EVERY = 400
        private const val DECAY = 0.96f
        private const val MIN_KEEP = 0.4f
        /** Which word follows which is remembered about three times as long: one use lasts ~28,000 words. */
        private const val PAIR_DECAY = 0.98f
        private const val MIN_KEEP_PAIR = 0.25f
        private const val MAX_UNIGRAMS = 4000
        private const val MAX_BIGRAMS = 20000
        private const val MAX_SEQUENCES = 30000
        /** Said this often after the same words: no need to look further back. */
        private const val SETTLED_AT = 6f
        private val writer = Executors.newSingleThreadExecutor()
    }
}
