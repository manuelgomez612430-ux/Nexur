package com.gomezmart.app.featured

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.R
import com.gomezmart.app.ads.FeaturedCampaignRepository
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.databinding.ItemFeaturedRowBinding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.gomezmart.app.util.tr

/**
 * Fila "Destacados" del Mercado: lo primero que ve el comprador (también en búsquedas y categorías).
 *
 * - Destacados de todo el Mercado (sin filtro por ciudad) que pasan el filtro actual (modo, búsqueda, categoría).
 * - Máximo maxInRow (12 por defecto) en la fila; orden al azar en cada carga para que todos roten.
 * - Cada [ORGANIC_EVERY] posiciones va un producto normal (sin etiqueta), para que no sea solo publicidad.
 * - "Ver todos" abre una hoja con todos los destacados y las páginas destacadas.
 */
object MarketplaceFeaturedRow {

    const val ROW_LIMIT = 12
    const val ORGANIC_EVERY = 5

    sealed class Item {
        abstract val key: String
        data class Product(val product: MarketplaceProduct, val campaignId: String?) : Item() {
            override val key get() = "p|${product.storeId}|${product.id}"
        }
        data class Page(val campaign: FeaturedCampaignRepository.Campaign, val name: String, val logoUrl: String?) : Item() {
            override val key get() = "s|${campaign.ownerUid}|${campaign.businessType}"
        }
    }

    /**
     * Arma la fila: destacados (al azar entre iguales; ya vienen ordenados por prioridad) mezclados con
     * páginas destacadas y, cada [ORGANIC_EVERY] posiciones, un producto normal del resultado actual.
     */
    fun build(
        picks: List<FeaturedCampaignRepository.FeaturedPick>,
        pages: List<Item.Page>,
        organicPool: List<MarketplaceProduct>,
        limit: Int = ROW_LIMIT
    ): List<Item> {
        val featured = ArrayList<Item>()
        featured += picks.map { Item.Product(it.product, it.campaignId) }
        // Páginas intercaladas: una cada 3 productos, para que no queden al final.
        pages.forEachIndexed { i, page -> featured.add(minOf(featured.size, i * 3 + 1), page) }
        val capped = featured.take(limit)
        if (capped.isEmpty()) return emptyList()

        val usedKeys = capped.map { it.key }.toHashSet()
        val organic = organicPool.asSequence()
            .take(60)
            .filter { "p|${it.storeId}|${it.id}" !in usedKeys }
            .toList()
            .shuffled()
            .iterator()
        val out = ArrayList<Item>(capped.size + capped.size / ORGANIC_EVERY + 1)
        for (item in capped) {
            if ((out.size + 1) % ORGANIC_EVERY == 0 && organic.hasNext()) {
                out += Item.Product(organic.next(), null)
            }
            out += item
        }
        return out
    }

    class Adapter(
        private val fillWidth: Boolean,
        private val priceText: (Context, MarketplaceProduct) -> CharSequence,
        private val onProduct: (Item.Product) -> Unit,
        private val onPage: (Item.Page) -> Unit,
        private val onShown: (Item) -> Unit
    ) : RecyclerView.Adapter<Adapter.Holder>() {

        private var items: List<Item> = emptyList()

        fun submit(list: List<Item>) {
            if (list == items) return
            items = list
            @Suppress("NotifyDataSetChanged")
            notifyDataSetChanged()
        }

        class Holder(val b: ItemFeaturedRowBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val b = ItemFeaturedRowBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            if (fillWidth) b.root.layoutParams = b.root.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT }
            return Holder(b)
        }

        override fun getItemCount() = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val b = holder.b
            val ctx = b.root.context
            when (item) {
                is Item.Product -> {
                    val p = item.product
                    val lodging = p.storeType == "HOTEL" || p.roomTypeId.isNotBlank()
                    b.tvFeaturedRowBadge.visibility = if (item.campaignId != null) View.VISIBLE else View.GONE
                    b.tvFeaturedRowName.text = if (lodging) {
                        listOf(p.name, p.storeName).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                    } else p.name
                    b.tvFeaturedRowPrice.text = priceText(ctx, p)
                    com.gomezmart.app.util.ProductCardVisualHelper.loadProductImage(
                        imageView = b.ivFeaturedRowImage,
                        model = p.photoUrl?.takeIf { it.isNotBlank() },
                        preferThumbnail = true
                    )
                    b.root.setOnClickListener { onProduct(item) }
                }
                is Item.Page -> {
                    b.tvFeaturedRowBadge.visibility = View.VISIBLE
                    b.tvFeaturedRowPrice.text = item.name
                    b.tvFeaturedRowName.text = when (item.campaign.businessType) {
                        "HOTEL" -> tr(R.string.c_hospedaje_ver_pagina)
                        "LOANS" -> tr(R.string.c_prestamos_ver_pagina)
                        else -> tr(R.string.c_tienda_ver_pagina)
                    }
                    com.gomezmart.app.util.ProductCardVisualHelper.loadProductImage(
                        imageView = b.ivFeaturedRowImage,
                        model = item.logoUrl?.takeIf { it.isNotBlank() },
                        preferThumbnail = false
                    )
                    b.root.setOnClickListener { onPage(item) }
                }
            }
            onShown(item)
        }
    }

    /** Hoja "Destacados": todos los destacados vigentes (sin productos normales). */
    fun showAll(
        context: Context,
        items: List<Item>,
        priceText: (Context, MarketplaceProduct) -> CharSequence,
        onProduct: (Item.Product) -> Unit,
        onPage: (Item.Page) -> Unit,
        onShown: (Item) -> Unit
    ) {
        if (items.isEmpty()) return
        val dialog = BottomSheetDialog(context)
        val density = context.resources.displayMetrics.density
        val pad = (16 * density).toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, 0)
        }
        root.addView(TextView(context).apply {
            text = tr(R.string.c_destacados)
            textSize = 18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.slate_900))
        })
        root.addView(TextView(context).apply {
            text = tr(R.string.c_negocios_que_pagan_para_salir_primero)
            textSize = 12f
            setTextColor(androidx.core.content.ContextCompat.getColor(context, R.color.slate_500))
            setPadding(0, (4 * density).toInt(), 0, (8 * density).toInt())
        })
        val rv = RecyclerView(context).apply {
            layoutManager = GridLayoutManager(context, 2)
            clipToPadding = false
            setPadding(0, 0, 0, pad)
            adapter = Adapter(
                fillWidth = true,
                priceText = priceText,
                onProduct = { dialog.dismiss(); onProduct(it) },
                onPage = { dialog.dismiss(); onPage(it) },
                onShown = onShown
            ).also { it.submit(items) }
        }
        root.addView(rv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dialog.setContentView(root)
        dialog.show()
    }
}
