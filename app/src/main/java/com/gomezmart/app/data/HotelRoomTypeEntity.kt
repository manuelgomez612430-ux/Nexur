package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * Tipo de habitación o "plan" del hospedaje (Simple, Matrimonial, Suite…), con su precio base.
 * Las habitaciones lo referencian con `HotelRoomEntity.roomTypeId`; si una habitación tiene precio
 * propio, lo marca con `hasCustomRate`. En la nube se guarda dentro de `settings/HOTEL`
 * (campo `hotel_room_types`), que solo el dueño puede escribir.
 */
@Entity(tableName = "hotel_room_types", indices = [Index("isDeleted")])
data class HotelRoomTypeEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val baseRate: Double = 0.0,
    val updatedAt: Long = System.currentTimeMillis(),
    var isSynced: Boolean = false,
    var isDeleted: Boolean = false
)
