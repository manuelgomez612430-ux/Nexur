package com.gomezmart.app.sync

import android.content.Context
import org.json.JSONObject

/**
 * Cola persistente local para configuraciones de negocio (`users/{uid}/settings/{docId}`)
 * editadas sin internet. Garantiza que:
 *  - Los cambios hechos offline nunca se pierdan al cerrar la app.
 *  - Al volver la conexión, `SyncWorker` suba cada documento con `SetOptions.merge()`.
 *  - Mientras existan cambios locales pendientes para un documento, los snapshots entrantes
 *    no pisen esas claves locales.
 */
object PendingSettingsSyncStore {

    private const val PREFS_NAME = "PendingSettingsSyncPrefs"
    private const val KEY_DOC_IDS = "pending_doc_ids"
    private const val KEY_PREFIX_PAYLOAD = "payload_"
    private const val KEY_PREFIX_UPDATED_AT = "updated_at_"

    private val lock = Any()

    fun enqueue(context: Context, docId: String, payload: Map<String, Any?>) {
        if (docId.isBlank() || payload.isEmpty()) return
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existingRaw = prefs.getString(KEY_PREFIX_PAYLOAD + docId, null)
            val merged = try {
                if (existingRaw.isNullOrBlank()) JSONObject() else JSONObject(existingRaw)
            } catch (_: Exception) {
                JSONObject()
            }

            payload.forEach { (key, value) ->
                if (key.isNotBlank() && value != null) {
                    when (value) {
                        is Boolean, is Int, is Long, is Double, is Float, is String -> merged.put(key, value)
                        else -> merged.put(key, value.toString())
                    }
                }
            }

            val ids = prefs.getStringSet(KEY_DOC_IDS, emptySet())?.toMutableSet() ?: mutableSetOf()
            ids.add(docId)

            prefs.edit()
                .putStringSet(KEY_DOC_IDS, ids)
                .putString(KEY_PREFIX_PAYLOAD + docId, merged.toString())
                .putLong(KEY_PREFIX_UPDATED_AT + docId, System.currentTimeMillis())
                .apply()
        }
    }

    fun getAllPending(context: Context): Map<String, Map<String, Any>> {
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(KEY_DOC_IDS, emptySet()).orEmpty()
            if (ids.isEmpty()) return emptyMap()

            val result = linkedMapOf<String, Map<String, Any>>()
            ids.forEach { docId ->
                val raw = prefs.getString(KEY_PREFIX_PAYLOAD + docId, null) ?: return@forEach
                val map = parseJsonToMap(raw)
                if (map.isNotEmpty()) {
                    result[docId] = map
                }
            }
            return result
        }
    }

    fun getPendingKeys(context: Context, docId: String): Set<String> {
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val raw = prefs.getString(KEY_PREFIX_PAYLOAD + docId, null) ?: return emptySet()
            return parseJsonToMap(raw).keys
        }
    }

    fun hasPending(context: Context): Boolean {
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return prefs.getStringSet(KEY_DOC_IDS, emptySet()).orEmpty().isNotEmpty()
        }
    }

    fun markSynced(context: Context, docId: String) {
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val ids = prefs.getStringSet(KEY_DOC_IDS, emptySet())?.toMutableSet() ?: mutableSetOf()
            ids.remove(docId)
            prefs.edit()
                .putStringSet(KEY_DOC_IDS, ids)
                .remove(KEY_PREFIX_PAYLOAD + docId)
                .remove(KEY_PREFIX_UPDATED_AT + docId)
                .apply()
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .apply()
        }
    }

    private fun parseJsonToMap(raw: String): Map<String, Any> {
        return try {
            val obj = JSONObject(raw)
            val map = linkedMapOf<String, Any>()
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val v = obj.opt(k)
                if (v != null && v != JSONObject.NULL) {
                    map[k] = v
                }
            }
            map
        } catch (_: Exception) {
            emptyMap()
        }
    }
}
