package com.gomezmart.app.util

import android.content.res.Configuration

/**
 * Ancho mínimo de diseño: las pantallas de la app se diseñaron y probaron en teléfonos de unos 392-411 dp de ancho.
 * En teléfonos más angostos (muchos modelos de 360 dp, o cualquiera con el "Tamaño de pantalla"
 * agrandado, que baja a 330 dp o menos) los textos se partían a mitad de palabra y los botones quedaban
 * aplastados.
 *
 * Si el ancho disponible es menor que [MIN_DESIGN_WIDTH_DP], se reduce la densidad (dpi) de la actividad
 * para que la app "vea" ese ancho mínimo: todo se dibuja con las mismas proporciones del diseño, solo un poco
 * más pequeño. Es lo mismo que ya se hace con el tamaño de letra (`fontScale = 1.0` en BaseActivity).
 * En teléfonos de [MIN_DESIGN_WIDTH_DP] dp o más no cambia nada.
 */
object DisplayScaleGuard {

    const val MIN_DESIGN_WIDTH_DP = 392

    data class Scaled(
        val densityDpi: Int,
        val screenWidthDp: Int,
        val screenHeightDp: Int,
        val smallestScreenWidthDp: Int
    )

    /** Cálculo puro (para tests). Devuelve null si no hace falta ajustar. */
    fun scaledFor(densityDpi: Int, screenWidthDp: Int, screenHeightDp: Int, smallestScreenWidthDp: Int): Scaled? {
        if (densityDpi <= 0 || screenWidthDp <= 0 || screenWidthDp >= MIN_DESIGN_WIDTH_DP) return null
        val factor = MIN_DESIGN_WIDTH_DP.toFloat() / screenWidthDp
        // Ancho físico en px = dp * dpi / 160: para tener más dp con los mismos px se baja el dpi en esa proporción.
        val newDensity = Math.round(densityDpi * screenWidthDp.toFloat() / MIN_DESIGN_WIDTH_DP)
        return Scaled(
            densityDpi = newDensity.coerceAtLeast(1),
            screenWidthDp = MIN_DESIGN_WIDTH_DP,
            screenHeightDp = Math.round(screenHeightDp * factor).coerceAtLeast(1),
            smallestScreenWidthDp = Math.round(smallestScreenWidthDp * factor).coerceAtLeast(1)
        )
    }

    /** Aplica el ajuste sobre una configuración (no hace nada si el ancho ya es suficiente). */
    fun apply(config: Configuration) {
        val scaled = scaledFor(
            config.densityDpi,
            config.screenWidthDp,
            config.screenHeightDp,
            config.smallestScreenWidthDp
        ) ?: return
        config.densityDpi = scaled.densityDpi
        config.screenWidthDp = scaled.screenWidthDp
        config.screenHeightDp = scaled.screenHeightDp
        config.smallestScreenWidthDp = scaled.smallestScreenWidthDp
    }
}
