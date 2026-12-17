package com.gomezmart.app.performance

import com.gomezmart.app.data.DebtorEntity
import com.gomezmart.app.data.ExpenseEntity
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.data.SaleEntity
import com.gomezmart.app.util.CurrencyManager
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.roundToInt
import com.gomezmart.app.util.tr

/**
 * Cálculo puro (sin Android) del Rendimiento de la Tienda. Todo sale de los datos locales:
 * ventas, productos, gastos del negocio y deudores. Se prueba en StorePerformanceEngineTest.
 */
object StorePerformanceEngine {

    const val DAY_MS = 24L * 60 * 60 * 1000

    data class Summary(
        val revenue: Double,
        val cost: Double,
        val expenses: Double,
        val tickets: Int,
        val units: Int
    ) {
        val grossProfit: Double get() = revenue - cost
        val netProfit: Double get() = grossProfit - expenses
        val marginPct: Int get() = if (revenue > 0) ((netProfit / revenue) * 100).roundToInt() else 0
        val avgTicket: Double get() = if (tickets > 0) revenue / tickets else 0.0
        val isEmpty: Boolean get() = revenue <= 0.0 && expenses <= 0.0
    }

    data class ProductRank(val name: String, val revenue: Double, val profit: Double, val units: Int) {
        val marginPct: Int get() = if (revenue > 0) ((profit / revenue) * 100).roundToInt() else 0
    }

    data class Inventory(
        val capitalAtCost: Double,
        val coverDays: Int?,
        val runningOut: List<Pair<String, Int>>,
        val dormantCount: Int,
        val dormantCapital: Double,
        val outOfStockSold: Int
    )

    data class Health(val score: Int, val label: String, val signals: List<Pair<Boolean, String>>)

    data class Insight(val text: String, val action: Action = Action.NONE) {
        enum class Action { NONE, STOCK, DEBTORS, FEATURED, EXPENSES }
    }

    data class Result(
        val current: Summary,
        val previous: Summary,
        val dailyCurrent: List<Double>,
        val dailyPrevious: List<Double>,
        val weekdayCurrent: DoubleArray,
        val weekdayPrevious: DoubleArray,
        val peakHour: Int?,
        val topByProfit: List<ProductRank>,
        val inventory: Inventory,
        val paymentMix: List<Pair<String, Double>>,
        val receivable: Double,
        val payable: Double,
        val oldReceivable: Double,
        val health: Health,
        val insights: List<Insight>,
        val monthly: List<Pair<String, Summary>>
    )

    /** Ventas, costo y gastos de [from, to]. Los tickets cuentan transacciones, no renglones. */
    fun summarize(sales: List<SaleEntity>, expenses: List<ExpenseEntity>, from: Long, to: Long): Summary {
        val s = sales.filter { !it.isDeleted && it.timestamp in from..to }
        val e = expenses.filter { it.timestamp() in from..to }
        return Summary(
            revenue = s.sumOf { it.total },
            cost = s.sumOf { it.costoUnitario * it.cantidad },
            expenses = e.sumOf { it.monto },
            tickets = s.map { it.transactionId.ifBlank { it.id } }.distinct().size,
            units = s.sumOf { it.cantidad }
        )
    }

    /** Solo gastos pagados del negocio de productos (ni personales ni de otros sistemas). */
    fun businessExpenses(all: List<ExpenseEntity>): List<ExpenseEntity> = all.filter {
        !it.isDeleted && it.isPaid && !it.isPersonal &&
            (it.businessSystem.isBlank() || it.businessSystem.equals("PRODUCTS", ignoreCase = true))
    }

    private fun ExpenseEntity.timestamp(): Long = fecha

    /** Periodo anterior del mismo largo, terminando justo antes de [from]. */
    fun previousRange(from: Long, to: Long): Pair<Long, Long> {
        val len = (to - from).coerceAtLeast(DAY_MS - 1)
        return (from - len - 1) to (from - 1)
    }

    fun compute(
        sales: List<SaleEntity>,
        products: List<ProductEntity>,
        allExpenses: List<ExpenseEntity>,
        debtors: List<DebtorEntity>,
        payable: Double,
        from: Long,
        to: Long,
        prevFrom: Long,
        prevTo: Long,
        now: Long,
        tz: TimeZone = TimeZone.getDefault()
    ): Result {
        val live = sales.filter { !it.isDeleted }
        val expenses = businessExpenses(allExpenses)
        val current = summarize(live, expenses, from, to)
        val previous = summarize(live, expenses, prevFrom, prevTo)

        val days = (((to - from) / DAY_MS) + 1).toInt().coerceIn(1, 366)
        val dailyCurrent = dailyProfit(live, expenses, from, days)
        val dailyPrevious = dailyProfit(live, expenses, prevFrom, days)

        val inRange = live.filter { it.timestamp in from..to }
        val weekdayCurrent = byWeekday(inRange, tz)
        val weekdayPrevious = byWeekday(live.filter { it.timestamp in prevFrom..prevTo }, tz)
        val peakHour = peakTwoHourWindow(inRange, tz)

        val topByProfit = inRange.groupBy { it.nombreProducto.ifBlank { "Sin nombre" } }
            .map { (name, rows) ->
                ProductRank(name, rows.sumOf { it.total }, rows.sumOf { it.total - it.costoUnitario * it.cantidad }, rows.sumOf { it.cantidad })
            }
            .sortedByDescending { it.profit }

        val inventory = inventory(live, products, now)
        val mix = inRange.groupBy { paymentLabel(it.paymentMethod) }
            .map { it.key to it.value.sumOf { s -> s.total } }
            .filter { it.second > 0 }
            .sortedByDescending { it.second }

        val activeDebtors = debtors.filter { !it.isDeleted && it.deudaTotal > 0.009 }
        val receivable = activeDebtors.sumOf { it.deudaTotal }
        val oldReceivable = activeDebtors.filter { now - it.ultimaActualizacion > 30 * DAY_MS }.sumOf { it.deudaTotal }

        val health = health(current, previous, receivable, oldReceivable, inventory, products)
        val insights = insights(current, previous, weekdayCurrent, days, topByProfit, inventory, oldReceivable)
        val monthly = monthly(live, expenses, now, tz)

        return Result(
            current, previous, dailyCurrent, dailyPrevious, weekdayCurrent, weekdayPrevious, peakHour,
            topByProfit, inventory, mix, receivable, payable, oldReceivable, health, insights, monthly
        )
    }

    /** Ganancia acumulada día a día (para la línea de la tarjeta principal). */
    fun dailyProfit(sales: List<SaleEntity>, expenses: List<ExpenseEntity>, from: Long, days: Int): List<Double> {
        val buckets = DoubleArray(days)
        for (s in sales) {
            val i = ((s.timestamp - from) / DAY_MS).toInt()
            if (s.timestamp >= from && i in 0 until days) buckets[i] += s.total - s.costoUnitario * s.cantidad
        }
        for (e in expenses) {
            val i = ((e.fecha - from) / DAY_MS).toInt()
            if (e.fecha >= from && i in 0 until days) buckets[i] -= e.monto
        }
        var acc = 0.0
        return buckets.map { acc += it; acc }
    }

    /** Ventas por día de la semana, índice 0 = lunes. */
    fun byWeekday(sales: List<SaleEntity>, tz: TimeZone): DoubleArray {
        val out = DoubleArray(7)
        val cal = Calendar.getInstance(tz)
        for (s in sales) {
            cal.timeInMillis = s.timestamp
            val idx = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7
            out[idx] += s.total
        }
        return out
    }

    /** Hora de inicio de la franja de 2 horas que más vende, o null sin ventas. */
    fun peakTwoHourWindow(sales: List<SaleEntity>, tz: TimeZone): Int? {
        if (sales.isEmpty()) return null
        val hours = DoubleArray(24)
        val cal = Calendar.getInstance(tz)
        for (s in sales) {
            cal.timeInMillis = s.timestamp
            hours[cal.get(Calendar.HOUR_OF_DAY)] += s.total
        }
        return (0 until 24).maxByOrNull { hours[it] + hours[(it + 1) % 24] }
    }

    fun paymentLabel(raw: String): String = when (raw.trim().uppercase(Locale.ROOT)) {
        "EFECTIVO", "CASH", "" -> "Efectivo"
        "DIGITAL", "YAPE", "PLIN", "YAPE_PLIN" -> "Yape/Plin"
        "TARJETA", "CARD", "CARD_ON_DELIVERY" -> "Tarjeta"
        "CREDITO", "CRÉDITO", "FIADO" -> "Fiado"
        else -> raw.trim().lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
    }

    /**
     * Inventario con el ritmo de venta de los últimos 30 días: cuántos días alcanza el stock,
     * qué se agota en 7 días o menos y qué productos con stock no se venden hace 30 días.
     */
    fun inventory(sales: List<SaleEntity>, products: List<ProductEntity>, now: Long): Inventory {
        val live = products.filter { !it.isDeleted }
        val last30 = sales.filter { it.timestamp in (now - 30 * DAY_MS)..now }
        val unitsById = last30.groupBy { it.productId }.mapValues { it.value.sumOf { s -> s.cantidad } }
        val unitsByName = last30.groupBy { it.nombreProducto.trim().lowercase(Locale.ROOT) }.mapValues { it.value.sumOf { s -> s.cantidad } }
        fun sold30(p: ProductEntity): Int = unitsById[p.id] ?: unitsByName[p.nombre.trim().lowercase(Locale.ROOT)] ?: 0

        val capital = live.sumOf { it.precioCosto * it.stock.coerceAtLeast(0) }
        val running = live.mapNotNull { p ->
            val perDay = sold30(p) / 30.0
            if (perDay <= 0.0 || p.stock <= 0) null
            else {
                val d = (p.stock / perDay).toInt()
                if (d <= 7) p.nombre to d else null
            }
        }.sortedBy { it.second }
        val outOfStockSold = live.count { it.stock <= 0 && sold30(it) > 0 }
        val dormant = live.filter { it.stock > 0 && sold30(it) == 0 && now - it.timestamp > 30 * DAY_MS }
        val unitsPerDay = last30.sumOf { it.cantidad } / 30.0
        val stockUnits = live.sumOf { it.stock.coerceAtLeast(0) }
        val cover = if (unitsPerDay > 0) (stockUnits / unitsPerDay).roundToInt() else null
        return Inventory(capital, cover, running, dormant.size, dormant.sumOf { it.precioCosto * it.stock }, outOfStockSold)
    }

    fun pctChange(now: Double, before: Double): Int? {
        if (abs(before) < 0.01) return null
        return (((now - before) / abs(before)) * 100).roundToInt()
    }

    fun health(
        cur: Summary,
        prev: Summary,
        receivable: Double,
        oldReceivable: Double,
        inv: Inventory,
        products: List<ProductEntity>
    ): Health {
        if (cur.revenue <= 0.0) {
            return Health(0, "Sin ventas", listOf(false to "Registra ventas en este periodo para calcular tu salud"))
        }
        val signals = mutableListOf<Pair<Boolean, String>>()
        var score = 0
        val growth = pctChange(cur.netProfit, prev.netProfit)
        score += when {
            growth == null -> 15
            growth >= 5 -> 25
            growth >= -5 -> 17
            else -> 6
        }
        signals += when {
            growth == null -> true to "Primer periodo con datos para comparar"
            growth >= 0 -> true to "Ganas más que el periodo anterior"
            else -> false to "Ganas ${-growth}% menos que el periodo anterior"
        }
        val m = cur.marginPct
        score += when {
            m >= 20 -> 25
            m >= 10 -> 17
            m >= 0 -> 8
            else -> 0
        }
        signals += if (m >= 10) true to "Margen sano ($m%)" else false to "Margen bajo ($m%): revisa precios y gastos"
        val debtRatio = if (cur.revenue > 0) receivable / cur.revenue else 0.0
        score += when {
            debtRatio <= 0.2 -> 25
            debtRatio <= 0.5 -> 15
            else -> 5
        }
        if (oldReceivable > 0.009) signals += false to "Tienes dinero por cobrar de hace más de 30 días"
        else if (receivable > 0.009) signals += true to "Tus fiados están al día"
        val live = products.count { !it.isDeleted }.coerceAtLeast(1)
        val stockProblems = (inv.runningOut.size + inv.outOfStockSold).toDouble() / live
        score += when {
            stockProblems < 0.1 -> 25
            stockProblems < 0.25 -> 15
            else -> 5
        }
        val problems = inv.runningOut.size + inv.outOfStockSold
        signals += if (problems == 0) true to "Stock suficiente para tus ventas" else false to "$problems productos se agotan o ya se agotaron"
        val label = when {
            score >= 75 -> "Buena"
            score >= 50 -> "Regular"
            else -> "En riesgo"
        }
        return Health(score.coerceIn(0, 100), label, signals)
    }

    private val WEEKDAYS = listOf("lunes", "martes", "miércoles", "jueves", "viernes", "sábados", "domingos")

    fun insights(
        cur: Summary,
        prev: Summary,
        weekday: DoubleArray,
        periodDays: Int,
        top: List<ProductRank>,
        inv: Inventory,
        oldReceivable: Double
    ): List<Insight> {
        val out = mutableListOf<Insight>()
        inv.runningOut.firstOrNull()?.let { (name, d) ->
            val extra = if (inv.runningOut.size > 1) " y ${inv.runningOut.size - 1} más" else ""
            val whenTxt = if (d <= 0) "hoy" else "en ~$d ${if (d == 1) "día" else "días"}"
            out += Insight(tr(com.gomezmart.app.R.string.c_se_agota_al_ritmo_actual_repon, name, extra, whenTxt), Insight.Action.STOCK)
        }
        if (oldReceivable > 0.009) {
            out += Insight(tr(com.gomezmart.app.R.string.c_tienes_fiado_hace_mas_de_30, money(oldReceivable)), Insight.Action.DEBTORS)
        }
        if (periodDays >= 14) {
            val withSales = weekday.indices.filter { weekday[it] > 0 }
            if (withSales.size >= 3) {
                val best = withSales.maxByOrNull { weekday[it] }!!
                val worst = withSales.minByOrNull { weekday[it] }!!
                val ratio = weekday[best] / weekday[worst]
                if (ratio >= 1.5) {
                    out += Insight(tr(com.gomezmart.app.R.string.c_tus_venden_mas_que_los_refuerza, WEEKDAYS[best], "%.1f".format(Locale.US, ratio), WEEKDAYS[worst]))
                }
            }
        }
        if (inv.dormantCount > 0 && inv.dormantCapital > 0) {
            out += Insight(tr(com.gomezmart.app.R.string.c_en_productos_sin_vender_hace_30, money(inv.dormantCapital), inv.dormantCount), Insight.Action.FEATURED)
        }
        top.take(5).firstOrNull { it.revenue > 0 && it.marginPct in 0..14 && it.units >= 3 }?.let {
            out += Insight(tr(com.gomezmart.app.R.string.c_vende_bien_pero_solo_te_deja, it.name, it.marginPct))
        }
        pctChange(cur.expenses, prev.expenses)?.let { ch ->
            if (ch >= 25 && cur.expenses > 50) out += Insight(tr(com.gomezmart.app.R.string.c_tus_gastos_subieron_frente_al_periodo, ch), Insight.Action.EXPENSES)
        }
        return out.take(4)
    }

    /** Últimos 12 meses (incluye el actual), del más antiguo al más reciente. */
    fun monthly(sales: List<SaleEntity>, expenses: List<ExpenseEntity>, now: Long, tz: TimeZone): List<Pair<String, Summary>> {
        val names = listOf("Ene", "Feb", "Mar", "Abr", "May", "Jun", "Jul", "Ago", "Sep", "Oct", "Nov", "Dic")
        val cal = Calendar.getInstance(tz).apply {
            timeInMillis = now
            set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            add(Calendar.MONTH, -11)
        }
        return (0 until 12).map {
            val start = cal.timeInMillis
            val label = names[cal.get(Calendar.MONTH)]
            cal.add(Calendar.MONTH, 1)
            label to summarize(sales, expenses, start, cal.timeInMillis - 1)
        }
    }

    /** Formato corto para textos del motor; la pantalla usa CurrencyManager. */
    var money: (Double) -> String = { CurrencyManager.format(it, CurrencyManager.lastSymbol) }
}
