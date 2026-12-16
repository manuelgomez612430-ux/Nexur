package com.gomezmart.app.dialog

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.gomezmart.app.R
import com.gomezmart.app.data.LoanStoreConfig
import com.gomezmart.app.util.LoanComplianceValidator
import com.gomezmart.app.util.tr

/**
 * BottomSheet profesional para configurar identidad, disponibilidad, montos,
 * plazos (>= 60 días), tasa referencial, fórmula de cálculo y privacidad de dirección.
 */
object LoanConditionsEditorDialog {

    fun show(
        context: Context,
        currentConfig: LoanStoreConfig,
        onSave: (LoanStoreConfig) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val dialog = BottomSheetDialog(context)
        val scroll = ScrollView(context).apply {
            isFillViewport = true
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(28))
            setBackgroundColor(ContextCompat.getColor(context, R.color.white))
        }
        scroll.addView(root)

        fun sectionHeader(text: String) {
            root.addView(TextView(context).apply {
                this.text = text
                textSize = 11.5f
                setTypeface(null, Typeface.BOLD)
                letterSpacing = 0.06f
                setTextColor(ContextCompat.getColor(context, R.color.purple_700))
                setPadding(0, dp(14), 0, dp(6))
            })
        }

        fun makeInput(
            hint: String,
            initial: String,
            inputType: Int = InputType.TYPE_CLASS_TEXT,
            helper: String? = null
        ): Pair<TextInputLayout, TextInputEditText> {
            val til = TextInputLayout(
                context,
                null,
                com.google.android.material.R.attr.textInputOutlinedStyle
            ).apply {
                this.hint = hint
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                if (!helper.isNullOrBlank()) helperText = helper
                val lp = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                lp.bottomMargin = dp(10)
                layoutParams = lp
            }
            val et = TextInputEditText(til.context).apply {
                setText(initial)
                this.inputType = inputType
                textSize = 14f
            }
            til.addView(et)
            return til to et
        }

        // Título
        root.addView(TextView(context).apply {
            text = tr(R.string.c_condiciones_y_transparencia)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.slate_900))
        })
        root.addView(TextView(context).apply {
            text = tr(R.string.c_configura_condiciones_claras_para_tus_cl)
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(context, R.color.slate_500))
            setPadding(0, dp(4), 0, dp(6))
        })

        // 1. TIPO DE ENTIDAD
        sectionHeader("1. IDENTIDAD LEGAL DEL OFERENTE")
        val rgEntity = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        val rbInd = RadioButton(context).apply { id = View.generateViewId(); text = "Persona natural / Prestamista independiente" }
        val rbComp = RadioButton(context).apply { id = View.generateViewId(); text = "Empresa / Casa de préstamos (con RUC / RFC)" }
        val rbSup = RadioButton(context).apply { id = View.generateViewId(); text = "Entidad supervisada (SBS / Cooperativa / Banco)" }
        rgEntity.addView(rbInd)
        rgEntity.addView(rbComp)
        rgEntity.addView(rbSup)
        when (currentConfig.entityType) {
            LoanStoreConfig.ENTITY_COMPANY -> rgEntity.check(rbComp.id)
            LoanStoreConfig.ENTITY_SUPERVISED -> rgEntity.check(rbSup.id)
            else -> rgEntity.check(rbInd.id)
        }
        root.addView(rgEntity)

        val (tilRegId, etRegId) = makeInput(
            hint = "Número de RUC / RFC / Registro (opcional)",
            initial = currentConfig.entityRegistrationId,
            inputType = InputType.TYPE_CLASS_TEXT
        )
        tilRegId.visibility = if (currentConfig.entityType == LoanStoreConfig.ENTITY_INDEPENDENT) View.GONE else View.VISIBLE
        rgEntity.setOnCheckedChangeListener { _, checkedId ->
            tilRegId.visibility = if (checkedId == rbInd.id) View.GONE else View.VISIBLE
        }
        root.addView(tilRegId)

        // 2. DISPONIBILIDAD Y MONEDA
        sectionHeader("2. DISPONIBILIDAD Y MONEDA")
        val cgStatus = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        val statusOptions = listOf(
            LoanStoreConfig.AVAILABILITY_AVAILABLE to "🟢 Atendiendo",
            LoanStoreConfig.AVAILABILITY_APPOINTMENT to "🟡 Solo con cita",
            LoanStoreConfig.AVAILABILITY_PAUSED to "🔴 Pausado"
        )
        val statusChips = statusOptions.map { (code, label) ->
            Chip(context).apply {
                id = View.generateViewId()
                text = label
                tag = code
                isCheckable = true
                isChecked = currentConfig.availabilityStatus == code
            }.also { cgStatus.addView(it) }
        }
        root.addView(cgStatus)

        val (tilResponse, etResponse) = makeInput(
            hint = "Tiempo estimado de evaluación (ej. En el mismo día)",
            initial = currentConfig.responseTimeLabel
        )
        root.addView(tilResponse)

        val cgCurrency = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        val currencies = listOf("PEN" to "🇵🇪 Soles (S/)", "MXN" to "🇲🇽 Pesos ($)", "EUR" to "🇪🇺 Euros (€)")
        val currencyChips = currencies.map { (code, label) ->
            Chip(context).apply {
                id = View.generateViewId()
                text = label
                tag = code
                isCheckable = true
                isChecked = currentConfig.currencyCode.equals(code, ignoreCase = true)
            }.also { cgCurrency.addView(it) }
        }
        if (currencyChips.none { it.isChecked }) currencyChips.first().isChecked = true
        root.addView(cgCurrency)

        // 3. MONTOS Y PLAZOS
        sectionHeader("3. MONTOS Y PLAZOS (TRANSPARENCIA)")
        val amountRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val (tilMinAmt, etMinAmt) = makeInput(
            hint = "Monto mínimo (ej. 300)",
            initial = if (currentConfig.minAmount > 0) com.gomezmart.app.util.CurrencyManager.formatNumber(currentConfig.minAmount) else "",
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        val (tilMaxAmt, etMaxAmt) = makeInput(
            hint = "Monto máximo (ej. 5000)",
            initial = if (currentConfig.maxAmount > 0) com.gomezmart.app.util.CurrencyManager.formatNumber(currentConfig.maxAmount) else "",
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        (tilMinAmt.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; marginEnd = dp(6) }
        (tilMaxAmt.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; marginStart = dp(6) }
        amountRow.addView(tilMinAmt)
        amountRow.addView(tilMaxAmt)
        root.addView(amountRow)

        val termRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val (tilMinTerm, etMinTerm) = makeInput(
            hint = "Plazo mínimo (ej. 2)",
            initial = if (currentConfig.minTermCount > 0) currentConfig.minTermCount.toString() else "",
            inputType = InputType.TYPE_CLASS_NUMBER
        )
        val (tilMaxTerm, etMaxTerm) = makeInput(
            hint = "Plazo máximo (ej. 6)",
            initial = if (currentConfig.maxTermCount > 0) currentConfig.maxTermCount.toString() else "",
            inputType = InputType.TYPE_CLASS_NUMBER
        )
        (tilMinTerm.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; marginEnd = dp(6) }
        (tilMaxTerm.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; marginStart = dp(6) }
        termRow.addView(tilMinTerm)
        termRow.addView(tilMaxTerm)
        root.addView(termRow)

        val cgTermUnit = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        val unitOptions = listOf(
            LoanStoreConfig.UNIT_MONTHS to "Meses (mín. máx 2)",
            LoanStoreConfig.UNIT_WEEKS to "Semanas (mín. máx 9)",
            LoanStoreConfig.UNIT_DAYS to "Días (mín. máx 60)"
        )
        val unitChips = unitOptions.map { (code, label) ->
            Chip(context).apply {
                id = View.generateViewId()
                text = label
                tag = code
                isCheckable = true
                isChecked = currentConfig.termUnit == code
            }.also { cgTermUnit.addView(it) }
        }
        root.addView(cgTermUnit)

        root.addView(TextView(context).apply {
            text = tr(R.string.c_frecuencias_de_cuota_permitidas)
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.slate_600))
            setPadding(0, dp(8), 0, dp(4))
        })
        val freqRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val cbWeekly = CheckBox(context).apply {
            text = tr(R.string.c_semanal)
            isChecked = currentConfig.allowedFrequencies.contains(LoanStoreConfig.FREQ_WEEKLY)
        }
        val cbBiweekly = CheckBox(context).apply {
            text = tr(R.string.c_quincenal)
            isChecked = currentConfig.allowedFrequencies.contains(LoanStoreConfig.FREQ_BIWEEKLY)
        }
        val cbMonthly = CheckBox(context).apply {
            text = tr(R.string.c_mensual)
            isChecked = currentConfig.allowedFrequencies.contains(LoanStoreConfig.FREQ_MONTHLY)
        }
        freqRow.addView(cbWeekly)
        freqRow.addView(cbBiweekly)
        freqRow.addView(cbMonthly)
        root.addView(freqRow)

        // 4. TASA DE INTERÉS Y FÓRMULA
        sectionHeader("4. TASA DE INTERÉS REFERENCIAL Y COMISIONES")
        val (tilRate, etRate) = makeInput(
            hint = "Tasa referencial % (ej. 6)",
            initial = if (currentConfig.interestRatePercent > 0) com.gomezmart.app.util.CurrencyManager.formatNumber(currentConfig.interestRatePercent) else "",
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL,
            helper = "Se mostrará también el equivalente anual referencial para transparencia."
        )
        root.addView(tilRate)

        val cgRatePeriod = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        val periodOptions = listOf(
            LoanStoreConfig.PERIOD_MONTHLY to "Mensual",
            LoanStoreConfig.PERIOD_BIWEEKLY to "Quincenal",
            LoanStoreConfig.PERIOD_WEEKLY to "Semanal",
            LoanStoreConfig.PERIOD_ANNUAL to "Anual (TEA)"
        )
        val periodChips = periodOptions.map { (code, label) ->
            Chip(context).apply {
                id = View.generateViewId()
                text = label
                tag = code
                isCheckable = true
                isChecked = currentConfig.interestPeriod == code
            }.also { cgRatePeriod.addView(it) }
        }
        root.addView(cgRatePeriod)

        root.addView(TextView(context).apply {
            text = tr(R.string.c_formula_del_simulador)
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.slate_600))
            setPadding(0, dp(8), 0, dp(2))
        })
        val rgMode = RadioGroup(context).apply { orientation = RadioGroup.VERTICAL }
        val rbSimple = RadioButton(context).apply { id = View.generateViewId(); text = "Interés simple por periodo (recomendado microcréditos)" }
        val rbFrench = RadioButton(context).apply { id = View.generateViewId(); text = "Cuota fija amortizada (sistema francés / financieras)" }
        rgMode.addView(rbSimple)
        rgMode.addView(rbFrench)
        if (currentConfig.interestCalculationMode == LoanStoreConfig.MODE_AMORTIZED_FRENCH) {
            rgMode.check(rbFrench.id)
        } else {
            rgMode.check(rbSimple.id)
        }
        root.addView(rgMode)

        val (tilFees, etFees) = makeInput(
            hint = "Nota de comisiones o gastos (opcional)",
            initial = currentConfig.feesNote
        )
        root.addView(tilFees)

        // 5. PRIVACIDAD DE UBICACIÓN
        sectionHeader("5. PRIVACIDAD DE UBICACIÓN")
        val swHideAddress = MaterialSwitch(context).apply {
            text = tr(R.string.c_proteger_direccion_exacta_mostrar_solo_z)
            isChecked = currentConfig.hideExactAddress
            textSize = 13f
        }
        root.addView(swHideAddress)

        val (tilZone, etZone) = makeInput(
            hint = "Zona de cobertura pública (ej. Requena, Loreto)",
            initial = currentConfig.publicZoneLabel,
            helper = "Recomendado si eres prestamista independiente sin local comercial público."
        )
        root.addView(tilZone)

        // BOTÓN GUARDAR
        val btnSave = MaterialButton(context).apply {
            text = tr(R.string.c_guardar_condiciones)
            textSize = 14.5f
            isAllCaps = false
            cornerRadius = dp(14)
            setBackgroundColor(ContextCompat.getColor(context, R.color.purple_600))
            setTextColor(ContextCompat.getColor(context, R.color.white))
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(50)
            )
            lp.topMargin = dp(14)
            layoutParams = lp
        }
        btnSave.setOnClickListener {
            val selectedEntity = when (rgEntity.checkedRadioButtonId) {
                rbComp.id -> LoanStoreConfig.ENTITY_COMPANY
                rbSup.id -> LoanStoreConfig.ENTITY_SUPERVISED
                else -> LoanStoreConfig.ENTITY_INDEPENDENT
            }
            val selectedStatus = statusChips.firstOrNull { it.isChecked }?.tag?.toString()
                ?: LoanStoreConfig.AVAILABILITY_AVAILABLE
            val selectedCurrency = currencyChips.firstOrNull { it.isChecked }?.tag?.toString() ?: "PEN"
            val selectedUnit = unitChips.firstOrNull { it.isChecked }?.tag?.toString()
                ?: LoanStoreConfig.UNIT_MONTHS
            val selectedPeriod = periodChips.firstOrNull { it.isChecked }?.tag?.toString()
                ?: LoanStoreConfig.PERIOD_MONTHLY
            val selectedMode = if (rgMode.checkedRadioButtonId == rbFrench.id) {
                LoanStoreConfig.MODE_AMORTIZED_FRENCH
            } else {
                LoanStoreConfig.MODE_SIMPLE_FLAT
            }
            val freqs = mutableListOf<String>()
            if (cbWeekly.isChecked) freqs.add(LoanStoreConfig.FREQ_WEEKLY)
            if (cbBiweekly.isChecked) freqs.add(LoanStoreConfig.FREQ_BIWEEKLY)
            if (cbMonthly.isChecked) freqs.add(LoanStoreConfig.FREQ_MONTHLY)

            val regLabel = when (selectedCurrency) {
                "MXN" -> "RFC"
                "EUR" -> "P.IVA"
                else -> "RUC"
            }

            val draft = currentConfig.copy(
                entityType = selectedEntity,
                entityRegistrationId = if (selectedEntity == LoanStoreConfig.ENTITY_INDEPENDENT) "" else etRegId.text?.toString()?.trim().orEmpty(),
                entityRegistrationLabel = regLabel,
                availabilityStatus = selectedStatus,
                responseTimeLabel = etResponse.text?.toString()?.trim().orEmpty(),
                currencyCode = selectedCurrency,
                minAmount = etMinAmt.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 0.0,
                maxAmount = etMaxAmt.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 0.0,
                minTermCount = etMinTerm.text?.toString()?.toIntOrNull() ?: 0,
                maxTermCount = etMaxTerm.text?.toString()?.toIntOrNull() ?: 0,
                termUnit = selectedUnit,
                allowedFrequencies = freqs,
                interestRatePercent = etRate.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 0.0,
                interestPeriod = selectedPeriod,
                interestCalculationMode = selectedMode,
                feesNote = etFees.text?.toString()?.trim().orEmpty(),
                hideExactAddress = swHideAddress.isChecked,
                publicZoneLabel = etZone.text?.toString()?.trim().orEmpty()
            )

            val errors = LoanComplianceValidator.validateConditionsDraft(draft)
            if (errors.isNotEmpty()) {
                Toast.makeText(context, "⚠️ ${errors.first()}", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            onSave(draft)
            dialog.dismiss()
        }
        root.addView(btnSave)

        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }
}
