package com.gomezmart.app

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.ContactsContract
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.cash.CashRegisterMath
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.DebtDetailEntity
import com.gomezmart.app.data.DebtorEntity
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.databinding.ActivityDeudoresBinding
import com.gomezmart.app.databinding.BottomSheetDeudorChargeBinding
import com.gomezmart.app.databinding.BottomSheetDeudorDetailBinding
import com.gomezmart.app.databinding.BottomSheetDeudorPaymentBinding
import com.gomezmart.app.databinding.ItemCajaMovementBinding
import com.gomezmart.app.databinding.ItemDeudorBinding
import com.gomezmart.app.debts.DebtMath
import com.gomezmart.app.debts.DebtMath.Filter
import com.gomezmart.app.debts.DebtMath.PaymentCheck
import com.gomezmart.app.debts.DebtMath.Profile
import com.gomezmart.app.debts.DebtMath.Sort
import com.gomezmart.app.debts.DebtMath.Status
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.DebtorPdfGenerator
import com.gomezmart.app.util.NexiFloatingCompanionHelper
import com.gomezmart.app.util.PaymentGuard
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import com.gomezmart.app.util.tr

/**
 * Control de deudas (fiados): resumen de la cartera, antigüedad, lista con filtros y orden,
 * ficha por cliente con historial de fiados y abonos, abono rápido, recordatorios por WhatsApp
 * (uno o en cadena), exportación CSV y estado de cuenta.
 *
 * Datos: `debtors.deudaTotal` es el saldo oficial y `debts` (DebtDetailEntity) el historial
 * (monto > 0 fiado, < 0 abono). No hay migración de Room ni cambios de reglas.
 * Un cliente que paga todo ya no se borra: queda con saldo 0 en "Pagados" y conserva su historial.
 */
class DeudoresActivity : BaseActivity() {

    private lateinit var binding: ActivityDeudoresBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private lateinit var adapter: DeudoresAdapter

    private var profiles: List<Profile> = emptyList()
    private var currentFilter = Filter.ALL
    private var currentSort = Sort.AMOUNT
    private var currentQuery = ""
    private var hasLoadedOnce = false
    private var overdueGreetingShown = false
    private var isBusy = false

    // Ficha abierta (se repinta al recargar datos)
    private var detailDialog: BottomSheetDialog? = null
    private var detailSheet: BottomSheetDeudorDetailBinding? = null
    private var detailDebtorId: String? = null
    private var detailShowAll = false

    // Hoja de fiado abierta (para rellenar desde Contactos)
    private var chargeSheet: BottomSheetDeudorChargeBinding? = null

    // Recordatorios en cadena por WhatsApp
    private val reminderQueue = ArrayDeque<String>()
    private var reminderTotal = 0
    private var awaitingNextReminder = false

    private val esLocale = Locale("es", "PE")
    private val dayFmt = SimpleDateFormat("d MMM", esLocale)
    private val dayYearFmt = SimpleDateFormat("d MMM yyyy", esLocale)
    private val fullFmt = SimpleDateFormat("dd/MM/yyyy HH:mm", esLocale)
    private val dateFmt = SimpleDateFormat("dd/MM/yyyy", esLocale)

    // Sync state
    private var isNetworkAvailable = false
    private var lastUnsyncedCount = 0
    private var currentIsSyncing = false
    private var syncStatusText = "Conectado"
    private var syncEventsJob: kotlinx.coroutines.Job? = null
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null

    private val pickContactLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != android.app.Activity.RESULT_OK) return@registerForActivityResult
        val contactUri = result.data?.data ?: return@registerForActivityResult
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER
        )
        runCatching {
            contentResolver.query(contactUri, projection, null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0).orEmpty().trim()
                    val phone = cursor.getString(1).orEmpty().filter { it.isDigit() || it == '+' }
                    val sheet = chargeSheet
                    if (sheet != null) {
                        if (sheet.actChargeName.text.isNullOrBlank()) sheet.actChargeName.setText(name)
                        sheet.etChargePhone.setText(phone)
                    } else {
                        showChargeSheet(ChargeMode.NEW, prefillName = name, prefillPhone = phone)
                    }
                }
            }
        }.onFailure { Toast.makeText(this, tr(R.string.c_no_se_pudo_leer_el_contacto), Toast.LENGTH_SHORT).show() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDeudoresBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.headerDeudores, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.layoutDeudasBottomBar, applyTop = false, applyBottom = true)

        currentSort = runCatching { Sort.valueOf(prefs.getString(KEY_SORT, Sort.AMOUNT.name)!!) }.getOrDefault(Sort.AMOUNT)

        setupRecyclerView()
        setupListeners()
        setupInfoPanel()
        setupNetworkMonitoring()
        setupSyncIndicator()
        // La carga inicial la hace onResume().
    }

    override fun onStart() {
        super.onStart()
        syncEventsJob?.cancel()
        syncEventsJob = lifecycleScope.launch {
            com.gomezmart.app.sync.BusinessRealtimeSyncEngine.events.collect { ev ->
                if (ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.DEBTORS ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.UPLOAD_COMPLETED
                ) {
                    loadDebtors()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (::binding.isInitialized) loadDebtors()
        if (awaitingNextReminder) {
            awaitingNextReminder = false
            binding.root.postDelayed({ promptNextReminder() }, 400L)
        }
    }

    override fun onStop() {
        super.onStop()
        syncEventsJob?.cancel()
        syncEventsJob = null
    }

    override fun onDestroy() {
        networkCallback?.let {
            runCatching {
                (getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).unregisterNetworkCallback(it)
            }
        }
        networkCallback = null
        detailDialog?.dismiss()
        super.onDestroy()
    }

    // =====================================================================
    // Configuración
    // =====================================================================

    private fun setupRecyclerView() {
        adapter = DeudoresAdapter(
            onOpen = { showDetailSheet(it.debtor.id) },
            onPay = { showPaymentSheet(it) },
            onWhatsApp = { sendWhatsAppReminder(it) }
        )
        binding.rvDeudores.layoutManager = LinearLayoutManager(this)
        binding.rvDeudores.adapter = adapter
    }

    private fun setupListeners() {
        binding.btnBackDeudores.setOnClickListener { finish() }
        binding.btnHelpDeudores.setOnClickListener { showHelpDialog() }
        binding.btnExportDeudores.setOnClickListener { showExportOptions() }
        binding.fabAddDeudor.setOnClickListener { showChargeSheet(ChargeMode.NEW) }
        binding.btnQuickPayment.setOnClickListener { showPaymentSheet(null) }
        binding.btnSortDeudores.setOnClickListener { showSortDialog() }
        binding.btnMassReminder.setOnClickListener { startMassReminders() }
        binding.statVencido.setOnClickListener { binding.chipFilterOverdue.isChecked = true }

        binding.chipGroupDebtorFilters.setOnCheckedStateChangeListener { _, ids ->
            currentFilter = when (ids.firstOrNull()) {
                R.id.chipFilterOverdue -> Filter.OVERDUE
                R.id.chipFilterSoon -> Filter.DUE_SOON
                R.id.chipFilterNoDate -> Filter.NO_DATE
                R.id.chipFilterPaid -> Filter.PAID
                else -> Filter.ALL
            }
            applyFilters()
        }

        binding.etSearchDeudor.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                currentQuery = s?.toString().orEmpty()
                applyFilters()
            }
        })
        updateSortLabel()
    }

    // =====================================================================
    // Carga y pintado
    // =====================================================================

    private fun loadDebtors() {
        lifecycleScope.launch {
            val now = System.currentTimeMillis()
            val loaded = withContext(Dispatchers.IO) {
                val dao = database.debtorDao()
                val debtors = dao.getAllDebtors().filter { !it.isDeleted }
                val details = runCatching { dao.getAllDebtDetails() }.getOrDefault(emptyList()).groupBy { it.debtorId }
                debtors.map { DebtMath.profileOf(it, details[it.id].orEmpty(), now) }
            }
            profiles = loaded
            hasLoadedOnce = true
            renderSummary(now)
            applyFilters()
            refreshOpenDetail()
        }
    }

    private fun renderSummary(now: Long) {
        val s = DebtMath.summarize(profiles, now)
        binding.tvTotalDeudaGlobal.text = money(s.pending)
        binding.tvStatVencidoValue.text = money(s.overdue)
        binding.tvStatVencidoLabel.text = if (s.overdueCount > 0) "Vencido (${s.overdueCount})" else "Vencido"
        binding.tvStatCobradoValue.text = money(s.collectedThisMonth)
        binding.tvStatClientesValue.text = s.activeCount.toString()

        binding.tvDeudasSubtitle.text = when {
            profiles.isEmpty() -> tr(R.string.c_anota_tu_primer_fiado_para_empezar)
            s.activeCount == 0 -> tr(R.string.c_todos_tus_clientes_estan_al_dia)
            s.dueSoonCount > 0 -> tr(R.string.c_hoy_o_en_los_proximos_dias, s.dueSoonCount, plural(s.dueSoonCount, "cliente vence", "clientes vencen"))
            else -> "${s.activeCount} ${plural(s.activeCount, "cliente te debe", "clientes te deben")}"
        }
        if (s.overdueCount > 0) {
            binding.tvDeudasStatus.text = "● ${s.overdueCount} ${plural(s.overdueCount, "vencido", "vencidos")}"
            binding.tvDeudasStatus.setBackgroundResource(R.drawable.bg_deuda_status_pill_overdue)
        } else {
            binding.tvDeudasStatus.text = if (s.activeCount == 0) "● Sin deudas" else tr(R.string.c_al_dia_3)
            binding.tvDeudasStatus.setBackgroundResource(R.drawable.bg_caja_status_pill_open)
        }

        // Alerta de vencidos
        val overdueWithPhone = profiles.count { it.status == Status.OVERDUE && it.debtor.telefono.isNotBlank() }
        binding.cardOverdueAlert.visibility = if (s.overdueCount > 0) View.VISIBLE else View.GONE
        binding.tvOverdueTitle.text = "${s.overdueCount} ${plural(s.overdueCount, "cliente vencido", "clientes vencidos")}"
        binding.tvOverdueSubtitle.text = tr(R.string.c_te_deben_con_la_fecha_ya, money(s.overdue))
        binding.btnMassReminder.visibility = if (overdueWithPhone > 0) View.VISIBLE else View.GONE

        // Antigüedad
        binding.sectionAging.visibility = if (s.activeCount > 0) View.VISIBLE else View.GONE
        val bars = listOf(binding.barAge1, binding.barAge2, binding.barAge3, binding.barAge4)
        val labels = listOf(binding.tvAge1, binding.tvAge2, binding.tvAge3, binding.tvAge4)
        bars.forEachIndexed { i, bar ->
            (bar.layoutParams as LinearLayout.LayoutParams).weight = s.aging[i].toFloat().coerceAtLeast(0f)
            bar.requestLayout()
            labels[i].text = moneyWithPct(s.aging[i], s.pending)
        }
        binding.tvAgingNote.text = buildString {
            append(tr(R.string.c_este_mes_fiaste_y_cobraste, money(s.chargedThisMonth), money(s.collectedThisMonth)))
            val old = s.aging[2] + s.aging[3]
            if (old > 0.004) append(tr(R.string.c_tienes_con_mas_de_60_dias, money(old)))
        }

        if (!overdueGreetingShown && s.overdueCount > 0) {
            overdueGreetingShown = true
            binding.root.postDelayed({
                nexiWorried(tr(R.string.c_tienes_por_les_recordamos_por_whatsapp, s.overdueCount, plural(s.overdueCount, "cliente vencido", "clientes vencidos"), money(s.overdue)))
            }, 900L)
        }
    }

    private fun applyFilters() {
        if (!::adapter.isInitialized) return
        val filtered = DebtMath.sort(
            profiles.filter { DebtMath.matches(it, currentFilter) && DebtMath.matchesQuery(it, currentQuery) },
            if (currentFilter == Filter.PAID && currentSort == Sort.AMOUNT) Sort.NAME else currentSort
        )
        adapter.submitList(filtered)
        binding.tvListTitle.text = tr(R.string.c_clientes, filtered.size)

        val empty = filtered.isEmpty() && hasLoadedOnce
        binding.layoutEmptyDeudores.visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            val (emoji, title, subtitle) = when {
                currentQuery.isNotBlank() -> Triple("🔎", "Sin resultados", tr(R.string.c_no_hay_clientes_que_coincidan_con, currentQuery.trim()))
                profiles.isEmpty() -> Triple("📒", tr(R.string.c_aun_no_has_fiado), tr(R.string.c_cuando_fies_a_un_cliente_anotalo))
                currentFilter == Filter.OVERDUE -> Triple("✅", tr(R.string.c_nadie_esta_vencido), tr(R.string.c_todos_los_que_te_deben_estan))
                currentFilter == Filter.DUE_SOON -> Triple("🗓️", "Nada vence pronto", tr(R.string.c_ningun_cliente_vence_hoy_ni_en, DebtMath.DUE_SOON_DAYS))
                currentFilter == Filter.NO_DATE -> Triple("📅", "Todos tienen fecha", tr(R.string.c_cada_cliente_que_te_debe_tiene))
                currentFilter == Filter.PAID -> Triple("🧾", tr(R.string.c_aun_no_hay_pagados), tr(R.string.c_cuando_un_cliente_pague_todo_aparecera))
                else -> Triple("🎉", tr(R.string.c_nadie_te_debe), tr(R.string.c_todos_tus_clientes_estan_al_dia_2))
            }
            binding.tvEmptyEmoji.text = emoji
            binding.tvEmptyTitle.text = title
            binding.tvEmptySubtitle.text = subtitle
        }
    }

    private fun showSortDialog() {
        val options = arrayOf("Mayor deuda", tr(R.string.c_mas_antiguo_primero), tr(R.string.c_proximo_a_vencer), "Nombre (A–Z)")
        val values = arrayOf(Sort.AMOUNT, Sort.OLDEST, Sort.DUE_DATE, Sort.NAME)
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_ordenar_clientes))
            .setSingleChoiceItems(options, values.indexOf(currentSort)) { d, which ->
                currentSort = values[which]
                prefs.edit().putString(KEY_SORT, currentSort.name).apply()
                updateSortLabel()
                applyFilters()
                d.dismiss()
            }
            .show()
    }

    private fun updateSortLabel() {
        binding.btnSortDeudores.text = when (currentSort) {
            Sort.AMOUNT -> "Mayor deuda"
            Sort.OLDEST -> tr(R.string.c_mas_antiguo)
            Sort.DUE_DATE -> "Vence primero"
            Sort.NAME -> "A–Z"
        }
    }

    // =====================================================================
    // Ficha del cliente
    // =====================================================================

    private fun showDetailSheet(debtorId: String) {
        detailDialog?.dismiss()
        val dialog = BottomSheetDialog(this)
        val sheet = BottomSheetDeudorDetailBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        detailDialog = dialog
        detailSheet = sheet
        detailDebtorId = debtorId
        detailShowAll = false
        dialog.setOnDismissListener {
            if (detailDialog === dialog) {
                detailDialog = null
                detailSheet = null
                detailDebtorId = null
            }
        }
        sheet.btnDetailMoreHistory.setOnClickListener {
            detailShowAll = !detailShowAll
            refreshOpenDetail()
        }
        if (!renderDetail()) return
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    private fun refreshOpenDetail() {
        if (detailSheet != null && !renderDetail()) detailDialog?.dismiss()
    }

    /** Pinta la ficha abierta. false si el cliente ya no existe. */
    private fun renderDetail(): Boolean {
        val sheet = detailSheet ?: return false
        val p = profiles.firstOrNull { it.debtor.id == detailDebtorId } ?: return false
        val d = p.debtor
        val now = System.currentTimeMillis()

        sheet.tvDetailInitial.text = initialOf(d.nombre)
        tintAvatar(sheet.tvDetailInitial, d.nombre)
        sheet.tvDetailName.text = d.nombre.ifBlank { "Sin nombre" }
        sheet.tvDetailPhone.text = d.telefono.ifBlank { tr(R.string.c_sin_celular_agregalo_para_recordarle_por) }
        applyBadge(sheet.tvDetailBadge, p, now, long = false)

        sheet.tvDetailBalance.text = money(p.balance)
        sheet.tvDetailCharged.text = money(p.totalCharged)
        sheet.tvDetailPaid.text = money(p.totalPaid)
        sheet.tvDetailAge.text = p.oldestUnpaidSince?.let { ageShort(now - it) } ?: "—"

        val paidPct = if (p.totalCharged > 0) (p.totalPaid / p.totalCharged).coerceIn(0.0, 1.0) else 0.0
        (sheet.barDetailPaid.layoutParams as LinearLayout.LayoutParams).weight = paidPct.toFloat()
        (sheet.barDetailPending.layoutParams as LinearLayout.LayoutParams).weight = (1 - paidPct).toFloat()
        sheet.barDetailPaid.requestLayout()
        sheet.tvDetailProgress.text = when {
            p.status == Status.PAID -> "Pagó todo lo que le fiaste ✓"
            p.totalPaid <= 0.004 -> tr(R.string.c_aun_no_ha_hecho_abonos)
            else -> tr(R.string.c_ha_pagado_el_de_lo_que, Math.round(paidPct * 100)) +
                (p.lastPayment?.let { tr(R.string.c_ultimo_abono_2, dayFmt.format(Date(it.time))) } ?: "")
        }

        sheet.rowDetailDue.visibility = if (p.status == Status.PAID) View.GONE else View.VISIBLE
        sheet.tvDetailDue.text = dueText(d.fechaCobro, now)
        sheet.btnDetailChangeDue.text = if (d.fechaCobro > 0) "Cambiar" else "Poner fecha"
        sheet.btnDetailChangeDue.setOnClickListener { showDueDatePicker(p) }

        sheet.btnDetailPay.alpha = if (p.status == Status.PAID) 0.5f else 1f
        sheet.btnDetailPay.setOnClickListener {
            if (p.status == Status.PAID) toast(tr(R.string.c_ya_no_debe_nada, d.nombre)) else showPaymentSheet(p)
        }
        sheet.btnDetailCharge.setOnClickListener { showChargeSheet(ChargeMode.MORE, profile = p) }
        sheet.btnDetailWhatsApp.setOnClickListener { sendWhatsAppReminder(p) }
        sheet.btnDetailPdf.setOnClickListener { showStatementOptions(p) }
        sheet.btnDetailEdit.setOnClickListener { showChargeSheet(ChargeMode.EDIT, profile = p) }
        sheet.btnDetailDelete.setOnClickListener { confirmDeleteDebtor(p) }

        // Historial
        val rows = DebtMath.runningBalance(p.entries)
        val container = sheet.layoutDetailHistory
        container.removeAllViews()
        val visible = if (detailShowAll) rows else rows.take(HISTORY_PREVIEW)
        visible.forEach { r -> container.addView(buildHistoryRow(container, p, r)) }
        if (rows.isEmpty()) {
            val row = ItemCajaMovementBinding.inflate(layoutInflater, container, false)
            row.tvMovIcon.text = "·"
            row.tvMovIcon.setBackgroundResource(R.drawable.bg_caja_circle_slate)
            row.tvMovTitle.text = tr(R.string.c_sin_movimientos)
            row.tvMovSubtitle.text = tr(R.string.c_los_fiados_y_abonos_apareceran_aqui)
            row.tvMovAmount.text = ""
            container.addView(row.root)
        }
        sheet.tvDetailHistoryTitle.text = tr(R.string.c_historial, rows.size)
        sheet.btnDetailMoreHistory.visibility = if (rows.size > HISTORY_PREVIEW) View.VISIBLE else View.GONE
        sheet.btnDetailMoreHistory.text = if (detailShowAll) "Ver menos" else tr(R.string.c_ver_todo, rows.size)
        sheet.tvDetailHistoryHint.visibility = if (rows.any { !it.entry.isSynthetic }) View.VISIBLE else View.GONE
        return true
    }

    private fun buildHistoryRow(parent: ViewGroup, p: Profile, r: DebtMath.Row): View {
        val e = r.entry
        val row = ItemCajaMovementBinding.inflate(layoutInflater, parent, false)
        if (e.isPayment) {
            row.tvMovIcon.text = "✓"
            row.tvMovIcon.setBackgroundResource(R.drawable.bg_caja_circle_green)
            row.tvMovAmount.text = "− ${money(abs(e.amount))}"
            row.tvMovAmount.setTextColor(color(R.color.emerald_600))
        } else {
            row.tvMovIcon.text = "+"
            row.tvMovIcon.setBackgroundResource(if (e.isSynthetic) R.drawable.bg_caja_circle_slate else R.drawable.bg_caja_circle_purple)
            row.tvMovAmount.text = "+ ${money(e.amount)}"
            row.tvMovAmount.setTextColor(color(R.color.purple_700))
        }
        row.tvMovTitle.text = e.concept.ifBlank { if (e.isPayment) DebtMath.CONCEPT_PAYMENT else DebtMath.CONCEPT_CHARGE }
        row.tvMovSubtitle.text = if (e.isSynthetic) {
            tr(R.string.c_registrado_antes_del_historial_saldo, money(r.balanceAfter))
        } else {
            "${fullFmt.format(Date(e.time))} · saldo ${money(r.balanceAfter)}"
        }
        if (!e.isSynthetic) row.root.setOnLongClickListener { confirmVoidEntry(p, e); true }
        return row.root
    }

    private fun showDueDatePicker(p: Profile) {
        val options = mutableListOf("En 1 semana", "En 15 días", "En 1 mes", "Elegir fecha…")
        if (p.debtor.fechaCobro > 0) options += "Quitar fecha"
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_cuando_te_paga, p.debtor.nombre))
            .setItems(options.toTypedArray()) { _, which ->
                when (which) {
                    0 -> saveDueDate(p, daysFromNow(7))
                    1 -> saveDueDate(p, daysFromNow(15))
                    2 -> saveDueDate(p, daysFromNow(30))
                    3 -> pickCalendarDate(p.debtor.fechaCobro.takeIf { it > 0 } ?: daysFromNow(7)) { saveDueDate(p, it) }
                    else -> saveDueDate(p, 0L)
                }
            }
            .show()
    }

    private fun saveDueDate(p: Profile, due: Long) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val fresh = database.debtorDao().getDebtorById(p.debtor.id) ?: return@withContext
                val updated = fresh.copy(fechaCobro = due, ultimaActualizacion = System.currentTimeMillis(), isSynced = false)
                database.debtorDao().updateDebtor(updated)
                SyncManager(this@DeudoresActivity).syncDebtorToCloud(updated)
            }
            SyncManager(this@DeudoresActivity).scheduleOfflineSync()
            nexiSay(if (due > 0) tr(R.string.c_listo_paga_el, p.debtor.nombre, dayYearFmt.format(Date(due))) else tr(R.string.c_quite_la_fecha_de_pago_de, p.debtor.nombre))
            loadDebtors()
        }
    }

    // =====================================================================
    // Abonos
    // =====================================================================

    /** [preset] = cliente ya elegido; null = elegirlo en la hoja (botón «Cobrar»). */
    private fun showPaymentSheet(preset: Profile?) {
        val payable = profiles.filter { it.balance > 0.004 }
        if (preset == null && payable.isEmpty()) {
            toast(tr(R.string.c_nadie_te_debe_ahora_mismo))
            return
        }
        val dialog = BottomSheetDialog(this)
        val sheet = BottomSheetDeudorPaymentBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        sheet.tilPayAmount.prefixText = CurrencyManager.getPrefix(this)

        var selected: Profile? = preset
        var cajaOpen = false

        fun currentAmount(): Double = CurrencyManager.parseAmount(sheet.etPayAmount.text?.toString())

        fun updatePreview() {
            val p = selected
            if (p == null) {
                sheet.tvPayPreview.visibility = View.GONE
                return
            }
            val amount = currentAmount()
            sheet.tvPayPreview.visibility = View.VISIBLE
            when (val check = DebtMath.checkPayment(amount, p.balance)) {
                PaymentCheck.Ok -> {
                    val rest = DebtMath.roundMoney(p.balance - amount)
                    sheet.tvPayPreview.text = if (DebtMath.isZero(rest)) tr(R.string.c_con_este_abono_queda_al_dia, p.debtor.nombre)
                    else tr(R.string.c_quedara_debiendo, money(rest))
                    sheet.tvPayPreview.setTextColor(color(R.color.slate_700))
                    sheet.tilPayAmount.error = null
                }
                is PaymentCheck.TooMuch -> {
                    sheet.tvPayPreview.text = "⚠️ ${PaymentGuard.overpaymentMessage(this, check.max)}"
                    sheet.tvPayPreview.setTextColor(color(R.color.red_700))
                }
                else -> {
                    sheet.tvPayPreview.text = tr(R.string.c_debe_en_total, money(p.balance))
                    sheet.tvPayPreview.setTextColor(color(R.color.slate_700))
                }
            }
        }

        fun updateCajaCheck() {
            val isCash = sheet.togglePayMethod.checkedButtonId == R.id.btnMethodCash
            sheet.cbPayAddToCaja.visibility = if (cajaOpen && isCash) View.VISIBLE else View.GONE
        }

        fun bindSelected() {
            val p = selected
            sheet.chipGroupPayQuick.removeAllViews()
            if (p == null) {
                sheet.tvPaySheetSubtitle.text = tr(R.string.c_elige_al_cliente_y_escribe_cuanto)
                updatePreview()
                return
            }
            sheet.tvPaySheetTitle.text = tr(R.string.c_abono_de, p.debtor.nombre)
            sheet.tvPaySheetSubtitle.text = tr(R.string.c_debe_2, money(p.balance)) +
                (p.oldestUnpaidSince?.let { " · desde hace ${ageShort(System.currentTimeMillis() - it)}" } ?: "")
            fun quick(label: String, value: Double) {
                sheet.chipGroupPayQuick.addView(Chip(this).apply {
                    text = label
                    setOnClickListener {
                        val v = CurrencyManager.formatNumberGrouped(value).replace(",", "")
                        sheet.etPayAmount.setText(v)
                        sheet.etPayAmount.setSelection(v.length)
                    }
                })
            }
            quick("Todo · ${money(p.balance)}", p.balance)
            if (p.balance >= 2) quick("Mitad · ${money(DebtMath.roundMoney(p.balance / 2))}", DebtMath.roundMoney(p.balance / 2))
            listOf(10.0, 20.0, 50.0, 100.0).filter { it < p.balance - 0.004 }.forEach { quick(money(it), it) }
            updatePreview()
        }

        if (preset == null) {
            sheet.tilPayClient.visibility = View.VISIBLE
            val sorted = DebtMath.sort(payable, Sort.NAME)
            val labels = sorted.map { "${it.debtor.nombre} · ${money(it.balance)}" }
            sheet.actPayClient.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, labels))
            sheet.actPayClient.setOnItemClickListener { parent, _, position, _ ->
                val label = parent.getItemAtPosition(position) as String
                selected = sorted.getOrNull(labels.indexOf(label))
                sheet.tilPayClient.error = null
                bindSelected()
                sheet.etPayAmount.requestFocus()
            }
            sheet.actPayClient.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val text = s?.toString().orEmpty()
                    val next = sorted.indices
                        .firstOrNull { labels[it] == text || sorted[it].debtor.nombre.equals(text.trim(), ignoreCase = true) }
                        ?.let { sorted[it] }
                    if (next?.debtor?.id != selected?.debtor?.id) {
                        selected = next
                        bindSelected()
                    }
                }
            })
        }
        bindSelected()

        sheet.etPayAmount.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updatePreview()
        })
        sheet.togglePayMethod.addOnButtonCheckedListener { _, _, isChecked -> if (isChecked) updateCajaCheck() }

        lifecycleScope.launch {
            cajaOpen = withContext(Dispatchers.IO) {
                runCatching { database.cashDao().getOpenSession()?.let { it.isOpen && !it.isDeleted } == true }.getOrDefault(false)
            }
            updateCajaCheck()
        }

        sheet.btnSavePayment.setOnClickListener {
            val p = selected
            if (p == null) {
                sheet.tilPayClient.error = tr(R.string.c_elige_a_un_cliente_de_la)
                return@setOnClickListener
            }
            val amount = currentAmount()
            when (val check = DebtMath.checkPayment(amount, p.balance)) {
                PaymentCheck.NotPositive -> { sheet.tilPayAmount.error = tr(R.string.c_escribe_un_monto_mayor_a_0); return@setOnClickListener }
                PaymentCheck.AlreadyPaid -> { sheet.tilPayAmount.error = PaymentGuard.overpaymentMessage(this, 0.0); return@setOnClickListener }
                is PaymentCheck.TooMuch -> {
                    sheet.tilPayAmount.error = tr(R.string.c_maximo, money(check.max))
                    nexiWorried(PaymentGuard.overpaymentMessage(this, check.max))
                    return@setOnClickListener
                }
                PaymentCheck.Ok -> Unit
            }
            val method = when (sheet.togglePayMethod.checkedButtonId) {
                R.id.btnMethodDigital -> "Yape/Plin"
                R.id.btnMethodOther -> "Otro medio"
                else -> "Efectivo"
            }
            val addToCaja = sheet.cbPayAddToCaja.visibility == View.VISIBLE && sheet.cbPayAddToCaja.isChecked
            val note = sheet.etPayNote.text?.toString()?.trim().orEmpty()
            dialog.dismiss()
            registerPayment(p.debtor.id, DebtMath.roundMoney(amount), method, note, addToCaja)
        }

        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
        if (preset == null) sheet.actPayClient.requestFocus() else sheet.etPayAmount.requestFocus()
    }

    private sealed class PayResult {
        data class Done(val name: String, val amount: Double, val remaining: Double, val phone: String, val addedToCaja: Boolean) : PayResult()
        data class Rejected(val message: String) : PayResult()
    }

    private fun registerPayment(debtorId: String, amount: Double, method: String, note: String, addToCaja: Boolean) {
        if (isBusy) return
        isBusy = true
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                val dao = database.debtorDao()
                // Se valida otra vez con el dato fresco: otro dispositivo pudo cobrar antes.
                val fresh = dao.getDebtorById(debtorId)?.takeIf { !it.isDeleted }
                    ?: return@withContext PayResult.Rejected(tr(R.string.c_ese_cliente_ya_no_existe))
                if (PaymentGuard.exceedsPending(amount, fresh.deudaTotal) || amount <= 0.004) {
                    return@withContext PayResult.Rejected(PaymentGuard.overpaymentMessage(this@DeudoresActivity, fresh.deudaTotal))
                }
                val now = System.currentTimeMillis()
                val remaining = DebtMath.roundMoney(fresh.deudaTotal - amount).coerceAtLeast(0.0)
                val concept = buildString {
                    append("${DebtMath.CONCEPT_PAYMENT} · $method")
                    if (note.isNotBlank()) append(" — $note")
                }
                dao.insertDebtDetail(DebtDetailEntity(debtorId = fresh.id, concepto = concept, monto = -amount, fecha = now, isSynced = false))
                val updated = fresh.copy(
                    deudaTotal = remaining,
                    fechaCobro = if (DebtMath.isZero(remaining)) 0L else fresh.fechaCobro,
                    ultimaActualizacion = now,
                    isSynced = false
                )
                dao.updateDebtor(updated)

                val log = MovementLogEntity(
                    type = "DEBTOR_PAYMENT",
                    title = if (DebtMath.isZero(remaining)) "Deuda Liquidada" else tr(R.string.c_pago_de_deuda),
                    description = "Cliente: ${fresh.nombre} · $method",
                    value = "+ ${CurrencyManager.format(amount, this@DeudoresActivity)}",
                    colorHex = "#10B981",
                    iconRes = android.R.drawable.checkbox_on_background
                )
                database.movementLogDao().insert(log)

                var addedToCaja = false
                if (addToCaja) {
                    val cashDao = database.cashDao()
                    cashDao.getOpenSession()?.takeIf { it.isOpen && !it.isDeleted }?.let { session ->
                        val movement = CashRegisterMath.Movement(
                            type = CashRegisterMath.TYPE_IN,
                            amount = amount,
                            note = tr(R.string.c_cobro_de_deuda_2, fresh.nombre).take(120),
                            time = now,
                            by = actorName()
                        )
                        val list = CashRegisterMath.parseMovements(session.movementsJson) + movement
                        val updatedSession = session.copy(
                            movementsJson = CashRegisterMath.movementsToJson(list),
                            updatedAt = now,
                            isSynced = false
                        )
                        cashDao.update(updatedSession)
                        SyncManager(this@DeudoresActivity).syncCashSessionToCloud(updatedSession)
                        addedToCaja = true
                    }
                }

                val sm = SyncManager(this@DeudoresActivity)
                sm.syncDebtorToCloud(updated)
                sm.syncLogToCloud(log)
                PayResult.Done(fresh.nombre, amount, remaining, fresh.telefono, addedToCaja)
            }
            SyncManager(this@DeudoresActivity).scheduleOfflineSync()
            isBusy = false
            when (result) {
                is PayResult.Rejected -> nexiWorried(result.message)
                is PayResult.Done -> {
                    val caja = if (result.addedToCaja) tr(R.string.c_sumado_a_la_caja) else ""
                    if (DebtMath.isZero(result.remaining)) {
                        nexiCelebrate(tr(R.string.c_pago_todo_abono_de, result.name, money(result.amount), caja))
                    } else {
                        nexiMoney(tr(R.string.c_abono_de_de_aun_debe, money(result.amount), result.name, money(result.remaining), caja))
                    }
                    offerReceipt(result)
                }
            }
            loadDebtors()
        }
    }

    /** Después de un abono, ofrece mandar la constancia por WhatsApp. */
    private fun offerReceipt(r: PayResult.Done) {
        if (r.phone.isBlank()) return
        val msg = buildString {
            append(tr(R.string.c_hola_tu_abono_de_el, r.name, if (isCollaborator()) "registramos" else "registré", money(r.amount), fullFmt.format(Date())))
            if (DebtMath.isZero(r.remaining)) append(tr(R.string.c_tu_cuenta_quedo_pagada_por_completo))
            else append(tr(R.string.c_saldo_pendiente_gracias_por_tu_pago, money(r.remaining)))
        }
        com.google.android.material.snackbar.Snackbar.make(binding.root, tr(R.string.c_abono_guardado), com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
            .setAnchorView(binding.layoutDeudasBottomBar)
            .setAction("Enviar constancia") { openWhatsApp(r.phone, msg) }
            .show()
    }

    // =====================================================================
    // Fiados: nuevo, fiar más y editar
    // =====================================================================

    private enum class ChargeMode { NEW, MORE, EDIT }

    private fun showChargeSheet(mode: ChargeMode, profile: Profile? = null, prefillName: String = "", prefillPhone: String = "") {
        val dialog = BottomSheetDialog(this)
        val sheet = BottomSheetDeudorChargeBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        chargeSheet = sheet
        dialog.setOnDismissListener { if (chargeSheet === sheet) chargeSheet = null }
        sheet.tilChargeAmount.prefixText = CurrencyManager.getPrefix(this)

        var existing: Profile? = profile
        val now = System.currentTimeMillis()
        val keepDue = profile?.debtor?.fechaCobro?.takeIf { it > 0 && profile.balance > 0.004 }
        var due: Long = keepDue ?: 0L

        // --- Cabecera según modo
        when (mode) {
            ChargeMode.NEW -> Unit
            ChargeMode.MORE -> {
                sheet.tvChargeSheetTitle.text = tr(R.string.c_fiar_mas_a, profile?.debtor?.nombre)
                sheet.tvChargeSheetSubtitle.text = tr(R.string.c_ahora_debe_lo_que_anotes_se, money(profile?.balance ?: 0.0))
                sheet.layoutChargeClient.visibility = View.GONE
            }
            ChargeMode.EDIT -> {
                sheet.tvChargeSheetTitle.text = tr(R.string.c_editar_cliente)
                sheet.tvChargeSheetSubtitle.text = tr(R.string.c_cambia_su_nombre_celular_o_fecha)
                sheet.layoutChargeAmount.visibility = View.GONE
                sheet.tilChargeName.hint = tr(R.string.c_nombre_del_cliente)
                sheet.actChargeName.setText(profile?.debtor?.nombre.orEmpty())
                sheet.etChargePhone.setText(profile?.debtor?.telefono.orEmpty())
                sheet.btnSaveCharge.text = tr(R.string.c_guardar_cambios)
                if ((profile?.balance ?: 0.0) <= 0.004) {
                    // Sin deuda no hay fecha de pago que editar.
                    sheet.chipGroupChargeDue.visibility = View.GONE
                    sheet.tvChargeDue.visibility = View.GONE
                }
            }
        }

        // --- Cliente con autocompletado (modo NEW)
        if (mode == ChargeMode.NEW) {
            sheet.actChargeName.setText(prefillName)
            sheet.etChargePhone.setText(prefillPhone)
            val names = profiles.map { it.debtor.nombre }.filter { it.isNotBlank() }.distinct().sorted()
            sheet.actChargeName.setAdapter(ArrayAdapter(this, android.R.layout.simple_list_item_1, names))
            fun onNameChanged() {
                val text = sheet.actChargeName.text?.toString()?.trim().orEmpty()
                existing = profiles.firstOrNull { it.debtor.nombre.trim().equals(text, ignoreCase = true) }
                val e = existing
                if (e != null) {
                    sheet.tvChargeExisting.visibility = View.VISIBLE
                    sheet.tvChargeExisting.text = if (e.balance > 0.004) tr(R.string.c_ya_te_debe_este_fiado_se, money(e.balance))
                    else tr(R.string.c_ya_esta_en_tu_lista_sin)
                    sheet.layoutChargePhone.visibility = if (e.debtor.telefono.isBlank()) View.VISIBLE else View.GONE
                    sheet.btnSaveCharge.text = tr(R.string.c_sumar_a_su_cuenta)
                } else {
                    sheet.tvChargeExisting.visibility = View.GONE
                    sheet.layoutChargePhone.visibility = View.VISIBLE
                    sheet.btnSaveCharge.text = tr(R.string.c_guardar_fiado)
                }
            }
            sheet.actChargeName.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) = onNameChanged()
            })
            onNameChanged()
        }
        sheet.btnChargeContacts.setOnClickListener { openContactPicker() }
        if (mode == ChargeMode.EDIT) sheet.btnChargeContacts.visibility = View.GONE

        // --- Conceptos rápidos
        listOf(tr(R.string.c_compras_del_dia), "Productos", "Préstamo", "Servicio").forEach { c ->
            sheet.chipGroupChargeConcepts.addView(Chip(this).apply {
                text = c
                isCheckable = true
                setOnClickListener { sheet.etChargeConcept.setText(c); sheet.etChargeConcept.setSelection(c.length) }
            })
        }

        // --- Fecha de pago
        fun showDue() {
            sheet.tvChargeDue.text = if (due > 0) tr(R.string.c_te_pagara_el, dayYearFmt.format(Date(due)), relativeDays(due, now))
            else tr(R.string.c_sin_fecha_no_aparecera_como_vencido)
        }
        data class DueOption(val label: String, val value: () -> Long?)
        val dueOptions = buildList {
            if (keepDue != null) add(DueOption("Mantener · ${dayFmt.format(Date(keepDue))}") { keepDue })
            add(DueOption("Sin fecha") { 0L })
            add(DueOption("1 semana") { daysFromNow(7) })
            add(DueOption("15 días") { daysFromNow(15) })
            add(DueOption("1 mes") { daysFromNow(30) })
            add(DueOption("Elegir…") { null })
        }
        dueOptions.forEachIndexed { index, opt ->
            sheet.chipGroupChargeDue.addView(Chip(this).apply {
                id = View.generateViewId()
                text = opt.label
                isCheckable = true
                isChecked = index == 0
                setOnClickListener {
                    val v = opt.value()
                    if (v != null) {
                        due = v
                        showDue()
                    } else {
                        pickCalendarDate(if (due > 0) due else daysFromNow(7)) { picked -> due = picked; showDue() }
                    }
                }
            })
        }
        showDue()

        // --- Guardar
        sheet.btnSaveCharge.setOnClickListener {
            val name = sheet.actChargeName.text?.toString()?.trim().orEmpty().replace(Regex("\\s+"), " ")
            val phone = sheet.etChargePhone.text?.toString()?.trim().orEmpty().filter { it.isDigit() || it == '+' }
            val concept = sheet.etChargeConcept.text?.toString()?.trim().orEmpty()
            when (mode) {
                ChargeMode.EDIT -> {
                    if (name.isBlank()) { sheet.tilChargeName.error = tr(R.string.c_escribe_el_nombre); return@setOnClickListener }
                    dialog.dismiss()
                    saveEdit(profile!!.debtor.id, name, phone, if (profile.balance > 0.004) due else 0L)
                }
                else -> {
                    if (mode == ChargeMode.NEW && name.isBlank()) { sheet.tilChargeName.error = tr(R.string.c_escribe_a_quien_le_fias); return@setOnClickListener }
                    val amount = CurrencyManager.parseAmount(sheet.etChargeAmount.text?.toString())
                    if (!amount.isFinite() || amount <= 0.004 || amount > MAX_AMOUNT) {
                        sheet.tilChargeAmount.error = tr(R.string.c_escribe_un_monto_mayor_a_0)
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    val target = if (mode == ChargeMode.MORE) profile else existing
                    saveCharge(target?.debtor?.id, name, phone, DebtMath.roundMoney(amount), concept, due)
                }
            }
        }

        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
        when (mode) {
            ChargeMode.NEW -> if (prefillName.isBlank()) sheet.actChargeName.requestFocus() else sheet.etChargeAmount.requestFocus()
            ChargeMode.MORE -> sheet.etChargeAmount.requestFocus()
            ChargeMode.EDIT -> Unit
        }
    }

    /** Crea el cliente (si [debtorId] es null) o suma un fiado a uno existente. */
    private fun saveCharge(debtorId: String?, name: String, phone: String, amount: Double, concept: String, due: Long) {
        if (isBusy) return
        isBusy = true
        lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) {
                val dao = database.debtorDao()
                val now = System.currentTimeMillis()
                val fresh = debtorId?.let { dao.getDebtorById(it) }?.takeIf { !it.isDeleted }
                val isNew = fresh == null
                val debtor = if (fresh == null) {
                    DebtorEntity(nombre = name, telefono = phone, deudaTotal = amount, fechaCobro = due, ultimaActualizacion = now, isSynced = false)
                } else {
                    fresh.copy(
                        telefono = fresh.telefono.ifBlank { phone },
                        deudaTotal = DebtMath.roundMoney(fresh.deudaTotal + amount),
                        fechaCobro = due,
                        ultimaActualizacion = now,
                        isSynced = false
                    )
                }
                if (isNew) dao.insertDebtor(debtor) else dao.updateDebtor(debtor)
                dao.insertDebtDetail(
                    DebtDetailEntity(
                        debtorId = debtor.id,
                        concepto = concept.ifBlank { if (isNew) DebtMath.CONCEPT_INITIAL else DebtMath.CONCEPT_CHARGE },
                        monto = amount,
                        fecha = now,
                        isSynced = false
                    )
                )
                val log = MovementLogEntity(
                    type = if (isNew) "DEBTOR_ADDED" else "DEBTOR_DEBT_INCREASE",
                    title = if (isNew) "Nuevo Deudor" else "Deuda Aumentada",
                    description = "Cliente: ${debtor.nombre}" + (concept.takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""),
                    value = (if (isNew) "" else "- ") + CurrencyManager.format(amount, this@DeudoresActivity),
                    colorHex = if (isNew) "#3B82F6" else "#F43F5E",
                    iconRes = android.R.drawable.ic_input_add
                )
                database.movementLogDao().insert(log)
                val sm = SyncManager(this@DeudoresActivity)
                sm.syncDebtorToCloud(debtor)
                sm.syncLogToCloud(log)
                debtor
            }
            SyncManager(this@DeudoresActivity).scheduleOfflineSync()
            isBusy = false
            nexiSay(tr(R.string.c_anote_fiado_a_ahora_debe, money(amount), saved.nombre, money(saved.deudaTotal)))
            loadDebtors()
        }
    }

    private fun saveEdit(debtorId: String, name: String, phone: String, due: Long) {
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                val dao = database.debtorDao()
                val fresh = dao.getDebtorById(debtorId) ?: return@withContext
                val updated = fresh.copy(nombre = name, telefono = phone, fechaCobro = due, ultimaActualizacion = System.currentTimeMillis(), isSynced = false)
                dao.updateDebtor(updated)
                val log = MovementLogEntity(
                    type = "DEBTOR_UPDATED",
                    title = "Deudor Editado",
                    description = "Cliente: $name",
                    value = CurrencyManager.format(updated.deudaTotal, this@DeudoresActivity),
                    colorHex = "#3B82F6",
                    iconRes = android.R.drawable.ic_menu_edit
                )
                database.movementLogDao().insert(log)
                val sm = SyncManager(this@DeudoresActivity)
                sm.syncDebtorToCloud(updated)
                sm.syncLogToCloud(log)
            }
            SyncManager(this@DeudoresActivity).scheduleOfflineSync()
            nexiSay(tr(R.string.c_datos_de_actualizados, name))
            loadDebtors()
        }
    }

    // =====================================================================
    // Anular y eliminar
    // =====================================================================

    private fun confirmVoidEntry(p: Profile, e: DebtMath.Entry) {
        val newBalance = DebtMath.balanceAfterVoid(p.balance, e.amount)
        if (newBalance == null) {
            MaterialAlertDialogBuilder(this)
                .setTitle(tr(R.string.c_no_se_puede_anular))
                .setMessage(tr(R.string.c_este_fiado_ya_fue_cubierto_en))
                .setPositiveButton(tr(R.string.c_entendido), null)
                .show()
            return
        }
        val what = if (e.isPayment) "el abono de ${money(abs(e.amount))}" else "el fiado de ${money(e.amount)}"
        val cashNote = if (e.isPayment && e.concept.contains("Efectivo")) "\n\nSi lo sumaste a la caja, anúlalo también en Control de caja." else ""
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_anular_movimiento))
            .setMessage(tr(R.string.c_anular_del_quedara_debiendo, what, fullFmt.format(Date(e.time)), p.debtor.nombre, money(newBalance), cashNote))
            .setPositiveButton(tr(R.string.c_anular)) { _, _ -> voidEntry(p.debtor.id, e.id) }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun voidEntry(debtorId: String, entryId: String) {
        lifecycleScope.launch {
            val message = withContext(Dispatchers.IO) {
                val dao = database.debtorDao()
                val debtor = dao.getDebtorById(debtorId) ?: return@withContext "Ese cliente ya no existe"
                val detail = dao.getDebtDetailById(entryId)?.takeIf { !it.isDeleted } ?: return@withContext "Ese movimiento ya fue anulado"
                val newBalance = DebtMath.balanceAfterVoid(debtor.deudaTotal, detail.monto)
                    ?: return@withContext "No se puede anular: el saldo quedaría negativo"
                dao.updateDebtDetail(detail.copy(isDeleted = true, isSynced = false))
                val updated = debtor.copy(
                    deudaTotal = newBalance,
                    fechaCobro = if (DebtMath.isZero(newBalance)) 0L else debtor.fechaCobro,
                    ultimaActualizacion = System.currentTimeMillis(),
                    isSynced = false
                )
                dao.updateDebtor(updated)
                val log = MovementLogEntity(
                    type = "DEBTOR_UPDATED",
                    title = if (detail.monto < 0) "Abono Anulado" else "Fiado Anulado",
                    description = "Cliente: ${debtor.nombre}",
                    value = CurrencyManager.format(abs(detail.monto), this@DeudoresActivity),
                    colorHex = "#64748B",
                    iconRes = android.R.drawable.ic_menu_revert
                )
                database.movementLogDao().insert(log)
                val sm = SyncManager(this@DeudoresActivity)
                sm.syncDebtorToCloud(updated)
                sm.syncLogToCloud(log)
                "Movimiento anulado. ${debtor.nombre} debe ${money(newBalance)}."
            }
            SyncManager(this@DeudoresActivity).scheduleOfflineSync()
            nexiSay(message)
            loadDebtors()
        }
    }

    private fun confirmDeleteDebtor(p: Profile) {
        val msg = if (p.balance > 0.004) {
            tr(R.string.c_todavia_te_debe_si_lo_eliminas, p.debtor.nombre, money(p.balance))
        } else {
            tr(R.string.c_se_borrara_a_y_su_historial, p.debtor.nombre)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_eliminar_cliente_2))
            .setMessage(msg)
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val dao = database.debtorDao()
                        val fresh = dao.getDebtorById(p.debtor.id) ?: return@withContext
                        dao.getDebtsForDebtor(fresh.id).forEach { dao.updateDebtDetail(it.copy(isDeleted = true, isSynced = false)) }
                        dao.updateDebtor(fresh.copy(isDeleted = true, isSynced = false, ultimaActualizacion = System.currentTimeMillis()))
                        val log = MovementLogEntity(
                            type = "DEBTOR_UPDATED",
                            title = "Deudor Eliminado",
                            description = "Cliente: ${fresh.nombre}",
                            value = CurrencyManager.format(fresh.deudaTotal, this@DeudoresActivity),
                            colorHex = "#64748B",
                            iconRes = android.R.drawable.ic_menu_delete
                        )
                        database.movementLogDao().insert(log)
                        SyncManager(this@DeudoresActivity).syncLogToCloud(log)
                    }
                    SyncManager(this@DeudoresActivity).scheduleOfflineSync()
                    detailDialog?.dismiss()
                    nexiSay(tr(R.string.c_elimine_a_de_tu_lista, p.debtor.nombre))
                    loadDebtors()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    // =====================================================================
    // WhatsApp
    // =====================================================================

    private fun sendWhatsAppReminder(p: Profile): Boolean {
        if (p.debtor.telefono.isBlank()) {
            MaterialAlertDialogBuilder(this)
                .setTitle(tr(R.string.c_sin_celular))
                .setMessage(tr(R.string.c_no_tiene_celular_registrado_quieres_agre, p.debtor.nombre))
                .setPositiveButton(tr(R.string.c_agregar)) { _, _ -> showChargeSheet(ChargeMode.EDIT, profile = p) }
                .setNegativeButton(tr(R.string.c_cancelar), null)
                .show()
            return false
        }
        if (p.status == Status.PAID) {
            toast(tr(R.string.c_ya_pago_todo, p.debtor.nombre))
            return false
        }
        return openWhatsApp(p.debtor.telefono, buildReminderMessage(p))
    }

    private fun buildReminderMessage(p: Profile): String {
        val d = p.debtor
        val now = System.currentTimeMillis()
        val collab = isCollaborator()
        val writeVerb = if (collab) "Te escribimos" else "Te escribo"
        val thanksVerb = if (collab) "Agradecemos" else "Agradezco"
        val requestVerb = if (collab) "Te pedimos" else "Te pido"
        val since = p.oldestUnpaidSince
        val statusLine = if (d.fechaCobro > 0) {
            val dueStr = dateFmt.format(Date(d.fechaCobro))
            val days = DebtMath.daysUntil(d.fechaCobro, now)
            when {
                days < 0 -> tr(R.string.c_fecha_vencida_tu_pago_era_para, dueStr, -days, plural(-days, "día", "días"), requestVerb)
                days == 0 -> tr(R.string.c_vence_hoy_por_favor_no_olvides, dueStr)
                else -> tr(R.string.c_fecha_de_pago, dueStr, relativeDays(d.fechaCobro, now))
            }
        } else {
            tr(R.string.c_escribeme_para_coordinar_la_fecha_de)
        }
        return buildString {
            append("Hola *${d.nombre}*, te saluda *${senderLabel()}*. 👋\n\n")
            append(tr(R.string.c_para_recordarte_tu_saldo_pendiente_de, writeVerb, money(p.balance)))
            append("📌 *Detalle:*\n")
            since?.let { append("• Debe desde: *${dateFmt.format(Date(it))}* (${ageLong(now - it)})\n") }
            if (p.totalPaid > 0.004) append(tr(R.string.c_ya_abonaste_gracias, money(p.totalPaid)))
            p.lastPayment?.let { append(tr(R.string.c_ultimo_abono_el, money(abs(it.amount)), dateFmt.format(Date(it.time)))) }
            append("• Saldo pendiente: *${money(p.balance)}*\n\n")
            append("$statusLine\n\n")
            append(tr(R.string.c_tu_puntualidad_que_tengas_un_excelente, thanksVerb))
        }
    }

    private fun openWhatsApp(phone: String, message: String): Boolean = try {
        val number = CurrencyManager.formatWhatsAppNumber(phone, this)
        val url = "https://api.whatsapp.com/send?phone=$number&text=" + URLEncoder.encode(message, "UTF-8")
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        true
    } catch (e: Exception) {
        toast(tr(R.string.c_no_se_pudo_abrir_whatsapp))
        false
    }

    /** Recordatorio en cadena: abre WhatsApp con el primero y, al volver, ofrece el siguiente. */
    private fun startMassReminders() {
        val overdue = DebtMath.sort(profiles.filter { it.status == Status.OVERDUE && it.debtor.telefono.isNotBlank() }, Sort.AMOUNT)
        if (overdue.isEmpty()) {
            toast(tr(R.string.c_no_hay_clientes_vencidos_con_celular))
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_recordar_a, overdue.size, plural(overdue.size, "cliente", "clientes")))
            .setMessage(tr(R.string.c_se_abrira_whatsapp_con_el_mensaje) +
                overdue.take(8).joinToString("\n") { "• ${it.debtor.nombre} · ${money(it.balance)}" } +
                if (overdue.size > 8) "\n… y ${overdue.size - 8} más" else "")
            .setPositiveButton(tr(R.string.c_empezar)) { _, _ ->
                reminderQueue.clear()
                overdue.forEach { reminderQueue.addLast(it.debtor.id) }
                reminderTotal = overdue.size
                sendNextReminder()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun sendNextReminder() {
        while (reminderQueue.isNotEmpty()) {
            val id = reminderQueue.removeFirst()
            val p = profiles.firstOrNull { it.debtor.id == id && it.status != Status.PAID } ?: continue
            if (openWhatsApp(p.debtor.telefono, buildReminderMessage(p))) {
                awaitingNextReminder = reminderQueue.isNotEmpty()
                if (!awaitingNextReminder) nexiCelebrate(tr(R.string.c_listo_recordaste_a_tus_clientes_vencidos, reminderTotal))
                return
            }
        }
    }

    private fun promptNextReminder() {
        if (reminderQueue.isEmpty() || isFinishing) return
        val next = profiles.firstOrNull { it.debtor.id == reminderQueue.first() }
        val done = reminderTotal - reminderQueue.size
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_siguiente_recordatorio_de_enviados, done, reminderTotal))
            .setMessage(next?.let { tr(R.string.c_abrir_whatsapp_para, it.debtor.nombre, money(it.balance)) } ?: tr(R.string.c_continuar_con_el_siguiente_cliente))
            .setPositiveButton(tr(R.string.c_siguiente)) { _, _ -> sendNextReminder() }
            .setNegativeButton(tr(R.string.c_terminar)) { _, _ -> reminderQueue.clear() }
            .setCancelable(false)
            .show()
    }

    // =====================================================================
    // Estado de cuenta y exportación
    // =====================================================================

    private fun showStatementOptions(p: Profile) {
        val options = arrayOf(tr(R.string.c_texto_con_historial_whatsapp), "PDF personal (amistoso)", "PDF empresarial (profesional)")
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_estado_de_cuenta_de, p.debtor.nombre))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> if (p.debtor.telefono.isNotBlank()) openWhatsApp(p.debtor.telefono, buildStatementText(p)) else shareText(buildStatementText(p), tr(R.string.c_estado_de_cuenta))
                    else -> generateAndShowPdf(p.debtor, isProfessional = which == 2)
                }
            }
            .show()
    }

    private fun buildStatementText(p: Profile): String = buildString {
        appendLine("🧾 *ESTADO DE CUENTA*")
        appendLine("Cliente: *${p.debtor.nombre}*")
        appendLine("De: ${senderLabel()}")
        appendLine("Fecha: ${fullFmt.format(Date())}")
        appendLine()
        DebtMath.runningBalance(p.entries).reversed().takeLast(STATEMENT_LIMIT).forEach { r ->
            val e = r.entry
            val date = if (e.isSynthetic) "Anterior" else dateFmt.format(Date(e.time))
            val sign = if (e.isPayment) "−" else "+"
            appendLine("$date  $sign ${money(abs(e.amount))}  ${e.concept}  → ${money(r.balanceAfter)}")
        }
        appendLine()
        appendLine("Total fiado: ${money(p.totalCharged)}")
        appendLine("Total abonado: ${money(p.totalPaid)}")
        appendLine("*Saldo pendiente: ${money(p.balance)}*")
        if (p.debtor.fechaCobro > 0 && p.balance > 0.004) appendLine(tr(R.string.c_fecha_de_pago_2, dateFmt.format(Date(p.debtor.fechaCobro))))
    }.trimEnd()

    private fun generateAndShowPdf(debtor: DebtorEntity, isProfessional: Boolean) {
        nexi()?.setWorking(true)
        lifecycleScope.launch {
            val pdf = withContext(Dispatchers.IO) { runCatching { DebtorPdfGenerator(this@DeudoresActivity).generateDebtorReport(debtor, isProfessional) }.getOrNull() }
            nexi()?.setWorking(false)
            if (pdf != null && pdf.exists()) {
                startActivity(Intent(this@DeudoresActivity, PdfViewerActivity::class.java).apply {
                    putExtra("PDF_PATH", pdf.absolutePath)
                    putExtra("GUEST_PHONE", debtor.telefono)
                    putExtra("GUEST_NAME", debtor.nombre)
                })
            } else {
                nexiWorried(tr(R.string.c_no_pude_generar_el_pdf_intentalo))
            }
        }
    }

    private fun showExportOptions() {
        if (profiles.isEmpty()) {
            toast(tr(R.string.c_aun_no_hay_deudas_para_exportar))
            return
        }
        val options = arrayOf(tr(R.string.c_resumen_para_compartir_texto), tr(R.string.c_lista_de_clientes_excel_csv), tr(R.string.c_todos_los_fiados_y_abonos_excel))
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_exportar_deudas))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> shareText(buildSummaryText(), tr(R.string.c_resumen_de_deudas))
                    1 -> exportClientsCsv()
                    else -> exportMovementsCsv()
                }
            }
            .show()
    }

    private fun buildSummaryText(): String {
        val now = System.currentTimeMillis()
        val s = DebtMath.summarize(profiles, now)
        val active = DebtMath.sort(profiles.filter { it.status != Status.PAID }, Sort.AMOUNT)
        return buildString {
            appendLine("📒 RESUMEN DE DEUDAS · ${fullFmt.format(Date(now))}")
            appendLine()
            appendLine("Por cobrar: ${money(s.pending)} (${s.activeCount} ${plural(s.activeCount, "cliente", "clientes")})")
            appendLine("Vencido: ${money(s.overdue)} (${s.overdueCount})")
            appendLine("Este mes: fiado ${money(s.chargedThisMonth)} · cobrado ${money(s.collectedThisMonth)}")
            appendLine()
            appendLine("⏳ ANTIGÜEDAD")
            appendLine("Hasta 30 días: ${money(s.aging[0])}")
            appendLine("31 a 60 días: ${money(s.aging[1])}")
            appendLine("61 a 90 días: ${money(s.aging[2])}")
            appendLine(tr(R.string.c_mas_de_90_dias, money(s.aging[3])))
            if (active.isNotEmpty()) {
                appendLine()
                appendLine("👥 CLIENTES")
                active.forEach { p ->
                    val tag = when (p.status) {
                        Status.OVERDUE -> " ⚠️ vencido"
                        Status.DUE_TODAY -> tr(R.string.c_vence_hoy)
                        else -> ""
                    }
                    appendLine("• ${p.debtor.nombre}: ${money(p.balance)}$tag")
                }
            }
        }.trimEnd()
    }

    private fun exportClientsCsv() {
        val now = System.currentTimeMillis()
        val header = listOf("Cliente", "Celular", "Saldo", "Estado", tr(R.string.c_fecha_de_pago_3), "Debe desde", "Días", "Total fiado", "Total abonado", tr(R.string.c_ultimo_abono))
        val rows = DebtMath.sort(profiles, Sort.AMOUNT).map { p ->
            listOf(
                p.debtor.nombre,
                p.debtor.telefono,
                num(p.balance),
                statusLabel(p),
                p.debtor.fechaCobro.takeIf { it > 0 }?.let { dateFmt.format(Date(it)) }.orEmpty(),
                p.oldestUnpaidSince?.let { dateFmt.format(Date(it)) }.orEmpty(),
                p.oldestUnpaidSince?.let { TimeUnit.MILLISECONDS.toDays(now - it).toString() }.orEmpty(),
                num(p.totalCharged),
                num(p.totalPaid),
                p.lastPayment?.let { "${dateFmt.format(Date(it.time))} ${num(abs(it.amount))}" }.orEmpty()
            )
        }
        writeAndShareCsv("deudores", tr(R.string.c_clientes_que_te_deben), header, rows)
    }

    private fun exportMovementsCsv() {
        val header = listOf("Fecha", "Cliente", "Tipo", "Concepto", "Monto", tr(R.string.c_saldo_despues))
        val rows = profiles.flatMap { p ->
            DebtMath.runningBalance(p.entries).map { r ->
                val e = r.entry
                listOf(
                    if (e.isSynthetic) "" else fullFmt.format(Date(e.time)),
                    p.debtor.nombre,
                    when { e.isSynthetic -> "Saldo anterior"; e.isPayment -> "Abono"; else -> "Fiado" },
                    e.concept,
                    num(e.amount),
                    num(r.balanceAfter)
                ) to e.time
            }
        }.sortedByDescending { it.second }.map { it.first }
        writeAndShareCsv("fiados_y_abonos", tr(R.string.c_fiados_y_abonos), header, rows)
    }

    private fun writeAndShareCsv(baseName: String, subject: String, header: List<String>, rows: List<List<String>>) {
        nexi()?.setWorking(true)
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(cacheDir, "exports").apply { mkdirs() }
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                    val out = File(dir, "${baseName}_$stamp.csv")
                    // BOM para que Excel respete tildes y la "ñ".
                    out.writeText("﻿" + (listOf(header) + rows).joinToString("\r\n") { row -> row.joinToString(",") { csv(it) } })
                    out
                }.getOrNull()
            }
            nexi()?.setWorking(false)
            if (file == null) {
                nexiWorried(tr(R.string.c_no_se_pudo_crear_el_archivo))
                return@launch
            }
            val uri = FileProvider.getUriForFile(this@DeudoresActivity, "$packageName.provider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, subject)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(Intent.createChooser(send, tr(R.string.c_exportar, subject))) }
                .onFailure { toast(tr(R.string.c_no_hay_una_app_para_abrir)) }
        }
    }

    private fun num(v: Double): String = String.format(Locale.US, "%.2f", v)

    private fun csv(value: String): String {
        // Evita inyección de fórmulas al abrir el CSV en Excel/Sheets.
        val safe = if (value.isNotEmpty() && value[0] in "=+-@\t\r" && value.toDoubleOrNull() == null) "'$value" else value
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"${safe.replace("\"", "\"\"")}\"" else safe
    }

    private fun shareText(text: String, title: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(send, title)) }
    }

    // =====================================================================
    // Panel informativo, ayuda y Nexi
    // =====================================================================

    private fun setupInfoPanel() {
        fun apply(hidden: Boolean) {
            binding.cardDeudasInfo.visibility = if (hidden) View.GONE else View.VISIBLE
            binding.tvShowDeudasInfo.visibility = if (hidden) View.VISIBLE else View.GONE
        }
        apply(prefs.getBoolean(KEY_INFO_HIDDEN, false))
        binding.btnHideDeudasInfo.setOnClickListener {
            prefs.edit().putBoolean(KEY_INFO_HIDDEN, true).apply()
            apply(true)
        }
        binding.tvShowDeudasInfo.setOnClickListener {
            prefs.edit().putBoolean(KEY_INFO_HIDDEN, false).apply()
            apply(false)
        }
    }

    private fun showHelpDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_como_funciona_el_control_de_deudas))
            .setMessage(
                tr(R.string.c_1_nuevo_fiado_escribe_a_quien) +
                    tr(R.string.c_2_cobrar_registra_cada_abono_nunca) +
                    tr(R.string.c_3_ficha_toca_un_cliente_para) +
                    tr(R.string.c_4_vencidos_si_paso_la_fecha) +
                    tr(R.string.c_la_antiguedad_cuenta_desde_el_fiado)
            )
            .setPositiveButton(tr(R.string.c_entendido), null)
            .show()
    }

    private fun nexi() = runCatching { NexiFloatingCompanionHelper.getCompanion(this) }.getOrNull()

    private fun nexiMoney(message: String) {
        nexi()?.let { it.playMoneyCelebrationAnimation(); it.showBubbleMessage(message) }
            ?: Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun nexiCelebrate(message: String) {
        nexi()?.let { it.playCelebrationAnimation(); it.showBubbleMessage(message) }
            ?: Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun nexiWorried(message: String) {
        nexi()?.let { it.playWorriedAnimation(); it.showBubbleMessage(message, durationMs = 6000L) }
            ?: Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    private fun nexiSay(message: String) {
        nexi()?.showBubbleMessage(message, durationMs = 5000L)
            ?: Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // =====================================================================
    // Utilidades
    // =====================================================================

    // El selector del sistema da acceso solo al contacto elegido: no hace falta READ_CONTACTS.
    private fun openContactPicker() {
        runCatching { pickContactLauncher.launch(Intent(Intent.ACTION_PICK, ContactsContract.CommonDataKinds.Phone.CONTENT_URI)) }
            .onFailure { toast(tr(R.string.c_no_se_pudo_abrir_tus_contactos)) }
    }

    private fun pickCalendarDate(initial: Long, onPicked: (Long) -> Unit) {
        val cal = Calendar.getInstance().apply { timeInMillis = initial }
        android.app.DatePickerDialog(this, { _, y, m, d ->
            onPicked(Calendar.getInstance().apply { set(y, m, d, 9, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis)
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun daysFromNow(days: Int): Long = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_MONTH, days)
        set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun applyBadge(view: android.widget.TextView, p: Profile, now: Long, long: Boolean) {
        val days = if (p.debtor.fechaCobro > 0) DebtMath.daysUntil(p.debtor.fechaCobro, now) else 0
        val (text, bg, fg) = when (p.status) {
            Status.PAID -> Triple("Pagado", R.drawable.bg_caja_badge_green, R.color.emerald_700)
            Status.OVERDUE -> Triple(if (long) "Vencido hace ${-days} d" else "Vencido", R.drawable.bg_caja_badge_red, R.color.red_700)
            Status.DUE_TODAY -> Triple(tr(R.string.c_vence_hoy_2), R.drawable.bg_deuda_badge_orange, R.color.orange_700)
            Status.DUE_SOON -> Triple(if (days == 1) tr(R.string.c_vence_manana) else tr(R.string.c_vence_en_d, days), R.drawable.bg_caja_badge_amber, R.color.amber_700)
            Status.ON_TIME -> Triple(tr(R.string.c_al_dia_2), R.drawable.bg_deuda_badge_purple, R.color.purple_700)
            Status.NO_DATE -> Triple("Sin fecha", R.drawable.bg_caja_badge_slate, R.color.slate_600)
        }
        view.text = text
        view.setBackgroundResource(bg)
        view.setTextColor(color(fg))
    }

    private fun statusLabel(p: Profile): String = when (p.status) {
        Status.PAID -> "Pagado"
        Status.OVERDUE -> "Vencido"
        Status.DUE_TODAY -> tr(R.string.c_vence_hoy_2)
        Status.DUE_SOON -> "Vence pronto"
        Status.ON_TIME -> tr(R.string.c_al_dia_2)
        Status.NO_DATE -> "Sin fecha"
    }

    private fun dueText(due: Long, now: Long): String {
        if (due <= 0) return tr(R.string.c_sin_fecha_de_pago)
        val days = DebtMath.daysUntil(due, now)
        val date = dayYearFmt.format(Date(due))
        return when {
            days < 0 -> tr(R.string.c_debia_pagar_el, date, relativeDays(due, now))
            days == 0 -> tr(R.string.c_paga_hoy, date)
            else -> tr(R.string.c_paga_el, date, relativeDays(due, now))
        }
    }

    private fun relativeDays(target: Long, now: Long): String {
        val days = DebtMath.daysUntil(target, now)
        return when {
            days == 0 -> "hoy"
            days == 1 -> "mañana"
            days == -1 -> "ayer"
            days > 1 -> "en $days días"
            else -> "hace ${-days} días"
        }
    }

    private fun ageShort(ms: Long): String {
        val days = TimeUnit.MILLISECONDS.toDays(ms.coerceAtLeast(0))
        return when {
            days == 0L -> "hoy"
            days == 1L -> "1 día"
            days < 60 -> "$days días"
            days < 365 -> "${days / 30} meses"
            else -> "${days / 365} ${if (days / 365 == 1L) "año" else "años"}"
        }
    }

    private fun ageLong(ms: Long): String {
        val days = TimeUnit.MILLISECONDS.toDays(ms.coerceAtLeast(0))
        return when {
            days == 0L -> "desde hoy"
            days == 1L -> "hace 1 día"
            days < 60 -> "hace $days días"
            days < 365 -> "hace ${days / 30} meses"
            else -> "hace ${days / 365} ${if (days / 365 == 1L) "año" else "años"}"
        }
    }

    private fun senderLabel(): String {
        val bp = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val type = bp.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        val owner = bp.getString("${type}_owner_name", "")?.takeIf { it.isNotBlank() }
            ?: bp.getString("business_owner_name", "")?.takeIf { it.isNotBlank() }
            ?: FirebaseAuth.getInstance().currentUser?.displayName?.takeIf { it.isNotBlank() }
        val business = bp.getString("${type}_name", "")?.takeIf { it.isNotBlank() }
            ?: bp.getString("business_name", "")?.takeIf { it.isNotBlank() }
        return owner ?: business ?: "tu negocio"
    }

    private fun isCollaborator(): Boolean =
        getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).getBoolean("is_collaborator_mode", false)

    private fun actorName(): String = runCatching {
        val user = FirebaseAuth.getInstance().currentUser ?: return@runCatching ""
        user.displayName?.trim()?.takeIf { it.isNotEmpty() }?.split(" ")?.firstOrNull()
            ?: user.email?.substringBefore("@").orEmpty()
    }.getOrDefault("").take(40)

    private fun initialOf(name: String): String = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"

    private fun tintAvatar(view: android.widget.TextView, name: String) {
        val (bg, fg) = AVATAR_COLORS[abs(name.trim().lowercase().hashCode()) % AVATAR_COLORS.size]
        view.backgroundTintList = ColorStateList.valueOf(Color.parseColor(bg))
        view.setTextColor(Color.parseColor(fg))
    }

    private fun money(value: Double): String =
        "${CurrencyManager.getSymbol(this).trim()} ${CurrencyManager.formatNumberGrouped(value)}"

    private fun moneyWithPct(value: Double, total: Double): String =
        if (total <= 0 || value <= 0.004) money(value) else "${money(value)}  ·  ${Math.round(value * 100 / total)}%"

    private fun plural(n: Int, one: String, many: String) = if (n == 1) one else many

    private fun color(res: Int): Int = ContextCompat.getColor(this, res)

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    // =====================================================================
    // Lista
    // =====================================================================

    inner class DeudoresAdapter(
        private val onOpen: (Profile) -> Unit,
        private val onPay: (Profile) -> Unit,
        private val onWhatsApp: (Profile) -> Unit
    ) : RecyclerView.Adapter<DeudoresAdapter.ViewHolder>() {

        private var list: List<Profile> = emptyList()

        @android.annotation.SuppressLint("NotifyDataSetChanged")
        fun submitList(newList: List<Profile>) {
            list = newList
            notifyDataSetChanged()
        }

        inner class ViewHolder(val b: ItemDeudorBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
            ViewHolder(ItemDeudorBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val p = list[position]
            val d = p.debtor
            val b = holder.b
            val now = System.currentTimeMillis()
            b.tvDeudorNombre.text = d.nombre.ifBlank { "Sin nombre" }
            b.tvDeudorInicial.text = initialOf(d.nombre)
            tintAvatar(b.tvDeudorInicial, d.nombre)
            b.tvDeudorMonto.text = money(p.balance)
            b.tvDeudorMonto.setTextColor(color(if (p.status == Status.OVERDUE) R.color.red_700 else if (p.status == Status.PAID) R.color.emerald_700 else R.color.slate_900))
            applyBadge(b.tvStatusBadge, p, now, long = true)

            b.tvDeudorDetalle.text = buildString {
                if (p.status == Status.PAID) {
                    append(tr(R.string.c_pago_todo))
                    p.lastPayment?.let { append(" · ${dayFmt.format(Date(it.time))}") }
                } else {
                    p.oldestUnpaidSince?.let { append("Debe hace ${ageShort(now - it)}") }
                    p.lastPayment?.let { append(if (isEmpty()) "" else " · ").append("abonó ${dayFmt.format(Date(it.time))}") }
                    if (isEmpty()) append(d.telefono.ifBlank { "Sin celular" })
                }
            }
            b.tvFechaCobro.text = if (p.status == Status.PAID) "Total abonado: ${money(p.totalPaid)}" else dueText(d.fechaCobro, now)
            b.tvFechaCobro.setTextColor(color(if (p.status == Status.OVERDUE) R.color.red_600 else R.color.slate_500))

            val payable = p.status != Status.PAID
            b.btnPagarDeuda.visibility = if (payable) View.VISIBLE else View.GONE
            b.btnCobrarWhatsApp.visibility = if (payable) View.VISIBLE else View.GONE
            b.btnCobrarWhatsApp.alpha = if (d.telefono.isBlank()) 0.4f else 1f
            b.root.setOnClickListener { onOpen(p) }
            b.btnPagarDeuda.setOnClickListener { onPay(p) }
            b.btnCobrarWhatsApp.setOnClickListener { onWhatsApp(p) }
        }

        override fun getItemCount() = list.size
    }

    // =====================================================================
    // Sincronización (indicador del encabezado)
    // =====================================================================

    private fun setupNetworkMonitoring() {
        val connectivityManager = getSystemService(CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val networkRequest = android.net.NetworkRequest.Builder()
            .addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) {
                runOnUiThread { isNetworkAvailable = true; updateSyncIconState() }
            }
            override fun onLost(network: android.net.Network) {
                runOnUiThread { isNetworkAvailable = false; updateSyncIconState() }
            }
        }
        runCatching { connectivityManager.registerNetworkCallback(networkRequest, callback) }
            .onSuccess { networkCallback = callback }
        val caps = connectivityManager.getNetworkCapabilities(connectivityManager.activeNetwork)
        isNetworkAvailable = caps?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    }

    private fun setupSyncIndicator() {
        if (isGuestUser()) {
            binding.btnSyncIndicator.visibility = View.GONE
            return
        }
        database.debtorDao().getUnsyncedDebtorsCount().observe(this) { count ->
            lastUnsyncedCount = count ?: 0
            updateSyncIconState()
        }
        androidx.work.WorkManager.getInstance(this).getWorkInfosForUniqueWorkLiveData("offline_sync")
            .observe(this) { infoList ->
                val isSyncing = infoList != null && infoList.any { it.state == androidx.work.WorkInfo.State.RUNNING || it.state == androidx.work.WorkInfo.State.ENQUEUED }
                updateSyncIconState(isSyncing)
            }
        binding.btnSyncIndicator.setOnClickListener {
            val networkStatus = if (isNetworkAvailable) "📡 Conectado" else "📵 Sin Internet"
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_sincronizacion))
                .setMessage(tr(R.string.c_estado_red_deseas_forzar_la_subida, syncStatusText, networkStatus))
                .setPositiveButton(tr(R.string.c_sincronizar_todo)) { _, _ -> forceFullUpload() }
                .setNegativeButton(tr(R.string.c_cerrar), null).show()
        }
    }

    private fun updateSyncIconState(isSyncing: Boolean = currentIsSyncing) {
        if (isGuestUser()) {
            binding.btnSyncIndicator.visibility = View.GONE
            return
        }
        currentIsSyncing = isSyncing
        val tint: Int
        val animation: android.view.animation.Animation?
        val iconRes: Int
        when {
            isSyncing && isNetworkAvailable -> {
                syncStatusText = "Sincronizando..."
                tint = Color.WHITE
                iconRes = android.R.drawable.stat_notify_sync
                animation = android.view.animation.RotateAnimation(0f, 360f, android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f, android.view.animation.Animation.RELATIVE_TO_SELF, 0.5f).apply {
                    duration = 1000
                    repeatCount = android.view.animation.Animation.INFINITE
                    interpolator = android.view.animation.LinearInterpolator()
                }
            }
            !isNetworkAvailable -> {
                syncStatusText = if (lastUnsyncedCount > 0) "Sin internet ($lastUnsyncedCount pendientes)" else tr(R.string.c_sin_conexion_modo_local)
                tint = Color.parseColor("#FFCDD2")
                iconRes = android.R.drawable.ic_menu_upload
                animation = null
            }
            lastUnsyncedCount > 0 -> {
                syncStatusText = "Hay $lastUnsyncedCount cambios pendientes"
                tint = Color.parseColor("#FFF9C4")
                iconRes = android.R.drawable.stat_notify_sync
                animation = null
            }
            else -> {
                syncStatusText = "Todo sincronizado"
                tint = Color.WHITE
                iconRes = R.drawable.ic_cloud_backup_24
                animation = null
            }
        }
        binding.btnSyncIndicator.apply {
            setImageResource(iconRes)
            setColorFilter(tint)
            clearAnimation()
            if (animation != null) startAnimation(animation)
        }
    }

    private fun forceFullUpload() {
        toast(tr(R.string.c_iniciando_subida_forzada))
        SyncManager(this).uploadAllLocalToCloud {
            toast(tr(R.string.c_sincronizacion_finalizada))
            updateSyncIconState()
        }
    }

    companion object {
        private const val PREFS = "deudas_prefs"
        private const val KEY_INFO_HIDDEN = "deudas_info_hidden"
        private const val KEY_SORT = "deudas_sort"
        private const val HISTORY_PREVIEW = 8
        private const val STATEMENT_LIMIT = 40
        private const val MAX_AMOUNT = 1_000_000_000.0

        private val AVATAR_COLORS = listOf(
            "#FEE2E2" to "#B91C1C", "#FFEDD5" to "#C2410C", "#FEF3C7" to "#B45309", "#DCFCE7" to "#15803D",
            "#DBEAFE" to "#1D4ED8", "#EDE9FE" to "#6D28D9", "#FAE8FF" to "#A21CAF", "#CCFBF1" to "#0F766E"
        )
    }
}
