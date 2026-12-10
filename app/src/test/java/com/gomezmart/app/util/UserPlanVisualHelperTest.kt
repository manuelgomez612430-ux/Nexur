package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserPlanVisualHelperTest {

    private val now = 1_750_000_000_000L
    private val future = now + 7L * 24L * 60L * 60L * 1000L
    private val past = now - 60_000L

    @Test
    fun `plan Pro de cortesia sin aprobacion oficial muestra PRO y NO otorga check verificado`() {
        val plan = UserPlanVisualHelper.resolveEffectivePlanTier(
            courtesyTier = BillingManager.TIER_PRO_15,
            courtesyExpiresAt = future,
            nowMs = now
        )
        val state = UserPlanVisualHelper.resolveIdentityState(
            effectivePlan = plan,
            planExpiresAt = future,
            rawVerificationStatus = null,
            rawIsVerifiedFlag = false
        )

        assertEquals(UserPlanVisualHelper.PlanTier.PRO, state.planTier)
        assertEquals(UserPlanVisualHelper.VerificationStatus.NONE, state.verificationStatus)
        assertFalse(state.isOfficiallyVerified)
        assertFalse(state.isVerificationPausedByPlan)
    }

    @Test
    fun `plan Premium activo sin aprobacion oficial muestra PREMIUM y NO otorga check verificado`() {
        val plan = UserPlanVisualHelper.resolveEffectivePlanTier(
            subscriptionStatus = "ACTIVE",
            subscriptionTier = BillingManager.TIER_VIP_30,
            nowMs = now
        )
        val state = UserPlanVisualHelper.resolveIdentityState(
            effectivePlan = plan,
            rawVerificationStatus = "NONE",
            rawIsVerifiedFlag = false
        )

        assertEquals(UserPlanVisualHelper.PlanTier.PREMIUM, state.planTier)
        assertFalse(state.isOfficiallyVerified)
        assertTrue(UserPlanVisualHelper.canRequestVerification(state.planTier))
    }

    @Test
    fun `usuario aprobado con plan Pro activo tiene verificacion oficial activa`() {
        val plan = UserPlanVisualHelper.resolveEffectivePlanTier(
            courtesyTier = BillingManager.TIER_PRO_15,
            courtesyExpiresAt = future,
            nowMs = now
        )
        val state = UserPlanVisualHelper.resolveIdentityState(
            effectivePlan = plan,
            planExpiresAt = future,
            rawVerificationStatus = "APPROVED",
            rawIsVerifiedFlag = true,
            verifiedScope = "STORE"
        )

        assertEquals(UserPlanVisualHelper.PlanTier.PRO, state.planTier)
        assertTrue(state.isOfficiallyVerified)
        assertFalse(state.isVerificationPausedByPlan)
        assertEquals("STORE", state.verifiedScope)
    }

    @Test
    fun `opcion A - usuario verificado que deja vencer su plan pausa la insignia automaticamente`() {
        val expiredPlan = UserPlanVisualHelper.resolveEffectivePlanTier(
            courtesyTier = BillingManager.TIER_PRO_15,
            courtesyExpiresAt = past,
            nowMs = now
        )
        val pausedState = UserPlanVisualHelper.resolveIdentityState(
            effectivePlan = expiredPlan,
            rawVerificationStatus = "APPROVED",
            rawIsVerifiedFlag = true
        )

        assertEquals(UserPlanVisualHelper.PlanTier.NORMAL, pausedState.planTier)
        assertEquals(UserPlanVisualHelper.VerificationStatus.APPROVED, pausedState.verificationStatus)
        assertFalse(pausedState.isOfficiallyVerified)
        assertTrue(pausedState.isVerificationPausedByPlan)
    }

    @Test
    fun `opcion A - usuario verificado pausado reactiva su insignia automaticamente al renovar a Premium`() {
        val renewedPlan = UserPlanVisualHelper.resolveEffectivePlanTier(
            subscriptionStatus = "ACTIVE",
            subscriptionTier = BillingManager.TIER_VIP_30,
            nowMs = now
        )
        val reactivatedState = UserPlanVisualHelper.resolveIdentityState(
            effectivePlan = renewedPlan,
            rawVerificationStatus = "APPROVED",
            rawIsVerifiedFlag = false
        )

        assertEquals(UserPlanVisualHelper.PlanTier.PREMIUM, reactivatedState.planTier)
        assertTrue(reactivatedState.isOfficiallyVerified)
        assertFalse(reactivatedState.isVerificationPausedByPlan)
    }

    @Test
    fun `verificacion revocada nunca esta activa aunque el usuario tenga plan Premium`() {
        val state = UserPlanVisualHelper.resolveIdentityState(
            effectivePlan = UserPlanVisualHelper.PlanTier.PREMIUM,
            rawVerificationStatus = "APPROVED",
            rawIsVerifiedFlag = true,
            isVerificationRevoked = true
        )

        assertEquals(UserPlanVisualHelper.VerificationStatus.REVOKED, state.verificationStatus)
        assertFalse(state.isOfficiallyVerified)
        assertFalse(state.isVerificationPausedByPlan)
    }

    @Test
    fun `solo Pro y Premium pueden solicitar verificacion, usuarios gratuitos quedan bloqueados`() {
        assertFalse(UserPlanVisualHelper.canRequestVerification(UserPlanVisualHelper.PlanTier.NORMAL))
        assertTrue(UserPlanVisualHelper.canRequestVerification(UserPlanVisualHelper.PlanTier.PRO))
        assertTrue(UserPlanVisualHelper.canRequestVerification(UserPlanVisualHelper.PlanTier.PREMIUM))
    }

    @Test
    fun `cache local caduca automaticamente plan de cortesia expirado y pausa check`() {
        val state = UserPlanVisualHelper.resolveFromLocalCache(
            rawPlanTier = BillingManager.TIER_PRO_15,
            planExpiresAt = past,
            rawVerificationStatus = "APPROVED",
            rawIsVerified = true,
            nowMs = now
        )

        assertEquals(UserPlanVisualHelper.PlanTier.NORMAL, state.planTier)
        assertFalse(state.isOfficiallyVerified)
        assertTrue(state.isVerificationPausedByPlan)
    }

    @Test
    fun `negocio con titular Pro sin aprobacion oficial muestra PRO y no muestra check verificado`() {
        val state = UserPlanVisualHelper.resolveFromStoreModel(
            ownerPlanTier = BillingManager.TIER_PRO_15,
            ownerPlanExpiresAt = future,
            rawVerificationStatus = "NONE",
            rawIsVerified = false,
            nowMs = now
        )

        assertEquals(UserPlanVisualHelper.PlanTier.PRO, state.planTier)
        assertFalse(state.isOfficiallyVerified)
        assertFalse(state.isVerificationPausedByPlan)
    }

    @Test
    fun `negocio con titular Empresarial sin aprobacion oficial muestra PREMIUM y no muestra check verificado`() {
        val state = UserPlanVisualHelper.resolveFromStoreModel(
            ownerPlanTier = BillingManager.TIER_VIP_30,
            ownerPlanExpiresAt = 0L,
            rawVerificationStatus = "PENDING",
            rawIsVerified = false,
            nowMs = now
        )

        assertEquals(UserPlanVisualHelper.PlanTier.PREMIUM, state.planTier)
        assertEquals(UserPlanVisualHelper.VerificationStatus.PENDING, state.verificationStatus)
        assertFalse(state.isOfficiallyVerified)
    }

    @Test
    fun `negocio verificado con titular Empresarial activo muestra ambos distintivos`() {
        val state = UserPlanVisualHelper.resolveFromStoreModel(
            ownerPlanTier = BillingManager.TIER_VIP_30,
            ownerPlanExpiresAt = future,
            rawVerificationStatus = "APPROVED",
            rawIsVerified = true,
            nowMs = now
        )

        assertEquals(UserPlanVisualHelper.PlanTier.PREMIUM, state.planTier)
        assertTrue(state.isOfficiallyVerified)
        assertFalse(state.isVerificationPausedByPlan)
    }

    @Test
    fun `negocio verificado pausa insignia automaticamente cuando vence el plan del titular`() {
        val state = UserPlanVisualHelper.resolveFromStoreModel(
            ownerPlanTier = BillingManager.TIER_PRO_15,
            ownerPlanExpiresAt = past,
            rawVerificationStatus = "APPROVED",
            rawIsVerified = true,
            nowMs = now
        )

        assertEquals(UserPlanVisualHelper.PlanTier.NORMAL, state.planTier)
        assertFalse(state.isOfficiallyVerified)
        assertTrue(state.isVerificationPausedByPlan)
    }
    // ---- Periodo de gracia de 30 días tras vencer el plan ----

    private val day = 24L * 60L * 60L * 1000L

    private fun graceState(lastExpiry: Long, revoked: Boolean = false, status: String = "APPROVED") =
        UserPlanVisualHelper.resolveIdentityState(
            effectivePlan = UserPlanVisualHelper.resolveEffectivePlanTier(
                courtesyTier = BillingManager.TIER_PRO_15,
                courtesyExpiresAt = lastExpiry,
                nowMs = now
            ),
            rawVerificationStatus = status,
            isVerificationRevoked = revoked,
            verificationGraceUntil = UserPlanVisualHelper.graceUntilFromLastExpiry(lastExpiry),
            nowMs = now
        )

    @Test
    fun `gracia - la constante es de 30 dias`() {
        assertEquals(30, UserPlanVisualHelper.VERIFICATION_GRACE_DAYS)
        assertEquals(30L * day, UserPlanVisualHelper.VERIFICATION_GRACE_MS)
    }

    @Test
    fun `gracia - plan vigente mantiene la insignia sin gracia`() {
        val state = graceState(lastExpiry = now + 5L * day)
        assertTrue(state.isOfficiallyVerified)
        assertEquals(0L, state.verificationGraceUntil)
    }

    @Test
    fun `gracia - plan vencido hace 10 dias mantiene la insignia hasta la fecha`() {
        val expiry = now - 10L * day
        val state = graceState(lastExpiry = expiry)
        assertEquals(UserPlanVisualHelper.PlanTier.NORMAL, state.planTier)
        assertTrue(state.isOfficiallyVerified)
        assertFalse(state.isVerificationPausedByPlan)
        assertEquals(expiry + 30L * day, state.verificationGraceUntil)
    }

    @Test
    fun `gracia - plan vencido hace 31 dias pausa la insignia sin borrar la aprobacion`() {
        val state = graceState(lastExpiry = now - 31L * day)
        assertFalse(state.isOfficiallyVerified)
        assertTrue(state.isVerificationPausedByPlan)
        assertEquals(UserPlanVisualHelper.VerificationStatus.APPROVED, state.verificationStatus)
        assertEquals(0L, state.verificationGraceUntil)
    }

    @Test
    fun `gracia - revocada nunca tiene gracia`() {
        val state = graceState(lastExpiry = now - day, revoked = true)
        assertFalse(state.isOfficiallyVerified)
        assertEquals(UserPlanVisualHelper.VerificationStatus.REVOKED, state.verificationStatus)
    }

    @Test
    fun `gracia - nunca tuvo plan con fecha no tiene gracia`() {
        assertEquals(0L, UserPlanVisualHelper.graceUntilFromLastExpiry(0L))
        val state = UserPlanVisualHelper.resolveIdentityState(
            effectivePlan = UserPlanVisualHelper.PlanTier.NORMAL,
            rawVerificationStatus = "APPROVED",
            verificationGraceUntil = 0L,
            nowMs = now
        )
        assertFalse(state.isOfficiallyVerified)
        assertTrue(state.isVerificationPausedByPlan)
    }

    @Test
    fun `gracia - solicitud pendiente no recibe insignia aunque haya gracia`() {
        val state = graceState(lastExpiry = now - day, status = "PENDING")
        assertFalse(state.isOfficiallyVerified)
    }

    @Test
    fun `gracia - tarjeta del Mercado respeta la fecha que proyecta el servidor`() {
        val inGrace = UserPlanVisualHelper.resolveFromStoreModel(
            ownerPlanTier = "FREE",
            ownerPlanExpiresAt = 0L,
            rawVerificationStatus = "APPROVED",
            rawIsVerified = true,
            nowMs = now,
            verificationGraceUntil = now + 3L * day
        )
        assertTrue(inGrace.isOfficiallyVerified)
        val ended = UserPlanVisualHelper.resolveFromStoreModel(
            ownerPlanTier = "FREE",
            ownerPlanExpiresAt = 0L,
            rawVerificationStatus = "APPROVED",
            rawIsVerified = true,
            nowMs = now,
            verificationGraceUntil = now - 1L
        )
        assertFalse(ended.isOfficiallyVerified)
    }
}
