package com.gomezmart.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DirectoryUserDao {

    @Query(
        "SELECT * FROM directory_users " +
        "WHERE isBanned = 0 AND accountStatus = 'ACTIVE' AND uid != :excludeUid " +
        "ORDER BY nameNormalized ASC"
    )
    fun observeAllUsers(excludeUid: String): Flow<List<DirectoryUserEntity>>

    @Query("SELECT * FROM directory_users WHERE uid = :uid LIMIT 1")
    suspend fun getByUid(uid: String): DirectoryUserEntity?

    @Query("SELECT * FROM directory_users WHERE isBanned = 0 AND accountStatus = 'ACTIVE' AND uid != :excludeUid")
    suspend fun getAllUsersOnce(excludeUid: String): List<DirectoryUserEntity>

    @Query("SELECT uid FROM directory_users")
    suspend fun getAllUids(): List<String>

    @Query("SELECT COALESCE(MAX(updatedAt), 0) FROM directory_users")
    suspend fun getLatestUpdatedAt(): Long

    @Query("SELECT COUNT(*) FROM directory_users WHERE isBanned = 0 AND accountStatus = 'ACTIVE' AND uid != :excludeUid")
    suspend fun getCount(excludeUid: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(user: DirectoryUserEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(users: List<DirectoryUserEntity>)

    @Query("DELETE FROM directory_users WHERE uid = :uid")
    suspend fun deleteByUid(uid: String)

    @Query("DELETE FROM directory_users WHERE uid NOT IN (:activeUids)")
    suspend fun deleteUidsNotIn(activeUids: List<String>)

    @Query(
        "UPDATE directory_users SET planTier = :planTier, planExpiresAt = :planExpiresAt, " +
        "verificationStatus = :verificationStatus, isVerified = :isVerified, updatedAt = :now " +
        "WHERE uid = :uid"
    )
    suspend fun updatePlanAndVerification(
        uid: String,
        planTier: String,
        planExpiresAt: Long,
        verificationStatus: String,
        isVerified: Boolean,
        now: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM directory_users")
    suspend fun clearAll()
}
