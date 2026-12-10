package com.gomezmart.app.data

data class StoreModel(
    val id: String = "",
    val name: String = "Tienda GoMezMart",
    val category: String = "Tienda",
    val address: String = "Dirección no disponible",
    val phone: String = "",
    val logoUrl: String? = null,
    val coverUrl: String? = null,
    val description: String = "",
    val ownerName: String = "",
    val creationDate: Long = 0L,
    val businessType: String = "PRODUCTS",
    val latitude: Double = 0.0,
    val longitude: Double = 0.0,
    val city: String = "",
    val region: String = "",
    val postalCode: String = "",
    val country: String = "",
    val countryCode: String = "",
    val currencyCode: String = "PEN",
    val extraSections: List<StoreSection> = emptyList(),
    val theme: StoreTheme = StoreTheme(),
    val paymentMethods: List<PaymentMethod> = emptyList(),
    val averageRating: Double = 0.0,
    val reviewCount: Int = 0,
    val followersCount: Int = 0,
    val isVerified: Boolean = false,
    val ownerPlanTier: String = "FREE",
    val ownerPlanExpiresAt: Long = 0L,
    val verificationStatus: String = "NONE",
    val logoFrameId: String = "",
    /** > 0 mientras la ✓ se mantiene por el periodo de gracia tras vencer el plan del titular. */
    val verificationGraceUntil: Long = 0L
)

data class PaymentMethod(
    val type: String = "BANK", // "YAPE", "PLIN", "BANK"
    val title: String = "",    // Ej: "BCP Ahorros"
    val accountInfo: String = "" // El número de cuenta
)

data class StoreTheme(
    val primaryColor: String = "#7C3AED", // GoMezMart Purple
    val textColor: String = "#0F172A",    // Slate 900
    val backgroundColor: String = "#FFFFFF",
    val fontStyle: String = "MODERN",     // MODERN, CLASSIC, BOLD
    val decorations: String = "CIRCLES"   // NONE, CIRCLES, LINES, MIXED
)

data class StoreSection(
    val id: String = "",
    val title: String = "",
    val description: String = "",
    val titleStyled: String = "",
    val descriptionStyled: String = "",
    val imageUrls: List<String> = emptyList(), // Soporte para múltiples fotos
    val imageLocalPaths: List<String> = emptyList(),
    val aspectRatio: String = "16:9" // "1:1", "16:9", "FREE"
)
