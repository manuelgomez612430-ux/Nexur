package com.gomezmart.app.data

import com.google.firebase.firestore.IgnoreExtraProperties
import com.gomezmart.app.util.ProductMarketplacePolicy

@IgnoreExtraProperties
data class MarketplaceProduct(
    val id: String = "",
    val name: String = "",
    val category: String = "",
    val price: Double = 0.0,
    val description: String = "",
    val photoUrl: String? = null,
    val storeId: String = "",
    val storeName: String = "",
    val storeAddress: String = "",
    val storeLogoUrl: String? = null,
    val storeType: String = "PRODUCTS",
    val averageRating: Double = 0.0,
    val reviewCount: Int = 0,
    val isStoreVerified: Boolean = false,
    val storePlanTier: String = "FREE",
    val storePlanExpiresAt: Long = 0L,
    val stock: Int = -1,
    val photoUrls: List<String> = emptyList(),
    val cardAspectRatio: String = ProductMarketplacePolicy.CardFormat.SQUARE_1_1.code,
    val publishToMarketplace: Boolean = true,
    val marketplaceEligible: Boolean = true,
    val aiEnhanced: Boolean = false,
    /** Hospedajes: el ítem es un tipo de habitación (plan), no una habitación concreta. */
    val roomTypeId: String = "",
    /** El precio es "desde" (alguna habitación del tipo cuesta más). */
    val priceFrom: Boolean = false,
    /** Hospedajes: hay alguna habitación libre de este tipo ("Disponible") o no ("Lleno"). */
    val isAvailable: Boolean = true,
    /** Hospedajes: el hospedaje tiene alguna habitación libre (aunque no esté publicada con fotos). */
    val hotelAvailable: Boolean = true,
    /** Moneda en que se publicó el precio (ej. "PEN"). Vacío = la del negocio / la del usuario. */
    val currencyCode: String = ""
) {
    fun resolvedPhotoUrls(): List<String> {
        return ProductMarketplacePolicy.collectAllPhotoUrls(
            primaryUrl = photoUrl,
            extraUrlsRaw = null,
            firestorePhotoUrls = photoUrls
        )
    }

    fun resolvedCardFormat(): ProductMarketplacePolicy.CardFormat {
        return ProductMarketplacePolicy.CardFormat.fromCode(cardAspectRatio)
    }
}
