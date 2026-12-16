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
import com.gomezmart.app.util.tr

class StoreProductsAdapter(
    private val onClick: (MarketplaceProduct) -> Unit
) : RecyclerView.Adapter<StoreProductsAdapter.ViewHolder>() {

    private data class DeliveryTagUi(
        val label: String,
        val isNeutralStyle: Boolean
    )

    private var items = listOf<MarketplaceProduct>()
    private var storeDeliveryTag: DeliveryTagUi? = null

    fun updateStoreLogistics(
        offersStorePickup: Boolean,
        offersDelivery: Boolean,
        offersNationalShipping: Boolean = false,
        deliveryFee: Double? = null
    ) {
        val nextTag = resolveDeliveryTag(
            offersStorePickup = offersStorePickup,
            offersDelivery = offersDelivery,
            offersNationalShipping = offersNationalShipping,
            deliveryFee = deliveryFee
        )
        if (storeDeliveryTag == nextTag) return
        storeDeliveryTag = nextTag
        if (items.isNotEmpty()) notifyDataSetChanged()
    }

    private fun resolveDeliveryTag(
        offersStorePickup: Boolean,
        offersDelivery: Boolean,
        offersNationalShipping: Boolean,
        deliveryFee: Double?
    ): DeliveryTagUi? {
        return when {
            offersDelivery && offersNationalShipping ->
                DeliveryTagUi("Delivery · Envíos nac.", isNeutralStyle = false)
            offersStorePickup && offersNationalShipping ->
                DeliveryTagUi("Retiro · Envíos nac.", isNeutralStyle = false)
            offersNationalShipping ->
                DeliveryTagUi("Envíos nacionales", isNeutralStyle = false)
            offersStorePickup && offersDelivery ->
                DeliveryTagUi("Retiro y delivery", isNeutralStyle = false)
            offersDelivery && deliveryFee != null && deliveryFee <= 0.0 ->
                DeliveryTagUi("Envío gratis", isNeutralStyle = false)
            offersDelivery ->
                DeliveryTagUi("Delivery", isNeutralStyle = false)
            offersStorePickup ->
                DeliveryTagUi("Retiro en local", isNeutralStyle = true)
            else -> null
        }
    }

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
            val ctx = root.context
            tvProductName.text = p.name

            val rawPrice = if (p.storeType == "HOTEL") {
                "${com.gomezmart.app.util.CurrencyManager.format(p.price, ctx)} / noche"
            } else {
                com.gomezmart.app.util.CurrencyManager.format(p.price, ctx)
            }
            tvProductPrice.text = formatStyledPrice(ctx, rawPrice)

            // Badge de escasez (solo productos con stock bajo positivo)
            if (p.storeType != "HOTEL" && p.stock in 1..2) {
                tvProductHighlightBadge.visibility = View.VISIBLE
                tvProductHighlightBadge.text = if (p.stock == 1) tr(R.string.c_ultimo_1) else tr(R.string.c_ultimos, p.stock)
            } else {
                tvProductHighlightBadge.visibility = View.GONE
            }

            // Etiqueta de entrega/retiro junto al precio (si fue configurada)
            val deliveryTag = if (p.storeType == "HOTEL") null else storeDeliveryTag
            if (deliveryTag != null) {
                tvProductDeliveryTag.visibility = View.VISIBLE
                tvProductDeliveryTag.text = deliveryTag.label
                if (deliveryTag.isNeutralStyle) {
                    tvProductDeliveryTag.setBackgroundResource(R.drawable.bg_pill_slate_light)
                    tvProductDeliveryTag.setTextColor(ContextCompat.getColor(ctx, R.color.slate_600))
                } else {
                    tvProductDeliveryTag.setBackgroundResource(R.drawable.bg_pill_emerald_light)
                    tvProductDeliveryTag.setTextColor(ContextCompat.getColor(ctx, R.color.emerald_700))
                }
            } else {
                tvProductDeliveryTag.visibility = View.GONE
            }

            // Dentro del perfil de tienda ocultamos el nombre de tienda y solo mostramos rating si existe
            tvProductStoreName.visibility = View.GONE
            ivProductStoreVerified.visibility = View.GONE
            val hasRating = p.reviewCount > 0
            if (hasRating) {
                layoutProductStoreFooter.visibility = View.VISIBLE
                tvProductRating.visibility = View.VISIBLE
                tvProductRating.text = "★ ${String.format(Locale.US, "%.1f", p.averageRating)} (${p.reviewCount})"
                tvProductRating.setBackgroundResource(R.drawable.bg_pill_amber_light)
                tvProductRating.setTextColor(ContextCompat.getColor(ctx, R.color.amber_700))
            } else {
                tvProductRating.visibility = View.GONE
                layoutProductStoreFooter.visibility = View.GONE
            }

            val format = if (p.storeType == "HOTEL") ProductMarketplacePolicy.CardFormat.SQUARE_1_1 else p.resolvedCardFormat()
            ProductCardVisualHelper.applyRatio(ivProductImage, format)
            val urls = p.resolvedPhotoUrls()
            val photoCount = urls.size
            if (photoCount > 1) {
                tvProductPhotoCount.visibility = View.VISIBLE
                tvProductPhotoCount.text = photoCount.toString()
                tvProductPhotoCount.contentDescription = ProductCardVisualHelper.photoCountDescription(null, photoCount)
            } else {
                tvProductPhotoCount.visibility = View.GONE
            }
            pbProductLoadingGrid.visibility = View.GONE
            ProductCardVisualHelper.loadProductImage(
                ivProductImage,
                ProductCardVisualHelper.resolveModel(null, urls.firstOrNull() ?: p.photoUrl),
                preferThumbnail = true
            )
            ivProductImage.setBackgroundColor(android.graphics.Color.parseColor("#F3F4F8"))
            root.setOnClickListener { onClick(p) }
        }
    }

    private fun formatStyledPrice(ctx: android.content.Context, rawPrice: String): CharSequence {
        val sb = android.text.SpannableStringBuilder(rawPrice)
        val firstDigitIdx = sb.indexOfFirst { it.isDigit() }
        if (firstDigitIdx > 0) {
            sb.setSpan(
                android.text.style.RelativeSizeSpan(0.78f),
                0,
                firstDigitIdx,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
            sb.setSpan(
                android.text.style.ForegroundColorSpan(ContextCompat.getColor(ctx, R.color.purple_600)),
                0,
                firstDigitIdx,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return sb
    }

    override fun getItemCount() = items.size
}
