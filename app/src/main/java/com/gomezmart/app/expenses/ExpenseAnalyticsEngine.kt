package com.gomezmart.app.expenses

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

/**
 * Motor analítico puro para filtrar gastos por periodo/sistema/alcance, agrupar por día,
 * calcular gráficos de dona y tendencia, y evaluar el semáforo de presupuestos.
 */
object ExpenseAnalyticsEngine {

    fun resolvePeriodBounds(
        period: ExpensePeriodFilter,
        anchorTimeMs: Long
    ): Pair<Long, Long> {
        val start = Calendar.getInstance().apply { timeInMillis = anchorTimeMs }
        val end = Calendar.getInstance().apply { timeInMillis = anchorTimeMs }

        when (period) {
            ExpensePeriodFilter.DAY -> {
                setStartOfDay(start)
                setEndOfDay(end)
            }
            ExpensePeriodFilter.WEEK -> {
                start.firstDayOfWeek = Calendar.MONDAY
                start.set(Calendar.DAY_OF_WEEK, Calendar.MONDAY)
                setStartOfDay(start)
                end.timeInMillis = start.timeInMillis
                end.add(Calendar.DAY_OF_YEAR, 6)
                setEndOfDay(end)
            }
            ExpensePeriodFilter.MONTH -> {
                start.set(Calendar.DAY_OF_MONTH, 1)
                setStartOfDay(start)
                end.set(Calendar.DAY_OF_MONTH, end.getActualMaximum(Calendar.DAY_OF_MONTH))
                setEndOfDay(end)
            }
            ExpensePeriodFilter.YEAR -> {
                start.set(Calendar.MONTH, Calendar.JANUARY)
                start.set(Calendar.DAY_OF_MONTH, 1)
                setStartOfDay(start)
                end.set(Calendar.MONTH, Calendar.DECEMBER)
                end.set(Calendar.DAY_OF_MONTH, 31)
                setEndOfDay(end)
            }
            ExpensePeriodFilter.ALL -> {
                return 0L to Long.MAX_VALUE
            }
        }
        return start.timeInMillis to end.timeInMillis
    }

    fun shiftAnchor(
        period: ExpensePeriodFilter,
        anchorTimeMs: Long,
        step: Int
    ): Long {
        if (period == ExpensePeriodFilter.ALL || step == 0) return anchorTimeMs
        val cal = Calendar.getInstance().apply { timeInMillis = anchorTimeMs }
        when (period) {
            ExpensePeriodFilter.DAY -> cal.add(Calendar.DAY_OF_YEAR, step)
            ExpensePeriodFilter.WEEK -> cal.add(Calendar.WEEK_OF_YEAR, step)
            ExpensePeriodFilter.MONTH -> cal.add(Calendar.MONTH, step)
            ExpensePeriodFilter.YEAR -> cal.add(Calendar.YEAR, step)
            ExpensePeriodFilter.ALL -> {}
        }
        return cal.timeInMillis
    }

    fun formatPeriodLabel(
        period: ExpensePeriodFilter,
        anchorTimeMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val locale = Locale("es", "PE")
        return when (period) {
            ExpensePeriodFilter.DAY -> {
                if (isSameDay(anchorTimeMs, nowMs)) "Hoy"
                else if (isSameDay(anchorTimeMs, nowMs - 86_400_000L)) "Ayer"
                else SimpleDateFormat("dd MMM yyyy", locale).format(Date(anchorTimeMs))
            }
            ExpensePeriodFilter.WEEK -> {
                val (s, e) = resolvePeriodBounds(period, anchorTimeMs)
                val fmt = SimpleDateFormat("dd MMM", locale)
                "${fmt.format(Date(s))} - ${fmt.format(Date(e))}"
            }
            ExpensePeriodFilter.MONTH -> {
                SimpleDateFormat("MMMM yyyy", locale)
                    .format(Date(anchorTimeMs))
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
            }
            ExpensePeriodFilter.YEAR -> {
                SimpleDateFormat("yyyy", locale).format(Date(anchorTimeMs))
            }
            ExpensePeriodFilter.ALL -> tr(com.gomezmart.app.R.string.c_todo_el_historial)
        }
    }

    fun computeBudgetStatus(spent: Double, limit: Double): BudgetStatus {
        if (limit <= 0.0) {
            return BudgetStatus(
                spent = spent,
                limit = 0.0,
                remaining = 0.0,
                percentUsed = 0f,
                health = BudgetHealth.NONE
            )
        }
        val pct = ((spent / limit) * 100.0).toFloat().coerceAtLeast(0f)
        val health = when {
            pct >= 90f -> BudgetHealth.CRITICAL
            pct >= 70f -> BudgetHealth.WARNING
            else -> BudgetHealth.HEALTHY
        }
        return BudgetStatus(
            spent = spent,
            limit = limit,
            remaining = limit - spent,
            percentUsed = pct,
            health = health
        )
    }

    fun computeSnapshot(
        allItems: List<UnifiedExpenseItem>,
        systemFilter: ExpenseSystemFilter,
        scopeFilter: ExpenseScopeFilter,
        periodFilter: ExpensePeriodFilter,
        anchorTimeMs: Long,
        searchQuery: String,
        selectedCategoryFilter: String? = null,
        sortOrder: ExpenseSortOrder = ExpenseSortOrder.DATE_DESC,
        globalMonthlyBudget: Double = 0.0,
        categoryBudgets: Map<String, Double> = emptyMap(),
        nowMs: Long = System.currentTimeMillis()
    ): ExpenseAnalyticsSnapshot {
        val baseFiltered = allItems.filter { item ->
            val matchesSystem = when (systemFilter) {
                ExpenseSystemFilter.ALL -> true
                ExpenseSystemFilter.PRODUCTS -> item.system == ExpenseSystemContext.PRODUCTS
                ExpenseSystemFilter.LOANS -> item.system == ExpenseSystemContext.LOANS
                ExpenseSystemFilter.HOTEL -> item.system == ExpenseSystemContext.HOTEL
            }
            val matchesScope = when (scopeFilter) {
                ExpenseScopeFilter.ALL -> true
                ExpenseScopeFilter.BUSINESS -> !item.isPersonal
                ExpenseScopeFilter.PERSONAL -> item.isPersonal
            }
            val q = searchQuery.trim()
            val matchesQuery = q.isEmpty() ||
                item.concept.contains(q, ignoreCase = true) ||
                item.category.contains(q, ignoreCase = true) ||
                item.accountName.contains(q, ignoreCase = true)
            val matchesCat = selectedCategoryFilter.isNullOrBlank() ||
                item.category.equals(selectedCategoryFilter, ignoreCase = true)
            matchesSystem && matchesScope && matchesQuery && matchesCat
        }

        val (startMs, endMs) = resolvePeriodBounds(periodFilter, anchorTimeMs)
        val periodItems = baseFiltered.filter { item ->
            val effectiveTs = if (!item.isPaid && item.scheduledDate > 0L) item.scheduledDate else item.timestamp
            effectiveTs in startMs..endMs
        }

        val paidItems = periodItems.filter { it.isPaid }
        val pendingItems = periodItems.filter { !it.isPaid }

        val totalSpent = paidItems.sumOf { it.amount }
        val businessSpent = paidItems.filter { !it.isPersonal }.sumOf { it.amount }
        val personalSpent = paidItems.filter { it.isPersonal }.sumOf { it.amount }
        val pendingAmount = pendingItems.sumOf { it.amount }

        // Comparativa contra periodo anterior
        val prevSpent = if (periodFilter == ExpensePeriodFilter.ALL) {
            0.0
        } else {
            val prevAnchor = shiftAnchor(periodFilter, anchorTimeMs, -1)
            val (prevStart, prevEnd) = resolvePeriodBounds(periodFilter, prevAnchor)
            baseFiltered
                .filter { it.isPaid && it.timestamp in prevStart..prevEnd }
                .sumOf { it.amount }
        }
        val deltaPercent = if (prevSpent > 0.01) {
            (((totalSpent - prevSpent) / prevSpent) * 100.0).toFloat()
        } else {
            null
        }

        // Ordenamiento y agrupación diaria
        val sortedForList = when (sortOrder) {
            ExpenseSortOrder.DATE_DESC -> periodItems.sortedWith(
                compareBy<UnifiedExpenseItem> { it.isPaid } // Pendientes primero
                    .thenByDescending { it.timestamp }
            )
            ExpenseSortOrder.AMOUNT_DESC -> periodItems.sortedByDescending { it.amount }
        }

        val dailyGroups = buildDailyGroups(sortedForList, nowMs)

        // Resumen por categoría (solo pagados para dona y ranking)
        val byCat = paidItems.groupBy { it.category.trim().ifBlank { "Otros" } }
        val categorySummaries = byCat.map { (catName, list) ->
            val sum = list.sumOf { it.amount }
            val pct = if (totalSpent > 0.0) ((sum / totalSpent) * 100.0).toFloat() else 0f
            val first = list.first()
            val catBudget = categoryBudgets[catName.lowercase(Locale.ROOT)] ?: 0.0
            CategorySummary(
                category = catName,
                iconKey = first.iconKey,
                colorHex = first.colorHex,
                totalAmount = sum,
                percentage = pct,
                transactionCount = list.size,
                monthlyBudget = catBudget
            )
        }.sortedByDescending { it.totalAmount }

        // Tendencia (6 últimos meses o 7 días según periodo)
        val trendBuckets = buildTrendBuckets(baseFiltered, periodFilter, anchorTimeMs)

        val budgetSpentTarget = if (periodFilter == ExpensePeriodFilter.MONTH) {
            totalSpent
        } else {
            val (mStart, mEnd) = resolvePeriodBounds(ExpensePeriodFilter.MONTH, nowMs)
            baseFiltered.filter { it.isPaid && it.timestamp in mStart..mEnd }.sumOf { it.amount }
        }

        return ExpenseAnalyticsSnapshot(
            totalSpent = totalSpent,
            businessSpent = businessSpent,
            personalSpent = personalSpent,
            pendingCount = pendingItems.size,
            pendingAmount = pendingAmount,
            previousPeriodSpent = prevSpent,
            deltaPercent = deltaPercent,
            dailyGroups = dailyGroups,
            categorySummaries = categorySummaries,
            trendBuckets = trendBuckets,
            globalBudgetStatus = computeBudgetStatus(budgetSpentTarget, globalMonthlyBudget)
        )
    }

    private fun buildDailyGroups(
        items: List<UnifiedExpenseItem>,
        nowMs: Long
    ): List<DailyExpenseGroup> {
        if (items.isEmpty()) return emptyList()
        val locale = Locale("es", "PE")
        val keyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val labelFmt = SimpleDateFormat("EEE dd MMM", locale)

        val linked = LinkedHashMap<String, MutableList<UnifiedExpenseItem>>()
        for (item in items) {
            val ts = if (!item.isPaid && item.scheduledDate > 0L) item.scheduledDate else item.timestamp
            val key = keyFmt.format(Date(ts))
            linked.getOrPut(key) { mutableListOf() }.add(item)
        }

        return linked.entries.map { (key, list) ->
            val refTs = list.first().let { if (!it.isPaid && it.scheduledDate > 0L) it.scheduledDate else it.timestamp }
            val header = when {
                isSameDay(refTs, nowMs) -> "Hoy"
                isSameDay(refTs, nowMs - 86_400_000L) -> "Ayer"
                else -> labelFmt.format(Date(refTs))
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
            }
            DailyExpenseGroup(
                dayKey = key,
                headerLabel = header,
                dayTimestamp = refTs,
                totalAmount = list.filter { it.isPaid }.sumOf { it.amount },
                items = list
            )
        }
    }

    private fun buildTrendBuckets(
        filteredBase: List<UnifiedExpenseItem>,
        periodFilter: ExpensePeriodFilter,
        anchorTimeMs: Long
    ): List<TrendBucket> {
        val locale = Locale("es", "PE")
        val paid = filteredBase.filter { it.isPaid }
        val result = mutableListOf<TrendBucket>()

        if (periodFilter == ExpensePeriodFilter.DAY || periodFilter == ExpensePeriodFilter.WEEK) {
            val dayFmt = SimpleDateFormat("EEE", locale)
            for (offset in -6..0) {
                val target = shiftAnchor(ExpensePeriodFilter.DAY, anchorTimeMs, offset)
                val (s, e) = resolvePeriodBounds(ExpensePeriodFilter.DAY, target)
                val sum = paid.filter { it.timestamp in s..e }.sumOf { it.amount }
                val label = dayFmt.format(Date(target)).take(3)
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
                result.add(TrendBucket(label, sum))
            }
        } else {
            val monthFmt = SimpleDateFormat("MMM", locale)
            for (offset in -5..0) {
                val target = shiftAnchor(ExpensePeriodFilter.MONTH, anchorTimeMs, offset)
                val (s, e) = resolvePeriodBounds(ExpensePeriodFilter.MONTH, target)
                val sum = paid.filter { it.timestamp in s..e }.sumOf { it.amount }
                val label = monthFmt.format(Date(target)).take(3)
                    .replaceFirstChar { if (it.isLowerCase()) it.titlecase(locale) else it.toString() }
                result.add(TrendBucket(label, sum))
            }
        }
        return result
    }

    private fun isSameDay(ts1: Long, ts2: Long): Boolean {
        val c1 = Calendar.getInstance().apply { timeInMillis = ts1 }
        val c2 = Calendar.getInstance().apply { timeInMillis = ts2 }
        return c1.get(Calendar.YEAR) == c2.get(Calendar.YEAR) &&
            c1.get(Calendar.DAY_OF_YEAR) == c2.get(Calendar.DAY_OF_YEAR)
    }

    private fun setStartOfDay(cal: Calendar) {
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 0)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
    }

    private fun setEndOfDay(cal: Calendar) {
        cal.set(Calendar.HOUR_OF_DAY, 23)
        cal.set(Calendar.MINUTE, 59)
        cal.set(Calendar.SECOND, 59)
        cal.set(Calendar.MILLISECOND, 999)
    }
}
