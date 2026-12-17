package com.gomezmart.app.util

import android.os.SystemClock
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.AbsSeekBar
import android.widget.EditText
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Cambia de sección en los sistemas (productos, hotel y préstamos) deslizando el dedo a la izquierda o a la
 * derecha sobre el contenido, igual que tocar los botones de la barra inferior.
 *
 * Es fluido como pasar páginas: al empezar a arrastrar se abre la sección de al lado (la real, no una foto)
 * pegada a la actual, y las dos se mueven con el dedo. Al soltar, la nueva termina de entrar y la anterior
 * se cierra; si no se arrastró lo suficiente, vuelve todo a su sitio y la de al lado se cierra.
 *
 * Solo toma el gesto cuando es claramente horizontal y no empieza sobre algo que ya se desliza de lado
 * (filtros, carruseles, el mapa del hotel, gráficos, barras de ajuste o campos de texto), ni en los bordes
 * de la pantalla (ahí están el gesto "atrás" del teléfono y el menú lateral). Al tomarlo cancela el toque
 * de lo que hay debajo, así un deslizamiento nunca abre por error una tarjeta o un botón.
 *
 * Un fragmento puede impedirlo en un momento dado implementando [Blocker].
 */
class SectionSwipeNavigator(
    private val container: View,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        /** Si hoy se puede deslizar (sin menú lateral abierto, sin menús encima, etc.). */
        fun canSwipeNow(): Boolean
        /** Vistas flotantes encima del contenido (Nexi, menús) donde el gesto no debe empezar. */
        fun overlayViews(): List<View>
        /** Sección a la que lleva deslizar: +1 = siguiente, -1 = anterior; null si no hay más. */
        fun neighborSection(direction: Int): Int?
        /** Vista de la sección que se ve ahora. */
        fun currentSectionView(): View?
        /** Abre la sección [index] junto a la actual (sin quitar la actual) y devuelve su vista. */
        fun attachSection(index: Int): View?
        /** Cierra la sección abierta con [attachSection] (el gesto se canceló). */
        fun detachSection()
        /** La sección abierta con [attachSection] queda como la actual y se cierra la anterior. */
        fun commitSection(index: Int)
    }

    /** Para fragmentos con un estado donde deslizar de lado no debe cambiar de sección. */
    interface Blocker {
        fun blocksSectionSwipe(): Boolean
    }

    private val config = ViewConfiguration.get(container.context)
    private val touchSlop = config.scaledTouchSlop
    private val density = container.resources.displayMetrics.density
    private val edgeExclusionPx = 28f * density
    private val minFlingDistancePx = 40f * density
    private val minFlingVelocity = 600f * density

    private enum class State { IDLE, WATCHING, DRAGGING, IGNORED }

    private var state = State.IDLE
    private var downX = 0f
    private var downY = 0f
    private var startOffset = 0f
    private var velocityTracker: VelocityTracker? = null

    // Mientras se arrastra o se termina la animación
    private var baseView: View? = null
    private var peekView: View? = null
    private var peekIndex: Int? = null
    private var peekDirection = 0
    private var nextIndex: Int? = null
    private var prevIndex: Int? = null
    private var settling = false
    // Por si algo corta la animación: el bloqueo se libera solo
    private var busyUntil = 0L

    /**
     * Se llama desde Activity.dispatchTouchEvent. Devuelve true si el gesto es nuestro y no debe pasar al
     * contenido; false para seguir el reparto normal.
     */
    fun onTouchEvent(ev: MotionEvent, dispatchToChildren: (MotionEvent) -> Boolean): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                recycleTracker()
                val free = !settling && SystemClock.uptimeMillis() >= busyUntil
                state = if (free && shouldWatch(ev)) State.WATCHING else State.IGNORED
                if (state == State.WATCHING) {
                    downX = ev.rawX
                    downY = ev.rawY
                    velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
                }
                return settling // durante la animación final el toque no llega al contenido
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                // Dos dedos (zoom, etc.): no es un cambio de sección
                if (state == State.DRAGGING) {
                    settle(commit = false)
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
                            val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                            dispatchToChildren(cancel)
                            cancel.recycle()
                            if (!beginDrag()) {
                                state = State.IGNORED
                                return true
                            }
                            state = State.DRAGGING
                            // Empieza desde donde está el dedo, sin salto
                            startOffset = if (dx > 0) -touchSlop * 1.5f else touchSlop * 1.5f
                            moveTo(dx + startOffset)
                            return true
                        }
                        state = State.IGNORED
                        return false
                    }
                    State.DRAGGING -> {
                        velocityTracker?.addMovement(ev)
                        moveTo(ev.rawX - downX + startOffset)
                        return true
                    }
                    else -> return settling
                }
            }
            MotionEvent.ACTION_UP -> {
                if (state != State.DRAGGING) {
                    val consumed = settling
                    resetGesture()
                    return consumed
                }
                velocityTracker?.addMovement(ev)
                velocityTracker?.computeCurrentVelocity(1000)
                val vx = velocityTracker?.xVelocity ?: 0f
                val offset = ev.rawX - downX + startOffset
                val farEnough = abs(offset) > container.width * 0.35f
                val quickFlick = abs(offset) > minFlingDistancePx && abs(vx) > minFlingVelocity &&
                    (vx < 0) == (offset < 0)
                val towardPeek = peekIndex != null && ((offset < 0 && peekDirection == 1) || (offset > 0 && peekDirection == -1))
                settle(commit = towardPeek && (farEnough || quickFlick), velocity = abs(vx))
                resetGesture()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                val wasDragging = state == State.DRAGGING
                if (wasDragging) settle(commit = false)
                resetGesture()
                return wasDragging || settling
            }
        }
        return state == State.DRAGGING || settling
    }

    private fun beginDrag(): Boolean {
        nextIndex = callbacks.neighborSection(1)
        prevIndex = callbacks.neighborSection(-1)
        baseView = callbacks.currentSectionView() ?: return false
        baseView?.animate()?.cancel()
        return true
    }

    /** Coloca la sección actual y la de al lado según cuánto se arrastró ([offset] en píxeles). */
    private fun moveTo(offset: Float) {
        val base = baseView ?: return
        val width = container.width.toFloat().coerceAtLeast(1f)
        val direction = when {
            offset < 0 -> 1
            offset > 0 -> -1
            else -> 0
        }
        val target = when (direction) {
            1 -> nextIndex
            -1 -> prevIndex
            else -> null
        }
        if (direction != 0 && direction != peekDirection) {
            // Cambió de lado (o es el primer movimiento): se abre la sección de ese lado
            removePeek()
            if (target != null) {
                peekView = callbacks.attachSection(target)
                if (peekView != null) {
                    peekIndex = target
                    peekDirection = direction
                }
            }
            if (peekView == null) peekDirection = direction
        }
        val peek = peekView
        if (peek == null || target == null) {
            // Sin sección a ese lado: se resiste (efecto elástico) para que se note el límite
            base.translationX = offset * 0.18f
            return
        }
        val clamped = offset.coerceIn(-width, width)
        base.translationX = clamped
        peek.translationX = clamped + direction * width
    }

    private fun settle(commit: Boolean, velocity: Float = 0f) {
        val base = baseView ?: run { removePeek(); return }
        val peek = peekView
        val index = peekIndex
        val width = container.width.toFloat()
        val ok = commit && peek != null && index != null
        val baseTarget = if (ok) -peekDirection * width else 0f
        val remaining = abs(baseTarget - base.translationX)
        // Más rápido cuanto más rápido se soltó, sin pasar de un cuarto de segundo
        val speed = velocity.coerceAtLeast(2200f * density)
        val duration = (remaining / speed * 1000f).roundToLong().coerceIn(120L, 260L)
        settling = true
        busyUntil = SystemClock.uptimeMillis() + duration + 200L
        val interpolator = DecelerateInterpolator(1.6f)
        if (peek != null) {
            peek.animate().cancel()
            peek.animate()
                .translationX(baseTarget + peekDirection * width)
                .setDuration(duration)
                .setInterpolator(interpolator)
                .start()
        }
        base.animate().cancel()
        base.animate()
            .translationX(baseTarget)
            .setDuration(duration)
            .setInterpolator(interpolator)
            .withEndAction {
                try {
                    if (ok) {
                        peek?.translationX = 0f
                        callbacks.commitSection(index!!)
                        clearPeekRefs()
                    } else {
                        base.translationX = 0f
                        removePeek()
                    }
                } finally {
                    baseView = null
                    settling = false
                }
            }
            .start()
    }

    private fun removePeek() {
        if (peekView != null) {
            peekView?.animate()?.cancel()
            callbacks.detachSection()
        }
        clearPeekRefs()
    }

    private fun clearPeekRefs() {
        peekView = null
        peekIndex = null
        peekDirection = 0
    }

    private fun shouldWatch(ev: MotionEvent): Boolean {
        if (!container.isShown || container.width == 0) return false
        if (!callbacks.canSwipeNow()) return false
        val x = ev.rawX
        val y = ev.rawY
        val screenWidth = container.rootView.width.toFloat()
        if (x < edgeExclusionPx || x > screenWidth - edgeExclusionPx) return false
        if (!isInside(container, x, y)) return false
        if (callbacks.overlayViews().any { it.isShown && isInside(it, x, y) }) return false
        return !touchesSideScroller(container, x, y)
    }

    /** ¿Hay bajo el dedo algo que ya usa el deslizamiento horizontal? */
    private fun touchesSideScroller(view: View, x: Float, y: Float): Boolean {
        if (!view.isShown || !isInside(view, x, y)) return false
        if (view !== container) {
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

    private val loc = IntArray(2)

    private fun isInside(view: View, x: Float, y: Float): Boolean {
        view.getLocationOnScreen(loc)
        val left = loc[0].toFloat()
        val top = loc[1].toFloat()
        return x >= left && x < left + view.width && y >= top && y < top + view.height
    }

    /** Deja todo en su sitio (al salir de la pantalla en medio de un gesto). */
    fun abort() {
        baseView?.animate()?.cancel()
        baseView?.translationX = 0f
        removePeek()
        baseView = null
        settling = false
        busyUntil = 0L
        resetGesture()
    }

    private fun resetGesture() {
        state = State.IDLE
        recycleTracker()
    }

    private fun recycleTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }
}
