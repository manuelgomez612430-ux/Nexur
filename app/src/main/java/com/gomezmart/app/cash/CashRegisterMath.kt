package com.gomezmart.app.cash

import com.gomezmart.app.data.CashSessionEntity
import com.gomezmart.app.data.ExpenseEntity
import com.gomezmart.app.data.SaleEntity
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.UUID
import kotlin.math.abs
import kotlin.math.round

/**
 * Lógica pura del control de caja (sin Android), para poder probarla con JUnit.
 *
 * Efectivo esperado en el cajón =
 *   base inicial + ventas en efectivo + ingresos manuales − gastos pagados − egresos/retiros manuales.
 */
object CashRegisterMath {

    const val TYPE_IN = "INGRESO"
    const val TYPE_OUT = "EGRESO"
    const val TYPE_WITHDRAWAL = "RETIRO"

    const val METHOD_CASH = "EFECTIVO"
    const val METHOD_DIGITAL = "DIGITAL"
    const val METHOD_CARD = "TARJETA"

    /** Movimiento manual de efectivo durante el turno (no es una venta ni un gasto registrado). */
    data class Movement(
        var id: String = UUID.randomUUID().toString(),
        var type: String = TYPE_IN,
        var amount: Double = 0.0,
        var note: String = "",
        var time: Long = System.currentTimeMillis(),
        var by: String = ""
    ) {
        val isIncome: Boolean get() = type == TYPE_IN
    }

    data class Denomination(val value: Double, val isCoin: Boolean) {
        val cents: Long get() = round(value * 100.0).toLong()
        val key: String get() = cents.toString()
    }

    data class Summary(
        val initialAmount: Double,
        val cashSales: Double,
        val digitalSales: Double,
        val cardSales: Double,
        val otherSales: Double,
        val expenses: Double,
        val manualIn: Double,
        val manualOut: Double,
        val ticketCount: Int,
        val expenseCount: Int
    ) {
        val totalSales: Double get() = cashSales + digitalSales + cardSales + otherSales
        val expectedCash: Double get() = roundMoney(initialAmount + cashSales + manualIn - expenses - manualOut)
        val averageTicket: Double get() = if (ticketCount > 0) totalSales / ticketCount else 0.0
    }

    enum class Balance { EXACT, OVER, SHORT }

    private val gson = Gson()

    fun roundMoney(value: Double): Double = round(value * 100.0) / 100.0

    fun balanceOf(difference: Double): Balance = when {
        abs(difference) < 0.005 -> Balance.EXACT
        difference > 0 -> Balance.OVER
        else -> Balance.SHORT
    }

    // ---------------------------------------------------------------- JSON

    fun parseMovements(json: String?): List<Movement> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val type = object : TypeToken<List<Movement>>() {}.type
            gson.fromJson<List<Movement>>(json, type).orEmpty()
                .filter { it.amount.isFinite() && it.amount > 0 }
        }.getOrDefault(emptyList())
    }

    fun movementsToJson(list: List<Movement>): String = if (list.isEmpty()) "" else gson.toJson(list)

    /** Conteo por denominación: clave = valor en céntimos ("20000" = 200.00), valor = cantidad. */
    fun parseCount(json: String?): Map<String, Int> {
        if (json.isNullOrBlank()) return emptyMap()
        return runCatching {
            val type = object : TypeToken<Map<String, Int>>() {}.type
            gson.fromJson<Map<String, Int>>(json, type).orEmpty().filterValues { it > 0 }
        }.getOrDefault(emptyMap())
    }

    fun countToJson(count: Map<String, Int>): String {
        val clean = count.filterValues { it > 0 }
        return if (clean.isEmpty()) "" else gson.toJson(clean)
    }

    fun countTotal(count: Map<String, Int>): Double {
        var cents = 0L
        count.forEach { (key, qty) -> cents += (key.toLongOrNull() ?: 0L) * qty.coerceAtLeast(0) }
        return cents / 100.0
    }

    // ---------------------------------------------------------------- Denominaciones

    private fun bills(vararg v: Double) = v.map { Denomination(it, false) }
    private fun coins(vararg v: Double) = v.map { Denomination(it, true) }

    /** Billetes y monedas en circulación. Vacío = la moneda solo admite ingresar el total. */
    fun denominationsFor(currencyCode: String?): List<Denomination> = when (currencyCode?.uppercase()) {
        "PEN" -> bills(200.0, 100.0, 50.0, 20.0, 10.0) + coins(5.0, 2.0, 1.0, 0.5, 0.2, 0.1)
        "USD" -> bills(100.0, 50.0, 20.0, 10.0, 5.0, 1.0) + coins(0.25, 0.1, 0.05, 0.01)
        "EUR" -> bills(200.0, 100.0, 50.0, 20.0, 10.0, 5.0) + coins(2.0, 1.0, 0.5, 0.2, 0.1, 0.05)
        "MXN" -> bills(1000.0, 500.0, 200.0, 100.0, 50.0, 20.0) + coins(10.0, 5.0, 2.0, 1.0, 0.5)
        "COP" -> bills(100000.0, 50000.0, 20000.0, 10000.0, 5000.0, 2000.0) + coins(1000.0, 500.0, 200.0, 100.0, 50.0)
        "CLP" -> bills(20000.0, 10000.0, 5000.0, 2000.0, 1000.0) + coins(500.0, 100.0, 50.0, 10.0)
        "BOB" -> bills(200.0, 100.0, 50.0, 20.0, 10.0) + coins(5.0, 2.0, 1.0, 0.5, 0.2, 0.1)
        "BRL" -> bills(200.0, 100.0, 50.0, 20.0, 10.0, 5.0, 2.0) + coins(1.0, 0.5, 0.25, 0.1, 0.05)
        "ARS" -> bills(20000.0, 10000.0, 2000.0, 1000.0, 500.0, 200.0, 100.0)
        "GTQ" -> bills(200.0, 100.0, 50.0, 20.0, 10.0, 5.0, 1.0) + coins(0.5, 0.25, 0.1, 0.05)
        "PYG" -> bills(100000.0, 50000.0, 20000.0, 10000.0, 5000.0, 2000.0) + coins(1000.0, 500.0, 100.0, 50.0)
        "UYU" -> bills(2000.0, 1000.0, 500.0, 200.0, 100.0, 50.0) + coins(10.0, 5.0, 2.0, 1.0)
        else -> emptyList()
    }

    // ---------------------------------------------------------------- Cálculo

    fun windowEnd(session: CashSessionEntity, now: Long = System.currentTimeMillis()): Long =
        session.endTime ?: now

    fun salesInWindow(session: CashSessionEntity, sales: List<SaleEntity>, now: Long = System.currentTimeMillis()): List<SaleEntity> {
        val end = windowEnd(session, now)
        return sales.filter { !it.isDeleted && it.timestamp >= session.startTime && it.timestamp <= end }
    }

    /** Solo cuentan los gastos ya pagados dentro del turno (los programados a futuro aún no salen del cajón). */
    fun expensesInWindow(session: CashSessionEntity, expenses: List<ExpenseEntity>, now: Long = System.currentTimeMillis()): List<ExpenseEntity> {
        val end = windowEnd(session, now)
        return expenses.filter { !it.isDeleted && it.isPaid && it.fecha >= session.startTime && it.fecha <= end }
    }

    fun summarize(
        session: CashSessionEntity,
        sales: List<SaleEntity>,
        expenses: List<ExpenseEntity>,
        movements: List<Movement> = parseMovements(session.movementsJson),
        now: Long = System.currentTimeMillis()
    ): Summary {
        val s = salesInWindow(session, sales, now)
        val e = expensesInWindow(session, expenses, now)
        var cash = 0.0; var digital = 0.0; var card = 0.0; var other = 0.0
        s.forEach {
            when (it.paymentMethod.trim().uppercase()) {
                METHOD_CASH, "" -> cash += it.total
                METHOD_DIGITAL, "YAPE", "PLIN", "TRANSFERENCIA" -> digital += it.total
                METHOD_CARD -> card += it.total
                else -> other += it.total
            }
        }
        val tickets = s.map { it.transactionId.ifBlank { it.id } }.toSet().size
        return Summary(
            initialAmount = session.initialAmount,
            cashSales = roundMoney(cash),
            digitalSales = roundMoney(digital),
            cardSales = roundMoney(card),
            otherSales = roundMoney(other),
            expenses = roundMoney(e.sumOf { it.monto }),
            manualIn = roundMoney(movements.filter { it.isIncome }.sumOf { it.amount }),
            manualOut = roundMoney(movements.filter { !it.isIncome }.sumOf { it.amount }),
            ticketCount = tickets,
            expenseCount = e.size
        )
    }

    /**
     * Efectivo esperado de un cierre ya guardado. Los cierres nuevos lo guardan (`expectedCash`);
     * para los antiguos se recalcula con las ventas locales y, si no hay, se usa la fórmula anterior.
     */
    fun expectedForClosed(session: CashSessionEntity, sales: List<SaleEntity>?, expenses: List<ExpenseEntity>?): Double {
        session.expectedCash?.let { return it }
        if (sales != null && expenses != null) {
            val windowSales = salesInWindow(session, sales)
            if (windowSales.isNotEmpty() || session.totalSales == 0.0) {
                return summarize(session, sales, expenses).expectedCash
            }
        }
        return roundMoney(session.initialAmount + session.totalSales - session.totalExpenses)
    }

    /** Aplica a la sesión los totales del cierre (para historial, sincronización y reportes). */
    fun closeSession(
        session: CashSessionEntity,
        summary: Summary,
        countedCash: Double,
        count: Map<String, Int>,
        note: String,
        nextFloat: Double?,
        closedBy: String,
        now: Long = System.currentTimeMillis()
    ): CashSessionEntity = session.copy(
        isOpen = false,
        endTime = now,
        updatedAt = now,
        totalSales = summary.totalSales,
        totalExpenses = summary.expenses,
        actualAmount = roundMoney(countedCash),
        expectedCash = summary.expectedCash,
        cashSales = summary.cashSales,
        digitalSales = summary.digitalSales,
        cardSales = summary.cardSales,
        cashIn = summary.manualIn,
        cashOut = summary.manualOut,
        ticketCount = summary.ticketCount,
        countJson = countToJson(count),
        note = note.trim().ifBlank { null },
        nextFloat = nextFloat?.let { roundMoney(it) },
        closedBy = closedBy,
        isSynced = false
    )
}
