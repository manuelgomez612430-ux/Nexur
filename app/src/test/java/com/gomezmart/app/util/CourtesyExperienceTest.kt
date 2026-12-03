package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourtesyExperienceTest {

    @Test
    fun `buildCourtesyKey differentiates tier, expiry and grantedAt`() {
        val k1 = CourtesyExperienceManager.buildCourtesyKey("PRO_15", 1_800_000_000_000L, 1_700_000_000_000L)
        val k2 = CourtesyExperienceManager.buildCourtesyKey("VIP_30", 1_800_000_000_000L, 1_700_000_000_000L)
        val k3 = CourtesyExperienceManager.buildCourtesyKey("PRO_15", 1_800_100_000_000L, 1_700_000_000_000L)
        val empty = CourtesyExperienceManager.buildCourtesyKey("FREE", 1_800_000_000_000L, 0L)

        assertEquals("PRO_15_1800000000000_1700000000000", k1)
        assertTrue(k1 != k2)
        assertTrue(k1 != k3)
        assertEquals("", empty)
    }

    @Test
    fun `shouldAutoCelebrate triggers once per key and re-triggers when extended`() {
        val now = 1_700_000_000_000L
        val exp1 = now + 5L * 24L * 60L * 60L * 1000L
        val key1 = CourtesyExperienceManager.buildCourtesyKey(BillingManager.TIER_PRO_15, exp1, now)

        assertTrue(
            CourtesyExperienceManager.shouldAutoCelebrate(
                tier = BillingManager.TIER_PRO_15,
                expiresAt = exp1,
                grantedAt = now,
                lastCelebratedKey = "",
                nowMs = now
            )
        )

        assertFalse(
            CourtesyExperienceManager.shouldAutoCelebrate(
                tier = BillingManager.TIER_PRO_15,
                expiresAt = exp1,
                grantedAt = now,
                lastCelebratedKey = key1,
                nowMs = now
            )
        )

        // Al extender o re-otorgar cortesía, debe volver a celebrarse
        val exp2 = now + 10L * 24L * 60L * 60L * 1000L
        assertTrue(
            CourtesyExperienceManager.shouldAutoCelebrate(
                tier = BillingManager.TIER_PRO_15,
                expiresAt = exp2,
                grantedAt = now + 1000L,
                lastCelebratedKey = key1,
                nowMs = now + 1000L
            )
        )

        // Cortesía expirada no se celebra
        assertFalse(
            CourtesyExperienceManager.shouldAutoCelebrate(
                tier = BillingManager.TIER_VIP_30,
                expiresAt = now - 1L,
                grantedAt = now - 10_000L,
                lastCelebratedKey = "",
                nowMs = now
            )
        )
    }

    @Test
    fun `computeTimeRemaining detects expiring soon within 48 hours`() {
        val now = 1_700_000_000_000L
        val in30Hours = now + 30L * 60L * 60L * 1000L
        val info30h = CourtesyExperienceManager.computeTimeRemaining(in30Hours, now - 5 * 86_400_000L, now)
        assertTrue(info30h.isActive)
        assertTrue(info30h.isExpiringSoon)
        assertEquals(30, info30h.hoursLeft)
        assertEquals(2, info30h.daysLeft)

        val in5Days = now + 5L * 24L * 60L * 60L * 1000L
        val info5d = CourtesyExperienceManager.computeTimeRemaining(in5Days, now, now)
        assertTrue(info5d.isActive)
        assertFalse(info5d.isExpiringSoon)
        assertEquals(5, info5d.daysLeft)
        assertEquals(5, info5d.totalGrantedDays)
        assertEquals(0, info5d.elapsedDays)

        // Regalo de 30 días: 2 días después deben seguir siendo 30 otorgados y 28 restantes
        val granted30At = now - 2L * 86_400_000L
        val expires30At = granted30At + 30L * 86_400_000L
        val info28of30 = CourtesyExperienceManager.computeTimeRemaining(expires30At, granted30At, now)
        assertTrue(info28of30.isActive)
        assertEquals(30, info28of30.totalGrantedDays)
        assertEquals(28, info28of30.daysLeft)
        assertEquals(2, info28of30.elapsedDays)

        val expired = CourtesyExperienceManager.computeTimeRemaining(now - 1000L, now - 5000L, now)
        assertFalse(expired.isActive)
        assertFalse(expired.isExpiringSoon)
    }

    @Test
    fun `resolveDedicationMessage prioritizes custom message and maps reasons`() {
        val custom = CourtesyExperienceManager.resolveDedicationMessage(
            BillingManager.TIER_VIP_30,
            "WELCOME",
            "¡Gracias por ser cliente estrella!"
        )
        assertEquals("¡Gracias por ser cliente estrella!", custom)

        val fallbackWelcome = CourtesyExperienceManager.resolveDedicationMessage(
            BillingManager.TIER_PRO_15,
            "WELCOME",
            ""
        )
        assertTrue(fallbackWelcome.contains("Plan Profesional"))

        val fallbackVipLaunch = CourtesyExperienceManager.resolveDedicationMessage(
            BillingManager.TIER_VIP_30,
            "VIP_LAUNCH",
            ""
        )
        assertTrue(fallbackVipLaunch.contains("Plan Empresarial VIP"))
    }

    @Test
    fun `resolveEffectiveTier prioritizes active courtesy and respects revocation`() {
        val now = 1_700_000_000_000L
        val future = now + 7L * 86_400_000L

        assertEquals(
            BillingManager.TIER_VIP_30,
            BillingManager.resolveEffectiveTier(
                revoked = false,
                courtesyTier = BillingManager.TIER_VIP_30,
                courtesyExpiresAt = future,
                verifiedTier = BillingManager.TIER_FREE,
                verifiedExpiresAt = 0L,
                hasPlaySub = false,
                localSubTier = BillingManager.TIER_FREE,
                nowMs = now
            )
        )

        assertEquals(
            BillingManager.TIER_FREE,
            BillingManager.resolveEffectiveTier(
                revoked = true,
                courtesyTier = BillingManager.TIER_VIP_30,
                courtesyExpiresAt = future,
                verifiedTier = BillingManager.TIER_VIP_30,
                verifiedExpiresAt = future,
                hasPlaySub = true,
                localSubTier = BillingManager.TIER_VIP_30,
                nowMs = now
            )
        )

        assertEquals(
            BillingManager.TIER_PRO_15,
            BillingManager.resolveEffectiveTier(
                revoked = false,
                courtesyTier = BillingManager.TIER_VIP_30,
                courtesyExpiresAt = now - 1000L,
                verifiedTier = BillingManager.TIER_PRO_15,
                verifiedExpiresAt = future,
                hasPlaySub = false,
                localSubTier = BillingManager.TIER_FREE,
                nowMs = now
            )
        )
    }

    @Test
    fun `resolveEffectiveTier ignores expired verified plan and falls back to local Play`() {
        val now = 1_700_000_000_000L
        // Plan verificado vencido y sin compra local: gratis (subscription_* ya no cuenta).
        assertEquals(
            BillingManager.TIER_FREE,
            BillingManager.resolveEffectiveTier(
                revoked = false,
                courtesyTier = null,
                courtesyExpiresAt = 0L,
                verifiedTier = BillingManager.TIER_VIP_30,
                verifiedExpiresAt = now - 1L,
                hasPlaySub = false,
                localSubTier = BillingManager.TIER_VIP_30,
                nowMs = now
            )
        )
        // Sin plan verificado aún, pero Play en este dispositivo confirma la compra.
        assertEquals(
            BillingManager.TIER_PRO_15,
            BillingManager.resolveEffectiveTier(
                revoked = false,
                courtesyTier = null,
                courtesyExpiresAt = 0L,
                verifiedTier = null,
                verifiedExpiresAt = 0L,
                hasPlaySub = true,
                localSubTier = BillingManager.TIER_PRO_15,
                nowMs = now
            )
        )
    }

    @Test
    fun `ChecklistState counts completed items properly`() {
        val none = CourtesyExperienceManager.ChecklistState(false, false, false)
        assertEquals(0, none.completedCount)
        assertFalse(none.allCompleted)

        val partial = CourtesyExperienceManager.ChecklistState(true, false, true)
        assertEquals(2, partial.completedCount)
        assertFalse(partial.allCompleted)

        val full = CourtesyExperienceManager.ChecklistState(true, true, true)
        assertEquals(3, full.completedCount)
        assertTrue(full.allCompleted)
    }
}
