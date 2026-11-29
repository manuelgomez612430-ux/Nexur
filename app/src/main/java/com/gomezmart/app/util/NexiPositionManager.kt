package com.gomezmart.app.util

import android.content.Context

/**
 * Gestor centralizado y unificado de coordenadas para el copiloto flotante Nexi.
 * Mantiene la posición en memoria RAM para sincronización instantánea (0ms)
 * y la persiste en SharedPreferences para perdurar de forma continua entre pantallas y sesiones.
 */
object NexiPositionManager {

    private const val PREFS_NAME = "NexiCompanionPosition"
    private const val KEY_POS_X = "pos_x"
    private const val KEY_POS_Y = "pos_y"

    @Volatile
    private var cachedX: Float = -1f
    @Volatile
    private var cachedY: Float = -1f

    fun getPosition(context: Context): Pair<Float, Float> {
        if (cachedX >= 0f && cachedY >= 0f) {
            return Pair(cachedX, cachedY)
        }

        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val sx = prefs.getFloat(KEY_POS_X, -1f)
            val sy = prefs.getFloat(KEY_POS_Y, -1f)
            if (sx >= 0f && sy >= 0f) {
                cachedX = sx
                cachedY = sy
                return Pair(sx, sy)
            }
        } catch (_: Exception) {}

        // Posición inicial predeterminada en caso de primera ejecución (borde izquierdo, altura cómoda)
        val metrics = context.resources.displayMetrics
        val density = metrics.density
        val defaultX = 16f * density
        val defaultY = metrics.heightPixels * 0.55f
        cachedX = defaultX
        cachedY = defaultY
        return Pair(defaultX, defaultY)
    }

    fun savePosition(context: Context, x: Float, y: Float) {
        if (x < 0f && y < 0f) return
        cachedX = x
        cachedY = y
        try {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .putFloat(KEY_POS_X, x)
                .putFloat(KEY_POS_Y, y)
                .apply()
        } catch (_: Exception) {}
    }

    fun clampPosition(x: Float, y: Float, parentWidth: Int, parentHeight: Int, viewWidth: Int, viewHeight: Int): Pair<Float, Float> {
        val maxX = (parentWidth - viewWidth).coerceAtLeast(0).toFloat()
        val maxY = (parentHeight - viewHeight).coerceAtLeast(0).toFloat()
        return Pair(x.coerceIn(0f, maxX), y.coerceIn(0f, maxY))
    }
}
