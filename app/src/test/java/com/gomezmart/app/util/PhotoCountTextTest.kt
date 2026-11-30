package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class PhotoCountTextTest {

    @Test
    fun tarjeta_muestraCuantasFotosTiene() {
        assertEquals("", PhotoCountText.available(0))
        assertEquals("", PhotoCountText.available(1))
        assertEquals("📷 3", PhotoCountText.available(3))
    }

    @Test
    fun galeria_muestraFotoActualDeTotal() {
        assertEquals("", PhotoCountText.pill(0, 1))
        assertEquals("📷 2/3", PhotoCountText.pill(1, 3))
        assertEquals("📷 3/3", PhotoCountText.pill(7, 3))
        assertEquals("Foto 2 de 3", PhotoCountText.description(1, 3))
        assertEquals("3 fotos", PhotoCountText.description(null, 3))
    }
}
