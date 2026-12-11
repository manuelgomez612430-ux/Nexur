package com.gomezmart.app.inventory

import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.data.SaleEntity
import com.gomezmart.app.inventory.InventoryInsights.DAY_MS
import com.gomezmart.app.inventory.InventoryInsights.Status
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InventoryInsightsTest {

    private val now = 1_800_000_000_000L
    private val old = now - 90 * DAY_MS

    private fun product(
        id: String, stock: Int, cost: Double = 10.0, price: Double = 20.0,
        exp: Long = 0L, created: Long = old, name: String = id
    ) = ProductEntity(id = id, nombre = name, stock = stock, precioCosto = cost, precioVenta = price, expirationDate = exp, timestamp = created)

    private fun sale(productId: String, qty: Int, daysAgo: Int) =
        SaleEntity(id = "$productId-$daysAgo-$qty", productId = productId, cantidad = qty, timestamp = now - daysAgo * DAY_MS)

    @Test
    fun soldOutWins() {
        val ins = InventoryInsights.analyze(listOf(product("a", 0)), emptyList(), emptyMap(), 5, now)["a"]!!
        assertEquals(Status.AGOTADO, ins.status)
        assertEquals("Agotado", InventoryInsights.badgeText(ins))
    }

    @Test
    fun lowByThresholdAndByDaysLeft() {
        val sales = listOf(sale("b", 30, 2)) // 1 por día
        val m = InventoryInsights.analyze(listOf(product("a", 4), product("b", 6)), sales, emptyMap(), 5, now)
        assertEquals(Status.POCO, m["a"]!!.status)
        assertEquals(Status.POCO, m["b"]!!.status)
        assertEquals(1.0, m["b"]!!.salesPerDay, 1e-9)
        assertEquals(6.0, m["b"]!!.daysLeft!!, 1e-9)
        assertEquals("Quedan 6 · ~6 días", InventoryInsights.badgeText(m["b"]!!))
    }

    @Test
    fun salesOlderThan30DaysDoNotCount() {
        val m = InventoryInsights.analyze(listOf(product("a", 50)), listOf(sale("a", 10, 45)), emptyMap(), 5, now)
        val ins = m["a"]!!
        assertEquals(0, ins.sold30)
        assertNull(ins.daysLeft)
        assertEquals(Status.SIN_MOVERSE, ins.status)
        assertEquals(45, ins.daysSinceLastSale)
        assertEquals("Sin ventas 45 días", InventoryInsights.badgeText(ins))
    }

    @Test
    fun newProductWithoutSalesIsOk() {
        val m = InventoryInsights.analyze(listOf(product("a", 50, created = now - 2 * DAY_MS)), emptyList(), emptyMap(), 5, now)
        assertEquals(Status.OK, m["a"]!!.status)
        assertEquals("50 en stock", InventoryInsights.badgeText(m["a"]!!))
    }

    @Test
    fun expiringSoon() {
        val m = InventoryInsights.analyze(listOf(product("a", 20, exp = now + 5 * DAY_MS)), listOf(sale("a", 3, 1)), emptyMap(), 5, now)
        assertEquals(Status.POR_VENCER, m["a"]!!.status)
        assertEquals("Vence en 5 días", InventoryInsights.badgeText(m["a"]!!))
        assertEquals("Vencido", InventoryInsights.expiryText(-2))
    }

    @Test
    fun marginNeedsCostAndPrice() {
        assertEquals(0.5, InventoryInsights.marginPct(10.0, 20.0)!!, 1e-9)
        assertNull(InventoryInsights.marginPct(0.0, 20.0))
        assertNull(InventoryInsights.marginPct(10.0, 0.0))
    }

    @Test
    fun summaryValuesAndFractions() {
        val products = listOf(product("a", 0), product("b", 3), product("c", 10), product("d", 10, created = now))
        val ins = InventoryInsights.analyze(products, listOf(sale("c", 3, 1), sale("d", 3, 1)), emptyMap(), 5, now)
        val s = InventoryInsights.summarize(products, ins, 5)
        assertEquals(4, s.productCount)
        assertEquals(23, s.units)
        assertEquals(230.0, s.invested, 1e-9)
        assertEquals(460.0, s.saleValue, 1e-9)
        assertEquals(230.0, s.potentialProfit, 1e-9)
        assertEquals(1, s.count(Status.AGOTADO))
        assertEquals(1, s.count(Status.POCO))
        assertEquals(0.5f, s.healthyFraction, 1e-6f)
        assertEquals(0.25f, s.outFraction, 1e-6f)
        // a: umbral 5 → 5 unid. ; b: 5−3 = 2 → (5+2) × 10
        assertEquals(70.0, s.urgentRestockCost, 1e-9)
    }

    @Test
    fun suggestedQuantityUsesDemandOrThreshold() {
        // 2 por día → 28 para 14 días; stock 4 → 24
        val ins = InventoryInsights.insightFor(product("a", 4), 60, now, 5, now)
        assertEquals(24, InventoryInsights.suggestedQuantity(ins, 5))
        // Sin ventas, stock 2, umbral 5 → 3
        val ins2 = InventoryInsights.insightFor(product("b", 2), 0, null, 5, now)
        assertEquals(3, InventoryInsights.suggestedQuantity(ins2, 5))
        // Bien abastecido → 0
        val ins3 = InventoryInsights.insightFor(product("c", 100), 30, now, 5, now)
        assertEquals(0, InventoryInsights.suggestedQuantity(ins3, 5))
    }

    @Test
    fun restockListSortedByUrgencyWithCost() {
        val products = listOf(product("ok", 100), product("low", 3, cost = 2.0), product("out", 0, cost = 4.0))
        val ins = InventoryInsights.analyze(products, emptyList(), emptyMap(), 5, now)
        val list = InventoryInsights.restockList(products, ins, 5)
        assertEquals(listOf("out", "low"), list.map { it.productId })
        assertEquals(20.0, list[0].cost, 1e-9)
        assertEquals(4.0, list[1].cost, 1e-9)
    }

    @Test
    fun urgencyOrder() {
        val products = listOf(
            product("z-ok", 50, name = "Zeta"),
            product("exp", 50, exp = now + 3 * DAY_MS, name = "Exp"),
            product("low-slow", 4, name = "Lento"),
            product("low-fast", 6, name = "Rapido"),
            product("out", 0, name = "Out"),
            product("a-ok", 50, name = "Alfa")
        )
        val sales = listOf(sale("low-fast", 60, 1), sale("low-slow", 3, 1), sale("z-ok", 1, 1), sale("a-ok", 1, 1), sale("exp", 1, 1))
        val ins = InventoryInsights.analyze(products, sales, emptyMap(), 5, now)
        val sorted = products.sortedWith(InventoryInsights.urgencyComparator(ins)).map { it.id }
        assertEquals(listOf("out", "low-fast", "low-slow", "exp", "a-ok", "z-ok"), sorted)
    }

    @Test
    fun countResultDifferencesAndValue() {
        val products = listOf(product("a", 10, cost = 3.0), product("b", 5, cost = 2.0), product("c", 7))
        val r = InventoryInsights.countResult(products, mapOf("a" to 10, "b" to 2, "x" to 9))
        assertEquals(2, r.counted)
        assertEquals(3, r.total)
        assertEquals(1, r.matching)
        assertEquals(3, r.missingUnits)
        assertEquals(6.0, r.missingValue, 1e-9)
        assertEquals(0, r.surplusUnits)
        assertTrue(r.differences == 1)
    }
}
