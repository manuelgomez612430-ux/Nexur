package com.gomezmart.app.pos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PosChangeCalculatorTest {

    @Test
    fun calculate_blankInputCountsAsExactAndSufficient() {
        val res = PosChangeCalculator.calculate(total = 13.50, received = null)
        assertTrue(res.isExact)
        assertTrue(res.isSufficient)
        assertEquals(0.0, res.change, 0.001)
        assertEquals(0.0, res.missing, 0.001)
    }

    @Test
    fun calculate_positiveChangeAndInsufficientAmount() {
        val withChange = PosChangeCalculator.calculate(total = 13.50, received = 20.0)
        assertFalse(withChange.isExact)
        assertTrue(withChange.isSufficient)
        assertEquals(6.50, withChange.change, 0.001)
        assertEquals(0.0, withChange.missing, 0.001)

        val short = PosChangeCalculator.calculate(total = 13.50, received = 10.0)
        assertFalse(short.isExact)
        assertFalse(short.isSufficient)
        assertEquals(0.0, short.change, 0.001)
        assertEquals(3.50, short.missing, 0.001)
    }

    @Test
    fun suggestQuickAmounts_startsWithExactAndReturnsAscendingBills() {
        val suggestions = PosChangeCalculator.suggestQuickAmounts(13.50)
        assertTrue(suggestions.isNotEmpty())
        assertEquals(13.50, suggestions.first(), 0.001)
        assertTrue(suggestions.contains(20.0))
        assertTrue(suggestions.contains(50.0))
        assertEquals(suggestions.drop(1), suggestions.drop(1).sorted())
    }
}
