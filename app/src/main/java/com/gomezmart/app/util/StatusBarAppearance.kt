package com.gomezmart.app.util

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.view.Window
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * Elige íconos claros u oscuros en la barra de estado según lo que realmente hay debajo.
 *
 * La app dibuja de borde a borde: el contenido de cada pestaña queda detrás de la hora y la batería.
 * MainActivity y BuyerHomeActivity fijaban íconos blancos para todas las pestañas, así que en las de fondo
 * claro (Inventario, Ajustes…) la hora y la batería casi no se veían.
 * Aquí se dibuja solo la franja de la barra de estado del contenido y se mide su luminosidad.
 */
object StatusBarAppearance {

    /** Luminosidad (0–1) a partir de la cual el fondo se considera claro y lleva íconos oscuros. */
    private const val LIGHT_BACKGROUND_THRESHOLD = 0.6

    /** Mide después del próximo layout (el contenido nuevo aún no está dibujado al cambiar de pestaña). */
    fun syncWithContent(window: Window, content: View) {
        content.post { runCatching { applyNow(window, content) } }
    }

    private fun applyNow(window: Window, content: View) {
        if (!content.isAttachedToWindow || content.width <= 0 || content.height <= 0) return
        val statusBarHeight = ViewCompat.getRootWindowInsets(content)
            ?.getInsets(WindowInsetsCompat.Type.statusBars())?.top
            ?.takeIf { it > 0 } ?: return

        val location = IntArray(2)
        content.getLocationInWindow(location)
        // Si el contenido empieza debajo de la barra de estado, no está detrás de ella: no se toca nada.
        if (location[1] >= statusBarHeight) return

        val luminance = sampleLuminance(content, statusBarHeight - location[1]) ?: return
        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars =
            luminance >= LIGHT_BACKGROUND_THRESHOLD
    }

    /** Dibuja la franja superior reducida (máx. 64 px de ancho) y devuelve su luminosidad media. */
    private fun sampleLuminance(view: View, stripHeightPx: Int): Double? {
        val sampleWidth = minOf(64, view.width)
        val sampleHeight = minOf(8, stripHeightPx.coerceAtLeast(1))
        val scaleX = sampleWidth.toFloat() / view.width
        val scaleY = sampleHeight.toFloat() / stripHeightPx.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(sampleWidth, sampleHeight, Bitmap.Config.ARGB_8888)
        return try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE) // fondo de ventana por defecto si el contenido es transparente
            canvas.scale(scaleX, scaleY)
            view.draw(canvas)
            var total = 0.0
            val pixels = IntArray(sampleWidth * sampleHeight)
            bitmap.getPixels(pixels, 0, sampleWidth, 0, 0, sampleWidth, sampleHeight)
            for (p in pixels) {
                total += (0.2126 * Color.red(p) + 0.7152 * Color.green(p) + 0.0722 * Color.blue(p)) / 255.0
            }
            total / pixels.size
        } catch (_: Throwable) {
            null
        } finally {
            bitmap.recycle()
        }
    }
}
