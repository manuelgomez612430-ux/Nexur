package com.gomezmart.app.team

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamPermissionsTest {

    private val hotel = setOf("HOTEL")

    @Test
    fun limpiezaNoVeHuespedesNiCaja() {
        val perms = setOf(TeamPermissions.HOTEL_HOUSEKEEPING)
        assertFalse(TeamPermissions.canReadCollection("hotel_clients", perms, hotel))
        assertFalse(TeamPermissions.canReadCollection("hotel_bookings", perms, hotel))
        assertFalse(TeamPermissions.canReadCollection("cash_sessions", perms, hotel))
        assertFalse(TeamPermissions.canReadCollection("hotel_payments", perms, hotel))
        // Habitaciones y plano: cualquier miembro del hotel.
        assertTrue(TeamPermissions.canReadCollection("hotel_rooms", perms, hotel))
        assertTrue(TeamPermissions.canReadCollection("hotel_layouts", perms, hotel))
    }

    @Test
    fun recepcionVeReservasYHuespedes() {
        val perms = setOf(TeamPermissions.HOTEL_FRONTDESK)
        assertTrue(TeamPermissions.canReadCollection("hotel_bookings", perms, hotel))
        assertTrue(TeamPermissions.canReadCollection("hotel_clients", perms, hotel))
        assertTrue(TeamPermissions.canReadCollection("hotel_charges", perms, hotel))
        assertFalse(TeamPermissions.canReadCollection("hotel_maintenance", perms, hotel))
    }

    @Test
    fun planoSoloParaMiembrosDelHotel() {
        assertFalse(TeamPermissions.canReadCollection("hotel_layouts", setOf(TeamPermissions.PRODUCTS_SELL), setOf("PRODUCTS")))
    }

    @Test
    fun coleccionesDelDuenoNuncaSeAbren() {
        val all = setOf(
            TeamPermissions.CASH, TeamPermissions.EXPENSES, TeamPermissions.CREDIT, TeamPermissions.HISTORY,
            TeamPermissions.HOTEL_FRONTDESK, TeamPermissions.PRODUCTS_SELL, TeamPermissions.LOANS_MANAGE,
        )
        for (c in listOf("team", "team_log", "collaborators", "collaborator_requests", "private")) {
            assertFalse(c, TeamPermissions.canReadCollection(c, all, setOf("HOTEL", "PRODUCTS", "LOANS")))
        }
    }

    @Test
    fun cobranzaYGastosDePrestamos() {
        val loans = setOf("LOANS")
        val cobra = setOf(TeamPermissions.LOANS_COLLECT)
        assertTrue(TeamPermissions.canReadCollection("loan_payments", cobra, loans))
        assertTrue(TeamPermissions.canReadCollection("loans", cobra, loans))
        assertFalse(TeamPermissions.canReadCollection("loan_expenses", cobra, loans))
        assertTrue(TeamPermissions.canReadCollection("loan_expenses", setOf(TeamPermissions.LOANS_EXPENSES), loans))
    }

    @Test
    fun banderasAntiguasSalenDeLosPermisosNuevos() {
        val flags = TeamPermissions.legacyFlags(setOf(TeamPermissions.HOTEL_HOUSEKEEPING))
        assertEquals(true, flags["can_manage_rooms"])
        assertEquals(false, flags["can_manage_bookings"])
        assertEquals(false, flags["can_view_history"])
        assertEquals(false, flags["can_view_cash"])
        // Administrar el equipo y la tienda: solo el dueño.
        val admin = TeamPermissions.legacyFlags(setOf(TeamPermissions.CASH, TeamPermissions.HOTEL_MAP, TeamPermissions.HOTEL_ROOMS_EDIT))
        assertEquals(false, admin["can_manage_team"])
        assertEquals(false, admin["can_edit_store_info"])
        assertEquals(true, admin["can_edit_map"])
        assertEquals(true, admin["can_view_cash"])
    }
}
