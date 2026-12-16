package com.gomezmart.app.dialog

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.gomezmart.app.data.ProductStoreConfig
import com.gomezmart.app.util.ProductStoreComplianceValidator
import com.gomezmart.app.util.tr

/**
 * Editor inline de política de cambios, devoluciones y garantía para el consumidor.
 */
object ProductStorePoliciesDialog {

    fun show(
        context: Context,
        current: ProductStoreConfig,
        onSave: (ProductStoreConfig) -> Unit
    ) {
        val dialog = BottomSheetDialog(context)
        val d = context.resources.displayMetrics.density
        val pad = (18 * d).toInt()

        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, (26 * d).toInt())
            setBackgroundColor(Color.WHITE)
        }
        scroll.addView(root)

        root.addView(TextView(context).apply {
            text = tr(com.gomezmart.app.R.string.c_politica_de_cambios_y_garantia)
            textSize = 18.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        })
        root.addView(TextView(context).apply {
            text = tr(com.gomezmart.app.R.string.c_una_politica_transparente_protege_a_tus)
            textSize = 12.5f
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, (4 * d).toInt(), 0, (12 * d).toInt())
        })

        var selectedType = current.returnPolicyType
        val presets = listOf(
            Triple(
                ProductStoreConfig.RETURN_EXCHANGE_7_DAYS,
                tr(com.gomezmart.app.R.string.c_cambios_hasta_7_dias),
                tr(com.gomezmart.app.R.string.c_cambios_por_falla_de_fabrica_o)
            ),
            Triple(
                ProductStoreConfig.RETURN_EXCHANGE_3_DAYS,
                tr(com.gomezmart.app.R.string.c_cambios_hasta_3_dias),
                tr(com.gomezmart.app.R.string.c_cambios_o_reposicion_dentro_de_3)
            ),
            Triple(
                ProductStoreConfig.RETURN_WARRANTY_DEFECT,
                tr(com.gomezmart.app.R.string.c_garantia_por_falla),
                tr(com.gomezmart.app.R.string.c_reposicion_o_cambio_inmediato_si_el)
            ),
            Triple(
                ProductStoreConfig.RETURN_CUSTOM,
                "Personalizada",
                current.returnPolicyDetail
            )
        )

        val tilDetail = TextInputLayout(
            context,
            null,
            com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = tr(com.gomezmart.app.R.string.c_detalle_claro_de_tu_politica_de)
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * d).toInt() }
        }
        val etDetail = TextInputEditText(tilDetail.context).apply {
            setText(current.returnPolicyDetail)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
            maxLines = 5
        }
        tilDetail.addView(etDetail)

        val cgPresets = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        presets.forEach { (code, label, defaultText) ->
            cgPresets.addView(Chip(context).apply {
                text = label
                isCheckable = true
                isChecked = code == selectedType
                setOnClickListener {
                    selectedType = code
                    if (code != ProductStoreConfig.RETURN_CUSTOM) {
                        etDetail.setText(defaultText)
                    }
                }
            })
        }
        root.addView(cgPresets)
        root.addView(tilDetail)

        val tilWarranty = TextInputLayout(
            context,
            null,
            com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = tr(com.gomezmart.app.R.string.c_resumen_de_garantia_o_autenticidad)
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            helperText = tr(com.gomezmart.app.R.string.c_ej_productos_originales_sellados_con_gar)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * d).toInt() }
        }
        val etWarranty = TextInputEditText(tilWarranty.context).apply {
            setText(current.warrantySummary)
        }
        tilWarranty.addView(etWarranty)
        root.addView(tilWarranty)

        val btnSave = MaterialButton(context).apply {
            text = tr(com.gomezmart.app.R.string.c_guardar_politicas)
            isAllCaps = false
            setBackgroundColor(Color.parseColor("#7C3AED"))
            setTextColor(Color.WHITE)
            cornerRadius = (14 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (50 * d).toInt()
            ).apply { topMargin = (18 * d).toInt() }
        }
        root.addView(btnSave)

        btnSave.setOnClickListener {
            val detail = etDetail.text?.toString()?.trim().orEmpty()
            val warranty = etWarranty.text?.toString()?.trim().orEmpty().ifBlank { tr(com.gomezmart.app.R.string.c_productos_verificados_con_garantia_de_ti) }
            if (detail.length < 10) {
                Toast.makeText(context, tr(com.gomezmart.app.R.string.c_escribe_una_politica_clara_de_al), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val flagged = ProductStoreComplianceValidator.findProhibitedPhrases(detail, warranty)
            if (flagged.isNotEmpty()) {
                Toast.makeText(context, tr(com.gomezmart.app.R.string.c_texto_no_permitido_por_politicas_al, flagged.first()), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            onSave(
                current.copy(
                    returnPolicyType = selectedType,
                    returnPolicyDetail = detail,
                    warrantySummary = warranty
                )
            )
            dialog.dismiss()
        }

        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }
}
