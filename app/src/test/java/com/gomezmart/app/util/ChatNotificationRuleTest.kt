package com.gomezmart.app.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatNotificationRuleTest {

    private fun notify(open: Boolean = false, muted: Boolean = false, status: String? = "DELIVERED", ts: Long = 100L, readAt: Long = 0L) =
        ChatRelayManager.shouldNotifyChat(open, muted, status, ts, readAt)

    @Test
    fun mensajeNuevoNoLeido_seNotifica() = assertTrue(notify())

    @Test
    fun chatAbierto_noSeNotifica() = assertFalse(notify(open = true))

    @Test
    fun chatSilenciado_noSeNotifica() = assertFalse(notify(muted = true))

    @Test
    fun yaLeidoEnOtroDispositivo_noSeNotifica() {
        assertFalse(notify(status = "READ"))
        assertFalse(notify(ts = 100L, readAt = 150L))
    }

    @Test
    fun mensajeAunNoDescargado_seNotifica() = assertTrue(notify(status = null, ts = 0L))
}
