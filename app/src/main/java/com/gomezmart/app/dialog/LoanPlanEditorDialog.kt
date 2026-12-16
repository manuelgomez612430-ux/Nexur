package com.gomezmart.app.dialog

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.gomezmart.app.R
import com.gomezmart.app.data.LoanPlan
import com.gomezmart.app.data.LoanStoreConfig
import com.gomezmart.app.util.LoanComplianceValidator
import com.gomezmart.app.util.LoanSimulatorCalculator
import com.gomezmart.app.util.tr

/**
 * BottomSheet para crear o editar una Modalidad / Plan de Préstamo.
 */
object LoanPlanEditorDialog {

    fun show(
        context: Context,
        existingPlan: LoanPlan?,
        defaultConfig: LoanStoreConfig,
        onSave: (LoanPlan) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val base = existingPlan ?: LoanPlan(
            minAmount = defaultConfig.minAmount.takeIf { it > 0 } ?: 300.0,
            maxAmount = defaultConfig.maxAmount.takeIf { it > 0 } ?: 2000.0,
            minTermCount = defaultConfig.minTermCount.coerceAtLeast(2),
            maxTermCount = defaultConfig.maxTermCount.coerceAtLeast(6),
            termUnit = defaultConfig.termUnit,
            interestRatePercent = defaultConfig.interestRatePercent.takeIf { it > 0 } ?: 6.0,
            interestPeriod = defaultConfig.interestPeriod
        )

        val dialog = BottomSheetDialog(context)
        val scroll = ScrollView(context).apply { isFillViewport = true }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(26))
            setBackgroundColor(ContextCompat.getColor(context, R.color.white))
        }
        scroll.addView(root)

        fun makeInput(
            hint: String,
            initial: String,
            inputType: Int = InputType.TYPE_CLASS_TEXT
        ): Pair<TextInputLayout, TextInputEditText> {
            val til = TextInputLayout(
                context,
                null,
                com.google.android.material.R.attr.textInputOutlinedStyle
            ).apply {
                this.hint = hint
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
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

        root.addView(TextView(context).apply {
            text = if (existingPlan == null) tr(R.string.c_nueva_modalidad_de_prestamo) else "✏️ Editar Modalidad"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.slate_900))
        })
        root.addView(TextView(context).apply {
            text = tr(R.string.c_cuando_tus_clientes_toquen_esta_tarjeta)
            textSize = 12f
            setTextColor(ContextCompat.getColor(context, R.color.slate_500))
            setPadding(0, dp(4), 0, dp(12))
        })

        // Categoría
        val cgCat = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        val categories = listOf(
            LoanPlan.CATEGORY_PERSONAL to "👤 Personal",
            LoanPlan.CATEGORY_BUSINESS to "💼 Negocio / Capital",
            LoanPlan.CATEGORY_COLLATERAL to "🔐 Con Garantía",
            LoanPlan.CATEGORY_MICROCREDIT to "⚡ Microcrédito",
            LoanPlan.CATEGORY_EMERGENCY to "🛡️ Emergencia"
        )
        val catChips = categories.map { (code, label) ->
            Chip(context).apply {
                id = View.generateViewId()
                text = label
                tag = code
                isCheckable = true
                isChecked = base.category == code
            }.also { cgCat.addView(it) }
        }
        root.addView(cgCat)

        val (tilTitle, etTitle) = makeInput(tr(R.string.c_nombre_del_plan_ej_capital_de), base.title)
        (tilTitle.layoutParams as LinearLayout.LayoutParams).topMargin = dp(10)
        root.addView(tilTitle)

        val (tilSub, etSub) = makeInput(tr(R.string.c_descripcion_breve_para_quien_es_ideal), base.subtitle)
        root.addView(tilSub)

        val (tilTag, etTag) = makeInput("Etiqueta destacada (ej. En 24h, Sin aval)", base.highlightTag)
        root.addView(tilTag)

        // Montos
        val amtRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val (tilMinAmt, etMinAmt) = makeInput(
            tr(R.string.c_monto_min_ej_300),
            if (existingPlan != null && base.minAmount > 0) com.gomezmart.app.util.CurrencyManager.formatNumber(base.minAmount) else "",
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        val (tilMaxAmt, etMaxAmt) = makeInput(
            tr(R.string.c_monto_max_ej_2000),
            if (existingPlan != null && base.maxAmount > 0) com.gomezmart.app.util.CurrencyManager.formatNumber(base.maxAmount) else "",
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        (tilMinAmt.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; marginEnd = dp(6) }
        (tilMaxAmt.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; marginStart = dp(6) }
        amtRow.addView(tilMinAmt)
        amtRow.addView(tilMaxAmt)
        root.addView(amtRow)

        // Plazos
        val termRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val (tilMinT, etMinT) = makeInput(
            tr(R.string.c_plazo_min_ej_2),
            if (existingPlan != null && base.minTermCount > 0) base.minTermCount.toString() else "",
            InputType.TYPE_CLASS_NUMBER
        )
        val (tilMaxT, etMaxT) = makeInput(
            tr(R.string.c_plazo_max_ej_6),
            if (existingPlan != null && base.maxTermCount > 0) base.maxTermCount.toString() else "",
            InputType.TYPE_CLASS_NUMBER
        )
        (tilMinT.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; marginEnd = dp(6) }
        (tilMaxT.layoutParams as LinearLayout.LayoutParams).apply { width = 0; weight = 1f; marginStart = dp(6) }
        termRow.addView(tilMinT)
        termRow.addView(tilMaxT)
        root.addView(termRow)

        val cgUnit = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        val unitChips = listOf(
            LoanStoreConfig.UNIT_MONTHS to "Meses",
            LoanStoreConfig.UNIT_WEEKS to "Semanas",
            LoanStoreConfig.UNIT_DAYS to "Días"
        ).map { (code, label) ->
            Chip(context).apply {
                id = View.generateViewId()
                text = label
                tag = code
                isCheckable = true
                isChecked = base.termUnit == code
            }.also { cgUnit.addView(it) }
        }
        root.addView(cgUnit)

        // Tasa
        val (tilRate, etRate) = makeInput(
            "Tasa referencial % (ej. 6)",
            if (existingPlan != null && base.interestRatePercent > 0) com.gomezmart.app.util.CurrencyManager.formatNumber(base.interestRatePercent) else "",
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        (tilRate.layoutParams as LinearLayout.LayoutParams).topMargin = dp(8)
        root.addView(tilRate)

        val cgPeriod = ChipGroup(context).apply { isSingleSelection = true; isSelectionRequired = true }
        val periodChips = listOf(
            LoanStoreConfig.PERIOD_MONTHLY to "Mensual",
            LoanStoreConfig.PERIOD_BIWEEKLY to "Quincenal",
            LoanStoreConfig.PERIOD_WEEKLY to "Semanal",
            LoanStoreConfig.PERIOD_ANNUAL to "Anual"
        ).map { (code, label) ->
            Chip(context).apply {
                id = View.generateViewId()
                text = label
                tag = code
                isCheckable = true
                isChecked = base.interestPeriod == code
            }.also { cgPeriod.addView(it) }
        }
        root.addView(cgPeriod)

        val btnSave = MaterialButton(context).apply {
            text = if (existingPlan == null) "Agregar modalidad" else "Guardar cambios"
            isAllCaps = false
            textSize = 14.5f
            cornerRadius = dp(14)
            setBackgroundColor(ContextCompat.getColor(context, R.color.purple_600))
            setTextColor(ContextCompat.getColor(context, R.color.white))
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48))
            lp.topMargin = dp(14)
            layoutParams = lp
        }
        btnSave.setOnClickListener {
            val title = etTitle.text?.toString()?.trim().orEmpty()
            val subtitle = etSub.text?.toString()?.trim().orEmpty()
            val tag = etTag.text?.toString()?.trim().orEmpty()
            val minAmt = etMinAmt.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 0.0
            val maxAmt = etMaxAmt.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 0.0
            val minT = etMinT.text?.toString()?.toIntOrNull() ?: 0
            val maxT = etMaxT.text?.toString()?.toIntOrNull() ?: 0
            val unit = unitChips.firstOrNull { it.isChecked }?.tag?.toString() ?: LoanStoreConfig.UNIT_MONTHS
            val rate = etRate.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 0.0
            val period = periodChips.firstOrNull { it.isChecked }?.tag?.toString() ?: LoanStoreConfig.PERIOD_MONTHLY
            val cat = catChips.firstOrNull { it.isChecked }?.tag?.toString() ?: LoanPlan.CATEGORY_PERSONAL

            if (title.length < 3) {
                Toast.makeText(context, tr(R.string.c_ingresa_un_nombre_valido_para_el), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (minAmt <= 0 || maxAmt < minAmt) {
                Toast.makeText(context, tr(R.string.c_revisa_los_montos_minimo_y_maximo), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (minT <= 0 || maxT < minT || LoanSimulatorCalculator.termToDays(maxT, unit) < LoanComplianceValidator.MIN_PUBLIC_MAX_TERM_DAYS) {
                Toast.makeText(context, tr(R.string.c_el_plazo_maximo_debe_ser_de), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (rate <= 0.0 || rate > 300.0) {
                Toast.makeText(context, tr(R.string.c_ingresa_una_tasa_referencial_valida), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (LoanComplianceValidator.findProhibitedPhrases(title, subtitle, tag).isNotEmpty()) {
                Toast.makeText(context, tr(R.string.c_se_detectaron_terminos_prohibidos_cobros), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            onSave(
                base.copy(
                    category = cat,
                    title = title,
                    subtitle = subtitle,
                    minAmount = minAmt,
                    maxAmount = maxAmt,
                    minTermCount = minT,
                    maxTermCount = maxT,
                    termUnit = unit,
                    interestRatePercent = rate,
                    interestPeriod = period,
                    highlightTag = tag
                )
            )
            dialog.dismiss()
        }
        root.addView(btnSave)

        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }
}
