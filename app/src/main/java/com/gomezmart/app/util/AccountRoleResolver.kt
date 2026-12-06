package com.gomezmart.app.util

import android.content.Context
import android.graphics.Color
import android.util.Log
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Motor único de Gobernanza de Roles Canónicos de Usuario (Single Source of Truth - Android).
 *
 * Reglas (v3 - Opción A):
 * 1. Promoción por negocio publicado en el Mercado:
 *    Una cuenta recibe `BUSINESS_OWNER` y `roleLabel = "Dueño de <Nombre>"` ÚNICAMENTE cuando
 *    posee al menos un negocio con nombre real en `users/{uid}/settings/{PRODUCTS|HOTEL|LOANS}`
 *    que esté publicado (`is_online == true`) y no suspendido (`is_banned != true`).
 * 2. Gestión privada / borrador / tienda pausada (Opción A):
 *    Mientras un negocio se usa en privado, está en borrador o pausado (`is_online = false`),
 *    el rol público es `BUYER` (`"Comprador"`, salvo que sea colaborador activo) y se oculta
 *    el enlace público de tienda. Al volver a publicar, recupera automáticamente `"Dueño de <Nombre>"`.
 * 3. Prioridad estricta:
 *    `BUSINESS_OWNER` (publicado) > `COLLABORATOR` (en `users/{uid}/memberships`) > `BUYER` (`"Comprador"`).
 * 4. Protección contra tiendas vacías:
 *    Expone `primaryBusinessType`, `primaryBusinessName`, `primaryBusinessOnline`,
 *    `primaryBusinessOwnerUid` y `publishedStoresCount` para abrir el rubro exacto.
 */
object AccountRoleResolver {

    private const val TAG = "AccountRoleResolver"

    const val PREF_ACCOUNT_ROLE = "canonical_account_role"
    const val PREF_ROLE_LABEL = "canonical_role_label"
    const val PREF_ROLE_SHORT_LABEL = "canonical_role_short_label"
    const val PREF_PRIMARY_BIZ_TYPE = "canonical_primary_biz_type"
    const val PREF_PRIMARY_BIZ_NAME = "canonical_primary_biz_name"
    const val PREF_PRIMARY_BIZ_LOGO = "canonical_primary_biz_logo"
    const val PREF_PRIMARY_BIZ_ONLINE = "canonical_primary_biz_online"
    const val PREF_PRIMARY_BIZ_OWNER_UID = "canonical_primary_biz_owner_uid"
    const val PREF_PUBLISHED_STORES_COUNT = "canonical_published_stores_count"
    const val PREF_PRIVATE_BIZ_COUNT = "canonical_private_biz_count"
    const val PREF_PREFERRED_BIZ_TYPE = "canonical_preferred_biz_type"
    const val PREF_OWNED_COUNT = "canonical_owned_biz_count"
    const val PREF_COLLAB_COUNT = "canonical_collab_count"
    const val PREF_ROLE_UPDATED_AT = "canonical_role_updated_at"

    val VALID_BUSINESS_TYPES = setOf("PRODUCTS", "HOTEL", "LOANS")
    private val BUSINESS_TYPE_PRIORITY = mapOf("HOTEL" to 0, "PRODUCTS" to 1, "LOANS" to 2)

    private val lastCloudSyncByUid = ConcurrentHashMap<String, Long>()
    private const val CLOUD_RECOMPUTE_COOLDOWN_MS = 60_000L

    enum class AccountRole(
        val wireValue: String,
        val shortLabel: String,
        val icon: String
    ) {
        BUYER("BUYER", "COMPRADOR", "🛒"),
        COLLABORATOR("COLLABORATOR", "COLABORADOR", "🤝"),
        BUSINESS_OWNER("BUSINESS_OWNER", "DUEÑO DE NEGOCIO", "👑");

        companion object {
            fun fromWire(raw: String?): AccountRole? {
                return when (raw?.trim()?.uppercase(Locale.ROOT)) {
                    "BUSINESS_OWNER" -> BUSINESS_OWNER
                    "COLLABORATOR" -> COLLABORATOR
                    "BUYER" -> BUYER
                    else -> null
                }
            }
        }
    }

    data class OwnedBusinessSummary(
        val businessType: String,
        val name: String,
        val logoUrl: String = "",
        val isOnline: Boolean = false,
        val isBanned: Boolean = false
    )

    data class CollabBusinessSummary(
        val ownerId: String,
        val businessType: String,
        val businessName: String,
        val role: String = "COLABORADOR",
        val logoUrl: String = "",
        val isOnline: Boolean = false,
        val isBanned: Boolean = false
    )

    data class CanonicalRoleSnapshot(
        val accountRole: AccountRole,
        val roleLabel: String,
        val roleShortLabel: String,
        val primaryBusinessType: String = "",
        val primaryBusinessName: String = "",
        val primaryBusinessLogoUrl: String = "",
        val primaryBusinessOnline: Boolean = false,
        val primaryBusinessOwnerUid: String = "",
        val publishedStoresCount: Int = 0,
        val ownedBusinessCount: Int = 0,
        val privateBusinessCount: Int = 0,
        val activeCollabCount: Int = 0,
        val updatedAt: Long = System.currentTimeMillis()
    ) {
        val isBusiness: Boolean get() = accountRole != AccountRole.BUYER
        val hasPublishedStore: Boolean get() = primaryBusinessOnline && primaryBusinessType.isNotBlank()
        val icon: String get() = accountRole.icon
        val badgeText: String get() = "${accountRole.icon} ${roleLabel.uppercase(Locale.ROOT)}"
    }

    data class RoleVisualStyle(
        val backgroundColor: Int,
        val textColor: Int,
        val strokeColor: Int
    )

    fun clearThrottleCache() {
        lastCloudSyncByUid.clear()
    }

    fun isMeaningfulBusinessName(raw: String?): Boolean {
        val clean = raw?.trim().orEmpty()
        if (clean.length < 2) return false
        val lower = clean.lowercase(Locale.ROOT)
        return lower !in setOf(
            "mi negocio",
            "negocio",
            "sin nombre",
            "nombre del negocio",
            "sistema de tienda",
            "sistema de préstamos",
            "sistema de prestamos",
            "sistema de hospedaje",
            "tienda de productos",
            "hospedaje y hotel",
            "hospedaje y turismo",
            "servicios de préstamos",
            "servicios de prestamos",
            "mi tienda",
            "tienda gomezmart"
        )
    }

    fun normalizeBusinessType(rawType: String?, fallbackDocId: String = ""): String {
        val candidate = rawType?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (candidate in VALID_BUSINESS_TYPES) return candidate
        val fallback = fallbackDocId.trim().uppercase(Locale.ROOT)
        if (fallback in VALID_BUSINESS_TYPES) return fallback
        return ""
    }

    /**
     * Motor puro y determinista de resolución de rol (100% espejo de `functions/roleGovernance.js` v3).
     * Regla Opción A: solo un negocio con nombre real Y publicado (`isOnline && !isBanned`)
     * promueve la cuenta a `BUSINESS_OWNER`. Negocios en gestión privada/borrador o pausados
     * mantienen el rol público como `BUYER` (o `COLLABORATOR` si colabora en otro negocio).
     */
    fun resolveCanonicalRole(
        ownedBusinesses: List<OwnedBusinessSummary>,
        collaborations: List<CollabBusinessSummary> = emptyList(),
        preferredBusinessType: String = "",
        uid: String = "",
        now: Long = System.currentTimeMillis()
    ): CanonicalRoleSnapshot {
        val validOwned = ownedBusinesses
            .filter { normalizeBusinessType(it.businessType).isNotEmpty() && isMeaningfulBusinessName(it.name) }
            .distinctBy { normalizeBusinessType(it.businessType) }
            .sortedWith(
                compareByDescending<OwnedBusinessSummary> { it.isOnline && !it.isBanned }
                    .thenBy { BUSINESS_TYPE_PRIORITY[normalizeBusinessType(it.businessType)] ?: 99 }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )

        val publishedOwned = validOwned.filter { it.isOnline && !it.isBanned }
        val privateOwnedCount = validOwned.count { !it.isOnline && !it.isBanned }
        val preferred = normalizeBusinessType(preferredBusinessType)

        if (publishedOwned.isNotEmpty()) {
            val primary = publishedOwned.firstOrNull { normalizeBusinessType(it.businessType) == preferred }
                ?: publishedOwned.first()

            val cleanName = primary.name.trim()
            val label = "Dueño de $cleanName"
            return CanonicalRoleSnapshot(
                accountRole = AccountRole.BUSINESS_OWNER,
                roleLabel = label,
                roleShortLabel = AccountRole.BUSINESS_OWNER.shortLabel,
                primaryBusinessType = normalizeBusinessType(primary.businessType),
                primaryBusinessName = cleanName,
                primaryBusinessLogoUrl = primary.logoUrl.trim(),
                primaryBusinessOnline = true,
                primaryBusinessOwnerUid = uid.trim(),
                publishedStoresCount = publishedOwned.size,
                ownedBusinessCount = validOwned.size,
                privateBusinessCount = privateOwnedCount,
                activeCollabCount = collaborations.size,
                updatedAt = now
            )
        }

        val validCollabs = collaborations
            .distinctBy {
                "${it.ownerId}|${normalizeBusinessType(it.businessType, "HOTEL")}|${it.businessName.trim().lowercase(Locale.ROOT)}"
            }
            .sortedByDescending { it.isOnline && !it.isBanned }

        if (validCollabs.isNotEmpty()) {
            val primaryCollab = validCollabs.first()
            val collabBizName = primaryCollab.businessName.trim().ifBlank { "Negocio" }
            val hasPublishedCollabStore = primaryCollab.isOnline && !primaryCollab.isBanned && primaryCollab.ownerId.isNotBlank()
            val publishedCollabCount = validCollabs.count { it.isOnline && !it.isBanned && it.ownerId.isNotBlank() }
            val label = "Colaborador en $collabBizName"
            return CanonicalRoleSnapshot(
                accountRole = AccountRole.COLLABORATOR,
                roleLabel = label,
                roleShortLabel = AccountRole.COLLABORATOR.shortLabel,
                primaryBusinessType = if (hasPublishedCollabStore) normalizeBusinessType(primaryCollab.businessType, "HOTEL") else "",
                primaryBusinessName = collabBizName,
                primaryBusinessLogoUrl = if (hasPublishedCollabStore) primaryCollab.logoUrl.trim() else "",
                primaryBusinessOnline = hasPublishedCollabStore,
                primaryBusinessOwnerUid = if (hasPublishedCollabStore) primaryCollab.ownerId.trim() else "",
                publishedStoresCount = publishedCollabCount,
                ownedBusinessCount = validOwned.size,
                privateBusinessCount = privateOwnedCount,
                activeCollabCount = validCollabs.size,
                updatedAt = now
            )
        }

        return CanonicalRoleSnapshot(
            accountRole = AccountRole.BUYER,
            roleLabel = "Comprador",
            roleShortLabel = AccountRole.BUYER.shortLabel,
            primaryBusinessType = "",
            primaryBusinessName = "",
            primaryBusinessLogoUrl = "",
            primaryBusinessOnline = false,
            primaryBusinessOwnerUid = "",
            publishedStoresCount = 0,
            ownedBusinessCount = validOwned.size,
            privateBusinessCount = privateOwnedCount,
            activeCollabCount = 0,
            updatedAt = now
        )
    }

    fun getVisualStyle(role: AccountRole): RoleVisualStyle {
        return when (role) {
            AccountRole.BUSINESS_OWNER -> RoleVisualStyle(
                backgroundColor = Color.parseColor("#FEF3C7"),
                textColor = Color.parseColor("#B45309"),
                strokeColor = Color.parseColor("#F59E0B")
            )
            AccountRole.COLLABORATOR -> RoleVisualStyle(
                backgroundColor = Color.parseColor("#EDE9FE"),
                textColor = Color.parseColor("#6D28D9"),
                strokeColor = Color.parseColor("#8B5CF6")
            )
            AccountRole.BUYER -> RoleVisualStyle(
                backgroundColor = Color.parseColor("#ECFDF5"),
                textColor = Color.parseColor("#047857"),
                strokeColor = Color.parseColor("#10B981")
            )
        }
    }

    fun inferRoleFromTitle(title: String?): AccountRole {
        val t = title.orEmpty().trim()
        return when {
            t.contains("Dueño", ignoreCase = true) ||
                t.contains("Gestor", ignoreCase = true) ||
                t.contains("Titular", ignoreCase = true) ||
                t.contains("Gestionando", ignoreCase = true) -> AccountRole.BUSINESS_OWNER
            t.contains("Colaborador", ignoreCase = true) -> AccountRole.COLLABORATOR
            else -> AccountRole.BUYER
        }
    }

    /**
     * Lee el rol canónico cacheado localmente en `AppPrefs`.
     * Si aún no ha sido migrado, construye un snapshot coherente desde las preferencias locales
     * sin perder nunca el negocio real del usuario.
     */
    fun readCachedRole(context: Context): CanonicalRoleSnapshot {
        val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val cachedRole = AccountRole.fromWire(appPrefs.getString(PREF_ACCOUNT_ROLE, null))
        val cachedLabel = appPrefs.getString(PREF_ROLE_LABEL, null)?.trim().orEmpty()

        if (cachedRole != null && cachedLabel.isNotBlank()) {
            return CanonicalRoleSnapshot(
                accountRole = cachedRole,
                roleLabel = cachedLabel,
                roleShortLabel = appPrefs.getString(PREF_ROLE_SHORT_LABEL, cachedRole.shortLabel) ?: cachedRole.shortLabel,
                primaryBusinessType = appPrefs.getString(PREF_PRIMARY_BIZ_TYPE, "") ?: "",
                primaryBusinessName = appPrefs.getString(PREF_PRIMARY_BIZ_NAME, "") ?: "",
                primaryBusinessLogoUrl = appPrefs.getString(PREF_PRIMARY_BIZ_LOGO, "") ?: "",
                primaryBusinessOnline = appPrefs.getBoolean(PREF_PRIMARY_BIZ_ONLINE, false),
                primaryBusinessOwnerUid = appPrefs.getString(PREF_PRIMARY_BIZ_OWNER_UID, "") ?: "",
                publishedStoresCount = appPrefs.getInt(PREF_PUBLISHED_STORES_COUNT, if (appPrefs.getBoolean(PREF_PRIMARY_BIZ_ONLINE, false)) 1 else 0),
                ownedBusinessCount = appPrefs.getInt(PREF_OWNED_COUNT, if (cachedRole == AccountRole.BUSINESS_OWNER) 1 else 0),
                privateBusinessCount = appPrefs.getInt(PREF_PRIVATE_BIZ_COUNT, 0),
                activeCollabCount = appPrefs.getInt(PREF_COLLAB_COUNT, if (cachedRole == AccountRole.COLLABORATOR) 1 else 0),
                updatedAt = appPrefs.getLong(PREF_ROLE_UPDATED_AT, 0L)
            )
        }

        // Migración segura desde preferencias locales previas (si aún no llegó el snapshot de Firestore)
        val bizPrefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val owned = mutableListOf<OwnedBusinessSummary>()
        for (bType in listOf("HOTEL", "PRODUCTS", "LOANS")) {
            val bName = bizPrefs.getString("${bType}_name", null)?.trim().orEmpty()
            if (isMeaningfulBusinessName(bName)) {
                val bLogo = bizPrefs.getString("${bType}_logo_url", null)?.trim().orEmpty()
                val bOnline = bizPrefs.getBoolean("${bType}_is_online", bizPrefs.getBoolean("is_online_store", false))
                owned.add(OwnedBusinessSummary(bType, bName, bLogo, bOnline))
            }
        }
        if (owned.isEmpty()) {
            val activeType = normalizeBusinessType(bizPrefs.getString("business_type", null))
            val fallbackName = bizPrefs.getString("business_name", null)?.trim().orEmpty()
            if (activeType.isNotEmpty() && isMeaningfulBusinessName(fallbackName)) {
                owned.add(
                    OwnedBusinessSummary(
                        businessType = activeType,
                        name = fallbackName,
                        logoUrl = bizPrefs.getString("business_logo_url", null)?.trim().orEmpty(),
                        isOnline = bizPrefs.getBoolean("is_online_store", false)
                    )
                )
            }
        }

        val collabPrefs = context.getSharedPreferences("CollabPermissions", Context.MODE_PRIVATE)
        val collabName = collabPrefs.getString("collab_business_name", null)?.trim().orEmpty()
        val collabs = if (collabName.isNotEmpty()) {
            listOf(
                CollabBusinessSummary(
                    ownerId = bizPrefs.getString("collaborator_owner_id", "") ?: "",
                    businessType = normalizeBusinessType(bizPrefs.getString("business_type", null), "HOTEL"),
                    businessName = collabName,
                    logoUrl = collabPrefs.getString("collab_business_logo", "") ?: ""
                )
            )
        } else {
            emptyList()
        }

        return resolveCanonicalRole(
            ownedBusinesses = owned,
            collaborations = collabs,
            preferredBusinessType = appPrefs.getString(PREF_PREFERRED_BIZ_TYPE, "") ?: ""
        )
    }

    fun cacheRoleLocally(context: Context, snapshot: CanonicalRoleSnapshot) {
        val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        appPrefs.edit().apply {
            putString(PREF_ACCOUNT_ROLE, snapshot.accountRole.wireValue)
            putString(PREF_ROLE_LABEL, snapshot.roleLabel)
            putString(PREF_ROLE_SHORT_LABEL, snapshot.roleShortLabel)
            putString(PREF_PRIMARY_BIZ_TYPE, snapshot.primaryBusinessType)
            putString(PREF_PRIMARY_BIZ_NAME, snapshot.primaryBusinessName)
            putString(PREF_PRIMARY_BIZ_LOGO, snapshot.primaryBusinessLogoUrl)
            putBoolean(PREF_PRIMARY_BIZ_ONLINE, snapshot.primaryBusinessOnline)
            putString(PREF_PRIMARY_BIZ_OWNER_UID, snapshot.primaryBusinessOwnerUid)
            putInt(PREF_PUBLISHED_STORES_COUNT, snapshot.publishedStoresCount)
            putInt(PREF_OWNED_COUNT, snapshot.ownedBusinessCount)
            putInt(PREF_PRIVATE_BIZ_COUNT, snapshot.privateBusinessCount)
            putInt(PREF_COLLAB_COUNT, snapshot.activeCollabCount)
            putLong(PREF_ROLE_UPDATED_AT, snapshot.updatedAt)
            apply()
        }
    }

    /**
     * Hidrata la caché local desde un documento Firestore (`users/{uid}` o `profile/info`).
     * Devuelve el snapshot parseado si el documento contenía información de rol válida.
     */
    fun cacheFromFirestoreDoc(context: Context, doc: DocumentSnapshot?): CanonicalRoleSnapshot? {
        if (doc == null || !doc.exists()) return null
        val wireRole = doc.getString("accountRole")
        val rawTitle = doc.getString("roleLabel") ?: doc.getString("businessTitle")
        val role = AccountRole.fromWire(wireRole) ?: if (!rawTitle.isNullOrBlank()) inferRoleFromTitle(rawTitle) else null
        if (role == null) return null

        val normalizedLabel = when (role) {
            AccountRole.BUSINESS_OWNER -> {
                val pName = doc.getString("primaryBusinessName")?.trim().orEmpty()
                when {
                    pName.isNotBlank() -> "Dueño de $pName"
                    !rawTitle.isNullOrBlank() && rawTitle.startsWith("Gestor de ", ignoreCase = true) ->
                        "Dueño de ${rawTitle.substringAfter("Gestor de ").trim()}"
                    !rawTitle.isNullOrBlank() -> rawTitle.trim()
                    else -> "Dueño de Negocio"
                }
            }
            AccountRole.COLLABORATOR -> {
                val pName = doc.getString("primaryBusinessName")?.trim().orEmpty()
                when {
                    pName.isNotBlank() -> "Colaborador en $pName"
                    !rawTitle.isNullOrBlank() -> rawTitle.trim()
                    else -> "Colaborador"
                }
            }
            AccountRole.BUYER -> "Comprador"
        }

        val isPrimaryOnline = doc.getBoolean("primaryBusinessOnline") ?: (role == AccountRole.BUSINESS_OWNER)
        val snapshot = CanonicalRoleSnapshot(
            accountRole = role,
            roleLabel = normalizedLabel,
            roleShortLabel = doc.getString("roleShortLabel")?.takeIf { it.isNotBlank() } ?: role.shortLabel,
            primaryBusinessType = doc.getString("primaryBusinessType")?.trim().orEmpty(),
            primaryBusinessName = doc.getString("primaryBusinessName")?.trim().orEmpty(),
            primaryBusinessLogoUrl = doc.getString("businessLogoUrl")?.trim().orEmpty(),
            primaryBusinessOnline = isPrimaryOnline,
            primaryBusinessOwnerUid = doc.getString("primaryBusinessOwnerUid")?.trim().orEmpty(),
            publishedStoresCount = (doc.getLong("publishedStoresCount") ?: if (isPrimaryOnline) 1L else 0L).toInt(),
            ownedBusinessCount = (doc.getLong("ownedBusinessCount") ?: if (role == AccountRole.BUSINESS_OWNER) 1L else 0L).toInt(),
            privateBusinessCount = (doc.getLong("privateBusinessCount") ?: 0L).toInt(),
            activeCollabCount = (doc.getLong("activeCollabCount") ?: if (role == AccountRole.COLLABORATOR) 1L else 0L).toInt(),
            updatedAt = doc.getLong("roleUpdatedAt") ?: doc.getLong("updatedAt") ?: System.currentTimeMillis()
        )
        cacheRoleLocally(context, snapshot)
        return snapshot
    }

    /**
     * Consulta la verdad real en Firestore (`users/{uid}/settings/{type}` + `memberships`),
     * resuelve el rol canónico, lo guarda en caché local y lo sincroniza atómicamente a Firestore.
     */
    suspend fun recomputeFromCloudAndPersist(
        context: Context,
        db: FirebaseFirestore,
        uid: String,
        userEmail: String? = null,
        preferredBusinessTypeOverride: String? = null,
        force: Boolean = false
    ): CanonicalRoleSnapshot = withContext(Dispatchers.IO) {
        if (uid.isBlank()) return@withContext readCachedRole(context)

        val now = System.currentTimeMillis()
        val lastRun = lastCloudSyncByUid[uid] ?: 0L
        if (!force && (now - lastRun) < CLOUD_RECOMPUTE_COOLDOWN_MS) {
            return@withContext readCachedRole(context)
        }
        lastCloudSyncByUid[uid] = now

        val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val preferredType = normalizeBusinessType(
            preferredBusinessTypeOverride ?: appPrefs.getString(PREF_PREFERRED_BIZ_TYPE, "")
        )
        if (preferredBusinessTypeOverride != null) {
            appPrefs.edit().putString(PREF_PREFERRED_BIZ_TYPE, preferredType).apply()
        }

        val cleanEmail = userEmail?.trim()?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotBlank() }
            ?: appPrefs.getString("user_email", "")?.trim()?.lowercase(Locale.ROOT).orEmpty()

        val owned = mutableListOf<OwnedBusinessSummary>()
        try {
            val settingsSnap = db.collection("users").document(uid).collection("settings").get().await()
            for (doc in settingsSnap.documents) {
                if (doc.id == "business") continue
                val bType = normalizeBusinessType(doc.getString("business_type"), doc.id)
                if (bType.isEmpty()) continue
                val bName = (doc.getString("business_name")
                    ?: doc.getString("${bType}_name")
                    ?: doc.getString("${doc.id}_name")
                    ?: "").trim()
                if (!isMeaningfulBusinessName(bName)) continue
                val bLogo = (doc.getString("business_logo_url")
                    ?: doc.getString("${bType}_logo_url")
                    ?: doc.getString("logoUrl")
                    ?: "").trim()
                val isOnline = (doc.getBoolean("is_online") == true) ||
                    (doc.getBoolean("is_online_store") == true) ||
                    (doc.getBoolean("${bType}_is_online") == true) ||
                    doc.get("is_online")?.toString().equals("true", ignoreCase = true)
                val isBanned = (doc.getBoolean("is_banned") == true) ||
                    (doc.getBoolean("isBanned") == true) ||
                    doc.get("is_banned")?.toString().equals("true", ignoreCase = true)
                owned.add(OwnedBusinessSummary(bType, bName, bLogo, isOnline && !isBanned, isBanned))
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error leyendo settings/* para $uid: ${e.message}")
            return@withContext readCachedRole(context)
        }

        val collabs = mutableListOf<CollabBusinessSummary>()
        try {
            // Equipos donde trabajo: users/{yo}/memberships (lo escribe solo el servidor).
            run {
                for (m in com.gomezmart.app.team.TeamRepository.loadMyMemberships(db, uid)) {
                    val ownerId = m.ownerUid.trim()
                    if (ownerId == uid) continue
                    val cType = normalizeBusinessType(m.businessType, "HOTEL")
                    var cName = m.businessName.trim()
                    var cLogo = m.logoUrl.trim()
                    var cOnline = false
                    var cBanned = false
                    if (ownerId.isNotBlank() && cType.isNotEmpty()) {
                        try {
                            val ownerSetting = db.collection("users").document(ownerId)
                                .collection("settings").document(cType).get().await()
                            if (ownerSetting.exists()) {
                                val sName = ownerSetting.getString("business_name")?.trim().orEmpty()
                                if (isMeaningfulBusinessName(sName)) cName = sName
                                val sLogo = ownerSetting.getString("business_logo_url")?.trim().orEmpty()
                                if (sLogo.isNotBlank()) cLogo = sLogo
                                cBanned = (ownerSetting.getBoolean("is_banned") == true) ||
                                    ownerSetting.get("is_banned")?.toString().equals("true", ignoreCase = true)
                                cOnline = ((ownerSetting.getBoolean("is_online") == true) ||
                                    ownerSetting.get("is_online")?.toString().equals("true", ignoreCase = true)) &&
                                    !cBanned && isMeaningfulBusinessName(cName)
                            }
                        } catch (_: Exception) {}
                    }
                    collabs.add(
                        CollabBusinessSummary(
                            ownerId = ownerId,
                            businessType = cType,
                            businessName = cName,
                            role = m.roleLabel,
                            logoUrl = cLogo,
                            isOnline = cOnline,
                            isBanned = cBanned
                        )
                    )
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error leyendo equipos de $uid: ${e.message}")
        }

        val resolved = resolveCanonicalRole(
            ownedBusinesses = owned,
            collaborations = collabs,
            preferredBusinessType = preferredType,
            uid = uid,
            now = System.currentTimeMillis()
        )
        cacheRoleLocally(context, resolved)

        val roleFields = mutableMapOf<String, Any>(
            "accountRole" to resolved.accountRole.wireValue,
            "roleLabel" to resolved.roleLabel,
            "roleShortLabel" to resolved.roleShortLabel,
            "primaryBusinessType" to resolved.primaryBusinessType,
            "primaryBusinessName" to resolved.primaryBusinessName,
            "primaryBusinessOnline" to resolved.primaryBusinessOnline,
            "primaryBusinessOwnerUid" to resolved.primaryBusinessOwnerUid,
            "publishedStoresCount" to resolved.publishedStoresCount,
            "ownedBusinessCount" to resolved.ownedBusinessCount,
            "privateBusinessCount" to resolved.privateBusinessCount,
            "activeCollabCount" to resolved.activeCollabCount,
            "isBusiness" to resolved.isBusiness,
            "roleVersion" to 3,
            "roleUpdatedAt" to resolved.updatedAt
        )
        if (preferredBusinessTypeOverride != null) {
            roleFields["preferredBusinessType"] = preferredType
        }

        try {
            UserProfileSyncHelper.updatePartialProfileSafely(
                db = db,
                uid = uid,
                businessTitle = resolved.roleLabel,
                businessLogoUrl = resolved.primaryBusinessLogoUrl,
                allowClearBusinessLogo = true,
                extraFields = roleFields,
                deduplicate = !force,
                awaitCompletion = true
            )
        } catch (e: Exception) {
            Log.w(TAG, "Error persistiendo rol canónico en Firestore: ${e.message}")
        }

        resolved
    }

    /**
     * Construye el mensaje de advertencia claro antes de borrar un negocio individual.
     */
    fun buildDeleteBusinessWarningMessage(
        businessName: String,
        remainingOwnedCount: Int,
        activeCollabCount: Int,
        isCurrentlyPublished: Boolean = true
    ): String {
        val roleWarning = when {
            !isCurrentlyPublished ->
                "Como este negocio estaba en modo privado (sin publicar en el Mercado), tu rol público actual no cambiará."
            remainingOwnedCount > 0 ->
                "Como aún conservas otro negocio publicado, tu rol público se actualizará automáticamente al negocio restante."
            activeCollabCount > 0 ->
                "Como es tu último negocio publicado, perderás el rol público de 'Dueño de $businessName' y tu cuenta pasará a 'Colaborador'."
            else ->
                "⚠️ Al eliminar tu último negocio publicado, perderás el rol público de 'Dueño de $businessName' y tu cuenta volverá automáticamente a 'Comprador' en tu perfil, directorio y chats."
        }
        return "Se eliminarán permanentemente todos los datos en la nube de \"$businessName\" (registros, inventario/habitaciones/préstamos, configuración y colaboradores de este sistema).\n\n" +
            "Tus chats personales y tu cuenta de usuario NO se borrarán.\n\n" +
            roleWarning
    }

    /**
     * Elimina de forma selectiva un único sistema/negocio (`PRODUCTS`, `HOTEL` o `LOANS`) en la nube
     * y en preferencias locales sin borrar otros negocios ni los chats personales, y recalcula
     * inmediatamente el rol canónico de la cuenta.
     */
    suspend fun deleteSingleBusiness(
        context: Context,
        db: FirebaseFirestore,
        uid: String,
        userEmail: String?,
        businessType: String
    ): CanonicalRoleSnapshot = withContext(Dispatchers.IO) {
        val normType = normalizeBusinessType(businessType)
        require(normType.isNotEmpty()) { "Tipo de negocio inválido: $businessType" }

        val syncManager = SyncManager(context)
        val collectionsToDelete = when (normType) {
            "HOTEL" -> listOf(
                "hotel_bookings", "hotel_rooms", "hotel_clients", "hotel_maintenance",
                "hotel_charges", "hotel_payments", "hotel_room_layouts",
                "hotel_tools", "hotel_layouts", "hotel_extra_products", "booking_requests"
            )
            "LOANS" -> listOf(
                "loan_clients", "loans", "loan_installments",
                "loan_payments", "loan_expenses", "loan_budgets"
            )
            else -> listOf(
                "inventory", "products", "sales", "expenses", "logs",
                "movement_logs", "debtors", "providers", "cash_sessions"
            )
        }
        if (normType == "HOTEL") {
            // Las fotos del minibar se ubican leyendo la colección: borrarlas antes que ella.
            syncManager.deleteHotelExtraPhotosFromCloud(uid)
        }
        collectionsToDelete.forEach { col ->
            try {
                syncManager.deleteCollectionFromCloud(col)
            } catch (e: Exception) {
                Log.w(TAG, "Error borrando subcolección $col: ${e.message}")
            }
        }

        // Eliminar el documento settings/{normType} (dispara también onBusinessSettingsWritten en Cloud Functions)
        try {
            db.collection("users").document(uid).collection("settings").document(normType).delete().await()
            if (normType == "PRODUCTS") {
                db.collection("users").document(uid).collection("settings").document("STORE").delete().await()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error borrando settings/$normType: ${e.message}")
        }

        // Limpiar activeModules.{type} = false y campos raíz legados si apuntaban a este rubro
        try {
            AuthBootstrapRepository.markModuleActive(context, db, uid, normType, active = false)
            val rootSnap = db.collection("users").document(uid).get().await()
            val rootType = normalizeBusinessType(
                rootSnap.getString("business_type") ?: rootSnap.getString("businessType")
            )
            if (rootType == normType) {
                db.collection("users").document(uid)
                    .set(
                        mapOf(
                            "business_type" to "",
                            "businessType" to "",
                            "business_name" to ""
                        ),
                        com.google.firebase.firestore.SetOptions.merge()
                    )
                    .await()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error limpiando activeModules/root de $normType: ${e.message}")
        }

        // Sacar del equipo de este negocio a sus colaboradores (lo hace el servidor).
        try {
            val team = db.collection("users").document(uid).collection("team")
                .whereArrayContains("businessTypes", normType).get().await()
            for (doc in team.documents) {
                com.gomezmart.app.team.TeamRepository.removeMember(doc.id, normType)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error quitando el equipo de $normType: ${e.message}")
        }

        // Limpiar preferencias locales del rubro borrado
        val bizPrefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val wasActiveType = normalizeBusinessType(bizPrefs.getString("business_type", "")) == normType
        bizPrefs.edit().apply {
            remove("${normType}_name")
            remove("${normType}_name_styled")
            remove("${normType}_owner_name")
            remove("${normType}_phone")
            remove("${normType}_address")
            remove("${normType}_logo_url")
            remove("${normType}_is_online")
            remove("is_exploring_$normType")
            if (wasActiveType) {
                remove("business_type")
                remove("business_name")
                remove("business_logo_url")
                putBoolean("is_online_store", false)
            }
            apply()
        }

        // Limpiar SIEMPRE las tablas Room específicas del rubro borrado (sin importar si era el activo)
        // preservando intactos chats, mensajes locales y directorio de usuarios.
        try {
            AppDatabase.getDatabase(context).systemMaintenanceDao().clearSingleBusinessTables(normType)
        } catch (_: Exception) {}
        if (normType == "HOTEL") {
            // Fotos locales del minibar (HotelExtraProductsActivity las guarda en files/hotel_extras).
            runCatching { java.io.File(context.filesDir, "hotel_extras").deleteRecursively() }
        }

        AuthBootstrapRepository.clearCache()

        val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val currentPreferred = normalizeBusinessType(appPrefs.getString(PREF_PREFERRED_BIZ_TYPE, ""))
        val nextPreferredOverride = if (currentPreferred == normType) "" else null

        recomputeFromCloudAndPersist(
            context = context,
            db = db,
            uid = uid,
            userEmail = userEmail,
            preferredBusinessTypeOverride = nextPreferredOverride,
            force = true
        )
    }

    /**
     * Reinicia explícitamente el rol local y en Firestore a `BUYER` ("Comprador")
     * cuando el usuario ejecuta "Restaurar Cuenta de Cero" en `DeleteDataOrAccountActivity`.
     */
    suspend fun resetRoleToBuyer(
        context: Context,
        db: FirebaseFirestore,
        uid: String
    ): CanonicalRoleSnapshot = withContext(Dispatchers.IO) {
        val buyerSnapshot = resolveCanonicalRole(emptyList(), emptyList(), "")
        cacheRoleLocally(context, buyerSnapshot)
        context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).edit()
            .remove(PREF_PREFERRED_BIZ_TYPE)
            .apply()

        if (uid.isNotBlank()) {
            val roleFields = mapOf<String, Any>(
                "accountRole" to AccountRole.BUYER.wireValue,
                "roleLabel" to "Comprador",
                "roleShortLabel" to AccountRole.BUYER.shortLabel,
                "primaryBusinessType" to "",
                "primaryBusinessName" to "",
                "primaryBusinessOnline" to false,
                "primaryBusinessOwnerUid" to "",
                "publishedStoresCount" to 0,
                "preferredBusinessType" to "",
                "ownedBusinessCount" to 0,
                "privateBusinessCount" to 0,
                "activeCollabCount" to 0,
                "isBusiness" to false,
                "roleVersion" to 3,
                "roleUpdatedAt" to buyerSnapshot.updatedAt
            )
            try {
                UserProfileSyncHelper.updatePartialProfileSafely(
                    db = db,
                    uid = uid,
                    businessTitle = "Comprador",
                    businessLogoUrl = "",
                    allowClearBusinessLogo = true,
                    extraFields = roleFields,
                    deduplicate = false,
                    awaitCompletion = true
                )
            } catch (e: Exception) {
                Log.w(TAG, "Error reseteando rol a Comprador: ${e.message}")
            }
        }
        buyerSnapshot
    }
}
