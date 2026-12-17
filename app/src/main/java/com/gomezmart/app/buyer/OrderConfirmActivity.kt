package com.gomezmart.app.buyer

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.data.CartItem
import com.gomezmart.app.data.CartStoreGroup
import com.gomezmart.app.data.ProductStoreConfig
import com.gomezmart.app.databinding.ActivityOrderConfirmBinding
import com.gomezmart.app.databinding.ItemOrderConfirmStoreBinding
import com.gomezmart.app.util.ChatRelayManager
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductStoreScheduleHelper
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import com.gomezmart.app.util.tr

/**
 * Pantalla «Confirmar pedido» (estilo Mercado Libre / Temu). Admite varias tiendas: se crea un pedido
 * por tienda (mismo `checkoutId`), cada uno con su forma de entrega. Las formas de entrega que se
 * pueden elegir las decide el servidor (`getOrderOptions`) según lo que ofrece la tienda y dónde vive
 * el comprador; el pedido lo crea el servidor (`placeOrder`) con el perfil verificado del comprador.
 * Devuelve RESULT_OK con EXTRA_SENT_STORE_IDS (tiendas cuyo pedido se envió) y EXTRA_ORDER_ID (el primero).
 */
class OrderConfirmActivity : BaseActivity() {

    companion object {
        const val EXTRA_GROUPS_JSON = "GROUPS_JSON"
        const val EXTRA_ORDER_ID = "ORDER_ID"
        const val EXTRA_SENT_STORE_IDS = "SENT_STORE_IDS"

        const val PICKUP = "PICKUP"
        const val DELIVERY = "DELIVERY"
        const val SHIPPING = "SHIPPING"

        /** Un solo producto o una sola tienda (detalle de producto, chat). */
        fun intent(context: Context, storeId: String, storeName: String, items: List<CartItem>): Intent =
            intent(context, listOf(CartStoreGroup(storeId, storeName, "", items)))

        /** Carrito con una o varias tiendas. */
        fun intent(context: Context, groups: List<CartStoreGroup>): Intent =
            Intent(context, OrderConfirmActivity::class.java).putExtra(EXTRA_GROUPS_JSON, groupsToJson(groups))

        fun itemsToJson(items: List<CartItem>): JSONArray = JSONArray().apply {
            items.forEach {
                put(
                    JSONObject().put("productId", it.productId).put("productName", it.productName)
                        .put("price", it.price).put("quantity", it.quantity)
                        .put("category", it.category).put("photoUrl", it.photoUrl.orEmpty())
                )
            }
        }

        fun itemsFromJson(arr: JSONArray?): List<CartItem> {
            if (arr == null) return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                CartItem(
                    productId = o.optString("productId"),
                    productName = o.optString("productName"),
                    price = o.optDouble("price", 0.0),
                    quantity = o.optInt("quantity", 1),
                    category = o.optString("category"),
                    photoUrl = o.optString("photoUrl").takeIf { it.isNotBlank() }
                )
            }
        }

        fun groupsToJson(groups: List<CartStoreGroup>): String = JSONArray().apply {
            groups.forEach { g ->
                put(
                    JSONObject().put("storeId", g.storeId).put("storeName", g.storeName)
                        .put("storeLogo", g.storeLogo).put("items", itemsToJson(g.items))
                )
            }
        }.toString()

        fun groupsFromJson(raw: String?): List<CartStoreGroup> {
            val arr = runCatching { JSONArray(raw ?: "[]") }.getOrNull() ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val items = itemsFromJson(o.optJSONArray("items"))
                val sId = o.optString("storeId")
                if (sId.isBlank() || items.isEmpty()) null
                else CartStoreGroup(sId, o.optString("storeName").ifBlank { "Tienda" }, o.optString("storeLogo"), items)
            }
        }

        /** Texto del método de pago para el chat y la vista del negocio. */
        fun paymentLabel(method: String): String = when (method) {
            "YAPE_PLIN" -> "Yape / Plin"
            "CARD_ON_DELIVERY" -> tr(R.string.c_tarjeta_al_recibir)
            "CASH" -> "Efectivo"
            else -> ""
        }

        fun deliveryLabel(type: String): String = when (type) {
            DELIVERY -> "Delivery"
            SHIPPING -> "Envío"
            else -> "Retiro en tienda"
        }

        /**
         * Forma de entrega por defecto: con dirección, la que lleva el pedido a casa; sin dirección, retiro.
         * "" si la tienda no tiene ninguna forma válida para este comprador. Pura.
         */
        fun defaultChoice(opt: StoreOrderOptions?, hasAddress: Boolean): String {
            if (opt == null) return ""
            val order = if (hasAddress) listOf(DELIVERY to opt.delivery, SHIPPING to opt.shipping, PICKUP to opt.pickup)
            else listOf(PICKUP to opt.pickup, DELIVERY to opt.delivery, SHIPPING to opt.shipping)
            return order.firstOrNull { it.second }?.first.orEmpty()
        }

        /** Costo de envío que va a poner el servidor (functions/buyerTrust.js deliveryFeeFor). Pura. */
        fun feeFor(opt: StoreOrderOptions?, type: String, subtotal: Double): Double {
            if (opt == null || type != DELIVERY) return 0.0
            if (opt.freeDeliveryMin > 0 && subtotal >= opt.freeDeliveryMin) return 0.0
            return opt.deliveryFee
        }
    }

    private class StoreState(
        val group: CartStoreGroup,
        val orderId: String = UUID.randomUUID().toString(),
        var options: StoreOrderOptions? = null,
        var config: ProductStoreConfig? = null,
        var choice: String = "",
        var sent: Boolean = false,
        var view: ItemOrderConfirmStoreBinding? = null
    )

    private lateinit var binding: ActivityOrderConfirmBinding
    private var stores: List<StoreState> = emptyList()
    private var profile = BuyerProfile()
    private val checkoutId = UUID.randomUUID().toString()
    private var sending = false
    private var loaded = false
    private var binding_ready = false

    private val profileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        reloadProfile()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOrderConfirmBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.toolbarOrderConfirm, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.layoutOrderConfirmBottom, applyTop = false, applyBottom = true)

        val myUid = FirebaseAuth.getInstance().currentUser?.uid
        stores = groupsFromJson(intent.getStringExtra(EXTRA_GROUPS_JSON))
            .filter { it.storeId != myUid }
            .map { StoreState(it) }
        if (stores.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_no_hay_productos_para_pedir), Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        binding.toolbarOrderConfirm.subtitle =
            if (stores.size == 1) stores.first().group.storeName else tr(R.string.c_tiendas_un_pedido_por_tienda, stores.size)
        binding.toolbarOrderConfirm.setNavigationOnClickListener { finish() }
        binding.cbOrderCommit.setOnCheckedChangeListener { _, _ -> render() }
        binding.btnOrderChangeAddress.setOnClickListener {
            profileLauncher.launch(BuyerProfileActivity.intent(this, startStep = 3, singleStep = true))
        }
        binding.cardOrderAddress.setOnClickListener { binding.btnOrderChangeAddress.performClick() }
        binding.btnOrderChangeReceiver.setOnClickListener {
            profileLauncher.launch(BuyerProfileActivity.intent(this, startStep = 1, singleStep = true))
        }
        binding.btnOrderConfirm.setOnClickListener { confirm() }

        buildStoreCards()
        loadStoreConfigs()
        reloadProfile()
    }

    private fun buildStoreCards() {
        binding.layoutOrderStores.removeAllViews()
        stores.forEach { st ->
            val v = ItemOrderConfirmStoreBinding.inflate(layoutInflater, binding.layoutOrderStores, true)
            st.view = v
            v.tvStoreOrderName.text = if (stores.size > 1) "🏪 ${st.group.storeName}" else "🛍️ Tu pedido"
            v.tvStoreOrderItems.text = st.group.items.joinToString("\n") {
                "${it.quantity} × ${it.productName}  ·  ${CurrencyManager.format(it.price * it.quantity, this)}"
            }
            v.chipsStoreDelivery.setOnCheckedStateChangeListener { _, ids ->
                st.choice = when (ids.firstOrNull()) {
                    R.id.chipStoreDelivery -> DELIVERY
                    R.id.chipStoreShipping -> SHIPPING
                    R.id.chipStorePickup -> PICKUP
                    else -> st.choice
                }
                render()
            }
        }
        binding_ready = true
    }

    /** Horario de cada tienda (para avisar si el pedido quedará programado). */
    private fun loadStoreConfigs() {
        stores.forEach { st ->
            FirebaseFirestore.getInstance().collection("users").document(st.group.storeId)
                .collection("settings").document("PRODUCTS").get()
                .addOnSuccessListener { doc ->
                    @Suppress("UNCHECKED_CAST")
                    val raw = doc.get("product_store_config") as? Map<String, Any>
                    if (raw != null) st.config = ProductStoreConfig.fromFirestoreMap(raw)
                    render()
                }
        }
    }

    private fun reloadProfile() {
        lifecycleScope.launch {
            val r = BuyerProfileApi.get()
            if (!r.ok) {
                Toast.makeText(this@OrderConfirmActivity, r.message.ifBlank { tr(R.string.c_no_se_pudo_cargar_tu_perfil) }, Toast.LENGTH_LONG).show()
            }
            profile = r.value ?: profile
            loaded = r.ok
            if (r.ok && !profile.ready) {
                // Sin nombre real o sin contacto verificado no se puede pedir.
                profileLauncher.launch(BuyerProfileActivity.intent(this@OrderConfirmActivity))
                return@launch
            }
            reloadOptions()
        }
    }

    /** Lo que se puede elegir depende de la dirección del comprador: se vuelve a pedir si cambia. */
    private suspend fun reloadOptions() {
        val r = BuyerProfileApi.orderOptions(stores.map { it.group.storeId })
        if (!r.ok) {
            Toast.makeText(this, r.message.ifBlank { tr(R.string.c_no_se_pudieron_cargar_las_formas) }, Toast.LENGTH_LONG).show()
        }
        val byStore = r.value.orEmpty().associateBy { it.storeId }
        stores.forEach { st ->
            st.options = byStore[st.group.storeId]
            val opt = st.options
            val stillValid = when (st.choice) {
                PICKUP -> opt?.pickup == true
                DELIVERY -> opt?.delivery == true
                SHIPPING -> opt?.shipping == true
                else -> false
            }
            if (!stillValid) st.choice = defaultChoice(opt, profile.address != null)
            st.view?.let { v ->
                val open = !isPaused(st)
                v.chipStorePickup.isEnabled = open && opt?.pickup == true
                v.chipStoreDelivery.isEnabled = open && opt?.delivery == true
                v.chipStoreShipping.isEnabled = open && opt?.shipping == true
                v.chipStorePickup.visibility = if (opt?.offersPickup == true) View.VISIBLE else View.GONE
                v.chipStoreDelivery.visibility = if (opt?.offersDelivery == true) View.VISIBLE else View.GONE
                v.chipStoreShipping.visibility = if (opt?.offersShipping == true) View.VISIBLE else View.GONE
                v.chipStoreShipping.text = if (opt?.shipsGlobal == true) tr(R.string.c_envio_internacional) else tr(R.string.c_envio_nacional)
                when (st.choice) {
                    PICKUP -> v.chipStorePickup.isChecked = true
                    DELIVERY -> v.chipStoreDelivery.isChecked = true
                    SHIPPING -> v.chipStoreShipping.isChecked = true
                    else -> v.chipsStoreDelivery.clearCheck()
                }
            }
        }
        render()
    }

    /** Tienda en pausa (vacaciones o "Pausado" en su editor): no recibe pedidos; el servidor también lo rechaza. */
    private fun isPaused(st: StoreState): Boolean =
        st.config?.availabilityMode == ProductStoreConfig.AVAILABILITY_PAUSED

    private fun storeHint(st: StoreState): String {
        if (isPaused(st)) return tr(R.string.c_esta_tienda_en_pausa_no_recibe)
        val opt = st.options ?: return if (loaded) tr(R.string.c_no_pudimos_ver_como_entrega_esta) else ""
        val lines = mutableListOf<String>()
        if (!opt.anyAllowed) {
            lines.add(
                when {
                    opt.offersDelivery && profile.address == null -> tr(R.string.c_agrega_tu_direccion_para_ver_si)
                    opt.offersDelivery || opt.offersShipping -> tr(R.string.c_esta_tienda_no_entrega_en_tu)
                    else -> tr(R.string.c_esta_tienda_todavia_no_configuro_como)
                }
            )
            return lines.joinToString("\n")
        }
        if (opt.offersDelivery && !opt.delivery && profile.address != null) {
            lines.add(tr(R.string.c_el_delivery_de_esta_tienda_es, opt.storeCity.ifBlank { "su ciudad" }))
        }
        if (opt.offersShipping && !opt.shipping && profile.address != null) {
            lines.add(tr(R.string.c_esta_tienda_solo_envia_dentro_de))
        }
        when (st.choice) {
            PICKUP -> lines.add(tr(R.string.c_recoges_tu_pedido_en_el_local))
            DELIVERY -> if (opt.freeDeliveryMin > 0) {
                lines.add("🎁 Delivery gratis desde ${CurrencyManager.format(opt.freeDeliveryMin, this)}")
            }
            SHIPPING -> lines.add(
                tr(R.string.c_el_costo_del_envio_lo_coordinas) +
                    if (opt.shippingNote.isNotBlank()) "\n${opt.shippingNote}" else ""
            )
        }
        st.config?.takeIf { it.isConfigured }?.let { cfg ->
            val live = ProductStoreScheduleHelper.evaluateLiveStatus(cfg)
            if (!live.isOpenForImmediateDelivery) lines.add(tr(R.string.c_tu_pedido_quedara_programado, live.headline))
        }
        return lines.joinToString("\n")
    }

    private fun sendable(): List<StoreState> = stores.filter { !it.sent && it.choice.isNotEmpty() && !isPaused(it) }

    private fun render() {
        if (!binding_ready) return
        val address = profile.address
        val needsAddress = stores.any { it.choice == DELIVERY || it.choice == SHIPPING }
        binding.cardOrderAddress.visibility = if (needsAddress || address == null) View.VISIBLE else View.GONE
        binding.tvOrderAddress.text = address?.oneLine() ?: tr(R.string.c_agrega_tu_direccion_para_delivery_o)
        binding.tvOrderAddress.setTextColor(getColor(if (address == null) R.color.red_600 else R.color.slate_800))
        binding.tvOrderAddressRef.visibility = if (!address?.reference.isNullOrBlank()) View.VISIBLE else View.GONE
        binding.tvOrderAddressRef.text = tr(R.string.c_ref, address?.reference.orEmpty())
        binding.btnOrderChangeAddress.text = if (address == null) "Agregar" else "Cambiar"

        binding.tvOrderReceiver.text = if (profile.fullName.isBlank()) tr(R.string.c_completa_tu_nombre) else
            "${profile.fullName} · ${profile.contactLabel.ifBlank { "sin contacto verificado" }}"
        val badges = mutableListOf<String>()
        if (profile.phoneVerified) badges.add("✔ Celular verificado")
        if (profile.emailVerified) badges.add("✔ Correo verificado")
        binding.tvOrderReceiverBadges.text = badges.joinToString("  ·  ")
        binding.tvOrderReceiverBadges.visibility = if (badges.isEmpty()) View.GONE else View.VISIBLE

        var subtotal = 0.0
        var fees = 0.0
        var shippingToCoordinate = false
        stores.forEach { st ->
            val v = st.view ?: return@forEach
            val sub = st.group.subtotal
            val fee = feeFor(st.options, st.choice, sub)
            val hint = storeHint(st)
            v.tvStoreOrderHint.text = hint
            v.tvStoreOrderHint.visibility = if (hint.isBlank()) View.GONE else View.VISIBLE
            v.tvStoreOrderShipping.text = when (st.choice) {
                DELIVERY -> if (fee > 0) CurrencyManager.format(fee, this) else "Gratis"
                SHIPPING -> "A coordinar"
                PICKUP -> "Gratis (retiro)"
                else -> "—"
            }
            v.tvStoreOrderTotal.text = CurrencyManager.format(sub + fee, this)
            val paused = isPaused(st)
            v.root.alpha = if (st.sent || paused) 0.5f else 1f
            if (paused) {
                v.chipStorePickup.isEnabled = false
                v.chipStoreDelivery.isEnabled = false
                v.chipStoreShipping.isEnabled = false
            }
            if (st.choice.isNotEmpty() && !st.sent && !paused) {
                subtotal += sub
                fees += fee
                if (st.choice == SHIPPING) shippingToCoordinate = true
            }
        }
        val count = sendable().size
        binding.tvOrderItems.text = when {
            count == 0 -> tr(R.string.c_ningun_pedido_se_puede_enviar_todavia)
            stores.size == 1 -> "1 pedido"
            else -> tr(R.string.c_de_pedidos_uno_por_tienda, count, stores.size)
        }
        binding.tvOrderSubtotal.text = CurrencyManager.format(subtotal, this)
        binding.tvOrderShipping.text = CurrencyManager.format(fees, this) + if (shippingToCoordinate) tr(R.string.c_envio_a_coordinar) else ""
        binding.tvOrderTotal.text = CurrencyManager.format(subtotal + fees, this)

        val addressOk = !needsAddress || address != null
        binding.btnOrderConfirm.isEnabled = loaded && profile.ready && binding.cbOrderCommit.isChecked &&
            !sending && count > 0 && addressOk
        binding.btnOrderConfirm.text = when {
            sending -> "Enviando pedido…"
            count > 1 -> "Confirmar $count pedidos"
            else -> "Confirmar pedido"
        }
    }

    private fun paymentMethod(): String = when (binding.rgOrderPayment.checkedRadioButtonId) {
        R.id.rbPayYape -> "YAPE_PLIN"
        R.id.rbPayCard -> "CARD_ON_DELIVERY"
        else -> "CASH"
    }

    private fun confirm() {
        if (sending) return
        val toSend = sendable()
        if (toSend.isEmpty()) return
        if (toSend.any { it.choice != PICKUP } && profile.address == null) {
            binding.btnOrderChangeAddress.performClick()
            return
        }
        sending = true
        render()
        val method = paymentMethod()
        val note = binding.etOrderNote.text?.toString()?.trim().orEmpty()
        lifecycleScope.launch {
            val failures = mutableListOf<Pair<StoreState, BuyerProfileApi.Reply<BuyerProfileApi.PlacedOrder>>>()
            var firstOrderId = ""
            for (st in toSend) {
                val r = BuyerProfileApi.placeOrder(
                    BuyerProfileApi.PlaceOrderRequest(
                        orderId = st.orderId, // mismo id en reintentos: el servidor no duplica el pedido
                        storeId = st.group.storeId,
                        storeName = st.group.storeName,
                        items = st.group.items,
                        deliveryType = st.choice,
                        checkoutId = checkoutId,
                        paymentMethod = method,
                        note = note,
                        committed = binding.cbOrderCommit.isChecked
                    )
                )
                val placed = r.value
                if (r.ok && placed != null) {
                    st.sent = true
                    if (firstOrderId.isEmpty()) firstOrderId = placed.orderId
                    notifyStore(st, placed, method)
                } else {
                    failures.add(st to r)
                }
            }
            sending = false
            val sentIds = stores.filter { it.sent }.map { it.group.storeId }
            if (failures.isEmpty()) {
                val msg = if (sentIds.size > 1) tr(R.string.c_pedidos_enviados_cada_tienda_te_confirma, sentIds.size)
                else tr(R.string.c_pedido_enviado_el_negocio_te_confirmara)
                com.gomezmart.app.util.AppSounds.play(this@OrderConfirmActivity, com.gomezmart.app.util.AppSounds.Sound.EXITO)
                Toast.makeText(this@OrderConfirmActivity, msg, Toast.LENGTH_LONG).show()
                finishWithResult(sentIds, firstOrderId)
                return@launch
            }
            render()
            val (firstFail, reply) = failures.first()
            when {
                sentIds.isEmpty() && reply.code == "PROFILE_INCOMPLETE" ->
                    profileLauncher.launch(BuyerProfileActivity.intent(this@OrderConfirmActivity))
                sentIds.isEmpty() && reply.code == "ADDRESS_MISSING" -> binding.btnOrderChangeAddress.performClick()
                else -> {
                    val detail = failures.joinToString("\n") { (st, rep) ->
                        "• ${st.group.storeName}: ${rep.message.ifBlank { "no se pudo enviar" }}"
                    }
                    val title = if (sentIds.isEmpty()) tr(R.string.c_no_se_pudo_enviar_2) else tr(R.string.c_algunos_pedidos_no_se_enviaron)
                    val head = if (sentIds.isEmpty()) "" else tr(R.string.c_se_enviaron_pedido_s_estos_quedaron, sentIds.size)
                    AlertDialog.Builder(this@OrderConfirmActivity)
                        .setTitle(title)
                        .setMessage(head + detail)
                        .setPositiveButton(tr(R.string.c_entendido)) { _, _ ->
                            if (sentIds.isNotEmpty()) finishWithResult(sentIds, firstOrderId)
                        }
                        .setOnCancelListener { if (sentIds.isNotEmpty()) finishWithResult(sentIds, firstOrderId) }
                        .show()
                    if (reply.code == "PICKUP_ONLY") {
                        firstFail.choice = defaultChoice(firstFail.options?.copy(delivery = false, shipping = false), false)
                        reloadOptions()
                    }
                }
            }
        }
    }

    private fun finishWithResult(sentStoreIds: List<String>, firstOrderId: String) {
        setResult(
            Activity.RESULT_OK,
            Intent().putExtra(EXTRA_ORDER_ID, firstOrderId)
                .putStringArrayListExtra(EXTRA_SENT_STORE_IDS, ArrayList(sentStoreIds))
        )
        finish()
    }

    /** Tarjeta de alerta en el chat directo con cada negocio + aviso push. */
    private fun notifyStore(st: StoreState, placed: BuyerProfileApi.PlacedOrder, method: String) {
        val myUid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val storeId = st.group.storeId
        val items = st.group.items
        val chatId = ChatRelayManager.buildDirectChatId(myUid, storeId)
        com.gomezmart.app.businesschat.BusinessChatContext.mark(applicationContext, storeId)
        val lead = items.firstOrNull { !it.photoUrl.isNullOrBlank() } ?: items.firstOrNull()
        val count = items.sumOf { it.quantity }
        val app = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                ChatRelayManager.sendDirectMessage(
                    context = app,
                    chatId = chatId,
                    otherUid = storeId,
                    otherName = st.group.storeName,
                    messageText = "¡He realizado un pedido de $count producto(s)! 🛍️ ${deliveryLabel(st.choice)} · Pago: ${paymentLabel(method)}",
                    messageType = "ORDER_ALERT",
                    productId = lead?.productId.orEmpty(),
                    productPhoto = lead?.photoUrl.orEmpty(),
                    productPrice = placed.totalAmount + placed.deliveryFee,
                    productCategory = lead?.category.orEmpty(),
                    productStoreId = storeId,
                    productStoreName = st.group.storeName,
                    linkedOrderId = placed.orderId,
                    deliveryLat = placed.deliveryLat,
                    deliveryLng = placed.deliveryLng,
                    deliveryAddress = placed.deliveryAddress,
                    customPushTitle = "¡Nuevo Pedido! 🛵",
                    customPushBody = "Tienes un pedido nuevo de $count producto(s)",
                    pushType = "order"
                )
            }
        }
    }
}
