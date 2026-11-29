package com.gomezmart.app.util

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout

/**
 * Contenedor resiliente para fragmentos que corrige hijos con dimensiones 0×0
 * tras transacciones de fragmentos o restauración de estado, sin violar el
 * contrato de layout del framework Android.
 *
 * NOTA: Las versiones anteriores llamaban [forceLayout] dentro de [requestLayout]
 * y [onMeasure], lo que producía recursión infinita de layout
 * ("The layout is still needed after 100 iterations") en Android 12–14+ y
 * ciertos OEMs (Samsung, Xiaomi). Esta versión lo corrige delegando
 * completamente a [FrameLayout] y sólo interviene en [onLayout] si un hijo
 * terminó con dimensiones 0×0.
 */
class SafeFragmentContainer @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    // ── requestLayout: delegar limpiamente, sin forceLayout() ──────────
    // No se sobreescribe — FrameLayout.requestLayout() ya es correcto.

    // ── onViewAdded: sólo pedir un pase normal de layout ───────────────
    override fun onViewAdded(child: View?) {
        super.onViewAdded(child)
        // Un requestLayout() basta para que el framework mida y posicione
        // al nuevo hijo en el siguiente pase de layout.
        requestLayout()
    }

    // ── onMeasure: delegar limpiamente ─────────────────────────────────
    // No se sobreescribe — FrameLayout.onMeasure() ya mide los hijos.

    // ── onLayout: red de seguridad para hijos con 0×0 ──────────────────
    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)

        val parentWidth = right - left
        val parentHeight = bottom - top
        if (parentWidth <= 0 || parentHeight <= 0) return

        // Si tras el layout normal algún hijo quedó con dimensiones 0×0,
        // forzamos una medición y layout correctivos.
        for (i in 0 until childCount) {
            val child = getChildAt(i) ?: continue
            if (child.visibility == GONE) continue
            if (child.measuredWidth == 0 || child.measuredHeight == 0) {
                measureChildWithMargins(
                    child,
                    MeasureSpec.makeMeasureSpec(parentWidth, MeasureSpec.EXACTLY), 0,
                    MeasureSpec.makeMeasureSpec(parentHeight, MeasureSpec.EXACTLY), 0
                )
            }
            if (child.width == 0 || child.height == 0) {
                val lp = child.layoutParams as? LayoutParams
                val l = lp?.leftMargin ?: 0
                val t = lp?.topMargin ?: 0
                val w = if (child.measuredWidth > 0) child.measuredWidth else parentWidth
                val h = if (child.measuredHeight > 0) child.measuredHeight else parentHeight
                child.layout(l, t, l + w, t + h)
            }
        }
    }
}
