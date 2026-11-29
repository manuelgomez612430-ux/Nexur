package com.gomezmart.app.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Vista ligera de confeti en Canvas (60/120fps) para celebrar cortesías y hitos VIP/Pro.
 * Sin dependencias externas; se detiene automáticamente al finalizar o al desmontarse.
 */
class ConfettiBurstView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private data class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var sizeW: Float,
        var sizeH: Float,
        var rotation: Float,
        var rotationSpeed: Float,
        val color: Int,
        val isCircle: Boolean,
        val wobblePhase: Float
    )

    private val palette = intArrayOf(
        Color.parseColor("#7C3AED"), // Morado GoMezMart
        Color.parseColor("#F59E0B"), // Dorado VIP
        Color.parseColor("#10B981"), // Esmeralda
        Color.parseColor("#C026D3"), // Magenta
        Color.parseColor("#38BDF8"), // Celeste chispa
        Color.parseColor("#FBBF24")  // Ámbar brillante
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val particles = mutableListOf<Particle>()
    private var isAnimating = false
    private var startTimeMs = 0L
    private var lastFrameMs = 0L
    private val durationMs = 2800L
    private var pendingBurst = false

    fun startBurst(count: Int = 58) {
        if (width <= 0 || height <= 0) {
            pendingBurst = true
            post { if (isAttachedToWindow) startBurst(count) }
            return
        }
        pendingBurst = false
        val density = resources.displayMetrics.density
        val originX = width * 0.5f
        val originY = height * 0.24f

        particles.clear()
        repeat(count) { i ->
            val angle = Random.nextDouble(-Math.PI * 0.92, -Math.PI * 0.08)
            val speed = (220f + Random.nextFloat() * 340f) * density
            val spreadX = (Random.nextFloat() - 0.5f) * 32f * density
            particles.add(
                Particle(
                    x = originX + spreadX,
                    y = originY + (Random.nextFloat() - 0.5f) * 14f * density,
                    vx = (cos(angle) * speed).toFloat(),
                    vy = (sin(angle) * speed).toFloat() - 60f * density,
                    sizeW = (5.5f + Random.nextFloat() * 5.5f) * density,
                    sizeH = (3.5f + Random.nextFloat() * 4.5f) * density,
                    rotation = Random.nextFloat() * 360f,
                    rotationSpeed = (Random.nextFloat() - 0.5f) * 420f,
                    color = palette[i % palette.size],
                    isCircle = (i % 4 == 0),
                    wobblePhase = Random.nextFloat() * 6.28f
                )
            )
        }

        startTimeMs = SystemClock.uptimeMillis()
        lastFrameMs = startTimeMs
        isAnimating = true
        visibility = VISIBLE
        postInvalidateOnAnimation()
    }

    fun stop() {
        isAnimating = false
        pendingBurst = false
        particles.clear()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (pendingBurst && w > 0 && h > 0) {
            startBurst()
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!isAnimating || particles.isEmpty()) return

        val now = SystemClock.uptimeMillis()
        val elapsed = now - startTimeMs
        if (elapsed >= durationMs) {
            stop()
            return
        }

        val dt = ((now - lastFrameMs).coerceIn(1L, 48L)) / 1000f
        lastFrameMs = now
        val density = resources.displayMetrics.density
        val gravity = 580f * density
        val progress = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
        val alphaFactor = if (progress > 0.65f) {
            (1f - (progress - 0.65f) / 0.35f).coerceIn(0f, 1f)
        } else {
            1f
        }

        val tSec = elapsed / 1000f
        for (p in particles) {
            p.vy += gravity * dt
            p.vx *= (1f - 0.85f * dt).coerceAtLeast(0.85f)
            val flutter = sin(tSec * 7.5f + p.wobblePhase) * 28f * density * dt
            p.x += p.vx * dt + flutter
            p.y += p.vy * dt
            p.rotation += p.rotationSpeed * dt

            paint.color = p.color
            paint.alpha = (255 * alphaFactor).toInt()

            canvas.save()
            canvas.translate(p.x, p.y)
            canvas.rotate(p.rotation)
            if (p.isCircle) {
                canvas.drawCircle(0f, 0f, p.sizeW * 0.45f, paint)
            } else {
                val halfW = p.sizeW * 0.5f
                val halfH = p.sizeH * 0.5f
                canvas.drawRoundRect(-halfW, -halfH, halfW, halfH, 2f * density, 2f * density, paint)
            }
            canvas.restore()
        }

        postInvalidateOnAnimation()
    }
}
