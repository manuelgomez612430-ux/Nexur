package com.gomezmart.app.util

import com.gomezmart.app.data.LoanStoreConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LoanStoreCoreTest {

    @Test
    fun simpleInterestMonthlySimulation_calculatesExpectedInstallmentAndExample() {
        val result = LoanSimulatorCalculator.simulate(
            principal = 1000.0,
            termCount = 3,
            termUnit = LoanStoreConfig.UNIT_MONTHS,
            frequency = LoanStoreConfig.FREQ_MONTHLY,
            interestRatePercent = 10.0,
            interestPeriod = LoanStoreConfig.PERIOD_MONTHLY,
            calculationMode = LoanStoreConfig.MODE_SIMPLE_FLAT,
            currencySymbol = "S/",
            feesNote = "Sin comisiones ocultas"
        )

        assertEquals(3, result.installmentCount)
        assertEquals(300.0, result.totalInterest, 0.01)
        assertEquals(1300.0, result.totalPayable, 0.01)
        assertEquals(433.33, result.installmentAmount, 0.01)
        assertEquals(120.0, result.nominalAnnualRatePercent, 0.01)
        assertTrue(result.representativeExample.contains("Ejemplo representativo"))
        assertTrue(result.representativeExample.contains("S/ 1,000.00"))
        assertTrue(result.representativeExample.contains("Sin comisiones ocultas"))
    }

    @Test
    fun amortizedFrenchSimulation_calculatesLowerInterestThanFlatRate() {
        val flat = LoanSimulatorCalculator.simulate(
            principal = 1200.0,
            termCount = 6,
            termUnit = LoanStoreConfig.UNIT_MONTHS,
            frequency = LoanStoreConfig.FREQ_MONTHLY,
            interestRatePercent = 5.0,
            interestPeriod = LoanStoreConfig.PERIOD_MONTHLY,
            calculationMode = LoanStoreConfig.MODE_SIMPLE_FLAT,
            currencySymbol = "$"
        )
        val french = LoanSimulatorCalculator.simulate(
            principal = 1200.0,
            termCount = 6,
            termUnit = LoanStoreConfig.UNIT_MONTHS,
            frequency = LoanStoreConfig.FREQ_MONTHLY,
            interestRatePercent = 5.0,
            interestPeriod = LoanStoreConfig.PERIOD_MONTHLY,
            calculationMode = LoanStoreConfig.MODE_AMORTIZED_FRENCH,
            currencySymbol = "$"
        )

        assertEquals(6, french.installmentCount)
        assertTrue(french.totalInterest > 0.0)
        assertTrue(french.totalInterest < flat.totalInterest)
        assertEquals(french.principal + french.totalInterest, french.totalPayable, 0.05)
    }

    @Test
    fun complianceValidator_rejectsShortMaxTermBelow60Days() {
        val shortTermConfig = LoanStoreConfig(
            minAmount = 200.0,
            maxAmount = 1000.0,
            minTermCount = 15,
            maxTermCount = 30,
            termUnit = LoanStoreConfig.UNIT_DAYS,
            interestRatePercent = 8.0,
            interestPeriod = LoanStoreConfig.PERIOD_MONTHLY
        )

        val errors = LoanComplianceValidator.validateConditionsDraft(shortTermConfig)
        assertTrue(errors.any { it.contains("60 días") })
    }

    @Test
    fun complianceValidator_detectsAdvanceFeeScamPhrasesWithAccents() {
        val hits = LoanComplianceValidator.findProhibitedPhrases(
            "Préstamo inmediato, requiere depósito por adelantado para activar."
        )
        assertFalse(hits.isEmpty())
    }

    @Test
    fun complianceValidator_marksFullyConfiguredAndEthicalStoreReady() {
        val validConfig = LoanStoreConfig(
            entityType = LoanStoreConfig.ENTITY_COMPANY,
            entityRegistrationId = "20601234567",
            minAmount = 300.0,
            maxAmount = 5000.0,
            minTermCount = 2,
            maxTermCount = 12,
            termUnit = LoanStoreConfig.UNIT_MONTHS,
            interestRatePercent = 6.0,
            interestPeriod = LoanStoreConfig.PERIOD_MONTHLY,
            requirementChips = listOf("ID_DOC", "ADULT_18"),
            publicZoneLabel = "Requena, Perú",
            ethicalTermsAccepted = true
        )

        val summary = LoanComplianceValidator.evaluatePublishReadiness(
            storeName = "Créditos Confianza",
            storeDescription = "Financiamiento responsable para emprendedores.",
            storePhone = "987654321",
            storeAddress = "Requena, Perú",
            config = validConfig
        )

        assertTrue(summary.isReadyToPublish)
        assertEquals(5, summary.completedCount)
    }
}
