package com.gomezmart.app.performance

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.gomezmart.app.R
import com.google.android.material.button.MaterialButton
import kotlin.math.max
import com.gomezmart.app.util.tr

/**
 * Piezas visuales del Rendimiento, compartidas por Tienda, Hospedaje y Préstamos.
 * Todo se arma por código para que cada sistema componga sus tarjetas con el mismo estilo.
 */
class PerformanceUi(val ctx: Context) {

    private val d = ctx.resources.displayMetrics.density
    fun dp(v: Number): Int = (v.toFloat() * d).toInt()

    object Palette {
        val INK = Color.parseColor("#111827")
        val MUTED = Color.parseColor("#5B6170")
        val BG_SOFT = Color.parseColor("#F8F7FC")
        val STROKE = Color.parseColor("#ECEAF3")
        val PURPLE = Color.parseColor("#7C3AED")
        val PURPLE_SOFT = Color.parseColor("#EDE9FE")
        val GREEN = Color.parseColor("#047857")
        val RED = Color.parseColor("#B91C1C")
        val AMBER = Color.parseColor("#B45309")
    }

    /** Colores de la tarjeta principal de cada sistema. */
    data class HeroTheme(val bg: Int, val soft: Int, val line: Int, val lineFaint: Int)

    companion object {
        val HERO_STORE = HeroTheme(Color.parseColor("#1E1B4B"), Color.parseColor("#C7D2FE"), Color.parseColor("#A78BFA"), Color.parseColor("#6366F1"))
        val HERO_HOTEL = HeroTheme(Color.parseColor("#0C4A6E"), Color.parseColor("#BAE6FD"), Color.parseColor("#38BDF8"), Color.parseColor("#0EA5E9"))
        val HERO_LOANS = HeroTheme(Color.parseColor("#14532D"), Color.parseColor("#BBF7D0"), Color.parseColor("#4ADE80"), Color.parseColor("#22C55E"))
    }

    fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
        if (strokeColor != null) setStroke(dp(1), strokeColor)
    }

    fun column(gapDp: Int = 10): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply { setSize(1, dp(gapDp)); setColor(Color.TRANSPARENT) }
    }

    fun row(gapDp: Int = 8): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        dividerDrawable = GradientDrawable().apply { setSize(dp(gapDp), 1); setColor(Color.TRANSPARENT) }
    }

    fun card(bg: Int = Color.WHITE, stroke: Int? = Palette.STROKE): LinearLayout = column().apply {
        background = rounded(bg, 18, stroke)
        setPadding(dp(16), dp(14), dp(16), dp(16))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun text(value: CharSequence, sizeSp: Float = 13f, color: Int = Palette.INK, bold: Boolean = false): TextView = TextView(ctx).apply {
        text = value
        textSize = sizeSp
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
        setLineSpacing(0f, 1.15f)
    }

    fun title(value: String) = text(value, 15f, Palette.INK, bold = true)

    fun titleRow(value: String, hint: String? = null): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        addView(title(value), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (hint != null) addView(text(hint, 12f, Palette.MUTED))
    }

    fun badge(value: String, fg: Int, bg: Int): TextView = text(value, 11f, fg, bold = true).apply {
        background = rounded(bg, 999)
        setPadding(dp(8), dp(3), dp(8), dp(3))
    }

    /** Delta "▲ 18% vs anterior" con color; null si no hay con qué comparar. */
    fun deltaBadge(pct: Int?, onDark: Boolean, inverse: Boolean = false, suffix: String = "vs anterior"): TextView? {
        pct ?: return null
        val good = if (inverse) pct <= 0 else pct >= 0
        val arrow = if (pct >= 0) "▲" else "▼"
        val txt = "$arrow ${kotlin.math.abs(pct)}% $suffix"
        return if (onDark) badge(txt, if (good) Color.parseColor("#A7F3D0") else Color.parseColor("#FECACA"), if (good) Color.parseColor("#065F46") else Color.parseColor("#7F1D1D"))
        else badge(txt, if (good) Palette.GREEN else Palette.RED, if (good) Color.parseColor("#ECFDF5") else Color.parseColor("#FEF2F2"))
    }

    fun chip(label: String, selected: Boolean, onClick: () -> Unit): TextView = text(label, 12f, if (selected) Color.WHITE else Color.parseColor("#374151"), bold = true).apply {
        background = rounded(if (selected) Palette.INK else Color.WHITE, 999, if (selected) null else Color.parseColor("#E5E7EB"))
        setPadding(dp(14), dp(9), dp(14), dp(9))
        minHeight = dp(36)
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        contentDescription = if (selected) "$label, seleccionado" else label
        setOnClickListener { onClick() }
    }

    fun primaryButton(label: String, onClick: () -> Unit): MaterialButton = MaterialButton(ctx).apply {
        text = label
        isAllCaps = false
        cornerRadius = dp(12)
        minHeight = dp(48)
        setBackgroundColor(Palette.PURPLE)
        setTextColor(Color.WHITE)
        setOnClickListener { onClick() }
    }

    /** Cuadrícula de mosaicos (título, valor, nota). */
    fun tiles(items: List<Tile>, columns: Int = 2): LinearLayout {
        val grid = column(8)
        items.chunked(columns).forEach { chunk ->
            val r = row(8)
            chunk.forEach { t -> r.addView(tile(t), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)) }
            repeat(columns - chunk.size) { r.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f)) }
            grid.addView(r)
        }
        return grid
    }

    data class Tile(val label: String, val value: String, val note: String? = null, val valueColor: Int = Palette.INK, val bg: Int = Palette.BG_SOFT, val noteColor: Int = Palette.MUTED)

    fun tile(t: Tile): LinearLayout = column(2).apply {
        background = rounded(t.bg, 12)
        setPadding(dp(10), dp(9), dp(10), dp(10))
        addView(text(t.label, 11.5f, Palette.MUTED))
        addView(text(t.value, 17f, t.valueColor, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        t.note?.let { addView(text(it, 11f, t.noteColor)) }
    }

    /** Renglón con nombre, valor y barra de proporción. */
    fun rankRow(left: String, right: CharSequence, fraction: Float, barColor: Int = Palette.PURPLE, track: Int = Color.parseColor("#F1EEFB")): LinearLayout = column(5).apply {
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        top.addView(text(left, 13f).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(text(right, 13f, bold = true))
        addView(top)
        addView(ProgressBarView(ctx, fraction, barColor, track), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(6)))
    }

    /** Barra apilada (mezcla de pagos, salud de cartera…) con leyenda. */
    fun stacked(segments: List<Triple<String, Double, Int>>, valueFmt: (Double) -> String): LinearLayout = column(8).apply {
        val total = segments.sumOf { it.second }.takeIf { it > 0 } ?: 1.0
        addView(StackedBarView(ctx, segments.map { (it.second / total).toFloat() to it.third }), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12)))
        segments.chunked(2).forEach { pair ->
            val r = row(8)
            pair.forEach { (label, value, color) ->
                val pct = ((value / total) * 100).toInt()
                r.addView(text("● $label · ${valueFmt(value)} ($pct%)", 12f, Palette.INK).apply {
                    val s = android.text.SpannableString(text)
                    s.setSpan(android.text.style.ForegroundColorSpan(color), 0, 1, 0)
                    text = s
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            if (pair.size == 1) r.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            addView(r)
        }
    }

    /** Aviso en verde (valor que trajo GoMezMart). */
    fun highlight(value: CharSequence, fg: Int = Color.parseColor("#065F46"), bg: Int = Color.parseColor("#ECFDF5")): TextView = text(value, 13f, fg).apply {
        background = rounded(bg, 12)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    /** Tarjeta PRO bloqueada con vista previa y botón para ver planes. */
    fun lockedCard(titleText: String, body: String, onUnlock: () -> Unit): LinearLayout = card(Color.parseColor("#F5F3FF"), Color.parseColor("#DDD6FE")).apply {
        val head = row(8)
        head.addView(text("🔒", 16f))
        head.addView(title(titleText), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        head.addView(badge("PRO", Color.WHITE, Palette.PURPLE))
        addView(head)
        addView(text(body, 12.5f, Palette.MUTED))
        addView(primaryButton("Ver planes PRO", onUnlock))
    }

    /**
     * Panel de avisos con botón Ocultar bien visible y una pastilla para volver a mostrarlo
     * (preferencia de Manuel para paneles informativos nuevos). Recuerda el estado entre visitas.
     */
    fun dismissiblePanel(prefKey: String, titleText: String, rows: List<View>): View {
        val prefs = ctx.getSharedPreferences("PerformancePrefs", Context.MODE_PRIVATE)
        val holder = FrameLayout(ctx)
        val panel = column(8).apply {
            background = rounded(Color.parseColor("#FFFBEB"), 18, Color.parseColor("#FDE68A"))
            setPadding(dp(14), dp(10), dp(14), dp(14))
        }
        val pill = text("💡 Ver avisos (${rows.size})", 12f, Color.parseColor("#5B21B6"), bold = true).apply {
            background = rounded(Color.parseColor("#CCEDE9FE"), 999)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            minHeight = dp(36)
            gravity = Gravity.CENTER
            isClickable = true
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(title(titleText), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val hide = MaterialButton(ctx).apply {
            // Aspecto tonal (la versión de Material no trae materialButtonTonalStyle).
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#EDE9FE"))
            setTextColor(Color.parseColor("#5B21B6"))
            iconTint = android.content.res.ColorStateList.valueOf(Color.parseColor("#5B21B6"))
            text = tr(R.string.c_ocultar)
            isAllCaps = false
            setIconResource(R.drawable.ic_info_panel_hide)
            iconPadding = dp(4)
            minHeight = dp(44)
            insetTop = 0; insetBottom = 0
            cornerRadius = dp(999)
            contentDescription = "Ocultar avisos"
        }
        head.addView(hide)
        panel.addView(head)
        rows.forEach { panel.addView(it) }
        fun apply(hidden: Boolean) {
            panel.visibility = if (hidden) View.GONE else View.VISIBLE
            pill.visibility = if (hidden) View.VISIBLE else View.GONE
        }
        hide.setOnClickListener { prefs.edit().putBoolean(prefKey, true).apply(); apply(true) }
        pill.setOnClickListener { prefs.edit().putBoolean(prefKey, false).apply(); apply(false) }
        holder.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        holder.addView(pill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START))
        apply(prefs.getBoolean(prefKey, false))
        return holder
    }

    fun insightRow(value: CharSequence, actionLabel: String?, onAction: (() -> Unit)?): View = column(4).apply {
        background = rounded(Color.WHITE, 12)
        setPadding(dp(12), dp(10), dp(12), dp(10))
        addView(text(value, 13f))
        if (actionLabel != null && onAction != null) {
            addView(text("$actionLabel →", 13f, Palette.PURPLE, bold = true).apply {
                minHeight = dp(32)
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setOnClickListener { onAction() }
            })
        }
    }

    /** Anillo de puntaje 0–100 con señales al costado. */
    fun healthCard(score: Int, label: String, signals: List<Pair<Boolean, String>>): LinearLayout = card().apply {
        val r = row(14)
        r.addView(ScoreRingView(ctx, score), LinearLayout.LayoutParams(dp(76), dp(76)))
        val col = column(4)
        col.addView(title(tr(R.string.c_salud_del_negocio_2, label)))
        signals.forEach { (ok, s) ->
            col.addView(text((if (ok) "✓ " else "! ") + s, 12.5f, if (ok) Palette.MUTED else Palette.AMBER))
        }
        r.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(r)
    }

    /** Tarjeta principal oscura: monto grande, delta, línea vs periodo anterior y 3 datos. */
    fun hero(
        theme: HeroTheme,
        label: String,
        amount: String,
        delta: Int?,
        seriesNow: List<Double>,
        seriesBefore: List<Double>,
        stats: List<Pair<String, String>>,
        footnote: String?,
        extra: View? = null,
        deltaSuffix: String = "vs anterior"
    ): LinearLayout = column(10).apply {
        background = rounded(theme.bg, 22)
        setPadding(dp(18), dp(16), dp(18), dp(18))
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(text(label, 13f, theme.soft, bold = true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        deltaBadge(delta, onDark = true, suffix = deltaSuffix)?.let { top.addView(it) }
        addView(top)
        addView(text(amount, 34f, Color.WHITE, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
        if (seriesNow.size >= 2) {
            addView(LineChartView(ctx, seriesNow, seriesBefore, theme.line, theme.lineFaint), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)))
        }
        val r = row(8)
        stats.forEach { (k, v) ->
            val c = column(1)
            c.addView(text(k, 11f, theme.soft))
            c.addView(text(v, 15f, Color.WHITE, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END })
            r.addView(c, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        addView(r)
        extra?.let { addView(it) }
        footnote?.let { addView(text(it, 11f, theme.soft)) }
    }

    /** Barra de meta dentro de la tarjeta principal. */
    fun heroGoal(theme: HeroTheme, left: String, right: String, fraction: Float, note: String?): LinearLayout = column(6).apply {
        background = rounded(Color.parseColor("#1AFFFFFF"), 12)
        setPadding(dp(10), dp(8), dp(10), dp(10))
        val t = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        t.addView(text(left, 12f, theme.soft), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        t.addView(text(right, 12f, Color.WHITE, bold = true))
        addView(t)
        addView(ProgressBarView(ctx, fraction, theme.line, Color.parseColor("#33FFFFFF")), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)))
        note?.let { addView(text(it, 11f, theme.soft)) }
    }

    fun bars(labels: List<String>, now: List<Double>, before: List<Double>?, color: Int, faint: Int, valueLabels: List<String>? = null): View =
        BarChartView(ctx, labels, now, before, color, faint, valueLabels).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(140))
        }

    fun empty(message: String): TextView = text(message, 12.5f, Palette.MUTED).apply {
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(14), dp(8), dp(14))
    }
}

/* ----------------------------- Vistas dibujadas ----------------------------- */

private class ProgressBarView(ctx: Context, private val fraction: Float, private val color: Int, private val track: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val r = RectF()
    override fun onDraw(c: Canvas) {
        val rad = height / 2f
        p.color = track; r.set(0f, 0f, width.toFloat(), height.toFloat()); c.drawRoundRect(r, rad, rad, p)
        val w = width * fraction.coerceIn(0f, 1f)
        if (w > 0f) { p.color = color; r.set(0f, 0f, max(w, height.toFloat()), height.toFloat()); c.drawRoundRect(r, rad, rad, p) }
    }
}

private class StackedBarView(ctx: Context, private val parts: List<Pair<Float, Int>>) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    override fun onDraw(c: Canvas) {
        val rad = height / 2f
        clip.reset(); clip.addRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), rad, rad, Path.Direction.CW)
        c.save(); c.clipPath(clip)
        var x = 0f
        parts.forEach { (f, col) -> p.color = col; val w = width * f; c.drawRect(x, 0f, x + w, height.toFloat(), p); x += w }
        if (parts.isEmpty()) { p.color = Color.parseColor("#E5E7EB"); c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), p) }
        c.restore()
    }
}

private class ScoreRingView(ctx: Context, private val score: Int) : View(ctx) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val t = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    init { contentDescription = tr(R.string.c_puntaje_de_100, score) }
    override fun onDraw(c: Canvas) {
        val sw = width * 0.11f
        p.strokeWidth = sw
        val r = RectF(sw, sw, width - sw, height - sw)
        p.color = Color.parseColor("#E5E7EB"); c.drawArc(r, 0f, 360f, false, p)
        p.color = when { score >= 75 -> Color.parseColor("#059669"); score >= 50 -> Color.parseColor("#D97706"); else -> Color.parseColor("#DC2626") }
        if (score > 0) c.drawArc(r, -90f, 360f * score / 100f, false, p)
        t.color = Color.parseColor("#111827"); t.textSize = height * 0.28f
        c.drawText(if (score > 0) score.toString() else "–", width / 2f, height / 2f + t.textSize * 0.2f, t)
        t.color = Color.parseColor("#5B6170"); t.textSize = height * 0.12f; t.typeface = Typeface.DEFAULT
        c.drawText("de 100", width / 2f, height / 2f + height * 0.22f, t)
        t.typeface = Typeface.DEFAULT_BOLD
    }
}

private class LineChartView(ctx: Context, private val now: List<Double>, private val before: List<Double>, private val color: Int, private val faint: Int) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }
    override fun onDraw(c: Canvas) {
        val all = now + before
        if (all.isEmpty()) return
        val lo = all.minOrNull()!!.coerceAtMost(0.0)
        val hi = all.maxOrNull()!!.let { if (it - lo < 0.01) lo + 1 else it }
        val n = max(now.size, before.size).coerceAtLeast(2)
        fun path(s: List<Double>): Path = Path().apply {
            s.forEachIndexed { i, v ->
                val x = width * i / (n - 1f)
                val y = (height - 4 * d) - ((v - lo) / (hi - lo)).toFloat() * (height - 8 * d)
                if (i == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
        if (before.size >= 2) {
            p.color = faint; p.alpha = 170; p.strokeWidth = 2 * d; p.pathEffect = DashPathEffect(floatArrayOf(4 * d, 4 * d), 0f)
            c.drawPath(path(before), p)
        }
        p.color = color; p.alpha = 255; p.strokeWidth = 3 * d; p.pathEffect = null
        c.drawPath(path(now), p)
    }
}

private class BarChartView(
    ctx: Context,
    private val labels: List<String>,
    private val now: List<Double>,
    private val before: List<Double>?,
    private val color: Int,
    private val faint: Int,
    private val valueLabels: List<String>?
) : View(ctx) {
    private val d = ctx.resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 10 * d; color = Color.parseColor("#5B6170") }
    private val val_ = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; textSize = 9.5f * d; color = Color.parseColor("#111827"); typeface = Typeface.DEFAULT_BOLD }
    private val r = RectF()
    init { contentDescription = labels.indices.joinToString(", ") { "${labels[it]}: ${valueLabels?.getOrNull(it) ?: now.getOrNull(it)?.toInt() ?: 0}" } }
    override fun onDraw(c: Canvas) {
        val n = labels.size.coerceAtLeast(1)
        val labelH = 16 * d
        val topPad = if (valueLabels != null) 14 * d else 4 * d
        val chartH = height - labelH - topPad
        val hi = ((now + (before ?: emptyList())).maxOrNull() ?: 0.0).coerceAtLeast(0.01)
        val slot = width / n.toFloat()
        val pair = before != null
        val bw = if (pair) (slot * 0.28f).coerceAtMost(12 * d) else (slot * 0.6f).coerceAtMost(28 * d)
        p.color = Color.parseColor("#E5E7EB")
        c.drawRect(0f, topPad + chartH, width.toFloat(), topPad + chartH + d, p)
        for (i in 0 until n) {
            val cx = slot * i + slot / 2
            fun bar(v: Double, x: Float, col: Int) {
                val h = (v / hi).toFloat() * chartH
                if (h <= 0f) return
                p.color = col
                r.set(x, topPad + chartH - h, x + bw, topPad + chartH)
                c.drawRoundRect(r, 4 * d, 4 * d, p)
                c.drawRect(x, topPad + chartH - minOf(h, 4 * d), x + bw, topPad + chartH, p)
            }
            if (pair) {
                bar(before!!.getOrElse(i) { 0.0 }, cx - bw - d, faint)
                bar(now.getOrElse(i) { 0.0 }, cx + d, color)
            } else {
                bar(now.getOrElse(i) { 0.0 }, cx - bw / 2, color)
                valueLabels?.getOrNull(i)?.let { label ->
                    val h = (now.getOrElse(i) { 0.0 } / hi).toFloat() * chartH
                    c.drawText(label, cx, topPad + chartH - h - 3 * d, val_)
                }
            }
            c.drawText(labels[i], cx, height - 3 * d, txt)
        }
    }
}
