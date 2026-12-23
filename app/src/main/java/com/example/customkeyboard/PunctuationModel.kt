package com.example.customkeyboard

import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.OnlinePunctuation
import com.k2fsa.sherpa.onnx.OnlinePunctuationConfig
import com.k2fsa.sherpa.onnx.OnlinePunctuationModelConfig

/** The small on-phone model that punctuates plain words. With [assets] null, [dir] is a folder on disk. */
class PunctuationModel(assets: AssetManager?, dir: String) {

    private val model = OnlinePunctuation(
        assets,
        OnlinePunctuationConfig(
            model = OnlinePunctuationModelConfig(
                cnnBilstm = "$dir/punct.int8.onnx",
                bpeVocab = "$dir/punct_bpe.vocab",
                numThreads = 1
            )
        )
    )

    /** The mark after each of [words] (lower case), or null if the result doesn't line up with them. */
    fun marks(words: List<String>): List<Char?>? {
        val out = model.addPunctuation(words.joinToString(" ")).trim().split(' ')
        if (out.size != words.size) return null
        return out.map { w ->
            when (w.last()) {
                ',' -> ','
                '.', '!' -> '.'
                '?' -> '?'
                else -> null
            }
        }
    }
}
