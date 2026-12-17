package com.gomezmart.app

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.data.*
import com.gomezmart.app.network.SupabaseManager
import com.gomezmart.app.sync.BusinessRealtimeSyncEngine
import com.gomezmart.app.sync.PendingSettingsSyncStore
import com.gomezmart.app.sync.SyncCompatibilityPolicy
import com.gomezmart.app.util.BillingManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class SyncWorker(appContext: Context, workerParams: WorkerParameters) :
    CoroutineWorker(appContext, workerParams) {

    companion object {
        val isRunning = AtomicBoolean(false)
        val resyncRequested = AtomicBoolean(false)

        /**
         * ¿Quedan cambios hechos en este teléfono sin subir a la nube? (ventas, productos, préstamos,
         * ajustes…). Se usa antes de cambiar de cuenta: al cambiar se borra la base local.
         */
        suspend fun hasPendingLocalChanges(context: Context): Boolean {
            val ldb = try { AppDatabase.getDatabase(context.applicationContext) } catch (_: Exception) { return false }
            return try {
                pendingChangesIn(context.applicationContext, ldb)
            } catch (_: Exception) {
                false
            }
        }

        private suspend fun pendingChangesIn(context: Context, ldb: AppDatabase): Boolean {
            if (PendingSettingsSyncStore.hasPending(context)) return true
            return ldb.productDao().allUnsyncedProducts.isNotEmpty() ||
                ldb.productDao().deletedProducts.isNotEmpty() ||
                ldb.saleDao().allUnsyncedSales.isNotEmpty() ||
                ldb.saleDao().deletedSales.isNotEmpty() ||
                ldb.expenseDao().getAllUnsyncedExpenses().isNotEmpty() ||
                ldb.expenseDao().getDeletedExpenses().isNotEmpty() ||
                ldb.expenseCategoryDao().getUnsynced().isNotEmpty() ||
                ldb.debtorDao().getAllUnsyncedDebtors().isNotEmpty() ||
                ldb.debtorDao().getDeletedDebtors().isNotEmpty() ||
                ldb.debtorDao().getAllUnsyncedDebtDetails().isNotEmpty() ||
                ldb.debtorDao().getDeletedDebtDetails().isNotEmpty() ||
                ldb.customerDao().getAllUnsyncedCustomers().isNotEmpty() ||
                ldb.customerDao().getDeletedCustomers().isNotEmpty() ||
                ldb.providerDao().getAllUnsyncedProviders().isNotEmpty() ||
                ldb.providerDao().getDeletedProviders().isNotEmpty() ||
                ldb.movementLogDao().getUnsyncedLogs().isNotEmpty() ||
                ldb.movementLogDao().getDeletedLogs().isNotEmpty() ||
                ldb.cashDao().getAllUnsyncedSessions().isNotEmpty() ||
                ldb.cashDao().getDeletedSessions().isNotEmpty() ||
                ldb.businessDebtDao().getUnsynced().isNotEmpty() ||
                ldb.businessDebtDao().getDeletedDebts().isNotEmpty() ||
                ldb.accountDao().getUnsyncedAccounts().isNotEmpty() ||
                ldb.accountDao().getDeletedAccounts().isNotEmpty() ||
                ldb.commitmentDao().getUnsynced().isNotEmpty() ||
                ldb.commitmentDao().getDeletedCommitments().isNotEmpty() ||
                ldb.loanDao().getUnsyncedClients().isNotEmpty() ||
                ldb.loanDao().getDeletedClients().isNotEmpty() ||
                ldb.loanDao().getUnsyncedLoans().isNotEmpty() ||
                ldb.loanDao().getDeletedLoans().isNotEmpty() ||
                ldb.loanDao().getUnsyncedInstallments().isNotEmpty() ||
                ldb.loanDao().getDeletedInstallments().isNotEmpty() ||
                ldb.loanDao().getUnsyncedLoanExpenses().isNotEmpty() ||
                ldb.loanDao().getDeletedLoanExpenses().isNotEmpty() ||
                ldb.loanDao().getUnsyncedPayments().isNotEmpty() ||
                ldb.loanDao().getDeletedPayments().isNotEmpty() ||
                ldb.loanDao().getUnsyncedBudgets().isNotEmpty() ||
                ldb.loanDao().getDeletedBudgets().isNotEmpty() ||
                ldb.hotelDao().getUnsyncedRooms().isNotEmpty() ||
                ldb.hotelDao().getDeletedRooms().isNotEmpty() ||
                ldb.hotelDao().getUnsyncedBookings().isNotEmpty() ||
                ldb.hotelDao().getDeletedBookings().isNotEmpty() ||
                ldb.hotelDao().getUnsyncedCharges().isNotEmpty() ||
                ldb.hotelDao().getDeletedCharges().isNotEmpty() ||
                ldb.hotelDao().getUnsyncedPayments().isNotEmpty() ||
                ldb.hotelDao().getDeletedPayments().isNotEmpty() ||
                ldb.hotelDao().getUnsyncedMaintenance().isNotEmpty() ||
                ldb.hotelDao().getDeletedMaintenance().isNotEmpty() ||
                ldb.hotelDao().getUnsyncedLayouts().isNotEmpty() ||
                ldb.hotelDao().getDeletedLayouts().isNotEmpty() ||
                ldb.hotelDao().getUnsyncedClients().isNotEmpty() ||
                ldb.hotelDao().getDeletedClients().isNotEmpty() ||
                ldb.hotelDao().getUnsyncedExtraProducts().isNotEmpty() ||
                ldb.hotelDao().getDeletedExtraProducts().isNotEmpty() ||
                ldb.hotelToolDao().getUnsyncedTools().isNotEmpty() ||
                ldb.hotelToolDao().getDeletedTools().isNotEmpty()
        }
    }

    private val db: FirebaseFirestore? by lazy {
        try {
            FirebaseFirestore.getInstance()
        } catch (e: Exception) {
            Log.e("SyncWorker", "Firestore init failed: ${e.message}")
            null
        }
    }

    private val auth: FirebaseAuth? by lazy {
        try {
            FirebaseAuth.getInstance()
        } catch (e: Exception) {
            Log.e("SyncWorker", "Auth init failed: ${e.message}")
            null
        }
    }

    private val localDb = try { AppDatabase.getDatabase(appContext) } catch (_: Exception) { null }

    private fun isGuestUser(): Boolean {
        return try {
            val user = auth?.currentUser
            val prefs = applicationContext.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            if (user != null && !user.isAnonymous) {
                if (prefs.getBoolean("is_guest", false)) {
                    prefs.edit().putBoolean("is_guest", false).apply()
                }
                false
            } else {
                true
            }
        } catch (_: Exception) {
            true
        }
    }

    private fun getEffectiveUserId(): String? {
        if (isGuestUser()) return null
        return try {
            val prefs = applicationContext.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            val isCollaborator = prefs.getBoolean("is_collaborator_mode", false)
            if (isCollaborator) {
                prefs.getString("collaborator_owner_id", null)
            } else {
                auth?.currentUser?.uid
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun writeEntityAdditive(
        firestore: FirebaseFirestore,
        docRef: DocumentReference,
        entity: Any
    ) {
        val batch = firestore.batch()
        batch.set(docRef, entity, SetOptions.merge())
        batch.set(docRef, SyncCompatibilityPolicy.buildAdditiveSyncMetadata(applicationContext), SetOptions.merge())
        batch.commit().await()
    }

    override suspend fun doWork(): Result {
        if (isGuestUser()) {
            return Result.success()
        }
        Log.d("SyncWorker", "Iniciando sincronización offline -> nube...")

        // Si no hay sesión o no hay base de datos NO se debe marcar como "success":
        // WorkManager abortaría el reintento y los cambios pendientes nunca se subirían.
        val firestore = db ?: return Result.retry()
        val userId = getEffectiveUserId() ?: return Result.retry()
        val ldb = localDb ?: return Result.retry()
        val userRef = firestore.collection("users").document(userId)

        isRunning.set(true)
        return try {
            var pass = 0
            val maxPasses = 3
            var hasPendingPhotoRetry = false

            while (pass < maxPasses) {
                pass++
                resyncRequested.set(false)
                processAllDeletions(ldb, userRef)
                val photoPending = processAllUpserts(firestore, ldb, userRef, userId)
                syncPendingSettings(firestore, userRef)
                if (photoPending) hasPendingPhotoRetry = true

                val needsAnotherPass = resyncRequested.get() || hasRemainingPendingChanges(ldb)
                if (!needsAnotherPass) {
                    break
                }
                // Si el único pendiente es una foto fallida, no girar en bucle cerrado
                if (photoPending && !resyncRequested.get() && pass >= 2) break
            }

            BusinessRealtimeSyncEngine.notifyLocalUploadCompleted()
            if (!hasPendingPhotoRetry) applicationContext.getSharedPreferences("SyncStatus", Context.MODE_PRIVATE).edit()
                .putLong(com.gomezmart.app.util.NexiSkillsMore.KEY_LAST_UPLOAD, System.currentTimeMillis()).apply()
            Log.d("SyncWorker", "Sincronización finalizada en $pass pasada(s).")
            if (hasPendingPhotoRetry) Result.retry() else Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("SyncWorker", "Error durante la sincronización: ${e.message}")
            Result.retry()
        } finally {
            isRunning.set(false)
        }
    }

    private suspend fun hasRemainingPendingChanges(ldb: AppDatabase): Boolean =
        pendingChangesIn(applicationContext, ldb)

    private suspend fun syncPendingSettings(
        firestore: FirebaseFirestore,
        userRef: DocumentReference
    ) {
        val pending = PendingSettingsSyncStore.getAllPending(applicationContext)
        if (pending.isEmpty()) return
        pending.forEach { (docId, payload) ->
            val docRef = userRef.collection("settings").document(docId)
            val batch = firestore.batch()
            batch.set(docRef, payload, SetOptions.merge())
            batch.set(docRef, SyncCompatibilityPolicy.buildAdditiveSyncMetadata(applicationContext), SetOptions.merge())
            batch.commit().await()
            PendingSettingsSyncStore.markSynced(applicationContext, docId)
        }
    }

    private suspend fun processAllDeletions(ldb: AppDatabase, userRef: DocumentReference) {
        deleteProducts(ldb, userRef)
        deleteSales(ldb, userRef)
        deleteDebtors(ldb, userRef)
        deleteExpenses(ldb, userRef)
        deleteContacts(ldb, userRef)
        deleteBusinessDebtsAndCash(ldb, userRef)
        deleteLoans(ldb, userRef)
        deleteCommitments(ldb, userRef)
        deleteAccounts(ldb, userRef)
        deleteHotelData(ldb, userRef)
    }

    private suspend fun deleteProducts(ldb: AppDatabase, userRef: DocumentReference) {
        ldb.productDao().deletedProducts.forEach {
            userRef.collection("inventory").document(it.id).delete().await()
            ldb.productDao().delete(it)
        }
    }

    private suspend fun deleteSales(ldb: AppDatabase, userRef: DocumentReference) {
        ldb.saleDao().deletedSales.forEach {
            userRef.collection("sales").document(it.id).delete().await()
            ldb.saleDao().delete(it)
        }
    }

    private suspend fun deleteDebtors(ldb: AppDatabase, userRef: DocumentReference) {
        ldb.debtorDao().getDeletedDebtors().forEach {
            userRef.collection("debtors").document(it.id).delete().await()
            ldb.debtorDao().deleteDebtor(it)
        }
        ldb.debtorDao().getDeletedDebtDetails().forEach {
            userRef.collection("debt_details").document(it.id).delete().await()
            ldb.debtorDao().deleteDebtDetail(it)
        }
    }

    private suspend fun deleteExpenses(ldb: AppDatabase, userRef: DocumentReference) {
        ldb.expenseDao().getDeletedExpenses().forEach {
            userRef.collection("expenses").document(it.id).delete().await()
            ldb.expenseDao().delete(it)
        }
    }

    private suspend fun deleteContacts(ldb: AppDatabase, userRef: DocumentReference) {
        ldb.customerDao().getDeletedCustomers().forEach {
            userRef.collection("customers").document(it.id).delete().await()
            ldb.customerDao().delete(it)
        }
        ldb.providerDao().getDeletedProviders().forEach {
            userRef.collection("providers").document(it.id).delete().await()
            ldb.providerDao().delete(it)
        }
    }

    private suspend fun deleteBusinessDebtsAndCash(ldb: AppDatabase, userRef: DocumentReference) {
        ldb.businessDebtDao().getDeletedDebts().forEach {
            userRef.collection("business_debts").document(it.id).delete().await()
            ldb.businessDebtDao().delete(it)
        }
        ldb.cashDao().getDeletedSessions().forEach {
            userRef.collection("cash_sessions").document(it.id.toString()).delete().await()
            ldb.cashDao().delete(it)
        }
    }

    private suspend fun deleteLoans(ldb: AppDatabase, userRef: DocumentReference) {
        ldb.loanDao().getDeletedClients().forEach {
            userRef.collection("loan_clients").document(it.id).delete().await()
            ldb.loanDao().deleteClient(it)
        }
        ldb.loanDao().getDeletedLoans().forEach {
            userRef.collection("loans").document(it.id).delete().await()
            ldb.loanDao().deleteLoan(it)
        }
        ldb.loanDao().getDeletedInstallments().forEach {
            userRef.collection("loan_installments").document(it.id).delete().await()
            ldb.loanDao().deleteInstallment(it)
        }
        ldb.loanDao().getDeletedLoanExpenses().forEach {
            // Unificado: borrar en ambas colecciones (actual y legada)
            userRef.collection("loan_expenses").document(it.id).delete().await()
            userRef.collection("loan_expenses_system").document(it.id).delete().await()
            ldb.loanDao().deleteExpense(it)
        }
        ldb.loanDao().getDeletedPayments().forEach {
            userRef.collection("loan_payments").document(it.id).delete().await()
            ldb.loanDao().deletePayment(it)
        }
        ldb.loanDao().getDeletedBudgets().forEach {
            userRef.collection("loan_budgets").document(it.id).delete().await()
            ldb.loanDao().deleteBudget(it)
        }
    }

    private suspend fun deleteCommitments(ldb: AppDatabase, userRef: DocumentReference) {
        ldb.commitmentDao().getDeletedCommitments().forEach {
            userRef.collection("commitments").document(it.id).delete().await()
            ldb.commitmentDao().delete(it)
        }
    }

    private suspend fun deleteHotelData(ldb: AppDatabase, userRef: DocumentReference) {
        val hotel = ldb.hotelDao()
        hotel.getDeletedRooms().forEach {
            userRef.collection("hotel_rooms").document(it.id).delete().await()
            hotel.deleteRoomHard(it.id)
        }
        hotel.getDeletedBookings().forEach {
            userRef.collection("hotel_bookings").document(it.id).delete().await()
            hotel.deleteBookingHard(it.id)
        }
        hotel.getDeletedCharges().forEach {
            userRef.collection("hotel_charges").document(it.id).delete().await()
            hotel.deleteChargeHard(it.id)
        }
        hotel.getDeletedPayments().forEach {
            userRef.collection("hotel_payments").document(it.id).delete().await()
            hotel.deletePaymentHard(it.id)
        }
        hotel.getDeletedMaintenance().forEach {
            userRef.collection("hotel_maintenance").document(it.id).delete().await()
            hotel.deleteMaintenanceHard(it.id)
        }
        hotel.getDeletedLayouts().forEach {
            userRef.collection("hotel_layouts").document(it.id).delete().await()
            userRef.collection("hotel_room_layouts").document(it.id).delete().await()
            hotel.deleteLayoutHard(it.id)
        }
        hotel.getDeletedClients().forEach {
            userRef.collection("hotel_clients").document(it.id).delete().await()
            hotel.deleteClientHard(it.id)
        }
        hotel.getDeletedExtraProducts().forEach {
            userRef.collection("hotel_extra_products").document(it.id).delete().await()
            hotel.deleteExtraProductHard(it.id)
        }
        ldb.hotelToolDao().getDeletedTools().forEach {
            userRef.collection("hotel_tools").document(it.id).delete().await()
            ldb.hotelToolDao().deleteToolHard(it.id)
        }
    }

    private suspend fun deleteAccounts(ldb: AppDatabase, userRef: DocumentReference) {
        ldb.accountDao().getDeletedAccounts().forEach {
            userRef.collection("accounts").document(it.id).delete().await()
            ldb.accountDao().delete(it)
        }
    }

    private suspend fun syncAccounts(
        firestore: FirebaseFirestore,
        ldb: AppDatabase,
        userRef: DocumentReference
    ) {
        val unsyncedAccounts = ldb.accountDao().getUnsyncedAccounts()
        unsyncedAccounts.forEach {
            val syncedAccount = it.copy(isSynced = true)
            writeEntityAdditive(firestore, userRef.collection("accounts").document(it.id), syncedAccount)
            ldb.accountDao().update(syncedAccount)
        }
    }

    private suspend fun processAllUpserts(
        firestore: FirebaseFirestore,
        ldb: AppDatabase,
        userRef: DocumentReference,
        userId: String
    ): Boolean {
        val pendingProductPhotos = syncInventory(firestore, ldb, userRef, userId)
        syncSalesAndExpenses(firestore, ldb, userRef)
        syncBusinessContactsAndLogs(firestore, ldb, userRef)
        syncLoansSystem(firestore, ldb, userRef)
        val pendingRoomPhotos = syncHotelSystem(firestore, ldb, userRef, userId)
        syncAccounts(firestore, ldb, userRef)
        return pendingProductPhotos || pendingRoomPhotos
    }

    private suspend fun syncInventory(
        firestore: FirebaseFirestore,
        ldb: AppDatabase,
        userRef: DocumentReference,
        userId: String
    ): Boolean {
        var anyPendingPhoto = false
        val productIds = ldb.productDao().allUnsyncedProducts.map { it.id }
        for (productId in productIds) {
            val pendingPhoto = com.gomezmart.app.util.ProductPhotoSyncHelper.withProductLock(productId) {
                // Releer dentro del candado: el usuario o SyncManager pudieron cambiarlo mientras tanto.
                val p = ldb.productDao().getProductById(productId)
                if (p == null || p.isSynced) return@withProductLock false
                val editStamp = p.timestamp
                val photoSync = try {
                    com.gomezmart.app.util.ProductPhotoSyncHelper.uploadPendingPhotosForProduct(
                        context = applicationContext,
                        userId = userId,
                        product = p
                    )
                } catch (e: Exception) {
                    Log.e("SyncWorker", "Fallo al subir fotos del producto ${p.id}: ${e.message}")
                    com.gomezmart.app.util.ProductPhotoSyncHelper.PhotoSyncResult(anyUploaded = false, anyPending = true)
                }
                // Si el usuario volvió a editar durante la subida, no pisar su versión nueva.
                val latest = ldb.productDao().getProductById(productId)
                if (latest == null || latest.timestamp != editStamp) return@withProductLock true
                // Persistir siempre: los slots pueden haberse reordenado/limpiado aunque no se subiera nada.
                ldb.productDao().update(p)
                val docRef = userRef.collection("inventory").document(p.id)
                writeEntityAdditive(firestore, docRef, p)
                docRef.set(
                    com.gomezmart.app.util.ProductPhotoSyncHelper.buildFirestoreAdditivePhotoFields(p),
                    SetOptions.merge()
                ).await()
                if (photoSync.anyPending) {
                    Log.w("SyncWorker", "Producto ${p.id} subido con fotos pendientes; se reintentará más tarde.")
                } else {
                    ldb.productDao().markSynced(p.id)
                }
                photoSync.anyPending
            }
            if (pendingPhoto) anyPendingPhoto = true
        }
        return anyPendingPhoto
    }

    private suspend fun syncSalesAndExpenses(
        firestore: FirebaseFirestore,
        ldb: AppDatabase,
        userRef: DocumentReference
    ) {
        ldb.saleDao().allUnsyncedSales.forEach {
            writeEntityAdditive(firestore, userRef.collection("sales").document(it.id), it)
            ldb.saleDao().markSynced(it.id)
        }
        ldb.expenseDao().getAllUnsyncedExpenses().forEach {
            writeEntityAdditive(firestore, userRef.collection("expenses").document(it.id), it)
            ldb.expenseDao().markSynced(it.id)
        }
        ldb.expenseCategoryDao().getUnsynced().forEach {
            writeEntityAdditive(firestore, userRef.collection("expense_categories").document(it.id), it)
            ldb.expenseCategoryDao().markSynced(it.id)
        }
        ldb.debtorDao().getAllUnsyncedDebtors().forEach {
            writeEntityAdditive(firestore, userRef.collection("debtors").document(it.id), it)
            ldb.debtorDao().markDebtorSynced(it.id)
        }
        ldb.debtorDao().getAllUnsyncedDebtDetails().forEach {
            writeEntityAdditive(firestore, userRef.collection("debt_details").document(it.id), it)
            ldb.debtorDao().markDebtDetailSynced(it.id)
        }
    }

    private suspend fun syncBusinessContactsAndLogs(
        firestore: FirebaseFirestore,
        ldb: AppDatabase,
        userRef: DocumentReference
    ) {
        ldb.customerDao().getAllUnsyncedCustomers().forEach {
            writeEntityAdditive(firestore, userRef.collection("customers").document(it.id), it)
            ldb.customerDao().markSynced(it.id)
        }
        ldb.providerDao().getAllUnsyncedProviders().forEach {
            writeEntityAdditive(firestore, userRef.collection("providers").document(it.id), it)
            ldb.providerDao().markSynced(it.id)
        }
        ldb.movementLogDao().getUnsyncedLogs().filter { !it.isDeleted }.forEach {
            writeEntityAdditive(firestore, userRef.collection("movement_logs").document(it.id), it)
            ldb.movementLogDao().markSynced(it.id)
        }
        ldb.movementLogDao().getDeletedLogs().forEach {
            userRef.collection("movement_logs").document(it.id).delete().await()
            ldb.movementLogDao().deleteLog(it)
        }
        ldb.cashDao().getAllUnsyncedSessions().forEach {
            writeEntityAdditive(firestore, userRef.collection("cash_sessions").document(it.id.toString()), it)
            ldb.cashDao().markSynced(it.id.toString())
        }
        ldb.businessDebtDao().getUnsynced().filter { !it.isDeleted }.forEach {
            writeEntityAdditive(firestore, userRef.collection("business_debts").document(it.id), it)
            ldb.businessDebtDao().markSynced(it.id)
        }
    }

    private suspend fun syncLoansSystem(
        firestore: FirebaseFirestore,
        ldb: AppDatabase,
        userRef: DocumentReference
    ) {
        ldb.loanDao().getUnsyncedClients().forEach {
            writeEntityAdditive(firestore, userRef.collection("loan_clients").document(it.id), it)
            ldb.loanDao().markLoanClientSynced(it.id)
        }
        ldb.loanDao().getUnsyncedLoans().forEach {
            writeEntityAdditive(firestore, userRef.collection("loans").document(it.id), it)
            ldb.loanDao().markLoanSynced(it.id)
        }
        ldb.loanDao().getUnsyncedInstallments().forEach {
            writeEntityAdditive(firestore, userRef.collection("loan_installments").document(it.id), it)
            ldb.loanDao().markInstallmentSynced(it.id)
        }
        ldb.loanDao().getUnsyncedLoanExpenses().forEach {
            writeEntityAdditive(firestore, userRef.collection("loan_expenses").document(it.id), it)
            writeEntityAdditive(firestore, userRef.collection("loan_expenses_system").document(it.id), it)
            ldb.loanDao().markLoanExpenseSynced(it.id)
        }
        ldb.loanDao().getUnsyncedPayments().forEach {
            writeEntityAdditive(firestore, userRef.collection("loan_payments").document(it.id), it)
            ldb.loanDao().markLoanPaymentSynced(it.id)
        }
        ldb.loanDao().getUnsyncedBudgets().forEach {
            writeEntityAdditive(firestore, userRef.collection("loan_budgets").document(it.id), it)
            ldb.loanDao().markLoanBudgetSynced(it.id)
        }
        ldb.commitmentDao().getUnsynced().forEach {
            val updated = it.copy(isSynced = true)
            writeEntityAdditive(firestore, userRef.collection("commitments").document(it.id), updated)
            ldb.commitmentDao().updateCommitment(updated)
        }
    }

    private suspend fun syncHotelSystem(
        firestore: FirebaseFirestore,
        ldb: AppDatabase,
        userRef: DocumentReference,
        userId: String
    ): Boolean {
        var anyPendingPhoto = false
        val uploadedByPath = ldb.hotelDao().getAllRoomsOnce()
            .filter { !it.photoPath.isNullOrEmpty() && !it.photoUrl.isNullOrEmpty() }
            .associate { it.photoPath!! to it.photoUrl!! }
            .toMutableMap()

        ldb.hotelDao().getUnsyncedRooms().filter { !it.isDeleted }.forEach { room ->
            val sentUpdatedAt = room.updatedAt
            var pendingPhoto = false
            var roomToSync = room
            val localPath = room.photoPath?.takeIf { it.isNotBlank() }
            if (localPath != null && room.photoUrl.isNullOrEmpty()) {
                val cachedUrl = uploadedByPath[localPath]
                if (!cachedUrl.isNullOrEmpty()) {
                    roomToSync = room.copy(photoUrl = cachedUrl)
                } else if (BillingManager.hasCloudSpaceAvailable(applicationContext)) {
                    try {
                        val file = File(localPath)
                        if (file.exists()) {
                            val storagePath = "users/$userId/hotel_rooms/${room.id}.jpg"
                            val downloadUrl = SupabaseManager.uploadImage(com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET, storagePath, file)
                            if (!downloadUrl.isNullOrEmpty()) {
                                uploadedByPath[localPath] = downloadUrl
                                roomToSync = room.copy(photoUrl = downloadUrl)
                            } else {
                                pendingPhoto = true
                                anyPendingPhoto = true
                            }
                        }
                    } catch (e: Exception) {
                        Log.e("SyncWorker", "Fallo al subir foto de habitación ${room.id}: ${e.message}")
                        pendingPhoto = true
                        anyPendingPhoto = true
                    }
                }
            }
            val finalRoom = if (pendingPhoto) roomToSync else roomToSync.copy(isSynced = true)
            writeEntityAdditive(firestore, userRef.collection("hotel_rooms").document(finalRoom.id), finalRoom)
            val rows = ldb.hotelDao().markRoomSyncedWithPhotosIfUnchanged(
                id = finalRoom.id,
                photoUrl = finalRoom.photoUrl,
                extraPhotoUrls = finalRoom.extraPhotoUrls,
                isSynced = !pendingPhoto,
                sentUpdatedAt = sentUpdatedAt
            )
            if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(rows)) {
                resyncRequested.set(true)
            }
        }
        ldb.hotelDao().getUnsyncedBookings().filter { !it.isDeleted }.forEach {
            val sentUpdatedAt = it.updatedAt
            writeEntityAdditive(firestore, userRef.collection("hotel_bookings").document(it.id), it.copy(isSynced = true))
            val rows = ldb.hotelDao().markBookingSyncedIfUnchanged(it.id, sentUpdatedAt)
            if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(rows)) {
                resyncRequested.set(true)
            }
        }
        ldb.hotelDao().getUnsyncedCharges().filter { !it.isDeleted }.forEach {
            val sentUpdatedAt = it.updatedAt
            writeEntityAdditive(firestore, userRef.collection("hotel_charges").document(it.id), it.copy(isSynced = true))
            val rows = ldb.hotelDao().markChargeSyncedIfUnchanged(it.id, sentUpdatedAt)
            if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(rows)) {
                resyncRequested.set(true)
            }
        }
        ldb.hotelDao().getUnsyncedPayments().filter { !it.isDeleted }.forEach {
            val sentUpdatedAt = it.updatedAt
            writeEntityAdditive(firestore, userRef.collection("hotel_payments").document(it.id), it.copy(isSynced = true))
            val rows = ldb.hotelDao().markPaymentSyncedIfUnchanged(it.id, sentUpdatedAt)
            if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(rows)) {
                resyncRequested.set(true)
            }
        }
        ldb.hotelDao().getUnsyncedMaintenance().filter { !it.isDeleted }.forEach {
            val sentUpdatedAt = it.updatedAt
            writeEntityAdditive(firestore, userRef.collection("hotel_maintenance").document(it.id), it.copy(isSynced = true))
            val rows = ldb.hotelDao().markMaintenanceSyncedIfUnchanged(it.id, sentUpdatedAt)
            if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(rows)) {
                resyncRequested.set(true)
            }
        }
        ldb.hotelDao().getUnsyncedLayouts().filter { !it.isDeleted }.forEach {
            val sentUpdatedAt = it.updatedAt
            writeEntityAdditive(firestore, userRef.collection("hotel_layouts").document(it.id), it.copy(isSynced = true))
            val rows = ldb.hotelDao().markLayoutSyncedIfUnchanged(it.id, sentUpdatedAt)
            if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(rows)) {
                resyncRequested.set(true)
            }
        }
        ldb.hotelDao().getUnsyncedClients().filter { !it.isDeleted }.forEach {
            val sentUpdatedAt = it.updatedAt
            val synced = it.copy(isSynced = true)
            writeEntityAdditive(firestore, userRef.collection("hotel_clients").document(it.id), synced)
            val rows = ldb.hotelDao().markClientSyncedIfUnchanged(it.id, sentUpdatedAt)
            if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(rows)) {
                resyncRequested.set(true)
            }
        }
        ldb.hotelDao().getUnsyncedExtraProducts().filter { !it.isDeleted }.forEach { extra ->
            val sentUpdatedAt = extra.updatedAt
            var resolvedPhotoUrl = extra.photoUrl
            val localPath = extra.photoPath.trim()
            if (resolvedPhotoUrl.isBlank() && localPath.isNotEmpty()) {
                val file = File(localPath)
                if (file.exists() && BillingManager.hasCloudSpaceAvailable(applicationContext)) {
                    val storagePath = "users/$userId/hotel_extras/${extra.id}_${System.currentTimeMillis()}.jpg"
                    val uploaded = runCatching {
                        SupabaseManager.uploadImage(SupabaseManager.USER_IMAGES_BUCKET, storagePath, file)
                    }.getOrNull()
                    if (!uploaded.isNullOrBlank()) {
                        resolvedPhotoUrl = uploaded
                    }
                }
            }
            val syncedExtra = extra.copy(photoUrl = resolvedPhotoUrl, isSynced = true)
            writeEntityAdditive(firestore, userRef.collection("hotel_extra_products").document(syncedExtra.id), syncedExtra)
            val rows = ldb.hotelDao().markExtraProductSyncedWithPhotoIfUnchanged(
                id = syncedExtra.id,
                photoUrl = syncedExtra.photoUrl,
                sentUpdatedAt = sentUpdatedAt
            )
            if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(rows)) {
                resyncRequested.set(true)
            }
        }
        ldb.hotelToolDao().getUnsyncedTools().filter { !it.isDeleted }.forEach {
            val sentUpdatedAt = it.updatedAt
            writeEntityAdditive(firestore, userRef.collection("hotel_tools").document(it.id), it.copy(isSynced = true))
            val rows = ldb.hotelToolDao().markToolSyncedIfUnchanged(it.id, sentUpdatedAt)
            if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(rows)) {
                resyncRequested.set(true)
            }
        }
        return anyPendingPhoto
    }
}
