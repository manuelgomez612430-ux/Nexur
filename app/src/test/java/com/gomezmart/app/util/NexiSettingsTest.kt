package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NexiSettingsTest {

    private fun p(s: String) = NexiSettings.parse(NexiNameMatcher.normalize(s))

    @Test
    fun idiomaYMoneda() {
        assertEquals("lang:en", p("pon la app en inglés"))
        assertEquals("lang:en", p("cambia el idioma a ingles"))
        assertEquals("lang:es", p("quiero el idioma en español"))
        assertEquals("cur:PEN:PE", p("cambia la moneda a soles"))
        assertEquals("cur:USD:US", p("pon la moneda en dolares"))
        assertEquals("cur:MXN:MX", p("usa moneda de mexico"))
        assertEquals("open:currency", p("cambia la moneda"))
    }

    @Test
    fun sonidosYPantallas() {
        assertEquals("sound:off", p("quita los sonidos"))
        assertEquals("open:notifications", p("abre las notificaciones"))
        assertNull(p("cuanto vendi hoy"))
        assertNull(p("vende 2 gaseosas en soles"))
    }

    @Test
    fun monedaEnPantallas() {
        assertEquals("$ 0.00", CurrencyViewFixer.replaceSafe("S/ 0.00", "$"))
        assertEquals("Monto ($)", CurrencyViewFixer.replaceSafe("Monto (S/)", "$"))
        assertEquals("Tarifa $", CurrencyViewFixer.replaceSafe("Tarifa S/", "$"))
        assertEquals("Total: $ 0.00", CurrencyViewFixer.replaceSafe("Total: S/ 0.00", "$"))
        assertNull(CurrencyViewFixer.replaceSafe("S/ 25.00", "$"))
        assertNull(CurrencyViewFixer.replaceSafe("S/ 0.50", "$"))
    }
}
