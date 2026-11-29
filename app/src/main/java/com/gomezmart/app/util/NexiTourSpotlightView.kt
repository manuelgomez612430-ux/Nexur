package com.gomezmart.app.util

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.interpolator.view.animation.FastOutSlowInInterpolator

/**
 * Capa de oscurecimiento con recorte luminoso (spotlight) animado para tours guiados por Nexi.
 * Incluye:
 * - Recorte hardware-accelerated con Path.FillType.EVEN_ODD.
 * - Doble halo pulsante con modo estándar (morado) y modo énfasis para sistemas (dorado-violeta).
 * - Onda expansiva de aterrizaje ("arrival flare") cuando Nexi llega a un nuevo elemento.
 * - Estela luminosa de partículas suaves que acompaña el vuelo 2D de Nexi por la pantalla.
 */
class NexiTourSpotlightView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class AccentStyle {
        PURPLE,
        GOLD_SYSTEM
    }

    private data class TrailPoint(
        val x: Float,
        val y: Float,
        val createdAtMs: Long,
        val isGold: Boolean
    )

    private val density = resources.displayMetrics.density

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#C80F172A")
        style = Paint.Style.FILL
    }

    private val outerHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#66A855F7")
        style = Paint.Style.STROKE
        strokeWidth = 6f * density
    }

    private val innerRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E0E7FF")
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
    }

    private val flareRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FBBF24")
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
    }

    private val trailGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val trailCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }

    private val scrimPath = Path().apply {
        fillType = Path.FillType.EVEN_ODD
    }

    private val currentRect = RectF()
    private val startRect = RectF()
    private val endRect = RectF()
    private val ringRect = RectF()
    private val flareRect = RectF()

    private var currentCornerRadius = 18f * density
    private var startCornerRadius = 18f * density
    private var endCornerRadius = 18f * density

    private var hasSpotlight = false
    private var spotlightAlpha = 0f
    private var pulsePhase = 0f
    private var arrivalFlareProgress = 1f
    private var accentStyle: AccentStyle = AccentStyle.PURPLE

    private val trailPoints = ArrayDeque<TrailPoint>(18)
    private val trailLifetimeMs = 460L

    private var transitionAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null
    private var flareAnimator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true
    }

    fun setSpotlightTarget(
        targetRect: RectF?,
        cornerRadiusDp: Float = 18f,
        animate: Boolean = true,
        accent: AccentStyle = AccentStyle.PURPLE
    ) {
        transitionAnimator?.cancel()
        accentStyle = accent

        if (targetRect == null || targetRect.isEmpty) {
            if (!hasSpotlight || !animate) {
                hasSpotlight = false
                spotlightAlpha = 0f
                stopPulse()
                invalidate()
                return
            }
            val fromAlpha = spotlightAlpha
            transitionAnimator = ValueAnimator.ofFloat(fromAlpha, 0f).apply {
                duration = 220L
                interpolator = FastOutSlowInInterpolator()
                addUpdateListener { anim ->
                    spotlightAlpha = anim.animatedValue as Float
                    if (spotlightAlpha <= 0.01f) {
                        hasSpotlight = false
                    }
                    invalidate()
                }
                start()
            }
            stopPulse()
            return
        }

        val targetRadiusPx = cornerRadiusDp * density
        val wasActive = hasSpotlight && spotlightAlpha > 0.05f && !currentRect.isEmpty
        hasSpotlight = true
        startPulse()

        if (!animate || !wasActive) {
            currentRect.set(targetRect)
            currentCornerRadius = targetRadiusPx
            if (!animate) {
                spotlightAlpha = 1f
                invalidate()
                return
            }
            spotlightAlpha = 0f
            transitionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 260L
                interpolator = FastOutSlowInInterpolator()
                addUpdateListener { anim ->
                    spotlightAlpha = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
            return
        }

        startRect.set(currentRect)
        endRect.set(targetRect)
        startCornerRadius = currentCornerRadius
        endCornerRadius = targetRadiusPx
        val fromAlpha = spotlightAlpha

        transitionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 360L
            interpolator = FastOutSlowInInterpolator()
            addUpdateListener { anim ->
                val f = anim.animatedValue as Float
                currentRect.set(
                    lerp(startRect.left, endRect.left, f),
                    lerp(startRect.top, endRect.top, f),
                    lerp(startRect.right, endRect.right, f),
                    lerp(startRect.bottom, endRect.bottom, f)
                )
                currentCornerRadius = lerp(startCornerRadius, endCornerRadius, f)
                spotlightAlpha = lerp(fromAlpha, 1f, f)
                invalidate()
            }
            start()
        }
    }

    /**
     * Dispara una onda expansiva luminosa alrededor del objetivo cuando Nexi aterriza.
     */
    fun triggerArrivalFlare() {
        if (!hasSpotlight || currentRect.isEmpty) return
        flareAnimator?.cancel()
        arrivalFlareProgress = 0f
        flareAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 540L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                arrivalFlareProgress = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /**
     * Registra un punto de la estela luminosa mientras Nexi se desplaza en 2D por la pantalla.
     */
    fun addFlightTrailPoint(centerX: Float, centerY: Float, isGoldAccent: Boolean) {
        val now = SystemClock.uptimeMillis()
        while (trailPoints.size >= 16) {
            trailPoints.removeFirst()
        }
        trailPoints.addLast(TrailPoint(centerX, centerY, now, isGoldAccent))
        postInvalidateOnAnimation()
    }

    fun clearFlightTrail() {
        trailPoints.clear()
        invalidate()
    }

    private fun startPulse() {
        if (pulseAnimator?.isRunning == true) return
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1350L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener { anim ->
                pulsePhase = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopPulse() {
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    fun release() {
        transitionAnimator?.cancel()
        transitionAnimator = null
        flareAnimator?.cancel()
        flareAnimator = null
        stopPulse()
        trailPoints.clear()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        release()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        scrimPath.reset()
        scrimPath.addRect(0f, 0f, w, h, Path.Direction.CW)

        val showHole = hasSpotlight && spotlightAlpha > 0.01f && !currentRect.isEmpty
        if (showHole) {
            scrimPath.addRoundRect(
                currentRect,
                currentCornerRadius,
                currentCornerRadius,
                Path.Direction.CCW
            )
        }

        canvas.drawPath(scrimPath, scrimPaint)

        if (showHole) {
            val isGold = accentStyle == AccentStyle.GOLD_SYSTEM
            val expand = (if (isGold) 3.5f + pulsePhase * 6.0f else 2.5f + pulsePhase * 4.5f) * density
            ringRect.set(
                currentRect.left - expand,
                currentRect.top - expand,
                currentRect.right + expand,
                currentRect.bottom + expand
            )
            outerHaloPaint.color = if (isGold) Color.parseColor("#F59E0B") else Color.parseColor("#A855F7")
            outerHaloPaint.alpha = ((if (isGold) 130 else 95) + (1f - pulsePhase) * 95)
                .times(spotlightAlpha)
                .toInt()
                .coerceIn(0, 255)
            outerHaloPaint.strokeWidth = (if (isGold) 5.5f + pulsePhase * 3.5f else 4.5f + pulsePhase * 3f) * density
            canvas.drawRoundRect(
                ringRect,
                currentCornerRadius + expand * 0.65f,
                currentCornerRadius + expand * 0.65f,
                outerHaloPaint
            )

            innerRingPaint.color = if (isGold) Color.parseColor("#FEF3C7") else Color.parseColor("#E0E7FF")
            innerRingPaint.strokeWidth = (if (isGold) 2.8f else 2.2f) * density
            innerRingPaint.alpha = (245 * spotlightAlpha).toInt().coerceIn(0, 255)
            canvas.drawRoundRect(
                currentRect,
                currentCornerRadius,
                currentCornerRadius,
                innerRingPaint
            )

            // Onda expansiva de aterrizaje
            if (arrivalFlareProgress in 0.001f..0.999f) {
                val flareExpand = (4f + arrivalFlareProgress * (if (isGold) 24f else 18f)) * density
                flareRect.set(
                    currentRect.left - flareExpand,
                    currentRect.top - flareExpand,
                    currentRect.right + flareExpand,
                    currentRect.bottom + flareExpand
                )
                flareRingPaint.color = if (isGold) Color.parseColor("#FBBF24") else Color.parseColor("#C084FC")
                flareRingPaint.strokeWidth = ((1f - arrivalFlareProgress) * 4.2f + 1.2f) * density
                flareRingPaint.alpha = ((1f - arrivalFlareProgress) * 225f * spotlightAlpha).toInt().coerceIn(0, 255)
                canvas.drawRoundRect(
                    flareRect,
                    currentCornerRadius + flareExpand * 0.65f,
                    currentCornerRadius + flareExpand * 0.65f,
                    flareRingPaint
                )
            }
        }

        // Estela luminosa de vuelo de Nexi
        if (trailPoints.isNotEmpty()) {
            val now = SystemClock.uptimeMillis()
            while (trailPoints.isNotEmpty() && now - trailPoints.first().createdAtMs > trailLifetimeMs) {
                trailPoints.removeFirst()
            }
            for (pt in trailPoints) {
                val ageFraction = ((now - pt.createdAtMs).toFloat() / trailLifetimeMs.toFloat()).coerceIn(0f, 1f)
                val life = 1f - ageFraction
                val radius = (3.5f + life * 8.5f) * density
                trailGlowPaint.color = if (pt.isGold) Color.parseColor("#FBBF24") else Color.parseColor("#A855F7")
                trailGlowPaint.alpha = (life * life * 135f).toInt().coerceIn(0, 255)
                canvas.drawCircle(pt.x, pt.y, radius, trailGlowPaint)

                trailCorePaint.alpha = (life * life * 170f).toInt().coerceIn(0, 255)
                canvas.drawCircle(pt.x, pt.y, radius * 0.36f, trailCorePaint)
            }
            if (trailPoints.isNotEmpty()) {
                postInvalidateOnAnimation()
            }
        }
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent?): Boolean {
        if (event?.action == MotionEvent.ACTION_UP) {
            performClick()
        }
        // Bloquear toques accidentales hacia el fondo mientras el tour está activo
        return true
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
}
