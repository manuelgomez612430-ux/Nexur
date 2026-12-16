package com.gomezmart.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.buyer.OrderConfirmActivity
import com.gomezmart.app.data.CartItem
import com.gomezmart.app.data.CartManager
import com.gomezmart.app.data.CartStoreGroup
import com.gomezmart.app.databinding.ActivityCartCheckoutBinding
import com.gomezmart.app.databinding.ItemCartItemBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.FloatingCartHelper
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.launch
import com.gomezmart.app.util.tr

/**
 * Carrito. Puede tener productos de varias tiendas (estilo Temu): al confirmar se crea un pedido
 * por tienda, cada uno con su propia forma de entrega (ver [OrderConfirmActivity]).
 */
class CartCheckoutActivity : BaseActivity() {

    private lateinit var binding: ActivityCartCheckoutBinding
    private lateinit var adapter: CartAdapter

    // «Confirmar pedido»: devuelve las tiendas cuyos pedidos se enviaron (se quitan del carrito).
    private val confirmOrderLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val sent = result.data?.getStringArrayListExtra(OrderConfirmActivity.EXTRA_SENT_STORE_IDS)
            if (sent.isNullOrEmpty()) CartManager.clear() else CartManager.clearStores(sent)
            CartManager.save(this)
            if (CartManager.getItems().isEmpty()) finish() else refresh()
        }
    }

    // Asistente del perfil de comprador antes del primer pedido por WhatsApp.
    private var whatsAppGroup: CartStoreGroup? = null
    private val buyerProfileForWhatsAppLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) whatsAppGroup?.let { fetchStoreContactAndSend(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCartCheckoutBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.toolbarCart, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.layoutCartCheckoutBottomButtons, applyTop = false, applyBottom = true)

        binding.toolbarCart.setNavigationOnClickListener { finish() }
        setupRecyclerView()
        setupListeners()
        refresh()
    }

    private fun setupRecyclerView() {
        adapter = CartAdapter(
            onQtyChange = { key, delta ->
                CartManager.updateQuantity(key, delta)
                CartManager.save(this)
                refresh()
            },
            onRemove = { key ->
                CartManager.removeItem(key)
                CartManager.save(this)
                refresh()
            }
        )
        binding.rvCartItems.layoutManager = LinearLayoutManager(this)
        binding.rvCartItems.adapter = adapter
    }

    private fun setupListeners() {
        binding.btnPlaceOrderGoMezMart.setOnClickListener {
            if (requireLoginForGuest(tr(R.string.c_enviar_un_pedido))) return@setOnClickListener
            val myUid = FirebaseAuth.getInstance().currentUser?.uid
            val groups = CartManager.groups().filter { it.storeId.isNotBlank() && it.storeId != myUid }
            if (groups.isEmpty()) {
                val msg = if (CartManager.getItems().isEmpty()) tr(R.string.c_el_carrito_esta_vacio) else tr(R.string.c_no_puedes_pedir_en_tu_propio)
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            confirmOrderLauncher.launch(OrderConfirmActivity.intent(this, groups))
        }

        binding.btnSendOrderWhatsApp.setOnClickListener {
            if (requireLoginForGuest(tr(R.string.c_enviar_un_pedido))) return@setOnClickListener
            val groups = CartManager.groups()
            when {
                groups.isEmpty() -> Unit
                groups.size == 1 -> startWhatsApp(groups.first())
                else -> AlertDialog.Builder(this)
                    .setTitle(tr(R.string.c_a_que_tienda_le_escribes))
                    .setItems(groups.map { "${it.storeName} (${it.count})" }.toTypedArray()) { _, i -> startWhatsApp(groups[i]) }
                    .setNegativeButton(tr(R.string.c_cancelar), null)
                    .show()
            }
        }

        binding.btnEmptyCartGoShop.setOnClickListener { finish() }
    }

    /** También por WhatsApp se pide el perfil de comprador (nombre real y contacto verificado) la primera vez. */
    private fun startWhatsApp(group: CartStoreGroup) {
        whatsAppGroup = group
        binding.btnSendOrderWhatsApp.isEnabled = false
        lifecycleScope.launch {
            val r = com.gomezmart.app.buyer.BuyerProfileApi.get()
            binding.btnSendOrderWhatsApp.isEnabled = CartManager.getItems().isNotEmpty()
            when {
                r.ok && r.value?.ready == true -> fetchStoreContactAndSend(group)
                r.ok -> buyerProfileForWhatsAppLauncher.launch(
                    com.gomezmart.app.buyer.BuyerProfileActivity.intent(this@CartCheckoutActivity)
                )
                else -> Toast.makeText(this@CartCheckoutActivity, r.message.ifBlank { tr(R.string.c_revisa_tu_conexion) }, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refresh() {
        val groups = CartManager.groups()
        adapter.setGroups(groups)
        binding.tvCheckoutTotal.text = CurrencyManager.format(CartManager.getTotalPrice(), this)
        FloatingCartHelper.updateBadge()

        val empty = groups.isEmpty()
        binding.layoutEmptyCart.visibility = if (empty) View.VISIBLE else View.GONE
        binding.rvCartItems.visibility = if (empty) View.GONE else View.VISIBLE
        binding.layoutCartStoreHeader.visibility = if (empty) View.GONE else View.VISIBLE
        binding.btnPlaceOrderGoMezMart.isEnabled = !empty
        binding.btnSendOrderWhatsApp.isEnabled = !empty
        if (empty) {
            binding.tvCheckoutStoreShippingHint.visibility = View.GONE
            return
        }

        if (groups.size == 1) {
            val g = groups.first()
            binding.tvCartStoreName.text = g.storeName
            if (g.storeLogo.isNotEmpty()) Glide.with(this).load(g.storeLogo).circleCrop().into(binding.ivCartStoreLogo)
            else binding.ivCartStoreLogo.setImageResource(R.drawable.gomezmart_icon)
            binding.tvCheckoutStoreShippingHint.visibility = View.GONE
            binding.btnPlaceOrderGoMezMart.text = tr(R.string.c_continuar_con_el_pedido)
        } else {
            binding.tvCartStoreName.text = tr(R.string.c_tiendas, groups.size)
            binding.ivCartStoreLogo.setImageResource(R.drawable.gomezmart_icon)
            binding.tvCheckoutStoreShippingHint.text =
                tr(R.string.c_se_enviara_un_pedido_a_cada)
            binding.tvCheckoutStoreShippingHint.visibility = View.VISIBLE
            binding.btnPlaceOrderGoMezMart.text = tr(R.string.c_continuar_pedidos, groups.size)
        }
    }

    private fun fetchStoreContactAndSend(group: CartStoreGroup) {
        if (group.storeId.isEmpty()) return
        FirebaseFirestore.getInstance().collection("users").document(group.storeId)
            .collection("settings").document("business")
            .get()
            .addOnSuccessListener { doc -> sendWhatsAppOrder(group, doc.getString("business_phone") ?: "") }
            .addOnFailureListener { sendWhatsAppOrder(group, "") }
    }

    private fun sendWhatsAppOrder(group: CartStoreGroup, phone: String) {
        if (group.items.isEmpty()) return
        val sb = StringBuilder()
        sb.append("🛍️ *NUEVO PEDIDO - GOMEZMART* 🛍️\n")
        sb.append("🏪 *Tienda:* ${group.storeName}\n")
        sb.append("--------------------------------\n")
        group.items.forEach { item ->
            sb.append("• ${item.quantity}x *${item.productName}* - ${CurrencyManager.format(item.total, this)}\n")
        }
        sb.append("--------------------------------\n")
        sb.append("*TOTAL A PAGAR: ${CurrencyManager.format(group.subtotal, this)}*\n\n")
        sb.append(tr(R.string.c_por_favor_confirmeme_la_recepcion_del))

        val message = sb.toString()
        val formattedPhone = CurrencyManager.formatWhatsAppNumber(phone, this)
        val url = if (formattedPhone.isNotEmpty()) {
            "https://api.whatsapp.com/send?phone=$formattedPhone&text=${Uri.encode(message)}"
        } else {
            "https://api.whatsapp.com/send?text=${Uri.encode(message)}"
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_whatsapp_no_esta_instalado), Toast.LENGTH_SHORT).show()
        }
    }

    /** Lista con una cabecera por tienda y sus productos debajo. */
    inner class CartAdapter(
        private val onQtyChange: (String, Int) -> Unit,
        private val onRemove: (String) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private var rows = listOf<Any>() // CartStoreGroup (cabecera) o CartItem
        private var showHeaders = false

        fun setGroups(groups: List<CartStoreGroup>) {
            showHeaders = groups.size > 1
            rows = groups.flatMap { g -> (if (showHeaders) listOf<Any>(g) else emptyList()) + g.items }
            notifyDataSetChanged()
        }

        inner class ItemHolder(val b: ItemCartItemBinding) : RecyclerView.ViewHolder(b.root)
        inner class HeaderHolder(val tv: TextView) : RecyclerView.ViewHolder(tv)

        override fun getItemViewType(position: Int) = if (rows[position] is CartStoreGroup) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 0) {
                val dp = resources.displayMetrics.density
                val tv = TextView(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    setPadding((16 * dp).toInt(), (14 * dp).toInt(), (16 * dp).toInt(), (2 * dp).toInt())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(getColor(R.color.slate_900))
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                }
                return HeaderHolder(tv)
            }
            return ItemHolder(ItemCartItemBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = rows[position]
            if (holder is HeaderHolder && row is CartStoreGroup) {
                holder.tv.text = "🏪 ${row.storeName}  ·  ${CurrencyManager.format(row.subtotal, holder.tv.context)}"
                return
            }
            val item = row as CartItem
            with((holder as ItemHolder).b) {
                tvCartProductName.text = item.productName
                tvCartProductPrice.text = "${CurrencyManager.format(item.price, root.context)} c/u"
                tvCartQty.text = item.quantity.toString()
                tvCartItemTotal.text = tr(R.string.c_total, CurrencyManager.format(item.total, root.context))

                if (!item.photoUrl.isNullOrEmpty()) {
                    // Miniatura de 480 px si existe (menos descarga); si falla, la foto completa.
                    Glide.with(ivCartProductPhoto.context)
                        .load(com.gomezmart.app.util.ProductImageThumbnails.thumbnailUrl(item.photoUrl) ?: item.photoUrl)
                        .centerCrop()
                        .placeholder(R.drawable.gomezmart_icon)
                        .error(Glide.with(ivCartProductPhoto.context).load(item.photoUrl).centerCrop())
                        .into(ivCartProductPhoto)
                } else {
                    ivCartProductPhoto.setImageResource(R.drawable.gomezmart_icon)
                }

                btnDecreaseQty.setOnClickListener { onQtyChange(item.cartKey, -1) }
                btnIncreaseQty.setOnClickListener { onQtyChange(item.cartKey, 1) }
                btnRemoveItem.setOnClickListener { onRemove(item.cartKey) }
            }
        }

        override fun getItemCount() = rows.size
    }
}
