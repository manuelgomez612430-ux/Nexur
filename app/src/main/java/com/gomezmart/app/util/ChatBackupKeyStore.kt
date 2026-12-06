package com.gomezmart.app.util

import android.util.Base64
import android.util.Log
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * Secreto aleatorio (256 bits) por usuario para cifrar la copia de seguridad de chats.
 *
 * La copia v1 derivaba la clave solo del `uid` y de un texto fijo del código fuente, así que
 * cualquiera que conociera un `uid` podía descifrarla. El secreto v2 se guarda en
 * `users/{uid}/private/chat_backup_key`, que las reglas de Firestore solo dejan leer y
 * escribir a su dueño; así la restauración sigue funcionando en otro dispositivo.
 */
object ChatBackupKeyStore {
    private const val TAG = "ChatBackupKeyStore"
    private const val DOC_ID = "chat_backup_key"
    private const val FIELD_SECRET = "secret"
    private const val SECRET_BYTES = 32

    private val cache = ConcurrentHashMap<String, ByteArray>()

    /** Limpia el caché en memoria de claves de respaldo al cerrar sesión. */
    fun clearCache() {
        cache.clear()
    }

    private fun docRef(uid: String) = FirebaseFirestore.getInstance()
        .collection("users").document(uid)
        .collection("private").document(DOC_ID)

    /** Secreto existente o null si el usuario aún no tiene uno (o no se pudo leer). */
    suspend fun getExisting(uid: String): ByteArray? {
        cache[uid]?.let { return it }
        return try {
            val encoded = docRef(uid).get().await().getString(FIELD_SECRET)
            encoded?.let { Base64.decode(it, Base64.NO_WRAP) }
                ?.takeIf { it.size == SECRET_BYTES }
                ?.also { cache[uid] = it }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo leer el secreto de respaldo: ${e.message}")
            null
        }
    }

    /**
     * Devuelve el secreto, creándolo si no existe. Devuelve null si no se pudo leer ni guardar:
     * en ese caso NO se debe respaldar (para no volver al cifrado débil v1).
     */
    suspend fun getOrCreate(uid: String): ByteArray? {
        getExisting(uid)?.let { return it }
        return try {
            // Se vuelve a leer del servidor para no pisar un secreto creado desde otro dispositivo.
            val snapshot = docRef(uid).get(com.google.firebase.firestore.Source.SERVER).await()
            snapshot.getString(FIELD_SECRET)?.let { encoded ->
                return Base64.decode(encoded, Base64.NO_WRAP).also { cache[uid] = it }
            }
            val secret = ByteArray(SECRET_BYTES).also { SecureRandom().nextBytes(it) }
            // Sin confirmación del servidor no se usa el secreto: sin él, la copia no podría
            // restaurarse en otro dispositivo.
            withTimeoutOrNull(15_000L) {
                docRef(uid).set(
                    mapOf(
                        FIELD_SECRET to Base64.encodeToString(secret, Base64.NO_WRAP),
                        "createdAt" to System.currentTimeMillis()
                    )
                ).await()
                true
            } ?: return null
            cache[uid] = secret
            secret
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo crear el secreto de respaldo: ${e.message}")
            null
        }
    }
}
