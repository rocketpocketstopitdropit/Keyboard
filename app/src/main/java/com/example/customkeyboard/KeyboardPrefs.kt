package com.example.customkeyboard

import android.content.Context

object KeyboardPrefs {
    private const val PREFS_NAME = "keyboard_settings"
    private const val KEY_HEIGHT = "key_height_dp"
    private const val KEY_WIDTH = "key_width_pct"
    private const val KEY_SPACING = "key_spacing_dp"
    private const val SHOW_HINTS = "show_corner_hints"
    private const val HAPTIC_INTENSITY = "haptic_intensity"
    private const val SHOW_PREDICTED_HIGHLIGHT = "show_predicted_highlight"
    private const val SHOW_NUMBER_ROW = "show_number_row"
    private const val LEARN_WORDS = "learn_words"
    private const val PREDICTION_STRENGTH = "prediction_strength"
    private const val AUTO_CAPITALIZE = "auto_capitalize"
    private const val DOUBLE_SPACE_PERIOD = "double_space_period"
    private const val PUNCTUATE_TYPING = "punctuate_typing"
    private const val VOICE_COMMA_PAUSE = "voice_comma_pause"
    private const val VOICE_PERIOD_PAUSE = "voice_period_pause"
    private const val KLIPY_KEY = "klipy_api_key"
    private const val SPLIT_LAYOUT = "split_thumb_layout"

    const val DEFAULT_HEIGHT = 52
    const val DEFAULT_KEY_WIDTH = 100
    const val DEFAULT_SPACING = 2
    const val DEFAULT_SHOW_HINTS = true
    const val DEFAULT_HAPTIC_INTENSITY = 40
    const val DEFAULT_SHOW_PREDICTED_HIGHLIGHT = false
    const val DEFAULT_SHOW_NUMBER_ROW = false
    const val DEFAULT_LEARN_WORDS = true

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    // Up-and-down size of each key, in dp.
    fun getKeyHeight(context: Context): Int = prefs(context).getInt(KEY_HEIGHT, DEFAULT_HEIGHT)
    fun setKeyHeight(context: Context, value: Int) = prefs(context).edit().putInt(KEY_HEIGHT, value).apply()

    // Side-to-side size: how much of the screen width the keys use, in percent.
    fun getKeyWidth(context: Context): Int = prefs(context).getInt(KEY_WIDTH, DEFAULT_KEY_WIDTH)
    fun setKeyWidth(context: Context, value: Int) = prefs(context).edit().putInt(KEY_WIDTH, value).apply()

    fun getKeySpacing(context: Context): Int = prefs(context).getInt(KEY_SPACING, DEFAULT_SPACING)
    fun setKeySpacing(context: Context, value: Int) = prefs(context).edit().putInt(KEY_SPACING, value).apply()

    fun getShowHints(context: Context): Boolean = prefs(context).getBoolean(SHOW_HINTS, DEFAULT_SHOW_HINTS)
    fun setShowHints(context: Context, value: Boolean) = prefs(context).edit().putBoolean(SHOW_HINTS, value).apply()

    fun getHapticIntensity(context: Context): Int =
        prefs(context).getInt(HAPTIC_INTENSITY, DEFAULT_HAPTIC_INTENSITY)
    fun setHapticIntensity(context: Context, value: Int) =
        prefs(context).edit().putInt(HAPTIC_INTENSITY, value).apply()

    fun getShowPredictedHighlight(context: Context): Boolean =
        prefs(context).getBoolean(SHOW_PREDICTED_HIGHLIGHT, DEFAULT_SHOW_PREDICTED_HIGHLIGHT)
    fun setShowPredictedHighlight(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(SHOW_PREDICTED_HIGHLIGHT, value).apply()

    fun getShowNumberRow(context: Context): Boolean =
        prefs(context).getBoolean(SHOW_NUMBER_ROW, DEFAULT_SHOW_NUMBER_ROW)
    fun setShowNumberRow(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(SHOW_NUMBER_ROW, value).apply()

    // Whether the keyboard learns words and word pairs from what's typed.
    fun getLearnWords(context: Context): Boolean =
        prefs(context).getBoolean(LEARN_WORDS, DEFAULT_LEARN_WORDS)
    fun setLearnWords(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(LEARN_WORDS, value).apply()

    // How strongly the keyboard's guess about the next letter widens that key's touch area (0-100).
    fun getPredictionStrength(context: Context): Int =
        prefs(context).getInt(PREDICTION_STRENGTH, 50)
    fun setPredictionStrength(context: Context, value: Int) =
        prefs(context).edit().putInt(PREDICTION_STRENGTH, value).apply()

    // Capitalize the first letter of each new sentence.
    fun getAutoCapitalize(context: Context): Boolean =
        prefs(context).getBoolean(AUTO_CAPITALIZE, true)
    fun setAutoCapitalize(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(AUTO_CAPITALIZE, value).apply()

    // Two quick taps on the space bar type ". " in place of "  ".
    fun getDoubleSpacePeriod(context: Context): Boolean =
        prefs(context).getBoolean(DOUBLE_SPACE_PERIOD, true)
    fun setDoubleSpacePeriod(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(DOUBLE_SPACE_PERIOD, value).apply()

    // Commas, periods and question marks added by themselves while typing.
    fun getPunctuateTyping(context: Context): Boolean =
        prefs(context).getBoolean(PUNCTUATE_TYPING, true)
    fun setPunctuateTyping(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(PUNCTUATE_TYPING, value).apply()

    // Voice typing: a pause this long (tenths of a second, 0 = off) gets a comma / a period.
    fun getVoiceCommaPause(context: Context): Int = prefs(context).getInt(VOICE_COMMA_PAUSE, 4)
    fun setVoiceCommaPause(context: Context, value: Int) =
        prefs(context).edit().putInt(VOICE_COMMA_PAUSE, value).apply()
    fun getVoicePeriodPause(context: Context): Int = prefs(context).getInt(VOICE_PERIOD_PAUSE, 8)
    fun setVoicePeriodPause(context: Context, value: Int) =
        prefs(context).edit().putInt(VOICE_PERIOD_PAUSE, value).apply()

    // Split Thumb layout (split halves on a wide screen, compact on a narrow
    // one) instead of the original layout. The keys and their order are the
    // same in both, so customised keys carry over either way.
    fun getSplitLayout(context: Context): Boolean =
        prefs(context).getBoolean(SPLIT_LAYOUT, true)
    fun setSplitLayout(context: Context, value: Boolean) =
        prefs(context).edit().putBoolean(SPLIT_LAYOUT, value).apply()

    // API key for GIF search (Klipy). Empty until the person adds one.
    fun getKlipyKey(context: Context): String =
        prefs(context).getString(KLIPY_KEY, "") ?: ""
    fun setKlipyKey(context: Context, value: String) =
        prefs(context).edit().putString(KLIPY_KEY, value).apply()
}

