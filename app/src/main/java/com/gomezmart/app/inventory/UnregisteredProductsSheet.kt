package com.gomezmart.app.inventory

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.AddProductActivity
import com.gomezmart.app.databinding.ItemUnregisteredInventoryRowBinding
import com.gomezmart.app.databinding.SheetUnregisteredProductsBinding
import com.gomezmart.app.pos.PosUnregisteredPhotoStore
import com.gomezmart.app.pos.UnregisteredProductSuggestion
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductCardVisualHelper
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import java.io.File
import kotlin.math.max
import com.gomezmart.app.util.tr

/**
 * Hoja en Inventario para revisar productos que se vendieron en POS "sin registro"
 * y registrarlos formalmente en `AddProductActivity` conservando nombre, precio y foto local.
 */
class UnregisteredProductsSheet : BottomSheetDialogFragment() {

    private var _binding: SheetUnregisteredProductsBinding? = null
    private val binding get() = _binding!!
    private var pendingItems: List<UnregisteredProductSuggestion> = emptyList()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SheetUnregisteredProductsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }

        // Edge-to-edge: sumar navigationBars / IME al padding inferior base
        val baseBottom = binding.rootUnregisteredSheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootUnregisteredSheet) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + max(navBottom, imeBottom))
            insets
        }
        ViewCompat.requestApplyInsets(binding.rootUnregisteredSheet)

        if (pendingItems.isEmpty()) {
            dismissAllowingStateLoss()
            return
        }

        binding.rvUnregisteredItems.layoutManager = LinearLayoutManager(requireContext())
        binding.rvUnregisteredItems.adapter = UnregisteredAdapter(pendingItems) { item ->
            val ctx = requireContext()
            val photoPath = PosUnregisteredPhotoStore.getPhotoPath(ctx, item.name)
            val intent = Intent(ctx, AddProductActivity::class.java).apply {
                putExtra(AddProductActivity.EXTRA_PREFILL_NAME, item.name)
                putExtra(AddProductActivity.EXTRA_PREFILL_PRICE, item.lastPrice)
                if (!photoPath.isNullOrBlank()) {
                    putExtra(AddProductActivity.EXTRA_PREFILL_PHOTO_PATH, photoPath)
                }
            }
            dismiss()
            startActivity(intent)
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private class UnregisteredAdapter(
        private val items: List<UnregisteredProductSuggestion>,
        private val onRegisterClick: (UnregisteredProductSuggestion) -> Unit
    ) : RecyclerView.Adapter<UnregisteredAdapter.VH>() {

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemUnregisteredInventoryRowBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return VH(b)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val ctx = holder.binding.root.context
            holder.binding.tvUnregName.text = item.name
            holder.binding.tvUnregPrice.text = tr(com.gomezmart.app.R.string.c_ultimo_precio, CurrencyManager.format(item.lastPrice, ctx))

            val photoPath = PosUnregisteredPhotoStore.getPhotoPath(ctx, item.name)
            val file = photoPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
            if (file != null) {
                holder.binding.ivUnregPhoto.visibility = View.VISIBLE
                holder.binding.tvUnregInitial.visibility = View.GONE
                ProductCardVisualHelper.loadProductImage(
                    imageView = holder.binding.ivUnregPhoto,
                    model = file,
                    centerCrop = false,
                    preferThumbnail = false
                )
            } else {
                Glide.with(holder.binding.ivUnregPhoto).clear(holder.binding.ivUnregPhoto)
                holder.binding.ivUnregPhoto.visibility = View.GONE
                holder.binding.tvUnregInitial.visibility = View.VISIBLE
                holder.binding.tvUnregInitial.text = item.name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "P"
            }

            holder.binding.btnUnregRegister.setOnClickListener { onRegisterClick(item) }
            holder.binding.root.setOnClickListener { onRegisterClick(item) }
        }

        class VH(val binding: ItemUnregisteredInventoryRowBinding) : RecyclerView.ViewHolder(binding.root)
    }

    companion object {
        const val TAG = "UnregisteredProductsSheet"

        fun newInstance(items: List<UnregisteredProductSuggestion>): UnregisteredProductsSheet {
            return UnregisteredProductsSheet().apply {
                pendingItems = items
            }
        }
    }
}
