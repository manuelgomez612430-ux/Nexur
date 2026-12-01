package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatListMergeTest {

    private data class M(val id: String, val ts: Long, val status: String)

    private fun merge(db: List<M>, temps: List<M> = emptyList()) = ChatListMerge.merge(db, temps) { it.id }

    @Test
    fun alConfirmarse_seVeElEstadoNuevo_noElReloj() {
        val out = merge(listOf(M("a", 1, "SENT")), temps = emptyList())
        assertEquals("SENT", out.single().status)
    }

    @Test
    fun variosSeguidos_quedanEnOrdenDeEnvio() {
        // Envío de a, b, c en el mismo minuto: la base los trae en orden y con su estado actual
        val db = listOf(M("old", 0, "READ"), M("a", 10, "SENT"), M("b", 11, "SENT"), M("c", 12, "PENDING"))
        assertEquals(listOf("old", "a", "b", "c"), merge(db).map { it.id })
    }

    @Test
    fun temporalesDeLaPantalla_alFinal_ySinDuplicar() {
        val db = listOf(M("a", 10, "SENT"))
        val temps = listOf(M("a", 10, "UPLOADING"), M("foto", 11, "UPLOADING"))
        assertEquals(listOf("a" to "SENT", "foto" to "UPLOADING"), merge(db, temps).map { it.id to it.status })
    }
}
