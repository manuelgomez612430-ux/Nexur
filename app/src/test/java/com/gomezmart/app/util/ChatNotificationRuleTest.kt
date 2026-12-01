package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatNotificationRuleTest {

    private fun notify(open: Boolean = false, muted: Boolean = false, status: String? = "DELIVERED") =
        ChatRelayManager.shouldNotifyChat(open, muted, status)

    @Test
    fun mensajeNuevoNoLeido_seNotifica() = assertTrue(notify())

    @Test
    fun chatAbierto_noSeNotifica() = assertFalse(notify(open = true))

    @Test
    fun chatSilenciado_noSeNotifica() = assertFalse(notify(muted = true))

    @Test
    fun yaLeido_noSeNotifica() = assertFalse(notify(status = "READ"))

    @Test
    fun mensajeAunNoDescargado_seNotifica() = assertTrue(notify(status = null))

    @Test
    fun relojAdelantado_noDescartaLosMensajesNuevos() {
        // Este teléfono leyó el chat "a las 150" según su reloj adelantado; el mensaje nuevo llega con la hora
        // del emisor (100). Antes quedaba como leído y sin aviso; ahora llega como entregado y avisa.
        val state = ChatRelayManager.incomingMessageReadState(isChatOpen = false, existingReadByMe = 150L, messageTimestamp = 100L)
        assertEquals("DELIVERED", state.status)
        assertTrue(state.countsAsUnread)
        assertEquals(150L, state.nextReadByMeAt)
        assertTrue(notify(status = state.status))
    }

    @Test
    fun conElChatAbierto_llegaLeido() {
        val state = ChatRelayManager.incomingMessageReadState(isChatOpen = true, existingReadByMe = 50L, messageTimestamp = 100L)
        assertEquals("READ", state.status)
        assertFalse(state.countsAsUnread)
        assertEquals(100L, state.nextReadByMeAt)
    }

    @Test
    fun alLeer_elPunteroEsLaHoraDelUltimoMensaje_noLaDelTelefono() {
        assertEquals(100L, ChatRelayManager.readPointerAfterReading(100L))
        assertEquals(0L, ChatRelayManager.readPointerAfterReading(0L))
    }
}
