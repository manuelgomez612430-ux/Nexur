package com.gomezmart.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface HotelToolDao {
    @Query("SELECT * FROM hotel_tools WHERE isDeleted = 0 ORDER BY registrationDate DESC")
    fun getAllTools(): Flow<List<HotelToolEntity>>

    @Query("SELECT * FROM hotel_tools WHERE isDeleted = 0 AND status = 'ACTIVE'")
    suspend fun getAllActiveToolsOnce(): List<HotelToolEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertToolRaw(tool: HotelToolEntity)

    @Update
    suspend fun updateToolRaw(tool: HotelToolEntity)

    suspend fun insertTool(tool: HotelToolEntity) {
        val toSave = if (tool.isSynced) tool else tool.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(tool.updatedAt)
        )
        insertToolRaw(toSave)
    }

    suspend fun updateTool(tool: HotelToolEntity) {
        val toSave = if (tool.isSynced) tool else tool.copy(
            updatedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.nextLocalUpdatedAt(tool.updatedAt)
        )
        updateToolRaw(toSave)
    }

    @Query("SELECT * FROM hotel_tools WHERE code = :code AND isDeleted = 0 LIMIT 1")
    suspend fun getToolByCode(code: String): HotelToolEntity?

    @Query("DELETE FROM hotel_tools WHERE id = :id")
    suspend fun deleteToolHard(id: String)

    // --- SYNC HELPERS ---
    @Query("SELECT * FROM hotel_tools WHERE isSynced = 0")
    suspend fun getUnsyncedTools(): List<HotelToolEntity>

    @Query("SELECT * FROM hotel_tools WHERE isDeleted = 1")
    suspend fun getDeletedTools(): List<HotelToolEntity>

    @Query("UPDATE hotel_tools SET isSynced = 1 WHERE id = :id")
    suspend fun markToolSynced(id: String)

    @Query("UPDATE hotel_tools SET isSynced = 1 WHERE id = :id AND updatedAt = :sentUpdatedAt")
    suspend fun markToolSyncedIfUnchanged(id: String, sentUpdatedAt: Long): Int

    @Query("SELECT * FROM hotel_tools WHERE id = :id LIMIT 1")
    suspend fun getToolById(id: String): HotelToolEntity?
}
