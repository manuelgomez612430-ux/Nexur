package com.gomezmart.app.buyer

import com.gomezmart.app.util.AiCreditsApi
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject

/**
 * Perfil de comprador (pedidos confiables). Todo lo verificado lo decide el servidor
 * (functions/buyerTrust.js); la app solo muestra y manda datos.
 */
data class BuyerAddress(
    val street: String = "",
    val district: String = "",
    val city: String = "",
    val countryCode: String = "",
    val reference: String = "",
    val lat: Double = 0.0,
    val lng: Double = 0.0
) {
    val hasPoint: Boolean get() = lat != 0.0 || lng != 0.0
    fun oneLine(): String = listOf(street, district, city).filter { it.isNotBlank() }.distinct().joinToString(", ")
}

data class BuyerStats(
    val delivered: Int = 0,
    val noShow: Int = 0,
    val phoneVerified: Boolean = false,
    val identityVerified: Boolean = false,
    val emailVerified: Boolean = false
)

data class BuyerProfile(
    val firstName: String = "",
    val lastName: String = "",
    val phoneVerified: Boolean = false,
    val phoneMasked: String = "",
    val identityVerified: Boolean = false,
    val emailVerified: Boolean = false,
    val emailMasked: String = "",
    val address: BuyerAddress? = null,
    val ready: Boolean = false,
    val stats: BuyerStats = BuyerStats()
) {
    val fullName: String get() = "$firstName $lastName".trim()
    /** Correo verificado o celular verificado por SMS (el SMS es opcional). */
    val hasVerifiedContact: Boolean get() = emailVerified || phoneVerified
    /** Lo que ve el negocio como forma de contacto. */
    val contactLabel: String get() = when {
        phoneVerified -> phoneMasked
        emailVerified -> emailMasked
        else -> ""
    }
}

/** Qué formas de entrega puede usar el comprador en una tienda (lo decide el servidor). */
data class StoreOrderOptions(
    val storeId: String,
    val pickup: Boolean,
    val delivery: Boolean,
    val shipping: Boolean,
    val offersPickup: Boolean,
    val offersDelivery: Boolean,
    val offersShipping: Boolean,
    val shipsGlobal: Boolean,
    val storeCity: String,
    val deliveryFee: Double,
    val freeDeliveryMin: Double,
    val shippingNote: String
) {
    val anyAllowed: Boolean get() = pickup || delivery || shipping
}

object BuyerProfileApi {

    data class Reply<T>(val value: T?, val ok: Boolean, val code: String = "", val message: String = "")

    fun parseAddress(o: JSONObject?): BuyerAddress? {
        if (o == null) return null
        val a = BuyerAddress(
            street = o.optString("street"),
            district = o.optString("district"),
            city = o.optString("city"),
            countryCode = o.optString("countryCode"),
            reference = o.optString("reference"),
            lat = o.optDouble("lat", 0.0).takeIf { !it.isNaN() } ?: 0.0,
            lng = o.optDouble("lng", 0.0).takeIf { !it.isNaN() } ?: 0.0
        )
        return if (a.street.isBlank()) null else a
    }

    fun parseStats(o: JSONObject?): BuyerStats = BuyerStats(
        delivered = o?.optInt("delivered") ?: 0,
        noShow = o?.optInt("noShow") ?: 0,
        phoneVerified = o?.optBoolean("phoneVerified") ?: false,
        identityVerified = o?.optBoolean("identityVerified") ?: false,
        emailVerified = o?.optBoolean("emailVerified") ?: false
    )

    fun parseProfile(o: JSONObject?): BuyerProfile {
        if (o == null) return BuyerProfile()
        return BuyerProfile(
            firstName = o.optString("firstName"),
            lastName = o.optString("lastName"),
            phoneVerified = o.optBoolean("phoneVerified"),
            phoneMasked = o.optString("phoneMasked"),
            identityVerified = o.optBoolean("identityVerified"),
            emailVerified = o.optBoolean("emailVerified"),
            emailMasked = o.optString("emailMasked"),
            address = if (o.isNull("address")) null else parseAddress(o.optJSONObject("address")),
            ready = o.optBoolean("ready"),
            stats = parseStats(o.optJSONObject("stats"))
        )
    }

    private fun <T> map(r: AiCreditsApi.CallResult, f: (JSONObject) -> T): Reply<T> =
        if (r.ok) Reply(f(r.result ?: JSONObject()), true) else Reply(null, false, r.code, r.message)

    suspend fun get(): Reply<BuyerProfile> =
        map(AiCreditsApi.call("getBuyerProfile", JSONObject())) { parseProfile(it) }

    suspend fun saveName(firstName: String, lastName: String): Reply<BuyerProfile> =
        map(AiCreditsApi.call("saveBuyerProfile", JSONObject().put("firstName", firstName).put("lastName", lastName))) { parseProfile(it) }

    suspend fun saveAddress(a: BuyerAddress?): Reply<BuyerProfile> {
        val payload = if (a == null) JSONObject.NULL else JSONObject()
            .put("street", a.street).put("district", a.district).put("reference", a.reference)
            .put("city", a.city).put("countryCode", a.countryCode)
            .put("lat", a.lat).put("lng", a.lng)
        return map(AiCreditsApi.call("saveBuyerProfile", JSONObject().put("address", payload))) { parseProfile(it) }
    }

    suspend fun confirmPhone(): Reply<BuyerProfile> =
        map(AiCreditsApi.call("confirmBuyerPhone", JSONObject())) { parseProfile(it) }

    fun parseOrderOptions(o: JSONObject?): List<StoreOrderOptions> {
        val arr = o?.optJSONArray("stores") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val s = arr.optJSONObject(i) ?: return@mapNotNull null
            val allowed = s.optJSONObject("allowed")
            val offers = s.optJSONObject("offers")
            StoreOrderOptions(
                storeId = s.optString("storeId"),
                pickup = allowed?.optBoolean("PICKUP") ?: false,
                delivery = allowed?.optBoolean("DELIVERY") ?: false,
                shipping = allowed?.optBoolean("SHIPPING") ?: false,
                offersPickup = offers?.optBoolean("PICKUP") ?: false,
                offersDelivery = offers?.optBoolean("DELIVERY") ?: false,
                offersShipping = offers?.optBoolean("SHIPPING") ?: false,
                shipsGlobal = s.optBoolean("shipsGlobal"),
                storeCity = s.optString("storeCity"),
                deliveryFee = s.optDouble("deliveryFee", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                freeDeliveryMin = s.optDouble("freeDeliveryMin", 0.0).takeIf { !it.isNaN() } ?: 0.0,
                shippingNote = s.optString("shippingNote")
            )
        }
    }

    /** Formas de entrega válidas para cada tienda del carrito, según dónde vive el comprador. */
    suspend fun orderOptions(storeIds: List<String>): Reply<List<StoreOrderOptions>> =
        map(AiCreditsApi.call("getOrderOptions", JSONObject().put("storeIds", JSONArray(storeIds)))) { parseOrderOptions(it) }

    /** Envía al correo de la cuenta el enlace de verificación (cuentas con correo y contraseña). */
    suspend fun sendEmailVerification(): Boolean = runCatching {
        com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.sendEmailVerification()?.await()
        true
    }.getOrDefault(false)

    /** Copia local de la regla del servidor (functions/buyerTrust.js looksLikeRealName). Pura. */
    private val placeholderNames = setOf(
        "cliente", "comprador", "usuario", "user", "test", "prueba", "asd", "asdf", "qwe", "qwerty", "xd", "xxx",
        "nn", "na", "no", "si", "ninguno", "nadie", "anonimo", "anonymous", "admin", "hola", "jaja", "jajaja",
        "lol", "abc", "aaa", "nombre", "apellido", "sin nombre", "gomezmart", "nexur", "tienda", "fulano", "mengano"
    )

    fun looksLikeRealName(part: String): Boolean {
        val clean = java.text.Normalizer.normalize(part.trim(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "").lowercase().replace(Regex("\\s+"), " ")
        if (!Regex("^[\\p{L} .'-]+$").matches(clean)) return false
        if (clean.count { it.isLetter() } < 2) return false
        if (clean in placeholderNames || clean.split(" ").any { it in placeholderNames }) return false
        if (Regex("(.)\\1\\1").containsMatchIn(clean.replace(" ", ""))) return false
        if (!Regex("[aeiouy]").containsMatchIn(clean)) return false
        return true
    }

    suspend fun deleteProfile(): Reply<BuyerProfile> =
        map(AiCreditsApi.call("deleteBuyerProfile", JSONObject())) { parseProfile(it) }

    data class PlaceOrderRequest(
        val orderId: String,
        val storeId: String,
        val storeName: String,
        val items: List<com.gomezmart.app.data.CartItem>,
        val deliveryType: String, // DELIVERY | PICKUP | SHIPPING (el costo lo pone el servidor)
        val checkoutId: String,
        val paymentMethod: String, // CASH | YAPE_PLIN | CARD_ON_DELIVERY
        val note: String,
        val committed: Boolean
    )

    data class PlacedOrder(
        val orderId: String,
        val deliveryAddress: String,
        val deliveryLat: Double,
        val deliveryLng: Double,
        val totalAmount: Double,
        val deliveryFee: Double
    )

    fun placeOrderPayload(req: PlaceOrderRequest): JSONObject {
        val items = JSONArray()
        req.items.forEach { item ->
            items.put(
                JSONObject()
                    .put("productId", item.productId)
                    .put("productName", item.productName)
                    .put("price", item.price)
                    .put("quantity", item.quantity)
                    .put("category", item.category)
                    .put("photoUrl", item.photoUrl.orEmpty())
            )
        }
        return JSONObject()
            .put("orderId", req.orderId)
            .put("storeId", req.storeId)
            .put("storeName", req.storeName)
            .put("items", items)
            .put("deliveryType", req.deliveryType)
            .put("checkoutId", req.checkoutId)
            .put("paymentMethod", req.paymentMethod)
            .put("note", req.note)
            .put("committed", req.committed)
    }

    suspend fun placeOrder(req: PlaceOrderRequest): Reply<PlacedOrder> =
        map(AiCreditsApi.call("placeOrder", placeOrderPayload(req))) {
            PlacedOrder(
                orderId = it.optString("orderId", req.orderId),
                deliveryAddress = it.optString("deliveryAddress"),
                deliveryLat = it.optDouble("deliveryLat", 0.0),
                deliveryLng = it.optDouble("deliveryLng", 0.0),
                totalAmount = it.optDouble("totalAmount", 0.0),
                deliveryFee = it.optDouble("deliveryFee", 0.0)
            )
        }

    /** "+51 987 654 321", "987654321" → "+51987654321" (Perú por defecto). "" si no es válido. Pura. */
    fun normalizePhoneInput(raw: String, defaultCountryCode: String = "+51"): String {
        val digits = raw.filter { it.isDigit() }
        val e164 = when {
            raw.trim().startsWith("+") -> "+$digits"
            raw.trim().startsWith("00") -> "+${digits.removePrefix("00")}"
            defaultCountryCode == "+51" && digits.length == 9 && digits.startsWith("9") -> "+51$digits"
            digits.length in 7..12 -> "$defaultCountryCode$digits"
            else -> ""
        }
        return if (Regex("^\\+[1-9]\\d{6,14}$").matches(e164)) e164 else ""
    }
}
