package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "expenses",
    indices = [
        Index("fecha"),
        Index("categoria")
    ]
)
data class ExpenseEntity(
    @PrimaryKey val id: String = java.util.UUID.randomUUID().toString(),
    val concepto: String = "",
    val monto: Double = 0.0,
    val categoria: String = "",
    var fecha: Long = System.currentTimeMillis(),
    val esFijo: Boolean = false,
    var isSynced: Boolean = false,
    var isDeleted: Boolean = false,
    var fechaProgramada: Long = 0L,
    var isPaid: Boolean = true,
    var isPersonal: Boolean = false,
    var accountId: String = "",
    var accountName: String = "",
    var iconKey: String = "",
    var colorHex: String = "",
    var receiptPhotoPath: String = "",
    var businessSystem: String = "PRODUCTS",
    var recurrenceRule: String = "NONE"
)
