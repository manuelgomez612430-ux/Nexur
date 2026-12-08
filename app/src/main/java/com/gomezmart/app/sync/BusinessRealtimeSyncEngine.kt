package com.gomezmart.app.sync

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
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
        attachExpensesListener(appCtx, localDb, userRef)
        attachBusinessDebtsListener(appCtx, localDb, userRef)
        attachSettingsListeners(appCtx, userRef, businessType)

        // 2. Colecciones del módulo activo
        when (businessType) {
            "HOTEL" -> attachHotelListeners(appCtx, localDb, userRef)
            "LOANS" -> attachLoansListeners(appCtx, localDb, userRef)
            else -> attachProductsListeners(appCtx, localDb, userRef)
        }

        // 3. Borrados de otros dispositivos (solo con la sincronización por cambios)
        attachDeletionLogListener(appCtx, localDb, userRef)
    }

    // =========================================================================
    // SINCRONIZACIÓN POR CAMBIOS (costos) — ver DeltaSyncPlanner y functions/businessSync.js
    // =========================================================================

    /** Bandera en `feature_flags` de la configuración remota. Apagada por defecto. */
    private const val DELTA_SYNC_FLAG = "delta_sync"
    private const val DELETIONS_COLLECTION = "sync_deletions"

    private val collectionDispatchers =
        java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CoroutineDispatcher>()

    /** Un hilo lógico por colección: los cambios se aplican en orden y el cursor avanza después. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun serialDispatcher(key: String): kotlinx.coroutines.CoroutineDispatcher =
        collectionDispatchers.getOrPut(key) { Dispatchers.IO.limitedParallelism(1) }

    private fun isDeltaSyncEnabled(appCtx: Context): Boolean =
        com.gomezmart.app.util.AppRemoteConfigGuard.isFeatureEnabled(appCtx, DELTA_SYNC_FLAG, false)

    private fun serverStampMs(doc: DocumentSnapshot): Long = runCatching {
        doc.getTimestamp(SyncCompatibilityPolicy.FIELD_SYNC_SERVER_AT, DocumentSnapshot.ServerTimestampBehavior.NONE)
            ?.toDate()?.time ?: 0L
    }.getOrDefault(0L)

    private fun timestampOf(ms: Long) = Timestamp(java.util.Date(ms))

    /**
     * Escucha una colección del negocio. Con la bandera encendida y un cursor válido, solo pide los documentos
     * con `syncServerAt` posterior al cursor; si no, la colección completa (como siempre).
     * El cursor avanza solo después de aplicar los cambios en Room y con datos confirmados por el servidor.
     */
    private fun listenBusiness(
        appCtx: Context,
        userRef: DocumentReference,
        coll: String,
        handler: suspend (List<DocumentChange>) -> Unit
    ): ListenerRegistration {
        val uid = userRef.id
        val enabled = isDeltaSyncEnabled(appCtx)
        val state = DeltaSyncCursorStore.read(appCtx, uid, coll)
        val isDelta = DeltaSyncPlanner.modeFor(enabled, state.cursorMs, state.lastFullMs, System.currentTimeMillis()) ==
            DeltaSyncPlanner.Mode.DELTA
        val query: Query = if (isDelta) {
            userRef.collection(coll).whereGreaterThan(
                SyncCompatibilityPolicy.FIELD_SYNC_SERVER_AT,
                timestampOf(DeltaSyncPlanner.querySinceMs(state.cursorMs))
            )
        } else {
            userRef.collection(coll)
        }
        val dispatcher = serialDispatcher("$uid|$coll")
        val applyFailed = java.util.concurrent.atomic.AtomicBoolean(false)
        // Mayor hora de servidor vista en esta sesión (también en lo que llegó primero desde la caché): al
        // confirmarse con el servidor, todo eso refleja su estado, así que sirve como cursor.
        val sessionMaxStampMs = java.util.concurrent.atomic.AtomicLong(0L)

        // INCLUDE: también avisa cuando los datos en caché quedan confirmados por el servidor sin cambios
        // (no cuesta lecturas). `documentChanges` sigue excluyendo esos avisos, así que los handlers solo ven
        // cambios reales; el aviso sirve para fijar el cursor de una colección que no cambió.
        return query.addSnapshotListener(MetadataChanges.INCLUDE) { snap, err ->
            if (err != null || snap == null) {
                if (err != null) Log.w(TAG, "Listener $coll: ${err.message}")
                return@addSnapshotListener
            }
            // Con filtro por fecha, REMOVED solo significa "salió del filtro" (p. ej. una escritura local aún sin
            // hora del servidor). Los borrados reales llegan por `sync_deletions`.
            val changes = if (isDelta) {
                snap.documentChanges.filter { it.type != DocumentChange.Type.REMOVED }
            } else {
                snap.documentChanges
            }
            val confirmed = !snap.metadata.isFromCache && !snap.metadata.hasPendingWrites()
            val recordCursor = enabled && confirmed
            if (changes.isEmpty() && !recordCursor) return@addSnapshotListener
            val eventMaxStampMs = changes.maxOfOrNull { serverStampMs(it.document) } ?: 0L
            val maxStampMs = sessionMaxStampMs.accumulateAndGet(eventMaxStampMs) { a, b -> maxOf(a, b) }

            scope.launch(dispatcher) {
                if (changes.isNotEmpty()) {
                    try {
                        handler(changes)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // Un lote no aplicado: el cursor ya no es confiable para esta colección. Se deja de
                        // mover en esta sesión y la próxima vez se carga completa.
                        Log.e(TAG, "Error aplicando cambios de $coll: ${e.message}")
                        applyFailed.set(true)
                        DeltaSyncCursorStore.invalidate(appCtx, uid, coll)
                        return@launch
                    }
                }
                if (recordCursor && !applyFailed.get()) {
                    DeltaSyncCursorStore.recordConfirmedSnapshot(appCtx, uid, coll, maxStampMs, fullLoad = !isDelta)
                }
            }
        }
    }

    /**
     * Borrados hechos en otros dispositivos, para cualquier colección del negocio (también las de otros
     * módulos, para que su cursor siga siendo válido al cambiar de módulo).
     */
    private fun attachDeletionLogListener(appCtx: Context, localDb: AppDatabase, userRef: DocumentReference) {
        if (!isDeltaSyncEnabled(appCtx)) return
        val uid = userRef.id
        val baseCursor = DeltaSyncCursorStore.deletionCursor(appCtx, uid)
        if (baseCursor <= 0L) return // Primera carga: cada colección escucha completa y ve sus borrados.

        val dispatcher = serialDispatcher("$uid|$DELETIONS_COLLECTION")
        val applyFailed = java.util.concurrent.atomic.AtomicBoolean(false)
        val reg = userRef.collection(DELETIONS_COLLECTION)
            .whereGreaterThan(SyncCompatibilityPolicy.FIELD_SYNC_SERVER_AT, timestampOf(DeltaSyncPlanner.querySinceMs(baseCursor)))
            .addSnapshotListener(MetadataChanges.INCLUDE) { snap, err ->
                if (err != null || snap == null) {
                    if (err != null) Log.w(TAG, "Listener $DELETIONS_COLLECTION: ${err.message}")
                    return@addSnapshotListener
                }
                val entries = snap.documentChanges
                    .filter { it.type != DocumentChange.Type.REMOVED }
                    .map { it.document }
                val confirmed = !snap.metadata.isFromCache && !snap.metadata.hasPendingWrites()
                if (entries.isEmpty() && !confirmed) return@addSnapshotListener
                val maxStampMs = entries.maxOfOrNull { serverStampMs(it) } ?: 0L

                scope.launch(dispatcher) {
                    var pending = false
                    val appliedByDomain = mutableMapOf<SyncDomain, Int>()
                    try {
                        for (entry in entries) {
                            val coll = entry.getString("collection").orEmpty()
                            val docId = entry.getString("docId") ?: entry.id.substringAfter("__", "")
                            if (coll.isBlank() || docId.isBlank()) continue
                            val (domain, outcome) = applyRemoteDeletion(localDb, coll, docId) ?: continue
                            when (outcome) {
                                DeletionOutcome.APPLIED -> appliedByDomain[domain] = (appliedByDomain[domain] ?: 0) + 1
                                DeletionOutcome.KEPT_LOCAL_PENDING -> pending = true
                                DeletionOutcome.ABSENT -> Unit
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e(TAG, "Error aplicando borrados remotos: ${e.message}")
                        applyFailed.set(true) // El cursor guardado no avanza: se reintenta la próxima vez.
                        return@launch
                    }
                    if (pending) triggerPendingUpload(appCtx)
                    appliedByDomain.forEach { (domain, count) -> emitDomainEvent(appCtx, domain, count) }
                    if (confirmed && !applyFailed.get()) DeltaSyncCursorStore.recordDeletionCursor(appCtx, uid, baseCursor, maxStampMs)
                }
            }
        activeRegistrations.add(reg)
    }

    private enum class DeletionOutcome { APPLIED, KEPT_LOCAL_PENDING, ABSENT }

    /** Misma regla que los listeners: nunca se borra algo con cambios locales sin subir. */
    private suspend fun <T : Any> deleteIfSynced(
        local: T?,
        isSynced: (T) -> Boolean,
        isDeleted: (T) -> Boolean,
        delete: suspend () -> Unit
    ): DeletionOutcome {
        if (local == null) return DeletionOutcome.ABSENT
        if (isDeleted(local) || !isSynced(local)) return DeletionOutcome.KEPT_LOCAL_PENDING
        delete()
        return DeletionOutcome.APPLIED
    }

    private suspend fun applyRemoteDeletion(
        localDb: AppDatabase,
        coll: String,
        id: String
    ): Pair<SyncDomain, DeletionOutcome>? {
        val hotel by lazy { localDb.hotelDao() }
        val loan by lazy { localDb.loanDao() }
        return when (coll) {
            "accounts" -> localDb.accountDao().let { d ->
                SyncDomain.ACCOUNTS to deleteIfSynced(d.getAccountById(id), { it.isSynced }, { it.isDeleted }) { d.deleteById(id) }
            }
            "commitments" -> localDb.commitmentDao().let { d ->
                SyncDomain.COMMITMENTS to deleteIfSynced(d.getCommitmentById(id), { it.isSynced }, { it.isDeleted }) { d.deleteById(id) }
            }
            "inventory" -> localDb.productDao().let { d ->
                SyncDomain.INVENTORY to deleteIfSynced(d.getProductById(id), { it.isSynced }, { it.isDeleted }) { d.deleteById(id) }
            }
            "sales" -> localDb.saleDao().let { d ->
                SyncDomain.SALES to deleteIfSynced(d.getSaleById(id), { it.isSynced }, { it.isDeleted }) { d.deleteById(id) }
            }
            "expenses" -> localDb.expenseDao().let { d ->
                SyncDomain.EXPENSES to deleteIfSynced(d.getExpenseById(id), { it.isSynced }, { it.isDeleted }) { d.deleteById(id) }
            }
            "debtors" -> localDb.debtorDao().let { d ->
                SyncDomain.DEBTORS to deleteIfSynced(d.getDebtorById(id), { it.isSynced }, { it.isDeleted }) { d.deleteDebtorById(id) }
            }
            "debt_details" -> localDb.debtorDao().let { d ->
                SyncDomain.DEBTORS to deleteIfSynced(d.getDebtDetailById(id), { it.isSynced }, { it.isDeleted }) { d.deleteDebtDetailById(id) }
            }
            "customers" -> localDb.customerDao().let { d ->
                SyncDomain.CUSTOMERS to deleteIfSynced(d.getCustomerById(id), { it.isSynced }, { it.isDeleted }) { d.deleteById(id) }
            }
            "providers" -> localDb.providerDao().let { d ->
                SyncDomain.PROVIDERS to deleteIfSynced(d.getProviderById(id), { it.isSynced }, { it.isDeleted }) { d.deleteById(id) }
            }
            "movement_logs" -> localDb.movementLogDao().let { d ->
                SyncDomain.MOVEMENTS to deleteIfSynced(d.getLogById(id), { it.isSynced }, { it.isDeleted }) { d.deleteById(id) }
            }
            "cash_sessions" -> {
                val sessionId = id.toIntOrNull() ?: return null
                localDb.cashDao().let { d ->
                    SyncDomain.CASH to deleteIfSynced(d.getSessionById(sessionId), { it.isSynced }, { it.isDeleted }) { d.deleteById(sessionId) }
                }
            }
            "business_debts" -> localDb.businessDebtDao().let { d ->
                SyncDomain.BUSINESS_DEBTS to deleteIfSynced(d.getById(id), { it.isSynced }, { it.isDeleted }) { d.deleteById(id) }
            }
            "hotel_rooms" -> SyncDomain.HOTEL to deleteIfSynced(hotel.getRoomById(id), { it.isSynced }, { it.isDeleted }) { hotel.deleteRoomHard(id) }
            "hotel_bookings" -> SyncDomain.HOTEL to deleteIfSynced(hotel.getBookingById(id), { it.isSynced }, { it.isDeleted }) { hotel.deleteBookingHard(id) }
            "hotel_clients" -> SyncDomain.HOTEL to deleteIfSynced(hotel.getClientById(id), { it.isSynced }, { it.isDeleted }) { hotel.deleteClientHard(id) }
            "hotel_charges" -> SyncDomain.HOTEL to deleteIfSynced(hotel.getChargeById(id), { it.isSynced }, { it.isDeleted }) { hotel.deleteChargeHard(id) }
            "hotel_payments" -> SyncDomain.HOTEL to deleteIfSynced(hotel.getPaymentById(id), { it.isSynced }, { it.isDeleted }) { hotel.deletePaymentHard(id) }
            "hotel_maintenance" -> SyncDomain.HOTEL to deleteIfSynced(hotel.getMaintenanceById(id), { it.isSynced }, { it.isDeleted }) { hotel.deleteMaintenanceHard(id) }
            "hotel_layouts", "hotel_room_layouts" ->
                SyncDomain.HOTEL to deleteIfSynced(hotel.getLayoutById(id), { it.isSynced }, { it.isDeleted }) { hotel.deleteLayoutHard(id) }
            "hotel_tools" -> localDb.hotelToolDao().let { d ->
                SyncDomain.HOTEL to deleteIfSynced(d.getToolById(id), { it.isSynced }, { it.isDeleted }) { d.deleteToolHard(id) }
            }
            "hotel_extra_products" -> SyncDomain.HOTEL to deleteIfSynced(hotel.getExtraProductById(id), { it.isSynced }, { it.isDeleted }) { hotel.deleteExtraProductHard(id) }
            "loan_clients" -> SyncDomain.LOANS to deleteIfSynced(loan.getClientById(id), { it.isSynced }, { it.isDeleted }) { loan.deleteClientById(id) }
            "loans" -> SyncDomain.LOANS to deleteIfSynced(loan.getLoanById(id), { it.isSynced }, { it.isDeleted }) { loan.deleteLoanById(id) }
            "loan_installments" -> SyncDomain.LOANS to deleteIfSynced(loan.getInstallmentById(id), { it.isSynced }, { it.isDeleted }) { loan.deleteInstallmentById(id) }
            "loan_payments" -> SyncDomain.LOANS to deleteIfSynced(loan.getPaymentById(id), { it.isSynced }, { it.isDeleted }) { loan.deletePaymentById(id) }
            "loan_expenses", "loan_expenses_system" ->
                SyncDomain.LOANS to deleteIfSynced(loan.getExpenseById(id), { it.isSynced }, { it.isDeleted }) { loan.deleteExpenseById(id) }
            "loan_budgets" -> SyncDomain.LOANS to deleteIfSynced(loan.getBudgetById(id), { it.isSynced }, { it.isDeleted }) { loan.deleteBudgetById(id) }
            else -> null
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
        val reg = listenBusiness(appCtx, userRef, "accounts") { changes ->
                var dirtyDetected = false
                var appliedCount = 0
                val dao = localDb.accountDao()
                changes.forEach { change ->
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
        activeRegistrations.add(reg)
    }

    private fun attachCommitmentsListener(
        appCtx: Context,
        localDb: AppDatabase,
        userRef: DocumentReference
    ) {
        val reg = listenBusiness(appCtx, userRef, "commitments") { changes ->
                var dirtyDetected = false
                var appliedCount = 0
                val dao = localDb.commitmentDao()
                changes.forEach { change ->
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
    // TRANSVERSALES: EXPENSES, BUSINESS_DEBTS
    // =========================================================================

    private fun attachExpensesListener(
        appCtx: Context,
        localDb: AppDatabase,
        userRef: DocumentReference
    ) {
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "expenses") { changes ->
                var dirtyDetected = false
                var appliedCount = 0
                val dao = localDb.expenseDao()
                changes.forEach { change ->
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
        )
    }

    private fun attachBusinessDebtsListener(
        appCtx: Context,
        localDb: AppDatabase,
        userRef: DocumentReference
    ) {
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "business_debts") { changes ->
                var dirtyDetected = false
                var appliedCount = 0
                val dao = localDb.businessDebtDao()
                changes.forEach { change ->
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
        )
    }

    // =========================================================================
    // MÓDULO PRODUCTOS / COMERCIO (8 COLECCIONES)
    // =========================================================================

    private fun attachProductsListeners(
        appCtx: Context,
        localDb: AppDatabase,
        userRef: DocumentReference
    ) {
        // 1. inventory
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "inventory") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.productDao()
                    changes.forEach { change ->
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
        )

        // 2. sales (ADDED + MODIFIED + REMOVED sin límite destructivo de 24h)
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "sales") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.saleDao()
                    changes.forEach { change ->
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
        )

        // 3. debtors
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "debtors") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.debtorDao()
                    changes.forEach { change ->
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
        )

        // 5. debt_details
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "debt_details") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.debtorDao()
                    changes.forEach { change ->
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
        )

        // 6. customers
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "customers") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.customerDao()
                    changes.forEach { change ->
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
        )

        // 7. providers
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "providers") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.providerDao()
                    changes.forEach { change ->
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
        )

        // 8. movement_logs
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "movement_logs") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.movementLogDao()
                    changes.forEach { change ->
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
        )

        // 9. cash_sessions
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "cash_sessions") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val dao = localDb.cashDao()
                    changes.forEach { change ->
                        val doc = change.document
                        val remote = runCatching { doc.toObject(CashSessionEntity::class.java) }.getOrNull()
                        val sessionId = remote?.id?.takeIf { it > 0 } ?: doc.id.toIntOrNull() ?: return@forEach
                        if (remote != null && remote.id <= 0) remote.id = sessionId
                        val local = dao.getSessionById(sessionId)
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = maxOf(local?.updatedAt ?: 0L, local?.endTime ?: local?.startTime ?: 0L),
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
        )
    }

    // =========================================================================
    // MÓDULO HOTEL (9 COLECCIONES COMPLETAS)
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
            listenBusiness(appCtx, userRef, "hotel_rooms") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    changes.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelRoomEntity::class.java) }.getOrNull()
                        val local = hotelDao.getRoomById(docId)
                        val remoteUpdatedAtMs = HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                            syncUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                            remoteUpdatedAt = remote?.updatedAt ?: 0L,
                            fallbackTimestamp = remote?.lastCleaned ?: 0L
                        )
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = HotelSyncConflictHelper.resolveLocalUpdatedAt(local?.updatedAt ?: 0L, local?.lastCleaned ?: 0L),
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = remoteUpdatedAtMs
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                val normalizedRoom = remote.copy(
                                    status = com.gomezmart.app.util.HotelRoomMarketplaceReadiness.normalizeRoomStatus(remote.status),
                                    updatedAt = remoteUpdatedAtMs,
                                    isSynced = true
                                )
                                hotelDao.insertRoom(normalizedRoom)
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
        )

        // 2. hotel_bookings
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "hotel_bookings") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    changes.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelBookingEntity::class.java) }.getOrNull()
                        val local = hotelDao.getBookingById(docId)
                        val remoteUpdatedAtMs = HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                            syncUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                            remoteUpdatedAt = remote?.updatedAt ?: 0L,
                            fallbackTimestamp = remote?.timestamp ?: 0L
                        )
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = HotelSyncConflictHelper.resolveLocalUpdatedAt(local?.updatedAt ?: 0L, local?.timestamp ?: 0L),
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = remoteUpdatedAtMs
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertBooking(remote.copy(updatedAt = remoteUpdatedAtMs, isSynced = true))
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
        )

        // 3. hotel_clients
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "hotel_clients") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    changes.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelClientEntity::class.java) }.getOrNull()
                        val local = hotelDao.getClientById(docId)
                        val remoteUpdatedAtMs = HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                            syncUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                            remoteUpdatedAt = remote?.updatedAt ?: 0L
                        )
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = local?.updatedAt ?: 0L,
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = remoteUpdatedAtMs
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertClient(remote.copy(updatedAt = remoteUpdatedAtMs, isSynced = true))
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
        )

        // 4. hotel_charges
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "hotel_charges") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    changes.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelChargeEntity::class.java) }.getOrNull()
                        val local = hotelDao.getChargeById(docId)
                        val remoteUpdatedAtMs = HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                            syncUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                            remoteUpdatedAt = remote?.updatedAt ?: 0L,
                            fallbackTimestamp = remote?.timestamp ?: 0L
                        )
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = HotelSyncConflictHelper.resolveLocalUpdatedAt(local?.updatedAt ?: 0L, local?.timestamp ?: 0L),
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = remoteUpdatedAtMs
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertCharge(remote.copy(updatedAt = remoteUpdatedAtMs, isSynced = true))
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
        )

        // 5. hotel_payments
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "hotel_payments") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    changes.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelPaymentEntity::class.java) }.getOrNull()
                        val local = hotelDao.getPaymentById(docId)
                        val remoteUpdatedAtMs = HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                            syncUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                            remoteUpdatedAt = remote?.updatedAt ?: 0L,
                            fallbackTimestamp = remote?.timestamp ?: 0L
                        )
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = HotelSyncConflictHelper.resolveLocalUpdatedAt(local?.updatedAt ?: 0L, local?.timestamp ?: 0L),
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = remoteUpdatedAtMs
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertPayment(remote.copy(updatedAt = remoteUpdatedAtMs, isSynced = true))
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
        )

        // 6. hotel_maintenance
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "hotel_maintenance") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    changes.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelMaintenanceEntity::class.java) }.getOrNull()
                        val local = hotelDao.getMaintenanceById(docId)
                        val remoteUpdatedAtMs = HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                            syncUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                            remoteUpdatedAt = remote?.updatedAt ?: 0L,
                            fallbackTimestamp = remote?.timestamp ?: 0L
                        )
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = HotelSyncConflictHelper.resolveLocalUpdatedAt(local?.updatedAt ?: 0L, local?.timestamp ?: 0L),
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = remoteUpdatedAtMs
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                hotelDao.insertMaintenanceReport(remote.copy(updatedAt = remoteUpdatedAtMs, isSynced = true))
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
        )

        // 7. hotel_layouts (+ legado hotel_room_layouts)
        listOf("hotel_layouts", "hotel_room_layouts").forEach { collName ->
            activeRegistrations.add(
                listenBusiness(appCtx, userRef, collName) { changes ->
                        var dirtyDetected = false
                        var appliedCount = 0
                        changes.forEach { change ->
                            val doc = change.document
                            val docId = doc.id
                            val remote = runCatching { doc.toObject(HotelRoomLayoutEntity::class.java) }.getOrNull()
                            val local = hotelDao.getLayoutById(docId)
                            val remoteUpdatedAtMs = HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                                syncUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                                remoteUpdatedAt = remote?.updatedAt ?: 0L
                            )
                            val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                                localExists = local != null,
                                localIsSynced = local?.isSynced ?: true,
                                localIsDeleted = local?.isDeleted ?: false,
                                localUpdatedAtMs = local?.updatedAt ?: 0L,
                                remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                                remoteUpdatedAtMs = remoteUpdatedAtMs
                            )
                            when (decision) {
                                SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                    hotelDao.insertLayout(remote.copy(updatedAt = remoteUpdatedAtMs, isSynced = true))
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
            )
        }

        // 8. hotel_tools
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "hotel_tools") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    changes.forEach { change ->
                        val doc = change.document
                        val docId = doc.id
                        val remote = runCatching { doc.toObject(HotelToolEntity::class.java) }.getOrNull()
                        val local = toolDao.getToolById(docId)
                        val remoteUpdatedAtMs = HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                            syncUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                            remoteUpdatedAt = remote?.updatedAt ?: 0L,
                            fallbackTimestamp = remote?.registrationDate ?: 0L
                        )
                        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                            localExists = local != null,
                            localIsSynced = local?.isSynced ?: true,
                            localIsDeleted = local?.isDeleted ?: false,
                            localUpdatedAtMs = HotelSyncConflictHelper.resolveLocalUpdatedAt(local?.updatedAt ?: 0L, local?.registrationDate ?: 0L),
                            remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                            remoteUpdatedAtMs = remoteUpdatedAtMs
                        )
                        when (decision) {
                            SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                                toolDao.insertTool(remote.copy(updatedAt = remoteUpdatedAtMs, isSynced = true))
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
        )

        // 9. hotel_extra_products
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "hotel_extra_products") { changes ->
                var dirtyDetected = false
                var appliedCount = 0
                changes.forEach { change ->
                    val doc = change.document
                    val docId = doc.id
                    val remote = runCatching { doc.toObject(HotelExtraProductEntity::class.java) }.getOrNull()
                    val local = hotelDao.getExtraProductById(docId)
                    val remoteUpdatedAtMs = HotelSyncConflictHelper.resolveRemoteUpdatedAt(
                        syncUpdatedAtMs = SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(doc.get(SyncCompatibilityPolicy.FIELD_SYNC_UPDATED_AT)),
                        remoteUpdatedAt = remote?.updatedAt ?: 0L
                    )
                    val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
                        localExists = local != null,
                        localIsSynced = local?.isSynced ?: true,
                        localIsDeleted = local?.isDeleted ?: false,
                        localUpdatedAtMs = local?.updatedAt ?: 0L,
                        remoteIsDeleted = change.type == DocumentChange.Type.REMOVED || (remote?.isDeleted == true),
                        remoteUpdatedAtMs = remoteUpdatedAtMs
                    )
                    when (decision) {
                        SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT -> if (remote != null) {
                            hotelDao.insertExtraProduct(remote.copy(updatedAt = remoteUpdatedAtMs, isSynced = true))
                            appliedCount++
                        }
                        SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE -> {
                            hotelDao.deleteExtraProductHard(docId)
                            appliedCount++
                        }
                        SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD,
                        SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE -> dirtyDetected = true
                    }
                }
                if (dirtyDetected) triggerPendingUpload(appCtx)
                if (appliedCount > 0) emitDomainEvent(appCtx, SyncDomain.HOTEL, appliedCount)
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
            listenBusiness(appCtx, userRef, "loan_clients") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val toUpsert = mutableListOf<LoanClientEntity>()
                    changes.forEach { change ->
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
        )

        // 2. loans (conservando origen de fondos local si está dirty)
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "loans") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val toUpsert = mutableListOf<LoanEntity>()
                    changes.forEach { change ->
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
        )

        // 3. loan_installments
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "loan_installments") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val toUpsert = mutableListOf<LoanInstallmentEntity>()
                    changes.forEach { change ->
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
        )

        // 4. loan_payments
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "loan_payments") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    val toUpsert = mutableListOf<LoanPaymentEntity>()
                    changes.forEach { change ->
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
        )

        // 5. loan_expenses + loan_expenses_system (unificado para compatibilidad total)
        listOf("loan_expenses", "loan_expenses_system").forEach { collName ->
            activeRegistrations.add(
                listenBusiness(appCtx, userRef, collName) { changes ->
                        var dirtyDetected = false
                        var appliedCount = 0
                        changes.forEach { change ->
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
            )
        }

        // 6. loan_budgets
        activeRegistrations.add(
            listenBusiness(appCtx, userRef, "loan_budgets") { changes ->
                    var dirtyDetected = false
                    var appliedCount = 0
                    changes.forEach { change ->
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
