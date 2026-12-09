package com.gomezmart.app.view

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.viewpager2.widget.ViewPager2
import kotlin.math.abs
import kotlin.math.sign

/**
 * Contenedor estándar de AndroidX para alojar un [ViewPager2] (u otra vista desplazable)
 * dentro de un ancestro con scroll vertical ([androidx.coordinatorlayout.widget.CoordinatorLayout],
 * [com.google.android.material.appbar.AppBarLayout] o [androidx.core.widget.NestedScrollView]).
 *
 * Evita que gestos horizontales o ligeramente diagonales sean interceptados por el scroll vertical
 * del padre, mientras permite que los gestos claramente verticales desplacen la pantalla con naturalidad.
 */
class NestedScrollableHost @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private var initialX = 0f
    private var initialY = 0f
    private var gestureResolved = false

    private val child: View?
        get() = if (childCount > 0) getChildAt(0) else null

    /**
     * [ViewPager2] no sobreescribe canScrollHorizontally/canScrollVertically;
     * su hijo interno (RecyclerView) sí lo implementa.
     */
    private val scrollableChild: View?
        get() = when (val c = child) {
            is ViewPager2 -> c.getChildAt(0)
            else -> c
        }

    private val childOrientation: Int
        get() = (child as? ViewPager2)?.orientation ?: ViewPager2.ORIENTATION_HORIZONTAL

    private fun canChildScroll(orientation: Int, delta: Float): Boolean {
        val hostChild = child ?: return false
        if (hostChild.visibility != View.VISIBLE) return false
        val target = scrollableChild ?: return false
        val direction = -delta.sign.toInt()
        if (direction == 0) return false
        return when (orientation) {
            ViewPager2.ORIENTATION_HORIZONTAL -> target.canScrollHorizontally(direction)
            ViewPager2.ORIENTATION_VERTICAL -> target.canScrollVertically(direction)
            else -> false
        }
    }

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        handleInterceptTouchEvent(e)
        return super.onInterceptTouchEvent(e)
    }

    private fun handleInterceptTouchEvent(e: MotionEvent) {
        val hostChild = child ?: return
        if (hostChild.visibility != View.VISIBLE) return
        val orientation = childOrientation

        // Si el carrusel no puede desplazarse en ninguna dirección (p. ej. 1 sola foto),
        // no bloqueamos al padre para que el scroll vertical responda de inmediato.
        if (!canChildScroll(orientation, -1f) && !canChildScroll(orientation, 1f)) {
            return
        }

        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                initialX = e.x
                initialY = e.y
                gestureResolved = false
                // Reservar el gesto inicialmente para evitar que AppBarLayout.Behavior lo robe
                // antes de determinar si el arrastre es horizontal o vertical.
                parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_MOVE -> {
                if (gestureResolved) return

                val dx = e.x - initialX
                val dy = e.y - initialY
                val absDx = abs(dx)
                val absDy = abs(dy)
                val isVpHorizontal = orientation == ViewPager2.ORIENTATION_HORIZONTAL

                // Umbral reducido para decidir la dirección rápido y sin sensación de traba.
                val resolveThreshold = touchSlop * 0.5f
                if (absDx > resolveThreshold || absDy > resolveThreshold) {
                    gestureResolved = true
                    val isChildDirection = if (isVpHorizontal) {
                        // Favorece el gesto horizontal natural (incluye arrastres ligeramente diagonales).
                        absDx >= absDy * 0.65f
                    } else {
                        absDy >= absDx * 0.65f
                    }

                    if (isChildDirection) {
                        val delta = if (isVpHorizontal) dx else dy
                        parent?.requestDisallowInterceptTouchEvent(canChildScroll(orientation, delta))
                    } else {
                        // Gesto claramente vertical: ceder al AppBarLayout / NestedScrollView.
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                gestureResolved = false
            }
        }
    }
}
