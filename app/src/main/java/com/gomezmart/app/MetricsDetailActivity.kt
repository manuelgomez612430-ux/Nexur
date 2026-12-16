package com.gomezmart.app

import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.LoanBudgetEntity
import com.gomezmart.app.data.LoanEntity
import com.gomezmart.app.data.LoanExpenseEntity
import com.gomezmart.app.data.LoanFundingSourceEntity
import com.gomezmart.app.data.LoanInstallmentEntity
import com.gomezmart.app.data.LoanPaymentEntity
import com.gomezmart.app.databinding.ActivityMetricsDetailBinding
import com.gomezmart.app.util.GeminiHelper
import com.github.mikephil.charting.charts.BarChart
import com.github.mikephil.charting.charts.PieChart
import com.github.mikephil.charting.components.Legend
import com.github.mikephil.charting.components.XAxis
import com.github.mikephil.charting.data.BarData
import com.github.mikephil.charting.data.BarDataSet
import com.github.mikephil.charting.data.BarEntry
import com.github.mikephil.charting.data.PieData
import com.github.mikephil.charting.data.PieDataSet
import com.github.mikephil.charting.data.PieEntry
import com.github.mikephil.charting.formatter.IndexAxisValueFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DecimalFormat
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import com.gomezmart.app.util.tr

/**
 * Pantalla DEDICADA al detalle del rendimiento financiero.
 *
 * La vista previa (Rendimiento Financiero) muestra solo dos gráficos pequeños.
 * Al tocarlos se abre esta pantalla con el MISMO dato ampliado y desglosado
 * en cifras y porcentajes, más una batería de indicadores útiles.
 */
class MetricsDetailActivity : BaseActivity() {

    private lateinit var binding: ActivityMetricsDetailBinding
    private val database by lazy { AppDatabase.getDatabase(applicationContext) }
    private fun fmtAmount(value: Double): String =
        com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(value)

    // Datos cacheados para el análisis con IA
    private var lastTotalLent = 0.0
    private var lastPendingBalance = 0.0
    private var lastNetProfit = 0.0
    private var lastExpenses = 0.0
    private var lastClientsCount = 0
    private var lastOverdueCount = 0
    private var lastCommitments = 0.0

    // Totales de la ÚLTIMA SEMANA (los que muestra el gráfico de barras)
    private var weekCollected = 0.0
    private var weekSpent = 0.0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMetricsDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.headerMetricsDetail, applyTop = true, applyBottom = false)
        binding.btnBackMetricsDetail.setOnClickListener { finish() }

        buildBreakdownHeader(binding.layoutCapitalBreakdown, "Concepto")
        buildBreakdownHeader(binding.layoutWeeklyBreakdown, "Día")

        loadDetailData()
    }

    /** Encabezado de columnas del desglose (primera columna / Monto / %). */
    private fun buildBreakdownHeader(parent: LinearLayout, firstColumnLabel: String) {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = 4; bottomMargin = 10 }
        }
        header.addView(TextView(this).apply {
            text = firstColumnLabel
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_500))
            typeface = Typeface.defaultFromStyle(Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            )
        })
        header.addView(TextView(this).apply {
            text = tr(R.string.c_monto_2)
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_500))
            typeface = Typeface.defaultFromStyle(Typeface.BOLD)
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = (14 * resources.displayMetrics.density).toInt() }
        })
        header.addView(TextView(this).apply {
            text = tr(R.string.c_del_total)
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_500))
            gravity = Gravity.END
        })
        parent.addView(header)
        parent.addView(View(this).apply {
            setBackgroundColor(ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_100))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1
            ).apply { topMargin = 0; bottomMargin = 6 }
        })
    }

    /**
     * Elimina SOLO las filas de datos del desglose, conservando el encabezado
     * (2 vistas: cabecera + divisor). Es seguro aunque el contenedor esté vacío.
     */
    private fun clearBreakdownRows(parent: LinearLayout) {
        while (parent.childCount > 2) {
            parent.removeViewAt(parent.childCount - 1)
        }
    }

    private fun loadDetailData() {
        val db = database
        lifecycleScope.launch {
            // Datos auxiliares (suspend) fuera del combine
            val clientsCount = withContext(Dispatchers.IO) { db.loanDao().getAllClientsOnce().size }
            val commitments = withContext(Dispatchers.IO) {
                db.commitmentDao().getTotalPendingAmountFlow().first() ?: 0.0
            }
            val allInstallments = withContext(Dispatchers.IO) { db.loanDao().getAllInstallmentsOnce() }

            val loansFlow = db.loanDao().getAllLoans()
            val installmentsFlow = db.loanDao().getAllInstallmentsFlow()
            val paymentsFlow = db.loanDao().getAllPaymentsFlowV2()
            val expensesFlow = db.loanDao().getAllExpenses()
            val budgetFlow = db.loanDao().getLatestBudget()
            val fundingFlow = db.loanDao().getAllFundingSourcesFlow()

            combine(loansFlow, installmentsFlow, paymentsFlow, expensesFlow, budgetFlow, fundingFlow) { args ->
                val loans = args[0] as List<LoanEntity>
                val installments = args[1] as List<LoanInstallmentEntity>
                val payments = args[2] as List<LoanPaymentEntity>
                val expensesList = args[3] as List<LoanExpenseEntity>
                val budget = args[4] as? LoanBudgetEntity
                val fundingSources = args[5] as List<LoanFundingSourceEntity>
                val fundingMap = fundingSources.associateBy { it.loanId }

                // Solo gastos de negocio
                val businessExpensesTotal = expensesList.filter { !it.isDeleted && !it.isPersonal }.sumOf { it.amount }

                // 1. Ganancia cobrada (intereses + moras ya pagados)
                var collectedProfit = 0.0
                payments.filter { !it.isDeleted && it.type == 0 }.forEach { p ->
                    val loan = loans.find { it.id == p.loanId && !it.isDeleted }
                    loan?.let {
                        val profitRatio = if (it.totalToPay > 0.0) (it.totalToPay - it.amount) / it.totalToPay else 0.0
                        collectedProfit += (p.amount * profitRatio) + p.lateFeeAmount
                    }
                }

                // 2. Total cobrado bruto
                val totalCollected = payments.filter { !it.isDeleted && it.type == 0 }.sumOf { it.amount + it.lateFeeAmount }

                // 3. Capital en la calle (dinero real prestado que falta recuperar - negocio y personal)
                var capitalInStreet = 0.0
                var bizCapitalInStreet = 0.0
                val activeLoans = loans.filter {
                    !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE")
                }
                activeLoans.forEach { loan ->
                    val isLoanPersonal = fundingMap[loan.id]?.isPersonal ?: loan.isPersonal
                    val loanInsts = installments.filter { it.loanId == loan.id && !it.isDeleted }
                    val totalPaidToLoan = loanInsts.sumOf { it.amountPaid }
                    val totalToPay = loan.totalToPay
                    val interestRatio =
                        if (totalToPay > 0.0) (totalToPay - loan.amount) / totalToPay else 0.0
                    val capitalRatio = 1.0 - interestRatio
                    val capitalPaid = totalPaidToLoan * capitalRatio
                    val remCapital = (loan.amount - capitalPaid).coerceAtLeast(0.0)
                    capitalInStreet += remCapital
                    if (!isLoanPersonal) {
                        bizCapitalInStreet += remCapital
                    }
                }

                // 4. Ganancia pendiente (intereses que faltan cobrar)
                var pendingProfit = 0.0
                val activeLoanIds = activeLoans.map { it.id }.toSet()
                installments.filter { !it.isDeleted && it.status != "PAID" && activeLoanIds.contains(it.loanId) }.forEach { inst ->
                    val loan = activeLoans.find { it.id == inst.loanId }
                    loan?.let {
                        val profitRatio =
                            if (it.totalToPay > 0.0) (it.totalToPay - it.amount) / it.totalToPay else 0.0
                        pendingProfit += (inst.amount - inst.amountPaid) * profitRatio
                    }
                }

                // 5. Caja disponible (presupuesto del negocio + cobrado negocio - en calle negocio - gastos)
                var availableBudget = 0.0
                budget?.let {
                    val initialCapital = it.amount
                    val startTime = it.startDate
                    val bizExpensesInPeriod = expensesList
                        .filter { e -> !e.isDeleted && e.timestamp >= startTime && !e.isPersonal }
                        .sumOf { e -> e.amount }
                    val bizCollectedProfit = payments.filter { !it.isDeleted && it.type == 0 && (startTime == 0L || it.timestamp >= startTime) }.sumOf { p ->
                        val loan = loans.find { l -> l.id == p.loanId && !l.isDeleted }
                        val isLoanPersonal = loan?.let { l -> fundingMap[l.id]?.isPersonal ?: l.isPersonal } ?: false
                        if (loan != null && !isLoanPersonal && loan.totalToPay > 0.0) {
                            val profitRatio = (loan.totalToPay - loan.amount) / loan.totalToPay
                            (p.amount * profitRatio) + p.lateFeeAmount
                        } else 0.0
                    }
                    availableBudget = (initialCapital + bizCollectedProfit - bizCapitalInStreet - bizExpensesInPeriod)
                        .coerceAtLeast(0.0)
                }

                // --- Datos cacheados para la IA ---
                val netProfit = collectedProfit - businessExpensesTotal
                lastTotalLent = loans.filter { !it.isDeleted && it.status != "PAID" }.sumOf { it.amount }
                lastPendingBalance = installments.filter { !it.isDeleted && it.status != "PAID" }
                    .sumOf { it.amount - it.amountPaid }
                lastNetProfit = netProfit
                lastExpenses = businessExpensesTotal
                lastClientsCount = clientsCount
                lastCommitments = commitments
                val now = System.currentTimeMillis()
                val overdueLoanIds = allInstallments
                    .filter { it.status != "PAID" && it.dueDate > 0L && it.dueDate < now }
                    .map { it.loanId }.distinct()
                lastOverdueCount = loans.filter { overdueLoanIds.contains(it.id) }
                    .map { it.clientId }.distinct().size

                withContext(Dispatchers.Main) {
                    binding.tvDetailTotalCollected.text = fmtAmount(totalCollected)
                    binding.tvDetailNetProfit.text = fmtAmount(netProfit)

                    renderDonut(
                        capitalInStreet, pendingProfit, collectedProfit,
                        businessExpensesTotal, availableBudget
                    )
                    renderWeekly(payments, expensesList)
                    renderKeyIndicators(
                        totalCollected, netProfit, businessExpensesTotal,
                        capitalInStreet, pendingProfit, collectedProfit
                    )
                }
            }.collectLatest { }
        }
    }

    // ------------------------------------------------------------------ //
    //  GRÁFICO 1: DISTRIBUCIÓN DE CAPITAL                                  //
    // ------------------------------------------------------------------ //
    private fun renderDonut(
        capitalInStreet: Double,
        pendingProfit: Double,
        collectedProfit: Double,
        businessExpensesTotal: Double,
        availableBudget: Double
    ) {
        val entries = mutableListOf<PieEntry>()
        val colorList = mutableListOf<Int>()

        addEntry(entries, colorList, capitalInStreet, "Capital prestado",
            ContextCompat.getColor(this, R.color.indigo_500))
        addEntry(entries, colorList, pendingProfit, "Interés x cobrar",
            ContextCompat.getColor(this, R.color.orange_600))
        addEntry(entries, colorList, collectedProfit, "Ganancia cobrada",
            ContextCompat.getColor(this, R.color.emerald_600))
        addEntry(entries, colorList, businessExpensesTotal, "Gastos",
            ContextCompat.getColor(this, R.color.red_600))
        addEntry(entries, colorList, availableBudget, "Caja disponible",
            ContextCompat.getColor(this, R.color.vibrant_purple))

        val totalGeneral = capitalInStreet + pendingProfit + availableBudget

        val dataSet = PieDataSet(entries, "").apply {
            colors = colorList
            valueTextColor = android.graphics.Color.WHITE
            valueTextSize = 12f
            sliceSpace = 3f
        }
        binding.chartDetailCapital.data = PieData(dataSet)
        binding.chartDetailCapital.apply {
            description.isEnabled = false
            isDrawHoleEnabled = true
            holeRadius = 55f
            transparentCircleRadius = 0f
            setHoleColor(android.graphics.Color.TRANSPARENT)
            legend.isEnabled = true
            legend.verticalAlignment = Legend.LegendVerticalAlignment.BOTTOM
            legend.horizontalAlignment = Legend.LegendHorizontalAlignment.CENTER
            legend.textColor = ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_500)
            legend.orientation = Legend.LegendOrientation.HORIZONTAL
            legend.isWordWrapEnabled = true
            setCenterTextColor(ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_700))
            setCenterTextSize(14f)
            setDrawEntryLabels(false)
            if (entries.isNotEmpty()) animateXY(700, 700)
            invalidate()
        }
        binding.chartDetailCapital.setCenterText("${com.gomezmart.app.util.CurrencyManager.format(totalGeneral, this)}\nTotal")

        // Filas del desglose
        val breakdown = binding.layoutCapitalBreakdown
        clearBreakdownRows(breakdown)

        val items = listOf(
            Triple("Capital prestado", capitalInStreet,
                ContextCompat.getColor(this, R.color.indigo_500)),
            Triple("Interés x cobrar", pendingProfit,
                ContextCompat.getColor(this, R.color.orange_600)),
            Triple("Ganancia cobrada", collectedProfit,
                ContextCompat.getColor(this, R.color.emerald_600)),
            Triple("Gastos del negocio", businessExpensesTotal,
                ContextCompat.getColor(this, R.color.red_600)),
            Triple("Caja disponible", availableBudget,
                ContextCompat.getColor(this, R.color.vibrant_purple))
        )

        items.forEach { (name, amount, color) ->
            val pct = if (totalGeneral > 0) amount / totalGeneral * 100 else 0.0
            val row = addBreakdownRow(breakdown, name, color)
            row.amount.text = fmtAmount(amount)
            row.percent.text = "${oneDecimal(pct)} %"
        }
    }

    private fun addEntry(
        entries: MutableList<PieEntry>,
        colorList: MutableList<Int>,
        value: Double,
        label: String,
        color: Int
    ) {
        if (value > 0.1) {
            entries.add(PieEntry(value.toFloat(), label))
            colorList.add(color)
        }
    }

    /** Referencias a los TextView editables de una fila de desglose. */
    private class RowRefs(val amount: TextView, val percent: TextView)

    private fun addBreakdownRow(parent: LinearLayout, name: String, color: Int): RowRefs {
        val row = LayoutInflater.from(this).inflate(R.layout.item_metric_breakdown, parent, false)
        row.findViewById<View>(R.id.viewColorDot).setBackgroundColor(color)
        row.findViewById<TextView>(R.id.tvRowTitle).text = name
        row.findViewById<TextView>(R.id.tvRowSubtitle).text = subtitulo(name)
        parent.addView(row)
        return RowRefs(
            row.findViewById(R.id.tvRowAmount),
            row.findViewById(R.id.tvRowPercent)
        )
    }

    private fun subtitulo(name: String): String = when (name) {
        "Capital prestado" -> tr(R.string.c_dinero_que_esta_en_la_calle)
        "Interés x cobrar" -> tr(R.string.c_intereses_pendientes_de_cobrar)
        "Ganancia cobrada" -> tr(R.string.c_ganancia_ya_recibida)
        "Gastos del negocio" -> "Gastos registrados"
        "Caja disponible" -> "Presupuesto restante"
        else -> ""
    }

    // ------------------------------------------------------------------ //
    //  GRÁFICO 2: COBROS SEMANALES                                        //
    // ------------------------------------------------------------------ //
    private fun renderWeekly(
        payments: List<LoanPaymentEntity>,
        expensesList: List<LoanExpenseEntity>
    ) {
        val now = Calendar.getInstance()
        now.set(Calendar.HOUR_OF_DAY, 23); now.set(Calendar.MINUTE, 59)
        val end = now.timeInMillis
        now.add(Calendar.DAY_OF_YEAR, -6)
        now.set(Calendar.HOUR_OF_DAY, 0); now.set(Calendar.MINUTE, 0)
        val start = now.timeInMillis

        val dailyCobro = mutableListOf<Double>()
        val dailyGasto = mutableListOf<Double>()
        val days = mutableListOf<String>()
        val sdf = SimpleDateFormat("dd/MM", Locale.getDefault())
        val cal = Calendar.getInstance()
        cal.timeInMillis = start
        for (i in 0..6) {
            val dayStart = cal.timeInMillis
            cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59)
            val dayEnd = cal.timeInMillis
            dailyCobro.add(
                payments.filter { it.timestamp in dayStart..dayEnd }
                    .sumOf { it.amount + it.lateFeeAmount }
            )
            dailyGasto.add(
                expensesList.filter { it.timestamp in dayStart..dayEnd }
                    .sumOf { it.amount }
            )
            days.add(sdf.format(Date(dayStart)))
            cal.add(Calendar.DAY_OF_YEAR, 1)
            cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0)
        }

        val entriesCobro = mutableListOf<BarEntry>()
        val entriesGasto = mutableListOf<BarEntry>()
        for (i in days.indices) {
            entriesCobro.add(BarEntry(i.toFloat(), dailyCobro[i].toFloat()))
            entriesGasto.add(BarEntry(i.toFloat(), dailyGasto[i].toFloat()))
        }

        val setCobro = BarDataSet(entriesCobro, "Cobrado").apply {
            color = ContextCompat.getColor(this@MetricsDetailActivity, R.color.emerald_600)
            setDrawValues(true)
            valueTextColor = ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_700)
            valueTextSize = 9f
        }
        val setGasto = BarDataSet(entriesGasto, "Gastos").apply {
            color = ContextCompat.getColor(this@MetricsDetailActivity, R.color.red_600)
            setDrawValues(true)
            valueTextColor = ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_700)
            valueTextSize = 9f
        }

        val barData = BarData(setCobro, setGasto)
        barData.barWidth = 0.3f

        binding.chartDetailWeekly.apply {
            data = barData
            groupBars(0f, 0.3f, 0.05f)
            description.isEnabled = false
            legend.apply {
                isEnabled = true
                verticalAlignment = Legend.LegendVerticalAlignment.TOP
                horizontalAlignment = Legend.LegendHorizontalAlignment.RIGHT
            }
            xAxis.apply {
                position = XAxis.XAxisPosition.BOTTOM
                setDrawGridLines(false)
                textColor = ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_500)
                valueFormatter = IndexAxisValueFormatter(days)
                granularity = 1f
                isGranularityEnabled = true
                axisMinimum = 0f
                axisMaximum = 7f
                setCenterAxisLabels(true)
            }
            axisLeft.apply {
                setDrawGridLines(true)
                gridColor = ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_100)
                textColor = ContextCompat.getColor(this@MetricsDetailActivity, R.color.slate_400)
                axisMinimum = 0f
            }
            axisRight.isEnabled = false
            animateY(900)
            invalidate()
        }

        // Desglose diario
        val breakdown = binding.layoutWeeklyBreakdown
        clearBreakdownRows(breakdown)
        val totalCobro = dailyCobro.sum()
        val totalGasto = dailyGasto.sum()
        weekCollected = totalCobro
        weekSpent = totalGasto
        val granTotal = totalCobro + totalGasto
        for (i in days.indices) {
            val c = dailyCobro[i]
            val g = dailyGasto[i]
            val dayTotal = c + g
            val row = addWeeklyRow(breakdown, days[i], c, g)
            row.amount.text = fmtAmount(dayTotal)
            row.percent.text =
                if (granTotal > 0) "${oneDecimal(dayTotal / granTotal * 100)} %" else "0 %"
        }

        // Totales de la semana
        val summary = LayoutInflater.from(this)
            .inflate(R.layout.item_metric_breakdown, breakdown, false)
        summary.findViewById<View>(R.id.viewColorDot)
            .setBackgroundColor(ContextCompat.getColor(this, R.color.slate_500))
        summary.findViewById<TextView>(R.id.tvRowTitle).text = tr(R.string.c_semana_completa)
        summary.findViewById<TextView>(R.id.tvRowSubtitle).text =
            tr(R.string.c_cobro_gasto, fmtAmount(totalCobro), fmtAmount(totalGasto))
        summary.findViewById<TextView>(R.id.tvRowAmount).text = fmtAmount(granTotal)
        summary.findViewById<TextView>(R.id.tvRowPercent).text = "100 %"
        summary.setPadding(14, 14, 14, 0)
        summary.setBackgroundColor(ContextCompat.getColor(this, R.color.slate_100))
        breakdown.addView(summary)
    }

    private fun addWeeklyRow(parent: LinearLayout, day: String, cobro: Double, gasto: Double): RowRefs {
        val row = LayoutInflater.from(this).inflate(R.layout.item_metric_breakdown, parent, false)
        row.findViewById<View>(R.id.viewColorDot)
            .setBackgroundColor(ContextCompat.getColor(this, R.color.emerald_600))
        row.findViewById<TextView>(R.id.tvRowTitle).text = day
        row.findViewById<TextView>(R.id.tvRowSubtitle).text =
            tr(R.string.c_cobro_gasto_2, fmtAmount(cobro), fmtAmount(gasto))
        parent.addView(row)
        return RowRefs(
            row.findViewById(R.id.tvRowAmount),
            row.findViewById(R.id.tvRowPercent)
        )
    }

    // ------------------------------------------------------------------ //
    //  INDICADORES CLAVE                                                   //
    // ------------------------------------------------------------------ //
    private fun renderKeyIndicators(
        totalCollected: Double,
        netProfit: Double,
        businessExpensesTotal: Double,
        capitalInStreet: Double,
        pendingProfit: Double,
        collectedProfit: Double
    ) {
        val parent = binding.layoutKeyIndicators
        parent.removeAllViews()

        val margin = if (totalCollected > 0) netProfit / totalCollected * 100 else 0.0
        val avgDay = weekCollected / 7.0
        val roi = if (capitalInStreet > 0) collectedProfit / capitalInStreet * 100 else 0.0
        val pendingTotal = pendingProfit + capitalInStreet
        val health = if (pendingTotal > 0) collectedProfit / pendingTotal * 100 else 0.0

        addIndicator(parent, "Cobrado (7 días)", com.gomezmart.app.util.CurrencyManager.format(weekCollected, this),
            tr(R.string.c_cobros_de_la_ultima_semana))
        addIndicator(parent, "Cobrado (histórico)", com.gomezmart.app.util.CurrencyManager.format(totalCollected, this),
            tr(R.string.c_todos_los_cobros_registrados))
        addIndicator(parent, "Gastos (7 días)", com.gomezmart.app.util.CurrencyManager.format(weekSpent, this),
            tr(R.string.c_gastos_de_la_ultima_semana))
        addIndicator(parent, "Ganancia neta", com.gomezmart.app.util.CurrencyManager.format(netProfit, this),
            tr(R.string.c_cobrado_menos_gastos_del_negocio))
        addIndicator(parent, tr(R.string.c_margen_de_ganancia), "${oneDecimal(margin)} %",
            "Ganancia sobre lo cobrado")
        addIndicator(parent, "Gastos del negocio", com.gomezmart.app.util.CurrencyManager.format(businessExpensesTotal, this),
            tr(R.string.c_registrados_en_el_periodo))
        addIndicator(parent, tr(R.string.c_promedio_cobrado_dia), com.gomezmart.app.util.CurrencyManager.format(avgDay, this),
            tr(R.string.c_media_de_la_ultima_semana))
        addIndicator(parent, tr(R.string.c_capital_en_la_calle), com.gomezmart.app.util.CurrencyManager.format(capitalInStreet, this),
            tr(R.string.c_prestamos_activos_por_recuperar))
        addIndicator(parent, tr(R.string.c_interes_por_cobrar), com.gomezmart.app.util.CurrencyManager.format(pendingProfit, this),
            tr(R.string.c_ganancia_aun_no_cobrada))
        addIndicator(parent, "Rentabilidad (ROI)", "${oneDecimal(roi)} %",
            "Ganancia cobrada / capital prestado")
        addIndicator(parent, "Recuperación", "${oneDecimal(health)} %",
            "Ganancia cobrada sobre lo invertido")
        addIndicator(parent, "Por cobrar", com.gomezmart.app.util.CurrencyManager.format(lastPendingBalance, this),
            tr(R.string.c_saldo_pendiente_de_cuotas))
        addIndicator(parent, "Capital prestado", com.gomezmart.app.util.CurrencyManager.format(lastTotalLent, this),
            tr(R.string.c_en_prestamos_activos))
        addIndicator(parent, "Compromisos", com.gomezmart.app.util.CurrencyManager.format(lastCommitments, this),
            "Compromisos pendientes")
        addIndicator(parent, "Clientes", lastClientsCount.toString(),
            tr(R.string.c_registrados_en_total))
        addIndicator(parent, "Clientes morosos", lastOverdueCount.toString(),
            tr(R.string.c_con_al_menos_una_cuota_vencida))
    }

    private fun addIndicator(parent: LinearLayout, title: String, value: String, subtitle: String) {
        val row = LayoutInflater.from(this).inflate(R.layout.item_metric_indicator, parent, false)
        row.findViewById<TextView>(R.id.tvIndicatorTitle).text = title
        row.findViewById<TextView>(R.id.tvIndicatorSubtitle).text = subtitle
        row.findViewById<TextView>(R.id.tvIndicatorValue).text = value
        parent.addView(row)
    }

    /** Redondea a un decimal evitando el "-0.0". */
    private fun oneDecimal(value: Double): String {
        val v = if (abs(value) < 0.05) 0.0 else value
        return String.format(Locale.US, "%.1f", v)
    }
}