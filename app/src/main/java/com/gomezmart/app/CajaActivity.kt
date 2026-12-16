package com.gomezmart.app

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.cash.CashRegisterMath
import com.gomezmart.app.cash.CashRegisterMath.Balance
import com.gomezmart.app.cash.CashRegisterMath.Movement
import com.gomezmart.app.cash.CashRegisterMath.Summary
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.CashSessionEntity
import com.gomezmart.app.data.ExpenseEntity
import com.gomezmart.app.data.SaleEntity
import com.gomezmart.app.databinding.ActivityCajaBinding
import com.gomezmart.app.databinding.BottomSheetCajaCloseBinding
import com.gomezmart.app.databinding.BottomSheetCajaHistoryBinding
import com.gomezmart.app.databinding.BottomSheetCajaMovementBinding
import com.gomezmart.app.databinding.ItemCajaDenominationBinding
import com.gomezmart.app.databinding.ItemCajaHistoryBinding
import com.gomezmart.app.databinding.ItemCajaMovementBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.NexiFloatingCompanionHelper
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import com.gomezmart.app.util.tr

/**
 * Control de caja: apertura con base, resumen en vivo del efectivo esperado, ventas por método,
 * ingresos/egresos/retiros manuales, cierre con conteo por billetes y monedas, historial y exportación.
 *
 * Compatibilidad: usa la misma tabla `cash_sessions` y colección `users/{uid}/cash_sessions`.
 * Los cierres antiguos (sin `expectedCash`) se recalculan al mostrarse.
 */
class CajaActivity : BaseActivity() {

    private lateinit var binding: ActivityCajaBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }

    private var currentSession: CashSessionEntity? = null
    private var currentSummary: Summary? = null
    private var allSales: List<SaleEntity> = emptyList()
    private var allExpenses: List<ExpenseEntity> = emptyList()
    private var closedSessions: List<CashSessionEntity> = emptyList()
    private var showAllMovements = false
    private var isBusy = false

    private val esLocale = Locale("es", "PE")
    private val timeFmt = SimpleDateFormat("HH:mm", esLocale)
    private val dayFmt = SimpleDateFormat("EEE d MMM", esLocale)
    private val fullFmt = SimpleDateFormat("dd/MM/yyyy HH:mm", esLocale)

    // Sync state
    private var isNetworkAvailable = false
    private var lastUnsyncedCount = 0
    private var currentIsSyncing = false
    private var syncStatusText = "Conectado"
    private var syncEventsJob: kotlinx.coroutines.Job? = null
    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null

    private val tickHandler = Handler(Looper.getMainLooper())
    private val tickRunnable = object : Runnable {
        override fun run() {
            currentSession?.let { binding.tvHeroStat3Value.text = durationText(System.currentTimeMillis() - it.startTime) }
            tickHandler.postDelayed(this, 60_000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCajaBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.headerCaja, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.layoutCajaBottomBar, applyTop = false, applyBottom = true)

        binding.btnBackCaja.setOnClickListener { finish() }
        binding.btnHelpCaja.setOnClickListener { showHelpDialog() }
        binding.btnHistoryCaja.setOnClickListener { showHistorySheet() }
        binding.btnVerHistorialCaja.setOnClickListener { showHistorySheet() }
        binding.tilCajaMonto.prefixText = CurrencyManager.getPrefix(this)
        binding.btnAbrirCaja.setOnClickListener { openCaja() }
        binding.btnCajaIngreso.setOnClickListener { showMovementSheet(CashRegisterMath.TYPE_IN) }
        binding.btnCajaEgreso.setOnClickListener { showMovementSheet(CashRegisterMath.TYPE_OUT) }
        binding.btnCajaRetiro.setOnClickListener { showMovementSheet(CashRegisterMath.TYPE_WITHDRAWAL) }
        binding.btnCerrarCaja.setOnClickListener { currentSession?.let { showCloseSheet(it) } }
        binding.btnShareParcial.setOnClickListener { shareCurrentReport() }
        binding.btnMasMovimientos.setOnClickListener {
            showAllMovements = !showAllMovements
            currentSession?.let { renderMovements(it) }
        }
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
                if (ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.CASH ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.SALES ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.EXPENSES ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.UPLOAD_COMPLETED
                ) {
                    refresh()
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        tickHandler.removeCallbacks(tickRunnable)
        tickHandler.postDelayed(tickRunnable, 60_000L)
        if (::binding.isInitialized) refresh()
    }

    override fun onPause() {
        super.onPause()
        tickHandler.removeCallbacks(tickRunnable)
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
        super.onDestroy()
    }

    // =====================================================================
    // Carga y pintado
    // =====================================================================

    private fun refresh() {
        lifecycleScope.launch {
            val (session, sales, expenses, closed) = withContext(Dispatchers.IO) {
                val dao = database.cashDao()
                val open = dao.getOpenSession()?.takeIf { !it.isDeleted }
                val sessions = dao.getAllSessions().filter { !it.isOpen && !it.isDeleted }
                Quad(open, database.saleDao().allSales, database.expenseDao().getAllExpenses(), sessions)
            }
            allSales = sales
            allExpenses = expenses
            closedSessions = closed
            currentSession = session
            if (session == null) renderClosed() else renderOpen(session)
        }
    }

    private data class Quad(
        val session: CashSessionEntity?,
        val sales: List<SaleEntity>,
        val expenses: List<ExpenseEntity>,
        val closed: List<CashSessionEntity>
    )

    private fun renderClosed() {
        currentSummary = null
        binding.layoutCajaCerrada.visibility = View.VISIBLE
        binding.layoutCajaAbierta.visibility = View.GONE
        binding.layoutCajaBottomBar.visibility = View.GONE
        binding.tvCajaStatus.text = tr(R.string.c_cerrada)
        binding.tvCajaStatus.setBackgroundResource(R.drawable.bg_caja_status_pill)
        binding.tvCajaInfo.text = tr(R.string.c_abre_la_caja_con_el_sencillo)

        val last = closedSessions.firstOrNull()
        if (last == null) {
            binding.tvCajaSubtitle.text = tr(R.string.c_abre_un_turno_para_empezar_a)
            binding.tvHeroLabel.text = tr(R.string.c_tu_caja_esta_lista)
            binding.tvHeroAmount.text = tr(R.string.c_empecemos)
            binding.layoutHeroStats.visibility = View.GONE
        } else {
            val counted = last.actualAmount ?: 0.0
            val diff = counted - expectedOf(last)
            binding.tvCajaSubtitle.text = tr(R.string.c_ultimo_cierre_a_las, dayFmt.format(Date(last.endTime ?: last.startTime)), timeFmt.format(Date(last.endTime ?: last.startTime)))
            binding.tvHeroLabel.text = tr(R.string.c_efectivo_contado_en_el_ultimo_cierre)
            binding.tvHeroAmount.text = money(counted)
            binding.layoutHeroStats.visibility = View.VISIBLE
            binding.tvHeroStat1Value.text = money(last.totalSales)
            binding.tvHeroStat1Label.text = "Ventas"
            binding.tvHeroStat2Value.text = balanceShort(diff)
            binding.tvHeroStat2Label.text = tr(R.string.c_resultado)
            binding.tvHeroStat3Value.text = durationText((last.endTime ?: last.startTime) - last.startTime)
            binding.tvHeroStat3Label.text = tr(R.string.c_duro)
        }

        // Base sugerida: lo que se dejó en el último cierre.
        val suggested = last?.nextFloat
        if (binding.etCajaMonto.text.isNullOrBlank() && suggested != null && suggested > 0) {
            binding.etCajaMonto.setText(CurrencyManager.formatNumber(suggested))
        }
        renderBaseChips(last)
        renderRecentCloses()
    }

    private fun renderBaseChips(last: CashSessionEntity?) {
        val group = binding.chipGroupBase
        group.removeAllViews()
        val options = linkedMapOf<String, Double>()
        options["Sin sencillo"] = 0.0
        last?.nextFloat?.takeIf { it > 0 }?.let { options["Lo que dejaste · ${money(it)}"] = it }
        last?.initialAmount?.takeIf { it > 0 && it != last.nextFloat }?.let { options["Base anterior · ${money(it)}"] = it }
        options.forEach { (label, value) ->
            group.addView(Chip(this).apply {
                text = label
                isCheckable = false
                setOnClickListener {
                    binding.etCajaMonto.setText(if (value == 0.0) "0" else CurrencyManager.formatNumber(value))
                    binding.etCajaMonto.setSelection(binding.etCajaMonto.text?.length ?: 0)
                }
            })
        }
    }

    private fun renderRecentCloses() {
        val container = binding.layoutRecentCloses
        container.removeAllViews()
        val recent = closedSessions.take(3)
        binding.tvRecentEmpty.visibility = if (recent.isEmpty()) View.VISIBLE else View.GONE
        binding.btnVerHistorialCaja.visibility = if (closedSessions.isEmpty()) View.GONE else View.VISIBLE
        recent.forEach { container.addView(buildHistoryItem(container, it)) }
    }

    private fun renderOpen(session: CashSessionEntity) {
        val summary = CashRegisterMath.summarize(session, allSales, allExpenses)
        currentSummary = summary

        binding.layoutCajaCerrada.visibility = View.GONE
        binding.layoutCajaAbierta.visibility = View.VISIBLE
        binding.layoutCajaBottomBar.visibility = View.VISIBLE
        binding.tvCajaStatus.text = tr(R.string.c_abierta)
        binding.tvCajaStatus.setBackgroundResource(R.drawable.bg_caja_status_pill_open)
        binding.tvCajaInfo.text = tr(R.string.c_usa_ingreso_cuando_entra_efectivo_que)

        val who = session.openedBy.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        binding.tvCajaSubtitle.text = tr(R.string.c_abierta_desde_las_del, timeFmt.format(Date(session.startTime)), dayFmt.format(Date(session.startTime)), who)
        binding.tvHeroLabel.text = tr(R.string.c_efectivo_que_debe_haber_en_caja)
        binding.tvHeroAmount.text = money(summary.expectedCash)
        binding.layoutHeroStats.visibility = View.VISIBLE
        binding.tvHeroStat1Value.text = money(summary.totalSales)
        binding.tvHeroStat1Label.text = "Ventas"
        binding.tvHeroStat2Value.text = summary.ticketCount.toString()
        binding.tvHeroStat2Label.text = if (summary.ticketCount == 1) "Ticket" else "Tickets"
        binding.tvHeroStat3Value.text = durationText(System.currentTimeMillis() - session.startTime)
        binding.tvHeroStat3Label.text = tr(R.string.c_turno)

        binding.tvCajaBase.text = money(summary.initialAmount)
        binding.tvCajaVentasEfectivo.text = "+ ${money(summary.cashSales)}"
        binding.tvCajaIngresos.text = "+ ${money(summary.manualIn)}"
        binding.tvCajaGastosLabel.text = if (summary.expenseCount > 0) "Gastos pagados (${summary.expenseCount})" else "Gastos pagados"
        binding.tvCajaGastos.text = "− ${money(summary.expenses)}"
        binding.tvCajaEgresos.text = "− ${money(summary.manualOut)}"
        binding.tvCajaEsperado.text = money(summary.expectedCash)
        binding.tvCajaEsperado.setTextColor(color(if (summary.expectedCash < 0) R.color.red_600 else R.color.purple_700))

        binding.tvVentasTotal.text = money(summary.totalSales)
        binding.tvVentasTickets.text = if (summary.ticketCount > 0)
            "${summary.ticketCount} ${if (summary.ticketCount == 1) "ticket" else "tickets"} · prom. ${money(summary.averageTicket)}"
        else "Sin ventas todavía"
        binding.tvCajaEfectivoMetodo.text = moneyWithPct(summary.cashSales, summary.totalSales)
        binding.tvCajaDigital.text = moneyWithPct(summary.digitalSales, summary.totalSales)
        binding.tvCajaTarjeta.text = moneyWithPct(summary.cardSales, summary.totalSales)
        binding.rowCajaOtros.visibility = if (summary.otherSales > 0) View.VISIBLE else View.GONE
        binding.tvCajaOtros.text = moneyWithPct(summary.otherSales, summary.totalSales)
        setBarWeight(binding.barCash, summary.cashSales)
        setBarWeight(binding.barDigital, summary.digitalSales)
        setBarWeight(binding.barCard, summary.cardSales)
        setBarWeight(binding.barOther, summary.otherSales)
        binding.layoutVentasBar.weightSum = summary.totalSales.toFloat().takeIf { it > 0f } ?: 1f

        renderMovements(session)
    }

    private fun setBarWeight(view: View, value: Double) {
        val lp = view.layoutParams as LinearLayout.LayoutParams
        lp.weight = value.toFloat().coerceAtLeast(0f)
        view.layoutParams = lp
    }

    // ---------------------------------------------------------------- Línea de tiempo

    private data class TimelineItem(
        val time: Long,
        val icon: String,
        val iconBg: Int,
        val title: String,
        val subtitle: String,
        val amount: String,
        val amountColor: Int,
        val movementId: String? = null
    )

    private fun buildTimeline(session: CashSessionEntity): List<TimelineItem> {
        val items = mutableListOf<TimelineItem>()
        items += TimelineItem(
            session.startTime, "▶", R.drawable.bg_caja_circle_slate, "Apertura de caja",
            "${timeFmt.format(Date(session.startTime))}${session.openedBy.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}",
            money(session.initialAmount), R.color.slate_700
        )
        CashRegisterMath.salesInWindow(session, allSales)
            .groupBy { it.transactionId.ifBlank { it.id } }
            .values.forEach { lines ->
                val first = lines.first()
                val total = lines.sumOf { it.total }
                val units = lines.sumOf { it.cantidad }
                val title = if (lines.size == 1) "${first.nombreProducto.ifBlank { "Venta" }}${if (first.cantidad > 1) " ×${first.cantidad}" else ""}"
                else "Venta · $units productos"
                val method = methodLabel(first.paymentMethod)
                val isCash = first.paymentMethod.isBlank() || first.paymentMethod.equals(CashRegisterMath.METHOD_CASH, true)
                items += TimelineItem(
                    lines.maxOf { it.timestamp }, "🛒",
                    if (isCash) R.drawable.bg_caja_circle_green else R.drawable.bg_caja_circle_purple,
                    title,
                    "${timeFmt.format(Date(first.timestamp))} · $method${if (isCash) "" else " · no entra al cajón"}",
                    "+ ${money(total)}",
                    if (isCash) R.color.emerald_600 else R.color.slate_500
                )
            }
        CashRegisterMath.expensesInWindow(session, allExpenses).forEach { e ->
            items += TimelineItem(
                e.fecha, "🧾", R.drawable.bg_caja_circle_amber,
                e.concepto.ifBlank { e.categoria.ifBlank { "Gasto" } },
                "${timeFmt.format(Date(e.fecha))} · Gasto registrado",
                "− ${money(e.monto)}", R.color.red_600
            )
        }
        CashRegisterMath.parseMovements(session.movementsJson).forEach { m ->
            val (icon, bg, label) = when (m.type) {
                CashRegisterMath.TYPE_IN -> Triple("+", R.drawable.bg_caja_circle_green, "Ingreso")
                CashRegisterMath.TYPE_WITHDRAWAL -> Triple("↗", R.drawable.bg_caja_circle_purple, "Retiro")
                else -> Triple("−", R.drawable.bg_caja_circle_red, "Egreso")
            }
            items += TimelineItem(
                m.time, icon, bg,
                m.note.ifBlank { label },
                "${timeFmt.format(Date(m.time))} · $label${m.by.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()}",
                "${if (m.isIncome) "+" else "−"} ${money(m.amount)}",
                if (m.isIncome) R.color.emerald_600 else R.color.red_600,
                movementId = m.id
            )
        }
        return items.sortedByDescending { it.time }
    }

    private fun renderMovements(session: CashSessionEntity) {
        val timeline = buildTimeline(session)
        val container = binding.layoutMovimientos
        container.removeAllViews()
        val visible = if (showAllMovements) timeline else timeline.take(MOVEMENTS_PREVIEW)
        visible.forEach { item ->
            val row = ItemCajaMovementBinding.inflate(layoutInflater, container, false)
            row.tvMovIcon.text = item.icon
            row.tvMovIcon.setBackgroundResource(item.iconBg)
            row.tvMovTitle.text = item.title
            row.tvMovSubtitle.text = item.subtitle
            row.tvMovAmount.text = item.amount
            row.tvMovAmount.setTextColor(color(item.amountColor))
            item.movementId?.let { id ->
                row.root.setOnLongClickListener { confirmDeleteMovement(id); true }
            }
            container.addView(row.root)
        }
        binding.tvMovimientosTitle.text = tr(R.string.c_movimientos_del_turno, timeline.size)
        binding.btnMasMovimientos.visibility = if (timeline.size > MOVEMENTS_PREVIEW) View.VISIBLE else View.GONE
        binding.btnMasMovimientos.text = if (showAllMovements) "Ver menos" else "Ver todos (${timeline.size})"
    }

    // =====================================================================
    // Apertura
    // =====================================================================

    private fun openCaja() {
        if (isBusy) return
        val raw = binding.etCajaMonto.text?.toString().orEmpty()
        val monto = if (raw.isBlank()) 0.0 else CurrencyManager.parseAmount(raw)
        if (!monto.isFinite() || monto < 0 || monto > MAX_AMOUNT) {
            binding.tilCajaMonto.error = tr(R.string.c_escribe_un_monto_valido)
            return
        }
        binding.tilCajaMonto.error = null
        isBusy = true
        binding.btnAbrirCaja.isEnabled = false
        lifecycleScope.launch {
            val opened = withContext(Dispatchers.IO) {
                val dao = database.cashDao()
                // Evita dos turnos abiertos (doble toque o apertura desde otro dispositivo ya sincronizada).
                dao.getOpenSession()?.takeIf { !it.isDeleted }?.let { return@withContext null }
                val now = System.currentTimeMillis()
                dao.insert(
                    CashSessionEntity(
                        startTime = now,
                        initialAmount = CashRegisterMath.roundMoney(monto),
                        openedBy = actorName(),
                        updatedAt = now,
                        isSynced = false
                    )
                )
                dao.getOpenSession()?.also { SyncManager(this@CajaActivity).syncCashSessionToCloud(it) }
            }
            SyncManager(this@CajaActivity).scheduleOfflineSync()
            isBusy = false
            binding.btnAbrirCaja.isEnabled = true
            if (opened == null) {
                Toast.makeText(this@CajaActivity, tr(R.string.c_ya_hay_una_caja_abierta), Toast.LENGTH_SHORT).show()
            } else {
                binding.etCajaMonto.text?.clear()
                nexiMoney("¡Caja abierta! Empiezas con ${money(opened.initialAmount)} 💰")
            }
            refresh()
        }
    }

    // =====================================================================
    // Ingresos, egresos y retiros
    // =====================================================================

    private fun showMovementSheet(initialType: String) {
        val session = currentSession ?: return
        val dialog = BottomSheetDialog(this)
        val sheet = BottomSheetCajaMovementBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        sheet.tilMovAmount.prefixText = CurrencyManager.getPrefix(this)

        var type = initialType
        fun applyType() {
            val (title, hint, button, reasons) = when (type) {
                CashRegisterMath.TYPE_IN -> Quad4(
                    "Registrar ingreso", "Efectivo que entra al cajón y no es una venta (ej. sencillo que trajiste).",
                    "Guardar ingreso", listOf("Sencillo para cambio", "Aporte del dueño", "Cobro de deuda", "Devolución")
                )
                CashRegisterMath.TYPE_WITHDRAWAL -> Quad4(
                    "Registrar retiro", "Dinero que sacas para depositar o guardar. No es un gasto del negocio.",
                    "Guardar retiro", listOf("Depósito al banco", "Retiro del dueño", "Caja fuerte", "Pago de préstamo")
                )
                else -> Quad4(
                    "Registrar egreso", "Pago hecho con efectivo del cajón (proveedor, pasaje, compra menor).",
                    "Guardar egreso", listOf("Pago a proveedor", "Movilidad", "Compra menor", "Adelanto a personal")
                )
            }
            sheet.tvMovSheetTitle.text = title
            sheet.tvMovTypeHint.text = hint
            sheet.btnSaveMovement.text = button
            sheet.btnSaveMovement.backgroundTintList = ContextCompat.getColorStateList(
                this,
                when (type) {
                    CashRegisterMath.TYPE_IN -> R.color.emerald_600
                    CashRegisterMath.TYPE_WITHDRAWAL -> R.color.purple_600
                    else -> R.color.red_600
                }
            )
            sheet.cbAlsoExpense.visibility = if (type == CashRegisterMath.TYPE_OUT) View.VISIBLE else View.GONE
            sheet.chipGroupReasons.removeAllViews()
            reasons.forEach { reason ->
                sheet.chipGroupReasons.addView(Chip(this).apply {
                    text = reason
                    isCheckable = true
                    setOnClickListener { sheet.etMovNote.setText(reason); sheet.etMovNote.setSelection(reason.length) }
                })
            }
        }
        sheet.toggleMovType.check(
            when (initialType) {
                CashRegisterMath.TYPE_IN -> R.id.btnTypeIn
                CashRegisterMath.TYPE_WITHDRAWAL -> R.id.btnTypeWithdraw
                else -> R.id.btnTypeOut
            }
        )
        applyType()
        sheet.toggleMovType.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            type = when (checkedId) {
                R.id.btnTypeIn -> CashRegisterMath.TYPE_IN
                R.id.btnTypeWithdraw -> CashRegisterMath.TYPE_WITHDRAWAL
                else -> CashRegisterMath.TYPE_OUT
            }
            applyType()
        }

        sheet.btnSaveMovement.setOnClickListener {
            val amount = CurrencyManager.parseAmount(sheet.etMovAmount.text?.toString())
            if (!amount.isFinite() || amount <= 0 || amount > MAX_AMOUNT) {
                sheet.tilMovAmount.error = tr(R.string.c_escribe_un_monto_mayor_a_0)
                return@setOnClickListener
            }
            sheet.tilMovAmount.error = null
            val note = sheet.etMovNote.text?.toString()?.trim().orEmpty()
            val alsoExpense = type == CashRegisterMath.TYPE_OUT && sheet.cbAlsoExpense.isChecked
            val expected = currentSummary?.expectedCash ?: 0.0
            val save = {
                dialog.dismiss()
                saveMovement(session.id, Movement(type = type, amount = CashRegisterMath.roundMoney(amount), note = note, by = actorName()), alsoExpense)
            }
            if (type != CashRegisterMath.TYPE_IN && amount > expected + 0.004) {
                MaterialAlertDialogBuilder(this)
                    .setTitle(tr(R.string.c_seguro))
                    .setMessage(tr(R.string.c_segun_el_sistema_solo_deberia_haber, money(expected), money(amount)))
                    .setPositiveButton(tr(R.string.c_guardar_igual)) { _, _ -> save() }
                    .setNegativeButton(tr(R.string.c_revisar), null)
                    .show()
            } else save()
        }
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
        sheet.etMovAmount.requestFocus()
    }

    private data class Quad4(val a: String, val b: String, val c: String, val d: List<String>)

    private fun saveMovement(sessionId: Int, movement: Movement, alsoExpense: Boolean) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                val dao = database.cashDao()
                val fresh = dao.getSessionById(sessionId)?.takeIf { it.isOpen && !it.isDeleted } ?: return@withContext false
                if (alsoExpense) {
                    // Se guarda solo como gasto: la caja ya descuenta los gastos pagados del turno.
                    val expense = ExpenseEntity(
                        concepto = movement.note.ifBlank { "Egreso de caja" },
                        monto = movement.amount,
                        categoria = "Caja",
                        fecha = movement.time,
                        isPaid = true,
                        businessSystem = "PRODUCTS"
                    )
                    database.expenseDao().insert(expense)
                    SyncManager(this@CajaActivity).syncExpenseToCloud(expense)
                } else {
                    val list = CashRegisterMath.parseMovements(fresh.movementsJson) + movement
                    val updated = fresh.copy(
                        movementsJson = CashRegisterMath.movementsToJson(list),
                        updatedAt = System.currentTimeMillis(),
                        isSynced = false
                    )
                    dao.update(updated)
                    SyncManager(this@CajaActivity).syncCashSessionToCloud(updated)
                }
                true
            }
            SyncManager(this@CajaActivity).scheduleOfflineSync()
            if (!ok) {
                Toast.makeText(this@CajaActivity, tr(R.string.c_la_caja_ya_no_esta_abierta), Toast.LENGTH_SHORT).show()
            } else when (movement.type) {
                CashRegisterMath.TYPE_IN -> nexiMoney("Ingreso de ${money(movement.amount)} anotado ✅")
                CashRegisterMath.TYPE_WITHDRAWAL -> nexiSay("Retiro de ${money(movement.amount)} anotado. ¡Buen control! 🏦")
                else -> nexiSay("Egreso de ${money(movement.amount)} anotado 📝")
            }
            refresh()
        }
    }

    private fun confirmDeleteMovement(movementId: String) {
        val session = currentSession ?: return
        val movement = CashRegisterMath.parseMovements(session.movementsJson).firstOrNull { it.id == movementId } ?: return
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_anular_movimiento))
            .setMessage(tr(R.string.c_anular_por_el_efectivo_esperado_se, movement.note.ifBlank { "este movimiento" }, money(movement.amount)))
            .setPositiveButton(tr(R.string.c_anular)) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        val dao = database.cashDao()
                        val fresh = dao.getSessionById(session.id)?.takeIf { it.isOpen } ?: return@withContext
                        val list = CashRegisterMath.parseMovements(fresh.movementsJson).filterNot { it.id == movementId }
                        val updated = fresh.copy(
                            movementsJson = CashRegisterMath.movementsToJson(list),
                            updatedAt = System.currentTimeMillis(),
                            isSynced = false
                        )
                        dao.update(updated)
                        SyncManager(this@CajaActivity).syncCashSessionToCloud(updated)
                    }
                    SyncManager(this@CajaActivity).scheduleOfflineSync()
                    refresh()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    // =====================================================================
    // Cierre
    // =====================================================================

    private fun showCloseSheet(session: CashSessionEntity) {
        val summary = CashRegisterMath.summarize(session, allSales, allExpenses)
        val expected = summary.expectedCash
        val dialog = BottomSheetDialog(this)
        val sheet = BottomSheetCajaCloseBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)
        val prefix = CurrencyManager.getPrefix(this)
        sheet.tilTotalContado.prefixText = prefix
        sheet.tilNextFloat.prefixText = prefix
        sheet.tvCloseExpected.text = money(expected)

        val denominations = CashRegisterMath.denominationsFor(CurrencyManager.getCurrency(this).code)
        val counts = linkedMapOf<String, Int>()
        val subtotalViews = mutableMapOf<String, TextView>()
        var denomMode = denominations.isNotEmpty() && prefs.getBoolean(KEY_COUNT_BY_DENOM, true)

        fun counted(): Double = if (denomMode) CashRegisterMath.countTotal(counts)
        else CurrencyManager.parseAmount(sheet.etTotalContado.text?.toString())

        fun updateResult() {
            val total = counted()
            val diff = CashRegisterMath.roundMoney(total - expected)
            sheet.tvCloseCounted.text = money(total)
            val (bg, stroke, fg, label) = when (CashRegisterMath.balanceOf(diff)) {
                Balance.EXACT -> Quad4b(R.color.emerald_50, R.color.emerald_200, R.color.emerald_700, "✅ Caja cuadrada")
                Balance.OVER -> Quad4b(R.color.amber_50, R.color.orange_200, R.color.amber_700, "⬆ Sobra")
                Balance.SHORT -> Quad4b(R.color.red_50, R.color.red_200, R.color.red_700, "⬇ Falta")
            }
            sheet.cardCloseResult.setCardBackgroundColor(color(bg))
            sheet.cardCloseResult.strokeColor = color(stroke)
            sheet.tvCloseStatus.text = label
            sheet.tvCloseStatus.setTextColor(color(fg))
            sheet.tvCloseDiff.text = if (abs(diff) < 0.005) money(0.0) else "${if (diff > 0) "+" else "−"} ${money(abs(diff))}"
            sheet.tvCloseDiff.setTextColor(color(fg))
            val next = sheet.etNextFloat.text?.toString().orEmpty()
            sheet.tilNextFloat.error = null
            sheet.tilNextFloat.helperText = if (next.isBlank()) "Se propondrá como base al abrir la próxima caja."
            else {
                val keep = CurrencyManager.parseAmount(next)
                if (keep > total + 0.004) null.also { sheet.tilNextFloat.error = tr(R.string.c_no_puedes_dejar_mas_de_lo) }
                else "Retiras ${money(total - keep)} del cajón."
            }
        }

        // Filas de billetes y monedas
        var lastWasCoin: Boolean? = null
        denominations.forEach { d ->
            if (lastWasCoin != d.isCoin) {
                sheet.layoutDenominations.addView(TextView(this).apply {
                    text = if (d.isCoin) "MONEDAS" else "BILLETES"
                    setTextColor(color(R.color.slate_500))
                    textSize = 11f
                    letterSpacing = 0.08f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, dp(if (lastWasCoin == null) 4 else 14), 0, dp(4))
                })
                lastWasCoin = d.isCoin
            }
            val row = ItemCajaDenominationBinding.inflate(layoutInflater, sheet.layoutDenominations, false)
            row.tvDenomLabel.text = "${if (d.isCoin) "🪙" else "💵"} ${money(d.value)}"
            subtotalViews[d.key] = row.tvDenomSubtotal
            fun setQty(q: Int, fromText: Boolean = false) {
                val qty = q.coerceIn(0, 99_999)
                if (qty == 0) counts.remove(d.key) else counts[d.key] = qty
                if (!fromText) {
                    row.etDenomQty.setText(if (qty == 0) "" else qty.toString())
                    row.etDenomQty.setSelection(row.etDenomQty.text.length)
                }
                row.tvDenomSubtotal.text = if (qty == 0) "—" else money(d.value * qty)
                row.tvDenomSubtotal.setTextColor(color(if (qty == 0) R.color.slate_400 else R.color.slate_900))
                updateResult()
            }
            row.btnDenomMinus.setOnClickListener { setQty((counts[d.key] ?: 0) - 1) }
            row.btnDenomPlus.setOnClickListener { setQty((counts[d.key] ?: 0) + 1) }
            row.etDenomQty.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    val q = s?.toString()?.toIntOrNull() ?: 0
                    if (q != (counts[d.key] ?: 0)) setQty(q, fromText = true)
                }
            })
            row.tvDenomSubtotal.text = "—"
            sheet.layoutDenominations.addView(row.root)
        }

        fun applyMode() {
            sheet.layoutDenominations.visibility = if (denomMode) View.VISIBLE else View.GONE
            sheet.tilTotalContado.visibility = if (denomMode) View.GONE else View.VISIBLE
            updateResult()
        }
        if (denominations.isEmpty()) {
            sheet.toggleCountMode.visibility = View.GONE
        } else {
            sheet.toggleCountMode.check(if (denomMode) R.id.btnModeDenom else R.id.btnModeTotal)
            sheet.toggleCountMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
                if (!isChecked) return@addOnButtonCheckedListener
                denomMode = checkedId == R.id.btnModeDenom
                prefs.edit().putBoolean(KEY_COUNT_BY_DENOM, denomMode).apply()
                if (!denomMode && sheet.etTotalContado.text.isNullOrBlank() && counts.isNotEmpty()) {
                    sheet.etTotalContado.setText(CurrencyManager.formatNumber(CashRegisterMath.countTotal(counts)))
                }
                applyMode()
            }
        }
        val simpleWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = updateResult()
        }
        sheet.etTotalContado.addTextChangedListener(simpleWatcher)
        sheet.etNextFloat.addTextChangedListener(simpleWatcher)
        applyMode()

        sheet.btnConfirmClose.setOnClickListener {
            val hasInput = if (denomMode) counts.isNotEmpty() else !sheet.etTotalContado.text.isNullOrBlank()
            if (!hasInput && expected > 0.004) {
                if (denomMode) Toast.makeText(this, tr(R.string.c_cuenta_los_billetes_y_monedas_antes), Toast.LENGTH_SHORT).show()
                else sheet.tilTotalContado.error = tr(R.string.c_escribe_cuanto_efectivo_contaste)
                return@setOnClickListener
            }
            sheet.tilTotalContado.error = null
            val total = counted()
            if (!total.isFinite() || total < 0 || total > MAX_AMOUNT) {
                sheet.tilTotalContado.error = tr(R.string.c_monto_no_valido)
                return@setOnClickListener
            }
            val nextText = sheet.etNextFloat.text?.toString().orEmpty()
            val nextFloat = if (nextText.isBlank()) null else CurrencyManager.parseAmount(nextText)
            if (nextFloat != null && (nextFloat < 0 || nextFloat > total + 0.004)) {
                sheet.tilNextFloat.error = tr(R.string.c_no_puedes_dejar_mas_de_lo)
                return@setOnClickListener
            }
            val note = sheet.etCloseNote.text?.toString().orEmpty()
            val diff = total - expected
            val doClose = {
                dialog.dismiss()
                closeCaja(session, summary, total, if (denomMode) counts.toMap() else emptyMap(), note, nextFloat)
            }
            when (CashRegisterMath.balanceOf(diff)) {
                Balance.EXACT -> doClose()
                else -> MaterialAlertDialogBuilder(this)
                    .setTitle(if (diff > 0) "Sobran ${money(diff)}" else "Faltan ${money(abs(diff))}")
                    .setMessage(
                        (if (note.isBlank()) "Te recomendamos anotar el motivo en la nota del cierre.\n\n" else "") +
                            "Antes de cerrar revisa: ventas sin registrar, vueltos mal dados o pagos con Yape/tarjeta marcados como efectivo."
                    )
                    .setPositiveButton(tr(R.string.c_cerrar_igual)) { _, _ -> doClose() }
                    .setNegativeButton(tr(R.string.c_revisar), null)
                    .show()
            }
        }
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    private data class Quad4b(val bg: Int, val stroke: Int, val fg: Int, val label: String)

    private fun closeCaja(
        session: CashSessionEntity,
        summaryAtOpen: Summary,
        counted: Double,
        count: Map<String, Int>,
        note: String,
        nextFloat: Double?
    ) {
        if (isBusy) return
        isBusy = true
        lifecycleScope.launch {
            val closed = withContext(Dispatchers.IO) {
                val dao = database.cashDao()
                val fresh = dao.getSessionById(session.id)?.takeIf { it.isOpen && !it.isDeleted } ?: return@withContext null
                // Recalcular con los datos más recientes (por si entró una venta mientras contaba).
                val sales = database.saleDao().allSales
                val expenses = database.expenseDao().getAllExpenses()
                val now = System.currentTimeMillis()
                val summary = CashRegisterMath.summarize(fresh, sales, expenses, now = now)
                val updated = CashRegisterMath.closeSession(fresh, summary, counted, count, note, nextFloat, actorName(), now)
                dao.update(updated)
                SyncManager(this@CajaActivity).syncCashSessionToCloud(updated)
                updated
            }
            SyncManager(this@CajaActivity).scheduleOfflineSync()
            isBusy = false
            if (closed == null) {
                Toast.makeText(this@CajaActivity, tr(R.string.c_esta_caja_ya_fue_cerrada), Toast.LENGTH_SHORT).show()
                refresh()
                return@launch
            }
            if (abs((closed.expectedCash ?: 0.0) - summaryAtOpen.expectedCash) > 0.004) {
                Toast.makeText(this@CajaActivity, tr(R.string.c_se_incluyeron_movimientos_registrados_mi), Toast.LENGTH_LONG).show()
            }
            val diff = (closed.actualAmount ?: 0.0) - (closed.expectedCash ?: 0.0)
            when (CashRegisterMath.balanceOf(diff)) {
                Balance.EXACT -> nexiCelebrate("¡Caja cuadrada al céntimo! 🎉")
                Balance.OVER -> nexiSay("Cerraste con ${money(diff)} de más. Revisa si faltó registrar una venta 🤔")
                Balance.SHORT -> nexiSay("Faltaron ${money(abs(diff))}. Revisa vueltos y pagos digitales 🔎")
            }
            refresh()
            showCloseResult(closed)
        }
    }

    private fun showCloseResult(session: CashSessionEntity) {
        val diff = (session.actualAmount ?: 0.0) - expectedOf(session)
        MaterialAlertDialogBuilder(this)
            .setTitle(
                when (CashRegisterMath.balanceOf(diff)) {
                    Balance.EXACT -> "✅ Caja cerrada y cuadrada"
                    Balance.OVER -> "Caja cerrada · sobran ${money(diff)}"
                    Balance.SHORT -> "Caja cerrada · faltan ${money(abs(diff))}"
                }
            )
            .setMessage(buildReport(session))
            .setPositiveButton(tr(R.string.c_listo), null)
            .setNeutralButton(tr(R.string.c_compartir)) { _, _ -> shareText(buildReport(session)) }
            .show()
    }

    // =====================================================================
    // Historial y exportación
    // =====================================================================

    private fun showHistorySheet() {
        val dialog = BottomSheetDialog(this)
        val sheet = BottomSheetCajaHistoryBinding.inflate(layoutInflater)
        dialog.setContentView(sheet.root)

        val since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30)
        val month = closedSessions.filter { (it.endTime ?: it.startTime) >= since }
        if (closedSessions.isEmpty()) {
            sheet.tvHistorySummary.text = tr(R.string.c_aun_no_hay_cierres_de_caja)
            sheet.btnExportHistory.isEnabled = false
        } else {
            val diffs = month.map { (it.actualAmount ?: 0.0) - expectedOf(it) }
            val net = diffs.sum()
            val shortCount = diffs.count { CashRegisterMath.balanceOf(it) == Balance.SHORT }
            val exact = diffs.count { CashRegisterMath.balanceOf(it) == Balance.EXACT }
            sheet.tvHistorySummary.text = tr(R.string.c_ultimos_30_dias_cierres_ventas, month.size, money(month.sumOf { it.totalSales })) +
                "Cuadrados: $exact · con faltante: $shortCount · balance neto: ${signedMoney(net)}"
        }
        closedSessions.take(HISTORY_LIMIT).forEach { s ->
            sheet.layoutHistoryList.addView(buildHistoryItem(sheet.layoutHistoryList, s))
        }
        sheet.btnExportHistory.setOnClickListener { exportHistoryCsv() }
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
    }

    private fun buildHistoryItem(parent: ViewGroup, s: CashSessionEntity): View {
        val item = ItemCajaHistoryBinding.inflate(LayoutInflater.from(this), parent, false)
        val end = s.endTime ?: s.startTime
        val expected = expectedOf(s)
        val counted = s.actualAmount ?: 0.0
        val diff = counted - expected
        item.tvHistDate.text = "${dayFmt.format(Date(s.startTime)).replaceFirstChar { it.uppercase() }} · ${timeFmt.format(Date(s.startTime))} – ${timeFmt.format(Date(end))}"
        item.tvHistDetail.text = tr(R.string.c_contado_esperado, money(counted), money(expected))
        item.tvHistSales.text = buildString {
            append("Ventas ${money(s.totalSales)}")
            if (s.ticketCount > 0) append(" · ${s.ticketCount} tickets")
            s.closedBy.takeIf { it.isNotBlank() }?.let { append(" · $it") }
        }
        when (CashRegisterMath.balanceOf(diff)) {
            Balance.EXACT -> {
                item.tvHistBadge.text = tr(R.string.c_cuadro)
                item.tvHistBadge.setBackgroundResource(R.drawable.bg_caja_badge_green)
                item.tvHistBadge.setTextColor(color(R.color.emerald_700))
            }
            Balance.OVER -> {
                item.tvHistBadge.text = tr(R.string.c_sobro, money(diff))
                item.tvHistBadge.setBackgroundResource(R.drawable.bg_caja_badge_amber)
                item.tvHistBadge.setTextColor(color(R.color.amber_700))
            }
            Balance.SHORT -> {
                item.tvHistBadge.text = tr(R.string.c_falto, money(abs(diff)))
                item.tvHistBadge.setBackgroundResource(R.drawable.bg_caja_badge_red)
                item.tvHistBadge.setTextColor(color(R.color.red_700))
            }
        }
        item.root.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle(tr(R.string.c_cierre_del, fullFmt.format(Date(end))))
                .setMessage(buildReport(s))
                .setPositiveButton(tr(R.string.c_cerrar), null)
                .setNeutralButton(tr(R.string.c_compartir)) { _, _ -> shareText(buildReport(s)) }
                .show()
        }
        return item.root
    }

    private fun exportHistoryCsv() {
        val sessions = closedSessions
        if (sessions.isEmpty()) return
        lifecycleScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(cacheDir, "exports").apply { mkdirs() }
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                    val out = File(dir, "cierres_caja_$stamp.csv")
                    val header = listOf(
                        "Apertura", "Cierre", "Base inicial", "Ventas efectivo", "Ventas digitales", "Ventas tarjeta",
                        "Total ventas", "Tickets", "Gastos", "Ingresos manuales", "Egresos y retiros",
                        "Efectivo esperado", "Efectivo contado", "Diferencia", "Dejado para el siguiente turno",
                        "Abrió", "Cerró", "Nota"
                    )
                    val rows = sessions.map { s ->
                        val expected = expectedOf(s)
                        val counted = s.actualAmount ?: 0.0
                        listOf(
                            fullFmt.format(Date(s.startTime)),
                            s.endTime?.let { fullFmt.format(Date(it)) }.orEmpty(),
                            num(s.initialAmount), num(s.cashSales), num(s.digitalSales), num(s.cardSales),
                            num(s.totalSales), s.ticketCount.toString(), num(s.totalExpenses), num(s.cashIn), num(s.cashOut),
                            num(expected), num(counted), num(counted - expected), s.nextFloat?.let { num(it) }.orEmpty(),
                            s.openedBy, s.closedBy, s.note.orEmpty()
                        )
                    }
                    // BOM para que Excel respete tildes y la "ñ".
                    out.writeText("﻿" + (listOf(header) + rows).joinToString("\r\n") { row -> row.joinToString(",") { csv(it) } })
                    out
                }.getOrNull()
            }
            if (file == null) {
                Toast.makeText(this@CajaActivity, tr(R.string.c_no_se_pudo_crear_el_archivo), Toast.LENGTH_SHORT).show()
                return@launch
            }
            val uri = FileProvider.getUriForFile(this@CajaActivity, "$packageName.provider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/csv"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "Cierres de caja")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            runCatching { startActivity(Intent.createChooser(send, tr(R.string.c_exportar_cierres_de_caja))) }
                .onFailure { Toast.makeText(this@CajaActivity, tr(R.string.c_no_hay_una_app_para_abrir), Toast.LENGTH_SHORT).show() }
        }
    }

    private fun num(v: Double): String = String.format(Locale.US, "%.2f", v)

    private fun csv(value: String): String {
        // Evita inyección de fórmulas al abrir el CSV en Excel/Sheets.
        val safe = if (value.isNotEmpty() && value[0] in "=+-@\t\r" && value.toDoubleOrNull() == null) "'$value" else value
        return if (safe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"${safe.replace("\"", "\"\"")}\"" else safe
    }

    // =====================================================================
    // Reportes de texto
    // =====================================================================

    private fun shareCurrentReport() {
        val session = currentSession ?: return
        shareText(buildReport(session))
    }

    private fun buildReport(session: CashSessionEntity): String {
        val isClosed = !session.isOpen
        val summary = if (isClosed && session.expectedCash != null) null else CashRegisterMath.summarize(session, allSales, allExpenses)
        val cashSales = summary?.cashSales ?: session.cashSales
        val digital = summary?.digitalSales ?: session.digitalSales
        val card = summary?.cardSales ?: session.cardSales
        val totalSales = summary?.totalSales ?: session.totalSales
        val expenses = summary?.expenses ?: session.totalExpenses
        val cashIn = summary?.manualIn ?: session.cashIn
        val cashOut = summary?.manualOut ?: session.cashOut
        val tickets = summary?.ticketCount ?: session.ticketCount
        val expected = if (isClosed) expectedOf(session) else summary?.expectedCash ?: 0.0
        return buildString {
            appendLine(if (isClosed) "🧾 CIERRE DE CAJA" else "🧾 CAJA EN CURSO")
            appendLine("Apertura: ${fullFmt.format(Date(session.startTime))}${session.openedBy.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()}")
            session.endTime?.takeIf { isClosed }?.let {
                appendLine("Cierre: ${fullFmt.format(Date(it))}${session.closedBy.takeIf { n -> n.isNotBlank() }?.let { n -> " ($n)" }.orEmpty()}")
            }
            appendLine()
            appendLine("💵 EFECTIVO")
            appendLine("Base inicial: ${money(session.initialAmount)}")
            if (cashSales > 0 || session.expectedCash != null || !isClosed) appendLine("Ventas en efectivo: + ${money(cashSales)}")
            if (cashIn > 0) appendLine("Ingresos: + ${money(cashIn)}")
            if (expenses > 0) appendLine("Gastos: − ${money(expenses)}")
            if (cashOut > 0) appendLine("Egresos y retiros: − ${money(cashOut)}")
            appendLine("Debe haber: ${money(expected)}")
            if (isClosed) {
                val counted = session.actualAmount ?: 0.0
                val diff = counted - expected
                appendLine("Contado: ${money(counted)}")
                appendLine(
                    when (CashRegisterMath.balanceOf(diff)) {
                        Balance.EXACT -> "Resultado: ✅ cuadrada"
                        Balance.OVER -> "Resultado: sobran ${money(diff)}"
                        Balance.SHORT -> "Resultado: faltan ${money(abs(diff))}"
                    }
                )
                session.nextFloat?.let { appendLine("Se dejó para el siguiente turno: ${money(it)}") }
            }
            appendLine()
            appendLine("📊 VENTAS: ${money(totalSales)}${if (tickets > 0) " ($tickets tickets)" else ""}")
            if (digital > 0) appendLine("Yape/Plin/Transferencia: ${money(digital)}")
            if (card > 0) appendLine("Tarjeta: ${money(card)}")
            val count = CashRegisterMath.parseCount(session.countJson)
            if (count.isNotEmpty()) {
                appendLine()
                appendLine("🪙 CONTEO")
                count.entries.sortedByDescending { it.key.toLongOrNull() ?: 0L }.forEach { (key, qty) ->
                    val value = (key.toLongOrNull() ?: 0L) / 100.0
                    appendLine("$qty × ${money(value)} = ${money(value * qty)}")
                }
            }
            val movements = CashRegisterMath.parseMovements(session.movementsJson)
            if (movements.isNotEmpty()) {
                appendLine()
                appendLine("↕ MOVIMIENTOS")
                movements.sortedBy { it.time }.forEach { m ->
                    val sign = if (m.isIncome) "+" else "−"
                    appendLine("${timeFmt.format(Date(m.time))} $sign ${money(m.amount)} ${m.note.ifBlank { m.type.lowercase().replaceFirstChar { it.uppercase() } }}")
                }
            }
            session.note?.takeIf { it.isNotBlank() }?.let {
                appendLine()
                appendLine("📝 $it")
            }
        }.trimEnd()
    }

    private fun shareText(text: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching { startActivity(Intent.createChooser(send, tr(R.string.c_compartir_reporte_de_caja))) }
    }

    // =====================================================================
    // Panel informativo, ayuda y Nexi
    // =====================================================================

    private fun setupInfoPanel() {
        fun apply(hidden: Boolean) {
            binding.cardCajaInfo.visibility = if (hidden) View.GONE else View.VISIBLE
            binding.tvShowCajaInfo.visibility = if (hidden) View.VISIBLE else View.GONE
        }
        apply(prefs.getBoolean(KEY_INFO_HIDDEN, false))
        binding.btnHideCajaInfo.setOnClickListener {
            prefs.edit().putBoolean(KEY_INFO_HIDDEN, true).apply()
            apply(true)
        }
        binding.tvShowCajaInfo.setOnClickListener {
            prefs.edit().putBoolean(KEY_INFO_HIDDEN, false).apply()
            apply(false)
        }
    }

    private fun showHelpDialog() {
        MaterialAlertDialogBuilder(this)
            .setTitle(tr(R.string.c_como_funciona_la_caja))
            .setMessage(
                tr(R.string.c_1_abrir_escribe_el_sencillo_con) +
                    "2. DURANTE EL DÍA: las ventas y gastos se suman solos. Usa Ingreso, Egreso o Retiro para el efectivo que entra o sale por otros motivos.\n\n" +
                    "3. CERRAR: cuenta billetes y monedas. La app compara con lo que debía haber y te dice si sobra o falta.\n\n" +
                    "Efectivo esperado = base + ventas en efectivo + ingresos − gastos − egresos − retiros.\n\n" +
                    "Yape, Plin y tarjeta se muestran aparte porque no entran al cajón."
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

    private fun nexiSay(message: String) {
        nexi()?.showBubbleMessage(message, durationMs = 5500L)
            ?: Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    // =====================================================================
    // Utilidades
    // =====================================================================

    private fun expectedOf(session: CashSessionEntity): Double =
        CashRegisterMath.expectedForClosed(session, allSales, allExpenses)

    private fun money(value: Double): String =
        "${CurrencyManager.getSymbol(this).trim()} ${CurrencyManager.formatNumberGrouped(value)}"

    private fun signedMoney(value: Double): String = when (CashRegisterMath.balanceOf(value)) {
        Balance.EXACT -> money(0.0)
        Balance.OVER -> "+ ${money(value)}"
        Balance.SHORT -> "− ${money(abs(value))}"
    }

    private fun balanceShort(diff: Double): String = when (CashRegisterMath.balanceOf(diff)) {
        Balance.EXACT -> "Cuadró ✓"
        Balance.OVER -> "+${CurrencyManager.formatNumberGrouped(diff)}"
        Balance.SHORT -> "−${CurrencyManager.formatNumberGrouped(abs(diff))}"
    }

    private fun moneyWithPct(value: Double, total: Double): String =
        if (total <= 0 || value <= 0) money(value) else "${money(value)}  ·  ${Math.round(value * 100 / total)}%"

    private fun methodLabel(method: String): String = when (method.trim().uppercase()) {
        "", CashRegisterMath.METHOD_CASH -> "Efectivo"
        CashRegisterMath.METHOD_DIGITAL -> "Yape/Plin"
        CashRegisterMath.METHOD_CARD -> "Tarjeta"
        else -> method.lowercase().replaceFirstChar { it.uppercase() }
    }

    private fun durationText(ms: Long): String {
        val minutes = TimeUnit.MILLISECONDS.toMinutes(ms.coerceAtLeast(0))
        val h = minutes / 60
        val m = minutes % 60
        return when {
            h >= 24 -> "${h / 24} d ${h % 24} h"
            h > 0 -> "$h h $m min"
            else -> "$m min"
        }
    }

    private fun actorName(): String = runCatching {
        val user = FirebaseAuth.getInstance().currentUser ?: return@runCatching ""
        user.displayName?.trim()?.takeIf { it.isNotEmpty() }?.split(" ")?.firstOrNull()
            ?: user.email?.substringBefore("@").orEmpty()
    }.getOrDefault("").take(40)

    private fun color(res: Int): Int = ContextCompat.getColor(this, res)

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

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
        database.cashDao().getUnsyncedCount().observe(this) { count ->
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
                syncStatusText = if (lastUnsyncedCount > 0) "Sin internet ($lastUnsyncedCount pendientes)" else "Sin conexión (modo local)"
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
        Toast.makeText(this, tr(R.string.c_iniciando_subida_forzada), Toast.LENGTH_SHORT).show()
        SyncManager(this).uploadAllLocalToCloud {
            Toast.makeText(this, tr(R.string.c_sincronizacion_finalizada), Toast.LENGTH_SHORT).show()
            updateSyncIconState()
        }
    }

    companion object {
        private const val PREFS = "caja_prefs"
        private const val KEY_INFO_HIDDEN = "caja_info_hidden"
        private const val KEY_COUNT_BY_DENOM = "caja_count_by_denomination"
        private const val MOVEMENTS_PREVIEW = 8
        private const val HISTORY_LIMIT = 120
        private const val MAX_AMOUNT = 1_000_000_000.0
    }
}
