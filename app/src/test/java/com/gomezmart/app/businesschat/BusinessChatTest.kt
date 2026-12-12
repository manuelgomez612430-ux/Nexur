package com.gomezmart.app.businesschat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BusinessChatTest {

    private fun t(
        id: String, at: Long, side: String = BusinessChat.SIDE_CUSTOMER, status: String = "OPEN",
        assigned: String = "", assignedName: String = "", source: String = "PAGE", order: String = "", type: String = "PRODUCTS"
    ) = BizThread("own", id, "Cliente $id", "", type, "hola", at, side, 1, status, assigned, assignedName, source, order)

    @Test
    fun mismaReglaQueElServidorParaMoverPedidosAlNegocio() {
        assertTrue(BusinessChat.isBusinessBoundPending("own", "cus", "own", "ORDER_ALERT", ""))
        assertTrue(BusinessChat.isBusinessBoundPending("own", "cus", "own", "TEXT", ""))
        assertFalse(BusinessChat.isBusinessBoundPending("own", "cus", "", "TEXT", ""))
        assertFalse(BusinessChat.isBusinessBoundPending("own", "cus", "otra", "ORDER_ALERT", ""))
        assertFalse(BusinessChat.isBusinessBoundPending("own", "cus", "own", "REACTION", ""))
        assertFalse(BusinessChat.isBusinessBoundPending("own", "cus", "own", "MESSAGE_EDIT", ""))
        assertFalse(BusinessChat.isBusinessBoundPending("own", "own", "own", "TEXT", ""))
        assertFalse(BusinessChat.isBusinessBoundPending("cus", "own", "own", "TEXT", "BUSINESS"))
    }

    @Test
    fun filtrosSinResponderMiosTerminados() {
        val all = listOf(
            t("a", 10),
            t("b", 30, side = BusinessChat.SIDE_BUSINESS, assigned = "yo"),
            t("c", 20, assigned = "yo"),
            t("d", 40, status = "DONE", assigned = "yo")
        )
        assertEquals(listOf("c", "a"), BusinessChat.filterThreads(all, BusinessChat.Filter.UNANSWERED, "yo").map { it.customerUid })
        assertEquals(listOf("c", "b"), BusinessChat.filterThreads(all, BusinessChat.Filter.MINE, "yo").map { it.customerUid })
        assertEquals(listOf("d"), BusinessChat.filterThreads(all, BusinessChat.Filter.DONE, "yo").map { it.customerUid })
        // Todos: primero los que esperan respuesta
        assertEquals(listOf("c", "a", "d", "b"), BusinessChat.filterThreads(all, BusinessChat.Filter.ALL, "yo").map { it.customerUid })
        assertEquals(2, BusinessChat.countUnanswered(all))
    }

    @Test
    fun etiquetasDeQuienAtiendeYOrigen() {
        assertEquals("Sin asignar", BusinessChat.assigneeLabel(t("a", 1), "yo"))
        assertEquals("Atiendes tú", BusinessChat.assigneeLabel(t("a", 1, assigned = "yo"), "yo"))
        assertEquals("Atiende Luis", BusinessChat.assigneeLabel(t("a", 1, assigned = "l", assignedName = "Luis"), "yo"))
        assertEquals("Terminado · Luis", BusinessChat.assigneeLabel(t("a", 1, status = "DONE", assigned = "l", assignedName = "Luis"), "yo"))
        assertEquals("Pedido", BusinessChat.sourceLabel(t("a", 1, order = "o1")))
        assertEquals("Reserva", BusinessChat.sourceLabel(t("a", 1, source = "ORDER", type = "HOTEL")))
        assertEquals("Producto", BusinessChat.sourceLabel(t("a", 1, source = "PRODUCT")))
        assertEquals("Pregunta", BusinessChat.sourceLabel(t("a", 1)))
    }

    @Test
    fun chatDelNegocioSoloConElSistemaPublicadoEnElMercado() {
        // El Mercado dice publicado o no
        assertTrue(BusinessChat.decidePublished(fromMarket = true, localOwnerFlag = null))
        assertFalse(BusinessChat.decidePublished(fromMarket = false, localOwnerFlag = null))
        // El dueño acaba de despublicar en este teléfono: se apaga aunque el Mercado aún no se entere
        assertFalse(BusinessChat.decidePublished(fromMarket = true, localOwnerFlag = false))
        // Sin dato del Mercado, vale el interruptor del dueño; sin nada, apagado
        assertTrue(BusinessChat.decidePublished(fromMarket = null, localOwnerFlag = true))
        assertFalse(BusinessChat.decidePublished(fromMarket = null, localOwnerFlag = null))
        // Lo que diga el Mercado gana sobre un interruptor local encendido (p. ej. página sin nombre)
        assertFalse(BusinessChat.decidePublished(fromMarket = false, localOwnerFlag = true))
    }
}
