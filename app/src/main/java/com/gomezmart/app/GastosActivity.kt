package com.gomezmart.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.data.BarData
import com.github.mikephil.charting.data.BarDataSet
import com.github.mikephil.charting.data.BarEntry
import com.github.mikephil.charting.data.PieData
import com.github.mikephil.charting.data.PieDataSet
import com.github.mikephil.charting.data.PieEntry
import com.github.mikephil.charting.formatter.IndexAxisValueFormatter
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.snackbar.Snackbar
import com.google.firebase.firestore.ListenerRegistration
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.ExpenseCategoryEntity
import com.gomezmart.app.databinding.ActivityGastosBinding
import com.gomezmart.app.expenses.BudgetHealth
import com.gomezmart.app.expenses.CategoryEditorBottomSheet
import com.gomezmart.app.expenses.CategorySummary
import com.gomezmart.app.expenses.ExpenseAnalyticsEngine
import com.gomezmart.app.expenses.ExpenseAnalyticsSnapshot
import com.gomezmart.app.expenses.ExpenseCategoryCatalog
import com.gomezmart.app.expenses.ExpenseExportHelper
import com.gomezmart.app.expenses.ExpensePeriodFilter
import com.gomezmart.app.expenses.ExpenseScopeFilter
import com.gomezmart.app.expenses.ExpenseSortOrder
import com.gomezmart.app.expenses.ExpenseSystemContext
import com.gomezmart.app.expenses.ExpenseSystemFilter
import com.gomezmart.app.expenses.QuickExpenseBottomSheet
import com.gomezmart.app.expenses.UnifiedExpenseItem
import com.gomezmart.app.expenses.UnifiedExpenseRepository
import com.gomezmart.app.network.NetworkConnectivityMonitor
import com.gomezmart.app.util.CurrencyManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

class GastosActivity : BaseActivity() {

    companion object {
        const val EXTRA_SYSTEM_MODE = "EXTRA_SYSTEM_MODE"
        const val EXTRA_OPEN_QUICK_ADD = "EXTRA_OPEN_QUICK_ADD"

        fun createIntent(
            context: Context,
            system: ExpenseSystemContext? = null,
            openQuickAdd: Boolean = false
        ): Intent {
            return Intent(context, GastosActivity::class.java).apply {
                if (system != null) putExtra(EXTRA_SYSTEM_MODE, system.code)
                putExtra(EXTRA_OPEN_QUICK_ADD, openQuickAdd)
            }
        }
    }

    private lateinit var binding: ActivityGastosBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private val repository by lazy { UnifiedExpenseRepository(this) }

    // Estado del Centro de Gastos
    private var defaultSystemContext: ExpenseSystemContext = ExpenseSystemContext.PRODUCTS
    private var currentSystemFilter: ExpenseSystemFilter = ExpenseSystemFilter.PRODUCTS
    private var currentScopeFilter: ExpenseScopeFilter = ExpenseScopeFilter.ALL
    private var currentPeriodFilter: ExpensePeriodFilter = ExpensePeriodFilter.MONTH
    private var currentSortOrder: ExpenseSortOrder = ExpenseSortOrder.DATE_DESC
    private var anchorTimeMs: Long = System.currentTimeMillis()
    private var searchQuery: String = ""
    private var selectedCategoryFilter: String? = null

    private var allUnifiedItems: List<UnifiedExpenseItem> = emptyList()
    private var latestSnapshot: ExpenseAnalyticsSnapshot? = null

    private lateinit var timelineAdapter: ExpenseTimelineAdapter
    private lateinit var rankingAdapter: CategoryRankAdapter
    private lateinit var budgetsAdapter: CategoryBudgetAdapter

    // Sincronización
    private var lastUnsyncedCount: Int = 0
    private var currentIsSyncing: Boolean = false
    private var syncStatusText: String = "Sincronizado"
    private var syncEventsJob: kotlinx.coroutines.Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityGastosBinding.inflate(layoutInflater)
        setContentView(binding.root)

        resolveInitialSystemMode()

        applyWindowInsets(binding.appBarGastos, applyTop = true, applyBottom = false)
        applyWindowInsetsMargins(binding.fabAddGasto, applyTop = false, applyBottom = true)

        setupToolbarAndFilters()
        setupLists()
        setupCharts()
        setupTabs()
        setupSyncIndicator()
        setupFragmentResultListeners()

        refreshAllData()
        startRealtimeListeners()

        if (intent.getBooleanExtra(EXTRA_OPEN_QUICK_ADD, false)) {
            binding.root.post { openQuickExpenseSheet(editItem = null) }
        }
    }

    private fun resolveInitialSystemMode() {
        val rawExtra = intent.getStringExtra(EXTRA_SYSTEM_MODE)
        val savedBiz = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            .getString("business_type", "PRODUCTS")

        if (rawExtra.equals("ALL", ignoreCase = true)) {
            defaultSystemContext = ExpenseSystemContext.fromCode(savedBiz)
            currentSystemFilter = ExpenseSystemFilter.ALL
        } else {
            val resolved = ExpenseSystemContext.fromCode(rawExtra ?: savedBiz)
            defaultSystemContext = resolved
            currentSystemFilter = ExpenseSystemFilter.fromSystem(resolved)
        }
    }

    private fun setupToolbarAndFilters() {
        binding.btnBackGastos.setOnClickListener { finish() }

        binding.btnSearchGastos.setOnClickListener {
            val showing = binding.etSearchGastos.visibility == View.VISIBLE
            binding.etSearchGastos.visibility = if (showing) View.GONE else View.VISIBLE
            if (showing) {
                binding.etSearchGastos.setText("")
                searchQuery = ""
                recomputeAndRender()
            } else {
                binding.etSearchGastos.requestFocus()
            }
        }

        binding.etSearchGastos.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString().orEmpty()
                recomputeAndRender()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnExportGastos.setOnClickListener {
            val snap = latestSnapshot ?: return@setOnClickListener
            val items = snap.dailyGroups.flatMap { it.items }
            if (items.isEmpty()) {
                Toast.makeText(this, tr(R.string.c_no_hay_gastos_en_este_filtro), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val periodLabel = ExpenseAnalyticsEngine.formatPeriodLabel(currentPeriodFilter, anchorTimeMs)
            val ok = ExpenseExportHelper.exportAndShareCsv(this, items, periodLabel, currentSystemFilter.label)
            if (!ok) {
                Toast.makeText(this, tr(R.string.c_no_se_pudo_generar_el_reporte), Toast.LENGTH_SHORT).show()
            }
        }

        // Selector de Sistema (Separado vs Mezclado)
        val initialChipId = when (currentSystemFilter) {
            ExpenseSystemFilter.ALL -> R.id.chipSysAll
            ExpenseSystemFilter.PRODUCTS -> R.id.chipSysProducts
            ExpenseSystemFilter.LOANS -> R.id.chipSysLoans
            ExpenseSystemFilter.HOTEL -> R.id.chipSysHotel
        }
        binding.chipGroupSystemFilter.check(initialChipId)
        binding.chipGroupSystemFilter.setOnCheckedStateChangeListener { _, checkedIds ->
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            currentSystemFilter = when (id) {
                R.id.chipSysAll -> ExpenseSystemFilter.ALL
                R.id.chipSysLoans -> ExpenseSystemFilter.LOANS
                R.id.chipSysHotel -> ExpenseSystemFilter.HOTEL
                else -> ExpenseSystemFilter.PRODUCTS
            }
            updateHeaderSubtitle()
            recomputeAndRender()
        }

        // Navegador de periodo
        binding.btnPrevPeriod.setOnClickListener {
            anchorTimeMs = ExpenseAnalyticsEngine.shiftAnchor(currentPeriodFilter, anchorTimeMs, -1)
            recomputeAndRender()
        }
        binding.btnNextPeriod.setOnClickListener {
            anchorTimeMs = ExpenseAnalyticsEngine.shiftAnchor(currentPeriodFilter, anchorTimeMs, +1)
            recomputeAndRender()
        }

        binding.chipPeriodSelector.setOnClickListener {
            val filters = ExpensePeriodFilter.values()
            val labels = filters.map { it.label }.toTypedArray()
            val idx = filters.indexOf(currentPeriodFilter)
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_periodo_de_consulta))
                .setSingleChoiceItems(labels, idx) { dlg, which ->
                    currentPeriodFilter = filters[which]
                    anchorTimeMs = System.currentTimeMillis()
                    binding.chipPeriodSelector.text = "${currentPeriodFilter.label} ▾"
                    recomputeAndRender()
                    dlg.dismiss()
                }
                .show()
        }

        binding.chipScopeSelector.setOnClickListener {
            val scopes = ExpenseScopeFilter.values()
            val labels = scopes.map { it.label }.toTypedArray()
            val idx = scopes.indexOf(currentScopeFilter)
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_tipo_de_gasto))
                .setSingleChoiceItems(labels, idx) { dlg, which ->
                    currentScopeFilter = scopes[which]
                    binding.chipScopeSelector.text = "${currentScopeFilter.label} ▾"
                    recomputeAndRender()
                    dlg.dismiss()
                }
                .show()
        }

        binding.btnToggleSort.setOnClickListener {
            currentSortOrder = if (currentSortOrder == ExpenseSortOrder.DATE_DESC) {
                ExpenseSortOrder.AMOUNT_DESC
            } else {
                ExpenseSortOrder.DATE_DESC
            }
            binding.btnToggleSort.text = tr(R.string.c_orden_2, currentSortOrder.label)
            recomputeAndRender()
        }

        binding.chipClearCategoryFilter.setOnCloseIconClickListener {
            clearCategoryFilter()
        }
        binding.chipClearCategoryFilter.setOnClickListener {
            clearCategoryFilter()
        }

        binding.layoutHeroBudgetBar.setOnClickListener { showEditGlobalBudgetDialog() }
        binding.cardGlobalBudgetConfig.setOnClickListener { showEditGlobalBudgetDialog() }
        binding.btnEditGlobalBudget.setOnClickListener { showEditGlobalBudgetDialog() }
        binding.btnNewCategoryFromBudgets.setOnClickListener { openNewCategoryFromBudgets() }

        binding.fabAddGasto.setOnClickListener {
            openQuickExpenseSheet(editItem = null)
        }

        updateHeaderSubtitle()
    }

    private fun updateHeaderSubtitle() {
        binding.tvGastosTitle.text = when (currentSystemFilter) {
            ExpenseSystemFilter.ALL -> "Todos mis Gastos"
            ExpenseSystemFilter.PRODUCTS -> "Gastos · Tienda"
            ExpenseSystemFilter.LOANS -> "Gastos · Préstamos"
            ExpenseSystemFilter.HOTEL -> "Gastos · Hotel"
        }
        binding.tvGastosSubtitle.text = when (currentSystemFilter) {
            ExpenseSystemFilter.ALL -> tr(R.string.c_vista_consolidada_tienda_prestamos_hotel)
            else -> tr(R.string.c_toca_un_movimiento_para_editar_o)
        }
    }

    private fun setupLists() {
        timelineAdapter = ExpenseTimelineAdapter(
            onItemClick = { item -> openQuickExpenseSheet(editItem = item) },
            onItemLongClick = { item -> confirmDeleteWithUndo(item) },
            onMarkPaidClick = { item -> markPendingItemAsPaid(item) }
        )
        binding.rvGastos.layoutManager = LinearLayoutManager(this)
        binding.rvGastos.adapter = timelineAdapter

        // Swipe para eliminar con Deshacer instantáneo
        val swipeHandler = object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder) = false
            override fun getSwipeDirs(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                return if (timelineAdapter.getExpenseAt(vh.adapterPosition) != null) {
                    super.getSwipeDirs(rv, vh)
                } else 0
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val item = timelineAdapter.getExpenseAt(vh.adapterPosition) ?: return
                deleteExpenseWithUndoSnackbar(item)
            }
        }
        ItemTouchHelper(swipeHandler).attachToRecyclerView(binding.rvGastos)

        rankingAdapter = CategoryRankAdapter { summary ->
            selectedCategoryFilter = summary.category
            binding.layoutActiveCategoryFilter.visibility = View.VISIBLE
            binding.chipClearCategoryFilter.text = tr(R.string.c_categoria_2, summary.category)
            binding.toggleHubTabs.check(R.id.btnTabMovements)
            recomputeAndRender()
        }
        binding.rvCategoryRanking.layoutManager = LinearLayoutManager(this)
        binding.rvCategoryRanking.adapter = rankingAdapter

        budgetsAdapter = CategoryBudgetAdapter { cat ->
            val targetSys = when (currentSystemFilter) {
                ExpenseSystemFilter.LOANS -> ExpenseSystemContext.LOANS
                ExpenseSystemFilter.HOTEL -> ExpenseSystemContext.HOTEL
                else -> ExpenseSystemContext.PRODUCTS
            }
            val editor = CategoryEditorBottomSheet.newInstance(targetSys, cat.isPersonal, cat)
            editor.onCategorySaved = { refreshAllData() }
            editor.onCategoryDeleted = { refreshAllData() }
            editor.show(supportFragmentManager, "BudgetCatEditor")
        }
        binding.rvCategoryBudgets.layoutManager = LinearLayoutManager(this)
        binding.rvCategoryBudgets.adapter = budgetsAdapter
    }

    private fun setupCharts() {
        binding.pieChartExpenses.apply {
            description.isEnabled = false
            legend.isEnabled = false
            isDrawHoleEnabled = true
            holeRadius = 60f
            transparentCircleRadius = 65f
            setHoleColor(Color.TRANSPARENT)
            setDrawEntryLabels(false)
            setCenterTextSize(14f)
            setCenterTextColor(ContextCompat.getColor(this@GastosActivity, R.color.slate_700))
            setNoDataText(tr(R.string.c_registra_gastos_para_ver_tu_distribucion))
        }

        binding.barChartTrend.apply {
            description.isEnabled = false
            legend.isEnabled = false
            axisRight.isEnabled = false
            axisLeft.setDrawGridLines(true)
            axisLeft.axisMinimum = 0f
            axisLeft.textColor = ContextCompat.getColor(this@GastosActivity, R.color.slate_500)
            xAxis.position = XAxis.XAxisPosition.BOTTOM
            xAxis.setDrawGridLines(false)
            xAxis.granularity = 1f
            xAxis.textColor = ContextCompat.getColor(this@GastosActivity, R.color.slate_600)
            setScaleEnabled(false)
            setPinchZoom(false)
            setNoDataText(tr(R.string.c_sin_historial_suficiente_aun))
        }
    }

    private fun setupTabs() {
        binding.toggleHubTabs.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            binding.sectionMovements.visibility = if (checkedId == R.id.btnTabMovements) View.VISIBLE else View.GONE
            binding.sectionAnalytics.visibility = if (checkedId == R.id.btnTabAnalytics) View.VISIBLE else View.GONE
            binding.sectionBudgets.visibility = if (checkedId == R.id.btnTabBudgets) View.VISIBLE else View.GONE
            if (checkedId == R.id.btnTabAnalytics) {
                latestSnapshot?.let { renderCharts(it) }
            }
        }
    }

    private fun setupFragmentResultListeners() {
        supportFragmentManager.setFragmentResultListener(QuickExpenseBottomSheet.REQUEST_KEY, this) { _, _ ->
            refreshAllData()
        }
    }

    private fun setupSyncIndicator() {
        if (isGuestUser()) {
            binding.btnSyncIndicator.visibility = View.GONE
            return
        }
        database.expenseDao().getUnsyncedCount().observe(this) { count ->
            lastUnsyncedCount = count ?: 0
            updateSyncIconState()
        }
        androidx.work.WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData("offline_sync")
            .observe(this) { infoList ->
                val isSyncing = infoList != null && infoList.any {
                    it.state == androidx.work.WorkInfo.State.RUNNING || it.state == androidx.work.WorkInfo.State.ENQUEUED
                }
                updateSyncIconState(isSyncing)
            }

        binding.btnSyncIndicator.setOnClickListener {
            val online = NetworkConnectivityMonitor.isCurrentlyOnlineValidated(this)
            val netLabel = if (online) "📡 Conectado" else "📵 Sin Internet"
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_sincronizacion_en_la_nube))
                .setMessage(tr(R.string.c_estado_red_deseas_sincronizar_ahora, syncStatusText, netLabel))
                .setPositiveButton(tr(R.string.c_sincronizar)) { _, _ ->
                    SyncManager(this).scheduleOfflineSync()
                    Toast.makeText(this, tr(R.string.c_sincronizacion_iniciada), Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(tr(R.string.c_cerrar), null)
                .show()
        }
    }

    private fun updateSyncIconState(isSyncing: Boolean = currentIsSyncing) {
        if (isGuestUser()) return
        currentIsSyncing = isSyncing
        val online = NetworkConnectivityMonitor.isCurrentlyOnlineValidated(this)
        val (status, colorRes, iconRes) = when {
            isSyncing && online -> Triple("Sincronizando...", R.color.sky_600, android.R.drawable.stat_notify_sync)
            !online -> Triple(
                if (lastUnsyncedCount > 0) "Sin internet ($lastUnsyncedCount pendientes)" else "Modo offline",
                R.color.red_600,
                android.R.drawable.ic_menu_upload
            )
            lastUnsyncedCount > 0 -> Triple(tr(R.string.c_cambios_por_subir, lastUnsyncedCount), R.color.amber_600, android.R.drawable.stat_notify_sync)
            else -> Triple("Todo sincronizado", R.color.emerald_600, android.R.drawable.stat_sys_download_done)
        }
        syncStatusText = status
        binding.btnSyncIndicator.setImageResource(iconRes)
        binding.btnSyncIndicator.setColorFilter(ContextCompat.getColor(this, colorRes))
    }

    private fun startRealtimeListeners() {
        lifecycleScope.launch {
            database.loanDao().getAllExpenses().collectLatest {
                refreshAllData()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        syncEventsJob?.cancel()
        syncEventsJob = lifecycleScope.launch {
            com.gomezmart.app.sync.BusinessRealtimeSyncEngine.events.collect { ev ->
                if (ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.EXPENSES ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.LOANS ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.UPLOAD_COMPLETED
                ) {
                    refreshAllData()
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        syncEventsJob?.cancel()
        syncEventsJob = null
    }

    private fun refreshAllData() {
        lifecycleScope.launch {
            allUnifiedItems = repository.getAllUnifiedExpenses()
            recomputeAndRender()
        }
    }

    private fun recomputeAndRender() {
        lifecycleScope.launch {
            val categoryBudgets = repository.getCategoryBudgetsMap()
            val globalBudget = repository.getGlobalMonthlyBudget(currentSystemFilter)
            val snapshot = withContext(Dispatchers.Default) {
                ExpenseAnalyticsEngine.computeSnapshot(
                    allItems = allUnifiedItems,
                    systemFilter = currentSystemFilter,
                    scopeFilter = currentScopeFilter,
                    periodFilter = currentPeriodFilter,
                    anchorTimeMs = anchorTimeMs,
                    searchQuery = searchQuery,
                    selectedCategoryFilter = selectedCategoryFilter,
                    sortOrder = currentSortOrder,
                    globalMonthlyBudget = globalBudget,
                    categoryBudgets = categoryBudgets
                )
            }
            latestSnapshot = snapshot
            renderHero(snapshot)
            renderMovements(snapshot)
            if (binding.sectionAnalytics.visibility == View.VISIBLE) {
                renderCharts(snapshot)
            }
            renderBudgetsTab(snapshot)
        }
    }

    private fun renderHero(snapshot: ExpenseAnalyticsSnapshot) {
        val periodLabel = ExpenseAnalyticsEngine.formatPeriodLabel(currentPeriodFilter, anchorTimeMs)
        binding.tvPeriodLabel.text = periodLabel
        val canNavigatePeriod = currentPeriodFilter != ExpensePeriodFilter.ALL
        binding.btnPrevPeriod.visibility = if (canNavigatePeriod) View.VISIBLE else View.INVISIBLE
        binding.btnNextPeriod.visibility = if (canNavigatePeriod) View.VISIBLE else View.INVISIBLE

        binding.tvHeroPeriodCaption.text = tr(R.string.c_gastado, periodLabel.uppercase(Locale.getDefault()))
        binding.tvTotalGastosMes.text = CurrencyManager.format(snapshot.totalSpent, this)
        binding.tvTotalNegocioPill.text = tr(R.string.c_negocio, CurrencyManager.format(snapshot.businessSpent, this))
        binding.tvTotalPersonal.text = tr(R.string.c_personal_2, CurrencyManager.format(snapshot.personalSpent, this))

        if (snapshot.pendingCount > 0) {
            binding.tvPendingSummary.visibility = View.VISIBLE
            binding.tvPendingSummary.text =
                tr(R.string.c_programado_s, snapshot.pendingCount, CurrencyManager.format(snapshot.pendingAmount, this))
        } else {
            binding.tvPendingSummary.visibility = View.GONE
        }

        val delta = snapshot.deltaPercent
        if (delta != null) {
            binding.tvDeltaBadge.visibility = View.VISIBLE
            val absVal = kotlin.math.abs(delta).toInt()
            if (delta <= 0f) {
                binding.tvDeltaBadge.text = tr(R.string.c_vs_anterior, absVal)
                binding.tvDeltaBadge.setTextColor(ContextCompat.getColor(this, R.color.emerald_600))
            } else {
                binding.tvDeltaBadge.text = tr(R.string.c_vs_anterior_2, absVal)
                binding.tvDeltaBadge.setTextColor(ContextCompat.getColor(this, R.color.red_500))
            }
        } else {
            binding.tvDeltaBadge.visibility = View.GONE
        }

        val bStatus = snapshot.globalBudgetStatus
        if (bStatus.limit > 0.0) {
            val pctInt = bStatus.percentUsed.toInt().coerceIn(0, 100)
            binding.progressHeroBudget.progress = pctInt
            val indicatorColor = when (bStatus.health) {
                BudgetHealth.CRITICAL -> ContextCompat.getColor(this, R.color.red_500)
                BudgetHealth.WARNING -> ContextCompat.getColor(this, R.color.amber_600)
                else -> ContextCompat.getColor(this, R.color.emerald_500)
            }
            binding.progressHeroBudget.setIndicatorColor(indicatorColor)
            binding.tvHeroBudgetPercent.setTextColor(indicatorColor)
            binding.tvHeroBudgetPercent.text = "${bStatus.percentUsed.toInt()}%"
            val remText = if (bStatus.remaining >= 0.0) {
                "Quedan ${CurrencyManager.format(bStatus.remaining, this)}"
            } else {
                tr(R.string.c_excedido_por, CurrencyManager.format(-bStatus.remaining, this))
            }
            binding.tvHeroBudgetText.text =
                tr(R.string.c_presupuesto_2, CurrencyManager.format(bStatus.limit, this), remText)
        } else {
            binding.progressHeroBudget.progress = 0
            binding.tvHeroBudgetPercent.text = tr(R.string.c_definir)
            binding.tvHeroBudgetPercent.setTextColor(ContextCompat.getColor(this, R.color.purple_200))
            binding.tvHeroBudgetText.text = tr(R.string.c_toca_aqui_para_establecer_un_presupuesto)
        }
    }

    private fun renderMovements(snapshot: ExpenseAnalyticsSnapshot) {
        val rows = mutableListOf<TimelineRow>()
        val showSystemBadges = currentSystemFilter == ExpenseSystemFilter.ALL
        var totalItems = 0
        for (group in snapshot.dailyGroups) {
            rows.add(TimelineRow.Header(group.headerLabel, group.totalAmount))
            group.items.forEach { item ->
                rows.add(TimelineRow.Item(item, showSystemBadges))
                totalItems++
            }
        }
        binding.tvMovementsCount.text = tr(R.string.c_movimiento_s, totalItems)
        timelineAdapter.submitList(rows)
        binding.layoutEmptyGastos.visibility = if (totalItems == 0) View.VISIBLE else View.GONE
        binding.rvGastos.visibility = if (totalItems == 0) View.GONE else View.VISIBLE
    }

    private fun renderCharts(snapshot: ExpenseAnalyticsSnapshot) {
        // 1) PieChart (Dona)
        val summaries = snapshot.categorySummaries
        rankingAdapter.submitList(summaries)

        if (summaries.isEmpty()) {
            binding.pieChartExpenses.clear()
            binding.pieChartExpenses.invalidate()
        } else {
            val entries = summaries.map { PieEntry(it.totalAmount.toFloat(), it.category) }
            val colors = summaries.map {
                runCatching { Color.parseColor(it.colorHex) }.getOrDefault(Color.parseColor("#7C3AED"))
            }
            val dataSet = PieDataSet(entries, "").apply {
                this.colors = colors
                sliceSpace = 2.5f
                setDrawValues(false)
            }
            binding.pieChartExpenses.data = PieData(dataSet)
            binding.pieChartExpenses.centerText =
                "Total\n${CurrencyManager.format(snapshot.totalSpent, this)}"
            binding.pieChartExpenses.animateY(450)
            binding.pieChartExpenses.invalidate()
        }

        // 2) BarChart (Tendencia)
        val buckets = snapshot.trendBuckets
        val isDaily = currentPeriodFilter == ExpensePeriodFilter.DAY || currentPeriodFilter == ExpensePeriodFilter.WEEK
        binding.tvTrendChartTitle.text = if (isDaily) {
            tr(R.string.c_tendencia_de_gastos_ultimos_7_dias)
        } else {
            tr(R.string.c_tendencia_de_gastos_ultimos_6_meses)
        }

        val barEntries = buckets.mapIndexed { i, b -> BarEntry(i.toFloat(), b.totalAmount.toFloat()) }
        val barSet = BarDataSet(barEntries, "").apply {
            color = ContextCompat.getColor(this@GastosActivity, R.color.purple_600)
            setDrawValues(false)
        }
        binding.barChartTrend.apply {
            data = BarData(barSet).apply { barWidth = 0.55f }
            xAxis.valueFormatter = IndexAxisValueFormatter(buckets.map { it.label })
            xAxis.labelCount = buckets.size
            animateY(400)
            invalidate()
        }
    }

    private fun renderBudgetsTab(snapshot: ExpenseAnalyticsSnapshot) {
        val global = snapshot.globalBudgetStatus
        binding.tvGlobalBudgetDetail.text = if (global.limit > 0.0) {
            tr(R.string.c_meta_gastado_este_mes, CurrencyManager.format(global.limit, this), CurrencyManager.format(global.spent, this), global.percentUsed.toInt())
        } else {
            tr(R.string.c_sin_meta_mensual_configurada_toca_ajusta)
        }

        lifecycleScope.launch {
            val targetSystem = when (currentSystemFilter) {
                ExpenseSystemFilter.LOANS -> ExpenseSystemContext.LOANS
                ExpenseSystemFilter.HOTEL -> ExpenseSystemContext.HOTEL
                else -> ExpenseSystemContext.PRODUCTS
            }
            val businessCats = repository.getCategoriesFor(targetSystem, isPersonal = false)
            val personalCats = repository.getCategoriesFor(targetSystem, isPersonal = true)
            val allCats = (businessCats + personalCats).distinctBy { it.name.lowercase(Locale.ROOT) to it.isPersonal }

            // Gasto mensual real por categoría para el mes en curso
            val (mStart, mEnd) = ExpenseAnalyticsEngine.resolvePeriodBounds(ExpensePeriodFilter.MONTH, System.currentTimeMillis())
            val monthSpentByCat = allUnifiedItems
                .filter { item ->
                    val matchSys = when (currentSystemFilter) {
                        ExpenseSystemFilter.ALL -> true
                        ExpenseSystemFilter.PRODUCTS -> item.system == ExpenseSystemContext.PRODUCTS
                        ExpenseSystemFilter.LOANS -> item.system == ExpenseSystemContext.LOANS
                        ExpenseSystemFilter.HOTEL -> item.system == ExpenseSystemContext.HOTEL
                    }
                    matchSys && item.isPaid && item.timestamp in mStart..mEnd
                }
                .groupBy { it.category.lowercase(Locale.ROOT) }
                .mapValues { (_, list) -> list.sumOf { it.amount } }

            val rows = allCats.map { cat ->
                val spent = monthSpentByCat[cat.name.lowercase(Locale.ROOT)] ?: 0.0
                BudgetCategoryRow(cat, spent)
            }.sortedWith(compareByDescending<BudgetCategoryRow> { it.category.monthlyBudget > 0.0 }.thenByDescending { it.spentThisMonth })

            budgetsAdapter.submitList(rows)
        }
    }

    private fun openQuickExpenseSheet(editItem: UnifiedExpenseItem?) {
        val targetSys = editItem?.system ?: when (currentSystemFilter) {
            ExpenseSystemFilter.PRODUCTS -> ExpenseSystemContext.PRODUCTS
            ExpenseSystemFilter.LOANS -> ExpenseSystemContext.LOANS
            ExpenseSystemFilter.HOTEL -> ExpenseSystemContext.HOTEL
            ExpenseSystemFilter.ALL -> defaultSystemContext
        }
        val initialPersonal = editItem?.isPersonal ?: (currentScopeFilter == ExpenseScopeFilter.PERSONAL)
        val sheet = QuickExpenseBottomSheet.newInstance(
            system = targetSys,
            editExpenseId = editItem?.id,
            initialPersonal = initialPersonal
        )
        sheet.onExpenseSaved = { refreshAllData() }
        sheet.show(supportFragmentManager, QuickExpenseBottomSheet.TAG)
    }

    private fun openNewCategoryFromBudgets() {
        val targetSys = when (currentSystemFilter) {
            ExpenseSystemFilter.LOANS -> ExpenseSystemContext.LOANS
            ExpenseSystemFilter.HOTEL -> ExpenseSystemContext.HOTEL
            else -> ExpenseSystemContext.PRODUCTS
        }
        val isPers = currentScopeFilter == ExpenseScopeFilter.PERSONAL
        val editor = CategoryEditorBottomSheet.newInstance(targetSys, isPers, null)
        editor.onCategorySaved = { refreshAllData() }
        editor.show(supportFragmentManager, "NewCatFromBudgets")
    }

    private fun showEditGlobalBudgetDialog() {
        val current = repository.getGlobalMonthlyBudget(currentSystemFilter)
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = tr(R.string.c_ej_1500_0_para_desactivar)
            if (current > 0.0) setText(current.toInt().toString())
            setPadding(48, 32, 48, 32)
        }
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_presupuesto_mensual, currentSystemFilter.label))
            .setMessage(tr(R.string.c_define_cuanto_planeas_gastar_maximo_al))
            .setView(input)
            .setPositiveButton(tr(R.string.c_guardar)) { _, _ ->
                val value = input.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 0.0
                repository.setGlobalMonthlyBudget(currentSystemFilter, value)
                recomputeAndRender()
                Toast.makeText(this, tr(R.string.c_presupuesto_actualizado), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun confirmDeleteWithUndo(item: UnifiedExpenseItem) {
        val accNote = if (item.isPaid && item.accountName.isNotBlank()) {
            tr(R.string.c_se_devolvera_a, CurrencyManager.format(item.amount, this), item.accountName)
        } else ""
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar_gasto))
            .setMessage("${item.concept} (${CurrencyManager.format(item.amount, this)})$accNote")
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ -> deleteExpenseWithUndoSnackbar(item) }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun deleteExpenseWithUndoSnackbar(item: UnifiedExpenseItem) {
        lifecycleScope.launch {
            repository.softDeleteExpense(item)
            refreshAllData()
            Snackbar.make(binding.coordinatorGastos, tr(R.string.c_gasto_eliminado, item.concept), Snackbar.LENGTH_LONG)
                .setAnchorView(binding.fabAddGasto)
                .setAction("Deshacer") {
                    lifecycleScope.launch {
                        repository.restoreExpense(item)
                        refreshAllData()
                    }
                }
                .show()
        }
    }

    private fun markPendingItemAsPaid(item: UnifiedExpenseItem) {
        lifecycleScope.launch {
            repository.markScheduledAsPaid(item)
            refreshAllData()
            val extra = if (item.recurrenceRule != "NONE") tr(R.string.c_y_se_programo_el_proximo_ciclo) else ""
            Toast.makeText(this@GastosActivity, tr(R.string.c_pagado, extra), Toast.LENGTH_SHORT).show()
        }
    }

    private fun clearCategoryFilter() {
        selectedCategoryFilter = null
        binding.layoutActiveCategoryFilter.visibility = View.GONE
        recomputeAndRender()
    }

    override fun onDestroy() {
        syncEventsJob?.cancel()
        syncEventsJob = null
        super.onDestroy()
    }

    // =========================================================================
    // ADAPTERS DEL CENTRO DE GASTOS
    // =========================================================================

    sealed class TimelineRow {
        data class Header(val label: String, val totalAmount: Double) : TimelineRow()
        data class Item(val expense: UnifiedExpenseItem, val showSystemBadge: Boolean) : TimelineRow()
    }

    private inner class ExpenseTimelineAdapter(
        private val onItemClick: (UnifiedExpenseItem) -> Unit,
        private val onItemLongClick: (UnifiedExpenseItem) -> Unit,
        private val onMarkPaidClick: (UnifiedExpenseItem) -> Unit
    ) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

        private val TYPE_HEADER = 0
        private val TYPE_ITEM = 1
        private var rows: List<TimelineRow> = emptyList()
        private val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        private val dateShortFmt = SimpleDateFormat("dd/MM", Locale.getDefault())

        fun submitList(newRows: List<TimelineRow>) {
            rows = newRows
            notifyDataSetChanged()
        }

        fun getExpenseAt(position: Int): UnifiedExpenseItem? {
            val row = rows.getOrNull(position)
            return (row as? TimelineRow.Item)?.expense
        }

        override fun getItemViewType(position: Int): Int = when (rows[position]) {
            is TimelineRow.Header -> TYPE_HEADER
            is TimelineRow.Item -> TYPE_ITEM
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inf = LayoutInflater.from(parent.context)
            return if (viewType == TYPE_HEADER) {
                HeaderVH(inf.inflate(R.layout.item_expense_day_header, parent, false))
            } else {
                ItemVH(inf.inflate(R.layout.item_gasto, parent, false))
            }
        }

        override fun getItemCount(): Int = rows.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val row = rows[position]) {
                is TimelineRow.Header -> (holder as HeaderVH).bind(row)
                is TimelineRow.Item -> (holder as ItemVH).bind(row)
            }
        }

        inner class HeaderVH(view: View) : RecyclerView.ViewHolder(view) {
            private val tvLabel: TextView = view.findViewById(R.id.tvDayHeaderLabel)
            private val tvTotal: TextView = view.findViewById(R.id.tvDayHeaderTotal)
            fun bind(h: TimelineRow.Header) {
                tvLabel.text = h.label
                tvTotal.text = if (h.totalAmount > 0.0) {
                    "- ${CurrencyManager.format(h.totalAmount, this@GastosActivity)}"
                } else ""
            }
        }

        inner class ItemVH(view: View) : RecyclerView.ViewHolder(view) {
            private val cardIcon: MaterialCardView = view.findViewById(R.id.cardExpenseIconBg)
            private val ivIcon: ImageView = view.findViewById(R.id.ivExpenseIcon)
            private val tvConcept: TextView = view.findViewById(R.id.tvExpenseConcept)
            private val tvSystemBadge: TextView = view.findViewById(R.id.tvExpenseSystemBadge)
            private val tvMeta: TextView = view.findViewById(R.id.tvExpenseMeta)
            private val tvAmount: TextView = view.findViewById(R.id.tvExpenseAmount)
            private val btnPay: MaterialButton = view.findViewById(R.id.btnMarkPaidRow)

            fun bind(row: TimelineRow.Item) {
                val item = row.expense
                val accent = runCatching { Color.parseColor(item.colorHex) }.getOrDefault(Color.parseColor("#7C3AED"))
                val iconRes = ExpenseCategoryCatalog.resolveIconRes(item.iconKey, item.category)

                cardIcon.setCardBackgroundColor(Color.argb(30, Color.red(accent), Color.green(accent), Color.blue(accent)))
                ivIcon.setImageResource(iconRes)
                ivIcon.setColorFilter(accent)

                tvConcept.text = item.concept
                if (row.showSystemBadge) {
                    tvSystemBadge.visibility = View.VISIBLE
                    tvSystemBadge.text = item.system.badgeLabel
                } else {
                    tvSystemBadge.visibility = View.GONE
                }

                val metaParts = mutableListOf<String>()
                metaParts.add(item.category)
                if (item.accountName.isNotBlank()) metaParts.add(item.accountName)
                if (item.isPersonal) metaParts.add("Personal")
                if (item.receiptPhotoPath.isNotBlank()) metaParts.add("📎")
                if (!item.isPaid) {
                    val due = if (item.scheduledDate > 0L) dateShortFmt.format(Date(item.scheduledDate)) else "Pendiente"
                    metaParts.add("⏰ $due")
                } else {
                    metaParts.add(timeFmt.format(Date(item.timestamp)))
                }
                tvMeta.text = metaParts.joinToString(" · ")

                tvAmount.text = "- ${CurrencyManager.format(item.amount, this@GastosActivity)}"
                tvAmount.setTextColor(
                    ContextCompat.getColor(
                        this@GastosActivity,
                        if (item.isPaid) R.color.red_600 else R.color.amber_700
                    )
                )

                btnPay.visibility = if (!item.isPaid) View.VISIBLE else View.GONE
                btnPay.setOnClickListener { onMarkPaidClick(item) }

                itemView.setOnClickListener { onItemClick(item) }
                itemView.setOnLongClickListener {
                    onItemLongClick(item)
                    true
                }
            }
        }
    }

    private inner class CategoryRankAdapter(
        private val onCategoryTap: (CategorySummary) -> Unit
    ) : RecyclerView.Adapter<CategoryRankAdapter.VH>() {

        private var items: List<CategorySummary> = emptyList()

        fun submitList(list: List<CategorySummary>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val cardBg: MaterialCardView = view.findViewById(R.id.cardRankIconBg)
            val ivIcon: ImageView = view.findViewById(R.id.ivRankIcon)
            val tvName: TextView = view.findViewById(R.id.tvRankName)
            val tvPct: TextView = view.findViewById(R.id.tvRankPercent)
            val tvAmt: TextView = view.findViewById(R.id.tvRankAmount)
            val bar: LinearProgressIndicator = view.findViewById(R.id.progressRankBar)
            val tvSub: TextView = view.findViewById(R.id.tvRankSubtitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_expense_category_rank, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val accent = runCatching { Color.parseColor(item.colorHex) }.getOrDefault(Color.parseColor("#7C3AED"))
            holder.cardBg.setCardBackgroundColor(Color.argb(30, Color.red(accent), Color.green(accent), Color.blue(accent)))
            holder.ivIcon.setImageResource(ExpenseCategoryCatalog.resolveIconRes(item.iconKey, item.category))
            holder.ivIcon.setColorFilter(accent)
            holder.tvName.text = item.category
            holder.tvPct.text = String.format(Locale.US, "%.1f%%", item.percentage)
            holder.tvAmt.text = CurrencyManager.format(item.totalAmount, this@GastosActivity)
            holder.bar.progress = item.percentage.toInt().coerceIn(1, 100)
            holder.bar.setIndicatorColor(accent)
            holder.tvSub.text = tr(R.string.c_movimiento_s_toca_para_filtrar, item.transactionCount)
            holder.itemView.setOnClickListener { onCategoryTap(item) }
        }
    }

    data class BudgetCategoryRow(
        val category: ExpenseCategoryEntity,
        val spentThisMonth: Double
    )

    private inner class CategoryBudgetAdapter(
        private val onRowTap: (ExpenseCategoryEntity) -> Unit
    ) : RecyclerView.Adapter<CategoryBudgetAdapter.VH>() {

        private var items: List<BudgetCategoryRow> = emptyList()

        fun submitList(list: List<BudgetCategoryRow>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val cardBg: MaterialCardView = view.findViewById(R.id.cardBudgetCatIconBg)
            val ivIcon: ImageView = view.findViewById(R.id.ivBudgetCatIcon)
            val tvName: TextView = view.findViewById(R.id.tvBudgetCatName)
            val tvStatus: TextView = view.findViewById(R.id.tvBudgetCatStatus)
            val tvPct: TextView = view.findViewById(R.id.tvBudgetCatPercent)
            val bar: LinearProgressIndicator = view.findViewById(R.id.progressBudgetCat)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_expense_budget_row, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val row = items[position]
            val cat = row.category
            val accent = runCatching { Color.parseColor(cat.colorHex) }.getOrDefault(Color.parseColor("#7C3AED"))
            holder.cardBg.setCardBackgroundColor(Color.argb(30, Color.red(accent), Color.green(accent), Color.blue(accent)))
            holder.ivIcon.setImageResource(ExpenseCategoryCatalog.resolveIconRes(cat.iconKey, cat.name))
            holder.ivIcon.setColorFilter(accent)

            val scopeTag = if (cat.isPersonal) " (Personal)" else ""
            holder.tvName.text = "${cat.name}$scopeTag"

            val status = ExpenseAnalyticsEngine.computeBudgetStatus(row.spentThisMonth, cat.monthlyBudget)
            if (cat.monthlyBudget > 0.0) {
                val colorRes = when (status.health) {
                    BudgetHealth.CRITICAL -> R.color.red_600
                    BudgetHealth.WARNING -> R.color.amber_600
                    else -> R.color.emerald_600
                }
                val color = ContextCompat.getColor(this@GastosActivity, colorRes)
                holder.tvPct.text = "${status.percentUsed.toInt()}%"
                holder.tvPct.setTextColor(color)
                holder.bar.progress = status.percentUsed.toInt().coerceIn(0, 100)
                holder.bar.setIndicatorColor(color)
                holder.tvStatus.text =
                    tr(R.string.c_de, CurrencyManager.format(row.spentThisMonth, this@GastosActivity), CurrencyManager.format(cat.monthlyBudget, this@GastosActivity))
            } else {
                holder.tvPct.text = tr(R.string.c_definir)
                holder.tvPct.setTextColor(ContextCompat.getColor(this@GastosActivity, R.color.purple_600))
                holder.bar.progress = 0
                holder.tvStatus.text = if (row.spentThisMonth > 0.0) {
                    tr(R.string.c_gastado_este_mes_sin_tope, CurrencyManager.format(row.spentThisMonth, this@GastosActivity))
                } else {
                    tr(R.string.c_toca_para_configurar_tope_mensual_o)
                }
            }
            holder.itemView.setOnClickListener { onRowTap(cat) }
        }
    }
}
