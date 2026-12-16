package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class CurrencyManagerFormatTest {

    @Test
    fun `formatNumber drops unnecessary double zero for whole amounts`() {
        assertEquals("0", CurrencyManager.formatNumber(0.0))
        assertEquals("0", CurrencyManager.formatNumber(-0.0))
        assertEquals("0", CurrencyManager.formatNumber(-0.001))
        assertEquals("10", CurrencyManager.formatNumber(10.0))
        assertEquals("60", CurrencyManager.formatNumber(60.0))
        assertEquals("173", CurrencyManager.formatNumber(173.0))
        assertEquals("1381", CurrencyManager.formatNumber(1381.0))
        assertEquals("60", CurrencyManager.formatNumber(59.999))
        assertEquals("-60", CurrencyManager.formatNumber(-60.0))
    }

    @Test
    fun `formatNumber keeps two decimals when cents are non zero`() {
        assertEquals("10.50", CurrencyManager.formatNumber(10.5))
        assertEquals("10.25", CurrencyManager.formatNumber(10.25))
        assertEquals("0.05", CurrencyManager.formatNumber(0.05))
        assertEquals("-12.30", CurrencyManager.formatNumber(-12.3))
        assertEquals("99.99", CurrencyManager.formatNumber(99.99))
    }

    @Test
    fun `formatNumber handles non finite values safely`() {
        assertEquals("0", CurrencyManager.formatNumber(Double.NaN))
        assertEquals("0", CurrencyManager.formatNumber(Double.POSITIVE_INFINITY))
        assertEquals("0", CurrencyManager.formatNumber(Double.NEGATIVE_INFINITY))
    }

    @Test
    fun `formatNumberGrouped formats thousands without unnecessary decimals`() {
        assertEquals("0", CurrencyManager.formatNumberGrouped(0.0))
        assertEquals("1,381", CurrencyManager.formatNumberGrouped(1381.0))
        assertEquals("1,381.50", CurrencyManager.formatNumberGrouped(1381.5))
        assertEquals("12,500", CurrencyManager.formatNumberGrouped(12499.999))
        assertEquals("-2,450.25", CurrencyManager.formatNumberGrouped(-2450.25))
    }

    @Test
    fun `format applies currency symbol with integer rule`() {
        assertEquals("S/ 60", CurrencyManager.format(60.0, "S/"))
        assertEquals("S/ 173", CurrencyManager.format(173.0, "S/ "))
        assertEquals("S/ 1,381", CurrencyManager.format(1381.0, "S/"))
        assertEquals("S/ 1,500", CurrencyManager.format(1500.0, "S/"))
        assertEquals("S/ 1,999.99", CurrencyManager.format(1999.99, "S/"))
        assertEquals("S/ 49.90", CurrencyManager.format(49.9, "S/"))
        assertEquals("S/ 40", CurrencyManager.format(40.0, "S/"))
        assertEquals("S/ 1,250,000", CurrencyManager.format(1250000.0, "S/"))
        assertEquals("S/ 10.50", CurrencyManager.format(10.5, "S/"))
        assertEquals("$ 250", CurrencyManager.format(250.0, "$"))
        assertEquals("€ 45.90", CurrencyManager.format(45.9, "€"))
    }

    @Test
    fun `parseAmount reads back grouped amounts`() {
        assertEquals(1500.0, CurrencyManager.parseAmount("S/ 1,500"), 0.0001)
        assertEquals(1999.99, CurrencyManager.parseAmount("S/ 1,999.99"), 0.0001)
        assertEquals(-1500.0, CurrencyManager.parseAmount("- S/1,500"), 0.0001)
        assertEquals(49.9, CurrencyManager.parseAmount("49.90"), 0.0001)
    }
}
