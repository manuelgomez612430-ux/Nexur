package com.gomezmart.app.util

import android.widget.ImageView
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.R
import java.util.concurrent.ConcurrentHashMap

/**
 * Resuelve y carga la miniatura de un producto dentro de tarjetas de pedido (chat, entregas y
 * pedidos del comprador). Si un pedido antiguo llegó sin `photoUrl` en `CartItem`, consulta una
 * sola vez `users/{storeId}/inventory/{productId}` y guarda el resultado en caché en memoria.
 */
object OrderProductPhotoHelper {

    private val photoCache = ConcurrentHashMap<String, String>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()

    fun loadOrderItemPhoto(
        imageView: ImageView,
        photoUrl: String?,
        storeId: String?,
        productId: String?,
        fallbackPhotoUrl: String? = null
    ) {
        val directUrl = photoUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackPhotoUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (directUrl != null) {
            imageView.tag = directUrl
            ProductCardVisualHelper.loadProductImage(
                imageView = imageView,
                model = directUrl,
                centerCrop = true,
                placeholderRes = R.drawable.gomezmart_icon,
                preferThumbnail = true
            )
            return
        }

        val cleanStore = storeId?.trim().orEmpty()
        val cleanProd = productId?.trim().orEmpty()
        if (cleanStore.isEmpty() || cleanProd.isEmpty()) {
            imageView.tag = null
            ProductCardVisualHelper.loadProductImage(
                imageView = imageView,
                model = null,
                centerCrop = true,
                placeholderRes = R.drawable.gomezmart_icon
            )
            return
        }

        val key = "$cleanStore/$cleanProd"
        imageView.tag = key
        val cached = photoCache[key]
        if (cached != null) {
            ProductCardVisualHelper.loadProductImage(
                imageView = imageView,
                model = cached.takeIf { it.isNotEmpty() },
                centerCrop = true,
                placeholderRes = R.drawable.gomezmart_icon,
                preferThumbnail = true
            )
            return
        }

        // Mostrar placeholder inmediato mientras resolvemos en segundo plano.
        ProductCardVisualHelper.loadProductImage(
            imageView = imageView,
            model = null,
            centerCrop = true,
            placeholderRes = R.drawable.gomezmart_icon
        )

        if (!inFlight.add(key)) return
        FirebaseFirestore.getInstance()
            .collection("users")
            .document(cleanStore)
            .collection("inventory")
            .document(cleanProd)
            .get()
            .addOnSuccessListener { doc ->
                val resolved = extractPhotoUrl(doc.getString("photoUrl"), doc.get("photoUrls"))
                photoCache[key] = resolved
                if (resolved.isNotEmpty() && imageView.tag == key && imageView.isAttachedToWindow) {
                    ProductCardVisualHelper.loadProductImage(
                        imageView = imageView,
                        model = resolved,
                        centerCrop = true,
                        placeholderRes = R.drawable.gomezmart_icon,
                        preferThumbnail = true
                    )
                }
            }
            .addOnCompleteListener {
                inFlight.remove(key)
            }
    }

    internal fun extractPhotoUrl(primaryUrl: String?, photoUrlsRaw: Any?): String {
        val cleanPrimary = primaryUrl?.trim().orEmpty()
        if (cleanPrimary.isNotEmpty()) return cleanPrimary
        val list = photoUrlsRaw as? List<*> ?: return ""
        return list.firstOrNull { it is String && it.isNotBlank() }?.toString()?.trim().orEmpty()
    }
}
