package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AvatarFrameCatalogTest {

    @Test
    fun catalogHasExactCountsAndDistinctFrames() {
        assertEquals(15, AvatarFrameCatalog.PRO_SOLID_FRAMES.size)
        assertEquals(10, AvatarFrameCatalog.ENTERPRISE_GRADIENT_FRAMES.size)
        assertEquals(20, AvatarFrameCatalog.ENTERPRISE_ANIMATED_FRAMES.size)
        assertEquals(30, AvatarFrameCatalog.ALL_ENTERPRISE_FRAMES.size)
        assertEquals(45, AvatarFrameCatalog.ALL_FRAMES.size)

        // IDs únicos en todo el catálogo
        assertEquals(45, AvatarFrameCatalog.ALL_FRAMES.map { it.id }.toSet().size)

        // Los 20 marcos animados empresariales tienen 20 estilos de animación distintos y están marcados como animados
        val enterpriseStyles = AvatarFrameCatalog.ENTERPRISE_ANIMATED_FRAMES.map { it.animationStyle }.toSet()
        assertEquals(20, enterpriseStyles.size)
        assertFalse(enterpriseStyles.contains(AvatarFrameCatalog.FrameAnimationStyle.SOLID))
        assertFalse(enterpriseStyles.contains(AvatarFrameCatalog.FrameAnimationStyle.STATIC_GRADIENT))
        assertTrue(AvatarFrameCatalog.ENTERPRISE_ANIMATED_FRAMES.all { it.isAnimated })

        // Los 15 sólidos Pro y los 10 degradados estáticos NO son animados
        assertTrue(AvatarFrameCatalog.PRO_SOLID_FRAMES.all {
            !it.isAnimated && it.animationStyle == AvatarFrameCatalog.FrameAnimationStyle.SOLID
        })
        assertTrue(AvatarFrameCatalog.ENTERPRISE_GRADIENT_FRAMES.all {
            !it.isAnimated && it.animationStyle == AvatarFrameCatalog.FrameAnimationStyle.STATIC_GRADIENT && it.palette.size >= 3
        })
    }

    @Test
    fun planTierPermissionsEnforceProVsEnterprise() {
        val sampleProSolid = AvatarFrameCatalog.PRO_SOLID_FRAMES.last()
        val sampleEntGradient = AvatarFrameCatalog.ENTERPRISE_GRADIENT_FRAMES.first()
        val sampleEntAnimated = AvatarFrameCatalog.ENTERPRISE_ANIMATED_FRAMES.first()

        // Plan Gratuito: bloquea todo (solo vista previa)
        assertTrue(AvatarFrameCatalog.ALL_FRAMES.none {
            AvatarFrameCatalog.isUnlockedFor(it, UserPlanVisualHelper.PlanTier.NORMAL)
        })
        assertNull(AvatarFrameCatalog.resolveEffectiveFrame(sampleProSolid.id, UserPlanVisualHelper.PlanTier.NORMAL))
        assertNull(AvatarFrameCatalog.resolveEffectiveFrame(sampleEntGradient.id, UserPlanVisualHelper.PlanTier.NORMAL))
        assertNull(AvatarFrameCatalog.resolveEffectiveFrame(sampleEntAnimated.id, UserPlanVisualHelper.PlanTier.NORMAL))

        // Plan Profesional: desbloquea los 15 sólidos Pro; bloquea los 30 exclusivos de Plan Empresarial
        assertTrue(AvatarFrameCatalog.PRO_SOLID_FRAMES.all {
            AvatarFrameCatalog.isUnlockedFor(it, UserPlanVisualHelper.PlanTier.PRO)
        })
        assertTrue(AvatarFrameCatalog.ALL_ENTERPRISE_FRAMES.none {
            AvatarFrameCatalog.isUnlockedFor(it, UserPlanVisualHelper.PlanTier.PRO)
        })
        assertNotNull(AvatarFrameCatalog.resolveEffectiveFrame(sampleProSolid.id, UserPlanVisualHelper.PlanTier.PRO))
        assertNull(AvatarFrameCatalog.resolveEffectiveFrame(sampleEntGradient.id, UserPlanVisualHelper.PlanTier.PRO))
        assertNull(AvatarFrameCatalog.resolveEffectiveFrame(sampleEntAnimated.id, UserPlanVisualHelper.PlanTier.PRO))

        // Plan Empresarial: desbloquea todos los 45 aspectos
        assertTrue(AvatarFrameCatalog.ALL_FRAMES.all {
            AvatarFrameCatalog.isUnlockedFor(it, UserPlanVisualHelper.PlanTier.PREMIUM)
        })
        assertNotNull(AvatarFrameCatalog.resolveEffectiveFrame(sampleProSolid.id, UserPlanVisualHelper.PlanTier.PREMIUM))
        assertNotNull(AvatarFrameCatalog.resolveEffectiveFrame(sampleEntGradient.id, UserPlanVisualHelper.PlanTier.PREMIUM))
        assertNotNull(AvatarFrameCatalog.resolveEffectiveFrame(sampleEntAnimated.id, UserPlanVisualHelper.PlanTier.PREMIUM))

        // Niveles requeridos de facturación
        assertEquals(BillingManager.TIER_PRO_15, AvatarFrameCatalog.requiredBillingTierFor(sampleProSolid))
        assertEquals(BillingManager.TIER_VIP_30, AvatarFrameCatalog.requiredBillingTierFor(sampleEntGradient))
        assertEquals(BillingManager.TIER_VIP_30, AvatarFrameCatalog.requiredBillingTierFor(sampleEntAnimated))
    }
}
