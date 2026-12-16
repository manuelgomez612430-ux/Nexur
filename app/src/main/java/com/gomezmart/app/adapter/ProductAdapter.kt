package com.gomezmart.app.adapter

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.gomezmart.app.R
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.databinding.ItemProductoBinding
import com.gomezmart.app.inventory.InventoryInsights
import com.gomezmart.app.inventory.InventoryLabels
import com.gomezmart.app.util.MarketplaceVisibilityChecker
import com.gomezmart.app.util.ProductMarketplacePolicy
import com.gomezmart.app.util.tr

/**
 * Lista del Inventario. Cada fila muestra foto, nombre, categoría · ubicación, una insignia con
 * el estado del stock (de [InventoryInsights]), el estado real en el Mercado, precio, ganancia % y ±.
 * Tocar abre la ficha; mantener presionado entra a selección múltiple.
 */
class ProductAdapter(
    private val onEdit: (ProductEntity) -> Unit,
    private val onViewLabel: (ProductEntity) -> Unit,
    private val onStockQuickChange: (ProductEntity, Int) -> Unit,
    private val onSelectionChanged: ((Int) -> Unit)? = null
) : RecyclerView.Adapter<ProductAdapter.ViewHolder>() {

    private val selectedIds = mutableSetOf<String>()
    private var isMultiSelectMode = false
    private var businessType: String = "PRODUCTS"
    private var insights: Map<String, InventoryInsights.ProductInsight> = emptyMap()

    fun setBusinessType(type: String) {
        this.businessType = type
        notifyItemRangeChanged(0, itemCount)
    }

    /** Lo que de verdad está en el Mercado (null = desconocido: sin red o sin cuenta). */
    private var marketVisibility: MarketplaceVisibilityChecker.State? = null

    fun setMarketplaceVisibility(state: MarketplaceVisibilityChecker.State?) {
        if (marketVisibility == state) return
        marketVisibility = state
        notifyItemRangeChanged(0, itemCount)
    }

    private val differCallback = object : DiffUtil.ItemCallback<ProductEntity>() {
        override fun areItemsTheSame(oldItem: ProductEntity, newItem: ProductEntity) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: ProductEntity, newItem: ProductEntity): Boolean =
            oldItem == newItem
    }

    private val differ = androidx.recyclerview.widget.AsyncListDiffer(this, differCallback)

    class ViewHolder(val binding: ItemProductoBinding) : RecyclerView.ViewHolder(binding.root)

    fun setMultiSelectMode(enabled: Boolean) {
        if (this.isMultiSelectMode == enabled) return
        this.isMultiSelectMode = enabled
        if (!enabled) selectedIds.clear()
        notifyItemRangeChanged(0, itemCount)
    }

    fun getSelectedItems(): List<ProductEntity> = differ.currentList.filter { selectedIds.contains(it.id) }

    fun toggleSelection(productId: String, position: Int) {
        if (selectedIds.contains(productId)) selectedIds.remove(productId) else selectedIds.add(productId)
        if (position != RecyclerView.NO_POSITION) notifyItemChanged(position, "SELECTION")
        onSelectionChanged?.invoke(selectedIds.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ItemProductoBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) = onBindViewHolder(holder, position, emptyList())

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: List<Any>) {
        val currentItems = differ.currentList
        if (position < 0 || position >= currentItems.size) return
        val item = currentItems[position]

        if (payloads.isNotEmpty() && payloads.all { it == "SELECTION" }) {
            holder.binding.cbProdSelected.isChecked = selectedIds.contains(item.id)
            holder.binding.cardProductoRoot.strokeColor = if (selectedIds.contains(item.id)) InventoryLabels.C.PURPLE else InventoryLabels.C.STROKE
            return
        }

        with(holder.binding) {
            val context = root.context
            val d = context.resources.displayMetrics.density

            // 1. Foto (si la portada no está, la primera foto extra disponible)
            val imageSource: Any? = com.gomezmart.app.util.ProductCardVisualHelper
                .resolveModel(item.photoPath, item.photoUrl)
                ?: runCatching {
                    ProductMarketplacePolicy.readSlots(item).asSequence()
                        .mapNotNull { com.gomezmart.app.util.ProductCardVisualHelper.resolveModel(it.path, it.url) }
                        .firstOrNull()
                }.getOrNull()
            if (imageSource != null) {
                Glide.with(context)
                    .load(imageSource)
                    .override(200, 200)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .placeholder(android.R.drawable.ic_menu_gallery)
                    .error(android.R.drawable.ic_menu_camera)
                    .transform(CenterCrop())
                    .into(ivProdItemPhoto)
                ivProdItemPhoto.alpha = 1.0f
                ivProdItemPhoto.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            } else {
                Glide.with(context).clear(ivProdItemPhoto)
                ivProdItemPhoto.setImageResource(android.R.drawable.ic_menu_camera)
                ivProdItemPhoto.scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
                ivProdItemPhoto.alpha = 0.3f
            }

            // 2. Nombre y detalle
            tvProdItemNombre.text = item.nombre.ifBlank { "Producto sin nombre" }
            tvProdItemSubtitle.text = InventoryLabels.subtitle(item)

            // 3. Estado del stock
            val ins = insights[item.id]
            val isServices = businessType == "SERVICES"
            if (ins != null && !isServices) {
                val (fg, bg) = InventoryLabels.statusColors(ins.status)
                tvProdItemStatusBadge.visibility = View.VISIBLE
                tvProdItemStatusBadge.text = InventoryInsights.badgeText(ins)
                tvProdItemStatusBadge.setTextColor(fg)
                tvProdItemStatusBadge.background = GradientDrawable().apply { setColor(bg); cornerRadius = 6 * d }
            } else if (!isServices) {
                tvProdItemStatusBadge.visibility = View.VISIBLE
                tvProdItemStatusBadge.text = if (item.stock <= 0) "Agotado" else "${item.stock} en stock"
                tvProdItemStatusBadge.setTextColor(Color.parseColor("#374151"))
                tvProdItemStatusBadge.setBackgroundResource(R.drawable.bg_inv_badge)
            } else {
                tvProdItemStatusBadge.visibility = View.GONE
            }

            // 4. Estado en el Mercado
            bindMarketBadge(holder.binding, item)

            // 5. Precio, ganancia y ±
            tvProdItemPrecioVenta.text = com.gomezmart.app.util.CurrencyManager.format(item.precioVenta, context)
            val margin = InventoryLabels.marginLabel(ins?.marginPct ?: InventoryInsights.marginPct(item.precioCosto, item.precioVenta))
            if (margin != null) {
                tvProdItemMargin.visibility = View.VISIBLE
                tvProdItemMargin.text = margin.first
                tvProdItemMargin.setTextColor(margin.second)
            } else {
                tvProdItemMargin.visibility = View.GONE
            }
            layoutStockControls.visibility = if (isServices || isMultiSelectMode) View.GONE else View.VISIBLE
            btnProdItemMinus.alpha = if (item.stock > 0) 1f else 0.4f
            btnProdItemPlus.setOnClickListener { onStockQuickChange(item, 1) }
            btnProdItemMinus.setOnClickListener { if (item.stock > 0) onStockQuickChange(item, -1) }

            // --- Selección ---
            val selected = selectedIds.contains(item.id)
            cbProdSelected.visibility = if (isMultiSelectMode) View.VISIBLE else View.GONE
            cbProdSelected.isChecked = selected
            cardProductoRoot.strokeColor = if (selected) InventoryLabels.C.PURPLE else InventoryLabels.C.STROKE

            root.setOnClickListener {
                if (isMultiSelectMode) toggleSelection(item.id, holder.adapterPosition) else onViewLabel(item)
            }
            root.setOnLongClickListener {
                if (!isMultiSelectMode) {
                    onSelectionChanged?.invoke(-1)
                    toggleSelection(item.id, holder.adapterPosition)
                } else {
                    onEdit(item)
                }
                true
            }
        }
    }

    /** Etiqueta pequeña del estado real en el Mercado, con explicación al tocar cuando no se ve. */
    private fun bindMarketBadge(b: ItemProductoBinding, item: ProductEntity) {
        val context = b.root.context
        val amber = context.getColor(R.color.amber_700)
        val green = InventoryLabels.C.GREEN
        val muted = InventoryLabels.C.MUTED
        val eligibility = ProductMarketplacePolicy.evaluateEntity(item)
        val pendingPhotos = runCatching {
            ProductMarketplacePolicy.countPendingLocalPhotos(ProductMarketplacePolicy.readSlots(item)) { path -> java.io.File(path).exists() }
        }.getOrDefault(0)
        val pendingLabel = if (pendingPhotos == 1) "1 foto sin subir" else "$pendingPhotos fotos sin subir"
        val visibility = marketVisibility
        var explanation: Pair<String, String>? = null
        val (text, color) = when (eligibility.publishState) {
            ProductMarketplacePolicy.InventoryPublishState.PUBLISHED_MARKETPLACE -> when {
                visibility != null && !visibility.storeOnline -> {
                    explanation = "Tu tienda no está en línea" to
                        "Este producto está listo, pero los compradores no lo ven porque tu tienda está apagada o sin nombre.\n\n" +
                        "Cómo arreglarlo: ve a Ajustes del negocio, ponle nombre a tu tienda y activa \"Tienda en línea\"."
                    "⚠ Tienda apagada" to amber
                }
                visibility != null && item.id !in visibility.indexedProductIds -> {
                    explanation = "Publicando en el Mercado" to
                        (if (pendingPhotos > 0) "Tiene $pendingLabel: los compradores no pueden ver fotos que solo están en tu teléfono. Se suben solas cuando hay internet.\n\n" else
                            "El producto cumple todo y se está publicando. Normalmente tarda unos segundos; este aviso cambia solo a \"Mercado\" cuando ya lo ven los compradores.\n\n") +
                        "Si sigue así varios minutos: conéctate a internet, ábrelo y toca Guardar."
                    (if (pendingPhotos > 0) "⏳ Publicando · $pendingLabel" else "⏳ Publicando…") to amber
                }
                pendingPhotos > 0 -> "● Mercado · $pendingLabel" to amber
                else -> "● Mercado" to green
            }
            ProductMarketplacePolicy.InventoryPublishState.INTERNAL_ONLY -> "○ Solo interno" to muted
            ProductMarketplacePolicy.InventoryPublishState.INCOMPLETE_FOR_MARKETPLACE -> {
                val missing = MarketplaceVisibilityChecker.missingRequirements(eligibility)
                explanation = "No visible en el Mercado" to
                    (if (missing.isNotEmpty()) "Para que los compradores lo vean le falta: ${missing.joinToString(", ")}.\n\n"
                    else "Le faltan datos para publicarse.\n\n") +
                    (if (!eligibility.hasValidPhoto && pendingPhotos > 0) "Tiene $pendingLabel: conéctate a internet para que se suban.\n\n" else "") +
                    "Cómo arreglarlo: ábrelo, completa lo que falta y toca Guardar."
                when {
                    !eligibility.hasValidPhoto && pendingPhotos > 0 -> "⏳ $pendingLabel"
                    !eligibility.hasValidPhoto -> "◐ Falta foto"
                    else -> "◐ Por completar"
                } to amber
            }
        }
        b.tvProdItemMarketBadge.text = text
        b.tvProdItemMarketBadge.setTextColor(color)
        val exp = explanation
        if (exp != null) {
            b.tvProdItemMarketBadge.setOnClickListener {
                android.app.AlertDialog.Builder(context)
                    .setTitle(exp.first)
                    .setMessage(exp.second)
                    .setPositiveButton(tr(R.string.c_abrir_producto)) { _, _ -> onEdit(item) }
                    .setNegativeButton(tr(R.string.c_cerrar), null)
                    .show()
            }
        } else {
            b.tvProdItemMarketBadge.setOnClickListener(null)
            b.tvProdItemMarketBadge.isClickable = false
        }
    }

    override fun getItemCount() = differ.currentList.size

    fun currentList(): List<ProductEntity> = differ.currentList

    /** Cambia la lista; si cambiaron los cálculos (estado, ventas) se repintan todas las filas. */
    fun updateList(newList: List<ProductEntity>, newInsights: Map<String, InventoryInsights.ProductInsight> = insights) {
        val insightsChanged = newInsights != insights
        insights = newInsights
        differ.submitList(newList) {
            if (insightsChanged) notifyItemRangeChanged(0, itemCount)
        }
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        Glide.with(holder.binding.ivProdItemPhoto.context).clear(holder.binding.ivProdItemPhoto)
    }
}
