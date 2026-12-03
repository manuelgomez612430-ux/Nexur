package com.gomezmart.app.util

import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.HotelRoomTypeEntity
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.data.StoreModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HotelMarketplaceHelperTest {

    private fun hotelStore(
        id: String = "hotel_1",
        name: String = "Hospedaje Ysabel",
        coverUrl: String? = "https://img/cover.jpg",
        logoUrl: String? = "https://img/logo.jpg",
        verified: Boolean = true,
        planTier: String = "PRO_15"
    ) = StoreModel(
        id = id,
        name = name,
        businessType = "HOTEL",
        category = "Hospedaje y Turismo",
        address = "Jr. Requena 123",
        coverUrl = coverUrl,
        logoUrl = logoUrl,
        isVerified = verified,
        ownerPlanTier = planTier,
        averageRating = 4.9,
        reviewCount = 12
    )

    private fun roomType(
        id: String,
        storeId: String = "hotel_1",
        name: String,
        price: Double,
        available: Boolean = true,
        hotelAvailable: Boolean = true,
        photo: String? = "https://img/$id.jpg"
    ) = MarketplaceProduct(
        id = id,
        name = name,
        category = name,
        price = price,
        description = "Cama 2 plazas, TV",
        photoUrl = photo,
        photoUrls = listOfNotNull(photo),
        storeId = storeId,
        storeName = "Hospedaje Ysabel",
        storeType = "HOTEL",
        roomTypeId = id,
        isAvailable = available,
        hotelAvailable = hotelAvailable
    )

    private fun normalProduct(id: String, name: String) = MarketplaceProduct(
        id = id,
        name = name,
        price = 25.0,
        storeId = "shop_1",
        storeName = "Comercial Gomez",
        storeType = "PRODUCTS"
    )

    @Test
    fun collapseHotelsIntoStoreCards_emitsExactlyOneCardPerHotelAndHidesLooseRoomTypes() {
        val products = listOf(
            normalProduct("p1", "Perfume"),
            roomType("rt1", name = "Matrimonial", price = 80.0),
            roomType("rt2", name = "Simple", price = 50.0),
            normalProduct("p2", "Crema"),
            roomType("rt3", name = "Doble", price = 100.0)
        )
        val result = HotelMarketplaceHelper.collapseHotelsIntoStoreCards(
            products = products,
            stores = listOf(hotelStore())
        )

        assertEquals(3, result.feedItems.size)
        assertEquals("p1", result.feedItems[0].id)
        assertTrue(HotelMarketplaceHelper.isHotelStoreCard(result.feedItems[1]))
        assertEquals("Hospedaje Ysabel", result.feedItems[1].name)
        assertEquals("https://img/cover.jpg", result.feedItems[1].photoUrl)
        assertEquals("https://img/logo.jpg", result.feedItems[1].storeLogoUrl)
        assertTrue(result.feedItems[1].isStoreVerified)
        assertEquals("PRO_15", result.feedItems[1].storePlanTier)
        assertEquals("p2", result.feedItems[2].id)

        val storedTypes = result.hotelRoomTypesByStore["hotel_1"].orEmpty()
        assertEquals(3, storedTypes.size)
    }

    @Test
    fun collapseHotelsIntoStoreCards_emitsPublishedHotelEvenWithoutIndexedRoomTypesOrPhotos() {
        val result = HotelMarketplaceHelper.collapseHotelsIntoStoreCards(
            products = listOf(normalProduct("p1", "Perfume")),
            stores = listOf(hotelStore(id = "hotel_no_photos", name = "Hospedaje Sin Fotos", coverUrl = null))
        )

        assertEquals(2, result.feedItems.size)
        val hotelCard = result.feedItems[1]
        assertTrue(HotelMarketplaceHelper.isHotelStoreCard(hotelCard))
        assertEquals("Hospedaje Sin Fotos", hotelCard.name)
        assertTrue(hotelCard.isAvailable)
        assertTrue(result.hotelRoomTypesByStore["hotel_no_photos"].isNullOrEmpty())
    }

    @Test
    fun aggregateRoomTypesFromRooms_worksWithoutPhotosAndMergesConfiguredTypes() {
        val rooms = listOf(
            HotelRoomEntity(id = "r1", number = "101", type = "Matrimonial", status = "FREE", baseRate = 80.0, photoUrl = null),
            HotelRoomEntity(id = "r2", number = "102", type = "MATRIMONIAL", status = "OCCUPIED", baseRate = 90.0, photoUrl = null),
            HotelRoomEntity(id = "r3", number = "201", type = "Simple", status = "OCCUPIED", baseRate = 50.0, photoUrl = null)
        )
        val configured = listOf(
            HotelRoomTypeEntity(id = "t_suite", name = "Suite", baseRate = 140.0)
        )

        val types = HotelMarketplaceHelper.aggregateRoomTypesFromRooms(
            storeId = "hotel_1",
            rooms = rooms,
            configuredTypes = configured
        )

        assertEquals(3, types.size)
        val matrimonial = types.first { it.name.equals("Matrimonial", ignoreCase = true) }
        assertEquals(80.0, matrimonial.price, 0.01)
        assertTrue(matrimonial.priceFrom)
        assertTrue(matrimonial.isAvailable)
        assertTrue(matrimonial.resolvedPhotoUrls().isEmpty())

        val simple = types.first { it.name.equals("Simple", ignoreCase = true) }
        assertEquals(50.0, simple.price, 0.01)
        assertFalse(simple.isAvailable)
        assertTrue(simple.hotelAvailable)
    }

    @Test
    fun selectPreviewRoomTypes_limitsToTwoAndPrioritizesAvailableAndLowerPrice() {
        val types = listOf(
            roomType("rt1", name = "Suite", price = 150.0, available = false),
            roomType("rt2", name = "Matrimonial", price = 80.0, available = true),
            roomType("rt3", name = "Simple", price = 50.0, available = true),
            roomType("rt4", name = "Triple", price = 120.0, available = true)
        )

        val selection = HotelMarketplaceHelper.selectPreviewRoomTypes(types)

        assertEquals(2, selection.displayedTypes.size)
        assertEquals("Simple", selection.displayedTypes[0].name)
        assertEquals("Matrimonial", selection.displayedTypes[1].name)
        assertEquals(2, selection.remainingCount)
        assertEquals(4, selection.totalCount)
    }

    @Test
    fun matchesSearchQuery_findsHotelCardByHiddenRoomTypeName() {
        val collapsed = HotelMarketplaceHelper.collapseHotelsIntoStoreCards(
            products = listOf(
                roomType("rt1", name = "Matrimonial", price = 80.0),
                roomType("rt2", name = "Simple", price = 50.0)
            ),
            stores = listOf(hotelStore())
        )
        val hotelCard = collapsed.feedItems.single()

        assertTrue(HotelMarketplaceHelper.matchesSearchQuery(hotelCard, "matrimonial", collapsed.hotelRoomTypesByStore))
        assertTrue(HotelMarketplaceHelper.matchesSearchQuery(hotelCard, "ysabel", collapsed.hotelRoomTypesByStore))
        assertFalse(HotelMarketplaceHelper.matchesSearchQuery(hotelCard, "zapatillas", collapsed.hotelRoomTypesByStore))
    }

    @Test
    fun buildPreviewHintText_showsExtraCountOnlyWhenMoreThanTwoTypesExist() {
        val withExtra = HotelMarketplaceHelper.buildPreviewHintText(totalTypesCount = 3, remainingCount = 1)
        assertTrue(withExtra.contains("+1 tipo más"))
        assertTrue(withExtra.contains("Ver página"))
        assertTrue(withExtra.contains("Consultar"))

        val exactTwo = HotelMarketplaceHelper.buildPreviewHintText(totalTypesCount = 2, remainingCount = 0)
        assertFalse(exactTwo.contains("+"))
        assertTrue(exactTwo.contains("Ver página"))
        assertTrue(exactTwo.contains("Consultar"))
    }
}
