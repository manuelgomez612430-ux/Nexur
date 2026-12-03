package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexiQuotaManagerTest {

    @Test
    fun `plan gratuito recibe 3 pruebas gratis de por vida`() {
        val fresh = NexiQuotaManager.resolveQuotaStatus(
            tier = BillingManager.TIER_FREE,
            remoteDailyLimit = 0,
            usedToday = 0,
            freeTrialUsed = 0
        )
        assertTrue(fresh.isFreeUser)
        assertTrue(fresh.isFreeTrial)
        assertTrue(fresh.canMakeQuery)
        assertEquals(3, fresh.limit)
        assertEquals(3, fresh.remaining)

        val lastOne = NexiQuotaManager.resolveQuotaStatus(
            tier = BillingManager.TIER_FREE,
            remoteDailyLimit = 0,
            usedToday = 0,
            freeTrialUsed = 2
        )
        assertTrue(lastOne.canMakeQuery)
        assertEquals(1, lastOne.remaining)

        val exhausted = NexiQuotaManager.resolveQuotaStatus(
            tier = BillingManager.TIER_FREE,
            remoteDailyLimit = 0,
            usedToday = 0,
            freeTrialUsed = 3
        )
        assertTrue(exhausted.isFreeUser)
        assertTrue(exhausted.isFreeTrial)
        assertFalse(exhausted.canMakeQuery)
        assertEquals(0, exhausted.remaining)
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
