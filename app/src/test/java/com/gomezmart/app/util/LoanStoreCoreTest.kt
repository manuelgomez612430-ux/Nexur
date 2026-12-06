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
        assertTrue(result.representativeExample.contains("S/ 1,000"))
        assertFalse(result.representativeExample.contains("S/ 1,000.00"))
        assertTrue(result.representativeExample.contains("S/ 433.33"))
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
            allowedFrequencies = listOf(LoanStoreConfig.FREQ_MONTHLY),
            interestRatePercent = 6.0,
            interestPeriod = LoanStoreConfig.PERIOD_MONTHLY,
            requirementChips = listOf("ID_DOC", "ADULT_18"),
            publicZoneLabel = "Requena, Perú",
            ethicalTermsAccepted = true
        )

        val withoutMedia = LoanComplianceValidator.evaluatePublishReadiness(
            storeName = "Créditos Confianza",
            storeDescription = "Financiamiento responsable para emprendedores.",
            storePhone = "987654321",
            storeAddress = "Requena, Perú",
            config = validConfig
        )
        assertFalse(withoutMedia.isReadyToPublish)
        assertEquals(5, withoutMedia.completedCount)
        assertEquals(7, withoutMedia.totalCount)

        val onlyLogo = LoanComplianceValidator.evaluatePublishReadiness(
            storeName = "Créditos Confianza",
            storeDescription = "Financiamiento responsable para emprendedores.",
            storePhone = "987654321",
            storeAddress = "Requena, Perú",
            config = validConfig,
            storeLogoUrl = "https://example.com/logo.png",
            storeCoverUrl = null
        )
        assertFalse(onlyLogo.isReadyToPublish)
        assertEquals(6, onlyLogo.completedCount)
        assertEquals(7, onlyLogo.totalCount)
        assertTrue(onlyLogo.items.first { it.id == "LOGO" }.completed)
        assertFalse(onlyLogo.items.first { it.id == "COVER" }.completed)

        val summary = LoanComplianceValidator.evaluatePublishReadiness(
            storeName = "Créditos Confianza",
            storeDescription = "Financiamiento responsable para emprendedores.",
            storePhone = "987654321",
            storeAddress = "Requena, Perú",
            config = validConfig,
            storeLogoUrl = "https://example.com/logo.png",
            storeCoverUrl = "https://example.com/cover.png"
        )

        assertTrue(summary.isReadyToPublish)
        assertEquals(7, summary.completedCount)
    }

    @Test
    fun defaultLoanStoreConfig_startsCompletelyBlankWithZeroCompletedItems() {
        val blankConfig = LoanStoreConfig()
        assertFalse(blankConfig.isConditionsConfigured)
        assertEquals(0.0, blankConfig.minAmount, 0.001)
        assertEquals(0.0, blankConfig.maxAmount, 0.001)
        assertEquals(0, blankConfig.minTermCount)
        assertEquals(0, blankConfig.maxTermCount)
        assertEquals(0.0, blankConfig.interestRatePercent, 0.001)
        assertTrue(blankConfig.allowedFrequencies.isEmpty())
        assertTrue(blankConfig.responseTimeLabel.isEmpty())
        assertTrue(blankConfig.feesNote.isEmpty())

        val summary = LoanComplianceValidator.evaluatePublishReadiness(
            storeName = "",
            storeDescription = "",
            storePhone = "",
            storeAddress = "",
            config = blankConfig,
            storeLogoUrl = null,
            storeCoverUrl = null
        )
        assertFalse(summary.isReadyToPublish)
        assertEquals(0, summary.completedCount)
        assertEquals(7, summary.totalCount)
    }
}
