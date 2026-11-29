package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketplaceGridOrganizerTest {

    private data class Card(val id: Int, val portrait: Boolean)

    @Test
    fun `conserva todos los elementos y el orden dentro de cada formato`() {
        val input = (1..12).map { Card(it, portrait = it % 3 == 0) }
        val out = MarketplaceGridOrganizer.arrange(input) { it.portrait }
        assertEquals(input.toSet(), out.toSet())
        assertEquals(input.filter { it.portrait }, out.filter { it.portrait })
        assertEquals(input.filterNot { it.portrait }, out.filterNot { it.portrait })
    }

    @Test
    fun `intercala verticales aunque lleguen todas juntas al final`() {
        val input = (1..6).map { Card(it, false) } + (7..10).map { Card(it, true) }
        val out = MarketplaceGridOrganizer.arrange(input) { it.portrait }
        val firstPortrait = out.indexOfFirst { it.portrait }
        assertTrue("la primera vertical debe aparecer pronto, fue $firstPortrait", firstPortrait in 0..3)
    }

    @Test
    fun `es determinista y estable al paginar`() {
        val input = (1..20).map { Card(it, it % 4 == 1) }
        val a = MarketplaceGridOrganizer.arrange(input) { it.portrait }
        val b = MarketplaceGridOrganizer.arrange(input) { it.portrait }
        assertEquals(a, b)
    }

    @Test
    fun `lista de un solo formato queda igual`() {
        val input = (1..5).map { Card(it, false) }
        assertEquals(input, MarketplaceGridOrganizer.arrange(input) { it.portrait })
    }
}
