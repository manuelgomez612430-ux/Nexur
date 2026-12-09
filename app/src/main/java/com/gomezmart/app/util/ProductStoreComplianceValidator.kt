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
            errors.add("Define el nombre comercial y la categoría de tu tienda.")
        }

        val hasLogo = !storeLogoUrl.isNullOrBlank()
        val hasCover = !storeCoverUrl.isNullOrBlank()
        if (!hasLogo) {
            errors.add("Sube el logo de tu tienda.")
        }
        if (!hasCover) {
            errors.add("Sube una foto de portada para tu tienda.")
        }

        val hasCatalog = activeProductsCount >= 1
        if (!hasCatalog) {
            errors.add("Agrega al menos 1 producto activo con precio en tu inventario.")
        }

        val hasLogistics = config.isConfigured &&
            (config.offersDelivery || config.offersStorePickup || config.offersNationalShipping) &&
            config.deliveryFee >= 0.0
        if (!hasLogistics) {
            errors.add("Configura tus opciones de delivery, retiro en local o envíos nacionales y tu horario.")
        }

        val hasPolicyAndContact = config.returnPolicyDetail.trim().length >= 10 &&
            (storePhone.trim().length >= 6 ||
                storeAddress.trim().length >= 4 ||
                config.deliveryZoneLabel.trim().length >= 3)
        if (!hasPolicyAndContact) {
            errors.add("Indica tu política de cambios/garantía y un canal de contacto o zona de cobertura.")
        }

        val hasCommerceTerms = config.commerceTermsAccepted &&
            config.commerceTermsVersion == ProductStoreConfig.CURRENT_COMMERCE_TERMS_VERSION
        if (!hasCommerceTerms) {
            errors.add("Acepta el Compromiso de Comercio Responsable antes de publicar.")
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
            errors.add("Se detectaron frases o bienes prohibidos por políticas de seguridad: \"${flagged.first()}\".")
        }

        val items = listOf(
            ChecklistItem(
                id = "IDENTITY",
                label = "Nombre comercial y rubro",
                completed = hasIdentity,
                subtitle = "Identidad visible de tu tienda",
                actionLabel = "Editar"
            ),
            ChecklistItem(
                id = "LOGO",
                label = "Logo de la tienda",
                completed = hasLogo,
                subtitle = "Imagen de perfil visible en el Mercado",
                actionLabel = "Subir"
            ),
            ChecklistItem(
                id = "COVER",
                label = "Foto de portada",
                completed = hasCover,
                subtitle = "Banner principal de tu tienda",
                actionLabel = "Subir"
            ),
            ChecklistItem(
                id = "CATALOG",
                label = "Catálogo de productos",
                completed = hasCatalog,
                subtitle = "Al menos 1 producto publicado ($activeProductsCount en catálogo)",
                actionLabel = "Agregar"
            ),
            ChecklistItem(
                id = "LOGISTICS",
                label = "Envíos, retiro y horarios",
                completed = hasLogistics,
                subtitle = "Cómo entregas y en qué horario atiendes",
                actionLabel = "Configurar"
            ),
            ChecklistItem(
                id = "POLICY",
                label = "Política de cambios y contacto",
                completed = hasPolicyAndContact,
                subtitle = "Garantía y canal de atención al cliente",
                actionLabel = "Editar"
            ),
            ChecklistItem(
                id = "TERMS",
                label = "Compromiso de comercio responsable",
                completed = hasCommerceTerms,
                subtitle = "Reglas de venta transparente",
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
