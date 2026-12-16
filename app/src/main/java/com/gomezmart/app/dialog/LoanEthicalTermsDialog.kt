package com.gomezmart.app.dialog

import android.content.Context
import android.graphics.Typeface
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import com.gomezmart.app.R
import com.gomezmart.app.util.tr

/**
 * Declaración jurada obligatoria de cumplimiento legal y ética antes de publicar
 * una página de servicios de préstamos en el Mercado en Línea de GoMezMart.
 */
object LoanEthicalTermsDialog {

    fun show(
        context: Context,
        onAccepted: () -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val scroll = ScrollView(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(20), dp(6))
        }
        scroll.addView(container)

        container.addView(TextView(context).apply {
            text = tr(R.string.c_por_la_sensibilidad_legal_de_los)
            textSize = 13f
            setTextColor(ContextCompat.getColor(context, R.color.slate_700))
            setLineSpacing(4f, 1f)
        })

        val bullets = listOf(
            "1. Identidad y condiciones reales: Toda la información, tasas referenciales y plazos publicados son veraces y verificables.",
            "2. Cero cobros por adelantado: Nunca pediré transferencias, depósitos ni pagos previos para 'aprobar', 'asegurar' o 'liberar' un préstamo.",
            "3. Trato ético y legal: No ejerceré amenazas, hostigamiento, extorsión ni acceso indebido a contactos o datos privados del cliente.",
            "4. Transparencia previa al acuerdo: Informaré claramente el monto total a pagar, tasa, plazo y condiciones antes de formalizar cualquier préstamo.",
            "5. Deslinde y moderación: Reconozco que GoMezMart solo brinda un escaparate de contacto y puede suspender la página inmediatamente ante denuncias fundamentadas."
        )

        bullets.forEach { line ->
            container.addView(TextView(context).apply {
                text = line
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.slate_800))
                setPadding(0, dp(8), 0, 0)
                setLineSpacing(3f, 1f)
            })
        }

        val cbAccept = CheckBox(context).apply {
            text = tr(R.string.c_he_leido_y_acepto_el_compromiso)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(context, R.color.purple_800))
            setPadding(dp(4), dp(12), dp(4), dp(4))
        }
        container.addView(cbAccept)

        val dialog = AlertDialog.Builder(context)
            .setTitle(tr(R.string.c_compromiso_etico_y_legal))
            .setView(scroll)
            .setPositiveButton(tr(R.string.c_aceptar_y_continuar)) { _, _ ->
                onAccepted()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .create()

        dialog.setOnShowListener {
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positive.isEnabled = false
            cbAccept.setOnCheckedChangeListener { _, isChecked ->
                positive.isEnabled = isChecked
            }
        }
        dialog.show()
    }
}
