package com.gomezmart.app.pos

import android.content.DialogInterface
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import com.gomezmart.app.R
import com.gomezmart.app.data.SaleEntity
import com.gomezmart.app.databinding.SheetPosCheckoutBinding
import com.gomezmart.app.util.CurrencyManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import java.util.Locale
import kotlin.math.max
import com.gomezmart.app.util.tr

interface PosCheckoutSheetHost {
    fun getCheckoutTotal(): Double
    fun getCheckoutUnits(): Int
    fun isCashSessionOpen(): Boolean
    fun onConfirmPosSale(
        paymentMethod: String,
        onSuccess: (List<SaleEntity>) -> Unit,
        onError: (String) -> Unit
    )
    fun onSharePosReceiptPdf(items: List<SaleEntity>, customerPhone: String)
    fun onPrintPosBluetoothTicket(items: List<SaleEntity>)
    fun onEmitFormalReceipt(
        items: List<SaleEntity>,
        onUpdated: (updatedItems: List<SaleEntity>, customerPhone: String) -> Unit
    )
    fun onCheckoutFinishedStartNewSale()
}

class PosCheckoutSheet : BottomSheetDialogFragment() {

    private var _binding: SheetPosCheckoutBinding? = null
    private val binding get() = _binding!!

    private var selectedMethod: String = METHOD_CASH
    private var totalAmount: Double = 0.0
    private var quickBillAmounts: List<Double> = emptyList()
    private var isProcessing: Boolean = false
    private var saleCompleted: Boolean = false
    private var completedItems: List<SaleEntity> = emptyList()
    private var completedCustomerPhone: String = ""
    private var completedChange: Double = 0.0

    private val host: PosCheckoutSheetHost?
        get() = activity as? PosCheckoutSheetHost

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SheetPosCheckoutBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Expandir automáticamente el bottom sheet para evitar cortes
        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }

        // Edge-to-edge: sumar navigationBars / IME al padding inferior base del sheet
        val baseBottomPadding = binding.rootCheckoutSheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootCheckoutSheet) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPadding + max(navBottom, imeBottom))
            insets
        }
        ViewCompat.requestApplyInsets(binding.rootCheckoutSheet)

        val currentHost = host
        if (currentHost == null || currentHost.getCheckoutUnits() <= 0) {
            dismissAllowingStateLoss()
            return
        }

        totalAmount = currentHost.getCheckoutTotal()
        val units = currentHost.getCheckoutUnits()
        val formattedTotal = CurrencyManager.format(totalAmount, requireContext())

        binding.tvCheckoutTotal.text = formattedTotal
        binding.tvCheckoutItemsCount.text = if (units == 1) "1 unidad" else "$units unidades"
        binding.bannerCashClosed.visibility = if (currentHost.isCashSessionOpen()) View.GONE else View.VISIBLE
        binding.btnConfirmSale.text = tr(R.string.c_confirmar_venta, formattedTotal)

        setupMethodButtons()
        setupCashChangeSection()
        setupConfirmAndSuccessActions()

        selectMethod(METHOD_CASH)
    }

    private fun setupMethodButtons() {
        binding.cardMethodCash.setOnClickListener { selectMethod(METHOD_CASH) }
        binding.cardMethodDigital.setOnClickListener { selectMethod(METHOD_DIGITAL) }
        binding.cardMethodCard.setOnClickListener { selectMethod(METHOD_CARD) }
    }

    private fun selectMethod(method: String) {
        selectedMethod = method
        val ctx = requireContext()

        fun styleCard(
            card: com.google.android.material.card.MaterialCardView,
            label: android.widget.TextView,
            selected: Boolean,
            bgColorRes: Int,
            strokeColorRes: Int,
            textColorRes: Int
        ) {
            if (selected) {
                card.setCardBackgroundColor(ContextCompat.getColor(ctx, bgColorRes))
                card.strokeColor = ContextCompat.getColor(ctx, strokeColorRes)
                card.strokeWidth = dpToPx(2f)
                label.setTextColor(ContextCompat.getColor(ctx, textColorRes))
            } else {
                card.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.white))
                card.strokeColor = ContextCompat.getColor(ctx, R.color.slate_200)
                card.strokeWidth = dpToPx(1.2f)
                label.setTextColor(ContextCompat.getColor(ctx, R.color.slate_600))
            }
        }

        styleCard(
            binding.cardMethodCash, binding.tvMethodCash,
            method == METHOD_CASH,
            R.color.emerald_50, R.color.emerald_600, R.color.emerald_800
        )
        styleCard(
            binding.cardMethodDigital, binding.tvMethodDigital,
            method == METHOD_DIGITAL,
            R.color.purple_50, R.color.purple_600, R.color.purple_800
        )
        styleCard(
            binding.cardMethodCard, binding.tvMethodCard,
            method == METHOD_CARD,
            R.color.sky_50, R.color.sky_600, R.color.sky_700
        )

        binding.layoutCashSection.visibility = if (method == METHOD_CASH) View.VISIBLE else View.GONE
        updateChangeDisplay()
    }

    private fun setupCashChangeSection() {
        val ctx = requireContext()
        val sym = CurrencyManager.getCurrency(ctx).symbol
        binding.tilAmountReceived.prefixText = "$sym "

        val suggestions = PosChangeCalculator.suggestQuickAmounts(totalAmount)
        quickBillAmounts = suggestions
        binding.chipGroupQuickBills.removeAllViews()

        suggestions.forEachIndexed { idx, amount ->
            val chip = Chip(ctx).apply {
                text = if (idx == 0) {
                    "Exacto"
                } else {
                    if (amount % 1.0 == 0.0) "$sym ${amount.toInt()}" else CurrencyManager.format(amount, ctx)
                }
                tag = idx
                isCheckable = false
                setEnsureMinTouchTargetSize(false)
                setChipBackgroundColorResource(R.color.white)
                setChipStrokeColorResource(R.color.slate_300)
                chipStrokeWidth = dpToPx(1f).toFloat()
                setTextColor(ContextCompat.getColor(ctx, R.color.slate_800))
                setOnClickListener {
                    if (idx == 0) {
                        binding.etAmountReceived.setText("")
                    } else {
                        val formattedInput = if (amount % 1.0 == 0.0) {
                            amount.toInt().toString()
                        } else {
                            String.format(Locale.US, "%.2f", amount)
                        }
                        binding.etAmountReceived.setText(formattedInput)
                        binding.etAmountReceived.setSelection(formattedInput.length)
                    }
                }
            }
            binding.chipGroupQuickBills.addView(chip)
        }

        binding.etAmountReceived.addTextChangedListener {
            updateChangeDisplay()
        }
        updateChangeDisplay()
    }

    private fun updateQuickBillSelection(rawText: String, parsedAmount: Double?) {
        val ctx = requireContext()
        val selectedIndex = if (rawText.isEmpty()) {
            0
        } else if (parsedAmount != null) {
            val rounded = PosChangeCalculator.round2(parsedAmount)
            quickBillAmounts.indexOfFirst { idxAmount ->
                PosChangeCalculator.round2(idxAmount) == rounded
            }
        } else {
            -1
        }

        for (i in 0 until binding.chipGroupQuickBills.childCount) {
            val chip = binding.chipGroupQuickBills.getChildAt(i) as? Chip ?: continue
            val isSelected = i == selectedIndex
            if (isSelected) {
                chip.setChipBackgroundColorResource(R.color.emerald_600)
                chip.setChipStrokeColorResource(R.color.emerald_700)
                chip.chipStrokeWidth = dpToPx(1.5f).toFloat()
                chip.setTextColor(ContextCompat.getColor(ctx, R.color.white))
            } else {
                chip.setChipBackgroundColorResource(R.color.white)
                chip.setChipStrokeColorResource(R.color.slate_300)
                chip.chipStrokeWidth = dpToPx(1f).toFloat()
                chip.setTextColor(ContextCompat.getColor(ctx, R.color.slate_800))
            }
        }
    }

    private fun updateChangeDisplay() {
        if (_binding == null) return
        val ctx = requireContext()

        if (selectedMethod != METHOD_CASH) {
            binding.btnConfirmSale.isEnabled = !isProcessing
            binding.btnConfirmSale.alpha = if (!isProcessing) 1f else 0.5f
            return
        }

        val rawText = binding.etAmountReceived.text?.toString()?.trim().orEmpty()
        val parsed = rawText.replace(",", ".").toDoubleOrNull()
        updateQuickBillSelection(rawText, parsed)
        val received = if (rawText.isEmpty()) null else (parsed ?: 0.0)
        val result = PosChangeCalculator.calculate(totalAmount, received)
        completedChange = result.change

        when {
            !result.isSufficient -> {
                binding.cardChangeDisplay.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.red_50))
                binding.cardChangeDisplay.strokeColor = ContextCompat.getColor(ctx, R.color.red_200)
                binding.tvChangeLabel.setTextColor(ContextCompat.getColor(ctx, R.color.red_700))
                binding.tvChangeValue.setTextColor(ContextCompat.getColor(ctx, R.color.red_700))
                binding.tvChangeLabel.text = tr(R.string.c_falta_por_cubrir)
                binding.tvChangeValue.text = CurrencyManager.format(result.missing, ctx)
                binding.btnConfirmSale.isEnabled = false
                binding.btnConfirmSale.alpha = 0.45f
            }
            result.isExact -> {
                binding.cardChangeDisplay.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.emerald_50))
                binding.cardChangeDisplay.strokeColor = ContextCompat.getColor(ctx, R.color.emerald_200)
                binding.tvChangeLabel.setTextColor(ContextCompat.getColor(ctx, R.color.emerald_800))
                binding.tvChangeValue.setTextColor(ContextCompat.getColor(ctx, R.color.emerald_800))
                binding.tvChangeLabel.text = tr(R.string.c_pago_exacto)
                binding.tvChangeValue.text = CurrencyManager.format(0.0, ctx)
                binding.btnConfirmSale.isEnabled = !isProcessing
                binding.btnConfirmSale.alpha = if (!isProcessing) 1f else 0.5f
            }
            else -> {
                binding.cardChangeDisplay.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.emerald_50))
                binding.cardChangeDisplay.strokeColor = ContextCompat.getColor(ctx, R.color.emerald_500)
                binding.tvChangeLabel.setTextColor(ContextCompat.getColor(ctx, R.color.emerald_800))
                binding.tvChangeValue.setTextColor(ContextCompat.getColor(ctx, R.color.emerald_800))
                binding.tvChangeLabel.text = tr(R.string.c_vuelto_a_entregar)
                binding.tvChangeValue.text = CurrencyManager.format(result.change, ctx)
                binding.btnConfirmSale.isEnabled = !isProcessing
                binding.btnConfirmSale.alpha = if (!isProcessing) 1f else 0.5f
            }
        }
    }

    private fun setupConfirmAndSuccessActions() {
        binding.btnConfirmSale.setOnClickListener {
            if (isProcessing || saleCompleted) return@setOnClickListener
            val currentHost = host ?: return@setOnClickListener

            isProcessing = true
            binding.btnConfirmSale.isEnabled = false
            binding.btnConfirmSale.text = ""
            binding.progressConfirmSale.visibility = View.VISIBLE
            isCancelable = false

            currentHost.onConfirmPosSale(
                paymentMethod = selectedMethod,
                onSuccess = { savedItems ->
                    if (_binding == null || !isAdded) return@onConfirmPosSale
                    isProcessing = false
                    saleCompleted = true
                    completedItems = savedItems
                    isCancelable = true
                    renderSuccessState()
                },
                onError = { message ->
                    if (_binding == null || !isAdded) return@onConfirmPosSale
                    isProcessing = false
                    isCancelable = true
                    binding.progressConfirmSale.visibility = View.GONE
                    val formattedTotal = CurrencyManager.format(totalAmount, requireContext())
                    binding.btnConfirmSale.text = tr(R.string.c_confirmar_venta, formattedTotal)
                    binding.btnConfirmSale.isEnabled = true
                    Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
                }
            )
        }

        binding.btnSuccessSharePdf.setOnClickListener {
            if (completedItems.isNotEmpty()) {
                host?.onSharePosReceiptPdf(completedItems, completedCustomerPhone)
            }
        }

        binding.btnSuccessPrintBt.setOnClickListener {
            if (completedItems.isNotEmpty()) {
                host?.onPrintPosBluetoothTicket(completedItems)
            }
        }

        binding.btnSuccessEmitDoc.setOnClickListener {
            if (completedItems.isNotEmpty()) {
                host?.onEmitFormalReceipt(completedItems) { updatedItems, phone ->
                    completedItems = updatedItems
                    completedCustomerPhone = phone
                    if (_binding != null && isAdded) {
                        updateSuccessDocBadge()
                    }
                }
            }
        }

        binding.btnSuccessNewSale.setOnClickListener {
            dismiss()
        }
    }

    private fun renderSuccessState() {
        val ctx = requireContext()
        binding.layoutCheckoutForm.visibility = View.GONE
        binding.layoutCheckoutSuccess.visibility = View.VISIBLE

        val total = completedItems.sumOf { it.total }
        binding.tvSuccessTotal.text = CurrencyManager.format(total, ctx)

        val methodLabel = when (selectedMethod) {
            METHOD_DIGITAL -> "Pago Digital"
            METHOD_CARD -> "Tarjeta"
            else -> "Efectivo"
        }
        binding.tvSuccessSubtitle.text = if (selectedMethod == METHOD_CASH && completedChange > 0.0) {
            "$methodLabel · Vuelto: ${CurrencyManager.format(completedChange, ctx)}"
        } else {
            methodLabel
        }
        updateSuccessDocBadge()
    }

    private fun updateSuccessDocBadge() {
        val first = completedItems.firstOrNull() ?: return
        val docLabel = when (first.documentType) {
            "BOLETA" -> tr(R.string.c_boleta_de_venta)
            "FACTURA" -> tr(R.string.c_factura_electronica_2)
            else -> tr(R.string.c_nota_de_venta_2)
        }
        val num = String.format(Locale.getDefault(), "%s-%05d", first.series.ifBlank { "NV01" }, first.correlative)
        binding.tvSuccessDocInfo.text = "$docLabel · $num"
        if (first.documentType == "BOLETA" || first.documentType == "FACTURA") {
            binding.btnSuccessEmitDoc.text = tr(R.string.c_editar_datos_de, docLabel)
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        if (saleCompleted) {
            host?.onCheckoutFinishedStartNewSale()
        }
    }

    private fun dpToPx(dp: Float): Int {
        return (dp * resources.displayMetrics.density).toInt().coerceAtLeast(1)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "PosCheckoutSheet"
        const val METHOD_CASH = "EFECTIVO"
        const val METHOD_DIGITAL = "DIGITAL"
        const val METHOD_CARD = "TARJETA"
    }
}
