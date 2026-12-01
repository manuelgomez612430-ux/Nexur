package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatDeletionTombstonesTest {

    private data class Msg(val ts: Long)

    @Test
    fun chatBorrado_noVuelveNingunMensajeAnterior() {
        val map = mutableMapOf("ana" to mutableListOf(Msg(10), Msg(20)), "beto" to mutableListOf(Msg(5)))
        val emptied = ChatDeletionTombstones.filterDeleted(map, mapOf("ana" to 30L)) { it.ts }
        assertEquals(setOf("ana"), emptied)
        assertTrue(map["ana"]!!.isEmpty())
        assertEquals(1, map["beto"]!!.size)
    }

    @Test
    fun mensajesNuevosDespuesDeBorrar_siAparecen() {
        val map = mutableMapOf("ana" to mutableListOf(Msg(10), Msg(40)))
        val emptied = ChatDeletionTombstones.filterDeleted(map, mapOf("ana" to 30L)) { it.ts }
        assertTrue(emptied.isEmpty())
        assertEquals(listOf(Msg(40)), map["ana"])
    }
}
