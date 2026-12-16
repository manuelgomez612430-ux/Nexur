package com.gomezmart.app

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.work.*
import com.gomezmart.app.data.*
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.network.SupabaseManager
import com.gomezmart.app.util.NotificationHelper
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import androidx.room.withTransaction
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.firestoreSettings
import com.gomezmart.app.sync.PendingSettingsSyncStore
import com.gomezmart.app.sync.SyncCompatibilityPolicy
import com.gomezmart.app.util.FavoritesManager
import com.gomezmart.app.util.BillingManager
import java.io.File
import java.net.URL
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.gomezmart.app.util.tr

class SyncManager(private val context: Context) {

    private val db: FirebaseFirestore? by lazy {
        try {
            FirebaseFirestore.getInstance()
        } catch (e: Exception) {
            Log.e("SyncManager", "Firestore initialization failed: ${e.message}")
            null
        }
    }
    
    private val auth: FirebaseAuth? by lazy {
        try {
            FirebaseAuth.getInstance()
        } catch (e: Exception) {
            Log.e("SyncManager", "FirebaseAuth initialization failed: ${e.message}")
            null
        }
    }
    
    private val localDb = try { AppDatabase.getDatabase(context) } catch (e: Exception) { null }
    private val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    companion object {
        /** Ventanas en vivo del contador de no leídos (comunicados globales y avisos privados). */
        private const val UNREAD_GLOBAL_LIMIT = 20L
        private const val UNREAD_PRIVATE_LIMIT = 30L
        private val roomPhotoUploadMutex = Mutex()
        private val uploadedRoomPhotosByPath = ConcurrentHashMap<String, String>()
        private const val PREF_LAST_SYSTEM_READ = "last_system_chat_read_time"
        private const val PREF_LAST_MAILBOX_READ = "last_mailbox_read_time"
        private val systemReadCallbacks = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

        fun getLastSystemChatReadTime(context: Context): Long {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val sysRead = prefs.getLong(PREF_LAST_SYSTEM_READ, 0L)
            val boxRead = prefs.getLong(PREF_LAST_MAILBOX_READ, 0L)
            return maxOf(sysRead, boxRead)
        }

        fun markSystemChatAsRead(context: Context, latestMessageTimestamp: Long = 0L) {
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val prev = getLastSystemChatReadTime(context)
            val newReadTs = maxOf(System.currentTimeMillis(), latestMessageTimestamp, prev)
            prefs.edit()
                .putLong(PREF_LAST_SYSTEM_READ, newReadTs)
                .putLong(PREF_LAST_MAILBOX_READ, newReadTs)
                .putBoolean("has_new_message", false)
                .apply()
            // Persistir marca de lectura en Firestore para que no se reinicie tras reinstalar o actualizar
            try {
                val u = FirebaseAuth.getInstance().currentUser
                if (u != null && !u.isAnonymous) {
                    FirebaseFirestore.getInstance()
                        .collection("users")
                        .document(u.uid)
                        .set(
                            mapOf("lastSystemChatReadAt" to newReadTs),
                            com.google.firebase.firestore.SetOptions.merge()
                        )
                }
            } catch (_: Exception) {}
            systemReadCallbacks.forEach { cb ->
                try { cb() } catch (_: Exception) {}
            }
        }

        suspend fun syncSystemChatReadTimeFromCloud(context: Context, uid: String): Long {
            if (uid.isBlank()) return getLastSystemChatReadTime(context)
            return try {
                val snap = FirebaseFirestore.getInstance()
                    .collection("users")
                    .document(uid)
                    .get()
                    .await()
                val cloudTs = extractTimestampMillis(snap.get("lastSystemChatReadAt"))
                val localTs = getLastSystemChatReadTime(context)
                val merged = maxOf(cloudTs, localTs)
                if (merged > localTs) {
                    context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                        .edit()
                        .putLong(PREF_LAST_SYSTEM_READ, merged)
                        .putLong(PREF_LAST_MAILBOX_READ, merged)
                        .putBoolean("has_new_message", false)
                        .apply()
                    systemReadCallbacks.forEach { cb ->
                        try { cb() } catch (_: Exception) {}
                    }
                }
                merged
            } catch (_: Exception) {
                getLastSystemChatReadTime(context)
            }
        }

        fun registerSystemReadCallback(callback: () -> Unit): () -> Unit {
            systemReadCallbacks.add(callback)
            return { systemReadCallbacks.remove(callback) }
        }

        fun extractTimestampMillis(raw: Any?): Long = when (raw) {
            is Timestamp -> raw.toDate().time
            is Number -> raw.toLong()
            is String -> raw.toLongOrNull() ?: 0L
            else -> 0L
        }
    }

    fun isGuestUser(): Boolean {
        return try {
            val user = auth?.currentUser
            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            if (user != null && !user.isAnonymous) {
                if (prefs.getBoolean("is_guest", false)) {
                    prefs.edit().putBoolean("is_guest", false).apply()
                }
                false
            } else {
                true
            }
        } catch (e: Exception) {
            true
        }
    }

    private fun getEffectiveUserId(): String? {
        if (isGuestUser()) return null
        try {
            val prefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            val isCollaborator = prefs.getBoolean("is_collaborator_mode", false)
            return if (isCollaborator) {
                prefs.getString("collaborator_owner_id", null)
            } else {
                auth?.currentUser?.uid
            }
        } catch (e: Exception) { return null }
    }

    private suspend fun writeEntityAdditive(
        firestore: FirebaseFirestore,
        docRef: com.google.firebase.firestore.DocumentReference,
        entity: Any,
        extraFields: Map<String, Any> = emptyMap()
    ) {
        val batch = firestore.batch()
        batch.set(docRef, entity, SetOptions.merge())
        val meta = SyncCompatibilityPolicy.buildAdditiveSyncMetadata(context).toMutableMap()
        if (extraFields.isNotEmpty()) meta.putAll(extraFields)
        batch.set(docRef, meta, SetOptions.merge())
        batch.commit().await()
    }

    // --- SUBIDAS INDIVIDUALES (OPTIMIZADAS CON SCOPE ÚNICO + COMPATIBILIDAD ADITIVA v77+) ---

    fun syncProductToCloud(product: ProductEntity, notifyFollowers: Boolean = false) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val synced = com.gomezmart.app.util.ProductPhotoSyncHelper.withProductLock(product.id) {
                    // Releer dentro del candado: SyncWorker pudo sincronizarlo, o el usuario volvió a editar.
                    val latest = localDb?.productDao()?.getProductById(product.id)
                    if (latest != null && latest.timestamp > product.timestamp) return@withProductLock false
                    if (latest != null && latest.isSynced && latest.timestamp == product.timestamp) return@withProductLock true
                    val photoSync = com.gomezmart.app.util.ProductPhotoSyncHelper.uploadPendingPhotosForProduct(
                        context = context,
                        userId = userId,
                        product = product
                    )
                    val docRef = firestore.collection("users").document(userId).collection("inventory").document(product.id)
                    writeEntityAdditive(firestore, docRef, product)
                    docRef.set(
                        com.gomezmart.app.util.ProductPhotoSyncHelper.buildFirestoreAdditivePhotoFields(product),
                        SetOptions.merge()
                    ).await()
                    // Si alguna foto quedó pendiente (Supabase falló o sin cupo), se deja sin sincronizar para reintentar.
                    product.isSynced = !photoSync.anyPending
                    val current = localDb?.productDao()?.getProductById(product.id)
                    if (current == null || current.timestamp == product.timestamp) {
                        localDb?.productDao()?.update(product)
                    }
                    if (photoSync.anyPending) scheduleOfflineSync()
                    true
                }
                if (!synced) return@launch
                markOwnModuleActive(firestore, userId, "PRODUCTS")

                if (notifyFollowers) {
                    val settingsDocs = runCatching {
                        firestore.collection("users").document(userId).collection("settings").get().await().documents
                    }.getOrNull().orEmpty()
                    val storeDoc = settingsDocs.firstOrNull { it.id == "PRODUCTS" || it.id == "business" }
                        ?: settingsDocs.firstOrNull()
                    val storeName = storeDoc?.getString("business_name") ?: "Tienda GoMezMart"
                    val storeLogo = storeDoc?.getString("business_logo_url")
                    val storeType = storeDoc?.getString("business_type") ?: "PRODUCTS"
                    val catText = product.categoria.takeIf { it.isNotBlank() }?.let { " • $it" } ?: ""
                    SocialRepository.publishStoreUpdate(
                        db = firestore,
                        storeId = userId,
                        storeName = storeName,
                        storeLogoUrl = storeLogo,
                        storeType = storeType,
                        type = "NEW_PRODUCT",
                        title = product.nombre.ifBlank { "Nuevo producto" },
                        message = tr(R.string.c_nuevo_en_catalogo_por, com.gomezmart.app.util.CurrencyManager.format(product.precioVenta, context), catText),
                        productId = product.id,
                        productPrice = product.precioVenta,
                        imageUrl = product.photoUrl
                    )
                }
            } catch (e: Exception) {
                Log.e("SyncManager", "Error product: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncSaleToCloud(sale: SaleEntity, extraFields: Map<String, Any> = emptyMap()) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                writeEntityAdditive(
                    firestore,
                    firestore.collection("users").document(userId).collection("sales").document(sale.id),
                    sale,
                    extraFields
                )
                sale.isSynced = true
                localDb?.saleDao()?.update(sale)
                markOwnModuleActive(firestore, userId, "PRODUCTS")
            } catch (e: Exception) {
                Log.e("SyncManager", "Error sale: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncExpenseToCloud(expense: ExpenseEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("expenses").document(expense.id), expense)
                expense.isSynced = true
                localDb?.expenseDao()?.update(expense)
            } catch (e: Exception) {
                Log.e("SyncManager", "Error expense: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncLogToCloud(log: MovementLogEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("movement_logs").document(log.id), log)
                log.isSynced = true
                localDb?.movementLogDao()?.insert(log)
            } catch (e: Exception) {
                Log.e("SyncManager", "Error log: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncProviderToCloud(provider: ProviderEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("providers").document(provider.id), provider)
                provider.isSynced = true
                localDb?.providerDao()?.update(provider)
            } catch (e: Exception) {
                Log.e("SyncManager", "Error provider: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncDebtorToCloud(debtor: DebtorEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("debtors").document(debtor.id), debtor)
                debtor.isSynced = true
                localDb?.debtorDao()?.updateDebtor(debtor)
                markOwnModuleActive(firestore, userId, "PRODUCTS")
            } catch (e: Exception) {
                Log.e("SyncManager", "Error debtor: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncBusinessDebtToCloud(debt: BusinessDebtEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("business_debts").document(debt.id), debt)
                debt.isSynced = true
                localDb?.businessDebtDao()?.update(debt)
            } catch (e: Exception) {
                Log.e("SyncManager", "Error business debt: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncCashSessionToCloud(session: CashSessionEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("cash_sessions").document(session.id.toString()), session)
                session.isSynced = true
                localDb?.cashDao()?.update(session)
            } catch (e: Exception) {
                Log.e("SyncManager", "Error cash session: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncHotelBookingToCloud(booking: HotelBookingEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val latest = localDb?.hotelDao()?.getBookingById(booking.id) ?: booking
                if (latest.isDeleted) {
                    firestore.collection("users").document(userId).collection("hotel_bookings").document(latest.id).delete().await()
                    localDb?.hotelDao()?.deleteBookingHard(latest.id)
                    return@launch
                }
                val sentUpdatedAt = latest.updatedAt
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("hotel_bookings").document(latest.id), latest.copy(isSynced = true))
                val updated = localDb?.hotelDao()?.markBookingSyncedIfUnchanged(latest.id, sentUpdatedAt) ?: 1
                if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updated)) {
                    scheduleOfflineSync()
                }
                markOwnModuleActive(firestore, userId, "HOTEL")
            } catch (e: Exception) {
                Log.e("SyncManager", "Error hotel booking: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncHotelClientToCloud(client: HotelClientEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val latest = localDb?.hotelDao()?.getClientById(client.id) ?: client
                if (latest.isDeleted) {
                    firestore.collection("users").document(userId).collection("hotel_clients").document(latest.id).delete().await()
                    localDb?.hotelDao()?.deleteClientHard(latest.id)
                } else {
                    val sentUpdatedAt = latest.updatedAt
                    val toUpload = latest.copy(isSynced = true)
                    writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("hotel_clients").document(latest.id), toUpload)
                    val updated = localDb?.hotelDao()?.markClientSyncedIfUnchanged(latest.id, sentUpdatedAt) ?: 1
                    if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updated)) {
                        scheduleOfflineSync()
                    }
                }
            } catch (e: Exception) {
                Log.e("SyncManager", "Error hotel client: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    private suspend fun resolveAndUploadRoomPhotoUrl(userId: String, room: HotelRoomEntity): String? {
        if (!room.photoUrl.isNullOrEmpty()) return room.photoUrl
        val localPath = room.photoPath?.takeIf { it.isNotBlank() } ?: return null

        uploadedRoomPhotosByPath[localPath]?.let { return it }

        return roomPhotoUploadMutex.withLock {
            uploadedRoomPhotosByPath[localPath]?.let { return@withLock it }

            val existingUrl = runCatching {
                localDb?.hotelDao()?.getAllRoomsOnce()
                    ?.firstOrNull { it.photoPath == localPath && !it.photoUrl.isNullOrEmpty() }
                    ?.photoUrl
            }.getOrNull()
            if (!existingUrl.isNullOrEmpty()) {
                uploadedRoomPhotosByPath[localPath] = existingUrl
                return@withLock existingUrl
            }

            if (!BillingManager.hasCloudSpaceAvailable(context)) {
                Log.w("SyncManager", "Límite de almacenamiento en la nube alcanzado. Foto de habitación ${room.id} conservada localmente.")
                return@withLock null
            }

            val file = File(localPath)
            if (!file.exists()) return@withLock null

            val storagePath = "users/$userId/hotel_rooms/${room.id}_${System.currentTimeMillis()}.jpg"
            val downloadUrl = SupabaseManager.uploadImage(com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET, storagePath, file)
            if (!downloadUrl.isNullOrEmpty()) {
                uploadedRoomPhotosByPath[localPath] = downloadUrl
            }
            downloadUrl
        }
    }

    /**
     * Sube las fotos 2 y 3 de la habitación que aún no tienen URL y devuelve la lista de URLs
     * alineada con `extraPhotoPaths` (las que no se pudieron subir quedan vacías para reintentar).
     */
    private suspend fun resolveAndUploadRoomExtraPhotoUrls(userId: String, room: HotelRoomEntity): String {
        val paths = com.gomezmart.app.util.ProductMarketplacePolicy.decodeSlotList(room.extraPhotoPaths)
        val urls = com.gomezmart.app.util.ProductMarketplacePolicy.decodeSlotList(room.extraPhotoUrls).toMutableList()
        if (paths.isEmpty()) return room.extraPhotoUrls
        while (urls.size < paths.size) urls.add("")
        paths.forEachIndexed { i, rawPath ->
            if (com.gomezmart.app.util.ProductMarketplacePolicy.isHttpUrl(urls[i])) return@forEachIndexed
            val localPath = rawPath.takeIf { it.isNotBlank() } ?: return@forEachIndexed
            uploadedRoomPhotosByPath[localPath]?.let { urls[i] = it; return@forEachIndexed }
            val uploaded = roomPhotoUploadMutex.withLock {
                uploadedRoomPhotosByPath[localPath]?.let { return@withLock it }
                if (!BillingManager.hasCloudSpaceAvailable(context)) return@withLock null
                val file = File(localPath)
                if (!file.exists()) return@withLock null
                val storagePath = "users/$userId/hotel_rooms/${room.id}_${i + 2}_${System.currentTimeMillis()}.jpg"
                SupabaseManager.uploadImage(com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET, storagePath, file)
                    ?.takeIf { it.isNotBlank() }
                    ?.also { uploadedRoomPhotosByPath[localPath] = it }
            }
            if (uploaded != null) urls[i] = uploaded
        }
        return com.gomezmart.app.util.ProductMarketplacePolicy.encodeSlotList(urls.take(paths.size))
    }

    fun syncHotelRoomToCloud(room: HotelRoomEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val latest = localDb?.hotelDao()?.getRoomById(room.id) ?: room
                if (latest.isDeleted) {
                    firestore.collection("users").document(userId).collection("hotel_rooms").document(latest.id).delete().await()
                    localDb?.hotelDao()?.deleteRoomHard(latest.id)
                    return@launch
                }
                val sentUpdatedAt = latest.updatedAt
                val resolvedPhotoUrl = resolveAndUploadRoomPhotoUrl(userId, latest)
                val resolvedExtraUrls = resolveAndUploadRoomExtraPhotoUrls(userId, latest)
                val syncedRoom = latest.copy(
                    photoUrl = resolvedPhotoUrl ?: latest.photoUrl,
                    extraPhotoUrls = resolvedExtraUrls,
                    isSynced = true
                )
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("hotel_rooms").document(syncedRoom.id), syncedRoom)
                val updated = localDb?.hotelDao()?.markRoomSyncedWithPhotosIfUnchanged(
                    id = syncedRoom.id,
                    photoUrl = syncedRoom.photoUrl,
                    extraPhotoUrls = syncedRoom.extraPhotoUrls,
                    isSynced = true,
                    sentUpdatedAt = sentUpdatedAt
                ) ?: 1
                if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updated)) {
                    scheduleOfflineSync()
                }
                markOwnModuleActive(firestore, userId, "HOTEL")
            } catch (e: Exception) {
                Log.e("SyncManager", "Error hotel room: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncHotelRoomsBatchToCloud(rooms: List<HotelRoomEntity>) {
        if (rooms.isEmpty()) return
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            var syncedAny = false
            var failedAny = false
            rooms.forEach { room ->
                try {
                    val latest = localDb?.hotelDao()?.getRoomById(room.id) ?: room
                    if (latest.isDeleted) {
                        firestore.collection("users").document(userId).collection("hotel_rooms").document(latest.id).delete().await()
                        localDb?.hotelDao()?.deleteRoomHard(latest.id)
                        syncedAny = true
                        return@forEach
                    }
                    val sentUpdatedAt = latest.updatedAt
                    val resolvedPhotoUrl = resolveAndUploadRoomPhotoUrl(userId, latest)
                    val resolvedExtraUrls = resolveAndUploadRoomExtraPhotoUrls(userId, latest)
                    val syncedRoom = latest.copy(
                        photoUrl = resolvedPhotoUrl ?: latest.photoUrl,
                        extraPhotoUrls = resolvedExtraUrls,
                        isSynced = true
                    )
                    writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("hotel_rooms").document(syncedRoom.id), syncedRoom)
                    val updated = localDb?.hotelDao()?.markRoomSyncedWithPhotosIfUnchanged(
                        id = syncedRoom.id,
                        photoUrl = syncedRoom.photoUrl,
                        extraPhotoUrls = syncedRoom.extraPhotoUrls,
                        isSynced = true,
                        sentUpdatedAt = sentUpdatedAt
                    ) ?: 1
                    if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updated)) {
                        failedAny = true
                    }
                    syncedAny = true
                } catch (e: Exception) {
                    failedAny = true
                    Log.e("SyncManager", "Error hotel room batch (${room.number}): ${e.message}")
                }
            }
            if (syncedAny) {
                markOwnModuleActive(firestore, userId, "HOTEL")
            }
            if (failedAny) {
                scheduleOfflineSync()
            }
        }
    }

    fun syncHotelMaintenanceToCloud(report: HotelMaintenanceEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val latest = localDb?.hotelDao()?.getMaintenanceById(report.id) ?: report
                if (latest.isDeleted) {
                    firestore.collection("users").document(userId).collection("hotel_maintenance").document(latest.id).delete().await()
                    localDb?.hotelDao()?.deleteMaintenanceHard(latest.id)
                    return@launch
                }
                val sentUpdatedAt = latest.updatedAt
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("hotel_maintenance").document(latest.id), latest.copy(isSynced = true))
                val updated = localDb?.hotelDao()?.markMaintenanceSyncedIfUnchanged(latest.id, sentUpdatedAt) ?: 1
                if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updated)) {
                    scheduleOfflineSync()
                }
            } catch (e: Exception) {
                Log.e("SyncManager", "Error maintenance: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncHotelChargeToCloud(charge: HotelChargeEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val latest = localDb?.hotelDao()?.getChargeById(charge.id) ?: charge
                if (latest.isDeleted) {
                    firestore.collection("users").document(userId).collection("hotel_charges").document(latest.id).delete().await()
                    localDb?.hotelDao()?.deleteChargeHard(latest.id)
                    return@launch
                }
                val sentUpdatedAt = latest.updatedAt
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("hotel_charges").document(latest.id), latest.copy(isSynced = true))
                val updated = localDb?.hotelDao()?.markChargeSyncedIfUnchanged(latest.id, sentUpdatedAt) ?: 1
                if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updated)) {
                    scheduleOfflineSync()
                }
            } catch (e: Exception) {
                Log.e("SyncManager", "Error charge: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncHotelPaymentToCloud(payment: HotelPaymentEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val latest = localDb?.hotelDao()?.getPaymentById(payment.id) ?: payment
                if (latest.isDeleted) {
                    firestore.collection("users").document(userId).collection("hotel_payments").document(latest.id).delete().await()
                    localDb?.hotelDao()?.deletePaymentHard(latest.id)
                    return@launch
                }
                val sentUpdatedAt = latest.updatedAt
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("hotel_payments").document(latest.id), latest.copy(isSynced = true))
                val updated = localDb?.hotelDao()?.markPaymentSyncedIfUnchanged(latest.id, sentUpdatedAt) ?: 1
                if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updated)) {
                    scheduleOfflineSync()
                }
            } catch (e: Exception) {
                Log.e("SyncManager", "Error payment: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncHotelLayoutToCloud(layout: HotelRoomLayoutEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val latest = localDb?.hotelDao()?.getLayoutById(layout.id) ?: layout
                if (latest.isDeleted) {
                    firestore.collection("users").document(userId).collection("hotel_layouts").document(latest.id).delete().await()
                    firestore.collection("users").document(userId).collection("hotel_room_layouts").document(latest.id).delete().await()
                    localDb?.hotelDao()?.deleteLayoutHard(latest.id)
                    return@launch
                }
                val sentUpdatedAt = latest.updatedAt
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("hotel_layouts").document(latest.id), latest.copy(isSynced = true))
                val updated = localDb?.hotelDao()?.markLayoutSyncedIfUnchanged(latest.id, sentUpdatedAt) ?: 1
                if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updated)) {
                    scheduleOfflineSync()
                }
            } catch (e: Exception) {
                Log.e("SyncManager", "Error layout: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncHotelToolToCloud(tool: HotelToolEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val latest = localDb?.hotelToolDao()?.getToolById(tool.id) ?: tool
                if (latest.isDeleted) {
                    firestore.collection("users").document(userId).collection("hotel_tools").document(latest.id).delete().await()
                    localDb?.hotelToolDao()?.deleteToolHard(latest.id)
                    return@launch
                }
                val sentUpdatedAt = latest.updatedAt
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("hotel_tools").document(latest.id), latest.copy(isSynced = true))
                val updated = localDb?.hotelToolDao()?.markToolSyncedIfUnchanged(latest.id, sentUpdatedAt) ?: 1
                if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updated)) {
                    scheduleOfflineSync()
                }
            } catch (e: Exception) {
                Log.e("SyncManager", "Error tool: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncHotelExtraProductToCloud(product: HotelExtraProductEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val latest = localDb?.hotelDao()?.getExtraProductById(product.id) ?: product
                if (latest.isDeleted) {
                    firestore.collection("users").document(userId).collection("hotel_extra_products").document(latest.id).delete().await()
                    localDb?.hotelDao()?.deleteExtraProductHard(latest.id)
                    return@launch
                }
                val sentUpdatedAt = latest.updatedAt
                var resolvedPhotoUrl = latest.photoUrl
                val localPath = latest.photoPath.trim()
                if (resolvedPhotoUrl.isBlank() && localPath.isNotEmpty() && !latest.isDeleted) {
                    val file = File(localPath)
                    if (file.exists() && BillingManager.hasCloudSpaceAvailable(context)) {
                        val storagePath = "users/$userId/hotel_extras/${latest.id}_${System.currentTimeMillis()}.jpg"
                        val uploaded = runCatching {
                            SupabaseManager.uploadImage(SupabaseManager.USER_IMAGES_BUCKET, storagePath, file)
                        }.getOrNull()
                        if (!uploaded.isNullOrBlank()) {
                            resolvedPhotoUrl = uploaded
                        }
                    }
                }
                val syncedProduct = latest.copy(
                    photoUrl = resolvedPhotoUrl,
                    isSynced = true
                )
                writeEntityAdditive(
                    firestore,
                    firestore.collection("users").document(userId).collection("hotel_extra_products").document(syncedProduct.id),
                    syncedProduct
                )
                val updated = localDb?.hotelDao()?.markExtraProductSyncedWithPhotoIfUnchanged(
                    id = syncedProduct.id,
                    photoUrl = syncedProduct.photoUrl,
                    sentUpdatedAt = sentUpdatedAt
                ) ?: 1
                if (com.gomezmart.app.sync.HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updated)) {
                    scheduleOfflineSync()
                }
            } catch (e: Exception) {
                Log.e("SyncManager", "Error hotel extra product: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun syncBusinessSettingsToCloud() {
        val prefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val businessType = (prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS").trim().uppercase()
        val bizName = prefs.getString("${businessType}_name", null)
            ?.takeIf { it.isNotBlank() }
            ?: prefs.getString("business_name", "").orEmpty()
        val currency = prefs.getString("${businessType}_currency", null)
            ?.takeIf { it.isNotBlank() }
            ?: prefs.getString("currency_symbol", prefs.getString("currency", "S/")).orEmpty()

        val moduleSettings = mutableMapOf<String, Any>(
            "business_name" to bizName,
            "${businessType}_name" to bizName,
            "business_type" to businessType,
            "currency" to currency,
            "${businessType}_currency" to currency
        )
        prefs.getString("${businessType}_description", null)?.let { moduleSettings["${businessType}_description"] = it }
        prefs.getString("${businessType}_ruc", null)?.let {
            moduleSettings["${businessType}_ruc"] = it
            moduleSettings["business_ruc"] = it
        }
        prefs.getString("${businessType}_address", null)?.let {
            moduleSettings["${businessType}_address"] = it
            moduleSettings["business_address"] = it
        }
        prefs.getString("${businessType}_phone", null)?.let {
            moduleSettings["${businessType}_phone"] = it
            moduleSettings["business_phone"] = it
        }
        prefs.getString("${businessType}_owner_name", null)?.let {
            moduleSettings["${businessType}_owner_name"] = it
            moduleSettings["business_owner_name"] = it
        }
        // El DNI personal del dueño es PII privada: jamás se publica en `settings/{businessType}`,
        // se sincroniza únicamente en `users/{uid}/private/contact`.
        val privateOwnerDni = prefs.getString("${businessType}_owner_dni", null)?.trim().orEmpty()
        moduleSettings["${businessType}_is_published"] = prefs.getBoolean("${businessType}_is_published", false)

        val summarySettings = mapOf<String, Any>(
            "business_name" to bizName,
            "business_type" to businessType,
            "currency" to currency
        )

        // 1. Persistir primero en cola offline para jamás perder cambios sin internet
        PendingSettingsSyncStore.enqueue(context, businessType, moduleSettings)
        PendingSettingsSyncStore.enqueue(context, "business_info", summarySettings)

        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val settingsCol = firestore.collection("users").document(userId).collection("settings")
                val meta = SyncCompatibilityPolicy.buildAdditiveSyncMetadata(context)
                val batch = firestore.batch()
                batch.set(settingsCol.document(businessType), moduleSettings, SetOptions.merge())
                batch.set(settingsCol.document(businessType), meta, SetOptions.merge())
                batch.set(settingsCol.document("business_info"), summarySettings, SetOptions.merge())
                batch.set(settingsCol.document("business_info"), meta, SetOptions.merge())
                if (privateOwnerDni.isNotEmpty()) {
                    val privateContactRef = firestore.collection("users").document(userId)
                        .collection("private").document("contact")
                    batch.set(
                        privateContactRef,
                        mapOf("${businessType}_owner_dni" to privateOwnerDni, "owner_dni_updated_at" to System.currentTimeMillis()),
                        SetOptions.merge()
                    )
                }
                batch.commit().await()
                PendingSettingsSyncStore.markSynced(context, businessType)
                PendingSettingsSyncStore.markSynced(context, "business_info")
            } catch (e: Exception) {
                Log.e("SyncManager", "Error settings (quedó en cola offline): ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    // --- SINCRONIZACIÓN COMPLETA ---

    /** Documentos de una colección del negocio. */
    private class OwnerDocs(val documents: List<com.google.firebase.firestore.DocumentSnapshot>) {
        val isEmpty: Boolean get() = documents.isEmpty()
    }

    /**
     * Lee users/{dueño}/{colección}. Un colaborador solo pide lo que sus permisos abren (las reglas
     * negarían el resto) y un permiso negado no corta la descarga de las demás colecciones.
     */
    private suspend fun ownerDocs(firestore: FirebaseFirestore, userId: String, collection: String): OwnerDocs {
        if (!com.gomezmart.app.team.TeamAccess.canReadCollection(context, collection)) return OwnerDocs(emptyList())
        return try {
            OwnerDocs(firestore.collection("users").document(userId).collection(collection).get().await().documents)
        } catch (e: com.google.firebase.firestore.FirebaseFirestoreException) {
            if (e.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED) {
                Log.w("SyncManager", "Sin permiso para $collection")
                OwnerDocs(emptyList())
            } else throw e
        }
    }

    fun downloadEverythingFromCloud(onComplete: () -> Unit) {
        if (isGuestUser()) {
            onComplete()
            return
        }
        val userId = getEffectiveUserId() ?: run { onComplete(); return }
        val firestore = db ?: run { onComplete(); return }
        syncScope.launch {
            try {
                // Un colaborador no lee ni escribe el perfil personal del dueño.
                if (!com.gomezmart.app.team.TeamAccess.isCollaboratorMode(context)) {
                // 0. Descargar Perfil del Usuario (priorizar `users/{uid}` raíz canónico y respaldar con `profile/info`)
                val rootDoc = firestore.collection("users").document(userId).get().await()
                val infoDoc = firestore.collection("users").document(userId).collection("profile").document("info").get().await()
                val profileDoc = if (rootDoc.exists()) rootDoc else infoDoc

                if (rootDoc.exists() || infoDoc.exists()) {
                    val name = com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveBestPeerName(
                        directoryName = null,
                        userRootName = com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveFromUserDocument(rootDoc),
                        fallbackName = com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveFromUserDocument(infoDoc),
                        defaultFallback = ""
                    )
                    val photo = rootDoc.getString("photoUrl")
                        ?: rootDoc.getString("user_photo_url")
                        ?: infoDoc.getString("photoUrl")
                        ?: infoDoc.getString("user_photo_url")
                        ?: profileDoc.getString("profilePhoto")
                        ?: profileDoc.getString("photo")
                        ?: ""
                    // Datos personales: primero la bóveda privada (users/{uid}/private/contact);
                    // la raíz y profile/info solo como respaldo de cuentas aún no migradas.
                    val contact = com.gomezmart.app.util.UserProfileSyncHelper.fetchPrivateContact(firestore, userId)
                    val rootData = rootDoc.data
                    val infoData = infoDoc.data
                    val sync = com.gomezmart.app.util.UserProfileSyncHelper
                    val email = sync.contactValue(listOf("email", "user_email"), contact, rootData, infoData)
                        ?: auth?.currentUser?.email
                        ?: ""
                    val phone = sync.contactValue(listOf("phone", "user_phone", "phoneE164"), contact, rootData, infoData) ?: ""
                    val dni = sync.contactValue(listOf("dni", "user_dni"), contact, rootData, infoData) ?: ""
                    val address = sync.contactValue(listOf("address", "user_address"), contact, rootData, infoData) ?: ""
                    val allowDir = rootDoc.getBoolean("allowDirectorySearch") ?: infoDoc.getBoolean("allowDirectorySearch") ?: true
                    val shareContact = rootDoc.getBoolean("shareContactWithFriends") ?: infoDoc.getBoolean("shareContactWithFriends") ?: false
                    val msgPrivacy = rootDoc.getString("messagePrivacy") ?: infoDoc.getString("messagePrivacy")

                    val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                    val wasVerified = appPrefs.getBoolean("is_profile_verified", false)
                    com.gomezmart.app.util.SessionManager.saveProfileLocally(
                        context = context,
                        fullName = name,
                        email = email,
                        phone = phone,
                        dni = dni,
                        address = address,
                        photoUrl = photo,
                        allowDirectorySearch = allowDir,
                        shareContactWithFriends = shareContact,
                        messagePrivacy = msgPrivacy,
                        verified = wasVerified || com.gomezmart.app.util.SessionManager.isProfileComplete(name, email)
                    )

                    // Asegurar consistencia de los 4 alias de nombre en raíz (sin escribir nombres placeholder)
                    val updates = mutableMapOf<String, Any>()
                    updates.putAll(com.gomezmart.app.util.CanonicalUserIdentityResolver.buildCanonicalNameFields(name))
                    if (photo.isNotEmpty()) updates["photoUrl"] = photo
                    // El correo ya no se escribe en la raíz (lectura pública): va a la bóveda privada.
                    if (updates.isNotEmpty()) firestore.collection("users").document(userId).set(updates, SetOptions.merge())
                    if (email.isNotEmpty() && contact["email"] == null) {
                        sync.privateContactRef(firestore, userId)
                            .set(mapOf("email" to email, "user_email" to email, "uid" to userId), SetOptions.merge())
                    }
                    
                    // [NUEVO] Recuperar Rol sugerido solo si no se ha establecido uno previamente
                    val title = profileDoc.getString("businessTitle") ?: ""
                    val recoveredRole = when {
                        title.contains("Dueño", true) || title.contains("Gestor", true) -> "SELLER"
                        title.contains("Colaborador", true) -> "COLLABORATOR"
                        title.contains("Comprador", true) -> "BUYER"
                        else -> null
                    }
                    val currentRole = appPrefs.getString("user_role", null)
                    if (recoveredRole != null && currentRole == null) {
                        appPrefs.edit().putString("user_role", recoveredRole).apply()
                    }
                }

                }

                // 0.2 Descargar Favoritos
                FavoritesManager.loadFromFirebase(context)

                // 0.3 Recuperar Configuraciones de Negocio (Preservando estrictamente el rubro activo)
                val currentType = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).getString("business_type", null)
                val settings = ownerDocs(firestore, userId, "settings")
                if (!settings.isEmpty) {
                    val bizPrefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).edit()
                    settings.documents.forEach { doc ->
                        doc.data?.forEach { (k, v) -> 
                            if (k != "business_type") {
                                when (v) {
                                    is String -> bizPrefs.putString(k, v)
                                    is Boolean -> bizPrefs.putBoolean(k, v)
                                    is Number -> bizPrefs.putFloat(k, v.toFloat())
                                }
                            }
                        }
                    }
                    // El sistema activo solo puede ser uno instalado en este teléfono: los documentos de
                    // configuración en la nube no instalan nada ni deciden qué sistema abrir.
                    if (currentType.isNullOrEmpty()) {
                        val installed = com.gomezmart.app.utils.DynamicModuleManager(context).installedBusinessTypes()
                        val cloudTypes = settings.documents.map { it.id }
                        val restored = com.gomezmart.app.util.ActiveSystemPolicy.resolve(null, installed, configured = cloudTypes)
                        if (restored != null) bizPrefs.putString("business_type", restored)
                    } else {
                        bizPrefs.putString("business_type", currentType)
                    }
                    bizPrefs.apply()
                }

                // 1. Descargar Inventario, Ventas y Gastos
                downloadCoreCommerceFromCloud(firestore, userId)

                // 2 y 3. Descargar Deudores, Clientes, Proveedores, Caja, Cuentas y Compromisos
                downloadSecondaryAndAccountsFromCloud(firestore, userId)

                // 4. Descargar Préstamos, Presupuestos y Gastos de Préstamos
                downloadLoansFromCloud(firestore, userId)

                // 5. Descargar Sistema de Hotelería (Habitaciones, Reservas, Cargos, Pagos, Mantenimiento, Planos, Productos Extras y Herramientas)
                downloadHotelDataFromCloud(firestore, userId)

                // Sanitizar localmente y subir estado limpio a la nube
                localDb?.loanDao()?.sanitizeAllLoans()
                scheduleOfflineSync()

                withContext(Dispatchers.Main) { onComplete() }
            } catch (e: Exception) { 
                Log.e("SyncManager", "Error full sync: ${e.message}")
                withContext(Dispatchers.Main) { onComplete() }
            }
        }
    }

    private suspend fun downloadCoreCommerceFromCloud(firestore: FirebaseFirestore, userId: String) {
        // IMPORTANTE: Los registros que el usuario creó/editó SIN conexión (isSynced = 0)
        // NUNCA deben ser sobrescritos por la versión de la nube.
        val inventory = ownerDocs(firestore, userId, "inventory")
        val pendingProductIds = localDb?.productDao()?.allUnsyncedProducts?.map { it.id }?.toSet() ?: emptySet()
        val productList = inventory.documents
            .mapNotNull { it.toObject(ProductEntity::class.java)?.apply { isSynced = true } }
            .filter { it.id !in pendingProductIds }
        if (productList.isNotEmpty()) localDb?.productDao()?.insertAll(productList)

        val sales = ownerDocs(firestore, userId, "sales")
        val pendingSaleIds = localDb?.saleDao()?.allUnsyncedSales?.map { it.id }?.toSet() ?: emptySet()
        val saleList = sales.documents
            .mapNotNull { it.toObject(SaleEntity::class.java)?.apply { isSynced = true } }
            .filter { it.id !in pendingSaleIds }
        if (saleList.isNotEmpty()) localDb?.saleDao()?.insertAll(saleList)

        val expenses = ownerDocs(firestore, userId, "expenses")
        val pendingExpenseIds = localDb?.expenseDao()?.getAllUnsyncedExpenses()?.map { it.id }?.toSet() ?: emptySet()
        val expenseList = expenses.documents
            .mapNotNull { it.toObject(ExpenseEntity::class.java)?.apply { isSynced = true } }
            .filter { it.id !in pendingExpenseIds }
        if (expenseList.isNotEmpty()) localDb?.expenseDao()?.insertAll(expenseList)

        try {
            val catSnap = ownerDocs(firestore, userId, "expense_categories")
            val pendingCatIds = localDb?.expenseCategoryDao()?.getUnsynced()?.map { it.id }?.toSet() ?: emptySet()
            val catList = catSnap.documents
                .mapNotNull { it.toObject(com.gomezmart.app.data.ExpenseCategoryEntity::class.java)?.apply { isSynced = true } }
                .filter { it.id !in pendingCatIds }
            if (catList.isNotEmpty()) localDb?.expenseCategoryDao()?.insertAll(catList)
        } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("SyncManager", e, "No se guardaron categorías de gastos descargadas") }
    }

    private suspend fun downloadSecondaryAndAccountsFromCloud(firestore: FirebaseFirestore, userId: String) {
        try {
            val debtorsSnap = ownerDocs(firestore, userId, "debtors")
            val pendingDebtorIds = localDb?.debtorDao()?.getAllUnsyncedDebtors()?.map { it.id }?.toSet() ?: emptySet()
            debtorsSnap.documents
                .mapNotNull { it.toObject(DebtorEntity::class.java)?.apply { isSynced = true } }
                .filter { it.id !in pendingDebtorIds }
                .forEach { localDb?.debtorDao()?.insertDebtor(it) }

            val debtDetailsSnap = ownerDocs(firestore, userId, "debt_details")
            val pendingDebtDetailIds = localDb?.debtorDao()?.getAllUnsyncedDebtDetails()?.map { it.id }?.toSet() ?: emptySet()
            debtDetailsSnap.documents
                .mapNotNull { it.toObject(DebtDetailEntity::class.java)?.apply { isSynced = true } }
                .filter { it.id !in pendingDebtDetailIds }
                .forEach { localDb?.debtorDao()?.insertDebtDetail(it) }

            val customersSnap = ownerDocs(firestore, userId, "customers")
            val pendingCustomerIds = localDb?.customerDao()?.getAllUnsyncedCustomers()?.map { it.id }?.toSet() ?: emptySet()
            customersSnap.documents
                .mapNotNull { it.toObject(CustomerEntity::class.java)?.apply { isSynced = true } }
                .filter { it.id !in pendingCustomerIds }
                .forEach { localDb?.customerDao()?.insert(it) }

            val providersSnap = ownerDocs(firestore, userId, "providers")
            val pendingProviderIds = localDb?.providerDao()?.getAllUnsyncedProviders()?.map { it.id }?.toSet() ?: emptySet()
            providersSnap.documents
                .mapNotNull { it.toObject(ProviderEntity::class.java)?.apply { isSynced = true } }
                .filter { it.id !in pendingProviderIds }
                .forEach { localDb?.providerDao()?.insert(it) }

            val cashSnap = ownerDocs(firestore, userId, "cash_sessions")
            val pendingCashIds = localDb?.cashDao()?.getAllUnsyncedSessions()?.map { it.id }?.toSet() ?: emptySet()
            cashSnap.documents
                .mapNotNull { doc ->
                    doc.toObject(CashSessionEntity::class.java)?.apply {
                        isSynced = true
                        if (id <= 0) id = doc.id.toIntOrNull() ?: 0
                    }?.takeIf { it.id > 0 }
                }
                .filter { it.id !in pendingCashIds }
                .forEach { localDb?.cashDao()?.insert(it) }

            val bizDebtsSnap = ownerDocs(firestore, userId, "business_debts")
            val pendingBizDebtIds = localDb?.businessDebtDao()?.getUnsynced()?.map { it.id }?.toSet() ?: emptySet()
            bizDebtsSnap.documents
                .mapNotNull { it.toObject(BusinessDebtEntity::class.java)?.apply { isSynced = true } }
                .filter { it.id !in pendingBizDebtIds }
                .forEach { localDb?.businessDebtDao()?.insert(it) }

            val logsSnap = ownerDocs(firestore, userId, "movement_logs")
            val pendingLogIds = localDb?.movementLogDao()?.getUnsyncedLogs()?.map { it.id }?.toSet() ?: emptySet()
            val logsList = logsSnap.documents
                .mapNotNull { it.toObject(MovementLogEntity::class.java)?.apply { isSynced = true } }
                .filter { it.id !in pendingLogIds }
            if (logsList.isNotEmpty()) localDb?.movementLogDao()?.insertAll(logsList)
        } catch (e: Exception) {
            Log.e("SyncManager", "Error downloading secondary collections: ${e.message}")
        }

        try {
            val accountsSnap = ownerDocs(firestore, userId, "accounts")
            val pendingAccountIds = localDb?.accountDao()?.getUnsyncedAccounts()?.map { it.id }?.toSet() ?: emptySet()
            accountsSnap.documents
                .mapNotNull { it.toObject(AccountEntity::class.java)?.copy(isSynced = true) }
                .filter { it.id !in pendingAccountIds }
                .forEach { localDb?.accountDao()?.insert(it) }

            val commitmentsSnap = ownerDocs(firestore, userId, "commitments")
            val pendingCommitmentIds = localDb?.commitmentDao()?.getUnsynced()?.map { it.id }?.toSet() ?: emptySet()
            commitmentsSnap.documents
                .mapNotNull { it.toObject(CommitmentEntity::class.java)?.copy(isSynced = true) }
                .filter { it.id !in pendingCommitmentIds }
                .forEach { localDb?.commitmentDao()?.insertCommitment(it) }
        } catch (e: Exception) {
            Log.e("SyncManager", "Error downloading accounts/commitments: ${e.message}")
        }
    }

    private suspend fun downloadLoansFromCloud(firestore: FirebaseFirestore, userId: String) {
        val loanBudgetsSnap = ownerDocs(firestore, userId, "loan_budgets")
        val pendingBudgetIds = (
            (localDb?.loanDao()?.getUnsyncedBudgets()?.map { it.id } ?: emptyList()) +
            (localDb?.loanDao()?.getDeletedBudgets()?.map { it.id } ?: emptyList())
        ).toSet()
        val loanBudgetsList = loanBudgetsSnap.documents
            .mapNotNull { it.toObject(LoanBudgetEntity::class.java)?.apply { isSynced = true } }
            .filter { !it.isDeleted && it.id !in pendingBudgetIds }
        loanBudgetsList.forEach { localDb?.loanDao()?.insertBudget(it) }

        val pendingLoanExpenseIds = localDb?.loanDao()?.getUnsyncedLoanExpenses()?.map { it.id }?.toSet() ?: emptySet()
        val loanExpensesSnap = ownerDocs(firestore, userId, "loan_expenses")
        val loanExpensesSysSnap = ownerDocs(firestore, userId, "loan_expenses_system")
        val allLoanExpenseDocs = (loanExpensesSnap.documents + loanExpensesSysSnap.documents).distinctBy { it.id }
        val loanExpensesList = allLoanExpenseDocs
            .mapNotNull { it.toObject(LoanExpenseEntity::class.java)?.apply { isSynced = true } }
            .filter { it.id !in pendingLoanExpenseIds }
        loanExpensesList.forEach { localDb?.loanDao()?.insertExpense(it) }

        val loanClientsSnap = ownerDocs(firestore, userId, "loan_clients")
        val pendingClientIds = (
            (localDb?.loanDao()?.getUnsyncedClients()?.map { it.id } ?: emptyList()) +
            (localDb?.loanDao()?.getDeletedClients()?.map { it.id } ?: emptyList())
        ).toSet()
        val loanClientsList = loanClientsSnap.documents
            .mapNotNull { it.toObject(LoanClientEntity::class.java)?.apply { isSynced = true } }
            .filter { it.id !in pendingClientIds }
        loanClientsList.forEach { localDb?.loanDao()?.insertClient(it) }

        val loansSnap = ownerDocs(firestore, userId, "loans")
        val pendingLoanIds = (
            (localDb?.loanDao()?.getUnsyncedLoans()?.map { it.id } ?: emptyList()) +
            (localDb?.loanDao()?.getDeletedLoans()?.map { it.id } ?: emptyList())
        ).toSet()
        val loansList = loansSnap.documents
            .mapNotNull { it.toObject(LoanEntity::class.java)?.apply { isSynced = true } }
            .filter { it.id !in pendingLoanIds }
        mergeLoansFromCloud(loansList)

        val loanInstallmentsSnap = ownerDocs(firestore, userId, "loan_installments")
        val pendingInstallmentIds = (
            (localDb?.loanDao()?.getUnsyncedInstallments()?.map { it.id } ?: emptyList()) +
            (localDb?.loanDao()?.getDeletedInstallments()?.map { it.id } ?: emptyList())
        ).toSet()
        val loanInstallmentsList = loanInstallmentsSnap.documents
            .mapNotNull { it.toObject(LoanInstallmentEntity::class.java)?.apply { isSynced = true } }
            .filter { it.id !in pendingInstallmentIds }
        if (loanInstallmentsList.isNotEmpty()) localDb?.loanDao()?.insertInstallments(loanInstallmentsList)

        val loanPaymentsSnap = ownerDocs(firestore, userId, "loan_payments")
        val pendingPaymentIds = (
            (localDb?.loanDao()?.getUnsyncedPayments()?.map { it.id } ?: emptyList()) +
            (localDb?.loanDao()?.getDeletedPayments()?.map { it.id } ?: emptyList())
        ).toSet()
        val loanPaymentsList = loanPaymentsSnap.documents
            .mapNotNull { it.toObject(LoanPaymentEntity::class.java)?.apply { isSynced = true } }
            .filter { it.id !in pendingPaymentIds }
        loanPaymentsList.forEach { localDb?.loanDao()?.insertPayment(it) }
    }

    private suspend fun downloadHotelDataFromCloud(firestore: FirebaseFirestore, userId: String) {
        try {
            val hotelDao = localDb?.hotelDao()
            val hotelToolDao = localDb?.hotelToolDao()
            if (hotelDao != null) {
                val pendingRoomIds = hotelDao.getUnsyncedRooms().map { it.id }.toSet()
                ownerDocs(firestore, userId, "hotel_rooms").documents
                    .mapNotNull { doc ->
                        doc.toObject(HotelRoomEntity::class.java)?.let { r ->
                            val resolvedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                                SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                                r.updatedAt,
                                r.lastCleaned
                            )
                            r.copy(
                                status = com.gomezmart.app.util.HotelRoomMarketplaceReadiness.normalizeRoomStatus(r.status),
                                updatedAt = resolvedAt,
                                isSynced = true
                            )
                        }
                    }
                    .filter { it.id !in pendingRoomIds }
                    .forEach { hotelDao.insertRoom(it) }

                val pendingBookingIds = hotelDao.getUnsyncedBookings().map { it.id }.toSet()
                ownerDocs(firestore, userId, "hotel_bookings").documents
                    .mapNotNull { doc ->
                        doc.toObject(HotelBookingEntity::class.java)?.let { b ->
                            val resolvedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                                SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                                b.updatedAt,
                                b.timestamp
                            )
                            b.copy(updatedAt = resolvedAt, isSynced = true)
                        }
                    }
                    .filter { it.id !in pendingBookingIds }
                    .forEach { hotelDao.insertBooking(it) }

                val pendingChargeIds = hotelDao.getUnsyncedCharges().map { it.id }.toSet()
                ownerDocs(firestore, userId, "hotel_charges").documents
                    .mapNotNull { doc ->
                        doc.toObject(HotelChargeEntity::class.java)?.let { c ->
                            val resolvedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                                SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                                c.updatedAt,
                                c.timestamp
                            )
                            c.copy(updatedAt = resolvedAt, isSynced = true)
                        }
                    }
                    .filter { it.id !in pendingChargeIds }
                    .forEach { hotelDao.insertCharge(it) }

                val pendingHotelPaymentIds = hotelDao.getUnsyncedPayments().map { it.id }.toSet()
                ownerDocs(firestore, userId, "hotel_payments").documents
                    .mapNotNull { doc ->
                        doc.toObject(HotelPaymentEntity::class.java)?.let { p ->
                            val resolvedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                                SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                                p.updatedAt,
                                p.timestamp
                            )
                            p.copy(updatedAt = resolvedAt, isSynced = true)
                        }
                    }
                    .filter { it.id !in pendingHotelPaymentIds }
                    .forEach { hotelDao.insertPayment(it) }

                val pendingMaintIds = hotelDao.getUnsyncedMaintenance().map { it.id }.toSet()
                ownerDocs(firestore, userId, "hotel_maintenance").documents
                    .mapNotNull { doc ->
                        doc.toObject(HotelMaintenanceEntity::class.java)?.let { m ->
                            val resolvedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                                SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                                m.updatedAt,
                                m.timestamp
                            )
                            m.copy(updatedAt = resolvedAt, isSynced = true)
                        }
                    }
                    .filter { it.id !in pendingMaintIds }
                    .forEach { hotelDao.insertMaintenanceReport(it) }

                val pendingLayoutIds = hotelDao.getUnsyncedLayouts().map { it.id }.toSet()
                val layouts1 = ownerDocs(firestore, userId, "hotel_room_layouts").documents
                val layouts2 = ownerDocs(firestore, userId, "hotel_layouts").documents
                (layouts1 + layouts2).distinctBy { it.id }
                    .mapNotNull { doc ->
                        doc.toObject(HotelRoomLayoutEntity::class.java)?.let { l ->
                            val resolvedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                                SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                                l.updatedAt
                            )
                            l.copy(updatedAt = resolvedAt, isSynced = true)
                        }
                    }
                    .filter { it.id !in pendingLayoutIds }
                    .forEach { hotelDao.insertLayout(it) }

                val pendingClientIds = hotelDao.getUnsyncedClients().map { it.id }.toSet()
                ownerDocs(firestore, userId, "hotel_clients").documents
                    .mapNotNull { doc ->
                        doc.toObject(HotelClientEntity::class.java)?.let { c ->
                            val resolvedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                                SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                                c.updatedAt
                            )
                            c.copy(updatedAt = resolvedAt, isSynced = true)
                        }
                    }
                    .filter { !it.isDeleted && it.id !in pendingClientIds }
                    .forEach { hotelDao.insertClient(it) }

                val pendingExtraProductIds = hotelDao.getUnsyncedExtraProducts().map { it.id }.toSet()
                ownerDocs(firestore, userId, "hotel_extra_products").documents
                    .mapNotNull { doc ->
                        doc.toObject(HotelExtraProductEntity::class.java)?.let { ep ->
                            val resolvedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                                SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                                ep.updatedAt
                            )
                            ep.copy(updatedAt = resolvedAt, isSynced = true)
                        }
                    }
                    .filter { !it.isDeleted && it.id !in pendingExtraProductIds }
                    .forEach { hotelDao.insertExtraProduct(it) }
            }
            if (hotelToolDao != null) {
                val pendingToolIds = hotelToolDao.getUnsyncedTools().map { it.id }.toSet()
                ownerDocs(firestore, userId, "hotel_tools").documents
                    .mapNotNull { doc ->
                        doc.toObject(HotelToolEntity::class.java)?.let { t ->
                            val resolvedAt = com.gomezmart.app.sync.HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                                SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                                t.updatedAt,
                                t.registrationDate
                            )
                            t.copy(updatedAt = resolvedAt, isSynced = true)
                        }
                    }
                    .filter { it.id !in pendingToolIds }
                    .forEach { hotelToolDao.insertTool(it) }
            }
        } catch (e: Exception) {
            Log.e("SyncManager", "Error downloading hotel data: ${e.message}")
        }
    }

    // --- REALTIME LISTENERS DE NEGOCIO ---
    // Consolidados en `BusinessRealtimeSyncEngine` (delta_sync + protección offline) para evitar lecturas dobles.

    fun startRealtimeMessagesSync(): List<ListenerRegistration> {
        val firestore = db ?: return emptyList()
        val regs = mutableListOf<ListenerRegistration>()

        // 1) Listener global de comunicados del sistema (`app_messages`) — funciona incluso en modo invitado
        var isInitialGlobalSnapshot = true
        val globalReg = firestore.collection("app_messages")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(5)
            .addSnapshotListener { snapshot, e ->
                if (e != null || snapshot == null) return@addSnapshotListener
                if (isInitialGlobalSnapshot) {
                    isInitialGlobalSnapshot = false
                    return@addSnapshotListener
                }
                snapshot.documentChanges.forEach { change ->
                    if (change.type == DocumentChange.Type.ADDED) {
                        val doc = change.document
                        val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                        val currentChatId = prefs.getString("current_chat_id", null)
                        if (currentChatId != "SYSTEM_ANNOUNCEMENTS_CHAT") {
                            val title = doc.getString("title")?.takeIf { it.isNotBlank() } ?: "📢 Comunicado GoMezMart"
                            val body = doc.getString("content")?.takeIf { it.isNotBlank() } ?: "Tienes un nuevo aviso oficial."
                            NotificationHelper.showSystemAnnouncementNotification(
                                context = context.applicationContext,
                                title = title,
                                message = body,
                                dedupKey = doc.id
                            )
                        }
                    }
                }
            }
        regs.add(globalReg)

        // 2) Listener de mensajes privados del usuario (`users/{uid}/messages`)
        val userId = getEffectiveUserId() ?: return regs
        var isInitialSnapshot = true

        val r = firestore.collection("users").document(userId).collection("messages")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(5)
            .addSnapshotListener { snapshot, e ->
                if (e != null || snapshot == null) return@addSnapshotListener

                if (isInitialSnapshot) {
                    isInitialSnapshot = false
                    return@addSnapshotListener
                }

                syncScope.launch {
                    snapshot.documentChanges.forEach { change ->
                        if (change.type == DocumentChange.Type.ADDED) {
                            val doc = change.document
                            val msg = doc.toObject(AppMessage::class.java)

                            val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                            val currentChatId = prefs.getString("current_chat_id", null)
                            val senderId = doc.getString("senderId") ?: msg.senderId
                            val msgType = (doc.getString("type") ?: "").uppercase()

                            val isSystemMsg = senderId == "SYSTEM_NOTIFICATIONS" ||
                                msgType == "SUPPORT_REPLY" ||
                                msgType == "MODERATION" ||
                                msgType == "SYSTEM" ||
                                doc.getString("chatId") == "SYSTEM_ANNOUNCEMENTS_CHAT"

                            if (isSystemMsg) {
                                if (currentChatId != "SYSTEM_ANNOUNCEMENTS_CHAT") {
                                    val title = msg.title.ifBlank { tr(R.string.c_aviso_de_gomezmart) }
                                    val body = msg.content.ifBlank { tr(R.string.c_tienes_una_nueva_notificacion_oficial) }
                                    NotificationHelper.showSystemAnnouncementNotification(
                                        context = context.applicationContext,
                                        title = title,
                                        message = body,
                                        dedupKey = doc.id
                                    )
                                }
                                return@forEach
                            }

                            val myUid = FirebaseAuth.getInstance().currentUser?.uid ?: ""
                            val deterministicChatId = if (myUid < senderId) "${myUid}_$senderId" else "${senderId}_$myUid"

                            Log.d("SyncManager", "Nuevo mensaje recibido: currentChat=$currentChatId, deterministic=$deterministicChatId, sender=$senderId")

                            if (currentChatId != deterministicChatId && currentChatId != senderId) {
                                val title = msg.title.ifBlank { "Nuevo mensaje 💬" }
                                val body = msg.content.ifBlank { tr(R.string.c_tienes_un_mensaje_nuevo) }
                                val senderPhoto = doc.getString("senderPhoto")
                                NotificationHelper.showMessageNotification(
                                    context, title, body,
                                    chatId = deterministicChatId,
                                    senderId = senderId,
                                    senderPhoto = senderPhoto
                                )
                            }
                        }
                    }
                }
            }
        regs.add(r)
        return regs
    }

    fun startRealtimeUnreadCountSync(onCountChanged: (Int) -> Unit): ListenerRegistration? {
        val firestore = db ?: return null
        val userId = getEffectiveUserId()

        var directChatsUnread = 0
        var globalMsgTimestamps: List<Long> = emptyList()
        var privateSystemMsgTimestamps: List<Long> = emptyList()

        fun emitTotal() {
            val lastRead = getLastSystemChatReadTime(context)
            val unreadGlobal = globalMsgTimestamps.count { it > lastRead }
            val unreadPrivateSystem = privateSystemMsgTimestamps.count { it > lastRead }
            onCountChanged(directChatsUnread + unreadGlobal + unreadPrivateSystem)
        }

        val activeRegs = mutableListOf<ListenerRegistration>()

        // 1) Comunicados globales (`app_messages`): solo los últimos 20 (antes, la colección entera).
        activeRegs.add(
            firestore.collection("app_messages")
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(UNREAD_GLOBAL_LIMIT)
                .addSnapshotListener { snapshot, e ->
                    if (e != null || snapshot == null) return@addSnapshotListener
                    globalMsgTimestamps = snapshot.documents.map { doc ->
                        val ts = extractTimestampMillis(doc.get("timestamp"))
                        if (ts > 0L) ts else extractTimestampMillis(doc.get("createdAt"))
                    }.filter { it > 0L }
                    emitTotal()
                }
        )

        if (!userId.isNullOrBlank()) {
            // 2) Escuchar buzón temporal store-and-forward hacia Room local
            com.gomezmart.app.util.ChatRelayManager.startInboxRelayListener(context)?.let {
                activeRegs.add(it)
            }

            // 3) Avisos privados del sistema (soporte/moderación), acotados. El campo `timestamp` viene
            //    mezclado (Timestamp desde la app, número desde las Cloud Functions), así que se escuchan
            //    dos ventanas pequeñas: por `timestamp` y por `createdAt` (solo lo escriben las Functions).
            val privateById = java.util.concurrent.ConcurrentHashMap<String, Long>()
            val privateByTsIds = mutableSetOf<String>()
            val privateByCreatedIds = mutableSetOf<String>()
            fun privateListener(orderField: String, limit: Long, ownIds: MutableSet<String>, otherIds: Set<String>) =
                firestore.collection("users").document(userId).collection("messages")
                    .orderBy(orderField, Query.Direction.DESCENDING)
                    .limit(limit)
                    .addSnapshotListener { snapshot, e ->
                        if (e != null || snapshot == null) return@addSnapshotListener
                        ownIds.filter { it !in otherIds }.forEach { privateById.remove(it) }
                        ownIds.clear()
                        snapshot.documents.forEach { doc ->
                            val type = (doc.getString("type") ?: "").uppercase()
                            if (type == "CHAT") return@forEach
                            val ts = extractTimestampMillis(doc.get("timestamp"))
                            val resolved = if (ts > 0L) ts else extractTimestampMillis(doc.get("createdAt"))
                            if (resolved > 0L) { privateById[doc.id] = resolved; ownIds.add(doc.id) }
                        }
                        privateSystemMsgTimestamps = privateById.values.toList()
                        emitTotal()
                    }
            activeRegs.add(privateListener("timestamp", UNREAD_PRIVATE_LIMIT, privateByTsIds, privateByCreatedIds))
            activeRegs.add(privateListener("createdAt", UNREAD_PRIVATE_LIMIT, privateByCreatedIds, privateByTsIds))
        }

        val roomUnreadJob: Job? = if (!userId.isNullOrBlank()) {
            syncScope.launch {
                try {
                    com.gomezmart.app.data.ChatDatabaseMigrator.migrateFromLegacyAppDatabaseIfNeeded(context)
                    syncSystemChatReadTimeFromCloud(context, userId)
                    com.gomezmart.app.data.ChatDatabase.getInstance(context).chatDao()
                        .observeTotalUnreadCount(userId).collect { count ->
                            withContext(Dispatchers.Main) {
                                directChatsUnread = count
                                emitTotal()
                            }
                        }
                } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("SyncManager", e, "Falló el conteo de chats en sync") }
            }
        } else null

        val unregisterReadCallback = registerSystemReadCallback { emitTotal() }

        return ListenerRegistration {
            roomUnreadJob?.cancel()
            unregisterReadCallback()
            activeRegs.forEach { it.remove() }
            activeRegs.clear()
        }
    }

    fun startRealtimeBuyerActiveOrdersCountSync(onCountChanged: (Int) -> Unit): ListenerRegistration? {
        if (isGuestUser()) return null
        val userId = getEffectiveUserId() ?: return null
        val firestore = db ?: return null

        // Solo pedidos activos (antes: todo el historial del comprador en vivo). Igualdad + in sin orderBy:
        // Firestore lo resuelve con índices simples, sin índice compuesto.
        return firestore.collection("orders")
            .whereEqualTo("buyerId", userId)
            .whereIn("status", listOf("PENDING", "ACCEPTED", "EN_ROUTE"))
            .limit(50)
            .addSnapshotListener { snapshot, e ->
                if (e != null || snapshot == null) return@addSnapshotListener
                
                // Contar pedidos que NO estén entregados ni cancelados
                val activeCount = snapshot.documents.count { doc ->
                    val status = doc.getString("status") ?: ""
                    status == "PENDING" || status == "ACCEPTED" || status == "EN_ROUTE"
                }
                onCountChanged(activeCount)
            }
    }

    @JvmOverloads
    fun scheduleOfflineSync(immediate: Boolean = false) {
        if (isGuestUser()) {
            try {
                WorkManager.getInstance(context).cancelUniqueWork("offline_sync")
                WorkManager.getInstance(context).cancelUniqueWork("periodic_offline_sync")
                WorkManager.getInstance(context).cancelUniqueWork("periodic_sync")
            } catch (_: Exception) {}
            return
        }
        if (SyncWorker.isRunning.get()) {
            // Jamás cancelar un SyncWorker activo a mitad de subida; solicitar una pasada extra segura
            SyncWorker.resyncRequested.set(true)
            return
        }
        try {
            val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
            val syncRequest = OneTimeWorkRequestBuilder<SyncWorker>().setConstraints(constraints).build()
            val policy = if (immediate) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            WorkManager.getInstance(context).enqueueUniqueWork("offline_sync", policy, syncRequest)
        } catch (e: Exception) {
            Log.e("SyncManager", "Error scheduling offline sync: ${e.message}")
        }
    }

    fun deleteProductFromCloud(productId: String, photoUrl: String? = null, extraPhotoUrls: List<String> = emptyList()) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val inventoryRef = firestore.collection("users").document(userId).collection("inventory").document(productId)
                // Leer las URLs ANTES de borrar el documento: los llamadores no las pasan y, sin esto,
                // las fotos quedaban huérfanas en Supabase ocupando el espacio del plan.
                val remoteUrls = runCatching {
                    com.gomezmart.app.util.ProductMarketplacePolicy.extractPhotoUrlsFromDocument(inventoryRef.get().await())
                }.getOrDefault(emptyList())

                inventoryRef.delete().await()
                firestore.collection("users").document(userId).collection("products").document(productId).delete().await()

                val allUrls = buildList {
                    if (!photoUrl.isNullOrBlank()) add(photoUrl)
                    addAll(extraPhotoUrls)
                    addAll(remoteUrls)
                }
                // Solo fotos subidas para ESTE producto (su ruta lleva el id): nunca borrar una foto
                // que otro producto pudiera estar usando.
                val ownUrls = allUrls.filter { it.contains("/products/${productId}_") }
                com.gomezmart.app.util.ProductPhotoSyncHelper.deleteAllRemotePhotos(ownUrls)
            } catch (e: Exception) { Log.e("SyncManager", "Error delete product: ${e.message}") }
        }
    }

    fun cleanTempCacheFiles() {
        try {
            context.cacheDir?.listFiles()?.forEach { file ->
                if (file.name.endsWith(".jpg") || file.name.endsWith(".png") || file.name.contains("tmp")) {
                    file.delete()
                }
            }
            context.externalCacheDir?.listFiles()?.forEach { file ->
                if (file.name.endsWith(".jpg") || file.name.endsWith(".png") || file.name.contains("tmp")) {
                    file.delete()
                }
            }
        } catch (e: Exception) {
            Log.e("SyncManager", "Error cleaning temp cache: ${e.message}")
        }
    }

    fun deleteLoanClientFromCloud(clientId: String) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                firestore.collection("users").document(userId).collection("loan_clients").document(clientId).delete().await()
            } catch (e: Exception) { Log.e("SyncManager", "Error delete loan client: ${e.message}") }
        }
    }

    fun downloadBusinessSettingsFromCloud(businessType: String) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val doc = firestore.collection("users").document(userId).collection("settings").document(businessType).get().await()
                if (doc.exists()) {
                    val prefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                    val editor = prefs.edit()
                    doc.data?.forEach { (key, value) ->
                        // Los nombres vacíos o genéricos de la nube no borran el nombre real guardado.
                        val isNameKey = key == "business_name" || key == "${businessType}_name"
                        if (value is String && isNameKey && !com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(value)) return@forEach
                        if (value is String) editor.putString(key, value)
                        else if (value is Boolean) editor.putBoolean(key, value)
                        else if (value is Long) editor.putLong(key, value)
                    }
                    editor.apply()
                }
            } catch (e: Exception) { Log.e("SyncManager", "Error download settings: ${e.message}") }
        }
    }

    fun deleteCollectionFromCloud(collectionName: String, onComplete: (() -> Unit)? = null) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val snapshot = firestore.collection("users").document(userId).collection(collectionName).get().await()
                val batch = firestore.batch()
                snapshot.documents.forEach { batch.delete(it.reference) }
                batch.commit().await()
                withContext(Dispatchers.Main) { onComplete?.invoke() }
            } catch (e: Exception) { withContext(Dispatchers.Main) { onComplete?.invoke() } }
        }
    }

    /**
     * Borra de Supabase las fotos de los productos extra del hotel (minibar) del dueño [ownerUid].
     * Se llama ANTES de borrar la colección `hotel_extra_products`, porque las rutas salen de sus fotos.
     */
    suspend fun deleteHotelExtraPhotosFromCloud(ownerUid: String) = withContext(Dispatchers.IO) {
        val firestore = db ?: return@withContext
        if (ownerUid.isBlank()) return@withContext
        try {
            val docs = firestore.collection("users").document(ownerUid)
                .collection("hotel_extra_products").get().await().documents
            val marker = "/${SupabaseManager.USER_IMAGES_BUCKET}/"
            val paths = docs.mapNotNull { it.getString("photoUrl") }
                .mapNotNull { url ->
                    val idx = url.indexOf(marker)
                    if (idx < 0) null else url.substring(idx + marker.length).substringBefore("?")
                }
                .filter { it.startsWith("users/$ownerUid/hotel_extras/") }
            if (paths.isNotEmpty()) {
                SupabaseManager.deleteFiles(SupabaseManager.USER_IMAGES_BUCKET, paths)
            }
        } catch (e: Exception) {
            Log.w("SyncManager", "No se borraron las fotos del minibar: ${e.message}")
        }
    }

    fun deleteEverythingFromCloud(onComplete: () -> Unit) {
        if (isGuestUser()) {
            onComplete()
            return
        }
        val userId = getEffectiveUserId() ?: run {
            onComplete()
            return
        }
        val firestore = db ?: run {
            onComplete()
            return
        }
        syncScope.launch {
            try {
                val collections = listOf("inventory", "sales", "expenses", "debtors", "customers", "providers", "movement_logs", "cash_sessions", "hotel_bookings", "hotel_rooms", "hotel_clients", "hotel_maintenance", "loan_clients", "loans")
                for (coll in collections) {
                    val snapshot = firestore.collection("users").document(userId).collection(coll).get().await()
                    val batch = firestore.batch()
                    snapshot.documents.forEach { batch.delete(it.reference) }
                    batch.commit().await()
                }
                withContext(Dispatchers.Main) { onComplete() }
            } catch (e: Exception) { withContext(Dispatchers.Main) { onComplete() } }
        }
    }

    fun syncLoanBudgetToCloud(budget: LoanBudgetEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("loan_budgets").document(budget.id), budget)
                localDb?.loanDao()?.markLoanBudgetSynced(budget.id)
            } catch (e: Exception) {
                Log.e("SyncManager", "Error loan_budget: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun deleteLoanBudgetFromCloud(budgetId: String) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                firestore.collection("users").document(userId)
                    .collection("loan_budgets").document(budgetId)
                    .delete().await()
                localDb?.loanDao()?.deleteBudgetById(budgetId)
            } catch (e: Exception) {
                Log.e("SyncManager", "Error deleting loan_budget: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    /**
     * Sube un préstamo concreto a la nube de forma inmediata.
     * Se usa cuando el usuario cambia el ORIGEN DE FONDOS (personal / presupuesto),
     * para que la nube quede al día y ninguna sincronización posterior lo revierta.
     */
    private suspend fun markOwnModuleActive(
        firestore: FirebaseFirestore,
        effectiveUserId: String,
        businessType: String
    ) {
        val ownUid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        if (effectiveUserId != ownUid) return
        com.gomezmart.app.util.AuthBootstrapRepository.markModuleActive(
            context = context,
            db = firestore,
            uid = ownUid,
            businessType = businessType,
            active = true
        )
    }

    fun syncLoanToCloud(loan: LoanEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                writeEntityAdditive(firestore, firestore.collection("users").document(userId).collection("loans").document(loan.id), loan)
                localDb?.loanDao()?.markLoanSynced(loan.id)
                markOwnModuleActive(firestore, userId, "LOANS")
            } catch (e: Exception) {
                Log.e("SyncManager", "Error loan: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    /**
     * Fusiona los préstamos que llegan de la nube con los locales SIN sobrescribir
     * el ORIGEN DE FONDOS (personal / presupuesto) cuando el registro local tiene
     * cambios pendientes de subir. Esto evita que una versión antigua de la nube
     * revierta el origen que el usuario acaba de configurar.
     *
     * Los préstamos con cambios locales pendientes ya están filtrados por el
     * llamador, por lo que aquí solo se conservan los que están realmente limpios.
     */
    private suspend fun mergeLoansFromCloud(cloudLoans: List<LoanEntity>) {
        val db = localDb ?: return
        val localById = db.loanDao().getAllLoansOnce().associateBy { it.id }
        val merged = cloudLoans.map { cloudLoan ->
            val local = localById[cloudLoan.id]
            if (local != null && !local.isSynced && local.isPersonal != cloudLoan.isPersonal) {
                // El local tiene cambios sin subir: se conserva el origen local
                cloudLoan.copy(isPersonal = local.isPersonal, isSynced = false)
            } else {
                cloudLoan.copy(isSynced = true)
            }
        }
        db.loanDao().insertLoans(merged)
    }

    fun syncLoanExpenseToCloud(expense: LoanExpenseEntity) {
        val userId = getEffectiveUserId() ?: return
        val firestore = db ?: return
        syncScope.launch {
            try {
                val userRef = firestore.collection("users").document(userId)
                writeEntityAdditive(firestore, userRef.collection("loan_expenses").document(expense.id), expense)
                writeEntityAdditive(firestore, userRef.collection("loan_expenses_system").document(expense.id), expense)
                localDb?.loanDao()?.markLoanExpenseSynced(expense.id)
            } catch (e: Exception) {
                Log.e("SyncManager", "Error loan_expense: ${e.message}")
                scheduleOfflineSync()
            }
        }
    }

    fun uploadAllLocalToCloud(onComplete: () -> Unit) {
        if (isGuestUser()) {
            onComplete()
            return
        }
        getEffectiveUserId() ?: run { onComplete(); return }
        syncScope.launch {
            try {
                // Sincronizar productos no sincronizados
                val unsyncedProducts = localDb?.productDao()?.allUnsyncedProducts
                unsyncedProducts?.forEach { syncProductToCloud(it) }

                // Sincronizar deudores no sincronizados
                val unsyncedDebtors = localDb?.debtorDao()?.getAllUnsyncedDebtors()
                unsyncedDebtors?.forEach { syncDebtorToCloud(it) }

                // Sincronizar gastos no sincronizados
                val unsyncedExpenses = localDb?.expenseDao()?.getAllUnsyncedExpenses()
                unsyncedExpenses?.forEach { syncExpenseToCloud(it) }

                // Sincronizar presupuestos y gastos de préstamos no sincronizados
                val unsyncedBudgets = localDb?.loanDao()?.getUnsyncedBudgets()
                unsyncedBudgets?.forEach { syncLoanBudgetToCloud(it) }

                val unsyncedLoanExpenses = localDb?.loanDao()?.getUnsyncedLoanExpenses()
                unsyncedLoanExpenses?.forEach { syncLoanExpenseToCloud(it) }

                withContext(Dispatchers.Main) { onComplete() }
            } catch (e: Exception) {
                Log.e("SyncManager", "Error uploading all: ${e.message}")
                withContext(Dispatchers.Main) { onComplete() }
            }
        }
    }
}
