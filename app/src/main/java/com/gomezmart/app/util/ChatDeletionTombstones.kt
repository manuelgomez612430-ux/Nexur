package com.gomezmart.app.util

import android.content.Context
import android.util.Log
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.tasks.await

/**
 * Chats borrados o vaciados por el usuario: "hasta qué momento" no deben volver a aparecer.
 *
 * Se guarda en este teléfono y en la nube personal del usuario (`users/{uid}/private/chat_deletions`,
 * que solo el dueño puede leer y escribir), así un chat borrado no vuelve al reinstalar ni al
 * sincronizar o restaurar la copia de seguridad. No toca los mensajes de la otra persona.
 * Si la otra persona escribe después de borrar, esos mensajes nuevos sí aparecen.
 */
object ChatDeletionTombstones {

    private const val TAG = "ChatDeletionTombstones"
    private const val PREFS = "chat_deletion_tombstones"
    private const val CLOUD_DOC = "chat_deletions"
    private const val CLOUD_FIELD = "deletedUntil"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Anota que los mensajes con [otherUid] hasta [untilMs] no deben volver (local + nube personal). */
    suspend fun record(context: Context, myUid: String, otherUid: String, untilMs: Long) {
        val other = ChatRelayManager.canonicalizeOtherUid(otherUid)
        if (myUid.isBlank() || other.isBlank()) return
        val key = "${myUid}|$other"
        val prev = prefs(context).getLong(key, 0L)
        if (untilMs > prev) prefs(context).edit().putLong(key, untilMs).apply()
        try {
            // Sin conexión, Firestore guarda la escritura y la sube después: no se espera más de 5 s.
            kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                FirebaseFirestore.getInstance()
                    .collection("users").document(myUid)
                    .collection("private").document(CLOUD_DOC)
                    .set(mapOf(CLOUD_FIELD to mapOf(other to maxOf(untilMs, prev))), SetOptions.merge())
                    .await()
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo guardar el borrado en la nube (queda local): ${e.message}")
        }
    }

    /** Mapa contacto → "borrado hasta" (lo mayor entre lo local y lo guardado en la nube). */
    suspend fun load(context: Context, myUid: String): Map<String, Long> {
        if (myUid.isBlank()) return emptyMap()
        val out = mutableMapOf<String, Long>()
        prefs(context).all.forEach { (k, v) ->
            if (k.startsWith("$myUid|") && v is Long) out[k.substringAfter('|')] = v
        }
        try {
            val snap = kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                FirebaseFirestore.getInstance()
                    .collection("users").document(myUid)
                    .collection("private").document(CLOUD_DOC)
                    .get().await()
            }
            (snap?.get(CLOUD_FIELD) as? Map<*, *>)?.forEach { (k, v) ->
                val other = k?.toString().orEmpty()
                val ts = (v as? Number)?.toLong() ?: 0L
                if (other.isNotBlank() && ts > (out[other] ?: 0L)) {
                    out[other] = ts
                    prefs(context).edit().putLong("$myUid|$other", ts).apply()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudieron leer los borrados de la nube: ${e.message}")
        }
        return out
    }

    /** Quita de los mapas en memoria lo borrado (cálculo puro, también usado en tests). */
    fun <M> filterDeleted(
        messagesByOther: MutableMap<String, MutableList<M>>,
        tombstones: Map<String, Long>,
        timestampOf: (M) -> Long
    ): Set<String> {
        val emptied = mutableSetOf<String>()
        tombstones.forEach { (other, until) ->
            val list = messagesByOther[other] ?: return@forEach
            list.removeAll { timestampOf(it) <= until }
            if (list.isEmpty()) emptied.add(other)
        }
        return emptied
    }
}
