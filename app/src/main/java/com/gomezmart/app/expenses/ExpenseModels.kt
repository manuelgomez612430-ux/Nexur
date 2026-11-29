package com.gomezmart.app.expenses

enum class ExpenseSystemContext(val code: String, val displayName: String, val badgeLabel: String) {
    PRODUCTS("PRODUCTS", "Productos", "Tienda"),
    LOANS("LOANS", "Préstamos", "Préstamos"),
    HOTEL("HOTEL", "Hotel", "Hotel");

    companion object {
        fun fromCode(raw: String?): ExpenseSystemContext {
            return when (raw?.trim()?.uppercase()) {
                "LOANS", "PRESTAMOS", "PRÉSTAMOS" -> LOANS
                "HOTEL" -> HOTEL
                else -> PRODUCTS
            }
        }
    }
}

enum class ExpenseSystemFilter(val label: String) {
    ALL("Todos"),
    PRODUCTS("Tienda"),
    LOANS("Préstamos"),
    HOTEL("Hotel");

    companion object {
        fun fromSystem(system: ExpenseSystemContext): ExpenseSystemFilter = when (system) {
            ExpenseSystemContext.PRODUCTS -> PRODUCTS
            ExpenseSystemContext.LOANS -> LOANS
            ExpenseSystemContext.HOTEL -> HOTEL
        }
    }
}

enum class ExpenseScopeFilter(val label: String) {
    ALL("Todos"),
    BUSINESS("Negocio"),
    PERSONAL("Personal")
}

enum class ExpensePeriodFilter(val label: String) {
    DAY("Hoy"),
    WEEK("Semana"),
    MONTH("Mes"),
    YEAR("Año"),
    ALL("Todo")
}

enum class ExpenseSortOrder(val label: String) {
    DATE_DESC("Recientes"),
    AMOUNT_DESC("Mayor monto")
}

data class UnifiedExpenseItem(
    val id: String,
    val system: ExpenseSystemContext,
    val concept: String,
    val category: String,
    val iconKey: String,
    val colorHex: String,
    val amount: Double,
    val timestamp: Long,
    val isPersonal: Boolean,
    val accountId: String = "",
    val accountName: String = "",
    val isPaid: Boolean = true,
    val isRecurring: Boolean = false,
    val recurrenceRule: String = "NONE", // NONE, WEEKLY, MONTHLY
    val scheduledDate: Long = 0L,
    val receiptPhotoPath: String = "",
    val isSynced: Boolean = false
)

data class CategorySummary(
    val category: String,
    val iconKey: String,
    val colorHex: String,
    val totalAmount: Double,
    val percentage: Float,
    val transactionCount: Int,
    val monthlyBudget: Double = 0.0
)

data class DailyExpenseGroup(
    val dayKey: String,
    val headerLabel: String,
    val dayTimestamp: Long,
    val totalAmount: Double,
    val items: List<UnifiedExpenseItem>
)

data class TrendBucket(
    val label: String,
    val totalAmount: Double
)

enum class BudgetHealth {
    NONE,
    HEALTHY,  // < 70%
    WARNING,  // 70% .. 90%
    CRITICAL  // > 90%
}

data class BudgetStatus(
    val spent: Double,
    val limit: Double,
    val remaining: Double,
    val percentUsed: Float,
    val health: BudgetHealth
)

data class ExpenseAnalyticsSnapshot(
    val totalSpent: Double,
    val businessSpent: Double,
    val personalSpent: Double,
    val pendingCount: Int,
    val pendingAmount: Double,
    val previousPeriodSpent: Double,
    val deltaPercent: Float?, // null si previousPeriodSpent == 0
    val dailyGroups: List<DailyExpenseGroup>,
    val categorySummaries: List<CategorySummary>,
    val trendBuckets: List<TrendBucket>,
    val globalBudgetStatus: BudgetStatus
)

data class ParsedExpenseDraft(
    val amount: Double? = null,
    val category: String? = null,
    val concept: String? = null,
    val isPersonal: Boolean? = null,
    val accountHint: String? = null,
    val timestamp: Long? = null,
    val confidence: Float = 0f,
    val sourceLabel: String = ""
)
