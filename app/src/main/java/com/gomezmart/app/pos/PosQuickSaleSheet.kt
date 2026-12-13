package com.gomezmart.app.pos

import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import com.gomezmart.app.databinding.SheetPosQuickSaleBinding
import com.gomezmart.app.util.CurrencyManager
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlin.math.max

interface PosQuickSaleSheetHost {
    fun onQuickSaleAdded(name: String, unitPrice: Double, quantity: Int, openCheckoutImmediately: Boolean)
}

class PosQuickSaleSheet : BottomSheetDialogFragment() {

    private var _binding: SheetPosQuickSaleBinding? = null
    private val binding get() = _binding!!

    private val host: PosQuickSaleSheetHost?
        get() = activity as? PosQuickSaleSheetHost

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SheetPosQuickSaleBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }

        // Edge-to-edge: sumar navigationBars / IME al padding inferior base
        val baseBottom = binding.rootQuickSaleSheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootQuickSaleSheet) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + max(navBottom, imeBottom))
            insets
        }
        ViewCompat.requestApplyInsets(binding.rootQuickSaleSheet)

        val ctx = requireContext()
        val sym = CurrencyManager.getCurrency(ctx).symbol
        binding.tilQuickSalePrice.prefixText = "$sym "

        binding.etQuickSalePrice.addTextChangedListener { updatePreview() }
        binding.btnQuickAddToCart.setOnClickListener { submit(openCheckout = false) }
        binding.btnQuickAddAndPay.setOnClickListener { submit(openCheckout = true) }

        updatePreview()

        // Enfocar el campo de nombre al abrir
        binding.etQuickSaleName.postDelayed({
            if (_binding == null || !isAdded) return@postDelayed
            binding.etQuickSaleName.requestFocus()
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(binding.etQuickSaleName, InputMethodManager.SHOW_IMPLICIT)
        }, 120L)
    }

    private fun parsePrice(): Double {
        return binding.etQuickSalePrice.text?.toString()
            ?.trim()
            ?.replace(",", ".")
            ?.toDoubleOrNull()
            ?: 0.0
    }

    private fun updatePreview() {
        if (_binding == null) return
        val price = parsePrice()
        val valid = price > 0.0
        binding.btnQuickAddToCart.isEnabled = valid
        binding.btnQuickAddAndPay.isEnabled = valid
        binding.btnQuickAddToCart.alpha = if (valid) 1f else 0.45f
        binding.btnQuickAddAndPay.alpha = if (valid) 1f else 0.45f

        if (valid) {
            val totalStr = CurrencyManager.format(price, requireContext())
            binding.btnQuickAddAndPay.text = "Cobrar · $totalStr"
        } else {
            binding.btnQuickAddAndPay.text = "Cobrar ahora"
        }
    }

    private fun submit(openCheckout: Boolean) {
        val price = parsePrice()
        if (price <= 0.0) return
        val name = binding.etQuickSaleName.text?.toString()?.trim().orEmpty().ifEmpty { "Venta rápida" }
        dismiss()
        host?.onQuickSaleAdded(name, price, 1, openCheckout)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    companion object {
        const val TAG = "PosQuickSaleSheet"
    }
}
