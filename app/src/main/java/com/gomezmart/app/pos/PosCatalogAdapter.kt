package com.gomezmart.app.pos

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.R
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.databinding.ItemPosProductCardBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductCardVisualHelper
import com.gomezmart.app.util.ProductMarketplacePolicy
import java.util.Locale
import com.gomezmart.app.util.tr

data class PosCatalogItem(
    val product: ProductEntity,
    val qtyInCart: Int
)

class PosCatalogAdapter(
    private val showStock: Boolean,
    private val onIncrement: (ProductEntity) -> Unit,
    private val onDecrement: (ProductEntity) -> Unit
) : ListAdapter<PosCatalogItem, PosCatalogAdapter.ViewHolder>(DiffCallback) {

    private val initialBgColors = intArrayOf(
        R.color.purple_50,
        R.color.sky_50,
        R.color.emerald_50,
        R.color.orange_50,
        R.color.amber_50
    )

    private val initialTextColors = intArrayOf(
        R.color.purple_700,
        R.color.sky_700,
        R.color.emerald_700,
        R.color.orange_700,
        R.color.amber_700
    )

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemPosProductCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class ViewHolder(
        private val binding: ItemPosProductCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: PosCatalogItem) {
            val ctx = binding.root.context
            val product = item.product
            val qty = item.qtyInCart

            binding.tvPosProductName.text = product.nombre
            binding.tvPosProductPrice.text = CurrencyManager.format(product.precioVenta, ctx)

            // Foto en proporción real (fitCenter + miniatura nítida de GoMezMart) o inicial coloreada
            val imageSource: Any? = ProductCardVisualHelper.resolveModel(product.photoPath, product.photoUrl)
                ?: runCatching {
                    ProductMarketplacePolicy.readSlots(product).asSequence()
                        .mapNotNull { ProductCardVisualHelper.resolveModel(it.path, it.url) }
                        .firstOrNull()
                }.getOrNull()

            if (imageSource != null) {
                binding.ivPosProductPhoto.visibility = View.VISIBLE
                binding.tvPosProductInitial.visibility = View.GONE
                ProductCardVisualHelper.loadProductImage(
                    imageView = binding.ivPosProductPhoto,
                    model = imageSource,
                    centerCrop = false,
                    preferThumbnail = true
                )
            } else {
                Glide.with(binding.ivPosProductPhoto).clear(binding.ivPosProductPhoto)
                binding.ivPosProductPhoto.visibility = View.GONE
                binding.tvPosProductInitial.visibility = View.VISIBLE
                val initial = product.nombre.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "P"
                val colorIdx = (product.nombre.hashCode() and Int.MAX_VALUE) % initialBgColors.size
                binding.tvPosProductInitial.text = initial
                binding.tvPosProductInitial.setBackgroundColor(ContextCompat.getColor(ctx, initialBgColors[colorIdx]))
                binding.tvPosProductInitial.setTextColor(ContextCompat.getColor(ctx, initialTextColors[colorIdx]))
            }

            // Badge de stock
            if (showStock) {
                binding.tvPosStockBadge.visibility = View.VISIBLE
                when {
                    product.stock <= 0 -> {
                        binding.tvPosStockBadge.text = tr(R.string.c_sin_stock)
                        binding.tvPosStockBadge.setBackgroundResource(R.drawable.bg_pos_pill_amber)
                        binding.tvPosStockBadge.setTextColor(ContextCompat.getColor(ctx, R.color.amber_700))
                    }
                    qty > product.stock -> {
                        binding.tvPosStockBadge.text = tr(R.string.c_stock, product.stock)
                        binding.tvPosStockBadge.setBackgroundResource(R.drawable.bg_pos_pill_amber)
                        binding.tvPosStockBadge.setTextColor(ContextCompat.getColor(ctx, R.color.amber_700))
                    }
                    product.stock <= 3 -> {
                        binding.tvPosStockBadge.text = tr(R.string.c_quedan, product.stock)
                        binding.tvPosStockBadge.setBackgroundResource(R.drawable.bg_pos_pill_amber)
                        binding.tvPosStockBadge.setTextColor(ContextCompat.getColor(ctx, R.color.amber_700))
                    }
                    else -> {
                        binding.tvPosStockBadge.text = String.format(Locale.getDefault(), "Stock: %d", product.stock)
                        binding.tvPosStockBadge.setBackgroundResource(R.drawable.bg_pos_pill_neutral)
                        binding.tvPosStockBadge.setTextColor(ContextCompat.getColor(ctx, R.color.slate_700))
                    }
                }
            } else {
                binding.tvPosStockBadge.visibility = View.GONE
            }

            // Badge de cantidad en carrito y borde activo
            if (qty > 0) {
                binding.tvPosQtyBadge.visibility = View.VISIBLE
                binding.tvPosQtyBadge.text = "×$qty"
                binding.btnPosDecrement.visibility = View.VISIBLE
                binding.cardPosProduct.strokeColor = ContextCompat.getColor(ctx, R.color.emerald_500)
                binding.cardPosProduct.strokeWidth = dpToPx(ctx, 2f)
            } else {
                binding.tvPosQtyBadge.visibility = View.GONE
                binding.btnPosDecrement.visibility = View.GONE
                binding.cardPosProduct.strokeColor = ContextCompat.getColor(ctx, R.color.slate_200)
                binding.cardPosProduct.strokeWidth = dpToPx(ctx, 1.2f)
            }

            binding.cardPosProduct.setOnClickListener { onIncrement(product) }
            binding.cardPosProduct.setOnLongClickListener {
                if (qty > 0) {
                    onDecrement(product)
                    true
                } else {
                    false
                }
            }
            binding.btnPosDecrement.setOnClickListener { onDecrement(product) }
        }

        private fun dpToPx(ctx: android.content.Context, dp: Float): Int {
            return (dp * ctx.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<PosCatalogItem>() {
        override fun areItemsTheSame(oldItem: PosCatalogItem, newItem: PosCatalogItem): Boolean {
            return oldItem.product.id == newItem.product.id
        }

        override fun areContentsTheSame(oldItem: PosCatalogItem, newItem: PosCatalogItem): Boolean {
            return oldItem.qtyInCart == newItem.qtyInCart &&
                oldItem.product.nombre == newItem.product.nombre &&
                oldItem.product.precioVenta == newItem.product.precioVenta &&
                oldItem.product.stock == newItem.product.stock &&
                oldItem.product.photoPath == newItem.product.photoPath &&
                oldItem.product.photoUrl == newItem.product.photoUrl
        }
    }
}
