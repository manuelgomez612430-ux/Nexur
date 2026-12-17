package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexiSmartFeaturesTest {

    private val fmt: (Double) -> String = { "S/ " + String.format(java.util.Locale.ROOT, "%.2f", it) }

    @Test
    fun metaDelMesCalculaFaltanteYRitmo() {
        val t = NexiGoals.progressText(3000.0, 1000.0, 15, 30, "vendidos", fmt)
        assertTrue(t, t.contains("Llevas S/ 1000.00 vendidos (33 %)"))
        assertTrue(t, t.contains("por debajo del ritmo"))
        // Faltan 2000 en 16 días (15..30) = 125 por día.
        assertTrue(t, t.contains("S/ 125.00 por día en los 16 días"))
        val ok = NexiGoals.progressText(3000.0, 3200.0, 20, 30, "vendidos", fmt)
        assertTrue(ok, ok.startsWith("🎯 ¡Meta cumplida!"))
        val ritmo = NexiGoals.progressText(1000.0, 600.0, 10, 30, "cobrados", fmt)
        assertTrue(ritmo, ritmo.contains("buen ritmo"))
    }

    @Test
    fun horaDelCierreSeEntiendeEnVariasFormas() {
        assertEquals(21 to 0, NexiCloseReminder.parseTime("21:00"))
        assertEquals(21 to 30, NexiCloseReminder.parseTime("9:30 pm"))
        assertEquals(21 to 0, NexiCloseReminder.parseTime("a las 9 de la noche"))
        assertEquals(8 to 0, NexiCloseReminder.parseTime("8 am"))
        assertEquals(0 to 0, NexiCloseReminder.parseTime("12 am"))
        assertNull(NexiCloseReminder.parseTime("cuando quieras"))
        assertNull(NexiCloseReminder.parseTime("25:00"))
        assertEquals("09:05", NexiCloseReminder.label(9, 5))
    }

    @Test
    fun metaYPedidosSeRespondenSinIa() {
        assertEquals("meta", NexiToolbox.detectQuickIntent("PRODUCTS", "¿cómo voy con mi meta?")!!.first)
        assertEquals("meta", NexiToolbox.detectQuickIntent("LOANS", "cuanto me falta para la meta")!!.first)
        assertEquals("pedidos", NexiToolbox.detectQuickIntent("PRODUCTS", "¿tengo pedidos nuevos?")!!.first)
        assertEquals("resumen_dia", NexiToolbox.detectQuickIntent("PRODUCTS", "¿cómo voy hoy?")!!.first)
    }
}
