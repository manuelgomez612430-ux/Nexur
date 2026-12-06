package com.gomezmart.app.sync

import android.content.Context
import com.google.firebase.Timestamp
import com.gomezmart.app.BuildConfig
import java.util.UUID

/**
 * Contrato técnico de compatibilidad entre versiones y resolución determinista
 * de conflictos offline <-> tiempo real (infraestructura syncSchemaVersion = 2, v77+).
 */
object SyncCompatibilityPolicy {

    const val CURRENT_SYNC_SCHEMA_VERSION = 2
    const val MIN_BACKWARD_COMPATIBLE_VERSION_CODE = 65
    const val REALTIME_INFRA_MIN_VERSION_CODE = 77

    const val FIELD_SYNC_UPDATED_AT = "syncUpdatedAt"
    /**
     * Hora del SERVIDOR de la última escritura. La usa la sincronización por cambios (`syncServerAt > cursor`);
     * no se usa `syncUpdatedAt` porque viene del reloj del teléfono, que puede estar atrasado.
     */
    const val FIELD_SYNC_SERVER_AT = "syncServerAt"
    const val FIELD_SYNC_SCHEMA_VERSION = "syncSchemaVersion"
    const val FIELD_SYNC_APP_VERSION = "syncAppVersion"
    const val FIELD_SYNC_DEVICE_ID = "syncDeviceId"
    /** Cuenta que hizo el cambio (para avisos del equipo: no avisar a quien lo hizo). Ver functions/teamWork.js. */
    const val FIELD_SYNC_ACTOR_UID = "syncActorUid"

    private const val PREFS_SYNC_META = "SyncInfraMetaPrefs"
    private const val KEY_DEVICE_ID = "sync_device_id"

    enum class SyncDecision {
        APPLY_REMOTE_UPSERT,
        APPLY_REMOTE_DELETE,
        KEEP_LOCAL_PENDING_UPLOAD,
        KEEP_LOCAL_PENDING_DELETE
    }

    enum class VersionCompatibilityTier {
        NATIVE_REALTIME,
        BACKWARD_COMPATIBLE_BASIC,
        INCOMPATIBLE_UPDATE_REQUIRED
    }

    /**
     * Clasifica una versión de app frente al piso mínimo requerido por `app_config/global`.
     */
    fun classifyAppVersionCompatibility(
        appVersionCode: Int,
        minRequiredVersionCode: Int = 0
    ): VersionCompatibilityTier {
        if (minRequiredVersionCode > 0 && appVersionCode < minRequiredVersionCode) {
            return VersionCompatibilityTier.INCOMPATIBLE_UPDATE_REQUIRED
        }
        return when {
            appVersionCode >= REALTIME_INFRA_MIN_VERSION_CODE -> VersionCompatibilityTier.NATIVE_REALTIME
            appVersionCode >= MIN_BACKWARD_COMPATIBLE_VERSION_CODE -> VersionCompatibilityTier.BACKWARD_COMPATIBLE_BASIC
            else -> VersionCompatibilityTier.INCOMPATIBLE_UPDATE_REQUIRED
        }
    }

    /**
     * Resuelve de forma determinista qué hacer cuando llega un cambio remoto (snapshot)
     * para un documento y puede existir trabajo offline local sin subir.
     *
     * Reglas:
     * 1. Si el registro local está marcado para borrado (`localIsDeleted == true`),
     *    JAMÁS se resucita desde un snapshot remoto hasta que `SyncWorker` suba el borrado.
     * 2. Si el registro local tiene cambios pendientes sin subir (`localIsSynced == false`):
     *    - Por defecto se protege el cambio local (`KEEP_LOCAL_PENDING_UPLOAD`) para que
     *      al recuperar señal primero se suba lo editado offline.
     *    - Solo si el snapshot remoto trae un `syncUpdatedAt` estrictamente más nuevo que
     *      el timestamp local conocido (`remoteUpdatedAtMs > localUpdatedAtMs`), gana la nube.
     *    - Si el snapshot proviene de una versión antigua sin `syncUpdatedAt` (`<= 0`),
     *      siempre se preserva el cambio local pendiente.
     * 3. Si el registro local no existe o ya estaba sincronizado (`localIsSynced == true`),
     *    el cambio remoto se aplica inmediatamente en vivo.
     */
    fun resolveIncomingRemoteChange(
        localExists: Boolean,
        localIsSynced: Boolean,
        localIsDeleted: Boolean,
        localUpdatedAtMs: Long,
        remoteIsDeleted: Boolean,
        remoteUpdatedAtMs: Long
    ): SyncDecision {
        if (localExists && localIsDeleted) {
            return SyncDecision.KEEP_LOCAL_PENDING_DELETE
        }

        if (localExists && !localIsSynced) {
            val remoteClearlyNewer = remoteUpdatedAtMs > 0L &&
                localUpdatedAtMs > 0L &&
                remoteUpdatedAtMs > localUpdatedAtMs
            if (!remoteClearlyNewer) {
                return SyncDecision.KEEP_LOCAL_PENDING_UPLOAD
            }
            return if (remoteIsDeleted) {
                SyncDecision.APPLY_REMOTE_DELETE
            } else {
                SyncDecision.APPLY_REMOTE_UPSERT
            }
        }

        return if (remoteIsDeleted) {
            SyncDecision.APPLY_REMOTE_DELETE
        } else {
            SyncDecision.APPLY_REMOTE_UPSERT
        }
    }

    fun extractRemoteSyncUpdatedAt(raw: Any?): Long = when (raw) {
        is Timestamp -> raw.toDate().time
        is Number -> raw.toLong()
        is String -> raw.toLongOrNull() ?: 0L
        else -> 0L
    }

    fun getOrCreateDeviceId(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SYNC_META, Context.MODE_PRIVATE)
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (!existing.isNullOrBlank()) return existing
        val created = "and_${UUID.randomUUID().toString().replace("-", "").take(12)}"
        prefs.edit().putString(KEY_DEVICE_ID, created).apply()
        return created
    }

    /**
     * Metadatos aditivos que se combinan con `SetOptions.merge()` en Firestore.
     * 100 % retrocompatibles: versiones anteriores simplemente ignoran estos campos.
     */
    fun buildAdditiveSyncMetadata(
        context: Context,
        updatedAtMs: Long = System.currentTimeMillis()
    ): Map<String, Any> = mapOf(
        FIELD_SYNC_UPDATED_AT to updatedAtMs,
        FIELD_SYNC_SERVER_AT to com.google.firebase.firestore.FieldValue.serverTimestamp(),
        FIELD_SYNC_SCHEMA_VERSION to CURRENT_SYNC_SCHEMA_VERSION,
        FIELD_SYNC_APP_VERSION to BuildConfig.VERSION_CODE,
        FIELD_SYNC_DEVICE_ID to getOrCreateDeviceId(context),
        FIELD_SYNC_ACTOR_UID to (com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: "")
    )
}
