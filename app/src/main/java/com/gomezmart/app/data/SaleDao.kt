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

    /** Ventas de un producto, la más reciente primero (ficha rápida del Inventario). */
    @Query("SELECT * FROM sales WHERE productId = :productId AND isDeleted = 0 AND timestamp >= :fromTime ORDER BY timestamp DESC LIMIT :limit")
    fun getSalesForProduct(productId: String, fromTime: Long, limit: Int): List<SaleEntity>

    /** Última venta de cada producto (para "Sin ventas N días" en el Inventario). */
    @Query("SELECT productId, MAX(timestamp) AS lastSale FROM sales WHERE isDeleted = 0 AND productId != '' GROUP BY productId")
    fun getLastSalePerProduct(): List<ProductLastSale>

    /** Productos más vendidos desde [fromTime] ordenados por unidades vendidas (POS). */
    @Query("SELECT productId, SUM(cantidad) AS totalUnits FROM sales WHERE isDeleted = 0 AND timestamp >= :fromTime AND productId != '' GROUP BY productId ORDER BY totalUnits DESC LIMIT :limit")
    fun getTopSellingProductIds(fromTime: Long, limit: Int): List<ProductSalesRank>

    /** Ventas recientes sin registro en inventario (productId vacío) para historial de sugerencias en POS. */
    @Query("SELECT nombreProducto, precioVenta, timestamp FROM sales WHERE isDeleted = 0 AND productId = '' AND nombreProducto != '' ORDER BY timestamp DESC LIMIT :limit")
    fun getRecentUnregisteredSales(limit: Int): List<UnregisteredSaleRow>
}

data class ProductLastSale(val productId: String, val lastSale: Long)

data class ProductSalesRank(val productId: String, val totalUnits: Int)

data class UnregisteredSaleRow(val nombreProducto: String, val precioVenta: Double, val timestamp: Long)
