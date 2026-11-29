package com.gomezmart.app.dialog

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.button.MaterialButton
import com.gomezmart.app.data.ProductStoreConfig

/**
 * Compromiso obligatorio de Comercio Responsable y Protección al Consumidor
 * antes de publicar por primera vez (o republicar) una tienda PRODUCTS.
 */
object ProductCommerceTermsDialog {

    fun show(
        context: Context,
        onAccepted: (version: String, acceptedAt: Long) -> Unit
    ) {
        val d = context.resources.displayMetrics.density
        val pad = (20 * d).toInt()

        val scroll = ScrollView(context)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        scroll.addView(container)

        container.addView(TextView(context).apply {
            text = "🛡️ Compromiso de Comercio Responsable"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        })

        container.addView(TextView(context).apply {
            text = "Para mantener el Mercado GoMezMart seguro y transparente para todos los compradores, confirma los siguientes compromisos antes de publicar tu tienda:"
            textSize = 13f
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, (8 * d).toInt(), 0, (12 * d).toInt())
        })

        val bullets = listOf(
            "1. Solo publicaré productos lícitos, reales y permitidos por la ley y las políticas de Google Play (sin bienes prohibidos ni falsificaciones).",
            "2. Informaré precios totales claros y costos de envío reales, sin cobros ocultos ni publicidad engañosa.",
            "3. Cumpliré con los horarios, entregas, garantía y política de cambios publicados en mi página.",
            "4. Nunca solicitaré claves bancarias, códigos SMS ni datos confidenciales de tarjetas a mis clientes.",
            "5. Acepto que GoMezMart actúa únicamente como plataforma escaparate y puede suspender mi página ante denuncias fundadas o incumplimiento."
        )

        bullets.forEach { line ->
            container.addView(TextView(context).apply {
                text = line
                textSize = 12.5f
                setTextColor(Color.parseColor("#1E293B"))
                setPadding(0, (4 * d).toInt(), 0, (4 * d).toInt())
            })
        }

        val cbAccept = CheckBox(context).apply {
            text = "Declaro haber leído y acepto cumplir este Compromiso de Comercio Responsable (v${ProductStoreConfig.CURRENT_COMMERCE_TERMS_VERSION})."
            textSize = 13f
            setTextColor(Color.parseColor("#0F172A"))
            setPadding(0, (12 * d).toInt(), 0, (8 * d).toInt())
        }
        container.addView(cbAccept)

        val dialog = AlertDialog.Builder(context)
            .setView(scroll)
            .setNegativeButton("Cancelar", null)
            .setPositiveButton("Aceptar y continuar", null)
            .create()

        dialog.setOnShowListener {
            val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positive.isEnabled = false
            positive.alpha = 0.45f
            cbAccept.setOnCheckedChangeListener { _, checked ->
                positive.isEnabled = checked
                positive.alpha = if (checked) 1f else 0.45f
            }
            positive.setOnClickListener {
                if (cbAccept.isChecked) {
                    dialog.dismiss()
                    onAccepted(
                        ProductStoreConfig.CURRENT_COMMERCE_TERMS_VERSION,
                        System.currentTimeMillis()
                    )
                }
            }
            // Mantener estética consistente con botones Material si está disponible
            if (positive is MaterialButton) {
                positive.isAllCaps = false
            }
        }
        dialog.show()
    }
}
