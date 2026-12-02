package com.gomezmart.app.util

import android.content.Context
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Lo que de verdad ven los compradores: lee el índice público del Mercado (`marketplace_products`,
 * lo mantienen las Cloud Functions) y la tienda publicada (`marketplace_stores/{uid}_{RUBRO}`).
 *
 * El inventario usa esto para que "En Mercado" no sea solo lo que el dueño marcó, sino lo que
 * realmente aparece. Si no hay red o falla la lectura devuelve null y el inventario muestra el
 * estado local de siempre.
 */
object MarketplaceVisibilityChecker {

    private const val TAG = "MarketVisibility"

    data class State(
        /** Ids de producto (`productId`) activos en el índice del Mercado. */
        val indexedProductIds: Set<String>,
        /** La tienda está publicada (en línea y no suspendida). */
        val storeOnline: Boolean
    )

    /** Dueño efectivo del negocio: el propio usuario o, en modo colaborador, el dueño. */
    fun effectiveOwnerUid(context: Context): String? {
        val user = FirebaseAuth.getInstance().currentUser ?: return null
        if (user.isAnonymous) return null
        val prefs = context.applicationContext.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        return if (prefs.getBoolean("is_collaborator_mode", false)) {
            prefs.getString("collaborator_owner_id", null)?.takeIf { it.isNotBlank() }
        } else {
            user.uid
        }
    }

    suspend fun load(context: Context, businessType: String): State? = withContext(Dispatchers.IO) {
        val ownerUid = effectiveOwnerUid(context) ?: return@withContext null
        val type = businessType.trim().uppercase().ifBlank { "PRODUCTS" }
        try {
            val db = FirebaseFirestore.getInstance()
            val store = db.collection("marketplace_stores").document("${ownerUid}_$type")
                .get(Source.SERVER).await()
            val products = db.collection(MarketplaceProductIndex.COLLECTION)
                .whereEqualTo("ownerUid", ownerUid)
                .whereEqualTo("active", true)
                .get(Source.SERVER).await()
            State(
                indexedProductIds = products.documents.mapNotNull { it.getString("productId") }.toSet(),
                storeOnline = store.exists()
            )
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo leer el estado del Mercado: ${e.message}")
            null
        }
    }

    /**
     * Igual que [load] pero en tiempo real: avisa cada vez que el servidor publica, actualiza o retira
     * un producto de la tienda (o enciende/apaga la tienda). Devuelve null si no hay cuenta.
     * Hay que llamar a `remove()` del resultado al salir de la pantalla.
     */
    fun listen(context: Context, businessType: String, onChange: (State) -> Unit): com.google.firebase.firestore.ListenerRegistration? {
        val ownerUid = effectiveOwnerUid(context) ?: return null
        val type = businessType.trim().uppercase().ifBlank { "PRODUCTS" }
        val db = FirebaseFirestore.getInstance()
        var ids: Set<String>? = null
        var online: Boolean? = null
        fun emit() {
            val i = ids ?: return
            val o = online ?: return
            onChange(State(i, o))
        }
        val storeReg = db.collection("marketplace_stores").document("${ownerUid}_$type")
            .addSnapshotListener(com.google.firebase.firestore.MetadataChanges.INCLUDE) { snap, err ->
                if (err != null || snap == null) return@addSnapshotListener
                // Sin confirmar del servidor todavía: no adivinar.
                if (snap.metadata.isFromCache && !snap.exists()) return@addSnapshotListener
                online = snap.exists()
                emit()
            }
        val productsReg = db.collection(MarketplaceProductIndex.COLLECTION)
            .whereEqualTo("ownerUid", ownerUid)
            .whereEqualTo("active", true)
            .addSnapshotListener(com.google.firebase.firestore.MetadataChanges.INCLUDE) { snap, err ->
                if (err != null || snap == null) {
                    if (err != null) Log.w(TAG, "Escucha del Mercado falló: ${err.message}")
                    return@addSnapshotListener
                }
                if (snap.metadata.isFromCache) return@addSnapshotListener
                ids = snap.documents.mapNotNull { it.getString("productId") }.toSet()
                emit()
            }
        return com.google.firebase.firestore.ListenerRegistration {
            storeReg.remove()
            productsReg.remove()
        }
    }

    /** Qué le falta a un producto para salir en el Mercado (mismas reglas que el servidor). */
    fun missingRequirements(result: ProductMarketplacePolicy.EligibilityResult): List<String> {
        val missing = mutableListOf<String>()
        if (!result.hasValidName) missing += "un nombre de al menos 3 letras"
        if (!result.hasValidPrice) missing += "un precio mayor a 0"
        if (!result.hasValidCategory) missing += "una categoría"
        if (!result.hasValidPhoto) missing += "una foto subida a la nube"
        if (!result.hasValidDescription) missing += "una descripción"
        return missing
    }
}
