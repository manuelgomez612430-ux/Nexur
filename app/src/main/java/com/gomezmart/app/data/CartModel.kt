package com.gomezmart.app.data

import android.content.Context
import com.google.firebase.firestore.Exclude
import com.google.gson.Gson

data class CartItem(
    val productId: String = "",
    val productName: String = "",
    val price: Double = 0.0,
    var quantity: Int = 1,
    val category: String = "",
    val photoUrl: String? = null,
    // Carrito con varias tiendas (estilo Temu): cada producto recuerda de qué tienda es.
    // Nulos en carritos guardados por versiones anteriores (Gson no usa los valores por defecto).
    val storeId: String? = null,
    val storeName: String? = null,
    val storeLogo: String? = null
) {
    @get:Exclude
    val total: Double get() = price * quantity

    /** Clave única en el carrito: el mismo id de producto puede existir en dos tiendas. */
    @get:Exclude
    val cartKey: String get() = CartManager.keyOf(storeId.orEmpty(), productId)
}

/** Productos de una tienda dentro del carrito. Al confirmar se crea un pedido por tienda. */
data class CartStoreGroup(
    val storeId: String,
    val storeName: String,
    val storeLogo: String,
    val items: List<CartItem>
) {
    val subtotal: Double get() = items.sumOf { it.total }
    val count: Int get() = items.sumOf { it.quantity }
}

object CartManager {
    private val items = linkedMapOf<String, CartItem>()

    /** Última tienda en la que se agregó algo (para el botón flotante y pantallas antiguas). */
    var currentStoreId: String = ""
    var currentStoreName: String = ""
    var currentStoreLogo: String = ""

    fun keyOf(storeId: String, productId: String) = "$storeId|$productId"

    @Synchronized
    private fun put(item: CartItem) {
        val sId = item.storeId.orEmpty()
        val known = items.values.firstOrNull { it.storeId == sId }
        currentStoreId = sId
        currentStoreName = item.storeName?.takeIf { it.isNotEmpty() } ?: known?.storeName.orEmpty()
        currentStoreLogo = item.storeLogo?.takeIf { it.isNotEmpty() } ?: known?.storeLogo.orEmpty()
        // Nombre y logo iguales para todos los productos de esa tienda.
        if (!item.storeName.isNullOrEmpty() || !item.storeLogo.isNullOrEmpty()) {
            items.replaceAll { _, v ->
                if (v.storeId == sId) v.copy(
                    storeName = item.storeName?.takeIf { it.isNotEmpty() } ?: v.storeName,
                    storeLogo = item.storeLogo?.takeIf { it.isNotEmpty() } ?: v.storeLogo
                ) else v
            }
        }
        val existing = items[item.cartKey]
        if (existing != null) existing.quantity++ else items[item.cartKey] = item
    }

    @Synchronized
    fun addItem(product: ProductEntity, storeId: String, storeName: String = "", storeLogo: String = "") {
        put(
            CartItem(
                productId = product.id,
                productName = product.nombre ?: "",
                price = product.precioVenta,
                category = product.categoria ?: "",
                photoUrl = product.photoUrl?.takeIf { it.isNotBlank() } ?: product.photoPath?.takeIf { it.isNotBlank() },
                storeId = storeId, storeName = storeName, storeLogo = storeLogo
            )
        )
    }

    @Synchronized
    fun addItemFromMarketplace(product: MarketplaceProduct) {
        put(
            CartItem(
                productId = product.id,
                productName = product.name,
                price = product.price,
                category = product.category,
                photoUrl = product.photoUrl,
                storeId = product.storeId, storeName = product.storeName, storeLogo = product.storeLogoUrl.orEmpty()
            )
        )
    }

    @Synchronized
    fun addItemFromManualData(id: String, name: String, price: Double, cat: String, sId: String, sName: String = "", sLogo: String = "", photo: String? = null) {
        put(CartItem(id, name, price, 1, cat, photo, sId, sName, sLogo))
    }

    /** Quita por clave del carrito ([CartItem.cartKey]) o, por compatibilidad, por id de producto. */
    @Synchronized
    fun removeItem(keyOrProductId: String) {
        if (items.remove(keyOrProductId) == null) {
            items.keys.firstOrNull { items[it]?.productId == keyOrProductId }?.let { items.remove(it) }
        }
        afterChange()
    }

    @Synchronized
    fun updateQuantity(keyOrProductId: String, delta: Int) {
        val key = if (items.containsKey(keyOrProductId)) keyOrProductId
        else items.keys.firstOrNull { items[it]?.productId == keyOrProductId } ?: return
        items[key]?.let {
            it.quantity += delta
            if (it.quantity <= 0) items.remove(key)
        }
        afterChange()
    }

    /** Si se vació la tienda "actual", pasa a la última que quede en el carrito. */
    private fun afterChange() {
        if (items.values.none { it.storeId == currentStoreId }) {
            val last = items.values.lastOrNull()
            currentStoreId = last?.storeId.orEmpty()
            currentStoreName = last?.storeName.orEmpty()
            currentStoreLogo = last?.storeLogo.orEmpty()
        }
    }

    @Synchronized
    fun getItems(): List<CartItem> = items.values.toList()

    @Synchronized
    fun getTotalCount(): Int = items.values.sumOf { it.quantity }

    @Synchronized
    fun getTotalPrice(): Double = items.values.sumOf { it.total }

    @Synchronized
    fun getItemsForStore(storeId: String): List<CartItem> = items.values.filter { it.storeId == storeId }

    @Synchronized
    fun getCountForStore(storeId: String): Int = getItemsForStore(storeId).sumOf { it.quantity }

    @Synchronized
    fun getTotalForStore(storeId: String): Double = getItemsForStore(storeId).sumOf { it.total }

    @Synchronized
    fun containsProduct(storeId: String, productId: String): Boolean = items.containsKey(keyOf(storeId, productId))

    /** El carrito agrupado por tienda, en el orden en que se agregaron. */
    @Synchronized
    fun groups(): List<CartStoreGroup> = groupItems(items.values.toList())

    fun groupItems(list: List<CartItem>): List<CartStoreGroup> =
        list.groupBy { it.storeId.orEmpty() }.map { (sId, its) ->
            CartStoreGroup(
                storeId = sId,
                storeName = its.firstNotNullOfOrNull { it.storeName?.takeIf { n -> n.isNotBlank() } } ?: "Tienda",
                storeLogo = its.firstNotNullOfOrNull { it.storeLogo?.takeIf { l -> l.isNotBlank() } }.orEmpty(),
                items = its
            )
        }

    @Synchronized
    fun storeCount(): Int = items.values.map { it.storeId.orEmpty() }.distinct().size

    /** Quita del carrito los productos de esas tiendas (sus pedidos ya se enviaron). */
    @Synchronized
    fun clearStores(storeIds: Collection<String>) {
        items.entries.removeIf { it.value.storeId.orEmpty() in storeIds }
        afterChange()
    }

    @Synchronized
    fun clear() {
        items.clear()
        currentStoreId = ""
        currentStoreName = ""
        currentStoreLogo = ""
    }

    @Synchronized
    fun save(context: Context) {
        val prefs = context.getSharedPreferences("CartPrefs", Context.MODE_PRIVATE)
        if (items.isEmpty() && currentStoreId.isEmpty()) {
            if (prefs.contains("cart_items") || prefs.contains("store_id")) {
                prefs.edit().clear().apply()
            }
            return
        }
        val gson = Gson()
        val json = gson.toJson(items.values.toList())
        prefs.edit()
            .putString("cart_items", json)
            .putString("store_id", currentStoreId)
            .putString("store_name", currentStoreName)
            .putString("store_logo", currentStoreLogo)
            .apply()
    }

    @Synchronized
    fun load(context: Context) {
        val prefs = context.getSharedPreferences("CartPrefs", Context.MODE_PRIVATE)
        val json = prefs.getString("cart_items", null)
        currentStoreId = prefs.getString("store_id", "") ?: ""
        currentStoreName = prefs.getString("store_name", "") ?: ""
        currentStoreLogo = prefs.getString("store_logo", "") ?: ""
        if (json != null) {
            val gson = Gson()
            // Un carrito guardado corrupto no debe cerrar la app: se descarta.
            val list = runCatching { gson.fromJson(json, Array<CartItem>::class.java)?.toList() }.getOrNull()
            items.clear()
            list?.forEach { raw ->
                // Carritos de versiones anteriores (una sola tienda): la tienda venía aparte.
                val item = if (raw.storeId.isNullOrEmpty()) {
                    raw.copy(storeId = currentStoreId, storeName = currentStoreName, storeLogo = currentStoreLogo)
                } else raw
                items[item.cartKey] = item
            }
        }
    }
}
