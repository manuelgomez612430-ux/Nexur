package com.gomezmart.app.data

import android.content.Context
import android.util.Log
import com.gomezmart.app.util.CanonicalUserIdentityResolver
import com.gomezmart.app.util.UserDeduplicationHelper
import com.gomezmart.app.util.UserPlanVisualHelper
import com.gomezmart.app.util.UserProfileSyncHelper
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Source
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.util.Locale

/**
 * Repositorio Offline-First del directorio global de usuarios (Canonical SSOT).
 *
 * Arquitectura:
 * - Fuente única de verdad (SSOT) remota: colección `user_directory` mantenida por backend.
 * - Fuente única de verdad local para UI: Room (`directory_users`) -> render en 0ms.
 * - Reconciliación por diferencia de conjuntos (Set-Diff): cada snapshot fresco del servidor
 *   poda automáticamente en Room cualquier UID fantasma/eliminado que ya no exista en `user_directory`.
 * - Búsqueda directa en servidor por prefijo o `@username` exacto.
 */
object UserDirectoryRepository {

    private const val TAG = "UserDirectoryRepo"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncLock = Any()

    private var directoryReg: ListenerRegistration? = null
    private var activeRefCount = 0

    fun observeDirectory(context: Context, excludeUid: String): Flow<List<DirectoryUserEntity>> {
        return AppDatabase.getDatabase(context.applicationContext)
            .directoryUserDao()
            .observeAllUsers(excludeUid)
    }

    // --- Sincronización por cambios (costos) ---
    // Antes se escuchaba `user_directory` completo: cada apertura de Chats o Buscar usuarios leía a TODOS
    // los usuarios de la app. Ahora Room guarda el directorio y solo se piden los documentos cambiados
    // desde la última vez (`updatedAt > cursor`). Una carga completa cada pocos días (o al deslizar para
    // refrescar) poda las cuentas eliminadas.
    private const val SYNC_PREFS = "user_directory_sync"
    private const val KEY_CURSOR = "cursor"
    private const val KEY_LAST_FULL = "last_full_at"
    /** Margen por diferencias de reloj (algunas versiones de la app escriben `updatedAt` con su reloj). */
    private const val CURSOR_OVERLAP_MS = 10L * 60 * 1000

    private fun syncPrefs(appCtx: Context) =
        appCtx.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE)

    private fun needsFullRefresh(appCtx: Context): Boolean {
        val prefs = syncPrefs(appCtx)
        return UserDirectorySyncPolicy.needsFullRefresh(
            lastFullAt = prefs.getLong(KEY_LAST_FULL, 0L),
            cursor = prefs.getLong(KEY_CURSOR, 0L),
            now = System.currentTimeMillis()
        )
    }

    /**
     * Deslizar para refrescar en Buscar usuarios: recarga completa solo si la última fue hace más de
     * 15 minutos; si no, no lee nada (el listener de cambios ya mantiene Room al día).
     */
    suspend fun refreshFromServerIfAllowed(context: Context): Int {
        val appCtx = context.applicationContext
        val lastFull = syncPrefs(appCtx).getLong(KEY_LAST_FULL, 0L)
        if (!UserDirectorySyncPolicy.allowManualFullRefresh(lastFull, System.currentTimeMillis())) return 0
        return forceRefreshFromServer(appCtx)
    }

    /** Avanza el cursor sin pasar del reloj local (un `updatedAt` adelantado haría perder cambios). */
    private fun advanceCursor(appCtx: Context, docs: List<DocumentSnapshot>) {
        val maxTs = docs.maxOfOrNull { (it.get("updatedAt") as? Number)?.toLong() ?: 0L } ?: return
        val safeTs = minOf(maxTs, System.currentTimeMillis())
        val prefs = syncPrefs(appCtx)
        synchronized(syncLock) {
            if (safeTs > prefs.getLong(KEY_CURSOR, 0L)) prefs.edit().putLong(KEY_CURSOR, safeTs).apply()
        }
    }

    /** Borra los datos de sincronización (p. ej. al cerrar sesión) para que la próxima vez se haga una carga completa. */
    fun resetSyncState(context: Context) {
        syncPrefs(context.applicationContext).edit().clear().apply()
    }

    /**
     * Inicia la sincronización en tiempo real desde `user_directory` (SSOT) hacia Room,
     * con conteo de referencias. Solo escucha los documentos que cambiaron desde la última vez.
     */
    fun startRealtimeSync(context: Context): ListenerRegistration {
        val appCtx = context.applicationContext
        val db = FirebaseFirestore.getInstance()
        val dao = AppDatabase.getDatabase(appCtx).directoryUserDao()

        synchronized(syncLock) {
            if (directoryReg == null) {
                directoryReg = startDeltaListener(appCtx, db, dao)
            }
            activeRefCount++
        }

        var released = false
        return ListenerRegistration {
            synchronized(syncLock) {
                if (released) return@synchronized
                released = true
                activeRefCount = (activeRefCount - 1).coerceAtLeast(0)
                if (activeRefCount == 0) {
                    directoryReg?.remove()
                    directoryReg = null
                }
            }
        }
    }

    /**
     * Si toca, primero una carga completa (con poda); después un listener solo sobre los cambios.
     * Un documento que sale del resultado (`REMOVED`) es una cuenta eliminada del directorio.
     */
    private fun startDeltaListener(
        appCtx: Context,
        db: FirebaseFirestore,
        dao: DirectoryUserDao
    ): ListenerRegistration {
        val inner = java.util.concurrent.atomic.AtomicReference<ListenerRegistration?>(null)
        val stopped = java.util.concurrent.atomic.AtomicBoolean(false)

        val job = scope.launch {
            // Room vacío con cursor guardado (datos borrados a medias): también carga completa.
            if (needsFullRefresh(appCtx) || runCatching { dao.getAllUids().isEmpty() }.getOrDefault(true)) {
                forceRefreshFromServer(appCtx)
            }
            if (stopped.get()) return@launch
            val since = (syncPrefs(appCtx).getLong(KEY_CURSOR, 0L) - CURSOR_OVERLAP_MS).coerceAtLeast(0L)
            val reg = db.collection("user_directory")
                .whereGreaterThan("updatedAt", since)
                .addSnapshotListener { snap, err ->
                    if (err != null || snap == null) {
                        if (err != null) Log.w(TAG, "user_directory listener: ${err.message}")
                        return@addSnapshotListener
                    }
                    val isFromCache = snap.metadata.isFromCache
                    val changed = mutableListOf<DocumentSnapshot>()
                    val removedUids = mutableListOf<String>()
                    for (change in snap.documentChanges) {
                        if (change.type == com.google.firebase.firestore.DocumentChange.Type.REMOVED) {
                            removedUids.add(change.document.id)
                        } else {
                            changed.add(change.document)
                        }
                    }
                    if (changed.isEmpty() && removedUids.isEmpty()) return@addSnapshotListener
                    scope.launch {
                        if (changed.isNotEmpty()) {
                            reconcileFullDirectorySnapshot(appCtx, dao, changed, pruneMissing = false)
                        }
                        if (!isFromCache) {
                            removedUids.forEach { dao.deleteByUid(it) }
                            advanceCursor(appCtx, changed)
                        }
                    }
                }
            inner.set(reg)
            if (stopped.get()) inner.getAndSet(null)?.remove()
        }

        return ListenerRegistration {
            stopped.set(true)
            job.cancel()
            inner.getAndSet(null)?.remove()
        }
    }

    /**
     * Fuerza una recarga fresca desde el servidor (`user_directory`) y purga en Room
     * cualquier UID obsoleto/fantasma mediante set-diff.
     */
    suspend fun forceRefreshFromServer(context: Context): Int {
        val appCtx = context.applicationContext
        val db = FirebaseFirestore.getInstance()
        val dao = AppDatabase.getDatabase(appCtx).directoryUserDao()
        return try {
            val dirSnap = try {
                db.collection("user_directory").get(Source.SERVER).await()
            } catch (_: Exception) {
                db.collection("user_directory").get().await()
            }
            if (!dirSnap.metadata.isFromCache) {
                syncPrefs(appCtx).edit().putLong(KEY_LAST_FULL, System.currentTimeMillis()).apply()
                advanceCursor(appCtx, dirSnap.documents)
            }
            reconcileFullDirectorySnapshot(appCtx, dao, dirSnap.documents, pruneMissing = !dirSnap.metadata.isFromCache)
        } catch (e: Exception) {
            Log.w(TAG, "forceRefresh user_directory fallo: ${e.message}")
            0
        }
    }

    /**
     * Búsqueda directa en servidor sobre `user_directory` por `@username` exacto o por `searchPrefixes`.
     */
    suspend fun searchDirectOnServer(context: Context, rawQuery: String) {
        val trimmed = rawQuery.trim()
        if (trimmed.length < 2) return
        val appCtx = context.applicationContext
        val db = FirebaseFirestore.getInstance()
        val dao = AppDatabase.getDatabase(appCtx).directoryUserDao()

        val found = mutableListOf<DirectoryUserEntity>()

        // 1. Búsqueda directa por handle `@username`
        if (trimmed.startsWith("@")) {
            val cleanHandle = trimmed.removePrefix("@").lowercase(Locale.ROOT).trim()
            if (cleanHandle.length >= 2) {
                try {
                    val exactSnap = db.collection("user_directory")
                        .whereEqualTo("username", cleanHandle)
                        .limit(5)
                        .get()
                        .await()
                    exactSnap.documents.forEach { doc ->
                        mapDocumentToEntity(doc, dao.getByUid(doc.id))?.let { found.add(it) }
                    }
                } catch (_: Exception) {}

                try {
                    val handlePrefixSnap = db.collection("user_directory")
                        .whereArrayContains("searchPrefixes", cleanHandle.take(12))
                        .limit(20)
                        .get()
                        .await()
                    handlePrefixSnap.documents.forEach { doc ->
                        mapDocumentToEntity(doc, dao.getByUid(doc.id))?.let { found.add(it) }
                    }
                } catch (_: Exception) {}
            }
        } else {
            // 2. Búsqueda por prefijo normalizado (nombre, negocio o handle)
            val normalizedQuery = UserProfileSyncHelper.normalizeForSearch(trimmed)
            if (normalizedQuery.isNotEmpty()) {
                try {
                    val prefixSnap = db.collection("user_directory")
                        .whereArrayContains("searchPrefixes", normalizedQuery.take(12))
                        .limit(30)
                        .get()
                        .await()
                    prefixSnap.documents.forEach { doc ->
                        mapDocumentToEntity(doc, dao.getByUid(doc.id))?.let { found.add(it) }
                    }
                } catch (_: Exception) {}
            }
        }

        val activeOnly = found.filter { !it.isBanned && it.accountStatus == "ACTIVE" }
        if (activeOnly.isNotEmpty()) {
            dao.upsertAll(activeOnly)
        }
    }

    /**
     * Actualiza metadatos de un contacto conocido SOLO si ya existe en el directorio activo de Room.
     * Esto evita que UIDs antiguos o fantasma procedentes de chats locales o subcolecciones legacy
     * vuelvan a inyectar cuentas eliminadas en el directorio global.
     */
    suspend fun upsertKnownContact(
        context: Context,
        uid: String,
        name: String,
        photoUrl: String? = null,
        businessTitle: String? = null,
        businessLogoUrl: String? = null,
        email: String? = null,
        phone: String? = null
    ) {
        if (uid.isBlank() || name.isBlank()) return
        val dao = AppDatabase.getDatabase(context.applicationContext).directoryUserDao()
        val existing = dao.getByUid(uid) ?: return
        if (existing.isBanned || existing.accountStatus != "ACTIVE") return

        val cleanName = UserDeduplicationHelper.cleanDisplayName(name)
        val mergedName = when {
            CanonicalUserIdentityResolver.isUsablePersonName(existing.displayName) -> existing.displayName
            CanonicalUserIdentityResolver.isUsablePersonName(cleanName) -> cleanName
            else -> existing.displayName.ifBlank { cleanName }
        }
        val mergedTitle = when {
            !businessTitle.isNullOrBlank() && !businessTitle.equals("Comprador", ignoreCase = true) -> businessTitle
            existing.businessTitle.isNotBlank() -> existing.businessTitle
            else -> "Comprador"
        }
        dao.upsert(
            existing.copy(
                displayName = mergedName,
                nameNormalized = UserProfileSyncHelper.normalizeForSearch(mergedName),
                photoUrl = photoUrl?.takeIf { it.isNotBlank() } ?: existing.photoUrl,
                businessTitle = mergedTitle,
                businessLogoUrl = businessLogoUrl?.takeIf { it.isNotBlank() } ?: existing.businessLogoUrl,
                isBusiness = UserProfileSyncHelper.isBusinessTitle(mergedTitle),
                email = "",
                phone = "",
                updatedAt = maxOf(existing.updatedAt, System.currentTimeMillis())
            )
        )
    }

    /**
     * Consulta rápida de nombre canónico desde la caché local SSOT (`directory_users`) para evitar
     * que nombres efímeros/obsoletos de `chat_inbox` sobrescriban identidades ya reconciliadas.
     */
    suspend fun getCanonicalNameIfPresent(context: Context, uid: String): String? {
        if (uid.isBlank()) return null
        val existing = runCatching {
            AppDatabase.getDatabase(context.applicationContext).directoryUserDao().getByUid(uid)
        }.getOrNull() ?: return null
        if (existing.isBanned || existing.accountStatus != "ACTIVE") return null
        return existing.displayName.takeIf { CanonicalUserIdentityResolver.isUsablePersonName(it) }
    }

    /**
     * Puente SSOT Local: propaga identidades canónicas actualizadas en `directory_users`
     * hacia las filas correspondientes en `ChatDatabase.local_chats` del usuario autenticado.
     */
    private suspend fun syncDirectoryEntitiesToLocalChats(
        appCtx: Context,
        entities: List<DirectoryUserEntity>
    ) {
        if (entities.isEmpty()) return
        val ownerUid = runCatching { FirebaseAuth.getInstance().currentUser?.uid }.getOrNull().orEmpty()
        if (ownerUid.isBlank()) return
        try {
            val chatDao = ChatDatabase.getInstance(appCtx).chatDao()
            val activeChatOtherUids = chatDao.getAllChatsForOwner(ownerUid)
                .map { it.otherUid }
                .filter { it.isNotBlank() }
                .toSet()
            if (activeChatOtherUids.isEmpty()) return

            val now = System.currentTimeMillis()
            for (entity in entities) {
                if (entity.uid !in activeChatOtherUids) continue
                val resolvedPlan = UserPlanVisualHelper.resolveFromLocalCache(
                    rawPlanTier = entity.planTier,
                    planExpiresAt = entity.planExpiresAt,
                    rawVerificationStatus = entity.verificationStatus,
                    rawIsVerified = entity.isVerified
                )
                chatDao.updateOtherCanonicalIdentity(
                    ownerUid = ownerUid,
                    otherUid = entity.uid,
                    name = entity.displayName,
                    photo = entity.photoUrl,
                    title = entity.businessTitle.ifBlank { "Comprador" },
                    bizLogo = entity.businessLogoUrl,
                    username = entity.username,
                    accountStatus = entity.accountStatus.ifBlank { "ACTIVE" },
                    mergedIntoUid = entity.mergedIntoUid,
                    planTier = resolvedPlan.planTier.rawCode,
                    planExpiresAt = resolvedPlan.planExpiresAt,
                    isVerified = resolvedPlan.isOfficiallyVerified,
                    now = now
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "syncDirectoryEntitiesToLocalChats omitido: ${e.message}")
        }
    }

    /**
     * Reconcilia un snapshot completo de `user_directory` contra Room:
     * 1. Inserta/actualiza todas las cuentas ACTIVE no suspendidas.
     * 2. Propaga la identidad canónica hacia `ChatDatabase.local_chats` (puente SSOT local).
     * 3. Si `pruneMissing == true` (snapshot confirmado del servidor), elimina de Room cualquier UID
     *    que ya no forme parte del conjunto activo (set-diff), eliminando fantasmas inmediatamente.
     */
    private suspend fun reconcileFullDirectorySnapshot(
        appCtx: Context,
        dao: DirectoryUserDao,
        docs: List<DocumentSnapshot>,
        pruneMissing: Boolean
    ): Int {
        val activeEntities = mutableListOf<DirectoryUserEntity>()
        val inactiveUids = mutableListOf<String>()

        for (doc in docs) {
            val uid = doc.id
            if (uid.isBlank()) continue
            val existing = dao.getByUid(uid)
            val entity = mapDocumentToEntity(doc, existing)
            if (entity == null || entity.isBanned || entity.accountStatus != "ACTIVE") {
                inactiveUids.add(uid)
            } else {
                activeEntities.add(entity)
            }
        }

        if (activeEntities.isNotEmpty()) {
            dao.upsertAll(activeEntities)
            syncDirectoryEntitiesToLocalChats(appCtx, activeEntities)
        }
        for (uid in inactiveUids) {
            dao.deleteByUid(uid)
        }

        if (pruneMissing) {
            val activeUidSet = activeEntities.map { it.uid }.toSet()
            if (activeUidSet.isEmpty()) {
                dao.clearAll()
            } else {
                val cachedUids = dao.getAllUids()
                val staleUids = cachedUids.filter { it !in activeUidSet }
                if (staleUids.isNotEmpty()) {
                    // Borrado seguro en lotes para evitar límite de parámetros SQLite
                    staleUids.forEach { staleUid -> dao.deleteByUid(staleUid) }
                    Log.i(TAG, "Set-diff Room: purgados ${staleUids.size} UIDs obsoletos/fantasma")
                }
            }
        }

        // Enriquecimiento retrocompatible: si algún documento de `user_directory` aún no tiene
        // `publicPlanTier` proyectado por Cloud Functions, leer su estado real de plan/verificación desde `users/{uid}`.
        val uidsMissingProjectedPlan = docs.mapNotNull { doc ->
            val uid = doc.id
            if (uid.isBlank() || uid in inactiveUids) return@mapNotNull null
            val hasProjectedPlan = doc.contains("publicPlanTier") || doc.contains("verificationStatus")
            if (!hasProjectedPlan) uid else null
        }
        if (uidsMissingProjectedPlan.isNotEmpty()) {
            scope.launch {
                hydratePlanAndVerificationFromUsers(dao, uidsMissingProjectedPlan)
            }
        }

        return activeEntities.size
    }

    private suspend fun hydratePlanAndVerificationFromUsers(
        dao: DirectoryUserDao,
        uids: List<String>
    ) {
        val db = FirebaseFirestore.getInstance()
        val now = System.currentTimeMillis()
        uids.distinct().chunked(10).forEach { chunk ->
            try {
                val snap = db.collection("users")
                    .whereIn(FieldPath.documentId(), chunk)
                    .get()
                    .await()
                for (doc in snap.documents) {
                    val state = UserPlanVisualHelper.resolveFromDocument(doc, now)
                    dao.updatePlanAndVerification(
                        uid = doc.id,
                        planTier = state.planTier.rawCode,
                        planExpiresAt = state.planExpiresAt,
                        verificationStatus = state.verificationStatus.rawCode,
                        isVerified = state.isOfficiallyVerified,
                        now = now
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "hydratePlanAndVerificationFromUsers falló para lote: ${e.message}")
            }
        }
    }

    private fun mapDocumentToEntity(
        doc: DocumentSnapshot,
        existing: DirectoryUserEntity?
    ): DirectoryUserEntity? {
        val uid = doc.id
        if (uid.isBlank()) return null

        val isBanned = (doc.getBoolean("is_banned") == true) || (doc.getBoolean("isBanned") == true)
        val rawStatus = doc.getString("accountStatus")?.uppercase(Locale.ROOT)?.trim().orEmpty()
        val accountStatus = rawStatus.ifBlank { "ACTIVE" }
        val mergedIntoUid = doc.getString("mergedIntoUid")?.trim().orEmpty()

        val cleaned = CanonicalUserIdentityResolver.resolveFromDirectoryDocument(doc)
        val displayName = when {
            cleaned.isNotBlank() -> cleaned
            !existing?.displayName.isNullOrBlank() -> existing.displayName
            else -> return null
        }

        val username = doc.getString("username")
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.removePrefix("@")
            ?.takeIf { it.isNotBlank() }
            ?: existing?.username.orEmpty()

        val docPhoto = doc.getString("photoUrl")
            ?: doc.getString("profilePhoto")
            ?: doc.getString("user_photo_url")
            ?: doc.getString("photo")
            ?: ""
        val photoUrl = docPhoto.ifBlank { existing?.photoUrl.orEmpty() }

        val docTitle = (doc.getString("roleLabel") ?: doc.getString("businessTitle"))?.trim().orEmpty()
        val docAccountRole = doc.getString("accountRole")?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val resolvedAccountRole = when (docAccountRole) {
            "BUSINESS_OWNER", "COLLABORATOR", "BUYER" -> docAccountRole
            else -> if (UserProfileSyncHelper.isBusinessTitle(docTitle)) "BUSINESS_OWNER" else "BUYER"
        }
        val businessTitle = when {
            // Si el backend/documento ya declara rol canónico explícito (incluyendo degradación legítima a BUYER), respetarlo
            resolvedAccountRole == "BUYER" -> "Comprador"
            docTitle.isNotBlank() -> docTitle
            existing != null && existing.businessTitle.isNotBlank() -> existing.businessTitle
            else -> "Comprador"
        }

        val docBizLogo = doc.getString("businessLogoUrl")
            ?: doc.getString("logoUrl")
            ?: doc.getString("business_logo_url")
            ?: ""
        val primaryBusinessOnline = doc.getBoolean("primaryBusinessOnline") ?: false
        val primaryBusinessType = doc.getString("primaryBusinessType")?.trim()?.uppercase(Locale.ROOT).orEmpty()
            .takeIf { it in setOf("PRODUCTS", "HOTEL", "LOANS") }
            .orEmpty()
        val primaryBusinessName = doc.getString("primaryBusinessName")?.trim().orEmpty()
        val primaryBusinessOwnerUid = doc.getString("primaryBusinessOwnerUid")?.trim().orEmpty()
            .ifBlank { if (primaryBusinessOnline && resolvedAccountRole == "BUSINESS_OWNER") uid else "" }
        val publishedStoresCount = (doc.get("publishedStoresCount") as? Number)?.toInt()
            ?: if (primaryBusinessOnline) 1 else 0
        val businessLogoUrl = if (resolvedAccountRole == "BUYER" || !primaryBusinessOnline) {
            ""
        } else {
            docBizLogo.ifBlank { existing?.businessLogoUrl.orEmpty() }
        }

        val allowDir = doc.getBoolean("allowDirectorySearch") ?: existing?.allowDirectorySearch ?: true
        val shareContact = doc.getBoolean("shareContactWithFriends") ?: existing?.shareContactWithFriends ?: false
        val privacy = doc.getString("messagePrivacy")?.takeIf { it.isNotBlank() }
            ?: existing?.messagePrivacy
            ?: "EVERYONE_WITH_REQUEST"
        val hasProjectedPlan = doc.contains("publicPlanTier") ||
            doc.contains("courtesy_plan_tier") ||
            doc.contains("subscription_tier") ||
            doc.contains("verificationStatus")
        val resolvedIdentity = if (hasProjectedPlan) {
            UserPlanVisualHelper.resolveFromDocument(doc)
        } else {
            UserPlanVisualHelper.resolveFromLocalCache(
                rawPlanTier = existing?.planTier,
                planExpiresAt = existing?.planExpiresAt ?: 0L,
                rawVerificationStatus = existing?.verificationStatus,
                rawIsVerified = doc.getBoolean("isVerified") ?: existing?.isVerified ?: false
            )
        }
        val lastActiveAt = (doc.get("lastActiveAt") as? Number)?.toLong() ?: existing?.lastActiveAt ?: 0L
        val docUpdatedAt = (doc.get("updatedAt") as? Number)?.toLong() ?: System.currentTimeMillis()

        return DirectoryUserEntity(
            uid = uid,
            displayName = displayName,
            nameNormalized = UserProfileSyncHelper.normalizeForSearch(displayName),
            username = username,
            photoUrl = photoUrl,
            accountRole = resolvedAccountRole,
            businessTitle = businessTitle,
            businessLogoUrl = businessLogoUrl,
            primaryBusinessType = if (primaryBusinessOnline) primaryBusinessType else "",
            primaryBusinessName = if (primaryBusinessOnline) primaryBusinessName else "",
            primaryBusinessOnline = primaryBusinessOnline && primaryBusinessType.isNotEmpty(),
            primaryBusinessOwnerUid = if (primaryBusinessOnline) primaryBusinessOwnerUid else "",
            publishedStoresCount = if (primaryBusinessOnline) publishedStoresCount.coerceAtLeast(1) else 0,
            isBusiness = doc.getBoolean("isBusiness") ?: (resolvedAccountRole != "BUYER"),
            email = "",
            phone = "",
            allowDirectorySearch = allowDir,
            shareContactWithFriends = shareContact,
            messagePrivacy = privacy,
            isBanned = isBanned,
            accountStatus = accountStatus,
            mergedIntoUid = mergedIntoUid,
            isVerified = resolvedIdentity.isOfficiallyVerified,
            planTier = resolvedIdentity.planTier.rawCode,
            planExpiresAt = resolvedIdentity.planExpiresAt,
            verificationStatus = resolvedIdentity.verificationStatus.rawCode,
            lastActiveAt = lastActiveAt,
            updatedAt = maxOf(docUpdatedAt, existing?.updatedAt ?: 0L)
        )
    }
}
