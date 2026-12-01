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
 * más pequeño. El tamaño de letra se limita aparte (ver [normalize]).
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

    /** Límites del tamaño de letra del sistema dentro de la app (respeta algo de accesibilidad sin descuadrar). */
    const val MIN_FONT_SCALE = 0.85f
    const val MAX_FONT_SCALE = 1.15f

    fun clampFontScale(systemFontScale: Float): Float =
        if (systemFontScale.isNaN() || systemFontScale <= 0f) 1.0f
        else systemFontScale.coerceIn(MIN_FONT_SCALE, MAX_FONT_SCALE)

    /**
     * Quita el "Tamaño de pantalla" del sistema: vuelve a la densidad de fábrica del teléfono
     * (`DENSITY_DEVICE_STABLE`) y recalcula los anchos en dp con los mismos píxeles. Cálculo puro (para tests);
     * devuelve null si la densidad ya es la de fábrica o los datos no sirven.
     */
    fun stableFor(densityDpi: Int, stableDpi: Int, screenWidthDp: Int, screenHeightDp: Int, smallestScreenWidthDp: Int): Scaled? {
        if (densityDpi <= 0 || stableDpi <= 0 || densityDpi == stableDpi || screenWidthDp <= 0) return null
        val factor = densityDpi.toFloat() / stableDpi
        return Scaled(
            densityDpi = stableDpi,
            screenWidthDp = Math.round(screenWidthDp * factor).coerceAtLeast(1),
            screenHeightDp = Math.round(screenHeightDp * factor).coerceAtLeast(1),
            smallestScreenWidthDp = Math.round(smallestScreenWidthDp * factor).coerceAtLeast(1)
        )
    }

    /**
     * Configuración de pantalla de toda la app: letra del sistema limitada a [MIN_FONT_SCALE]–[MAX_FONT_SCALE],
     * densidad de fábrica (sin el "Tamaño de pantalla" agrandado) y, si aun así el teléfono es angosto,
     * el ancho mínimo de diseño ([apply]). Los campos sin definir (0, como en configuraciones parciales) no se tocan.
     */
    fun normalize(config: Configuration, stableDpi: Int) {
        if (config.fontScale > 0f) config.fontScale = clampFontScale(config.fontScale)
        stableFor(config.densityDpi, stableDpi, config.screenWidthDp, config.screenHeightDp, config.smallestScreenWidthDp)?.let {
            config.densityDpi = it.densityDpi
            config.screenWidthDp = it.screenWidthDp
            config.screenHeightDp = it.screenHeightDp
            config.smallestScreenWidthDp = it.smallestScreenWidthDp
        }
        apply(config)
    }

    /** Densidad de fábrica del teléfono (antes de "Tamaño de pantalla"); 0 si no se conoce. */
    fun deviceStableDensity(): Int =
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
            android.util.DisplayMetrics.DENSITY_DEVICE_STABLE
        } else 0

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
