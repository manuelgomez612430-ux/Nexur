package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiCreditsManagerTest {

    @Test
    fun `billetera vacia o inexistente es cero`() {
        val w = AiCreditsManager.parseWallet(null)
        assertEquals(0, w.total)
        assertFalse(w.canGenerate)
    }

    @Test
    fun `parsea numeros de Firestore y calcula total y productos`() {
        val w = AiCreditsManager.parseWallet(mapOf("planCredits" to 15L, "purchasedCredits" to 30L))
        assertEquals(15, w.planCredits)
        assertEquals(30, w.purchasedCredits)
        assertEquals(45, w.total)
        assertEquals(15, w.productsEquivalent)
        assertTrue(w.canGenerate)
    }

    @Test
    fun `saldo comprado negativo por reembolso bloquea generar`() {
        val w = AiCreditsManager.parseWallet(mapOf("planCredits" to 2, "purchasedCredits" to -3))
        assertEquals(-1, w.total)
        assertFalse(w.canGenerate)
        assertEquals(0, w.productsEquivalent)
    }

    @Test
    fun `plan negativo se normaliza a cero`() {
        assertEquals(0, AiCreditsManager.parseWallet(mapOf("planCredits" to -5)).planCredits)
    }

    @Test
    fun `parsea movimiento del historial`() {
        val e = AiCreditsManager.parseLedgerEntry(
            "pack_x",
            mapOf(
                "type" to "PACK_PURCHASE", "amount" to 90L, "planDelta" to 0L, "purchasedDelta" to 90L,
                "balanceAfter" to 96L, "createdAt" to 1_800_000_000_000L, "productId" to "ai_credits_90"
            )
        )!!
        assertEquals(90, e.delta)
        assertEquals("ai_credits_90", e.productId)
        assertEquals(1_800_000_000_000L, e.createdAt)
        assertTrue(AiCreditsManager.ledgerLabel(e.type).contains("Compra"))
    }

    @Test
    fun `gasto del estudio con devolucion parcial`() {
        val spend = AiCreditsManager.parseLedgerEntry("spend_1", mapOf("type" to "STUDIO_SPEND", "planDelta" to -2, "purchasedDelta" to -1))!!
        assertEquals(-3, spend.delta)
        val refund = AiCreditsManager.parseLedgerEntry("refund_1", mapOf("type" to "STUDIO_REFUND", "planDelta" to 1, "purchasedDelta" to 1))!!
        assertEquals(2, refund.delta)
    }

    @Test
    fun `aviso del estudio gasta primero el plan y calcula lo que queda`() {
        val p = AiCreditsManager.previewStudioSpend(AiCreditsManager.Wallet(planCredits = 2, purchasedCredits = 30))
        assertEquals(3, p.photos)
        assertEquals(3, p.cost)
        assertEquals(32, p.total)
        assertTrue(p.enough)
        assertEquals(29, p.remainingTotal)
        assertEquals(0, p.remainingPlan)
        assertEquals(29, p.remainingPurchased)
    }

    @Test
    fun `aviso del estudio con saldo justo queda en cero`() {
        val p = AiCreditsManager.previewStudioSpend(AiCreditsManager.Wallet(planCredits = 3, purchasedCredits = 0))
        assertTrue(p.enough)
        assertEquals(0, p.remainingTotal)
        assertEquals(0, p.remainingPlan)
    }

    @Test
    fun `aviso del estudio sin saldo suficiente no descuenta nada`() {
        val p = AiCreditsManager.previewStudioSpend(AiCreditsManager.Wallet(planCredits = 1, purchasedCredits = 1))
        assertFalse(p.enough)
        assertEquals(2, p.total)
        assertEquals(2, p.remainingTotal)
        assertEquals(1, p.remainingPlan)
        assertEquals(1, p.remainingPurchased)
    }

    @Test
    fun `movimiento sin tipo se ignora`() {
        assertNull(AiCreditsManager.parseLedgerEntry("x", mapOf("amount" to 3)))
        assertNull(AiCreditsManager.parseLedgerEntry("x", null))
    }

    @Test
    fun `id de cuenta ofuscado es sha256 hex del uid`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            AiCreditsApi.obfuscatedAccountId("abc")
        )
    }
}
