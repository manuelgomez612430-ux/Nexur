package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Caché local en Room del directorio global de usuarios (`user_directory` + `users`).
 * Permite abrir SearchUsersActivity en 0ms y mantener conteo real exacto por UID sin
 * fusiones destructivas por coincidencia de nombres.
 */
@Entity(
    tableName = "directory_users",
    indices = [
        Index(value = ["nameNormalized"]),
        Index(value = ["username"]),
        Index(value = ["updatedAt"])
    ]
)
data class DirectoryUserEntity(
    @PrimaryKey
    val uid: String,
    val displayName: String,
    val nameNormalized: String,
    val username: String = "",
    val photoUrl: String = "",
    val accountRole: String = "BUYER", // BUYER, COLLABORATOR, BUSINESS_OWNER
    val businessTitle: String = "Comprador",
    val businessLogoUrl: String = "",
    val primaryBusinessType: String = "", // PRODUCTS, HOTEL, LOANS, ""
    val primaryBusinessName: String = "",
    val primaryBusinessOnline: Boolean = false,
    val primaryBusinessOwnerUid: String = "",
    val publishedStoresCount: Int = 0,
    val isBusiness: Boolean = false,
    val email: String = "",
    val phone: String = "",
    val allowDirectorySearch: Boolean = true,
    val shareContactWithFriends: Boolean = false,
    val messagePrivacy: String = "EVERYONE_WITH_REQUEST",
    val isBanned: Boolean = false,
    val accountStatus: String = "ACTIVE", // ACTIVE, DELETED, MERGED, SUSPENDED
    val mergedIntoUid: String = "",
    val isVerified: Boolean = false,
    val planTier: String = "FREE", // FREE, PRO_15, VIP_30
    val planExpiresAt: Long = 0L,
    val verificationStatus: String = "NONE", // NONE, PENDING, APPROVED, REJECTED, REVOKED
    val lastActiveAt: Long = 0L,
    val updatedAt: Long = System.currentTimeMillis()
)
