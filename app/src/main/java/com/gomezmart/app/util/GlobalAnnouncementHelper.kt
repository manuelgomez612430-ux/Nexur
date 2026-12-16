package com.gomezmart.app.util

import java.util.Locale

/**
 * Modelo y reglas visuales para los comunicados emergentes (`app_config/global`)
 * controlados desde el Panel Web Admin y presentados por Nexi en la app Android.
 *
 * Totalmente retrocompatible: si el documento solo tiene `global_banner_title` y
 * `global_banner_message`, aplica automáticamente el estilo `FEATURE` con Nexi alegre.
 */
object GlobalAnnouncementHelper {

    enum class BannerTheme(
        val code: String,
        val defaultBadge: String,
        val defaultNexiMood: NexiAvatarView.Mood,
        val headerStartHex: String,
        val headerEndHex: String,
        val accentHex: String,
        val softSurfaceHex: String,
        val softBorderHex: String,
        val softTextHex: String
    ) {
        FEATURE(
            code = "FEATURE",
            defaultBadge = "✨ NOVEDAD",
            defaultNexiMood = NexiAvatarView.Mood.HAPPY,
            headerStartHex = "#7C3AED",
            headerEndHex = "#4338CA",
            accentHex = "#7C3AED",
            softSurfaceHex = "#F5F3FF",
            softBorderHex = "#DDD6FE",
            softTextHex = "#5B21B6"
        ),
        PROMO(
            code = "PROMO",
            defaultBadge = "🎁 PROMOCIÓN",
            defaultNexiMood = NexiAvatarView.Mood.CROWN_CELEBRATION,
            headerStartHex = "#F59E0B",
            headerEndHex = "#EA580C",
            accentHex = "#D97706",
            softSurfaceHex = "#FFFBEB",
            softBorderHex = "#FDE68A",
            softTextHex = "#92400E"
        ),
        IMPORTANT(
            code = "IMPORTANT",
            defaultBadge = "📢 AVISO OFICIAL",
            defaultNexiMood = NexiAvatarView.Mood.SPEAKING,
            headerStartHex = "#0284C7",
            headerEndHex = "#2563EB",
            accentHex = "#0284C7",
            softSurfaceHex = "#F0F9FF",
            softBorderHex = "#BAE6FD",
            softTextHex = "#075985"
        ),
        URGENT(
            code = "URGENT",
            defaultBadge = "⚠️ IMPORTANTE",
            defaultNexiMood = NexiAvatarView.Mood.ALERT,
            headerStartHex = "#DC2626",
            headerEndHex = "#BE123C",
            accentHex = "#DC2626",
            softSurfaceHex = "#FEF2F2",
            softBorderHex = "#FECACA",
            softTextHex = "#991B1B"
        ),
        CELEBRATION(
            code = "CELEBRATION",
            defaultBadge = "🎉 CELEBRACIÓN",
            defaultNexiMood = NexiAvatarView.Mood.CROWN_CELEBRATION,
            headerStartHex = "#059669",
            headerEndHex = "#0D9488",
            accentHex = "#059669",
            softSurfaceHex = "#ECFDF5",
            softBorderHex = "#A7F3D0",
            softTextHex = "#065F46"
        )
    }

    sealed class ActionDestination {
        object None : ActionDestination()
        object AiCredits : ActionDestination()
        data class Plans(val preselectVip: Boolean = false) : ActionDestination()
        object AnnouncementsChat : ActionDestination()
        data class ExternalUrl(val url: String) : ActionDestination()
    }

    data class GlobalAnnouncementSpec(
        val id: String,
        val title: String,
        val message: String,
        val theme: BannerTheme,
        val badgeText: String,
        val nexiMood: NexiAvatarView.Mood,
        val ctaText: String,
        val actionLabel: String = "",
        val actionDestination: ActionDestination = ActionDestination.None,
        val imageUrl: String = "",
        val highlights: List<String> = emptyList()
    )

    fun resolveTheme(rawTheme: String?): BannerTheme {
        return when (rawTheme?.trim()?.uppercase(Locale.ROOT)) {
            "PROMO", "OFFER", "GIFT" -> BannerTheme.PROMO
            "IMPORTANT", "INFO", "NOTICE" -> BannerTheme.IMPORTANT
            "URGENT", "ALERT", "WARNING" -> BannerTheme.URGENT
            "CELEBRATION", "SUCCESS", "MILESTONE" -> BannerTheme.CELEBRATION
            else -> BannerTheme.FEATURE
        }
    }

    fun resolveNexiMood(rawMood: String?, theme: BannerTheme): NexiAvatarView.Mood {
        return when (rawMood?.trim()?.uppercase(Locale.ROOT)) {
            "HAPPY" -> NexiAvatarView.Mood.HAPPY
            "CROWN", "CROWN_CELEBRATION", "CELEBRATION" -> NexiAvatarView.Mood.CROWN_CELEBRATION
            "SPEAKING", "TALK" -> NexiAvatarView.Mood.SPEAKING
            "ALERT", "WARNING" -> NexiAvatarView.Mood.ALERT
            "WINK" -> NexiAvatarView.Mood.WINK
            "SPARKLE", "SPARKLE_CLEAN" -> NexiAvatarView.Mood.SPARKLE_CLEAN
            "MONEY", "MONEY_HAPPY" -> NexiAvatarView.Mood.MONEY_HAPPY
            "SURPRISE" -> NexiAvatarView.Mood.SURPRISE
            "IDLE" -> NexiAvatarView.Mood.IDLE
            else -> theme.defaultNexiMood
        }
    }

    fun parseActionDestination(rawUrl: String?): ActionDestination {
        val clean = rawUrl?.trim().orEmpty()
        if (clean.isEmpty()) return ActionDestination.None
        val lower = clean.lowercase(Locale.ROOT)
        return when {
            lower == "app://ai_credits" || lower == "app://credits" || lower == "app://estudio_ia" ->
                ActionDestination.AiCredits
            lower == "app://plans_vip" || lower == "app://vip" ->
                ActionDestination.Plans(preselectVip = true)
            lower == "app://plans" || lower == "app://pro" || lower == "app://subscription" ->
                ActionDestination.Plans(preselectVip = false)
            lower == "app://announcements" || lower == "app://comunicados" ->
                ActionDestination.AnnouncementsChat
            lower.startsWith("https://") || lower.startsWith("http://") ->
                ActionDestination.ExternalUrl(clean)
            else -> ActionDestination.None
        }
    }

    fun parseHighlights(rawHighlights: Any?): List<String> {
        return when (rawHighlights) {
            is List<*> -> rawHighlights
                .mapNotNull { it?.toString()?.trim() }
                .filter { it.isNotEmpty() }
                .take(4)
            is String -> rawHighlights
                .split("\n")
                .map { it.trim().removePrefix("•").removePrefix("-").trim() }
                .filter { it.isNotEmpty() }
                .take(4)
            else -> emptyList()
        }
    }

    fun buildSpec(
        id: String,
        rawTitle: String?,
        rawMessage: String?,
        rawTheme: String? = null,
        rawBadge: String? = null,
        rawNexiMood: String? = null,
        rawCtaText: String? = null,
        rawActionLabel: String? = null,
        rawActionUrl: String? = null,
        rawImageUrl: String? = null,
        rawHighlights: Any? = null
    ): GlobalAnnouncementSpec {
        val theme = resolveTheme(rawTheme)
        val title = rawTitle?.trim().orEmpty().ifBlank { tr(com.gomezmart.app.R.string.c_aviso_de_gomezmart_2) }
        val message = rawMessage?.trim().orEmpty()
        val badge = rawBadge?.trim().orEmpty().ifBlank { theme.defaultBadge }
        val mood = resolveNexiMood(rawNexiMood, theme)
        val cta = rawCtaText?.trim().orEmpty().ifBlank { tr(com.gomezmart.app.R.string.c_entendido_3) }
        val destination = parseActionDestination(rawActionUrl)
        val actionLabel = if (destination != ActionDestination.None) {
            rawActionLabel?.trim().orEmpty().ifBlank {
                when (destination) {
                    ActionDestination.AiCredits -> tr(com.gomezmart.app.R.string.c_ver_creditos_ia)
                    is ActionDestination.Plans -> "Ver Planes ⭐"
                    ActionDestination.AnnouncementsChat -> "Abrir Comunicados"
                    is ActionDestination.ExternalUrl -> tr(com.gomezmart.app.R.string.c_ver_mas)
                    ActionDestination.None -> ""
                }
            }
        } else {
            ""
        }
        val imageUrl = rawImageUrl?.trim().orEmpty().takeIf {
            it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
        }.orEmpty()

        return GlobalAnnouncementSpec(
            id = id.trim(),
            title = title,
            message = message,
            theme = theme,
            badgeText = badge,
            nexiMood = mood,
            ctaText = cta,
            actionLabel = actionLabel,
            actionDestination = destination,
            imageUrl = imageUrl,
            highlights = parseHighlights(rawHighlights)
        )
    }
}
