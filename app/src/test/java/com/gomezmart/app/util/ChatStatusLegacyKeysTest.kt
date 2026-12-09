package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatStatusLegacyKeysTest {

    @Test
    fun detectaClavesPlanasHeredadas() {
        val keys = listOf(
            "participants", "lastReadAt", "lastDeliveredAt", "requestStatus",
            "lastReadAt.LZp8", "lastDeliveredAt.LZp8", "participantTitles.cx", "typingAt.cx"
        )
        assertEquals(
            listOf("lastDeliveredAt.LZp8", "lastReadAt.LZp8", "participantTitles.cx", "typingAt.cx"),
            ChatRelayManager.legacyFlatStatusKeys(keys)
        )
    }

    @Test
    fun documentoLimpio_noSeToca() {
        assertTrue(ChatRelayManager.legacyFlatStatusKeys(listOf("participants", "lastReadAt", "typingAt")).isEmpty())
    }

    @Test
    fun noBorraCamposAjenosConPunto() {
        // Solo campos de mapas conocidos: nunca otros datos que casualmente lleven punto.
        assertTrue(ChatRelayManager.legacyFlatStatusKeys(listOf("otro.campo", ".raro")).isEmpty())
    }
}

class ChatListenerRetryTest {
    @Test
    fun esperaCreceHastaUnMinuto() {
        assertEquals(2_000L, ChatRelayManager.listenerRetryDelayMs(0))
        assertEquals(4_000L, ChatRelayManager.listenerRetryDelayMs(1))
        assertEquals(60_000L, ChatRelayManager.listenerRetryDelayMs(5))
        assertEquals(60_000L, ChatRelayManager.listenerRetryDelayMs(40))
    }

    @Test
    fun motivoDeFotoNoSubida() {
        assertTrue(ChatRelayManager.describeSendFailure("IMAGE_UPLOAD").contains("foto"))
    }
}
