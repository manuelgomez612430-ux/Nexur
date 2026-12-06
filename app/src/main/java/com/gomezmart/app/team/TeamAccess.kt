package com.gomezmart.app.team

import android.content.Context
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Permisos del colaborador en el negocio donde está trabajando ahora.
 *
 * La fuente es users/{yo}/memberships/{dueño} (lo escribe solo el servidor). Se guarda una copia
 * en preferencias para decidir rápido qué mostrar y qué sincronizar; el que protege los datos es
 * Firestore (reglas). El dueño siempre puede todo.
 */
object TeamAccess {

    private const val PREFS = "TeamAccess"
    private const val KEY_OWNER = "owner_uid"
    private const val KEY_STATUS = "status"
    private const val KEY_PERMISSIONS = "permissions"
    private const val KEY_TYPES = "business_types"
    private const val KEY_ROLES = "roles"
    private const val KEY_LOCAL_DATA_OWNER = "local_data_owner_uid"

    /** Preferencias que ya leen las pantallas antiguas (se mantienen sincronizadas). */
    private const val LEGACY_PREFS = "CollabPermissions"

    fun isCollaboratorMode(context: Context): Boolean {
        val biz = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        return biz.getBoolean("is_collaborator_mode", false) && !biz.getString("collaborator_owner_id", null).isNullOrBlank()
    }

    fun ownerUid(context: Context): String? =
        context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).getString("collaborator_owner_id", null)

    fun permissions(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY_PERMISSIONS, emptySet()).orEmpty()

    private fun businessTypes(context: Context): Set<String> =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY_TYPES, emptySet()).orEmpty()

    /** ¿Puede hacer esto? (dueño: siempre). */
    fun can(context: Context, permission: String): Boolean =
        !isCollaboratorMode(context) || permission in permissions(context)

    /** ¿Vale la pena pedir esta colección? (las reglas la negarían sin permiso). */
    fun canReadCollection(context: Context, collection: String): Boolean =
        !isCollaboratorMode(context) ||
            TeamPermissions.canReadCollection(collection, permissions(context), businessTypes(context))

    /**
     * Guarda los permisos de un documento users/{yo}/memberships/{dueño}.
     * Devuelve false si no existe o no está ACTIVO (el llamador debe sacar al colaborador).
     */
    fun applyMembership(context: Context, doc: DocumentSnapshot?): Boolean {
        if (doc == null || !doc.exists()) return false
        val list = TeamRepository.parseMemberships(doc)
        val status = doc.getString("status").orEmpty()
        val perms = list.firstOrNull()?.permissions.orEmpty()
        val types = list.map { it.businessType }.toSet()
        @Suppress("UNCHECKED_CAST")
        val roles = (doc.get("roles") as? Map<String, Any?>).orEmpty()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_OWNER, doc.id)
            .putString(KEY_STATUS, status)
            .putStringSet(KEY_PERMISSIONS, perms)
            .putStringSet(KEY_TYPES, types)
            .putString(KEY_ROLES, roles.entries.joinToString(";") { "${it.key}=${it.value}" })
            .apply()

        val currentType = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            .getString("business_type", null).orEmpty()
        val current = list.firstOrNull { it.businessType == currentType } ?: list.firstOrNull()
        val legacy = context.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE).edit().clear()
        TeamPermissions.legacyFlags(perms).forEach { (k, v) -> legacy.putBoolean(k, v) }
        perms.forEach { legacy.putBoolean(it, true) }
        if (current != null) {
            legacy.putString("collab_role", current.roleLabel)
            legacy.putString("collab_business_name", current.businessName)
            if (current.logoUrl.isNotBlank()) legacy.putString("collab_business_logo", current.logoUrl)
        }
        FirebaseAuth.getInstance().currentUser?.displayName?.takeIf { it.isNotBlank() }?.let { legacy.putString("collab_name", it) }
        legacy.apply()
        return status == "ACTIVE" && types.isNotEmpty()
    }

    /**
     * Antes de entrar al negocio de `ownerUid`: descarga mis permisos para no sincronizar lo que
     * no puedo ver. Devuelve false si ya no soy miembro activo.
     */
    suspend fun prepare(context: Context, db: FirebaseFirestore, ownerUid: String): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
        return try {
            val doc = db.collection("users").document(uid).collection("memberships").document(ownerUid).get().await()
            applyMembership(context, doc)
        } catch (e: Exception) {
            // Sin conexión: se usa lo último guardado si era de este mismo negocio.
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            prefs.getString(KEY_OWNER, null) == ownerUid && prefs.getString(KEY_STATUS, null) == "ACTIVE"
        }
    }

    /**
     * Los datos del negocio guardados en el teléfono son de un solo dueño. Si se entra al negocio
     * de otro (o a uno de equipo sin saber de quién eran los datos), se borran antes de sincronizar.
     */
    suspend fun ensureLocalDataBelongsTo(context: Context, ownerUid: String, enteringTeam: Boolean) =
        withContext(Dispatchers.IO) {
            val prefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            val last = prefs.getString(KEY_LOCAL_DATA_OWNER, null)
            if ((last != null && last != ownerUid) || (last == null && enteringTeam)) {
                try {
                    AppDatabase.getDatabase(context).systemMaintenanceDao().clearBusinessDataOnly()
                } catch (_: Exception) {}
            }
            prefs.edit().putString(KEY_LOCAL_DATA_OWNER, ownerUid).apply()
        }

    /** Borra los permisos guardados (al salir del modo colaborador o cerrar sesión). */
    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
