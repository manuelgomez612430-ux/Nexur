package com.gomezmart.app.util

import com.gomezmart.app.data.ProductStoreConfig
import com.gomezmart.app.data.StorePromoBanner
import java.text.Normalizer
import java.util.Locale

/**
 * Validador de cumplimiento comercial, protección al consumidor y políticas
 * de bienes prohibidos (Google Play + normativa local) para tiendas PRODUCTS.
 */
object ProductStoreComplianceValidator {

    data class ChecklistItem(
        val id: String,
        val label: String,
        val completed: Boolean,
        val subtitle: String = "",
        val actionLabel: String = "Completar"
    )

    data class ReadinessSummary(
        val items: List<ChecklistItem>,
        val blockingErrors: List<String>
    ) {
        val completedCount: Int get() = items.count { it.completed }
        val totalCount: Int get() = items.size
        val isReadyToPublish: Boolean get() = completedCount == totalCount && blockingErrors.isEmpty()
    }

    private val prohibitedCommercialPhrases = listOf(
        "arma de fuego",
        "armas de fuego",
        "municiones",
        "explosivos",
        "marihuana",
        "cocaina",
        "drogas",
        "estupefacientes",
        "venta de recetas",
        "medicamento controlado sin receta",
        "documentos falsos",
        "dni falso",
        "billetes falsos",
        "tarjetas clonadas",
        "cuentas robadas",
        "replica exacta original",
        "sin reclamos bajo ninguna circunstancia",
        "deposita primero para reservar sin garantia",
        "envia tu clave bancaria"
    )

    fun findProhibitedPhrases(vararg texts: String): List<String> {
        val combined = texts.joinToString(" ") { normalize(it) }
        if (combined.isBlank()) return emptyList()
        return prohibitedCommercialPhrases.filter { phrase ->
            combined.contains(normalize(phrase))
        }
    }

    fun evaluatePublishReadiness(
        storeName: String,
        storeDescription: String,
        storePhone: String,
        storeAddress: String,
        activeProductsCount: Int,
        config: ProductStoreConfig,
        promos: List<StorePromoBanner> = emptyList(),
        storeLogoUrl: String? = null,
        storeCoverUrl: String? = null
    ): ReadinessSummary {
        val errors = mutableListOf<String>()

        val validName = storeName.trim().length >= 3 &&
            !storeName.equals("Mi Negocio", ignoreCase = true) &&
            !storeName.equals("Mi Tienda", ignoreCase = true) &&
            !storeName.equals("Tienda GoMezMart", ignoreCase = true)

        val hasIdentity = validName && config.businessCategoryLabel.isNotBlank()
        if (!hasIdentity) {
            errors.add(tr(com.gomezmart.app.R.string.c_define_el_nombre_comercial_y_la))
        }

        val hasLogo = !storeLogoUrl.isNullOrBlank()
        val hasCover = !storeCoverUrl.isNullOrBlank()
        if (!hasLogo) {
            errors.add(tr(com.gomezmart.app.R.string.c_sube_el_logo_de_tu_tienda))
        }
        if (!hasCover) {
            errors.add(tr(com.gomezmart.app.R.string.c_sube_una_foto_de_portada_para_3))
        }

        val hasCatalog = activeProductsCount >= 1
        if (!hasCatalog) {
            errors.add(tr(com.gomezmart.app.R.string.c_agrega_al_menos_1_producto_activo))
        }

        val hasLogistics = config.isConfigured &&
            (config.offersDelivery || config.offersStorePickup || config.offersNationalShipping) &&
            config.deliveryFee >= 0.0
        if (!hasLogistics) {
            errors.add(tr(com.gomezmart.app.R.string.c_configura_tus_opciones_de_delivery_retir))
        }

        val hasPolicyAndContact = config.returnPolicyDetail.trim().length >= 10 &&
            (storePhone.trim().length >= 6 ||
                storeAddress.trim().length >= 4 ||
                config.deliveryZoneLabel.trim().length >= 3)
        if (!hasPolicyAndContact) {
            errors.add(tr(com.gomezmart.app.R.string.c_indica_tu_politica_de_cambios_garantia))
        }

        val hasCommerceTerms = config.commerceTermsAccepted &&
            config.commerceTermsVersion == ProductStoreConfig.CURRENT_COMMERCE_TERMS_VERSION
        if (!hasCommerceTerms) {
            errors.add(tr(com.gomezmart.app.R.string.c_acepta_el_compromiso_de_comercio_respons))
        }

        val promoTexts = promos.flatMap { listOf(it.title, it.subtitle, it.badgeText) }
        val flagged = findProhibitedPhrases(
            storeName,
            storeDescription,
            config.returnPolicyDetail,
            config.warrantySummary,
            config.nationalShippingNote,
            *promoTexts.toTypedArray()
        )
        if (flagged.isNotEmpty()) {
            errors.add(tr(com.gomezmart.app.R.string.c_se_detectaron_frases_o_bienes_prohibidos, flagged.first()))
        }

        val items = listOf(
            ChecklistItem(
                id = "IDENTITY",
                label = tr(com.gomezmart.app.R.string.c_nombre_comercial_y_rubro),
                completed = hasIdentity,
                subtitle = tr(com.gomezmart.app.R.string.c_identidad_visible_de_tu_tienda),
                actionLabel = "Editar"
            ),
            ChecklistItem(
                id = "LOGO",
                label = tr(com.gomezmart.app.R.string.c_logo_de_la_tienda),
                completed = hasLogo,
                subtitle = tr(com.gomezmart.app.R.string.c_imagen_de_perfil_visible_en_el),
                actionLabel = "Subir"
            ),
            ChecklistItem(
                id = "COVER",
                label = tr(com.gomezmart.app.R.string.c_foto_de_portada),
                completed = hasCover,
                subtitle = tr(com.gomezmart.app.R.string.c_banner_principal_de_tu_tienda),
                actionLabel = "Subir"
            ),
            ChecklistItem(
                id = "CATALOG",
                label = tr(com.gomezmart.app.R.string.c_catalogo_de_productos),
                completed = hasCatalog,
                subtitle = tr(com.gomezmart.app.R.string.c_al_menos_1_producto_publicado_en, activeProductsCount),
                actionLabel = "Agregar"
            ),
            ChecklistItem(
                id = "LOGISTICS",
                label = tr(com.gomezmart.app.R.string.c_envios_retiro_y_horarios),
                completed = hasLogistics,
                subtitle = tr(com.gomezmart.app.R.string.c_como_entregas_y_en_que_horario),
                actionLabel = "Configurar"
            ),
            ChecklistItem(
                id = "POLICY",
                label = tr(com.gomezmart.app.R.string.c_politica_de_cambios_y_contacto),
                completed = hasPolicyAndContact,
                subtitle = tr(com.gomezmart.app.R.string.c_garantia_y_canal_de_atencion_al),
                actionLabel = "Editar"
            ),
            ChecklistItem(
                id = "TERMS",
                label = tr(com.gomezmart.app.R.string.c_compromiso_de_comercio_responsable_2),
                completed = hasCommerceTerms,
                subtitle = tr(com.gomezmart.app.R.string.c_reglas_de_venta_transparente),
                actionLabel = "Aceptar"
            )
        )

        return ReadinessSummary(items = items, blockingErrors = errors)
    }

    private fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return decomposed.replace("\\p{InCombiningDiacriticalMarks}+".toRegex(), "")
    }
}
