package com.gomezmart.app.data

import androidx.lifecycle.LiveData
import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface ProductDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insert(product: ProductEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun insertAll(products: List<ProductEntity>)

    @Update
    fun update(product: ProductEntity)

    @Delete
    fun delete(product: ProductEntity)

    @Query("DELETE FROM products WHERE id = :id")
    fun deleteById(id: String)

    @get:Query("SELECT * FROM products WHERE isDeleted = 0 ORDER BY nombre ASC")
    val allProducts: List<ProductEntity>

    @get:Query("SELECT DISTINCT categoria FROM products WHERE isDeleted = 0 ORDER BY categoria ASC")
    val uniqueCategories: List<String>

    @Query("SELECT categoria FROM products WHERE isDeleted = 0 AND TRIM(categoria) != '' GROUP BY categoria ORDER BY MAX(timestamp) DESC LIMIT :limit")
    fun getRecentCategories(limit: Int): List<String>

    @get:Query("SELECT * FROM products WHERE isSynced = 0 AND isDeleted = 0")
    val allUnsyncedProducts: List<ProductEntity>

    @get:Query("SELECT * FROM products WHERE isSynced = 0 AND isDeleted = 1")
    val deletedProducts: List<ProductEntity>

    // Lectura Reactiva con Flow (Anti-ANR / Subscripción continua)
    @Query("SELECT id, codigo, nombre, categoria, stock, precioVenta, photoUrl, photoPath FROM products WHERE isDeleted = 0 ORDER BY nombre ASC")
    fun getAllProductsSummaryFlow(): Flow<List<ProductSummaryDTO>>

    @Query("SELECT id, codigo, nombre, categoria, stock, precioVenta, photoUrl, photoPath FROM products WHERE (nombre LIKE :searchQuery OR categoria LIKE :searchQuery OR codigo LIKE :searchQuery) AND isDeleted = 0 ORDER BY nombre ASC")
    fun searchProductsSummary(searchQuery: String): List<ProductSummaryDTO>

    @Query("SELECT * FROM products WHERE (nombre LIKE :searchQuery OR categoria LIKE :searchQuery OR codigo LIKE :searchQuery) AND isDeleted = 0 ORDER BY nombre ASC")
    fun searchProducts(searchQuery: String): List<ProductEntity>

    @Query("SELECT * FROM products WHERE categoria = :categoria AND isDeleted = 0 ORDER BY nombre ASC")
    fun getProductsByCategory(categoria: String): List<ProductEntity>

    @Query("SELECT * FROM products WHERE (nombre LIKE :search OR categoria LIKE :search OR codigo LIKE :search) AND (:cat = 'Todos' OR categoria LIKE :cat) AND isDeleted = 0 ORDER BY nombre ASC")
    fun getFilteredAndSorted(search: String, cat: String): List<ProductEntity>

    @Query("SELECT * FROM products WHERE id = :id LIMIT 1")
    fun getProductById(id: String): ProductEntity?

    /**
     * Suma [delta] al stock en la propia base (negativo = descontar), sin pisar el resto del producto
     * con una copia vieja. Nunca baja de 0. Devuelve las filas afectadas.
     */
    @Query("UPDATE products SET stock = MAX(0, stock + :delta), isSynced = 0 WHERE id = :id")
    fun adjustStock(id: String, delta: Int): Int

    @Query("SELECT * FROM products WHERE stock <= 0 AND isDeleted = 0 ORDER BY nombre ASC")
    fun getAgotados(): List<ProductEntity>

    @Query("SELECT * FROM products WHERE stock > 0 AND stock <= 5 AND isDeleted = 0 ORDER BY nombre ASC")
    fun getPocoStock(): List<ProductEntity>

    @Query("SELECT * FROM products WHERE nombre = :nombre AND isDeleted = 0 LIMIT 1")
    fun getProductByName(nombre: String): ProductEntity?

    @Query("SELECT * FROM products WHERE codigo = :codigo AND isDeleted = 0 LIMIT 1")
    fun getProductByCode(codigo: String): ProductEntity?

    @Query("SELECT COUNT(*) FROM products WHERE isSynced = 0")
    fun getUnsyncedCount(): LiveData<Int>

    @Query("SELECT COUNT(*) FROM products WHERE isSynced = 0")
    fun getUnsyncedCountFlow(): Flow<Int>

    @Query("UPDATE products SET isSynced = 1 WHERE id = :id")
    fun markSynced(id: String)

    @Query("DELETE FROM products")
    fun clearAllProducts()
}
