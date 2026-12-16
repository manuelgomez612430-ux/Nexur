package com.gomezmart.app.util

import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.TimeZone

/**
 * Cálculo puro (sin Android ni base de datos) del total y del calendario de cuotas de un préstamo.
 * Antes vivía duplicado dentro de AddLoanActivity; aquí se puede probar con tests unitarios.
 */
object LoanScheduleCalculator {

    const val FREQ_DAILY = "DAILY"
    const val FREQ_WEEKLY = "WEEKLY"
    const val FREQ_MONTHLY = "MONTHLY"
    const val FREQ_NONE = "NONE"

    data class ScheduledInstallment(val number: Int, val amount: Double, val dueDate: Long)

    /** Capital + interés simple: 1000 al 20 % → 1200. */
    fun totalToPay(amount: Double, interestPercent: Double): Double =
        amount + (amount * (interestPercent / 100))

    /**
     * Reparte [total] en [count] cuotas redondeadas a céntimos; la diferencia del redondeo va en
     * la última cuota, para que la suma sea exactamente el total (100 / 3 → 33.33, 33.33, 33.34).
     */
    fun splitIntoInstallments(total: Double, count: Int): List<Double> {
        if (count <= 1) return listOf(total)
        val totalCents = BigDecimal.valueOf(total).setScale(2, RoundingMode.HALF_UP)
        val quota = totalCents.divide(BigDecimal(count), 2, RoundingMode.DOWN)
        val last = totalCents - quota.multiply(BigDecimal(count - 1))
        return List(count - 1) { quota.toDouble() } + last.toDouble()
    }

    /**
     * Genera las cuotas.
     *
     * @param firstDueDate fecha de la primera cuota (se ajusta a las 23:59:59.999 de ese día).
     * @param hasDueDate si es false, las cuotas no tienen vencimiento (dueDate = 0).
     * @param hasPaymentPlan si es false o la frecuencia es NONE, se genera una sola cuota por el total.
     * @param skipSundays si una cuota cae en domingo, pasa al día siguiente.
     * @param firstNumber número de la primera cuota (para agregar cuotas a un préstamo existente).
     */
    fun buildSchedule(
        total: Double,
        installments: Int,
        frequency: String,
        hasPaymentPlan: Boolean,
        hasDueDate: Boolean,
        firstDueDate: Long,
        skipSundays: Boolean,
        firstNumber: Int = 1,
        timeZone: TimeZone = TimeZone.getDefault()
    ): List<ScheduledInstallment> {
        if (!hasPaymentPlan || frequency == FREQ_NONE || installments <= 0) {
            return listOf(ScheduledInstallment(firstNumber, total, if (hasDueDate) firstDueDate else 0L))
        }

        val amounts = splitIntoInstallments(total, installments)
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = firstDueDate
            set(Calendar.HOUR_OF_DAY, 23)
            set(Calendar.MINUTE, 59)
            set(Calendar.SECOND, 59)
            set(Calendar.MILLISECOND, 999)
        }

        val base = cal.timeInMillis
        val isDaily = frequency != FREQ_WEEKLY && frequency != FREQ_MONTHLY

        return amounts.mapIndexed { i, amount ->
            if (isDaily) {
                // Diario: se avanza día a día; los domingos saltados no cuentan como cuota.
                if (i > 0) {
                    do {
                        cal.add(Calendar.DAY_OF_YEAR, 1)
                    } while (skipSundays && cal.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY)
                } else {
                    moveOffSunday(cal, skipSundays)
                }
            } else {
                // Semanal/mensual: cada cuota se calcula desde la primera fecha (base + i periodos), así
                // 31 ene → 28 feb → 31 mar, y un domingo movido al lunes no corre las cuotas siguientes.
                cal.timeInMillis = base
                if (frequency == FREQ_MONTHLY) cal.add(Calendar.MONTH, i) else cal.add(Calendar.WEEK_OF_YEAR, i)
                moveOffSunday(cal, skipSundays)
            }
            ScheduledInstallment(firstNumber + i, amount, if (hasDueDate) cal.timeInMillis else 0L)
        }
    }

    private fun moveOffSunday(cal: Calendar, skipSundays: Boolean) {
        while (skipSundays && cal.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
    }
}
