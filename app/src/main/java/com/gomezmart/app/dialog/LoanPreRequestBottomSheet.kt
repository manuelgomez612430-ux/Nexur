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
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.gomezmart.app.R
import com.gomezmart.app.data.LoanPlan
import com.gomezmart.app.data.LoanSimulationResult
import com.gomezmart.app.data.LoanStoreConfig
import java.util.Locale

/**
 * BottomSheet de pre-solicitud segura para el comprador.
 * No solicita DNI ni claves bancarias; envía una consulta estructurada al Chat interno o WhatsApp.
 */
object LoanPreRequestBottomSheet {

    fun show(
        context: Context,
        storeName: String,
        simulation: LoanSimulationResult?,
        selectedPlan: LoanPlan?,
        hasWhatsApp: Boolean,
        isPreviewDemo: Boolean,
        onSendViaChat: (structuredMessage: String) -> Unit,
        onSendViaWhatsApp: (structuredMessage: String) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val dialog = BottomSheetDialog(context)
        val scroll = ScrollView(context).apply { isFillViewport = true }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(18), dp(20), dp(28))
            setBackgroundColor(ContextCompat.getColor(context, R.color.white))
        }
        scroll.addView(root)

        root.addView(TextView(context).apply {
            text = "💬 Solicitar información de préstamo"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.slate_900))
        })

        if (isPreviewDemo) {
            root.addView(TextView(context).apply {
                text = "👁️ Modo vista previa: así verán tus clientes la solicitud rápida antes de iniciar chat contigo."
                textSize = 12f
                setTextColor(ContextCompat.getColor(context, R.color.purple_700))
                setBackgroundColor(ContextCompat.getColor(context, R.color.purple_50))
                setPadding(dp(12), dp(8), dp(12), dp(8))
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.topMargin = dp(8)
                layoutParams = lp
            })
        }

        // Resumen de simulación
        if (simulation != null) {
            val summaryCard = MaterialCardView(context).apply {
                radius = dp(14).toFloat()
                cardElevation = 0f
                setCardBackgroundColor(ContextCompat.getColor(context, R.color.purple_50))
                strokeColor = ContextCompat.getColor(context, R.color.purple_200)
                strokeWidth = dp(1)
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                lp.topMargin = dp(12)
                layoutParams = lp
            }
            val summaryBody = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
            }
            val unitText = LoanStoreConfig.formatUnitLabel(simulation.termUnit, simulation.termCount != 1)
            val freqText = LoanStoreConfig.formatFrequencyLabel(simulation.frequency)
            val planLine = selectedPlan?.let { "Plan: ${it.title}\n" } ?: ""
            summaryBody.addView(TextView(context).apply {
                text = String.format(
                    Locale.US,
                    "%sMonto consultado: %s %s\nPlazo: %d %s (%s)\nCuota ref.: %d cuotas de %s %s",
                    planLine,
                    simulation.currencySymbol, com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(simulation.principal),
                    simulation.termCount, unitText, freqText,
                    simulation.installmentCount, simulation.currencySymbol, com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(simulation.installmentAmount)
                )
                textSize = 13f
                setTypeface(null, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(context, R.color.purple_800))
                setLineSpacing(4f, 1f)
            })
            summaryCard.addView(summaryBody)
            root.addView(summaryCard)
        }

        // Finalidad opcional
        root.addView(TextView(context).apply {
            text = "Motivo de la consulta (opcional)"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.slate_700))
            setPadding(0, dp(14), 0, dp(6))
        })
        val cgPurpose = ChipGroup(context).apply { isSingleSelection = true }
        val purposes = listOf("Negocio / Capital", "Personal", "Emergencia", "Hogar / Mejoras", "Otro")
        val purposeChips = purposes.map { label ->
            Chip(context).apply {
                id = View.generateViewId()
                text = label
                isCheckable = true
            }.also { cgPurpose.addView(it) }
        }
        root.addView(cgPurpose)

        // Nota breve
        val tilNote = TextInputLayout(
            context,
            null,
            com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = "Mensaje breve (ej. horario disponible o consulta)"
            boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(10)
            layoutParams = lp
        }
        val etNote = TextInputEditText(tilNote.context).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 2
            textSize = 14f
        }
        tilNote.addView(etNote)
        root.addView(tilNote)

        // Recordatorio de seguridad
        root.addView(TextView(context).apply {
            text = "🛡️ Recordatorio de seguridad: No envíes claves, fotos de tarjetas ni dinero por adelantado. Toda evaluación inicial es gratuita."
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(context, R.color.amber_700))
            setBackgroundColor(ContextCompat.getColor(context, R.color.amber_50))
            setPadding(dp(12), dp(8), dp(12), dp(8))
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = dp(12)
            layoutParams = lp
        })

        fun buildMessage(): String {
            val sb = StringBuilder()
            sb.append("Hola, vi tu servicio \"$storeName\" en GoMezMart y deseo consultar por un préstamo.")
            if (selectedPlan != null) {
                sb.append("\n• Modalidad: ${selectedPlan.title}")
            }
            if (simulation != null) {
                val unitText = LoanStoreConfig.formatUnitLabel(simulation.termUnit, simulation.termCount != 1)
                val freqText = LoanStoreConfig.formatFrequencyLabel(simulation.frequency)
                sb.append(
                    String.format(
                        Locale.US,
                        "\n• Monto simulado: %s %s\n• Plazo: %d %s (pago %s)\n• Cuota referencial: %d x %s %s",
                        simulation.currencySymbol, com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(simulation.principal),
                        simulation.termCount, unitText, freqText.lowercase(Locale.ROOT),
                        simulation.installmentCount, simulation.currencySymbol, com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(simulation.installmentAmount)
                    )
                )
            }
            val selectedPurpose = purposeChips.firstOrNull { it.isChecked }?.text?.toString()
            if (!selectedPurpose.isNullOrBlank()) {
                sb.append("\n• Motivo: $selectedPurpose")
            }
            val note = etNote.text?.toString()?.trim().orEmpty()
            if (note.isNotBlank()) {
                sb.append("\n• Comentario: $note")
            }
            sb.append("\n¿Podrían indicarme los pasos para la evaluación?")
            return sb.toString()
        }

        // Botón Chat interno
        val btnChat = MaterialButton(context).apply {
            text = "💬 Consultar por Chat GoMezMart"
            isAllCaps = false
            textSize = 14.5f
            cornerRadius = dp(14)
            setBackgroundColor(ContextCompat.getColor(context, R.color.purple_600))
            setTextColor(ContextCompat.getColor(context, R.color.white))
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(50))
            lp.topMargin = dp(14)
            layoutParams = lp
        }
        btnChat.setOnClickListener {
            if (isPreviewDemo) {
                Toast.makeText(context, "Vista previa: se abriría el Chat con tu resumen prellenado", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
                return@setOnClickListener
            }
            dialog.dismiss()
            onSendViaChat(buildMessage())
        }
        root.addView(btnChat)

        if (hasWhatsApp) {
            val btnWa = MaterialButton(
                context,
                null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle
            ).apply {
                text = "📱 Consultar por WhatsApp"
                isAllCaps = false
                textSize = 14f
                cornerRadius = dp(14)
                setTextColor(ContextCompat.getColor(context, R.color.emerald_700))
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(46))
                lp.topMargin = dp(8)
                layoutParams = lp
            }
            btnWa.setOnClickListener {
                if (isPreviewDemo) {
                    Toast.makeText(context, "Vista previa: se abriría WhatsApp con el mensaje estructurado", Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                    return@setOnClickListener
                }
                dialog.dismiss()
                onSendViaWhatsApp(buildMessage())
            }
            root.addView(btnWa)
        }

        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }
}
