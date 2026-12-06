package com.gomezmart.app.util

import com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HotelAvailabilityRuleTest {

    @Test
    fun libre_esSoloEstadoFree() {
        assertTrue(HotelRoomMarketplaceReadiness.isRoomFree("FREE"))
        assertTrue(HotelRoomMarketplaceReadiness.isRoomFree("free"))
        assertFalse(HotelRoomMarketplaceReadiness.isRoomFree("OCCUPIED"))
        assertFalse(HotelRoomMarketplaceReadiness.isRoomFree("DIRTY"))
        assertFalse(HotelRoomMarketplaceReadiness.isRoomFree(null))
    }

    @Test
    fun conLibresSinFotos_seConsultaPorChat_noLleno() {
        assertEquals(PublicAvailability.ASK_BY_CHAT, HotelRoomMarketplaceReadiness.publicAvailability(freeRooms = 10, freeReadyRooms = 0))
    }

    @Test
    fun conLibresCompletas_seListan() {
        assertEquals(PublicAvailability.SHOW_ROOMS, HotelRoomMarketplaceReadiness.publicAvailability(freeRooms = 10, freeReadyRooms = 2))
    }

    @Test
    fun sinLibres_lleno() {
        assertEquals(PublicAvailability.FULL, HotelRoomMarketplaceReadiness.publicAvailability(freeRooms = 0, freeReadyRooms = 0))
    }

    @Test
    fun normalizeRoomStatus_convierteAvailableYAliasesAFree() {
        assertEquals("FREE", HotelRoomMarketplaceReadiness.normalizeRoomStatus("AVAILABLE"))
        assertEquals("FREE", HotelRoomMarketplaceReadiness.normalizeRoomStatus("available"))
        assertEquals("FREE", HotelRoomMarketplaceReadiness.normalizeRoomStatus(""))
        assertEquals("FREE", HotelRoomMarketplaceReadiness.normalizeRoomStatus(null))
        assertEquals("OCCUPIED", HotelRoomMarketplaceReadiness.normalizeRoomStatus("OCCUPIED"))
        assertEquals("DIRTY", HotelRoomMarketplaceReadiness.normalizeRoomStatus("DIRTY"))
        assertEquals("RESERVED", HotelRoomMarketplaceReadiness.normalizeRoomStatus("RESERVED"))
    }
}
