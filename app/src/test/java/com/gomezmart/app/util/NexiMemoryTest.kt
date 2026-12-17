package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexiMemoryTest {

    @Test
    fun conversacionViejaSeOlvidaYSeLimitaElTamano() {
        val now = 100_000_000L
        val old = listOf(NexiMemory.Turn("user", "hola", now - NexiMemory.TURN_TTL_MS - 1))
        assertTrue(NexiMemory.trimTurns(old, now).isEmpty())
        val many = (1..40).map { NexiMemory.Turn("user", "m$it", now - 1000 + it) }
        val kept = NexiMemory.trimTurns(many, now)
        assertEquals(NexiMemory.MAX_TURNS, kept.size)
        assertEquals("m40", kept.last().text)
    }

    @Test
    fun notasSinDuplicadosYConLimite() {
        var notes = NexiMemory.mergeNote(emptyList(), "Proveedor de gaseosas: Backus")
        notes = NexiMemory.mergeNote(notes, "proveedor de GASEOSAS: backus")
        assertEquals(1, notes.size)
        repeat(30) { notes = NexiMemory.mergeNote(notes, "nota $it") }
        assertEquals(NexiMemory.MAX_NOTES, notes.size)
        assertEquals("nota 29", notes.last())
    }

    @Test
    fun olvidarPorPalabrasOTodo() {
        val notes = listOf("Proveedor de gaseosas: Backus", "A Juan siempre le fío", "Cierro a las 9 pm")
        assertEquals(2, NexiMemory.removeNotes(notes, "lo de Juan").size)
        assertEquals(2, NexiMemory.removeNotes(notes, "proveedor gaseosas").size)
        assertTrue(NexiMemory.removeNotes(notes, "todo").isEmpty())
        assertEquals(3, NexiMemory.removeNotes(notes, "xyz").size)
    }
}
