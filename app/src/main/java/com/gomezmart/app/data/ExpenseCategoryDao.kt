package com.gomezmart.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface ExpenseCategoryDao {

    @Query("SELECT * FROM expense_categories WHERE isDeleted = 0 ORDER BY sortOrder ASC, name ASC")
    suspend fun getAllActive(): List<ExpenseCategoryEntity>

    @Query("SELECT * FROM expense_categories WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ExpenseCategoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(category: ExpenseCategoryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(categories: List<ExpenseCategoryEntity>)

    @Update
    suspend fun update(category: ExpenseCategoryEntity)

    @Query("SELECT * FROM expense_categories WHERE isSynced = 0 AND isDeleted = 0")
    suspend fun getUnsynced(): List<ExpenseCategoryEntity>

    @Query("UPDATE expense_categories SET isSynced = 1 WHERE id = :id")
    suspend fun markSynced(id: String)

    @Query("DELETE FROM expense_categories WHERE id = :id")
    suspend fun deleteById(id: String)
}
