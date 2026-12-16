package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar

class NexiLoanOperationsTest {

    @Test
    fun frecuenciaDichaEnPalabras() {
        assertEquals("DAILY", NexiLoanOperations.normalizeFrequency("diario"))
        assertEquals("WEEKLY", NexiLoanOperations.normalizeFrequency("Semanal"))
        assertEquals("MONTHLY", NexiLoanOperations.normalizeFrequency("mensual"))
        assertEquals("NONE", NexiLoanOperations.normalizeFrequency("un solo pago"))
        assertEquals("DAILY", NexiLoanOperations.normalizeFrequency(null))
    }

    @Test
    fun primeraCuotaSegunFrecuencia() {
        val now = Calendar.getInstance().apply { set(2026, Calendar.JANUARY, 31, 10, 0) }.timeInMillis
        fun day(ms: Long) = Calendar.getInstance().apply { timeInMillis = ms }.let { it.get(Calendar.MONTH) to it.get(Calendar.DAY_OF_MONTH) }
        assertEquals(Calendar.FEBRUARY to 1, day(NexiLoanOperations.firstDueDate("DAILY", now)))
        assertEquals(Calendar.FEBRUARY to 7, day(NexiLoanOperations.firstDueDate("WEEKLY", now)))
        assertEquals(Calendar.FEBRUARY to 28, day(NexiLoanOperations.firstDueDate("MONTHLY", now)))
    }
}
