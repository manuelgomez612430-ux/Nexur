package com.gomezmart.app.util

import com.gomezmart.app.data.LoanSimulationResult
import com.gomezmart.app.data.LoanStoreConfig
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Motor matemático puro y transparente para el simulador interactivo de préstamos.
 * Genera cuotas estimadas, equivalente anual referencial (APR/TEA) y ejemplo representativo legal.
 */
object LoanSimulatorCalculator {

    fun termToDays(termCount: Int, termUnit: String): Int {
        val safeCount = max(0, termCount)
        return when (termUnit.uppercase(Locale.ROOT)) {
            LoanStoreConfig.UNIT_DAYS -> safeCount
            LoanStoreConfig.UNIT_WEEKS -> safeCount * 7
            else -> safeCount * 30
        }
    }

    fun termToMonths(termCount: Int, termUnit: String): Double {
        return termToDays(termCount, termUnit) / 30.0
    }

    /**
     * Convierte cualquier tasa declarada (semanal, quincenal, mensual o anual) a tasa mensual decimal.
     */
    fun toMonthlyRateDecimal(ratePercent: Double, interestPeriod: String): Double {
        if (ratePercent <= 0.0) return 0.0
        val decimal = ratePercent / 100.0
        return when (interestPeriod.uppercase(Locale.ROOT)) {
            LoanStoreConfig.PERIOD_WEEKLY -> decimal * (30.0 / 7.0)
            LoanStoreConfig.PERIOD_BIWEEKLY -> decimal * 2.0
            LoanStoreConfig.PERIOD_ANNUAL -> decimal / 12.0
            else -> decimal
        }
    }

    /**
     * Calcula la tasa nominal anual aproximada (%) para transparencia comparativa.
     */
    fun toNominalAnnualRatePercent(ratePercent: Double, interestPeriod: String): Double {
        if (ratePercent <= 0.0) return 0.0
        return when (interestPeriod.uppercase(Locale.ROOT)) {
            LoanStoreConfig.PERIOD_WEEKLY -> ratePercent * 52.0
            LoanStoreConfig.PERIOD_BIWEEKLY -> ratePercent * 24.0
            LoanStoreConfig.PERIOD_ANNUAL -> ratePercent
            else -> ratePercent * 12.0
        }
    }

    /**
     * Calcula la cantidad de cuotas según el plazo elegido y la frecuencia de pago.
     */
    fun computeInstallmentCount(termCount: Int, termUnit: String, frequency: String): Int {
        val totalDays = max(1, termToDays(termCount, termUnit))
        val freqDays = when (frequency.uppercase(Locale.ROOT)) {
            LoanStoreConfig.FREQ_WEEKLY -> 7.0
            LoanStoreConfig.FREQ_BIWEEKLY -> 15.0
            else -> 30.0
        }
        return max(1, ceil(totalDays / freqDays).roundToInt())
    }

    /**
     * Simula un préstamo con desglose completo y ejemplo representativo transparente.
     */
    fun simulate(
        principal: Double,
        termCount: Int,
        termUnit: String,
        frequency: String,
        interestRatePercent: Double,
        interestPeriod: String,
        calculationMode: String,
        currencySymbol: String,
        feesNote: String = ""
    ): LoanSimulationResult {
        val safePrincipal = max(0.0, principal)
        val safeTerm = max(1, termCount)
        val durationMonths = max(1.0 / 30.0, termToMonths(safeTerm, termUnit))
        val installments = computeInstallmentCount(safeTerm, termUnit, frequency)
        val monthlyRate = toMonthlyRateDecimal(interestRatePercent, interestPeriod)
        val annualRatePercent = toNominalAnnualRatePercent(interestRatePercent, interestPeriod)

        val totalPayable: Double
        val totalInterest: Double
        val installmentAmount: Double

        if (calculationMode.equals(LoanStoreConfig.MODE_AMORTIZED_FRENCH, ignoreCase = true) && monthlyRate > 0.0) {
            val periodRate = when (frequency.uppercase(Locale.ROOT)) {
                LoanStoreConfig.FREQ_WEEKLY -> monthlyRate * (7.0 / 30.0)
                LoanStoreConfig.FREQ_BIWEEKLY -> monthlyRate * 0.5
                else -> monthlyRate
            }
            if (periodRate > 0.0 && installments > 0) {
                val factor = (1.0 + periodRate).pow(installments)
                installmentAmount = safePrincipal * (periodRate * factor) / (factor - 1.0)
                totalPayable = installmentAmount * installments
                totalInterest = max(0.0, totalPayable - safePrincipal)
            } else {
                totalInterest = 0.0
                totalPayable = safePrincipal
                installmentAmount = safePrincipal / installments
            }
        } else {
            // Interés simple / fijo proporcional al tiempo
            totalInterest = safePrincipal * monthlyRate * durationMonths
            totalPayable = safePrincipal + totalInterest
            installmentAmount = totalPayable / installments
        }

        val unitText = LoanStoreConfig.formatUnitLabel(termUnit, safeTerm != 1)
        val freqText = when (frequency.uppercase(Locale.ROOT)) {
            LoanStoreConfig.FREQ_WEEKLY -> if (installments == 1) "cuota semanal" else "cuotas semanales"
            LoanStoreConfig.FREQ_BIWEEKLY -> if (installments == 1) "cuota quincenal" else "cuotas quincenales"
            else -> if (installments == 1) "cuota mensual" else "cuotas mensuales"
        }
        val modeLabel = if (calculationMode.equals(LoanStoreConfig.MODE_AMORTIZED_FRENCH, ignoreCase = true)) {
            "cuota fija amortizada"
        } else {
            "interés simple referencial"
        }
        val periodShort = LoanStoreConfig.formatInterestPeriodShort(interestPeriod)
        val feesClause = feesNote.trim().takeIf { it.isNotEmpty() }?.let { " $it." } ?: ""

        val example = String.format(
            Locale.US,
            "Ejemplo representativo: Por %s %s a %d %s (tasa ref. %.1f%%/%s · ~%.0f%% anual, %s), pagarías %d %s aprox. de %s %s (interés aprox. %s %s; total a pagar %s %s).%s Sujeto a evaluación.",
            currencySymbol, CurrencyManager.formatNumberGrouped(safePrincipal),
            safeTerm, unitText,
            interestRatePercent, periodShort,
            annualRatePercent, modeLabel,
            installments, freqText,
            currencySymbol, CurrencyManager.formatNumberGrouped(installmentAmount),
            currencySymbol, CurrencyManager.formatNumberGrouped(totalInterest),
            currencySymbol, CurrencyManager.formatNumberGrouped(totalPayable),
            feesClause
        )

        return LoanSimulationResult(
            principal = safePrincipal,
            termCount = safeTerm,
            termUnit = termUnit,
            frequency = frequency,
            installmentCount = installments,
            installmentAmount = installmentAmount,
            totalInterest = totalInterest,
            totalPayable = totalPayable,
            nominalAnnualRatePercent = annualRatePercent,
            calculationMode = calculationMode,
            currencySymbol = currencySymbol,
            representativeExample = example
        )
    }

    /**
     * Genera opciones limpias de plazos (hasta 5 chips) dentro del rango [minTerm, maxTerm].
     */
    fun buildTermOptions(minTerm: Int, maxTerm: Int): List<Int> {
        val low = max(1, minTerm)
        val high = max(low, maxTerm)
        if (low == high) return listOf(low)
        val span = high - low
        if (span <= 4) {
            return (low..high).toList()
        }
        val result = linkedSetOf(low)
        val step = span / 4.0
        for (i in 1..3) {
            result.add((low + step * i).roundToInt().coerceIn(low, high))
        }
        result.add(high)
        return result.toList().sorted()
    }
}
