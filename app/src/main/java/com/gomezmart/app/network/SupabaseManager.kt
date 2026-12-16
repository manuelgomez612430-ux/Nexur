package com.gomezmart.app.network

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import android.util.Log
import com.gomezmart.app.util.BitmapSampling
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.storage.Storage
import io.github.jan.supabase.storage.storage
import kotlinx.coroutines.tasks.await
import java.io.ByteArrayOutputStream
import java.io.File
import com.gomezmart.app.util.tr

object SupabaseManager {

    // --- CONFIGURACIÓN DE SUPABASE ---
    /**
     * Bucket de imágenes de usuarios (productos, logos, perfiles, chats). El bucket
     * com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET NUNCA existió en Supabase: desde que el código lo usó (oct. 2026)
     * todas las subidas fallaban con "Bucket not found". Usar siempre esta constante.
     */
    const val USER_IMAGES_BUCKET = "gomezmart-imagenes-usuarios"

    private const val SUPABASE_URL = "https://gohjlkcwzduxqntrhlgv.supabase.co"
    private const val SUPABASE_KEY = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImdvaGpsa2N3emR1eHFudHJobGd2Iiwicm9sZSI6ImFub24iLCJpYXQiOjE3ODg3NDUyMzcsImV4cCI6MjEwNDMyMTIzN30.dblTJHjk1uNtaHLMfN_hwNjgrb_zR8vRM6nTpinnWzo"

    // Peso comercial promedio por foto en la nube (~0.80 MB) para que 18-19 fotos llenen los 15 MB gratuitos,
    // mientras que en el servidor de Supabase cada foto comprimida solo ocupa ~45-65 KB reales.
    private const val MIN_COMMERCIAL_PHOTO_BYTES = 820_000L

    /**
     * Identidad en Storage: cada petición lleva el ID token de Firebase Auth del usuario
     * (integración de terceros "Firebase Auth" de Supabase, proyecto naxor-9d571). Así las
     * políticas del bucket pueden exigir que la ruta pertenezca a `auth.jwt()->>'sub'` (el uid).
     * Sin sesión (invitado) se usa la clave anon, que solo puede leer.
     * El token se cachea en Firebase y se renueva solo cuando vence (getIdToken(false)).
     */
    val client: SupabaseClient = createSupabaseClient(
        supabaseUrl = SUPABASE_URL,
        supabaseKey = SUPABASE_KEY
    ) {
        accessToken = { currentFirebaseIdToken() }
        install(Storage)
    }

    /**
     * Cliente con solo la clave anon (sin token de Firebase). Solo permitido para compatibilidad
     * temporal de subidas públicas no sensibles si Supabase aún no activa Firebase JWT;
     * NUNCA se usa para `deleteFiles` ni `chat_backups`, ni se cachea como degradación global.
     */
    private val anonClient: SupabaseClient = createSupabaseClient(
        supabaseUrl = SUPABASE_URL,
        supabaseKey = SUPABASE_KEY
    ) {
        install(Storage)
    }

    /** ¿Supabase rechazó la petición por el token (no por la red ni por el archivo)? */
    internal fun isTokenRejection(statusCode: Int?, message: String?): Boolean {
        if (statusCode != null && statusCode !in setOf(400, 401, 403)) return false
        val m = message.orEmpty().lowercase()
        return statusCode == 401 || statusCode == 403 ||
            listOf("jwt", "jws", "jose", "signature", "unauthorized", "invalid token", "row-level security")
                .any { m.contains(it) }
    }

    /** Valida que una ruta de Storage no contenga path traversal ni caracteres inválidos. */
    internal fun isSafeStoragePath(path: String): Boolean {
        val p = path.trim()
        if (p.isEmpty() || p.startsWith("/") || p.endsWith("/")) return false
        if (p.contains("..") || p.contains("\\") || p.contains("%2e", ignoreCase = true)) return false
        return p.none { it.code < 32 }
    }

    /**
     * Ejecuta [block] con el ID token de Firebase. Ante 401/403 fuerza renovación del token
     * (`getIdToken(true)`) y reintenta una vez con identidad autenticada.
     * Solo si [allowPublicUploadCompatFallback] es true (subidas públicas no sensibles durante
     * la transición de RLS) reintenta con `anonClient`; NUNCA para borrados ni respaldos privados.
     */
    private suspend fun <T> storageCall(
        allowPublicUploadCompatFallback: Boolean = false,
        block: suspend (SupabaseClient) -> T
    ): T {
        return try {
            block(client)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            val rest = e as? io.github.jan.supabase.exceptions.RestException
            val text = listOfNotNull(e.message, rest?.error, rest?.description).joinToString(" ")
            if (!isTokenRejection(rest?.statusCode, text)) throw e
            Log.w("SupabaseManager", "Supabase rechazó el token de Firebase (${rest?.statusCode}); forzando renovación de ID token.")
            val user = FirebaseAuth.getInstance().currentUser
            if (user != null && !user.isAnonymous) {
                try {
                    val refreshed = user.getIdToken(true).await()
                    if (refreshed.claims["role"] != "authenticated") {
                        roleClaimRequestedFor = null
                        val reply = com.gomezmart.app.util.AiCreditsApi.ensureStorageIdentity()
                        if (reply.ok) user.getIdToken(true).await()
                    }
                    return block(client)
                } catch (retryEx: kotlinx.coroutines.CancellationException) {
                    throw retryEx
                } catch (retryEx: Exception) {
                    if (!allowPublicUploadCompatFallback) throw retryEx
                    Log.w("SupabaseManager", "Reintento autenticado falló; usando compatibilidad temporal para subida pública.")
                    return block(anonClient)
                }
            }
            if (allowPublicUploadCompatFallback) {
                return block(anonClient)
            }
            throw e
        }
    }

    @Volatile private var roleClaimRequestedFor: String? = null

    /**
     * ID token de Firebase para Supabase. Supabase exige el claim `role: authenticated`; si la
     * cuenta (no anónima) aún no lo tiene, se pide una vez al servidor (ensureSupabaseRoleClaim)
     * y se renueva el token para que lo incluya.
     */
    private suspend fun currentFirebaseIdToken(): String? {
        val user = FirebaseAuth.getInstance().currentUser ?: return null
        return try {
            val result = user.getIdToken(false).await()
            val hasRole = result.claims["role"] == "authenticated"
            if (hasRole) return result.token
            // Sin el rol, Supabase rechazaría el token: se usa la clave anon (null) mientras tanto.
            if (user.isAnonymous || roleClaimRequestedFor == user.uid) return null
            roleClaimRequestedFor = user.uid
            val reply = com.gomezmart.app.util.AiCreditsApi.ensureStorageIdentity()
            if (!reply.ok && reply.code == "NETWORK") roleClaimRequestedFor = null // reintentar luego
            if (reply.ok) user.getIdToken(true).await().token else null
        } catch (e: Exception) {
            Log.w("SupabaseManager", "Sin ID token de Firebase para Storage: ${e.message}")
            null
        }
    }

    /**
     * El bucket privado no está listo en este proceso (no existe o no tiene políticas): las rutas
     * privadas vuelven al bucket público, como antes. Se vuelve a intentar al reiniciar la app.
     */
    @Volatile private var privateBucketUnavailable = false

    private fun usePrivateBucketFor(bucket: String, path: String): Boolean =
        bucket == USER_IMAGES_BUCKET && !privateBucketUnavailable && PrivateStorageRouting.isPrivatePath(path)

    /**
     * Sube [bytes] y devuelve la URL con la que se mostrará el archivo.
     * - Catálogo (productos, logos, portadas, perfiles): bucket público y URL pública, sin cambios.
     * - Chats, respaldos y reportes ([PrivateStorageRouting.PRIVATE_PREFIXES]): bucket privado y un
     *   enlace firmado que vence. Nunca con la clave anon. Si el bucket privado aún no existe o no
     *   tiene políticas, se sube al público como hasta ahora, para no romper el envío.
     */
    private suspend fun uploadRouted(
        bucket: String,
        path: String,
        bytes: ByteArray,
        allowPublicUploadCompatFallback: Boolean
    ): String {
        if (usePrivateBucketFor(bucket, path)) {
            try {
                storageCall(allowPublicUploadCompatFallback = false) {
                    it.storage.from(PrivateStorageRouting.PRIVATE_BUCKET).upload(path, bytes) { upsert = true }
                }
                val signed = storageCall(allowPublicUploadCompatFallback = false) {
                    it.storage.from(PrivateStorageRouting.PRIVATE_BUCKET)
                        .createSignedUrl(path, PrivateStorageRouting.signedUrlLifetime(path))
                }
                if (path.startsWith("chat_backups/")) {
                    // El respaldo anterior quedó en el bucket público con la misma ruta: se quita.
                    runCatching {
                        storageCall(allowPublicUploadCompatFallback = false) {
                            it.storage.from(bucket).delete(listOf(path))
                        }
                    }
                }
                return signed
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                val rest = e as? io.github.jan.supabase.exceptions.RestException
                val text = listOfNotNull(e.message, rest?.error, rest?.description).joinToString(" ")
                if (PrivateStorageRouting.isPrivateBucketNotReady(rest?.statusCode, text)) {
                    privateBucketUnavailable = true
                    Log.w("SupabaseManager", "Bucket privado no listo; se usa el público para $path")
                } else {
                    Log.w("SupabaseManager", "Subida al bucket privado falló (${e.message?.lineSequence()?.firstOrNull()}); se usa el público.")
                }
            }
        }
        storageCall(allowPublicUploadCompatFallback = allowPublicUploadCompatFallback) {
            it.storage.from(bucket).upload(path, bytes) { upsert = true }
        }
        return client.storage.from(bucket).publicUrl(path)
    }

    /**
     * Sube una imagen a Supabase Storage comprimiéndola automáticamente para ahorrar hasta 90% de espacio
     * real en el servidor y devuelve la URL pública.
     */
    suspend fun uploadImage(
        bucket: String,
        path: String,
        file: File,
        allowDataUriFallback: Boolean = true
    ): String? {
        return try {
            Log.d("SupabaseManager", "Iniciando subida optimizada a bucket: $bucket, path: $path")
            val originalBytes = file.length().coerceAtLeast(MIN_COMMERCIAL_PHOTO_BYTES)
            val optimizedBytes = compressImageBytesForServer(file) ?: file.readBytes()

            Log.d(
                "SupabaseManager",
                tr(com.gomezmart.app.R.string.c_compresion_inteligente_original_kb_servi, file.length() / 1024, optimizedBytes.size / 1024)
            )

            if (!isSafeStoragePath(path)) return null
            val isPrivatePath = path.startsWith("chat_backups/") || path.startsWith("temp_chat_media/")
            val url = uploadRouted(bucket, path, optimizedBytes, allowPublicUploadCompatFallback = !isPrivatePath)

            // Registrar uso comercial de nube si no es simple reemplazo de logo/portada
            val isReplacement = path.startsWith("logos/") || path.startsWith("covers/")
            recordCommercialCloudUsage(
                addedCommercialBytes = if (isReplacement) (originalBytes / 3) else originalBytes,
                addedRealServerBytes = optimizedBytes.size.toLong()
            )

            Log.d("SupabaseManager", "Subida exitosa: $path")
            url
        } catch (e: Exception) {
            if (!allowDataUriFallback) {
                Log.w("SupabaseManager", "Fallo subida a Supabase (${e.message?.lineSequence()?.firstOrNull()}); se reintentará más tarde.")
                return null
            }
            Log.w("SupabaseManager", "Fallo subida a Supabase (${e.message?.lineSequence()?.firstOrNull()}), generando Data URI comprimido como respaldo...")
            encodeFileAsCompressedDataUri(file)
        }
    }

    /**
     * Sube la miniatura de una foto de producto (máx. 480 px, ~10-20 KB) para las tarjetas del Mercado y de
     * la tienda: cada vista de una tarjeta descarga unas 3 veces menos datos que la foto de 1080 px.
     * No suma al cupo de nube del usuario (es una copia pequeña de una foto que ya cuenta).
     * Devuelve la URL pública o null si falló.
     */
    suspend fun uploadThumbnail(bucket: String, path: String, file: File): String? {
        return try {
            val bytes = compressImageBytesForServer(file, maxDim = 480, maxBytes = 22_000, startQuality = 75)
                ?: return null
            storageCall { it.storage.from(bucket).upload(path, bytes) { upsert = true } }
            client.storage.from(bucket).publicUrl(path)
        } catch (e: Exception) {
            Log.w("SupabaseManager", "No se pudo subir la miniatura (${e.message?.lineSequence()?.firstOrNull()})")
            null
        }
    }

    /**
     * Comprime cualquier imagen antes de subirla a Supabase (máx 1080px, ~45-65 KB reales)
     * para que el 1 GB gratuito de Supabase soporte ~20,000 fotos sin perder nitidez en móvil.
     */
    private fun compressImageBytesForServer(
        file: File,
        maxDim: Int = 1080,
        maxBytes: Int = 68_000,
        startQuality: Int = 78
    ): ByteArray? {
        return try {
            val original = BitmapSampling.decodeFile(file.absolutePath, maxDim) ?: return null
            val w = original.width
            val h = original.height
            val scaled = if (w > maxDim || h > maxDim) {
                val ratio = w.toFloat() / h.toFloat()
                val (newW, newH) = if (ratio > 1f) {
                    maxDim to (maxDim / ratio).toInt().coerceAtLeast(1)
                } else {
                    (maxDim * ratio).toInt().coerceAtLeast(1) to maxDim
                }
                Bitmap.createScaledBitmap(original, newW, newH, true)
            } else {
                original
            }

            val baos = ByteArrayOutputStream()
            val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                Bitmap.CompressFormat.WEBP_LOSSY
            } else {
                @Suppress("DEPRECATION")
                Bitmap.CompressFormat.WEBP
            }

            var quality = startQuality
            scaled.compress(format, quality, baos)
            while (baos.size() > maxBytes && quality > 42) {
                baos.reset()
                quality -= 10
                scaled.compress(format, quality, baos)
            }
            baos.toByteArray()
        } catch (e: Exception) {
            Log.w("SupabaseManager", "No se pudo comprimir para servidor, usando bytes originales: ${e.message}")
            null
        }
    }

    private fun recordCommercialCloudUsage(addedCommercialBytes: Long, addedRealServerBytes: Long) {
        try {
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
            val db = FirebaseFirestore.getInstance()
            val userRef = db.collection("users").document(uid)
            db.runTransaction { transaction ->
                val snap = transaction.get(userRef)
                val currentCommercial = snap.getLong("cloud_storage_commercial_bytes") ?: 0L
                val currentReal = snap.getLong("cloud_storage_real_bytes") ?: 0L
                val currentPhotos = snap.getLong("cloud_photos_count") ?: 0L
                transaction.set(
                    userRef,
                    mapOf(
                        "cloud_storage_commercial_bytes" to (currentCommercial + addedCommercialBytes),
                        "cloud_storage_real_bytes" to (currentReal + addedRealServerBytes),
                        "cloud_photos_count" to (currentPhotos + 1L),
                        "cloud_storage_updated_at" to System.currentTimeMillis()
                    ),
                    SetOptions.merge()
                )
            }
        } catch (e: Exception) {
            Log.w("SupabaseManager", "No se pudo actualizar métrica de nube: ${e.message}")
        }
    }

    private fun encodeFileAsCompressedDataUri(file: File): String? {
        return try {
            val maxDim = 900
            val original = BitmapSampling.decodeFile(file.absolutePath, maxDim) ?: return null
            val w = original.width
            val h = original.height
            val scaled = if (w > maxDim || h > maxDim) {
                val ratio = w.toFloat() / h.toFloat()
                val (newW, newH) = if (ratio > 1f) {
                    maxDim to (maxDim / ratio).toInt().coerceAtLeast(1)
                } else {
                    (maxDim * ratio).toInt().coerceAtLeast(1) to maxDim
                }
                Bitmap.createScaledBitmap(original, newW, newH, true)
            } else {
                original
            }
            val baos = ByteArrayOutputStream()
            var quality = 78
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            while (baos.size() > 140_000 && quality > 35) {
                baos.reset()
                quality -= 12
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, baos)
            }
            val base64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            "data:image/jpeg;base64,$base64"
        } catch (ex: Exception) {
            Log.e("SupabaseManager", "Error al comprimir respaldo Base64: ${ex.message}")
            null
        }
    }

    /**
     * Sube una imagen temporal de tránsito para mensajería estilo WhatsApp.
     * NO consume la cuota comercial del usuario porque se elimina apenas el receptor la descarga.
     */
    suspend fun uploadTempRelayMedia(bucket: String, path: String, file: File): String? {
        if (!isSafeStoragePath(path) || !path.startsWith("temp_chat_media/")) return null
        return try {
            val optimizedBytes = compressImageBytesForServer(file) ?: file.readBytes()
            uploadRouted(bucket, path, optimizedBytes, allowPublicUploadCompatFallback = true)
        } catch (e: Exception) {
            Log.w("SupabaseManager", "Fallo subida temporal de chat (${e.message?.lineSequence()?.firstOrNull()}), usando Data URI en tránsito")
            encodeFileAsCompressedDataUri(file)
        }
    }

    /**
     * Sube bytes crudos (ej: archivo .json.gz o .webp.enc de respaldo de chats) a Supabase Storage.
     * Nunca usa `anonClient` para respaldos privados.
     */
    suspend fun uploadBackupBytes(bucket: String, path: String, bytes: ByteArray): String? {
        if (!isSafeStoragePath(path)) return null
        return try {
            uploadRouted(bucket, path, bytes, allowPublicUploadCompatFallback = false)
        } catch (e: Exception) {
            Log.e("SupabaseManager", "Error subiendo bytes de respaldo ($path): ${e.message}")
            null
        }
    }

    /**
     * Descarga bytes crudos desde Supabase Storage (para restaurar copia de seguridad).
     * Prioriza siempre descarga autenticada (`downloadAuthenticated`) antes de recurrir a `downloadPublic`.
     */
    suspend fun downloadBackupBytes(bucket: String, path: String): ByteArray? {
        if (!isSafeStoragePath(path)) return null
        // Respaldos nuevos: bucket privado. Los anteriores siguen en el público hasta el próximo respaldo.
        if (usePrivateBucketFor(bucket, path)) {
            try {
                return storageCall(allowPublicUploadCompatFallback = false) {
                    it.storage.from(PrivateStorageRouting.PRIVATE_BUCKET).downloadAuthenticated(path)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                // No está en el privado (respaldo antiguo o bucket aún sin crear): probar el público.
            }
        }
        return try {
            storageCall(allowPublicUploadCompatFallback = false) {
                it.storage.from(bucket).downloadAuthenticated(path)
            }
        } catch (_: Exception) {
            try {
                client.storage.from(bucket).downloadPublic(path)
            } catch (e2: Exception) {
                Log.e("SupabaseManager", "Error descargando respaldo ($path): ${e2.message}")
                null
            }
        }
    }

    /**
     * Actualiza por delta el espacio consumido por la copia de seguridad de chats en la cuota del usuario
     * (aplica por igual a planes Gratis 15 MB, Profesional 250 MB y Empresarial VIP 1.5 GB).
     */
    fun recordChatBackupQuotaDelta(
        context: Context,
        newBackupCommercialBytes: Long,
        newBackupRealBytes: Long,
        includesMedia: Boolean,
        chatsCount: Int,
        messagesCount: Int,
        updatedAt: Long = System.currentTimeMillis()
    ) {
        try {
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
            val db = FirebaseFirestore.getInstance()
            val userRef = db.collection("users").document(uid)
            db.runTransaction { transaction ->
                val snap = transaction.get(userRef)
                val prevCommercial = snap.getLong("cloud_storage_commercial_bytes") ?: 0L
                val prevReal = snap.getLong("cloud_storage_real_bytes") ?: 0L
                val prevBackupCommercial = snap.getLong("chat_backup_bytes") ?: 0L
                val prevBackupReal = snap.getLong("chat_backup_real_bytes") ?: 0L

                val deltaCommercial = newBackupCommercialBytes - prevBackupCommercial
                val deltaReal = newBackupRealBytes - prevBackupReal

                val finalCommercial = (prevCommercial + deltaCommercial).coerceAtLeast(0L)
                val finalReal = (prevReal + deltaReal).coerceAtLeast(0L)

                transaction.set(
                    userRef,
                    mapOf(
                        "cloud_storage_commercial_bytes" to finalCommercial,
                        "cloud_storage_real_bytes" to finalReal,
                        "chat_backup_bytes" to newBackupCommercialBytes.coerceAtLeast(0L),
                        "chat_backup_real_bytes" to newBackupRealBytes.coerceAtLeast(0L),
                        "chat_backup_updated_at" to updatedAt,
                        "chat_backup_includes_media" to includesMedia,
                        "chat_backup_chats_count" to chatsCount,
                        "chat_backup_messages_count" to messagesCount,
                        "cloud_storage_updated_at" to updatedAt
                    ),
                    SetOptions.merge()
                )
                finalCommercial
            }.addOnSuccessListener { updatedCommercial ->
                context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).edit()
                    .putLong("cloud_storage_commercial_bytes", updatedCommercial)
                    .putLong("chat_backup_bytes", newBackupCommercialBytes.coerceAtLeast(0L))
                    .putLong("chat_backup_updated_at", updatedAt)
                    .putBoolean("chat_backup_includes_media", includesMedia)
                    .putInt("chat_backup_chats_count", chatsCount)
                    .putInt("chat_backup_messages_count", messagesCount)
                    .apply()
            }
        } catch (e: Exception) {
            Log.w("SupabaseManager", "No se pudo actualizar cuota de respaldo de chats: ${e.message}")
        }
    }

    /**
     * Libera el cupo comercial de fotos eliminadas o reemplazadas (contraparte de
     * [recordCommercialCloudUsage]) para que editar fotos no agote el plan.
     */
    fun releaseCommercialCloudUsage(photoCount: Int) {
        if (photoCount <= 0) return
        try {
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
            val db = FirebaseFirestore.getInstance()
            val userRef = db.collection("users").document(uid)
            db.runTransaction { transaction ->
                val snap = transaction.get(userRef)
                val currentCommercial = snap.getLong("cloud_storage_commercial_bytes") ?: 0L
                val currentPhotos = snap.getLong("cloud_photos_count") ?: 0L
                transaction.set(
                    userRef,
                    mapOf(
                        "cloud_storage_commercial_bytes" to (currentCommercial - MIN_COMMERCIAL_PHOTO_BYTES * photoCount).coerceAtLeast(0L),
                        "cloud_photos_count" to (currentPhotos - photoCount).coerceAtLeast(0L),
                        "cloud_storage_updated_at" to System.currentTimeMillis()
                    ),
                    SetOptions.merge()
                )
            }
        } catch (e: Exception) {
            Log.w("SupabaseManager", "No se pudo liberar métrica de nube: ${e.message}")
        }
    }

    /**
     * Elimina una lista de archivos en Supabase Storage.
     */
    suspend fun deleteFiles(bucket: String, paths: List<String>): Boolean {
        val safePaths = paths.map { it.trim() }.filter { isSafeStoragePath(it) }.distinct()
        return try {
            if (safePaths.isNotEmpty()) {
                // Rutas privadas (chats, respaldos, reportes): pueden estar en el bucket privado
                // (subidas nuevas) o en el público (antiguas). Se borran en los dos.
                val privatePaths = safePaths.filter { usePrivateBucketFor(bucket, it) }
                if (privatePaths.isNotEmpty()) {
                    try {
                        storageCall(allowPublicUploadCompatFallback = false) {
                            it.storage.from(PrivateStorageRouting.PRIVATE_BUCKET).delete(privatePaths)
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("SupabaseManager", "Borrado en bucket privado omitido: ${e.message?.lineSequence()?.firstOrNull()}")
                    }
                }
                // Borrados SIEMPRE autenticados: jamás degradar a anonClient para eliminar archivos.
                storageCall(allowPublicUploadCompatFallback = false) {
                    it.storage.from(bucket).delete(safePaths)
                }
                Log.d("SupabaseManager", "Eliminados ${safePaths.size} archivos en Supabase")
            }
            true
        } catch (e: Exception) {
            Log.e("SupabaseManager", "Error al eliminar archivos en Supabase: ${e.message}")
            false
        }
    }

    /**
     * Elimina un archivo individual en Supabase Storage.
     */
    suspend fun deleteImage(bucket: String, path: String): Boolean {
        return deleteFiles(bucket, listOf(path))
    }
}
