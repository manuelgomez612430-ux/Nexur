package com.gomezmart.app.performance

import com.gomezmart.app.data.LoanClientEntity
import com.gomezmart.app.data.LoanEntity
import com.gomezmart.app.data.LoanExpenseEntity
import com.gomezmart.app.data.LoanInstallmentEntity
import com.gomezmart.app.data.LoanPaymentEntity
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.roundToInt
import com.gomezmart.app.util.tr

/** Cálculo puro del Rendimiento de Préstamos: intereses, cobranza, cartera, mora y clientes. */
object LoansPerformanceEngine {

    private const val DAY = StorePerformanceEngine.DAY_MS

    data class Summary(val interest: Double, val collected: Double, val lent: Double, val expenses: Double, val expected: Double, val expectedPaid: Double) {
        val net: Double get() = interest - expenses
        val collectionPct: Int? get() = if (expected > 0.009) ((expectedPaid / expected) * 100).roundToInt().coerceIn(0, 100) else null
        val isEmpty: Boolean get() = collected <= 0 && lent <= 0 && expenses <= 0 && expected <= 0
    }

    data class Aging(val current: Double, val d1to7: Double, val d8to30: Double, val over30: Double) {
        val total: Double get() = current + d1to7 + d8to30 + over30
        val overdue: Double get() = d1to7 + d8to30 + over30
        val moraPct: Double get() = if (total > 0.009) overdue * 100 / total else 0.0
    }

    data class ClientLine(val name: String, val detail: String)

    data class Result(
        val current: Summary,
        val previous: Summary,
        val dailyNow: List<Double>,
        val dailyBefore: List<Double>,
        val capitalInStreet: Double,
        val activeLoans: Int,
        val aging: Aging,
        val returnPct: Double,
        val next4Weeks: List<Double>,
        val activeClients: Int,
        val punctualPct: Int,
        val renewPct: Int,
        val best: ClientLine?,
        val riskiest: ClientLine?,
        val riskiestOverdue: Double,
        val dueToday: Int,
        val dueTodayAmount: Double,
        val health: StorePerformanceEngine.Health,
        val insights: List<StorePerformanceEngine.Insight>,
        val monthly: List<Pair<String, Summary>>
    )

    private fun ratio(l: LoanEntity) = if (l.totalToPay > 0.0) (l.totalToPay - l.amount) / l.totalToPay else 0.0

    fun summarize(
        loans: Map<String, LoanEntity>, payments: List<LoanPaymentEntity>, insts: List<LoanInstallmentEntity>,
        expenses: List<LoanExpenseEntity>, from: Long, to: Long, now: Long
    ): Summary {
        val ins = payments.filter { it.type == 0 && it.timestamp in from..to }
        val interest = ins.sumOf { p -> (loans[p.loanId]?.let { p.amount * ratio(it) } ?: 0.0) + p.lateFeeAmount }
        val lent = loans.values.filter { it.startDate in from..to }.sumOf { it.amount } +
            payments.filter { it.type == 1 && it.timestamp in from..to }.sumOf { it.amount }
        val dueUntil = minOf(to, now)
        val due = insts.filter { it.loanId in loans && it.dueDate in from..dueUntil }
        return Summary(
            interest = interest,
            collected = ins.sumOf { it.amount + it.lateFeeAmount },
            lent = lent,
            expenses = expenses.filter { it.timestamp in from..to }.sumOf { it.amount },
            expected = due.sumOf { it.amount },
            expectedPaid = due.sumOf { minOf(it.amountPaid, it.amount) }
        )
    }

    fun aging(insts: List<LoanInstallmentEntity>, activeIds: Set<String>, now: Long): Aging {
        var cur = 0.0; var a = 0.0; var b = 0.0; var c = 0.0
        insts.filter { it.loanId in activeIds && it.status != "PAID" }.forEach { i ->
            val left = (i.amount - i.amountPaid).coerceAtLeast(0.0)
            if (left <= 0.009) return@forEach
            val late = if (i.dueDate in 1 until now) ((now - i.dueDate) / DAY).toInt() + 1 else 0
            when {
                late <= 0 -> cur += left
                late <= 7 -> a += left
                late <= 30 -> b += left
                else -> c += left
            }
        }
        return Aging(cur, a, b, c)
    }

    fun compute(
        loansAll: List<LoanEntity>,
        installmentsAll: List<LoanInstallmentEntity>,
        paymentsAll: List<LoanPaymentEntity>,
        expensesAll: List<LoanExpenseEntity>,
        clientsAll: List<LoanClientEntity>,
        from: Long, to: Long, prevFrom: Long, prevTo: Long, now: Long,
        tz: TimeZone = TimeZone.getDefault()
    ): Result {
        val loans = loansAll.filter { !it.isDeleted }.associateBy { it.id }
        val insts = installmentsAll.filter { !it.isDeleted }
        val pays = paymentsAll.filter { !it.isDeleted }
        val expenses = expensesAll.filter { !it.isDeleted && !it.isPersonal && it.isPaid }
        val cur = summarize(loans, pays, insts, expenses, from, to, now)
        val prev = summarize(loans, pays, insts, expenses, prevFrom, prevTo, now)
        val days = (((to - from) / DAY) + 1).toInt().coerceIn(1, 366)

        fun daily(start: Long): List<Double> {
            var acc = 0.0
            return (0 until days).map { i -> val s = summarize(loans, pays, emptyList(), expenses, start + i * DAY, start + (i + 1) * DAY - 1, now); acc += s.net; acc }
        }

        val active = loans.values.filter { it.status == "ACTIVE" || it.status == "OVERDUE" }
        val activeIds = active.map { it.id }.toSet()
        val paidByLoan = insts.groupBy { it.loanId }.mapValues { it.value.sumOf { i -> i.amountPaid } }
        val capital = active.sumOf { l -> (l.amount - (paidByLoan[l.id] ?: 0.0) * (1 - ratio(l))).coerceAtLeast(0.0) }
        val aging = aging(insts, activeIds, now)
        val returnPct = if (capital > 0.009) cur.interest * 100 / capital else 0.0

        val startToday = Calendar.getInstance(tz).apply {
            timeInMillis = now; set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val unpaid = insts.filter { it.loanId in activeIds && it.status != "PAID" }
        val next4 = (0 until 4).map { w ->
            val s = startToday + w * 7 * DAY
            unpaid.filter { it.dueDate in s until s + 7 * DAY }.sumOf { (it.amount - it.amountPaid).coerceAtLeast(0.0) }
        }
        val today = unpaid.filter { it.dueDate in startToday until startToday + DAY }

        // Clientes
        val clientNames = clientsAll.filter { !it.isDeleted }.associate { it.id to it.name }
        val loansByClient = loans.values.groupBy { it.clientId }
        val overdueByLoan = unpaid.filter { it.dueDate in 1 until now }.groupBy { it.loanId }
            .mapValues { it.value.sumOf { i -> (i.amount - i.amountPaid).coerceAtLeast(0.0) } }
        val activeClients = active.map { it.clientId }.toSet()
        val overdueClients = active.filter { (overdueByLoan[it.id] ?: 0.0) > 0.009 }.map { it.clientId }.toSet()
        val punctual = if (activeClients.isNotEmpty()) (activeClients.size - overdueClients.size) * 100 / activeClients.size else 0
        val withLoans = loansByClient.filterKeys { it.isNotBlank() }
        val renew = if (withLoans.isNotEmpty()) withLoans.count { it.value.size > 1 } * 100 / withLoans.size else 0
        val clientOverdue = active.groupBy { it.clientId }.mapValues { (_, ls) -> ls.sumOf { overdueByLoan[it.id] ?: 0.0 } }
        val riskiest = clientOverdue.filter { it.value > 0.009 }.maxByOrNull { it.value }
        val lateInsts = insts.filter { it.dueDate in 1 until now && (it.status != "PAID") }.map { it.loanId }.toSet()
        val best = withLoans.filter { (_, ls) -> ls.none { it.id in lateInsts } && ls.any { it.status == "PAID" } }
            .maxByOrNull { (_, ls) -> ls.count { it.status == "PAID" } }
        fun name(id: String) = clientNames[id]?.takeIf { it.isNotBlank() } ?: "Cliente"

        val health = health(cur, prev, aging)
        val insights = mutableListOf<StorePerformanceEngine.Insight>()
        if (today.isNotEmpty()) insights += StorePerformanceEngine.Insight(tr(com.gomezmart.app.R.string.c_hoy_por_recuerda_cobrar, today.size, if (today.size == 1) "cuota vence" else "cuotas vencen", StorePerformanceEngine.money(today.sumOf { (it.amount - it.amountPaid).coerceAtLeast(0.0) })), StorePerformanceEngine.Insight.Action.DEBTORS)
        riskiest?.let { (id, amt) ->
            val n = unpaid.count { it.dueDate in 1 until now && loans[it.loanId]?.clientId == id }
            insights += StorePerformanceEngine.Insight(tr(com.gomezmart.app.R.string.c_tiene_evita_renovarle_sin_garantia, name(id), n, if (n == 1) "cuota atrasada" else "cuotas atrasadas", StorePerformanceEngine.money(amt)))
        }
        if (next4[0] > 0) insights += StorePerformanceEngine.Insight(tr(com.gomezmart.app.R.string.c_esta_semana_deben_entrar_en_cuotas, StorePerformanceEngine.money(next4[0])))
        if (aging.over30 > 0.009) insights += StorePerformanceEngine.Insight(tr(com.gomezmart.app.R.string.c_lleva_mas_de_30_dias_vencido, StorePerformanceEngine.money(aging.over30)))

        val monthly = run {
            val names = listOf("Ene", "Feb", "Mar", "Abr", "May", "Jun", "Jul", "Ago", "Sep", "Oct", "Nov", "Dic")
            val c = Calendar.getInstance(tz).apply {
                timeInMillis = now; set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0); add(Calendar.MONTH, -11)
            }
            (0 until 12).map {
                val s = c.timeInMillis
                val label = names[c.get(Calendar.MONTH)]
                c.add(Calendar.MONTH, 1)
                label to summarize(loans, pays, insts, expenses, s, c.timeInMillis - 1, now)
            }
        }

        return Result(
            cur, prev, daily(from), daily(prevFrom), capital, active.size, aging, returnPct, next4,
            activeClients.size, punctual, renew,
            best?.let { ClientLine(name(it.key), tr(com.gomezmart.app.R.string.c_prestamos_pagados_0_atrasos, it.value.count { l -> l.status == "PAID" })) },
            riskiest?.let { ClientLine(name(it.key), StorePerformanceEngine.money(it.value) + " vencido") },
            riskiest?.value ?: 0.0,
            today.size, today.sumOf { (it.amount - it.amountPaid).coerceAtLeast(0.0) },
            health, insights.take(4), monthly
        )
    }

    fun health(cur: Summary, prev: Summary, aging: Aging): StorePerformanceEngine.Health {
        if (cur.isEmpty && aging.total <= 0.009) return StorePerformanceEngine.Health(0, "Sin movimientos", listOf(false to "Registra préstamos y cobros para calcular tu salud"))
        val signals = mutableListOf<Pair<Boolean, String>>()
        var score = 0
        val mora = aging.moraPct
        score += when { mora < 5 -> 25; mora < 10 -> 16; mora < 20 -> 8; else -> 2 }
        signals += if (mora < 10) true to "Mora controlada (${"%.1f".format(mora)}%)" else false to "Mora alta (${"%.1f".format(mora)}%)"
        val col = cur.collectionPct
        score += when { col == null -> 15; col >= 90 -> 25; col >= 75 -> 15; else -> 5 }
        if (col != null) signals += if (col >= 85) true to "Cobraste el $col% de lo que vencía" else false to "Solo cobraste el $col% de lo que vencía"
        val growth = StorePerformanceEngine.pctChange(cur.net, prev.net)
        score += when { growth == null -> 15; growth >= 5 -> 25; growth >= -5 -> 17; else -> 6 }
        if (growth != null) signals += if (growth >= 0) true to "Ganas más que el periodo anterior" else false to "Ganas ${-growth}% menos que el periodo anterior"
        val margin = if (cur.interest > 0) (cur.net / cur.interest) * 100 else 0.0
        score += when { margin >= 70 -> 25; margin >= 40 -> 15; cur.interest <= 0 -> 10; else -> 5 }
        if (cur.expenses > 0 && margin < 40) signals += false to "Tus gastos se comen parte de los intereses"
        val label = when { score >= 75 -> "Buena"; score >= 50 -> "Regular"; else -> "En riesgo" }
        return StorePerformanceEngine.Health(score.coerceIn(0, 100), label, signals)
    }
}
