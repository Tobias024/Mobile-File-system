package me.zhanghai.android.files.viewer.video

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import me.zhanghai.android.files.R

/** Dims everything outside the centered crop area, so the crop preview costs no re-encoding. */
class CropOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {
    private val dimPaint = Paint().apply { color = 0xB3000000.toInt() }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = resources.displayMetrics.density * 1.5f
        color = ContextCompat.getColor(context, R.color.terminal_primary)
    }
    private val videoRect = RectF()
    private val cropRect = RectF()

    /** Displayed (already rotated) video size; 0 when unknown. */
    var videoWidth = 0
        private set
    var videoHeight = 0
        private set
    /** Target aspect ratio (width / height); null for no crop. */
    var aspectRatio: Float? = null
        set(value) {
            field = value
            invalidate()
        }

    fun setVideoSize(width: Int, height: Int) {
        videoWidth = width
        videoHeight = height
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val ratio = aspectRatio ?: return
        if (videoWidth <= 0 || videoHeight <= 0 || width == 0 || height == 0) {
            return
        }
        // Where the video is drawn inside this view with "fit" scaling.
        val scale = minOf(width.toFloat() / videoWidth, height.toFloat() / videoHeight)
        val drawnWidth = videoWidth * scale
        val drawnHeight = videoHeight * scale
        videoRect.set(
            (width - drawnWidth) / 2, (height - drawnHeight) / 2,
            (width + drawnWidth) / 2, (height + drawnHeight) / 2
        )
        // Largest centered rect with the target ratio inside the video.
        var cropWidth = drawnWidth
        var cropHeight = cropWidth / ratio
        if (cropHeight > drawnHeight) {
            cropHeight = drawnHeight
            cropWidth = cropHeight * ratio
        }
        cropRect.set(
            videoRect.centerX() - cropWidth / 2, videoRect.centerY() - cropHeight / 2,
            videoRect.centerX() + cropWidth / 2, videoRect.centerY() + cropHeight / 2
        )
        canvas.drawRect(videoRect.left, videoRect.top, videoRect.right, cropRect.top, dimPaint)
        canvas.drawRect(
            videoRect.left, cropRect.bottom, videoRect.right, videoRect.bottom, dimPaint
        )
        canvas.drawRect(videoRect.left, cropRect.top, cropRect.left, cropRect.bottom, dimPaint)
        canvas.drawRect(cropRect.right, cropRect.top, videoRect.right, cropRect.bottom, dimPaint)
        canvas.drawRect(cropRect, borderPaint)
    }
}
