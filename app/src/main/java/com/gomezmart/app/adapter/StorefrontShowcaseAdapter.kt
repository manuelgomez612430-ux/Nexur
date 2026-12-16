package com.gomezmart.app.adapter

import android.graphics.Color
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.card.MaterialCardView
import com.gomezmart.app.R
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductCardVisualHelper
import com.gomezmart.app.util.ProductMarketplacePolicy
import java.util.Locale
import com.gomezmart.app.util.tr

/**
 * Adaptador de la vitrina principal de productos (máx. 5 productos visibles).
 * Si hay más de 5 productos en el filtro activo, agrega automáticamente una 6ta tarjeta
 * compacta ("Ver +N más") para mantener una grilla 2x3 equilibrada.
 */
class StorefrontShowcaseAdapter(
    private val onProductClick: (MarketplaceProduct) -> Unit,
    private val onQuickAddCart: (MarketplaceProduct) -> Unit,
    private val onTogglePinFeatured: (MarketplaceProduct) -> Unit,
    private val onViewAllCatalogClick: () -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    companion object {
        private const val VIEW_TYPE_PRODUCT = 1
        private const val VIEW_TYPE_VIEW_ALL = 2
    }

    private var products: List<MarketplaceProduct> = emptyList()
    private var featuredIds: Set<String> = emptySet()
    private var isEditMode: Boolean = false
    private var remainingMoreCount: Int = 0

    fun submitData(
        visibleProducts: List<MarketplaceProduct>,
        featuredProductIds: Set<String>,
        editMode: Boolean,
        extraCountInCatalog: Int
    ) {
        // Defensa extra: el público nunca ve productos solo de inventario o incompletos.
        products = visibleProducts.filter { it.storeType == "HOTEL" || it.marketplaceEligible }
        featuredIds = featuredProductIds
        isEditMode = editMode
        remainingMoreCount = extraCountInCatalog.coerceAtLeast(0)
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int {
        return if (position < products.size) VIEW_TYPE_PRODUCT else VIEW_TYPE_VIEW_ALL
    }

    override fun getItemCount(): Int {
        return products.size + if (remainingMoreCount > 0) 1 else 0
    }

    class ProductVH(view: View) : RecyclerView.ViewHolder(view) {
        val ivImage: ImageView = view.findViewById(R.id.ivShowcaseProductImage)
        val tvStockBadge: TextView = view.findViewById(R.id.tvShowcaseStockBadge)
        val tvRating: TextView = view.findViewById(R.id.tvShowcaseRating)
        val btnPin: MaterialCardView = view.findViewById(R.id.btnShowcaseTogglePin)
        val tvPinIcon: TextView = view.findViewById(R.id.tvShowcasePinIcon)
        val tvCategory: TextView = view.findViewById(R.id.tvShowcaseCategory)
        val tvName: TextView = view.findViewById(R.id.tvShowcaseName)
        val tvPrice: TextView = view.findViewById(R.id.tvShowcasePrice)
        val btnQuickAdd: MaterialCardView = view.findViewById(R.id.btnShowcaseQuickAddCart)
        val tvPhotoCount: TextView? = view.findViewById(R.id.tvShowcasePhotoCount)
    }

    class ViewAllVH(val card: MaterialCardView, val tvCount: TextView) : RecyclerView.ViewHolder(card)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        if (viewType == VIEW_TYPE_VIEW_ALL) {
            val d = ctx.resources.displayMetrics.density
            val card = MaterialCardView(ctx).apply {
                layoutParams = ViewGroup.MarginLayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (232 * d).toInt()
                ).apply {
                    val m = (5 * d).toInt()
                    setMargins(m, m, m, m)
                }
                radius = 16 * d
                cardElevation = 1 * d
                strokeWidth = (1.2f * d).toInt()
                strokeColor = ContextCompat.getColor(ctx, R.color.purple_200)
                setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.purple_50))
                isClickable = true
                isFocusable = true
            }
            val inner = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding((14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
            }
            val tvIcon = TextView(ctx).apply {
                text = "🛍️"
                textSize = 30f
                gravity = Gravity.CENTER
            }
            val tvCount = TextView(ctx).apply {
                textSize = 15f
                setTextColor(ContextCompat.getColor(ctx, R.color.purple_800))
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, (8 * d).toInt(), 0, (4 * d).toInt())
            }
            val tvSub = TextView(ctx).apply {
                text = tr(R.string.c_ver_todo_el_catalogo)
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(ctx, R.color.purple_600))
                setTypeface(null, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
            }
            inner.addView(tvIcon)
            inner.addView(tvCount)
            inner.addView(tvSub)
            card.addView(inner)
            return ViewAllVH(card, tvCount)
        }

        val v = LayoutInflater.from(ctx).inflate(R.layout.item_storefront_product_card, parent, false)
        return ProductVH(v)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        if (holder is ViewAllVH) {
            holder.tvCount.text = tr(R.string.c_productos_mas, remainingMoreCount)
            holder.card.setOnClickListener { onViewAllCatalogClick() }
            return
        }

        val h = holder as ProductVH
        val p = products[position]
        val ctx = h.itemView.context
        val isFeatured = featuredIds.contains(p.id)
        val isOutOfStock = p.stock == 0

        h.tvCategory.text = p.category.ifBlank { "General" }.uppercase(Locale.getDefault())
        h.tvName.text = p.name
        h.tvPrice.text = CurrencyManager.format(p.price, ctx)

        val format = if (p.storeType == "HOTEL") ProductMarketplacePolicy.CardFormat.SQUARE_1_1 else p.resolvedCardFormat()
        ProductCardVisualHelper.applyRatio(h.ivImage, format)
        val urls = p.resolvedPhotoUrls()
        val pill = ProductCardVisualHelper.photosAvailableBadge(urls.size)
        h.tvPhotoCount?.visibility = if (pill.isEmpty()) View.GONE else View.VISIBLE
        h.tvPhotoCount?.text = pill
        ProductCardVisualHelper.loadProductImage(
            h.ivImage,
            ProductCardVisualHelper.resolveModel(null, urls.firstOrNull() ?: p.photoUrl),
            preferThumbnail = true
        )

        // Badge de stock o destacado
        when {
            isOutOfStock -> {
                h.tvStockBadge.visibility = View.VISIBLE
                h.tvStockBadge.text = tr(R.string.c_agotado)
                h.tvStockBadge.setBackgroundResource(R.drawable.bg_pill_slate_light)
                h.tvStockBadge.setTextColor(ContextCompat.getColor(ctx, R.color.slate_600))
            }
            p.stock in 1..5 -> {
                h.tvStockBadge.visibility = View.VISIBLE
                h.tvStockBadge.text = tr(R.string.c_ultimos, p.stock)
                h.tvStockBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                h.tvStockBadge.setTextColor(ContextCompat.getColor(ctx, R.color.amber_700))
            }
            isFeatured -> {
                h.tvStockBadge.visibility = View.VISIBLE
                h.tvStockBadge.text = tr(R.string.c_destacado)
                h.tvStockBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                h.tvStockBadge.setTextColor(ContextCompat.getColor(ctx, R.color.amber_700))
            }
            else -> {
                h.tvStockBadge.visibility = View.GONE
            }
        }

        // Rating
        if (p.reviewCount > 0) {
            h.tvRating.visibility = View.VISIBLE
            h.tvRating.text = "★ ${String.format(Locale.US, "%.1f", p.averageRating)}"
        } else {
            h.tvRating.visibility = View.GONE
        }

        // Editor: pin / unpin featured
        if (isEditMode) {
            h.btnPin.visibility = View.VISIBLE
            h.btnPin.setCardBackgroundColor(
                if (isFeatured) Color.parseColor("#EDE9FE") else Color.WHITE
            )
            h.tvPinIcon.alpha = if (isFeatured) 1f else 0.45f
            h.btnPin.setOnClickListener { onTogglePinFeatured(p) }
            h.btnQuickAdd.visibility = View.GONE
        } else {
            h.btnPin.visibility = View.GONE
            h.btnQuickAdd.visibility = if (isOutOfStock) View.GONE else View.VISIBLE
            h.btnQuickAdd.setOnClickListener { onQuickAddCart(p) }
        }

        h.itemView.setOnClickListener { onProductClick(p) }
    }
}
