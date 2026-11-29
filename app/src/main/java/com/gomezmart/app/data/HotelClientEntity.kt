package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(tableName = "hotel_clients")
data class HotelClientEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val doc: String = "",
    val nationality: String = "NATIONAL", // NATIONAL o FOREIGNER
    val phone: String = "",
    val origin: String = "",
    val notes: String = "",
    val clientTag: String = "NORMAL", // NORMAL, VIP, ALERT
    val totalVisits: Int = 0,
    val lastVisitTimestamp: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    var updatedAt: Long = System.currentTimeMillis(),
    var isSynced: Boolean = false,
    var isDeleted: Boolean = false
)
