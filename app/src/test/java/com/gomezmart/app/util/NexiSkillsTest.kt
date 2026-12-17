package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class NexiSkillsTest {

    @Test
    fun restock_pideParaDosSemanasSegunRitmo() {
        // 28 unidades en 14 días = 2 por día; tiene 3 → 2*14-3 = 25
        val l = NexiSkills.suggestRestock(stock = 3, unitsSold = 28, windowDays = 14)
        assertNotNull(l)
        assertEquals(25, l!!.suggested)
        assertEquals(1.5, l.daysLeft!!, 0.001)
    }

    @Test
    fun restock_noPideSiAlcanza() {
        assertNull(NexiSkills.suggestRestock(stock = 100, unitsSold = 14, windowDays = 14))
        assertNull(NexiSkills.suggestRestock(stock = 20, unitsSold = 0, windowDays = 14))
    }

    @Test
    fun puntaje_puntualYAtrasado() {
        assertEquals(100, NexiSkills.punctualityScore(10, 10, 0, 0))
        assertEquals(100, NexiSkills.punctualityScore(0, 0, 0, 0))
        val late = NexiSkills.punctualityScore(10, 7, 3, 20)
        assertEquals(35, late) // 70 - 15 - 20
        assertEquals("Riesgoso", NexiSkills.scoreLabel(late))
        assertEquals(0, NexiSkills.punctualityScore(4, 0, 4, 90))
    }

    @Test
    fun promedioPorDiaDeLaSemana() {
        val lunes = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 14, 0, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
        val week = 7L * 24 * 60 * 60 * 1000
        val avg = NexiSkills.weekdayAverages(mapOf(lunes to 100.0, lunes - week to 300.0), weeks = 4)
        assertEquals(100.0, avg[Calendar.MONDAY]!!, 0.001)
        assertEquals(0.0, avg[Calendar.TUESDAY]!!, 0.001)
    }

    @Test
    fun tipoDeTareaSegunTexto() {
        assertEquals("CLEANING", NexiSkills.guessTaskKind("HOTEL", "Limpiar la 204"))
        assertEquals("MAINTENANCE", NexiSkills.guessTaskKind("HOTEL", "Arreglar la ducha de la 101"))
        assertEquals("RESTOCK", NexiSkills.guessTaskKind("PRODUCTS", "Reponer las gaseosas"))
        assertEquals("COLLECTION", NexiSkills.guessTaskKind("LOANS", "Cobrar a Pedro hoy"))
        assertTrue(NexiSkills.guessTaskKind("PRODUCTS", "Barrer la entrada") == "GENERAL")
    }
}
