package com.gomezmart.app.util

import android.content.Context
import android.util.Log
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Lee el índice público `marketplace_products` (lo mantienen las Cloud Functions, ver
 * functions/marketplaceProducts.js) gastando lo mínimo:
 *
 * - La lista completa sale de la caché local de Firestore (0 lecturas cobradas).
 * - Al servidor solo se le piden los productos que cambiaron desde la última vez (`updatedAt > cursor`).
 * - Una carga completa cada 24 h, o si la caché perdió documentos, corrige cualquier desajuste.
 *
 * Devuelve `null` si el índice todavía no existe (funciones sin desplegar o sin llenar): en ese caso
 * el Mercado usa la carga antigua y el usuario no nota diferencia.
 */
object MarketplaceProductIndex {

    const val COLLECTION = "marketplace_products"

    private const val TAG = "MarketplaceProductIndex"
    private const val PREFS = "marketplace_index_cache"
    private const val KEY_CURSOR = "products_cursor"
    private const val KEY_LAST_FULL = "products_last_full_at"
    private const val KEY_KNOWN_COUNT = "products_known_count"

    private const val MAX_PRODUCTS = 1000L
    private const val DELTA_PAGE = 300L
    private const val FULL_REFRESH_INTERVAL_MS = 24L * 60 * 60 * 1000
    /** Margen por diferencias de reloj entre instancias de Cloud Functions. */
    private const val CURSOR_OVERLAP_MS = 5L * 60 * 1000

    private fun activeQuery(db: FirebaseFirestore): Query =
        db.collection(COLLECTION).whereEqualTo("active", true).limit(MAX_PRODUCTS)

    /**
     * @param cacheOnly true = solo caché local (para pintar al instante, sin costo).
     */
    suspend fun load(context: Context, db: FirebaseFirestore, cacheOnly: Boolean): List<DocumentSnapshot>? =
        withContext(Dispatchers.IO) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getLong(KEY_LAST_FULL, 0L) == 0L && cacheOnly) return@withContext null

            if (cacheOnly) return@withContext readCache(db)

            try {
                val now = System.currentTimeMillis()
                val cursor = prefs.getLong(KEY_CURSOR, 0L)
                val lastFull = prefs.getLong(KEY_LAST_FULL, 0L)
                val knownCount = prefs.getInt(KEY_KNOWN_COUNT, 0)

                var needFull = cursor <= 0L || lastFull <= 0L || now - lastFull !in 0..FULL_REFRESH_INTERVAL_MS
                var cached: List<DocumentSnapshot>? = null
                if (!needFull) {
                    cached = readCache(db)
                    // La caché de Firestore puede expulsar documentos: si faltan, carga completa.
                    if ((cached?.size ?: 0) < knownCount * 9 / 10) needFull = true
                }

                if (!needFull) {
                    val delta = db.collection(COLLECTION)
                        .whereGreaterThan("updatedAt", cursor - CURSOR_OVERLAP_MS)
                        .orderBy("updatedAt")
                        .limit(DELTA_PAGE)
                        .get(Source.SERVER)
                        .await()
                    if (delta.size() < DELTA_PAGE) {
                        val maxTs = delta.documents.maxOfOrNull { it.getLong("updatedAt") ?: 0L } ?: 0L
                        val merged = if (delta.isEmpty) cached else readCache(db)
                        prefs.edit()
                            .putLong(KEY_CURSOR, maxOf(cursor, maxTs))
                            .putInt(KEY_KNOWN_COUNT, merged?.size ?: 0)
                            .apply()
                        if (!merged.isNullOrEmpty()) return@withContext merged
                    }
                    // Demasiados cambios o caché vacía: mejor una carga completa.
                }

                val full = activeQuery(db).get(Source.SERVER).await()
                if (full.isEmpty) return@withContext null // Índice aún sin llenar.
                val maxTs = full.documents.maxOfOrNull { it.getLong("updatedAt") ?: 0L } ?: now
                prefs.edit()
                    .putLong(KEY_CURSOR, maxTs)
                    .putLong(KEY_LAST_FULL, now)
                    .putInt(KEY_KNOWN_COUNT, full.size())
                    .apply()
                full.documents
            } catch (e: Exception) {
                // Sin red o error del servidor: lo que haya en caché es mejor que nada.
                Log.w(TAG, "No se pudo sincronizar el índice: ${e.message}")
                if (prefs.getLong(KEY_LAST_FULL, 0L) > 0L) readCache(db) else null
            }
        }

    private suspend fun readCache(db: FirebaseFirestore): List<DocumentSnapshot>? =
        runCatching { activeQuery(db).get(Source.CACHE).await().documents }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
}
