package com.gomezmart.app.pos

import kotlin.math.ceil
import kotlin.math.roundToLong

data class PosChangeResult(
    val total: Double,
    val received: Double?,
    val change: Double,
    val missing: Double,
    val isExact: Boolean,
    val isSufficient: Boolean
)

/**
 * Calculadora pura de vuelto y billetes rápidos sugeridos para cobro en efectivo.
 */
object PosChangeCalculator {

    private val STANDARD_BILLS = listOf(5.0, 10.0, 20.0, 50.0, 100.0, 200.0)

    fun round2(value: Double): Double {
        if (value.isNaN() || value.isInfinite()) return 0.0
        return (value * 100.0).roundToLong() / 100.0
    }

    /**
     * Si [received] es null (campo vacío), se asume pago exacto para permitir confirmar en 1 toque.
     */
    fun calculate(total: Double, received: Double?): PosChangeResult {
        val safeTotal = round2(total.coerceAtLeast(0.0))
        if (received == null) {
            return PosChangeResult(
                total = safeTotal,
                received = null,
                change = 0.0,
                missing = 0.0,
                isExact = true,
                isSufficient = true
            )
        }
        val safeReceived = round2(received.coerceAtLeast(0.0))
        val diff = round2(safeReceived - safeTotal)
        return when {
            diff == 0.0 -> PosChangeResult(
                total = safeTotal,
                received = safeReceived,
                change = 0.0,
                missing = 0.0,
                isExact = true,
                isSufficient = true
            )
            diff > 0.0 -> PosChangeResult(
                total = safeTotal,
                received = safeReceived,
                change = diff,
                missing = 0.0,
                isExact = false,
                isSufficient = true
            )
            else -> PosChangeResult(
                total = safeTotal,
                received = safeReceived,
                change = 0.0,
                missing = round2(-diff),
                isExact = false,
                isSufficient = false
            )
        }
    }

    /**
     * Devuelve hasta 5 montos útiles: primero el monto exacto, luego redondeos y billetes comunes > total.
     */
    fun suggestQuickAmounts(total: Double, maxSuggestions: Int = 5): List<Double> {
        val safeTotal = round2(total.coerceAtLeast(0.0))
        if (safeTotal <= 0.0) return emptyList()

        val candidates = linkedSetOf<Double>()
        candidates.add(safeTotal)

        // Siguiente múltiplo útil de 5 o 10 si supera el total
        val nextFive = ceil(safeTotal / 5.0) * 5.0
        if (nextFive > safeTotal) candidates.add(round2(nextFive))

        val nextTen = ceil(safeTotal / 10.0) * 10.0
        if (nextTen > safeTotal) candidates.add(round2(nextTen))

        for (bill in STANDARD_BILLS) {
            if (bill > safeTotal) {
                candidates.add(bill)
            }
        }

        // Si el total excede 200, sugerir múltiplos de 50 / 100 por encima
        if (safeTotal >= 200.0) {
            val nextFifty = ceil(safeTotal / 50.0) * 50.0
            if (nextFifty > safeTotal) candidates.add(round2(nextFifty))
            val nextHundred = ceil(safeTotal / 100.0) * 100.0
            if (nextHundred > safeTotal) candidates.add(round2(nextHundred))
        }

        val exact = candidates.first()
        val others = candidates.drop(1).sorted()
        return (listOf(exact) + others).take(maxSuggestions.coerceAtLeast(1))
    }
}
