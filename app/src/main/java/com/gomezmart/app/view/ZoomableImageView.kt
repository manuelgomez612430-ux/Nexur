package com.gomezmart.app.view

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import androidx.appcompat.widget.AppCompatImageView

/**
 * ImageView con zoom por pellizco, doble toque y arrastre (1x a 4x).
 * Sin zoom deja pasar el gesto al padre (ViewPager2 puede deslizar entre fotos).
 */
class ZoomableImageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : AppCompatImageView(context, attrs, defStyle) {

    private val baseMatrix = Matrix()
    private val userMatrix = Matrix()
    private val drawMatrix = Matrix()
    private val tmpRect = RectF()
    private var currentScale = 1f

    private val maxScale = 4f

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val target = (currentScale * detector.scaleFactor).coerceIn(1f, maxScale)
            val factor = target / currentScale
            currentScale = target
            userMatrix.postScale(factor, factor, detector.focusX, detector.focusY)
            fixTranslation()
            applyMatrix()
            return true
        }
    })

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (currentScale > 1.05f) {
                resetZoom()
            } else {
                currentScale = 2.5f
                userMatrix.postScale(2.5f, 2.5f, e.x, e.y)
                fixTranslation()
                applyMatrix()
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (currentScale <= 1.01f) return false
            userMatrix.postTranslate(-distanceX, -distanceY)
            fixTranslation()
            applyMatrix()
            return true
        }
    })

    init {
        scaleType = ScaleType.MATRIX
    }

    override fun setImageDrawable(drawable: Drawable?) {
        super.setImageDrawable(drawable)
        resetZoom()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        resetZoom()
    }

    fun resetZoom() {
        currentScale = 1f
        userMatrix.reset()
        computeBaseMatrix()
        applyMatrix()
    }

    private fun computeBaseMatrix() {
        baseMatrix.reset()
        val d = drawable ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        val dw = d.intrinsicWidth.toFloat()
        val dh = d.intrinsicHeight.toFloat()
        if (vw <= 0f || vh <= 0f || dw <= 0f || dh <= 0f) return
        val scale = minOf(vw / dw, vh / dh)
        baseMatrix.postScale(scale, scale)
        baseMatrix.postTranslate((vw - dw * scale) / 2f, (vh - dh * scale) / 2f)
    }

    private fun applyMatrix() {
        drawMatrix.set(baseMatrix)
        drawMatrix.postConcat(userMatrix)
        imageMatrix = drawMatrix
    }

    /** Evita que la imagen se salga de los bordes al hacer zoom o arrastrar. */
    private fun fixTranslation() {
        val d = drawable ?: return
        drawMatrix.set(baseMatrix)
        drawMatrix.postConcat(userMatrix)
        tmpRect.set(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        drawMatrix.mapRect(tmpRect)
        val vw = width.toFloat()
        val vh = height.toFloat()
        var dx = 0f
        var dy = 0f
        if (tmpRect.width() <= vw) dx = (vw - tmpRect.width()) / 2f - tmpRect.left
        else if (tmpRect.left > 0) dx = -tmpRect.left
        else if (tmpRect.right < vw) dx = vw - tmpRect.right
        if (tmpRect.height() <= vh) dy = (vh - tmpRect.height()) / 2f - tmpRect.top
        else if (tmpRect.top > 0) dy = -tmpRect.top
        else if (tmpRect.bottom < vh) dy = vh - tmpRect.bottom
        userMatrix.postTranslate(dx, dy)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (drawable == null) return super.onTouchEvent(event)
        scaleDetector.onTouchEvent(event)
        gestureDetector.onTouchEvent(event)
        val zoomed = currentScale > 1.01f || event.pointerCount > 1
        parent?.requestDisallowInterceptTouchEvent(zoomed)
        if (event.actionMasked == MotionEvent.ACTION_UP && !zoomed) performClick()
        return true
    }

    override fun performClick(): Boolean = super.performClick()
}
