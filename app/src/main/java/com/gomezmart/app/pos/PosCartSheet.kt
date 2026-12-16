package com.gomezmart.app.pos

import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.databinding.ItemPosCartRowBinding
import com.gomezmart.app.databinding.SheetPosCartBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductCardVisualHelper
import com.gomezmart.app.util.ProductMarketplacePolicy
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import java.io.File
import kotlin.math.max
import com.gomezmart.app.util.tr

interface PosCartSheetHost {
    fun getCartLines(): List<PosCartItem>
    fun getCartTotal(): Double
    fun isProductBusiness(): Boolean
    fun onCartLineIncrement(lineId: String)
    fun onCartLineDecrement(lineId: String)
    fun onCartLineSetQuantity(lineId: String, newQty: Int)
    fun onCartLineRemove(lineId: String)
    fun onCartClearRequested()
    fun onCartProceedToCheckout()
}

class PosCartSheet : BottomSheetDialogFragment() {

    private var _binding: SheetPosCartBinding? = null
    private val binding get() = _binding!!
    private lateinit var adapter: CartLinesAdapter

    private val host: PosCartSheetHost?
        get() = activity as? PosCartSheetHost

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SheetPosCartBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Edge-to-edge: sumar navigationBars / IME al padding inferior base del sheet
        val baseBottomPadding = binding.rootCartSheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootCartSheet) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPadding + max(navBottom, imeBottom))
            insets
        }
        ViewCompat.requestApplyInsets(binding.rootCartSheet)

        adapter = CartLinesAdapter()
        binding.rvPosCartLines.layoutManager = LinearLayoutManager(requireContext())
        binding.rvPosCartLines.adapter = adapter

        binding.btnCartSheetClear.setOnClickListener {
            AlertDialog.Builder(requireContext())
                .setTitle(tr(com.gomezmart.app.R.string.c_vaciar_carrito))
                .setMessage(tr(com.gomezmart.app.R.string.c_deseas_quitar_todos_los_productos_de))
                .setPositiveButton(tr(com.gomezmart.app.R.string.c_vaciar)) { _, _ ->
                    host?.onCartClearRequested()
                    dismiss()
                }
                .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
                .show()
        }

        binding.btnCartSheetCheckout.setOnClickListener {
            dismiss()
            host?.onCartProceedToCheckout()
        }

        refresh()
    }

    fun refresh() {
        val currentHost = host ?: return
        if (_binding == null) return
        val lines = currentHost.getCartLines()
        if (lines.isEmpty()) {
            dismissAllowingStateLoss()
            return
        }
        adapter.submit(lines, currentHost.isProductBusiness())
        val units = lines.sumOf { it.cantidad }
        binding.tvCartSheetCount.text = if (units == 1) "1 unidad" else "$units unidades"
        binding.tvCartSheetTotal.text = CurrencyManager.format(currentHost.getCartTotal(), requireContext())
    }

    private fun showDirectQtyDialog(item: PosCartItem) {
        val ctx = requireContext()
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(item.cantidad.toString())
            setSelection(text.length)
            hint = tr(com.gomezmart.app.R.string.c_cantidad)
        }
        val container = FrameLayout(ctx).apply {
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(ctx)
            .setTitle(item.nombre)
            .setMessage(tr(com.gomezmart.app.R.string.c_ingresa_la_cantidad_deseada_0_para))
            .setView(container)
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_aplicar)) { _, _ ->
                val qty = input.text.toString().trim().toIntOrNull() ?: return@setPositiveButton
                host?.onCartLineSetQuantity(item.lineId, qty)
                refresh()
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
            .show()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private inner class CartLinesAdapter : RecyclerView.Adapter<CartLinesAdapter.RowVH>() {

        private var items: List<PosCartItem> = emptyList()
        private var showStock: Boolean = true

        fun submit(newItems: List<PosCartItem>, showStockFlag: Boolean) {
            items = newItems
            showStock = showStockFlag
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RowVH {
            val rowBinding = ItemPosCartRowBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return RowVH(rowBinding)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: RowVH, position: Int) {
            holder.bind(items[position])
        }

        inner class RowVH(private val rb: ItemPosCartRowBinding) : RecyclerView.ViewHolder(rb.root) {
            fun bind(item: PosCartItem) {
                val ctx = rb.root.context
                rb.tvCartRowName.text = item.nombre
                rb.tvCartRowUnitPrice.text = "${CurrencyManager.format(item.precioVenta, ctx)} c/u"
                rb.tvCartRowSubtotal.text = CurrencyManager.format(item.subtotal, ctx)
                rb.tvCartRowQty.text = item.cantidad.toString()

                // Foto del producto (inventario o foto local de venta rápida)
                val productModel: Any? = item.product?.let { prod ->
                    ProductCardVisualHelper.resolveModel(prod.photoPath, prod.photoUrl)
                        ?: runCatching {
                            ProductMarketplacePolicy.readSlots(prod).asSequence()
                                .mapNotNull { ProductCardVisualHelper.resolveModel(it.path, it.url) }
                                .firstOrNull()
                        }.getOrNull()
                }
                val quickPhotoFile = item.localPhotoPath
                    ?.takeIf { it.isNotBlank() }
                    ?.let { File(it) }
                    ?.takeIf { it.exists() && it.length() > 0L }
                val imageModel: Any? = productModel ?: quickPhotoFile

                if (imageModel != null) {
                    rb.ivCartRowPhoto.visibility = View.VISIBLE
                    rb.tvCartRowInitial.visibility = View.GONE
                    ProductCardVisualHelper.loadProductImage(
                        imageView = rb.ivCartRowPhoto,
                        model = imageModel,
                        centerCrop = false,
                        preferThumbnail = true
                    )
                } else {
                    Glide.with(rb.ivCartRowPhoto).clear(rb.ivCartRowPhoto)
                    rb.ivCartRowPhoto.visibility = View.GONE
                    rb.tvCartRowInitial.visibility = View.VISIBLE
                    rb.tvCartRowInitial.text = item.nombre.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "P"
                }

                val stock = item.product?.stock
                if (showStock && stock != null && item.cantidad > stock) {
                    rb.tvCartRowStockWarn.visibility = View.VISIBLE
                    rb.tvCartRowStockWarn.text = if (stock <= 0) "Sin stock" else "Stock: $stock"
                } else {
                    rb.tvCartRowStockWarn.visibility = View.GONE
                }

                rb.btnCartRowMinus.setOnClickListener {
                    host?.onCartLineDecrement(item.lineId)
                    refresh()
                }
                rb.btnCartRowPlus.setOnClickListener {
                    host?.onCartLineIncrement(item.lineId)
                    refresh()
                }
                rb.tvCartRowQty.setOnClickListener {
                    showDirectQtyDialog(item)
                }
                rb.btnCartRowRemove.setOnClickListener {
                    host?.onCartLineRemove(item.lineId)
                    refresh()
                }
            }
        }
    }

    companion object {
        const val TAG = "PosCartSheet"
    }
}
