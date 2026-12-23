package com.example.customkeyboard

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.widget.doAfterTextChanged

class KeyEditorActivity : Activity() {

    private lateinit var previewHolder: FrameLayout
    /** Lets the lookup box refresh the added-words list below it. */
    private var refreshWordsListLater: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WordPredictor.init(this)

        val matchParent = ViewGroup.LayoutParams.MATCH_PARENT
        val wrapContent = ViewGroup.LayoutParams.WRAP_CONTENT

        val screen = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(24), dp(12), dp(12))
        }

        screen.addView(TextView(this).apply {
            text = "Tap any key to edit it. The controls below change this preview right away."
            textSize = 13f
            setPadding(0, 0, 0, dp(12))
        })

        previewHolder = FrameLayout(this)
        screen.addView(previewHolder, LinearLayout.LayoutParams(matchParent, wrapContent))

        val controls = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        controls.addView(
            toggleRow("Split Thumb layout", KeyboardPrefs.getSplitLayout(this)) {
                KeyboardPrefs.setSplitLayout(this, it); rebuildPreview()
            }
        )
        controls.addView(TextView(this).apply {
            text = "Split halves on a wide screen, a compact version on a narrow one. Turn it off for the " +
                    "original layout. Your customised keys work in both."
            textSize = 12f
            alpha = 0.7f
        })
        controls.addView(
            sliderRow("Key height", 24, 72, KeyboardPrefs.getKeyHeight(this), "dp") {
                KeyboardPrefs.setKeyHeight(this, it); rebuildPreview()
            }
        )
        controls.addView(
            sliderRow("Key width", 50, 100, KeyboardPrefs.getKeyWidth(this), "%") {
                KeyboardPrefs.setKeyWidth(this, it); rebuildPreview()
            }
        )
        controls.addView(
            sliderRow("Key spacing", 0, 8, KeyboardPrefs.getKeySpacing(this), "dp") {
                KeyboardPrefs.setKeySpacing(this, it); rebuildPreview()
            }
        )
        controls.addView(
            sliderRow("Haptic intensity", 0, 100, KeyboardPrefs.getHapticIntensity(this), "%") {
                KeyboardPrefs.setHapticIntensity(this, it)
            }
        )
        controls.addView(
            toggleRow("Show number row", KeyboardPrefs.getShowNumberRow(this)) {
                KeyboardPrefs.setShowNumberRow(this, it); rebuildPreview()
            }
        )
        controls.addView(
            toggleRow("Show corner hints", KeyboardPrefs.getShowHints(this)) {
                KeyboardPrefs.setShowHints(this, it); rebuildPreview()
            }
        )
        controls.addView(
            toggleRow("Highlight predicted key", KeyboardPrefs.getShowPredictedHighlight(this)) {
                KeyboardPrefs.setShowPredictedHighlight(this, it); rebuildPreview()
            }
        )

        controls.addView(
            toggleRow("Learn from my typing", KeyboardPrefs.getLearnWords(this)) {
                KeyboardPrefs.setLearnWords(this, it)
            }
        )
        controls.addView(
            sliderRow("Prediction strength", 0, 100, KeyboardPrefs.getPredictionStrength(this), "%") {
                KeyboardPrefs.setPredictionStrength(this, it)
            }
        )
        controls.addView(TextView(this).apply {
            text = "How much the keyboard widens the key it expects next. Higher helps when the guess is right; " +
                    "0 turns it off. Where your finger lands always counts most."
            textSize = 12f
            alpha = 0.7f
        })
        controls.addView(
            toggleRow("Capitalize new sentences", KeyboardPrefs.getAutoCapitalize(this)) {
                KeyboardPrefs.setAutoCapitalize(this, it)
            }
        )
        controls.addView(
            toggleRow("Double-tap space for a period", KeyboardPrefs.getDoubleSpacePeriod(this)) {
                KeyboardPrefs.setDoubleSpacePeriod(this, it)
            }
        )
        val pause = { v: Int -> if (v < 3) "Off" else "${v / 10}.${v % 10} s" }
        controls.addView(
            sliderRow("Voice: pause that adds a comma", 2, 15, KeyboardPrefs.getVoiceCommaPause(this), "", pause) {
                KeyboardPrefs.setVoiceCommaPause(this, it)
            }
        )
        controls.addView(
            sliderRow("Voice: pause that adds a period", 2, 25, KeyboardPrefs.getVoicePeriodPause(this), "", pause) {
                KeyboardPrefs.setVoicePeriodPause(this, it)
            }
        )
        controls.addView(TextView(this).apply {
            text = "Only used where voice typing didn't already hear a comma, period or question mark. Shorter adds more. " +
                    "Applies the next time you tap the mic."
            textSize = 12f
            alpha = 0.7f
        })
        // ---- Touch log: why each letter came out as it did ----
        controls.addView(Button(this).apply {
            text = "Touch log"
            isAllCaps = false
            setOnClickListener {
                val log = TouchLog.text().ifEmpty { "Nothing yet. Type something, then come back." }
                AlertDialog.Builder(this@KeyEditorActivity)
                    .setTitle("Touch log, newest first")
                    .setMessage(log)
                    .setPositiveButton("Copy") { _, _ ->
                        confirm("Copy the touch log? It shows what you've typed recently.") {
                            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            clipboard.setPrimaryClip(ClipData.newPlainText("Touch log", log))
                        }
                    }
                    .setNeutralButton("Clear") { _, _ -> confirm("Clear the touch log?") { TouchLog.clear() } }
                    .setNegativeButton("Close", null)
                    .show()
            }
        })
        controls.addView(TextView(this).apply {
            text = "About the last 1,500 letters and changes: the word the keyboard thought you were typing, the key under your finger, " +
                    "what it typed and what it expected. Cleared when the keyboard restarts; never sent anywhere."
            textSize = 12f
            alpha = 0.7f
        })
        // ---- Swaps: what gets corrected, how often, and what was learned from backspacing ----
        controls.addView(Button(this).apply {
            text = "Corrections and how often"
            isAllCaps = false
            setOnClickListener { showSwaps() }
        })
        controls.addView(TextView(this).apply {
            text = "Every typo the keyboard has changed, with counts, and the ones you fixed with backspace. " +
                    "Fix the same typo the same way ${Swaps.LEARN_AT} times and it's corrected for you after that."
            textSize = 12f
            alpha = 0.7f
        })
        // ---- Look up a word: is it in the keyboard's word data, and what happens when it's typed? ----
        controls.addView(TextView(this).apply {
            text = "Look up a word"
            textSize = 14f
            setPadding(0, dp(16), 0, dp(4))
        })
        val lookupInput = EditText(this).apply {
            hint = "Type a word or a misspelling to check"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val lookupResult = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(4), 0, dp(4))
        }
        val lookupButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val takeOutButton = Button(this).apply { text = "Remove from keyboard" }
        val putBackButton = Button(this).apply { text = "Add to keyboard" }
        lookupButtons.addView(takeOutButton, LinearLayout.LayoutParams(0, wrapContent, 1f))
        lookupButtons.addView(putBackButton, LinearLayout.LayoutParams(0, wrapContent, 1f))
        val blockedList = TextView(this).apply {
            textSize = 12f
            alpha = 0.7f
            setPadding(0, dp(4), 0, dp(4))
        }

        fun refreshBlockedList() {
            val list = WordPredictor.blockedWords()
            blockedList.text = if (list.isEmpty()) "" else "Removed by you (${list.size}): " + list.joinToString(", ")
            blockedList.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
        }

        val chipsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val chipsScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipsRow)
        }
        chipsRow.addView(TextView(this).apply { text = "Look up: "; textSize = 12f; alpha = 0.7f })

        fun refreshLookup() {
            val typed = lookupInput.text.toString().trim()
            while (chipsRow.childCount > 1) chipsRow.removeViewAt(1)
            if (typed.isEmpty()) {
                lookupResult.text = "Type any word, including a misspelling, to see where it's stored, " +
                    "where its suggestions come from, and what space changes it to."
                lookupButtons.visibility = View.GONE
                chipsScroll.visibility = View.GONE
                return
            }
            val st = WordPredictor.lookup(typed)
            fun shown(w: String) = if (w == WordPredictor.START) "(start of a sentence)" else w
            fun list(ws: List<String>) = ws.joinToString(", ") { shown(it) }
            val out = StringBuilder()

            // Where it's stored.
            out.append(if (st.usable) "✓ \"${st.word}\" is a word the keyboard uses.\n" else "✗ \"${st.word}\" is not a word the keyboard uses.\n")
            if (st.sources.isNotEmpty()) {
                out.append("Stored in:\n")
                for (src in st.sources) out.append("  • ").append(src).append('\n')
            } else {
                out.append("Not stored in any word list or your added words.\n")
            }
            if (st.blocked) out.append("You removed it, so it's never suggested or used as a correction.\n")
            if (st.removedByApp) out.append("The app's junk-word list (removed_words.txt) filters it out of the big list.\n")
            if (!st.plain) out.append("It isn't a plain word (letters and inner apostrophes only), so it can't be stored.\n")

            // What the keyboard learned from you.
            out.append('\n')
            if (st.timesTyped >= 0.5f) {
                out.append("Your typing: about ${Math.round(st.timesTyped)} times recently.")
                if (st.typedBefore.isNotEmpty()) out.append(" Usually after: ${list(st.typedBefore)}.")
                if (st.typedAfter.isNotEmpty()) out.append(" Usually followed by: ${list(st.typedAfter)}.")
                out.append('\n')
            } else {
                out.append("Your typing: never learned from what you typed.\n")
            }

            // The conversation data behind next-word guesses.
            val seen = st.corpusSeen
            when {
                seen == null -> {
                    out.append("Conversation data: still loading…\n")
                    lookupInput.postDelayed({ refreshLookup() }, 1500L)
                }
                seen <= 0f && st.corpusBefore.isEmpty() -> out.append("Conversation data: never seen.\n")
                else -> {
                    out.append("Conversation data: seen ${"%,d".format(Math.round(seen))} times.")
                    if (st.corpusBefore.isNotEmpty()) out.append(" Usually after: ${list(st.corpusBefore)}.")
                    if (st.corpusAfter.isNotEmpty()) out.append(" Usually followed by: ${list(st.corpusAfter)}.")
                    out.append('\n')
                }
            }

            // What happens when it's typed.
            out.append('\n')
            val correction = if (st.word.length >= 2) Autocorrector.correctionFor(st.word) else null
            if (correction != null && !correction.equals(st.word, ignoreCase = true)) {
                val (cost, steps) = Autocorrector.explain(st.word, correction)
                out.append("Typed and followed by space, it changes to \"$correction\"")
                if (steps.isNotEmpty()) out.append(": ").append(steps.joinToString(", "))
                out.append(".\n")
                if (!st.usable) {
                    out.append("  (${"%.1f".format(cost)} of the ${"%.1f".format(Autocorrector.allowedDistance(st.word.length))} " +
                        "allowed for a ${st.word.length}-letter word; likelier words win ties.)\n")
                } else {
                    out.append("  (It's a rare entry in the big list, and \"$correction\" is far more common and one slip away.)\n")
                }
            } else if (st.usable) {
                out.append("Typed and followed by space, it's kept exactly as typed.\n")
            } else {
                out.append("Typed and followed by space, it's kept as typed: no real word is close enough.\n")
            }
            val bar = Autocorrector.bar(st.word, "")
            out.append("Suggestion bar while typing it: ")
                .append(bar.chips.joinToString("  |  "))
            lookupResult.text = out.toString()

            // Tap a related word to look that one up too.
            val related = LinkedHashSet<String>()
            correction?.let { related.add(WordPredictor.normalize(it)) }
            for (w in bar.chips) related.add(WordPredictor.normalize(w))
            if (!st.usable) for (w in Autocorrector.nearMatches(st.word)) related.add(w)
            related.remove(st.word)
            for (w in related) {
                chipsRow.addView(Button(this).apply {
                    text = w
                    isAllCaps = false
                    textSize = 12f
                    setOnClickListener {
                        lookupInput.setText(w)
                        lookupInput.setSelection(w.length)
                    }
                })
            }
            chipsScroll.visibility = if (related.isEmpty()) View.GONE else View.VISIBLE

            takeOutButton.visibility = if (st.usable) View.VISIBLE else View.GONE
            putBackButton.text = if (st.blocked) "Put back" else "Add as my word"
            putBackButton.visibility = if (!st.usable && (st.blocked || st.plain)) View.VISIBLE else View.GONE
            lookupButtons.visibility = View.VISIBLE
        }

        takeOutButton.setOnClickListener {
            val w = lookupInput.text.toString().trim()
            confirm("Remove \"$w\" from the keyboard? What it learned about that word is deleted too.") {
                if (WordPredictor.blockWord(w)) {
                    Toast.makeText(this, "Removed \"$w\". It won't be suggested again.", Toast.LENGTH_SHORT).show()
                }
                refreshLookup()
                refreshBlockedList()
                refreshWordsListLater?.invoke()
            }
        }
        putBackButton.setOnClickListener {
            val w = lookupInput.text.toString().trim()
            confirm("Save \"$w\" to the keyboard?") {
                val ok = WordPredictor.addWord(w)
                Toast.makeText(
                    this,
                    if (ok) "\"$w\" is in the keyboard." else "Couldn't add that word.",
                    Toast.LENGTH_SHORT
                ).show()
                refreshLookup()
                refreshBlockedList()
                refreshWordsListLater?.invoke()
            }
        }
        lookupInput.doAfterTextChanged { refreshLookup() }
        controls.addView(lookupInput)
        controls.addView(lookupResult)
        controls.addView(chipsScroll)
        controls.addView(lookupButtons)
        controls.addView(blockedList)
        refreshLookup()
        refreshBlockedList()

        val wordsList = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(4), 0, dp(8))
        }
        fun refreshWordsList() {
            val list = WordPredictor.addedWords()
            wordsList.text = if (list.isEmpty()) "No added words yet." else list.joinToString(", ")
        }
        val wordInput = EditText(this).apply {
            hint = "Type a word to add or remove"
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        controls.addView(TextView(this).apply {
            text = "My words (only real words are ever suggested; add your own here)"
            textSize = 14f
            setPadding(0, dp(16), 0, dp(4))
        })
        controls.addView(wordInput)
        val wordButtons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wordButtons.addView(Button(this).apply {
            text = "Add"
            setOnClickListener {
                val w = wordInput.text.toString().trim()
                if (w.isEmpty()) {
                    Toast.makeText(this@KeyEditorActivity, "Type a word first.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                confirm("Save \"$w\" to your words?") {
                    val message = if (WordPredictor.addWord(w)) "Added to your words." else "Already a known word, or not a plain word."
                    Toast.makeText(this@KeyEditorActivity, message, Toast.LENGTH_SHORT).show()
                    wordInput.setText("")
                    refreshWordsList()
                }
            }
        }, LinearLayout.LayoutParams(0, wrapContent, 1f))
        wordButtons.addView(Button(this).apply {
            text = "Remove"
            setOnClickListener {
                val w = wordInput.text.toString().trim()
                if (w.isEmpty()) {
                    Toast.makeText(this@KeyEditorActivity, "Type a word first.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                confirm("Remove \"$w\" from your words?") {
                    val message = if (WordPredictor.removeWord(w)) "Removed." else "That isn't one of your added words."
                    Toast.makeText(this@KeyEditorActivity, message, Toast.LENGTH_SHORT).show()
                    wordInput.setText("")
                    refreshWordsList()
                }
            }
        }, LinearLayout.LayoutParams(0, wrapContent, 1f))
        wordButtons.addView(Button(this).apply {
            text = "Clear all"
            setOnClickListener {
                confirm("Delete all ${WordPredictor.addedWords().size} of your added words? This can't be undone.") {
                    WordPredictor.clearAddedWords()
                    refreshWordsList()
                }
            }
        }, LinearLayout.LayoutParams(0, wrapContent, 1f))
        controls.addView(wordButtons)
        controls.addView(wordsList)
        refreshWordsList()
        refreshWordsListLater = { refreshWordsList() }
        controls.addView(Button(this).apply {
            text = "Clear learned words"
            setOnClickListener {
                confirm("Delete everything the keyboard has learned from your typing, including where your fingers land? This can't be undone.") {
                    WordPredictor.clearLearned(this@KeyEditorActivity)
                    TouchProfiles.clear(this@KeyEditorActivity)
                    Toast.makeText(this@KeyEditorActivity, "Learned words cleared", Toast.LENGTH_SHORT).show()
                }
            }
        })
        controls.addView(Button(this).apply {
            text = "Export my words to a file"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TITLE, "keyboard-words.txt")
                }
                confirm("Export your words to a file?") {
                    startActivityForResult(intent, REQUEST_EXPORT_WORDS)
                }
            }
        })
        controls.addView(Button(this).apply {
            text = "Import words from a file"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "text/*"
                }
                startActivityForResult(intent, REQUEST_IMPORT_WORDS)
            }
        })
        controls.addView(TextView(this).apply {
            text = "The file lists your added words and everything learned from your typing. " +
                "Edit it in any text app; importing replaces what's on the phone with what's in the file."
            textSize = 12f
            alpha = 0.7f
            setPadding(0, 0, 0, dp(4))
        })
        controls.addView(TextView(this).apply {
            text = "Backup"
            textSize = 14f
            setPadding(0, dp(16), 0, dp(4))
        })
        controls.addView(Button(this).apply {
            text = "Copy settings backup"
            setOnClickListener {
                confirm("Copy your settings to the clipboard? It replaces what's copied there now.") {
                    val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(
                        ClipData.newPlainText("Keyboard settings", SettingsBackup.export(this@KeyEditorActivity))
                    )
                    Toast.makeText(
                        this@KeyEditorActivity,
                        "Copied. Paste it into a note to keep it safe.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        })
        controls.addView(Button(this).apply {
            text = "Restore settings from clipboard"
            setOnClickListener {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                val clip = clipboard.primaryClip
                val text = if (clip != null && clip.itemCount > 0) {
                    clip.getItemAt(0).coerceToText(this@KeyEditorActivity)?.toString()
                } else {
                    null
                }
                if (text.isNullOrBlank()) {
                    Toast.makeText(this@KeyEditorActivity, "Nothing on the clipboard.", Toast.LENGTH_SHORT).show()
                } else {
                    confirm("Replace your current settings and added words with the backup on the clipboard?") {
                        try {
                            val count = SettingsBackup.restore(this@KeyEditorActivity, text)
                            WordPredictor.reloadUserWords()
                            Toast.makeText(this@KeyEditorActivity, "Restored $count settings.", Toast.LENGTH_SHORT).show()
                            recreate()
                        } catch (e: Exception) {
                            Toast.makeText(
                                this@KeyEditorActivity,
                                "That isn't a keyboard settings backup.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
        })
        controls.addView(TextView(this).apply {
            text = "GIF search (Klipy API key)"
            textSize = 14f
            setPadding(0, dp(16), 0, dp(4))
        })
        controls.addView(EditText(this).apply {
            hint = "Paste your key from klipy.com/developers"
            setText(KeyboardPrefs.getKlipyKey(this@KeyEditorActivity))
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            doAfterTextChanged {
                KeyboardPrefs.setKlipyKey(this@KeyEditorActivity, it?.toString()?.trim() ?: "")
            }
        })

        screen.addView(
            ScrollView(this).apply { addView(controls) },
            LinearLayout.LayoutParams(matchParent, 0, 1f)
        )

        // Every change above already saves itself instantly — this button is
        // just a reassuring confirmation, not a requirement.
        screen.addView(Button(this).apply {
            text = "Save"
            setOnClickListener {
                Toast.makeText(this@KeyEditorActivity, "Settings saved", Toast.LENGTH_SHORT).show()
            }
        })

        setContentView(screen)
        rebuildPreview()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) return
        when (requestCode) {
            REQUEST_EXPORT_WORDS -> try {
                val text = WordListFile.export()
                contentResolver.openOutputStream(uri, "wt")?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                    ?: throw Exception("couldn't open the file")
                Toast.makeText(this, "Words exported.", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this, "Export failed: ${e.message}", Toast.LENGTH_LONG).show()
            }
            // Asked after the file is picked, right before anything is replaced.
            REQUEST_IMPORT_WORDS -> confirm(
                "Import this file? Each section in it replaces what's on the phone now. This can't be undone."
            ) { importWords(uri) }
        }
    }

    private fun importWords(uri: Uri) {
        val result = try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                ?: throw Exception("couldn't open the file")
            if (bytes.size > 5_000_000) throw Exception("that file is too big")
            WordListFile.import(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            AlertDialog.Builder(this)
                .setTitle("Import failed")
                .setMessage(e.message ?: "That file couldn't be read.")
                .setPositiveButton("OK", null)
                .show()
            return
        }
        val lines = ArrayList<String>()
        result.added?.let { lines.add("Added words: $it") }
        result.words?.let { lines.add("Learned words: $it") }
        result.pairs?.let { lines.add("Word pairs: $it") }
        if (result.skipped.isNotEmpty()) {
            lines.add("")
            lines.add("Skipped ${result.skipped.size} line(s):")
            lines.addAll(result.skipped.take(15))
            if (result.skipped.size > 15) lines.add("…and ${result.skipped.size - 15} more")
        }
        AlertDialog.Builder(this)
            .setTitle("Words imported")
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton("OK") { _, _ -> recreate() }
            .setOnCancelListener { recreate() }
            .show()
    }

    private fun showSwaps() {
        val swaps = Swaps.all()
        val rows = swaps.map { s ->
            val parts = ArrayList<String>()
            if (s.made > 0) parts.add("changed ${s.made}x")
            if (s.undone > 0) parts.add("you undid ${s.undone}x")
            if (s.fixed > 0) parts.add("you fixed ${s.fixed}x" + if (s.learned) ", learned" else "")
            "${s.typed} \u2192 ${s.word}\n${parts.joinToString(", ")}"
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (swaps.isEmpty()) "No corrections yet" else "Corrections, most often first")
            .setNegativeButton("Close", null)
        if (rows.isNotEmpty()) {
            dialog.setItems(rows.toTypedArray()) { _, which ->
                val s = swaps[which]
                confirm("Forget the counts for \"${s.typed}\" \u2192 \"${s.word}\"?" +
                        if (s.learned) " It also stops being corrected because you taught it." else "") {
                    Swaps.forget(s)
                    showSwaps()
                }
            }
        }
        dialog.show()
    }

    /** Asks "Are you sure?" and runs [action] only on Yes. */
    private fun confirm(message: String, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setTitle("Are you sure?")
            .setMessage(message)
            .setPositiveButton("Yes") { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun rebuildPreview() {
        previewHolder.removeAllViews()
        val built = KeyboardBuilder.build(
            context = this,
            page = KeyboardPage.LETTERS,
            onTap = { _ -> },
            onFlick = { _, _ -> },
            onAccessory = { _ -> }
        )
        for (kv in built.keys) {
            val address = kv.tag as? KeyAddress ?: continue
            kv.setOnClickListener { openEditDialog(address.row, address.col) }
        }
        previewHolder.addView(
            built.root,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun openEditDialog(row: Int, col: Int) {
        val default = KeyboardLayout.defaultFor(row, col)
        val current = KeyLayoutStore.effectiveConfig(this, row, col, default)

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }

        fun field(hint: String, initial: String?): EditText {
            val et = EditText(this)
            et.hint = hint
            et.setText(initial ?: "")
            container.addView(et)
            return et
        }

        val labelField = field("Label (what typing this key produces)", current.label)
        val tlField = field("Flick top-left (optional)", current.topLeft)
        val trField = field("Flick top-right (optional)", current.topRight)
        val blField = field("Flick bottom-left (optional)", current.bottomLeft)
        val brField = field("Flick bottom-right (optional)", current.bottomRight)

        var selectedColor: String? = current.colorHex
        container.addView(TextView(this).apply {
            text = "Key color (tap one; gray = use theme default):"
            setPadding(0, dp(12), 0, dp(8))
        })
        val swatchRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val palette = listOf(null, "#E74C3C", "#E67E22", "#F1C40F", "#2ECC71", "#3498DB", "#9B59B6")
        palette.forEach { hex ->
            val swatch = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(6) }
                setBackgroundColor(if (hex != null) Color.parseColor(hex) else Color.DKGRAY)
                setOnClickListener { selectedColor = hex }
            }
            swatchRow.addView(swatch)
        }
        container.addView(swatchRow)

        var customHeightEnabled = current.heightDp != null
        var customHeightValue = current.heightDp ?: KeyboardPrefs.getKeyHeight(this)
        container.addView(
            toggleRow("Custom height for this key", customHeightEnabled) { customHeightEnabled = it }
        )
        container.addView(
            sliderRow("Key height override", 24, 90, customHeightValue, "dp") { customHeightValue = it }
        )

        val dialog = AlertDialog.Builder(this)
            .setTitle("Edit key")
            .setView(ScrollView(this).apply { addView(container) })
            .setPositiveButton("Save", null)
            .setNeutralButton("Reset to default", null)
            .setNegativeButton("Cancel", null)
            .show()
        // Set here rather than above so the editor stays open behind the
        // prompt, and Cancel goes back to it with nothing lost.
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            confirm("Save the changes to this key?") {
                val newLabel = labelField.text.toString().ifBlank { current.label }
                val override = KeyOverride(
                    label = newLabel,
                    topLeft = tlField.text.toString().ifBlank { null },
                    topRight = trField.text.toString().ifBlank { null },
                    bottomLeft = blField.text.toString().ifBlank { null },
                    bottomRight = brField.text.toString().ifBlank { null },
                    colorHex = selectedColor,
                    heightDp = if (customHeightEnabled) customHeightValue else null
                )
                KeyLayoutStore.setOverride(this, row, col, override)
                rebuildPreview()
                dialog.dismiss()
            }
        }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            confirm("Reset this key to its default? Your changes to it are deleted.") {
                KeyLayoutStore.clearOverride(this, row, col)
                rebuildPreview()
                dialog.dismiss()
            }
        }
    }

    private fun sliderRow(
        label: String, min: Int, max: Int, initial: Int, unit: String,
        show: (Int) -> String = { "$it$unit" },
        onChange: (Int) -> Unit
    ): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(10), 0, dp(10))
        }
        val valueText = TextView(this)
        val labelRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        labelRow.addView(TextView(this).apply {
            text = label
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        valueText.text = show(initial)
        labelRow.addView(valueText)
        row.addView(labelRow)

        val seekBar = SeekBar(this).apply {
            this.max = max - min
            progress = (initial - min).coerceIn(0, max - min)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    val value = progress + min
                    valueText.text = show(value)
                    if (fromUser) onChange(value)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
        }
        row.addView(seekBar)
        return row
    }

    private fun toggleRow(label: String, initial: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(8))
        }
        row.addView(TextView(this).apply {
            text = label
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(Switch(this).apply {
            isChecked = initial
            setOnCheckedChangeListener(CompoundButton.OnCheckedChangeListener { _, checked ->
                onChange(checked)
            })
        })
        return row
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
        ).toInt()

    companion object {
        private const val REQUEST_EXPORT_WORDS = 41
        private const val REQUEST_IMPORT_WORDS = 42
    }
}
