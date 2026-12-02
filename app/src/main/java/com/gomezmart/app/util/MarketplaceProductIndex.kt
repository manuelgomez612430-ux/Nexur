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
 * - Para pintar al instante se usa la caché local de Firestore (0 lecturas cobradas).
 * - Al abrir o refrescar el Mercado se pide SIEMPRE la lista completa al servidor y reemplaza la caché.
 *   No depende del reloj del teléfono ni de un cursor guardado.
 *
 * Devuelve `null` si el índice todavía no existe (funciones sin desplegar o sin llenar): en ese caso
 * el Mercado usa la carga antigua y el usuario no nota diferencia.
 */
object MarketplaceProductIndex {

    const val COLLECTION = "marketplace_products"

    private const val TAG = "MarketplaceProductIndex"
    private const val PREFS = "marketplace_index_cache"
    private const val KEY_LAST_FULL = "products_last_full_at"
    private const val KEY_KNOWN_COUNT = "products_known_count"

    private const val MAX_PRODUCTS = 1000L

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
                // Siempre la lista completa desde el servidor: son pocos documentos y así ningún
                // teléfono se queda con un Mercado viejo (antes: caché + cambios desde un cursor).
                val full = activeQuery(db).get(Source.SERVER).await()
                if (full.isEmpty) return@withContext null // Índice aún sin llenar.
                prefs.edit()
                    .putLong(KEY_LAST_FULL, System.currentTimeMillis())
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
