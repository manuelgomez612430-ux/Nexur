package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class LoanScheduleCalculatorTest {

    private val tz: TimeZone = TimeZone.getTimeZone("America/Lima")

    private fun date(year: Int, month: Int, day: Int): Long = Calendar.getInstance(tz).apply {
        clear()
        set(year, month - 1, day, 10, 0, 0)
    }.timeInMillis

    private fun Long.fields(): Triple<Int, Int, Int> = Calendar.getInstance(tz).let {
        it.timeInMillis = this
        Triple(it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH))
    }

    @Test
    fun totalToPay_aplicaInteresSimple() {
        assertEquals(1200.0, LoanScheduleCalculator.totalToPay(1000.0, 20.0), 0.0001)
        assertEquals(500.0, LoanScheduleCalculator.totalToPay(500.0, 0.0), 0.0001)
    }

    @Test
    fun splitIntoInstallments_sumaExactamenteElTotal() {
        val parts = LoanScheduleCalculator.splitIntoInstallments(100.0, 3)
        assertEquals(listOf(33.33, 33.33, 33.34), parts)

        val many = LoanScheduleCalculator.splitIntoInstallments(1234.56, 24)
        assertEquals(24, many.size)
        assertEquals(1234.56, many.sum(), 0.000001)
        many.forEach { assertEquals(it, Math.round(it * 100) / 100.0, 0.0) }
    }

    @Test
    fun sinPlanDePagos_generaUnaSolaCuotaPorElTotal() {
        val due = date(2026, 12, 15)
        val s = LoanScheduleCalculator.buildSchedule(
            total = 1200.0, installments = 10, frequency = "DAILY",
            hasPaymentPlan = false, hasDueDate = true, firstDueDate = due, skipSundays = false, timeZone = tz
        )
        assertEquals(1, s.size)
        assertEquals(1200.0, s[0].amount, 0.0)
        assertEquals(due, s[0].dueDate)
    }

    @Test
    fun sinFechaDeVencimiento_lasCuotasNoTienenFecha() {
        val s = LoanScheduleCalculator.buildSchedule(
            total = 300.0, installments = 3, frequency = "WEEKLY",
            hasPaymentPlan = true, hasDueDate = false, firstDueDate = date(2026, 12, 1), skipSundays = false, timeZone = tz
        )
        assertEquals(3, s.size)
        assertTrue(s.all { it.dueDate == 0L })
    }

    @Test
    fun diario_saltandoDomingos() {
        // 2026-12-05 es sábado: la 2.ª cuota caería en domingo 6 y pasa al lunes 7.
        val s = LoanScheduleCalculator.buildSchedule(
            total = 300.0, installments = 3, frequency = "DAILY",
            hasPaymentPlan = true, hasDueDate = true, firstDueDate = date(2026, 12, 5), skipSundays = true, timeZone = tz
        )
        assertEquals(listOf(Triple(2026, 12, 5), Triple(2026, 12, 7), Triple(2026, 12, 8)), s.map { it.dueDate.fields() })
        assertEquals(listOf(1, 2, 3), s.map { it.number })
    }

    @Test
    fun primeraCuotaEnDomingo_seMueveAlLunes() {
        val s = LoanScheduleCalculator.buildSchedule(
            total = 100.0, installments = 1, frequency = "DAILY",
            hasPaymentPlan = true, hasDueDate = true, firstDueDate = date(2026, 12, 6), skipSundays = true, timeZone = tz
        )
        assertEquals(Triple(2026, 12, 7), s[0].dueDate.fields())
    }

    @Test
    fun mensual_yNumeracionDesdeCuotaExistente() {
        val s = LoanScheduleCalculator.buildSchedule(
            total = 900.0, installments = 3, frequency = "MONTHLY",
            hasPaymentPlan = true, hasDueDate = true, firstDueDate = date(2026, 1, 31), skipSundays = false,
            firstNumber = 5, timeZone = tz
        )
        assertEquals(listOf(5, 6, 7), s.map { it.number })
        // 31 de enero + 1 mes = 28 de febrero (Calendar ajusta al último día del mes).
        assertEquals(Triple(2026, 2, 28), s[1].dueDate.fields())
        val endOfDay = Calendar.getInstance(tz).apply { timeInMillis = s[0].dueDate }
        assertEquals(23, endOfDay.get(Calendar.HOUR_OF_DAY))
        assertEquals(59, endOfDay.get(Calendar.MINUTE))
    }

    @Test
    fun mensual_noSeCorreElDiaDelMes() {
        // Antes: 31 ene → 28 feb → 28 mar. Ahora cada cuota sale de la primera fecha.
        val s = LoanScheduleCalculator.buildSchedule(
            total = 900.0, installments = 3, frequency = "MONTHLY",
            hasPaymentPlan = true, hasDueDate = true, firstDueDate = date(2026, 1, 31), skipSundays = false,
            timeZone = tz
        )
        assertEquals(
            listOf(Triple(2026, 1, 31), Triple(2026, 2, 28), Triple(2026, 3, 31)),
            s.map { it.dueDate.fields() }
        )
    }

    @Test
    fun mensual_domingoMovidoNoCorreLasSiguientes() {
        // 6 nov 2026 (viernes) → 6 dic cae domingo → lunes 7; la tercera vuelve al 6 ene.
        val s = LoanScheduleCalculator.buildSchedule(
            total = 900.0, installments = 3, frequency = "MONTHLY",
            hasPaymentPlan = true, hasDueDate = true, firstDueDate = date(2026, 11, 6), skipSundays = true,
            timeZone = tz
        )
        assertEquals(
            listOf(Triple(2026, 11, 6), Triple(2026, 12, 7), Triple(2027, 1, 6)),
            s.map { it.dueDate.fields() }
        )
    }

    @Test
    fun semanal_domingoMovidoNoCorreLasSiguientes() {
        // Primera cuota domingo 6 dic → lunes 7; las siguientes siguen en lunes (13 dic → 14).
        val s = LoanScheduleCalculator.buildSchedule(
            total = 300.0, installments = 2, frequency = "WEEKLY",
            hasPaymentPlan = true, hasDueDate = true, firstDueDate = date(2026, 12, 6), skipSundays = true,
            timeZone = tz
        )
        assertEquals(listOf(Triple(2026, 12, 7), Triple(2026, 12, 14)), s.map { it.dueDate.fields() })
    }
}
