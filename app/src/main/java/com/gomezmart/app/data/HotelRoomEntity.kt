package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "hotel_rooms", indices = [
    androidx.room.Index("floor"),
    androidx.room.Index("status"),
    androidx.room.Index("isDeleted")
])
data class HotelRoomEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val number: String = "",
    val floor: Int = 1, // Nuevo campo para separar por pisos
    val type: String = "SIMPLE", // Nombre del tipo/plan (se mantiene por compatibilidad; la fuente es roomTypeId)
    var status: String = "FREE", // FREE, OCCUPIED, DIRTY, MAINTENANCE, RESERVED
    /** Precio efectivo por noche: el del tipo, o el propio si [hasCustomRate]. */
    val baseRate: Double = 0.0,
    val description: String? = null, // Descripción Global / General
    val specificDescription: String? = null, // Descripción propia/específica
    val photoUrl: String? = null,
    val photoPath: String? = null,
    var lastCleaned: Long = System.currentTimeMillis(),
    var isSynced: Boolean = false,
    var isDeleted: Boolean = false,
    /** Tipo de habitación (plan) al que pertenece; ver [HotelRoomTypeEntity]. */
    val roomTypeId: String? = null,
    /** true = esta habitación tiene un precio distinto al de su tipo. */
    val hasCustomRate: Boolean = false,
    /** Características marcadas (etiquetas separadas por "|"), ver `HotelRoomAmenities`. */
    val amenities: String = "",
    /** Fotos 2 y 3: rutas locales y URLs alineadas por posición (JSON). */
    val extraPhotoPaths: String = "",
    val extraPhotoUrls: String = "",
    var updatedAt: Long = 0L
)
