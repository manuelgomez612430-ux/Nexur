package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActiveSystemPolicyTest {

    @Test
    fun guardadoInstalado_seRespeta() {
        assertEquals("LOANS", ActiveSystemPolicy.resolve("LOANS", listOf("LOANS", "HOTEL")))
        assertEquals("HOTEL", ActiveSystemPolicy.resolve("hotel", listOf("HOTEL")))
    }

    @Test
    fun nadaInstalado_noSeAbreNingunSistema_nuncaProducts() {
        assertNull(ActiveSystemPolicy.resolve("PRODUCTS", emptyList()))
        assertNull(ActiveSystemPolicy.resolve("LOANS", emptyList()))
        assertNull(ActiveSystemPolicy.resolve(null, emptyList()))
        assertFalse(ActiveSystemPolicy.canOpenBusiness(emptyList()))
    }

    @Test
    fun guardadoNoInstalado_vaAOtroInstalado_noAlGuardado() {
        // El caso reportado: guardado PRODUCTS (sin instalar), solo Préstamos instalado
        assertEquals("LOANS", ActiveSystemPolicy.resolve("PRODUCTS", listOf("LOANS")))
        assertEquals("HOTEL", ActiveSystemPolicy.resolve("LOANS", listOf("HOTEL")))
    }

    @Test
    fun alElegirOtro_sePrefiereElQueTieneNegocioConfigurado() {
        assertEquals("LOANS", ActiveSystemPolicy.resolve(null, listOf("PRODUCTS", "LOANS"), configured = listOf("LOANS")))
        assertEquals("PRODUCTS", ActiveSystemPolicy.resolve(null, listOf("PRODUCTS", "LOANS")))
    }

    @Test
    fun configuradoPeroNoInstalado_noSeElige() {
        assertEquals("HOTEL", ActiveSystemPolicy.resolve(null, listOf("HOTEL"), configured = listOf("PRODUCTS")))
        assertNull(ActiveSystemPolicy.resolve("PRODUCTS", emptyList(), configured = listOf("PRODUCTS")))
    }

    @Test
    fun valoresRaros_seIgnoran() {
        assertEquals("", ActiveSystemPolicy.normalize("business_info"))
        assertNull(ActiveSystemPolicy.resolve("business", listOf("business_info")))
        assertTrue(ActiveSystemPolicy.canOpenBusiness(listOf("loans")))
    }
}
