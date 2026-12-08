package com.gomezmart.app.cash

import com.gomezmart.app.data.CashSessionEntity
import com.gomezmart.app.data.ExpenseEntity
import com.gomezmart.app.data.SaleEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CashRegisterMathTest {

    private val start = 1_700_000_000_000L
    private val now = start + 8 * 3_600_000L

    private fun sale(total: Double, method: String, tx: String, at: Long = start + 60_000L, deleted: Boolean = false) =
        SaleEntity(id = "s-$tx-$total", transactionId = tx, total = total, paymentMethod = method, timestamp = at, isDeleted = deleted)

    private fun expense(monto: Double, at: Long = start + 120_000L, paid: Boolean = true) =
        ExpenseEntity(id = "e-$monto-$at", concepto = "Gasto", monto = monto, fecha = at, isPaid = paid)

    @Test
    fun esperado_sumaSoloEfectivoYDescuentaGastosYMovimientos() {
        val session = CashSessionEntity(id = 1, startTime = start, initialAmount = 100.0)
        val movements = listOf(
            CashRegisterMath.Movement(type = CashRegisterMath.TYPE_IN, amount = 20.0),
            CashRegisterMath.Movement(type = CashRegisterMath.TYPE_OUT, amount = 15.5),
            CashRegisterMath.Movement(type = CashRegisterMath.TYPE_WITHDRAWAL, amount = 50.0)
        )
        val sales = listOf(
            sale(30.0, "EFECTIVO", "t1"), sale(12.5, "EFECTIVO", "t1"),
            sale(40.0, "DIGITAL", "t2"), sale(25.0, "TARJETA", "t3"),
            sale(99.0, "EFECTIVO", "t4", deleted = true),
            sale(77.0, "EFECTIVO", "t5", at = start - 1)
        )
        val expenses = listOf(expense(10.0), expense(500.0, paid = false), expense(8.0, at = start - 10))

        val s = CashRegisterMath.summarize(session, sales, expenses, movements, now)

        assertEquals(42.5, s.cashSales, 0.001)
        assertEquals(40.0, s.digitalSales, 0.001)
        assertEquals(25.0, s.cardSales, 0.001)
        assertEquals(107.5, s.totalSales, 0.001)
        assertEquals(3, s.ticketCount)
        assertEquals(10.0, s.expenses, 0.001)
        // 100 + 42.5 + 20 - 10 - 15.5 - 50
        assertEquals(87.0, s.expectedCash, 0.001)
    }

    @Test
    fun conteoPorDenominacion_sinErroresDeRedondeo() {
        val count = mapOf("20000" to 2, "1000" to 3, "10" to 7, "20" to 1)
        assertEquals(430.9, CashRegisterMath.countTotal(count), 0.0001)
        val parsed = CashRegisterMath.parseCount(CashRegisterMath.countToJson(count))
        assertEquals(count, parsed)
    }

    @Test
    fun movimientos_idaYVueltaJsonYJsonRoto() {
        val list = listOf(CashRegisterMath.Movement(id = "a", type = CashRegisterMath.TYPE_OUT, amount = 5.0, note = "Pasaje", time = 1L))
        assertEquals(list, CashRegisterMath.parseMovements(CashRegisterMath.movementsToJson(list)))
        assertTrue(CashRegisterMath.parseMovements("{no es json").isEmpty())
        assertTrue(CashRegisterMath.parseMovements("").isEmpty())
    }

    @Test
    fun cierreAntiguo_sinEsperado_usaFormulaAnteriorSiNoHayVentasLocales() {
        val old = CashSessionEntity(id = 3, startTime = start, endTime = now, initialAmount = 50.0, totalSales = 200.0, totalExpenses = 20.0, actualAmount = 230.0, isOpen = false)
        assertNull(old.expectedCash)
        assertEquals(230.0, CashRegisterMath.expectedForClosed(old, emptyList(), emptyList()), 0.001)
    }

    @Test
    fun cierreAntiguo_conVentasLocales_seRecalculaSoloConEfectivo() {
        val old = CashSessionEntity(id = 4, startTime = start, endTime = now, initialAmount = 50.0, totalSales = 150.0, totalExpenses = 0.0, actualAmount = 100.0, isOpen = false)
        val sales = listOf(sale(50.0, "EFECTIVO", "a"), sale(100.0, "DIGITAL", "b"))
        assertEquals(100.0, CashRegisterMath.expectedForClosed(old, sales, emptyList()), 0.001)
    }

    @Test
    fun cerrarSesion_guardaTotalesYBalance() {
        val session = CashSessionEntity(id = 5, startTime = start, initialAmount = 100.0)
        val summary = CashRegisterMath.summarize(session, listOf(sale(60.0, "EFECTIVO", "x")), emptyList(), emptyList(), now)
        val closed = CashRegisterMath.closeSession(session, summary, 155.0, mapOf("10000" to 1, "5000" to 1, "500" to 1), " Faltó vuelto ", 100.0, "Ana", now)
        assertEquals(false, closed.isOpen)
        assertEquals(160.0, closed.expectedCash!!, 0.001)
        assertEquals(155.0, closed.actualAmount!!, 0.001)
        assertEquals("Faltó vuelto", closed.note)
        assertEquals(CashRegisterMath.Balance.SHORT, CashRegisterMath.balanceOf(closed.actualAmount!! - closed.expectedCash!!))
        assertEquals(CashRegisterMath.Balance.EXACT, CashRegisterMath.balanceOf(0.001))
        assertEquals(false, closed.isSynced)
    }

    @Test
    fun denominaciones_solesYMonedaDesconocida() {
        val pen = CashRegisterMath.denominationsFor("PEN")
        assertEquals(200.0, pen.first().value, 0.0)
        assertEquals("10", pen.last().key)
        assertTrue(CashRegisterMath.denominationsFor("XYZ").isEmpty())
    }
}
