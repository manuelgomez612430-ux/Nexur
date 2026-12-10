package com.gomezmart.app.util

import com.gomezmart.app.buyer.BuyerProfileApi
import com.gomezmart.app.data.OrderModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pedidos confiables: «No se presentó», reputación visible al negocio y celular del asistente. */
class OrderBuyerTrustTest {

    @Test
    fun noShow_onlySellerFromAcceptedReadyOrEnRoute_andIsFinal() {
        val f = OrderChatFlowHelper
        assertEquals(f.STATUS_NO_SHOW, f.normalizeStatus("NO_SHOW"))
        assertTrue(f.isTerminalStatus("NO_SHOW"))
        assertTrue(f.isValidTransition("ACCEPTED", "NO_SHOW", isBuyer = false, isPickup = false))
        assertTrue(f.isValidTransition("READY_FOR_PICKUP", "NO_SHOW", isBuyer = false, isPickup = true))
        assertTrue(f.isValidTransition("EN_ROUTE", "NO_SHOW", isBuyer = false, isPickup = false))
        assertFalse(f.isValidTransition("PENDING", "NO_SHOW", isBuyer = false, isPickup = false))
        assertFalse(f.isValidTransition("ACCEPTED", "NO_SHOW", isBuyer = true, isPickup = false))
        assertFalse(f.isValidTransition("NO_SHOW", "DELIVERED", isBuyer = false, isPickup = false))
        assertEquals("NO SE PRESENTÓ", f.formatBadgeForList("NO_SHOW"))

        val card = f.resolveCardUiState("NO_SHOW", isBuyer = true, deliveryAddress = "Av. Lima 1", deliveryLat = 1.0, deliveryLng = 1.0)
        assertTrue(card.isTerminal)
        assertEquals(null, card.secondaryDangerAction)
        assertTrue(card.headerLabel.contains("NO SE PRESENTÓ"))
    }

    @Test
    fun trustLine_showsReputationOrUnverified() {
        val verified = OrderModel(
            buyerName = "Ana Pérez",
            buyerNickname = "@ana",
            placedVia = "server",
            buyerVerified = true,
            buyerStats = mapOf("delivered" to 3L, "noShow" to 1L, "phoneVerified" to true, "identityVerified" to false)
        )
        assertEquals("3 pedidos recibidos · 🚷 1 no se presentó · ✔ celular verificado", OrderBuyerTrustUi.trustLine(verified))
        assertEquals("@ana", OrderBuyerTrustUi.publicName(verified))

        val legacy = OrderModel(buyerName = "Comprador", buyerUnverified = true, buyerStats = mapOf("delivered" to 0L, "noShow" to 0L))
        assertTrue(OrderBuyerTrustUi.trustLine(legacy).startsWith("⚠ Comprador sin verificar"))
        assertEquals("Comprador", OrderBuyerTrustUi.publicName(legacy))

        assertTrue(OrderBuyerTrustUi.canMarkNoShow("EN_ROUTE"))
        assertFalse(OrderBuyerTrustUi.canMarkNoShow("PENDING"))
    }

    @Test
    fun extrasLine_paymentPhoneAndNote() {
        val o = OrderModel(paymentMethod = "YAPE_PLIN", buyerPhone = "+51987654321", buyerNote = "Timbre 2")
        assertEquals("💳 Yape / Plin\n📞 +51987654321\n📝 Timbre 2", OrderBuyerTrustUi.extrasLine(o))
        assertEquals("", OrderBuyerTrustUi.extrasLine(OrderModel()))
    }

    @Test
    fun normalizePhoneInput_peruByDefault() {
        assertEquals("+51987654321", BuyerProfileApi.normalizePhoneInput("987 654 321"))
        assertEquals("+51987654321", BuyerProfileApi.normalizePhoneInput("+51 987-654-321"))
        assertEquals("+5491122334455", BuyerProfileApi.normalizePhoneInput("+54 9 11 2233 4455"))
        assertEquals("", BuyerProfileApi.normalizePhoneInput("123"))
        assertEquals("", BuyerProfileApi.normalizePhoneInput(""))
    }

    @Test
    fun looksLikeRealName_rejectsNicknames() {
        listOf("Ana", "José Luis", "María del Carmen", "O'Neill", "Ñahui").forEach {
            assertEquals(it, true, BuyerProfileApi.looksLikeRealName(it))
        }
        listOf("xd", "Cliente", "asdf", "jjjj", "Xrtz", "Ana2", "🔥Ana").forEach {
            assertEquals(it, false, BuyerProfileApi.looksLikeRealName(it))
        }
    }

    @Test
    fun orderConfirm_defaultChoiceAndFee() {
        val opt = com.gomezmart.app.buyer.StoreOrderOptions(
            storeId = "s", pickup = true, delivery = true, shipping = false,
            offersPickup = true, offersDelivery = true, offersShipping = false, shipsGlobal = false,
            storeCity = "Lima", deliveryFee = 6.0, freeDeliveryMin = 50.0, shippingNote = ""
        )
        val oc = com.gomezmart.app.buyer.OrderConfirmActivity
        assertEquals("DELIVERY", oc.defaultChoice(opt, hasAddress = true))
        assertEquals("PICKUP", oc.defaultChoice(opt, hasAddress = false))
        assertEquals("", oc.defaultChoice(opt.copy(pickup = false, delivery = false), hasAddress = true))
        assertEquals(6.0, oc.feeFor(opt, "DELIVERY", 20.0), 0.0)
        assertEquals(0.0, oc.feeFor(opt, "DELIVERY", 50.0), 0.0)
        assertEquals(0.0, oc.feeFor(opt, "SHIPPING", 20.0), 0.0)
    }

    @Test
    fun cart_groupsByStore() {
        val items = listOf(
            com.gomezmart.app.data.CartItem("p1", "A", 2.0, 2, storeId = "s1", storeName = "Uno"),
            com.gomezmart.app.data.CartItem("p1", "A'", 3.0, 1, storeId = "s2", storeName = "Dos"),
            com.gomezmart.app.data.CartItem("p2", "B", 1.0, 1, storeId = "s1")
        )
        val groups = com.gomezmart.app.data.CartManager.groupItems(items)
        assertEquals(listOf("s1", "s2"), groups.map { it.storeId })
        assertEquals("Uno", groups[0].storeName)
        assertEquals(5.0, groups[0].subtotal, 0.0)
        assertEquals(3, groups[0].count)
        assertEquals("s1|p1", items[0].cartKey)
    }
}
