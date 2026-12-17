package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexiQuotaManagerTest {

    @Test
    fun `plan gratuito recibe 10 consultas gratis al dia y cuentan todas`() {
        val fresh = NexiQuotaManager.resolveQuotaStatus(BillingManager.TIER_FREE, remoteDailyLimit = 0, usedToday = 0, freeTrialUsed = 3)
        assertTrue(fresh.isFreeUser)
        assertFalse(fresh.isFreeTrial)
        assertTrue(fresh.canMakeQuery)
        assertEquals(10, fresh.limit)
        assertEquals(10, fresh.remaining)
        assertTrue(fresh.countsResponse(usedAi = false))

        val exhausted = NexiQuotaManager.resolveQuotaStatus(BillingManager.TIER_FREE, remoteDailyLimit = 0, usedToday = 10, freeTrialUsed = 0)
        assertFalse(exhausted.canMakeQuery)
        assertEquals(0, exhausted.remaining)

        // Se puede bajar a 5 desde app_config/global.nexi_free_daily
        val five = NexiQuotaManager.resolveQuotaStatus(BillingManager.TIER_FREE, remoteDailyLimit = 0, usedToday = 4, freeTrialUsed = 0, freeDailyLimit = 5)
        assertEquals(1, five.remaining)
    }

    @Test
    fun `en planes de pago las respuestas sin IA no cuentan`() {
        val pro = NexiQuotaManager.resolveQuotaStatus(BillingManager.TIER_PRO, remoteDailyLimit = 30, usedToday = 0, freeTrialUsed = 0)
        assertFalse(pro.countsResponse(usedAi = false))
        assertTrue(pro.countsResponse(usedAi = true))
    }

    @Test
    fun `planes de pago usan su cuota diaria sin bandera de prueba gratis`() {
        val pro = NexiQuotaManager.resolveQuotaStatus(
            tier = BillingManager.TIER_PRO_15,
            remoteDailyLimit = 10,
            usedToday = 4,
            freeTrialUsed = 3
        )
        assertFalse(pro.isFreeUser)
        assertFalse(pro.isFreeTrial)
        assertTrue(pro.canMakeQuery)
        assertEquals(6, pro.remaining)

        val vipExhausted = NexiQuotaManager.resolveQuotaStatus(
            tier = BillingManager.TIER_VIP_30,
            remoteDailyLimit = 50,
            usedToday = 50,
            freeTrialUsed = 3
        )
        assertFalse(vipExhausted.isFreeUser)
        assertFalse(vipExhausted.isFreeTrial)
        assertFalse(vipExhausted.canMakeQuery)
        assertEquals(0, vipExhausted.remaining)
    }
}
