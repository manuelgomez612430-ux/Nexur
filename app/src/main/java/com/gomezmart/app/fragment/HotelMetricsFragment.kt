package com.gomezmart.app.fragment

import android.content.Context
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.data.BarData
import com.github.mikephil.charting.data.BarDataSet
import com.github.mikephil.charting.data.BarEntry
import com.github.mikephil.charting.formatter.IndexAxisValueFormatter
import com.google.android.material.datepicker.MaterialDatePicker
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.MainActivity
import com.gomezmart.app.R
import com.gomezmart.app.adapter.HotelMovementAdapter
import com.gomezmart.app.adapter.HotelMovementItem
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.ExpenseEntity
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelPaymentEntity
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.databinding.FragmentHotelMetricsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit

class HotelMetricsFragment : Fragment() {

    private var _binding: FragmentHotelMetricsBinding? = null
    private val binding get() = _binding!!
    private val database: AppDatabase?
        get() = context?.applicationContext?.let { AppDatabase.getDatabase(it) }
    private val adapter = HotelMovementAdapter()

    private var startDate: Long = 0
    private var endDate: Long = Long.MAX_VALUE
    private var metricsJob: Job? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHotelMetricsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupToolbar()
        setupRecyclerView()
        activity?.let { com.gomezmart.app.featured.FeaturedMetricsSection.attach(it, viewLifecycleOwner, view, "HOTEL") }
        setupFilters()
        setupGoalListeners()
        setFilterToToday()
    }

    override fun onResume() {
        super.onResume()
        if (_binding != null && metricsJob != null) {
            loadMetrics()
        }
    }

    private fun setupToolbar() {
        val base = activity as? BaseActivity
        base?.applyWindowInsets(binding.toolbarMetrics, applyTop = true, applyBottom = false)

        binding.toolbarMetrics.setNavigationIcon(android.R.drawable.ic_menu_sort_by_size)
        binding.toolbarMetrics.setNavigationOnClickListener { (activity as? MainActivity)?.openSideMenu() }
    }

    private fun setupFilters() {
        binding.chipGroupTime.setOnCheckedStateChangeListener { _, checkedIds ->
            when (checkedIds.firstOrNull()) {
                R.id.chipToday -> setFilterToToday()
                R.id.chipYesterday -> setFilterToYesterday()
                R.id.chipMonth -> setFilterToMonth()
            }
        }

        binding.chipCustom.setOnClickListener {
            if (!binding.chipCustom.isChecked) {
                binding.chipGroupTime.check(R.id.chipCustom)
            }
            showDatePicker()
        }
    }

    private fun setFilterToToday() {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        startDate = cal.timeInMillis
        endDate = System.currentTimeMillis()
        binding.chipCustom.text = "Elegir Fecha"
        loadMetrics()
    }

    private fun setFilterToYesterday() {
        val cal = Calendar.getInstance()
        cal.add(Calendar.DAY_OF_YEAR, -1)
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        startDate = cal.timeInMillis
        cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59); cal.set(Calendar.SECOND, 59); cal.set(Calendar.MILLISECOND, 999)
        endDate = cal.timeInMillis
        binding.chipCustom.text = "Elegir Fecha"
        loadMetrics()
    }

    private fun setFilterToMonth() {
        val cal = Calendar.getInstance()
        cal.set(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        startDate = cal.timeInMillis
        endDate = System.currentTimeMillis()
        binding.chipCustom.text = "Elegir Fecha"
        loadMetrics()
    }

    private fun showDatePicker() {
        if (childFragmentManager.findFragmentByTag("DATE_PICKER") != null) return

        val picker = MaterialDatePicker.Builder.datePicker()
            .setTitleText("Seleccionar Día para Reporte")
            .setSelection(MaterialDatePicker.todayInUtcMilliseconds())
            .build()

        picker.addOnPositiveButtonClickListener { selection ->
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.timeInMillis = selection

            cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
            startDate = cal.timeInMillis

            cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59)
            cal.set(Calendar.SECOND, 59); cal.set(Calendar.MILLISECOND, 999)
            endDate = cal.timeInMillis

            val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
            _binding?.chipCustom?.text = sdf.format(Date(selection))

            loadMetrics()
        }

        picker.show(childFragmentManager, "DATE_PICKER")
    }

    private fun setupRecyclerView() {
        val ctx = context ?: return
        binding.rvFinancialMovements.layoutManager = LinearLayoutManager(ctx)
        binding.rvFinancialMovements.adapter = adapter
    }

    private fun setupGoalListeners() {
        binding.btnSetGoal.setOnClickListener {
            showSetGoalDialog()
        }
        binding.btnSetGoalEmpty.setOnClickListener {
            showSetGoalDialog()
        }
    }

    private fun showSetGoalDialog() {
        val ctx = context ?: return
        val prefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val isCustomized = prefs.getBoolean("hotel_monthly_target_customized", false)
        val currentGoal = if (isCustomized) com.gomezmart.app.util.SafePrefs.float(prefs, "hotel_monthly_target", 0f).toDouble() else 0.0

        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (currentGoal > 0) {
                setText(com.gomezmart.app.util.CurrencyManager.formatNumber(currentGoal))
            }
            setPadding(50, 40, 50, 40)
            hint = "Ej: 3000"
        }

        val builder = AlertDialog.Builder(ctx)
            .setTitle(if (currentGoal > 0) "🎯 Modificar Meta Mensual" else "🎯 Fijar Meta de Ingresos del Mes")
            .setMessage("Establece el objetivo de ventas mensual para tu hotel:")
            .setView(input)
            .setPositiveButton("Guardar") { _, _ ->
                val newGoal = input.text.toString().toDoubleOrNull()
                if (newGoal != null && newGoal > 0) {
                    prefs.edit()
                        .putFloat("hotel_monthly_target", newGoal.toFloat())
                        .putBoolean("hotel_monthly_target_customized", true)
                        .apply()
                    Toast.makeText(ctx, "✓ Meta guardada correctamente", Toast.LENGTH_SHORT).show()
                    loadMetrics()
                } else {
                    Toast.makeText(ctx, "Ingresa un monto válido", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("Cancelar", null)

        if (currentGoal > 0) {
            builder.setNeutralButton("Quitar Meta") { _, _ ->
                prefs.edit()
                    .remove("hotel_monthly_target")
                    .remove("hotel_monthly_target_customized")
                    .apply()
                Toast.makeText(ctx, "Meta mensual eliminada", Toast.LENGTH_SHORT).show()
                loadMetrics()
            }
        }

        builder.show()
    }

    private fun loadMetrics() {
        val dbInstance = database ?: return
        metricsJob?.cancel()
        metricsJob = viewLifecycleOwner.lifecycleScope.launch {
            combine(
                dbInstance.hotelDao().getAllPaymentsFlow(),
                dbInstance.hotelDao().getAllBookings(),
                dbInstance.hotelDao().getAllRooms()
            ) { payments, bookings, rooms ->
                Triple(payments, bookings, rooms)
            }.collectLatest { (payments, bookings, rooms) ->
                val result = withContext(Dispatchers.IO) {
                    val expenses = dbInstance.expenseDao().getExpensesInRange(startDate, endDate)
                        .filter { !it.isPersonal }

                    // Calcular inicio y fin del mes actual para la meta mensual
                    val calMonth = Calendar.getInstance()
                    calMonth.set(Calendar.DAY_OF_MONTH, 1)
                    calMonth.set(Calendar.HOUR_OF_DAY, 0); calMonth.set(Calendar.MINUTE, 0); calMonth.set(Calendar.SECOND, 0); calMonth.set(Calendar.MILLISECOND, 0)
                    val startOfMonth = calMonth.timeInMillis
                    val endOfMonth = System.currentTimeMillis()

                    val monthPayments = payments.filter { it.timestamp in startOfMonth..endOfMonth }
                    val monthPaymentBookingIds = monthPayments.map { it.bookingId }.toSet()
                    val monthBookingsDeposit = bookings.filter { it.timestamp in startOfMonth..endOfMonth && it.status != "CANCELLED" && it.id !in monthPaymentBookingIds }.sumOf { it.deposit }
                    val monthIncome = monthPayments.sumOf { it.amount } + monthBookingsDeposit

                    processCompleteMetrics(payments, bookings, rooms, expenses, monthIncome)
                }
                updateUI(result)
            }
        }
    }

    private fun processCompleteMetrics(
        payments: List<HotelPaymentEntity>,
        bookings: List<HotelBookingEntity>,
        rooms: List<HotelRoomEntity>,
        expenses: List<ExpenseEntity>,
        currentMonthIncome: Double
    ): CompleteMetricsResult {
        val fP = payments.filter { it.timestamp in startDate..endDate }
        val fB = bookings.filter { it.timestamp in startDate..endDate && it.status != "CANCELLED" }

        val paymentBookingIds = fP.map { it.bookingId }.toSet()
        val uniqueBookingsDeposit = fB.filter { it.id !in paymentBookingIds }.sumOf { it.deposit }
        val income = fP.sumOf { it.amount } + uniqueBookingsDeposit
        val expense = expenses.sumOf { it.monto }

        // KPIs Hoteleros
        val totalRooms = rooms.size.coerceAtLeast(1)
        val occupiedRooms = rooms.count { it.status == "OCCUPIED" }
        val occupancyPercent = ((occupiedRooms.toDouble() / totalRooms.toDouble()) * 100).toInt()

        // Noches vendidas en este período
        val nightsSold = fB.sumOf { booking ->
            val diff = booking.checkOutDate - booking.checkInDate
            TimeUnit.MILLISECONDS.toDays(diff).toInt().coerceAtLeast(1)
        }

        // Deuda activa por cobrar de habitaciones con Check-in
        val activeBookings = bookings.filter { it.status == "CHECKED_IN" }
        val pendingDebt = activeBookings.sumOf { (it.totalAmount - it.deposit).coerceAtLeast(0.0) }

        // Lista de operaciones
        val movements = mutableListOf<HotelMovementItem>()
        fP.forEach {
            val label = if (it.nightsPaid > 0) "Pago (${it.nightsPaid} noches)" else "Pago Recibido"
            movements.add(HotelMovementItem(it.id, "PAYMENT", label, it.amount, it.timestamp))
        }
        fB.forEach {
            if (it.deposit > 0 && it.id !in paymentBookingIds) {
                movements.add(HotelMovementItem(it.id + "_dep", "PAYMENT", "Anticipo: ${it.guestName}", it.deposit, it.timestamp))
            }
        }
        expenses.forEach {
            movements.add(HotelMovementItem("exp_${it.id}", "CHARGE", "${it.categoria}: ${it.concepto}", it.monto, it.fecha))
        }

        return CompleteMetricsResult(
            totalIncome = income,
            totalExpense = expense,
            netProfit = income - expense,
            currentMonthIncome = currentMonthIncome,
            occupancyPercent = occupancyPercent,
            nightsSold = nightsSold,
            pendingDebt = pendingDebt,
            movements = movements.sortedByDescending { it.timestamp }
        )
    }

    private fun updateUI(result: CompleteMetricsResult) {
        val ctx = context ?: return
        val b = _binding ?: return

        // 1. Termómetro de Metas
        val prefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val isCustomized = prefs.getBoolean("hotel_monthly_target_customized", false)
        val goalTarget = if (isCustomized) com.gomezmart.app.util.SafePrefs.float(prefs, "hotel_monthly_target", 0f).toDouble() else 0.0

        val cal = Calendar.getInstance()
        val monthName = SimpleDateFormat("MMMM yyyy", Locale.forLanguageTag("es-PE")).format(cal.time).replaceFirstChar { it.uppercase() }
        b.tvGoalPeriod.text = "• $monthName"

        if (goalTarget <= 0.0) {
            // Estado: Sin meta establecida
            b.layoutGoalConfigured.visibility = View.GONE
            b.layoutGoalUnset.visibility = View.VISIBLE
            b.btnSetGoal.visibility = View.GONE
        } else {
            // Estado: Meta configurada y activa
            b.layoutGoalConfigured.visibility = View.VISIBLE
            b.layoutGoalUnset.visibility = View.GONE
            b.btnSetGoal.visibility = View.VISIBLE
            b.btnSetGoal.text = "✏️ Cambiar Meta"

            val percent = ((result.currentMonthIncome / goalTarget) * 100).toInt().coerceIn(0, 100)
            b.tvGoalCurrent.text = com.gomezmart.app.util.CurrencyManager.format(result.currentMonthIncome, ctx)
            b.tvGoalTarget.text = "de ${com.gomezmart.app.util.CurrencyManager.format(goalTarget, ctx)}"
            b.tvGoalPercent.text = "$percent%"
            b.progressGoal.progress = percent

            if (result.currentMonthIncome >= goalTarget) {
                b.tvGoalMotivational.text = "🎉 ¡Meta mensual alcanzada y superada! Excelente gestión."
                b.tvGoalMotivational.setTextColor(ContextCompat.getColor(ctx, R.color.emerald_600))
            } else {
                val remaining = (goalTarget - result.currentMonthIncome).coerceAtLeast(0.0)
                b.tvGoalMotivational.text = "🌟 Te faltan ${com.gomezmart.app.util.CurrencyManager.format(remaining, ctx)} para alcanzar tu objetivo del mes"
                b.tvGoalMotivational.setTextColor(ContextCompat.getColor(ctx, R.color.slate_500))
            }
        }

        // 2. Mini-KPIs Hoteleros
        b.tvKpiOccupancy.text = "${result.occupancyPercent}%"
        b.tvKpiNights.text = result.nightsSold.toString()
        b.tvKpiPendingDebt.text = com.gomezmart.app.util.CurrencyManager.format(result.pendingDebt, ctx)

        // 3. Resumen Financiero
        b.tvTotalIncome.text = com.gomezmart.app.util.CurrencyManager.format(result.totalIncome, ctx)
        b.tvTotalExpense.text = com.gomezmart.app.util.CurrencyManager.format(result.totalExpense, ctx)
        b.tvNetProfit.text = com.gomezmart.app.util.CurrencyManager.format(result.netProfit, ctx)
        b.tvNetProfit.setTextColor(ContextCompat.getColor(ctx, if (result.netProfit < 0) R.color.red_600 else R.color.emerald_600))

        // Badge de Margen de Ganancia
        if (result.totalIncome > 0) {
            val margin = ((result.netProfit / result.totalIncome) * 100).toInt()
            b.tvProfitMarginBadge.visibility = View.VISIBLE
            b.tvProfitMarginBadge.text = "$margin% Margen"
            b.tvProfitMarginBadge.setTextColor(ContextCompat.getColor(ctx, if (margin >= 0) R.color.emerald_700 else R.color.red_600))
        } else {
            b.tvProfitMarginBadge.visibility = View.VISIBLE
            b.tvProfitMarginBadge.text = "0% Margen"
            b.tvProfitMarginBadge.setTextColor(ContextCompat.getColor(ctx, R.color.slate_500))
        }

        // 4. Gráfico y Estado Vacío
        val hasFinancialData = result.totalIncome > 0 || result.totalExpense > 0
        b.layoutEmptyChart.visibility = if (hasFinancialData) View.GONE else View.VISIBLE
        b.barChartFinancial.visibility = if (hasFinancialData) View.VISIBLE else View.GONE
        if (hasFinancialData) {
            setupChart(result.totalIncome, result.totalExpense)
        }

        // 5. Lista de Operaciones
        val isEmptyMovements = result.movements.isEmpty()
        b.rvFinancialMovements.visibility = if (isEmptyMovements) View.GONE else View.VISIBLE
        b.layoutEmptyMovements.visibility = if (isEmptyMovements) View.VISIBLE else View.GONE
        adapter.submitList(result.movements)
    }

    private fun setupChart(income: Double, expense: Double) {
        val ctx = context ?: return
        val b = _binding ?: return

        val entries = listOf(
            BarEntry(0f, income.toFloat()),
            BarEntry(1f, expense.toFloat())
        )
        val dataSet = BarDataSet(entries, "Flujo Financiero").apply {
            colors = listOf(
                ContextCompat.getColor(ctx, R.color.emerald_600),
                ContextCompat.getColor(ctx, R.color.red_600)
            )
            valueTextSize = 12f
            valueTextColor = ContextCompat.getColor(ctx, R.color.slate_700)
        }
        b.barChartFinancial.apply {
            data = BarData(dataSet).apply { barWidth = 0.45f }
            description.isEnabled = false
            legend.isEnabled = false
            xAxis.apply {
                valueFormatter = IndexAxisValueFormatter(listOf("Ingresos", "Gastos"))
                position = XAxis.XAxisPosition.BOTTOM
                granularity = 1f
                setDrawGridLines(false)
                textColor = ContextCompat.getColor(ctx, R.color.slate_700)
                textSize = 12f
            }
            axisLeft.apply {
                setDrawGridLines(true)
                gridColor = ContextCompat.getColor(ctx, R.color.slate_100)
                textColor = ContextCompat.getColor(ctx, R.color.slate_400)
                axisMinimum = 0f
            }
            axisRight.isEnabled = false
            animateY(500)
            invalidate()
        }
    }

    data class CompleteMetricsResult(
        val totalIncome: Double,
        val totalExpense: Double,
        val netProfit: Double,
        val currentMonthIncome: Double,
        val occupancyPercent: Int,
        val nightsSold: Int,
        val pendingDebt: Double,
        val movements: List<HotelMovementItem>
    )

    override fun onDestroyView() {
        super.onDestroyView()
        metricsJob?.cancel()
        metricsJob = null
        _binding = null
    }
}
