package com.gomezmart.app.data

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface SaleDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(sale: SaleEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAll(sales: List<SaleEntity>)

    @Update
    fun update(sale: SaleEntity)

    @Delete
    fun delete(sale: SaleEntity)

    @Query("SELECT * FROM sales WHERE id = :id LIMIT 1")
    fun getSaleById(id: String): SaleEntity?

    @Query("SELECT * FROM sales WHERE isDeleted = 0 ORDER BY timestamp DESC")
    fun getAllSalesFlow(): Flow<List<SaleEntity>>

    @get:Query("SELECT * FROM sales WHERE isDeleted = 0 ORDER BY timestamp DESC")
    val allSales: List<SaleEntity>

    @get:Query("SELECT * FROM sales WHERE isSynced = 0 AND isDeleted = 0")
    val allUnsyncedSales: List<SaleEntity>

    @get:Query("SELECT * FROM sales WHERE isSynced = 0 AND isDeleted = 1")
    val deletedSales: List<SaleEntity>

    @Query("SELECT COALESCE(SUM(total), 0.0) FROM sales WHERE isDeleted = 0")
    fun getTotalSalesAmount(): Double

    @Query("SELECT COALESCE(SUM(total), 0.0) FROM sales WHERE timestamp >= :startTime AND isDeleted = 0")
    fun getSalesAmountFrom(startTime: Long): Double

    @Query("SELECT COALESCE(SUM(total - (costoUnitario * cantidad)), 0.0) FROM sales WHERE timestamp >= :startTime AND isDeleted = 0")
    fun getProfitFrom(startTime: Long): Double

    @Query("SELECT COALESCE(SUM(total), 0.0) FROM sales WHERE timestamp >= :startTime AND timestamp <= :endTime AND isDeleted = 0")
    fun getSalesAmountInRange(startTime: Long, endTime: Long): Double

    @Query("SELECT COALESCE(SUM(total - (costoUnitario * cantidad)), 0.0) FROM sales WHERE timestamp >= :startTime AND timestamp <= :endTime AND isDeleted = 0")
    fun getProfitInRange(startTime: Long, endTime: Long): Double

    @Query("SELECT * FROM sales WHERE timestamp >= :startTime AND timestamp <= :endTime AND isDeleted = 0 ORDER BY timestamp DESC")
    fun getSalesInRange(startTime: Long, endTime: Long): List<SaleEntity>

    @Query("UPDATE sales SET isDeleted = 1, isSynced = 0 WHERE isDeleted = 0")
    fun deleteAllSales()

    @Query("UPDATE sales SET isSynced = 1 WHERE id = :id")
    fun markSynced(id: String)

    @Query("SELECT id FROM sales WHERE id IN (:ids)")
    fun getExistingIds(ids: List<String>): List<String>

    @Query("DELETE FROM sales")
    fun clearAllSales()

    @Query("DELETE FROM sales WHERE id = :id")
    fun deleteById(id: String)
}
