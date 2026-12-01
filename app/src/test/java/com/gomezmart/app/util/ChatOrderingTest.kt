package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatOrderingTest {

    @Test
    fun horaDelServidor_seCalculaConElPuntoMedio() {
        // El teléfono va 10 min atrasado: servidor 10:10:00, teléfono 10:00:00 (ida y vuelta 200 ms)
        val offset = ServerClock.computeOffset(localBeforeMs = 1_000_000L, localAfterMs = 1_000_200L, serverMs = 1_600_100L)
        assertEquals(600_000L, offset)
    }

    @Test
    fun datosRaros_noSeAplican() {
        assertNull(ServerClock.computeOffset(1_000L, 900L, 5_000L))
        assertNull(ServerClock.computeOffset(1_000L, 1_100L, 0L))
        assertNull(ServerClock.computeOffset(0L, 10L, 30L * 24 * 60 * 60 * 1000L))
    }

    @Test
    fun mensajeSaliente_siempreDespuesDelUltimoDelChat() {
        // Teléfono con la hora atrasada respecto al último mensaje recibido
        assertEquals(5_001L, ChatRelayManager.nextOutgoingTimestamp(serverNow = 4_000L, lastMessageTime = 5_000L))
        assertEquals(9_000L, ChatRelayManager.nextOutgoingTimestamp(serverNow = 9_000L, lastMessageTime = 5_000L))
    }
}
