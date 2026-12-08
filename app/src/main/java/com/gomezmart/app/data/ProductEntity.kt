package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.Ignore
import androidx.room.Index
import androidx.room.PrimaryKey
import com.google.firebase.firestore.IgnoreExtraProperties
import com.gomezmart.app.util.ProductMarketplacePolicy
import java.util.UUID

@IgnoreExtraProperties
@Entity(
    tableName = "products",
    indices = [
        Index(value = ["isDeleted", "nombre"]),
        Index(value = ["isDeleted", "categoria", "nombre"]),
        Index(value = ["isDeleted", "codigo"]),
        Index(value = ["isSynced", "isDeleted"])
    ]
)
data class ProductEntity(
    @PrimaryKey
    var id: String = UUID.randomUUID().toString(),
    var codigo: String = "",
    var nombre: String = "",
    var categoria: String = "General",
    var stock: Int = 0,
    var precioCosto: Double = 0.0,
    var precioVenta: Double = 0.0,
    var timestamp: Long = System.currentTimeMillis(),
    var expirationDate: Long = 0L, // 0 si no tiene vencimiento
    var photoPath: String? = null,    // Ruta de la imagen portada en el cel
    var photoUrl: String? = null,     // URL pública portada en Supabase/Firebase
    var extraPhotoPaths: String = "", // JSON de rutas locales adicionales (hasta 2 extras)
    var extraPhotoUrls: String = "",  // JSON de URLs públicas adicionales (hasta 2 extras)
    var cardAspectRatio: String = ProductMarketplacePolicy.CardFormat.SQUARE_1_1.code,
    var publishToMarketplace: Boolean = true,
    var marketplaceEligible: Boolean = false,
    var aiEnhanced: Boolean = false,
    var location: String = "",       // Pasillo / Estante
    var descripcion: String = "",    // Descripción opcional
    var productType: String = "",       // "" = General; CLOTHING, SHOES, ELECTRONICS (ver ProductTypeCatalog)
    var productAttributes: String = "", // JSON { clave: valor } con talla, color, marca, garantía…
    var isSynced: Boolean = false,
    var isDeleted: Boolean = false
) {
    @Ignore
    constructor(
        codigo: String?,
        nombre: String,
        categoria: String,
        stock: Int,
        precioCosto: Double,
        precioVenta: Double
    ) : this(
        id = UUID.randomUUID().toString(),
        codigo = codigo ?: "",
        nombre = nombre,
        categoria = categoria,
        stock = stock,
        precioCosto = precioCosto,
        precioVenta = precioVenta,
        timestamp = System.currentTimeMillis(),
        expirationDate = 0L,
        photoPath = null,
        photoUrl = null,
        extraPhotoPaths = "",
        extraPhotoUrls = "",
        cardAspectRatio = ProductMarketplacePolicy.CardFormat.SQUARE_1_1.code,
        publishToMarketplace = true,
        marketplaceEligible = false,
        aiEnhanced = false,
        location = "",
        descripcion = "",
        isSynced = false,
        isDeleted = false
    )

    fun allLocalPhotoPaths(): List<String> =
        ProductMarketplacePolicy.collectAllPhotoPaths(photoPath, extraPhotoPaths)

    fun allRemotePhotoUrls(): List<String> =
        ProductMarketplacePolicy.collectAllPhotoUrls(photoUrl, extraPhotoUrls)
}

// Proyección ligera DTO para RecyclerViews y Spinners (Reduce consumo de memoria RAM)
data class ProductSummaryDTO(
    val id: String,
    val codigo: String?,
    val nombre: String,
    val categoria: String,
    val stock: Int,
    val precioVenta: Double,
    val photoUrl: String?,
    val photoPath: String?
)
