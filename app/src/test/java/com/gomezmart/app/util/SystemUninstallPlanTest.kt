package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemUninstallPlanTest {

    @Test
    fun desinstalarElActivo_conOtroInstalado_pasaAlOtro_noAlMercado() {
        val r = SystemUninstallPlan.plan("LOANS", savedActive = "LOANS", remainingInstalled = listOf("HOTEL"))
        assertEquals("HOTEL", r.newActive)
        assertFalse(r.goToMarket)
    }

    @Test
    fun desinstalarElUltimo_vaAlMercado_sinSistemaActivo() {
        val r = SystemUninstallPlan.plan("LOANS", savedActive = "LOANS", remainingInstalled = emptyList())
        assertNull(r.newActive)
        assertTrue(r.goToMarket)
    }

    @Test
    fun aunqueElTelefonoSigaReportandoloInstalado_nuncaQuedaActivo() {
        // Play quita el archivo más tarde (desinstalación diferida): no debe volver a elegirse
        val r = SystemUninstallPlan.plan("LOANS", savedActive = "LOANS", remainingInstalled = listOf("LOANS"))
        assertNull(r.newActive)
        assertTrue(r.goToMarket)
    }

    @Test
    fun desinstalarOtro_noCambiaElActivo() {
        val r = SystemUninstallPlan.plan("HOTEL", savedActive = "LOANS", remainingInstalled = listOf("LOANS"))
        assertEquals("LOANS", r.newActive)
        assertNull("la nube no se toca si no figuraba el desinstalado", r.cloudActiveBusinessType)
    }

    @Test
    fun seQuitaDelOrdenRecienteYDeLasBienvenidas() {
        val r = SystemUninstallPlan.plan(
            "HOTEL", savedActive = "HOTEL", remainingInstalled = listOf("PRODUCTS"),
            recentOrder = listOf("HOTEL", "PRODUCTS", "LOANS")
        )
        assertEquals(listOf("PRODUCTS", "LOANS"), r.recentOrder)
        assertEquals(listOf("is_exploring_HOTEL"), r.businessPrefKeysToRemove)
        assertTrue("has_shown_guest_system_welcome_HOTEL" in r.appPrefFlagsToReset)
        assertTrue("just_installed_module_HOTEL" in r.appPrefFlagsToReset)
    }

    @Test
    fun laNubeDejaDeMostrarElSistemaDesinstalado() {
        assertEquals("", SystemUninstallPlan.plan("LOANS", "LOANS", emptyList(), cloudActive = "LOANS").cloudActiveBusinessType)
        assertEquals("HOTEL", SystemUninstallPlan.plan("LOANS", "LOANS", listOf("HOTEL"), cloudActive = "loans").cloudActiveBusinessType)
        assertNull(SystemUninstallPlan.plan("LOANS", "LOANS", emptyList(), cloudActive = "HOTEL").cloudActiveBusinessType)
    }
}
