package com.gomezmart.app.ads

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions

/**
 * Vistas y clics de los Destacados, para mostrar el resultado a los comercios.
 *
 * Se guardan aparte de la campaña, en `featured_metrics/{campaignId}` (`impressionsCount`,
 * `clicksCount`), y las reglas solo permiten sumar +1: nadie puede tocar la campaña.
 * - Vista: una por campaña en cada carga del Mercado ([newLoad] reinicia).
 * - Clic: cada toque.
 * Todo falla en silencio: sin internet Firestore guarda el +1 y lo envía después; si la regla lo
 * rechaza, se ignora. El comprador nunca ve un error.
 */
object FeaturedMetrics {

    private const val COLLECTION = "featured_metrics"
    private val seenThisLoad = HashSet<String>()

    /** Nueva carga del Mercado (entrada o pull-to-refresh): las vistas vuelven a contarse. */
    fun newLoad() = synchronized(seenThisLoad) { seenThisLoad.clear() }

    fun impression(db: FirebaseFirestore, campaignId: String) {
        val first = synchronized(seenThisLoad) { seenThisLoad.add(campaignId) }
        if (first) bump(db, campaignId, "impressionsCount")
    }

    fun click(db: FirebaseFirestore, campaignId: String) = bump(db, campaignId, "clicksCount")

    private fun bump(db: FirebaseFirestore, campaignId: String, field: String) {
        if (campaignId.isBlank()) return
        runCatching {
            db.collection(COLLECTION).document(campaignId)
                .set(mapOf(field to FieldValue.increment(1)), SetOptions.merge())
                .addOnFailureListener { /* silencio: métrica perdida, el Mercado sigue igual */ }
        }
    }
}
