package com.gomezmart.app.util

import android.content.Context
import android.util.Log
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.network.SupabaseManager
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Sincroniza hasta 3 imágenes por producto entre almacenamiento local y Supabase Storage,
 * preservando compatibilidad 100% con `photoUrl` (portada) + `extraPhotoUrls`.
 *
 * Reglas:
 * - Los slots están alineados por índice: slot 0 = (photoPath, photoUrl), slot i = extras[i-1].
 *   Una URL vacía en un slot con archivo local significa "pendiente de subir" (foto nueva o reemplazada).
 * - Nunca se guarda un data URI base64 como URL: si Supabase falla, el slot queda pendiente y se reintenta.
 * - Cuando todo se subió, las URLs propias del producto que ya no se usan se borran de Supabase.
 * - Concurrencia: `SyncManager.syncProductToCloud` y `SyncWorker` pueden procesar el mismo producto
 *   a la vez. Un candado por producto + caché de URLs por archivo local evita subidas duplicadas y que
 *   la limpieza de un proceso borre la foto recién subida por el otro.
 * - Cupo: reemplazar una foto existente no consume cupo nuevo; las fotos reemplazadas liberan su cupo.
 */
object ProductPhotoSyncHelper {

    private const val TAG = "ProductPhotoSync"
    private const val BUCKET = com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET

    /** Candado por producto para serializar subidas del mismo producto entre procesos de sync. */
    private val productLocks = ConcurrentHashMap<String, Mutex>()

    /** Archivo local (ruta + fecha + tamaño) -> URL pública ya subida en esta sesión. */
    private val uploadedUrlByFileKey = ConcurrentHashMap<String, String>()

    data class PhotoSyncResult(
        val anyUploaded: Boolean,
        val anyPending: Boolean
    )

    private fun fileKey(file: File): String =
        "${file.absolutePath}|${file.lastModified()}|${file.length()}"

    /**
     * Ejecuta [block] con el candado exclusivo del producto. Todo el flujo de sync de un producto
     * (subir fotos + escribir Firestore + actualizar Room) debe ir dentro para que dos procesos
     * (SyncManager / SyncWorker) no se pisen ni restauren una versión vieja del producto.
     * No es reentrante: no anidar llamadas para el mismo producto.
     */
    suspend fun <T> withProductLock(productId: String, block: suspend () -> T): T {
        val lock = productLocks.getOrPut(productId) { Mutex() }
        return lock.withLock { block() }
    }

    /** Debe llamarse dentro de [withProductLock]. */
    suspend fun uploadPendingPhotosForProduct(
        context: Context,
        userId: String,
        product: ProductEntity
    ): PhotoSyncResult = withContext(Dispatchers.IO) {
        uploadPendingPhotosLocked(context, userId, product)
    }

    private suspend fun uploadPendingPhotosLocked(
        context: Context,
        userId: String,
        product: ProductEntity
    ): PhotoSyncResult {
        val slots = ProductMarketplacePolicy.readSlots(product).toMutableList()

        var anyUploaded = false
        var anyPending = false
        var pendingByQuota = 0
        var pendingByFailure = 0

        val needsUpload = slots.any { !it.hasRemoteUrl && it.path.isNotBlank() && !ProductMarketplacePolicy.isHttpUrl(it.path) }
        val remoteDoc: DocumentSnapshot? = if (needsUpload) fetchRemoteDoc(userId, product.id) else null
        val previousRemoteUrls = remoteDoc?.let { ProductMarketplacePolicy.extractPhotoUrlsFromDocument(it) }.orEmpty()
        // Fotos que se están reemplazando: no deben consumir cupo nuevo.
        val keptRemoteCount = slots.count { it.hasRemoteUrl && it.url.trim() in previousRemoteUrls }
        var freeReplacements = (previousRemoteUrls.size - keptRemoteCount).coerceAtLeast(0)

        for (index in slots.indices) {
            val slot = slots[index]
            if (slot.hasRemoteUrl) continue

            val rawPath = slot.path
            if (ProductMarketplacePolicy.isHttpUrl(rawPath)) {
                slots[index] = slot.copy(url = rawPath)
                continue
            }

            val file = rawPath.takeIf { it.isNotBlank() && !it.startsWith("content://") }
                ?.let { File(it.removePrefix("file://")) }
            if (file == null || !file.exists()) {
                // Sin archivo local y sin URL http: si hay un data URI legacy se conserva; si no, slot perdido.
                if (!slot.url.startsWith("data:image/", ignoreCase = true)) {
                    slots[index] = ProductMarketplacePolicy.PhotoSlot()
                }
                continue
            }

            // ¿Otro proceso de sync ya subió este mismo archivo? Reutilizar su URL (sin duplicar ni gastar cupo).
            val key = fileKey(file)
            val alreadyUploaded = uploadedUrlByFileKey[key]
            if (ProductMarketplacePolicy.isHttpUrl(alreadyUploaded)) {
                slots[index] = slot.copy(url = alreadyUploaded!!.trim())
                anyUploaded = true
                continue
            }

            val isReplacement = freeReplacements > 0
            if (!isReplacement && !BillingManager.hasCloudSpaceAvailable(context)) {
                Log.w(TAG, "Límite de nube alcanzado para producto ${product.id} (slot $index).")
                pendingByQuota++
                anyPending = true
                continue
            }

            val suffix = if (index == 0) "main" else "extra_$index"
            val basePath = "users/$userId/products/${product.id}_${suffix}_${System.currentTimeMillis()}"
            // Primero la miniatura para las tarjetas (ver ProductImageThumbnails). Si sale bien, la foto
            // completa se nombra `_v2`, así las tarjetas saben que existe; si no, se nombra como siempre.
            val thumbPath = basePath + ProductImageThumbnails.THUMB_SUFFIX
            val thumbUploaded = ProductMarketplacePolicy.isHttpUrl(
                runCatching { SupabaseManager.uploadThumbnail(BUCKET, thumbPath, file) }.getOrNull()
            )
            val storagePath = if (thumbUploaded) basePath + ProductImageThumbnails.FULL_SUFFIX else "$basePath.webp"
            val uploadedUrl = runCatching {
                SupabaseManager.uploadImage(BUCKET, storagePath, file, allowDataUriFallback = false)
            }.getOrNull()
            if (thumbUploaded && !ProductMarketplacePolicy.isHttpUrl(uploadedUrl)) {
                runCatching { SupabaseManager.deleteImage(BUCKET, thumbPath) }
            }

            if (ProductMarketplacePolicy.isHttpUrl(uploadedUrl)) {
                val cleanUrl = uploadedUrl!!.trim()
                uploadedUrlByFileKey[key] = cleanUrl
                slots[index] = slot.copy(url = cleanUrl)
                anyUploaded = true
                if (isReplacement) freeReplacements--
            } else {
                // Se deja pendiente (URL vacía) para reintentar; nunca se guarda base64.
                pendingByFailure++
                slots[index] = slot.copy(url = "")
                anyPending = true
            }
        }

        ProductMarketplacePolicy.writeSlots(product, slots)
        product.marketplaceEligible = ProductMarketplacePolicy.evaluateEntity(product).isPublishedInMarketplace

        if (!anyPending) {
            cleanupReplacedRemotePhotos(userId, product, remoteDoc)
        }

        // Avisar al vendedor si hay fotos que los compradores no verán (o borrar el aviso si ya se subieron).
        try {
            val pendingTotal = pendingByQuota + pendingByFailure
            if (pendingTotal == 0) {
                ProductPhotoUploadNotice.clear(context, product.id)
            } else {
                ProductPhotoUploadNotice.record(
                    context = context,
                    userId = userId,
                    productId = product.id,
                    productName = product.nombre,
                    pendingCount = pendingTotal,
                    reason = if (pendingByQuota > 0) ProductPhotoUploadNotice.Reason.QUOTA
                    else ProductPhotoUploadNotice.Reason.UPLOAD_FAILED
                )
            }
        } catch (e: Exception) {
            ErrorReporter.report(TAG, e, "No se pudo registrar el aviso de fotos pendientes")
        }

        return PhotoSyncResult(anyUploaded = anyUploaded, anyPending = anyPending)
    }

    private suspend fun fetchRemoteDoc(userId: String, productId: String): DocumentSnapshot? =
        runCatching {
            FirebaseFirestore.getInstance()
                .collection("users").document(userId)
                .collection("inventory").document(productId)
                .get().await()
        }.getOrNull()?.takeIf { it.exists() }

    /**
     * Compara las URLs que tiene hoy el documento remoto con las finales del producto y borra de
     * Supabase solo las que pertenecen a este producto y ya no se usan (foto reemplazada o eliminada).
     * Nunca borra URLs subidas en esta sesión por otro proceso de sync (pueden estar aún escribiéndose).
     */
    private suspend fun cleanupReplacedRemotePhotos(
        userId: String,
        product: ProductEntity,
        prefetchedDoc: DocumentSnapshot?
    ) {
        try {
            val doc = prefetchedDoc ?: fetchRemoteDoc(userId, product.id) ?: return
            val previous = ProductMarketplacePolicy.extractPhotoUrlsFromDocument(doc)
            val current = product.allRemotePhotoUrls().toSet()
            val freshThisSession = uploadedUrlByFileKey.values.toSet()
            val ownPrefix = "users/$userId/products/${product.id}_"
            val orphans = previous.filter { url ->
                url !in current && url !in freshThisSession && url.contains("$BUCKET/") &&
                    url.substringAfter("$BUCKET/").startsWith(ownPrefix)
            }
            if (orphans.isNotEmpty()) {
                deleteAllRemotePhotos(orphans)
                SupabaseManager.releaseCommercialCloudUsage(orphans.size)
                Log.d(TAG, "Eliminadas ${orphans.size} fotos reemplazadas del producto ${product.id}")
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudieron limpiar fotos reemplazadas de ${product.id}: ${e.message}")
        }
    }

    fun buildFirestoreAdditivePhotoFields(product: ProductEntity): Map<String, Any> {
        val urls = ProductMarketplacePolicy.readSlots(product)
            .map { it.url }
            .filter { ProductMarketplacePolicy.isHttpUrl(it) }
        val eligibility = ProductMarketplacePolicy.evaluateEntity(product)
        return mapOf(
            "photoUrls" to urls,
            "cardAspectRatio" to ProductMarketplacePolicy.CardFormat.fromCode(product.cardAspectRatio).code,
            "publishToMarketplace" to product.publishToMarketplace,
            "marketplaceEligible" to eligibility.isPublishedInMarketplace,
            "aiEnhanced" to product.aiEnhanced
        )
    }

    suspend fun deleteAllRemotePhotos(urls: List<String>) {
        urls.distinct().forEach { url ->
            if (url.contains("$BUCKET/")) {
                val path = url.substringAfter("$BUCKET/").substringBefore("?")
                if (path.isNotBlank()) {
                    runCatching { SupabaseManager.deleteImage(BUCKET, path) }
                    // Su miniatura, si la tiene.
                    ProductImageThumbnails.thumbnailPath(path)?.let { thumb ->
                        runCatching { SupabaseManager.deleteImage(BUCKET, thumb) }
                    }
                }
            }
        }
    }
}
