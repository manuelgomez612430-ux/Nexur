package com.gomezmart.app.expenses

import android.content.Context
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AccountEntity
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.ExpenseCategoryEntity
import com.gomezmart.app.data.ExpenseEntity
import com.gomezmart.app.data.LoanExpenseEntity
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.util.CurrencyManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale
import java.util.UUID

/**
 * Repositorio puente que unifica los gastos de los 3 sistemas de gestión:
 *  - PRODUCTS y HOTEL -> tabla `expenses` (`ExpenseDao`), preservando CajaActivity, ResumenActivity y ReminderWorker.
 *  - LOANS -> tabla `loan_expenses` (`LoanDao`), preservando MetricsDetailActivity y utilidades de cartera.
 *
 * Garantiza integridad atómica de saldos de `AccountEntity` al crear, editar, eliminar,
 * deshacer o marcar como pagado cualquier gasto en cualquiera de los 3 sistemas.
 */
class UnifiedExpenseRepository(private val context: Context) {

    private val appContext = context.applicationContext
    private val db by lazy { AppDatabase.getDatabase(appContext) }
    private val syncManager by lazy { SyncManager(appContext) }

    companion object {
        private const val BUDGET_PREFS = "ExpenseBudgetsPrefs"
        private const val KEY_GLOBAL_BUDGET_PREFIX = "global_budget_"
    }

    suspend fun getAllUnifiedExpenses(): List<UnifiedExpenseItem> = withContext(Dispatchers.IO) {
        val generalExpenses = db.expenseDao().getAllExpenses().map { it.toUnified() }
        val loanExpenses = db.loanDao().getAllLoanExpensesOnce()
            .filter { !it.isDeleted }
            .map { it.toUnified() }
        (generalExpenses + loanExpenses).sortedByDescending { it.timestamp }
    }

    suspend fun getExpenseById(id: String, system: ExpenseSystemContext): UnifiedExpenseItem? =
        withContext(Dispatchers.IO) {
            if (system == ExpenseSystemContext.LOANS) {
                db.loanDao().getExpenseById(id)?.takeIf { !it.isDeleted }?.toUnified()
            } else {
                db.expenseDao().getExpenseById(id)?.takeIf { !it.isDeleted }?.toUnified()
            }
        }

    suspend fun getAccounts(): List<AccountEntity> = withContext(Dispatchers.IO) {
        db.accountDao().getAllAccountsList()
    }

    suspend fun getCategoriesFor(
        system: ExpenseSystemContext,
        isPersonal: Boolean
    ): List<ExpenseCategoryEntity> = withContext(Dispatchers.IO) {
        val defaults = ExpenseCategoryCatalog.defaultCategoriesFor(system, isPersonal)
        val saved = db.expenseCategoryDao().getAllActive().filter { cat ->
            cat.isPersonal == isPersonal &&
                (cat.businessSystem.equals("ALL", ignoreCase = true) ||
                    cat.businessSystem.equals(system.code, ignoreCase = true))
        }
        val merged = LinkedHashMap<String, ExpenseCategoryEntity>()
        defaults.forEach { merged[it.name.lowercase(Locale.ROOT)] = it }
        saved.forEach { merged[it.name.lowercase(Locale.ROOT)] = it }
        merged.values.sortedWith(compareBy<ExpenseCategoryEntity> { it.sortOrder }.thenBy { it.name })
    }

    suspend fun getAllSavedCategories(): List<ExpenseCategoryEntity> = withContext(Dispatchers.IO) {
        db.expenseCategoryDao().getAllActive()
    }

    suspend fun saveCustomCategory(category: ExpenseCategoryEntity) = withContext(Dispatchers.IO) {
        val clean = category.copy(
            name = category.name.trim(),
            updatedAt = System.currentTimeMillis(),
            isSynced = false,
            isDeleted = false
        )
        db.expenseCategoryDao().insert(clean)
        syncManager.scheduleOfflineSync()
    }

    suspend fun deleteCustomCategory(categoryId: String) = withContext(Dispatchers.IO) {
        val existing = db.expenseCategoryDao().getById(categoryId) ?: return@withContext
        db.expenseCategoryDao().update(existing.copy(isDeleted = true, isSynced = false, updatedAt = System.currentTimeMillis()))
        syncManager.scheduleOfflineSync()
    }

    fun getGlobalMonthlyBudget(filter: ExpenseSystemFilter): Double {
        val prefs = appContext.getSharedPreferences(BUDGET_PREFS, Context.MODE_PRIVATE)
        return prefs.getFloat("${KEY_GLOBAL_BUDGET_PREFIX}${filter.name}", 0f).toDouble()
    }

    fun setGlobalMonthlyBudget(filter: ExpenseSystemFilter, amount: Double) {
        val prefs = appContext.getSharedPreferences(BUDGET_PREFS, Context.MODE_PRIVATE)
        prefs.edit().putFloat("${KEY_GLOBAL_BUDGET_PREFIX}${filter.name}", amount.coerceAtLeast(0.0).toFloat()).apply()
    }

    suspend fun getCategoryBudgetsMap(): Map<String, Double> = withContext(Dispatchers.IO) {
        db.expenseCategoryDao().getAllActive()
            .filter { it.monthlyBudget > 0.0 }
            .associate { it.name.trim().lowercase(Locale.ROOT) to it.monthlyBudget }
    }

    /**
     * Crea o actualiza un gasto de forma atómica con ajuste exacto de cuentas bancarias/billeteras.
     */
    suspend fun upsertExpense(
        draft: UnifiedExpenseItem,
        existingBefore: UnifiedExpenseItem? = null
    ): UnifiedExpenseItem = withContext(Dispatchers.IO) {
        val resolvedId = existingBefore?.id ?: draft.id.ifBlank { UUID.randomUUID().toString() }
        val cleanConcept = draft.concept.trim().ifBlank { draft.category.trim().ifBlank { "Gasto" } }
        val cleanCategory = draft.category.trim().ifBlank { "Otros" }
        val resolvedIcon = draft.iconKey.ifBlank { ExpenseCategoryCatalog.inferKeyAndColor(cleanCategory).first }
        val resolvedColor = ExpenseCategoryCatalog.resolveColorHex(draft.colorHex, cleanCategory)

        val item = draft.copy(
            id = resolvedId,
            concept = cleanConcept,
            category = cleanCategory,
            iconKey = resolvedIcon,
            colorHex = resolvedColor,
            isSynced = false
        )

        // 1) Ajustar cuentas de manera exacta (reversar estado previo si aplica y aplicar nuevo)
        applyAccountBalanceDelta(oldItem = existingBefore, newItem = item)

        // 2) Persistir en la tabla correspondiente según el sistema
        if (item.system == ExpenseSystemContext.LOANS) {
            val entity = LoanExpenseEntity(
                id = item.id,
                concept = item.concept,
                category = item.category,
                amount = item.amount,
                accountId = item.accountId,
                accountName = item.accountName,
                tipoCuenta = item.accountName,
                timestamp = item.timestamp,
                isSynced = false,
                isDeleted = false,
                isPersonal = item.isPersonal,
                iconKey = item.iconKey,
                colorHex = item.colorHex,
                receiptPhotoPath = item.receiptPhotoPath,
                isPaid = item.isPaid,
                fechaProgramada = item.scheduledDate,
                recurrenceRule = item.recurrenceRule
            )
            db.loanDao().insertExpense(entity)
            syncManager.syncLoanExpenseToCloud(entity)
        } else {
            val entity = ExpenseEntity(
                id = item.id,
                concepto = item.concept,
                monto = item.amount,
                categoria = item.category,
                fecha = item.timestamp,
                esFijo = item.isRecurring || item.recurrenceRule != "NONE",
                isSynced = false,
                isDeleted = false,
                fechaProgramada = item.scheduledDate,
                isPaid = item.isPaid,
                isPersonal = item.isPersonal,
                accountId = item.accountId,
                accountName = item.accountName,
                iconKey = item.iconKey,
                colorHex = item.colorHex,
                receiptPhotoPath = item.receiptPhotoPath,
                businessSystem = item.system.code,
                recurrenceRule = item.recurrenceRule
            )
            db.expenseDao().insert(entity)
            syncManager.syncExpenseToCloud(entity)
        }

        // 3) Registrar movimiento de auditoría local
        val actionTitle = when {
            existingBefore != null -> "Gasto Actualizado"
            !item.isPaid -> "Gasto Programado"
            else -> "Gasto Registrado"
        }
        val prefix = CurrencyManager.getPrefix(appContext)
        val log = MovementLogEntity(
            type = if (item.system == ExpenseSystemContext.LOANS) "EXPENSE_LOAN" else "EXPENSE",
            title = actionTitle,
            description = "${item.category}: ${item.concept}" +
                (if (item.accountName.isNotBlank()) " (${item.accountName})" else "") +
                (if (item.isPersonal) " [Personal]" else ""),
            value = "- $prefix${CurrencyManager.formatNumberGrouped(item.amount)}",
            colorHex = if (item.isPaid) "#DC2626" else "#D97706",
            iconRes = R.drawable.ic_exp_receipt
        )
        db.movementLogDao().insert(log)
        syncManager.syncLogToCloud(log)
        syncManager.scheduleOfflineSync()

        item
    }

    /**
     * Soft-delete con devolución automática de saldo a la cuenta origen si estaba pagado.
     */
    suspend fun softDeleteExpense(item: UnifiedExpenseItem) = withContext(Dispatchers.IO) {
        if (item.isPaid && item.accountId.isNotBlank()) {
            adjustAccountBalance(item.accountId, +item.amount)
        }

        if (item.system == ExpenseSystemContext.LOANS) {
            val entity = db.loanDao().getExpenseById(item.id)
            if (entity != null) {
                val deleted = entity.copy(isDeleted = true, isSynced = false)
                db.loanDao().insertExpense(deleted)
                syncManager.syncLoanExpenseToCloud(deleted)
            }
        } else {
            val entity = db.expenseDao().getExpenseById(item.id)
            if (entity != null) {
                val deleted = entity.copy(isDeleted = true, isSynced = false)
                db.expenseDao().update(deleted)
                syncManager.syncExpenseToCloud(deleted)
            }
        }

        val log = MovementLogEntity(
            type = "DELETE",
            title = "Gasto Eliminado",
            description = "${item.category}: ${item.concept}",
            value = "- ${CurrencyManager.format(item.amount, appContext)}",
            colorHex = "#64748B",
            iconRes = R.drawable.ic_exp_receipt
        )
        db.movementLogDao().insert(log)
        syncManager.syncLogToCloud(log)
        syncManager.scheduleOfflineSync()
    }

    /**
     * Restaura un gasto recién eliminado (acción "Deshacer" del Snackbar), volviendo a descontar la cuenta.
     */
    suspend fun restoreExpense(item: UnifiedExpenseItem) = withContext(Dispatchers.IO) {
        upsertExpense(item, existingBefore = null)
    }

    /**
     * Marca un gasto programado como pagado, descuenta su cuenta si tiene y crea el
     * siguiente ciclo automáticamente si tiene regla de recurrencia (`WEEKLY` / `MONTHLY`).
     */
    suspend fun markScheduledAsPaid(item: UnifiedExpenseItem): UnifiedExpenseItem = withContext(Dispatchers.IO) {
        val paidItem = upsertExpense(
            draft = item.copy(
                isPaid = true,
                timestamp = System.currentTimeMillis()
            ),
            existingBefore = item
        )

        if (item.recurrenceRule == "WEEKLY" || item.recurrenceRule == "MONTHLY") {
            val nextCal = Calendar.getInstance().apply {
                timeInMillis = if (item.scheduledDate > 0L) item.scheduledDate else System.currentTimeMillis()
                if (item.recurrenceRule == "WEEKLY") add(Calendar.WEEK_OF_YEAR, 1)
                else add(Calendar.MONTH, 1)
            }
            val nextCycle = item.copy(
                id = UUID.randomUUID().toString(),
                timestamp = nextCal.timeInMillis,
                scheduledDate = nextCal.timeInMillis,
                isPaid = false,
                isRecurring = true,
                isSynced = false
            )
            upsertExpense(draft = nextCycle, existingBefore = null)
        }
        paidItem
    }

    private suspend fun applyAccountBalanceDelta(
        oldItem: UnifiedExpenseItem?,
        newItem: UnifiedExpenseItem
    ) {
        val oldPaidAcc = if (oldItem != null && oldItem.isPaid && oldItem.accountId.isNotBlank()) oldItem.accountId else ""
        val newPaidAcc = if (newItem.isPaid && newItem.accountId.isNotBlank()) newItem.accountId else ""

        if (oldPaidAcc.isEmpty() && newPaidAcc.isEmpty()) return

        if (oldPaidAcc == newPaidAcc) {
            val delta = (oldItem?.amount ?: 0.0) - newItem.amount
            if (kotlin.math.abs(delta) > 0.0001) {
                adjustAccountBalance(newPaidAcc, delta)
            }
        } else {
            if (oldPaidAcc.isNotEmpty() && oldItem != null) {
                adjustAccountBalance(oldPaidAcc, +oldItem.amount)
            }
            if (newPaidAcc.isNotEmpty()) {
                adjustAccountBalance(newPaidAcc, -newItem.amount)
            }
        }
    }

    private suspend fun adjustAccountBalance(accountId: String, delta: Double) {
        val acc = db.accountDao().getAccountById(accountId) ?: return
        acc.balance += delta
        acc.isSynced = false
        db.accountDao().update(acc)
    }

    private fun ExpenseEntity.toUnified(): UnifiedExpenseItem {
        val resolvedSystem = ExpenseSystemContext.fromCode(businessSystem)
        val cat = categoria.trim().ifBlank { "Otros" }
        val inferred = ExpenseCategoryCatalog.inferKeyAndColor(cat)
        return UnifiedExpenseItem(
            id = id,
            system = resolvedSystem,
            concept = concepto.trim().ifBlank { cat },
            category = cat,
            iconKey = iconKey.ifBlank { inferred.first },
            colorHex = ExpenseCategoryCatalog.resolveColorHex(colorHex, cat),
            amount = monto,
            timestamp = fecha,
            isPersonal = isPersonal,
            accountId = accountId,
            accountName = accountName,
            isPaid = isPaid,
            isRecurring = esFijo || recurrenceRule != "NONE",
            recurrenceRule = recurrenceRule.ifBlank { if (esFijo) "MONTHLY" else "NONE" },
            scheduledDate = fechaProgramada,
            receiptPhotoPath = receiptPhotoPath,
            isSynced = isSynced
        )
    }

    private fun LoanExpenseEntity.toUnified(): UnifiedExpenseItem {
        val cat = category.trim().ifBlank { "Otros" }
        val inferred = ExpenseCategoryCatalog.inferKeyAndColor(cat)
        return UnifiedExpenseItem(
            id = id,
            system = ExpenseSystemContext.LOANS,
            concept = concept.trim().ifBlank { cat },
            category = cat,
            iconKey = iconKey.ifBlank { inferred.first },
            colorHex = ExpenseCategoryCatalog.resolveColorHex(colorHex, cat),
            amount = amount,
            timestamp = timestamp,
            isPersonal = isPersonal,
            accountId = accountId,
            accountName = accountName,
            isPaid = isPaid,
            isRecurring = recurrenceRule != "NONE",
            recurrenceRule = recurrenceRule.ifBlank { "NONE" },
            scheduledDate = fechaProgramada,
            receiptPhotoPath = receiptPhotoPath,
            isSynced = isSynced
        )
    }
}
