package com.gomezmart.app.util

import com.gomezmart.app.data.LoanStoreConfig
import java.text.Normalizer
import java.util.Locale

/**
 * Validador legal, ético y de políticas de Google Play para páginas de Préstamos.
 */
object LoanComplianceValidator {

    /**
     * Política de Google Play para préstamos personales:
     * el plazo máximo ofrecido al público debe ser >= 60 días para evitar esquemas predatorios.
     */
    const val MIN_PUBLIC_MAX_TERM_DAYS = 60

    data class ComplianceItem(
        val id: String,
        val label: String,
        val completed: Boolean,
        val subtitle: String = "",
        val actionLabel: String = "Completar"
    )

    data class ComplianceSummary(
        val items: List<ComplianceItem>,
        val blockingErrors: List<String>
    ) {
        val completedCount: Int get() = items.count { it.completed }
        val totalCount: Int get() = items.size
        val isReadyToPublish: Boolean get() = blockingErrors.isEmpty() && completedCount == totalCount
    }

    private val prohibitedScamKeywords = listOf(
        "deposito previo",
        "deposito por adelantado",
        "pago por adelantado",
        "pago previo",
        "pagar para liberar",
        "depositar para liberar",
        "comision anticipada",
        "adelanto para aprobar",
        "envia tu clave",
        "envie su clave",
        "clave de tarjeta",
        "codigo cvv",
        "token bancario"
    )

    fun normalizeForScan(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "")
    }

    /**
     * Detecta frases asociadas a estafas de cobro por adelantado o robo de credenciales.
     */
    fun findProhibitedPhrases(vararg texts: String): List<String> {
        val combined = normalizeForScan(texts.joinToString(" "))
        if (combined.isBlank()) return emptyList()
        return prohibitedScamKeywords.filter { combined.contains(it) }
    }

    /**
     * Valida condiciones financieras antes de guardarlas desde el editor.
     */
    fun validateConditionsDraft(config: LoanStoreConfig): List<String> {
        val errors = mutableListOf<String>()
        if (config.minAmount <= 0.0) {
            errors.add("El monto mínimo debe ser mayor a 0.")
        }
        if (config.maxAmount < config.minAmount || config.maxAmount <= 0.0) {
            errors.add("El monto máximo debe ser mayor o igual al monto mínimo.")
        }
        if (config.minTermCount <= 0 || config.maxTermCount < config.minTermCount) {
            errors.add("El rango de plazos no es válido.")
        }
        val maxTermDays = LoanSimulatorCalculator.termToDays(config.maxTermCount, config.termUnit)
        if (maxTermDays < MIN_PUBLIC_MAX_TERM_DAYS) {
            errors.add("Por normativa de transparencia y políticas de tienda, el plazo máximo ofrecido debe ser de al menos 60 días (ej. 2 meses o 9 semanas).")
        }
        if (config.interestRatePercent <= 0.0 || config.interestRatePercent > 300.0) {
            errors.add("Ingresa una tasa de interés referencial válida mayor a 0%.")
        }
        if (config.allowedFrequencies.isEmpty()) {
            errors.add("Selecciona al menos una frecuencia de pago.")
        }
        val scamHits = findProhibitedPhrases(config.feesNote, config.requirementsExtraNote, config.responseTimeLabel)
        if (scamHits.isNotEmpty()) {
            errors.add("Se detectaron términos prohibidos relacionados con cobros por adelantado o claves bancarias.")
        }
        return errors
    }

    /**
     * Evalúa el estado completo de preparación legal y ética de la página de Préstamos.
     */
    fun evaluatePublishReadiness(
        storeName: String,
        storeDescription: String,
        storePhone: String,
        storeAddress: String,
        config: LoanStoreConfig,
        storeLogoUrl: String? = null,
        storeCoverUrl: String? = null
    ): ComplianceSummary {
        val cleanName = storeName.trim()
        val hasValidName = cleanName.length >= 3 && !cleanName.equals("Mi Negocio", ignoreCase = true)
        val hasLogo = !storeLogoUrl.isNullOrBlank()
        val hasCover = !storeCoverUrl.isNullOrBlank()
        val conditionErrors = if (config.isConditionsConfigured) validateConditionsDraft(config) else listOf("Falta configurar montos, plazos y tasa de interés referencial.")
        val hasValidConditions = config.isConditionsConfigured && conditionErrors.isEmpty()
        val hasRequirements = config.requirementChips.isNotEmpty() || config.requirementsExtraNote.trim().length >= 8
        val hasContactOrZone = storePhone.trim().length >= 6 ||
            storeAddress.trim().length >= 4 ||
            config.publicZoneLabel.trim().length >= 3
        val hasAcceptedEthics = config.ethicalTermsAccepted &&
            config.ethicalTermsVersion == LoanStoreConfig.CURRENT_ETHICAL_TERMS_VERSION

        val items = listOf(
            ComplianceItem(
                id = "NAME",
                label = "Nombre comercial y tipo de entidad",
                completed = hasValidName,
                subtitle = "Cómo te identificarán los clientes",
                actionLabel = "Editar"
            ),
            ComplianceItem(
                id = "LOGO",
                label = "Logo del negocio",
                completed = hasLogo,
                subtitle = "Imagen de perfil visible en el Mercado",
                actionLabel = "Subir"
            ),
            ComplianceItem(
                id = "COVER",
                label = "Foto de portada",
                completed = hasCover,
                subtitle = "Banner principal de tu página",
                actionLabel = "Subir"
            ),
            ComplianceItem(
                id = "CONDITIONS",
                label = "Condiciones transparentes",
                completed = hasValidConditions,
                subtitle = "Montos, plazo ≥ 60 días y tasa referencial",
                actionLabel = "Configurar"
            ),
            ComplianceItem(
                id = "REQUIREMENTS",
                label = "Requisitos para el solicitante",
                completed = hasRequirements,
                subtitle = "Qué debe cumplir quien solicita",
                actionLabel = "Editar"
            ),
            ComplianceItem(
                id = "CONTACT",
                label = "Contacto o zona de cobertura",
                completed = hasContactOrZone,
                subtitle = "Teléfono, dirección o zona pública",
                actionLabel = "Agregar"
            ),
            ComplianceItem(
                id = "ETHICS",
                label = "Compromiso ético y legal",
                completed = hasAcceptedEthics,
                subtitle = "Declaración de transparencia financiera",
                actionLabel = "Aceptar"
            )
        )

        val blocking = mutableListOf<String>()
        if (!hasValidName) blocking.add("Edita el nombre comercial de tu negocio financiero.")
        if (!hasLogo) blocking.add("Sube el logo de tu negocio.")
        if (!hasCover) blocking.add("Sube una foto de portada para tu página.")
        if (!hasValidConditions) blocking.addAll(conditionErrors)
        if (!hasRequirements) blocking.add("Indica al menos un requisito para solicitar un préstamo.")
        if (!hasContactOrZone) blocking.add("Agrega una zona de cobertura, dirección o número de contacto.")
        val scamHits = findProhibitedPhrases(storeName, storeDescription, config.feesNote, config.requirementsExtraNote)
        if (scamHits.isNotEmpty()) {
            blocking.add("Tu página contiene frases prohibidas (cobros por adelantado o claves). Corrige el texto antes de publicar.")
        }
        if (!hasAcceptedEthics) blocking.add("Debes aceptar el Compromiso Ético y Legal antes de publicar.")

        return ComplianceSummary(items = items, blockingErrors = blocking)
    }
}
