package com.gomezmart.app.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.R
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.databinding.ItemMarketplaceGridProductBinding
import com.gomezmart.app.util.ProductCardVisualHelper
import com.gomezmart.app.util.ProductMarketplacePolicy
import java.util.Locale

class StoreProductsAdapter(
    private val onClick: (MarketplaceProduct) -> Unit
) : RecyclerView.Adapter<StoreProductsAdapter.ViewHolder>() {

    private var items = listOf<MarketplaceProduct>()

    fun updateData(rawList: List<MarketplaceProduct>) {
        // Defensa extra: el público nunca ve productos solo de inventario o incompletos.
        val newList = rawList.filter { it.storeType == "HOTEL" || it.marketplaceEligible }
        if (items == newList) return
        val diffCallback = object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = items.size
            override fun getNewListSize(): Int = newList.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean = items[oldPos].id == newList[newPos].id
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean = items[oldPos] == newList[newPos]
        }
        val diffResult = DiffUtil.calculateDiff(diffCallback)
        items = newList
        diffResult.dispatchUpdatesTo(this)
    }

    class ViewHolder(val b: ItemMarketplaceGridProductBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        ItemMarketplaceGridProductBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val p = items[position]
        with(holder.b) {
            tvProductName.text = p.name
            layoutProductStoreFooter.visibility = View.GONE
            dividerProductStore.visibility = View.GONE
            tvProductPrice.text = if (p.storeType == "HOTEL") "${com.gomezmart.app.util.CurrencyManager.format(p.price, root.context)} / noche" else com.gomezmart.app.util.CurrencyManager.format(p.price, root.context)
            if (p.reviewCount > 0) {
                tvProductRating.visibility = View.VISIBLE
                tvProductRating.text = "★ ${String.format(Locale.US, "%.1f", p.averageRating)} (${p.reviewCount})"
                tvProductRating.setBackgroundResource(R.drawable.bg_pill_amber_light)
                tvProductRating.setTextColor(ContextCompat.getColor(root.context, R.color.amber_700))
            } else {
                tvProductRating.visibility = View.GONE
            }

            val format = if (p.storeType == "HOTEL") ProductMarketplacePolicy.CardFormat.SQUARE_1_1 else p.resolvedCardFormat()
            ProductCardVisualHelper.applyRatio(ivProductImage, format)
            val urls = p.resolvedPhotoUrls()
            val pill = ProductCardVisualHelper.photosAvailableBadge(urls.size)
            tvProductPhotoCount.visibility = if (pill.isEmpty()) View.GONE else View.VISIBLE
            tvProductPhotoCount.text = pill
            pbProductLoadingGrid.visibility = View.GONE
            ProductCardVisualHelper.loadProductImage(
                ivProductImage,
                ProductCardVisualHelper.resolveModel(null, urls.firstOrNull() ?: p.photoUrl),
                preferThumbnail = true
            )
            root.setOnClickListener { onClick(p) }
        }
    }

    override fun getItemCount() = items.size
}
