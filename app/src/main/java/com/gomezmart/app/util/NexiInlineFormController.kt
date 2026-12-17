package com.gomezmart.app.util

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.card.MaterialCardView
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.databinding.LayoutDialogNexiHotelBottomSheetBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Controlador de mini-formularios y tarjetas de confirmación inline dentro del sheet de Nexi.
 * Permite ejecutar Check-Out, Cobros, Check-In rápido, Ventas rápidas y Reposición de stock
 * sin abandonar la pantalla actual.
 */
class NexiInlineFormController(
    private val context: Context,
    private val binding: FormViews,
    private val scope: LifecycleCoroutineScope,
    private val onSubmitAction: (NexiInlineAction) -> Unit,
    private val onQuickCheckInSubmit: (roomId: String, guestName: String, guestDoc: String, guestPhone: String, nights: Int, deposit: Double) -> Unit,
    private val onFormClosed: () -> Unit,
    private val onFormShown: (() -> Unit)? = null
) {

    /** Las vistas de la tarjeta de confirmación (en el panel de Nexi o en el chat con Nexi). */
    class FormViews(
        val cardNexiInlineForm: MaterialCardView,
        val tvInlineFormTitle: TextView,
        val tvInlineFormSummary: TextView,
        val layoutInlineFormBody: LinearLayout,
        val btnCloseInlineForm: View,
        val btnInlineFormSecondary: com.google.android.material.button.MaterialButton,
        val btnInlineFormConfirm: com.google.android.material.button.MaterialButton
    )

    constructor(
        context: Context,
        binding: LayoutDialogNexiHotelBottomSheetBinding,
        scope: LifecycleCoroutineScope,
        onSubmitAction: (NexiInlineAction) -> Unit,
        onQuickCheckInSubmit: (roomId: String, guestName: String, guestDoc: String, guestPhone: String, nights: Int, deposit: Double) -> Unit,
        onFormClosed: () -> Unit
    ) : this(
        context,
        FormViews(
            binding.cardNexiInlineForm, binding.tvInlineFormTitle, binding.tvInlineFormSummary, binding.layoutInlineFormBody,
            binding.btnCloseInlineForm, binding.btnInlineFormSecondary, binding.btnInlineFormConfirm
        ),
        scope, onSubmitAction, onQuickCheckInSubmit, onFormClosed,
        { binding.scrollNexiBottomSheet.post { binding.scrollNexiBottomSheet.smoothScrollTo(0, binding.cardNexiInlineForm.top) } }
    )

    private val density get() = context.resources.displayMetrics.density
    private fun dp(v: Int): Int = (v * density).toInt()

    fun hide() {
        currentAction = null
        binding.cardNexiInlineForm.visibility = View.GONE
        binding.layoutInlineFormBody.removeAllViews()
    }

    fun isVisible(): Boolean = binding.cardNexiInlineForm.visibility == View.VISIBLE

    /** Tarjeta abierta ahora (para retomarla si se cierra Nexi sin confirmar). */
    var currentAction: NexiInlineAction? = null
        private set

    fun show(action: NexiInlineAction) {
        currentAction = action
        binding.layoutInlineFormBody.removeAllViews()
        binding.cardNexiInlineForm.visibility = View.VISIBLE
        val cancel = View.OnClickListener {
            try { NexiMemory.noteAppEvent(context, "[Cancelado por el usuario] " + action.label) } catch (_: Exception) {}
            hide()
            onFormClosed()
        }
        binding.btnCloseInlineForm.setOnClickListener(cancel)
        binding.btnInlineFormSecondary.setOnClickListener(cancel)
        binding.btnInlineFormSecondary.text = tr(com.gomezmart.app.R.string.c_cancelar)
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#7C3AED"))

        when (action.type) {
            NexiInlineActionType.HOTEL_CHECK_OUT -> bindHotelCheckOutForm(action)
            NexiInlineActionType.HOTEL_REGISTER_PAYMENT -> bindPaymentCollectionForm(
                title = "💰 Registrar Pago · Hab. ${action.roomNumber ?: ""}",
                subtitle = tr(com.gomezmart.app.R.string.c_huesped_3, action.entityName ?: "Actual"),
                initialAmount = action.amount,
                methods = listOf("Efectivo", "Yape", "Plin", "Tarjeta"),
                confirmLabel = "Confirmar Pago",
                onConfirm = { amt, method ->
                    hide()
                    onSubmitAction(action.copy(amount = amt, paymentMethod = method, requiresInlineForm = false))
                }
            )
            NexiInlineActionType.HOTEL_QUICK_CHECK_IN -> bindQuickCheckInForm(action)
            NexiInlineActionType.PRODUCTS_PAY_DEBTOR -> bindPaymentCollectionForm(
                title = "💰 Cobrar a ${action.entityName ?: "Deudor"}",
                subtitle = "Saldo pendiente: ${CurrencyManager.format(action.amount, context)}",
                initialAmount = action.amount,
                methods = listOf("Efectivo", "Yape", "Plin", "Transferencia"),
                confirmLabel = "Registrar Abono",
                onConfirm = { amt, method ->
                    hide()
                    onSubmitAction(action.copy(amount = amt, paymentMethod = method, requiresInlineForm = false))
                }
            )
            NexiInlineActionType.LOANS_COLLECT_INSTALLMENT -> bindPaymentCollectionForm(
                title = "💵 Cobrar ${action.concept ?: "Cuota"} · ${action.entityName ?: ""}",
                subtitle = tr(com.gomezmart.app.R.string.c_pendiente_en_cuota, CurrencyManager.format(action.amount, context)),
                initialAmount = action.amount,
                methods = listOf("Efectivo", "Yape", "Plin", "Banco"),
                confirmLabel = "Registrar Cobro",
                onConfirm = { amt, method ->
                    hide()
                    onSubmitAction(action.copy(amount = amt, paymentMethod = method, requiresInlineForm = false))
                }
            )
            NexiInlineActionType.PRODUCTS_QUICK_SALE -> bindQuickSaleForm(action)
            NexiInlineActionType.PRODUCTS_RESTOCK_PRODUCT -> bindRestockForm(action)
            NexiInlineActionType.PRODUCTS_CREATE_PRODUCT -> bindCreateProductForm(action)
            NexiInlineActionType.PRODUCTS_CREDIT_SALE -> bindCreditSaleForm(action)
            NexiInlineActionType.PRODUCTS_MULTI_SALE -> bindMultiSaleForm(action)
            NexiInlineActionType.PRODUCTS_CLOSE_CASH -> bindCloseCashForm(action)
            NexiInlineActionType.HOTEL_CREATE_RESERVATION -> bindReservationForm(action)
            NexiInlineActionType.GENERAL_SET_GOAL -> bindSimpleConfirmationForm(
                title = "🎯 Meta del mes",
                summary = if (action.amount > 0) "Meta: ${CurrencyManager.format(action.amount, context)} este mes. Nexi te dirá cada día cuánto falta." else "Se quita la meta de este mes.",
                confirmLabel = if (action.amount > 0) "Guardar meta" else "Quitar meta",
                action = action
            )
            NexiInlineActionType.PRODUCTS_SET_CLOSE_REMINDER -> bindSimpleConfirmationForm(
                title = "⏰ Aviso para cerrar caja",
                summary = if (action.quantity in 0..23) "Todos los días a las ${NexiCloseReminder.label(action.quantity, action.extraDays)}, si la caja sigue abierta, Nexi te avisa con el resumen listo." else "Se apaga el aviso diario.",
                confirmLabel = if (action.quantity in 0..23) "Activar" else "Apagar",
                action = action
            )
            NexiInlineActionType.PRODUCTS_ADVANCE_ORDER -> bindSimpleConfirmationForm(
                title = "📦 Pedido de ${action.entityName ?: "Cliente"}",
                summary = "Pasará a: ${action.concept ?: "siguiente paso"}. Se le avisa al comprador.",
                confirmLabel = "Confirmar",
                action = action
            )
            NexiInlineActionType.GENERAL_WHATSAPP_MESSAGE -> bindMessageForm(
                action, "💬 Mensaje por WhatsApp" + (action.entityName?.let { " · $it" } ?: ""),
                "Revisa el mensaje; se abre WhatsApp para que lo envíes tú.", "Abrir WhatsApp", withPhone = true
            )
            NexiInlineActionType.GENERAL_REPLY_CUSTOMER -> bindMessageForm(
                action, "💬 Responder a ${action.entityName ?: "cliente"}",
                "Revisa la respuesta antes de enviarla al chat del negocio.", "Enviar respuesta", withPhone = false
            )
            NexiInlineActionType.GENERAL_TEAM_TASK -> bindMessageForm(
                action, "👥 Tarea para ${action.entityName ?: "el equipo"}",
                "Le llega el aviso y verás cuándo la termina en Equipo.", "Asignar tarea", withPhone = false
            )
            NexiInlineActionType.HOTEL_MOVE_RESERVATION -> bindMoveReservationForm(action)
            NexiInlineActionType.HOTEL_CANCEL_RESERVATION -> bindSimpleConfirmationForm(
                title = "🗑️ Cancelar reserva",
                summary = "${action.entityName ?: "Huésped"} · hab. ${action.roomNumber ?: "?"} · llega el ${action.receiptText ?: "?"}" +
                    if (action.amount > 0) "\nTenía adelanto de ${CurrencyManager.format(action.amount, context)}: devuélvelo si corresponde." else "",
                confirmLabel = "Cancelar reserva",
                action = action
            )
            NexiInlineActionType.PRODUCTS_UPDATE_PRODUCT -> bindUpdateProductForm(action)
            NexiInlineActionType.PRODUCTS_PAY_COMMITMENT -> bindSimpleConfirmationForm(
                title = tr(com.gomezmart.app.R.string.c_confirmar_pago_de_compromiso),
                summary = tr(com.gomezmart.app.R.string.c_se_marcara_como_pagado, action.entityName ?: "este compromiso", CurrencyManager.format(action.amount, context)),
                confirmLabel = "Confirmar Pago",
                action = action
            )
            NexiInlineActionType.PRODUCTS_REGISTER_EXPENSE,
            NexiInlineActionType.HOTEL_REGISTER_EXPENSE -> bindExpenseForm(action)
            NexiInlineActionType.LOANS_CREATE_LOAN -> bindCreateLoanForm(action)
            NexiInlineActionType.LOANS_REGISTER_CLIENT -> bindRegisterClientForm(action)
            NexiInlineActionType.LOANS_REGISTER_EXPENSE -> bindSimpleConfirmationForm(
                title = tr(com.gomezmart.app.R.string.c_confirmar_registro_de_gasto),
                summary = "Concepto: ${action.concept ?: "Gasto operativo"}\nMonto: ${CurrencyManager.format(action.amount, context)}",
                confirmLabel = "Registrar Gasto",
                action = action
            )
            NexiInlineActionType.LOANS_POSTPONE_INSTALLMENT -> bindSimpleConfirmationForm(
                title = tr(com.gomezmart.app.R.string.c_confirmar_prorroga_de_cuota),
                summary = tr(com.gomezmart.app.R.string.c_cliente_se_prorrogara_dia_s, action.entityName ?: "Cliente", action.extraDays.coerceAtLeast(1)),
                confirmLabel = "Confirmar Prórroga",
                action = action
            )
            else -> {
                hide()
                onSubmitAction(action.copy(requiresInlineForm = false))
            }
        }

        onFormShown?.invoke()
    }

    // =========================================================================
    // 1. CHECK-OUT HOTEL INLINE
    // =========================================================================

    private fun bindHotelCheckOutForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_confirmar_salida_hab, action.roomNumber ?: "")
        binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_calculando_cuenta_actualizada)
        binding.btnInlineFormConfirm.isEnabled = false

        scope.launch {
            val summary = NexiBusinessOperations.getHotelAccountSummary(
                context = context,
                bookingId = action.bookingId,
                roomNumber = action.roomNumber
            )
            if (summary == null) {
                binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_no_se_encontro_una_reserva_activa)
                binding.btnInlineFormConfirm.isEnabled = false
                return@launch
            }

            binding.btnInlineFormConfirm.isEnabled = true
            val totalFmt = CurrencyManager.format(summary.totalAccount, context)
            val paidFmt = CurrencyManager.format(summary.totalPaid, context)
            val balFmt = CurrencyManager.format(summary.balance, context)

            binding.tvInlineFormSummary.text =
                tr(com.gomezmart.app.R.string.c_huesped, summary.booking.guestName) +
                    "Total cuenta: $totalFmt · Pagado: $paidFmt\n" +
                    if (summary.balance > 0.01) "⚠️ Saldo pendiente: $balFmt" else "✅ Cuenta 100% saldada"

            var selectedMethod = action.paymentMethod.ifBlank { "Efectivo" }
            val body = binding.layoutInlineFormBody
            body.removeAllViews()

            if (summary.balance > 0.01) {
                val etAmount = createStyledEditText(
                    hint = "Monto a cobrar ahora (${CurrencyManager.getSymbol(context)})",
                    initial = CurrencyManager.formatNumber(summary.balance),
                    inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                )
                body.addView(createFieldLabel(tr(com.gomezmart.app.R.string.c_monto_a_cobrar_al_cerrar)))
                body.addView(etAmount)
                body.addView(createFieldLabel(tr(com.gomezmart.app.R.string.c_metodo_de_pago)))
                body.addView(
                    createChipRow(listOf("Efectivo", "Yape", "Plin", "Tarjeta"), selectedMethod) { chosen ->
                        selectedMethod = chosen
                    }
                )

                binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_cobrar_y_dar_salida)
                binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DC2626"))
                binding.btnInlineFormConfirm.setOnClickListener {
                    val amt = etAmount.text.toString().replace(",", ".").toDoubleOrNull() ?: summary.balance
                    hide()
                    onSubmitAction(
                        action.copy(
                            bookingId = summary.booking.id,
                            roomId = summary.room.id,
                            roomNumber = summary.room.number,
                            entityName = summary.booking.guestName,
                            phone = summary.booking.guestPhone,
                            amount = amt.coerceAtLeast(0.0),
                            paymentMethod = selectedMethod,
                            requiresInlineForm = false
                        )
                    )
                }

                binding.btnInlineFormSecondary.text = tr(com.gomezmart.app.R.string.c_solo_dar_salida)
                binding.btnInlineFormSecondary.setOnClickListener {
                    hide()
                    onSubmitAction(
                        action.copy(
                            bookingId = summary.booking.id,
                            roomId = summary.room.id,
                            roomNumber = summary.room.number,
                            entityName = summary.booking.guestName,
                            phone = summary.booking.guestPhone,
                            amount = 0.0,
                            requiresInlineForm = false
                        )
                    )
                }
            } else {
                binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_confirmar_salida)
                binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
                binding.btnInlineFormConfirm.setOnClickListener {
                    hide()
                    onSubmitAction(
                        action.copy(
                            bookingId = summary.booking.id,
                            roomId = summary.room.id,
                            roomNumber = summary.room.number,
                            entityName = summary.booking.guestName,
                            phone = summary.booking.guestPhone,
                            amount = 0.0,
                            requiresInlineForm = false
                        )
                    )
                }
            }
        }
    }

    // =========================================================================
    // 2. COBRO / PAGO GENÉRICO INLINE (Hotel / Deudor / Cuota Préstamo)
    // =========================================================================

    private fun bindPaymentCollectionForm(
        title: String,
        subtitle: String,
        initialAmount: Double,
        methods: List<String>,
        confirmLabel: String,
        onConfirm: (Double, String) -> Unit
    ) {
        binding.tvInlineFormTitle.text = title
        binding.tvInlineFormSummary.text = subtitle
        binding.btnInlineFormConfirm.text = confirmLabel
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))

        var selectedMethod = methods.first()
        val body = binding.layoutInlineFormBody

        val etAmount = createStyledEditText(
            hint = "Monto (${CurrencyManager.getSymbol(context)})",
            initial = if (initialAmount > 0.0) CurrencyManager.formatNumber(initialAmount) else "",
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        body.addView(createFieldLabel("Monto recibido:"))
        body.addView(etAmount)

        if (initialAmount > 1.0) {
            val half = initialAmount / 2.0
            val quickLabels = listOf(
                "Total (${CurrencyManager.format(initialAmount, context)})",
                "Mitad (${CurrencyManager.format(half, context)})"
            )
            body.addView(
                createChipRow(quickLabels, quickLabels.first()) { chosen ->
                    val target = if (chosen.startsWith("Mitad")) half else initialAmount
                    etAmount.setText(CurrencyManager.formatNumber(target))
                    etAmount.setSelection(etAmount.text.length)
                }
            )
        }

        body.addView(createFieldLabel("Método:"))
        body.addView(createChipRow(methods, selectedMethod) { selectedMethod = it })

        binding.btnInlineFormConfirm.setOnClickListener {
            val amount = etAmount.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
            if (amount <= 0.0) {
                etAmount.error = tr(com.gomezmart.app.R.string.c_ingresa_un_monto_valido)
                return@setOnClickListener
            }
            onConfirm(amount, selectedMethod)
        }
    }

    // =========================================================================
    // 3. CHECK-IN RÁPIDO INLINE (HOTEL)
    // =========================================================================

    private fun bindQuickCheckInForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_hospedar_rapido)
        binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_cargando_habitaciones_disponibles)
        binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_hospedar_ahora)
        binding.btnInlineFormConfirm.isEnabled = false

        scope.launch {
            val db = AppDatabase.getDatabase(context)
            val freeRooms = withContext(Dispatchers.IO) {
                db.hotelDao().getAllRoomsOnce()
                    .filter { HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
            }
            if (freeRooms.isEmpty()) {
                binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_no_hay_habitaciones_disponibles_en_este)
                return@launch
            }

            var selectedRoom = freeRooms.firstOrNull {
                it.id == action.roomId || it.number.equals(action.roomNumber, ignoreCase = true)
            } ?: freeRooms.first()
            var nights = action.extraDays.coerceAtLeast(1)

            val body = binding.layoutInlineFormBody
            body.removeAllViews()
            binding.btnInlineFormConfirm.isEnabled = true

            fun refreshSummary() {
                val total = selectedRoom.baseRate * nights
                binding.tvInlineFormSummary.text =
                    tr(com.gomezmart.app.R.string.c_hab_noche_total, selectedRoom.number, selectedRoom.type, CurrencyManager.format(selectedRoom.baseRate, context), nights, if (nights == 1) "noche" else "noches", CurrencyManager.format(total, context))
            }
            refreshSummary()

            body.addView(createFieldLabel(tr(com.gomezmart.app.R.string.c_habitacion_disponible)))
            val roomLabels = freeRooms.take(10).map { "Hab. ${it.number}" }
            body.addView(
                createChipRow(roomLabels, "Hab. ${selectedRoom.number}") { chosen ->
                    val num = chosen.removePrefix("Hab. ").trim()
                    freeRooms.firstOrNull { it.number == num }?.let {
                        selectedRoom = it
                        refreshSummary()
                    }
                }
            )

            val etDoc = createStyledEditText(
                hint = "DNI / Documento (autocompleta huésped recurrente)",
                initial = action.concept.orEmpty(),
                inputType = InputType.TYPE_CLASS_TEXT
            )
            val etName = createStyledEditText(
                hint = "Nombre del huésped *",
                initial = action.entityName.orEmpty(),
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
            )
            val etPhone = createStyledEditText(
                hint = "Celular / WhatsApp (opcional)",
                initial = action.phone.orEmpty(),
                inputType = InputType.TYPE_CLASS_PHONE
            )
            val etDeposit = createStyledEditText(
                hint = "Adelanto (${CurrencyManager.getSymbol(context)}, opcional)",
                initial = if (action.amount > 0.0) CurrencyManager.formatNumber(action.amount) else "",
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            )

            // Autocompletado inteligente por DNI de huésped recurrente
            etDoc.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val doc = s?.toString()?.trim().orEmpty()
                    if (doc.length >= 7 && etName.text.isNullOrBlank()) {
                        scope.launch {
                            val existing = withContext(Dispatchers.IO) {
                                db.hotelDao().getClientByDoc(doc)
                            }
                            if (existing != null && etName.text.isNullOrBlank()) {
                                etName.setText(existing.name)
                                if (etPhone.text.isNullOrBlank() && existing.phone.isNotBlank()) {
                                    etPhone.setText(existing.phone)
                                }
                            }
                        }
                    }
                }
            })

            body.addView(createFieldLabel("Huésped:"))
            body.addView(etDoc)
            body.addView(etName)
            body.addView(etPhone)
            body.addView(createFieldLabel(tr(com.gomezmart.app.R.string.c_noches_y_adelanto)))
            body.addView(
                createChipRow(listOf("1 noche", "2 noches", "3 noches", "5 noches"), "$nights ${if (nights == 1) "noche" else "noches"}") { chosen ->
                    nights = chosen.substringBefore(" ").toIntOrNull() ?: 1
                    refreshSummary()
                }
            )
            body.addView(etDeposit)

            binding.btnInlineFormConfirm.setOnClickListener {
                val gName = etName.text.toString().trim()
                if (gName.isEmpty()) {
                    etName.error = tr(com.gomezmart.app.R.string.c_escribe_el_nombre_del_huesped)
                    return@setOnClickListener
                }
                val deposit = etDeposit.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
                hide()
                onQuickCheckInSubmit(
                    selectedRoom.id,
                    gName,
                    etDoc.text.toString().trim(),
                    etPhone.text.toString().trim(),
                    nights,
                    deposit
                )
            }
        }
    }

    // =========================================================================
    // 4. VENTA RÁPIDA INLINE (PRODUCTOS)
    // =========================================================================

    private fun bindQuickSaleForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_venta_rapida)
        binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_cargando_productos_disponibles)
        binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_confirmar_venta_2)
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
        binding.btnInlineFormConfirm.isEnabled = false

        scope.launch {
            val db = AppDatabase.getDatabase(context)
            val products = withContext(Dispatchers.IO) {
                db.productDao().allProducts.filter { it.stock > 0 }
            }
            if (products.isEmpty()) {
                binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_no_tienes_productos_disponibles_para_ven)
                return@launch
            }

            var selectedProd = products.firstOrNull {
                it.id == action.entityId || (!action.entityName.isNullOrBlank() && it.nombre.contains(action.entityName, ignoreCase = true))
            } ?: products.first()
            var qty = action.quantity.coerceAtLeast(1)
            var method = action.paymentMethod.ifBlank { "EFECTIVO" }

            val body = binding.layoutInlineFormBody
            body.removeAllViews()
            binding.btnInlineFormConfirm.isEnabled = true

            fun refreshSummary() {
                val total = selectedProd.precioVenta * qty
                binding.tvInlineFormSummary.text =
                    tr(com.gomezmart.app.R.string.c_disp_total_u, selectedProd.nombre, selectedProd.stock, qty, CurrencyManager.format(total, context))
            }
            refreshSummary()

            body.addView(createFieldLabel("Producto:"))
            val topProds = (listOf(selectedProd) + products.filter { it.id != selectedProd.id }).take(8)
            val labels = topProds.map { it.nombre.take(18) }
            body.addView(
                createChipRow(labels, selectedProd.nombre.take(18)) { chosen ->
                    topProds.firstOrNull { it.nombre.take(18) == chosen }?.let {
                        selectedProd = it
                        refreshSummary()
                    }
                }
            )

            val etQty = createStyledEditText(
                hint = "Cantidad",
                initial = qty.toString(),
                inputType = InputType.TYPE_CLASS_NUMBER
            )
            etQty.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    qty = (s?.toString()?.toIntOrNull() ?: 1).coerceAtLeast(1)
                    refreshSummary()
                }
            })
            body.addView(createFieldLabel("Cantidad:"))
            body.addView(etQty)

            body.addView(createFieldLabel(tr(com.gomezmart.app.R.string.c_metodo_de_pago)))
            body.addView(createChipRow(listOf("EFECTIVO", "DIGITAL", "TARJETA"), method) { method = it })

            binding.btnInlineFormConfirm.setOnClickListener {
                val finalQty = etQty.text.toString().toIntOrNull() ?: 0
                if (finalQty <= 0) {
                    etQty.error = tr(com.gomezmart.app.R.string.c_cantidad_invalida)
                    return@setOnClickListener
                }
                hide()
                onSubmitAction(
                    action.copy(
                        entityId = selectedProd.id,
                        entityName = selectedProd.nombre,
                        quantity = finalQty,
                        paymentMethod = method,
                        requiresInlineForm = false
                    )
                )
            }
        }
    }

    // =========================================================================
    // 5. REPONER STOCK INLINE (PRODUCTOS)
    // =========================================================================

    private fun bindRestockForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_reponer, action.entityName ?: "")
        binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_indica_cuantas_unidades_ingresan_al_inve)
        binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_sumar_unidades)
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#7C3AED"))

        val body = binding.layoutInlineFormBody
        val etQty = createStyledEditText(
            hint = "Unidades a sumar",
            initial = action.quantity.coerceAtLeast(1).toString(),
            inputType = InputType.TYPE_CLASS_NUMBER
        )
        body.addView(
            createChipRow(listOf("+5", "+10", "+20", "+50"), "+${action.quantity.coerceAtLeast(1)}") { chosen ->
                val v = chosen.removePrefix("+").toIntOrNull() ?: 10
                etQty.setText(v.toString())
                etQty.setSelection(etQty.text.length)
            }
        )
        body.addView(etQty)

        binding.btnInlineFormConfirm.setOnClickListener {
            val addQty = etQty.text.toString().toIntOrNull() ?: 0
            if (addQty <= 0) {
                etQty.error = tr(com.gomezmart.app.R.string.c_ingresa_una_cantidad_valida)
                return@setOnClickListener
            }
            hide()
            onSubmitAction(action.copy(quantity = addQty, requiresInlineForm = false))
        }
    }

    // =========================================================================
    // 6. REGISTRAR PRODUCTO NUEVO (PRODUCTOS) — vista previa editable
    // =========================================================================

    private fun bindCreateProductForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_nuevo_producto)
        binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_revisa_o_completa_los_datos_despues)
        binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_registrar_producto)
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#7C3AED"))

        val body = binding.layoutInlineFormBody
        fun money(v: Double) = if (v > 0.0) CurrencyManager.formatNumber(v).replace(",", "") else ""
        val etName = createStyledEditText(tr(com.gomezmart.app.R.string.c_nombre_del_producto), action.entityName.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val etPrice = createStyledEditText(tr(com.gomezmart.app.R.string.c_precio_de_venta), money(action.amount), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etCost = createStyledEditText("Costo (opcional)", money(action.baseRate), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etStock = createStyledEditText("Stock inicial", action.quantity.coerceAtLeast(0).toString(), InputType.TYPE_CLASS_NUMBER)
        val etCategory = createStyledEditText("Categoría", action.concept.orEmpty().ifBlank { "General" }, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        body.addView(createFieldLabel("Nombre"))
        body.addView(etName)
        body.addView(createFieldLabel(tr(com.gomezmart.app.R.string.c_precio_de_venta)))
        body.addView(etPrice)
        body.addView(createFieldLabel("Costo"))
        body.addView(etCost)
        body.addView(createFieldLabel("Stock"))
        body.addView(etStock)
        body.addView(createFieldLabel("Categoría"))
        body.addView(etCategory)

        binding.btnInlineFormConfirm.setOnClickListener {
            val name = etName.text.toString().trim()
            val price = etPrice.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
            val cost = etCost.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
            val stock = etStock.text.toString().toIntOrNull() ?: 0
            when {
                name.length < 2 -> { etName.error = tr(com.gomezmart.app.R.string.c_escribe_el_nombre); return@setOnClickListener }
                price <= 0.0 -> { etPrice.error = tr(com.gomezmart.app.R.string.c_escribe_el_precio); return@setOnClickListener }
                cost > price -> { etCost.error = tr(com.gomezmart.app.R.string.c_el_costo_es_mayor_que_el); return@setOnClickListener }
            }
            hide()
            onSubmitAction(
                action.copy(
                    entityName = name,
                    amount = price,
                    baseRate = cost,
                    quantity = stock.coerceAtLeast(0),
                    concept = etCategory.text.toString().trim().ifBlank { "General" },
                    label = "🆕 Registrar $name",
                    requiresInlineForm = false
                )
            )
        }
    }

    // =========================================================================
    // 7. NUEVO PRÉSTAMO O AUMENTO DE DEUDA (PRÉSTAMOS) — vista previa editable
    // =========================================================================

    private fun bindCreateLoanForm(action: NexiInlineAction) {
        val isIncrease = !action.entityId.isNullOrBlank()
        binding.tvInlineFormTitle.text = if (isIncrease) "➕ Aumentar deuda · ${action.entityName.orEmpty()}" else tr(com.gomezmart.app.R.string.c_nuevo_prestamo)
        binding.btnInlineFormConfirm.text = if (isIncrease) "Aumentar deuda" else tr(com.gomezmart.app.R.string.c_registrar_prestamo_2)
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2563EB"))

        val body = binding.layoutInlineFormBody
        fun num(v: Double) = if (v > 0.0) (if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()) else ""
        val etClient = createStyledEditText(tr(com.gomezmart.app.R.string.c_nombre_del_cliente), action.entityName.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etAmount = createStyledEditText("Monto a prestar", num(action.amount), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etInterest = createStyledEditText("Interés %", num(action.baseRate), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etInstallments = createStyledEditText(tr(com.gomezmart.app.R.string.c_numero_de_cuotas), action.quantity.coerceAtLeast(1).toString(), InputType.TYPE_CLASS_NUMBER)
        var frequency = action.concept?.takeIf { it in NexiLoanOperations.FREQUENCIES } ?: "DAILY"
        val labels = NexiLoanOperations.FREQUENCIES.map { NexiLoanOperations.frequencyLabel(it) }

        fun refreshSummary() {
            val amount = etAmount.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
            val interest = etInterest.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
            val n = etInstallments.text.toString().toIntOrNull() ?: 1
            binding.tvInlineFormSummary.text = if (amount > 0.0) {
                NexiLoanOperations.previewLine(context, amount, interest, n, frequency).replace("**", "") +
                    if (isIncrease) "\nSe suma al préstamo activo del cliente." else ""
            } else {
                tr(com.gomezmart.app.R.string.c_completa_el_monto_para_ver_la)
            }
        }

        if (!isIncrease) {
            body.addView(createFieldLabel("Cliente"))
            body.addView(etClient)
        }
        body.addView(createFieldLabel("Monto"))
        body.addView(etAmount)
        body.addView(createFieldLabel("Interés %"))
        body.addView(etInterest)
        body.addView(createFieldLabel("Frecuencia"))
        body.addView(createChipRow(labels, NexiLoanOperations.frequencyLabel(frequency)) { chosen ->
            frequency = NexiLoanOperations.FREQUENCIES[labels.indexOf(chosen).coerceAtLeast(0)]
            etInstallments.isEnabled = frequency != "NONE"
            refreshSummary()
        })
        body.addView(createFieldLabel("Cuotas"))
        body.addView(etInstallments)
        val watcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = refreshSummary()
        }
        listOf(etAmount, etInterest, etInstallments).forEach { it.addTextChangedListener(watcher) }
        refreshSummary()

        binding.btnInlineFormConfirm.setOnClickListener {
            val client = etClient.text.toString().trim()
            val amount = etAmount.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
            val interest = etInterest.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
            val n = etInstallments.text.toString().toIntOrNull() ?: 0
            when {
                client.length < 2 -> { etClient.error = tr(com.gomezmart.app.R.string.c_escribe_el_nombre); return@setOnClickListener }
                amount <= 0.0 -> { etAmount.error = tr(com.gomezmart.app.R.string.c_escribe_el_monto); return@setOnClickListener }
                interest < 0.0 -> { etInterest.error = tr(com.gomezmart.app.R.string.c_interes_invalido); return@setOnClickListener }
                frequency != "NONE" && n < 1 -> { etInstallments.error = tr(com.gomezmart.app.R.string.c_minimo_1_cuota); return@setOnClickListener }
            }
            hide()
            onSubmitAction(
                action.copy(
                    entityName = client,
                    amount = amount,
                    baseRate = interest,
                    quantity = if (frequency == "NONE") 1 else n,
                    concept = frequency,
                    label = if (isIncrease) "➕ Aumentar deuda de $client" else tr(com.gomezmart.app.R.string.c_prestamo_a, client),
                    requiresInlineForm = false
                )
            )
        }
    }

    // =========================================================================
    // 8. VENTA AL FIADO (PRODUCTOS)
    // =========================================================================

    private fun bindCreditSaleForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_fiado, action.entityName.orEmpty())
        binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_registrar_fiado)
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F43F5E"))
        val body = binding.layoutInlineFormBody
        val etClient = createStyledEditText(tr(com.gomezmart.app.R.string.c_a_quien_le_fias), action.concept.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etQty = createStyledEditText("Cantidad", action.quantity.coerceAtLeast(1).toString(), InputType.TYPE_CLASS_NUMBER)
        fun refresh() {
            val q = etQty.text.toString().toIntOrNull() ?: 0
            binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_total_fiado_se_suma_a_la, CurrencyManager.format(action.amount * q, context))
        }
        body.addView(createFieldLabel("Cliente"))
        body.addView(etClient)
        body.addView(createFieldLabel("Cantidad"))
        body.addView(etQty)
        etQty.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = refresh()
        })
        refresh()
        binding.btnInlineFormConfirm.setOnClickListener {
            val client = etClient.text.toString().trim()
            val q = etQty.text.toString().toIntOrNull() ?: 0
            if (client.length < 2) { etClient.error = tr(com.gomezmart.app.R.string.c_escribe_el_nombre); return@setOnClickListener }
            if (q <= 0) { etQty.error = tr(com.gomezmart.app.R.string.c_cantidad_invalida); return@setOnClickListener }
            hide()
            onSubmitAction(action.copy(concept = client, quantity = q, label = "📝 Fiado a $client", requiresInlineForm = false))
        }
    }

    // =========================================================================
    // 9. EDITAR PRODUCTO (PRODUCTOS)
    // =========================================================================

    private fun bindUpdateProductForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_editar_producto_2)
        binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_revisa_los_cambios_y_guarda)
        binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_guardar_cambios)
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#7C3AED"))
        val body = binding.layoutInlineFormBody
        fun num(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else v.toString()
        val etName = createStyledEditText("Nombre", action.entityName.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val etPrice = createStyledEditText(tr(com.gomezmart.app.R.string.c_precio_de_venta), num(action.amount), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etCost = createStyledEditText("Costo", num(action.baseRate), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etStock = createStyledEditText("Stock", action.quantity.coerceAtLeast(0).toString(), InputType.TYPE_CLASS_NUMBER)
        val etCategory = createStyledEditText("Categoría", action.receiptText.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        listOf("Nombre" to etName, "Precio de venta" to etPrice, "Costo" to etCost, "Stock" to etStock, "Categoría" to etCategory).forEach {
            body.addView(createFieldLabel(it.first))
            body.addView(it.second)
        }
        binding.btnInlineFormConfirm.setOnClickListener {
            val name = etName.text.toString().trim()
            val price = etPrice.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
            val cost = etCost.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
            val stock = etStock.text.toString().toIntOrNull() ?: -1
            when {
                name.length < 2 -> { etName.error = tr(com.gomezmart.app.R.string.c_escribe_el_nombre); return@setOnClickListener }
                price <= 0.0 -> { etPrice.error = tr(com.gomezmart.app.R.string.c_escribe_el_precio); return@setOnClickListener }
                stock < 0 -> { etStock.error = tr(com.gomezmart.app.R.string.c_stock_invalido); return@setOnClickListener }
            }
            hide()
            onSubmitAction(
                action.copy(
                    entityName = name, amount = price, baseRate = cost, quantity = stock,
                    receiptText = etCategory.text.toString().trim(),
                    label = "✏️ Guardar $name", requiresInlineForm = false
                )
            )
        }
    }

    // =========================================================================
    // 10. REGISTRAR CLIENTE (PRÉSTAMOS)
    // =========================================================================

    private fun bindRegisterClientForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_nuevo_cliente_2)
        binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_el_telefono_sirve_para_mandarle_recordat)
        binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_registrar_cliente)
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#2563EB"))
        val body = binding.layoutInlineFormBody
        val etName = createStyledEditText("Nombre completo", action.entityName.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etPhone = createStyledEditText("Teléfono (opcional)", action.phone.orEmpty(), InputType.TYPE_CLASS_PHONE)
        val etDoc = createStyledEditText("Documento (opcional)", action.concept.orEmpty(), InputType.TYPE_CLASS_TEXT)
        listOf("Nombre" to etName, "Teléfono" to etPhone, "Documento" to etDoc).forEach {
            body.addView(createFieldLabel(it.first))
            body.addView(it.second)
        }
        binding.btnInlineFormConfirm.setOnClickListener {
            val name = etName.text.toString().trim()
            if (name.length < 2) { etName.error = tr(com.gomezmart.app.R.string.c_escribe_el_nombre); return@setOnClickListener }
            hide()
            onSubmitAction(
                action.copy(
                    entityName = name, phone = etPhone.text.toString().trim(), concept = etDoc.text.toString().trim(),
                    label = "👤 Registrar $name", requiresInlineForm = false
                )
            )
        }
    }

    // =========================================================================
    // 11. TICKET DE VARIOS PRODUCTOS (PRODUCTOS)
    // =========================================================================

    private fun bindMultiSaleForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_venta_de_varios_productos)
        binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_total, CurrencyManager.format(action.amount, context))
        binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_cobrar_2, CurrencyManager.format(action.amount, context))
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#059669"))
        val body = binding.layoutInlineFormBody
        body.addView(TextView(context).apply {
            text = action.concept.orEmpty()
            setTextColor(Color.parseColor("#334155"))
            textSize = 14f
            setPadding(0, 0, 0, 16)
        })
        var method = action.paymentMethod.ifBlank { "EFECTIVO" }.uppercase()
        body.addView(createFieldLabel(tr(com.gomezmart.app.R.string.c_como_pago)))
        body.addView(createChipRow(listOf("EFECTIVO", "DIGITAL", "TARJETA"), method) { method = it })
        binding.btnInlineFormConfirm.setOnClickListener {
            hide()
            onSubmitAction(action.copy(paymentMethod = method, label = "🧾 Ticket ${CurrencyManager.format(action.amount, context)}", requiresInlineForm = false))
        }
    }

    // =========================================================================
    // 12. CERRAR CAJA (PRODUCTOS)
    // =========================================================================

    private fun bindCloseCashForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_cerrar_caja)
        binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_cerrar_caja_2)
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0F172A"))
        val body = binding.layoutInlineFormBody
        fun num(v: Double) = if (v % 1.0 == 0.0) v.toLong().toString() else String.format(java.util.Locale.US, "%.2f", v)
        val etCounted = createStyledEditText("Efectivo contado", num(action.amount), InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        val etNote = createStyledEditText("Nota (opcional)", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        fun refresh() {
            val c = etCounted.text.toString().replace(",", ".").toDoubleOrNull()
            binding.tvInlineFormSummary.text = if (c == null) {
                "Esperado: ${CurrencyManager.format(action.baseRate, context)}"
            } else {
                val d = c - action.baseRate
                "Esperado ${CurrencyManager.format(action.baseRate, context)} · " + when {
                    kotlin.math.abs(d) < 0.01 -> "cuadra ✅"
                    d > 0 -> "sobran ${CurrencyManager.format(d, context)}"
                    else -> "faltan ${CurrencyManager.format(-d, context)}"
                }
            }
        }
        body.addView(createFieldLabel("Efectivo contado"))
        body.addView(etCounted)
        body.addView(createFieldLabel("Nota"))
        body.addView(etNote)
        etCounted.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = refresh()
        })
        refresh()
        binding.btnInlineFormConfirm.setOnClickListener {
            val c = etCounted.text.toString().replace(",", ".").toDoubleOrNull()
            if (c == null || c < 0) { etCounted.error = tr(com.gomezmart.app.R.string.c_escribe_lo_que_contaste); return@setOnClickListener }
            hide()
            onSubmitAction(action.copy(amount = c, concept = etNote.text.toString().trim(), label = "🔒 Cerrar caja", requiresInlineForm = false))
        }
    }

    // =========================================================================
    // 13. RESERVA A FUTURO (HOTEL)
    // =========================================================================

    private fun bindReservationForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = tr(com.gomezmart.app.R.string.c_reserva_hab, action.roomNumber.orEmpty())
        binding.btnInlineFormConfirm.text = tr(com.gomezmart.app.R.string.c_confirmar_reserva)
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0EA5E9"))
        val body = binding.layoutInlineFormBody
        val etName = createStyledEditText(tr(com.gomezmart.app.R.string.c_nombre_del_huesped), action.entityName.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
        val etPhone = createStyledEditText("Teléfono (opcional)", action.phone.orEmpty(), InputType.TYPE_CLASS_PHONE)
        val etDate = createStyledEditText("Llegada (dd/MM/yyyy)", action.receiptText.orEmpty(), InputType.TYPE_CLASS_DATETIME)
        val etNights = createStyledEditText("Noches", action.extraDays.coerceAtLeast(1).toString(), InputType.TYPE_CLASS_NUMBER)
        val etDeposit = createStyledEditText("Adelanto (opcional)", if (action.amount > 0) action.amount.toString() else "", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
        fun refresh() {
            val n = etNights.text.toString().toIntOrNull() ?: 0
            binding.tvInlineFormSummary.text = tr(com.gomezmart.app.R.string.c_total_estadia_noche_s, CurrencyManager.format(action.baseRate * n, context), n)
        }
        listOf("Huésped" to etName, "Teléfono" to etPhone, "Llegada" to etDate, "Noches" to etNights, "Adelanto" to etDeposit).forEach {
            body.addView(createFieldLabel(it.first))
            body.addView(it.second)
        }
        etNights.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = refresh()
        })
        refresh()
        binding.btnInlineFormConfirm.setOnClickListener {
            val name = etName.text.toString().trim()
            val n = etNights.text.toString().toIntOrNull() ?: 0
            val date = etDate.text.toString().trim()
            when {
                name.length < 2 -> { etName.error = tr(com.gomezmart.app.R.string.c_escribe_el_nombre); return@setOnClickListener }
                NexiHotelOperations.parseDate(date) == null -> { etDate.error = tr(com.gomezmart.app.R.string.c_fecha_invalida); return@setOnClickListener }
                n <= 0 -> { etNights.error = tr(com.gomezmart.app.R.string.c_noches_invalidas); return@setOnClickListener }
            }
            hide()
            onSubmitAction(
                action.copy(
                    entityName = name, phone = etPhone.text.toString().trim(), receiptText = date, extraDays = n,
                    amount = etDeposit.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0,
                    label = "📅 Reservar a $name", requiresInlineForm = false
                )
            )
        }
    }

    private fun bindMoveReservationForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = "📅 Mover reserva · ${action.entityName.orEmpty()}"
        binding.tvInlineFormSummary.text = "Cambia la fecha, las noches o la habitación. Nexi revisa que no se cruce con otra reserva."
        binding.btnInlineFormConfirm.text = "Guardar cambios"
        binding.btnInlineFormConfirm.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#0EA5E9"))
        val body = binding.layoutInlineFormBody
        val etDate = createStyledEditText("Llegada (dd/MM/yyyy)", action.receiptText.orEmpty(), InputType.TYPE_CLASS_DATETIME)
        val etNights = createStyledEditText("Noches", action.extraDays.coerceAtLeast(1).toString(), InputType.TYPE_CLASS_NUMBER)
        val etRoom = createStyledEditText("Habitación", action.roomNumber.orEmpty(), InputType.TYPE_CLASS_TEXT)
        listOf("Llegada" to etDate, "Noches" to etNights, "Habitación" to etRoom).forEach {
            body.addView(createFieldLabel(it.first))
            body.addView(it.second)
        }
        binding.btnInlineFormConfirm.setOnClickListener {
            val date = etDate.text.toString().trim()
            val n = etNights.text.toString().toIntOrNull() ?: 0
            when {
                NexiHotelOperations.parseDate(date) == null -> { etDate.error = tr(com.gomezmart.app.R.string.c_fecha_invalida); return@setOnClickListener }
                n <= 0 -> { etNights.error = tr(com.gomezmart.app.R.string.c_noches_invalidas); return@setOnClickListener }
            }
            hide()
            onSubmitAction(
                action.copy(
                    receiptText = date, extraDays = n, roomNumber = etRoom.text.toString().trim(),
                    requiresInlineForm = false
                )
            )
        }
    }

    /** Gasto de Tienda u Hotel: monto y concepto editables antes de guardar. */
    private fun bindExpenseForm(action: NexiInlineAction) {
        binding.tvInlineFormTitle.text = "💸 Registrar gasto"
        binding.btnInlineFormConfirm.text = "Registrar gasto"
        binding.tvInlineFormSummary.text = "Revisa el monto y el concepto."
        val body = binding.layoutInlineFormBody
        val etConcept = createStyledEditText("Concepto", action.concept.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
        val etAmount = createStyledEditText(
            "Monto",
            if (action.amount > 0) (if (action.amount % 1.0 == 0.0) action.amount.toLong().toString() else action.amount.toString()) else "",
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        listOf("Concepto" to etConcept, "Monto" to etAmount).forEach {
            body.addView(createFieldLabel(it.first))
            body.addView(it.second)
        }
        binding.btnInlineFormConfirm.setOnClickListener {
            val amount = etAmount.text.toString().replace(",", ".").toDoubleOrNull() ?: 0.0
            val concept = etConcept.text.toString().trim()
            when {
                amount <= 0.0 -> { etAmount.error = "Monto inválido"; return@setOnClickListener }
                concept.isEmpty() -> { etConcept.error = "Escribe el concepto"; return@setOnClickListener }
            }
            hide()
            onSubmitAction(action.copy(amount = amount, concept = concept, requiresInlineForm = false))
        }
    }

    /** Texto editable (mensaje, respuesta o tarea) y, si [withPhone], el número de WhatsApp. */
    private fun bindMessageForm(action: NexiInlineAction, title: String, summary: String, confirmLabel: String, withPhone: Boolean) {
        binding.tvInlineFormTitle.text = title
        binding.tvInlineFormSummary.text = summary
        binding.btnInlineFormConfirm.text = confirmLabel
        binding.btnInlineFormConfirm.isEnabled = true
        val body = binding.layoutInlineFormBody
        val etPhone = if (withPhone) createStyledEditText("Número (opcional)", action.phone.orEmpty(), InputType.TYPE_CLASS_PHONE) else null
        val etText = createStyledEditText("Mensaje", action.concept.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES).apply {
            minLines = 3; maxLines = 10; isSingleLine = false
        }
        if (etPhone != null) { body.addView(createFieldLabel("WhatsApp")); body.addView(etPhone) }
        body.addView(createFieldLabel(if (action.type == NexiInlineActionType.GENERAL_TEAM_TASK) "Tarea" else "Mensaje"))
        body.addView(etText)
        binding.btnInlineFormConfirm.setOnClickListener {
            val text = etText.text.toString().trim()
            if (text.isEmpty()) { etText.error = "Escribe el texto"; return@setOnClickListener }
            hide()
            onSubmitAction(action.copy(concept = text, phone = etPhone?.text?.toString()?.trim() ?: action.phone, requiresInlineForm = false))
        }
    }

    private fun bindSimpleConfirmationForm(
        title: String,
        summary: String,
        confirmLabel: String,
        action: NexiInlineAction
    ) {
        binding.tvInlineFormTitle.text = title
        binding.tvInlineFormSummary.text = summary
        binding.btnInlineFormConfirm.text = confirmLabel
        binding.btnInlineFormConfirm.isEnabled = true
        binding.btnInlineFormConfirm.setOnClickListener {
            hide()
            onSubmitAction(action.copy(requiresInlineForm = false))
        }
    }

    // =========================================================================
    // UI FACTORY HELPERS
    // =========================================================================

    private fun createFieldLabel(text: String): TextView {
        return TextView(context).apply {
            this.text = text
            setTextColor(Color.parseColor("#475569"))
            textSize = 11.5f
            setPadding(0, dp(6), 0, dp(3))
        }
    }

    private fun createStyledEditText(hint: String, initial: String, inputType: Int): EditText {
        return EditText(context).apply {
            this.hint = hint
            setText(initial)
            this.inputType = inputType
            setTextColor(Color.parseColor("#0F172A"))
            setHintTextColor(Color.parseColor("#94A3B8"))
            textSize = 13.5f
            setPadding(dp(12), dp(9), dp(12), dp(9))
            setBackgroundColor(Color.parseColor("#F8FAFC"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
    }

    private fun createChipRow(
        options: List<String>,
        initialSelected: String,
        onSelected: (String) -> Unit
    ): View {
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
                bottomMargin = dp(4)
            }
        }
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val cards = mutableListOf<Pair<MaterialCardView, TextView>>()
        var current = initialSelected

        fun renderSelection() {
            cards.forEachIndexed { idx, (card, tv) ->
                val isSel = options[idx] == current
                card.setCardBackgroundColor(Color.parseColor(if (isSel) "#EDE9FE" else "#F8FAFC"))
                card.strokeColor = Color.parseColor(if (isSel) "#7C3AED" else "#CBD5E1")
                tv.setTextColor(Color.parseColor(if (isSel) "#5B21B6" else "#334155"))
            }
        }

        options.forEach { label ->
            val card = MaterialCardView(context).apply {
                radius = dp(14).toFloat()
                cardElevation = 0f
                strokeWidth = dp(1)
                isClickable = true
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(32)
                ).apply {
                    marginEnd = dp(6)
                }
            }
            val tv = TextView(context).apply {
                text = label
                textSize = 12f
                gravity = Gravity.CENTER
                setPadding(dp(11), 0, dp(11), 0)
            }
            card.addView(tv)
            card.setOnClickListener {
                current = label
                renderSelection()
                onSelected(label)
            }
            cards.add(card to tv)
            row.addView(card)
        }

        renderSelection()
        scroll.addView(row)
        return scroll
    }
}
