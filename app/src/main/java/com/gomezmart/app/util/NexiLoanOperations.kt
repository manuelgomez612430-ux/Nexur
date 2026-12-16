package com.gomezmart.app.util

import android.content.Context
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.LoanClientEntity
import com.gomezmart.app.data.LoanEntity
import com.gomezmart.app.data.LoanFundingSourceEntity
import com.gomezmart.app.data.LoanInstallmentEntity
import com.gomezmart.app.data.LoanPaymentEntity
import com.gomezmart.app.data.MovementLogEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Nexi crea préstamos él mismo, con las mismas reglas que la pantalla "Nuevo préstamo":
 * un solo préstamo activo por cliente (si ya tiene uno, se aumenta la deuda), cronograma con
 * LoanScheduleCalculator y LoanDebtIncrease, movimiento y sincronización.
 */
object NexiLoanOperations {

    val FREQUENCIES = listOf("DAILY", "WEEKLY", "MONTHLY", "NONE")

    fun frequencyLabel(freq: String): String = when (freq) {
        "WEEKLY" -> "Semanal"
        "MONTHLY" -> "Mensual"
        "NONE" -> "Un solo pago"
        else -> "Diario"
    }

    /** Normaliza lo que diga la IA o el usuario ("diario", "semanal", "mensual", "un pago"). */
    fun normalizeFrequency(raw: String?): String {
        val f = NexiNameMatcher.normalize(raw.orEmpty())
        return when {
            f.startsWith("seman") || f == "weekly" -> "WEEKLY"
            f.startsWith("mens") || f == "monthly" -> "MONTHLY"
            f.contains("solo") || f.contains("unico") || f == "none" || f.startsWith("un pago") -> "NONE"
            else -> "DAILY"
        }
    }

    /** Primera cuota: mañana (diario), en 7 días (semanal), en un mes (mensual o un solo pago). */
    fun firstDueDate(frequency: String, now: Long = System.currentTimeMillis()): Long =
        Calendar.getInstance().apply {
            timeInMillis = now
            when (frequency) {
                "WEEKLY" -> add(Calendar.DAY_OF_YEAR, 7)
                "MONTHLY", "NONE" -> add(Calendar.MONTH, 1)
                else -> add(Calendar.DAY_OF_YEAR, 1)
            }
        }.timeInMillis

    /** Resumen de la vista previa: total, cuota y fecha de la primera cuota. */
    fun previewLine(context: Context, amount: Double, interest: Double, installments: Int, frequency: String): String {
        val total = LoanScheduleCalculator.totalToPay(amount, interest)
        val n = if (frequency == "NONE") 1 else installments.coerceAtLeast(1)
        val cuota = LoanScheduleCalculator.splitIntoInstallments(total, n).firstOrNull() ?: total
        val df = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        return "Total a pagar **${CurrencyManager.format(total, context)}** · $n cuota(s) de " +
            "**${CurrencyManager.format(cuota, context)}** (${frequencyLabel(frequency).lowercase(Locale.getDefault())}) · " +
            "primera el ${df.format(Date(firstDueDate(frequency)))}"
    }

    suspend fun createOrIncreaseLoan(
        context: Context,
        clientName: String,
        amount: Double,
        interestPercent: Double,
        installments: Int,
        frequency: String
    ): NexiBusinessOperations.OperationResult = withContext(Dispatchers.IO) {
        val name = clientName.trim().replace(Regex("\\s+"), " ")
        if (name.length < 2) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_dime_el_nombre_del_cliente))
        if (amount <= 0.0) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_dime_el_monto_que_vas_a))
        if (interestPercent < 0.0 || interestPercent > 1000.0) {
            return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_revisa_el_interes_debe_estar_entre))
        }
        val freq = if (frequency in FREQUENCIES) frequency else "DAILY"
        val n = if (freq == "NONE") 1 else installments.coerceIn(1, 365)
        val hasPlan = freq != "NONE"

        val db = AppDatabase.getDatabase(context)
        val dao = db.loanDao()
        val sync = SyncManager(context)
        val total = LoanScheduleCalculator.totalToPay(amount, interestPercent)
        val firstDue = firstDueDate(freq)

        val existingClient = dao.getAllClientsOnce().firstOrNull {
            !it.isDeleted && NexiNameMatcher.normalize(it.name) == NexiNameMatcher.normalize(name)
        }
        val clientId = existingClient?.id ?: UUID.randomUUID().toString()
        val displayName = existingClient?.name ?: name.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
        if (existingClient == null) {
            dao.insertClient(LoanClientEntity(id = clientId, name = displayName))
            val clientLog = MovementLogEntity(
                type = "CLIENT_CREATED", title = "Nuevo Cliente",
                description = tr(com.gomezmart.app.R.string.c_cliente_registrado_por_nexi, displayName), value = "",
                colorHex = "#3B82F6", iconRes = android.R.drawable.ic_input_add
            )
            db.movementLogDao().insert(clientLog)
            sync.syncLogToCloud(clientLog)
        }

        val active = dao.getLoansByClientSync(clientId)
            .filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }
            .maxByOrNull { it.createdAt }

        val result = if (active != null) {
            // Un préstamo activo por cliente: se suma al mismo (igual que "Aumentar deuda").
            val existingInsts = dao.getInstallmentsByLoanSync(active.id).filter { !it.isDeleted }
            val nextNum = (existingInsts.maxOfOrNull { it.installmentNumber } ?: 0) + 1
            val before = active
            val updated = LoanDebtIncrease.merge(
                active, activeInstallmentCount = existingInsts.size,
                addedAmount = amount, addedTotal = total, addedInstallments = n
            ).copy(isSynced = false)
            dao.updateLoan(updated)
            val newInsts = LoanScheduleCalculator.buildSchedule(
                total = total, installments = n, frequency = freq, hasPaymentPlan = hasPlan,
                hasDueDate = true, firstDueDate = firstDue, skipSundays = false, firstNumber = nextNum
            ).map { s -> LoanInstallmentEntity(loanId = active.id, installmentNumber = s.number, amount = s.amount, dueDate = s.dueDate) }
            dao.insertInstallments(newInsts)
            val increase = LoanPaymentEntity(loanId = active.id, installmentId = null, amount = amount, type = 1, isSynced = false)
            dao.insertPayment(increase)
            sync.syncLoanToCloud(updated)
            NexiBusinessOperations.OperationResult(
                success = true,
                message = "✅ Aumenté la deuda de **$displayName** en **${CurrencyManager.format(amount, context)}** " +
                    "(+${CurrencyManager.format(total, context)} a pagar en $n cuota(s)). Ahora debe en total " +
                    tr(com.gomezmart.app.R.string.c_en_el_mismo_prestamo, CurrencyManager.format(updated.totalToPay, context)),
                undoAction = {
                    withContext(Dispatchers.IO) {
                        newInsts.forEach { dao.updateInstallment(it.copy(isDeleted = true, isSynced = false)) }
                        dao.updatePayment(increase.copy(isDeleted = true, isSynced = false))
                        val reverted = before.copy(isSynced = false)
                        dao.updateLoan(reverted)
                        sync.syncLoanToCloud(reverted)
                        sync.scheduleOfflineSync()
                        tr(com.gomezmart.app.R.string.c_quite_el_aumento_de_el_prestamo, displayName)
                    }
                }
            )
        } else {
            val loan = LoanEntity(
                clientId = clientId, amount = amount, interestRate = interestPercent, totalToPay = total,
                installmentsCount = n, frequency = freq, startDate = System.currentTimeMillis()
            )
            dao.insertLoan(loan)
            dao.insertFundingSource(LoanFundingSourceEntity(loanId = loan.id, isPersonal = false, updatedAt = System.currentTimeMillis()))
            val insts = LoanScheduleCalculator.buildSchedule(
                total = total, installments = n, frequency = freq, hasPaymentPlan = hasPlan,
                hasDueDate = true, firstDueDate = firstDue, skipSundays = false
            ).map { s -> LoanInstallmentEntity(loanId = loan.id, installmentNumber = s.number, amount = s.amount, dueDate = s.dueDate) }
            dao.insertInstallments(insts)
            sync.syncLoanToCloud(loan)
            NexiBusinessOperations.OperationResult(
                success = true,
                message = "✅ Préstamo registrado a **$displayName**: **${CurrencyManager.format(amount, context)}** " +
                    "al ${formatPercent(interestPercent)} %. " + previewLine(context, amount, interestPercent, n, freq) + ".",
                undoAction = {
                    withContext(Dispatchers.IO) {
                        insts.forEach { dao.updateInstallment(it.copy(isDeleted = true, isSynced = false)) }
                        val removed = loan.copy(isDeleted = true, isSynced = false)
                        dao.updateLoan(removed)
                        sync.syncLoanToCloud(removed)
                        sync.scheduleOfflineSync()
                        tr(com.gomezmart.app.R.string.c_anule_el_prestamo_a, displayName)
                    }
                }
            )
        }

        val log = MovementLogEntity(
            type = "LOAN_CREATED", title = if (active != null) "Aumento de deuda" else "Nuevo Préstamo",
            description = tr(com.gomezmart.app.R.string.c_prestamo_a_por_nexi_capital_total, displayName, CurrencyManager.format(amount, context), CurrencyManager.format(total, context)),
            value = CurrencyManager.format(amount, context), colorHex = "#2563EB", iconRes = android.R.drawable.ic_menu_send
        )
        db.movementLogDao().insert(log)
        sync.syncLogToCloud(log)
        sync.scheduleOfflineSync()
        result
    }

    private fun formatPercent(v: Double): String =
        if (v % 1.0 == 0.0) v.toLong().toString() else String.format(Locale.US, "%.2f", v)
}

/** Registrar un cliente de préstamos sin préstamo (nombre, teléfono y documento). */
object NexiLoanClientOperations {
    suspend fun registerClient(
        context: Context,
        name: String,
        phone: String,
        doc: String
    ): NexiBusinessOperations.OperationResult = withContext(Dispatchers.IO) {
        val clean = name.trim().replace(Regex("\\s+"), " ")
        if (clean.length < 2) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_dime_el_nombre_del_cliente))
        val db = AppDatabase.getDatabase(context)
        val dao = db.loanDao()
        val existing = dao.getAllClientsOnce().firstOrNull {
            !it.isDeleted && NexiNameMatcher.normalize(it.name) == NexiNameMatcher.normalize(clean)
        }
        if (existing != null) {
            return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_ya_esta_registrado_como_cliente, existing.name))
        }
        val client = LoanClientEntity(
            name = clean.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } },
            phone = phone.trim(),
            doc = doc.trim()
        )
        dao.insertClient(client)
        val log = MovementLogEntity(
            type = "CLIENT_CREATED", title = "Nuevo Cliente",
            description = tr(com.gomezmart.app.R.string.c_cliente_registrado_por_nexi, client.name), value = "",
            colorHex = "#3B82F6", iconRes = android.R.drawable.ic_input_add
        )
        db.movementLogDao().insert(log)
        val sm = SyncManager(context)
        sm.syncLogToCloud(log)
        sm.scheduleOfflineSync()
        NexiBusinessOperations.OperationResult(
            success = true,
            message = "👤 Cliente **${client.name}** registrado" + (if (client.phone.isNotBlank()) " (tel. ${client.phone})" else "") + tr(com.gomezmart.app.R.string.c_le_hago_un_prestamo),
            undoAction = {
                withContext(Dispatchers.IO) {
                    dao.updateClient(client.copy(isDeleted = true, isSynced = false))
                    sm.scheduleOfflineSync()
                    tr(com.gomezmart.app.R.string.c_quite_al_cliente, client.name)
                }
            }
        )
    }
}
