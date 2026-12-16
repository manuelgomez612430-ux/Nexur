package com.gomezmart.app.util

import com.gomezmart.app.data.LoanEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class LoanDebtIncreaseTest {

    @Test
    fun sumaCapitalTotalYCuotasReales() {
        val loan = LoanEntity(id = "l1", amount = 1000.0, interestRate = 20.0, totalToPay = 1200.0,
            installmentsCount = 4, frequency = "WEEKLY")
        val m = LoanDebtIncrease.merge(loan, activeInstallmentCount = 4, addedAmount = 500.0, addedTotal = 600.0, addedInstallments = 3)
        assertEquals(1500.0, m.amount, 0.001)
        assertEquals(1800.0, m.totalToPay, 0.001)
        assertEquals(7, m.installmentsCount) // antes quedaba en 4 y la limpieza borraba las 3 nuevas
        assertEquals("WEEKLY", m.frequency)
        assertEquals(20.0, m.interestRate, 0.001)
    }

    @Test
    fun pagoUnicoMasAumento_dejaDeSerPagoUnico() {
        val loan = LoanEntity(id = "l1", amount = 300.0, totalToPay = 300.0, installmentsCount = 1, frequency = "NONE")
        val m = LoanDebtIncrease.merge(loan, activeInstallmentCount = 1, addedAmount = 200.0, addedTotal = 200.0, addedInstallments = 1)
        assertEquals(2, m.installmentsCount)
        assertEquals("DAILY", m.frequency)
    }

    @Test
    fun sinInteresMasConInteres_conservaElInteres() {
        val loan = LoanEntity(id = "l1", amount = 1000.0, interestRate = 0.0, totalToPay = 1000.0, installmentsCount = 1, frequency = "NONE")
        val m = LoanDebtIncrease.merge(loan, activeInstallmentCount = 1, addedAmount = 1000.0, addedTotal = 1200.0, addedInstallments = 1)
        assertEquals(2200.0, m.totalToPay, 0.001)
        assertEquals(10.0, m.interestRate, 0.001) // 200 de interés sobre 2000 de capital
    }
}
