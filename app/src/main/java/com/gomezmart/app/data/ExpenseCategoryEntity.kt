package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(
    tableName = "expense_categories",
    indices = [
        Index("businessSystem"),
        Index("isPersonal")
    ]
)
data class ExpenseCategoryEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val name: String = "",
    val iconKey: String = "other",
    val colorHex: String = "#64748B",
    val isPersonal: Boolean = false,
    val businessSystem: String = "ALL", // PRODUCTS, LOANS, HOTEL, ALL
    val monthlyBudget: Double = 0.0,
    val sortOrder: Int = 0,
    val isCustom: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis(),
    var isSynced: Boolean = false,
    var isDeleted: Boolean = false
)
