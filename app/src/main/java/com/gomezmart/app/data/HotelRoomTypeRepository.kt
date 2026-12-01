package com.gomezmart.app.data

import android.content.Context
import android.util.Log
import com.gomezmart.app.util.HotelRoomMarketplaceReadiness
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.UUID

/**
 * Tipos de habitación (planes) del hospedaje: base local + copia en la nube dentro de
 * `users/{dueño}/settings/HOTEL`, campo `hotel_room_types` (mapa id → tipo).
 * Se usa `settings/HOTEL` porque el dueño ya puede escribirlo según las reglas actuales.
 */
object HotelRoomTypeRepository {

    private const val TAG = "HotelRoomTypes"
    private const val CLOUD_FIELD = "hotel_room_types"

    private fun ownerUid(context: Context): String? {
        val prefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        return if (prefs.getBoolean("is_collaborator_mode", false)) {
            prefs.getString("collaborator_owner_id", null)
        } else {
            FirebaseAuth.getInstance().currentUser?.takeUnless { it.isAnonymous }?.uid
        }
    }

    private fun isCollaborator(context: Context): Boolean =
        context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            .getBoolean("is_collaborator_mode", false)

    /**
     * Deja los tipos listos para usar: trae los de la nube (si hay conexión), arma tipos para
     * las habitaciones antiguas que no tienen uno y devuelve los tipos activos.
     * Devuelve también las habitaciones que cambiaron (para sincronizarlas).
     */
    suspend fun ensureTypes(context: Context): Pair<List<HotelRoomTypeEntity>, List<HotelRoomEntity>> =
        withContext(Dispatchers.IO) {
            val dao = AppDatabase.getDatabase(context).hotelDao()
            runCatching { pullFromCloud(context, dao) }
                .onFailure { Log.w(TAG, "No se pudieron leer los tipos de la nube: ${it.message}") }

            val (newTypes, changedRooms) = HotelRoomMarketplaceReadiness.deriveTypesFromLegacyRooms(
                existingTypes = dao.getAllRoomTypesOnce(),
                rooms = dao.getAllRoomsOnce(),
                newId = { UUID.randomUUID().toString() }
            )
            newTypes.forEach { dao.upsertRoomType(it) }
            changedRooms.forEach { dao.updateRoom(it) }
            newTypes.forEach { pushToCloud(context, it) }
            dao.getAllRoomTypesOnce() to changedRooms
        }

    /** Fusiona los tipos de la nube con los locales: gana el más reciente (`updatedAt`). */
    private suspend fun pullFromCloud(context: Context, dao: HotelDao) {
        val uid = ownerUid(context) ?: return
        val snap = FirebaseFirestore.getInstance()
            .collection("users").document(uid)
            .collection("settings").document("HOTEL")
            .get().await()
        @Suppress("UNCHECKED_CAST")
        val remote = snap.get(CLOUD_FIELD) as? Map<String, Any?> ?: return
        val local = dao.getAllRoomTypesIncludingDeleted().associateBy { it.id }
        remote.forEach { (id, raw) ->
            val map = raw as? Map<*, *> ?: return@forEach
            val remoteType = HotelRoomTypeEntity(
                id = id,
                name = (map["name"] as? String).orEmpty(),
                baseRate = (map["baseRate"] as? Number)?.toDouble() ?: 0.0,
                updatedAt = (map["updatedAt"] as? Number)?.toLong() ?: 0L,
                isSynced = true,
                isDeleted = map["isDeleted"] == true
            )
            val mine = local[id]
            if (remoteType.name.isNotBlank() && (mine == null || remoteType.updatedAt > mine.updatedAt)) {
                dao.upsertRoomType(remoteType)
            }
        }
    }

    /** Guarda en la nube (solo el dueño; los colaboradores no pueden escribir `settings`). */
    suspend fun pushToCloud(context: Context, type: HotelRoomTypeEntity) {
        if (isCollaborator(context)) return
        val uid = ownerUid(context) ?: return
        runCatching {
            FirebaseFirestore.getInstance()
                .collection("users").document(uid)
                .collection("settings").document("HOTEL")
                .set(
                    mapOf(
                        CLOUD_FIELD to mapOf(
                            type.id to mapOf(
                                "name" to type.name,
                                "baseRate" to type.baseRate,
                                "updatedAt" to type.updatedAt,
                                "isDeleted" to type.isDeleted
                            )
                        )
                    ),
                    SetOptions.merge()
                ).await()
            AppDatabase.getDatabase(context).hotelDao().upsertRoomType(type.copy(isSynced = true))
        }.onFailure { Log.w(TAG, "Tipo ${type.name} pendiente de subir: ${it.message}") }
    }

    /**
     * Crea o actualiza un tipo. Si cambia el nombre o el precio, actualiza las habitaciones de ese tipo
     * (el precio solo en las que no tienen precio propio). Devuelve las habitaciones cambiadas.
     */
    suspend fun saveType(context: Context, type: HotelRoomTypeEntity): List<HotelRoomEntity> =
        withContext(Dispatchers.IO) {
            val dao = AppDatabase.getDatabase(context).hotelDao()
            val saved = type.copy(updatedAt = System.currentTimeMillis(), isSynced = false)
            dao.upsertRoomType(saved)
            val changed = dao.getRoomsByTypeId(saved.id).mapNotNull { room ->
                val newRate = if (room.hasCustomRate || saved.baseRate <= 0.0) room.baseRate else saved.baseRate
                if (room.type == saved.name && room.baseRate == newRate) null
                else room.copy(type = saved.name, baseRate = newRate, isSynced = false)
            }
            changed.forEach { dao.updateRoom(it) }
            pushToCloud(context, saved)
            changed
        }

    /** Borra un tipo solo si no tiene habitaciones. */
    suspend fun deleteType(context: Context, type: HotelRoomTypeEntity): Boolean =
        withContext(Dispatchers.IO) {
            val dao = AppDatabase.getDatabase(context).hotelDao()
            if (dao.getRoomsByTypeId(type.id).isNotEmpty()) return@withContext false
            val deleted = type.copy(isDeleted = true, updatedAt = System.currentTimeMillis(), isSynced = false)
            dao.upsertRoomType(deleted)
            pushToCloud(context, deleted)
            true
        }

    /** Busca un tipo por nombre o lo crea con ese precio (para lotes y el asistente por pisos). */
    suspend fun findOrCreateByName(context: Context, name: String, rate: Double): HotelRoomTypeEntity =
        withContext(Dispatchers.IO) {
            val dao = AppDatabase.getDatabase(context).hotelDao()
            val clean = HotelRoomMarketplaceReadiness.normalizeTypeName(name)
            dao.getAllRoomTypesOnce().firstOrNull { it.name.equals(clean, ignoreCase = true) }
                ?: HotelRoomTypeEntity(name = clean, baseRate = rate).also {
                    dao.upsertRoomType(it)
                    pushToCloud(context, it)
                }
        }
}
