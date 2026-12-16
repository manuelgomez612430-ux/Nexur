package com.gomezmart.app.dialog

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.LifecycleCoroutineScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelChargeEntity
import com.gomezmart.app.data.HotelExtraProductEntity
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.databinding.BottomSheetHotelExtraSaleBinding
import com.gomezmart.app.databinding.ItemHotelExtraPickBinding
import com.gomezmart.app.databinding.ItemHotelSaleRoomTargetBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.PaymentGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.gomezmart.app.util.tr

/**
 * Flujo reutilizable para vender / cargar un producto adicional del hotel (minibar / tiendita)
 * a la cuenta de una habitación ocupada o un huésped, con escáner QR/código de barras,
 * control de inventario y respaldo offline + Firestore.
 */
object HotelExtraSaleSheet {

    data class OccupiedTarget(
        val room: HotelRoomEntity,
        val booking: HotelBookingEntity,
        val currentBalance: Double
    )

    /**
     * Escanea un QR o código de barras directamente y abre el diálogo para cargarlo a una habitación.
     * Si el código no existe, ofrece registrarlo; si se cancela el escáner, permite elegir del catálogo.
     */
    fun startQuickScanAndSell(
        context: Context,
        lifecycleScope: LifecycleCoroutineScope,
        fixedBooking: HotelBookingEntity? = null,
        fixedRoom: HotelRoomEntity? = null,
        onOpenCatalog: (() -> Unit)? = null,
        onOpenAddProductWithCode: ((String) -> Unit)? = null,
        onChargeCompleted: (() -> Unit)? = null
    ) {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .build()

        com.gomezmart.app.util.CodeScannerHelper.startScan(context, options)
            .addOnSuccessListener { barcode ->
                val raw = barcode.rawValue?.trim().orEmpty()
                if (raw.isEmpty()) {
                    showChargeSheet(
                        context = context,
                        lifecycleScope = lifecycleScope,
                        preselectedProduct = null,
                        fixedBooking = fixedBooking,
                        fixedRoom = fixedRoom,
                        onOpenCatalog = onOpenCatalog,
                        onOpenAddProductWithCode = onOpenAddProductWithCode,
                        onChargeCompleted = onChargeCompleted
                    )
                    return@addOnSuccessListener
                }
                lifecycleScope.launch {
                    val product = withContext(Dispatchers.IO) {
                        AppDatabase.getDatabase(context).hotelDao().getExtraProductByBarcode(raw)
                    }
                    if (product != null) {
                        showChargeSheet(
                            context = context,
                            lifecycleScope = lifecycleScope,
                            preselectedProduct = product,
                            fixedBooking = fixedBooking,
                            fixedRoom = fixedRoom,
                            onOpenCatalog = onOpenCatalog,
                            onOpenAddProductWithCode = onOpenAddProductWithCode,
                            onChargeCompleted = onChargeCompleted
                        )
                    } else {
                        AlertDialog.Builder(context)
                            .setTitle(tr(R.string.c_producto_no_encontrado))
                            .setMessage(tr(R.string.c_no_encontramos_ningun_producto_adicional, raw))
                            .setPositiveButton(tr(R.string.c_agregar_producto)) { _, _ ->
                                onOpenAddProductWithCode?.invoke(raw)
                            }
                            .setNeutralButton(tr(R.string.c_elegir_de_la_lista)) { _, _ ->
                                showChargeSheet(
                                    context = context,
                                    lifecycleScope = lifecycleScope,
                                    preselectedProduct = null,
                                    fixedBooking = fixedBooking,
                                    fixedRoom = fixedRoom,
                                    onOpenCatalog = onOpenCatalog,
                                    onOpenAddProductWithCode = onOpenAddProductWithCode,
                                    onChargeCompleted = onChargeCompleted
                                )
                            }
                            .setNegativeButton(tr(R.string.c_cancelar), null)
                            .show()
                    }
                }
            }
            .addOnCanceledListener {
                // Si el usuario cierra el escáner sin leer código, le abrimos el selector para vender igual.
                showChargeSheet(
                    context = context,
                    lifecycleScope = lifecycleScope,
                    preselectedProduct = null,
                    fixedBooking = fixedBooking,
                    fixedRoom = fixedRoom,
                    onOpenCatalog = onOpenCatalog,
                    onOpenAddProductWithCode = onOpenAddProductWithCode,
                    onChargeCompleted = onChargeCompleted
                )
            }
            .addOnFailureListener {
                // Si el módulo de escáner no está listo o falló, abrimos el selector manual del catálogo.
                showChargeSheet(
                    context = context,
                    lifecycleScope = lifecycleScope,
                    preselectedProduct = null,
                    fixedBooking = fixedBooking,
                    fixedRoom = fixedRoom,
                    onOpenCatalog = onOpenCatalog,
                    onOpenAddProductWithCode = onOpenAddProductWithCode,
                    onChargeCompleted = onChargeCompleted
                )
            }
    }

    /**
     * Abre el BottomSheet para seleccionar un producto adicional (o usar el preseleccionado),
     * elegir cantidad, seleccionar habitación/huésped (si no viene fijo) y cargar el consumo.
     */
    fun showChargeSheet(
        context: Context,
        lifecycleScope: LifecycleCoroutineScope,
        preselectedProduct: HotelExtraProductEntity? = null,
        fixedBooking: HotelBookingEntity? = null,
        fixedRoom: HotelRoomEntity? = null,
        allowManualCharge: Boolean = fixedBooking != null,
        onOpenCatalog: (() -> Unit)? = null,
        onOpenAddProductWithCode: ((String) -> Unit)? = null,
        onChargeCompleted: (() -> Unit)? = null
    ) {
        val db = AppDatabase.getDatabase(context)
        val inflater = LayoutInflater.from(context)
        val b = BottomSheetHotelExtraSaleBinding.inflate(inflater)
        val dialog = BottomSheetDialog(context)
        dialog.setContentView(b.root)
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
            if (sheet != null) {
                val behavior = BottomSheetBehavior.from(sheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        val baseBottom = b.contentExtraSaleSheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(b.contentExtraSaleSheet) { v, insets ->
            val bottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + bottom)
            insets
        }

        val symbol = CurrencyManager.getSymbol(context)
        b.tilManualAmount.hint = tr(R.string.c_monto, symbol)

        if (fixedBooking != null && fixedRoom != null) {
            b.tvSaleSheetTitle.text = tr(R.string.c_anadir_consumo_hab, fixedRoom.number)
            b.tvSaleSheetSubtitle.text = tr(R.string.c_se_cargara_a, fixedBooking.guestName)
        } else {
            b.tvSaleSheetTitle.text = tr(R.string.c_vender_producto_adicional)
            b.tvSaleSheetSubtitle.text = tr(R.string.c_se_sumara_a_la_cuenta_de)
        }

        b.btnCloseSaleSheet.setOnClickListener { dialog.dismiss() }

        var allProducts: List<HotelExtraProductEntity> = emptyList()
        var allTargets: List<OccupiedTarget> = emptyList()
        var selectedProduct: HotelExtraProductEntity? = preselectedProduct
        var selectedTarget: OccupiedTarget? = if (fixedBooking != null && fixedRoom != null) {
            OccupiedTarget(fixedRoom, fixedBooking, 0.0)
        } else {
            null
        }
        var quantity = 1

        fun loadProductPhoto(photoPath: String, photoUrl: String, iv: android.widget.ImageView, emoji: android.widget.TextView) {
            val localFile = photoPath.trim().takeIf { it.isNotEmpty() }?.let { File(it) }?.takeIf { it.exists() }
            val source: Any? = when {
                localFile != null -> localFile
                photoUrl.trim().isNotEmpty() -> photoUrl.trim()
                else -> null
            }
            if (source != null) {
                emoji.visibility = View.GONE
                iv.visibility = View.VISIBLE
                Glide.with(iv.context).load(source).centerCrop().into(iv)
            } else {
                Glide.with(iv.context).clear(iv)
                iv.visibility = View.GONE
                emoji.visibility = View.VISIBLE
            }
        }

        fun refreshSelectedUi() {
            val prod = selectedProduct
            if (prod == null) {
                b.layoutProductPickerSection.isVisible = true
                b.cardSelectedProduct.isVisible = false
                b.layoutTargetRoomSection.isVisible = false
                b.btnConfirmExtraSale.isVisible = false
                return
            }

            b.layoutProductPickerSection.isVisible = false
            b.cardSelectedProduct.isVisible = true
            b.layoutTargetRoomSection.isVisible = fixedBooking == null
            b.btnConfirmExtraSale.isVisible = true

            b.tvSelectedProductName.text = prod.name
            val stockLabel = if (!prod.trackStock) {
                tr(R.string.c_servicio_sin_limite)
            } else if (prod.stock > 0) {
                "Stock: ${prod.stock}"
            } else {
                "Agotado"
            }
            b.tvSelectedProductPriceStock.text = "${CurrencyManager.format(prod.price, context)} c/u · $stockLabel"
            loadProductPhoto(prod.photoPath, prod.photoUrl, b.ivSelectedProductPhoto, b.tvSelectedProductEmoji)

            val maxQty = if (prod.trackStock) prod.stock.coerceAtLeast(0) else 99
            if (prod.trackStock && prod.stock <= 0) {
                quantity = 0
                b.tvQtyValue.text = "0"
                b.tvSaleSubtotal.text = CurrencyManager.format(0.0, context)
                b.tvStockWarning.text = tr(R.string.c_producto_agotado_repon_stock_en_tienda)
                b.tvStockWarning.isVisible = true
                b.btnQtyMinus.isEnabled = false
                b.btnQtyPlus.isEnabled = false
                b.btnConfirmExtraSale.isEnabled = false
                b.btnConfirmExtraSale.text = tr(R.string.c_sin_stock_disponible)
                return
            }

            quantity = quantity.coerceIn(1, maxQty.coerceAtLeast(1))
            b.tvQtyValue.text = quantity.toString()
            val subtotal = prod.price * quantity
            b.tvSaleSubtotal.text = CurrencyManager.format(subtotal, context)
            b.tvStockWarning.isVisible = false
            b.btnQtyMinus.isEnabled = quantity > 1
            b.btnQtyPlus.isEnabled = !prod.trackStock || quantity < prod.stock

            val target = selectedTarget
            if (target != null) {
                b.btnConfirmExtraSale.isEnabled = true
                b.btnConfirmExtraSale.text = tr(R.string.c_cargar_hab, CurrencyManager.format(subtotal, context), target.room.number)
            } else {
                b.btnConfirmExtraSale.isEnabled = false
                b.btnConfirmExtraSale.text = tr(R.string.c_selecciona_una_habitacion_o_huesped)
            }
        }

        // Mode toggle (Catálogo vs Manual) dentro de una habitación
        if (allowManualCharge && fixedBooking != null) {
            b.layoutSaleModeToggle.isVisible = true
            fun selectMode(manual: Boolean) {
                b.layoutManualChargeSection.isVisible = manual
                b.layoutCatalogChargeSection.isVisible = !manual
                if (manual) {
                    b.btnModeManual.setBackgroundColor(ContextCompat.getColor(context, R.color.emerald_600))
                    b.btnModeManual.setTextColor(Color.WHITE)
                    b.btnModeCatalog.setBackgroundColor(Color.TRANSPARENT)
                    b.btnModeCatalog.setTextColor(ContextCompat.getColor(context, R.color.slate_600))
                } else {
                    b.btnModeCatalog.setBackgroundColor(ContextCompat.getColor(context, R.color.emerald_600))
                    b.btnModeCatalog.setTextColor(Color.WHITE)
                    b.btnModeManual.setBackgroundColor(Color.TRANSPARENT)
                    b.btnModeManual.setTextColor(ContextCompat.getColor(context, R.color.slate_600))
                }
            }
            selectMode(false)
            b.btnModeCatalog.setOnClickListener { selectMode(false) }
            b.btnModeManual.setOnClickListener { selectMode(true) }

            b.btnConfirmManualCharge.setOnClickListener {
                val concept = b.etManualConcept.text?.toString()?.trim().orEmpty()
                val amount = b.etManualAmount.text?.toString()?.replace(",", ".")?.trim()?.toDoubleOrNull() ?: 0.0
                if (concept.isEmpty() || amount <= 0.0) {
                    Toast.makeText(context, tr(R.string.c_ingresa_un_concepto_y_un_monto), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                b.btnConfirmManualCharge.isEnabled = false
                lifecycleScope.launch {
                    val charge = HotelChargeEntity(
                        bookingId = fixedBooking.id,
                        concept = concept,
                        amount = amount,
                        timestamp = System.currentTimeMillis()
                    )
                    withContext(Dispatchers.IO) {
                        db.hotelDao().insertCharge(charge)
                    }
                    SyncManager(context.applicationContext).syncHotelChargeToCloud(charge)
                    Toast.makeText(
                        context,
                        tr(R.string.c_cargo_agregado, concept, CurrencyManager.format(amount, context)),
                        Toast.LENGTH_SHORT
                    ).show()
                    onChargeCompleted?.invoke()
                    dialog.dismiss()
                }
            }
        }

        // Adapter de productos
        var filteredProducts: List<HotelExtraProductEntity> = emptyList()
        val productAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val itemB = ItemHotelExtraPickBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                return object : RecyclerView.ViewHolder(itemB.root) {}
            }

            override fun getItemCount(): Int = filteredProducts.size

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val prod = filteredProducts[position]
                val itemB = ItemHotelExtraPickBinding.bind(holder.itemView)
                itemB.tvPickName.text = prod.name
                val stockText = when {
                    !prod.trackStock -> tr(R.string.c_sin_limite)
                    prod.stock > 0 -> "Stock: ${prod.stock}"
                    else -> "Agotado"
                }
                val codeSuffix = if (prod.barcode.isNotBlank()) " · QR/Cód" else ""
                itemB.tvPickMeta.text = "$stockText$codeSuffix"
                itemB.tvPickMeta.setTextColor(
                    ContextCompat.getColor(
                        context,
                        if (prod.trackStock && prod.stock <= 0) R.color.red_600 else R.color.slate_500
                    )
                )
                itemB.tvPickPrice.text = CurrencyManager.format(prod.price, context)
                loadProductPhoto(prod.photoPath, prod.photoUrl, itemB.ivPickPhoto, itemB.tvPickEmoji)
                itemB.root.alpha = if (prod.trackStock && prod.stock <= 0) 0.55f else 1f
                itemB.root.setOnClickListener {
                    selectedProduct = prod
                    quantity = 1
                    refreshSelectedUi()
                }
            }
        }
        b.rvPickProducts.layoutManager = LinearLayoutManager(context)
        b.rvPickProducts.adapter = productAdapter

        // Adapter de habitaciones ocupadas
        var filteredTargets: List<OccupiedTarget> = emptyList()
        val targetAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val itemB = ItemHotelSaleRoomTargetBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                return object : RecyclerView.ViewHolder(itemB.root) {}
            }

            override fun getItemCount(): Int = filteredTargets.size

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val t = filteredTargets[position]
                val itemB = ItemHotelSaleRoomTargetBinding.bind(holder.itemView)
                val isSelected = selectedTarget?.booking?.id == t.booking.id
                itemB.tvTargetRoomNumber.text = t.room.number.ifBlank { "?" }
                itemB.tvTargetGuestName.text = t.booking.guestName.ifBlank { "Huésped" }
                val balanceText = if (t.currentBalance > 0.01) {
                    "Saldo: ${CurrencyManager.format(t.currentBalance, context)}"
                } else {
                    tr(R.string.c_al_dia_2)
                }
                itemB.tvTargetRoomSubtitle.text = tr(R.string.c_hab, t.room.number, balanceText)
                itemB.tvTargetSelectedCheck.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
                itemB.cardRoomTarget.strokeColor = ContextCompat.getColor(
                    context,
                    if (isSelected) R.color.emerald_500 else R.color.slate_200
                )
                itemB.cardRoomTarget.setCardBackgroundColor(
                    ContextCompat.getColor(
                        context,
                        if (isSelected) R.color.emerald_50 else R.color.white
                    )
                )
                itemB.root.setOnClickListener {
                    selectedTarget = t
                    notifyDataSetChanged()
                    refreshSelectedUi()
                }
            }
        }
        b.rvTargetRooms.layoutManager = LinearLayoutManager(context)
        b.rvTargetRooms.adapter = targetAdapter

        fun applyProductFilter(query: String) {
            val q = query.trim().lowercase()
            filteredProducts = if (q.isEmpty()) {
                allProducts
            } else {
                allProducts.filter {
                    it.name.lowercase().contains(q) ||
                        it.barcode.lowercase().contains(q) ||
                        it.description.lowercase().contains(q)
                }
            }
            productAdapter.notifyDataSetChanged()
            b.rvPickProducts.isVisible = filteredProducts.isNotEmpty()
            b.layoutNoProductsYet.isVisible = allProducts.isEmpty()
        }

        fun applyTargetFilter(query: String) {
            val q = query.trim().lowercase()
            filteredTargets = if (q.isEmpty()) {
                allTargets
            } else {
                allTargets.filter {
                    it.room.number.lowercase().contains(q) ||
                        it.booking.guestName.lowercase().contains(q)
                }
            }
            targetAdapter.notifyDataSetChanged()
            b.rvTargetRooms.isVisible = filteredTargets.isNotEmpty()
            b.tvNoOccupiedRooms.isVisible = filteredTargets.isEmpty()
        }

        b.etSearchExtraProduct.doAfterTextChanged { applyProductFilter(it?.toString().orEmpty()) }
        b.etSearchTargetRoom.doAfterTextChanged { applyTargetFilter(it?.toString().orEmpty()) }

        b.btnChangeSelectedProduct.setOnClickListener {
            selectedProduct = null
            refreshSelectedUi()
        }

        b.btnQtyMinus.setOnClickListener {
            if (quantity > 1) {
                quantity--
                refreshSelectedUi()
            }
        }

        b.btnQtyPlus.setOnClickListener {
            val prod = selectedProduct ?: return@setOnClickListener
            if (!prod.trackStock || quantity < prod.stock) {
                quantity++
                refreshSelectedUi()
            } else {
                Toast.makeText(context, tr(R.string.c_solo_hay_disponibles_en_inventario, prod.stock), Toast.LENGTH_SHORT).show()
            }
        }

        b.btnScanQrInSheet.setOnClickListener {
            dialog.dismiss()
            startQuickScanAndSell(
                context = context,
                lifecycleScope = lifecycleScope,
                fixedBooking = fixedBooking,
                fixedRoom = fixedRoom,
                onOpenCatalog = onOpenCatalog,
                onOpenAddProductWithCode = onOpenAddProductWithCode,
                onChargeCompleted = onChargeCompleted
            )
        }

        b.btnGoToAddExtraProduct.setOnClickListener {
            dialog.dismiss()
            onOpenCatalog?.invoke()
        }

        b.btnConfirmExtraSale.setOnClickListener {
            val prod = selectedProduct ?: return@setOnClickListener
            val target = selectedTarget ?: return@setOnClickListener
            if (prod.trackStock && quantity > prod.stock) {
                Toast.makeText(context, tr(R.string.c_no_hay_suficiente_stock_disponible), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            b.btnConfirmExtraSale.isEnabled = false
            lifecycleScope.launch {
                val totalAmount = prod.price * quantity
                val concept = if (quantity > 1) "${prod.name} ×$quantity" else prod.name
                val charge = HotelChargeEntity(
                    bookingId = target.booking.id,
                    concept = concept,
                    amount = totalAmount,
                    timestamp = System.currentTimeMillis(),
                    productId = prod.id,
                    quantity = quantity,
                    unitPrice = prod.price,
                    photoPath = prod.photoPath,
                    photoUrl = prod.photoUrl,
                    isSynced = false
                )
                val updatedProduct = if (prod.trackStock) {
                    prod.copy(
                        stock = (prod.stock - quantity).coerceAtLeast(0),
                        updatedAt = System.currentTimeMillis(),
                        isSynced = false
                    )
                } else {
                    null
                }

                withContext(Dispatchers.IO) {
                    db.hotelDao().insertCharge(charge)
                    if (updatedProduct != null) {
                        db.hotelDao().updateExtraProduct(updatedProduct)
                    }
                }
                val sm = SyncManager(context.applicationContext)
                sm.syncHotelChargeToCloud(charge)
                if (updatedProduct != null) {
                    sm.syncHotelExtraProductToCloud(updatedProduct)
                }

                Toast.makeText(
                    context,
                    tr(R.string.c_cargado_a_hab, concept, target.room.number, target.booking.guestName),
                    Toast.LENGTH_LONG
                ).show()
                onChargeCompleted?.invoke()
                dialog.dismiss()
            }
        }

        // Cargar catálogo y habitaciones ocupadas
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val products = db.hotelDao().getAllExtraProductsOnce()
                val targets = if (fixedBooking != null && fixedRoom != null) {
                    listOf(OccupiedTarget(fixedRoom, fixedBooking, 0.0))
                } else {
                    val rooms = db.hotelDao().getAllRoomsOnce()
                    val bookings = db.hotelDao().getAllBookingsOnce()
                    val roomById = rooms.associateBy { it.id }
                    bookings
                        .filter { it.status == "CHECKED_IN" }
                        .mapNotNull { booking ->
                            val room = roomById[booking.roomId] ?: return@mapNotNull null
                            val charges = db.hotelDao().getChargesForBooking(booking.id).first()
                            val payments = db.hotelDao().getPaymentsForBooking(booking.id).first()
                            val bal = PaymentGuard.hotelPendingBalance(booking, charges, payments)
                            OccupiedTarget(room, booking, bal)
                        }
                        .sortedWith(
                            compareBy<OccupiedTarget>(
                                { it.room.floor },
                                { it.room.number.toIntOrNull() ?: Int.MAX_VALUE },
                                { it.room.number }
                            )
                        )
                }
                Pair(products, targets)
            }
            allProducts = loaded.first
            allTargets = loaded.second
            if (selectedTarget == null && allTargets.size == 1) {
                selectedTarget = allTargets.first()
            }
            applyProductFilter("")
            applyTargetFilter("")
            refreshSelectedUi()
        }

        dialog.show()
    }
}
