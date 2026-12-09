package com.gomezmart.app.util

import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.LinearInterpolator
import com.gomezmart.app.R
import com.gomezmart.app.util.AvatarFrameCatalog.AvatarFrameSpec
import com.gomezmart.app.util.AvatarFrameCatalog.FrameAnimationStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Drawable animado de alta calidad para marcos circulares de logo de negocio.
 *
 * Se dibuja sobre el `outerRingView` que rodea al `MaterialCardView` del logo:
 * - Para los 10 colores sólidos de Plan Profesional: disco sólido con sutil profundidad especular.
 * - Para los 20 marcos de Plan Empresarial: cada uno posee su propio motor visual y animación
 *   (barridos líquidos, dobles arcos láser, destellos diamante, burbujas, descargas eléctricas,
 *   bisel de cronógrafo, satélites orbitales, pétalos, supernova, etc.).
 */
class AvatarFrameDrawable(
    val spec: AvatarFrameSpec
) : Drawable(), Animatable {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val accentPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sparklePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val shaderMatrix = Matrix()
    private val arcRect = RectF()
    private val reusablePath = Path()

    private var cachedSweepShader: SweepGradient? = null
    private var cachedLinearShader: LinearGradient? = null
    private var cachedWidth: Int = -1
    private var cachedHeight: Int = -1

    private var progress: Float = 0f
    private var animator: ValueAnimator? = null
    private var running: Boolean = false

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        rebuildShadersIfNeeded(bounds.width(), bounds.height())
    }

    private fun rebuildShadersIfNeeded(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        if (w == cachedWidth && h == cachedHeight && cachedSweepShader != null) return
        cachedWidth = w
        cachedHeight = h
        val cx = w * 0.5f
        val cy = h * 0.5f
        val colors = if (spec.palette.size >= 2) spec.palette else intArrayOf(spec.primaryColor, spec.primaryColor)
        cachedSweepShader = SweepGradient(cx, cy, colors, null)
        cachedLinearShader = LinearGradient(
            0f, 0f, w.toFloat(), h.toFloat(),
            colors, null, Shader.TileMode.CLAMP
        )
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width()
        val h = b.height()
        if (w <= 0 || h <= 0) return
        rebuildShadersIfNeeded(w, h)

        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val radius = min(w, h) * 0.5f
        // Banda visible alrededor del logo (típicamente ~7% a 11% del diámetro total)
        val bandThickness = max(radius * 0.145f, 3f)
        val ringMidRadius = radius - bandThickness * 0.52f
        val angleDeg = progress * 360f
        val radPhase = (progress * 2.0 * PI).toFloat()

        when (spec.animationStyle) {
            FrameAnimationStyle.SOLID -> drawSolidFrame(canvas, cx, cy, radius, bandThickness)
            FrameAnimationStyle.STATIC_GRADIENT -> drawStaticGradientFrame(canvas, cx, cy, radius, bandThickness)
            FrameAnimationStyle.IMPERIAL_GOLD_GLINT -> drawImperialGold(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.AURORA_BOREALIS -> drawAuroraBorealis(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.CYBER_NEON_DUAL -> drawCyberNeonDual(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg)
            FrameAnimationStyle.SOLAR_FLARE -> drawSolarFlare(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.GALAXY_NEBULA -> drawGalaxyNebula(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.DIAMOND_PRISM -> drawDiamondPrism(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.EMERALD_MATRIX_COMET -> drawEmeraldMatrixComet(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg)
            FrameAnimationStyle.ROYAL_VELVET_CROWN -> drawRoyalVelvetCrown(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.HOLOGRAPHIC_FOIL -> drawHolographicFoil(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.ELECTRIC_STORM -> drawElectricStorm(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.ROSE_CHAMPAGNE_BUBBLES -> drawRoseChampagne(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.OBSIDIAN_GOLD_BEZEL -> drawObsidianGoldBezel(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg)
            FrameAnimationStyle.OCEAN_TIDE_WAVE -> drawOceanTide(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.PHOENIX_EMBERS -> drawPhoenixEmbers(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.QUANTUM_ORBIT -> drawQuantumOrbit(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.SUNSET_MIAMI_PULSE -> drawSunsetMiami(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.TITANIUM_CHRONOGRAPH -> drawTitaniumChronograph(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg)
            FrameAnimationStyle.JADE_DRAGON_YINYANG -> drawJadeDragon(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.SAKURA_BREEZE -> drawSakuraBreeze(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
            FrameAnimationStyle.SUPERNOVA_ELITE -> drawSupernovaElite(canvas, cx, cy, radius, ringMidRadius, bandThickness, angleDeg, radPhase)
        }
    }

    // -------------------------------------------------------------------------
    // Plan Profesional: 10 colores sólidos elegantes
    // -------------------------------------------------------------------------
    private fun drawSolidFrame(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        bandThickness: Float
    ) {
        fillPaint.shader = null
        fillPaint.color = spec.primaryColor
        canvas.drawCircle(cx, cy, radius, fillPaint)

        // Sutil bisel de luz superior para acabado limpio y profesional
        strokePaint.shader = null
        strokePaint.color = Color.argb(48, 255, 255, 255)
        strokePaint.strokeWidth = max(bandThickness * 0.16f, 1f)
        canvas.drawCircle(cx, cy, radius - strokePaint.strokeWidth * 0.7f, strokePaint)
    }

    // -------------------------------------------------------------------------
    // Plan Empresarial: 10 degradados estáticos de alto contraste
    // -------------------------------------------------------------------------
    private fun drawStaticGradientFrame(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        bandThickness: Float
    ) {
        fillPaint.shader = cachedLinearShader
        if (cachedLinearShader == null) {
            fillPaint.color = spec.primaryColor
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)

        // Sutil filo especular exterior para acabado elegante
        strokePaint.shader = null
        strokePaint.color = Color.argb(65, 255, 255, 255)
        strokePaint.strokeWidth = max(bandThickness * 0.16f, 1f)
        canvas.drawCircle(cx, cy, radius - strokePaint.strokeWidth * 0.7f, strokePaint)
    }

    // -------------------------------------------------------------------------
    // Plan Empresarial: 20 estilos animados completamente diferentes
    // -------------------------------------------------------------------------

    /** 1. Oro Imperial: barrido dorado líquido + destellos de diamante de 4 puntas */
    private fun drawImperialGold(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg)
        // Borde dorado especular fino
        strokePaint.shader = null
        strokePaint.color = Color.argb(170, 255, 251, 235)
        strokePaint.strokeWidth = max(band * 0.14f, 1f)
        canvas.drawCircle(cx, cy, radius - strokePaint.strokeWidth, strokePaint)

        // 3 estrellas diamante que centellean suavemente
        for (i in 0 until 3) {
            val a = Math.toRadians((angleDeg + i * 120f).toDouble())
            val twinkle = 0.45f + 0.55f * abs(sin(phase * 2f + i * 1.9f))
            val sx = cx + (ringMid * cos(a)).toFloat()
            val sy = cy + (ringMid * sin(a)).toFloat()
            drawFourPointStar(canvas, sx, sy, band * 0.56f * twinkle, Color.argb((245 * twinkle).toInt(), 255, 255, 240))
        }
    }

    /** 2. Aurora Boreal: gradiente polar que respira con doble velo luminoso */
    private fun drawAuroraBorealis(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg)
        // Segundo velo desplazado en dirección opuesta para efecto cortina aurora
        val wave = 0.5f + 0.5f * sin(phase * 2f)
        arcRect.set(cx - ringMid, cy - ringMid, cx + ringMid, cy + ringMid)
        strokePaint.shader = null
        strokePaint.strokeWidth = band * 0.46f
        strokePaint.color = Color.argb((120 + 95 * wave).toInt(), 110, 231, 183)
        canvas.drawArc(arcRect, -angleDeg * 1.2f, 110f + 35f * wave, false, strokePaint)

        strokePaint.color = Color.argb((100 + 80 * (1f - wave)).toInt(), 167, 139, 250)
        canvas.drawArc(arcRect, -angleDeg * 1.2f + 180f, 95f, false, strokePaint)
    }

    /** 3. Ciber Neón: base oscura + dos arcos láser cian y magenta contrarrotatorios */
    private fun drawCyberNeonDual(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float
    ) {
        fillPaint.shader = null
        fillPaint.color = Color.parseColor("#0B1120")
        canvas.drawCircle(cx, cy, radius, fillPaint)

        arcRect.set(cx - ringMid, cy - ringMid, cx + ringMid, cy + ringMid)
        strokePaint.shader = null
        // Arco Cian (horario)
        strokePaint.strokeWidth = band * 0.65f
        strokePaint.color = Color.argb(95, 0, 245, 255)
        canvas.drawArc(arcRect, angleDeg, 125f, false, strokePaint)
        strokePaint.strokeWidth = band * 0.34f
        strokePaint.color = Color.parseColor("#00F5FF")
        canvas.drawArc(arcRect, angleDeg + 8f, 110f, false, strokePaint)

        // Arco Magenta (antihorario)
        strokePaint.strokeWidth = band * 0.65f
        strokePaint.color = Color.argb(95, 255, 30, 142)
        canvas.drawArc(arcRect, -angleDeg * 1.5f + 180f, 115f, false, strokePaint)
        strokePaint.strokeWidth = band * 0.34f
        strokePaint.color = Color.parseColor("#FF1E8E")
        canvas.drawArc(arcRect, -angleDeg * 1.5f + 188f, 100f, false, strokePaint)

        // Puntas incandescentes blancas
        drawOrbDot(canvas, cx, cy, ringMid, angleDeg + 118f, band * 0.28f, Color.WHITE)
        drawOrbDot(canvas, cx, cy, ringMid, -angleDeg * 1.5f + 288f, band * 0.28f, Color.WHITE)
    }

    /** 4. Llamarada Solar: núcleo de fuego pulsante + 4 prominencias solares en órbita */
    private fun drawSolarFlare(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg * 1.2f)
        val pulse = 0.5f + 0.5f * sin(phase * 3f)
        arcRect.set(cx - ringMid, cy - ringMid, cx + ringMid, cy + ringMid)
        strokePaint.shader = null
        strokePaint.strokeWidth = band * (0.25f + 0.22f * pulse)
        strokePaint.color = Color.argb((120 + 110 * pulse).toInt(), 254, 240, 138)
        for (i in 0 until 4) {
            canvas.drawArc(arcRect, angleDeg * 1.6f + i * 90f, 34f, false, strokePaint)
        }
    }

    /** 5. Nebulosa Galáctica: barrido cósmico lento + constelación de 7 estrellas parpadeantes */
    private fun drawGalaxyNebula(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg)
        for (i in 0 until 7) {
            val baseAngle = i * 51.4f + angleDeg * 0.35f
            val twinkle = 0.25f + 0.75f * abs(sin(phase * 2f + i * 1.13f))
            val rOffset = ringMid + band * (if (i % 2 == 0) 0.16f else -0.16f)
            val rad = Math.toRadians(baseAngle.toDouble())
            val sx = cx + (rOffset * cos(rad)).toFloat()
            val sy = cy + (rOffset * sin(rad)).toFloat()
            val starColor = if (i % 3 == 0) Color.parseColor("#E0F2FE") else Color.WHITE
            if (i % 2 == 0) {
                drawFourPointStar(canvas, sx, sy, band * 0.42f * twinkle, applyAlpha(starColor, twinkle))
            } else {
                accentPaint.color = applyAlpha(starColor, twinkle)
                canvas.drawCircle(sx, sy, max(band * 0.16f * twinkle, 1.2f), accentPaint)
            }
        }
    }

    /** 6. Prisma Diamante: base platino + facetas de luz blanca y destellos prismáticos */
    private fun drawDiamondPrism(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg)
        arcRect.set(cx - ringMid, cy - ringMid, cx + ringMid, cy + ringMid)
        strokePaint.shader = null
        strokePaint.strokeWidth = band * 0.32f
        val prismColors = intArrayOf(
            Color.argb(210, 255, 255, 255),
            Color.argb(190, 125, 211, 252),
            Color.argb(190, 244, 114, 182),
            Color.argb(190, 253, 224, 71)
        )
        for (i in prismColors.indices) {
            strokePaint.color = prismColors[i]
            canvas.drawArc(arcRect, -angleDeg * 1.4f + i * 90f, 22f, false, strokePaint)
        }
        val glint = 0.4f + 0.6f * abs(sin(phase * 3f))
        drawOrbStar(canvas, cx, cy, ringMid, angleDeg + 45f, band * 0.62f * glint, Color.WHITE)
        drawOrbStar(canvas, cx, cy, ringMid, angleDeg + 225f, band * 0.52f * (1.2f - glint * 0.6f), Color.parseColor("#E0F2FE"))
    }

    /** 7. Pulso Esmeralda: base jade profunda + 2 cometas verdes con estela degradada */
    private fun drawEmeraldMatrixComet(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float
    ) {
        fillPaint.shader = null
        fillPaint.color = Color.parseColor("#022C22")
        canvas.drawCircle(cx, cy, radius, fillPaint)

        // Sub-aro sutil esmeralda
        strokePaint.shader = null
        strokePaint.strokeWidth = max(band * 0.16f, 1f)
        strokePaint.color = Color.argb(100, 16, 185, 129)
        canvas.drawCircle(cx, cy, ringMid, strokePaint)

        arcRect.set(cx - ringMid, cy - ringMid, cx + ringMid, cy + ringMid)
        // Dos cometas opuestos con 6 segmentos de estela decreciente
        for (comet in 0 until 2) {
            val headAngle = angleDeg * 2f + comet * 180f
            for (seg in 0 until 6) {
                val frac = 1f - seg / 6f
                strokePaint.strokeWidth = band * (0.18f + 0.34f * frac)
                strokePaint.color = Color.argb((240 * frac).toInt(), 52, 211, 153)
                canvas.drawArc(arcRect, headAngle - seg * 16f, 16f, false, strokePaint)
            }
            drawOrbDot(canvas, cx, cy, ringMid, headAngle + 14f, band * 0.28f, Color.parseColor("#ECFDF5"))
        }
    }

    /** 8. Terciopelo Real: borgoña-violeta + 12 marcas reales doradas girando con elegancia */
    private fun drawRoyalVelvetCrown(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg * 0.5f)
        // Doble línea dorada de gala
        strokePaint.shader = null
        strokePaint.strokeWidth = max(band * 0.12f, 1f)
        strokePaint.color = Color.argb(215, 253, 224, 71)
        canvas.drawCircle(cx, cy, radius - band * 0.14f, strokePaint)

        // 12 gemas/puntos reales dorados que respiran alternadamente
        for (i in 0 until 12) {
            val a = angleDeg * 0.5f + i * 30f
            val glow = 0.55f + 0.45f * sin(phase * 2f + i * 0.8f)
            val dotRadius = band * (if (i % 3 == 0) 0.24f else 0.14f) * (0.85f + 0.25f * glow)
            val color = if (i % 3 == 0) Color.parseColor("#FEF08A") else Color.parseColor("#F59E0B")
            drawOrbDot(canvas, cx, cy, ringMid, a, dotRadius, applyAlpha(color, 0.7f + 0.3f * glow))
        }
    }

    /** 9. Holográfico 3D: lámina pastel iridiscente + haz de reflejo diagonal que barre el aro */
    private fun drawHolographicFoil(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg)
        // Haz brillante deslizante
        val shimmerOffset = ((progress * 2f) % 1f) * 2f - 1f // -1..1
        canvas.save()
        reusablePath.reset()
        reusablePath.addCircle(cx, cy, radius, Path.Direction.CW)
        canvas.clipPath(reusablePath)

        val sweepPos = cx + shimmerOffset * radius * 1.6f
        strokePaint.shader = null
        strokePaint.color = Color.argb(145, 255, 255, 255)
        strokePaint.strokeWidth = radius * 0.26f
        canvas.drawLine(sweepPos - radius, cy - radius, sweepPos + radius * 0.5f, cy + radius, strokePaint)
        canvas.restore()

        // Destello sutil en borde
        val pulse = 0.5f + 0.5f * sin(phase * 2f)
        drawOrbStar(canvas, cx, cy, ringMid, -angleDeg + 30f, band * 0.46f * pulse, Color.WHITE)
    }

    /** 10. Tormenta Eléctrica: azul cobalto + arcos eléctricos quebrados que chisporrotean */
    private fun drawElectricStorm(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg)
        strokePaint.shader = null
        strokePaint.strokeWidth = max(band * 0.20f, 1.4f)
        strokePaint.color = Color.parseColor("#E0F2FE")

        // 3 arcos zig-zag eléctricos alrededor de la circunferencia
        val stepCount = 7
        for (bolt in 0 until 3) {
            val startDeg = angleDeg * 2f + bolt * 120f
            reusablePath.reset()
            for (s in 0..stepCount) {
                val frac = s.toFloat() / stepCount
                val deg = startDeg + frac * 46f
                val jitter = if (s == 0 || s == stepCount) 0f
                else sin(phase * 9f + bolt * 3.1f + s * 2.7f) * band * 0.34f
                val r = ringMid + jitter
                val rad = Math.toRadians(deg.toDouble())
                val px = cx + (r * cos(rad)).toFloat()
                val py = cy + (r * sin(rad)).toFloat()
                if (s == 0) reusablePath.moveTo(px, py) else reusablePath.lineTo(px, py)
            }
            canvas.drawPath(reusablePath, strokePaint)
        }
    }

    /** 11. Champán Rosa: oro rosado suave + burbujas perladas efervescentes */
    private fun drawRoseChampagne(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg * 0.75f)
        // 8 burbujas nacaradas que flotan y cambian de radio suavemente
        for (i in 0 until 8) {
            val localP = (progress + i / 8f) % 1f
            val a = i * 45f + sin(phase + i) * 14f - angleDeg * 0.35f
            val r = ringMid + (localP - 0.5f) * band * 0.55f
            val alpha = sin(localP * PI).toFloat().coerceIn(0f, 1f)
            val rad = Math.toRadians(a.toDouble())
            val bx = cx + (r * cos(rad)).toFloat()
            val by = cy + (r * sin(rad)).toFloat()
            accentPaint.color = Color.argb((230 * alpha).toInt(), 255, 241, 242)
            canvas.drawCircle(bx, by, max(band * (0.14f + 0.16f * alpha), 1.3f), accentPaint)
        }
    }

    /** 12. Obsidiana y Oro: negro mate elegante + doble bisel dorado mecanizado */
    private fun drawObsidianGoldBezel(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float
    ) {
        fillPaint.shader = null
        fillPaint.color = Color.parseColor("#0B0F19")
        canvas.drawCircle(cx, cy, radius, fillPaint)

        // Filo exterior dorado ultra fino
        strokePaint.shader = null
        strokePaint.strokeWidth = max(band * 0.12f, 1f)
        strokePaint.color = Color.argb(130, 217, 119, 6)
        canvas.drawCircle(cx, cy, radius - strokePaint.strokeWidth, strokePaint)

        // Dos arcos 24K opuestos con brillo central
        arcRect.set(cx - ringMid, cy - ringMid, cx + ringMid, cy + ringMid)
        for (i in 0 until 2) {
            val base = angleDeg + i * 180f
            strokePaint.strokeWidth = band * 0.44f
            strokePaint.color = Color.parseColor("#D97706")
            canvas.drawArc(arcRect, base, 96f, false, strokePaint)
            strokePaint.strokeWidth = band * 0.24f
            strokePaint.color = Color.parseColor("#FEF08A")
            canvas.drawArc(arcRect, base + 18f, 60f, false, strokePaint)
        }
    }

    /** 13. Marea Oceánica: flujo zafiro-turquesa con olas de espuma oscilantes */
    private fun drawOceanTide(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg)
        // Onda sinusoidal de espuma alrededor del anillo
        strokePaint.shader = null
        strokePaint.strokeWidth = max(band * 0.22f, 1.3f)
        strokePaint.color = Color.argb(185, 224, 242, 254)
        reusablePath.reset()
        val steps = 48
        for (i in 0..steps) {
            val theta = (i.toFloat() / steps) * (2.0 * PI)
            val waveR = ringMid + sin(theta * 5.0 + phase * 2.0).toFloat() * band * 0.24f
            val px = cx + (waveR * cos(theta)).toFloat()
            val py = cy + (waveR * sin(theta)).toFloat()
            if (i == 0) reusablePath.moveTo(px, py) else reusablePath.lineTo(px, py)
        }
        reusablePath.close()
        canvas.drawPath(reusablePath, strokePaint)
    }

    /** 14. Fénix Carmesí: latido ardiente rojo-oro + chispas ascendentes */
    private fun drawPhoenixEmbers(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, -angleDeg)
        val beat = (sin(phase * 2f) * 0.5f + 0.5f)
        strokePaint.shader = null
        strokePaint.strokeWidth = band * (0.20f + 0.26f * beat)
        strokePaint.color = Color.argb((120 + 120 * beat).toInt(), 251, 146, 60)
        canvas.drawCircle(cx, cy, ringMid, strokePaint)

        for (i in 0 until 6) {
            val p = (progress * 1.5f + i / 6f) % 1f
            val a = angleDeg + i * 60f
            val emberAlpha = sin(p * PI).toFloat().coerceIn(0f, 1f)
            drawOrbDot(
                canvas, cx, cy,
                ringMid + (p - 0.5f) * band * 0.5f,
                a,
                max(band * 0.20f * emberAlpha, 1.3f),
                Color.argb((255 * emberAlpha).toInt(), 254, 240, 138)
            )
        }
    }

    /** 15. Órbita Cuántica: halo violeta-azul + 3 satélites orbitales con estela */
    private fun drawQuantumOrbit(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        fillPaint.shader = null
        fillPaint.color = Color.parseColor("#1E1B4B")
        canvas.drawCircle(cx, cy, radius, fillPaint)

        // Doble pista orbital concéntrica
        strokePaint.shader = null
        strokePaint.strokeWidth = max(band * 0.14f, 1f)
        strokePaint.color = Color.argb(150, 139, 92, 246)
        canvas.drawCircle(cx, cy, ringMid + band * 0.20f, strokePaint)
        strokePaint.color = Color.argb(150, 6, 182, 212)
        canvas.drawCircle(cx, cy, ringMid - band * 0.18f, strokePaint)

        // 3 satélites con velocidades y colores distintos
        val sat1Angle = angleDeg
        val sat2Angle = -angleDeg * 1.5f + 120f
        val sat3Angle = angleDeg * 2f + 240f
        val glow = 0.8f + 0.2f * sin(phase * 4f)

        drawOrbDot(canvas, cx, cy, ringMid + band * 0.20f, sat1Angle, band * 0.30f * glow, Color.parseColor("#38BDF8"))
        drawOrbDot(canvas, cx, cy, ringMid - band * 0.18f, sat2Angle, band * 0.28f * glow, Color.parseColor("#C084FC"))
        drawOrbDot(canvas, cx, cy, ringMid, sat3Angle, band * 0.26f * glow, Color.WHITE)
    }

    /** 16. Atardecer Miami: degradado cálido synthwave + 16 pulsos rítmicos luminosos */
    private fun drawSunsetMiami(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg)
        strokePaint.shader = null
        strokePaint.strokeWidth = max(band * 0.16f, 1.2f)
        for (i in 0 until 16) {
            val a = Math.toRadians((i * 22.5f).toDouble())
            val wave = 0.3f + 0.7f * abs(sin(phase * 2f - i * 0.45f))
            val inner = ringMid - band * 0.24f * wave
            val outer = ringMid + band * 0.26f * wave
            strokePaint.color = Color.argb((215 * wave).toInt(), 255, 255, 255)
            canvas.drawLine(
                cx + (inner * cos(a)).toFloat(),
                cy + (inner * sin(a)).toFloat(),
                cx + (outer * cos(a)).toFloat(),
                cy + (outer * sin(a)).toFloat(),
                strokePaint
            )
        }
    }

    /** 17. Cronógrafo Titanio: bisel cepillado de reloj de lujo + 24 índices + aguja zafiro */
    private fun drawTitaniumChronograph(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg * 0.25f)
        strokePaint.shader = null
        // 24 marcas grabadas de relojería
        for (i in 0 until 24) {
            val isMajor = i % 6 == 0
            val a = Math.toRadians((i * 15f).toDouble())
            val halfLen = band * (if (isMajor) 0.32f else 0.17f)
            strokePaint.strokeWidth = max(band * (if (isMajor) 0.18f else 0.10f), 1f)
            strokePaint.color = if (isMajor) Color.WHITE else Color.argb(175, 226, 232, 240)
            canvas.drawLine(
                cx + ((ringMid - halfLen) * cos(a)).toFloat(),
                cy + ((ringMid - halfLen) * sin(a)).toFloat(),
                cx + ((ringMid + halfLen) * cos(a)).toFloat(),
                cy + ((ringMid + halfLen) * sin(a)).toFloat(),
                strokePaint
            )
        }
        // Marcador zafiro que recorre el bisel
        arcRect.set(cx - ringMid, cy - ringMid, cx + ringMid, cy + ringMid)
        strokePaint.strokeWidth = band * 0.38f
        strokePaint.color = Color.parseColor("#38BDF8")
        canvas.drawArc(arcRect, angleDeg - 90f, 34f, false, strokePaint)
        drawOrbDot(canvas, cx, cy, ringMid, angleDeg - 56f, band * 0.24f, Color.WHITE)
    }

    /** 18. Jade Imperial: dualidad fluida jade profundo y oro antiguo */
    private fun drawJadeDragon(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg)
        val breath = 0.55f + 0.45f * sin(phase * 2f)
        arcRect.set(cx - ringMid, cy - ringMid, cx + ringMid, cy + ringMid)
        strokePaint.shader = null
        strokePaint.strokeWidth = band * 0.32f
        strokePaint.color = Color.argb((195 * breath).toInt(), 253, 230, 138)
        canvas.drawArc(arcRect, angleDeg, 78f, false, strokePaint)
        strokePaint.color = Color.argb((195 * breath).toInt(), 52, 211, 153)
        canvas.drawArc(arcRect, angleDeg + 180f, 78f, false, strokePaint)

        drawOrbDot(canvas, cx, cy, ringMid, angleDeg + 78f, band * 0.24f, Color.parseColor("#FEF9C3"))
        drawOrbDot(canvas, cx, cy, ringMid, angleDeg + 258f, band * 0.24f, Color.parseColor("#A7F3D0"))
    }

    /** 19. Brisa Sakura: degradado perla rosada + 6 pétalos delicados girando */
    private fun drawSakuraBreeze(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg * 0.6f)
        for (i in 0 until 6) {
            val aDeg = angleDeg + i * 60f
            val wobble = sin(phase * 2f + i * 1.2f) * band * 0.16f
            val rad = Math.toRadians(aDeg.toDouble())
            val px = cx + ((ringMid + wobble) * cos(rad)).toFloat()
            val py = cy + ((ringMid + wobble) * sin(rad)).toFloat()

            canvas.save()
            canvas.translate(px, py)
            canvas.rotate(aDeg + 45f)
            accentPaint.color = if (i % 2 == 0) Color.WHITE else Color.parseColor("#FBCFE8")
            val petalRx = max(band * 0.30f, 2f)
            val petalRy = max(band * 0.17f, 1.3f)
            arcRect.set(-petalRx, -petalRy, petalRx, petalRy)
            canvas.drawOval(arcRect, accentPaint)
            canvas.restore()
        }
    }

    /** 20. Supernova Elite: plasma multiespectro + doble arco energético + 4 estrellas */
    private fun drawSupernovaElite(
        canvas: Canvas, cx: Float, cy: Float, radius: Float,
        ringMid: Float, band: Float, angleDeg: Float, phase: Float
    ) {
        drawRotatingSweepBase(canvas, cx, cy, radius, angleDeg)

        arcRect.set(cx - ringMid, cy - ringMid, cx + ringMid, cy + ringMid)
        strokePaint.shader = null
        strokePaint.strokeWidth = band * 0.30f
        strokePaint.color = Color.argb(215, 255, 255, 255)
        canvas.drawArc(arcRect, -angleDeg * 1.6f, 52f, false, strokePaint)
        strokePaint.color = Color.argb(200, 254, 240, 138)
        canvas.drawArc(arcRect, -angleDeg * 1.6f + 180f, 52f, false, strokePaint)

        for (i in 0 until 4) {
            val twinkle = 0.45f + 0.55f * abs(sin(phase * 3f + i * 1.57f))
            drawOrbStar(
                canvas, cx, cy, ringMid,
                angleDeg * 1.3f + i * 90f,
                band * 0.58f * twinkle,
                Color.argb((250 * twinkle).toInt(), 255, 255, 255)
            )
        }
    }

    // -------------------------------------------------------------------------
    // Helpers de dibujo reutilizables (sin asignaciones innecesarias)
    // -------------------------------------------------------------------------

    private fun drawRotatingSweepBase(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        angleDeg: Float
    ) {
        val shader = cachedSweepShader ?: return
        shaderMatrix.reset()
        shaderMatrix.setRotate(angleDeg, cx, cy)
        shader.setLocalMatrix(shaderMatrix)
        fillPaint.shader = shader
        canvas.drawCircle(cx, cy, radius, fillPaint)
    }

    private fun drawOrbDot(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        orbitRadius: Float,
        angleDeg: Float,
        dotRadius: Float,
        color: Int
    ) {
        val rad = Math.toRadians(angleDeg.toDouble())
        val px = cx + (orbitRadius * cos(rad)).toFloat()
        val py = cy + (orbitRadius * sin(rad)).toFloat()
        accentPaint.color = color
        canvas.drawCircle(px, py, max(dotRadius, 1.3f), accentPaint)
    }

    private fun drawOrbStar(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        orbitRadius: Float,
        angleDeg: Float,
        starRadius: Float,
        color: Int
    ) {
        val rad = Math.toRadians(angleDeg.toDouble())
        val sx = cx + (orbitRadius * cos(rad)).toFloat()
        val sy = cy + (orbitRadius * sin(rad)).toFloat()
        drawFourPointStar(canvas, sx, sy, starRadius, color)
    }

    private fun drawFourPointStar(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        size: Float,
        color: Int
    ) {
        if (size < 1.2f) return
        val inner = size * 0.28f
        reusablePath.reset()
        reusablePath.moveTo(cx, cy - size)
        reusablePath.lineTo(cx + inner, cy - inner)
        reusablePath.lineTo(cx + size, cy)
        reusablePath.lineTo(cx + inner, cy + inner)
        reusablePath.lineTo(cx, cy + size)
        reusablePath.lineTo(cx - inner, cy + inner)
        reusablePath.lineTo(cx - size, cy)
        reusablePath.lineTo(cx - inner, cy - inner)
        reusablePath.close()
        sparklePaint.color = color
        canvas.drawPath(reusablePath, sparklePaint)
    }

    private fun applyAlpha(color: Int, factor: Float): Int {
        val a = (Color.alpha(color) * factor.coerceIn(0f, 1f)).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    // -------------------------------------------------------------------------
    // Animatable / Drawable lifecycle
    // -------------------------------------------------------------------------

    override fun start() {
        if (!spec.isAnimated) return
        if (running && animator?.isRunning == true) return
        running = true
        if (animator == null) {
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = spec.cycleDurationMs
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                interpolator = LinearInterpolator()
                addUpdateListener { anim ->
                    progress = anim.animatedValue as Float
                    invalidateSelf()
                }
            }
        }
        animator?.start()
    }

    override fun stop() {
        running = false
        animator?.cancel()
    }

    override fun isRunning(): Boolean = running

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
        accentPaint.alpha = alpha
        sparklePaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        accentPaint.colorFilter = colorFilter
        sparklePaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Controlador seguro de ciclo de vida para aplicar/limpiar [AvatarFrameDrawable]
 * en cualquier `View` (incluyendo celdas recicladas de `RecyclerView`).
 */
object AvatarFrameViewHelper {

    private class ViewFrameController(
        val frameId: String,
        val drawable: AvatarFrameDrawable,
        val attachListener: View.OnAttachStateChangeListener
    )

    fun applyFrame(targetView: View?, spec: AvatarFrameSpec) {
        if (targetView == null) return
        val existing = targetView.getTag(R.id.tag_avatar_frame_controller) as? ViewFrameController
        if (existing != null && existing.frameId == spec.id) {
            if (targetView.background !== existing.drawable) {
                targetView.background = existing.drawable
            }
            if (spec.isAnimated && targetView.isAttachedToWindow && !existing.drawable.isRunning) {
                existing.drawable.start()
            } else {
                existing.drawable.invalidateSelf()
            }
            return
        }

        clearFrame(targetView)

        val drawable = AvatarFrameDrawable(spec)
        val listener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (spec.isAnimated) drawable.start()
            }

            override fun onViewDetachedFromWindow(v: View) {
                drawable.stop()
            }
        }
        targetView.addOnAttachStateChangeListener(listener)
        targetView.setTag(
            R.id.tag_avatar_frame_controller,
            ViewFrameController(spec.id, drawable, listener)
        )
        targetView.background = drawable
        if (spec.isAnimated && targetView.isAttachedToWindow) {
            drawable.start()
        }
    }

    fun clearFrame(targetView: View?) {
        if (targetView == null) return
        val existing = targetView.getTag(R.id.tag_avatar_frame_controller) as? ViewFrameController
        if (existing != null) {
            existing.drawable.stop()
            targetView.removeOnAttachStateChangeListener(existing.attachListener)
            targetView.setTag(R.id.tag_avatar_frame_controller, null)
            if (targetView.background === existing.drawable) {
                targetView.background = null
            }
        }
    }
}
