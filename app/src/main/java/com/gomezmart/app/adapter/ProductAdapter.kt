package com.gomezmart.app.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.gomezmart.app.R
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.databinding.ItemProductoBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ProductAdapter(
    private val onEdit: (ProductEntity) -> Unit,
    private val onViewLabel: (ProductEntity) -> Unit,
    private val onStockQuickChange: (ProductEntity, Int) -> Unit,
    private val onSelectionChanged: ((Int) -> Unit)? = null
) : RecyclerView.Adapter<ProductAdapter.ViewHolder>() {

    private val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
    private val selectedIds = mutableSetOf<String>()
    private var isMultiSelectMode = false
    private var businessType: String = "PRODUCTS"

    fun setBusinessType(type: String) {
        this.businessType = type
        notifyItemRangeChanged(0, itemCount)
    }

    /** Lo que de verdad está en el Mercado (null = desconocido: sin red o sin cuenta). */
    private var marketVisibility: com.gomezmart.app.util.MarketplaceVisibilityChecker.State? = null

    fun setMarketplaceVisibility(state: com.gomezmart.app.util.MarketplaceVisibilityChecker.State?) {
        if (marketVisibility == state) return
        marketVisibility = state
        notifyItemRangeChanged(0, itemCount)
    }

    private val differCallback = object : DiffUtil.ItemCallback<ProductEntity>() {
        override fun areItemsTheSame(oldItem: ProductEntity, newItem: ProductEntity) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: ProductEntity, newItem: ProductEntity): Boolean {
            return oldItem.id == newItem.id && 
                   (oldItem.nombre ?: "") == (newItem.nombre ?: "") &&
                   oldItem.stock == newItem.stock &&
                   oldItem.precioVenta == newItem.precioVenta &&
                   (oldItem.categoria ?: "") == (newItem.categoria ?: "") &&
                   (oldItem.photoPath ?: "") == (newItem.photoPath ?: "") &&
                   (oldItem.photoUrl ?: "") == (newItem.photoUrl ?: "") &&
                   oldItem.extraPhotoUrls == newItem.extraPhotoUrls &&
                   oldItem.extraPhotoPaths == newItem.extraPhotoPaths &&
                   oldItem.publishToMarketplace == newItem.publishToMarketplace
        }
        override fun getChangePayload(oldItem: ProductEntity, newItem: ProductEntity): Any? {
            return if (oldItem.stock != newItem.stock) "STOCK" else null
        }
    }
    
    private val differ = androidx.recyclerview.widget.AsyncListDiffer(this, differCallback)

    class ViewHolder(val binding: ItemProductoBinding) : RecyclerView.ViewHolder(binding.root)

    fun setMultiSelectMode(enabled: Boolean) {
        if (this.isMultiSelectMode == enabled) return
        this.isMultiSelectMode = enabled
        if (!enabled) selectedIds.clear()
        notifyItemRangeChanged(0, itemCount)
    }

    fun getSelectedItems(): List<ProductEntity> {
        return differ.currentList.filter { selectedIds.contains(it.id) }
    }

    fun toggleSelection(productId: String, position: Int) {
        if (selectedIds.contains(productId)) {
            selectedIds.remove(productId)
        } else {
            selectedIds.add(productId)
        }
        notifyItemChanged(position, "SELECTION")
        onSelectionChanged?.invoke(selectedIds.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemProductoBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        onBindViewHolder(holder, position, emptyList())
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: List<Any>) {
        val currentItems = differ.currentList
        if (position < 0 || position >= currentItems.size) return
        val item = currentItems[position]
        
        if (payloads.isNotEmpty()) {
            for (payload in payloads) {
                if (payload == "STOCK") {
                    holder.binding.tvProdItemStock.text = item.stock.toString()
                    updateStockVisuals(holder.binding, item.stock)
                }
                if (payload == "SELECTION") {
                    holder.binding.cbProdSelected.isChecked = selectedIds.contains(item.id)
                }
            }
            return
        }

        with(holder.binding) {
            val context = root.context
            
            // 1. Miniatura 1:1 de la portada (archivo local, content://, URL o data URI)
            // Si la portada no está disponible (archivo local borrado y sin URL), usar la primera
            // foto extra que sí lo esté: el producto puede seguir en el Mercado gracias a ella.
            val imageSource: Any? = com.gomezmart.app.util.ProductCardVisualHelper
                .resolveModel(item.photoPath, item.photoUrl)
                ?: runCatching {
                    com.gomezmart.app.util.ProductMarketplacePolicy.readSlots(item).asSequence()
                        .mapNotNull { com.gomezmart.app.util.ProductCardVisualHelper.resolveModel(it.path, it.url) }
                        .firstOrNull()
                }.getOrNull()

            // Badge de publicación: 🌐 En Mercado · 📦 Solo interno · ⚠️ Falta foto / Por completar
            val eligibility = com.gomezmart.app.util.ProductMarketplacePolicy.evaluateEntity(item)
            // Fotos que están en el teléfono pero no en la nube: los compradores no las ven.
            val pendingPhotos = runCatching {
                com.gomezmart.app.util.ProductMarketplacePolicy.countPendingLocalPhotos(
                    com.gomezmart.app.util.ProductMarketplacePolicy.readSlots(item)
                ) { path -> java.io.File(path).exists() }
            }.getOrDefault(0)
            val pendingLabel = if (pendingPhotos == 1) "1 foto sin subir" else "$pendingPhotos fotos sin subir"
            val visibility = marketVisibility
            var badgeExplanation: Pair<String, String>? = null
            when (eligibility.publishState) {
                com.gomezmart.app.util.ProductMarketplacePolicy.InventoryPublishState.PUBLISHED_MARKETPLACE -> {
                    if (visibility != null && !visibility.storeOnline) {
                        tvProdItemMarketBadge.text = "⚠️ No visible: tienda apagada"
                        tvProdItemMarketBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                        tvProdItemMarketBadge.setTextColor(context.getColor(R.color.amber_700))
                        badgeExplanation = "Tu tienda no está en línea" to
                            "Este producto está listo, pero los compradores no lo ven porque tu tienda está apagada o sin nombre.\n\n" +
                            "Cómo arreglarlo: ve a Ajustes del negocio, ponle nombre a tu tienda y activa \"Tienda en línea\"."
                    } else if (visibility != null && item.id !in visibility.indexedProductIds) {
                        tvProdItemMarketBadge.text = if (pendingPhotos > 0) "⏳ Publicando… · $pendingLabel" else "⏳ Publicando en el Mercado…"
                        tvProdItemMarketBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                        tvProdItemMarketBadge.setTextColor(context.getColor(R.color.amber_700))
                        badgeExplanation = "Publicando en el Mercado" to
                            (if (pendingPhotos > 0) "Tiene $pendingLabel: los compradores no pueden ver fotos que solo están en tu teléfono. Se suben solas cuando hay internet.\n\n" else
                                "El producto cumple todo y se está publicando. Normalmente tarda unos segundos; este aviso cambia solo a \"En Mercado\" cuando ya lo ven los compradores.\n\n") +
                            "Si sigue así varios minutos: conéctate a internet, ábrelo y toca Guardar."
                    } else if (pendingPhotos > 0) {
                        tvProdItemMarketBadge.text = "🌐 En Mercado · ⚠️ $pendingLabel"
                        tvProdItemMarketBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                        tvProdItemMarketBadge.setTextColor(context.getColor(R.color.amber_700))
                    } else {
                        tvProdItemMarketBadge.text = "🌐 En Mercado"
                        tvProdItemMarketBadge.setBackgroundResource(R.drawable.bg_pill_emerald_light)
                        tvProdItemMarketBadge.setTextColor(context.getColor(R.color.emerald_700))
                    }
                }
                com.gomezmart.app.util.ProductMarketplacePolicy.InventoryPublishState.INTERNAL_ONLY -> {
                    tvProdItemMarketBadge.text = "📦 Solo interno"
                    tvProdItemMarketBadge.setBackgroundResource(R.drawable.bg_pill_slate_light)
                    tvProdItemMarketBadge.setTextColor(context.getColor(R.color.slate_600))
                }
                com.gomezmart.app.util.ProductMarketplacePolicy.InventoryPublishState.INCOMPLETE_FOR_MARKETPLACE -> {
                    tvProdItemMarketBadge.text = when {
                        // Tiene foto en el teléfono, solo falta subirla: no es "Falta foto".
                        !eligibility.hasValidPhoto && pendingPhotos > 0 -> "⏳ $pendingLabel"
                        !eligibility.hasValidPhoto -> "⚠️ Falta foto"
                        else -> "⚠️ Por completar"
                    }
                    tvProdItemMarketBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                    tvProdItemMarketBadge.setTextColor(context.getColor(R.color.amber_700))
                    val missing = com.gomezmart.app.util.MarketplaceVisibilityChecker.missingRequirements(eligibility)
                    badgeExplanation = "No visible en el Mercado" to
                        (if (missing.isNotEmpty()) "Para que los compradores lo vean le falta: ${missing.joinToString(", ")}.\n\n"
                        else "Le faltan datos para publicarse.\n\n") +
                        (if (!eligibility.hasValidPhoto && pendingPhotos > 0) "Tiene $pendingLabel: conéctate a internet para que se suban.\n\n" else "") +
                        "Cómo arreglarlo: ábrelo, completa lo que falta y toca Guardar."
                }
            }
            val explanation = badgeExplanation
            if (explanation != null) {
                tvProdItemMarketBadge.setOnClickListener {
                    android.app.AlertDialog.Builder(context)
                        .setTitle(explanation.first)
                        .setMessage(explanation.second)
                        .setPositiveButton("Abrir producto") { _, _ -> onEdit(item) }
                        .setNegativeButton("Cerrar", null)
                        .show()
                }
            } else {
                tvProdItemMarketBadge.setOnClickListener(null)
                tvProdItemMarketBadge.isClickable = false
            }

            if (imageSource != null) {
                Glide.with(context)
                    .load(imageSource)
                    .override(200, 200)
                    .diskCacheStrategy(DiskCacheStrategy.ALL) 
                    .placeholder(android.R.drawable.ic_menu_gallery)
                    .error(android.R.drawable.ic_menu_camera)
                    .transform(CenterCrop(), RoundedCorners(12))
                    .into(ivProdItemPhoto)
                ivProdItemPhoto.alpha = 1.0f
            } else {
                ivProdItemPhoto.setImageResource(android.R.drawable.ic_menu_camera)
                ivProdItemPhoto.alpha = 0.2f
            }

            // 2. Información Central: Solo Nombre
            tvProdItemNombre.text = item.nombre

            // 3. Stock y Precios
            if (businessType == "SERVICES") {
                layoutStockControls.visibility = View.GONE
            } else {
                layoutStockControls.visibility = View.VISIBLE
                tvProdItemStock.text = item.stock.toString()
                updateStockVisuals(this, item.stock)
            }

            tvProdItemPrecioVenta.text = com.gomezmart.app.util.CurrencyManager.format(item.precioVenta, root.context)

            // --- INTERACCIONES ---
            cbProdSelected.visibility = if (isMultiSelectMode) View.VISIBLE else View.GONE
            cbProdSelected.isChecked = selectedIds.contains(item.id)

            root.setOnClickListener {
                when {
                    isMultiSelectMode -> toggleSelection(item.id, holder.adapterPosition)
                    else -> onViewLabel(item)
                }
            }

            btnProdItemPlus.setOnClickListener { onStockQuickChange(item, 1) }
            btnProdItemMinus.setOnClickListener { if (item.stock > 0) onStockQuickChange(item, -1) }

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

    private fun updateStockVisuals(binding: ItemProductoBinding, stock: Int) {
        val context = binding.root.context
        val textColor = when {
            stock <= 0 -> R.color.red_600
            stock <= 5 -> R.color.orange_600
            else -> R.color.slate_700
        }
        binding.tvProdItemStock.setTextColor(context.getColor(textColor))
    }

    override fun getItemCount() = differ.currentList.size

    fun updateList(newList: List<ProductEntity>) {
        differ.submitList(newList)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        Glide.with(holder.binding.ivProdItemPhoto.context).clear(holder.binding.ivProdItemPhoto)
    }

    private fun getDaysDifference(timestamp: Long): Long {
        val calHoy = java.util.Calendar.getInstance()
        calHoy.set(java.util.Calendar.HOUR_OF_DAY, 0)
        calHoy.set(java.util.Calendar.MINUTE, 0)
        calHoy.set(java.util.Calendar.SECOND, 0)
        calHoy.set(java.util.Calendar.MILLISECOND, 0)

        val calItem = java.util.Calendar.getInstance()
        calItem.timeInMillis = timestamp
        calItem.set(java.util.Calendar.HOUR_OF_DAY, 0)
        calItem.set(java.util.Calendar.MINUTE, 0)
        calItem.set(java.util.Calendar.SECOND, 0)
        calItem.set(java.util.Calendar.MILLISECOND, 0)

        val diff = calHoy.timeInMillis - calItem.timeInMillis
        return diff / (1000 * 60 * 60 * 24)
    }
}

