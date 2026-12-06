package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExchangeRatesTest {

    private val table = mapOf("USD" to 1.0, "PEN" to 4.0, "MXN" to 20.0)

    @Test
    fun `convierte usando la base USD`() {
        assertEquals(25.0, ExchangeRates.convert(100.0, "PEN", "USD", table)!!, 1e-9)
        assertEquals(500.0, ExchangeRates.convert(100.0, "PEN", "MXN", table)!!, 1e-9)
        assertEquals(7.0, ExchangeRates.convert(7.0, "mxn", "MXN", table)!!, 1e-9)
    }

    @Test
    fun `sin tasa no inventa conversion`() {
        assertNull(ExchangeRates.convert(10.0, "XXX", "USD", table))
    }

    @Test
    fun `parseRates descarta basura y exige USD igual a 1`() {
        val parsed = ExchangeRates.parseRates(mapOf("USD" to 1, "PEN" to 3.5, "b4d" to 2, "MXN" to -1, "EUR" to "x"))
        assertEquals(setOf("USD", "PEN"), parsed.keys)
        assertTrue(ExchangeRates.parseRates(mapOf("PEN" to 3.5)).isEmpty())
    }

    @Test
    fun `monedas que comparten codigo se distinguen por pais`() {
        assertEquals("EC", CurrencyManager.findByCodeAndCountry("USD", "EC").countryCode)
        assertEquals("US", CurrencyManager.findByCodeAndCountry("USD", null).countryCode)
        assertEquals("MX$", CurrencyManager.intlSymbolFor("mxn"))
        assertEquals("GBP", CurrencyManager.intlSymbolFor("GBP"))
    }
}
