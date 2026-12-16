package com.gomezmart.app.data
import com.gomezmart.app.util.tr

/**
 * Configuración comercial, logística, horarios, políticas y cumplimiento
 * para páginas de tiendas de productos (rubro PRODUCTS) en GoMezMart.
 *
 * Se almacena en `users/{uid}/settings/PRODUCTS` bajo el campo `product_store_config`
 * y las promociones bajo `store_promos`. Totalmente retrocompatible con tiendas existentes.
 */
data class ProductStoreConfig(
    val businessCategory: String = "",
    val businessCategoryLabel: String = "",
    val entityType: String = ENTITY_INDEPENDENT,
    val taxId: String = "",
    val receiptTypes: List<String> = emptyList(),
    val availabilityMode: String = AVAILABILITY_AUTO_SCHEDULE,
    val preparationTimeLabel: String = "",
    val weeklySchedule: Map<String, String> = emptyMap(),
    val offersDelivery: Boolean = false,
    val deliveryFee: Double = 0.0,
    val freeDeliveryMinAmount: Double = 0.0,
    val deliveryZoneLabel: String = "",
    val offersStorePickup: Boolean = false,
    val pickupNote: String = "",
    val offersNationalShipping: Boolean = false,
    val nationalShippingNote: String = "",
    /** Envío internacional: compradores de cualquier país (requiere envíos nacionales activos). */
    val offersGlobalShipping: Boolean = false,
    val isOnlineOnly: Boolean = false,
    val returnPolicyType: String = "",
    val returnPolicyDetail: String = "",
    val warrantySummary: String = "",
    val featuredProductIds: List<String> = emptyList(),
    val showOutOfStock: Boolean = true,
    val isConfigured: Boolean = false,
    val commerceTermsAccepted: Boolean = false,
    val commerceTermsVersion: String = "",
    val commerceTermsAcceptedAt: Long = 0L
) {
    fun getEntityBadgeLabel(): String {
        val cat = businessCategoryLabel.ifBlank { "Tienda" }.uppercase()
        return when (entityType) {
            ENTITY_FORMAL_BUSINESS -> {
                if (taxId.isNotBlank()) "$cat · RUC $taxId"
                else "$cat · NEGOCIO FORMAL"
            }
            ENTITY_WHOLESALER -> "$cat · MAYORISTA"
            else -> cat
        }
    }

    fun getReceiptSummaryLabel(): String {
        if (receiptTypes.isEmpty()) return "Comprobante a coordinar"
        return receiptTypes.mapNotNull { code ->
            when (code) {
                RECEIPT_BOLETA -> "Boleta"
                RECEIPT_FACTURA -> "Factura"
                RECEIPT_NOTA_VENTA -> tr(com.gomezmart.app.R.string.c_nota_de_venta)
                else -> null
            }
        }.ifEmpty { listOf("Comprobante a coordinar") }.joinToString(" · ")
    }

    fun getReturnPolicyShortLabel(): String {
        return when (returnPolicyType) {
            RETURN_EXCHANGE_7_DAYS -> tr(com.gomezmart.app.R.string.c_cambios_hasta_7_dias)
            RETURN_EXCHANGE_3_DAYS -> tr(com.gomezmart.app.R.string.c_cambios_hasta_3_dias)
            RETURN_WARRANTY_DEFECT -> tr(com.gomezmart.app.R.string.c_garantia_por_falla)
            RETURN_CUSTOM -> returnPolicyDetail.ifBlank { tr(com.gomezmart.app.R.string.c_politica_personalizada) }.take(34)
            else -> tr(com.gomezmart.app.R.string.c_cambios_hasta_7_dias)
        }
    }

    fun toFirestoreMap(): Map<String, Any> {
        return mapOf(
            "business_category" to businessCategory,
            "business_category_label" to businessCategoryLabel,
            "entity_type" to entityType,
            "tax_id" to taxId,
            "receipt_types" to receiptTypes,
            "availability_mode" to availabilityMode,
            "preparation_time_label" to preparationTimeLabel,
            "weekly_schedule" to weeklySchedule,
            "offers_delivery" to offersDelivery,
            "delivery_fee" to deliveryFee,
            "free_delivery_min_amount" to freeDeliveryMinAmount,
            "delivery_zone_label" to deliveryZoneLabel,
            "offers_store_pickup" to offersStorePickup,
            "pickup_note" to pickupNote,
            "offers_national_shipping" to offersNationalShipping,
            "national_shipping_note" to nationalShippingNote,
            "offers_global_shipping" to (offersNationalShipping && offersGlobalShipping),
            "is_online_only" to isOnlineOnly,
            "return_policy_type" to returnPolicyType,
            "return_policy_detail" to returnPolicyDetail,
            "warranty_summary" to warrantySummary,
            "featured_product_ids" to featuredProductIds.take(MAX_FEATURED_PRODUCTS),
            "show_out_of_stock" to showOutOfStock,
            "is_configured" to isConfigured,
            "commerce_terms_accepted" to commerceTermsAccepted,
            "commerce_terms_version" to commerceTermsVersion,
            "commerce_terms_accepted_at" to commerceTermsAcceptedAt
        )
    }

    companion object {
        const val CATEGORY_GROCERY = "BODEGA_MINIMARKET"
        const val CATEGORY_FASHION = "ROPA_CALZADO"
        const val CATEGORY_TECH = "TECNOLOGIA"
        const val CATEGORY_BEAUTY = "PERFUMERIA_BELLEZA"
        const val CATEGORY_HARDWARE = "FERRETERIA_HOGAR"
        const val CATEGORY_FOOD = "ALIMENTOS_BEBIDAS"
        const val CATEGORY_HEALTH = "SALUD_CUIDADO"
        const val CATEGORY_VARIETIES = "VARIEDADES"

        val CATEGORY_OPTIONS = listOf(
            CATEGORY_GROCERY to "Bodega / Minimarket",
            CATEGORY_BEAUTY to "Perfumería y Belleza",
            CATEGORY_FASHION to "Ropa y Calzado",
            CATEGORY_TECH to "Tecnología y Accesorios",
            CATEGORY_FOOD to "Alimentos y Bebidas",
            CATEGORY_HARDWARE to "Ferretería y Hogar",
            CATEGORY_HEALTH to "Salud y Cuidado Personal",
            CATEGORY_VARIETIES to "Tienda / Variedades"
        )

        const val ENTITY_INDEPENDENT = "INDEPENDENT"
        const val ENTITY_FORMAL_BUSINESS = "FORMAL_BUSINESS"
        const val ENTITY_WHOLESALER = "WHOLESALER"

        const val RECEIPT_NOTA_VENTA = "NOTA_VENTA"
        const val RECEIPT_BOLETA = "BOLETA"
        const val RECEIPT_FACTURA = "FACTURA"

        const val AVAILABILITY_AUTO_SCHEDULE = "AUTO_SCHEDULE"
        const val AVAILABILITY_OPEN_NOW = "OPEN_NOW"
        const val AVAILABILITY_ORDERS_ONLY = "ORDERS_ONLY"
        const val AVAILABILITY_PAUSED = "PAUSED"

        const val RETURN_EXCHANGE_7_DAYS = "EXCHANGE_7_DAYS"
        const val RETURN_EXCHANGE_3_DAYS = "EXCHANGE_3_DAYS"
        const val RETURN_WARRANTY_DEFECT = "WARRANTY_DEFECT_ONLY"
        const val RETURN_CUSTOM = "CUSTOM"

        const val CURRENT_COMMERCE_TERMS_VERSION = "1.0"
        const val MAX_FEATURED_PRODUCTS = 5
        const val SHOWCASE_PRODUCT_LIMIT = 5

        val DAY_KEYS = listOf("MON", "TUE", "WED", "THU", "FRI", "SAT", "SUN")

        fun defaultWeeklySchedule(): Map<String, String> = mapOf(
            "MON" to "08:00-20:00",
            "TUE" to "08:00-20:00",
            "WED" to "08:00-20:00",
            "THU" to "08:00-20:00",
            "FRI" to "08:00-20:00",
            "SAT" to "08:30-19:00",
            "SUN" to "CLOSED"
        )

        fun everyDaySchedule(): Map<String, String> = mapOf(
            "MON" to "08:00-21:00",
            "TUE" to "08:00-21:00",
            "WED" to "08:00-21:00",
            "THU" to "08:00-21:00",
            "FRI" to "08:00-21:00",
            "SAT" to "08:00-21:00",
            "SUN" to "09:00-18:00"
        )

        fun weekdayOfficeSchedule(): Map<String, String> = mapOf(
            "MON" to "09:00-18:00",
            "TUE" to "09:00-18:00",
            "WED" to "09:00-18:00",
            "THU" to "09:00-18:00",
            "FRI" to "09:00-18:00",
            "SAT" to "09:00-13:00",
            "SUN" to "CLOSED"
        )

        fun categoryLabelFor(code: String): String {
            return CATEGORY_OPTIONS.firstOrNull { it.first == code }?.second ?: "Tienda / Variedades"
        }

        @Suppress("UNCHECKED_CAST")
        fun fromFirestoreMap(map: Map<String, Any>?): ProductStoreConfig {
            if (map == null || map.isEmpty()) return ProductStoreConfig()

            val catCode = (map["business_category"] as? String).orEmpty()
            val catLabel = (map["business_category_label"] as? String).orEmpty()
                .ifBlank { if (catCode.isNotBlank()) categoryLabelFor(catCode) else "" }
            val rawReceipts = (map["receipt_types"] as? List<*>)?.mapNotNull { it as? String }?.filter { it.isNotBlank() }
            val rawSchedule = (map["weekly_schedule"] as? Map<*, *>)?.entries
                ?.mapNotNull { (k, v) ->
                    val key = k as? String
                    val value = v as? String
                    if (key != null && value != null) key to value else null
                }?.toMap()
            val rawFeatured = (map["featured_product_ids"] as? List<*>)
                ?.mapNotNull { it as? String }
                ?.filter { it.isNotBlank() }
                ?.distinct()
                ?.take(MAX_FEATURED_PRODUCTS)
                ?: emptyList()

            return ProductStoreConfig(
                businessCategory = catCode,
                businessCategoryLabel = catLabel,
                entityType = (map["entity_type"] as? String).orEmpty().ifBlank { ENTITY_INDEPENDENT },
                taxId = (map["tax_id"] as? String).orEmpty(),
                receiptTypes = rawReceipts ?: emptyList(),
                availabilityMode = (map["availability_mode"] as? String).orEmpty().ifBlank { AVAILABILITY_AUTO_SCHEDULE },
                preparationTimeLabel = (map["preparation_time_label"] as? String).orEmpty(),
                weeklySchedule = rawSchedule ?: emptyMap(),
                offersDelivery = (map["offers_delivery"] as? Boolean) ?: false,
                deliveryFee = (map["delivery_fee"] as? Number)?.toDouble()?.coerceAtLeast(0.0) ?: 0.0,
                freeDeliveryMinAmount = (map["free_delivery_min_amount"] as? Number)?.toDouble()?.coerceAtLeast(0.0) ?: 0.0,
                deliveryZoneLabel = (map["delivery_zone_label"] as? String).orEmpty(),
                offersStorePickup = (map["offers_store_pickup"] as? Boolean) ?: false,
                pickupNote = (map["pickup_note"] as? String).orEmpty(),
                offersNationalShipping = (map["offers_national_shipping"] as? Boolean) ?: false,
                nationalShippingNote = (map["national_shipping_note"] as? String).orEmpty(),
                offersGlobalShipping = (map["offers_global_shipping"] as? Boolean) ?: false,
                isOnlineOnly = (map["is_online_only"] as? Boolean) ?: false,
                returnPolicyType = (map["return_policy_type"] as? String).orEmpty(),
                returnPolicyDetail = (map["return_policy_detail"] as? String).orEmpty(),
                warrantySummary = (map["warranty_summary"] as? String).orEmpty(),
                featuredProductIds = rawFeatured,
                showOutOfStock = (map["show_out_of_stock"] as? Boolean) ?: true,
                isConfigured = (map["is_configured"] as? Boolean) ?: false,
                commerceTermsAccepted = (map["commerce_terms_accepted"] as? Boolean) ?: false,
                commerceTermsVersion = (map["commerce_terms_version"] as? String).orEmpty(),
                commerceTermsAcceptedAt = (map["commerce_terms_accepted_at"] as? Number)?.toLong() ?: 0L
            )
        }
    }
}

/**
 * Promoción, combo o anuncio comercial editable inline en la página de productos.
 */
data class StorePromoBanner(
    val id: String = java.util.UUID.randomUUID().toString(),
    val title: String = "",
    val subtitle: String = "",
    val badgeText: String = "OFERTA",
    val accentStyle: String = ACCENT_PURPLE,
    val linkedCategory: String = "",
    val linkedProductId: String = "",
    val expiresLabel: String = "",
    val isActive: Boolean = true
) {
    fun toFirestoreMap(): Map<String, Any> = mapOf(
        "id" to id,
        "title" to title,
        "subtitle" to subtitle,
        "badge_text" to badgeText,
        "accent_style" to accentStyle,
        "linked_category" to linkedCategory,
        "linked_product_id" to linkedProductId,
        "expires_label" to expiresLabel,
        "is_active" to isActive
    )

    companion object {
        const val ACCENT_PURPLE = "PURPLE"
        const val ACCENT_EMERALD = "EMERALD"
        const val ACCENT_AMBER = "AMBER"
        const val ACCENT_ROSE = "ROSE"

        fun fromFirestoreMap(map: Map<String, Any>): StorePromoBanner? {
            val title = (map["title"] as? String)?.trim().orEmpty()
            if (title.isBlank()) return null
            return StorePromoBanner(
                id = (map["id"] as? String)?.ifBlank { null } ?: java.util.UUID.randomUUID().toString(),
                title = title,
                subtitle = (map["subtitle"] as? String).orEmpty(),
                badgeText = (map["badge_text"] as? String).orEmpty().ifBlank { "OFERTA" },
                accentStyle = (map["accent_style"] as? String).orEmpty().ifBlank { ACCENT_PURPLE },
                linkedCategory = (map["linked_category"] as? String).orEmpty(),
                linkedProductId = (map["linked_product_id"] as? String).orEmpty(),
                expiresLabel = (map["expires_label"] as? String).orEmpty(),
                isActive = (map["is_active"] as? Boolean) ?: true
            )
        }
    }
}
