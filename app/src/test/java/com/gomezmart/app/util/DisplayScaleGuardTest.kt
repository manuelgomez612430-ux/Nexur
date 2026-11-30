package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DisplayScaleGuardTest {

    @Test
    fun telefonoAncho_noSeTocaNada() {
        assertNull(DisplayScaleGuard.scaledFor(densityDpi = 420, screenWidthDp = 411, screenHeightDp = 914, smallestScreenWidthDp = 411))
        assertNull(DisplayScaleGuard.scaledFor(420, DisplayScaleGuard.MIN_DESIGN_WIDTH_DP, 800, DisplayScaleGuard.MIN_DESIGN_WIDTH_DP))
    }

    @Test
    fun pantallaAgrandada_seVeComoElAnchoDeDiseno() {
        // 1080 px de ancho con "Tamaño de pantalla" grande: 520 dpi → 332 dp.
        val s = DisplayScaleGuard.scaledFor(densityDpi = 520, screenWidthDp = 332, screenHeightDp = 738, smallestScreenWidthDp = 332)!!
        assertEquals(392, s.screenWidthDp)
        // Mismos píxeles físicos: 332 dp × 520 dpi = 392 dp × nuevo dpi.
        assertEquals(440, s.densityDpi)
        // Más dp también en alto (todo un poco más pequeño, mismas proporciones).
        assertEquals(871, s.screenHeightDp)
        assertEquals(392, s.smallestScreenWidthDp)
    }

    @Test
    fun telefonoDe360dp_seAjustaPoco() {
        val s = DisplayScaleGuard.scaledFor(densityDpi = 480, screenWidthDp = 360, screenHeightDp = 780, smallestScreenWidthDp = 360)!!
        assertEquals(392, s.screenWidthDp)
        assertEquals(441, s.densityDpi) // ~8 % más pequeño
    }

    @Test
    fun valoresInvalidos_noSeTocan() {
        assertNull(DisplayScaleGuard.scaledFor(0, 300, 600, 300))
        assertNull(DisplayScaleGuard.scaledFor(420, 0, 600, 0))
    }
}
