package com.gomezmart.app.performance

import com.gomezmart.app.data.DebtorEntity
import com.gomezmart.app.data.ExpenseEntity
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.data.SaleEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class StorePerformanceEngineTest {

    private val tz = TimeZone.getTimeZone("America/Lima")
    private val day = StorePerformanceEngine.DAY_MS

    /** Lunes 7 de diciembre de 2026, 10:00 en Lima. */
    private val monday: Long = Calendar.getInstance(tz).apply { clear(); set(2026, Calendar.DECEMBER, 7, 10, 0) }.timeInMillis

    private fun sale(at: Long, total: Double, cost: Double = 0.0, qty: Int = 1, tx: String = "", product: String = "p1", name: String = "Arroz", pay: String = "EFECTIVO") =
        SaleEntity(transactionId = tx, productId = product, nombreProducto = name, cantidad = qty, precioVenta = total / qty, costoUnitario = cost, total = total, paymentMethod = pay, timestamp = at)

    @Test
    fun summaryCountsTicketsByTransactionAndNetProfit() {
        val sales = listOf(
            sale(monday, 10.0, cost = 6.0, tx = "A"),
            sale(monday + 1000, 5.0, cost = 2.0, tx = "A"),
            sale(monday + 2000, 20.0, cost = 10.0, tx = "B")
        )
        val exp = listOf(ExpenseEntity(monto = 4.0, fecha = monday))
        val s = StorePerformanceEngine.summarize(sales, exp, monday - 1, monday + day)
        assertEquals(35.0, s.revenue, 0.001)
        assertEquals(18.0, s.cost, 0.001)
        assertEquals(13.0, s.netProfit, 0.001)
        assertEquals(2, s.tickets)
        assertEquals(17.5, s.avgTicket, 0.001)
    }

    @Test
    fun businessExpensesSkipPersonalUnpaidAndOtherSystems() {
        val all = listOf(
            ExpenseEntity(monto = 1.0),
            ExpenseEntity(monto = 2.0, isPersonal = true),
            ExpenseEntity(monto = 4.0, isPaid = false),
            ExpenseEntity(monto = 8.0, businessSystem = "HOTEL"),
            ExpenseEntity(monto = 16.0, isDeleted = true)
        )
        assertEquals(1.0, StorePerformanceEngine.businessExpenses(all).sumOf { it.monto }, 0.001)
    }

    @Test
    fun weekdayStartsOnMondayAndPeakWindowFound() {
        val sales = listOf(sale(monday, 10.0), sale(monday + 6 * day, 30.0), sale(monday + 9 * 3600_000L, 50.0))
        val w = StorePerformanceEngine.byWeekday(sales, tz)
        assertEquals(60.0, w[0], 0.001) // lunes
        assertEquals(30.0, w[6], 0.001) // domingo
        assertEquals(18, StorePerformanceEngine.peakTwoHourWindow(sales, tz)) // 7 pm
    }

    @Test
    fun inventoryDetectsRunningOutAndDormantCapital() {
        val now = monday
        val old = now - 60 * day
        val products = listOf(
            ProductEntity(id = "p1", nombre = "Arroz", stock = 3, precioCosto = 2.0, timestamp = old),
            ProductEntity(id = "p2", nombre = "Jabón", stock = 10, precioCosto = 5.0, timestamp = old)
        )
        // 30 unidades de arroz en 30 días = 1 por día: 3 de stock alcanzan ~3 días
        val sales = (1..30).map { sale(now - it * day, 4.0, cost = 2.0, product = "p1") }
        val inv = StorePerformanceEngine.inventory(sales, products, now)
        assertEquals(listOf("Arroz" to 3), inv.runningOut)
        assertEquals(1, inv.dormantCount)
        assertEquals(50.0, inv.dormantCapital, 0.001)
        assertEquals(56.0, inv.capitalAtCost, 0.001)
    }

    @Test
    fun pctChangeNeedsAPreviousValue() {
        assertNull(StorePerformanceEngine.pctChange(10.0, 0.0))
        assertEquals(50, StorePerformanceEngine.pctChange(15.0, 10.0))
        assertEquals(-100, StorePerformanceEngine.pctChange(-5.0, 5.0)!! / 2)
    }

    @Test
    fun healthWithoutSalesAsksToRegister() {
        val empty = StorePerformanceEngine.Summary(0.0, 0.0, 0.0, 0, 0)
        val inv = StorePerformanceEngine.Inventory(0.0, null, emptyList(), 0, 0.0, 0)
        val h = StorePerformanceEngine.health(empty, empty, 0.0, 0.0, inv, emptyList())
        assertEquals(0, h.score)
        assertEquals("Sin ventas", h.label)
    }

    @Test
    fun computeComparesWithPreviousPeriodAndBuildsInsights() {
        val from = monday - 13 * day
        val to = monday + day - 1
        val (pf, pt) = StorePerformanceEngine.previousRange(from, to)
        val sales = mutableListOf<SaleEntity>()
        for (i in 0 until 14) {
            val t = from + i * day + 3600_000L
            val dow = (i + 1) % 7 // from es martes
            val amount = if (dow == 5) 60.0 else 20.0 // sábados venden más
            sales += sale(t, amount, cost = amount * 0.5, tx = "c$i")
            sales += sale(pf + i * day + 3600_000L, 10.0, cost = 5.0, tx = "p$i")
        }
        val debtors = listOf(DebtorEntity(nombre = "Ana", deudaTotal = 80.0, ultimaActualizacion = monday - 40 * day))
        val r = StorePerformanceEngine.compute(sales, emptyList(), emptyList(), debtors, 0.0, from, to, pf, pt, monday, tz)
        assertTrue(r.current.netProfit > r.previous.netProfit)
        assertEquals(14, r.dailyCurrent.size)
        assertEquals(r.current.netProfit, r.dailyCurrent.last(), 0.001)
        assertEquals(80.0, r.oldReceivable, 0.001)
        assertTrue(r.insights.any { it.action == StorePerformanceEngine.Insight.Action.DEBTORS })
        assertTrue(r.insights.any { it.text.contains("sábados") })
        assertEquals(12, r.monthly.size)
    }
}
