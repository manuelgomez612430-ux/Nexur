package com.gomezmart.app.view

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.gomezmart.app.R
import com.gomezmart.app.adapter.StorePromoBannersAdapter
import com.gomezmart.app.adapter.StorefrontShowcaseAdapter
import com.gomezmart.app.data.CartManager
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.data.ProductStoreConfig
import com.gomezmart.app.data.StorePromoBanner
import com.gomezmart.app.dialog.ProductCommerceTermsDialog
import com.gomezmart.app.dialog.ProductFeaturedPickerDialog
import com.gomezmart.app.dialog.ProductStoreLogisticsDialog
import com.gomezmart.app.dialog.ProductStorePoliciesDialog
import com.gomezmart.app.dialog.StorePromoEditorDialog
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductStoreComplianceValidator
import com.gomezmart.app.util.ProductStoreScheduleHelper

/**
 * Controlador modular de los bloques comerciales exclusivos del rubro PRODUCTS
 * dentro de StoreProfileActivity (Modo Editor en vivo ↔ Modo Vista Previa / Comprador).
 */
class ProductStoreSectionController(
    private val context: Context,
    private val rootView: View,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        fun onSaveProductStoreConfig(updatedConfig: ProductStoreConfig)
        fun onSaveStorePromos(updatedPromos: List<StorePromoBanner>)
        fun onProductClicked(product: MarketplaceProduct)
        fun onQuickAddToCart(product: MarketplaceProduct)
        fun onOpenFullCatalog(initialCategory: String?)
        fun onAddNewProductRequested()
        fun onReportProductStore()
        fun onEditStoreNameRequested()
        fun onEditLogoRequested()
        fun onEditCoverRequested()
    }

    private val layoutRoot: View = rootView

    // 1. Compliance checklist (solo editor)
    private val cardCompliance: MaterialCardView = rootView.findViewById(R.id.cardProductComplianceProgress)
    private val cardComplianceIcon: MaterialCardView? = rootView.findViewById(R.id.cardProductComplianceIcon)
    private val tvComplianceSubtitle: TextView? = rootView.findViewById(R.id.tvProductComplianceSubtitle)
    private val cardComplianceBadge: MaterialCardView? = rootView.findViewById(R.id.cardProductComplianceBadge)
    private val tvComplianceBadge: TextView = rootView.findViewById(R.id.tvProductComplianceBadge)
    private val progressCompliance: LinearProgressIndicator = rootView.findViewById(R.id.progressProductCompliance)
    private val layoutComplianceItems: LinearLayout = rootView.findViewById(R.id.layoutProductComplianceItems)

    // 2. Logistics / Trust Grid
    private val tvEntitySubtitle: TextView = rootView.findViewById(R.id.tvProductEntitySubtitle)
    private val btnEditLogistics: MaterialButton = rootView.findViewById(R.id.btnEditProductLogisticsInline)
    private val layoutLogisticsEmpty: LinearLayout = rootView.findViewById(R.id.layoutProductLogisticsEmpty)
    private val layoutKpiGrid: LinearLayout = rootView.findViewById(R.id.layoutProductKpiGrid)
    private val tvKpiDelivery: TextView = rootView.findViewById(R.id.tvProductKpiDelivery)
    private val tvKpiDeliverySub: TextView = rootView.findViewById(R.id.tvProductKpiDeliverySub)
    private val tvKpiPickup: TextView = rootView.findViewById(R.id.tvProductKpiPickup)
    private val tvKpiPickupSub: TextView = rootView.findViewById(R.id.tvProductKpiPickupSub)
    private val tvKpiReturn: TextView = rootView.findViewById(R.id.tvProductKpiReturn)
    private val tvKpiReceipts: TextView = rootView.findViewById(R.id.tvProductKpiReceipts)

    // 3. Promos carousel
    private val layoutPromosSection: LinearLayout = rootView.findViewById(R.id.layoutProductPromosSection)
    private val btnAddPromo: MaterialButton = rootView.findViewById(R.id.btnAddProductPromoInline)
    private val rvPromos: RecyclerView = rootView.findViewById(R.id.rvProductPromos)
    private val tvPromosEmptyOwner: TextView = rootView.findViewById(R.id.tvProductPromosEmptyOwner)

    // 4. Showcase (máx. 5 productos)
    private val tvShowcaseSubtitle: TextView = rootView.findViewById(R.id.tvProductShowcaseSubtitle)
    private val btnPickFeatured: MaterialButton = rootView.findViewById(R.id.btnPickFeaturedProductsInline)
    private val btnAddProductQuick: MaterialButton = rootView.findViewById(R.id.btnAddProductQuickInline)
    private val tvFreeShippingBanner: TextView = rootView.findViewById(R.id.tvFreeShippingProgressBanner)
    private val hsvCategories: View = rootView.findViewById(R.id.hsvShowcaseCategories)
    private val chipGroupCategories: ChipGroup = rootView.findViewById(R.id.chipGroupShowcaseCategories)
    private val rvShowcase: RecyclerView = rootView.findViewById(R.id.rvProductShowcaseGrid)
    private val layoutShowcaseEmpty: LinearLayout = rootView.findViewById(R.id.layoutShowcaseEmptyState)
    private val tvShowcaseEmptyText: TextView = rootView.findViewById(R.id.tvShowcaseEmptyText)
    private val btnShowcaseEmptyAdd: MaterialButton = rootView.findViewById(R.id.btnShowcaseEmptyAddProduct)
    private val btnViewAllCatalog: MaterialButton = rootView.findViewById(R.id.btnShowcaseViewAllCatalog)

    // 5. Schedule & Policies
    private val btnEditPolicies: MaterialButton = rootView.findViewById(R.id.btnEditProductPoliciesInline)
    private val tvScheduleSummary: TextView = rootView.findViewById(R.id.tvProductScheduleSummary)
    private val tvReturnPolicyFull: TextView = rootView.findViewById(R.id.tvProductReturnPolicyFull)
    private val tvWarrantySummary: TextView = rootView.findViewById(R.id.tvProductWarrantySummary)

    // 6. Safety disclaimer
    private val tvDisclaimerLockedHint: TextView = rootView.findViewById(R.id.tvProductDisclaimerLockedHint)
    private val btnReportIrregularity: MaterialButton = rootView.findViewById(R.id.btnReportProductStoreIrregularity)

    private var config: ProductStoreConfig = ProductStoreConfig()
    private var promos: MutableList<StorePromoBanner> = mutableListOf()
    private var products: List<MarketplaceProduct> = emptyList()
    private var isOwner: Boolean = false
    private var isEditMode: Boolean = false
    private var isVisibleForRubro: Boolean = false
    private var currentStoreId: String = ""
    private var currentStoreName: String = ""
    private var currentStoreDesc: String = ""
    private var currentStorePhone: String = ""
    private var currentStoreAddress: String = ""
    private var currentStoreLogoUrl: String? = null
    private var currentStoreCoverUrl: String? = null
    private var selectedCategoryFilter: String = FILTER_FEATURED

    private val promosAdapter = StorePromoBannersAdapter(
        onPromoClick = { promo -> handlePromoClick(promo) },
        onEditPromo = { promo -> openPromoEditor(promo) },
        onDeletePromo = { promo -> confirmDeletePromo(promo) }
    )

    private val showcaseAdapter = StorefrontShowcaseAdapter(
        onProductClick = { product -> callbacks.onProductClicked(product) },
        onQuickAddCart = { product ->
            callbacks.onQuickAddToCart(product)
            renderFreeShippingBanner()
        },
        onTogglePinFeatured = { product -> togglePinFeatured(product) },
        onViewAllCatalogClick = {
            val cat = if (selectedCategoryFilter == FILTER_FEATURED || selectedCategoryFilter == FILTER_ALL) null else selectedCategoryFilter
            callbacks.onOpenFullCatalog(cat)
        }
    )

    companion object {
        private const val FILTER_FEATURED = "__FEATURED__"
        private const val FILTER_ALL = "__ALL__"
    }

    init {
        rvPromos.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        rvPromos.adapter = promosAdapter

        rvShowcase.layoutManager = com.gomezmart.app.util.ProductGridSpacingDecoration.staggeredTwoColumns()
        rvShowcase.adapter = showcaseAdapter

        btnEditLogistics.setOnClickListener { openLogisticsEditor() }
        layoutLogisticsEmpty.setOnClickListener { if (isEditMode) openLogisticsEditor() }
        btnAddPromo.setOnClickListener { openPromoEditor(null) }
        btnPickFeatured.setOnClickListener { openFeaturedPicker() }
        btnAddProductQuick.setOnClickListener { callbacks.onAddNewProductRequested() }
        btnShowcaseEmptyAdd.setOnClickListener { callbacks.onAddNewProductRequested() }
        btnEditPolicies.setOnClickListener { openPoliciesEditor() }
        btnViewAllCatalog.setOnClickListener {
            val cat = if (selectedCategoryFilter == FILTER_FEATURED || selectedCategoryFilter == FILTER_ALL) null else selectedCategoryFilter
            callbacks.onOpenFullCatalog(cat)
        }
        btnReportIrregularity.setOnClickListener { callbacks.onReportProductStore() }
    }

    private val tvOwnerInternalOnlyBanner: TextView? = rootView.findViewById(R.id.tvOwnerInternalOnlyBanner)

    /**
     * Muestra al dueño cuántos productos no ve el público (solo inventario o incompletos).
     */
    fun setInternalOnlyCount(count: Int) {
        val banner = tvOwnerInternalOnlyBanner ?: return
        if (count <= 0 || !isOwner) {
            banner.visibility = View.GONE
            return
        }
        banner.visibility = View.VISIBLE
        banner.text = if (count == 1) {
            "📦 Tienes 1 producto solo en inventario (el público no lo ve)"
        } else {
            "📦 Tienes $count productos solo en inventario (el público no los ve)"
        }
    }

    fun setVisible(visible: Boolean) {
        isVisibleForRubro = visible
        layoutRoot.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun updateState(
        storeId: String,
        newConfig: ProductStoreConfig,
        newPromos: List<StorePromoBanner>,
        storeProducts: List<MarketplaceProduct>,
        owner: Boolean,
        editMode: Boolean,
        storeName: String,
        storeDesc: String,
        storePhone: String,
        storeAddress: String,
        storeLogoUrl: String? = null,
        storeCoverUrl: String? = null
    ) {
        currentStoreId = storeId
        config = newConfig
        promos = newPromos.toMutableList()
        products = storeProducts
        isOwner = owner
        isEditMode = editMode
        currentStoreName = storeName
        currentStoreDesc = storeDesc
        currentStorePhone = storePhone
        currentStoreAddress = storeAddress
        currentStoreLogoUrl = storeLogoUrl
        currentStoreCoverUrl = storeCoverUrl

        if (isVisibleForRubro) {
            renderAll()
        }
    }

    fun updateProductsOnly(storeProducts: List<MarketplaceProduct>) {
        products = storeProducts
        if (isVisibleForRubro) {
            renderComplianceCard()
            renderCategoryChips()
            renderShowcaseGrid()
            renderFreeShippingBanner()
        }
    }

    fun setEditMode(owner: Boolean, editMode: Boolean) {
        isOwner = owner
        isEditMode = editMode
        if (isVisibleForRubro) {
            renderAll()
        }
    }

    fun refreshFreeShippingProgress() {
        if (isVisibleForRubro) {
            renderFreeShippingBanner()
        }
    }

    fun openLogisticsEditor() {
        ProductStoreLogisticsDialog.show(context, config) { updated ->
            config = updated
            callbacks.onSaveProductStoreConfig(updated)
            renderAll()
        }
    }

    fun openPoliciesEditor() {
        ProductStorePoliciesDialog.show(context, config) { updated ->
            config = updated
            callbacks.onSaveProductStoreConfig(updated)
            renderAll()
        }
    }

    fun openPromoEditor(existing: StorePromoBanner?) {
        val cats = products.map { it.category }.filter { it.isNotBlank() }.distinct()
        StorePromoEditorDialog.show(context, existing, cats) { saved ->
            val idx = promos.indexOfFirst { it.id == saved.id }
            if (idx >= 0) promos[idx] = saved else promos.add(saved)
            callbacks.onSaveStorePromos(promos.toList())
            renderPromos()
        }
    }

    fun openFeaturedPicker() {
        ProductFeaturedPickerDialog.show(
            context = context,
            allProducts = products,
            currentFeaturedIds = config.featuredProductIds,
            onAddNewProduct = { callbacks.onAddNewProductRequested() },
            onSaveFeatured = { newIds ->
                val updated = config.copy(featuredProductIds = newIds)
                config = updated
                callbacks.onSaveProductStoreConfig(updated)
                renderCategoryChips()
                renderShowcaseGrid()
            }
        )
    }

    fun openCommerceTermsDialog(onAcceptedAndSaved: () -> Unit) {
        ProductCommerceTermsDialog.show(context) { version, acceptedAt ->
            val updated = config.copy(
                commerceTermsAccepted = true,
                commerceTermsVersion = version,
                commerceTermsAcceptedAt = acceptedAt
            )
            config = updated
            callbacks.onSaveProductStoreConfig(updated)
            renderComplianceCard()
            onAcceptedAndSaved()
        }
    }

    private fun togglePinFeatured(product: MarketplaceProduct) {
        val current = config.featuredProductIds.toMutableList()
        if (current.contains(product.id)) {
            current.remove(product.id)
        } else {
            if (current.size >= ProductStoreConfig.MAX_FEATURED_PRODUCTS) {
                current.removeAt(0)
            }
            current.add(product.id)
        }
        val updated = config.copy(featuredProductIds = current)
        config = updated
        callbacks.onSaveProductStoreConfig(updated)
        renderCategoryChips()
        renderShowcaseGrid()
    }

    private fun handlePromoClick(promo: StorePromoBanner) {
        if (promo.linkedProductId.isNotBlank()) {
            val match = products.firstOrNull { it.id == promo.linkedProductId }
            if (match != null) {
                callbacks.onProductClicked(match)
                return
            }
        }
        if (promo.linkedCategory.isNotBlank()) {
            selectedCategoryFilter = promo.linkedCategory
            renderCategoryChips()
            renderShowcaseGrid()
            return
        }
        callbacks.onOpenFullCatalog(null)
    }

    private fun confirmDeletePromo(promo: StorePromoBanner) {
        AlertDialog.Builder(context)
            .setTitle("Eliminar oferta")
            .setMessage("¿Deseas quitar \"${promo.title}\" de tu tienda?")
            .setPositiveButton("Eliminar") { _, _ ->
                promos.removeAll { it.id == promo.id }
                callbacks.onSaveStorePromos(promos.toList())
                renderPromos()
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun renderAll() {
        renderComplianceCard()
        renderLogisticsGrid()
        renderPromos()
        renderCategoryChips()
        renderShowcaseGrid()
        renderFreeShippingBanner()
        renderPoliciesCard()
        renderSafetyCard()
    }

    private fun renderComplianceCard() {
        if (!isEditMode) {
            cardCompliance.visibility = View.GONE
            return
        }
        cardCompliance.visibility = View.VISIBLE
        val summary = ProductStoreComplianceValidator.evaluatePublishReadiness(
            storeName = currentStoreName,
            storeDescription = currentStoreDesc,
            storePhone = currentStorePhone,
            storeAddress = currentStoreAddress,
            activeProductsCount = products.count { it.price > 0.0 },
            config = config,
            promos = promos,
            storeLogoUrl = currentStoreLogoUrl,
            storeCoverUrl = currentStoreCoverUrl
        )
        PublishChecklistUiHelper.render(
            context = context,
            cardRoot = cardCompliance,
            cardIconBadge = cardComplianceIcon,
            tvSubtitle = tvComplianceSubtitle,
            cardCounterBadge = cardComplianceBadge,
            tvCounterBadge = tvComplianceBadge,
            progressIndicator = progressCompliance,
            itemsContainer = layoutComplianceItems,
            rows = summary.items.map { item ->
                PublishChecklistUiHelper.ChecklistRow(
                    id = item.id,
                    title = item.label,
                    subtitle = item.subtitle,
                    actionLabel = item.actionLabel,
                    completed = item.completed
                )
            },
            style = PublishChecklistUiHelper.PRODUCTS_STYLE
        ) { itemId ->
            when (itemId) {
                "IDENTITY" -> callbacks.onEditStoreNameRequested()
                "LOGO" -> callbacks.onEditLogoRequested()
                "COVER" -> callbacks.onEditCoverRequested()
                "CATALOG" -> callbacks.onAddNewProductRequested()
                "LOGISTICS" -> openLogisticsEditor()
                "POLICY" -> openPoliciesEditor()
                "TERMS" -> openCommerceTermsDialog {}
            }
        }
    }

    private fun renderLogisticsGrid() {
        tvEntitySubtitle.text = if (config.isConfigured) config.getEntityBadgeLabel() else "Sin configurar"
        btnEditLogistics.visibility = if (isEditMode) View.VISIBLE else View.GONE

        if (!config.isConfigured && isEditMode) {
            layoutLogisticsEmpty.visibility = View.VISIBLE
            layoutKpiGrid.visibility = View.GONE
            return
        }

        layoutLogisticsEmpty.visibility = View.GONE
        layoutKpiGrid.visibility = View.VISIBLE

        if (config.offersDelivery) {
            tvKpiDelivery.text = if (config.deliveryFee <= 0.0) {
                "Envío gratis"
            } else {
                CurrencyManager.format(config.deliveryFee, context)
            }
            tvKpiDeliverySub.text = when {
                config.freeDeliveryMinAmount > 0.0 && config.deliveryFee > 0.0 ->
                    "Gratis desde ${CurrencyManager.format(config.freeDeliveryMinAmount, context)}"
                config.deliveryZoneLabel.isNotBlank() -> config.deliveryZoneLabel
                else -> config.preparationTimeLabel
            }
        } else {
            tvKpiDelivery.text = "No aplica"
            tvKpiDeliverySub.text = "Solo retiro en tienda"
        }

        if (config.offersStorePickup) {
            tvKpiPickup.text = "Disponible (Gratis)"
            tvKpiPickupSub.text = config.pickupNote.ifBlank { "Retiro en mostrador" }
        } else {
            tvKpiPickup.text = "Solo envíos"
            tvKpiPickupSub.text = if (config.isOnlineOnly) "Tienda 100% online" else "Coordinar entrega"
        }

        tvKpiReturn.text = config.getReturnPolicyShortLabel()
        tvKpiReceipts.text = config.getReceiptSummaryLabel()
    }

    private fun renderPromos() {
        val visiblePromos = if (isEditMode) promos else promos.filter { it.isActive }
        btnAddPromo.visibility = if (isEditMode) View.VISIBLE else View.GONE

        if (!isEditMode && visiblePromos.isEmpty()) {
            layoutPromosSection.visibility = View.GONE
            return
        }
        layoutPromosSection.visibility = View.VISIBLE

        if (visiblePromos.isEmpty()) {
            rvPromos.visibility = View.GONE
            tvPromosEmptyOwner.visibility = if (isEditMode) View.VISIBLE else View.GONE
        } else {
            tvPromosEmptyOwner.visibility = View.GONE
            rvPromos.visibility = View.VISIBLE
            promosAdapter.submitList(visiblePromos, isEditMode)
        }
    }

    private fun renderCategoryChips() {
        btnPickFeatured.visibility = if (isEditMode) View.VISIBLE else View.GONE
        btnAddProductQuick.visibility = if (isEditMode) View.VISIBLE else View.GONE

        val filteredByStock = getEligibleProducts()
        if (filteredByStock.isEmpty()) {
            hsvCategories.visibility = View.GONE
            return
        }

        val categories = filteredByStock.map { it.category.ifBlank { "General" } }.distinct().sorted()
        val hasFeatured = config.featuredProductIds.any { fid -> filteredByStock.any { it.id == fid } }

        // Ajustar selección si ya no existe
        if (selectedCategoryFilter == FILTER_FEATURED && !hasFeatured) {
            selectedCategoryFilter = FILTER_ALL
        } else if (selectedCategoryFilter != FILTER_FEATURED &&
            selectedCategoryFilter != FILTER_ALL &&
            categories.none { it.equals(selectedCategoryFilter, ignoreCase = true) }
        ) {
            selectedCategoryFilter = FILTER_ALL
        }

        hsvCategories.visibility = View.VISIBLE
        chipGroupCategories.removeAllViews()

        if (hasFeatured) {
            addFilterChip("⭐ Destacados", FILTER_FEATURED)
        }
        addFilterChip("Todos (${filteredByStock.size})", FILTER_ALL)
        categories.forEach { cat ->
            addFilterChip(cat, cat)
        }
    }

    private fun addFilterChip(label: String, filterValue: String) {
        val chip = Chip(context).apply {
            text = label
            isCheckable = true
            isChecked = selectedCategoryFilter.equals(filterValue, ignoreCase = true)
            setOnClickListener {
                selectedCategoryFilter = filterValue
                renderShowcaseGrid()
            }
        }
        chipGroupCategories.addView(chip)
    }

    private fun getEligibleProducts(): List<MarketplaceProduct> {
        return if (isEditMode || config.showOutOfStock) {
            products
        } else {
            products.filter { it.stock != 0 }
        }
    }

    private fun renderShowcaseGrid() {
        val eligible = getEligibleProducts()
        val featuredSet = config.featuredProductIds.toSet()

        if (eligible.isEmpty()) {
            tvShowcaseSubtitle.text = "Aún sin productos en inventario"
            rvShowcase.visibility = View.GONE
            btnViewAllCatalog.visibility = View.GONE
            layoutShowcaseEmpty.visibility = View.VISIBLE
            tvShowcaseEmptyText.text = if (isEditMode) {
                "Aún no tienes productos publicados. Agrega tu primer producto para activar tu vitrina en vivo."
            } else {
                "Esta tienda está actualizando su inventario. Vuelve pronto ✨"
            }
            btnShowcaseEmptyAdd.visibility = if (isEditMode) View.VISIBLE else View.GONE
            return
        }

        layoutShowcaseEmpty.visibility = View.GONE
        rvShowcase.visibility = View.VISIBLE

        val matching: List<MarketplaceProduct> = when (selectedCategoryFilter) {
            FILTER_FEATURED -> {
                val pinned = config.featuredProductIds.mapNotNull { id -> eligible.firstOrNull { it.id == id } }
                pinned.ifEmpty { eligible }
            }
            FILTER_ALL -> {
                // Mostrar primero los destacados y luego el resto
                val pinned = config.featuredProductIds.mapNotNull { id -> eligible.firstOrNull { it.id == id } }
                val rest = eligible.filter { !featuredSet.contains(it.id) }
                pinned + rest
            }
            else -> eligible.filter { it.category.equals(selectedCategoryFilter, ignoreCase = true) }
        }

        val limit = ProductStoreConfig.SHOWCASE_PRODUCT_LIMIT // 5 productos
        val visible = matching.take(limit)
        val extraCount = (matching.size - visible.size).coerceAtLeast(0)

        tvShowcaseSubtitle.text = when {
            isEditMode -> "Mostrando ${visible.size} de ${eligible.size} productos (toca 📌 para destacar)"
            eligible.size == 1 -> "1 producto disponible"
            else -> "${eligible.size} productos disponibles · Máx. $limit en portada"
        }

        showcaseAdapter.submitData(
            visibleProducts = visible,
            featuredProductIds = featuredSet,
            editMode = isEditMode,
            extraCountInCatalog = extraCount
        )

        btnViewAllCatalog.visibility = View.VISIBLE
        btnViewAllCatalog.text = "🛍️ Ver todo el catálogo (${eligible.size}) →"
    }

    private fun renderFreeShippingBanner() {
        if (!config.offersDelivery || config.freeDeliveryMinAmount <= 0.0 || config.deliveryFee <= 0.0) {
            tvFreeShippingBanner.visibility = View.GONE
            return
        }
        val sym = CurrencyManager.getSymbol(context)
        val currentCartSubtotal = if (CartManager.currentStoreId == currentStoreId) {
            CartManager.getTotalPrice()
        } else {
            0.0
        }
        val quote = ProductStoreScheduleHelper.calculateShipping(currentCartSubtotal, config, sym)
        tvFreeShippingBanner.visibility = View.VISIBLE
        tvFreeShippingBanner.text = when {
            currentCartSubtotal <= 0.0 ->
                "🛵 Envío gratis en pedidos desde ${CurrencyManager.format(config.freeDeliveryMinAmount, context)}"
            quote.isFree ->
                "🎉 ¡Tu carrito ya califica para ENVÍO GRATIS en esta tienda!"
            else ->
                "🛵 ${quote.summaryLabel}"
        }
    }

    private fun renderPoliciesCard() {
        btnEditPolicies.visibility = if (isEditMode) View.VISIBLE else View.GONE
        tvScheduleSummary.text = if (config.weeklySchedule.isEmpty()) {
            "📅 Horario de atención sin configurar"
        } else {
            "📅 ${ProductStoreScheduleHelper.formatWeeklyScheduleSummary(config.weeklySchedule)}"
        }
        tvReturnPolicyFull.text = if (config.returnPolicyDetail.isBlank()) {
            "🔄 Política de cambios y devoluciones sin configurar"
        } else {
            "🔄 ${config.returnPolicyDetail}"
        }
        tvWarrantySummary.text = "🛡️ ${config.warrantySummary}"
        tvWarrantySummary.visibility = if (config.warrantySummary.isBlank()) View.GONE else View.VISIBLE
    }

    private fun renderSafetyCard() {
        tvDisclaimerLockedHint.visibility = if (isEditMode) View.VISIBLE else View.GONE
        btnReportIrregularity.visibility = if (!isOwner) View.VISIBLE else View.GONE
    }
}
