package com.gomezmart.app.util

import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.HotelRoomTypeEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HotelRoomMarketplaceReadinessTest {

    private fun room(
        photoUrl: String? = null,
        extraUrls: String = "",
        amenities: String = "",
        rate: Double = 80.0,
        type: String = "Simple",
        typeId: String? = null
    ) = HotelRoomEntity(
        number = "101",
        type = type,
        baseRate = rate,
        photoUrl = photoUrl,
        extraPhotoUrls = extraUrls,
        amenities = amenities,
        roomTypeId = typeId
    )

    @Test
    fun roomWithoutPhotosOrDescription_isNotReady() {
        val r = room()
        assertFalse(HotelRoomMarketplaceReadiness.isReady(r))
        assertEquals(listOf("2 fotos", "características"), HotelRoomMarketplaceReadiness.missing(r))
    }

    @Test
    fun onePhoto_asksForOneMore() {
        val r = room(photoUrl = "https://x/1.jpg", amenities = "TV|Wi-Fi")
        assertEquals(listOf("1 foto más"), HotelRoomMarketplaceReadiness.missing(r))
    }

    @Test
    fun twoPhotosAndAmenities_isReady() {
        val r = room(photoUrl = "https://x/1.jpg", extraUrls = "[\"https://x/2.jpg\"]", amenities = "Baño privado")
        assertEquals(2, HotelRoomMarketplaceReadiness.photoCount(r))
        assertTrue(HotelRoomMarketplaceReadiness.isReady(r))
        assertEquals("✓ Lista para el Mercado", HotelRoomMarketplaceReadiness.summary(r))
    }

    @Test
    fun zeroPrice_isMissing() {
        val r = room(photoUrl = "https://x/1.jpg", extraUrls = "[\"https://x/2.jpg\"]", amenities = "TV", rate = 0.0)
        assertEquals(listOf("precio"), HotelRoomMarketplaceReadiness.missing(r))
    }

    @Test
    fun amenities_encodeDecodeRoundTrip() {
        val encoded = HotelRoomAmenities.encode(listOf("TV", " Wi-Fi ", "TV", ""))
        assertEquals("TV|Wi-Fi", encoded)
        assertEquals(listOf("TV", "Wi-Fi"), HotelRoomAmenities.decode(encoded))
    }

    @Test
    fun legacyRooms_becomeTypesWithMostCommonRate() {
        val rooms = listOf(
            room(type = "SIMPLE", rate = 50.0),
            room(type = "Simple", rate = 50.0),
            room(type = "simple", rate = 60.0),
            room(type = "Matrimonial", rate = 80.0)
        )
        var n = 0
        val (types, updated) = HotelRoomMarketplaceReadiness.deriveTypesFromLegacyRooms(
            existingTypes = emptyList(), rooms = rooms, newId = { "t${n++}" }
        )
        assertEquals(setOf("Simple" to 50.0, "Matrimonial" to 80.0), types.map { it.name to it.baseRate }.toSet())
        assertEquals(4, updated.size)
        assertEquals(1, updated.count { it.hasCustomRate })
        assertTrue(updated.all { it.roomTypeId != null })
    }

    @Test
    fun legacyRooms_reuseExistingTypeByName() {
        val existing = listOf(HotelRoomTypeEntity(id = "m", name = "Matrimonial", baseRate = 80.0))
        val (types, updated) = HotelRoomMarketplaceReadiness.deriveTypesFromLegacyRooms(
            existingTypes = existing, rooms = listOf(room(type = "MATRIMONIAL", rate = 80.0)), newId = { "new" }
        )
        assertTrue(types.isEmpty())
        assertEquals("m", updated.single().roomTypeId)
        assertFalse(updated.single().hasCustomRate)
    }

    @Test
    fun typeSummary_countsReadyRooms() {
        val type = HotelRoomTypeEntity(id = "s", name = "Simple", baseRate = 50.0)
        val ready = room(photoUrl = "https://x/1.jpg", extraUrls = "[\"https://x/2.jpg\"]", amenities = "TV", typeId = "s")
        val notReady = room(typeId = "s")
        val summary = HotelRoomMarketplaceReadiness.summarizeTypes(listOf(type), listOf(ready, notReady)).single()
        assertEquals(2, summary.roomCount)
        assertEquals(1, summary.readyCount)
        assertTrue(summary.isPublishable)
    }

    @Test
    fun effectiveRate_respectsCustomRate() {
        val type = HotelRoomTypeEntity(name = "Simple", baseRate = 50.0)
        assertEquals(50.0, HotelRoomMarketplaceReadiness.effectiveRate(room(rate = 70.0), type), 0.0)
        assertEquals(70.0, HotelRoomMarketplaceReadiness.effectiveRate(room(rate = 70.0).copy(hasCustomRate = true), type), 0.0)
    }
}
