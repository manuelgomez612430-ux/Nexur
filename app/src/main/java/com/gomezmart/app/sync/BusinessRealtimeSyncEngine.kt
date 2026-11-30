package com.gomezmart.app.sync

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.*
import com.gomezmart.app.network.NetworkConnectivityMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Motor global de sincronización en tiempo real multi-dispositivo (Offline-First).
 *
 * - Mantiene listeners activos durante toda la sesión de gestión del usuario autenticado
 *   (dueño o colaborador) cubriendo las 21 colecciones de negocio + configuración.
 * - Protege 100 % los cambios realizados offline (`isSynced == false` o `isDeleted == true`)
 *   usando [SyncCompatibilityPolicy] para jamás sobrescribir trabajo local pendiente.
 * - Pausa limpiamente al pasar toda la app a segundo plano (tras 6 s de gracia) para ahorrar
 *   batería y lecturas de Firestore.
 */
object BusinessRealtimeSyncEngine {

    private const val TAG = "RealtimeSyncEngine"
    private const val BACKGROUND_STOP_GRACE_MS = 6_000L

    const val ACTION_REALTIME_SYNC_UPDATED = "com.gomezmart.app.ACTION_REALTIME_SYNC_UPDATED"
    const val EXTRA_SYNC_DOMAIN = "extra_sync_domain"

    enum class SyncDomain {
        INVENTORY,
        SALES,
        EXPENSES,
        DEBTORS,
        CUSTOMERS,
        PROVIDERS,
        MOVEMENTS,
        CASH,
        BUSINESS_DEBTS,
        ACCOUNTS,
        COMMITMENTS,
        HOTEL,
        LOANS,
        SETTINGS,
        UPLOAD_COMPLETED
    }

    data class SyncDomainEvent(
        val domain: SyncDomain,
        val changedCount: Int = 1,
        val timestampMs: Long = System.currentTimeMillis()
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _events = MutableSharedFlow<SyncDomainEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<SyncDomainEvent> = _events.asSharedFlow()

    private val lock = Any()
    private val activeRegistrations = mutableListOf<ListenerRegistration>()

    @Volatile
    private var activeSessionKey: String? = null

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var stopJob: Job? = null

    @Volatile
    private var sanitizeLoansJob: Job? = null

    private val nonManagementScreens = setOf(
        "SplashActivity",
        "LoginActivity",
        "RegisterActivity",
        "WelcomeRoleActivity",
        "BuyerHomeActivity",
        "ProductDetailActivity",
        "StoreProfileActivity",
        "LoanStoreProfileActivity",
        "BuyerFavoritesActivity",
        "ViewedHistoryActivity",
        "CartCheckoutActivity"
    )

    fun onActivityResumed(activity: Activity) {
        val appCtx = activity.applicationContext
        appContextRef = appCtx
        stopJob?.cancel()

        val screenName = activity::class.java.simpleName
        if (screenName in nonManagementScreens) {
            return
        }

        val appPrefs = appCtx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val lastInterface = appPrefs.getString("last_active_interface", "BUSINESS") ?: "BUSINESS"
        if (lastInterface.equals("BUYER", ignoreCase = true) && screenName == "BuyerHomeActivity") {
            return
        }

        ensureStarted(appCtx)
    }

    fun onAppBackgrounded() {
        stopJob?.cancel()
        stopJob = scope.launch {
            delay(BACKGROUND_STOP_GRACE_MS)
            stopAll()
        }
    }

    fun onNetworkReconnected(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx
        if (activeSessionKey != null) {
            ensureStarted(appCtx)
        }
    }

    fun notifyLocalUploadCompleted() {
        _events.tryEmit(SyncDomainEvent(SyncDomain.UPLOAD_COMPLETED, 1))
    }

    fun ensureStarted(context: Context) {
        val appCtx = context.applicationContext
        appContextRef = appCtx

        if (isGuestOrUnauthenticated(appCtx)) {
            stopAll()
            return
        }

        val effectiveUid = getEffectiveUserId(appCtx) ?: run {
            stopAll()
            return
        }

        val activeBusinessType = normalizeBusinessType(
            appCtx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                .getString("business_type", "PRODUCTS")
        )
        val desiredKey = "$effectiveUid::$activeBusinessType"

        synchronized(lock) {
            if (activeSessionKey == desiredKey && activeRegistrations.isNotEmpty()) {
                return
            }
            clearRegistrationsLocked()
            activeSessionKey = desiredKey
            attachListenersLocked(appCtx, effectiveUid, activeBusinessType)
        }
    }

    fun stopAll() {
        synchronized(lock) {
            clearRegistrationsLocked()
            activeSessionKey = null
        }
    }

    private fun clearRegistrationsLocked() {
        activeRegistrations.forEach { reg ->
            try {
                reg.remove()
            } catch (_: Exception) {}
        }
        activeRegistrations.clear()
    }

    private fun attachListenersLocked(
        appCtx: Context,
        effectiveUid: String,
        businessType: String
    ) {
        val firestore = try {
            FirebaseFirestore.getInstance()
        } catch (e: Exception) {
            Log.e(TAG, "Firestore unavailable: ${e.message}")
            return
        }
        val localDb = try {
            AppDatabase.getDatabase(appCtx)
        } catch (e: Exception) {
            Log.e(TAG, "Room unavailable: ${e.message}")
            return
        }

        val userRef = firestore.collection("users").document(effectiveUid)
        Log.d(TAG, "Iniciando listeners tiempo real para uid=$effectiveUid tipo=$businessType")

        // 1. Transversales (siempre activos en gestión)
        attachAccountsListener(appCtx, localDb, userRef)
        attachCommitmentsListener(appCtx, localDb, userRef)
        attachSettingsListeners(appCtx, userRef, businessType)

        // 2. Colecciones del módulo activo
        when (businessType) {
            "HOTEL" -> attachHotelListeners(appCtx, localDb, userRef)
            "LOANS" -> attachLoansListeners(appCtx, localDb, userRef)
            else -> attachProductsListeners(appCtx, localDb, userRef)
        }
    }

    // =========================================================================
    // TRANSVERSALES: ACCOUNTS, COMMITMENTS, SETTINGS
    // =========================================================================

    private fun attachAccountsListener(
        appCtx: Context,
        localDb: AppDatabase,
        userRef: DocumentReference
    ) {
        val reg = userRef.collection("accounts").addSnapshotListener { snap, err ->
            if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
            scope.launch {
                var dirtyDetected = false
                var appliedCount = 0
                val dao = localDb.accountDao()
                snap.documentChanges.forEach { change ->
                    val doc = change.document
                    val docId = doc.id
                    val remote = runCatching { doc.toObject(AccountEntity::class.java) }.getOrNull()
                    val local = dao.getAccountById(docId)
                    val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                        localExists = local != null,
                        localIsSynced = local?.isSynced ?: true,
                        localIsDeleted = local?.isDeleted ?: false,
                        localUpdatedAtMs = local?.updatedAt ?: 0L,
                        remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                        remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                            .takeIf { it > 0L } ?: (remote?.updatedAt ?: 0L)
                    )
                    when (decision) {
                        SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                            dao.insert(remote.copy(isSynced = true))
                            appliedCount++
                        }
                        SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                            dao.deleteById(docId)
                            appliedCount++
                        }
                        SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                        SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                    }
                }
                if (dirtyDetected) triggerPendingUpload(appCtx)
                if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.ACCOUNTS, appliedCount)
            }
        }
        activeRegistrations.add(reg)
    }

    private fun attachCommitmentsListener(
        appCtx: Context,
        localDb: AppDatabase,
        userRef: DocumentReference
    ) {
        val reg = userRef.collection("commitments").addSnapshotListener { snap, err ->
            if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
            scope.launch {
                var dirtyDetected = false
                var appliedCount = 0
                val dao = localDb.commitmentDao()
                snap.documentChanges.forEach { change ->
                    val doc = change.document
                    val docId = doc.id
                    val remote = runCatching { doc.toObject(CommitmentEntity::class.java) }.getOrNull()
                    val local = dao.getCommitmentById(docId)
                    val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                        localExists = local != null,
                        localIsSynced = local?.isSynced ?: true,
                        localIsDeleted = local?.isDeleted ?: false,
                        localUpdatedAtMs = local?.timestamp ?: 0L,
                        remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                        remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                            .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                    )
                    when (decision) {
                        SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                            dao.insertCommitment(remote.copy(isSynced = true))
                            appliedCount++
                        }
                        SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                            dao.deleteById(docId)
                            appliedCount++
                        }
                        SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                        SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                    }
                }
                if (dirtyDetected) triggerPendingUpload(appCtx)
                if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.COMMITMENTS, appliedCount)
            }
        }
        activeRegistrations.add(reg)
    }

    private fun attachSettingsListeners(
        appCtx: Context,
        userRef: DocumentReference,
        businessType: String
    ) {
        val docIds = listOf(businessType, "business_info").distinct()
        docIds.forEach { docId ->
            val reg = userRef.collection("settings").document(docId).addSnapshotListener { snap, err ->
                if (err != null || snap == null || !snap.exists()) return@addSnapshotListener
                runCatching {
                    val data = snap.data ?: return@runCatching
                    val pendingKeys = PendingSettingsSyncStore.getPendingKeys(appCtx, docId)
                    val prefs = appCtx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                    val existingAll = prefs.all
                    val editor = prefs.edit()
                    var changed = false

                    data.forEach { (key, value) ->
                        if (key == "business_type" || key.startsWith("sync") || key in pendingKeys) return@forEach
                        val existing = existingAll[key]
                        when (value) {
                            is String -> {
                                if ((existing == null || existing is String) && existing != value) {
                                    editor.putString(key, value)
                                    changed = true
                                }
                                if (key == "business_name" && "${businessType}_name" !in pendingKeys) {
                                    val existingBizName = existingAll["${businessType}_name"]
                                    if ((existingBizName == null || existingBizName is String) && existingBizName != value) {
                                        editor.putString("${businessType}_name", value)
                                        changed = true
                                    }
                                }
                            }
                            is Boolean -> {
                                if ((existing == null || existing is Boolean) && existing != value) {
                                    editor.putBoolean(key, value)
                                    changed = true
                                }
                            }
                            is Number -> {
                                when (existing) {
                                    is Float -> {
                                        val floatVal = value.toFloat()
                                        if (existing != floatVal) {
                                            editor.putFloat(key, floatVal)
                                            changed = true
                                        }
                                    }
                                    is Int -> {
                                        val intVal = value.toInt()
                                        if (existing != intVal) {
                                            editor.putInt(key, intVal)
                                            changed = true
                                        }
                                    }
                                    is Long -> {
                                        val longVal = value.toLong()
                                        if (existing != longVal) {
                                            editor.putLong(key, longVal)
                                            changed = true
                                        }
                                    }
                                    null -> {
                                        if (value is Double || value is Float) {
                                            editor.putFloat(key, value.toFloat())
                                        } else {
                                            editor.putLong(key, value.toLong())
                                        }
                                        changed = true
                                    }
                                    // Si existía como String u otro tipo incompatible, no pisar su tipo para evitar ClassCastException en lectores
                                }
                            }
                        }
                    }

                    if (changed) {
                        editor.apply()
                        emitDomainEvent(appCtx, SyncDomain.SETTINGS, 1)
                    }
                    if (pendingKeys.isNotEmpty()) {
                        triggerPendingUpload(appCtx)
                    }
                }.onFailure { e ->
                    Log.w(TAG, "Error aplicando settings/$docId en tiempo real: ${e.message}")
                }
            }
            activeRegistrations.add(reg)
        }
    }

    // =========================================================================
    // MÓDULO PRODUCTOS / COMERCIO (10 COLECCIONES)
    // =========================================================================

    private fun attachProductsListeners(
        appCtx: Context,
        localDb: AppDatabase,
        userRef: DocumentReference
    ) {
        // 1. inventory
        activeRegistrations.add(
            userRef.collection("inventory").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.productDao()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(ProductEntity::class.java) }.getOrNull()
                        val local = dao.getProductById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                val policy = com.gomezmart.app.util.ProductMarketplacePolicy
                                var remoteSlots = policy.readSlots(remote)
                                if (remoteSlots.none { it.url.isNotBlank() }) {
                                    // Documento solo con el campo aditivo `photoUrls`.
                                    val listUrls = policy.extractPhotoUrlsFromDocument(doc)
                                    if (listUrls.isNotEmpty()) {
                                        remoteSlots = listUrls.mapIndexed { i, u ->
                                            com.gomezmart.app.util.ProductMarketplacePolicy.PhotoSlot(path = remoteSlots.getOrNull(i)?.path.orEmpty(), url = u)
                                        }
                                    }
                                }
                                val localSlots = local?.let { policy.readSlots(it) }.orEmpty()
                                val merged = policy.mergeRemoteSlotsWithLocal(remoteSlots, localSlots) { path ->
                                    policy.localPathExists(path)
                                }
                                policy.writeSlots(remote, merged)
                                remote.cardAspectRatio = com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat
                                    .fromCode(doc.getString("cardAspectRatio") ?: remote.cardAspectRatio).code
                                remote.marketplaceEligible = com.gomezmart.app.util.ProductMarketplacePolicy.evaluateEntity(remote).isPublishedInMarketplace
                                remote.isSynced = true
                                dao.insert(remote)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                dao.deleteById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.INVENTORY, appliedCount)
                }
            }
        )

        // 2. sales (ADDED + MODIFIED + REMOVED sin límite destructivo de 24h)
        activeRegistrations.add(
            userRef.collection("sales").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.saleDao()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(SaleEntity::class.java) }.getOrNull()
                        val local = dao.getSaleById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.timestamp ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                remote.isSynced = true
                                dao.insert(remote)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                dao.deleteById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.SALES, appliedCount)
                }
            }
        )

        // 3. expenses
        activeRegistrations.add(
            userRef.collection("expenses").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.expenseDao()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(ExpenseEntity::class.java) }.getOrNull()
                        val local = dao.getExpenseById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.fecha ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.fecha ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                remote.isSynced = true
                                dao.insert(remote)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                dao.deleteById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.EXPENSES, appliedCount)
                }
            }
        )

        // 4. debtors
        activeRegistrations.add(
            userRef.collection("debtors").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.debtorDao()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(DebtorEntity::class.java) }.getOrNull()
                        val local = dao.getDebtorById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.ultimaActualizacion ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.ultimaActualizacion ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                remote.isSynced = true
                                dao.insertDebtor(remote)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                dao.deleteDebtorById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.DEBTORS, appliedCount)
                }
            }
        )

        // 5. debt_details
        activeRegistrations.add(
            userRef.collection("debt_details").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.debtorDao()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(DebtDetailEntity::class.java) }.getOrNull()
                        val local = dao.getDebtDetailById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.fecha ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.fecha ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                remote.isSynced = true
                                dao.insertDebtDetail(remote)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                dao.deleteDebtDetailById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.DEBTORS, appliedCount)
                }
            }
        )

        // 6. customers
        activeRegistrations.add(
            userRef.collection("customers").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.customerDao()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(CustomerEntity::class.java) }.getOrNull()
                        val local = dao.getCustomerById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.fechaRegistro ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.fechaRegistro ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                remote.isSynced = true
                                dao.insert(remote)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                dao.deleteById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.CUSTOMERS, appliedCount)
                }
            }
        )

        // 7. providers
        activeRegistrations.add(
            userRef.collection("providers").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.providerDao()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(ProviderEntity::class.java) }.getOrNull()
                        val local = dao.getProviderById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                remote.isSynced = true
                                dao.insert(remote)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                dao.deleteById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.PROVIDERS, appliedCount)
                }
            }
        )

        // 8. movement_logs
        activeRegistrations.add(
            userRef.collection("movement_logs").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.movementLogDao()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(MovementLogEntity::class.java) }.getOrNull()
                        val local = dao.getLogById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.timestamp ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                remote.isSynced = true
                                dao.insert(remote)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                dao.deleteById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.MOVEMENTS, appliedCount)
                }
            }
        )

        // 9. cash_sessions
        activeRegistrations.add(
            userRef.collection("cash_sessions").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.cashDao()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val remote = runCatching { doc.toObject(CashSessionEntity::class.java) }.getOrNull()
                        val sessionId = remote?.id ?: doc.id.toIntOrNull() ?: return@forEach
                        val local = dao.getSessionById(sessionId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.endTime ?: local?.startTime ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.endTime ?: remote?.startTime ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                remote.isSynced = true
                                dao.insert(remote)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                dao.deleteById(sessionId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.CASH, appliedCount)
                }
            }
        )

        // 10. business_debts
        activeRegistrations.add(
            userRef.collection("business_debts").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.businessDebtDao()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(BusinessDebtEntity::class.java) }.getOrNull()
                        val local = dao.getById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.timestamp ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                remote.isSynced = true
                                dao.insert(remote)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                dao.deleteById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.BUSINESS_DEBTS, appliedCount)
                }
            }
        )
    }

    // =========================================================================
    // MÓDULO HOTEL (8 COLECCIONES COMPLETAS)
    // =========================================================================

    private fun attachHotelListeners(
        appCtx: Context,
        localDb: AppDatabase,
        userRef: DocumentReference
    ) {
        val hotelDao = localDb.hotelDao()
        val toolDao = localDb.hotelToolDao()

        // 1. hotel_rooms
        activeRegistrations.add(
            userRef.collection("hotel_rooms").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelRoomEntity::class.java) }.getOrNull()
                        val local = hotelDao.getRoomById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.lastCleaned ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.lastCleaned ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertRoom(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                hotelDao.deleteRoomHard(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.HOTEL, appliedCount)
                }
            }
        )

        // 2. hotel_bookings
        activeRegistrations.add(
            userRef.collection("hotel_bookings").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelBookingEntity::class.java) }.getOrNull()
                        val local = hotelDao.getBookingById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.timestamp ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertBooking(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                hotelDao.deleteBookingHard(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.HOTEL, appliedCount)
                }
            }
        )

        // 3. hotel_clients
        activeRegistrations.add(
            userRef.collection("hotel_clients").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelClientEntity::class.java) }.getOrNull()
                        val local = hotelDao.getClientById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.updatedAt ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.updatedAt ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertClient(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                hotelDao.deleteClientHard(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.HOTEL, appliedCount)
                }
            }
        )

        // 4. hotel_charges
        activeRegistrations.add(
            userRef.collection("hotel_charges").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelChargeEntity::class.java) }.getOrNull()
                        val local = hotelDao.getChargeById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.timestamp ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertCharge(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                hotelDao.deleteChargeHard(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.HOTEL, appliedCount)
                }
            }
        )

        // 5. hotel_payments
        activeRegistrations.add(
            userRef.collection("hotel_payments").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelPaymentEntity::class.java) }.getOrNull()
                        val local = hotelDao.getPaymentById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.timestamp ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertPayment(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                hotelDao.deletePaymentHard(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.HOTEL, appliedCount)
                }
            }
        )

        // 6. hotel_maintenance
        activeRegistrations.add(
            userRef.collection("hotel_maintenance").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelMaintenanceEntity::class.java) }.getOrNull()
                        val local = hotelDao.getMaintenanceById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.timestamp ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertMaintenanceReport(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                hotelDao.deleteMaintenanceHard(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.HOTEL, appliedCount)
                }
            }
        )

        // 7. hotel_layouts (+ legado hotel_room_layouts)
        listOf("hotel_layouts", "hotel_room_layouts").forEach { collName ->
            activeRegistrations.add(
                userRef.collection(collName).addSnapshotListener { snap, err ->
                    if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                    scope.launch {
                        var dirtyDetected = false
                        var appliedCount = 0
                        snap.documentChanges.forEach { change ->
                            val doc = change.document
                            val docId = doc.id
                            val remote = runCatching { doc.toObject(HotelRoomLayoutEntity::class.java) }.getOrNull()
                            val local = hotelDao.getLayoutById(docId)
                            val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                                localExists = local != null,
                                localIsSynced = local?.isSynced ?: true,
                                localIsDeleted = local?.isDeleted ?: false,
                                localUpdatedAtMs = 0L,
                                remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                                remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                            )
                            when (decision) {
                                SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                    hotelDao.insertLayout(remote.copy(isSynced = true))
                                    appliedCount++
                                }
                                SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                    hotelDao.deleteLayoutHard(docId)
                                    appliedCount++
                                }
                                SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                                SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                            }
                        }
                        if (dirtyDetected) triggerPendingUpload(appCtx)
                        if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.HOTEL, appliedCount)
                    }
                }
            )
        }

        // 8. hotel_tools
        activeRegistrations.add(
            userRef.collection("hotel_tools").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelToolEntity::class.java) }.getOrNull()
                        val local = toolDao.getToolById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.registrationDate ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.registrationDate ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                toolDao.insertTool(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                toolDao.deleteToolHard(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.HOTEL, appliedCount)
                }
            }
        )
    }

    // =========================================================================
    // MÓDULO PRÉSTAMOS (6 COLECCIONES UNIFICADAS)
    // =========================================================================

    private fun attachLoansListeners(
        appCtx: Context,
        localDb: AppDatabase,
        userRef: DocumentReference
    ) {
        val loanDao = localDb.loanDao()

        // 1. loan_clients
        activeRegistrations.add(
            userRef.collection("loan_clients").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val toUpsert = mutableListOf<LoanClientEntity>()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(LoanClientEntity::class.java) }.getOrNull()
                        val local = loanDao.getClientById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                toUpsert.add(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                loanDao.deleteClientById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (toUpsert.isNotEmpty()) loanDao.insertClients(toUpsert)
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.LOANS, appliedCount)
                }
            }
        )

        // 2. loans (conservando origen de fondos local si está dirty)
        activeRegistrations.add(
            userRef.collection("loans").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val toUpsert = mutableListOf<LoanEntity>()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(LoanEntity::class.java) }.getOrNull()
                        val local = loanDao.getLoanById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.createdAt ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.createdAt ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                toUpsert.add(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                loanDao.deleteLoanById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (toUpsert.isNotEmpty()) loanDao.insertLoans(toUpsert)
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.LOANS, appliedCount)
                }
            }
        )

        // 3. loan_installments
        activeRegistrations.add(
            userRef.collection("loan_installments").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val toUpsert = mutableListOf<LoanInstallmentEntity>()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(LoanInstallmentEntity::class.java) }.getOrNull()
                        val local = loanDao.getInstallmentById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                toUpsert.add(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                loanDao.deleteInstallmentById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (toUpsert.isNotEmpty()) {
                        loanDao.insertInstallments(toUpsert)
                        scheduleDebouncedLoansSanitize(loanDao)
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.LOANS, appliedCount)
                }
            }
        )

        // 4. loan_payments
        activeRegistrations.add(
            userRef.collection("loan_payments").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    val toUpsert = mutableListOf<LoanPaymentEntity>()
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(LoanPaymentEntity::class.java) }.getOrNull()
                        val local = loanDao.getPaymentById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.timestamp ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                toUpsert.add(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                loanDao.deletePaymentById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (toUpsert.isNotEmpty()) loanDao.insertPayments(toUpsert)
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.LOANS, appliedCount)
                }
            }
        )

        // 5. loan_expenses + loan_expenses_system (unificado para compatibilidad total)
        listOf("loan_expenses", "loan_expenses_system").forEach { collName ->
            activeRegistrations.add(
                userRef.collection(collName).addSnapshotListener { snap, err ->
                    if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                    scope.launch {
                        var dirtyDetected = false
                        var appliedCount = 0
                        snap.documentChanges.forEach { change ->
                            val doc = change.document
                            val docId = doc.id
                            val remote = runCatching { doc.toObject(LoanExpenseEntity::class.java) }.getOrNull()
                            val local = loanDao.getExpenseById(docId)
                            val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                                localExists = local != null,
                                localIsSynced = local?.isSynced ?: true,
                                localIsDeleted = local?.isDeleted ?: false,
                                localUpdatedAtMs = local?.timestamp ?: 0L,
                                remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                                remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                    .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                            )
                            when (decision) {
                                SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                    loanDao.insertExpense(remote.copy(isSynced = true))
                                    appliedCount++
                                }
                                SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                    loanDao.deleteExpenseById(docId)
                                    appliedCount++
                                }
                                SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                                SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                            }
                        }
                        if (dirtyDetected) triggerPendingUpload(appCtx)
                        if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.LOANS, appliedCount)
                    }
                }
            )
        }

        // 6. loan_budgets
        activeRegistrations.add(
            userRef.collection("loan_budgets").addSnapshotListener { snap, err ->
                if (err != null || snap == null || snap.documentChanges.isEmpty()) return@addSnapshotListener
                scope.launch {
                    var dirtyDetected = false
                    var appliedCount = 0
                    snap.documentChanges.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(LoanBudgetEntity::class.java) }.getOrNull()
                        val local = loanDao.getBudgetById(docId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.timestamp ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT))
                                .takeIf { it > 0L } ?: (remote?.timestamp ?: 0L)
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                loanDao.insertBudget(remote.copy(isSynced = true))
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                                loanDao.deleteBudgetById(docId)
                                appliedCount++
                            }
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                            SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                        }
                    }
                    if (dirtyDetected) triggerPendingUpload(appCtx)
                    if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.LOANS, appliedCount)
                }
            }
        )
    }

    // =========================================================================
    // HELPERS
    // =========================================================================

    private fun scheduleDebouncedLoansSanitize(loanDao: LoanDao) {
        sanitizeLoansJob?.cancel()
        sanitizeLoansJob = scope.launch {
            delay(800L)
            try {
                loanDao.sanitizeAllLoans()
            } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("BusinessSync", e, "sanitizeAllLoans falló") }
        }
    }

    @Volatile
    private var lastPendingUploadTriggerAtMs: Long = 0L

    private fun triggerPendingUpload(appCtx: Context) {
        if (!NetworkConnectivityMonitor.isCurrentlyOnlineValidated(appCtx)) return
        val now = System.currentTimeMillis()
        if (now - lastPendingUploadTriggerAtMs < 3_000L) return
        lastPendingUploadTriggerAtMs = now
        try {
            SyncManager(appCtx).scheduleOfflineSync(immediate = false)
        } catch (_: Exception) {}
    }

    private fun emitDomainEvent(appCtx: Context, domain: SyncDomain, count: Int) {
        _events.tryEmit(SyncDomainEvent(domain, count))
        try {
            val intent = Intent(ACTION_REALTIME_SYNC_UPDATED).apply {
                setPackage(appCtx.packageName)
                putExtra(EXTRA_SYNC_DOMAIN, domain.name)
            }
            appCtx.sendBroadcast(intent)
        } catch (_: Exception) {}
    }

    private fun isGuestOrUnauthenticated(appCtx: Context): Boolean {
        val user = try { FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        if (user == null || user.isAnonymous) return true
        return false
    }

    private fun getEffectiveUserId(appCtx: Context): String? {
        return try {
            val prefs = appCtx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            val isCollaborator = prefs.getBoolean("is_collaborator_mode", false)
            if (isCollaborator) {
                prefs.getString("collaborator_owner_id", null)?.takeIf { it.isNotBlank() }
            } else {
                FirebaseAuth.getInstance().currentUser?.uid
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun normalizeBusinessType(raw: String?): String {
        return when (raw?.trim()?.uppercase()) {
            "HOTEL" -> "HOTEL"
            "LOANS" -> "LOANS"
            else -> "PRODUCTS"
        }
    }
}
