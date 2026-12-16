package com.gomezmart.app

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.util.Log
import android.widget.Toast
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.gomezmart.app.data.OrderModel
import com.gomezmart.app.databinding.ActivityBuyerOrdersBinding
import com.gomezmart.app.databinding.ItemOrderCardBinding
import com.gomezmart.app.databinding.ItemOrderProductRowBinding
import java.util.*
import com.gomezmart.app.util.tr

class BuyerOrdersActivity : BaseActivity() {

    private lateinit var binding: ActivityBuyerOrdersBinding
    
    private val db: FirebaseFirestore? by lazy {
        try { FirebaseFirestore.getInstance() } catch (e: Exception) { 
            Log.e("BuyerOrders", "Firestore init fail: ${e.message}")
            null 
        }
    }
    
    private val auth: FirebaseAuth? by lazy {
        try { FirebaseAuth.getInstance() } catch (e: Exception) {
            Log.e("BuyerOrders", "Auth init fail: ${e.message}")
            null
        }
    }

    private var ordersRegistration: ListenerRegistration? = null
    
    private lateinit var adapter: OrdersAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBuyerOrdersBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets
        applyWindowInsets(binding.appBarBuyerOrders, applyTop = true, applyBottom = false)

        setupRecyclerView()
        setupListeners()
        
        if (db == null || auth == null) {
            Toast.makeText(this, tr(R.string.c_servicios_de_nube_no_disponibles), Toast.LENGTH_LONG).show()
        } else {
            startOrdersListener()
        }
    }

    private fun setupRecyclerView() {
        adapter = OrdersAdapter(
            onChat = { order -> openChat(order) },
            onTrack = { order -> openTracking(order) }
        )
        binding.rvBuyerOrders.layoutManager = LinearLayoutManager(this)
        binding.rvBuyerOrders.adapter = adapter
    }

    private fun openTracking(order: OrderModel) {
        val intent = Intent(this, OrderTrackingActivity::class.java).apply {
            putExtra("ORDER_ID", order.id)
        }
        startActivityWithFade(intent)
    }

    private fun setupListeners() {
        binding.btnBackBuyerOrders.setOnClickListener { finish() }
    }

    private fun startOrdersListener() {
        val firestore = db ?: return
        val userId = auth?.currentUser?.uid ?: return
        
        try {
            ordersRegistration = firestore.collection("orders")
                .whereEqualTo("buyerId", userId)
                .orderBy("timestamp", Query.Direction.DESCENDING)
                .limit(50) // Historial reciente; antes se escuchaba el historial completo.
                .addSnapshotListener { snapshot, e ->
                    if (e != null) {
                        Log.e("BuyerOrders", "Listen failed: ${e.message}")
                        val code = e.code.name
                        if (com.gomezmart.app.util.OrderErrorMessages.shouldReport(code)) {
                            com.gomezmart.app.util.ErrorReporter.report("BuyerOrders", e, "No se pudieron cargar los pedidos del comprador ($code)")
                        }
                        android.widget.Toast.makeText(this, com.gomezmart.app.util.OrderErrorMessages.loadFailure(code), android.widget.Toast.LENGTH_LONG).show()
                        return@addSnapshotListener
                    }
                    if (snapshot == null) return@addSnapshotListener
                    
                    try {
                        val orders = snapshot.documents.mapNotNull { doc ->
                            doc.toObject(OrderModel::class.java)?.copy(id = doc.id)
                        }
                        adapter.submitList(orders)
                        binding.layoutEmptyBuyerOrders.visibility = if (orders.isEmpty()) View.VISIBLE else View.GONE
                    } catch (err: Exception) {
                        Log.e("BuyerOrders", "Deserialization error: ${err.message}")
                        Toast.makeText(this, tr(R.string.c_error_al_cargar_algunos_pedidos), Toast.LENGTH_SHORT).show()
                    }
                }
        } catch (e: Exception) {
            Log.e("BuyerOrders", "Error setting up listener: ${e.message}")
        }
    }

    private fun openChat(order: OrderModel) {
        val myUid = auth?.currentUser?.uid ?: return
        val storeId = order.storeId
        if (storeId.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_id_de_tienda_no_disponible), Toast.LENGTH_SHORT).show()
            return
        }

        // Generar ID de chat directo determinista para conectar con el chat existente
        val directChatId = if (myUid < storeId) "${myUid}_$storeId" else "${storeId}_$myUid"

        // Chat como cliente de este negocio: va a la bandeja del negocio, no al chat personal del dueño.
        com.gomezmart.app.businesschat.BusinessChatContext.mark(this, storeId)
        val intent = Intent(this, ChatActivity::class.java).apply {
            putExtra("ORDER_ID", directChatId)
            putExtra("OTHER_USER_NAME", order.storeName)
            putExtra("OTHER_USER_ID", storeId)
            putExtra("IS_DIRECT", true)
        }
        startActivity(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        ordersRegistration?.remove()
    }

    inner class OrdersAdapter(
        private val onChat: (OrderModel) -> Unit,
        private val onTrack: (OrderModel) -> Unit
    ) : RecyclerView.Adapter<OrdersAdapter.ViewHolder>() {
        
        private var items = listOf<OrderModel>()

        fun submitList(newList: List<OrderModel>) {
            items = newList
            notifyDataSetChanged()
        }

        inner class ViewHolder(val b: ItemOrderCardBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            return ViewHolder(ItemOrderCardBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val order = items[position]
            with(holder.b) {
                tvOrderBuyerName.text = tr(R.string.c_tienda, order.storeName)
                tvOrderAddress.text = "📍 ${order.deliveryAddress}"
                layoutOrderItemsList.removeAllViews()
                order.items.forEach { item ->
                    val itemBinding = ItemOrderProductRowBinding.inflate(
                        LayoutInflater.from(root.context),
                        layoutOrderItemsList,
                        false
                    )
                    itemBinding.tvProductName.text = "${item.productName} (x${item.quantity})"
                    itemBinding.tvProductPrice.text = com.gomezmart.app.util.CurrencyManager.format(item.price, root.context)
                    com.gomezmart.app.util.OrderProductPhotoHelper.loadOrderItemPhoto(
                        imageView = itemBinding.ivOrderProductPhoto,
                        photoUrl = item.photoUrl,
                        storeId = order.storeId,
                        productId = item.productId
                    )
                    layoutOrderItemsList.addView(itemBinding.root)
                }
                tvOrderItemsSummary.text = tr(R.string.c_productos_total, order.items.size, com.gomezmart.app.util.CurrencyManager.format(order.totalAmount, root.context))
                tvOrderTotal.text = com.gomezmart.app.util.CurrencyManager.format(order.totalAmount + order.deliveryFee, root.context)
                
                tvOrderStatusBadge.text = com.gomezmart.app.util.OrderChatFlowHelper.formatBadgeForList(order.status)
                
                tvOrderStatusBadge.setBackgroundResource(when(order.status) {
                    "CANCELLED", "REJECTED", "NO_SHOW" -> R.drawable.bg_pill_red_light
                    else -> R.drawable.bg_pill_purple_light
                })
                
                // Color de texto para el badge
                tvOrderStatusBadge.setTextColor(if (order.status in listOf("CANCELLED", "REJECTED", "NO_SHOW")) getColor(R.color.red_600) else getColor(R.color.purple_600))

                btnOrderAction.visibility = View.GONE
                btnOrderCancel.visibility = View.GONE
                
                // Mostrar botón Seguimiento solo en Delivery activo (no en Retiro en Local ni finalizados)
                val isPickup = com.gomezmart.app.util.OrderChatFlowHelper.isLocalPickup(
                    order.deliveryAddress,
                    order.deliveryLat,
                    order.deliveryLng
                )
                val isActive = !com.gomezmart.app.util.OrderChatFlowHelper.isTerminalStatus(order.status)
                btnOrderNavigate.visibility = if (isActive && !isPickup) View.VISIBLE else View.GONE
                btnOrderNavigate.text = tr(R.string.c_seguimiento)
                btnOrderNavigate.setOnClickListener { onTrack(order) }

                btnOrderChat.setOnClickListener { onChat(order) }
            }
        }

        override fun getItemCount() = items.size
    }
}
