package com.gomezmart.app.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ComposeShader
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

/**
 * Rueda de colores fluida (Círculo Cromático HSV + Barra de Brillo/Oscuridad)
 * con punto deslizable en tiempo real.
 */
class ColorWheelPickerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var hue = 265f         // 0..360
    private var saturation = 0.85f // 0..1
    private var value = 0.90f      // 0..1 (Brillo / Oscuridad)

    private var wheelBitmap: Bitmap? = null
    private var wheelRadius = 0f
    private var wheelCenterX = 0f
    private var wheelCenterY = 0f

    private val barRect = RectF()
    private var barHeight = 0f
    private var barTopMargin = 0f

    private var activeDragTarget = DRAG_NONE

    var onColorChanged: ((Int, Boolean) -> Unit)? = null

    private val wheelPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#E2E8F0")
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val thumbOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
        setShadowLayer(8f, 0f, 3f, Color.parseColor("#66000000"))
    }
    private val thumbInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val thumbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#1E293B")
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
        val density = resources.displayMetrics.density
        barHeight = 18f * density
        barTopMargin = 18f * density
        borderPaint.strokeWidth = 1.5f * density
        thumbStrokePaint.strokeWidth = 1.5f * density
    }

    fun getSelectedColor(): Int {
        return Color.HSVToColor(floatArrayOf(hue, saturation, value))
    }

    fun setSelectedColor(color: Int, notify: Boolean = false) {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hue = hsv[0]
        saturation = hsv[1]
        value = hsv[2]
        invalidate()
        if (notify) {
            onColorChanged?.invoke(getSelectedColor(), false)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        val desiredWheelDiameter = (190 * density).toInt()
        val desiredHeight = (desiredWheelDiameter + barTopMargin + barHeight + 24 * density).toInt()

        val width = resolveSize((240 * density).toInt(), widthMeasureSpec)
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val density = resources.displayMetrics.density
        val pad = 12f * density
        val availableHeightForWheel = (h - barTopMargin - barHeight - pad * 2).coerceAtLeast(60f)
        val diameter = min(w - pad * 2, availableHeightForWheel)
        wheelRadius = (diameter / 2f).coerceAtLeast(30f)
        wheelCenterX = w / 2f
        wheelCenterY = pad + wheelRadius

        val barWidth = (wheelRadius * 2f).coerceAtMost(w - pad * 2)
        val barLeft = wheelCenterX - barWidth / 2f
        val barTop = wheelCenterY + wheelRadius + barTopMargin
        barRect.set(barLeft, barTop, barLeft + barWidth, barTop + barHeight)

        rebuildWheelBitmap(diameter.toInt().coerceAtLeast(60))
    }

    private fun rebuildWheelBitmap(diameter: Int) {
        wheelBitmap?.recycle()
        val bmp = Bitmap.createBitmap(diameter, diameter, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val r = diameter / 2f

        val sweepColors = intArrayOf(
            Color.RED,
            Color.YELLOW,
            Color.GREEN,
            Color.CYAN,
            Color.BLUE,
            Color.MAGENTA,
            Color.RED
        )
        val sweepShader = SweepGradient(r, r, sweepColors, null)
        val radialShader = RadialGradient(
            r, r, r,
            Color.WHITE, 0x00FFFFFF,
            Shader.TileMode.CLAMP
        )
        val composeShader = ComposeShader(sweepShader, radialShader, PorterDuff.Mode.SRC_OVER)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = composeShader
        }
        c.drawCircle(r, r, r, p)
        wheelBitmap = bmp
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val density = resources.displayMetrics.density

        // 1. Dibujar el círculo cromático
        wheelBitmap?.let { bmp ->
            canvas.drawBitmap(bmp, wheelCenterX - wheelRadius, wheelCenterY - wheelRadius, wheelPaint)
        }
        // Si el brillo (value) es menor que 1, superponer un velo oscuro proporcional sobre la rueda
        if (value < 0.99f) {
            val darknessAlpha = ((1f - value) * 200).toInt().coerceIn(0, 220)
            wheelPaint.color = Color.argb(darknessAlpha, 0, 0, 0)
            canvas.drawCircle(wheelCenterX, wheelCenterY, wheelRadius, wheelPaint)
            wheelPaint.color = Color.WHITE
        }
        canvas.drawCircle(wheelCenterX, wheelCenterY, wheelRadius, borderPaint)

        // 2. Calcular posición del punto (thumb) sobre el círculo cromático
        // SweepGradient empieza en 0 grados a la derecha y gira en sentido horario
        val angleRad = Math.toRadians(hue.toDouble())
        val dist = saturation * wheelRadius
        val thumbX = (wheelCenterX + dist * cos(angleRad)).toFloat()
        val thumbY = (wheelCenterY + dist * sin(angleRad)).toFloat()

        val currentColor = getSelectedColor()
        val thumbRadius = 11f * density
        canvas.drawCircle(thumbX, thumbY, thumbRadius, thumbOuterPaint)
        thumbInnerPaint.color = currentColor
        canvas.drawCircle(thumbX, thumbY, thumbRadius - 3f * density, thumbInnerPaint)
        canvas.drawCircle(thumbX, thumbY, thumbRadius, thumbStrokePaint)

        // 3. Dibujar barra inferior de Brillo / Oscuridad (Blanco/Color Puro -> Negro)
        val pureColor = Color.HSVToColor(floatArrayOf(hue, saturation, 1f))
        barPaint.shader = LinearGradient(
            barRect.left, barRect.top, barRect.right, barRect.top,
            pureColor, Color.BLACK,
            Shader.TileMode.CLAMP
        )
        val barCorner = barHeight / 2f
        canvas.drawRoundRect(barRect, barCorner, barCorner, barPaint)
        canvas.drawRoundRect(barRect, barCorner, barCorner, borderPaint)

        // 4. Punto deslizable en la barra de Brillo/Oscuridad
        val valueProgress = 1f - value // 0 a la izquierda (brillo 100%), 1 a la derecha (negro)
        val barThumbX = barRect.left + valueProgress * barRect.width()
        val barThumbY = barRect.centerY()
        val barThumbRadius = 10f * density
        canvas.drawCircle(barThumbX, barThumbY, barThumbRadius, thumbOuterPaint)
        thumbInnerPaint.color = currentColor
        canvas.drawCircle(barThumbX, barThumbY, barThumbRadius - 2.5f * density, thumbInnerPaint)
        canvas.drawCircle(barThumbX, barThumbY, barThumbRadius, thumbStrokePaint)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val x = event.x
        val y = event.y
        val density = resources.displayMetrics.density

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val distToWheel = hypot((x - wheelCenterX).toDouble(), (y - wheelCenterY).toDouble()).toFloat()
                val barTouchSlop = 14f * density
                if (distToWheel <= wheelRadius + 16f * density) {
                    activeDragTarget = DRAG_WHEEL
                    parent?.requestDisallowInterceptTouchEvent(true)
                    updateWheelFromTouch(x, y)
                    return true
                } else if (x in (barRect.left - barTouchSlop)..(barRect.right + barTouchSlop) &&
                    y in (barRect.top - barTouchSlop)..(barRect.bottom + barTouchSlop)
                ) {
                    activeDragTarget = DRAG_BAR
                    parent?.requestDisallowInterceptTouchEvent(true)
                    updateBarFromTouch(x)
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeDragTarget == DRAG_WHEEL) {
                    updateWheelFromTouch(x, y)
                    return true
                } else if (activeDragTarget == DRAG_BAR) {
                    updateBarFromTouch(x)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activeDragTarget != DRAG_NONE) {
                    activeDragTarget = DRAG_NONE
                    parent?.requestDisallowInterceptTouchEvent(false)
                    performClick()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateWheelFromTouch(x: Float, y: Float) {
        val dx = x - wheelCenterX
        val dy = y - wheelCenterY
        val dist = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        saturation = (dist / wheelRadius).coerceIn(0f, 1f)

        var deg = Math.toDegrees(atan2(dy.toDouble(), dx.toDouble())).toFloat()
        if (deg < 0f) deg += 360f
        hue = deg.coerceIn(0f, 360f)

        invalidate()
        onColorChanged?.invoke(getSelectedColor(), true)
    }

    private fun updateBarFromTouch(x: Float) {
        val progress = ((x - barRect.left) / barRect.width()).coerceIn(0f, 1f)
        value = (1f - progress).coerceIn(0.05f, 1f)
        invalidate()
        onColorChanged?.invoke(getSelectedColor(), true)
    }

    companion object {
        private const val DRAG_NONE = 0
        private const val DRAG_WHEEL = 1
        private const val DRAG_BAR = 2
    }
}
