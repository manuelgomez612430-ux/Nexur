package com.gomezmart.app.data

import androidx.room.*

@Dao
interface BusinessDebtDao {
    @Query("SELECT * FROM business_debts WHERE isDeleted = 0 AND isPaid = 0 ORDER BY fechaVencimiento ASC")
    suspend fun getPendingDebts(): List<BusinessDebtEntity>

    @Query("SELECT * FROM business_debts WHERE isDeleted = 0 AND isPaid = 1 ORDER BY timestamp DESC")
    suspend fun getPaidDebts(): List<BusinessDebtEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(debt: BusinessDebtEntity)

    @Update
    suspend fun update(debt: BusinessDebtEntity)

    @Query("SELECT * FROM business_debts WHERE isSynced = 0")
    suspend fun getUnsynced(): List<BusinessDebtEntity>

    @Query("SELECT * FROM business_debts WHERE isDeleted = 0 AND isPaid = 0 AND ((fechaVencimiento > 0 AND fechaVencimiento <= :timeLimit) OR (proximoPago > 0 AND proximoPago <= :timeLimit))")
    suspend fun getUpcomingPayments(timeLimit: Long): List<BusinessDebtEntity>

    @Query("SELECT SUM(montoTotal - montoPagado) FROM business_debts WHERE isDeleted = 0 AND isPaid = 0")
    suspend fun getTotalOwed(): Double?

    @Query("UPDATE business_debts SET isSynced = 1 WHERE id = :id")
    suspend fun markSynced(id: String)

    @Query("SELECT * FROM business_debts WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): BusinessDebtEntity?

    @Query("SELECT * FROM business_debts WHERE isDeleted = 1")
    suspend fun getDeletedDebts(): List<BusinessDebtEntity>

    @Delete
    suspend fun delete(debt: BusinessDebtEntity)

    @Query("DELETE FROM business_debts WHERE id = :id")
    suspend fun deleteById(id: String)
}
