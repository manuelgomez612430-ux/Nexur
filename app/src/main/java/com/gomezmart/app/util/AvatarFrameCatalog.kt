package com.gomezmart.app.util

import androidx.annotation.ColorInt

/**
 * Catálogo oficial de personalización de marcos circulares para logos de negocio.
 *
 * Reglas de negocio:
 * - Plan Profesional (`PRO`): desbloquea los 15 colores sólidos de marco.
 * - Plan Empresarial (`PREMIUM`): desbloquea todos los 45 diseños:
 *   15 colores sólidos + 10 degradados estáticos Empresarial + 20 marcos degradados animados Empresarial.
 * - Plan Gratuito (`NORMAL`): puede previsualizar cualquiera en el estudio, pero debe
 *   activar Plan Profesional o Empresarial antes de guardar.
 */
object AvatarFrameCatalog {

    enum class FrameTier {
        PRO_SOLID,
        ENTERPRISE_GRADIENT,
        ENTERPRISE_ANIMATED;

        val isEnterpriseOnly: Boolean
            get() = this != PRO_SOLID
    }

    enum class FrameAnimationStyle {
        SOLID,
        STATIC_GRADIENT,
        IMPERIAL_GOLD_GLINT,
        AURORA_BOREALIS,
        CYBER_NEON_DUAL,
        SOLAR_FLARE,
        GALAXY_NEBULA,
        DIAMOND_PRISM,
        EMERALD_MATRIX_COMET,
        ROYAL_VELVET_CROWN,
        HOLOGRAPHIC_FOIL,
        ELECTRIC_STORM,
        ROSE_CHAMPAGNE_BUBBLES,
        OBSIDIAN_GOLD_BEZEL,
        OCEAN_TIDE_WAVE,
        PHOENIX_EMBERS,
        QUANTUM_ORBIT,
        SUNSET_MIAMI_PULSE,
        TITANIUM_CHRONOGRAPH,
        JADE_DRAGON_YINYANG,
        SAKURA_BREEZE,
        SUPERNOVA_ELITE
    }

    data class AvatarFrameSpec(
        val id: String,
        val name: String,
        val subtitle: String,
        val tier: FrameTier,
        @param:ColorInt val primaryColor: Int,
        val palette: IntArray,
        val animationStyle: FrameAnimationStyle,
        val cycleDurationMs: Long = 3200L,
    ) {
        val isAnimated: Boolean
            get() = (tier == FrameTier.ENTERPRISE_ANIMATED) &&
                (animationStyle != FrameAnimationStyle.SOLID) &&
                (animationStyle != FrameAnimationStyle.STATIC_GRADIENT)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            return other is AvatarFrameSpec && id == other.id
        }

        override fun hashCode(): Int = id.hashCode()
    }

    /**
     * 15 colores sólidos para Plan Profesional (y también desbloqueados en Plan Empresarial).
     */
    val PRO_SOLID_FRAMES: List<AvatarFrameSpec> = listOf(
        AvatarFrameSpec(
            id = "solid_pro_blue",
            name = "Azul Pro",
            subtitle = tr(com.gomezmart.app.R.string.c_clasico_profesional),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFF2563EB.toInt(),
            palette = intArrayOf(0xFF2563EB.toInt(), 0xFF1D4ED8.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_royal_purple",
            name = "Púrpura Real",
            subtitle = tr(com.gomezmart.app.R.string.c_elegante_y_moderno),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFF7C3AED.toInt(),
            palette = intArrayOf(0xFF7C3AED.toInt(), 0xFF6D28D9.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_emerald",
            name = "Esmeralda",
            subtitle = tr(com.gomezmart.app.R.string.c_confianza_y_frescura),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFF059669.toInt(),
            palette = intArrayOf(0xFF059669.toInt(), 0xFF047857.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_crimson",
            name = "Rojo Carmesí",
            subtitle = tr(com.gomezmart.app.R.string.c_fuerza_y_atencion),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFFDC2626.toInt(),
            palette = intArrayOf(0xFFDC2626.toInt(), 0xFFB91C1C.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_amber_gold",
            name = "Ámbar Dorado",
            subtitle = tr(com.gomezmart.app.R.string.c_calido_y_distinguido),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFFD97706.toInt(),
            palette = intArrayOf(0xFFD97706.toInt(), 0xFFB45309.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_magenta",
            name = "Fucsia Vivo",
            subtitle = tr(com.gomezmart.app.R.string.c_creativo_y_vibrante),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFFDB2777.toInt(),
            palette = intArrayOf(0xFFDB2777.toInt(), 0xFFBE185D.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_cyan",
            name = "Turquesa Cian",
            subtitle = tr(com.gomezmart.app.R.string.c_limpio_y_tecnologico),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFF0891B2.toInt(),
            palette = intArrayOf(0xFF0891B2.toInt(), 0xFF0E7490.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_sunset_orange",
            name = "Naranja Coral",
            subtitle = tr(com.gomezmart.app.R.string.c_energia_comercial),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFFEA580C.toInt(),
            palette = intArrayOf(0xFFEA580C.toInt(), 0xFFC2410C.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_obsidian",
            name = "Obsidiana",
            subtitle = "Minimalista sobrio",
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFF0F172A.toInt(),
            palette = intArrayOf(0xFF0F172A.toInt(), 0xFF1E293B.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_teal_mint",
            name = "Verde Menta",
            subtitle = tr(com.gomezmart.app.R.string.c_natural_y_equilibrado),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFF0D9488.toInt(),
            palette = intArrayOf(0xFF0D9488.toInt(), 0xFF0F766E.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_gold_24k",
            name = "Oro 24K",
            subtitle = tr(com.gomezmart.app.R.string.c_dorado_luminoso_clasico),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFFEAB308.toInt(),
            palette = intArrayOf(0xFFEAB308.toInt(), 0xFFCA8A04.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_platinum",
            name = "Platino Puro",
            subtitle = tr(com.gomezmart.app.R.string.c_acabado_metalico_ejecutivo),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFF94A3B8.toInt(),
            palette = intArrayOf(0xFF94A3B8.toInt(), 0xFF64748B.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_burgundy",
            name = "Borgoña Imperial",
            subtitle = tr(com.gomezmart.app.R.string.c_vino_tinto_de_alta_distincion),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFF881337.toInt(),
            palette = intArrayOf(0xFF881337.toInt(), 0xFF4C0519.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_midnight_indigo",
            name = "Índigo Nocturno",
            subtitle = "Elegancia corporativa profunda",
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFF312E81.toInt(),
            palette = intArrayOf(0xFF312E81.toInt(), 0xFF1E1B4B.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        ),
        AvatarFrameSpec(
            id = "solid_rose_gold",
            name = "Oro Rosado",
            subtitle = tr(com.gomezmart.app.R.string.c_tono_calido_suave_y_moderno),
            tier = FrameTier.PRO_SOLID,
            primaryColor = 0xFFE17C89.toInt(),
            palette = intArrayOf(0xFFE17C89.toInt(), 0xFFBE5A6A.toInt()),
            animationStyle = FrameAnimationStyle.SOLID
        )
    )

    /**
     * 10 marcos de colores degradados estáticos exclusivos para Plan Empresarial.
     */
    val ENTERPRISE_GRADIENT_FRAMES: List<AvatarFrameSpec> = listOf(
        AvatarFrameSpec(
            id = "ent_grad_golden_sunset",
            name = "Atardecer Dorado",
            subtitle = tr(com.gomezmart.app.R.string.c_degradado_ambar_coral_y_fucsia),
            tier = FrameTier.ENTERPRISE_GRADIENT,
            primaryColor = 0xFFF59E0B.toInt(),
            palette = intArrayOf(0xFFF59E0B.toInt(), 0xFFEF4444.toInt(), 0xFFEC4899.toInt()),
            animationStyle = FrameAnimationStyle.STATIC_GRADIENT
        ),
        AvatarFrameSpec(
            id = "ent_grad_royal_ocean",
            name = "Océano Real",
            subtitle = "Degradado azul zafiro a turquesa",
            tier = FrameTier.ENTERPRISE_GRADIENT,
            primaryColor = 0xFF1D4ED8.toInt(),
            palette = intArrayOf(0xFF1D4ED8.toInt(), 0xFF06B6D4.toInt(), 0xFF34D399.toInt()),
            animationStyle = FrameAnimationStyle.STATIC_GRADIENT
        ),
        AvatarFrameSpec(
            id = "ent_grad_cosmic_violet",
            name = "Violeta Cósmico",
            subtitle = tr(com.gomezmart.app.R.string.c_degradado_indigo_purpura_y_rosa),
            tier = FrameTier.ENTERPRISE_GRADIENT,
            primaryColor = 0xFF7C3AED.toInt(),
            palette = intArrayOf(0xFF4F46E5.toInt(), 0xFF9333EA.toInt(), 0xFFEC4899.toInt()),
            animationStyle = FrameAnimationStyle.STATIC_GRADIENT
        ),
        AvatarFrameSpec(
            id = "ent_grad_emerald_gold",
            name = "Esmeralda y Oro",
            subtitle = "Degradado jade intenso a dorado",
            tier = FrameTier.ENTERPRISE_GRADIENT,
            primaryColor = 0xFF059669.toInt(),
            palette = intArrayOf(0xFF047857.toInt(), 0xFF10B981.toInt(), 0xFFF59E0B.toInt()),
            animationStyle = FrameAnimationStyle.STATIC_GRADIENT
        ),
        AvatarFrameSpec(
            id = "ent_grad_crimson_flame",
            name = "Llama Carmesí",
            subtitle = tr(com.gomezmart.app.R.string.c_degradado_rubi_oscuro_a_naranja_vivo),
            tier = FrameTier.ENTERPRISE_GRADIENT,
            primaryColor = 0xFFDC2626.toInt(),
            palette = intArrayOf(0xFF7F1D1D.toInt(), 0xFFDC2626.toInt(), 0xFFFB923C.toInt()),
            animationStyle = FrameAnimationStyle.STATIC_GRADIENT
        ),
        AvatarFrameSpec(
            id = "ent_grad_midnight_silver",
            name = "Medianoche Plata",
            subtitle = "Degradado grafito a plata pulida",
            tier = FrameTier.ENTERPRISE_GRADIENT,
            primaryColor = 0xFF334155.toInt(),
            palette = intArrayOf(0xFF0F172A.toInt(), 0xFF475569.toInt(), 0xFFCBD5E1.toInt()),
            animationStyle = FrameAnimationStyle.STATIC_GRADIENT
        ),
        AvatarFrameSpec(
            id = "ent_grad_champagne_pearl",
            name = "Champán Perla",
            subtitle = "Degradado oro suave a perla rosada",
            tier = FrameTier.ENTERPRISE_GRADIENT,
            primaryColor = 0xFFD97706.toInt(),
            palette = intArrayOf(0xFFB45309.toInt(), 0xFFFDE68A.toInt(), 0xFFF472B6.toInt()),
            animationStyle = FrameAnimationStyle.STATIC_GRADIENT
        ),
        AvatarFrameSpec(
            id = "ent_grad_nordic_ice",
            name = "Hielo Nórdico",
            subtitle = "Degradado cielo profundo a cristal",
            tier = FrameTier.ENTERPRISE_GRADIENT,
            primaryColor = 0xFF0284C7.toInt(),
            palette = intArrayOf(0xFF0284C7.toInt(), 0xFF38BDF8.toInt(), 0xFFE0F2FE.toInt()),
            animationStyle = FrameAnimationStyle.STATIC_GRADIENT
        ),
        AvatarFrameSpec(
            id = "ent_grad_tropical_mango",
            name = "Mango Tropical",
            subtitle = tr(com.gomezmart.app.R.string.c_degradado_mandarina_sol_y_menta),
            tier = FrameTier.ENTERPRISE_GRADIENT,
            primaryColor = 0xFFEA580C.toInt(),
            palette = intArrayOf(0xFFEA580C.toInt(), 0xFFFACC15.toInt(), 0xFF10B981.toInt()),
            animationStyle = FrameAnimationStyle.STATIC_GRADIENT
        ),
        AvatarFrameSpec(
            id = "ent_grad_velvet_berry",
            name = "Frutos del Bosque",
            subtitle = tr(com.gomezmart.app.R.string.c_degradado_borgona_frambuesa_y_uva),
            tier = FrameTier.ENTERPRISE_GRADIENT,
            primaryColor = 0xFFBE185D.toInt(),
            palette = intArrayOf(0xFF4C0519.toInt(), 0xFFBE185D.toInt(), 0xFF7C3AED.toInt()),
            animationStyle = FrameAnimationStyle.STATIC_GRADIENT
        )
    )

    /**
     * 20 marcos degradados y animados completamente distintos exclusivos de Plan Empresarial.
     */
    val ENTERPRISE_ANIMATED_FRAMES: List<AvatarFrameSpec> = listOf(
        AvatarFrameSpec(
            id = "ent_imperial_gold",
            name = "Oro Imperial",
            subtitle = tr(com.gomezmart.app.R.string.c_oro_liquido_24k_destellos_diamante),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFFF59E0B.toInt(),
            palette = intArrayOf(
                0xFFB45309.toInt(),
                0xFFF59E0B.toInt(),
                0xFFFEF08A.toInt(),
                0xFFD97706.toInt(),
                0xFFFFFBEB.toInt(),
                0xFFB45309.toInt()
            ),
            animationStyle = FrameAnimationStyle.IMPERIAL_GOLD_GLINT,
            cycleDurationMs = 3400L
        ),
        AvatarFrameSpec(
            id = "ent_aurora_borealis",
            name = "Aurora Boreal",
            subtitle = tr(com.gomezmart.app.R.string.c_ondas_polares_esmeralda_y_violeta),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF10B981.toInt(),
            palette = intArrayOf(
                0xFF0EA5E9.toInt(),
                0xFF10B981.toInt(),
                0xFF34D399.toInt(),
                0xFF8B5CF6.toInt(),
                0xFF06B6D4.toInt(),
                0xFF0EA5E9.toInt()
            ),
            animationStyle = FrameAnimationStyle.AURORA_BOREALIS,
            cycleDurationMs = 4200L
        ),
        AvatarFrameSpec(
            id = "ent_cyber_neon",
            name = "Ciber Neón",
            subtitle = tr(com.gomezmart.app.R.string.c_doble_arco_laser_contrarrotatorio),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF06B6D4.toInt(),
            palette = intArrayOf(
                0xFF0F172A.toInt(),
                0xFF00F5FF.toInt(),
                0xFFFF1E8E.toInt(),
                0xFF7C3AED.toInt()
            ),
            animationStyle = FrameAnimationStyle.CYBER_NEON_DUAL,
            cycleDurationMs = 2600L
        ),
        AvatarFrameSpec(
            id = "ent_solar_flare",
            name = "Llamarada Solar",
            subtitle = tr(com.gomezmart.app.R.string.c_nucleo_magma_pulsante_y_corona_solar),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFFF97316.toInt(),
            palette = intArrayOf(
                0xFF991B1B.toInt(),
                0xFFEA580C.toInt(),
                0xFFFACC15.toInt(),
                0xFFFEF08A.toInt(),
                0xFFDC2626.toInt(),
                0xFF991B1B.toInt()
            ),
            animationStyle = FrameAnimationStyle.SOLAR_FLARE,
            cycleDurationMs = 2800L
        ),
        AvatarFrameSpec(
            id = "ent_galaxy_nebula",
            name = "Nebulosa Galáctica",
            subtitle = tr(com.gomezmart.app.R.string.c_espacio_profundo_y_constelacion_viva),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF6366F1.toInt(),
            palette = intArrayOf(
                0xFF1E1B4B.toInt(),
                0xFF4F46E5.toInt(),
                0xFFC026D3.toInt(),
                0xFF38BDF8.toInt(),
                0xFF312E81.toInt(),
                0xFF1E1B4B.toInt()
            ),
            animationStyle = FrameAnimationStyle.GALAXY_NEBULA,
            cycleDurationMs = 4600L
        ),
        AvatarFrameSpec(
            id = "ent_diamond_prism",
            name = "Prisma Diamante",
            subtitle = tr(com.gomezmart.app.R.string.c_platino_facetado_con_reflejos_arcoiris),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF94A3B8.toInt(),
            palette = intArrayOf(
                0xFFCBD5E1.toInt(),
                0xFFFFFFFF.toInt(),
                0xFFBAE6FD.toInt(),
                0xFFE9D5FF.toInt(),
                0xFFFBCFE8.toInt(),
                0xFFCBD5E1.toInt()
            ),
            animationStyle = FrameAnimationStyle.DIAMOND_PRISM,
            cycleDurationMs = 3000L
        ),
        AvatarFrameSpec(
            id = "ent_emerald_matrix",
            name = "Pulso Esmeralda",
            subtitle = tr(com.gomezmart.app.R.string.c_estelas_gemelas_neon_de_alta_velocidad),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF10B981.toInt(),
            palette = intArrayOf(
                0xFF022C22.toInt(),
                0xFF065F46.toInt(),
                0xFF10B981.toInt(),
                0xFF6EE7B7.toInt(),
                0xFFECFDF5.toInt()
            ),
            animationStyle = FrameAnimationStyle.EMERALD_MATRIX_COMET,
            cycleDurationMs = 2400L
        ),
        AvatarFrameSpec(
            id = "ent_royal_velvet",
            name = "Terciopelo Real",
            subtitle = tr(com.gomezmart.app.R.string.c_borgona_imperial_con_corona_dorada),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF881337.toInt(),
            palette = intArrayOf(
                0xFF4C0519.toInt(),
                0xFF881337.toInt(),
                0xFF581C87.toInt(),
                0xFFFDE047.toInt(),
                0xFF4C0519.toInt()
            ),
            animationStyle = FrameAnimationStyle.ROYAL_VELVET_CROWN,
            cycleDurationMs = 3800L
        ),
        AvatarFrameSpec(
            id = "ent_holographic_foil",
            name = "Holográfico 3D",
            subtitle = tr(com.gomezmart.app.R.string.c_lamina_iridiscente_con_haz_diagonal),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFFA78BFA.toInt(),
            palette = intArrayOf(
                0xFF67E8F9.toInt(),
                0xFFC4B5FD.toInt(),
                0xFFF9A8D4.toInt(),
                0xFFFDE68A.toInt(),
                0xFF86EFAC.toInt(),
                0xFF67E8F9.toInt()
            ),
            animationStyle = FrameAnimationStyle.HOLOGRAPHIC_FOIL,
            cycleDurationMs = 3200L
        ),
        AvatarFrameSpec(
            id = "ent_electric_storm",
            name = "Tormenta Eléctrica",
            subtitle = tr(com.gomezmart.app.R.string.c_cobalto_cargado_con_descargas_de_plasma),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF2563EB.toInt(),
            palette = intArrayOf(
                0xFF0F172A.toInt(),
                0xFF1D4ED8.toInt(),
                0xFF38BDF8.toInt(),
                0xFFE0F2FE.toInt(),
                0xFF1E3A8A.toInt(),
                0xFF0F172A.toInt()
            ),
            animationStyle = FrameAnimationStyle.ELECTRIC_STORM,
            cycleDurationMs = 2200L
        ),
        AvatarFrameSpec(
            id = "ent_rose_champagne",
            name = "Champán Rosa",
            subtitle = tr(com.gomezmart.app.R.string.c_oro_rosado_con_burbujas_perladas),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFFF43F5E.toInt(),
            palette = intArrayOf(
                0xFF9F1239.toInt(),
                0xFFFB7185.toInt(),
                0xFFFDE68A.toInt(),
                0xFFFFE4E6.toInt(),
                0xFFE11D48.toInt(),
                0xFF9F1239.toInt()
            ),
            animationStyle = FrameAnimationStyle.ROSE_CHAMPAGNE_BUBBLES,
            cycleDurationMs = 3600L
        ),
        AvatarFrameSpec(
            id = "ent_obsidian_gold",
            name = "Obsidiana y Oro",
            subtitle = tr(com.gomezmart.app.R.string.c_bisel_negro_mate_con_doble_arco),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF111827.toInt(),
            palette = intArrayOf(
                0xFF090D16.toInt(),
                0xFF1F2937.toInt(),
                0xFFD97706.toInt(),
                0xFFFACC15.toInt(),
                0xFFFEF9C3.toInt()
            ),
            animationStyle = FrameAnimationStyle.OBSIDIAN_GOLD_BEZEL,
            cycleDurationMs = 3400L
        ),
        AvatarFrameSpec(
            id = "ent_ocean_tide",
            name = "Marea Oceánica",
            subtitle = tr(com.gomezmart.app.R.string.c_corriente_zafiro_con_reflejos_de_espuma),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF0284C7.toInt(),
            palette = intArrayOf(
                0xFF0C4A6E.toInt(),
                0xFF0284C7.toInt(),
                0xFF22D3EE.toInt(),
                0xFFA5F3FC.toInt(),
                0xFF0369A1.toInt(),
                0xFF0C4A6E.toInt()
            ),
            animationStyle = FrameAnimationStyle.OCEAN_TIDE_WAVE,
            cycleDurationMs = 3900L
        ),
        AvatarFrameSpec(
            id = "ent_phoenix_wings",
            name = "Fénix Carmesí",
            subtitle = tr(com.gomezmart.app.R.string.c_latido_de_fuego_y_chispas_ascendentes),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFFE11D48.toInt(),
            palette = intArrayOf(
                0xFF7F1D1D.toInt(),
                0xFFE11D48.toInt(),
                0xFFF97316.toInt(),
                0xFFFDE047.toInt(),
                0xFFBE123C.toInt(),
                0xFF7F1D1D.toInt()
            ),
            animationStyle = FrameAnimationStyle.PHOENIX_EMBERS,
            cycleDurationMs = 2700L
        ),
        AvatarFrameSpec(
            id = "ent_quantum_orbit",
            name = "Órbita Cuántica",
            subtitle = tr(com.gomezmart.app.R.string.c_halo_tecnologico_con_3_satelites_armonic),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF7C3AED.toInt(),
            palette = intArrayOf(
                0xFF1E1B4B.toInt(),
                0xFF6D28D9.toInt(),
                0xFF06B6D4.toInt(),
                0xFFA78BFA.toInt(),
                0xFFE0F2FE.toInt()
            ),
            animationStyle = FrameAnimationStyle.QUANTUM_ORBIT,
            cycleDurationMs = 3000L
        ),
        AvatarFrameSpec(
            id = "ent_sunset_miami",
            name = "Atardecer Miami",
            subtitle = tr(com.gomezmart.app.R.string.c_degradado_synthwave_con_pulso_ritmico),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFFEC4899.toInt(),
            palette = intArrayOf(
                0xFFFF5F6D.toInt(),
                0xFFFFC371.toInt(),
                0xFFEC4899.toInt(),
                0xFF8B5CF6.toInt(),
                0xFFFF5F6D.toInt()
            ),
            animationStyle = FrameAnimationStyle.SUNSET_MIAMI_PULSE,
            cycleDurationMs = 3100L
        ),
        AvatarFrameSpec(
            id = "ent_titanium_gear",
            name = "Cronógrafo Titanio",
            subtitle = tr(com.gomezmart.app.R.string.c_bisel_de_reloj_suizo_con_aguja),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF64748B.toInt(),
            palette = intArrayOf(
                0xFF334155.toInt(),
                0xFF94A3B8.toInt(),
                0xFFF1F5F9.toInt(),
                0xFF475569.toInt(),
                0xFF38BDF8.toInt()
            ),
            animationStyle = FrameAnimationStyle.TITANIUM_CHRONOGRAPH,
            cycleDurationMs = 4000L
        ),
        AvatarFrameSpec(
            id = "ent_jade_dragon",
            name = "Jade Imperial",
            subtitle = tr(com.gomezmart.app.R.string.c_dualidad_jade_y_oro_antiguo_giratorio),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF047857.toInt(),
            palette = intArrayOf(
                0xFF064E3B.toInt(),
                0xFF10B981.toInt(),
                0xFFD97706.toInt(),
                0xFFFDE68A.toInt(),
                0xFF047857.toInt(),
                0xFF064E3B.toInt()
            ),
            animationStyle = FrameAnimationStyle.JADE_DRAGON_YINYANG,
            cycleDurationMs = 3700L
        ),
        AvatarFrameSpec(
            id = "ent_sakura_breeze",
            name = "Brisa Sakura",
            subtitle = tr(com.gomezmart.app.R.string.c_perla_rosada_con_petalos_giratorios),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFFF472B6.toInt(),
            palette = intArrayOf(
                0xFFFBCFE8.toInt(),
                0xFFF472B6.toInt(),
                0xFFFDF2F8.toInt(),
                0xFFEC4899.toInt(),
                0xFFFCE7F3.toInt(),
                0xFFFBCFE8.toInt()
            ),
            animationStyle = FrameAnimationStyle.SAKURA_BREEZE,
            cycleDurationMs = 4100L
        ),
        AvatarFrameSpec(
            id = "ent_supernova",
            name = "Supernova Elite",
            subtitle = tr(com.gomezmart.app.R.string.c_energia_multiespectro_estrellas_4_puntas),
            tier = FrameTier.ENTERPRISE_ANIMATED,
            primaryColor = 0xFF8B5CF6.toInt(),
            palette = intArrayOf(
                0xFFF59E0B.toInt(),
                0xFFEC4899.toInt(),
                0xFF8B5CF6.toInt(),
                0xFF06B6D4.toInt(),
                0xFF10B981.toInt(),
                0xFFF59E0B.toInt()
            ),
            animationStyle = FrameAnimationStyle.SUPERNOVA_ELITE,
            cycleDurationMs = 2900L
        )
    )

    val ALL_ENTERPRISE_FRAMES: List<AvatarFrameSpec> =
        ENTERPRISE_GRADIENT_FRAMES + ENTERPRISE_ANIMATED_FRAMES

    val ALL_FRAMES: List<AvatarFrameSpec> =
        PRO_SOLID_FRAMES + ENTERPRISE_GRADIENT_FRAMES + ENTERPRISE_ANIMATED_FRAMES

    private val framesById: Map<String, AvatarFrameSpec> = ALL_FRAMES.associateBy(AvatarFrameSpec::id)

    fun findById(frameId: String?): AvatarFrameSpec? {
        val clean = frameId?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return framesById[clean]
    }

    /**
     * Determina si un usuario con el plan [planTier] tiene desbloqueado el marco [spec] para guardarlo.
     * - Plan Empresarial (`PREMIUM`): desbloquea los 45 diseños (15 sólidos + 10 degradados + 20 animados).
     * - Plan Profesional (`PRO`): desbloquea los 15 colores sólidos.
     * - Plan Gratuito (`NORMAL`): ninguno desbloqueado (solo vista previa).
     */
    fun isUnlockedFor(spec: AvatarFrameSpec, planTier: UserPlanVisualHelper.PlanTier): Boolean {
        return when (planTier) {
            UserPlanVisualHelper.PlanTier.PREMIUM -> true
            UserPlanVisualHelper.PlanTier.PRO -> spec.tier == FrameTier.PRO_SOLID
            UserPlanVisualHelper.PlanTier.NORMAL -> false
        }
    }

    /**
     * Devuelve el código de plan requerido de [BillingManager] para desbloquear [spec].
     */
    fun requiredBillingTierFor(spec: AvatarFrameSpec): String {
        return when (spec.tier) {
            FrameTier.PRO_SOLID -> BillingManager.TIER_PRO_15
            FrameTier.ENTERPRISE_GRADIENT,
            FrameTier.ENTERPRISE_ANIMATED -> BillingManager.TIER_VIP_30
        }
    }

    /**
     * Resuelve el marco efectivo a mostrar en producción para un negocio según su plan activo.
     * Si el negocio bajó de plan (por ejemplo tenía un marco Empresarial y ahora es Pro o Gratis),
     * devuelve `null` para caer limpiamente al aro predeterminado de su plan vigente.
     */
    fun resolveEffectiveFrame(
        frameId: String?,
        planTier: UserPlanVisualHelper.PlanTier
    ): AvatarFrameSpec? {
        if (!planTier.isPaidOrCourtesy) return null
        val spec = findById(frameId) ?: return null
        return if (isUnlockedFor(spec, planTier)) spec else null
    }
}
