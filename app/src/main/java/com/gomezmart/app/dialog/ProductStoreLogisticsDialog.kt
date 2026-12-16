package com.gomezmart.app.dialog

import android.content.Context
import android.graphics.Color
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
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.switchmaterial.SwitchMaterial
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.gomezmart.app.R
import com.gomezmart.app.data.ProductStoreConfig
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductStoreComplianceValidator
import com.gomezmart.app.util.ProductStoreScheduleHelper
import com.gomezmart.app.util.tr

/**
 * BottomSheet completo para configurar rubro, formalidad, horarios,
 * delivery/envío gratis, retiro en tienda y privacidad de dirección.
 */
object ProductStoreLogisticsDialog {

    fun show(
        context: Context,
        current: ProductStoreConfig,
        onSave: (ProductStoreConfig) -> Unit
    ) {
        val dialog = BottomSheetDialog(context)
        val d = context.resources.displayMetrics.density
        val pad = (18 * d).toInt()
        val sym = CurrencyManager.getSymbol(context)

        val scroll = ScrollView(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, (28 * d).toInt())
            setBackgroundColor(Color.WHITE)
        }
        scroll.addView(root)

        fun sectionHeader(text: String) {
            root.addView(TextView(context).apply {
                this.text = text
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.parseColor("#6D28D9"))
                setPadding(0, (16 * d).toInt(), 0, (6 * d).toInt())
            })
        }

        fun inputBox(
            hint: String,
            value: String,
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
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (6 * d).toInt() }
            }
            val et = TextInputEditText(til.context).apply {
                setText(value)
                this.inputType = inputType
            }
            til.addView(et)
            return til to et
        }

        root.addView(TextView(context).apply {
            text = tr(R.string.c_envios_horarios_y_tienda)
            textSize = 19f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
        })
        root.addView(TextView(context).apply {
            text = tr(R.string.c_define_como_entregas_tus_productos_tu)
            textSize = 12.5f
            setTextColor(Color.parseColor("#475569"))
            setPadding(0, (4 * d).toInt(), 0, (6 * d).toInt())
        })

        // 1. CATEGORÍA Y FORMALIDAD
        sectionHeader("1. RUBRO Y FORMALIDAD DEL COMERCIO")
        var selectedCategoryCode = current.businessCategory.ifBlank { ProductStoreConfig.CATEGORY_VARIETIES }
        val cgCategory = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        ProductStoreConfig.CATEGORY_OPTIONS.forEach { (code, label) ->
            val chip = Chip(context).apply {
                text = label
                isCheckable = true
                isChecked = code == selectedCategoryCode
                setOnClickListener { selectedCategoryCode = code }
            }
            cgCategory.addView(chip)
        }
        root.addView(cgCategory)

        val rgEntity = RadioGroup(context).apply {
            orientation = RadioGroup.VERTICAL
            setPadding(0, (6 * d).toInt(), 0, 0)
        }
        val rbIndependent = RadioButton(context).apply {
            id = View.generateViewId()
            text = tr(R.string.c_emprendimiento_tienda_independiente)
        }
        val rbFormal = RadioButton(context).apply {
            id = View.generateViewId()
            text = tr(R.string.c_negocio_formal_con_ruc_rfc)
        }
        val rbWholesaler = RadioButton(context).apply {
            id = View.generateViewId()
            text = tr(R.string.c_distribuidor_mayorista)
        }
        rgEntity.addView(rbIndependent)
        rgEntity.addView(rbFormal)
        rgEntity.addView(rbWholesaler)
        when (current.entityType) {
            ProductStoreConfig.ENTITY_FORMAL_BUSINESS -> rbFormal.isChecked = true
            ProductStoreConfig.ENTITY_WHOLESALER -> rbWholesaler.isChecked = true
            else -> rbIndependent.isChecked = true
        }
        root.addView(rgEntity)

        val (tilTaxId, etTaxId) = inputBox(
            hint = "RUC / RFC / NIF (opcional)",
            value = current.taxId,
            helper = "Solo si deseas mostrarlo como respaldo comercial"
        )
        tilTaxId.visibility = if (rbFormal.isChecked || rbWholesaler.isChecked) View.VISIBLE else View.GONE
        rgEntity.setOnCheckedChangeListener { _, checkedId ->
            tilTaxId.visibility = if (checkedId == rbFormal.id || checkedId == rbWholesaler.id) View.VISIBLE else View.GONE
        }
        root.addView(tilTaxId)

        root.addView(TextView(context).apply {
            text = tr(R.string.c_comprobantes_que_emites)
            textSize = 12f
            setTextColor(Color.parseColor("#334155"))
            setPadding(0, (10 * d).toInt(), 0, (4 * d).toInt())
        })
        val receiptsRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val cbNota = CheckBox(context).apply {
            text = tr(R.string.c_nota_venta)
            isChecked = current.receiptTypes.contains(ProductStoreConfig.RECEIPT_NOTA_VENTA)
        }
        val cbBoleta = CheckBox(context).apply {
            text = tr(R.string.c_boleta)
            isChecked = current.receiptTypes.contains(ProductStoreConfig.RECEIPT_BOLETA)
        }
        val cbFactura = CheckBox(context).apply {
            text = tr(R.string.c_factura)
            isChecked = current.receiptTypes.contains(ProductStoreConfig.RECEIPT_FACTURA)
        }
        receiptsRow.addView(cbNota)
        receiptsRow.addView(cbBoleta)
        receiptsRow.addView(cbFactura)
        root.addView(receiptsRow)

        // 2. ESTADO Y HORARIOS
        sectionHeader(tr(R.string.c_2_estado_en_vivo_y_horario))
        var selectedMode = current.availabilityMode
        val cgMode = ChipGroup(context).apply {
            isSingleSelection = true
            isSelectionRequired = true
        }
        val modeOptions = listOf(
            ProductStoreConfig.AVAILABILITY_AUTO_SCHEDULE to "🕒 Según horario",
            ProductStoreConfig.AVAILABILITY_OPEN_NOW to "🟢 Abierto ahora",
            ProductStoreConfig.AVAILABILITY_ORDERS_ONLY to "🟣 Solo pedidos online",
            ProductStoreConfig.AVAILABILITY_PAUSED to "⛔ Pausado"
        )
        modeOptions.forEach { (code, label) ->
            cgMode.addView(Chip(context).apply {
                text = label
                isCheckable = true
                isChecked = code == selectedMode
                setOnClickListener { selectedMode = code }
            })
        }
        root.addView(cgMode)

        var selectedSchedule = current.weeklySchedule.ifEmpty { ProductStoreConfig.defaultWeeklySchedule() }
        val tvSchedulePreview = TextView(context).apply {
            text = "📅 ${ProductStoreScheduleHelper.formatWeeklyScheduleSummary(selectedSchedule)}"
            textSize = 12f
            setTextColor(Color.parseColor("#334155"))
            setPadding(0, (6 * d).toInt(), 0, (4 * d).toInt())
        }
        root.addView(tvSchedulePreview)

        val cgSchedulePreset = ChipGroup(context).apply {
            isSingleSelection = true
        }
        val schedulePresets = listOf(
            "Lun–Sáb 8–20h" to ProductStoreConfig.defaultWeeklySchedule(),
            tr(R.string.c_todos_los_dias_8_21h) to ProductStoreConfig.everyDaySchedule(),
            tr(R.string.c_oficina_lun_sab) to ProductStoreConfig.weekdayOfficeSchedule()
        )
        schedulePresets.forEach { (label, map) ->
            cgSchedulePreset.addView(Chip(context).apply {
                text = label
                isCheckable = true
                isChecked = selectedSchedule == map
                setOnClickListener {
                    selectedSchedule = map
                    tvSchedulePreview.text = "📅 ${ProductStoreScheduleHelper.formatWeeklyScheduleSummary(selectedSchedule)}"
                }
            })
        }
        root.addView(cgSchedulePreset)

        val (tilPrepTime, etPrepTime) = inputBox(
            hint = "Tiempo estimado de despacho / entrega",
            value = current.preparationTimeLabel,
            helper = tr(R.string.c_ej_entrega_en_30_60_min)
        )
        root.addView(tilPrepTime)

        // 3. DELIVERY, RETIRO EN LOCAL Y ENVÍOS NACIONALES
        sectionHeader(tr(R.string.c_3_envios_delivery_y_retiro_en))
        val swDelivery = SwitchMaterial(context).apply {
            text = tr(R.string.c_ofrezco_delivery)
            isChecked = current.offersDelivery
        }
        root.addView(swDelivery)

        val deliveryBox = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (current.offersDelivery) View.VISIBLE else View.GONE
        }
        val feesRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val (tilFee, etFee) = inputBox(
            hint = "Costo envío ($sym)",
            value = if (current.deliveryFee > 0) CurrencyManager.formatNumber(current.deliveryFee) else "",
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        tilFee.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = (6 * d).toInt()
            topMargin = (6 * d).toInt()
        }
        val (tilFreeMin, etFreeMin) = inputBox(
            hint = "Envío gratis desde ($sym)",
            value = if (current.freeDeliveryMinAmount > 0) CurrencyManager.formatNumber(current.freeDeliveryMinAmount) else "",
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        tilFreeMin.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = (6 * d).toInt()
            topMargin = (6 * d).toInt()
        }
        feesRow.addView(tilFee)
        feesRow.addView(tilFreeMin)
        deliveryBox.addView(feesRow)

        val (tilZone, etZone) = inputBox(
            hint = "Zona de cobertura de envíos",
            value = current.deliveryZoneLabel,
            helper = tr(R.string.c_ej_toda_la_ciudad_distrito_centro)
        )
        deliveryBox.addView(tilZone)
        root.addView(deliveryBox)

        swDelivery.setOnCheckedChangeListener { _, checked ->
            deliveryBox.visibility = if (checked) View.VISIBLE else View.GONE
        }

        val swPickup = SwitchMaterial(context).apply {
            text = tr(R.string.c_retiro_en_local)
            isChecked = current.offersStorePickup
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        root.addView(swPickup)

        val (tilPickupNote, etPickupNote) = inputBox(
            hint = "Indicaciones de retiro (opcional)",
            value = current.pickupNote
        )
        tilPickupNote.visibility = if (current.offersStorePickup) View.VISIBLE else View.GONE
        swPickup.setOnCheckedChangeListener { _, checked ->
            tilPickupNote.visibility = if (checked) View.VISIBLE else View.GONE
        }
        root.addView(tilPickupNote)

        val swNationalShipping = SwitchMaterial(context).apply {
            text = tr(R.string.c_envios_a_nivel_nacional)
            isChecked = current.offersNationalShipping
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        root.addView(swNationalShipping)

        val (tilNationalNote, etNationalNote) = inputBox(
            hint = "Agencia / courier nacional (opcional)",
            value = current.nationalShippingNote,
            helper = tr(R.string.c_ej_shalom_olva_courier_marvisur_o)
        )
        tilNationalNote.visibility = if (current.offersNationalShipping) View.VISIBLE else View.GONE
        root.addView(tilNationalNote)

        val swGlobalShipping = SwitchMaterial(context).apply {
            text = tr(R.string.c_tambien_envio_a_otros_paises)
            isChecked = current.offersNationalShipping && current.offersGlobalShipping
            visibility = if (current.offersNationalShipping) View.VISIBLE else View.GONE
            setPadding((16 * d).toInt(), (4 * d).toInt(), 0, 0)
        }
        root.addView(swGlobalShipping)
        val tvGlobalHelp = TextView(context).apply {
            text = tr(R.string.c_activado_compradores_de_cualquier_pais_p)
            textSize = 12f
            setTextColor(context.getColor(R.color.slate_500))
            setPadding((16 * d).toInt(), 0, 0, (4 * d).toInt())
            visibility = swGlobalShipping.visibility
        }
        root.addView(tvGlobalHelp)

        swNationalShipping.setOnCheckedChangeListener { _, checked ->
            tilNationalNote.visibility = if (checked) View.VISIBLE else View.GONE
            swGlobalShipping.visibility = if (checked) View.VISIBLE else View.GONE
            tvGlobalHelp.visibility = swGlobalShipping.visibility
            if (!checked) swGlobalShipping.isChecked = false
        }

        val swOnlineOnly = SwitchMaterial(context).apply {
            text = tr(R.string.c_tienda_100_online_ocultar_direccion_exac)
            isChecked = current.isOnlineOnly
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        root.addView(swOnlineOnly)

        val swShowOutOfStock = SwitchMaterial(context).apply {
            text = tr(R.string.c_mostrar_productos_agotados_en_mi_vitrina)
            isChecked = current.showOutOfStock
        }
        root.addView(swShowOutOfStock)

        val btnSave = MaterialButton(context).apply {
            text = tr(R.string.c_guardar_configuracion)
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
            val offersDel = swDelivery.isChecked
            val offersPick = swPickup.isChecked
            val offersNat = swNationalShipping.isChecked
            if (!offersDel && !offersPick && !offersNat) {
                Toast.makeText(context, tr(R.string.c_activa_al_menos_delivery_retiro_en), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            val fee = etFee.text?.toString()?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
            val freeMin = etFreeMin.text?.toString()?.trim()?.toDoubleOrNull()?.coerceAtLeast(0.0) ?: 0.0
            val zone = etZone.text?.toString()?.trim().orEmpty()
            val prep = etPrepTime.text?.toString()?.trim().orEmpty().ifBlank { tr(R.string.c_entrega_en_el_mismo_dia) }
            val pickupNote = etPickupNote.text?.toString()?.trim().orEmpty().ifBlank { tr(R.string.c_retiro_sin_costo) }
            val nationalNote = etNationalNote.text?.toString()?.trim().orEmpty()

            val flagged = ProductStoreComplianceValidator.findProhibitedPhrases(zone, prep, pickupNote, nationalNote)
            if (flagged.isNotEmpty()) {
                Toast.makeText(context, tr(R.string.c_texto_no_permitido_por_politicas, flagged.first()), Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            val receipts = mutableListOf<String>().apply {
                if (cbNota.isChecked) add(ProductStoreConfig.RECEIPT_NOTA_VENTA)
                if (cbBoleta.isChecked) add(ProductStoreConfig.RECEIPT_BOLETA)
                if (cbFactura.isChecked) add(ProductStoreConfig.RECEIPT_FACTURA)
            }.ifEmpty { listOf(ProductStoreConfig.RECEIPT_NOTA_VENTA) }

            val entityType = when (rgEntity.checkedRadioButtonId) {
                rbFormal.id -> ProductStoreConfig.ENTITY_FORMAL_BUSINESS
                rbWholesaler.id -> ProductStoreConfig.ENTITY_WHOLESALER
                else -> ProductStoreConfig.ENTITY_INDEPENDENT
            }

            val updated = current.copy(
                businessCategory = selectedCategoryCode,
                businessCategoryLabel = ProductStoreConfig.categoryLabelFor(selectedCategoryCode),
                entityType = entityType,
                taxId = if (entityType == ProductStoreConfig.ENTITY_INDEPENDENT) "" else etTaxId.text?.toString()?.trim().orEmpty(),
                receiptTypes = receipts,
                availabilityMode = selectedMode,
                preparationTimeLabel = prep,
                weeklySchedule = selectedSchedule,
                offersDelivery = offersDel,
                deliveryFee = if (offersDel) fee else 0.0,
                freeDeliveryMinAmount = if (offersDel) freeMin else 0.0,
                deliveryZoneLabel = zone,
                offersStorePickup = offersPick,
                pickupNote = pickupNote,
                offersNationalShipping = offersNat,
                nationalShippingNote = if (offersNat) nationalNote else "",
                offersGlobalShipping = offersNat && swGlobalShipping.isChecked,
                isOnlineOnly = swOnlineOnly.isChecked,
                showOutOfStock = swShowOutOfStock.isChecked,
                isConfigured = true
            )
            onSave(updated)
            dialog.dismiss()
        }

        dialog.setContentView(scroll)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }
}
