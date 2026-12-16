package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexiNameMatcherTest {

    private val products = listOf("Coca Cola 500 ml", "Coca Cola 1 L", "Inca Kola 500 ml", "Pan francés", "Panetón")

    @Test
    fun nombreExacto_ganaSinAmbiguedad() {
        val m = NexiNameMatcher.match("coca cola 1 l", products) { it }
        assertEquals("Coca Cola 1 L", m.unique)
    }

    @Test
    fun dosParecidos_esAmbiguoYNoSeActua() {
        // Antes se tomaba el primero que contenía el texto y se vendía el producto equivocado.
        val m = NexiNameMatcher.match("coca cola", products) { it }
        assertTrue(m.ambiguous)
        assertNull(m.unique)
        assertEquals(2, m.ranked.size)
    }

    @Test
    fun ignoraTildesYMayusculas() {
        assertEquals("Pan francés", NexiNameMatcher.match("PAN FRANCES", products) { it }.unique)
    }

    @Test
    fun palabrasEnOtroOrden() {
        assertEquals("Inca Kola 500 ml", NexiNameMatcher.match("kola inca", products) { it }.unique)
    }

    @Test
    fun sinCoincidencias() {
        val m = NexiNameMatcher.match("leche", products) { it }
        assertNull(m.best)
        assertFalse(m.ambiguous)
        assertTrue(NexiNameMatcher.askMessage("leche", m, "producto") { it }.contains("No encontré"))
    }

    @Test
    fun respuestaQueAfirmaAlgoNoHecho_seReemplaza() {
        assertTrue(NexiAiAgent.notDoneReply("Listo, registré la venta de 2 Coca Cola").startsWith("No pude"))
        assertEquals("¿Qué producto quieres vender?", NexiAiAgent.notDoneReply("¿Qué producto quieres vender?"))
    }
}
