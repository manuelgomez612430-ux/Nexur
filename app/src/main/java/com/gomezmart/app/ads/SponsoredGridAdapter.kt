package com.gomezmart.app.ads

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.bumptech.glide.Glide
import com.gomezmart.app.R
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.databinding.ItemMarketplaceFeaturedBinding
import com.gomezmart.app.databinding.ItemMarketplaceNativeAdBinding
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.material.shape.ShapeAppearanceModel

/**
 * "Espacio patrocinado" del Mercado: envuelve el adaptador de productos y mete una tarjeta a lo
 * ancho cada [interval] productos.
 *
 * Qué va en cada espacio, en orden:
 * 1. Un producto **Destacado** pagado por un negocio local ([setFeatured]); cada uno sale una sola
 *    vez por carga y se salta si el mismo producto ya está a 2 posiciones o menos en la lista normal.
 * 2. Si no quedan destacados, un anuncio nativo de AdMob (relleno).
 * 3. Si tampoco hay anuncio, no se deja hueco: la lista sigue con productos.
 *
 * Nunca en la primera posición ni al final de la lista.
 *
 * El adaptador interno debe tener ids estables: las filas se comparan por id con DiffUtil, así los
 * cambios de la lista de productos (carga progresiva, filtros) se reflejan sin recargar todo.
 */
class SponsoredGridAdapter(
    private val inner: RecyclerView.Adapter<RecyclerView.ViewHolder>,
    /** Producto de la posición interna (para no repetir un destacado junto a su copia orgánica). */
    private val innerProductAt: (Int) -> MarketplaceProduct?,
    private val featuredPriceText: (Context, MarketplaceProduct) -> CharSequence,
    private val onFeaturedClick: (MarketplaceProduct) -> Unit,
    /** Chip de entrega de la tienda (texto, estilo neutro) o null si no tiene; igual que la tarjeta normal. */
    private val featuredDeliveryTag: (MarketplaceProduct) -> Pair<String, Boolean>? = { null },
    /** Se llama cuando una tarjeta Destacado entra en pantalla (la métrica deduplica por carga). */
    private val onFeaturedShown: (MarketplaceProduct) -> Unit = {},
    private var interval: Int = DEFAULT_INTERVAL
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    private sealed class Row(val id: Long) {
        class Item(id: Long, val innerPos: Int) : Row(id)
        class Featured(id: Long, val product: MarketplaceProduct) : Row(id)
        class Ad(id: Long, val ad: NativeAd) : Row(id)
    }

    private var rows: List<Row> = emptyList()
    private var adLoader: MarketplaceNativeAdLoader? = null
    private var featured: List<MarketplaceProduct> = emptyList()
    private val featuredIds = HashMap<String, Long>()
    private var nextFeaturedId = 1L
    /**
     * Separación de los anuncios AdMob para esta sesión: el primero tras 14–16 productos y los
     * siguientes cada 14–16. Se sortea una vez para que las posiciones no salten al reconstruir.
     */
    private val adGaps: IntArray = java.util.Random().let { r ->
        IntArray(MarketplaceNativeAdLoader.MAX_ADS) { AD_GAP_MIN + r.nextInt(AD_GAP_MAX - AD_GAP_MIN + 1) }
    }

    init {
        require(inner.hasStableIds()) { "El adaptador interno necesita ids estables" }
        setHasStableIds(true)
        inner.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onChanged() {
                rebuild(fullReset = true)
            }

            override fun onItemRangeChanged(positionStart: Int, itemCount: Int) {
                onItemRangeChanged(positionStart, itemCount, null)
            }

            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                rebuild(fullReset = false)
                // Las posiciones de un lote de DiffUtil son intermedias y no se pueden traducir con
                // seguridad: se re-vincula todo (RecyclerView solo redibuja las filas visibles).
                if (rows.isNotEmpty()) notifyItemRangeChanged(0, rows.size, payload)
            }

            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = rebuild(false)
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = rebuild(false)
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = rebuild(false)
        })
        rebuild(fullReset = true)
    }

    /** Activa el relleno con AdMob. Sin esto los espacios sin destacado quedan fuera. */
    fun attachAdLoader(loader: MarketplaceNativeAdLoader) {
        adLoader = loader
        rebuild(fullReset = false)
    }

    /** Destacados vigentes para este comprador, ya ordenados por prioridad. */
    fun setFeatured(products: List<MarketplaceProduct>) {
        if (products == featured) return
        featured = products
        rebuild(fullReset = false)
    }

    /** Cambia cada cuántos productos va un espacio (Remote Config). */
    fun setInterval(value: Int) {
        val v = value.coerceIn(MIN_INTERVAL, MAX_INTERVAL)
        if (v == interval) return
        interval = v
        rebuild(fullReset = false)
    }

    /** Lo llama el cargador cuando llega un anuncio nuevo. */
    fun onAdsChanged() = rebuild(fullReset = false)

    /** Al destruir la vista: quita los anuncios de la lista y los libera. */
    fun release() {
        val loader = adLoader ?: return
        adLoader = null
        rebuild(fullReset = false)
        loader.release()
    }

    private fun keyOf(p: MarketplaceProduct) = "${p.storeId}|${p.id}"

    /** El producto aparece en la lista normal a [NEAR_DISTANCE] posiciones o menos del espacio. */
    private fun isNearOrganic(key: String, slotAfterInner: Int, n: Int): Boolean {
        val from = (slotAfterInner - NEAR_DISTANCE + 1).coerceAtLeast(0)
        val to = (slotAfterInner + NEAR_DISTANCE).coerceAtMost(n - 1)
        for (i in from..to) {
            val p = innerProductAt(i) ?: continue
            if (keyOf(p) == key) return true
        }
        return false
    }

    private fun rebuild(fullReset: Boolean) {
        val loader = adLoader
        val expired = loader?.takeExpired().orEmpty()

        val n = inner.itemCount
        val next = ArrayList<Row>(n + n / interval + 1)
        val pendingFeatured = featured.toMutableList()
        var adSlot = 0
        var nextAdAt = adGaps[0]
        for (i in 0 until n) {
            next.add(Row.Item(inner.getItemId(i), i))
            val shown = i + 1
            if (shown >= n) continue // nunca al final de la lista

            // Destacados (pagados): cada `interval` productos, como antes.
            var placedFeatured = false
            if (shown % interval == 0) {
                val pick = pendingFeatured.indexOfFirst { !isNearOrganic(keyOf(it), i, n) }
                if (pick >= 0) {
                    val product = pendingFeatured.removeAt(pick)
                    val id = featuredIds.getOrPut(keyOf(product)) { nextFeaturedId++ }
                    next.add(Row.Featured(FEATURED_ID_BASE - id, product))
                    placedFeatured = true
                }
            }

            // AdMob: cada 14–16 productos, máximo MAX_ADS por sesión. Si en ese punto cae un
            // destacado, el anuncio se corre al siguiente producto (nunca dos espacios pegados).
            if (adSlot >= adGaps.size || shown < nextAdAt || placedFeatured) continue
            val entry = loader?.entryAt(adSlot)
            if (entry != null) next.add(Row.Ad(AD_ID_BASE - entry.id, entry.ad))
            adSlot++
            if (adSlot < adGaps.size) nextAdAt = shown + adGaps[adSlot]
        }

        val oldIds = rows.map { it.id }
        val newIds = next.map { it.id }
        val oldRows = rows
        rows = next

        if (fullReset) {
            notifyDataSetChanged()
        } else if (oldIds != newIds) {
            DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = oldIds.size
                override fun getNewListSize() = newIds.size
                override fun areItemsTheSame(oldPos: Int, newPos: Int) = oldIds[oldPos] == newIds[newPos]
                override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean {
                    val o = oldRows[oldPos]
                    val nw = next[newPos]
                    return if (o is Row.Featured && nw is Row.Featured) o.product == nw.product else true
                }
            }, false).dispatchUpdatesTo(this)
        }

        expired.forEach { it.destroy() }
        loader?.request(adSlot)
    }

    override fun getItemCount(): Int = rows.size

    override fun getItemId(position: Int): Long = rows[position].id

    override fun getItemViewType(position: Int): Int = when (val row = rows[position]) {
        is Row.Item -> inner.getItemViewType(row.innerPos)
        is Row.Featured -> VIEW_TYPE_FEATURED
        is Row.Ad -> VIEW_TYPE_NATIVE_AD
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_NATIVE_AD -> NativeAdHolder(ItemMarketplaceNativeAdBinding.inflate(inflater, parent, false))
            VIEW_TYPE_FEATURED -> FeaturedHolder(ItemMarketplaceFeaturedBinding.inflate(inflater, parent, false))
            else -> inner.onCreateViewHolder(parent, viewType)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is Row.Item -> inner.onBindViewHolder(holder, row.innerPos)
            is Row.Featured -> (holder as? FeaturedHolder)?.bind(row.product)
            is Row.Ad -> (holder as? NativeAdHolder)?.bind(row.ad)
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        val row = rows[position]
        if (row is Row.Item && payloads.isNotEmpty()) {
            inner.onBindViewHolder(holder, row.innerPos, payloads)
        } else {
            onBindViewHolder(holder, position)
        }
    }

    private fun isOwn(holder: RecyclerView.ViewHolder) = holder is NativeAdHolder || holder is FeaturedHolder

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is FeaturedHolder) {
            runCatching { Glide.with(holder.b.ivFeaturedPhoto).clear(holder.b.ivFeaturedPhoto) }
            return
        }
        if (isOwn(holder)) return
        inner.onViewRecycled(holder)
    }

    override fun onFailedToRecycleView(holder: RecyclerView.ViewHolder): Boolean =
        if (isOwn(holder)) false else inner.onFailedToRecycleView(holder)

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        if (isOwn(holder)) {
            (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = true
            if (holder is FeaturedHolder) holder.product?.let(onFeaturedShown)
            return
        }
        inner.onViewAttachedToWindow(holder)
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        if (isOwn(holder)) return
        inner.onViewDetachedFromWindow(holder)
    }

    private inner class FeaturedHolder(val b: ItemMarketplaceFeaturedBinding) : RecyclerView.ViewHolder(b.root) {
        var product: MarketplaceProduct? = null
        fun bind(p: MarketplaceProduct) {
            product = p
            (itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = true
            val ctx = itemView.context
            b.tvFeaturedName.text = p.name
            b.tvFeaturedPrice.text = featuredPriceText(ctx, p)
            b.tvFeaturedStore.text = p.storeName
            b.tvFeaturedStore.visibility = if (p.storeName.isBlank()) View.GONE else View.VISIBLE
            b.ivFeaturedStoreVerified.visibility = if (p.isStoreVerified) View.VISIBLE else View.GONE

            val tag = featuredDeliveryTag(p)
            if (tag == null) {
                b.tvFeaturedDeliveryTag.visibility = View.GONE
            } else {
                val (label, neutral) = tag
                b.tvFeaturedDeliveryTag.visibility = View.VISIBLE
                b.tvFeaturedDeliveryTag.text = label
                b.tvFeaturedDeliveryTag.setBackgroundResource(
                    if (neutral) R.drawable.bg_pill_slate_light else R.drawable.bg_pill_emerald_light
                )
                b.tvFeaturedDeliveryTag.setTextColor(
                    ContextCompat.getColor(ctx, if (neutral) R.color.slate_600 else R.color.emerald_700)
                )
            }

            // Esquinas de 12dp en la foto, a juego con el borde de la tarjeta.
            val radius = 12f * ctx.resources.displayMetrics.density
            if (b.ivFeaturedPhoto.shapeAppearanceModel.topLeftCornerSize.getCornerSize(android.graphics.RectF()) != radius) {
                b.ivFeaturedPhoto.shapeAppearanceModel = ShapeAppearanceModel.builder().setAllCornerSizes(radius).build()
            }
            val photo = p.resolvedPhotoUrls().firstOrNull() ?: p.photoUrl
            Glide.with(b.ivFeaturedPhoto)
                .load(photo)
                .placeholder(R.drawable.gomezmart_icon)
                .error(R.drawable.gomezmart_icon)
                .centerCrop()
                .into(b.ivFeaturedPhoto)
            b.cardFeatured.setOnClickListener { onFeaturedClick(p) }
        }
    }

    private class NativeAdHolder(val b: ItemMarketplaceNativeAdBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(ad: NativeAd) {
            // Ocupa las 2 columnas de la grilla escalonada.
            (itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = true

            val view = b.nativeAdView
            view.headlineView = b.tvAdHeadline
            view.bodyView = b.tvAdBody
            view.callToActionView = b.btnAdCta
            view.iconView = b.ivAdIcon
            view.advertiserView = b.tvAdAdvertiser
            view.mediaView = b.adMedia

            b.tvAdHeadline.text = ad.headline
            b.tvAdBody.text = ad.body
            b.tvAdBody.visibility = if (ad.body.isNullOrBlank()) View.GONE else View.VISIBLE
            b.btnAdCta.text = ad.callToAction
            b.btnAdCta.visibility = if (ad.callToAction.isNullOrBlank()) View.INVISIBLE else View.VISIBLE
            b.tvAdAdvertiser.text = ad.advertiser
            b.tvAdAdvertiser.visibility = if (ad.advertiser.isNullOrBlank()) View.INVISIBLE else View.VISIBLE
            val icon = ad.icon?.drawable
            b.ivAdIcon.setImageDrawable(icon)
            b.ivAdIcon.visibility = if (icon == null) View.GONE else View.VISIBLE
            b.adMedia.mediaContent = ad.mediaContent

            view.setNativeAd(ad)
        }
    }

    companion object {
        /** Un destacado cada 8 productos (4 filas de la grilla de 2 columnas); AdMob va aparte (14–16). */
        const val DEFAULT_INTERVAL = 8
        const val MIN_INTERVAL = 4
        const val MAX_INTERVAL = 50
        private const val AD_GAP_MIN = 14
        private const val AD_GAP_MAX = 16
        /** Un destacado no sale si su copia normal está a esta distancia o menos. */
        private const val NEAR_DISTANCE = 2
        private const val VIEW_TYPE_NATIVE_AD = 0x5AD0
        private const val VIEW_TYPE_FEATURED = 0x5AD1
        private const val AD_ID_BASE = -1_000_000L
        private const val FEATURED_ID_BASE = -1_000_000_000L
    }
}
