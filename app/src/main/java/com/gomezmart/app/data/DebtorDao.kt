package com.gomezmart.app.data

import androidx.room.*

@Dao
interface DebtorDao {
    @Query("SELECT * FROM debtors WHERE isDeleted = 0 ORDER BY deudaTotal DESC")
    suspend fun getAllDebtors(): List<DebtorEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDebtor(debtor: DebtorEntity)

    @Update
    suspend fun updateDebtor(debtor: DebtorEntity)

    @Delete
    suspend fun deleteDebtor(debtor: DebtorEntity)

    @Query("SELECT * FROM debts WHERE debtorId = :debtorId AND isDeleted = 0 ORDER BY fecha DESC")
    suspend fun getDebtsForDebtor(debtorId: String): List<DebtDetailEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDebtDetail(debt: DebtDetailEntity)

    /** Historial completo (fiados > 0, abonos < 0) para el control de deudas. */
    @Query("SELECT * FROM debts WHERE isDeleted = 0 ORDER BY fecha ASC")
    suspend fun getAllDebtDetails(): List<DebtDetailEntity>

    @Transaction
    suspend fun addDebtToDebtor(debtorId: String, monto: Double, concepto: String) {
        // Esta función es especial: agrega la deuda y actualiza el total automáticamente
        val detail = DebtDetailEntity(debtorId = debtorId, concepto = concepto, monto = monto)
        insertDebtDetail(detail)
    }

    @Query("SELECT * FROM debtors WHERE isSynced = 0 AND isDeleted = 0")
    suspend fun getAllUnsyncedDebtors(): List<DebtorEntity>

    @Query("SELECT * FROM debts WHERE isSynced = 0 AND isDeleted = 0")
    suspend fun getAllUnsyncedDebtDetails(): List<DebtDetailEntity>

    @Query("SELECT * FROM debtors WHERE isSynced = 0 AND isDeleted = 1")
    suspend fun getDeletedDebtors(): List<DebtorEntity>

    @Query("SELECT * FROM debts WHERE isSynced = 0 AND isDeleted = 1")
    suspend fun getDeletedDebtDetails(): List<DebtDetailEntity>

    @Update
    suspend fun updateDebtDetail(debt: DebtDetailEntity)

    @Delete
    suspend fun deleteDebtDetail(debt: DebtDetailEntity)

    @Query("SELECT * FROM debtors WHERE isDeleted = 0 AND fechaCobro > 0 AND fechaCobro <= :timeLimit")
    suspend fun getPendingCollections(timeLimit: Long): List<DebtorEntity>

    @Query("SELECT COUNT(*) FROM debtors WHERE isSynced = 0")
    fun getUnsyncedDebtorsCount(): androidx.lifecycle.LiveData<Int>

    @Query("SELECT COUNT(*) FROM debts WHERE isSynced = 0")
    fun getUnsyncedDebtDetailsCount(): androidx.lifecycle.LiveData<Int>

    @Query("UPDATE debtors SET isSynced = 1 WHERE id = :id")
    suspend fun markDebtorSynced(id: String)

    @Query("UPDATE debts SET isSynced = 1 WHERE id = :id")
    suspend fun markDebtDetailSynced(id: String)

    @Query("SELECT * FROM debtors WHERE id = :id LIMIT 1")
    suspend fun getDebtorById(id: String): DebtorEntity?

    @Query("SELECT * FROM debts WHERE id = :id LIMIT 1")
    suspend fun getDebtDetailById(id: String): DebtDetailEntity?

    @Query("DELETE FROM debtors WHERE id = :id")
    suspend fun deleteDebtorById(id: String)

    @Query("DELETE FROM debts WHERE id = :id")
    suspend fun deleteDebtDetailById(id: String)
}
