package com.gomezmart.app.featured

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Contadores para el rendimiento del vendedor (las reglas solo permiten sumar +1):
 * - `product_metrics/{productKey}`: `viewsCount` (ficha abierta) y `clicksCount` (agregar al
 *   carrito, pedir, chatear).
 * - `store_metrics/{ownerUid}_{TIPO}/days/{yyyyMMdd}` (UTC): `pageVisits`, `productViews`, `productClicks`.
 *
 * Una vista por producto/página por sesión de la app; el dueño no se cuenta a sí mismo.
 * Todo falla en silencio: el comprador nunca ve un error por esto.
 */
object BusinessMetrics {

    private val seen = HashSet<String>()
    /** productKey que funcionó para cada "tienda|producto" (inventory o products). */
    private val resolvedKeys = HashMap<String, String>()

    private fun day(): String = SimpleDateFormat("yyyyMMdd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }.format(Date())

    private fun isSelf(storeId: String): Boolean =
        FirebaseAuth.getInstance().currentUser?.uid == storeId

    private fun signedIn(): Boolean = FirebaseAuth.getInstance().currentUser != null

    private fun firstTime(key: String): Boolean = synchronized(seen) { seen.add(key) }

    private fun normalizeType(storeType: String): String = when (storeType.uppercase(Locale.US)) {
        "HOTEL" -> "HOTEL"
        "LOANS" -> "LOANS"
        else -> "PRODUCTS"
    }

    /** Claves posibles en `marketplace_products` (el índice usa `{uid}_{coleccion}_{id}`). */
    internal fun candidateKeys(storeId: String, productId: String, storeType: String): List<String> =
        if (normalizeType(storeType) == "HOTEL") listOf("${storeId}_hotel_room_types_$productId")
        else listOf("${storeId}_inventory_$productId", "${storeId}_products_$productId")

    fun pageVisit(storeId: String, storeType: String) {
        if (storeId.isBlank() || !signedIn() || isSelf(storeId)) return
        val type = normalizeType(storeType)
        if (!firstTime("page|$storeId|$type")) return
        bumpStore(storeId, type, "pageVisits")
    }

    fun productView(storeId: String, productId: String, storeType: String) =
        productEvent(storeId, productId, storeType, "viewsCount", "productViews", dedupe = true)

    fun productClick(storeId: String, productId: String, storeType: String) =
        productEvent(storeId, productId, storeType, "clicksCount", "productClicks", dedupe = true)

    private fun productEvent(storeId: String, productId: String, storeType: String, field: String, storeField: String, dedupe: Boolean) {
        if (storeId.isBlank() || productId.isBlank() || !signedIn() || isSelf(storeId)) return
        if (dedupe && !firstTime("$field|$storeId|$productId")) return
        val type = normalizeType(storeType)
        bumpStore(storeId, type, storeField)
        val cacheKey = "$storeId|$productId"
        val known = synchronized(resolvedKeys) { resolvedKeys[cacheKey] }
        val keys = known?.let { listOf(it) } ?: candidateKeys(storeId, productId, type)
        bumpProduct(keys, 0, field, cacheKey)
    }

    /** Prueba las claves en orden: la regla rechaza las que no existen en el índice. */
    private fun bumpProduct(keys: List<String>, index: Int, field: String, cacheKey: String) {
        val key = keys.getOrNull(index) ?: return
        runCatching {
            FirebaseFirestore.getInstance().collection("product_metrics").document(key)
                .set(mapOf(field to FieldValue.increment(1)), SetOptions.merge())
                .addOnSuccessListener { synchronized(resolvedKeys) { resolvedKeys[cacheKey] = key } }
                .addOnFailureListener { bumpProduct(keys, index + 1, field, cacheKey) }
        }
    }

    private fun bumpStore(storeId: String, type: String, field: String) {
        runCatching {
            FirebaseFirestore.getInstance().collection("store_metrics").document("${storeId}_$type")
                .collection("days").document(day())
                .set(mapOf(field to FieldValue.increment(1)), SetOptions.merge())
                .addOnFailureListener { /* silencio */ }
        }
    }
}
