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
            errors.add(tr(com.gomezmart.app.R.string.c_el_monto_minimo_debe_ser_mayor))
        }
        if (config.maxAmount < config.minAmount || config.maxAmount <= 0.0) {
            errors.add(tr(com.gomezmart.app.R.string.c_el_monto_maximo_debe_ser_mayor))
        }
        if (config.minTermCount <= 0 || config.maxTermCount < config.minTermCount) {
            errors.add(tr(com.gomezmart.app.R.string.c_el_rango_de_plazos_no_es))
        }
        val maxTermDays = LoanSimulatorCalculator.termToDays(config.maxTermCount, config.termUnit)
        if (maxTermDays < MIN_PUBLIC_MAX_TERM_DAYS) {
            errors.add(tr(com.gomezmart.app.R.string.c_por_normativa_de_transparencia_y_politic))
        }
        if (config.interestRatePercent <= 0.0 || config.interestRatePercent > 300.0) {
            errors.add(tr(com.gomezmart.app.R.string.c_ingresa_una_tasa_de_interes_referencial))
        }
        if (config.allowedFrequencies.isEmpty()) {
            errors.add(tr(com.gomezmart.app.R.string.c_selecciona_al_menos_una_frecuencia_de))
        }
        val scamHits = findProhibitedPhrases(config.feesNote, config.requirementsExtraNote, config.responseTimeLabel)
        if (scamHits.isNotEmpty()) {
            errors.add(tr(com.gomezmart.app.R.string.c_se_detectaron_terminos_prohibidos_relaci))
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
        val conditionErrors = if (config.isConditionsConfigured) validateConditionsDraft(config) else listOf(tr(com.gomezmart.app.R.string.c_falta_configurar_montos_plazos_y_tasa))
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
                label = tr(com.gomezmart.app.R.string.c_nombre_comercial_y_tipo_de_entidad),
                completed = hasValidName,
                subtitle = tr(com.gomezmart.app.R.string.c_como_te_identificaran_los_clientes),
                actionLabel = "Editar"
            ),
            ComplianceItem(
                id = "LOGO",
                label = tr(com.gomezmart.app.R.string.c_logo_del_negocio),
                completed = hasLogo,
                subtitle = tr(com.gomezmart.app.R.string.c_imagen_de_perfil_visible_en_el),
                actionLabel = "Subir"
            ),
            ComplianceItem(
                id = "COVER",
                label = tr(com.gomezmart.app.R.string.c_foto_de_portada),
                completed = hasCover,
                subtitle = tr(com.gomezmart.app.R.string.c_banner_principal_de_tu_pagina),
                actionLabel = "Subir"
            ),
            ComplianceItem(
                id = "CONDITIONS",
                label = "Condiciones transparentes",
                completed = hasValidConditions,
                subtitle = tr(com.gomezmart.app.R.string.c_montos_plazo_60_dias_y_tasa),
                actionLabel = "Configurar"
            ),
            ComplianceItem(
                id = "REQUIREMENTS",
                label = tr(com.gomezmart.app.R.string.c_requisitos_para_el_solicitante),
                completed = hasRequirements,
                subtitle = tr(com.gomezmart.app.R.string.c_que_debe_cumplir_quien_solicita),
                actionLabel = "Editar"
            ),
            ComplianceItem(
                id = "CONTACT",
                label = tr(com.gomezmart.app.R.string.c_contacto_o_zona_de_cobertura),
                completed = hasContactOrZone,
                subtitle = tr(com.gomezmart.app.R.string.c_telefono_direccion_o_zona_publica),
                actionLabel = "Agregar"
            ),
            ComplianceItem(
                id = "ETHICS",
                label = tr(com.gomezmart.app.R.string.c_compromiso_etico_y_legal_2),
                completed = hasAcceptedEthics,
                subtitle = tr(com.gomezmart.app.R.string.c_declaracion_de_transparencia_financiera),
                actionLabel = "Aceptar"
            )
        )

        val blocking = mutableListOf<String>()
        if (!hasValidName) blocking.add(tr(com.gomezmart.app.R.string.c_edita_el_nombre_comercial_de_tu))
        if (!hasLogo) blocking.add(tr(com.gomezmart.app.R.string.c_sube_el_logo_de_tu_negocio))
        if (!hasCover) blocking.add(tr(com.gomezmart.app.R.string.c_sube_una_foto_de_portada_para_2))
        if (!hasValidConditions) blocking.addAll(conditionErrors)
        if (!hasRequirements) blocking.add(tr(com.gomezmart.app.R.string.c_indica_al_menos_un_requisito_para))
        if (!hasContactOrZone) blocking.add(tr(com.gomezmart.app.R.string.c_agrega_una_zona_de_cobertura_direccion))
        val scamHits = findProhibitedPhrases(storeName, storeDescription, config.feesNote, config.requirementsExtraNote)
        if (scamHits.isNotEmpty()) {
            blocking.add(tr(com.gomezmart.app.R.string.c_tu_pagina_contiene_frases_prohibidas_cob))
        }
        if (!hasAcceptedEthics) blocking.add(tr(com.gomezmart.app.R.string.c_debes_aceptar_el_compromiso_etico_y))

        return ComplianceSummary(items = items, blockingErrors = blocking)
    }
}
