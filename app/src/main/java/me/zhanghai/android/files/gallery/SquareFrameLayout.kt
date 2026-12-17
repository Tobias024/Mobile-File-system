package me.zhanghai.android.files.gallery

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/** Keeps grid cells square without a layout pass for measuring the image. */
class SquareFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}
