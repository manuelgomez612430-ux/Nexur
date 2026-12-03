package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderChatFlowHelperTest {

    @Test
    fun localPickup_hidesLocationButtonForSellerAndTrackingForBuyer() {
        val sellerPending = OrderChatFlowHelper.resolveCardUiState(
            rawStatus = OrderChatFlowHelper.STATUS_PENDING,
            isBuyer = false,
            deliveryAddress = "Retiro en Local",
            deliveryLat = 0.0,
            deliveryLng = 0.0
        )
        assertTrue(sellerPending.isPickup)
        assertFalse(sellerPending.showLocationButton)
        assertEquals(OrderChatFlowHelper.STATUS_ACCEPTED, sellerPending.primaryAction?.targetStatus)
        assertEquals(OrderChatFlowHelper.STATUS_CANCELLED, sellerPending.secondaryDangerAction?.targetStatus)

        val buyerAccepted = OrderChatFlowHelper.resolveCardUiState(
            rawStatus = OrderChatFlowHelper.STATUS_ACCEPTED,
            isBuyer = true,
            deliveryAddress = "Retiro en Local",
            deliveryLat = 0.0,
            deliveryLng = 0.0
        )
        assertFalse(buyerAccepted.showLocationButton)
        assertNull(buyerAccepted.secondaryDangerAction)
    }

    @Test
    fun deliveryOrder_showsLocationButtonForSellerWhenCoordinatesOrAddressExist() {
        val sellerPending = OrderChatFlowHelper.resolveCardUiState(
            rawStatus = OrderChatFlowHelper.STATUS_PENDING,
            isBuyer = false,
            deliveryAddress = "Jr. Lima 245, Requena",
            deliveryLat = -5.06,
            deliveryLng = -73.85
        )
        assertFalse(sellerPending.isPickup)
        assertTrue(sellerPending.showLocationButton)
        assertEquals("Ver Ubicación 📍", sellerPending.locationButtonText)

        val buyerEnRoute = OrderChatFlowHelper.resolveCardUiState(
            rawStatus = OrderChatFlowHelper.STATUS_EN_ROUTE,
            isBuyer = true,
            deliveryAddress = "Jr. Lima 245, Requena",
            deliveryLat = -5.06,
            deliveryLng = -73.85
        )
        assertTrue(buyerEnRoute.showLocationButton)
        assertEquals("Hacer Seguimiento 🛵", buyerEnRoute.locationButtonText)
    }

    @Test
    fun localPickup_followsTwoStepSellerFlowAfterAccept() {
        val accepted = OrderChatFlowHelper.resolveCardUiState(
            rawStatus = OrderChatFlowHelper.STATUS_ACCEPTED,
            isBuyer = false,
            deliveryAddress = "Retiro en Local",
            deliveryLat = 0.0,
            deliveryLng = 0.0
        )
        assertEquals(OrderChatFlowHelper.STATUS_READY_FOR_PICKUP, accepted.primaryAction?.targetStatus)
        assertFalse(accepted.showLocationButton)

        val ready = OrderChatFlowHelper.resolveCardUiState(
            rawStatus = OrderChatFlowHelper.STATUS_READY_FOR_PICKUP,
            isBuyer = false,
            deliveryAddress = "Retiro en Local",
            deliveryLat = 0.0,
            deliveryLng = 0.0
        )
        assertEquals(OrderChatFlowHelper.STATUS_DELIVERED, ready.primaryAction?.targetStatus)
        assertTrue(ready.primaryAction?.requiresConfirmation == true)
        assertFalse(ready.showLocationButton)
    }

    @Test
    fun terminalStates_lockAllActionsAndShowFinalBanner() {
        val rejected = OrderChatFlowHelper.resolveCardUiState(
            rawStatus = OrderChatFlowHelper.STATUS_CANCELLED,
            isBuyer = false,
            deliveryAddress = "Jr. Lima 245",
            deliveryLat = -5.06,
            deliveryLng = -73.85,
            cancelledBy = "SELLER",
            cancellationReason = "Sin stock"
        )
        assertTrue(rejected.isTerminal)
        assertNull(rejected.primaryAction)
        assertNull(rejected.secondaryDangerAction)
        assertFalse(rejected.showLocationButton)
        assertTrue(rejected.statusBannerText.orEmpty().contains("Sin stock"))

        val delivered = OrderChatFlowHelper.resolveCardUiState(
            rawStatus = OrderChatFlowHelper.STATUS_DELIVERED,
            isBuyer = true,
            deliveryAddress = "Jr. Lima 245",
            deliveryLat = -5.06,
            deliveryLng = -73.85
        )
        assertTrue(delivered.isTerminal)
        assertNull(delivered.primaryAction)
        assertNull(delivered.secondaryDangerAction)
        assertFalse(delivered.showLocationButton)
    }

    @Test
    fun buyerCanCancelOnlyWhilePending_andTerminalTransitionsAreBlocked() {
        val buyerPending = OrderChatFlowHelper.resolveCardUiState(
            rawStatus = OrderChatFlowHelper.STATUS_PENDING,
            isBuyer = true,
            deliveryAddress = "Retiro en Local",
            deliveryLat = 0.0,
            deliveryLng = 0.0
        )
        assertNotNull(buyerPending.secondaryDangerAction)
        assertEquals(OrderChatFlowHelper.STATUS_CANCELLED, buyerPending.secondaryDangerAction?.targetStatus)

        assertTrue(OrderChatFlowHelper.isValidTransition("PENDING", "CANCELLED", isBuyer = true, isPickup = true))
        assertFalse(OrderChatFlowHelper.isValidTransition("ACCEPTED", "CANCELLED", isBuyer = true, isPickup = true))
        assertFalse(OrderChatFlowHelper.isValidTransition("CANCELLED", "ACCEPTED", isBuyer = false, isPickup = true))
        assertFalse(OrderChatFlowHelper.isValidTransition("DELIVERED", "CANCELLED", isBuyer = false, isPickup = false))
        assertTrue(OrderChatFlowHelper.isValidTransition("ACCEPTED", "READY_FOR_PICKUP", isBuyer = false, isPickup = true))
        assertFalse(OrderChatFlowHelper.isValidTransition("ACCEPTED", "EN_ROUTE", isBuyer = false, isPickup = true))
    }
}
