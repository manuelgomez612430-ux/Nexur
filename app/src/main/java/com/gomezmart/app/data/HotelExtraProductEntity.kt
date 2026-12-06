package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * Producto o servicio adicional del sistema hotelero (gaseosas, agua, cepillos, snacks,
 * cama adicional, etc.) que puede venderse y cargarse a la cuenta de una habitación o huésped.
 */
@Entity(tableName = "hotel_extra_products")
data class HotelExtraProductEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val description: String = "",
    val price: Double = 0.0,
    val stock: Int = 0,
    val trackStock: Boolean = true,
    val barcode: String = "",
    val photoPath: String = "",
    val photoUrl: String = "",
    val updatedAt: Long = System.currentTimeMillis(),
    var isSynced: Boolean = false,
    var isDeleted: Boolean = false
)
