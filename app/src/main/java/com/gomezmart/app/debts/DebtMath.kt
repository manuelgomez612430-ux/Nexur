package com.gomezmart.app.debts

import com.gomezmart.app.data.DebtDetailEntity
import com.gomezmart.app.data.DebtorEntity
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.round

/**
 * Lógica pura del control de deudas (sin Android), para poder probarla con JUnit.
 *
 * Modelo (sin migración de Room):
 * - `debtors.deudaTotal` es el saldo oficial del cliente.
 * - `debts` (DebtDetailEntity) es el historial: monto > 0 = fiado, monto < 0 = abono.
 * - Los deudores creados antes del historial no tienen movimientos; la diferencia entre
 *   el saldo y la suma del historial se muestra como un "saldo anterior" (no se guarda).
 */
object DebtMath {

    const val CONCEPT_PAYMENT = "Abono"
    const val CONCEPT_INITIAL = "Deuda inicial"
    const val CONCEPT_CHARGE = "Fiado"

    /** Días para considerar que una deuda "vence pronto". */
    const val DUE_SOON_DAYS = 3

    enum class Status { PAID, OVERDUE, DUE_TODAY, DUE_SOON, ON_TIME, NO_DATE }

    enum class Sort { AMOUNT, OLDEST, DUE_DATE, NAME }

    enum class Filter { ALL, OVERDUE, DUE_SOON, NO_DATE, PAID }

    /** Un movimiento del historial ya listo para mostrar. [isSynthetic] = saldo anterior calculado. */
    data class Entry(
        val id: String,
        val amount: Double,
        val time: Long,
        val concept: String,
        val isSynthetic: Boolean = false
    ) {
        val isPayment: Boolean get() = amount < 0
    }

    data class Row(val entry: Entry, val balanceAfter: Double)

    /** Ficha calculada de un cliente. */
    data class Profile(
        val debtor: DebtorEntity,
        val entries: List<Entry>,
        val status: Status,
        val oldestUnpaidSince: Long?,
        val totalCharged: Double,
        val totalPaid: Double,
        val lastPayment: Entry?
    ) {
        val balance: Double get() = debtor.deudaTotal.coerceAtLeast(0.0)
    }

    data class Summary(
        val pending: Double,
        val overdue: Double,
        val overdueCount: Int,
        val dueSoonCount: Int,
        val activeCount: Int,
        val paidCount: Int,
        val collectedThisMonth: Double,
        val chargedThisMonth: Double,
        /** Saldo por antigüedad: 0-30, 31-60, 61-90, más de 90 días. */
        val aging: DoubleArray
    )

    fun roundMoney(value: Double): Double = round(value * 100.0) / 100.0

    fun isZero(value: Double): Boolean = abs(value) < 0.005

    // ------------------------------------------------------------------ historial

    /**
     * Historial en orden cronológico. Si el saldo no coincide con la suma de los movimientos
     * (clientes antiguos o abonos hechos antes del historial) se agrega un ajuste calculado al inicio.
     */
    fun entriesFor(debtor: DebtorEntity, details: List<DebtDetailEntity>): List<Entry> {
        val real = details
            .filter { !it.isDeleted && it.debtorId == debtor.id && !isZero(it.monto) }
            .map { Entry(it.id, it.monto, it.fecha, it.concepto) }
            .sortedBy { it.time }
        val diff = roundMoney(debtor.deudaTotal - real.sumOf { it.amount })
        if (isZero(diff)) return real
        val first = real.firstOrNull()?.time
        val startTime = listOfNotNull(first?.minus(1), debtor.ultimaActualizacion.takeIf { it > 0 }).minOrNull()
            ?: System.currentTimeMillis()
        val synthetic = Entry(
            id = "legacy-${debtor.id}",
            amount = diff,
            time = startTime,
            concept = if (diff > 0) "Saldo anterior" else "Abonos anteriores",
            isSynthetic = true
        )
        return listOf(synthetic) + real
    }

    /** Historial con el saldo después de cada movimiento, del más reciente al más antiguo. */
    fun runningBalance(entries: List<Entry>): List<Row> {
        var balance = 0.0
        return entries.sortedBy { it.time }
            .map { e -> balance = roundMoney(balance + e.amount); Row(e, balance.coerceAtLeast(0.0)) }
            .reversed()
    }

    /**
     * Fecha del fiado más antiguo que sigue sin pagarse (los abonos cancelan primero lo más viejo).
     * null si no debe nada.
     */
    fun oldestUnpaidSince(entries: List<Entry>): Long? {
        val charges = ArrayDeque<Pair<Long, Double>>()
        var credit = 0.0
        entries.sortedBy { it.time }.forEach { e ->
            if (e.amount > 0) {
                var amount = e.amount
                if (credit > 0) {
                    val used = minOf(credit, amount)
                    credit -= used
                    amount -= used
                }
                if (amount > 0.004) charges.addLast(e.time to amount)
            } else {
                var pay = -e.amount
                while (pay > 0.004 && charges.isNotEmpty()) {
                    val (t, a) = charges.removeFirst()
                    if (a > pay) {
                        charges.addFirst(t to a - pay)
                        pay = 0.0
                    } else {
                        pay -= a
                    }
                }
                if (pay > 0.004) credit += pay
            }
        }
        return charges.firstOrNull()?.first
    }

    // ------------------------------------------------------------------ estado

    fun startOfDay(time: Long, tz: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(tz).apply {
            timeInMillis = time
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    /** Días de calendario entre hoy y la fecha (negativo = ya pasó). */
    fun daysUntil(target: Long, now: Long, tz: TimeZone = TimeZone.getDefault()): Int {
        val a = startOfDay(now, tz)
        val b = startOfDay(target, tz)
        return Math.round((b - a).toDouble() / TimeUnit.DAYS.toMillis(1)).toInt()
    }

    fun statusOf(debtor: DebtorEntity, now: Long, tz: TimeZone = TimeZone.getDefault()): Status {
        if (debtor.deudaTotal <= 0.004) return Status.PAID
        if (debtor.fechaCobro <= 0L) return Status.NO_DATE
        val days = daysUntil(debtor.fechaCobro, now, tz)
        return when {
            days < 0 -> Status.OVERDUE
            days == 0 -> Status.DUE_TODAY
            days <= DUE_SOON_DAYS -> Status.DUE_SOON
            else -> Status.ON_TIME
        }
    }

    fun profileOf(debtor: DebtorEntity, details: List<DebtDetailEntity>, now: Long, tz: TimeZone = TimeZone.getDefault()): Profile {
        val entries = entriesFor(debtor, details)
        return Profile(
            debtor = debtor,
            entries = entries,
            status = statusOf(debtor, now, tz),
            oldestUnpaidSince = if (debtor.deudaTotal > 0.004) oldestUnpaidSince(entries) ?: debtor.ultimaActualizacion else null,
            totalCharged = roundMoney(entries.filter { it.amount > 0 }.sumOf { it.amount }),
            totalPaid = roundMoney(entries.filter { it.amount < 0 }.sumOf { -it.amount }),
            lastPayment = entries.filter { it.isPayment && !it.isSynthetic }.maxByOrNull { it.time }
        )
    }

    // ------------------------------------------------------------------ resumen

    fun startOfMonth(now: Long, tz: TimeZone = TimeZone.getDefault()): Long =
        Calendar.getInstance(tz).apply {
            timeInMillis = startOfDay(now, tz)
            set(Calendar.DAY_OF_MONTH, 1)
        }.timeInMillis

    fun summarize(profiles: List<Profile>, now: Long, tz: TimeZone = TimeZone.getDefault()): Summary {
        val monthStart = startOfMonth(now, tz)
        val active = profiles.filter { it.status != Status.PAID }
        val overdue = active.filter { it.status == Status.OVERDUE }
        val aging = DoubleArray(4)
        active.forEach { p ->
            val days = p.oldestUnpaidSince?.let { TimeUnit.MILLISECONDS.toDays((now - it).coerceAtLeast(0)) } ?: 0L
            val bucket = when {
                days <= 30 -> 0
                days <= 60 -> 1
                days <= 90 -> 2
                else -> 3
            }
            aging[bucket] += p.balance
        }
        val realEntries = profiles.flatMap { p -> p.entries.filter { !it.isSynthetic && it.time >= monthStart } }
        return Summary(
            pending = roundMoney(active.sumOf { it.balance }),
            overdue = roundMoney(overdue.sumOf { it.balance }),
            overdueCount = overdue.size,
            dueSoonCount = active.count { it.status == Status.DUE_TODAY || it.status == Status.DUE_SOON },
            activeCount = active.size,
            paidCount = profiles.size - active.size,
            collectedThisMonth = roundMoney(realEntries.filter { it.amount < 0 }.sumOf { -it.amount }),
            chargedThisMonth = roundMoney(realEntries.filter { it.amount > 0 }.sumOf { it.amount }),
            aging = DoubleArray(4) { roundMoney(aging[it]) }
        )
    }

    // ------------------------------------------------------------------ lista

    fun matches(profile: Profile, filter: Filter): Boolean = when (filter) {
        Filter.ALL -> profile.status != Status.PAID
        Filter.OVERDUE -> profile.status == Status.OVERDUE
        Filter.DUE_SOON -> profile.status == Status.DUE_TODAY || profile.status == Status.DUE_SOON
        Filter.NO_DATE -> profile.status == Status.NO_DATE
        Filter.PAID -> profile.status == Status.PAID
    }

    fun matchesQuery(profile: Profile, query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return true
        val digits = q.filter { it.isDigit() }
        return profile.debtor.nombre.lowercase().contains(q) ||
            (digits.length >= 3 && profile.debtor.telefono.filter { it.isDigit() }.contains(digits))
    }

    fun sort(profiles: List<Profile>, sort: Sort): List<Profile> = when (sort) {
        Sort.AMOUNT -> profiles.sortedWith(compareByDescending<Profile> { it.balance }.thenBy { it.debtor.nombre.lowercase() })
        Sort.OLDEST -> profiles.sortedWith(compareBy<Profile> { it.oldestUnpaidSince ?: Long.MAX_VALUE }.thenByDescending { it.balance })
        Sort.DUE_DATE -> profiles.sortedWith(compareBy<Profile> { if (it.debtor.fechaCobro > 0 && it.balance > 0) it.debtor.fechaCobro else Long.MAX_VALUE }.thenByDescending { it.balance })
        Sort.NAME -> profiles.sortedBy { it.debtor.nombre.lowercase() }
    }

    // ------------------------------------------------------------------ abonos

    /** Validación de un abono: nunca mayor al saldo (misma regla que PaymentGuard). */
    sealed class PaymentCheck {
        object Ok : PaymentCheck()
        object NotPositive : PaymentCheck()
        object AlreadyPaid : PaymentCheck()
        data class TooMuch(val max: Double) : PaymentCheck()
    }

    fun checkPayment(amount: Double, balance: Double): PaymentCheck = when {
        !amount.isFinite() || amount <= 0.004 -> PaymentCheck.NotPositive
        balance <= 0.004 -> PaymentCheck.AlreadyPaid
        Math.round(amount * 100.0) > Math.round(balance * 100.0) -> PaymentCheck.TooMuch(roundMoney(balance))
        else -> PaymentCheck.Ok
    }

    /** Saldo resultante al anular un movimiento; null si dejaría el saldo en negativo. */
    fun balanceAfterVoid(balance: Double, entryAmount: Double): Double? {
        val result = roundMoney(balance - entryAmount)
        return if (result < -0.004) null else result.coerceAtLeast(0.0)
    }
}
