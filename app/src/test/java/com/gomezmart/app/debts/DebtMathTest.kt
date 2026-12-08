package com.gomezmart.app.debts

import com.gomezmart.app.data.DebtDetailEntity
import com.gomezmart.app.data.DebtorEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone
import java.util.concurrent.TimeUnit

class DebtMathTest {

    private val tz = TimeZone.getTimeZone("America/Lima")
    private val day = TimeUnit.DAYS.toMillis(1)
    private val now = 1_765_000_000_000L // dic 2025, hora fija

    private fun debtor(total: Double, due: Long = 0L, updated: Long = now - 100 * day) =
        DebtorEntity(id = "d1", nombre = "Ana", telefono = "987654321", deudaTotal = total, fechaCobro = due, ultimaActualizacion = updated)

    private fun detail(amount: Double, time: Long, id: String = "x$time") =
        DebtDetailEntity(id = id, debtorId = "d1", concepto = "c", monto = amount, fecha = time)

    @Test
    fun historyMatchingBalanceHasNoSyntheticEntry() {
        val d = debtor(30.0)
        val entries = DebtMath.entriesFor(d, listOf(detail(50.0, now - 10 * day), detail(-20.0, now - 5 * day)))
        assertEquals(2, entries.size)
        assertTrue(entries.none { it.isSynthetic })
    }

    @Test
    fun legacyDebtorGetsPreviousBalance() {
        val d = debtor(80.0)
        val entries = DebtMath.entriesFor(d, emptyList())
        assertEquals(1, entries.size)
        assertTrue(entries[0].isSynthetic)
        assertEquals(80.0, entries[0].amount, 0.001)
    }

    @Test
    fun runningBalanceIsNewestFirst() {
        val rows = DebtMath.runningBalance(
            listOf(
                DebtMath.Entry("a", 50.0, 1L, "f"),
                DebtMath.Entry("b", -20.0, 2L, "p"),
                DebtMath.Entry("c", 10.0, 3L, "f")
            )
        )
        assertEquals(listOf("c", "b", "a"), rows.map { it.entry.id })
        assertEquals(40.0, rows[0].balanceAfter, 0.001)
        assertEquals(30.0, rows[1].balanceAfter, 0.001)
    }

    @Test
    fun paymentsCancelOldestChargesFirst() {
        val entries = listOf(
            DebtMath.Entry("a", 50.0, 100L, "f"),
            DebtMath.Entry("b", 30.0, 200L, "f"),
            DebtMath.Entry("c", -60.0, 300L, "p")
        )
        // Quedan 20 del fiado de t=200.
        assertEquals(200L, DebtMath.oldestUnpaidSince(entries))
        assertNull(DebtMath.oldestUnpaidSince(entries + DebtMath.Entry("d", -20.0, 400L, "p")))
    }

    @Test
    fun statusByDueDate() {
        assertEquals(DebtMath.Status.PAID, DebtMath.statusOf(debtor(0.0, now - day), now, tz))
        assertEquals(DebtMath.Status.NO_DATE, DebtMath.statusOf(debtor(10.0), now, tz))
        assertEquals(DebtMath.Status.OVERDUE, DebtMath.statusOf(debtor(10.0, now - 2 * day), now, tz))
        assertEquals(DebtMath.Status.DUE_TODAY, DebtMath.statusOf(debtor(10.0, now), now, tz))
        assertEquals(DebtMath.Status.DUE_SOON, DebtMath.statusOf(debtor(10.0, now + 2 * day), now, tz))
        assertEquals(DebtMath.Status.ON_TIME, DebtMath.statusOf(debtor(10.0, now + 10 * day), now, tz))
    }

    @Test
    fun paymentNeverAboveBalance() {
        assertEquals(DebtMath.PaymentCheck.Ok, DebtMath.checkPayment(30.0, 30.0))
        assertEquals(DebtMath.PaymentCheck.Ok, DebtMath.checkPayment(0.1 + 0.2, 0.3))
        assertTrue(DebtMath.checkPayment(30.01, 30.0) is DebtMath.PaymentCheck.TooMuch)
        assertEquals(DebtMath.PaymentCheck.NotPositive, DebtMath.checkPayment(0.0, 30.0))
        assertEquals(DebtMath.PaymentCheck.NotPositive, DebtMath.checkPayment(Double.NaN, 30.0))
        assertEquals(DebtMath.PaymentCheck.AlreadyPaid, DebtMath.checkPayment(5.0, 0.0))
    }

    @Test
    fun voidingNeverLeavesNegativeBalance() {
        assertEquals(50.0, DebtMath.balanceAfterVoid(30.0, -20.0)!!, 0.001) // anular abono
        assertEquals(0.0, DebtMath.balanceAfterVoid(30.0, 30.0)!!, 0.001)   // anular fiado completo
        assertNull(DebtMath.balanceAfterVoid(10.0, 30.0))                    // ya se abonó parte
    }

    @Test
    fun summaryCountsMonthAndAging() {
        val p1 = DebtMath.profileOf(
            debtor(30.0, now - day),
            listOf(detail(50.0, now - 100 * day), detail(-20.0, now - 1 * day)),
            now, tz
        )
        val p2 = DebtMath.profileOf(debtor(0.0).copy(id = "d2"), emptyList(), now, tz)
        val s = DebtMath.summarize(listOf(p1, p2), now, tz)
        assertEquals(30.0, s.pending, 0.001)
        assertEquals(30.0, s.overdue, 0.001)
        assertEquals(1, s.overdueCount)
        assertEquals(1, s.activeCount)
        assertEquals(1, s.paidCount)
        assertEquals(30.0, s.aging[3], 0.001)
    }

    @Test
    fun searchByNameOrPhone() {
        val p = DebtMath.profileOf(debtor(10.0), emptyList(), now, tz)
        assertTrue(DebtMath.matchesQuery(p, "an"))
        assertTrue(DebtMath.matchesQuery(p, "654"))
        assertTrue(!DebtMath.matchesQuery(p, "luis"))
    }
}
