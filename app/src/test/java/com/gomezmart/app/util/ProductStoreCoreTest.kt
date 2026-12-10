package com.gomezmart.app.util

import com.gomezmart.app.data.ProductStoreConfig
import com.gomezmart.app.data.StorePromoBanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ProductStoreCoreTest {

    private fun calendarFor(dayOfWeek: Int, hour: Int, minute: Int): Calendar {
        return Calendar.getInstance().apply {
            set(Calendar.DAY_OF_WEEK, dayOfWeek)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
        }
    }

    @Test
    fun `auto schedule detects open, closing soon and closed accurately`() {
        val config = ProductStoreConfig(
            availabilityMode = ProductStoreConfig.AVAILABILITY_AUTO_SCHEDULE,
            weeklySchedule = ProductStoreConfig.defaultWeeklySchedule() // MON-FRI 08:00-20:00, SUN CLOSED
        )

        val openStatus = ProductStoreScheduleHelper.evaluateLiveStatus(
            config,
            calendarFor(Calendar.MONDAY, 14, 0)
        )
        assertEquals(ProductStoreScheduleHelper.LiveStatusType.OPEN, openStatus.type)
        assertTrue(openStatus.isOpenForImmediateDelivery)

        val closingSoon = ProductStoreScheduleHelper.evaluateLiveStatus(
            config,
            calendarFor(Calendar.MONDAY, 19, 30)
        )
        assertEquals(ProductStoreScheduleHelper.LiveStatusType.CLOSING_SOON, closingSoon.type)

        val closedSunday = ProductStoreScheduleHelper.evaluateLiveStatus(
            config,
            calendarFor(Calendar.SUNDAY, 12, 0)
        )
        assertEquals(ProductStoreScheduleHelper.LiveStatusType.CLOSED, closedSunday.type)
        assertTrue(closedSunday.headline.contains("mañana", ignoreCase = true))
    }

    @Test
    fun `shipping quote unlocks free delivery at threshold`() {
        val config = ProductStoreConfig(
            offersDelivery = true,
            deliveryFee = 6.0,
            freeDeliveryMinAmount = 80.0
        )

        val below = ProductStoreScheduleHelper.calculateShipping(55.0, config, "S/")
        assertTrue(below.deliverySupported)
        assertFalse(below.isFree)
        assertEquals(6.0, below.fee, 0.01)
        assertEquals(25.0, below.amountRemainingForFree, 0.01)

        val above = ProductStoreScheduleHelper.calculateShipping(80.0, config, "S/")
        assertTrue(above.isFree)
        assertEquals(0.0, above.fee, 0.01)
        assertEquals(0.0, above.amountRemainingForFree, 0.01)
    }

    @Test
    fun `weekly schedule summary groups consecutive identical days`() {
        val summary = ProductStoreScheduleHelper.formatWeeklyScheduleSummary(
            ProductStoreConfig.defaultWeeklySchedule()
        )
        assertTrue(summary.contains("Lun–Vie: 08:00–20:00"))
        assertTrue(summary.contains("Sáb: 08:30–19:00"))
        assertTrue(summary.contains("Dom: Cerrado"))
    }

    @Test
    fun `prohibited goods detector flags accent insensitive illegal offers`() {
        val flagged = ProductStoreComplianceValidator.findProhibitedPhrases(
            "Vendemos Perfumes y también DOCUMENTOS FALSOS y cocaína"
        )
        assertTrue(flagged.isNotEmpty())

        val clean = ProductStoreComplianceValidator.findProhibitedPhrases(
            "Perfumería original con boleta de venta y garantía de 7 días"
        )
        assertTrue(clean.isEmpty())
    }

    @Test
    fun `publish readiness passes 7 of 7 when all commercial requirements including separate logo and cover are complete`() {
        val config = ProductStoreConfig(
            businessCategory = ProductStoreConfig.CATEGORY_BEAUTY,
            businessCategoryLabel = "Perfumería y Belleza",
            offersDelivery = true,
            deliveryFee = 5.0,
            deliveryZoneLabel = "Requena centro",
            offersStorePickup = true,
            returnPolicyDetail = "Cambios dentro de 7 días con boleta y empaque sellado.",
            isConfigured = true,
            commerceTermsAccepted = true,
            commerceTermsVersion = ProductStoreConfig.CURRENT_COMMERCE_TERMS_VERSION
        )
        val promos = listOf(
            StorePromoBanner(title = "Envío gratis desde S/ 80", badgeText = "ENVÍO GRATIS")
        )

        val missingMedia = ProductStoreComplianceValidator.evaluatePublishReadiness(
            storeName = "Comercial Gomez",
            storeDescription = "Perfumes originales, cosméticos y regalos con entrega rápida.",
            storePhone = "987654321",
            storeAddress = "Av. Principal 123",
            activeProductsCount = 11,
            config = config,
            promos = promos
        )
        assertEquals(5, missingMedia.completedCount)
        assertEquals(7, missingMedia.totalCount)
        assertFalse(missingMedia.isReadyToPublish)

        val onlyCover = ProductStoreComplianceValidator.evaluatePublishReadiness(
            storeName = "Comercial Gomez",
            storeDescription = "Perfumes originales, cosméticos y regalos con entrega rápida.",
            storePhone = "987654321",
            storeAddress = "Av. Principal 123",
            activeProductsCount = 11,
            config = config,
            promos = promos,
            storeLogoUrl = null,
            storeCoverUrl = "https://example.com/cover.png"
        )
        assertEquals(6, onlyCover.completedCount)
        assertFalse(onlyCover.items.first { it.id == "LOGO" }.completed)
        assertTrue(onlyCover.items.first { it.id == "COVER" }.completed)
        assertFalse(onlyCover.isReadyToPublish)

        val summary = ProductStoreComplianceValidator.evaluatePublishReadiness(
            storeName = "Comercial Gomez",
            storeDescription = "Perfumes originales, cosméticos y regalos con entrega rápida.",
            storePhone = "987654321",
            storeAddress = "Av. Principal 123",
            activeProductsCount = 11,
            config = config,
            promos = promos,
            storeLogoUrl = "https://example.com/logo.png",
            storeCoverUrl = "https://example.com/cover.png"
        )
        assertEquals(7, summary.completedCount)
        assertTrue(summary.isReadyToPublish)
        assertTrue(summary.blockingErrors.isEmpty())
    }

    @Test
    fun `default product store config starts blank with zero completed items`() {
        val blankConfig = ProductStoreConfig()
        val summary = ProductStoreComplianceValidator.evaluatePublishReadiness(
            storeName = "",
            storeDescription = "",
            storePhone = "",
            storeAddress = "",
            activeProductsCount = 0,
            config = blankConfig,
            storeLogoUrl = null,
            storeCoverUrl = null
        )
        assertEquals(0, summary.completedCount)
        assertEquals(7, summary.totalCount)
        assertFalse(summary.isReadyToPublish)
    }

    @Test
    fun globalShipping_roundTripsAndNeedsNational() {
        val on = ProductStoreConfig(offersNationalShipping = true, offersGlobalShipping = true)
        assertEquals(true, on.toFirestoreMap()["offers_global_shipping"])
        assertTrue(ProductStoreConfig.fromFirestoreMap(on.toFirestoreMap()).offersGlobalShipping)
        // Sin envíos nacionales no se guarda como internacional.
        val off = ProductStoreConfig(offersNationalShipping = false, offersGlobalShipping = true)
        assertEquals(false, off.toFirestoreMap()["offers_global_shipping"])
    }
}
