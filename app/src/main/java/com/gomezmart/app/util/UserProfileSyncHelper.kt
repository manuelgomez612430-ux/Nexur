package com.gomezmart.app.util

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.tasks.await
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Helper centralizado y no destructivo para publicar o actualizar datos de perfil de forma
 * atómica (`WriteBatch`) en:
 * 1. `users/{uid}` (documento principal, de lectura pública: SIN datos personales)
 * 2. `users/{uid}/profile/info` (compatibilidad legacy, de lectura pública: SIN datos personales)
 * 3. `users/{uid}/private/contact` (correo, teléfono, DNI y dirección: solo el dueño y el servidor)
 * 4. `user_directory/{uid}` (directorio público indexado, solo si `allowDirectorySearch == true`)
 *
 * Garantías de integridad de base de datos:
 * - Jamás sobrescribe campos sensibles/existentes (`name`, `email`, `phone`, `photoUrl`) con cadenas vacías.
 * - Jamás escribe campos reservados de autoridad (`isBanned`, `isVerified`, `accountStatus`, `username`).
 * - Evita escrituras redundantes idénticas en aperturas repetidas de actividades (deduplicación en memoria).
 */
object UserProfileSyncHelper {

    private val lastPartialFingerprints = ConcurrentHashMap<String, String>()

    private val RESERVED_AUTHORITY_KEYS = setOf(
        "is_banned", "isBanned", "ban_reason", "banned_at",
        "is_verified", "isVerified", "isVerifiedOfficial", "is_verified_official",
        "verification_revoked", "verificationStatus", "verification_status",
        "verifiedScope", "verificationRejectionReason",
        "publicPlanTier", "publicPlanExpiresAt",
        "accountStatus", "mergedIntoUid", "username",
        "courtesy_plan_tier", "courtesy_expires_at", "courtesy_message",
        "courtesy_reason", "courtesy_granted_at", "courtesy_granted_by"
    )

    /** Campos personales que solo viven en `users/{uid}/private/contact`. */
    val PII_KEYS = setOf(
        "email", "user_email",
        "phone", "phoneE164", "user_phone",
        "dni", "user_dni",
        "address", "user_address"
    )

    fun clearSyncCache() {
        lastPartialFingerprints.clear()
    }

    fun privateContactRef(db: FirebaseFirestore, uid: String) =
        db.collection("users").document(uid).collection("private").document("contact")

    /** Separa un payload en (datos personales → bóveda privada, resto → documentos públicos). */
    fun splitPii(payload: Map<String, Any>): Pair<Map<String, Any>, Map<String, Any>> {
        val pii = payload.filterKeys { it in PII_KEYS }
        val public = payload.filterKeys { it !in PII_KEYS }
        return pii to public
    }

    /**
     * Primer valor no vacío de `keys` buscando en orden: bóveda privada, profile/info y raíz
     * (las dos últimas solo como respaldo de cuentas aún no migradas).
     */
    fun contactValue(keys: List<String>, vararg sources: Map<String, Any?>?): String? {
        for (src in sources) {
            if (src == null) continue
            for (k in keys) {
                val v = (src[k] as? String)?.trim()
                if (!v.isNullOrEmpty()) return v
            }
        }
        return null
    }

    /** Lee `users/{uid}/private/contact` (mapa vacío si no existe o falla). */
    suspend fun fetchPrivateContact(db: FirebaseFirestore, uid: String): Map<String, Any?> {
        if (uid.isBlank()) return emptyMap()
        return try {
            privateContactRef(db, uid).get().await().data ?: emptyMap()
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /** Escribe en el batch el payload repartido entre documentos públicos y bóveda privada. */
    private fun writeSplit(
        db: FirebaseFirestore,
        batch: com.google.firebase.firestore.WriteBatch,
        uid: String,
        payload: Map<String, Any>,
        now: Long
    ) {
        val (pii, public) = splitPii(payload)
        if (public.keys.any { it != "updatedAt" }) {
            batch.set(db.collection("users").document(uid), public, SetOptions.merge())
            batch.set(
                db.collection("users").document(uid).collection("profile").document("info"),
                public,
                SetOptions.merge()
            )
        }
        if (pii.isNotEmpty()) {
            batch.set(privateContactRef(db, uid), pii + mapOf("uid" to uid, "updatedAt" to now), SetOptions.merge())
        }
    }

    fun normalizeForSearch(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val clean = UserDeduplicationHelper.cleanDisplayName(raw).lowercase(Locale.ROOT)
        val nfd = Normalizer.normalize(clean, Normalizer.Form.NFD)
        return Regex("\\p{InCombiningDiacriticalMarks}+")
            .replace(nfd, "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    fun buildSearchPrefixes(name: String?, email: String? = null, username: String? = null): List<String> {
        val normalized = normalizeForSearch(name)
        val prefixes = LinkedHashSet<String>()

        val words = normalized.split(" ").filter { it.isNotBlank() }
        for (word in words) {
            val maxLen = minOf(word.length, 12)
            for (i in 1..maxLen) {
                prefixes.add(word.substring(0, i))
            }
        }
        if (normalized.isNotEmpty()) {
            val maxFull = minOf(normalized.length, 15)
            for (i in 1..maxFull) {
                prefixes.add(normalized.substring(0, i))
            }
        }
        val handle = username?.trim()?.lowercase(Locale.ROOT)?.removePrefix("@").orEmpty()
        if (handle.length >= 3 && IdentityGovernanceClient.isSafePublicHandle(handle, name)) {
            val maxHandle = minOf(handle.length, 15)
            for (i in 2..maxHandle) {
                prefixes.add(handle.substring(0, i))
            }
        }
        // Privacidad Zero-PII: NUNCA indexar correo ni partes del correo en `searchPrefixes`.
        return prefixes.take(60)
    }

    fun isBusinessTitle(businessTitle: String?): Boolean {
        val t = businessTitle.orEmpty()
        return t.contains("Dueño", ignoreCase = true) ||
            t.contains("Colaborador", ignoreCase = true) ||
            t.contains("Gestionando", ignoreCase = true) ||
            t.contains("Gestor", ignoreCase = true) ||
            t.contains("Titular", ignoreCase = true) ||
            t.contains("Tienda", ignoreCase = true) ||
            t.contains("Negocio", ignoreCase = true)
    }

    /**
     * Construye un mapa seguro de actualización parcial que:
     * - Omite valores `null` o cadenas vacías en campos críticos (`name`, `email`, `phone`, `photoUrl`)
     *   salvo cuando el llamador solicita explícitamente permitir borrado (`allowClearPhone`, `allowClearDni`, etc.).
     * - Elimina automáticamente cualquier clave reservada de moderación/autoridad.
     */
    fun buildSafePartialPayload(
        fullName: String? = null,
        email: String? = null,
        phone: String? = null,
        dni: String? = null,
        address: String? = null,
        photoUrl: String? = null,
        businessTitle: String? = null,
        businessLogoUrl: String? = null,
        allowDirectorySearch: Boolean? = null,
        shareContactWithFriends: Boolean? = null,
        messagePrivacy: String? = null,
        allowClearDniAndAddress: Boolean = false,
        allowClearPhone: Boolean = false,
        allowClearBusinessLogo: Boolean = false,
        extraFields: Map<String, Any> = emptyMap(),
        now: Long = System.currentTimeMillis()
    ): Map<String, Any> {
        val map = linkedMapOf<String, Any>()

        val nameFields = CanonicalUserIdentityResolver.buildCanonicalNameFields(fullName)
        if (nameFields.isNotEmpty()) {
            map.putAll(nameFields)
        }

        val cleanEmail = email?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (cleanEmail.isNotBlank()) {
            map["email"] = cleanEmail
            map["user_email"] = cleanEmail
        }

        if (phone != null) {
            val trimmedPhone = phone.trim()
            if (trimmedPhone.isNotBlank()) {
                val e164 = IdentityGovernanceClient.normalizePhoneE164(trimmedPhone).ifBlank { trimmedPhone }
                map["phone"] = e164
                map["user_phone"] = e164
                if (e164.startsWith("+")) {
                    map["phoneE164"] = e164
                }
            } else if (allowClearPhone) {
                map["phone"] = ""
                map["user_phone"] = ""
                map["phoneE164"] = ""
            }
        }

        if (dni != null) {
            val trimmedDni = dni.trim()
            if (trimmedDni.isNotBlank() || allowClearDniAndAddress) {
                map["dni"] = trimmedDni
                map["user_dni"] = trimmedDni
            }
        }

        if (address != null) {
            val trimmedAddr = address.trim()
            if (trimmedAddr.isNotBlank() || allowClearDniAndAddress) {
                map["address"] = trimmedAddr
                map["user_address"] = trimmedAddr
            }
        }

        val trimmedPhoto = photoUrl?.trim().orEmpty()
        if (trimmedPhoto.isNotBlank()) {
            map["photoUrl"] = trimmedPhoto
            map["user_photo_url"] = trimmedPhoto
        }

        val trimmedTitle = businessTitle?.trim().orEmpty()
        if (trimmedTitle.isNotBlank()) {
            map["businessTitle"] = trimmedTitle
        }

        if (businessLogoUrl != null) {
            val trimmedLogo = businessLogoUrl.trim()
            if (trimmedLogo.isNotBlank() || allowClearBusinessLogo) {
                map["businessLogoUrl"] = trimmedLogo
            }
        }

        if (allowDirectorySearch != null) {
            map["allowDirectorySearch"] = allowDirectorySearch
        }
        if (shareContactWithFriends != null) {
            map["shareContactWithFriends"] = shareContactWithFriends
        }
        if (!messagePrivacy.isNullOrBlank()) {
            map["messagePrivacy"] = messagePrivacy
        }

        for ((k, v) in extraFields) {
            if (k !in RESERVED_AUTHORITY_KEYS) {
                map[k] = v
            }
        }

        if (map.isNotEmpty()) {
            map["updatedAt"] = now
        }
        return map
    }

    /**
     * Actualización parcial atómica y no destructiva sobre `users/{uid}`, `users/{uid}/profile/info`
     * y `users/{uid}/private/contact` (los datos personales solo van a esta última).
     * La Cloud Function `syncUserDirectoryOnWrite` espeja de forma segura a `user_directory/{uid}`,
     * respetando `allowDirectorySearch`, `username`, `isVerified` y `accountStatus`.
     *
     * Si `deduplicate = true`, evita repetir escrituras idénticas consecutivas en la misma sesión.
     */
    suspend fun updatePartialProfileSafely(
        db: FirebaseFirestore,
        uid: String,
        fullName: String? = null,
        email: String? = null,
        phone: String? = null,
        dni: String? = null,
        address: String? = null,
        photoUrl: String? = null,
        businessTitle: String? = null,
        businessLogoUrl: String? = null,
        allowDirectorySearch: Boolean? = null,
        shareContactWithFriends: Boolean? = null,
        messagePrivacy: String? = null,
        allowClearDniAndAddress: Boolean = false,
        allowClearPhone: Boolean = false,
        allowClearBusinessLogo: Boolean = false,
        extraFields: Map<String, Any> = emptyMap(),
        deduplicate: Boolean = false,
        awaitCompletion: Boolean = true
    ): Boolean {
        if (uid.isBlank()) return false
        val payload = buildSafePartialPayload(
            fullName = fullName,
            email = email,
            phone = phone,
            dni = dni,
            address = address,
            photoUrl = photoUrl,
            businessTitle = businessTitle,
            businessLogoUrl = businessLogoUrl,
            allowDirectorySearch = allowDirectorySearch,
            shareContactWithFriends = shareContactWithFriends,
            messagePrivacy = messagePrivacy,
            allowClearDniAndAddress = allowClearDniAndAddress,
            allowClearPhone = allowClearPhone,
            allowClearBusinessLogo = allowClearBusinessLogo,
            extraFields = extraFields
        )
        if (payload.isEmpty()) return false

        if (deduplicate) {
            val fingerprint = payload.entries
                .filter { it.key != "updatedAt" }
                .sortedBy { it.key }
                .joinToString("|") { "${it.key}=${it.value}" }
            val cacheKey = "$uid:$fingerprint"
            if (lastPartialFingerprints[uid] == cacheKey) {
                return false
            }
            lastPartialFingerprints[uid] = cacheKey
        }

        val batch = db.batch()
        writeSplit(db, batch, uid, payload, (payload["updatedAt"] as? Long) ?: System.currentTimeMillis())
        if (awaitCompletion) {
            batch.commit().await()
        } else {
            batch.commit()
        }
        return true
    }

    /**
     * Publica los datos del perfil en las rutas canónicas dentro de un solo `WriteBatch` atómico.
     * Si `allowDirectorySearch == false`, omite escribir `user_directory/{uid}` desde el cliente
     * para que el backend retire limpiamente la entrada del directorio público.
     */
    suspend fun publishProfileAtomic(
        db: FirebaseFirestore,
        uid: String,
        fullName: String,
        email: String,
        phone: String = "",
        dni: String = "",
        address: String = "",
        photoUrl: String = "",
        businessTitle: String = "Comprador",
        businessLogoUrl: String = "",
        allowDirectorySearch: Boolean = true,
        shareContactWithFriends: Boolean = false,
        messagePrivacy: String? = null,
        extraFields: Map<String, Any> = emptyMap(),
        awaitCompletion: Boolean = true
    ) {
        if (uid.isBlank()) return
        val now = System.currentTimeMillis()
        val cleanName = UserDeduplicationHelper.cleanDisplayName(fullName).ifBlank {
            email.substringBefore("@").ifBlank { "Usuario" }
        }
        val normalized = normalizeForSearch(cleanName)
        val prefixes = buildSearchPrefixes(cleanName, email)
        val resolvedTitle = businessTitle.ifBlank { "Comprador" }

        val fullProfileMap = buildSafePartialPayload(
            fullName = cleanName,
            email = email,
            phone = phone.takeIf { it.isNotBlank() },
            dni = dni.takeIf { it.isNotBlank() },
            address = address.takeIf { it.isNotBlank() },
            photoUrl = photoUrl.takeIf { it.isNotBlank() },
            businessTitle = resolvedTitle,
            businessLogoUrl = businessLogoUrl.takeIf { it.isNotBlank() },
            allowDirectorySearch = allowDirectorySearch,
            shareContactWithFriends = shareContactWithFriends,
            messagePrivacy = messagePrivacy,
            extraFields = extraFields,
            now = now
        ).toMutableMap()
        fullProfileMap["uid"] = uid
        fullProfileMap["appPlatform"] = "android"
        fullProfileMap["lastAppActiveAt"] = now
        if (!SessionManager.isPlaceholderName(cleanName) && email.isNotBlank()) {
            fullProfileMap["onboardingCompleted"] = true
        }

        val batch = db.batch()
        writeSplit(db, batch, uid, fullProfileMap, now)

        // Solo proyectar en `user_directory` desde cliente si el perfil es visible y tiene nombre real
        if (allowDirectorySearch && !SessionManager.isPlaceholderName(cleanName)) {
            val directoryDoc = mutableMapOf<String, Any>(
                "uid" to uid,
                "displayName" to cleanName,
                "nameNormalized" to normalized,
                "searchPrefixes" to prefixes,
                "businessTitle" to resolvedTitle,
                "isBusiness" to isBusinessTitle(resolvedTitle),
                "allowDirectorySearch" to true,
                "shareContactWithFriends" to shareContactWithFriends,
                "messagePrivacy" to (messagePrivacy ?: "EVERYONE_WITH_REQUEST"),
                "updatedAt" to now
            )
            if (photoUrl.isNotBlank()) {
                directoryDoc["photoUrl"] = photoUrl.trim()
            }
            if (businessLogoUrl.isNotBlank()) {
                directoryDoc["businessLogoUrl"] = businessLogoUrl.trim()
            }
            batch.set(db.collection("user_directory").document(uid), directoryDoc, SetOptions.merge())
        }

        if (awaitCompletion) {
            batch.commit().await()
        } else {
            batch.commit()
        }
    }

    private const val HEARTBEAT_PREFS = "UserHealthHeartbeatPrefs"
    private const val HEARTBEAT_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 horas

    /**
     * Registra una señal ligera y controlada (máx. 1 vez cada 6 h por UID) en `users/{uid}`
     * para confirmar al motor de auditoría web (`auditUsersHealth`) que la cuenta tiene uso real
     * y activo desde la App Android, sin crear documentos huérfanos para cuentas incompletas.
     */
    fun recordAppSessionHeartbeatIfNeeded(
        context: android.content.Context,
        db: FirebaseFirestore,
        user: com.google.firebase.auth.FirebaseUser
    ) {
        if (user.isAnonymous) return
        val uid = user.uid
        if (uid.isBlank()) return

        val appPrefs = context.getSharedPreferences("AppPrefs", android.content.Context.MODE_PRIVATE)
        val localName = appPrefs.getString("user_full_name", "").orEmpty()
        val localEmail = appPrefs.getString("user_email", "").orEmpty().ifBlank { user.email.orEmpty() }
        if (!SessionManager.isProfileComplete(localName, localEmail)) return

        val now = System.currentTimeMillis()
        val hbPrefs = context.getSharedPreferences(HEARTBEAT_PREFS, android.content.Context.MODE_PRIVATE)
        val key = "last_hb_$uid"
        val lastSent = hbPrefs.getLong(key, 0L)
        if (now - lastSent < HEARTBEAT_INTERVAL_MS) return

        hbPrefs.edit().putLong(key, now).apply()

        val providers = user.providerData
            .mapNotNull { it.providerId }
            .filter { it.isNotBlank() && it != "firebase" }
            .distinct()

        val payload = hashMapOf<String, Any>(
            "lastAppActiveAt" to now,
            "appPlatform" to "android",
            "appVersion" to com.gomezmart.app.BuildConfig.VERSION_NAME,
            "appVersionCode" to com.gomezmart.app.BuildConfig.VERSION_CODE,
            "onboardingCompleted" to true,
            "authProviders" to providers
        )
        // `update()` (y NO `set(merge)`) garantiza que jamás se cree ni resucite un documento borrado.
        db.collection("users").document(uid).update(payload)
    }
}
