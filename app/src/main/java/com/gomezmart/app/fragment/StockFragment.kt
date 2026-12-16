package com.gomezmart.app.fragment

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.Toast
import androidx.core.content.FileProvider
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.gomezmart.app.*
import com.gomezmart.app.adapter.ProductAdapter
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.data.SaleEntity
import com.gomezmart.app.databinding.ActivityInventarioBinding
import com.gomezmart.app.inventory.InventoryInsights
import com.gomezmart.app.inventory.InventoryInsights.Status
import com.gomezmart.app.inventory.InventoryLabels
import com.gomezmart.app.inventory.InventoryProSheets
import com.gomezmart.app.inventory.InventoryQuickSheet
import com.gomezmart.app.inventory.InventoryStockOps
import com.gomezmart.app.inventory.UnregisteredProductsSheet
import com.gomezmart.app.pos.PosUnregisteredHistory
import com.gomezmart.app.pos.UnregisteredProductSuggestion
import com.gomezmart.app.performance.PerformanceReportPdf
import com.gomezmart.app.performance.PerformanceUi
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductMarketplacePolicy
import com.gomezmart.app.util.VoiceRecognitionHelper
import com.google.android.material.chip.Chip
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import kotlinx.coroutines.*
import java.io.File
import com.gomezmart.app.util.tr

/**
 * Inventario (rediseño 2026-12): resumen del valor de la mercadería, buscador con voz y escáner,
 * chips rápidos por estado, filtros (categoría, Mercado, orden, umbral de poco stock), panel
 * "Necesitan atención", ficha rápida con ajustes y las funciones PRO de reponer y conteo físico.
 */
class StockFragment : Fragment() {

    private var _binding: ActivityInventarioBinding? = null
    private val binding get() = _binding!!

    private val adapter by lazy {
        ProductAdapter(
            onEdit = { product ->
                startActivity(Intent(requireContext(), AddProductActivity::class.java).putExtra("PRODUCT_ID", product.id))
            },
            onViewLabel = { product -> openQuickSheet(product) },
            onStockQuickChange = { product, delta -> handleStockQuickChange(product, delta) },
            onSelectionChanged = { count -> updateMultiSelectUI(count) }
        )
    }

    private enum class Sort(val label: String) {
        URGENTE(tr(com.gomezmart.app.R.string.c_mas_urgente)), NOMBRE("Nombre"), STOCK("Stock"), PRECIO("Precio"), GANANCIA("Ganancia %"), VENDIDOS(tr(com.gomezmart.app.R.string.c_mas_vendidos))
    }

    private enum class Quick { TODOS, AGOTADOS, POCO, POR_VENCER, SIN_MOVERSE }

    private val database: AppDatabase?
        get() = context?.applicationContext?.let { AppDatabase.getDatabase(it) }
    private var loadJob: Job? = null
    private var currentSort = Sort.URGENTE
    private var isReversed = false
    private var currentCategory: String = "Todos"
    private var currentSearchQuery: String = ""
    /** null = Todos. */
    private var marketFilter: ProductMarketplacePolicy.InventoryPublishState? = null
    private var quickFilter = Quick.TODOS
    private var isMultiSelectMode: Boolean = false
    private val voiceHelper by lazy { context?.let { VoiceRecognitionHelper(it) } }
    private var lastUnsyncedCount: Int = 0
    private var isNetworkAvailable: Boolean = true
    private var syncEventsJob: Job? = null
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null

    // Último cálculo (para la ficha rápida, el PDF y el panel de atención)
    private var lastInsights: Map<String, InventoryInsights.ProductInsight> = emptyMap()
    private var lastSummary: InventoryInsights.Summary? = null
    private var lastAllProducts: List<ProductEntity> = emptyList()
    private var lastAttentionKey: String? = null
    private val quickChips = mutableMapOf<Quick, Chip>()

    // Ventas de 30 días en memoria: no se releen en cada tecla del buscador.
    private var cachedSales: List<SaleEntity> = emptyList()
    private var cachedLastSale: Map<String, Long> = emptyMap()
    private var cachedSalesAt: Long = 0L
    private var pendingUnregistered: List<UnregisteredProductSuggestion> = emptyList()

    fun openDrawer() {
        if (_binding != null) binding.drawerLayoutInventario.openDrawer(GravityCompat.START)
    }

    override fun onStart() {
        super.onStart()
        invalidateSales()
        loadProducts()
        syncEventsJob?.cancel()
        syncEventsJob = viewLifecycleOwner.lifecycleScope.launch {
            com.gomezmart.app.sync.BusinessRealtimeSyncEngine.events.collect { ev ->
                if (ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.INVENTORY ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.UPLOAD_COMPLETED
                ) {
                    if (_binding != null) { invalidateSales(); loadProducts() }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        syncEventsJob?.cancel()
        syncEventsJob = null
        loadJob?.cancel()
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = ActivityInventarioBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val base = activity as? BaseActivity
        base?.applyWindowInsets(binding.layoutStockHeader, applyTop = true, applyBottom = false)
        keepFabOutOfKeyboard()

        ViewCompat.setOnApplyWindowInsetsListener(binding.drawerScrollViewInventario) { v, insets ->
            val statusBars = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            v.setPadding(0, statusBars.top, 0, navBars.bottom)
            insets
        }

        val prefs = requireContext().getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        adapter.setBusinessType(businessType)

        val name = InventoryLabels.businessName(requireContext())
        binding.tvInvBusinessName.text = name
        binding.tvInvBusinessName.visibility = View.VISIBLE

        setupQuickChips()
        setupSyncIndicator()
        setupRecyclerView()
        setupListeners()
        renderThreshold()
    }

    /**
     * El botón "Producto" no sube con el teclado: se oculta mientras el teclado está abierto
     * y vuelve a su sitio al cerrarlo. Solo respeta la barra de navegación del sistema.
     */
    private fun keepFabOutOfKeyboard() {
        val fab = binding.fabAddProducto
        val params = fab.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val initialBottom = params.bottomMargin
        var hiddenByKeyboard = false
        ViewCompat.setOnApplyWindowInsetsListener(fab) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboardOpen = insets.isVisible(WindowInsetsCompat.Type.ime()) &&
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom > bars.bottom
            val lp = v.layoutParams as ViewGroup.MarginLayoutParams
            val target = initialBottom + bars.bottom
            if (lp.bottomMargin != target) {
                lp.bottomMargin = target
                if (v.isInLayout) v.post { if (v.isAttachedToWindow) v.layoutParams = lp } else v.layoutParams = lp
            }
            if (keyboardOpen && v.visibility == View.VISIBLE) {
                hiddenByKeyboard = true
                v.visibility = View.GONE
            } else if (!keyboardOpen && hiddenByKeyboard) {
                hiddenByKeyboard = false
                v.visibility = View.VISIBLE
            }
            insets
        }
        ViewCompat.requestApplyInsets(fab)
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            invalidateSales()
            loadProducts()
            refreshMarketplaceVisibility()
        } else {
            stopMarketplaceVisibility()
        }
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden) {
            loadProducts()
            refreshMarketplaceVisibility()
        }
    }

    private var marketVisibilityReg: com.google.firebase.firestore.ListenerRegistration? = null

    /**
     * Escucha en tiempo real qué productos ven de verdad los compradores, para el indicador del
     * inventario ("Publicando…" pasa a "Mercado" en cuanto el servidor lo publica).
     */
    private fun refreshMarketplaceVisibility() {
        val ctx = context ?: return
        if ((activity as? BaseActivity)?.isGuestUser() == true) return
        val type = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            .getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        if (!type.equals("PRODUCTS", ignoreCase = true)) return
        if (marketVisibilityReg != null) return
        marketVisibilityReg = com.gomezmart.app.util.MarketplaceVisibilityChecker.listen(ctx, type) { state ->
            if (_binding != null) adapter.setMarketplaceVisibility(state)
        }
    }

    private fun stopMarketplaceVisibility() {
        marketVisibilityReg?.remove()
        marketVisibilityReg = null
    }

    override fun onPause() {
        super.onPause()
        stopMarketplaceVisibility()
    }

    private fun setupRecyclerView() {
        binding.rvInventario.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = this@StockFragment.adapter
            setHasFixedSize(true)
            setItemViewCacheSize(20)
        }
    }

    // ------------------------------------------------------------------ Sincronización

    private fun setupSyncIndicator() {
        if ((activity as? BaseActivity)?.isGuestUser() == true) {
            binding.btnSyncIndicator.visibility = View.GONE
            return
        }
        val cm = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                isNetworkAvailable = true
                activity?.runOnUiThread { updateSyncIconState() }
            }
            override fun onLost(network: android.net.Network) {
                isNetworkAvailable = false
                activity?.runOnUiThread { updateSyncIconState() }
            }
        }
        runCatching { cm.registerDefaultNetworkCallback(callback); networkCallback = callback }
        updateSyncIconState()
    }

    private fun updateSyncIconState(showDialog: Boolean = false) {
        if ((activity as? BaseActivity)?.isGuestUser() == true) {
            if (_binding != null) binding.btnSyncIndicator.visibility = View.GONE
            return
        }
        val dbInstance = database ?: return
        viewLifecycleOwnerOrNull()?.lifecycleScope?.launch(Dispatchers.IO) {
            val activeProducts = dbInstance.productDao().allProducts.filter { !it.isDeleted }
            val unsynced = activeProducts.count { !it.isSynced }
            lastUnsyncedCount = unsynced
            val pendingPhotos = activeProducts.sumOf { countPendingPhotos(it) }

            withContext(Dispatchers.Main) {
                if (_binding == null) return@withContext
                renderPendingPhotosBanner(pendingPhotos)
                val networkStatus = if (isNetworkAvailable) "Conectado" else "Sin internet"
                val syncStatusText = if (unsynced > 0) "Sincronizando ($unsynced pendientes)" else tr(com.gomezmart.app.R.string.c_todo_al_dia_2)
                val pill = binding.btnSyncIndicator
                val (text, fg, bg) = when {
                    !isNetworkAvailable -> Triple("Sin internet", Color.parseColor("#374151"), Color.parseColor("#F3F4F6"))
                    unsynced > 0 -> Triple("⟳ $unsynced pendiente${if (unsynced == 1) "" else "s"}", Color.parseColor("#92400E"), Color.parseColor("#FEF3C7"))
                    else -> Triple(tr(com.gomezmart.app.R.string.c_al_dia_3), Color.parseColor("#065F46"), Color.parseColor("#ECFDF5"))
                }
                pill.text = text
                pill.setTextColor(fg)
                pill.background = GradientDrawable().apply { setColor(bg); cornerRadius = 999f }

                if (showDialog) {
                    AlertDialog.Builder(requireContext())
                        .setTitle(tr(com.gomezmart.app.R.string.c_estado_de_sincronizacion))
                        .setMessage(tr(com.gomezmart.app.R.string.c_internet_estado, networkStatus, syncStatusText))
                        .setPositiveButton(tr(com.gomezmart.app.R.string.c_sincronizar_ahora)) { _, _ -> forceFullSync() }
                        .setNegativeButton(tr(com.gomezmart.app.R.string.c_cerrar), null).show()
                }
            }
        }
    }

    private fun viewLifecycleOwnerOrNull() = if (_binding != null) viewLifecycleOwner else null

    /**
     * Las fotos sin subir viven solo en la carpeta de la app: si se desinstala o se borran sus datos,
     * se pierden para siempre. Avisar al dueño y dejarle forzar la subida (este aviso no se oculta).
     */
    private fun renderPendingPhotosBanner(pendingPhotos: Int) {
        val card = binding.cardPendingPhotosBanner
        if (pendingPhotos <= 0) {
            card.visibility = View.GONE
            return
        }
        card.visibility = View.VISIBLE
        val fotos = if (pendingPhotos == 1) tr(com.gomezmart.app.R.string.c_1_foto_que_aun_no_se) else tr(com.gomezmart.app.R.string.c_fotos_que_aun_no_se_suben, pendingPhotos)
        binding.tvPendingPhotosBanner.text = if (isNetworkAvailable) {
            tr(com.gomezmart.app.R.string.c_tienes_a_la_nube_no_desinstales, fotos)
        } else {
            tr(com.gomezmart.app.R.string.c_tienes_a_la_nube_conectate_a, fotos)
        }
        binding.btnUploadPendingPhotos.visibility = if (isNetworkAvailable) View.VISIBLE else View.GONE
        binding.btnUploadPendingPhotos.setOnClickListener { uploadPendingPhotosNow() }
    }

    private var isUploadingPendingPhotos = false

    private fun countPendingPhotos(p: ProductEntity): Int = runCatching {
        ProductMarketplacePolicy.countPendingLocalPhotos(ProductMarketplacePolicy.readSlots(p)) { path -> File(path).exists() }
    }.getOrDefault(0)

    private fun uploadPendingPhotosNow() {
        if (isUploadingPendingPhotos) return
        val dbInstance = database ?: return
        val ctx = context?.applicationContext ?: return
        isUploadingPendingPhotos = true
        binding.btnUploadPendingPhotos.isEnabled = false
        binding.btnUploadPendingPhotos.text = tr(com.gomezmart.app.R.string.c_subiendo)

        lifecycleScope.launch {
            val pendingBefore = withContext(Dispatchers.IO) {
                // SyncWorker solo reintenta productos sin sincronizar. Algunos quedaron marcados como
                // sincronizados sin que sus fotos subieran (1.5.65): volver a marcarlos para reintentar.
                val withPending = dbInstance.productDao().allProducts.filter { !it.isDeleted && countPendingPhotos(it) > 0 }
                withPending.filter { it.isSynced }.forEach { p ->
                    p.isSynced = false
                    dbInstance.productDao().update(p)
                }
                withPending.sumOf { countPendingPhotos(it) }
            }

            // immediate = true: si una sincronización anterior falló, WorkManager la deja esperando
            // para reintentar (cada vez más tarde) y con KEEP este pedido se ignoraba en silencio.
            SyncManager(ctx).scheduleOfflineSync(immediate = true)

            // Esperar a que la sincronización arranque y termine (máx. ~2 min) para informar el resultado.
            withTimeoutOrNull(10_000) { while (!SyncWorker.isRunning.get()) delay(300) }
            withTimeoutOrNull(120_000) { while (SyncWorker.isRunning.get()) delay(500) }

            val (pendingAfter, quotaBlocked) = withContext(Dispatchers.IO) {
                val stillPending = dbInstance.productDao().allProducts.filter { !it.isDeleted && countPendingPhotos(it) > 0 }
                val quota = stillPending.any {
                    com.gomezmart.app.util.ProductPhotoUploadNotice.getIssue(ctx, it.id)?.reason ==
                        com.gomezmart.app.util.ProductPhotoUploadNotice.Reason.QUOTA
                }
                stillPending.sumOf { countPendingPhotos(it) } to quota
            }

            isUploadingPendingPhotos = false
            if (_binding == null || !isAdded) return@launch
            binding.btnUploadPendingPhotos.isEnabled = true
            binding.btnUploadPendingPhotos.text = tr(com.gomezmart.app.R.string.c_subir_3)
            val uploaded = (pendingBefore - pendingAfter).coerceAtLeast(0)
            val message = when {
                pendingAfter == 0 -> tr(com.gomezmart.app.R.string.c_listo_se_subieron_foto_s_a, uploaded)
                quotaBlocked -> tr(com.gomezmart.app.R.string.c_no_se_subieron_foto_s_alcanzaste, pendingAfter)
                !isNetworkAvailable -> tr(com.gomezmart.app.R.string.c_no_se_subieron_foto_s_no, pendingAfter)
                else -> tr(com.gomezmart.app.R.string.c_no_se_subieron_foto_s_el, pendingAfter)
            }
            Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
            loadProducts()
        }
    }

    private fun forceFullSync() {
        Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_iniciando_sincronizacion_total), Toast.LENGTH_SHORT).show()
        SyncManager(requireContext()).scheduleOfflineSync(immediate = true)
        loadProducts()
    }

    // ------------------------------------------------------------------ Controles

    private fun setupListeners() {
        binding.btnSyncIndicator.setOnClickListener { updateSyncIconState(true) }
        binding.btnInvMenu.setOnClickListener { showOverflowMenu(it) }
        binding.chipOpenFilters.setOnClickListener { openDrawer() }
        binding.chipMarketMenu.setOnClickListener { showMarketMenu(it) }
        binding.chipSortMenu.setOnClickListener { showSortSelector() }
        binding.btnScanInventario.setOnClickListener { checkProductByCode() }
        binding.btnEmptyShowAll.setOnClickListener { clearAllFilters() }

        binding.btnVoiceSearch.setOnClickListener {
            voiceHelper?.startListening { text ->
                binding.etSearchInventario.setText(text)
                currentSearchQuery = text
                loadProducts()
            }
        }

        binding.fabAddProducto.setOnClickListener { showAddProductOptions() }
        binding.btnExitEditorMode.setOnClickListener { if (isMultiSelectMode) toggleMultiSelectMode(false) }

        binding.etSearchInventario.addTextChangedListener {
            currentSearchQuery = it.toString()
            loadProducts()
            binding.btnSearchClear.visibility = if (currentSearchQuery.isNotEmpty()) View.VISIBLE else View.GONE
        }
        binding.btnSearchClear.setOnClickListener {
            binding.etSearchInventario.setText("")
            binding.etSearchInventario.clearFocus()
            hideKeyboard()
        }

        // Menú lateral
        binding.btnFilterCategory.setOnClickListener { showCategorySelector() }
        binding.btnSortAttribute.setOnClickListener { showSortSelector() }
        binding.btnSortOrder.setOnClickListener {
            isReversed = !isReversed
            renderSortLabels()
            loadProducts()
        }
        binding.btnThresholdMinus.setOnClickListener { changeThreshold(-1) }
        binding.btnThresholdPlus.setOnClickListener { changeThreshold(1) }
        binding.btnDrawerRestock.setOnClickListener { closeDrawer(); openRestock() }
        binding.btnDrawerCount.setOnClickListener { closeDrawer(); openCount() }
        binding.btnMultiDelete.setOnClickListener { closeDrawer(); toggleMultiSelectMode(true) }
        binding.btnExportExcel.setOnClickListener { closeDrawer(); exportInventoryToCsv() }
        binding.cardUnregisteredProducts.setOnClickListener {
            if (pendingUnregistered.isNotEmpty() && childFragmentManager.findFragmentByTag(UnregisteredProductsSheet.TAG) == null) {
                UnregisteredProductsSheet.newInstance(pendingUnregistered)
                    .show(childFragmentManager, UnregisteredProductsSheet.TAG)
            }
        }
    }

    private fun closeDrawer() = binding.drawerLayoutInventario.closeDrawer(GravityCompat.START)

    private fun setupQuickChips() {
        val group = binding.chipGroupQuick
        group.removeAllViews()
        quickChips.clear()
        val d = resources.displayMetrics.density
        Quick.values().forEach { q ->
            val (fg, bg) = when (q) {
                Quick.TODOS -> Color.parseColor("#374151") to Color.WHITE
                Quick.AGOTADOS -> Color.parseColor("#991B1B") to Color.parseColor("#FEE2E2")
                Quick.POCO -> Color.parseColor("#92400E") to Color.parseColor("#FEF3C7")
                Quick.POR_VENCER -> Color.parseColor("#9A3412") to Color.parseColor("#FFEDD5")
                Quick.SIN_MOVERSE -> Color.parseColor("#374151") to Color.WHITE
            }
            val checked = intArrayOf(android.R.attr.state_checked)
            val chip = Chip(requireContext()).apply {
                id = View.generateViewId()
                isCheckable = true
                isCheckedIconVisible = false
                chipBackgroundColor = ColorStateList(arrayOf(checked, intArrayOf()), intArrayOf(Color.parseColor("#111827"), bg))
                setTextColor(ColorStateList(arrayOf(checked, intArrayOf()), intArrayOf(Color.WHITE, fg)))
                chipStrokeWidth = if (bg == Color.WHITE) 1 * d else 0f
                chipStrokeColor = ColorStateList.valueOf(Color.parseColor("#E5E7EB"))
                chipCornerRadius = 999f
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                chipMinHeight = 40 * d
                isChecked = q == quickFilter
                text = quickLabel(q, null)
            }
            group.addView(chip)
            quickChips[q] = chip
        }
        group.setOnCheckedStateChangeListener { _, ids ->
            val q = quickChips.entries.firstOrNull { it.value.id == ids.firstOrNull() }?.key ?: Quick.TODOS
            if (q != quickFilter) {
                quickFilter = q
                loadProducts()
            }
        }
    }

    private fun quickLabel(q: Quick, s: InventoryInsights.Summary?): String {
        fun n(v: Int?) = if (v == null) "" else " $v"
        return when (q) {
            Quick.TODOS -> "Todos" + n(s?.productCount)
            Quick.AGOTADOS -> "Agotados" + n(s?.count(Status.AGOTADO))
            Quick.POCO -> "Poco stock" + n(s?.count(Status.POCO))
            Quick.POR_VENCER -> "Por vencer" + n(s?.count(Status.POR_VENCER))
            Quick.SIN_MOVERSE -> "Sin moverse" + n(s?.count(Status.SIN_MOVERSE))
        }
    }

    private fun selectQuick(q: Quick) {
        quickChips[q]?.let { it.visibility = View.VISIBLE; it.isChecked = true }
    }

    private fun clearAllFilters() {
        currentCategory = "Todos"
        marketFilter = null
        if (currentSearchQuery.isNotEmpty()) binding.etSearchInventario.setText("")
        binding.btnFilterCategory.text = tr(com.gomezmart.app.R.string.c_categoria_todas)
        binding.chipMarketMenu.text = tr(com.gomezmart.app.R.string.c_mercado_todos)
        selectQuick(Quick.TODOS)
        renderFilterCount()
        loadProducts()
    }

    private fun showOverflowMenu(anchor: View) {
        val menu = PopupMenu(requireContext(), anchor)
        val m = menu.menu
        val user = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser
        val canFeature = user != null && !user.isAnonymous
        val paid = InventoryStockOps.isPaid(requireContext())
        val pro = if (paid) "" else " (PRO)"
        m.add(0, 1, 0, "Exportar a Excel")
        m.add(0, 2, 1, tr(com.gomezmart.app.R.string.c_reporte_pdf_de_inventario, pro))
        m.add(0, 3, 2, "Seleccionar varios")
        if (canFeature) {
            m.add(0, 4, 3, "Destacar productos")
            m.add(0, 5, 4, tr(com.gomezmart.app.R.string.c_rendimiento_de_destacados))
        }
        m.add(0, 6, 5, tr(com.gomezmart.app.R.string.c_lista_para_reponer, pro))
        m.add(0, 7, 6, tr(com.gomezmart.app.R.string.c_conteo_fisico, pro))
        m.add(0, 8, 7, "Ayuda")
        menu.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> exportInventoryToCsv()
                2 -> shareInventoryPdf()
                3 -> toggleMultiSelectMode(true)
                4 -> activity?.let {
                    com.gomezmart.app.featured.FeaturedPromoteActivity.start(it, "PRODUCTS", open = com.gomezmart.app.featured.FeaturedPromoteActivity.OPEN_PRODUCTS)
                }
                5 -> activity?.let {
                    com.gomezmart.app.featured.FeaturedPromoteActivity.start(it, "PRODUCTS", tab = com.gomezmart.app.featured.FeaturedPromoteActivity.TAB_STATS)
                }
                6 -> openRestock()
                7 -> openCount()
                8 -> showHelpDialog()
            }
            true
        }
        menu.show()
    }

    private fun showMarketMenu(anchor: View) {
        val menu = PopupMenu(requireContext(), anchor)
        val options = listOf(
            "Todos" to null,
            "En Mercado" to ProductMarketplacePolicy.InventoryPublishState.PUBLISHED_MARKETPLACE,
            "Solo internos" to ProductMarketplacePolicy.InventoryPublishState.INTERNAL_ONLY,
            "Por completar" to ProductMarketplacePolicy.InventoryPublishState.INCOMPLETE_FOR_MARKETPLACE
        )
        options.forEachIndexed { i, (label, _) -> menu.menu.add(0, i, i, label) }
        menu.setOnMenuItemClickListener { item ->
            val (label, state) = options[item.itemId]
            marketFilter = state
            binding.chipMarketMenu.text = if (state == null) "Mercado: todos" else "Mercado: ${label.lowercase()}"
            loadProducts()
            true
        }
        menu.show()
    }

    private fun showSortSelector() {
        val sorts = Sort.values()
        AlertDialog.Builder(requireContext())
            .setTitle(tr(com.gomezmart.app.R.string.c_ordenar_por))
            .setSingleChoiceItems(sorts.map { it.label }.toTypedArray(), currentSort.ordinal) { d, which ->
                currentSort = sorts[which]
                isReversed = false
                renderSortLabels()
                loadProducts()
                d.dismiss()
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cerrar), null)
            .show()
    }

    private fun renderSortLabels() {
        binding.chipSortMenu.text = tr(com.gomezmart.app.R.string.c_orden, currentSort.label, if (isReversed) " ↑" else "")
        binding.btnSortAttribute.text = tr(com.gomezmart.app.R.string.c_ordenar_por_2, currentSort.label)
        binding.btnSortOrder.text = if (isReversed) "Orden: invertido" else "Orden: normal"
        binding.btnSortOrder.setIconResource(if (isReversed) android.R.drawable.arrow_down_float else android.R.drawable.arrow_up_float)
    }

    private fun renderThreshold() {
        val t = InventoryStockOps.lowThreshold(requireContext())
        binding.tvThresholdValue.text = t.toString()
        binding.btnThresholdMinus.isEnabled = t > 0
        renderFilterCount()
    }

    private fun changeThreshold(delta: Int) {
        val ctx = context ?: return
        InventoryStockOps.setLowThreshold(ctx, InventoryStockOps.lowThreshold(ctx) + delta)
        renderThreshold()
        loadProducts()
    }

    private fun renderFilterCount() {
        val ctx = context ?: return
        val n = (if (currentCategory != "Todos") 1 else 0) +
            (if (InventoryStockOps.lowThreshold(ctx) != InventoryInsights.DEFAULT_LOW_THRESHOLD) 1 else 0)
        binding.chipOpenFilters.text = if (n == 0) "Filtros" else "Filtros · $n"
    }

    // ------------------------------------------------------------------ Exportar / PDF

    private fun exportInventoryToCsv() {
        val dbInstance = database ?: return
        val ctx = context ?: return
        lifecycleScope.launch {
            val products = withContext(Dispatchers.IO) { dbInstance.productDao().allProducts.filter { !it.isDeleted } }
            if (products.isEmpty()) {
                Toast.makeText(ctx, tr(com.gomezmart.app.R.string.c_no_hay_productos_en_inventario_para), Toast.LENGTH_SHORT).show()
                return@launch
            }
            val csvBuilder = StringBuilder("Codigo,Nombre,Categoria,Stock,CostoTotal,PrecioVenta\n")
            products.forEach { p ->
                val code = p.codigo.replace(",", ";")
                val name = p.nombre.replace(",", " ")
                val cat = p.categoria.replace(",", " ")
                csvBuilder.append("$code,$name,$cat,${p.stock},${p.precioCosto},${p.precioVenta}\n")
            }
            try {
                val exportDir = File(ctx.cacheDir, "exports").apply { mkdirs() }
                val file = File(exportDir, "Inventario_GoMezMart_${System.currentTimeMillis()}.csv")
                file.writeText(csvBuilder.toString())
                val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.provider", file)
                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/csv"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    putExtra(Intent.EXTRA_SUBJECT, "Reporte de Inventario - GoMezMart")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(shareIntent, tr(com.gomezmart.app.R.string.c_exportar_inventario_csv_excel)))
            } catch (e: Exception) {
                Toast.makeText(ctx, tr(com.gomezmart.app.R.string.c_error_al_exportar, e.message), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Reporte PDF del inventario (planes de pago), con el mismo formato que el Rendimiento. */
    private fun shareInventoryPdf() {
        val ctx = context ?: return
        val act = activity ?: return
        if (!InventoryStockOps.isPaid(ctx)) {
            Toast.makeText(ctx, tr(com.gomezmart.app.R.string.c_el_reporte_pdf_es_parte_de), Toast.LENGTH_SHORT).show()
            com.gomezmart.app.util.BillingManager.showSubscriptionBottomSheet(act, null)
            return
        }
        val s = lastSummary ?: return Toast.makeText(ctx, tr(com.gomezmart.app.R.string.c_espera_a_que_termine_de_calcular), Toast.LENGTH_SHORT).show()
        val products = lastAllProducts
        val ins = lastInsights
        val threshold = InventoryStockOps.lowThreshold(ctx)
        fun money(v: Double) = CurrencyManager.format(v, ctx)
        val rows = mutableListOf<Pair<String, String>>()
        rows += "" to "Resumen"
        rows += "Productos" to s.productCount.toString()
        rows += tr(com.gomezmart.app.R.string.c_unidades_en_stock) to s.units.toString()
        rows += tr(com.gomezmart.app.R.string.c_invertido_al_costo) to money(s.invested)
        rows += tr(com.gomezmart.app.R.string.c_valor_si_vendes_todo) to money(s.saleValue)
        rows += "Ganancia posible" to money(s.potentialProfit)
        rows += "" to "Estado del stock (poco stock = $threshold o menos)"
        Status.values().forEach { st -> rows += InventoryLabels.statusName(st) to s.count(st).toString() }
        val restock = InventoryInsights.restockList(products, ins, threshold)
        if (restock.isNotEmpty()) {
            rows += "" to "Para reponer (cubre 2 semanas de ventas)"
            restock.take(60).forEach { l -> rows += l.name to "${l.quantity} und. · ${money(l.cost)}" }
            rows += "Total a comprar" to money(restock.sumOf { it.cost })
        }
        rows += "" to "Productos"
        products.sortedWith(InventoryInsights.urgencyComparator(ins)).forEach { p ->
            val badge = ins[p.id]?.let { InventoryInsights.badgeText(it) } ?: tr(com.gomezmart.app.R.string.c_en_stock, p.stock)
            rows += p.nombre.ifBlank { "Producto" } to badge
        }
        runCatching {
            val dir = File(ctx.cacheDir, "exports").apply { mkdirs() }
            val file = File(dir, "Inventario_${System.currentTimeMillis()}.pdf")
            val business = InventoryLabels.businessName(ctx)
            PerformanceReportPdf.write(file, business, tr(com.gomezmart.app.R.string.c_reporte_de_inventario), rows)
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.provider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "application/pdf"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Inventario - $business")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(send, tr(com.gomezmart.app.R.string.c_compartir_reporte)))
        }.onFailure {
            Toast.makeText(ctx, tr(com.gomezmart.app.R.string.c_no_se_pudo_crear_el_reporte), Toast.LENGTH_SHORT).show()
        }
    }

    // ------------------------------------------------------------------ Selección múltiple y alta

    private fun toggleMultiSelectMode(enabled: Boolean) {
        if (_binding == null) return
        isMultiSelectMode = enabled
        adapter.setMultiSelectMode(enabled)
        binding.cardEditorBanner.visibility = if (enabled) View.VISIBLE else View.GONE
        val fab = binding.fabAddProducto
        if (enabled) {
            binding.tvEditorBannerText.text = tr(com.gomezmart.app.R.string.c_toca_los_productos_que_quieres_eliminar)
            fab.text = tr(com.gomezmart.app.R.string.c_eliminar_2)
            fab.setIconResource(android.R.drawable.ic_menu_delete)
            fab.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
            fab.setOnClickListener { showMultiDeleteConfirmation() }
        } else {
            fab.text = tr(com.gomezmart.app.R.string.c_producto_2)
            fab.setIconResource(R.drawable.ic_add_rounded_24)
            fab.backgroundTintList = ColorStateList.valueOf(InventoryLabels.C.PURPLE)
            fab.setOnClickListener { showAddProductOptions() }
            loadProducts()
        }
    }

    /** Botón "Producto": ficha completa o carga rápida múltiple. */
    private fun showAddProductOptions() {
        val ctx = context ?: return
        val dialog = com.google.android.material.bottomsheet.BottomSheetDialog(ctx)
        val sheet = layoutInflater.inflate(R.layout.bottom_sheet_add_product_options, null)
        dialog.setContentView(sheet)
        sheet.findViewById<View>(R.id.cardOptionAddProduct).setOnClickListener {
            dialog.dismiss()
            startActivity(Intent(ctx, AddProductActivity::class.java))
        }
        sheet.findViewById<View>(R.id.cardOptionQuickBatch).setOnClickListener {
            dialog.dismiss()
            if (!isAdded) return@setOnClickListener
            com.gomezmart.app.dialog.QuickBatchProductBottomSheet.show(
                context = requireContext(),
                lifecycleScope = viewLifecycleOwner.lifecycleScope,
                onProductsAdded = { if (_binding != null) loadProducts() }
            )
        }
        dialog.show()
    }

    private fun updateMultiSelectUI(count: Int) {
        if (count == -1) { toggleMultiSelectMode(true); return }
        if (isMultiSelectMode && count == 0) { toggleMultiSelectMode(false); return }
        binding.tvEditorBannerText.text = if (count == 1) "1 seleccionado" else "$count seleccionados"
    }

    private fun handleStockQuickChange(product: ProductEntity, delta: Int) {
        val ctx = context?.applicationContext ?: return
        // Copia: el objeto de la lista no se toca, así la lista detecta el cambio al recargar.
        val p = product.copy()
        lifecycleScope.launch(Dispatchers.IO) {
            p.stock = (p.stock + delta).coerceAtLeast(0)
            p.isSynced = false
            database?.productDao()?.update(p)
            SyncManager(ctx).syncProductToCloud(p)
            withContext(Dispatchers.Main) {
                loadProducts()
                Toast.makeText(ctx, "${p.nombre}: ${p.stock}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ------------------------------------------------------------------ Carga

    private fun invalidateSales() { cachedSalesAt = 0L }

    private fun loadProducts() {
        val ctx = context ?: return
        val dbInstance = database ?: return
        if (_binding == null) return
        val threshold = InventoryStockOps.lowThreshold(ctx)
        val query = currentSearchQuery.trim().lowercase()
        val category = currentCategory
        val publishFilter = marketFilter
        val quick = quickFilter
        val sort = currentSort
        val reversed = isReversed

        loadJob?.cancel()
        loadJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            try {
                val now = System.currentTimeMillis()
                val all = dbInstance.productDao().allProducts.filter { !it.isDeleted }
                if (now - cachedSalesAt > 60_000L) {
                    cachedSales = runCatching { dbInstance.saleDao().getSalesInRange(now - InventoryInsights.WINDOW_DAYS * InventoryInsights.DAY_MS, now) }.getOrDefault(emptyList())
                    cachedLastSale = runCatching { dbInstance.saleDao().getLastSalePerProduct().associate { it.productId to it.lastSale } }.getOrDefault(emptyMap())
                    cachedSalesAt = now
                }
                val insights = InventoryInsights.analyze(all, cachedSales, cachedLastSale, threshold, now)
                val summary = InventoryInsights.summarize(all, insights, threshold)
                val unregisteredPending = runCatching {
                    PosUnregisteredHistory.pendingForInventory(
                        dbInstance.saleDao().getRecentUnregisteredSales(250),
                        all
                    )
                }.getOrDefault(emptyList())
                if (!isActive) return@launch

                var list = all.asSequence()
                if (query.isNotEmpty()) {
                    list = list.filter {
                        it.nombre.lowercase().contains(query) || it.categoria.lowercase().contains(query) ||
                            it.codigo.lowercase().contains(query) || it.location.lowercase().contains(query)
                    }
                }
                if (category != "Todos") list = list.filter { it.categoria.equals(category, ignoreCase = true) }
                if (publishFilter != null) {
                    list = list.filter {
                        runCatching { ProductMarketplacePolicy.evaluateEntity(it).publishState == publishFilter }.getOrDefault(false)
                    }
                }
                val wanted = when (quick) {
                    Quick.TODOS -> null
                    Quick.AGOTADOS -> Status.AGOTADO
                    Quick.POCO -> Status.POCO
                    Quick.POR_VENCER -> Status.POR_VENCER
                    Quick.SIN_MOVERSE -> Status.SIN_MOVERSE
                }
                if (wanted != null) list = list.filter { insights[it.id]?.status == wanted }

                val byName = compareBy<ProductEntity> { it.nombre.lowercase() }
                val comparator: Comparator<ProductEntity> = when (sort) {
                    Sort.URGENTE -> InventoryInsights.urgencyComparator(insights)
                    Sort.NOMBRE -> byName
                    Sort.STOCK -> compareBy<ProductEntity> { it.stock }.then(byName)
                    Sort.PRECIO -> compareByDescending<ProductEntity> { it.precioVenta }.then(byName)
                    Sort.GANANCIA -> compareByDescending<ProductEntity> { insights[it.id]?.marginPct ?: -1.0 }.then(byName)
                    Sort.VENDIDOS -> compareByDescending<ProductEntity> { insights[it.id]?.sold30 ?: 0 }.then(byName)
                }
                val finalList = list.sortedWith(if (reversed) comparator.reversed() else comparator).toList()

                withContext(Dispatchers.Main) {
                    if (_binding == null || !isAdded) return@withContext
                    lastInsights = insights
                    lastSummary = summary
                    lastAllProducts = all
                    pendingUnregistered = unregisteredPending
                    if (unregisteredPending.isNotEmpty()) {
                        binding.cardUnregisteredProducts.visibility = View.VISIBLE
                        binding.tvUnregisteredBannerTitle.text = if (unregisteredPending.size == 1) {
                            tr(com.gomezmart.app.R.string.c_1_producto_vendido_sin_inventario)
                        } else {
                            tr(com.gomezmart.app.R.string.c_productos_vendidos_sin_inventario, unregisteredPending.size)
                        }
                    } else {
                        binding.cardUnregisteredProducts.visibility = View.GONE
                    }

                    val empty = finalList.isEmpty()
                    binding.rvInventario.visibility = if (empty) View.GONE else View.VISIBLE
                    binding.layoutEmptyInventario.visibility = if (empty) View.VISIBLE else View.GONE
                    if (empty) {
                        val noProducts = all.isEmpty()
                        binding.tvEmptyInventarioTitle.text = if (noProducts) tr(com.gomezmart.app.R.string.c_aun_no_tienes_productos) else tr(com.gomezmart.app.R.string.c_no_hay_productos_con_este_filtro)
                        binding.tvEmptyInventarioSubtitle.text = if (noProducts) tr(com.gomezmart.app.R.string.c_toca_producto_para_agregar_el_primero) else tr(com.gomezmart.app.R.string.c_prueba_con_otro_nombre_o_muestra)
                        binding.btnEmptyShowAll.visibility = if (noProducts) View.GONE else View.VISIBLE
                    }
                    adapter.updateList(finalList, insights)

                    renderHero(summary)
                    renderQuickChips(summary)
                    renderAttention(summary)
                    updateDrawerHeader(summary.saleValue, summary.invested)
                    updateSyncIconState()
                }
            } catch (e: Exception) {
                if (e !is CancellationException) e.printStackTrace()
            }
        }
    }

    private fun renderHero(s: InventoryInsights.Summary) {
        val ctx = context ?: return
        val unid = String.format(java.util.Locale.US, "%,d", s.units)
        binding.tvInvHeroCounts.text = tr(com.gomezmart.app.R.string.c_producto_unid, s.productCount, if (s.productCount == 1) "" else "s", unid)
        binding.tvInvHeroInvested.text = CurrencyManager.format(s.invested, ctx)
        binding.tvInvHeroSaleValue.text = CurrencyManager.format(s.saleValue, ctx)
        binding.tvInvHeroProfit.text = CurrencyManager.format(s.potentialProfit, ctx)
        binding.tvInvHeroProfit.setTextColor(if (s.potentialProfit < 0) Color.parseColor("#FCA5A5") else Color.parseColor("#6EE7B7"))
        // Sin costo registrado la ganancia saldría igual al precio: avisar en vez de inflarla.
        val withStock = lastAllProducts.count { it.stock > 0 }
        val noCost = lastAllProducts.count { it.stock > 0 && it.precioCosto <= 0 }
        binding.tvInvHeroLegend.text = when {
            withStock > 0 && noCost == withStock -> {
                binding.tvInvHeroInvested.text = "—"
                binding.tvInvHeroProfit.text = "—"
                tr(com.gomezmart.app.R.string.c_registra_el_costo_de_tus_productos)
            }
            noCost > 0 -> tr(com.gomezmart.app.R.string.c_falta_el_costo_en_producto_la, noCost, if (noCost == 1) "" else "s")
            else -> tr(com.gomezmart.app.R.string.c_verde_stock_sano_ambar_poco_rojo)
        }
        fun weight(v: View, w: Float) {
            (v.layoutParams as LinearLayout.LayoutParams).weight = w
        }
        weight(binding.viewHeroBarOk, s.healthyFraction)
        weight(binding.viewHeroBarLow, s.lowFraction)
        weight(binding.viewHeroBarOut, s.outFraction)
        binding.layoutInvHeroBar.weightSum = if (s.productCount == 0) 1f else 1f
        binding.layoutInvHeroBar.requestLayout()
        binding.layoutInvHeroBar.contentDescription =
            tr(com.gomezmart.app.R.string.c_con_stock_sano_con_poco_stock, s.productCount - s.count(Status.POCO) - s.count(Status.AGOTADO), s.count(Status.POCO), s.count(Status.AGOTADO))
    }

    private fun renderQuickChips(s: InventoryInsights.Summary) {
        quickChips.forEach { (q, chip) ->
            chip.text = quickLabel(q, s)
            chip.visibility = if (q == Quick.POR_VENCER && s.count(Status.POR_VENCER) == 0 && quickFilter != q) View.GONE else View.VISIBLE
        }
    }

    /** Panel "Necesitan atención": botón Ocultar visible y pastilla para volver a mostrarlo. */
    private fun renderAttention(s: InventoryInsights.Summary) {
        val ctx = context ?: return
        val holder = binding.layoutAttentionHolder
        val out = s.count(Status.AGOTADO)
        val low = s.count(Status.POCO)
        val exp = s.count(Status.POR_VENCER)
        val key = "$out|$low|$exp|${s.urgentRestockCost}"
        if (key == lastAttentionKey) return
        lastAttentionKey = key
        holder.removeAllViews()
        if (out + low + exp == 0) {
            holder.visibility = View.GONE
            return
        }
        val ui = PerformanceUi(ctx)
        val rows = mutableListOf<View>()
        if (out + low > 0) {
            val parts = buildList {
                if (out > 0) add(if (out == 1) "1 agotado" else "$out agotados")
                if (low > 0) add(if (low == 1) tr(com.gomezmart.app.R.string.c_1_por_agotarse) else tr(com.gomezmart.app.R.string.c_por_agotarse, low))
            }.joinToString(" y ")
            val cost = if (s.urgentRestockCost > 0) ". Reponerlos cuesta ${CurrencyManager.format(s.urgentRestockCost, ctx)}" else ""
            rows += ui.insightRow("${parts.replaceFirstChar { it.uppercase() }}$cost.", tr(com.gomezmart.app.R.string.c_ver_lista_para_reponer)) { openRestock() }
        }
        if (exp > 0) {
            rows += ui.insightRow(
                if (exp == 1) tr(com.gomezmart.app.R.string.c_1_producto_vence_en_7_dias) else tr(com.gomezmart.app.R.string.c_productos_vencen_en_7_dias_o, exp),
                tr(com.gomezmart.app.R.string.c_ver_cuales)
            ) { selectQuick(Quick.POR_VENCER) }
        }
        holder.addView(ui.dismissiblePanel("inventory_attention_hidden", tr(com.gomezmart.app.R.string.c_necesitan_atencion), rows))
        holder.visibility = View.VISIBLE
    }

    private fun updateDrawerHeader(totalSale: Double, investment: Double) {
        val ctx = context ?: return
        runCatching {
            binding.includedDrawerHeader.tvDrawerValorTotal.text = CurrencyManager.format(totalSale, ctx)
            binding.includedDrawerHeader.tvDrawerInversionTotal.text = CurrencyManager.format(investment, ctx)
        }
    }

    // ------------------------------------------------------------------ Ficha, escáner, PRO

    private fun openQuickSheet(p: ProductEntity) {
        val act = activity ?: return
        InventoryQuickSheet.show(act, viewLifecycleOwner, p, lastInsights[p.id]) {
            if (_binding != null) loadProducts()
        }
    }

    private fun openRestock() {
        val act = activity ?: return
        InventoryProSheets.showRestock(act, viewLifecycleOwner) { if (_binding != null) loadProducts() }
    }

    private fun openCount() {
        val act = activity ?: return
        InventoryProSheets.showCount(act, viewLifecycleOwner) { if (_binding != null) loadProducts() }
    }

    /** Escanea un código: si el producto existe abre su ficha; si no, ofrece agregarlo. */
    private fun checkProductByCode() {
        val ctx = context ?: return
        val dbInstance = database ?: return
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
            .enableAutoZoom()
            .build()

        com.gomezmart.app.util.CodeScannerHelper.startScan(ctx, options)
            .addOnSuccessListener { barcode ->
                val code = barcode.rawValue?.trim().orEmpty()
                if (code.isEmpty() || _binding == null) return@addOnSuccessListener
                viewLifecycleOwner.lifecycleScope.launch {
                    val product = withContext(Dispatchers.IO) {
                        dbInstance.productDao().allProducts.find { p ->
                            !p.isDeleted && (p.codigo == code || p.codigo.split(",").any { it.trim() == code })
                        }
                    }
                    val alertCtx = context ?: return@launch
                    if (product != null) {
                        openQuickSheet(product)
                    } else {
                        AlertDialog.Builder(alertCtx)
                            .setTitle(tr(com.gomezmart.app.R.string.c_no_registrado))
                            .setMessage(tr(com.gomezmart.app.R.string.c_el_codigo_no_esta_en_tu, code))
                            .setPositiveButton(tr(com.gomezmart.app.R.string.c_anadir_producto)) { _, _ ->
                                startActivity(Intent(alertCtx, AddProductActivity::class.java).putExtra("EXTRA_SCANNED_CODE", code))
                            }
                            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cerrar), null)
                            .show()
                    }
                }
            }
    }

    private fun showMultiDeleteConfirmation() {
        val selected = adapter.getSelectedItems()
        if (selected.isEmpty()) return
        val ctx = context ?: return
        val dbInstance = database ?: return

        AlertDialog.Builder(ctx)
            .setTitle(tr(com.gomezmart.app.R.string.c_eliminar_2))
            .setMessage(tr(com.gomezmart.app.R.string.c_borrar_productos, selected.size))
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_eliminar_2)) { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val sm = SyncManager(ctx)
                    selected.forEach { original ->
                        val p = original.copy(isDeleted = true, isSynced = false)
                        dbInstance.productDao().update(p)
                        sm.deleteProductFromCloud(p.id)
                    }
                    sm.scheduleOfflineSync()
                    withContext(Dispatchers.Main) {
                        toggleMultiSelectMode(false)
                        loadProducts()
                    }
                }
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null).show()
    }

    private fun showCategorySelector() {
        val dbInstance = database ?: return
        val ctx = context ?: return
        lifecycleScope.launch {
            val categories = withContext(Dispatchers.IO) {
                val list = dbInstance.productDao().uniqueCategories.filter { it.isNotBlank() }.toMutableList()
                list.remove("Todos")
                list.add(0, "Todos")
                list.toTypedArray()
            }
            AlertDialog.Builder(ctx)
                .setTitle(tr(com.gomezmart.app.R.string.c_categoria))
                .setItems(categories) { _, which ->
                    currentCategory = categories[which]
                    binding.btnFilterCategory.text = if (currentCategory == "Todos") "Categoría: todas" else "Categoría: $currentCategory"
                    renderFilterCount()
                    loadProducts()
                }.show()
        }
    }

    private fun showHelpDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle("Inventario")
            .setMessage(
                tr(com.gomezmart.app.R.string.c_la_tarjeta_de_arriba_muestra_cuanto) +
                    tr(com.gomezmart.app.R.string.c_los_colores_de_cada_producto_rojo) +
                    tr(com.gomezmart.app.R.string.c_toca_un_producto_para_ver_su) +
                    tr(com.gomezmart.app.R.string.c_usa_y_en_la_lista_para) +
                    tr(com.gomezmart.app.R.string.c_en_filtros_eliges_la_categoria_el) +
                    tr(com.gomezmart.app.R.string.c_con_pro_lista_para_reponer_con)
            )
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_entendido), null).show()
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(binding.etSearchInventario.windowToken, 0)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        networkCallback?.let { cb ->
            runCatching {
                (requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(cb)
            }
        }
        networkCallback = null
        lastAttentionKey = null
        _binding = null
    }
}
