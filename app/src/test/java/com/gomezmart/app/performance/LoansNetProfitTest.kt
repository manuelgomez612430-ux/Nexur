package com.gomezmart.app.performance

import com.gomezmart.app.data.LoanEntity
import com.gomezmart.app.data.LoanExpenseEntity
import com.gomezmart.app.data.LoanPaymentEntity
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Ganancia neta histórica de Préstamos (la que muestra el Inicio): debe contar los cobros de
 * préstamos ya pagados y la mora, incluso un abono que solo cubrió la mora.
 */
class LoansNetProfitTest {

    private fun netAllTime(
        loans: List<LoanEntity>,
        payments: List<LoanPaymentEntity>,
        expenses: List<LoanExpenseEntity>
    ): Double = LoansPerformanceEngine.summarize(
        loans = loans.associateBy { it.id },
        payments = payments,
        insts = emptyList(),
        expenses = expenses,
        from = 0L,
        to = Long.MAX_VALUE - 1,
        now = 1_000_000L
    ).net

    @Test
    fun prestamoPagado_siguenContandoSusIntereses() {
        // 1000 al 20 % = 1200. Ya se pagó todo: 200 de interés.
        val paid = LoanEntity(id = "l1", amount = 1000.0, totalToPay = 1200.0, status = "PAID")
        val pays = listOf(
            LoanPaymentEntity(loanId = "l1", amount = 600.0, timestamp = 10L),
            LoanPaymentEntity(loanId = "l1", amount = 600.0, timestamp = 20L)
        )
        assertEquals(200.0, netAllTime(listOf(paid), pays, emptyList()), 0.001)
    }

    @Test
    fun abonoSoloDeMora_sumaComoGanancia() {
        val loan = LoanEntity(id = "l1", amount = 1000.0, totalToPay = 1200.0, status = "ACTIVE")
        val pays = listOf(
            LoanPaymentEntity(loanId = "l1", amount = 600.0, timestamp = 10L), // 100 de interés
            LoanPaymentEntity(loanId = "l1", amount = 0.0, lateFeeAmount = 15.0, timestamp = 20L)
        )
        assertEquals(115.0, netAllTime(listOf(loan), pays, emptyList()), 0.001)
    }

    @Test
    fun gastosDeNegocio_seRestan() {
        val loan = LoanEntity(id = "l1", amount = 1000.0, totalToPay = 1200.0, status = "PAID")
        val pays = listOf(LoanPaymentEntity(loanId = "l1", amount = 1200.0, timestamp = 10L))
        val gastos = listOf(LoanExpenseEntity(amount = 50.0, timestamp = 15L))
        assertEquals(150.0, netAllTime(listOf(loan), pays, gastos), 0.001)
    }

    @Test
    fun aumentoDeDeuda_noEsGanancia() {
        val loan = LoanEntity(id = "l1", amount = 1000.0, totalToPay = 1200.0, status = "ACTIVE")
        val pays = listOf(LoanPaymentEntity(loanId = "l1", amount = 300.0, type = 1, timestamp = 10L))
        assertEquals(0.0, netAllTime(listOf(loan), pays, emptyList()), 0.001)
    }

    /** Regresión: la limpieza automática de préstamos no debe volver a poner la mora en 0. */
    @Test
    fun limpiezaDePrestamos_noBorraLaMora() {
        val dao = listOf(File("src/main/java/com/gomezmart/app/data/LoanDao.kt"),
            File("app/src/main/java/com/gomezmart/app/data/LoanDao.kt")).first { it.exists() }.readText()
        val sanitize = dao.substringAfter("suspend fun sanitizeAllLoans()").substringBefore("suspend fun consolidateSplitPayments()")
        assert(!sanitize.contains("lateFeeAmount = 0.0")) { "sanitizeAllLoans vuelve a borrar la mora" }
    }
}
