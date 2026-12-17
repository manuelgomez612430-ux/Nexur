package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexiSkillsPlusTest {

    @Test
    fun precioSugeridoYOferta() {
        assertEquals(1.5, NexiSkillsPlus.suggestedPrice(1.05, 0.30), 0.001) // 1.05/0.7 = 1.5
        assertEquals(8.5, NexiSkillsPlus.promoPrice(10.0, 5.0), 0.001)
        assertEquals(9.4, NexiSkillsPlus.promoPrice(10.0, 9.0), 0.001) // no baja del costo + 5 %
    }

    @Test
    fun clienteQueDejoDeVenir() {
        val day = 24L * 60 * 60 * 1000
        val now = 100 * day
        assertTrue(NexiSkillsPlus.isAway(listOf(10 * day, 17 * day, 24 * day), now))
        assertFalse(NexiSkillsPlus.isAway(listOf(80 * day, 87 * day, 94 * day), now))
        assertFalse(NexiSkillsPlus.isAway(listOf(10 * day, 20 * day), now))
    }

    @Test
    fun tarifaYPrestamo() {
        assertEquals(15, NexiSkillsPlus.rateChange(0.95))
        assertEquals(0, NexiSkillsPlus.rateChange(0.5))
        assertEquals(-10, NexiSkillsPlus.rateChange(0.1))
        assertEquals(1500.0, NexiSkillsPlus.maxLoanFor(90, 1000.0, false), 0.001)
        assertEquals(0.0, NexiSkillsPlus.maxLoanFor(90, 1000.0, true), 0.001)
        assertEquals(0.0, NexiSkillsPlus.maxLoanFor(30, 1000.0, false), 0.001)
    }

    @Test
    fun accionesSinIa() {
        assertEquals("CLOSE_CASH", NexiIntentMatcher.matchAction("PRODUCTS", "cierra la caja")?.first)
        assertEquals("REMIND_DEBTORS", NexiIntentMatcher.matchAction("PRODUCTS", "recuerdales a todos los que me deben")?.first)
        assertEquals("off", NexiIntentMatcher.matchAction("HOTEL", "apaga los avisos")?.second)
        assertEquals("PROMOTE_IDLE", NexiIntentMatcher.matchAction("PRODUCTS", "armame una promo")?.first)
        assertEquals("resumen_semana", NexiToolbox.detectQuickIntent("PRODUCTS", "como me fue esta semana")?.first)
        assertEquals("evaluar_cliente", NexiToolbox.detectQuickIntent("LOANS", "cuanto le puedo prestar a juan perez")?.first)
        assertEquals("juan perez", NexiToolbox.detectQuickIntent("LOANS", "cuanto le puedo prestar a juan perez")?.second?.get("texto"))
    }
}
