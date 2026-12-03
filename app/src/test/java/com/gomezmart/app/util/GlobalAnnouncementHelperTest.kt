package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlobalAnnouncementHelperTest {

    @Test
    fun legacyDocument_usesFeatureThemeHappyNexiAndCleanDefaults() {
        val spec = GlobalAnnouncementHelper.buildSpec(
            id = "ai_credits_launch",
            rawTitle = "Nuevo: Créditos IA",
            rawMessage = "Crea fotos profesionales de tus productos con el Estudio IA."
        )

        assertEquals(GlobalAnnouncementHelper.BannerTheme.FEATURE, spec.theme)
        assertEquals("✨ NOVEDAD", spec.badgeText)
        assertEquals(NexiAvatarView.Mood.HAPPY, spec.nexiMood)
        assertEquals("¡Entendido!", spec.ctaText)
        assertEquals("", spec.actionLabel)
        assertEquals(GlobalAnnouncementHelper.ActionDestination.None, spec.actionDestination)
        assertTrue(spec.highlights.isEmpty())
    }

    @Test
    fun promoWithInAppAiCreditsAction_resolvesDestinationAndCustomOverrides() {
        val spec = GlobalAnnouncementHelper.buildSpec(
            id = "promo_ia_may",
            rawTitle = "Créditos de Regalo",
            rawMessage = "Recibe créditos gratis con tu plan Pro.",
            rawTheme = "PROMO",
            rawBadge = "🎁 REGALO DEL MES",
            rawNexiMood = "MONEY_HAPPY",
            rawCtaText = "Ahora no",
            rawActionLabel = "Abrir Tienda IA",
            rawActionUrl = "app://ai_credits",
            rawHighlights = listOf("30 créditos por S/ 10", "No caducan nunca")
        )

        assertEquals(GlobalAnnouncementHelper.BannerTheme.PROMO, spec.theme)
        assertEquals("🎁 REGALO DEL MES", spec.badgeText)
        assertEquals(NexiAvatarView.Mood.MONEY_HAPPY, spec.nexiMood)
        assertEquals("Ahora no", spec.ctaText)
        assertEquals("Abrir Tienda IA", spec.actionLabel)
        assertEquals(GlobalAnnouncementHelper.ActionDestination.AiCredits, spec.actionDestination)
        assertEquals(listOf("30 créditos por S/ 10", "No caducan nunca"), spec.highlights)
    }

    @Test
    fun urgentTheme_defaultsToAlertMoodAndRejectsUnsafeUrls() {
        val spec = GlobalAnnouncementHelper.buildSpec(
            id = "urgent_01",
            rawTitle = "Mantenimiento programado",
            rawMessage = "Esta noche de 2am a 3am.",
            rawTheme = "URGENT",
            rawActionLabel = "Abrir",
            rawActionUrl = "javascript:alert(1)",
            rawImageUrl = "file:///etc/passwd"
        )

        assertEquals(GlobalAnnouncementHelper.BannerTheme.URGENT, spec.theme)
        assertEquals(NexiAvatarView.Mood.ALERT, spec.nexiMood)
        assertEquals(GlobalAnnouncementHelper.ActionDestination.None, spec.actionDestination)
        assertEquals("", spec.actionLabel)
        assertEquals("", spec.imageUrl)
    }

    @Test
    fun highlightsString_splitsBulletsAndLimitsToFour() {
        val parsed = GlobalAnnouncementHelper.parseHighlights(
            "• Punto uno\n- Punto dos\nPunto tres\nPunto cuatro\nPunto cinco"
        )

        assertEquals(
            listOf("Punto uno", "Punto dos", "Punto tres", "Punto cuatro"),
            parsed
        )
    }
}
