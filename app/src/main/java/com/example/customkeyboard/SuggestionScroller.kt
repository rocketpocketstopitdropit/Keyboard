package com.example.customkeyboard

import android.content.Context
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.TextView

/** The suggestion bar: three words fit side by side, and the rest are a swipe away. */
class SuggestionScroller(context: Context) : HorizontalScrollView(context) {
    init {
        isHorizontalScrollBarEnabled = false
        isFillViewport = true
        overScrollMode = OVER_SCROLL_NEVER
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val third = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight) / 3
        val row = getChildAt(0) as? ViewGroup
        if (row != null && third > 0) {
            for (i in 0 until row.childCount) (row.getChildAt(i) as? TextView)?.let { if (it.minWidth != third) it.minWidth = third }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
