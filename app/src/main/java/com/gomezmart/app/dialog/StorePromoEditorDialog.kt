package com.gomezmart.app.dialog

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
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
import com.gomezmart.app.data.StorePromoBanner
import com.gomezmart.app.util.ProductStoreComplianceValidator
import com.gomezmart.app.util.tr

/**
 * BottomSheet para crear o editar ofertas, combos y anuncios de envío gratis.
 */
object StorePromoEditorDialog {

    fun show(
        context: Context,
        existing: StorePromoBanner?,
        availableCategories: List<String>,
        onSave: (StorePromoBanner) -> Unit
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

        fun inputBox(hint: String, value: String, helper: String? = null): Pair<TextInputLayout, TextInputEditText> {
            val til = TextInputLayout(
                context,
                null,
                com.google.android.material.R.attr.textInputOutlinedStyle
            ).apply {
                this.hint = hint
                boxBackgroundMode = TextInputLayout.BOX_BACKGROUND_OUTLINE
                if (!helper.isNullOrBlank()) helperText = helper
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (8 * d).toInt() }
            }
            val et = TextInputEditText(til.context).apply { setText(value) }
            til.addView(et)
            return til to et
        }

        root.addView(TextView(context).apply {
            text = if (existing == null) tr(com.gomezmart.app.R.string.c_nueva_oferta_o_promocion) else "✏️ Editar oferta"
            textSize = 18.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        })

        val (tilBadge, etBadge) = inputBox(
            hint = "Etiqueta corta (ej. -20%, COMBO, ENVÍO GRATIS)",
            value = existing?.badgeText ?: "OFERTA"
        )
        root.addView(tilBadge)

        val (tilTitle, etTitle) = inputBox(
            hint = "Título de la oferta *",
            value = existing?.title.orEmpty(),
            helper = tr(com.gomezmart.app.R.string.c_ej_envio_gratis_en_pedidos_desde)
        )
        root.addView(tilTitle)

        val (tilSubtitle, etSubtitle) = inputBox(
            hint = "Detalle breve (opcional)",
            value = existing?.subtitle.orEmpty(),
            helper = tr(com.gomezmart.app.R.string.c_ej_valido_en_perfumeria_y_cuidado)
        )
        root.addView(tilSubtitle)

        val (tilExpires, etExpires) = inputBox(
            hint = "Vigencia (opcional)",
            value = existing?.expiresLabel.orEmpty(),
            helper = tr(com.gomezmart.app.R.string.c_ej_hasta_agotar_stock_solo_este)
        )
        root.addView(tilExpires)

        root.addView(TextView(context).apply {
            text = tr(com.gomezmart.app.R.string.c_color_de_la_tarjeta)
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        })
        var selectedAccent = existing?.accentStyle ?: StorePromoBanner.ACCENT_PURPLE
        val cgAccent = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        listOf(
            StorePromoBanner.ACCENT_PURPLE to "💜 Morado",
            StorePromoBanner.ACCENT_EMERALD to "💚 Esmeralda",
            StorePromoBanner.ACCENT_AMBER to "🧡 Ámbar",
            StorePromoBanner.ACCENT_ROSE to "❤️ Rosa"
        ).forEach { (code, label) ->
            cgAccent.addView(Chip(context).apply {
                text = label
                isCheckable = true
                isChecked = code == selectedAccent
                setOnClickListener { selectedAccent = code }
            })
        }
        root.addView(cgAccent)

        var selectedCategory = existing?.linkedCategory.orEmpty()
        if (availableCategories.isNotEmpty()) {
            root.addView(TextView(context).apply {
                text = tr(com.gomezmart.app.R.string.c_al_tocar_la_oferta_filtrar_categoria)
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#475569"))
                setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
            })
            val cgCats = ChipGroup(context).apply { isSingleSelection = true }
            cgCats.addView(Chip(context).apply {
                text = tr(com.gomezmart.app.R.string.c_todo_el_catalogo)
                isCheckable = true
                isChecked = selectedCategory.isBlank()
                setOnClickListener { selectedCategory = "" }
            })
            availableCategories.distinct().take(10).forEach { cat ->
                cgCats.addView(Chip(context).apply {
                    text = cat
                    isCheckable = true
                    isChecked = selectedCategory.equals(cat, ignoreCase = true)
                    setOnClickListener { selectedCategory = cat }
                })
            }
            root.addView(cgCats)
        }

        val btnSave = MaterialButton(context).apply {
            text = if (existing == null) "Publicar oferta ✨" else "Guardar cambios"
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
            val title = etTitle.text?.toString()?.trim().orEmpty()
            val subtitle = etSubtitle.text?.toString()?.trim().orEmpty()
            val badge = etBadge.text?.toString()?.trim().orEmpty().ifBlank { "OFERTA" }.take(18)
            val expires = etExpires.text?.toString()?.trim().orEmpty().take(36)

            if (title.length < 3) {
                Toast.makeText(context, tr(com.gomezmart.app.R.string.c_escribe_un_titulo_claro_para_la), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val flagged = ProductStoreComplianceValidator.findProhibitedPhrases(title, subtitle, badge)
            if (flagged.isNotEmpty()) {
                Toast.makeText(context, tr(com.gomezmart.app.R.string.c_texto_bloqueado_por_politicas, flagged.first()), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            val banner = (existing ?: StorePromoBanner()).copy(
                title = title,
                subtitle = subtitle,
                badgeText = badge,
                accentStyle = selectedAccent,
                linkedCategory = selectedCategory,
                expiresLabel = expires,
                isActive = true
            )
            onSave(banner)
            dialog.dismiss()
        }

        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }
}
