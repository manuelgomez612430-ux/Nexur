package com.gomezmart.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.tabs.TabLayout
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.gomezmart.app.data.OrderModel
import com.gomezmart.app.databinding.ActivityDeliveriesBinding
import com.gomezmart.app.databinding.ItemOrderCardBinding
import com.gomezmart.app.databinding.ItemOrderProductRowBinding
import kotlinx.coroutines.*
import java.util.*
import com.gomezmart.app.util.tr

class DeliveriesActivity : BaseActivity() {

    private lateinit var binding: ActivityDeliveriesBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private var orderRegistration: ListenerRegistration? = null
    
    private lateinit var adapter: OrdersAdapter
    private var allOrders = mutableListOf<OrderModel>()
    private var currentFilter = "PENDING"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDeliveriesBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets para evitar que la cabecera sea tapada por la barra de estado
        applyWindowInsets(binding.appBarDeliveries, applyTop = true, applyBottom = false)

        setupRecyclerView()
        setupListeners()
        startOrdersListener()
        
        // Pedir permisos de ubicación si no los tiene, ya que los necesitará el Service
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 101)
        }
    }

    private fun setupRecyclerView() {
        adapter = OrdersAdapter(
            onAction = { order -> handleOrderAction(order) },
            onChat = { order -> openChat(order) },
            onNavigate = { order -> openNavigation(order.deliveryLat, order.deliveryLng, order.deliveryAddress) },
            onCancel = { order -> showCancelConfirmation(order) }
        )
        binding.rvDeliveries.layoutManager = LinearLayoutManager(this)
        binding.rvDeliveries.adapter = adapter
    }

    private fun setupListeners() {
        binding.toolbarDeliveries.setNavigationOnClickListener { finish() }

        binding.tabLayoutDeliveries.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab?) {
                currentFilter = when (tab?.position) {
                    0 -> "PENDING"
                    1 -> "ACCEPTED" // O EN_ROUTE
                    2 -> "DELIVERED"
                    else -> "PENDING"
                }
                applyFilter()
            }
            override fun onTabUnselected(tab: TabLayout.Tab?) {}
            override fun onTabReselected(tab: TabLayout.Tab?) {}
        })
    }

    private fun startOrdersListener() {
        if (isGuestUser()) {
            binding.layoutEmptyDeliveries.visibility = View.VISIBLE
            return
        }
        val userId = auth.currentUser?.uid ?: return
        // Los pedidos llevan storeId = dueño de la tienda. Un colaborador antes buscaba con SU uid y
        // no veía nada; ahora busca los del dueño (las reglas se lo permiten con "products.sell").
        val storeOwnerId = if (com.gomezmart.app.team.TeamAccess.isCollaboratorMode(this)) {
            if (!com.gomezmart.app.team.TeamAccess.can(this, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) {
                binding.layoutEmptyDeliveries.visibility = View.VISIBLE
                Toast.makeText(this, tr(R.string.c_tu_rol_en_el_equipo_no), Toast.LENGTH_LONG).show()
                return
            }
            com.gomezmart.app.team.TeamAccess.ownerUid(this) ?: return
        } else userId

        orderRegistration = db.collection("orders")
            .whereEqualTo("storeId", storeOwnerId)
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(100) // Pedidos recientes del negocio; antes se escuchaba el historial completo.
            .addSnapshotListener { snapshot, e ->
                if (e != null) {
                    // Antes se ignoraba: sin el índice (storeId + timestamp) la lista quedaba vacía sin aviso.
                    val code = e.code.name
                    if (com.gomezmart.app.util.OrderErrorMessages.shouldReport(code)) {
                        com.gomezmart.app.util.ErrorReporter.report("Deliveries", e, "No se pudieron cargar los pedidos de la tienda ($code)")
                    }
                    binding.layoutEmptyDeliveries.visibility = if (allOrders.isEmpty()) View.VISIBLE else View.GONE
                    Toast.makeText(this, com.gomezmart.app.util.OrderErrorMessages.loadFailure(code), Toast.LENGTH_LONG).show()
                    return@addSnapshotListener
                }
                if (snapshot == null) return@addSnapshotListener
                
                allOrders = snapshot.documents.mapNotNull { doc ->
                    doc.toObject(OrderModel::class.java)?.copy(id = doc.id)
                }.toMutableList()
                applyFilter()
            }
    }

    private fun applyFilter() {
        val filtered = if (currentFilter == "ACCEPTED") {
            allOrders.filter {
                it.status == "ACCEPTED" || it.status == "READY_FOR_PICKUP" || it.status == "EN_ROUTE"
            }
        } else {
            allOrders.filter { it.status == currentFilter }
        }
        
        adapter.submitList(filtered)
        binding.layoutEmptyDeliveries.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun handleOrderAction(order: OrderModel) {
        val myUid = auth.currentUser?.uid ?: return
        val isPickup = com.gomezmart.app.util.OrderChatFlowHelper.isLocalPickup(
            order.deliveryAddress,
            order.deliveryLat,
            order.deliveryLng
        )
        
        when (order.status) {
            "PENDING" -> {
                updateStatus(order.id, "ACCEPTED") {
                    notifyBuyerOrderAccepted(order)
                }
            }
            "ACCEPTED" -> {
                if (isPickup) {
                    updateStatus(order.id, com.gomezmart.app.util.OrderChatFlowHelper.STATUS_READY_FOR_PICKUP) {
                        notifyBuyerOrderReadyForPickup(order)
                    }
                } else {
                    val updates = mapOf(
                        "status" to "EN_ROUTE",
                        "deliveryPersonId" to myUid
                    )
                    updateStatusWithFields(order.id, updates) {
                        notifyBuyerOrderEnRoute(order)
                        // El Service detectará el cambio en Firestore e iniciará el rastreo automáticamente
                        if (com.gomezmart.app.util.OrderChatFlowHelper.hasDeliverableLocation(
                                order.deliveryAddress,
                                order.deliveryLat,
                                order.deliveryLng
                            )
                        ) {
                            openNavigation(order.deliveryLat, order.deliveryLng, order.deliveryAddress)
                        }
                    }
                }
            }
            "READY_FOR_PICKUP", "EN_ROUTE" -> {
                updateStatus(order.id, "DELIVERED")
            }
        }
    }

    private fun updateStatusWithFields(orderId: String, updates: Map<String, Any>, onSuccess: (() -> Unit)? = null) {
        if (orderId.isEmpty()) return
        val loading = AlertDialog.Builder(this).setMessage(tr(R.string.c_actualizando_pedido)).setCancelable(false).show()
        
        db.collection("orders").document(orderId)
            .update(updates)
            .addOnSuccessListener {
                loading.dismiss()
                val status = updates["status"] as String
                val index = allOrders.indexOfFirst { it.id == orderId }
                if (index != -1) {
                    allOrders[index] = allOrders[index].copy(status = status)
                    applyFilter()
                }
                Toast.makeText(this, tr(R.string.c_pedido_actualizado_con_exito), Toast.LENGTH_SHORT).show()
                onSuccess?.invoke()
            }
            .addOnFailureListener { e ->
                loading.dismiss()
                val code = (e as? com.google.firebase.firestore.FirebaseFirestoreException)?.code?.name
                if (com.gomezmart.app.util.OrderErrorMessages.shouldReport(code)) {
                    com.gomezmart.app.util.ErrorReporter.report("Deliveries", e, "No se pudo actualizar el pedido $orderId ($code)")
                }
                Toast.makeText(this, com.gomezmart.app.util.OrderErrorMessages.updateFailure(code), Toast.LENGTH_LONG).show()
            }
    }

    private fun notifyBuyerOrderAccepted(order: OrderModel) {
        val buyerId = order.buyerId
        if (buyerId.isEmpty()) return

        val notification = mapOf(
            "title" to "¡Pedido Aceptado! ✅",
            "content" to "Tu pedido en ${order.storeName} ha sido aceptado y se está preparando.",
            "timestamp" to FieldValue.serverTimestamp(),
            "type" to "SYSTEM",
            "senderId" to (auth.currentUser?.uid ?: "system")
        )

        db.collection("users").document(buyerId).collection("messages").add(notification)
    }

    private fun notifyBuyerOrderReadyForPickup(order: OrderModel) {
        val buyerId = order.buyerId
        if (buyerId.isEmpty()) return

        val notification = mapOf(
            "title" to "¡Listo para Recoger! 📦",
            "content" to "Tu pedido en ${order.storeName} ya está listo. Puedes pasar a recogerlo en el local.",
            "timestamp" to FieldValue.serverTimestamp(),
            "type" to "SYSTEM",
            "senderId" to (auth.currentUser?.uid ?: "system")
        )

        db.collection("users").document(buyerId).collection("messages").add(notification)
    }

    private fun notifyBuyerOrderEnRoute(order: OrderModel) {
        val buyerId = order.buyerId
        if (buyerId.isEmpty()) return

        val notification = mapOf(
            "title" to "¡Pedido en Camino! 🛵",
            "content" to "Tu pedido de ${order.storeName} ya salió y está en camino a tu ubicación.",
            "timestamp" to FieldValue.serverTimestamp(),
            "type" to "SYSTEM",
            "senderId" to (auth.currentUser?.uid ?: "system")
        )

        db.collection("users").document(buyerId).collection("messages").add(notification)
    }

    private fun notifyBuyerOrderCancelled(order: OrderModel) {
        val buyerId = order.buyerId
        if (buyerId.isEmpty()) return

        val notification = mapOf(
            "title" to "Pedido Cancelado 🚫",
            "content" to "Lo sentimos, tu pedido en ${order.storeName} ha sido cancelado.",
            "timestamp" to FieldValue.serverTimestamp(),
            "type" to "SYSTEM",
            "senderId" to (auth.currentUser?.uid ?: "system")
        )

        db.collection("users").document(buyerId).collection("messages").add(notification)
    }

    private fun updateStatus(orderId: String, status: String, onSuccess: (() -> Unit)? = null) {
        updateStatusWithFields(orderId, mapOf("status" to status), onSuccess)
    }

    private fun openNavigation(lat: Double, lng: Double, address: String) {
        val gmmIntentUri = if (lat != 0.0) {
            Uri.parse("google.navigation:q=$lat,$lng")
        } else {
            Uri.parse("geo:0,0?q=${Uri.encode(address)}")
        }
        
        val mapIntent = Intent(Intent.ACTION_VIEW, gmmIntentUri)
        mapIntent.setPackage("com.google.android.apps.maps")
        if (mapIntent.resolveActivity(packageManager) != null) {
            startActivity(mapIntent)
        } else {
            val webUri = if (lat != 0.0) {
                Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$lat,$lng")
            } else {
                Uri.parse("https://www.google.com/maps/search/?api=1&query=${Uri.encode(address)}")
            }
            startActivity(Intent(Intent.ACTION_VIEW, webUri))
        }
    }

    private fun openChat(order: OrderModel) {
        val myUid = auth.currentUser?.uid ?: return
        val buyerId = order.buyerId
        if (buyerId.isEmpty()) return

        // Con el chat del negocio encendido, al cliente se le escribe desde la bandeja del negocio
        // (la ve todo el equipo que atiende el chat), no desde el chat personal.
        val bizOwner = if (com.gomezmart.app.businesschat.BusinessChat.isEnabled(this))
            com.gomezmart.app.businesschat.BusinessChat.inboxOwnerUid(this) else null
        if (bizOwner != null && bizOwner != buyerId) {
            startActivity(com.gomezmart.app.businesschat.BusinessChatActivity.intent(
                this, bizOwner, buyerId, com.gomezmart.app.util.OrderBuyerTrustUi.publicName(order)))
            return
        }

        val directChatId = if (myUid < buyerId) "${myUid}_$buyerId" else "${buyerId}_$myUid"
        
        val intent = Intent(this, ChatActivity::class.java).apply {
            putExtra("ORDER_ID", directChatId)
            putExtra("OTHER_USER_NAME", com.gomezmart.app.util.OrderBuyerTrustUi.publicName(order))
            putExtra("OTHER_USER_ID", buyerId)
            putExtra("IS_DIRECT", true)
        }
        startActivity(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        orderRegistration?.remove()
    }

    inner class OrdersAdapter(
        private val onAction: (OrderModel) -> Unit,
        private val onChat: (OrderModel) -> Unit,
        private val onNavigate: (OrderModel) -> Unit,
        private val onCancel: (OrderModel) -> Unit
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
                tvOrderBuyerName.text = order.buyerName.ifBlank { order.buyerNickname }
                // Reputación del comprador, método de pago, celular y nota (pedidos confiables).
                val trust = listOf(
                    com.gomezmart.app.util.OrderBuyerTrustUi.trustLine(order),
                    com.gomezmart.app.util.OrderBuyerTrustUi.extrasLine(order)
                ).filter { it.isNotBlank() }.joinToString("\n")
                tvOrderBuyerTrust.visibility = if (trust.isBlank()) View.GONE else View.VISIBLE
                tvOrderBuyerTrust.text = trust
                tvOrderBuyerTrust.setTextColor(
                    root.context.getColor(if (order.buyerUnverified) R.color.amber_700 else R.color.slate_700)
                )
                
                val rawAddress = order.deliveryAddress
                tvOrderAddress.text = when {
                    rawAddress.isEmpty() -> tr(R.string.c_entrega_en_tienda_sin_direccion)
                    rawAddress.contains("Ubicación actual") && order.deliveryLat != 0.0 -> "📍 Ubicación fijada por GPS"
                    else -> "📍 $rawAddress"
                }
                
                if (order.deliveryReference.isNotEmpty()) {
                    tvOrderReference.visibility = View.VISIBLE
                    tvOrderReference.text = tr(R.string.c_ref_2, order.deliveryReference)
                } else {
                    tvOrderReference.visibility = View.GONE
                }

                layoutOrderItemsList.removeAllViews()
                order.items.forEach { item ->
                    val itemBinding = ItemOrderProductRowBinding.inflate(LayoutInflater.from(root.context), layoutOrderItemsList, false)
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

                val isPickup = com.gomezmart.app.util.OrderChatFlowHelper.isLocalPickup(
                    order.deliveryAddress,
                    order.deliveryLat,
                    order.deliveryLng
                )
                val hasLocation = com.gomezmart.app.util.OrderChatFlowHelper.hasDeliverableLocation(
                    order.deliveryAddress,
                    order.deliveryLat,
                    order.deliveryLng
                )
                val isActive = !com.gomezmart.app.util.OrderChatFlowHelper.isTerminalStatus(order.status)

                tvOrderTotal.text = com.gomezmart.app.util.CurrencyManager.format(order.totalAmount + order.deliveryFee, root.context)
                tvOrderStatusBadge.text = com.gomezmart.app.util.OrderChatFlowHelper.formatBadgeForList(order.status)
                
                btnOrderAction.text = when (order.status) {
                    "PENDING" -> "Aceptar Pedido"
                    "ACCEPTED" -> if (isPickup) tr(R.string.c_listo_para_recoger_2) else "En Camino 🛵"
                    "READY_FOR_PICKUP", "EN_ROUTE" -> "Marcar Entregado"
                    else -> "Finalizado"
                }
                btnOrderAction.visibility = if (isActive) View.VISIBLE else View.GONE

                btnOrderNavigate.text = tr(R.string.c_ver_ubicacion)
                btnOrderNavigate.visibility = if (isActive && hasLocation) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

                btnOrderCancel.text = if (order.status == "PENDING") "Rechazar" else "Anular"
                btnOrderCancel.visibility = if (isActive) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

                btnOrderAction.setOnClickListener { onAction(order) }
                btnOrderChat.setOnClickListener { onChat(order) }
                btnOrderNavigate.setOnClickListener { onNavigate(order) }
                btnOrderCancel.setOnClickListener { onCancel(order) }
            }
        }

        override fun getItemCount() = items.size
    }

    // Motivo obligatorio; con el pedido ya aceptado también se puede marcar «No se presentó».
    private fun showCancelConfirmation(order: OrderModel) {
        com.gomezmart.app.util.OrderBuyerTrustUi.showSellerReasonDialog(this, order.status) { target, reason ->
            val updates = mapOf(
                "status" to target,
                "cancelledBy" to "SELLER",
                "cancellationReason" to reason
            )
            updateStatusWithFields(order.id, updates) {
                if (target == "CANCELLED") notifyBuyerOrderCancelled(order)
            }
        }
    }
}
