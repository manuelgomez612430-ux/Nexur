package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketplaceGridOrganizerTest {

    private data class Card(val id: Int, val landscape: Boolean)

    @Test
    fun `conserva todos los elementos y el orden dentro de cada formato`() {
        val input = (1..12).map { Card(it, landscape = it % 3 == 0) }
        val out = MarketplaceGridOrganizer.arrange(input) { it.landscape }
        assertEquals(input.toSet(), out.toSet())
        assertEquals(input.filter { it.landscape }, out.filter { it.landscape })
        assertEquals(input.filterNot { it.landscape }, out.filterNot { it.landscape })
    }

    @Test
    fun `intercala horizontales aunque lleguen todas juntas al final`() {
        val input = (1..6).map { Card(it, false) } + (7..10).map { Card(it, true) }
        val out = MarketplaceGridOrganizer.arrange(input) { it.landscape }
        val firstPortrait = out.indexOfFirst { it.landscape }
        assertTrue("la primera horizontal debe aparecer pronto, fue $firstPortrait", firstPortrait in 0..3)
    }

    @Test
    fun `es determinista y estable al paginar`() {
        val input = (1..20).map { Card(it, it % 4 == 1) }
        val a = MarketplaceGridOrganizer.arrange(input) { it.landscape }
        val b = MarketplaceGridOrganizer.arrange(input) { it.landscape }
        assertEquals(a, b)
    }

    @Test
    fun `lista de un solo formato queda igual`() {
        val input = (1..5).map { Card(it, false) }
        assertEquals(input, MarketplaceGridOrganizer.arrange(input) { it.landscape })
    }

    @Test
    fun `equilibra columnas con tarjetas horizontales mas bajas`() {
        val input = (1..12).map { Card(it, landscape = it % 2 == 0) }
        val out = MarketplaceGridOrganizer.arrange(input) { it.landscape }
        val heights = doubleArrayOf(0.0, 0.0)
        out.forEach { c ->
            val col = if (heights[0] <= heights[1]) 0 else 1
            heights[col] += if (c.landscape) 9.0 / 16.0 else 1.0
        }
        assertTrue("columnas desbalanceadas: ${heights.toList()}", kotlin.math.abs(heights[0] - heights[1]) <= 1.0)
    }
}
