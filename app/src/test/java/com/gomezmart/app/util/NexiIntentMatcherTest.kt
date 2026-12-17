package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NexiIntentMatcherTest {

    private fun tool(type: String, text: String) = NexiToolbox.detectQuickIntent(type, text)?.first

    @Test
    fun entiendeFaltasYJerga() {
        assertEquals("ventas", tool("PRODUCTS", "cuanto bendi oy"))
        assertEquals("stock_bajo", tool("PRODUCTS", "q productos se estan agotando"))
        assertEquals("deudores", tool("PRODUCTS", "kien me debe plata"))
        assertEquals("ocupacion", tool("HOTEL", "ay cuartos libres?"))
        assertEquals("cobros", tool("LOANS", "quienes estan atrasados"))
        assertEquals("pedido_proveedor", tool("PRODUCTS", "q le pido al proveedor"))
    }

    @Test
    fun lasOrdenesVanALaIa() {
        assertNull(tool("PRODUCTS", "vende 2 gaseosas a juan"))
        assertNull(tool("PRODUCTS", "recuerdales a los que me deben"))
        assertNull(tool("HOTEL", "reserva la 204 para mañana"))
    }

    @Test
    fun siDudaNoDecide() {
        assertNull(NexiIntentMatcher.match("PRODUCTS", "deudores y pedidos del mercado nuevos"))
    }
}
