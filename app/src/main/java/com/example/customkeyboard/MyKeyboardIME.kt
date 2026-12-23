package com.example.customkeyboard

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.graphics.Rect
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.inputmethod.InputConnection
import android.os.SystemClock
import android.util.SparseArray
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.InputType
import android.content.ClipDescription
import android.graphics.Color
import android.view.Gravity
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.core.content.FileProvider
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputConnectionCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import java.io.File
import android.graphics.Typeface
import android.util.TypedValue
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlin.math.abs

class MyKeyboardIME : InputMethodService() {

    private enum class ShiftState { OFF, ONCE, LOCKED }

    private var page = KeyboardPage.LETTERS
    private var shiftState = ShiftState.OFF
    private var lastShiftTapTime = 0L

    private lateinit var keyboardContainer: FrameLayout
    private var builtRoot: View? = null
    private var micButton: TextView? = null
    private val letterKeys = mutableListOf<KeyView>()
    private val allKeys = mutableListOf<KeyView>()

    private var iconStrip: View? = null
    private var suggestionStrip: View? = null
    private var suggestionViews: List<TextView> = emptyList()
    /** Split Thumb: suggestions have their own spot, so the hotkeys always stay visible. */
    private var suggestionsSeparate = false
    private var stripEndInset = 0

    private var predictedKeyView: KeyView? = null

    private val currentWord = StringBuilder()
    private var previousWord: String = WordPredictor.START
    private var pendingCorrection: Pair<String, String>? = null
    private var pendingCorrectionPrev: String = ""
    private var autocorrectSuppressedWord: String? = null
    /** What came right after the corrected word: the space, or the punctuation mark that ended it. */
    private var pendingCorrectionTail = " "
    /**
     * Words the person undid a correction for ("em" put back after it became
     * "en"). They're left as typed from then on while the keyboard is running,
     * and are never added to the dictionary.
     */
    private val keepAsTyped = HashSet<String>()

    /** A word just learned from typing: the context it followed, the word, and its weight. */
    private class Learned(val previous: String, val word: String, val weight: Float)

    /** The latest words learned in this text box, newest last, so going back to fix one takes it back out. */
    private val recentlyLearned = ArrayList<Learned>()
    /** Recent automatic changes, corrected word -> what was typed, so editing one back counts as undoing it. */
    private val recentFixes = LinkedHashMap<String, String>()
    private var enterHoldRunnable: Runnable? = null
    private var learningAllowed = true
    private var autocorrectAllowed = true
    /** Whether the word so far may help decide which key was meant. */
    private var steeringAllowed = true

    private val uiHandler = Handler(Looper.getMainLooper())
    private var repeatRunnable: Runnable? = null

    // Double-space period and auto-capitalization state.
    private var spaceAfterWord = false
    private var lastWasSpace = false
    private var lastSpaceTime = 0L
    private var lastCharWordish = false
    // Letters typed straight after a number ("13th", "2nd", "5km") are never autocorrected.
    private var lastCharDigit = false
    private var wordAfterDigit = false
    private var sentenceEndPending = false
    private var shiftIsAuto = false
    /** The person switched off an automatic capital; don't force one on the next letter. */
    private var autoCapCancelled = false
    private var autoCapAllowed = true
    private var autoPeriodAllowed = true
    private val doubleSpaceMs = 700L

    // The space after the cursor was put there by the keyboard (an accepted
    // suggestion or an autocorrection), so punctuation typed next goes right
    // after the word instead of after that space.
    private var autoSpaced = false
    // That auto space now follows punctuation ("word, "), so a space tap is already done.
    private var punctAttached = false

    // Where the selection is, kept up to date by the system so backspace never has to ask the app.
    private var selStart = 0
    private var selEnd = 0

    // Predictions can wait for a pause in typing; the keys can't.
    private val predictionRunnable = Runnable { updatePredictionNow() }
    private val predictionDelayMs = 40L

    // Learned counts are saved during a pause in typing, never between keystrokes.
    private val flushRunnable = Runnable {
        WordPredictor.flush()
        TouchProfiles.save(this)
    }

    private fun scheduleFlush() {
        uiHandler.removeCallbacks(flushRunnable)
        uiHandler.postDelayed(flushRunnable, SAVE_DELAY_MS)
    }

    // How strongly the model's guess about the next letter widens that key (0-100).
    private var predictionStrength = 50
    private var letterPrior: Map<Char, Double> = emptyMap()

    // The word that a flick up on the space bar accepts (the centre suggestion).
    private var acceptWord: String? = null

    // The autocorrect answer for the word being typed, so pressing space doesn't redo the search.
    private var corrTyped: String? = null
    private var corrPrev = ""
    private var corrSwaps = -1
    private var corrResult: String? = null

    private fun correctionFor(typed: String): String? {
        if (corrTyped == typed && corrPrev == previousWord && corrSwaps == Swaps.version) return corrResult
        val result = Autocorrector.correctionFor(typed, previousWord)
        corrTyped = typed
        corrPrev = previousWord
        corrSwaps = Swaps.version
        corrResult = result
        return result
    }

    /** False on Split Thumb, whose cursor key does the cursor moving instead. */
    private var spaceBarMovesCursor = true

    private var hapticLevel = -1
    private var hapticEffect: Any? = null

    private val vibrator: Vibrator? by lazy { getSystemService(VIBRATOR_SERVICE) as? Vibrator }
    private val clipboardManager: ClipboardManager by lazy {
        getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
    }
    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener {
        val clip = clipboardManager.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString() else null
        if (!text.isNullOrBlank()) ClipboardHistoryStore.add(this, text)
    }

    private var voiceTyper: VoiceTyper? = null
    /** The mic is on. It stays on, through any silence, until it's tapped again. */
    private var listening = false
    /** The mic was tapped off and the last words are still being written out. */
    private var voiceFinishing = false

    // The word being typed is re-read from the text after a pause, so moving the
    // cursor, tapping into a word or switching pages never leaves it out of step.
    private val resyncRunnable = Runnable { resyncFromText() }
    private var lastKeyTime = 0L

    /** Never take over the whole screen with a separate text box (landscape, unfolded): type straight into the app. */
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onCreate() {
        super.onCreate()
        WordPredictor.init(this)
        clipboardManager.addPrimaryClipChangedListener(clipListener)
    }

    override fun onDestroy() {
        super.onDestroy()
        uiHandler.removeCallbacks(learnRunnable)
        learnWaiting()
        clipboardManager.removePrimaryClipChangedListener(clipListener)
        voiceTyper?.destroy()
    }

    override fun onCreateInputView(): View {
        keyboardContainer = FrameLayout(this)
        populateKeyboard()
        return keyboardContainer
    }

    private fun populateKeyboard() {
        stopRepeating()
        keyboardContainer.removeAllViews()
        predictedKeyView = null
        cancelAllTouches()
        keyRects = null

        val built = KeyboardBuilder.build(
            context = this,
            page = page,
            clipboardHistory = ClipboardHistoryStore.getAll(this),
            onTap = { cfg -> handleTap(cfg) },
            onFlick = { _, alt -> commitDirect(alt) },
            onAccessory = { action -> handleAccessory(action) },
            onSuggestion = { word -> onSuggestionTapped(word) },
            onStripFlickUp = { if (!wordMode) enterWordMode() },
            onStripTouch = { view, event -> onStripTouch(view, event) }
        )
        built.root.setOnTouchListener { _, event -> handleTouch(event) }
        built.root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> keyRects = null }
        keyboardContainer.addView(
            built.root,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        builtRoot = built.root
        micButton = built.micButton
        // The mic stays on when the keyboard is redrawn (symbols, emoji), so the button has to say so.
        if (voiceFinishing) micButton?.text = "\u2026" else if (listening) micButton?.text = "\u23FA"
        iconStrip = built.iconStrip
        suggestionStrip = built.suggestionStrip
        suggestionViews = built.suggestionViews
        suggestionsSeparate = built.separateSuggestions
        stripEndInset = built.stripEndInset
        if (gifMode) attachGifPanel(built) else if (wordMode) attachWordPanel(built)
        // Split Thumb has its own cursor key, so there the space bar only types spaces.
        spaceBarMovesCursor = !KeyboardPrefs.getSplitLayout(this)
        allKeys.clear()
        allKeys.addAll(built.keys)
        letterKeys.clear()
        letterKeys.addAll(built.letterKeys)
        refreshLabels()
        refreshLetterPrior()
    }

    // ---------- GIF search ----------

    private var gifMode = false
    private val gifQuery = StringBuilder()
    private var gifQueryView: TextView? = null
    private var gifStatusView: TextView? = null
    private var gifResultsRow: LinearLayout? = null
    private var gifSearchToken = 0
    private val gifSearchRunnable = Runnable { runGifSearch() }

    private fun enterGifMode() {
        stopWordMode()
        if (KeyboardPrefs.getKlipyKey(this).isBlank()) {
            Toast.makeText(
                this,
                "Add your Klipy API key first: tap the gear, then scroll to GIF search.",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        page = KeyboardPage.LETTERS
        currentWord.clear()
        pendingCorrection = null
        gifQuery.setLength(0)
        gifMode = true
        populateKeyboard()
        runGifSearch()
    }

    private fun exitGifMode() {
        if (!gifMode) return
        stopGifMode()
        if (::keyboardContainer.isInitialized) populateKeyboard()
    }

    /** Turn GIF mode off without rebuilding the keyboard (the caller does that). */
    private fun stopGifMode() {
        gifMode = false
        gifQuery.setLength(0)
        gifSearchToken++
        uiHandler.removeCallbacks(gifSearchRunnable)
    }

    /** Swap the hotkeys for a search box, and put a row of results above the keys. */
    private fun attachGifPanel(built: BuiltKeyboard) {
        built.iconStrip.visibility = View.GONE
        built.suggestionStrip.visibility = View.GONE

        val queryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(2) + stripEndInset, 0)
            // Split Thumb's strip has no background of its own under the box.
            setBackgroundColor(getColor(R.color.keyboard_background))
        }
        queryRow.addView(TextView(this).apply {
            text = "\u2715"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(36))
            setOnClickListener { exitGifMode() }
        })
        val queryView = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            maxLines = 1
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
        }
        queryRow.addView(queryView)
        queryRow.addView(TextView(this).apply {
            text = "Powered by KLIPY"
            textSize = 10f
            setTextColor(Color.LTGRAY)
            setPadding(dp(4), 0, dp(4), 0)
        })
        built.stripHost.addView(
            queryRow,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
        }
        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row)
        }
        val status = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.LTGRAY)
            gravity = Gravity.CENTER
        }
        val holder = FrameLayout(this)
        holder.setBackgroundColor(getColor(R.color.keyboard_background))
        holder.addView(
            scroll,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        holder.addView(
            status,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        // Index 1 = between the top strip and the key rows.
        built.root.addView(holder, 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(112)))

        gifQueryView = queryView
        gifStatusView = status
        gifResultsRow = row
        updateGifQueryView()
    }

    private fun updateGifQueryView() {
        gifQueryView?.text = if (gifQuery.isEmpty()) {
            "\uD83D\uDD0D  Type to search GIFs"
        } else {
            "\uD83D\uDD0D  ${gifQuery}\u258F"
        }
    }

    private fun showGifStatus(message: String) {
        gifResultsRow?.removeAllViews()
        gifStatusView?.text = message
        gifStatusView?.visibility = View.VISIBLE
    }

    private fun scheduleGifSearch() {
        updateGifQueryView()
        uiHandler.removeCallbacks(gifSearchRunnable)
        uiHandler.postDelayed(gifSearchRunnable, 450)
    }

    private fun runGifSearch() {
        uiHandler.removeCallbacks(gifSearchRunnable)
        val key = KeyboardPrefs.getKlipyKey(this).trim()
        val query = gifQuery.toString().trim()
        val token = ++gifSearchToken
        showGifStatus(if (query.isEmpty()) "Loading trending GIFs\u2026" else "Searching\u2026")
        GifClient.runAsync {
            try {
                val results = GifClient.fetchResults(key, query)
                uiHandler.post { if (token == gifSearchToken && gifMode) showGifResults(results, token) }
            } catch (e: Exception) {
                val reason = e.message ?: "unknown error"
                uiHandler.post {
                    if (token == gifSearchToken && gifMode) showGifStatus("Couldn't load GIFs ($reason)")
                }
            }
        }
    }

    private fun showGifResults(results: List<GifResult>, token: Int) {
        val row = gifResultsRow ?: return
        row.removeAllViews()
        (row.parent as? HorizontalScrollView)?.scrollTo(0, 0)
        if (results.isEmpty()) {
            showGifStatus("No GIFs found")
            return
        }
        gifStatusView?.visibility = View.GONE
        for (gif in results) {
            val cell = ImageView(this)
            cell.scaleType = ImageView.ScaleType.CENTER_CROP
            cell.setBackgroundColor(Color.argb(60, 255, 255, 255))
            cell.setOnClickListener { sendGif(gif) }
            val lp = LinearLayout.LayoutParams(dp(120), dp(96))
            lp.marginEnd = dp(6)
            row.addView(cell, lp)
            GifClient.runAsync {
                val bitmap = GifClient.loadBitmap(gif.previewUrl, dp(240))
                if (bitmap != null) {
                    uiHandler.post { if (token == gifSearchToken && gifMode) cell.setImageBitmap(bitmap) }
                }
            }
        }
    }
    /** In GIF mode the letter keys type into the search box, not into the app. */
    private fun handleGifKey(config: KeyConfig): Boolean {
        return when (config.action) {
            KeyAction.CHAR -> {
                val text = config.commitOverride ?: outputFor(config)
                if (text.length == 1) {
                    gifQuery.append(text.lowercase())
                    if (shiftState == ShiftState.ONCE) {
                        shiftState = ShiftState.OFF
                        refreshLabels()
                    }
                    scheduleGifSearch()
                }
                true
            }
            KeyAction.SPACE -> {
                if (gifQuery.isNotEmpty() && gifQuery.last() != ' ') gifQuery.append(' ')
                scheduleGifSearch()
                true
            }
            KeyAction.BACKSPACE -> {
                if (gifQuery.isEmpty()) {
                    exitGifMode()
                } else {
                    gifQuery.deleteCharAt(gifQuery.length - 1)
                    scheduleGifSearch()
                }
                true
            }
            KeyAction.ENTER -> {
                updateGifQueryView()
                runGifSearch()
                true
            }
            KeyAction.SYMBOLS, KeyAction.SYMBOLS_ALT, KeyAction.LETTERS -> {
                // Switching pages leaves GIF mode; the normal handler rebuilds the keyboard.
                stopGifMode()
                false
            }
            else -> false
        }
    }

    private fun sendGif(gif: GifResult) {
        Toast.makeText(this, "Sending GIF\u2026", Toast.LENGTH_SHORT).show()
        GifClient.runAsync {
            try {
                val dir = File(cacheDir, "gifs")
                dir.mkdirs()
                val cutoff = System.currentTimeMillis() - 24L * 60 * 60 * 1000
                dir.listFiles()?.forEach { if (it.lastModified() < cutoff) it.delete() }
                val ext = when (gif.mime) {
                    "image/webp" -> "webp"
                    "image/png" -> "png"
                    "image/jpeg" -> "jpg"
                    else -> "gif"
                }
                val file = File(dir, "gif_${System.currentTimeMillis()}.$ext")
                GifClient.downloadTo(gif.sendUrl, file)
                uiHandler.post { commitGif(file, gif) }
            } catch (e: Exception) {
                uiHandler.post {
                    Toast.makeText(this, "Couldn't download that GIF.", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /** Hand the GIF to the app if it accepts images; otherwise paste the link. */
    private fun commitGif(file: File, gif: GifResult) {
        val ic = currentInputConnection ?: return
        val info = currentInputEditorInfo ?: return
        val accepted = EditorInfoCompat.getContentMimeTypes(info)
        val supported = accepted.any { ClipDescription.compareMimeTypes(gif.mime, it) }
        var sent = false
        if (supported) {
            try {
                val uri = FileProvider.getUriForFile(this, "$packageName.gifs", file)
                val content = InputContentInfoCompat(uri, ClipDescription("GIF", arrayOf(gif.mime)), null)
                val flags = if (Build.VERSION.SDK_INT >= 25) {
                    InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION
                } else {
                    0
                }
                sent = InputConnectionCompat.commitContent(ic, info, content, flags, null)
            } catch (e: Exception) {
                sent = false
            }
        }
        if (!sent) {
            ic.commitText(gif.sendUrl + " ", 1)
            Toast.makeText(this, "This app can't take GIFs directly, so the link was pasted.", Toast.LENGTH_LONG).show()
        }
        exitGifMode()
    }

    // ---------- Word check (flick up on the suggestions) ----------

    private var wordMode = false
    private val wordQuery = StringBuilder()
    private var wordQueryView: TextView? = null
    private var wordHeaderView: TextView? = null
    private var wordContent: LinearLayout? = null
    private var wordScroll: ScrollView? = null
    private var wordShowDefinitions = false
    private var wordResults: List<WordInfo>? = null
    /** Some words couldn't be looked up online and were checked against the keyboard's own dictionary. */
    private var wordOffline = false
    private var wordStatus: String? = null
    private var wordToken = 0
    private val wordCheckRunnable = Runnable { runWordCheck() }

    private val goodColor = Color.parseColor("#6FD08C")
    private val badColor = Color.parseColor("#FF8A80")

    private fun enterWordMode() {
        if (gifMode) stopGifMode()
        page = KeyboardPage.LETTERS
        currentWord.clear()
        pendingCorrection = null
        clearAutoSpace()
        acceptWord = null
        wordQuery.setLength(0)
        wordResults = null
        wordStatus = null
        wordOffline = false
        wordShowDefinitions = false
        wordMode = true
        populateKeyboard()
    }

    private fun exitWordMode() {
        if (!wordMode) return
        stopWordMode()
        if (::keyboardContainer.isInitialized) populateKeyboard()
        updatePrediction()
    }

    /** Turn word check off without rebuilding the keyboard (the caller does that). */
    private fun stopWordMode() {
        wordMode = false
        wordQuery.setLength(0)
        wordToken++
        uiHandler.removeCallbacks(wordCheckRunnable)
    }

    /** A box in place of the hotkeys, and a panel above the keys for the answer. */
    private fun attachWordPanel(built: BuiltKeyboard) {
        built.iconStrip.visibility = View.GONE
        built.suggestionStrip.visibility = View.GONE

        val queryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(2) + stripEndInset, 0)
            setBackgroundColor(getColor(R.color.keyboard_background))
        }
        queryRow.addView(TextView(this).apply {
            text = "✕"
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(36))
            setOnClickListener { exitWordMode() }
        })
        val queryView = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            maxLines = 1
            // Long pasted text keeps its end (and the caret) in view.
            ellipsize = android.text.TextUtils.TruncateAt.START
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, dp(36), 1f)
        }
        queryRow.addView(queryView)
        queryRow.addView(TextView(this).apply {
            text = "Paste"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setPadding(dp(10), 0, dp(10), 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.argb(50, 255, 255, 255))
                cornerRadius = dp(14).toFloat()
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(30))
            setOnClickListener { pasteIntoWordBox() }
        })
        built.stripHost.addView(
            queryRow,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        )

        val panel = SwipeFrame(this) { dir ->
            // Right to left shows the definition; left to right goes back to spelling.
            val defs = dir < 0
            if (defs != wordShowDefinitions) {
                wordShowDefinitions = defs
                renderWordPanel()
            }
        }
        panel.setBackgroundColor(getColor(R.color.keyboard_background))
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(4), dp(8), dp(4))
        }
        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val header = TextView(this).apply {
            textSize = 11f
            setTextColor(Color.LTGRAY)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        headerRow.addView(header)
        headerRow.addView(TextView(this).apply {
            text = "Type it ⏎"
            textSize = 13f
            setTextColor(Color.WHITE)
            setPadding(dp(10), dp(4), dp(6), dp(4))
            setOnClickListener { useWordFromBox() }
        })
        column.addView(headerRow)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(content)
        }
        column.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        panel.addView(
            column,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        // Index 1 = between the top strip and the key rows.
        built.root.addView(panel, 1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(140)))

        wordQueryView = queryView
        wordHeaderView = header
        wordContent = content
        wordScroll = scroll
        updateWordQueryView()
        renderWordPanel()
    }

    private fun updateWordQueryView() {
        wordQueryView?.text = if (wordQuery.isEmpty()) {
            "🔍  Type or paste a word"
        } else {
            "🔍  ${wordQuery}▏"
        }
    }

    private fun scheduleWordCheck() {
        updateWordQueryView()
        uiHandler.removeCallbacks(wordCheckRunnable)
        uiHandler.postDelayed(wordCheckRunnable, 600)
    }

    private fun pasteIntoWordBox() {
        val clip = clipboardManager.primaryClip
        val text = if (clip != null && clip.itemCount > 0) clip.getItemAt(0).coerceToText(this)?.toString() else null
        val clean = text?.replace(Regex("\\s+"), " ")?.trim()?.take(200)
        if (clean.isNullOrEmpty()) {
            Toast.makeText(this, "Nothing copied to paste.", Toast.LENGTH_SHORT).show()
            return
        }
        wordQuery.setLength(0)
        wordQuery.append(clean)
        updateWordQueryView()
        runWordCheck()
    }

    /** Puts what's in the box into the app being typed in, and closes the checker. */
    private fun useWordFromBox() {
        val text = wordQuery.toString().trim()
        exitWordMode()
        if (text.isEmpty()) return
        currentInputConnection?.commitText("$text ", 1)
        clearAutoSpace()
        spaceAfterWord = true
        lastWasSpace = false
        lastCharWordish = false
        updatePrediction()
    }

    /** In word check the keys type into the box, not into the app. */
    private fun handleWordKey(config: KeyConfig): Boolean {
        return when (config.action) {
            KeyAction.CHAR -> {
                val text = config.commitOverride ?: outputFor(config)
                if (text.isNotEmpty()) {
                    wordQuery.append(text)
                    if (shiftState == ShiftState.ONCE) {
                        shiftState = ShiftState.OFF
                        shiftIsAuto = false
                        refreshLabels()
                    }
                    scheduleWordCheck()
                }
                true
            }
            KeyAction.SPACE -> {
                if (wordQuery.isNotEmpty() && wordQuery.last() != ' ') wordQuery.append(' ')
                updateWordQueryView()
                true
            }
            KeyAction.BACKSPACE -> {
                if (wordQuery.isEmpty()) {
                    exitWordMode()
                } else {
                    wordQuery.deleteCharAt(wordQuery.length - 1)
                    scheduleWordCheck()
                }
                true
            }
            KeyAction.ENTER -> {
                updateWordQueryView()
                runWordCheck()
                true
            }
            KeyAction.SYMBOLS, KeyAction.SYMBOLS_ALT, KeyAction.LETTERS -> {
                // Switching pages leaves word check; the normal handler rebuilds the keyboard.
                stopWordMode()
                false
            }
            else -> true
        }
    }

    private fun runWordCheck() {
        uiHandler.removeCallbacks(wordCheckRunnable)
        val words = WordLookup.wordsIn(wordQuery.toString())
        val token = ++wordToken
        if (words.isEmpty()) {
            wordResults = null
            wordStatus = null
            renderWordPanel()
            return
        }
        // Already looked up: show it straight away.
        val known = words.map { WordLookup.cached(it) }
        if (known.all { it != null }) {
            wordResults = known.filterNotNull()
            wordStatus = null
            wordOffline = false
            renderWordPanel()
            return
        }
        wordStatus = "Checking…"
        renderWordPanel()
        WordLookup.runAsync {
            val found = words.map { w -> try { WordLookup.lookup(w) } catch (e: Exception) { null } }
            uiHandler.post {
                if (token != wordToken || !wordMode) return@post
                // Anything that couldn't be reached online is checked on the phone instead.
                wordOffline = found.any { it == null }
                wordResults = words.mapIndexed { i, w -> found[i] ?: localWordInfo(w) }
                wordStatus = null
                renderWordPanel()
            }
        }
    }

    /** The keyboard's own dictionary, for when the internet can't be reached. */
    private fun localWordInfo(word: String): WordInfo {
        val known = WordPredictor.isKnown(word)
        val sugg = if (known) emptyList() else {
            val out = ArrayList<String>()
            Autocorrector.correctionFor(word.lowercase())?.let { out.add(it) }
            for (w in WordPredictor.suggestions("", word.lowercase().take(3), 6)) {
                if (w !in out && w != word.lowercase() && out.size < 5) out.add(w)
            }
            out
        }
        return WordInfo(word = word, found = known, suggestions = sugg)
    }

    private fun wordText(text: CharSequence, size: Float, color: Int, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(2), 0, dp(2))
        }

    /** Replace [old] in the box with [new] (a tapped "did you mean"), then check again. */
    private fun replaceInWordBox(old: String, new: String) {
        val text = wordQuery.toString()
        val m = Regex("(?i)(?<![A-Za-z'])" + Regex.escape(old) + "(?![A-Za-z'])").find(text)
        val replaced = if (m != null) text.replaceRange(m.range, new) else new
        wordQuery.setLength(0)
        wordQuery.append(replaced)
        updateWordQueryView()
        runWordCheck()
    }

    private fun renderWordPanel() {
        val content = wordContent ?: return
        content.removeAllViews()
        wordScroll?.scrollTo(0, 0)
        wordHeaderView?.text = if (wordShowDefinitions) {
            "DEFINITION  ·  swipe → for spelling"
        } else {
            "SPELLING  ·  swipe ← for definition"
        }
        val results = wordResults
        val status = wordStatus
        when {
            status != null -> {
                content.addView(wordText(status, 15f, Color.LTGRAY))
                return
            }
            wordQuery.isBlank() || results == null -> {
                content.addView(wordText(
                    "Type a word with the keys, or tap Paste. It's checked online; swipe left for its meaning.",
                    14f, Color.LTGRAY
                ))
                return
            }
        }
        val list = results ?: return

        if (!wordShowDefinitions) {
            for (info in list) {
                val mark = if (info.found) "✓  " else "✗  "
                val line = if (info.found) "$mark${info.word}  — spelled correctly"
                else "$mark${info.word}  — not a word"
                content.addView(wordText(line, 16f, if (info.found) goodColor else badColor, bold = true))
                if (!info.found) {
                    if (info.suggestions.isEmpty()) {
                        content.addView(wordText("No close matches found.", 13f, Color.LTGRAY))
                    } else {
                        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        row.addView(wordText("Did you mean:", 13f, Color.LTGRAY))
                        for (s in info.suggestions) {
                            row.addView(TextView(this).apply {
                                text = s
                                textSize = 15f
                                setTextColor(Color.WHITE)
                                setPadding(dp(10), dp(4), dp(10), dp(4))
                                background = android.graphics.drawable.GradientDrawable().apply {
                                    setColor(Color.argb(50, 255, 255, 255))
                                    cornerRadius = dp(12).toFloat()
                                }
                                setOnClickListener { replaceInWordBox(info.word, s) }
                            }, LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply { marginStart = dp(6) })
                        }
                        content.addView(HorizontalScrollView(this).apply {
                            isHorizontalScrollBarEnabled = false
                            addView(row)
                        })
                    }
                }
            }
        } else {
            for (info in list) {
                val title = if (info.phonetic.isNotBlank()) "${info.word}   ${info.phonetic}" else info.word
                content.addView(wordText(title, 16f, Color.WHITE, bold = true))
                if (info.meanings.isEmpty()) {
                    val why = if (info.found) "No definition found." else "Not a word, so there's no definition."
                    content.addView(wordText(why, 13f, Color.LTGRAY))
                } else {
                    for ((pos, def) in info.meanings) {
                        val styled = SpannableString(if (pos.isNotBlank()) "$pos  $def" else def)
                        if (pos.isNotBlank()) {
                            styled.setSpan(
                                ForegroundColorSpan(Color.LTGRAY), 0, pos.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                            styled.setSpan(
                                android.text.style.StyleSpan(Typeface.ITALIC), 0, pos.length,
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                            )
                        }
                        content.addView(wordText(styled, 14f, Color.WHITE))
                    }
                }
            }
        }
        val note = if (wordOffline) "Offline — checked against the keyboard's own dictionary."
        else "From Free Dictionary and Datamuse."
        content.addView(wordText(note, 10f, Color.GRAY))
    }

    // ---------- Accessory row ----------

    private fun handleAccessory(action: AccessoryAction) {
        when (action) {
            AccessoryAction.SETTINGS -> {
                startActivity(
                    Intent(this, KeyEditorActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            AccessoryAction.GIF -> {
                if (gifMode) exitGifMode() else enterGifMode()
            }
            AccessoryAction.EMOJI -> {
                stopGifMode()
                stopWordMode()
                page = if (page == KeyboardPage.EMOJI) KeyboardPage.LETTERS else KeyboardPage.EMOJI
                currentWord.clear()
                populateKeyboard()
            }
            AccessoryAction.CLIPBOARD -> {
                stopGifMode()
                stopWordMode()
                page = if (page == KeyboardPage.CLIPBOARD) KeyboardPage.LETTERS else KeyboardPage.CLIPBOARD
                currentWord.clear()
                populateKeyboard()
            }
            AccessoryAction.MIC -> onMicTapped()
        }
    }

    private fun onMicTapped() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            startActivity(Intent(this, PermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            Toast.makeText(this, "Allow microphone access, then tap the mic again.", Toast.LENGTH_LONG).show()
            return
        }
        if (listening) {
            finishListening()
        } else {
            startListening()
        }
    }

    private fun startListening() {
        val typer = voiceTyper ?: VoiceTyper(this, object : VoiceTyper.Listener {
            override fun onVoiceText(text: String) = commitSpokenText(text)
            override fun onVoiceEnded(error: String?) {
                showMicOff()
                if (error != null) Toast.makeText(this@MyKeyboardIME, error, Toast.LENGTH_LONG).show()
            }
        }).also { voiceTyper = it }
        listening = true
        voiceFinishing = false
        micButton?.text = "\u23FA"
        typer.start()
    }

    /** The mic was tapped again: write out what was said, then stop. */
    private fun finishListening() {
        if (voiceFinishing) return
        voiceFinishing = true
        micButton?.text = "\u2026"
        voiceTyper?.stop()
    }

    /** Spoken words go in with a space before them when needed, capitalized only at a sentence start. */
    private fun commitSpokenText(spoken: String) {
        val ic = currentInputConnection ?: return
        val state = readTextState(ic)
        var text = SpokenPunctuation.apply(spoken.trim())
        if (text.isEmpty()) return
        val sentenceStart = state?.let { it.word.isEmpty() && it.sentenceStart } ?: true
        if (sentenceStart && autoCapAllowed) {
            text = text.replaceFirstChar { it.uppercase() }
        } else if (!sentenceStart) {
            // Recognizers capitalize every stretch of speech; mid-sentence, an everyday word goes back to lowercase.
            text = SpokenPunctuation.lowerFirstWordIfCommon(text)
        }
        val startsWithMark = text[0] in ".,!?;:"
        val needsSpace = !startsWithMark && (state?.prevChar?.let { !it.isWhitespace() } ?: false)
        // Dictation shows which words this person puts together, with no finger slips in it.
        if (learningAllowed) {
            // It counts once the message is finished, if it's still there: deleted dictation teaches nothing.
            erased = false
            dictated.add((state?.context ?: "") to text)
        }
        if (startsWithMark && state?.prevChar == ' ') ic.deleteSurroundingText(1, 0)
        ic.commitText((if (needsSpace) " " else "") + text + (if (text.endsWith("\n")) "" else " "), 1)
        clearAutoSpace()
        pendingCorrection = null
        currentWord.clear()
        readTextState(ic)?.let { applyTextState(it) }
        updatePrediction()
    }

    /** The keyboard is closing, so there's nowhere left to write. */
    private fun stopListening() {
        voiceTyper?.cancel()
        showMicOff()
    }

    private fun showMicOff() {
        listening = false
        voiceFinishing = false
        micButton?.text = "\uD83C\uDFA4"
    }

    // ---------- Shift ----------

    private fun outputFor(config: KeyConfig): String {
        if (shiftState == ShiftState.OFF) return config.label
        config.shiftLabel?.let { return it }
        return if (config.label.length == 1 && config.label[0].isLetter())
            config.label.uppercase()
        else config.label
    }
    private fun refreshLabels() {
        for (kv in allKeys) {
            val cfg = kv.config
            when (cfg.action) {
                KeyAction.CHAR -> kv.displayLabel = outputFor(cfg)
                KeyAction.SHIFT -> {
                    kv.displayLabel = when (shiftState) {
                        ShiftState.OFF -> cfg.label
                        ShiftState.ONCE -> "⬆"
                        ShiftState.LOCKED -> "⇪"
                    }
                    kv.setPressedVisual(shiftState != ShiftState.OFF)
                }
                else -> {}
            }
        }
    }

    // ---------- Touch handling ----------

    /** What one finger is doing. Fingers are tracked separately so overlapping taps in fast typing all count. */
    private class TouchState(val key: KeyView?, val downX: Float, val downY: Float, val seq: Long) {
        /** Where the finger is now (for typing this key early, if a later finger lifts first). */
        var lastX = downX
        var lastY = downY
        /** Space bar only: -1 / +1 once it has become a cursor gesture. */
        var slideDir = 0
        var spaceGesture = false
        var backspace = false
        /** The gesture already did its job (a flick up accepted a suggestion). */
        var consumed = false
        /** Split Thumb's cursor key: where the finger was when the cursor last moved. */
        var cursorPad = false
        var anchorX = downX
        var anchorY = downY
    }

    private class KeyRect(val key: KeyView, val rect: Rect)
    private class LetterRect(val key: KeyView, val rect: Rect, val letter: Char)

    private val touches = SparseArray<TouchState>()
    private var keyRects: List<KeyRect>? = null
    private var letterRects: List<LetterRect> = emptyList()
    private var repeatOwner = -1
    private var holdRunnable: Runnable? = null
    private var touchSeq = 0L

    private fun handleTouch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = event.actionIndex
                pointerDown(event.getPointerId(i), event.getX(i), event.getY(i))
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    pointerMove(event.getPointerId(i), event.getX(i), event.getY(i))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val i = event.actionIndex
                pointerUp(event.getPointerId(i), event.getX(i), event.getY(i))
            }
            MotionEvent.ACTION_CANCEL -> cancelAllTouches()
        }
        return true
    }

    /** Letter keys still held down, oldest first: typed, but not yet committed. */
    private fun heldLetterTouches(): List<TouchState> {
        val held = ArrayList<TouchState>()
        for (i in 0 until touches.size()) {
            val t = touches.valueAt(i)
            val k = t.key ?: continue
            if (!t.consumed && k.config.action == KeyAction.CHAR) held.add(t)
        }
        held.sortBy { it.seq }
        return held
    }

    /**
     * What the next letter is likely to be, and how many letters the word has so far.
     * In fast typing the next finger lands before the last one lifts, so that
     * last letter isn't typed yet. Judge this touch as if it were: after "a",
     * N should win over B because of "and", not because of how words start.
     */
    private fun priorForTouch(): Pair<Map<Char, Double>, Int> {
        val held = heldLetterTouches()
        // With no word on record, make sure there really isn't one before judging this
        // touch: guessing as if a new word were starting would favour the wrong keys.
        if (currentWord.isEmpty() && priorActive()) {
            currentInputConnection?.let { readTextState(it) }?.let {
                if (it.word.isNotEmpty()) TouchLog.note("lost the word, found it again: ${if (learningAllowed) it.word else "..."}")
                if (it.word.isNotEmpty() || it.context != previousWord) {
                    applyTextState(it)
                    refreshLetterPrior()
                }
            }
        }
        if (held.isEmpty()) return letterPrior to currentWord.length
        val pending = StringBuilder(currentWord)
        for (t in held) {
            val c = letterOf(t.key!!.config) ?: return emptyMap<Char, Double>() to 0
            pending.append(c)
        }
        if (!priorActive()) return emptyMap<Char, Double>() to 0
        return WordPredictor.letterDistribution(previousWord, pending.toString()) to pending.length
    }

    private fun pointerDown(id: Int, x: Float, y: Float) {
        val (prior, typed) = priorForTouch()
        val target = resolveKeyAt(x.toInt(), y.toInt(), prior, typed)
        logTouch(x, y, target, prior)
        val state = TouchState(target, x, y, ++touchSeq)
        touches.put(id, state)
        if (target == null) return
        target.setPressedVisual(true)
        vibrateKey()
        when (target.config.action) {
            KeyAction.BACKSPACE -> {
                state.backspace = true
                handleTap(target.config)
                // That press may have closed the GIF search or word check (which rebuilds the
                // keyboard and drops this touch); don't keep deleting in the app after it.
                if (touches.get(id) !== state) return
                startRepeating(400L, 45L) { handleTap(target.config) }
                repeatOwner = id
            }
            KeyAction.SPACE -> if (spaceBarMovesCursor && !gifMode && !wordMode) scheduleSpaceHold(id)
            KeyAction.CURSOR -> state.cursorPad = true
            KeyAction.ENTER -> scheduleEnterHold(id)
            else -> {}
        }
    }

    /**
     * Dragging on the cursor key moves the cursor: one character for every
     * short step sideways, one line for every longer step up or down.
     */
    private fun dragCursor(state: TouchState, x: Float, y: Float) {
        val stepX = dp(14).toFloat()
        val stepY = dp(30).toFloat()
        while (x - state.anchorX >= stepX) { moveCursor(1); state.anchorX += stepX }
        while (state.anchorX - x >= stepX) { moveCursor(-1); state.anchorX -= stepX }
        while (y - state.anchorY >= stepY) { moveCursorLine(1); state.anchorY += stepY }
        while (state.anchorY - y >= stepY) { moveCursorLine(-1); state.anchorY -= stepY }
    }

    private fun pointerMove(id: Int, x: Float, y: Float) {
        val state = touches.get(id) ?: return
        state.lastX = x
        state.lastY = y
        val key = state.key ?: return
        if (state.cursorPad) {
            dragCursor(state, x, y)
            return
        }
        if (key.config.action != KeyAction.SPACE || state.spaceGesture) return
        // While searching GIFs or checking a word the space bar is just a space.
        if (gifMode || wordMode) return
        val dx = x - state.downX
        val dy = y - state.downY
        // A flick up on the space bar accepts the dimmed prediction in the suggestion bar.
        if (dy <= -dp(24) && abs(dy) > abs(dx)) {
            // The bar waits for a pause in typing; make sure it matches every letter typed so far.
            if (currentWord.isNotEmpty()) {
                uiHandler.removeCallbacks(predictionRunnable)
                updatePredictionNow()
            }
            val word = acceptWord
            if (word != null) {
                state.spaceGesture = true
                state.consumed = true
                holdRunnable?.let { uiHandler.removeCallbacks(it) }
                holdRunnable = null
                onSuggestionTapped(word)
            }
            return
        }
        if (abs(dx) >= dp(24) && abs(dx) > abs(dy)) {
            if (dx > 0) {
                // A flick right puts a space just after the cursor; the cursor stays put.
                state.spaceGesture = true
                state.consumed = true
                holdRunnable?.let { uiHandler.removeCallbacks(it) }
                holdRunnable = null
                insertSpaceAhead()
            } else if (spaceBarMovesCursor) {
                // Original layout (no cursor key): a flick left moves the cursor one
                // character, and holding on keeps it going, getting faster.
                state.slideDir = -1
                state.spaceGesture = true
                moveCursor(-1)
                scheduleSpaceHold(id)
            }
        }
    }

    private fun pointerUp(id: Int, x: Float, y: Float) {
        val state = touches.get(id) ?: return
        touches.remove(id)
        if (repeatOwner == id) {
            stopRepeating()
            repeatOwner = -1
        }
        holdRunnable?.let { uiHandler.removeCallbacks(it) }
        holdRunnable = null
        val key = state.key ?: return
        if (key.config.action == KeyAction.ENTER) cancelEnterHold()
        // A finger that landed earlier but is still down gets typed first, so
        // letters always come out in the order they were pressed ("an", not "na").
        if (!state.backspace && !state.consumed && !state.spaceGesture && !state.cursorPad) {
            for (t in heldLetterTouches()) {
                if (t.seq >= state.seq) break
                t.consumed = true
                tapNow = Tap(t.downX, t.downY)
                t.key?.resolveGesture(t.lastX - t.downX, t.lastY - t.downY)
                tapNow = null
            }
        }
        when {
            state.backspace -> key.setPressedVisual(false)
            state.consumed -> key.setPressedVisual(false)
            state.spaceGesture || state.cursorPad -> {
                key.setPressedVisual(false)
                refreshAutoCap()
            }
            else -> {
                tapNow = Tap(state.downX, state.downY)
                key.resolveGesture(x - state.downX, y - state.downY)
                tapNow = null
            }
        }
    }

    private fun cancelAllTouches() {
        stopRepeating()
        cancelEnterHold()
        repeatOwner = -1
        holdRunnable?.let { uiHandler.removeCallbacks(it) }
        holdRunnable = null
        for (i in 0 until touches.size()) touches.valueAt(i).key?.setPressedVisual(false)
        touches.clear()
    }

    /** After a short hold on the space bar, start moving the cursor continuously. */
    private fun scheduleSpaceHold(id: Int) {
        holdRunnable?.let { uiHandler.removeCallbacks(it) }
        val r = Runnable { beginSpaceHold(id) }
        holdRunnable = r
        uiHandler.postDelayed(r, 400L)
    }

    private fun beginSpaceHold(id: Int) {
        val state = touches.get(id) ?: return
        if (state.consumed) return
        // After a flick the hold continues that way; otherwise it goes toward
        // whichever end of the space bar the finger is on (the middle stays a space).
        val dir = if (state.slideDir != 0) state.slideDir else spaceSide(state)
        if (dir == 0) return
        state.spaceGesture = true
        state.slideDir = dir
        startCursorRepeat(dir)
        repeatOwner = id
    }

    private fun spaceSide(state: TouchState): Int {
        val root = builtRoot ?: return 0
        val key = state.key ?: return 0
        val rect = key.rawHitRectIn(root)
        if (rect.width() <= 0) return 0
        val fraction = (state.downX - rect.left) / rect.width().toFloat()
        return when {
            fraction < 0.3f -> -1
            fraction > 0.7f -> 1
            else -> 0
        }
    }

    /** Moves the cursor over and over, speeding up the longer the space bar is held. */
    private fun startCursorRepeat(dir: Int) {
        stopRepeating()
        val startedAt = SystemClock.uptimeMillis()
        val r = object : Runnable {
            override fun run() {
                moveCursor(dir)
                val held = SystemClock.uptimeMillis() - startedAt
                // 180 ms between steps at first, easing down to 20 ms after about three seconds.
                val interval = (180L - held / 18L).coerceIn(20L, 180L)
                uiHandler.postDelayed(this, interval)
            }
        }
        repeatRunnable = r
        uiHandler.post(r)
    }

    /** Type a space on the far side of the cursor, leaving the cursor where it is. */
    private fun insertSpaceAhead() {
        val ic = currentInputConnection ?: return
        // A new cursor position of 0 means "at the start of what was just typed".
        ic.commitText(" ", 0)
        pendingCorrection = null
        clearAutoSpace()
        spaceAfterWord = false
        lastWasSpace = false
        updatePrediction()
    }

    private fun moveCursor(dir: Int) =
        sendCursorKey(if (dir > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT)

    /** Up or down one line. */
    private fun moveCursorLine(dir: Int) =
        sendCursorKey(if (dir > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)

    private fun sendCursorKey(keyCode: Int) {
        val ic = currentInputConnection ?: return
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        currentWord.clear()
        previousWord = ""
        pendingCorrection = null
        clearAutoSpace()
        spaceAfterWord = false
        lastWasSpace = false
        sentenceEndPending = false
        lastCharWordish = false
        updatePrediction()
    }

    private fun startRepeating(initialDelayMs: Long, intervalMs: Long, action: () -> Unit) {
        stopRepeating()
        val r = object : Runnable {
            override fun run() {
                action()
                uiHandler.postDelayed(this, intervalMs)
            }
        }
        repeatRunnable = r
        uiHandler.postDelayed(r, initialDelayMs)
    }

    private fun stopRepeating() {
        repeatRunnable?.let { uiHandler.removeCallbacks(it) }
        repeatRunnable = null
    }

    private fun letterOf(config: KeyConfig): Char? {
        if (config.action != KeyAction.CHAR || config.label.length != 1) return null
        val c = config.label[0]
        return if (c.isLetter()) c.lowercaseChar() else null
    }

    private fun buildKeyRects(root: View): List<KeyRect> {
        val rects = ArrayList<KeyRect>(allKeys.size)
        val letters = ArrayList<LetterRect>()
        for (key in allKeys) {
            val rect = key.rawHitRectIn(root)
            rects.add(KeyRect(key, rect))
            val ch = letterOf(key.config)
            if (ch != null) letters.add(LetterRect(key, rect, ch))
        }
        keyRects = rects
        letterRects = letters
        touchKeys = letters.map {
            TouchModel.Key(
                it.letter, it.rect.exactCenterX(), it.rect.exactCenterY(),
                it.rect.width().coerceAtLeast(1).toFloat(), it.rect.height().coerceAtLeast(1).toFloat()
            )
        }
        // The hand sits differently on each layout and screen, so each has its own habits.
        val layout = (if (KeyboardPrefs.getSplitLayout(this)) "split" else "original") + "_" + root.width
        touchProfile = TouchProfiles.get(this, layout)
        return rects
    }

    private fun resolveKeyAt(x: Int, y: Int, prior: Map<Char, Double>, typed: Int): KeyView? {
        val root = builtRoot ?: return null
        // Key positions only change when the layout does, so measure them once per layout.
        val rects = keyRects ?: buildKeyRects(root)
        var hit: KeyView? = null
        for (entry in rects) {
            if (entry.rect.contains(x, y)) {
                hit = entry.key
                break
            }
        }
        // Space, shift, backspace and the rest are exactly where they are drawn.
        if (hit != null && letterOf(hit.config) == null) return hit
        return chooseLetterKey(x, y, hit, prior, typed)
    }

    /**
     * Picks a letter key from where the finger landed, where this person's
     * finger usually lands, and which letters can come next (see [TouchModel]).
     */
    private fun chooseLetterKey(x: Int, y: Int, hit: KeyView?, prior: Map<Char, Double>, typed: Int): KeyView? {
        // Right after a backspace, every key is its ordinary size, the first letter of a word included.
        val plain = plainKeys && typed == currentWord.length
        val i = TouchModel.choose(touchKeys, x.toFloat(), y.toFloat(), prior, typed, predictionStrength, touchProfile, plain)
        return if (i >= 0) letterRects[i].key else hit
    }

    // ---------- Learning where this person's fingers land ----------

    /** [letterRects] as [TouchModel] wants them, in the same order. */
    private var touchKeys: List<TouchModel.Key> = emptyList()
    private var touchProfile: TouchProfile? = null
    private class Tap(val x: Float, val y: Float)
    /** Where each letter of [currentWord] was touched. Only trusted when there is one for every letter. */
    private val wordTaps = ArrayList<Tap>()
    /** The touch behind the key being handled right now. */
    private var tapNow: Tap? = null

    private fun logTouch(x: Float, y: Float, target: KeyView?, prior: Map<Char, Double>) {
        if (!learningAllowed || gifMode || wordMode) return
        val typed = target?.let { letterOf(it.config) } ?: return
        val under = touchKeys.minByOrNull { k ->
            val dx = (x - k.cx) / k.w
            val dy = (y - k.cy) / k.h
            dx * dx + dy * dy
        } ?: return
        val word = currentWord.toString() + heldLetterTouches().mapNotNull { t -> letterOf(t.key!!.config) }.joinToString("")
        val across = ((x - under.cx) / under.w * 100).toInt()
        val down = ((y - under.cy) / under.h * 100).toInt()
        val normal = if (plainKeys) " normal keys" else ""
        TouchLog.touch(currentInputEditorInfo?.packageName, word, under.letter, typed, prior, priorActive(), "($across%,$down%)$normal")
    }

    /**
     * Set by backspace, cleared by the next letter: the person just said the
     * last letter was wrong, so nothing is predicted for the one replacing it.
     */
    private var plainKeys = false

    private fun noteDeletedLetter(letter: Char?) {
        plainKeys = true
        if (learningAllowed && letter != null) TouchLog.note("backspaced $letter, keys back to normal size")
    }

    /** What the word looked like each time backspace was reached for: one of these may be a finished typo. */
    private val beforeBackspace = ArrayList<String>()
    /** Autocorrect changed the word being finished, so its ending isn't what the person typed. */
    private var autoChanged = false

    private fun noteBackspace() {
        erased = true
        val word = currentWord.toString()
        // One entry per run of backspaces: the word as it was before the first.
        if (word.isEmpty() || (plainKeys && beforeBackspace.isNotEmpty())) return
        if (beforeBackspace.size == 8) beforeBackspace.removeAt(0)
        beforeBackspace.add(word)
    }

    /**
     * [word] was just finished. If a complete misspelling of it was backspaced
     * on the way, that's a typo and its fix. Only real words count as the fix,
     * and a real word that was replaced is a change of mind, not a typo.
     */
    private fun learnFix(word: String) {
        val guessed = autoChanged
        autoChanged = false
        if (guessed) {
            beforeBackspace.clear()
            return
        }
        val right = WordPredictor.normalize(word)
        val typo = beforeBackspace.map { WordPredictor.normalize(it) }.lastOrNull {
            it != right && it.length >= 2 && it.length >= right.length - 1 && !right.startsWith(it)
        }
        beforeBackspace.clear()
        if (typo == null || !learningAllowed || WordPredictor.isKnown(typo) || !WordPredictor.isKnown(right)) return
        if (!typo.all { it.isLetter() || it == '\'' } || !Autocorrector.looksLikeTypo(typo, right)) return
        Swaps.fixed(typo, right)
        keepAsTyped.remove(typo)
        TouchLog.note("you fixed \"$typo\" to \"$right\"")
    }

    private fun noteTypedLetter() {
        plainKeys = false
        erased = false
        val tap = tapNow
        if (wordTaps.size != currentWord.length - 1) wordTaps.clear()
        else if (tap != null) wordTaps.add(tap)
    }

    /** The word is settled (after any autocorrection), so it says which key each touch was meant for. */
    private fun learnTouches(word: String) {
        val profile = touchProfile
        if (profile != null && learningAllowed && wordTaps.size == word.length && WordPredictor.isKnown(word)) {
            for ((i, tap) in wordTaps.withIndex()) {
                val letter = word[i].lowercaseChar()
                val key = touchKeys.firstOrNull { it.letter == letter } ?: continue
                profile.learn(letter, (tap.x - key.cx) / key.w, (tap.y - key.cy) / key.h)
            }
        }
        wordTaps.clear()
    }

    /** Touches that began on the suggestions but belong to the keys under them. */
    private val stripTouches = HashSet<Int>()

    /**
     * The top row sits right under the suggestions, so a finger reaching for E
     * can come down on them instead. In the middle of a word, the lowest part
     * of the suggestions counts as the key below when that letter fits.
     */
    private fun onStripTouch(view: View, e: MotionEvent): Boolean {
        val root = builtRoot ?: return false
        val id = e.getPointerId(e.actionIndex)
        val at = IntArray(2)
        root.getLocationOnScreen(at)
        val x = e.rawX - at[0]
        val y = e.rawY - at[1]
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            stripTouches.remove(id)
            if (gifMode || wordMode || page != KeyboardPage.LETTERS || e.y < view.height * 0.7f) return false
            if (currentWord.isEmpty() && heldLetterTouches().isEmpty()) return false
            if (keyRects == null) buildKeyRects(root)
            val (prior, typed) = priorForTouch()
            val key = chooseLetterKey(x.toInt(), y.toInt(), null, prior, typed) ?: return false
            val letter = letterOf(key.config) ?: return false
            if ((prior[letter] ?: 0.0) < 0.2) return false
            stripTouches.add(id)
            view.parent?.requestDisallowInterceptTouchEvent(true)
            pointerDown(id, x, y)
            return true
        }
        if (id !in stripTouches) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> pointerMove(id, x, y)
            MotionEvent.ACTION_UP -> { stripTouches.remove(id); pointerUp(id, x, y) }
            MotionEvent.ACTION_CANCEL -> { stripTouches.remove(id); cancelAllTouches() }
        }
        return true
    }

    // ---------- Key actions ----------

    private fun matchCase(typed: String, correction: String): String = when {
        typed.length > 1 && typed.all { it.isUpperCase() } -> correction.uppercase()
        typed.isNotEmpty() && typed[0].isUpperCase() -> correction.replaceFirstChar { it.uppercase() }
        else -> correction
    }

    private fun handleTap(config: KeyConfig) {
        // The cursor key does its work while being dragged; a plain tap types nothing.
        if (config.action == KeyAction.CURSOR) return
        if (gifMode && handleGifKey(config)) return
        if (wordMode && handleWordKey(config)) return
        val ic = currentInputConnection ?: return
        lastKeyTime = SystemClock.uptimeMillis()

        if (config.action == KeyAction.CHAR && config.commitOverride == null &&
            attachPunctuation(ic, outputFor(config))
        ) return
        if (config.action == KeyAction.SPACE && swallowSpaceAfterPunctuation(ic)) return
        when (config.action) {
            // Shift and page switches (e.g. to the symbols page for ";") keep the auto space in play.
            KeyAction.SHIFT, KeyAction.SYMBOLS, KeyAction.SYMBOLS_ALT, KeyAction.LETTERS -> {}
            else -> clearAutoSpace()
        }

        if (config.action == KeyAction.BACKSPACE) {
            noteBackspace()
            spaceAfterWord = false
            lastWasSpace = false
            sentenceEndPending = false
            lastCharWordish = false
            val pending = pendingCorrection
            pendingCorrection = null
            // Only undo if the corrected word (and the space or mark after it) is
            // really what sits behind the cursor; otherwise this is a plain backspace.
            if (pending != null && selStart == selEnd &&
                textEndsWithWord(ic, pending.second, pendingCorrectionTail)
            ) {
                undoCorrection(ic, pending, keepTail = false)
                plainKeys = true
            } else {
                // selStart/selEnd are kept current by onUpdateSelection, so there's no
                // blocking question to the app on every backspace.
                if (selStart != selEnd && selStart >= 0 && selEnd >= 0) {
                    ic.commitText("", 1)
                    selEnd = selStart
                    currentWord.clear()
                    plainKeys = true
                } else {
                    ic.deleteSurroundingText(1, 0)
                    val last = currentWord.lastOrNull()
                    if (last != null) currentWord.deleteCharAt(currentWord.length - 1)
                    noteDeletedLetter(last)
                    while (wordTaps.size > currentWord.length) wordTaps.removeAt(wordTaps.size - 1)
                }
                // Backing into the word before (or out of one): read it back from the text,
                // so predictions use exactly the letters between the last space and the cursor.
                if (currentWord.isEmpty()) {
                    readTextState(ic)?.let { applyTextState(it) }
                    // Backing into a word the keyboard changed means the change was
                    // wrong: what was originally typed is left alone from now on.
                    recentFixes.remove(currentWord.toString().lowercase())?.let {
                        keepAsTyped.add(it)
                        if (learningAllowed) Swaps.undone(it, WordPredictor.normalize(currentWord.toString()))
                    }
                    if (currentWord.isNotEmpty()) unlearnReopened(currentWord.toString())
                }
            }
            updatePrediction()
            return
        }

        erased = false
        pendingCorrection = null
        if (config.action != KeyAction.SPACE) {
            spaceAfterWord = false
            lastWasSpace = false
        }

        when (config.action) {
            KeyAction.ENTER -> finishEnter(ic, sendAction = false)
            KeyAction.SHIFT -> {
                // Turning off a shift the keyboard turned on means "lowercase here".
                if (shiftIsAuto && shiftState == ShiftState.ONCE) autoCapCancelled = true
                shiftIsAuto = false
                val now = SystemClock.uptimeMillis()
                shiftState = when {
                    shiftState == ShiftState.LOCKED -> ShiftState.OFF
                    shiftState == ShiftState.ONCE && now - lastShiftTapTime < 400L -> ShiftState.LOCKED
                    shiftState == ShiftState.ONCE -> ShiftState.OFF
                    else -> ShiftState.ONCE
                }
                lastShiftTapTime = now
                refreshLabels()
                return
            }
            KeyAction.SYMBOLS -> {
                page = KeyboardPage.SYMBOLS_1
                shiftState = ShiftState.OFF
                currentWord.clear()
                populateKeyboard()
                return
            }
            KeyAction.SYMBOLS_ALT -> {
                page = if (page == KeyboardPage.SYMBOLS_1) KeyboardPage.SYMBOLS_2 else KeyboardPage.SYMBOLS_1
                currentWord.clear()
                populateKeyboard()
                return
            }
            KeyAction.LETTERS -> {
                page = KeyboardPage.LETTERS
                currentWord.clear()
                // Back from the symbols in the middle of a word ("don|t"): pick the word up again.
                readTextState(ic)?.let { applyTextState(it) }
                populateKeyboard()
                return
            }
            KeyAction.SPACE -> {
                val now = SystemClock.uptimeMillis()
                if (autoPeriodAllowed && lastWasSpace && currentWord.isEmpty() &&
                    now - lastSpaceTime <= doubleSpaceMs && textBeforeIsWordThenSpace(ic)
                ) {
                    // A second quick tap on the space bar turns "word " into "word. ".
                    ic.deleteSurroundingText(1, 0)
                    ic.commitText(". ", 1)
                    spaceAfterWord = false
                    lastWasSpace = false
                    lastCharWordish = false
                    previousWord = WordPredictor.START
                    autoShift()
                    updatePrediction()
                    return
                }
                val typed = currentWord.toString()
                val suppressed = autocorrectSuppressedWord
                autocorrectSuppressedWord = null
                // The person just undid a correction for this exact word: leave it
                // alone now, and remember it strongly so it isn't "fixed" again.
                val rejected = typed.isNotEmpty() && typed == suppressed
                val correction = if (!mayAutocorrect(typed) || rejected) {
                    null
                } else {
                    correctionFor(typed)?.let { matchCase(typed, it) }
                        // Splitting a word in the middle: leave the front half as typed.
                        ?.takeUnless { letterAfterCursor(ic) }
                        // Never touch anything but exactly the word being typed.
                        ?.takeIf { safeToReplace(ic, typed) }
                }
                if (correction != null) {
                    ic.beginBatchEdit()
                    ic.deleteSurroundingText(typed.length, 0)
                    ic.commitText("$correction ", 1)
                    ic.endBatchEdit()
                    rememberFix(typed, correction, " ")
                    countSwap(typed, correction)
                    autoSpaced = true
                } else {
                    ic.commitText(" ", 1)
                }
                val hadWord = typed.isNotEmpty() || lastCharWordish
                finishWord(correction ?: typed, if (rejected) 3f else 1f)
                spaceAfterWord = hadWord
                lastWasSpace = true
                lastSpaceTime = now
                lastCharWordish = false
                if (sentenceEndPending) {
                    sentenceEndPending = false
                    autoShift()
                }
            }
            KeyAction.CHAR -> {
                var text = config.commitOverride ?: outputFor(config)
                val letterKey = text.length == 1 && text[0].isLetter() && config.commitOverride == null
                val state = if (letterKey && currentWord.isEmpty()) readTextState(ic) else null
                if (state != null) {
                    // Picks up a word the cursor is already touching ("hel|" -> "hello"), the
                    // two words before it, and whether a capital is due. A capital is only
                    // automatic after a space or new line at a sentence start, never
                    // straight after a letter or punctuation mark.
                    applyTextState(state)
                    text = outputFor(config)
                } else if (letterKey && text[0].isLowerCase() && currentWord.isEmpty() &&
                    autoCapAllowed && shiftState == ShiftState.OFF &&
                    !autoCapCancelled && atSentenceStart(ic)
                ) {
                    text = text.uppercase()
                }
                val fixed = if (isPunctuation(text)) correctBeforePunctuation(ic, text) else null
                if (fixed != null) {
                    currentWord.setLength(0)
                    currentWord.append(fixed)
                }
                ic.commitText(text, 1)
                val isLetter = text.length == 1 && text[0].isLetter()
                if (isLetter) autoCapCancelled = false
                // An apostrophe inside a word ("don't") belongs to the word.
                val isInnerApostrophe = text.length == 1 && isApostrophe(text[0]) && currentWord.isNotEmpty()
                if (isLetter || isInnerApostrophe) {
                    if (isLetter && currentWord.isEmpty()) wordAfterDigit = lastCharWordish && lastCharDigit
                    currentWord.append(text)
                    noteTypedLetter()
                } else {
                    finishWord(currentWord.toString(), 1f)
                    if (text.length == 1 && (text[0] == '.' || text[0] == '!' || text[0] == '?')) {
                        previousWord = WordPredictor.START
                    }
                }
                lastCharWordish = text.length == 1 && text[0].isLetterOrDigit()
                lastCharDigit = text.length == 1 && text[0].isDigit()
                sentenceEndPending = text.length == 1 && (text[0] == '.' || text[0] == '!' || text[0] == '?')
                if (shiftState == ShiftState.ONCE) {
                    shiftState = ShiftState.OFF
                    shiftIsAuto = false
                    refreshLabels()
                }
            }
            KeyAction.BACKSPACE, KeyAction.SPACER, KeyAction.CURSOR -> {}
        }
        updatePrediction()
    }

    /**
     * Enter types a new line wherever the box takes more than one line
     * (texts, emails, notes), so it never sends a message by surprise; use
     * the app's own send button. In one-line boxes (search, web address) it
     * does what the box asks for: search, go, next, done, send.
     *
     * [sendAction] (holding the key down) is the traditional Enter in every
     * box: the box's own action (search, send, go...) if it has one, otherwise
     * a real Enter key press, which web pages treat as "submit".
     */
    private fun pressEnter(ic: InputConnection, sendAction: Boolean) {
        val info = currentInputEditorInfo
        val type = info?.inputType ?: 0
        val options = info?.imeOptions ?: 0
        val isText = (type and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT
        val multiLine = isText && (type and (InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE)) != 0
        val action = options and EditorInfo.IME_MASK_ACTION
        val hasAction = action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED
        val noEnterAction = (options and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        when {
            sendAction -> if (!hasAction || !ic.performEditorAction(action)) {
                sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
            }
            multiLine -> ic.commitText("\n", 1)
            !noEnterAction && hasAction -> ic.performEditorAction(action)
            else -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
    }

    private fun finishEnter(ic: InputConnection, sendAction: Boolean) {
        finishWord(currentWord.toString(), 1f)
        pressEnter(ic, sendAction)
        previousWord = WordPredictor.START
        sentenceEndPending = false
        lastCharWordish = false
        // A capital after the new line only if the line ended a sentence.
        readTextState(ic)?.let { applyTextState(it) }
    }

    /** Holding the Enter / new-line key for a moment presses the traditional Enter instead. */
    private fun scheduleEnterHold(id: Int) {
        cancelEnterHold()
        if (gifMode || wordMode) return
        val r = Runnable {
            enterHoldRunnable = null
            val state = touches.get(id) ?: return@Runnable
            if (state.consumed || state.key?.config?.action != KeyAction.ENTER) return@Runnable
            state.consumed = true
            state.key?.setPressedVisual(false)
            vibrateKey()
            val ic = currentInputConnection ?: return@Runnable
            lastKeyTime = SystemClock.uptimeMillis()
            clearAutoSpace()
            pendingCorrection = null
            spaceAfterWord = false
            lastWasSpace = false
            finishEnter(ic, sendAction = true)
            updatePrediction()
        }
        enterHoldRunnable = r
        uiHandler.postDelayed(r, ENTER_HOLD_MS)
    }

    private fun cancelEnterHold() {
        enterHoldRunnable?.let { uiHandler.removeCallbacks(it) }
        enterHoldRunnable = null
    }

    /** Whether the word being typed may be autocorrected at all. */
    private fun mayAutocorrect(typed: String): Boolean =
        typed.isNotEmpty() && !isApostrophe(typed.last()) && autocorrectAllowed && !wordAfterDigit &&
                WordPredictor.normalize(typed) !in keepAsTyped

    /**
     * True when the text right before the cursor is exactly [word] followed by
     * [tail], and the word starts at a word boundary. Every replacement checks
     * this first, so a word that's out of step with the text can never delete
     * spaces or eat into the words before it.
     */
    private fun textEndsWithWord(ic: InputConnection, word: String, tail: String = ""): Boolean {
        val want = word + tail
        val before = ic.getTextBeforeCursor(want.length + 1, 0)?.toString() ?: return false
        if (!before.endsWith(want)) return false
        return before.length == want.length || !before[before.length - want.length - 1].isLetterOrDigit()
    }

    /**
     * Whether an autocorrection may replace [typed]: it has to be exactly
     * what's behind the cursor, and a word that starts with an apostrophe
     * ('em, 'til, 'cause) is a deliberate short form, so it's left alone.
     */
    private fun safeToReplace(ic: InputConnection, typed: String): Boolean {
        if (selStart != selEnd || !textEndsWithWord(ic, typed)) return false
        val before = ic.getTextBeforeCursor(typed.length + 1, 0) ?: return false
        return before.length == typed.length || !isApostrophe(before[0])
    }

    private fun countSwap(typed: String, corrected: String) {
        autoChanged = true
        if (!learningAllowed) return
        Swaps.made(WordPredictor.normalize(typed), WordPredictor.normalize(corrected))
        scheduleFlush()
    }

    /** Remember an automatic change so backspace or the ↶ suggestion can undo it. */
    private fun rememberFix(typed: String, corrected: String, tail: String) {
        pendingCorrection = typed to corrected
        if (learningAllowed) TouchLog.note("changed \"$typed\" to \"$corrected\"")
        pendingCorrectionPrev = previousWord
        pendingCorrectionTail = tail
        recentFixes.remove(corrected.lowercase())
        recentFixes[corrected.lowercase()] = WordPredictor.normalize(typed)
        while (recentFixes.size > 30) recentFixes.remove(recentFixes.keys.first())
    }

    /**
     * Put back exactly what was typed. From backspace ([keepTail] false) the
     * space or mark after the word goes too and the cursor ends up right after
     * the restored word; from the ↶ suggestion everything after it stays.
     * Either way the word is left alone from now on, without being added to
     * the dictionary.
     */
    private fun undoCorrection(ic: InputConnection, pending: Pair<String, String>, keepTail: Boolean) {
        val (original, corrected) = pending
        val tail = pendingCorrectionTail
        ic.beginBatchEdit()
        ic.deleteSurroundingText(corrected.length + tail.length, 0)
        ic.commitText(if (keepTail) original + tail else original, 1)
        ic.endBatchEdit()
        pendingCorrection = null
        keepAsTyped.add(WordPredictor.normalize(original))
        if (learningAllowed) Swaps.undone(WordPredictor.normalize(original), WordPredictor.normalize(corrected))
        recentFixes.remove(corrected.lowercase())
        unlearnReopened(corrected)
        clearAutoSpace()
        spaceAfterWord = false
        lastWasSpace = false
        sentenceEndPending = false
        if (keepTail) {
            currentWord.clear()
            readTextState(ic)?.let { applyTextState(it) }
        } else {
            // Back to typing the restored word, after the word that came before it.
            currentWord.setLength(0)
            currentWord.append(original)
            autocorrectSuppressedWord = original
            previousWord = pendingCorrectionPrev
            lastCharWordish = true
            if (shiftIsAuto && shiftState == ShiftState.ONCE) {
                shiftState = ShiftState.OFF
                shiftIsAuto = false
                refreshLabels()
            }
        }
    }

    private fun commitDirect(text: String) {
        if (wordMode) {
            if (text.length == 1) {
                wordQuery.append(text)
                scheduleWordCheck()
            }
            return
        }
        if (gifMode) {
            if (text.length == 1) {
                gifQuery.append(text.lowercase())
                scheduleGifSearch()
            }
            return
        }
        val ic = currentInputConnection ?: return
        lastKeyTime = SystemClock.uptimeMillis()
        if (attachPunctuation(ic, text)) return
        clearAutoSpace()
        pendingCorrection = null
        val fixed = if (isPunctuation(text)) correctBeforePunctuation(ic, text) else null
        ic.commitText(text, 1)
        finishWord(fixed ?: currentWord.toString(), 1f)
        val endsSentence = text.length == 1 && (text[0] == '.' || text[0] == '!' || text[0] == '?')
        if (endsSentence) previousWord = WordPredictor.START
        spaceAfterWord = false
        lastWasSpace = false
        lastCharWordish = false
        // "!" and "?" are flicks on the comma key, so they end sentences here too.
        sentenceEndPending = endsSentence
        autocorrectSuppressedWord = null
        updatePrediction()
    }

    private fun clearAutoSpace() {
        autoSpaced = false
        punctAttached = false
    }

    /**
     * Right after an accepted suggestion or an autocorrection the text ends in
     * "word ". Typing . ! ? , or ; then gives "word, " rather than "word ,":
     * the punctuation goes straight after the word and the space moves after it.
     */
    private fun attachPunctuation(ic: InputConnection, text: String): Boolean {
        if (!autoSpaced || currentWord.isNotEmpty() || text.length != 1 || text[0] !in ".!?,;") return false
        if (selStart != selEnd || ic.getTextBeforeCursor(1, 0)?.toString() != " ") {
            clearAutoSpace()
            return false
        }
        ic.beginBatchEdit()
        ic.deleteSurroundingText(1, 0)
        ic.commitText("$text ", 1)
        ic.endBatchEdit()
        val endsSentence = text[0] == '.' || text[0] == '!' || text[0] == '?'
        // Still an auto space, so "?!" chains the same way.
        autoSpaced = true
        punctAttached = true
        pendingCorrection = null
        autocorrectSuppressedWord = null
        spaceAfterWord = false
        lastWasSpace = false
        lastCharWordish = false
        sentenceEndPending = false
        if (endsSentence) previousWord = WordPredictor.START
        if (shiftState == ShiftState.ONCE) {
            shiftState = ShiftState.OFF
            shiftIsAuto = false
            refreshLabels()
        }
        // The space is already there, so the next sentence's capital is due now.
        if (endsSentence) autoShift()
        updatePrediction()
        return true
    }

    /** After "word, " the space is already typed, so a habitual space tap doesn't add a second one. */
    private fun swallowSpaceAfterPunctuation(ic: InputConnection): Boolean {
        if (!punctAttached || currentWord.isNotEmpty()) return false
        clearAutoSpace()
        return ic.getTextBeforeCursor(1, 0)?.toString() == " "
    }

    private fun isApostrophe(c: Char): Boolean = c == '\'' || c == '\u2019'

    private fun isPunctuation(text: String): Boolean =
        text.length == 1 && text[0] in ".,!?;:"

    /**
     * Autocorrect the word being typed when punctuation ends it (not just the
     * space bar), so "rhe." becomes "the.". Returns the corrected word, or null
     * if it was left alone. Backspace right after undoes it, like with space.
     */
    private fun correctBeforePunctuation(ic: InputConnection, mark: String): String? {
        val typed = currentWord.toString()
        val suppressed = autocorrectSuppressedWord
        autocorrectSuppressedWord = null
        if (!mayAutocorrect(typed) || typed == suppressed) return null
        val correction = correctionFor(typed)?.let { matchCase(typed, it) } ?: return null
        if (letterAfterCursor(ic) || !safeToReplace(ic, typed)) return null
        ic.beginBatchEdit()
        ic.deleteSurroundingText(typed.length, 0)
        ic.commitText(correction, 1)
        ic.endBatchEdit()
        rememberFix(typed, correction, mark)
        countSwap(typed, correction)
        return correction
    }

    /** What the text right before the cursor says about the word being typed. */
    private class TextState(
        /** Letters (and inner apostrophes) between the last space or punctuation and the cursor. */
        val word: String,
        /** The sentence before it, oldest word first, in the form the predictor wants. */
        val context: String,
        /** The character right before the cursor, or null at the start of the field. */
        val prevChar: Char?,
        /** The word started straight after a number ("13th"). */
        val afterDigit: Boolean,
        /** A new sentence starts at the cursor (after ". ", a new line, or at the very start). */
        val sentenceStart: Boolean
    )

    private fun isWordChar(c: Char): Boolean = c.isLetter() || isApostrophe(c)

    private fun readTextState(ic: InputConnection): TextState? {
        val before = ic.getTextBeforeCursor(CONTEXT_CHARS, 0)?.toString() ?: return null
        return parseTextState(before, before.length < CONTEXT_CHARS)
    }

    private fun parseTextState(before: String, reachesFieldStart: Boolean): TextState {
        var start = before.length
        while (start > 0 && isWordChar(before[start - 1])) start--
        var wordStart = start
        // A leading apostrophe is a quote mark, not part of the word.
        while (wordStart < before.length && isApostrophe(before[wordStart])) wordStart++
        val word = before.substring(wordStart)

        // Walk back over the words before it, stopping at a sentence end.
        val words = ArrayList<String>()
        var i = start
        var hitSentenceStart = false
        while (i > 0 && words.size < WordPredictor.MAX_CONTEXT) {
            val c = before[i - 1]
            if (c == '.' || c == '!' || c == '?' || c == '\n') {
                hitSentenceStart = true
                break
            }
            if (isWordChar(c)) {
                var j = i
                while (j > 0 && isWordChar(before[j - 1])) j--
                // Cut off by the edge of what was read: not a whole word.
                if (j == 0 && !reachesFieldStart && words.size >= 2) break
                val w = before.substring(j, i).trim('\'', '\u2019')
                if (w.isNotEmpty()) words.add(0, WordPredictor.normalize(w))
                i = j
            } else {
                i--
            }
        }
        if (i == 0 && reachesFieldStart) hitSentenceStart = true
        val context = when {
            words.isNotEmpty() -> {
                if (hitSentenceStart) words.add(0, WordPredictor.START)
                words.takeLast(WordPredictor.MAX_CONTEXT).joinToString(" ")
            }
            hitSentenceStart -> WordPredictor.START
            else -> ""
        }

        val prev = if (before.isEmpty()) null else before[before.length - 1]
        // A sentence starts after . ! or ? followed by a space or new line (or at the very
        // start of the box). A new line on its own doesn't count: that's a list.
        val sentenceStart = word.isEmpty() && when {
            prev == null -> reachesFieldStart
            !prev.isWhitespace() -> false
            else -> {
                var k = before.length - 1
                while (k >= 0 && before[k].isWhitespace()) k--
                if (k < 0) reachesFieldStart else before[k] == '.' || before[k] == '!' || before[k] == '?'
            }
        }
        return TextState(
            word = word,
            context = context,
            prevChar = prev,
            afterDigit = word.isNotEmpty() && wordStart > 0 && before[wordStart - 1].isDigit(),
            sentenceStart = sentenceStart
        )
    }

    /** Bring the word being typed, its context and the automatic capital in line with the text. Returns true if anything changed. */
    private fun applyTextState(state: TextState): Boolean {
        var changed = false
        if (state.word != currentWord.toString()) {
            currentWord.setLength(0)
            currentWord.append(state.word)
            // The last autocorrection is no longer right behind the cursor.
            pendingCorrection = null
            beforeBackspace.clear()
            wordAfterDigit = state.afterDigit
            changed = true
        }
        if (state.context != previousWord) {
            previousWord = state.context
            changed = true
        }
        val prev = state.prevChar
        lastCharWordish = prev != null && prev.isLetterOrDigit()
        lastCharDigit = prev != null && prev.isDigit()
        if (autoCapAllowed && !gifMode && !wordMode) {
            if (state.sentenceStart && !autoCapCancelled) {
                autoShift()
            } else if (!state.sentenceStart && shiftIsAuto && shiftState == ShiftState.ONCE) {
                shiftState = ShiftState.OFF
                shiftIsAuto = false
                refreshLabels()
            }
        }
        return changed
    }

    // ---------- Learning from finished messages ----------

    /** What's in the text box, as of the last pause; learned from once it's sent or left. */
    private var draft = ""
    /** What was already in the box when it was opened: not something just written. */
    private var draftStart: String? = null
    /** Finished sentences waiting for the keyboard to close; nothing is worked out while it's in use. */
    private val toLearn = ArrayList<String>()
    /** Dictated text in this box (what came before it, and the text). */
    private val dictated = ArrayList<Pair<String, String>>()
    private val spokenToLearn = ArrayList<Pair<String, String>>()
    /** Backspace was the last thing used, so an empty box means deleted, not sent. */
    private var erased = false
    private val learnRunnable = Runnable { learnWaiting() }

    private fun learnWaiting() {
        for ((before, text) in spokenToLearn) WordPredictor.learnText(before, text)
        spokenToLearn.clear()
        for (sentence in toLearn) WordPredictor.learnFinished(sentence)
        toLearn.clear()
        WordPredictor.tidyUp()
    }

    private fun watchDraft(ic: InputConnection, state: TextState) {
        if (!learningAllowed) return
        val after = ic.getTextAfterCursor(DRAFT_CHARS, 0)?.toString() ?: ""
        if (state.prevChar == null && after.isEmpty()) {
            // Emptied: the message was sent, unless it was backspaced away.
            if (erased) {
                draft = ""
                dictated.clear()
            }
            draftDone()
            draftStart = ""
            return
        }
        val text = (ic.getTextBeforeCursor(DRAFT_CHARS, 0)?.toString() ?: "") + after
        if (draft.length > 8 && text.length < draft.length / 2 && !draft.startsWith(text.take(8))) {
            // Sent, and the next message already begun.
            draftDone()
            draftStart = ""
        }
        if (draftStart == null) draftStart = text
        draft = text
    }

    private fun draftDone() {
        val text = draft
        val before = draftStart ?: ""
        draft = ""
        draftStart = null
        val said = ArrayList(dictated)
        dictated.clear()
        if (!learningAllowed || text.isEmpty()) return
        for ((context, words) in said) {
            var previous = context
            for (part in words.split('.', '!', '?', '\n')) {
                val sentence = part.trim()
                if (sentence.isNotEmpty() && text.contains(sentence) && spokenToLearn.size < 500) spokenToLearn.add(previous to sentence)
                previous = WordPredictor.START
            }
        }
        for (part in text.split('.', '!', '?', '\n')) {
            val sentence = part.trim()
            // Text that was there when the box opened was already learned, or isn't this person's.
            if (' ' !in sentence || before.contains(sentence)) continue
            if (toLearn.size < 500) toLearn.add(sentence)
        }
    }

    /** After a pause: if the cursor moved or the text changed underneath, re-read the word. */
    private fun resyncFromText() {
        if (gifMode || wordMode || selStart != selEnd) return
        val waited = SystemClock.uptimeMillis() - lastKeyTime
        if (waited < RESYNC_DELAY_MS) {
            uiHandler.postDelayed(resyncRunnable, RESYNC_DELAY_MS - waited)
            return
        }
        val ic = currentInputConnection ?: return
        val state = readTextState(ic) ?: return
        // Some apps briefly answer "nothing there" with the cursor well into the text.
        // Believing that would forget the word being typed.
        if (state.prevChar == null && selEnd > 0 && currentWord.isNotEmpty()) {
            TouchLog.note("the app gave no text; kept the word")
            return
        }
        if (applyTextState(state)) updatePrediction()
        watchDraft(ic, state)
    }

    /** True when the cursor sits right in front of more letters (splitting a word). */
    private fun letterAfterCursor(ic: InputConnection): Boolean {
        val after = ic.getTextAfterCursor(1, 0)
        return !after.isNullOrEmpty() && isWordChar(after[0])
    }

    /**
     * Whether the cursor sits where a sentence starts: at the very beginning,
     * after a new line, or after ". " / "! " / "? ". Checked right before the
     * first letter of a word is typed, so capitals never depend on earlier
     * state having been kept perfectly in step with the app.
     */
    private fun atSentenceStart(ic: InputConnection): Boolean = readTextState(ic)?.sentenceStart ?: false

    /**
     * Backspacing into [word] means it may be about to change, so what was just
     * learned from it is taken back. It's learned again, in its final form,
     * when it's finished; a typo that gets fixed by hand is never kept.
     */
    private fun unlearnReopened(word: String) {
        val last = recentlyLearned.lastOrNull() ?: return
        if (last.word != WordPredictor.normalize(word.trimEnd('\'', '\u2019'))) return
        recentlyLearned.removeAt(recentlyLearned.size - 1)
        WordPredictor.unlearn(last.previous, last.word, last.weight)
        scheduleFlush()
    }

    /**
     * The word just ended: learn it (after the previous word), add it to the
     * context (the last two words, which the predictor uses), and start a
     * fresh current word.
     */
    private fun finishWord(word: String, weight: Float) {
        val bare = word.trimEnd('\'', '\u2019')
        if (bare.isNotEmpty()) {
            learnTouches(bare)
            learnFix(bare)
            if (learningAllowed) {
                WordPredictor.learn(previousWord, bare, weight)
                recentlyLearned.add(Learned(previousWord, WordPredictor.normalize(bare), weight))
                if (recentlyLearned.size > 50) recentlyLearned.removeAt(0)
                scheduleFlush()
            }
            previousWord = WordPredictor.pushContext(previousWord, bare)
        }
        currentWord.clear()
        wordTaps.clear()
        beforeBackspace.clear()
        plainKeys = false
        wordAfterDigit = false
    }

    /**
     * Decide, per text field, whether to learn from typing and whether to
     * autocorrect. Passwords are never learned or corrected; email, URL,
     * search-filter and name fields are never autocorrected; fields that ask
     * for no personalised learning (incognito modes) are respected.
     */
    private fun applyFieldPolicy(info: EditorInfo?) {
        val type = info?.inputType ?: 0
        val typeClass = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        val isText = typeClass == InputType.TYPE_CLASS_TEXT

        val isPassword = (isText && (
                variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) ||
                (typeClass == InputType.TYPE_CLASS_NUMBER &&
                        variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        val optedOut = ((info?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        val isStructured = isText && (
                variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_URI ||
                variation == InputType.TYPE_TEXT_VARIATION_FILTER ||
                variation == InputType.TYPE_TEXT_VARIATION_PERSON_NAME)
        val noSuggestions = isText && (type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS) != 0

        learningAllowed = isText && !isPassword && !optedOut && KeyboardPrefs.getLearnWords(this)
        autocorrectAllowed = isText && !isPassword && !isStructured && !noSuggestions
        val plainText = isText && !isPassword && !isStructured
        // An app can ask for no suggestions; working out which key was meant isn't one.
        steeringAllowed = plainText
        autoCapAllowed = plainText && KeyboardPrefs.getAutoCapitalize(this)
        autoPeriodAllowed = plainText && KeyboardPrefs.getDoubleSpacePeriod(this)
    }

    private fun textBeforeIsWordThenSpace(ic: InputConnection): Boolean {
        val before = ic.getTextBeforeCursor(2, 0)
        if (before == null || before.length < 2) return spaceAfterWord
        val prior = before[0]
        return before[1] == ' ' && (prior.isLetterOrDigit() || prior == ')' || prior == ']' ||
                prior == '"' || prior == '\'' || prior == '\u2019' || prior == '%')
    }

    /** The word with what has been typed shown normally and the rest of it dimmed. */
    private fun ghostText(word: String, typed: String): CharSequence {
        if (word.length > typed.length && word.startsWith(typed, ignoreCase = true)) {
            val styled = SpannableString(word)
            styled.setSpan(
                ForegroundColorSpan(Color.argb(110, 255, 255, 255)),
                typed.length, word.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            return styled
        }
        return word
    }

    /**
     * Hotkeys when idle; three word suggestions while a word is being typed.
     * The best guess goes in the middle, with the part you haven't typed yet
     * dimmed; a flick up on the space bar accepts it. If the word being typed
     * isn't a real word, it also appears on the left in quotes: tapping that
     * keeps it as typed, without saving it to your own words.
     */
    private var shownFor = ""

    /** Fills the bar; [best] is in bold. It starts from the left again for each new set of words. */
    private fun showChips(chips: List<CharSequence>, best: String?) {
        for ((i, tv) in suggestionViews.withIndex()) {
            val chip = chips.getOrNull(i)
            tv.text = chip ?: ""
            tv.visibility = if (chip == null) View.GONE else View.VISIBLE
            tv.setTypeface(null, if (best != null && chip.toString() == best) Typeface.BOLD else Typeface.NORMAL)
        }
        val key = chips.joinToString(" ")
        if (key != shownFor) {
            shownFor = key
            suggestionStrip?.scrollTo(0, 0)
        }
    }

    private fun updateSuggestions() {
        if (gifMode || wordMode) return
        val icons = iconStrip ?: return
        val strip = suggestionStrip ?: return
        val typed = currentWord.toString()

        // Right after an autocorrection or an accepted prediction, offer to put back what was typed.
        val undo = pendingCorrection
        if (typed.isEmpty() && undo != null && autocorrectAllowed && suggestionViews.size >= 3) {
            acceptWord = null
            showChips(listOf(UNDO_MARK + undo.first), null)
            if (!suggestionsSeparate) icons.visibility = View.GONE
            strip.visibility = View.VISIBLE
            return
        }

        if (typed.isEmpty() || !autocorrectAllowed || suggestionViews.size < 3) {
            acceptWord = null
            if (suggestionsSeparate) {
                // The suggestion spot stays where it is, just empty.
                showChips(emptyList(), null)
            } else {
                strip.visibility = View.GONE
                icons.visibility = View.VISIBLE
            }
            return
        }

        val bar = Autocorrector.bar(typed, previousWord) { matchCase(typed, it) }
        acceptWord = bar.best
        showChips(bar.chips.map { if (it == bar.best) ghostText(it, typed) else it }, bar.best)
        if (!suggestionsSeparate) icons.visibility = View.GONE
        strip.visibility = View.VISIBLE
    }

    /** Replace the word being typed with a tapped suggestion, then add a space. */
    private fun onSuggestionTapped(text: String) {
        val ic = currentInputConnection ?: return
        if (text.startsWith(UNDO_MARK)) {
            val pending = pendingCorrection
            if (pending != null && textEndsWithWord(ic, pending.second, pendingCorrectionTail)) {
                undoCorrection(ic, pending, keepTail = true)
            }
            pendingCorrection = null
            updatePrediction()
            return
        }
        val typed = currentWord.toString()
        if (typed.isEmpty() || text.isEmpty()) return
        erased = false

        val word = text

        if (word != typed) {
            // The word being typed has to be exactly what's behind the cursor, or
            // the swap would eat a space or part of the word before. If it's out
            // of step, re-read it from the text and let the bar catch up instead.
            if (selStart != selEnd || !textEndsWithWord(ic, typed)) {
                readTextState(ic)?.let { applyTextState(it) }
                updatePrediction()
                return
            }
            ic.beginBatchEdit()
            ic.deleteSurroundingText(typed.length, 0)
            ic.commitText("$word ", 1)
            ic.endBatchEdit()
        } else {
            ic.commitText(" ", 1)
        }
        // Backspace right after (or the ↶ suggestion) undoes the swap, just like an autocorrection.
        if (word != typed) {
            rememberFix(typed, word, " ")
        } else {
            pendingCorrection = null
        }
        autocorrectSuppressedWord = null
        corrTyped = null
        acceptWord = null
        finishWord(word, 1f)
        autoSpaced = true
        punctAttached = false
        // A space was committed with the word, so a quick second space can still make a period.
        spaceAfterWord = true
        lastWasSpace = true
        lastSpaceTime = SystemClock.uptimeMillis()
        lastCharWordish = false
        updatePrediction()
    }

    /** Keeps the touch model's idea of the next letter current. Cheap, so it runs on every keystroke. */
    /** Whether the word model should steer touches at all right now. */
    private fun priorActive(): Boolean =
        predictionStrength > 0 && !gifMode && !wordMode && steeringAllowed && page == KeyboardPage.LETTERS

    private fun refreshLetterPrior() {
        if (!priorActive()) {
            letterPrior = emptyMap()
            return
        }
        letterPrior = WordPredictor.letterDistribution(previousWord, currentWord.toString())
    }

    /** The touch model updates right away; the suggestion bar can wait for a pause in typing. */
    private fun updatePrediction() {
        refreshLetterPrior()
        uiHandler.removeCallbacks(predictionRunnable)
        uiHandler.postDelayed(predictionRunnable, if (repeatRunnable != null) REPEAT_PREDICTION_DELAY_MS else predictionDelayMs)
    }

    // ---------- Auto-capitalize ----------

    /** Shift on for the next letter, unless shift is already on or locked. */
    private fun autoShift() {
        if (!autoCapAllowed || shiftState != ShiftState.OFF) return
        shiftState = ShiftState.ONCE
        shiftIsAuto = true
        refreshLabels()
    }

    /** Ask the app once whether the cursor sits at the start of a sentence. */
    private fun refreshAutoCap() {
        if (gifMode || wordMode) return
        val ic = currentInputConnection ?: return
        readTextState(ic)?.let { applyTextState(it) }
    }

    private fun updatePredictionNow() {
        updateSuggestions()
        predictedKeyView?.isPredicted = false
        predictedKeyView = null

        val guess = LetterPredictor.predictNext(previousWord, currentWord.toString()) ?: return
        if (guess == ' ') return

        val target = letterKeys.firstOrNull { key ->
            key.config.label.length == 1 && key.config.label.equals(guess.toString(), ignoreCase = true)
        }
        target?.let {
            it.isPredicted = true
            predictedKeyView = it
        }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        uiHandler.removeCallbacks(learnRunnable)
        exitGifMode()
        exitWordMode()
        val wordBefore = if (restarting) currentWord.toString() else ""
        val contextBefore = previousWord
        currentWord.clear()
        recentlyLearned.clear()
        pendingCorrection = null
        pendingCorrectionTail = " "
        autocorrectSuppressedWord = null
        previousWord = WordPredictor.START
        spaceAfterWord = false
        lastWasSpace = false
        lastCharWordish = false
        sentenceEndPending = false
        corrTyped = null
        clearAutoSpace()
        autoCapCancelled = false
        predictionStrength = KeyboardPrefs.getPredictionStrength(this)
        selStart = info?.initialSelStart ?: 0
        selEnd = info?.initialSelEnd ?: 0
        if (!restarting) {
            dictated.clear()
            erased = false
            draft = ""
            draftStart = null
        }
        applyFieldPolicy(info)
        loadHaptics()
        if (!restarting) {
            shiftState = ShiftState.OFF
            shiftIsAuto = false
            page = KeyboardPage.LETTERS
            if (::keyboardContainer.isInitialized) populateKeyboard()
        }
        refreshAutoCap()
        // The app reconnected in the middle of a word but isn't showing its text yet.
        if (wordBefore.isNotEmpty() && currentWord.isEmpty() && selEnd > 0 &&
            SystemClock.uptimeMillis() - lastKeyTime < 3000 &&
            currentInputConnection?.getTextBeforeCursor(1, 0).isNullOrEmpty()
        ) {
            currentWord.append(wordBefore)
            previousWord = contextBefore
        }
        if (restarting) TouchLog.note("the app reconnected mid-typing")
        if (!restarting && learningAllowed) {
            // Text that was already there isn't something just written.
            val ic = currentInputConnection
            draftStart = (ic?.getTextBeforeCursor(DRAFT_CHARS, 0)?.toString() ?: "") +
                    (ic?.getTextAfterCursor(DRAFT_CHARS, 0)?.toString() ?: "")
        }
        refreshLetterPrior()
        updateSuggestions()
    }

    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int,
        newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        selStart = newSelStart
        selEnd = newSelEnd
        uiHandler.removeCallbacks(resyncRunnable)
        uiHandler.postDelayed(resyncRunnable, RESYNC_DELAY_MS)
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        cancelAllTouches()
        uiHandler.removeCallbacks(predictionRunnable)
        uiHandler.removeCallbacks(flushRunnable)
        uiHandler.removeCallbacks(resyncRunnable)
        stopListening()
        draftDone()
        uiHandler.removeCallbacks(learnRunnable)
        uiHandler.postDelayed(learnRunnable, LEARN_DELAY_MS)
        WordPredictor.flush()
        TouchProfiles.save(this)
    }

    private fun loadHaptics() {
        hapticLevel = KeyboardPrefs.getHapticIntensity(this)
        hapticEffect = if (hapticLevel > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val amplitude = ((hapticLevel / 100f) * 255).toInt().coerceIn(1, 255)
            VibrationEffect.createOneShot(12L, amplitude)
        } else {
            null
        }
    }

    private fun vibrateKey() {
        if (hapticLevel < 0) loadHaptics()
        if (hapticLevel <= 0) return
        val v = vibrator ?: return
        val effect = hapticEffect
        if (effect != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            v.vibrate(effect as VibrationEffect)
        } else {
            @Suppress("DEPRECATION")
            v.vibrate(12L)
        }
    }

    private companion object {
        /** How much text before the cursor is read to find the current word and the two before it. */
        const val CONTEXT_CHARS = 200
        /** Quiet time after typing before the word is re-read from the text. */
        const val RESYNC_DELAY_MS = 300L
        /** How much of a message is looked at, each side of the cursor. */
        const val DRAFT_CHARS = 1500
        /** Counts are saved after this long without a key (or when the keyboard closes). */
        const val SAVE_DELAY_MS = 20_000L
        /** While backspace is held, predicting waits until it's let go. */
        const val REPEAT_PREDICTION_DELAY_MS = 150L
        /** How long after the keyboard closes finished messages are gone over. */
        const val LEARN_DELAY_MS = 1500L
        /** Holding the new-line key this long presses the traditional Enter (search, send, go). */
        const val ENTER_HOLD_MS = 600L
        /** Starts the suggestion that puts back what was typed before an autocorrection. */
        const val UNDO_MARK = "\u21B6 "
    }

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics
        ).toInt()
}
