package com.gomezmart.app

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.data.SaleEntity
import com.gomezmart.app.databinding.ActivityVentasBinding
import com.gomezmart.app.network.RetrofitClient
import com.gomezmart.app.pos.PosCartEngine
import com.gomezmart.app.pos.PosCartItem
import com.gomezmart.app.pos.PosCartSheet
import com.gomezmart.app.pos.PosCartSheetHost
import com.gomezmart.app.pos.PosCatalogAdapter
import com.gomezmart.app.pos.PosCatalogFilter
import com.gomezmart.app.pos.PosCatalogItem
import com.gomezmart.app.pos.PosCheckoutSheet
import com.gomezmart.app.pos.PosCheckoutSheetHost
import com.gomezmart.app.pos.PosQuickSaleSheet
import com.gomezmart.app.pos.PosQuickSaleSheetHost
import com.gomezmart.app.pos.PosSaleNoteHost
import com.gomezmart.app.pos.PosSaleNotePreviewSheet
import com.gomezmart.app.pos.PosUnregisteredHistory
import com.gomezmart.app.pos.UnregisteredProductSuggestion
import com.gomezmart.app.util.ApiTokenStore
import com.gomezmart.app.util.AppSounds
import com.gomezmart.app.util.CodeScannerHelper
import com.gomezmart.app.util.ComprobantePdfGenerator
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.NotificationHelper
import com.gomezmart.app.util.VoiceRecognitionHelper
import com.google.android.material.chip.Chip
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.UUID
import kotlin.math.max
import com.gomezmart.app.util.tr

class VentasActivity : BaseActivity(), PosCartSheetHost, PosCheckoutSheetHost, PosQuickSaleSheetHost, PosSaleNoteHost {

    private lateinit var binding: ActivityVentasBinding
    private lateinit var catalogAdapter: PosCatalogAdapter
    private val database by lazy { AppDatabase.getDatabase(this) }
    private val voiceHelper by lazy { VoiceRecognitionHelper(this) }

    private val cartEngine = PosCartEngine()
    private var currentTransactionId: String = UUID.randomUUID().toString()
    private var allProducts: List<ProductEntity> = emptyList()
    private var topSellingUnits: Map<String, Int> = emptyMap()
    private var unregisteredSuggestions: List<UnregisteredProductSuggestion> = emptyList()
    private var selectedCategory: String = PosCatalogFilter.CATEGORY_TOP_SELLING
    private var searchQuery: String = ""
    private var isCashOpen: Boolean = true
    private var filterJob: Job? = null

    // Evita repetir el aviso de falta de stock en cada toque del mismo producto
    private val warnedStockProductIds = mutableSetOf<String>()

    // Modo de escaneo continuo
    private var continuousScanActive: Boolean = false
    private val scanHandler = Handler(Looper.getMainLooper())
    private var pendingScanRunnable: Runnable? = null

    // Venta pendiente de imprimir mientras se pide el permiso de Bluetooth (Android 12+)
    private var pendingTicketItems: List<SaleEntity>? = null
    private var currentSaleNoteItems: List<SaleEntity> = emptyList()

    private val bluetoothPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val items = pendingTicketItems
        pendingTicketItems = null
        if (granted && items != null) {
            printBluetoothTicket(items)
        } else if (!granted) {
            Toast.makeText(
                this,
                tr(R.string.c_sin_acceso_a_dispositivos_cercanos_no),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityVentasBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyPosEdgeToEdgeInsets()
        setupCatalogRecyclerView()
        setupListeners()
        updateCartBottomBar()
        loadCatalogAndState()
    }

    private fun applyPosEdgeToEdgeInsets() {
        // Cabecera: statusBars + displayCutout sumado al padding top original
        val topBasePadding = binding.topSection.paddingTop
        ViewCompat.setOnApplyWindowInsetsListener(binding.topSection) { v, insets ->
            val topInset = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            ).top
            v.setPadding(v.paddingLeft, topBasePadding + topInset, v.paddingRight, v.paddingBottom)
            insets
        }
        ViewCompat.requestApplyInsets(binding.topSection)

        // Barra fija inferior del carrito: navigationBars + IME sumado al padding bottom original
        val bottomBasePadding = binding.cartBottomBarContent.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.cartBottomBarContent) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, bottomBasePadding + max(navBottom, imeBottom))
            insets
        }
        ViewCompat.requestApplyInsets(binding.cartBottomBarContent)
    }

    private fun setupCatalogRecyclerView() {
        catalogAdapter = PosCatalogAdapter(
            showStock = isProductBusiness(),
            onIncrement = { product -> handleCatalogIncrement(product) },
            onDecrement = { product -> handleCatalogDecrement(product) }
        )
        binding.rvPosCatalog.layoutManager = GridLayoutManager(this, 2)
        binding.rvPosCatalog.adapter = catalogAdapter
        binding.rvPosCatalog.itemAnimator = null
    }

    private fun setupListeners() {
        binding.btnBackVentas.setOnClickListener { finish() }

        binding.btnSalesHistoryQuick.setOnClickListener {
            startActivity(Intent(this, SalesHistoryActivity::class.java))
        }

        binding.etPosSearch.addTextChangedListener { editable ->
            val q = editable?.toString().orEmpty()
            searchQuery = q
            binding.btnClearPosSearch.visibility = if (q.isNotEmpty()) View.VISIBLE else View.GONE
            refreshCatalogAsync()
        }

        binding.btnClearPosSearch.setOnClickListener {
            binding.etPosSearch.setText("")
            hideKeyboard()
        }

        binding.btnVoiceSearchVentas.setOnClickListener {
            voiceHelper.startListening { text ->
                binding.etPosSearch.setText(text)
                binding.etPosSearch.setSelection(text.length)
            }
        }

        binding.btnScanBarcodeVentas.setOnClickListener {
            hideKeyboard()
            startContinuousBarcodeScanner()
        }

        binding.btnScanNext.setOnClickListener {
            launchSingleScanStep()
        }

        binding.btnStopContinuousScan.setOnClickListener {
            stopContinuousScan()
        }

        binding.btnQuickAddManual.setOnClickListener {
            hideKeyboard()
            stopContinuousScan()
            openQuickSaleSheet()
        }

        binding.layoutCartSummaryTap.setOnClickListener {
            if (cartEngine.isEmpty()) {
                Toast.makeText(this, tr(R.string.c_toca_cualquier_producto_para_agregarlo_a), Toast.LENGTH_SHORT).show()
            } else {
                openCartSheet()
            }
        }

        binding.btnOpenCheckout.setOnClickListener {
            if (cartEngine.isEmpty()) {
                Toast.makeText(this, tr(R.string.c_el_carrito_esta_vacio), Toast.LENGTH_SHORT).show()
            } else {
                hideKeyboard()
                stopContinuousScan()
                openCheckoutSheet()
            }
        }
    }

    private fun loadCatalogAndState() {
        lifecycleScope.launch(Dispatchers.IO) {
            val thirtyDaysAgo = System.currentTimeMillis() - 30L * 24L * 60L * 60L * 1000L
            val products = database.productDao().allProducts
            val topRanks = try {
                database.saleDao().getTopSellingProductIds(thirtyDaysAgo, 80)
            } catch (_: Exception) {
                emptyList()
            }
            val openSession = try {
                database.cashDao().getOpenSession()
            } catch (_: Exception) {
                null
            }
            val recentUnregistered = try {
                PosUnregisteredHistory.buildSuggestions(database.saleDao().getRecentUnregisteredSales(200))
            } catch (_: Exception) {
                emptyList()
            }

            allProducts = products
            topSellingUnits = topRanks.associate { it.productId to it.totalUnits }
            isCashOpen = openSession != null
            unregisteredSuggestions = recentUnregistered

            val categories = PosCatalogFilter.extractCategories(products)

            withContext(Dispatchers.Main) {
                buildCategoryChips(categories)
                refreshCatalogAsync()
                handleIncomingScannedCode()
            }
        }
    }

    private fun handleIncomingScannedCode() {
        val scannedCode = intent.getStringExtra("EXTRA_SCANNED_CODE") ?: return
        intent.removeExtra("EXTRA_SCANNED_CODE")
        val matched = PosCatalogFilter.findByBarcode(allProducts, scannedCode)
        if (matched != null) {
            handleCatalogIncrement(matched)
            AppSounds.play(this, AppSounds.Sound.ESCANEO)
            shortVibrate()
            val priceStr = CurrencyManager.format(matched.precioVenta, this)
            binding.cardScanBanner.visibility = View.VISIBLE
            binding.tvScanBannerText.text = "+1 ${matched.nombre} · $priceStr"
        } else {
            AppSounds.play(this, AppSounds.Sound.ERROR)
            Toast.makeText(this, tr(R.string.c_producto_no_encontrado_2, scannedCode), Toast.LENGTH_SHORT).show()
        }
    }

    private fun buildCategoryChips(categories: List<String>) {
        binding.chipGroupPosCategories.removeAllViews()

        fun addCategoryChip(label: String, key: String, checked: Boolean) {
            val chip = Chip(this).apply {
                id = View.generateViewId()
                text = label
                isCheckable = true
                isChecked = checked
                setEnsureMinTouchTargetSize(false)
                setChipBackgroundColorResource(R.color.slate_100)
                setTextColor(ContextCompat.getColor(this@VentasActivity, R.color.slate_800))
                setOnClickListener {
                    selectedCategory = key
                    updateCategoryChipStyles()
                    refreshCatalogAsync()
                }
                tag = key
            }
            binding.chipGroupPosCategories.addView(chip)
        }

        val validSelection = selectedCategory == PosCatalogFilter.CATEGORY_TOP_SELLING ||
            selectedCategory == PosCatalogFilter.CATEGORY_ALL ||
            categories.any { PosCatalogFilter.normalize(it) == PosCatalogFilter.normalize(selectedCategory) }
        if (!validSelection) {
            selectedCategory = PosCatalogFilter.CATEGORY_TOP_SELLING
        }

        addCategoryChip(
            tr(R.string.c_mas_vendidos_2),
            PosCatalogFilter.CATEGORY_TOP_SELLING,
            selectedCategory == PosCatalogFilter.CATEGORY_TOP_SELLING
        )
        addCategoryChip(
            "Todos (${allProducts.size})",
            PosCatalogFilter.CATEGORY_ALL,
            selectedCategory == PosCatalogFilter.CATEGORY_ALL
        )
        categories.forEach { cat ->
            val isSelected = PosCatalogFilter.normalize(cat) == PosCatalogFilter.normalize(selectedCategory)
            addCategoryChip(cat, cat, isSelected)
        }
        updateCategoryChipStyles()
    }

    private fun updateCategoryChipStyles() {
        for (i in 0 until binding.chipGroupPosCategories.childCount) {
            val chip = binding.chipGroupPosCategories.getChildAt(i) as? Chip ?: continue
            val active = chip.tag == selectedCategory
            chip.isChecked = active
            if (active) {
                chip.setChipBackgroundColorResource(R.color.purple_600)
                chip.setTextColor(ContextCompat.getColor(this, R.color.white))
            } else {
                chip.setChipBackgroundColorResource(R.color.slate_100)
                chip.setTextColor(ContextCompat.getColor(this, R.color.slate_800))
            }
        }
    }

    private fun refreshCatalogAsync() {
        filterJob?.cancel()
        val productsSnapshot = allProducts
        val querySnapshot = searchQuery
        val categorySnapshot = selectedCategory
        val topSnapshot = topSellingUnits
        val qtyMapSnapshot = cartEngine.quantityByProductId()

        filterJob = lifecycleScope.launch(Dispatchers.Default) {
            val filtered = PosCatalogFilter.filterAndSort(
                products = productsSnapshot,
                query = querySnapshot,
                selectedCategory = categorySnapshot,
                topSellingUnits = topSnapshot
            )
            val uiItems = filtered.map { product ->
                PosCatalogItem(
                    product = product,
                    qtyInCart = qtyMapSnapshot[product.id] ?: 0
                )
            }
            withContext(Dispatchers.Main) {
                catalogAdapter.submitList(uiItems)
                val showEmpty = uiItems.isEmpty()
                binding.layoutEmptyCatalog.visibility = if (showEmpty) View.VISIBLE else View.GONE
                if (showEmpty) {
                    if (querySnapshot.isNotBlank()) {
                        binding.tvEmptyCatalogTitle.text = tr(R.string.c_sin_resultados_para, querySnapshot)
                        binding.tvEmptyCatalogSubtitle.text = tr(R.string.c_prueba_con_otro_nombre_codigo_o)
                    } else {
                        binding.tvEmptyCatalogTitle.text = tr(R.string.c_aun_no_tienes_productos)
                        binding.tvEmptyCatalogSubtitle.text = tr(R.string.c_agrega_productos_en_inventario_o_usa)
                    }
                }
            }
        }
    }

    private fun handleCatalogIncrement(product: ProductEntity) {
        val mutation = cartEngine.addProduct(product)
        binding.root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        maybeWarnStockOnce(product, mutation.exceedsStock)
        updateCartBottomBar()
        refreshCatalogAsync()
    }

    private fun handleCatalogDecrement(product: ProductEntity) {
        if (cartEngine.decrementProduct(product.id)) {
            binding.root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            updateCartBottomBar()
            refreshCatalogAsync()
        }
    }

    private fun maybeWarnStockOnce(product: ProductEntity, exceedsStock: Boolean) {
        if (!isProductBusiness() || !exceedsStock) return
        if (warnedStockProductIds.add(product.id)) {
            val msg = if (product.stock <= 0) {
                tr(R.string.c_figura_sin_stock_se_sumo_igual, product.nombre)
            } else {
                tr(R.string.c_supera_el_stock_actual, product.nombre, product.stock)
            }
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateCartBottomBar() {
        val units = cartEngine.totalUnits()
        val total = cartEngine.totalAmount()
        binding.tvCartUnitsBadge.text = units.toString()
        binding.tvVentaTotalDinamico.text = CurrencyManager.format(total, this)
        binding.btnOpenCheckout.isEnabled = units > 0

        if (units == 0) {
            binding.tvCartSummaryLabel.text = tr(R.string.c_toca_productos_para_sumar)
            binding.tvCartUnitsBadge.alpha = 0.45f
            binding.btnOpenCheckout.alpha = 0.55f
        } else {
            val linesCount = cartEngine.items().size
            binding.tvCartSummaryLabel.text = if (linesCount == 1) {
                tr(R.string.c_ver_carrito_1_item)
            } else {
                tr(R.string.c_ver_carrito_items, linesCount)
            }
            binding.tvCartUnitsBadge.alpha = 1f
            binding.btnOpenCheckout.alpha = 1f
        }
    }

    private fun openCartSheet() {
        if (supportFragmentManager.findFragmentByTag(PosCartSheet.TAG) != null) return
        PosCartSheet().show(supportFragmentManager, PosCartSheet.TAG)
    }

    private fun openCheckoutSheet() {
        if (supportFragmentManager.findFragmentByTag(PosCheckoutSheet.TAG) != null) return
        PosCheckoutSheet().show(supportFragmentManager, PosCheckoutSheet.TAG)
    }

    private fun openQuickSaleSheet() {
        if (supportFragmentManager.findFragmentByTag(PosQuickSaleSheet.TAG) != null) return
        PosQuickSaleSheet().show(supportFragmentManager, PosQuickSaleSheet.TAG)
    }

    // region PosQuickSaleSheetHost

    override fun getUnregisteredSuggestions(): List<UnregisteredProductSuggestion> = unregisteredSuggestions

    override fun onQuickSaleAdded(
        name: String,
        unitPrice: Double,
        quantity: Int,
        photoPath: String?,
        openCheckoutImmediately: Boolean
    ) {
        val added = cartEngine.addManualItem(
            nombre = name,
            precioVenta = unitPrice,
            cantidad = quantity,
            localPhotoPath = photoPath
        ) ?: return
        // Actualizar en memoria para que aparezca de inmediato si se agrega otro ítem en la misma venta
        val freshRow = com.gomezmart.app.data.UnregisteredSaleRow(
            nombreProducto = added.nombre,
            precioVenta = added.precioVenta,
            timestamp = System.currentTimeMillis()
        )
        unregisteredSuggestions = PosUnregisteredHistory.buildSuggestions(
            listOf(freshRow) + unregisteredSuggestions.map {
                com.gomezmart.app.data.UnregisteredSaleRow(it.name, it.lastPrice, it.lastUsedAt)
            }
        )
        binding.root.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        updateCartBottomBar()
        if (openCheckoutImmediately) {
            openCheckoutSheet()
        } else {
            val qtyPrefix = if (added.cantidad > 1) "${added.cantidad}× " else "+1 "
            Toast.makeText(this, "$qtyPrefix${added.nombre}", Toast.LENGTH_SHORT).show()
        }
    }

    // endregion

    // region PosCartSheetHost

    override fun getCartLines(): List<PosCartItem> = cartEngine.items()

    override fun getCartTotal(): Double = cartEngine.totalAmount()

    override fun isProductBusiness(): Boolean {
        val prefs = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        return prefs.getString("business_type", "PRODUCTS") == "PRODUCTS"
    }

    override fun onCartLineIncrement(lineId: String) {
        val mutation = cartEngine.incrementLine(lineId)
        if (mutation?.item?.product != null) {
            maybeWarnStockOnce(mutation.item.product, mutation.exceedsStock)
        }
        updateCartBottomBar()
        refreshCatalogAsync()
    }

    override fun onCartLineDecrement(lineId: String) {
        cartEngine.decrementLine(lineId)
        updateCartBottomBar()
        refreshCatalogAsync()
    }

    override fun onCartLineSetQuantity(lineId: String, newQty: Int) {
        val mutation = cartEngine.setQuantity(lineId, newQty)
        if (mutation?.item?.product != null) {
            maybeWarnStockOnce(mutation.item.product, mutation.exceedsStock)
        }
        updateCartBottomBar()
        refreshCatalogAsync()
    }

    override fun onCartLineRemove(lineId: String) {
        cartEngine.removeLine(lineId)
        updateCartBottomBar()
        refreshCatalogAsync()
    }

    override fun onCartClearRequested() {
        cartEngine.clear()
        warnedStockProductIds.clear()
        updateCartBottomBar()
        refreshCatalogAsync()
    }

    override fun onCartProceedToCheckout() {
        if (!cartEngine.isEmpty()) {
            openCheckoutSheet()
        }
    }

    // endregion

    // region PosCheckoutSheetHost

    override fun getCheckoutTotal(): Double = cartEngine.totalAmount()

    override fun getCheckoutUnits(): Int = cartEngine.totalUnits()

    override fun isCashSessionOpen(): Boolean = isCashOpen

    override fun onConfirmPosSale(
        paymentMethod: String,
        onSuccess: (List<SaleEntity>) -> Unit,
        onError: (String) -> Unit
    ) {
        if (cartEngine.isEmpty()) {
            onError(tr(R.string.c_el_carrito_esta_vacio))
            return
        }

        val docPrefs = getSharedPreferences("DocumentPrefs", MODE_PRIVATE)
        val docType = "NOTA_VENTA"
        val series = "NV01"
        val nextCorrelative = docPrefs.getInt("last_${docType.lowercase()}", 0) + 1

        val pairs = cartEngine.buildSaleEntities(
            transactionId = currentTransactionId,
            paymentMethod = paymentMethod,
            documentType = docType,
            series = series,
            correlative = nextCorrelative
        )

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val savedSales = pairs.map { it.first }
                val totalVenta = savedSales.sumOf { it.total }

                // Todo o nada: si la app se cierra a la mitad no queda una venta incompleta.
                // El stock se descuenta en la base (stock - cantidad) y no con la copia del carrito,
                // que pudo cambiar por otra venta o por la sincronización.
                database.runInTransaction {
                    for ((sale, product) in pairs) {
                        database.saleDao().insert(sale)
                        if (product != null) {
                            database.productDao().adjustStock(product.id, -sale.cantidad)
                        }
                    }
                }

                val syncManager = SyncManager(this@VentasActivity)
                val bizName = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
                    .getString("business_name", "Mi Negocio") ?: "Mi Negocio"
                val currencySym = CurrencyManager.getCurrency(this@VentasActivity).symbol
                val salePushMeta = mapOf<String, Any>(
                    "transactionTotal" to totalVenta,
                    "transactionItemCount" to savedSales.size,
                    "saleBusinessName" to bizName,
                    "currencySymbol" to currencySym
                )
                savedSales.forEach { sale ->
                    syncManager.syncSaleToCloud(sale, salePushMeta)
                }

                val log = MovementLogEntity(
                    type = "SALE",
                    title = "Venta Realizada",
                    description = if (savedSales.size == 1) savedSales[0].nombreProducto else "${savedSales.size} productos",
                    value = "+ ${CurrencyManager.format(totalVenta, this@VentasActivity)}",
                    colorHex = "#059669",
                    iconRes = android.R.drawable.ic_menu_add
                )
                database.movementLogDao().insert(log)
                syncManager.syncLogToCloud(log)

                docPrefs.edit().putInt("last_${docType.lowercase()}", nextCorrelative).apply()
                syncManager.scheduleOfflineSync()

                withContext(Dispatchers.Main) {
                    AppSounds.play(this@VentasActivity, AppSounds.Sound.DINERO)
                    val totalStr = CurrencyManager.format(totalVenta, this@VentasActivity)
                    // La venta ya sonó en la app: la notificación queda en la bandeja sin sonar otra vez.
                    NotificationHelper.showSaleNotification(this@VentasActivity, totalStr, bizName, silent = true)

                    // Limpiar carrito y preparar nueva transacción en segundo plano
                    cartEngine.clear()
                    warnedStockProductIds.clear()
                    currentTransactionId = UUID.randomUUID().toString()
                    updateCartBottomBar()
                    loadCatalogAndState()

                    onSuccess(savedSales)
                }
            } catch (e: Exception) {
                Log.e("Ventas", "Error al finalizar venta: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    onError(tr(R.string.c_error_al_procesar_venta, e.message))
                }
            }
        }
    }

    override fun onSharePosReceiptPdf(items: List<SaleEntity>, customerPhone: String) {
        sharePdfComprobante(items, customerPhone)
    }

    override fun onPrintPosBluetoothTicket(items: List<SaleEntity>) {
        if (supportFragmentManager.findFragmentByTag(PosSaleNotePreviewSheet.TAG) != null) return
        currentSaleNoteItems = items
        PosSaleNotePreviewSheet().show(supportFragmentManager, PosSaleNotePreviewSheet.TAG)
    }

    override fun getSaleNoteItems(): List<SaleEntity> = currentSaleNoteItems

    override fun onEmitFormalReceipt(
        items: List<SaleEntity>,
        onUpdated: (updatedItems: List<SaleEntity>, customerPhone: String) -> Unit
    ) {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_comprobantes_de_pago))
            .setMessage(
                tr(R.string.c_nota_de_venta_activa_emitida_automaticam) +
                    tr(R.string.c_boleta_electronica_proximamente_2) +
                    tr(R.string.c_factura_electronica_proximamente_2) +
                    tr(R.string.c_estamos_preparando_la_integracion_oficia)
            )
            .setPositiveButton(tr(R.string.c_entendido), null)
            .show()
    }

    override fun onCheckoutFinishedStartNewSale() {
        // El carrito ya se reinició al confirmar la venta; refrescamos vista por si hubo cambios
        updateCartBottomBar()
        refreshCatalogAsync()
    }

    // endregion

    // region Comprobantes, PDF, Bluetooth y DNI/RUC

    private fun showCustomerDataDialog(
        items: List<SaleEntity>,
        docType: String,
        onUpdated: (updatedItems: List<SaleEntity>, customerPhone: String) -> Unit
    ) {
        val view = layoutInflater.inflate(R.layout.dialog_customer_data, null)
        val etDoc = view.findViewById<android.widget.EditText>(R.id.etCustomerDoc)
        val etName = view.findViewById<android.widget.EditText>(R.id.etCustomerName)
        val etPhone = view.findViewById<android.widget.EditText>(R.id.etCustomerPhone)
        val etAddress = view.findViewById<android.widget.EditText>(R.id.etCustomerAddress)
        val progress = view.findViewById<View>(R.id.progressDocSearch)

        val layoutDoc = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layoutCustomerDoc)
        val layoutName = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layoutCustomerName)
        val layoutAddress = view.findViewById<com.google.android.material.textfield.TextInputLayout>(R.id.layoutCustomerAddress)

        layoutDoc.hint = if (docType == "FACTURA") tr(R.string.c_ruc_del_cliente) else "DNI (Opcional)"
        layoutName.hint = if (docType == "FACTURA") tr(R.string.c_razon_social) else "Nombre (Opcional)"
        layoutAddress.visibility = if (docType == "FACTURA") View.VISIBLE else View.GONE

        // Precargar datos previos si ya se había emitido
        items.firstOrNull()?.let { first ->
            if (first.customerDoc.isNotBlank()) etDoc.setText(first.customerDoc)
            if (first.customerName.isNotBlank()) etName.setText(first.customerName)
            if (first.customerAddress.isNotBlank()) etAddress.setText(first.customerAddress)
        }

        val apiToken = ApiTokenStore.get(this)

        val consultaAction = {
            val code = etDoc.text.toString().trim()
            if (code.length == 8 || code.length == 11) {
                if (apiToken.isNotEmpty()) {
                    ejecutarConsultaDocumento(code, apiToken, etName, etAddress, progress)
                }
            }
        }
        etDoc.addTextChangedListener { text ->
            if (text?.length == 8 || text?.length == 11) consultaAction()
        }
        layoutDoc.setEndIconOnClickListener { consultaAction() }

        AlertDialog.Builder(this)
            .setTitle(if (docType == "FACTURA") tr(R.string.c_datos_para_factura) else tr(R.string.c_datos_para_boleta))
            .setView(view)
            .setPositiveButton(tr(R.string.c_guardar_comprobante)) { _, _ ->
                val phone = etPhone.text.toString().trim()
                val doc = etDoc.text.toString().trim()
                val name = etName.text.toString().trim()
                val address = etAddress.text.toString().trim()

                persistReceiptUpdate(items, docType, doc, name, address) { updated ->
                    onUpdated(updated, phone)
                    Toast.makeText(this, tr(R.string.c_comprobante_actualizado), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun persistReceiptUpdate(
        items: List<SaleEntity>,
        docType: String,
        cDoc: String,
        cName: String,
        cAddress: String,
        onDone: (List<SaleEntity>) -> Unit
    ) {
        if (docType != "NOTA_VENTA") {
            Toast.makeText(
                this,
                tr(R.string.c_boleta_y_factura_electronica_estaran_dis_2),
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val docPrefs = getSharedPreferences("DocumentPrefs", MODE_PRIVATE)
        val first = items.firstOrNull()
        val sameTypeAlreadyAssigned = first != null && first.documentType == docType && first.correlative > 0
        val series = when (docType) {
            "BOLETA" -> "B001"
            "FACTURA" -> "F001"
            else -> "NV01"
        }
        val correlative = if (sameTypeAlreadyAssigned && first != null) {
            first.correlative
        } else {
            docPrefs.getInt("last_${docType.lowercase()}", 0) + 1
        }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                items.forEach { sale ->
                    sale.documentType = docType
                    sale.series = series
                    sale.correlative = correlative
                    sale.customerDoc = cDoc
                    sale.customerName = cName
                    sale.customerAddress = cAddress
                    sale.isSynced = false
                    database.saleDao().update(sale)
                }
                if (!sameTypeAlreadyAssigned) {
                    docPrefs.edit().putInt("last_${docType.lowercase()}", correlative).apply()
                }
                SyncManager(this@VentasActivity).scheduleOfflineSync()
                withContext(Dispatchers.Main) {
                    onDone(items)
                }
            } catch (e: Exception) {
                Log.e("Ventas", "Error actualizando comprobante: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@VentasActivity, tr(R.string.c_no_se_pudo_actualizar_el_comprobante), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun sharePdfComprobante(items: List<SaleEntity>, customerPhone: String) {
        val pdfFile = ComprobantePdfGenerator(this).generateComprobantePdf(items)
        if (pdfFile != null && pdfFile.exists()) {
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.provider", pdfFile)

            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

            if (customerPhone.isNotEmpty()) {
                val whatsappNum = CurrencyManager.formatWhatsAppNumber(customerPhone, this)
                try {
                    shareIntent.`package` = "com.whatsapp"
                    shareIntent.putExtra("jid", "$whatsappNum@s.whatsapp.net")
                    startActivity(shareIntent)
                } catch (_: Exception) {
                    startActivity(Intent.createChooser(shareIntent, tr(R.string.c_enviar_comprobante)))
                }
            } else {
                startActivity(Intent.createChooser(shareIntent, tr(R.string.c_enviar_comprobante)))
            }
        } else {
            Toast.makeText(this, tr(R.string.c_error_al_generar_pdf), Toast.LENGTH_SHORT).show()
        }
    }

    private fun printBluetoothTicket(items: List<SaleEntity>) {
        val printerHelper = BluetoothPrinterHelper(this)
        if (!printerHelper.hasConnectPermission() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            pendingTicketItems = items
            bluetoothPermissionLauncher.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
            return
        }
        val devices = printerHelper.getPairedDevices()
        if (devices.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_no_hay_impresoras_vinculadas), Toast.LENGTH_SHORT).show()
        } else {
            val deviceNames = devices.map { printerHelper.deviceName(it) }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_seleccionar_impresora))
                .setItems(deviceNames) { _, which ->
                    val selectedDevice = devices[which]
                    val receiptContent = generateReceiptText(items)
                    printerHelper.connectAndPrint(selectedDevice, receiptContent)
                }
                .show()
        }
    }

    private fun generateReceiptText(items: List<SaleEntity>): String {
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val name = prefs.getString("business_name", "Mi Negocio")
        val phone = prefs.getString("business_phone", "")
        val currency = com.gomezmart.app.util.CurrencyManager.getSymbol(this)

        val sb = StringBuilder()
        sb.append("$name\n")
        if (!phone.isNullOrEmpty()) sb.append("Tel: $phone\n")
        items.firstOrNull()?.let { first ->
            val label = when (first.documentType) {
                "BOLETA" -> "BOLETA DE VENTA"
                "FACTURA" -> "FACTURA ELECTRONICA"
                else -> "NOTA DE VENTA"
            }
            if (first.series.isNotBlank() && first.correlative > 0) {
                sb.append("$label ${first.series}-${String.format(Locale.getDefault(), "%05d", first.correlative)}\n")
            } else {
                sb.append("$label\n")
            }
            val sdf = java.text.SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
            sb.append("${sdf.format(java.util.Date(first.timestamp))}\n")
        }
        sb.append("--------------------------------\n")
        items.forEach {
            sb.append("${it.nombreProducto}\n")
            sb.append("${it.cantidad} x ${CurrencyManager.format(it.precioVenta, currency)} = ${CurrencyManager.format(it.total, currency)}\n")
        }
        sb.append("--------------------------------\n")
        val total = items.sumOf { it.total }
        sb.append("TOTAL: ${CurrencyManager.format(total, currency)}\n")
        items.firstOrNull()?.paymentMethod?.takeIf { it.isNotBlank() }?.let { method ->
            sb.append("Pago: $method\n")
        }
        sb.append(tr(R.string.c_gracias_por_su_compra_2))
        return sb.toString()
    }

    private fun ejecutarConsultaDocumento(
        code: String,
        token: String,
        etName: android.widget.EditText,
        etAddress: android.widget.EditText,
        progress: View
    ) {
        lifecycleScope.launch {
            try {
                progress.visibility = View.VISIBLE
                if (code.length == 8) {
                    val res = withContext(Dispatchers.IO) { RetrofitClient.api.buscarDni(code, token) }
                    if (res.success && res.data != null) {
                        val fullName = res.data.nombreCompleto ?: res.data.nombre_completo
                            ?: "${res.data.nombres ?: res.data.nombre ?: ""} ${res.data.apellidoPaterno ?: ""} ${res.data.apellidoMaterno ?: ""}"
                        etName.setText(fullName.trim().uppercase())
                    } else {
                        Toast.makeText(this@VentasActivity, tr(R.string.c_dni_no_encontrado), Toast.LENGTH_SHORT).show()
                    }
                } else {
                    val res = withContext(Dispatchers.IO) { RetrofitClient.api.buscarRuc(code, token) }
                    if (res.success && res.data != null) {
                        val bizName = res.data.razonSocial ?: res.data.razon_social ?: res.data.nombre_o_razon_social
                        val bizAddr = res.data.direccion ?: res.data.direccion_completa
                        etName.setText(bizName?.uppercase())
                        etAddress.setText(bizAddr?.uppercase())
                    } else {
                        Toast.makeText(this@VentasActivity, tr(R.string.c_ruc_no_encontrado_o_invalido), Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e("Ventas", "Error en consulta: ${e.message}")
                Toast.makeText(this@VentasActivity, tr(R.string.c_error_de_conexion_con_sunat_reniec), Toast.LENGTH_SHORT).show()
            } finally {
                progress.visibility = View.GONE
            }
        }
    }

    // endregion

    // region Escáner continuo, venta manual y CSV

    private fun startContinuousBarcodeScanner() {
        continuousScanActive = true
        binding.cardScanBanner.visibility = View.VISIBLE
        binding.tvScanBannerText.text = tr(R.string.c_escaneo_rapido_activo_toca_listo_al)
        launchSingleScanStep()
    }

    private fun launchSingleScanStep() {
        if (!continuousScanActive || isFinishing || isDestroyed) return
        pendingScanRunnable?.let { scanHandler.removeCallbacks(it) }

        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .enableAutoZoom()
            .build()

        CodeScannerHelper.startScan(this, options)
            .addOnSuccessListener { barcode ->
                val code = barcode.rawValue.orEmpty()
                val matched = PosCatalogFilter.findByBarcode(allProducts, code)
                if (matched != null) {
                    handleCatalogIncrement(matched)
                    AppSounds.play(this, AppSounds.Sound.ESCANEO)
                    shortVibrate()
                    val priceStr = CurrencyManager.format(matched.precioVenta, this)
                    binding.cardScanBanner.visibility = View.VISIBLE
                    binding.tvScanBannerText.text = "+1 ${matched.nombre} · $priceStr"
                } else {
                    AppSounds.play(this, AppSounds.Sound.ERROR)
                    binding.cardScanBanner.visibility = View.VISIBLE
                    binding.tvScanBannerText.text = tr(R.string.c_no_encontrado, code)
                }

                if (continuousScanActive) {
                    val nextStep = Runnable { launchSingleScanStep() }
                    pendingScanRunnable = nextStep
                    scanHandler.postDelayed(nextStep, 600L)
                }
            }
            .addOnCanceledListener {
                stopContinuousScan()
            }
            .addOnFailureListener { e ->
                val code = (e as? MlKitException)?.errorCode
                if (code == MlKitException.CODE_SCANNER_CANCELLED || code != null) {
                    stopContinuousScan()
                }
            }
    }

    private fun stopContinuousScan() {
        continuousScanActive = false
        pendingScanRunnable?.let { scanHandler.removeCallbacks(it) }
        pendingScanRunnable = null
        binding.cardScanBanner.visibility = View.GONE
    }

    private fun shortVibrate() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v?.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    v?.vibrate(45L)
                }
            }
        } catch (_: Exception) {
            // Sin permiso o sin vibrador: ignorar silenciosamente
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
        imm.hideSoftInputFromWindow(binding.root.windowToken, 0)
        binding.etPosSearch.clearFocus()
    }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent?): Boolean {
        if (ev?.action == android.view.MotionEvent.ACTION_DOWN) {
            val v = currentFocus
            if (v is android.widget.EditText) {
                val outRect = android.graphics.Rect()
                v.getGlobalVisibleRect(outRect)
                if (!outRect.contains(ev.rawX.toInt(), ev.rawY.toInt())) {
                    hideKeyboard()
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onDestroy() {
        super.onDestroy()
        stopContinuousScan()
        voiceHelper.destroy()
    }

    // endregion
}
