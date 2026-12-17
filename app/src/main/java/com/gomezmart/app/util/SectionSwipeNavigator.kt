package com.gomezmart.app.util

import android.graphics.Rect
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.AbsSeekBar
import android.widget.EditText
import kotlin.math.abs

/**
 * Cambia de sección en los sistemas (productos, hotel y préstamos) deslizando el dedo a la izquierda o a la
 * derecha sobre el contenido, igual que tocar los botones de la barra inferior.
 *
 * Solo toma el gesto cuando es claramente horizontal y no empieza sobre algo que ya se desliza de lado
 * (filtros, carruseles, el mapa del hotel, gráficos, barras de ajuste o campos de texto), ni en los bordes
 * de la pantalla (ahí están el gesto "atrás" del teléfono y el menú lateral). Al tomarlo cancela el toque
 * de lo que hay debajo, así un deslizamiento nunca abre por error una tarjeta o un botón.
 *
 * Un fragmento puede impedirlo en un momento dado implementando [Blocker].
 */
class SectionSwipeNavigator(
    private val content: View,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        /** Si hoy se puede deslizar (sin menú lateral abierto, sin menús encima, etc.). */
        fun canSwipeNow(): Boolean
        /** Vistas flotantes encima del contenido (Nexi, menús) donde el gesto no debe empezar. */
        fun overlayViews(): List<View>
        /** Sección a la que lleva deslizar: +1 = siguiente, -1 = anterior; null si no hay más. */
        fun neighborSection(direction: Int): Int?
        /** Abre la sección (lo mismo que tocar su botón). */
        fun openSection(index: Int)
    }

    /** Para fragmentos con un estado donde deslizar de lado no debe cambiar de sección. */
    interface Blocker {
        fun blocksSectionSwipe(): Boolean
    }

    private val config = ViewConfiguration.get(content.context)
    private val touchSlop = config.scaledTouchSlop
    private val density = content.resources.displayMetrics.density
    private val edgeExclusionPx = 28f * density
    private val minFlingDistancePx = 56f * density
    private val minFlingVelocity = 700f * density

    private enum class State { IDLE, WATCHING, DRAGGING, IGNORED }

    private var state = State.IDLE
    private var downX = 0f
    private var downY = 0f
    private var velocityTracker: VelocityTracker? = null
    private var dragDirection = 0
    // Mientras dura la animación de cambio no se empieza otro gesto (por tiempo: si algo cancela la
    // animación, el bloqueo igual se libera solo).
    private var busyUntil = 0L

    /**
     * Se llama desde Activity.dispatchTouchEvent. Devuelve true si el gesto es nuestro y no debe pasar al
     * contenido; false para seguir el reparto normal.
     */
    fun onTouchEvent(ev: MotionEvent, dispatchToChildren: (MotionEvent) -> Boolean): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                recycleTracker()
                state = if (android.os.SystemClock.uptimeMillis() >= busyUntil && shouldWatch(ev)) State.WATCHING else State.IGNORED
                if (state == State.WATCHING) {
                    downX = ev.rawX
                    downY = ev.rawY
                    velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
                }
                return false
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Dos dedos (zoom, etc.): no es un cambio de sección
                if (state == State.DRAGGING) {
                    springBack()
                    state = State.IGNORED
                    return true
                }
                state = State.IGNORED
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                when (state) {
                    State.WATCHING -> {
                        velocityTracker?.addMovement(ev)
                        val dx = ev.rawX - downX
                        val dy = ev.rawY - downY
                        if (abs(dx) < touchSlop * 1.5f && abs(dy) < touchSlop * 1.5f) return false
                        // La primera dirección clara decide: vertical = se deja al contenido
                        if (abs(dx) > abs(dy) * 1.7f) {
                            state = State.DRAGGING
                            dragDirection = if (dx < 0) 1 else -1
                            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                            dispatchToChildren(cancel)
                            cancel.recycle()
                            return true
                        }
                        state = State.IGNORED
                        return false
                    }
                    State.DRAGGING -> {
                        velocityTracker?.addMovement(ev)
                        followFinger(ev.rawX - downX)
                        return true
                    }
                    else -> return false
                }
            }
            MotionEvent.ACTION_UP -> {
                if (state != State.DRAGGING) {
                    reset()
                    return false
                }
                velocityTracker?.addMovement(ev)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                val dx = ev.rawX - downX
                val direction = if (dx < 0) 1 else -1
                val target = callbacks.neighborSection(direction)
                val farEnough = abs(dx) > content.width * 0.22f
                val quickFlick = abs(dx) > minFlingDistancePx && abs(vx) > minFlingVelocity &&
                    (vx < 0) == (dx < 0)
                if (target != null && (farEnough || quickFlick)) {
                    switchTo(target, direction)
                } else {
                    springBack()
                }
                reset()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                val wasDragging = state == State.DRAGGING
                if (wasDragging) springBack()
                reset()
                return wasDragging
            }
        }
        return state == State.DRAGGING
    }

    private fun shouldWatch(ev: MotionEvent): Boolean {
        if (!content.isShown || content.width == 0) return false
        if (!callbacks.canSwipeNow()) return false
        val x = ev.rawX
        val y = ev.rawY
        val screenWidth = content.rootView.width.toFloat()
        if (x < edgeExclusionPx || x > screenWidth - edgeExclusionPx) return false
        if (!isInside(content, x, y)) return false
        if (callbacks.overlayViews().any { it.isShown && isInside(it, x, y) }) return false
        return !touchesSideScroller(content, x, y)
    }

    /** ¿Hay bajo el dedo algo que ya usa el deslizamiento horizontal? */
    private fun touchesSideScroller(view: View, x: Float, y: Float): Boolean {
        if (!view.isShown || !isInside(view, x, y)) return false
        if (view !== content) {
            if (view.canScrollHorizontally(1) || view.canScrollHorizontally(-1)) return true
            if (view is AbsSeekBar || view is EditText) return true
            val name = view.javaClass.name
            if (view is HotelMapView ||
                name.startsWith("com.github.mikephil.charting.charts") ||
                name.startsWith("com.google.android.material.slider") ||
                name.contains("ZoomableImageView") ||
                name.contains("SignaturePadView") ||
                name.contains("ColorWheelPickerView")
            ) return true
        }
        if (view is ViewGroup) {
            for (i in view.childCount - 1 downTo 0) {
                if (touchesSideScroller(view.getChildAt(i), x, y)) return true
            }
        }
        return false
    }

    private val tmpRect = Rect()

    private fun isInside(view: View, x: Float, y: Float): Boolean {
        if (!view.getGlobalVisibleRect(tmpRect)) return false
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        val left = loc[0].toFloat()
        val top = loc[1].toFloat()
        return x >= left && x < left + view.width && y >= top && y < top + view.height
    }

    private fun followFinger(dx: Float) {
        val direction = if (dx < 0) 1 else -1
        val hasTarget = callbacks.neighborSection(direction) != null
        // Sin sección a ese lado: se resiste (efecto elástico) para que se note el límite
        val factor = if (hasTarget) 0.45f else 0.12f
        content.translationX = dx * factor
        content.alpha = 1f - (abs(dx) / content.width.coerceAtLeast(1)).coerceIn(0f, 1f) * (if (hasTarget) 0.35f else 0.05f)
    }

    private fun springBack() {
        content.animate().cancel()
        content.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(180)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    private fun switchTo(index: Int, direction: Int) {
        val shift = content.width * 0.18f
        busyUntil = android.os.SystemClock.uptimeMillis() + 450L
        content.animate().cancel()
        content.animate()
            .translationX(-direction * shift)
            .alpha(0f)
            .setDuration(110)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                try {
                    callbacks.openSection(index)
                } finally {
                    content.translationX = direction * shift
                    content.alpha = 0f
                    content.animate()
                        .translationX(0f)
                        .alpha(1f)
                        .setDuration(200)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
            }
            .start()
    }

    /** Deja el contenido en su sitio (al salir de la pantalla o cambiar de sistema). */
    fun resetVisuals() {
        content.animate().cancel()
        content.translationX = 0f
        content.alpha = 1f
        busyUntil = 0L
        reset()
    }

    private fun reset() {
        state = State.IDLE
        dragDirection = 0
        recycleTracker()
    }

    private fun recycleTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}
