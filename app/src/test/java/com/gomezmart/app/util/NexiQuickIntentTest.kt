package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NexiQuickIntentTest {

    private fun tool(type: String, msg: String) = NexiToolbox.detectQuickIntent(type, msg)

    @Test
    fun ventasDeHoyYAyerSeRespondenSinIa() {
        val hoy = tool("PRODUCTS", "¿Cuánto vendí hoy?")!!
        assertEquals("ventas", hoy.first)
        assertEquals("hoy", hoy.second.getValue("periodo"))
        assertEquals("ayer", tool("PRODUCTS", "cuanto vendi ayer")!!.second.getValue("periodo"))
        assertEquals("semana", tool("PRODUCTS", "resumen de ventas de la semana")!!.second.getValue("periodo"))
        assertEquals("stock_bajo", tool("PRODUCTS", "qué productos están agotados")!!.first)
        assertEquals("deudores", tool("PRODUCTS", "quién me debe")!!.first)
    }

    @Test
    fun ordenesVanALaIa() {
        assertNull(tool("PRODUCTS", "vende 2 coca cola"))
        assertNull(tool("PRODUCTS", "registra la venta de hoy"))
        assertNull(tool("LOANS", "cobra a Juan hoy"))
        assertNull(tool("PRODUCTS", "analiza por qué vendí menos hoy"))
    }

    @Test
    fun prestamosYHotel() {
        assertEquals("hoy", tool("LOANS", "¿a quién cobro hoy?")!!.second.getValue("tipo"))
        assertEquals("vencidos", tool("LOANS", "quiénes están atrasados")!!.second.getValue("tipo"))
        assertEquals("cartera", tool("LOANS", "cuánto tengo por cobrar")!!.first)
        assertEquals("ocupacion", tool("HOTEL", "¿cuántas habitaciones libres hay?")!!.first)
        val hab = tool("HOTEL", "¿cómo está la habitación 101?")!!
        assertEquals("habitacion", hab.first)
        assertEquals("101", hab.second.getValue("numero"))
    }
}
