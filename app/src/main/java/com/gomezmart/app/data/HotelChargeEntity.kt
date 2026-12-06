package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "hotel_charges")
data class HotelChargeEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val bookingId: String = "",
    val concept: String = "",
    val amount: Double = 0.0,
    val timestamp: Long = System.currentTimeMillis(),
    val productId: String = "",
    val quantity: Int = 1,
    val unitPrice: Double = 0.0,
    val photoPath: String = "",
    val photoUrl: String = "",
    var updatedAt: Long = 0L,
    var isSynced: Boolean = false,
    var isDeleted: Boolean = false
)
