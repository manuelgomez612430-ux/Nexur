package com.gomezmart.app.ads

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.gomezmart.app.databinding.ItemMarketplaceNativeAdBinding
import com.google.android.gms.ads.nativead.NativeAd

/**
 * "Espacio patrocinado" del Mercado: envuelve el adaptador de productos y mete una tarjeta a lo
 * ancho cada [interval] productos.
 *
 * Reglas:
 * - Nunca en la primera posición ni al final de la lista (siempre entre productos).
 * - Si no hay nada que mostrar en un espacio, no se deja hueco: la lista sigue con productos.
 * - Hoy el espacio se llena con un anuncio nativo de AdMob (relleno). Los destacados pagados por
 *   negocios locales tendrán prioridad sobre el anuncio en cuanto se definan.
 *
 * El adaptador interno debe tener ids estables: las filas se comparan por id con DiffUtil, así los
 * cambios de la lista de productos (carga progresiva, filtros) se reflejan sin recargar todo.
 */
class SponsoredGridAdapter(
    private val inner: RecyclerView.Adapter<RecyclerView.ViewHolder>,
    private val interval: Int = DEFAULT_INTERVAL
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    /** Id de fila; para los anuncios se usan ids negativos (los productos son positivos). */
    private var rowIds = LongArray(0)
    /** >= 0: posición en el adaptador interno. < 0: -(espacio + 1). */
    private var rowTargets = IntArray(0)

    private var adLoader: MarketplaceNativeAdLoader? = null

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
                if (rowIds.isNotEmpty()) notifyItemRangeChanged(0, rowIds.size, payload)
            }

            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = rebuild(false)
            override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = rebuild(false)
            override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) = rebuild(false)
        })
        rebuild(fullReset = true)
    }

    /** Activa el relleno con AdMob. Sin esto el adaptador solo muestra productos. */
    fun attachAdLoader(loader: MarketplaceNativeAdLoader) {
        adLoader = loader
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

    private fun rebuild(fullReset: Boolean) {
        val loader = adLoader
        val expired = loader?.takeExpired().orEmpty()

        val n = inner.itemCount
        val ids = ArrayList<Long>(n + n / interval + 1)
        val targets = ArrayList<Int>(n + n / interval + 1)
        var slot = 0
        for (i in 0 until n) {
            ids.add(inner.getItemId(i))
            targets.add(i)
            val shown = i + 1
            // Después de cada bloque de `interval` productos, y solo si vienen más productos detrás.
            if (shown % interval == 0 && shown < n) {
                val entry = loader?.entryAt(slot)
                if (entry != null) {
                    ids.add(AD_ID_BASE - entry.id)
                    targets.add(-(slot + 1))
                }
                slot++
            }
        }

        val oldIds = rowIds
        val newIds = ids.toLongArray()
        rowIds = newIds
        rowTargets = targets.toIntArray()

        if (fullReset) {
            notifyDataSetChanged()
        } else if (!oldIds.contentEquals(newIds)) {
            DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize() = oldIds.size
                override fun getNewListSize() = newIds.size
                override fun areItemsTheSame(oldPos: Int, newPos: Int) = oldIds[oldPos] == newIds[newPos]
                override fun areContentsTheSame(oldPos: Int, newPos: Int) = true
            }, false).dispatchUpdatesTo(this)
        }

        expired.forEach { it.destroy() }
        loader?.request(slot)
    }

    override fun getItemCount(): Int = rowIds.size

    override fun getItemId(position: Int): Long = rowIds[position]

    override fun getItemViewType(position: Int): Int {
        val target = rowTargets[position]
        return if (target < 0) VIEW_TYPE_NATIVE_AD else inner.getItemViewType(target)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == VIEW_TYPE_NATIVE_AD) {
            return NativeAdHolder(ItemMarketplaceNativeAdBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }
        return inner.onCreateViewHolder(parent, viewType)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val target = rowTargets[position]
        if (holder is NativeAdHolder) {
            val ad = adLoader?.entryAt(-target - 1)?.ad ?: return
            holder.bind(ad)
            return
        }
        inner.onBindViewHolder(holder, target)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int, payloads: MutableList<Any>) {
        val target = rowTargets[position]
        if (holder is NativeAdHolder || payloads.isEmpty()) {
            onBindViewHolder(holder, position)
            return
        }
        inner.onBindViewHolder(holder, target, payloads)
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        if (holder is NativeAdHolder) return
        inner.onViewRecycled(holder)
    }

    override fun onFailedToRecycleView(holder: RecyclerView.ViewHolder): Boolean =
        if (holder is NativeAdHolder) false else inner.onFailedToRecycleView(holder)

    override fun onViewAttachedToWindow(holder: RecyclerView.ViewHolder) {
        if (holder is NativeAdHolder) {
            (holder.itemView.layoutParams as? StaggeredGridLayoutManager.LayoutParams)?.isFullSpan = true
            return
        }
        inner.onViewAttachedToWindow(holder)
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        if (holder is NativeAdHolder) return
        inner.onViewDetachedFromWindow(holder)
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
        /** Un espacio patrocinado cada 8 productos (4 filas de la grilla de 2 columnas). */
        const val DEFAULT_INTERVAL = 8
        private const val VIEW_TYPE_NATIVE_AD = 0x5AD0
        private const val AD_ID_BASE = -1_000_000L
    }
}
