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
import com.gomezmart.app.data.ProductStoreConfig
import com.gomezmart.app.databinding.ActivityOrderConfirmBinding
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

/**
 * Pantalla «Confirmar pedido» (estilo Mercado Libre). El pedido lo crea el servidor
 * (`placeOrder`) con el nombre, celular verificado y dirección del perfil de comprador.
 * Devuelve RESULT_OK con EXTRA_ORDER_ID si el pedido se envió.
 */
class OrderConfirmActivity : BaseActivity() {

    companion object {
        const val EXTRA_STORE_ID = "STORE_ID"
        const val EXTRA_STORE_NAME = "STORE_NAME"
        const val EXTRA_ITEMS_JSON = "ITEMS_JSON"
        const val EXTRA_ORDER_ID = "ORDER_ID"

        fun intent(context: Context, storeId: String, storeName: String, items: List<CartItem>): Intent =
            Intent(context, OrderConfirmActivity::class.java)
                .putExtra(EXTRA_STORE_ID, storeId)
                .putExtra(EXTRA_STORE_NAME, storeName)
                .putExtra(EXTRA_ITEMS_JSON, itemsToJson(items))

        fun itemsToJson(items: List<CartItem>): String = JSONArray().apply {
            items.forEach {
                put(
                    JSONObject().put("productId", it.productId).put("productName", it.productName)
                        .put("price", it.price).put("quantity", it.quantity)
                        .put("category", it.category).put("photoUrl", it.photoUrl.orEmpty())
                )
            }
        }.toString()

        fun itemsFromJson(raw: String?): List<CartItem> {
            val arr = runCatching { JSONArray(raw ?: "[]") }.getOrNull() ?: return emptyList()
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

        /** Texto del método de pago para el chat y la vista del negocio. */
        fun paymentLabel(method: String): String = when (method) {
            "YAPE_PLIN" -> "Yape / Plin"
            "CARD_ON_DELIVERY" -> "Tarjeta al recibir"
            "CASH" -> "Efectivo"
            else -> ""
        }
    }

    private lateinit var binding: ActivityOrderConfirmBinding
    private var storeId = ""
    private var storeName = ""
    private var items: List<CartItem> = emptyList()
    private var profile = BuyerProfile()
    private var storeConfig: ProductStoreConfig? = null
    private val orderId = UUID.randomUUID().toString()
    private var sending = false
    private var loaded = false

    private val profileLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        reloadProfile()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityOrderConfirmBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyWindowInsets(binding.toolbarOrderConfirm, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.layoutOrderConfirmBottom, applyTop = false, applyBottom = true)

        storeId = intent.getStringExtra(EXTRA_STORE_ID).orEmpty()
        storeName = intent.getStringExtra(EXTRA_STORE_NAME).orEmpty().ifBlank { "Tienda" }
        items = itemsFromJson(intent.getStringExtra(EXTRA_ITEMS_JSON))
        if (storeId.isBlank() || items.isEmpty()) {
            Toast.makeText(this, "No hay productos para pedir.", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        binding.toolbarOrderConfirm.subtitle = storeName
        binding.toolbarOrderConfirm.setNavigationOnClickListener { finish() }
        binding.btnOrderDelivery.isChecked = true
        binding.toggleOrderDelivery.addOnButtonCheckedListener { _, _, isChecked -> if (isChecked) render() }
        binding.cbOrderCommit.setOnCheckedChangeListener { _, _ -> render() }
        binding.btnOrderChangeAddress.setOnClickListener {
            profileLauncher.launch(BuyerProfileActivity.intent(this, startStep = 3, singleStep = true))
        }
        binding.cardOrderAddress.setOnClickListener { binding.btnOrderChangeAddress.performClick() }
        binding.btnOrderChangeReceiver.setOnClickListener {
            profileLauncher.launch(BuyerProfileActivity.intent(this, startStep = 1, singleStep = true))
        }
        binding.btnOrderConfirm.setOnClickListener { confirm() }

        loadStoreConfig()
        reloadProfile()
    }

    private fun loadStoreConfig() {
        FirebaseFirestore.getInstance().collection("users").document(storeId)
            .collection("settings").document("PRODUCTS").get()
            .addOnSuccessListener { doc ->
                @Suppress("UNCHECKED_CAST")
                val raw = doc.get("product_store_config") as? Map<String, Any>
                if (raw != null) storeConfig = ProductStoreConfig.fromFirestoreMap(raw)
                applyStoreModes()
                render()
            }
    }

    private fun applyStoreModes() {
        val cfg = storeConfig ?: return
        if (!cfg.isConfigured) return
        if (!cfg.offersDelivery && cfg.offersStorePickup) {
            binding.btnOrderPickup.isChecked = true
            binding.btnOrderDelivery.isEnabled = false
        } else if (cfg.offersDelivery && !cfg.offersStorePickup) {
            binding.btnOrderDelivery.isChecked = true
            binding.btnOrderPickup.isEnabled = false
        }
    }

    private fun reloadProfile() {
        lifecycleScope.launch {
            val r = BuyerProfileApi.get()
            if (!r.ok) {
                Toast.makeText(this@OrderConfirmActivity, r.message.ifBlank { "No se pudo cargar tu perfil." }, Toast.LENGTH_LONG).show()
            }
            profile = r.value ?: profile
            loaded = r.ok
            if (r.ok && !profile.ready) {
                // Sin nombre o sin celular verificado no se puede pedir.
                profileLauncher.launch(BuyerProfileActivity.intent(this@OrderConfirmActivity))
                return@launch
            }
            if (profile.address == null && storeConfig?.offersStorePickup != false) {
                binding.btnOrderPickup.isChecked = true
            }
            render()
        }
    }

    private fun isDelivery() = binding.toggleOrderDelivery.checkedButtonId == R.id.btnOrderDelivery

    private fun subtotal() = items.sumOf { it.price * it.quantity }

    private fun shippingFee(): Double {
        if (!isDelivery()) return 0.0
        val cfg = storeConfig
        return if (cfg != null && cfg.isConfigured) {
            ProductStoreScheduleHelper.calculateShipping(subtotal(), cfg, CurrencyManager.getSymbol(this)).fee
        } else {
            5.0
        }
    }

    private fun render() {
        val delivery = isDelivery()
        val address = profile.address
        binding.cardOrderAddress.visibility = if (delivery) View.VISIBLE else View.GONE
        binding.tvOrderAddress.text = address?.oneLine() ?: "Agrega tu dirección"
        binding.tvOrderAddress.setTextColor(getColor(if (address == null) R.color.red_600 else R.color.slate_800))
        binding.tvOrderAddressRef.visibility = if (!address?.reference.isNullOrBlank()) View.VISIBLE else View.GONE
        binding.tvOrderAddressRef.text = "Ref.: ${address?.reference.orEmpty()}"
        binding.btnOrderChangeAddress.text = if (address == null) "Agregar" else "Cambiar"

        val cfg = storeConfig
        val hints = mutableListOf<String>()
        if (cfg != null && cfg.isConfigured) {
            val live = ProductStoreScheduleHelper.evaluateLiveStatus(cfg)
            if (!live.isOpenForImmediateDelivery) hints.add("🕒 ${live.headline} (tu pedido quedará programado)")
            if (delivery) hints.add("🛵 ${ProductStoreScheduleHelper.calculateShipping(subtotal(), cfg, CurrencyManager.getSymbol(this)).summaryLabel}")
        }
        if (!delivery) hints.add("Recoges tu pedido en el local cuando el negocio te avise que está listo.")
        binding.tvOrderDeliveryHint.text = hints.joinToString("\n")
        binding.tvOrderDeliveryHint.visibility = if (hints.isEmpty()) View.GONE else View.VISIBLE

        binding.tvOrderReceiver.text = if (profile.fullName.isBlank()) "Completa tu nombre" else
            "${profile.fullName} · ${profile.phoneMasked.ifBlank { "sin celular" }}"
        val badges = mutableListOf<String>()
        if (profile.phoneVerified) badges.add("✔ Celular verificado")
        if (profile.identityVerified) badges.add("✔ Identidad verificada")
        binding.tvOrderReceiverBadges.text = badges.joinToString("  ·  ")
        binding.tvOrderReceiverBadges.visibility = if (badges.isEmpty()) View.GONE else View.VISIBLE

        binding.tvOrderItems.text = items.joinToString("\n") {
            "${it.quantity} × ${it.productName}  ·  ${CurrencyManager.format(it.price * it.quantity, this)}"
        }
        val fee = shippingFee()
        binding.tvOrderSubtotal.text = CurrencyManager.format(subtotal(), this)
        binding.tvOrderShipping.text = if (delivery) CurrencyManager.format(fee, this) else "Gratis (retiro)"
        binding.tvOrderTotal.text = CurrencyManager.format(subtotal() + fee, this)

        val canSend = loaded && profile.ready && binding.cbOrderCommit.isChecked && !sending &&
            (!delivery || address != null)
        binding.btnOrderConfirm.isEnabled = canSend
        binding.btnOrderConfirm.text = if (sending) "Enviando pedido…" else "Confirmar pedido"
    }

    private fun paymentMethod(): String = when (binding.rgOrderPayment.checkedRadioButtonId) {
        R.id.rbPayYape -> "YAPE_PLIN"
        R.id.rbPayCard -> "CARD_ON_DELIVERY"
        else -> "CASH"
    }

    private fun confirm() {
        if (sending) return
        if (isDelivery() && profile.address == null) {
            binding.btnOrderChangeAddress.performClick()
            return
        }
        sending = true
        render()
        val delivery = isDelivery()
        val method = paymentMethod()
        val note = binding.etOrderNote.text?.toString()?.trim().orEmpty()
        lifecycleScope.launch {
            val r = BuyerProfileApi.placeOrder(
                BuyerProfileApi.PlaceOrderRequest(
                    orderId = orderId,
                    storeId = storeId,
                    storeName = storeName,
                    items = items,
                    deliveryType = if (delivery) "DELIVERY" else "PICKUP",
                    deliveryFee = shippingFee(),
                    paymentMethod = method,
                    note = note,
                    committed = binding.cbOrderCommit.isChecked
                )
            )
            sending = false
            val placed = r.value
            if (!r.ok || placed == null) {
                render()
                when (r.code) {
                    "PROFILE_INCOMPLETE" -> profileLauncher.launch(BuyerProfileActivity.intent(this@OrderConfirmActivity))
                    "ADDRESS_MISSING" -> binding.btnOrderChangeAddress.performClick()
                    "PICKUP_ONLY" -> {
                        binding.btnOrderPickup.isChecked = true
                        showError(r.message)
                    }
                    else -> showError(r.message.ifBlank { "No se pudo enviar el pedido." })
                }
                return@launch
            }
            notifyStore(placed, method)
            Toast.makeText(this@OrderConfirmActivity, "¡Pedido enviado! 🎉 El negocio te confirmará pronto.", Toast.LENGTH_LONG).show()
            setResult(Activity.RESULT_OK, Intent().putExtra(EXTRA_ORDER_ID, placed.orderId))
            finish()
        }
    }

    private fun showError(message: String) {
        AlertDialog.Builder(this)
            .setTitle("No se pudo enviar")
            .setMessage(message)
            .setPositiveButton("Entendido", null)
            .show()
    }

    /** Tarjeta de alerta en el chat directo con el negocio + aviso push (igual que antes). */
    private fun notifyStore(placed: BuyerProfileApi.PlacedOrder, method: String) {
        val myUid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val chatId = ChatRelayManager.buildDirectChatId(myUid, storeId)
        val lead = items.firstOrNull { !it.photoUrl.isNullOrBlank() } ?: items.firstOrNull()
        val count = items.sumOf { it.quantity }
        val destino = if (placed.deliveryAddress == "Retiro en Local") "Retiro en tienda" else "Delivery"
        val app = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                ChatRelayManager.sendDirectMessage(
                    context = app,
                    chatId = chatId,
                    otherUid = storeId,
                    otherName = storeName,
                    messageText = "¡He realizado un pedido de $count producto(s)! 🛍️ $destino · Pago: ${paymentLabel(method)}",
                    messageType = "ORDER_ALERT",
                    productId = lead?.productId.orEmpty(),
                    productPhoto = lead?.photoUrl.orEmpty(),
                    productPrice = placed.totalAmount + placed.deliveryFee,
                    productCategory = lead?.category.orEmpty(),
                    productStoreId = storeId,
                    productStoreName = storeName,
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
