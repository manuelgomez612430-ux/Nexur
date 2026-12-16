package com.gomezmart.app.util

import com.gomezmart.app.data.LoanEntity

/**
 * Regla única para sumar deuda a un préstamo activo (Aumentar deuda / nuevo préstamo a un cliente
 * que ya debe). GoMezMart maneja UN préstamo activo por cliente: lo nuevo se suma a ese préstamo.
 *
 * Además de capital y total, actualiza lo que la limpieza automática (LoanDao.reconcilePaymentsForLoan)
 * usa para validar el plan: cantidad de cuotas y frecuencia. Y deja la tasa como tasa efectiva
 * del total, para que un préstamo sin interés + uno con interés no pierda el interés.
 */
object LoanDebtIncrease {

    fun merge(
        loan: LoanEntity,
        activeInstallmentCount: Int,
        addedAmount: Double,
        addedTotal: Double,
        addedInstallments: Int
    ): LoanEntity {
        val amount = loan.amount + addedAmount
        val totalToPay = loan.totalToPay.takeIf { it > 0.0 } ?: loan.amount
        val newTotal = totalToPay + addedTotal
        val count = activeInstallmentCount.coerceAtLeast(1) + addedInstallments.coerceAtLeast(1)
        val frequency = if (loan.frequency == LoanScheduleCalculator.FREQ_NONE || loan.frequency.isBlank()) {
            LoanScheduleCalculator.FREQ_DAILY
        } else {
            loan.frequency
        }
        return loan.copy(
            amount = amount,
            totalToPay = newTotal,
            installmentsCount = count,
            frequency = frequency,
            interestRate = effectiveRatePercent(amount, newTotal)
        )
    }

    /** Tasa que, aplicada al capital, da el total: 1000 → 1200 = 20 %. Redondeada a 2 decimales. */
    fun effectiveRatePercent(amount: Double, total: Double): Double {
        if (amount <= 0.0 || total <= amount) return 0.0
        return Math.round((total / amount - 1.0) * 10000.0) / 100.0
    }
}
