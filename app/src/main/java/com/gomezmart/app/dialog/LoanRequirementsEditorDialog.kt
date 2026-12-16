package com.gomezmart.app.dialog

import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.gomezmart.app.R
import com.gomezmart.app.data.LoanStoreConfig
import com.gomezmart.app.util.LoanComplianceValidator
import com.gomezmart.app.util.tr

/**
 * BottomSheet con checklist estándar de requisitos para solicitar un préstamo + nota adicional.
 */
object LoanRequirementsEditorDialog {

    fun show(
        context: Context,
        currentChips: List<String>,
        currentExtraNote: String,
        onSave: (selectedChips: List<String>, extraNote: String) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val dialog = BottomSheetDialog(context)
        val scroll = ScrollView(context).apply { isFillViewport = true }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(26))
            setBackgroundColor(ContextCompat.getColor(context, R.color.white))
        }
        scroll.addView(root)

        root.addView(TextView(context).apply {
            text = tr(R.string.c_requisitos_para_solicitar)
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.slate_900))
        })
        root.addView(TextView(context).apply {
            text = tr(R.string.c_marca_los_requisitos_reales_que_solicita)
            textSize = 12.5f
            setTextColor(ContextCompat.getColor(context, R.color.slate_500))
            setPadding(0, dp(4), 0, dp(12))
        })

        val selectedSet = currentChips.toMutableSet()
        val checkBoxes = LoanStoreConfig.STANDARD_REQUIREMENT_CHIPS.map { (key, label) ->
            CheckBox(context).apply {
                text = label
                textSize = 13.5f
                setTextColor(ContextCompat.getColor(context, R.color.slate_800))
                isChecked = selectedSet.contains(key)
                tag = key
                setPadding(dp(6), dp(6), dp(6), dp(6))
            }.also { root.addView(it) }
        }

        val tilExtra = TextInputLayout(
            context,
            null,
            com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = tr(R.string.c_aclaraciones_o_horarios_de_evaluacion_op)
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dp(12)
            layoutParams = lp
        }
        val etExtra = TextInputEditText(tilExtra.context).apply {
            setText(currentExtraNote)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 3
            textSize = 14f
        }
        tilExtra.addView(etExtra)
        root.addView(tilExtra)

        val btnSave = MaterialButton(context).apply {
            text = tr(R.string.c_guardar_requisitos)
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
            val chosen = checkBoxes.filter { it.isChecked }.map { it.tag.toString() }
            val note = etExtra.text?.toString()?.trim().orEmpty()
            if (chosen.isEmpty() && note.length < 8) {
                Toast.makeText(context, tr(R.string.c_selecciona_al_menos_un_requisito_o), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (LoanComplianceValidator.findProhibitedPhrases(note).isNotEmpty()) {
                Toast.makeText(context, tr(R.string.c_texto_rechazado_no_se_permiten_cobros), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            onSave(chosen, note)
            dialog.dismiss()
        }
        root.addView(btnSave)

        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }
}
