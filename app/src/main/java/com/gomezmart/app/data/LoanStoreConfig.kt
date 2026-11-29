package com.gomezmart.app.data

import java.util.UUID

data class LoanStoreConfig(
    val schemaVersion: Int = 1,
    val entityType: String = ENTITY_INDEPENDENT, // INDEPENDENT, COMPANY, SUPERVISED
    val entityRegistrationId: String = "",
    val entityRegistrationLabel: String = "RUC",
    val availabilityStatus: String = AVAILABILITY_AVAILABLE, // AVAILABLE, APPOINTMENT_ONLY, PAUSED
    val responseTimeLabel: String = "En el mismo día",
    val currencyCode: String = "PEN",
    val minAmount: Double = 0.0,
    val maxAmount: Double = 0.0,
    val minTermCount: Int = 2,
    val maxTermCount: Int = 6,
    val termUnit: String = UNIT_MONTHS, // DAYS, WEEKS, MONTHS
    val allowedFrequencies: List<String> = listOf(FREQ_MONTHLY, FREQ_BIWEEKLY, FREQ_WEEKLY),
    val interestRatePercent: Double = 0.0,
    val interestPeriod: String = PERIOD_MONTHLY, // WEEKLY, BIWEEKLY, MONTHLY, ANNUAL
    val interestCalculationMode: String = MODE_SIMPLE_FLAT, // SIMPLE_FLAT, AMORTIZED_FRENCH
    val feesNote: String = "Sin comisiones ocultas ni pagos por adelantado",
    val requirementChips: List<String> = emptyList(),
    val requirementsExtraNote: String = "",
    val hideExactAddress: Boolean = false,
    val publicZoneLabel: String = "",
    val ethicalTermsAccepted: Boolean = false,
    val ethicalTermsVersion: String = CURRENT_ETHICAL_TERMS_VERSION,
    val ethicalTermsAcceptedAt: Long = 0L
) {
    val isConditionsConfigured: Boolean
        get() = minAmount > 0.0 && maxAmount >= minAmount && interestRatePercent > 0.0 && maxTermCount >= minTermCount && maxTermCount > 0

    fun getEntityBadgeLabel(): String {
        val base = when (entityType) {
            ENTITY_COMPANY -> "EMPRESA / CASA DE PRÉSTAMOS"
            ENTITY_SUPERVISED -> "ENTIDAD SUPERVISADA"
            else -> "PRESTAMISTA INDEPENDIENTE"
        }
        return if (entityRegistrationId.isNotBlank() && entityType != ENTITY_INDEPENDENT) {
            val regLabel = entityRegistrationLabel.ifBlank { "REG." }
            "$base · $regLabel $entityRegistrationId"
        } else {
            base
        }
    }

    fun getCurrencySymbol(): String = when (currencyCode.uppercase()) {
        "MXN" -> "$"
        "EUR" -> "€"
        else -> "S/"
    }

    fun toFirestoreMap(): Map<String, Any> = hashMapOf(
        "schema_version" to schemaVersion,
        "entity_type" to entityType,
        "entity_registration_id" to entityRegistrationId,
        "entity_registration_label" to entityRegistrationLabel,
        "availability_status" to availabilityStatus,
        "response_time_label" to responseTimeLabel,
        "currency_code" to currencyCode,
        "min_amount" to minAmount,
        "max_amount" to maxAmount,
        "min_term_count" to minTermCount,
        "max_term_count" to maxTermCount,
        "term_unit" to termUnit,
        "allowed_frequencies" to allowedFrequencies,
        "interest_rate_percent" to interestRatePercent,
        "interest_period" to interestPeriod,
        "interest_calculation_mode" to interestCalculationMode,
        "fees_note" to feesNote,
        "requirement_chips" to requirementChips,
        "requirements_extra_note" to requirementsExtraNote,
        "hide_exact_address" to hideExactAddress,
        "public_zone_label" to publicZoneLabel,
        "ethical_terms_accepted" to ethicalTermsAccepted,
        "ethical_terms_version" to ethicalTermsVersion,
        "ethical_terms_accepted_at" to ethicalTermsAcceptedAt
    )

    companion object {
        const val CURRENT_ETHICAL_TERMS_VERSION = "1.0"

        const val ENTITY_INDEPENDENT = "INDEPENDENT"
        const val ENTITY_COMPANY = "COMPANY"
        const val ENTITY_SUPERVISED = "SUPERVISED"

        const val AVAILABILITY_AVAILABLE = "AVAILABLE"
        const val AVAILABILITY_APPOINTMENT = "APPOINTMENT_ONLY"
        const val AVAILABILITY_PAUSED = "PAUSED"

        const val UNIT_DAYS = "DAYS"
        const val UNIT_WEEKS = "WEEKS"
        const val UNIT_MONTHS = "MONTHS"

        const val FREQ_WEEKLY = "WEEKLY"
        const val FREQ_BIWEEKLY = "BIWEEKLY"
        const val FREQ_MONTHLY = "MONTHLY"

        const val PERIOD_WEEKLY = "WEEKLY"
        const val PERIOD_BIWEEKLY = "BIWEEKLY"
        const val PERIOD_MONTHLY = "MONTHLY"
        const val PERIOD_ANNUAL = "ANNUAL"

        const val MODE_SIMPLE_FLAT = "SIMPLE_FLAT"
        const val MODE_AMORTIZED_FRENCH = "AMORTIZED_FRENCH"

        val STANDARD_REQUIREMENT_CHIPS: List<Pair<String, String>> = listOf(
            "ID_DOC" to "Documento de identidad vigente (DNI / INE / ID)",
            "ADULT_18" to "Ser mayor de 18 años",
            "UTILITY_BILL" to "Recibo de luz, agua o comprobante de domicilio",
            "INCOME_PROOF" to "Sustento de ingresos o boleta de pago",
            "OWN_BUSINESS" to "Negocio propio o actividad demostrable",
            "BANK_ACCOUNT" to "Cuenta bancaria / Yape / Plin a su nombre",
            "NO_GUARANTOR" to "No requiere aval",
            "WITH_GUARANTOR" to "Requiere aval o garantía",
            "IN_PERSON_EVAL" to "Evaluación presencial (oficina o negocio)",
            "DIGITAL_EVAL" to "Evaluación 100% digital"
        )

        fun getRequirementLabel(key: String): String {
            return STANDARD_REQUIREMENT_CHIPS.firstOrNull { it.first == key }?.second ?: key
        }

        fun formatUnitLabel(unit: String, plural: Boolean): String = when (unit.uppercase()) {
            UNIT_DAYS -> if (plural) "días" else "día"
            UNIT_WEEKS -> if (plural) "semanas" else "semana"
            else -> if (plural) "meses" else "mes"
        }

        fun formatFrequencyLabel(freq: String): String = when (freq.uppercase()) {
            FREQ_WEEKLY -> "Semanal"
            FREQ_BIWEEKLY -> "Quincenal"
            else -> "Mensual"
        }

        fun formatInterestPeriodShort(period: String): String = when (period.uppercase()) {
            PERIOD_WEEKLY -> "sem."
            PERIOD_BIWEEKLY -> "quinc."
            PERIOD_ANNUAL -> "anual"
            else -> "mes"
        }

        @Suppress("UNCHECKED_CAST")
        fun fromFirestoreMap(
            map: Map<String, Any>?,
            legacyRequirements: String = "",
            defaultCurrencyCode: String = "PEN"
        ): LoanStoreConfig {
            if (map == null) {
                return LoanStoreConfig(
                    currencyCode = defaultCurrencyCode,
                    requirementsExtraNote = legacyRequirements.trim()
                )
            }
            val rawFreqs = (map["allowed_frequencies"] as? List<*>)
                ?.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }
                ?.takeIf { it.isNotEmpty() }
                ?: listOf(FREQ_MONTHLY, FREQ_BIWEEKLY, FREQ_WEEKLY)

            val rawReqs = (map["requirement_chips"] as? List<*>)
                ?.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }
                ?: emptyList()

            val extraNote = (map["requirements_extra_note"] as? String)?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: legacyRequirements.trim()

            return LoanStoreConfig(
                schemaVersion = (map["schema_version"] as? Number)?.toInt() ?: 1,
                entityType = (map["entity_type"] as? String)?.ifBlank { ENTITY_INDEPENDENT } ?: ENTITY_INDEPENDENT,
                entityRegistrationId = (map["entity_registration_id"] as? String)?.trim().orEmpty(),
                entityRegistrationLabel = (map["entity_registration_label"] as? String)?.ifBlank { "RUC" } ?: "RUC",
                availabilityStatus = (map["availability_status"] as? String)?.ifBlank { AVAILABILITY_AVAILABLE } ?: AVAILABILITY_AVAILABLE,
                responseTimeLabel = (map["response_time_label"] as? String)?.ifBlank { "En el mismo día" } ?: "En el mismo día",
                currencyCode = (map["currency_code"] as? String)?.ifBlank { defaultCurrencyCode } ?: defaultCurrencyCode,
                minAmount = (map["min_amount"] as? Number)?.toDouble() ?: 0.0,
                maxAmount = (map["max_amount"] as? Number)?.toDouble() ?: 0.0,
                minTermCount = (map["min_term_count"] as? Number)?.toInt() ?: 2,
                maxTermCount = (map["max_term_count"] as? Number)?.toInt() ?: 6,
                termUnit = (map["term_unit"] as? String)?.ifBlank { UNIT_MONTHS } ?: UNIT_MONTHS,
                allowedFrequencies = rawFreqs,
                interestRatePercent = (map["interest_rate_percent"] as? Number)?.toDouble() ?: 0.0,
                interestPeriod = (map["interest_period"] as? String)?.ifBlank { PERIOD_MONTHLY } ?: PERIOD_MONTHLY,
                interestCalculationMode = (map["interest_calculation_mode"] as? String)?.ifBlank { MODE_SIMPLE_FLAT } ?: MODE_SIMPLE_FLAT,
                feesNote = (map["fees_note"] as? String)?.trim().orEmpty()
                    .ifEmpty { "Sin comisiones ocultas ni pagos por adelantado" },
                requirementChips = rawReqs,
                requirementsExtraNote = extraNote,
                hideExactAddress = map["hide_exact_address"] as? Boolean ?: false,
                publicZoneLabel = (map["public_zone_label"] as? String)?.trim().orEmpty(),
                ethicalTermsAccepted = map["ethical_terms_accepted"] as? Boolean ?: false,
                ethicalTermsVersion = (map["ethical_terms_version"] as? String)?.ifBlank { CURRENT_ETHICAL_TERMS_VERSION } ?: CURRENT_ETHICAL_TERMS_VERSION,
                ethicalTermsAcceptedAt = (map["ethical_terms_accepted_at"] as? Number)?.toLong() ?: 0L
            )
        }
    }
}

data class LoanPlan(
    val id: String = UUID.randomUUID().toString(),
    val category: String = CATEGORY_PERSONAL, // PERSONAL, BUSINESS, COLLATERAL, MICROCREDIT, EMERGENCY
    val title: String = "",
    val subtitle: String = "",
    val minAmount: Double = 300.0,
    val maxAmount: Double = 2000.0,
    val minTermCount: Int = 2,
    val maxTermCount: Int = 6,
    val termUnit: String = LoanStoreConfig.UNIT_MONTHS,
    val interestRatePercent: Double = 6.0,
    val interestPeriod: String = LoanStoreConfig.PERIOD_MONTHLY,
    val highlightTag: String = ""
) {
    fun getCategoryDisplay(): String = when (category.uppercase()) {
        CATEGORY_BUSINESS -> "💼 Negocio / Capital"
        CATEGORY_COLLATERAL -> "🔐 Con Garantía"
        CATEGORY_MICROCREDIT -> "⚡ Microcrédito"
        CATEGORY_EMERGENCY -> "🛡️ Emergencia"
        else -> "👤 Personal"
    }

    fun toFirestoreMap(): Map<String, Any> = hashMapOf(
        "id" to id,
        "category" to category,
        "title" to title,
        "subtitle" to subtitle,
        "min_amount" to minAmount,
        "max_amount" to maxAmount,
        "min_term_count" to minTermCount,
        "max_term_count" to maxTermCount,
        "term_unit" to termUnit,
        "interest_rate_percent" to interestRatePercent,
        "interest_period" to interestPeriod,
        "highlight_tag" to highlightTag
    )

    companion object {
        const val CATEGORY_PERSONAL = "PERSONAL"
        const val CATEGORY_BUSINESS = "BUSINESS"
        const val CATEGORY_COLLATERAL = "COLLATERAL"
        const val CATEGORY_MICROCREDIT = "MICROCREDIT"
        const val CATEGORY_EMERGENCY = "EMERGENCY"

        fun fromFirestoreMap(map: Map<String, Any>): LoanPlan? {
            val title = (map["title"] as? String)?.trim().orEmpty()
            if (title.isEmpty()) return null
            return LoanPlan(
                id = (map["id"] as? String)?.ifBlank { UUID.randomUUID().toString() } ?: UUID.randomUUID().toString(),
                category = (map["category"] as? String)?.ifBlank { CATEGORY_PERSONAL } ?: CATEGORY_PERSONAL,
                title = title,
                subtitle = (map["subtitle"] as? String)?.trim().orEmpty(),
                minAmount = (map["min_amount"] as? Number)?.toDouble() ?: 300.0,
                maxAmount = (map["max_amount"] as? Number)?.toDouble() ?: 2000.0,
                minTermCount = (map["min_term_count"] as? Number)?.toInt() ?: 2,
                maxTermCount = (map["max_term_count"] as? Number)?.toInt() ?: 6,
                termUnit = (map["term_unit"] as? String)?.ifBlank { LoanStoreConfig.UNIT_MONTHS } ?: LoanStoreConfig.UNIT_MONTHS,
                interestRatePercent = (map["interest_rate_percent"] as? Number)?.toDouble() ?: 6.0,
                interestPeriod = (map["interest_period"] as? String)?.ifBlank { LoanStoreConfig.PERIOD_MONTHLY } ?: LoanStoreConfig.PERIOD_MONTHLY,
                highlightTag = (map["highlight_tag"] as? String)?.trim().orEmpty()
            )
        }
    }
}

data class LoanSimulationResult(
    val principal: Double,
    val termCount: Int,
    val termUnit: String,
    val frequency: String,
    val installmentCount: Int,
    val installmentAmount: Double,
    val totalInterest: Double,
    val totalPayable: Double,
    val nominalAnnualRatePercent: Double,
    val calculationMode: String,
    val currencySymbol: String,
    val representativeExample: String
)
