package com.gomezmart.app.expenses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class ExpenseEngineTest {

    // ---------------------------------------------------------
    // 1. ExpenseCalculatorEngine
    // ---------------------------------------------------------

    @Test
    fun calculator_evaluatesChainedAdditionAndPrecedence() {
        assertEquals(154.0, ExpenseCalculatorEngine.evaluate("96+58")!!, 0.001)
        assertEquals(109.5, ExpenseCalculatorEngine.evaluate("120.5-15+4")!!, 0.001)
        assertEquals(42.0, ExpenseCalculatorEngine.evaluate("10+8×4")!!, 0.001)
        assertEquals(25.0, ExpenseCalculatorEngine.evaluate("100÷4")!!, 0.001)
        assertEquals(35.5, ExpenseCalculatorEngine.evaluate("35,50")!!, 0.001)
    }

    @Test
    fun calculator_handlesEdgeCasesAndTokenAppending() {
        assertNull(ExpenseCalculatorEngine.evaluate(""))
        assertEquals(0.0, ExpenseCalculatorEngine.evaluate("10-25")!!, 0.001)

        var expr = ""
        expr = ExpenseCalculatorEngine.appendToken(expr, "3")
        expr = ExpenseCalculatorEngine.appendToken(expr, "5")
        expr = ExpenseCalculatorEngine.appendToken(expr, ".")
        expr = ExpenseCalculatorEngine.appendToken(expr, ".") // Ignora doble punto
        expr = ExpenseCalculatorEngine.appendToken(expr, "5")
        expr = ExpenseCalculatorEngine.appendToken(expr, "0")
        expr = ExpenseCalculatorEngine.appendToken(expr, "9") // Máximo 2 decimales
        assertEquals("35.50", expr)

        expr = ExpenseCalculatorEngine.appendToken(expr, "+")
        expr = ExpenseCalculatorEngine.appendToken(expr, "-") // Reemplaza operador consecutivo
        assertEquals("35.50-", expr)
        assertTrue(ExpenseCalculatorEngine.hasPendingOperator(expr))

        expr = ExpenseCalculatorEngine.backspace(expr)
        assertFalse(ExpenseCalculatorEngine.hasPendingOperator(expr))
    }

    // ---------------------------------------------------------
    // 2. ExpenseAnalyticsEngine (Separado vs Mezclado + Presupuestos)
    // ---------------------------------------------------------

    private fun tsFor(year: Int, month: Int, day: Int, hour: Int = 12): Long {
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, month)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    @Test
    fun analytics_separatesAndMixesSystemsAccurately() {
        val anchor = tsFor(2026, Calendar.NOVEMBER, 15)
        val items = listOf(
            UnifiedExpenseItem(
                id = "1",
                system = ExpenseSystemContext.PRODUCTS,
                concept = "Bolsas",
                category = "Mercadería",
                iconKey = "merchandise",
                colorHex = "#8B5CF6",
                amount = 100.0,
                timestamp = tsFor(2026, Calendar.NOVEMBER, 10),
                isPersonal = false,
                isPaid = true
            ),
            UnifiedExpenseItem(
                id = "2",
                system = ExpenseSystemContext.LOANS,
                concept = "Gasolina cobrador",
                category = "Combustible",
                iconKey = "fuel",
                colorHex = "#EF4444",
                amount = 50.0,
                timestamp = tsFor(2026, Calendar.NOVEMBER, 11),
                isPersonal = false,
                isPaid = true
            ),
            UnifiedExpenseItem(
                id = "3",
                system = ExpenseSystemContext.HOTEL,
                concept = "Detergente",
                category = "Limpieza",
                iconKey = "cleaning",
                colorHex = "#06B6D4",
                amount = 80.0,
                timestamp = tsFor(2026, Calendar.NOVEMBER, 12),
                isPersonal = false,
                isPaid = true
            ),
            UnifiedExpenseItem(
                id = "4",
                system = ExpenseSystemContext.LOANS,
                concept = "Pollo a la brasa",
                category = "Comida",
                iconKey = "food",
                colorHex = "#F97316",
                amount = 35.0,
                timestamp = tsFor(2026, Calendar.NOVEMBER, 12),
                isPersonal = true,
                isPaid = true
            ),
            UnifiedExpenseItem(
                id = "5",
                system = ExpenseSystemContext.PRODUCTS,
                concept = "Alquiler próximo",
                category = "Alquiler",
                iconKey = "rent",
                colorHex = "#6366F1",
                amount = 600.0,
                timestamp = tsFor(2026, Calendar.NOVEMBER, 1),
                scheduledDate = tsFor(2026, Calendar.NOVEMBER, 20),
                isPersonal = false,
                isPaid = false
            )
        )

        // Vista separada: Solo Préstamos
        val loansSnap = ExpenseAnalyticsEngine.computeSnapshot(
            allItems = items,
            systemFilter = ExpenseSystemFilter.LOANS,
            scopeFilter = ExpenseScopeFilter.ALL,
            periodFilter = ExpensePeriodFilter.MONTH,
            anchorTimeMs = anchor,
            searchQuery = "",
            globalMonthlyBudget = 100.0,
            nowMs = anchor
        )
        assertEquals(85.0, loansSnap.totalSpent, 0.001)
        assertEquals(50.0, loansSnap.businessSpent, 0.001)
        assertEquals(35.0, loansSnap.personalSpent, 0.001)
        assertEquals(BudgetHealth.WARNING, loansSnap.globalBudgetStatus.health) // 85% usado

        // Vista mezclada: Todos los sistemas
        val mixedSnap = ExpenseAnalyticsEngine.computeSnapshot(
            allItems = items,
            systemFilter = ExpenseSystemFilter.ALL,
            scopeFilter = ExpenseScopeFilter.ALL,
            periodFilter = ExpensePeriodFilter.MONTH,
            anchorTimeMs = anchor,
            searchQuery = "",
            globalMonthlyBudget = 250.0,
            nowMs = anchor
        )
        assertEquals(265.0, mixedSnap.totalSpent, 0.001) // 100 + 50 + 80 + 35 (excluye pendiente de 600)
        assertEquals(1, mixedSnap.pendingCount)
        assertEquals(600.0, mixedSnap.pendingAmount, 0.001)
        assertEquals(BudgetHealth.CRITICAL, mixedSnap.globalBudgetStatus.health) // >100% usado
        assertEquals(4, mixedSnap.categorySummaries.size)
        assertTrue(mixedSnap.dailyGroups.isNotEmpty())
    }

    @Test
    fun analytics_computesBudgetHealthThresholds() {
        assertEquals(BudgetHealth.NONE, ExpenseAnalyticsEngine.computeBudgetStatus(50.0, 0.0).health)
        assertEquals(BudgetHealth.HEALTHY, ExpenseAnalyticsEngine.computeBudgetStatus(60.0, 100.0).health)
        assertEquals(BudgetHealth.WARNING, ExpenseAnalyticsEngine.computeBudgetStatus(75.0, 100.0).health)
        assertEquals(BudgetHealth.CRITICAL, ExpenseAnalyticsEngine.computeBudgetStatus(95.0, 100.0).health)
    }

    // ---------------------------------------------------------
    // 3. ExpenseSmartParser (Voz offline en español)
    // ---------------------------------------------------------

    @Test
    fun smartParser_parsesSpanishVoicePhrasesOffline() {
        val now = tsFor(2026, Calendar.NOVEMBER, 28)

        val d1 = ExpenseSmartParser.parseVoiceTextOffline(
            rawText = "35 soles pollo a la brasa con yape personal",
            availableCategories = listOf("Comida", "Transporte", "Servicios"),
            nowMs = now
        )
        assertNotNull(d1.amount)
        assertEquals(35.0, d1.amount!!, 0.001)
        assertEquals("Comida", d1.category)
        assertEquals("Yape", d1.accountHint)
        assertEquals(true, d1.isPersonal)
        assertTrue((d1.concept ?: "").contains("Pollo", ignoreCase = true))

        val d2 = ExpenseSmartParser.parseVoiceTextOffline(
            rawText = "Pagué 180 de luz del local ayer en efectivo",
            availableCategories = listOf("Servicios", "Alquiler", "Mercadería"),
            nowMs = now
        )
        assertEquals(180.0, d2.amount!!, 0.001)
        assertEquals("Servicios", d2.category)
        assertEquals("Efectivo", d2.accountHint)
        assertEquals(false, d2.isPersonal)
        assertNotNull(d2.timestamp)
        assertTrue(d2.timestamp!! < now)
    }
}
