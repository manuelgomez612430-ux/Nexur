package com.gomezmart.app.view

import android.content.Context
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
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
import com.gomezmart.app.util.tr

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

    // 2. Logistics / Trust compact pill strip
    private val cardLogisticsRoot: View = rootView.findViewById(R.id.cardProductLogisticsGrid)
    private val btnEditLogistics: View = rootView.findViewById(R.id.btnEditProductLogisticsInline)
    private val layoutLogisticsEmpty: View = rootView.findViewById(R.id.layoutProductLogisticsEmpty)
    private val layoutLogisticsStrip: View = rootView.findViewById(R.id.layoutProductLogisticsStrip)
    private val hsvLogisticsPills: View = rootView.findViewById(R.id.hsvProductLogisticsPills)
    private val layoutLogisticsPills: View = rootView.findViewById(R.id.layoutProductLogisticsPills)
    private val tvPillDelivery: TextView = rootView.findViewById(R.id.tvPillDelivery)
    private val tvPillPickup: TextView = rootView.findViewById(R.id.tvPillPickup)
    private val tvPillNational: TextView = rootView.findViewById(R.id.tvPillNational)
    private val tvPillReturn: TextView = rootView.findViewById(R.id.tvPillReturn)
    private val tvPillReceipts: TextView = rootView.findViewById(R.id.tvPillReceipts)
    private val tvPillMoreInfo: TextView = rootView.findViewById(R.id.tvPillMoreInfo)

    // 3. Promos carousel
    private val layoutPromosSection: LinearLayout = rootView.findViewById(R.id.layoutProductPromosSection)
    private val btnAddPromo: MaterialButton = rootView.findViewById(R.id.btnAddProductPromoInline)
    private val rvPromos: RecyclerView = rootView.findViewById(R.id.rvProductPromos)
    private val tvPromosEmptyOwner: TextView = rootView.findViewById(R.id.tvProductPromosEmptyOwner)

    // 4. Showcase (máx. 5 productos)
    private val tvShowcaseSubtitle: TextView = rootView.findViewById(R.id.tvProductShowcaseSubtitle)
    private val tvShowcaseViewAllLink: TextView = rootView.findViewById(R.id.tvShowcaseViewAllLink)
    private val btnPickFeatured: MaterialButton = rootView.findViewById(R.id.btnPickFeaturedProductsInline)
    private val btnAddProductQuick: MaterialButton = rootView.findViewById(R.id.btnAddProductQuickInline)
    private val tvFreeShippingBanner: TextView = rootView.findViewById(R.id.tvFreeShippingProgressBanner)
    private val hsvCategories: View = rootView.findViewById(R.id.hsvShowcaseCategories)
    private val chipGroupCategories: ChipGroup = rootView.findViewById(R.id.chipGroupShowcaseCategories)
    private val rvShowcase: RecyclerView = rootView.findViewById(R.id.rvProductShowcaseGrid)
    private val layoutShowcaseEmpty: LinearLayout = rootView.findViewById(R.id.layoutShowcaseEmptyState)
    private val tvShowcaseEmptyText: TextView = rootView.findViewById(R.id.tvShowcaseEmptyText)
    private val btnShowcaseEmptyAdd: MaterialButton = rootView.findViewById(R.id.btnShowcaseEmptyAddProduct)

    // 5. Schedule & Policies (visible inline solo en modo editor; compradores lo ven en el bottom sheet)
    private val cardPolicies: View = rootView.findViewById(R.id.cardProductPolicies)
    private val btnEditPolicies: MaterialButton = rootView.findViewById(R.id.btnEditProductPoliciesInline)
    private val tvScheduleSummary: TextView = rootView.findViewById(R.id.tvProductScheduleSummary)
    private val tvReturnPolicyFull: TextView = rootView.findViewById(R.id.tvProductReturnPolicyFull)
    private val tvWarrantySummary: TextView = rootView.findViewById(R.id.tvProductWarrantySummary)

    // 6. Safety disclaimer (fila compacta -> abre bottom sheet)
    private val cardSafetyDisclaimer: View = rootView.findViewById(R.id.cardProductSafetyDisclaimer)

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
        val openDetailsListener = View.OnClickListener { openLogisticsDetailsSheet() }
        layoutLogisticsPills.setOnClickListener(openDetailsListener)
        tvPillDelivery.setOnClickListener(openDetailsListener)
        tvPillPickup.setOnClickListener(openDetailsListener)
        tvPillNational.setOnClickListener(openDetailsListener)
        tvPillReturn.setOnClickListener(openDetailsListener)
        tvPillReceipts.setOnClickListener(openDetailsListener)
        tvPillMoreInfo.setOnClickListener(openDetailsListener)
        btnAddPromo.setOnClickListener { openPromoEditor(null) }
        btnPickFeatured.setOnClickListener { openFeaturedPicker() }
        btnAddProductQuick.setOnClickListener { callbacks.onAddNewProductRequested() }
        btnShowcaseEmptyAdd.setOnClickListener { callbacks.onAddNewProductRequested() }
        btnEditPolicies.setOnClickListener { openPoliciesEditor() }
        tvShowcaseViewAllLink.setOnClickListener {
            val cat = if (selectedCategoryFilter == FILTER_FEATURED || selectedCategoryFilter == FILTER_ALL) null else selectedCategoryFilter
            callbacks.onOpenFullCatalog(cat)
        }
        cardSafetyDisclaimer.setOnClickListener { openSafetyDisclaimerSheet() }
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
            tr(R.string.c_tienes_1_producto_solo_en_inventario)
        } else {
            tr(R.string.c_tienes_productos_solo_en_inventario_el, count)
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
            .setTitle(tr(R.string.c_eliminar_oferta))
            .setMessage(tr(R.string.c_deseas_quitar_de_tu_tienda, promo.title))
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                promos.removeAll { it.id == promo.id }
                callbacks.onSaveStorePromos(promos.toList())
                renderPromos()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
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
        cardLogisticsRoot.visibility = View.VISIBLE
        btnEditLogistics.visibility = if (isEditMode) View.VISIBLE else View.GONE

        if (!config.isConfigured && isEditMode) {
            layoutLogisticsEmpty.visibility = View.VISIBLE
            layoutLogisticsStrip.visibility = View.GONE
            return
        }

        layoutLogisticsEmpty.visibility = View.GONE
        layoutLogisticsStrip.visibility = View.VISIBLE
        hsvLogisticsPills.visibility = View.VISIBLE

        // Pill 1: Delivery
        when {
            config.offersDelivery -> {
                tvPillDelivery.visibility = View.VISIBLE
                tvPillDelivery.text = if (config.deliveryFee <= 0.0) {
                    tr(R.string.c_envio_gratis_2)
                } else {
                    "🛵 Delivery ${CurrencyManager.format(config.deliveryFee, context)}"
                }
            }
            config.offersStorePickup || config.offersNationalShipping -> {
                tvPillDelivery.visibility = View.GONE
            }
            else -> {
                tvPillDelivery.visibility = View.VISIBLE
                tvPillDelivery.text = tr(R.string.c_sin_delivery)
            }
        }

        // Pill 2: Retiro en local
        if (config.offersStorePickup) {
            tvPillPickup.visibility = View.VISIBLE
            tvPillPickup.text = tr(R.string.c_retiro_en_local)
        } else {
            tvPillPickup.visibility = View.GONE
        }

        // Pill 2b: Envíos a nivel nacional
        if (config.offersNationalShipping) {
            tvPillNational.visibility = View.VISIBLE
            tvPillNational.text = if (config.offersGlobalShipping) tr(R.string.c_envios_nacionales_e_internacionales) else tr(R.string.c_envios_nacionales)
        } else {
            tvPillNational.visibility = View.GONE
        }

        // Pill 3: Cambios / Garantía (compacto)
        val returnPillText = buildCompactReturnPillLabel()
        if (returnPillText.isNotBlank()) {
            tvPillReturn.visibility = View.VISIBLE
            tvPillReturn.text = returnPillText
        } else {
            tvPillReturn.visibility = View.GONE
        }

        // Pill 4: Comprobantes (compacto)
        if (config.receiptTypes.isNotEmpty()) {
            val receiptSummary = config.getReceiptSummaryLabel()
            if (receiptSummary.isNotBlank()) {
                tvPillReceipts.visibility = View.VISIBLE
                tvPillReceipts.text = "🧾 $receiptSummary"
            } else {
                tvPillReceipts.visibility = View.GONE
            }
        } else {
            tvPillReceipts.visibility = View.GONE
        }

        // Pill 5: Más info (siempre visible)
        tvPillMoreInfo.visibility = View.VISIBLE
        tvPillMoreInfo.text = tr(R.string.c_mas_info)
    }

    private fun buildCompactReturnPillLabel(): String {
        return when (config.returnPolicyType) {
            ProductStoreConfig.RETURN_EXCHANGE_7_DAYS -> "🔄 Cambios 7d"
            ProductStoreConfig.RETURN_EXCHANGE_3_DAYS -> "🔄 Cambios 3d"
            ProductStoreConfig.RETURN_WARRANTY_DEFECT -> tr(R.string.c_garantia_por_falla_2)
            ProductStoreConfig.RETURN_CUSTOM -> {
                val detail = config.returnPolicyDetail.trim()
                val warranty = config.warrantySummary.trim()
                when {
                    detail.isNotBlank() -> "🔄 ${truncateCompact(detail, 20)}"
                    warranty.isNotBlank() -> "🛡️ ${truncateCompact(warranty, 20)}"
                    else -> ""
                }
            }
            else -> {
                val warranty = config.warrantySummary.trim()
                val detail = config.returnPolicyDetail.trim()
                when {
                    warranty.isNotBlank() -> "🛡️ ${truncateCompact(warranty, 20)}"
                    detail.isNotBlank() -> "🔄 ${truncateCompact(detail, 20)}"
                    config.isConfigured -> "🔄 Cambios 7d"
                    else -> ""
                }
            }
        }
    }

    private fun truncateCompact(text: String, maxChars: Int): String {
        return if (text.length > maxChars) "${text.take(maxChars)}…" else text
    }

    fun openLogisticsDetailsSheet() {
        val dialog = BottomSheetDialog(context)
        val sheetView = LayoutInflater.from(context).inflate(
            R.layout.bottom_sheet_product_logistics_details,
            null
        )

        val tvTitle: TextView = sheetView.findViewById(R.id.tvSheetLogisticsTitle)
        val tvSubtitle: TextView = sheetView.findViewById(R.id.tvSheetLogisticsSubtitle)
        val btnClose: View = sheetView.findViewById(R.id.btnSheetCloseLogistics)
        val tvDeliveryValue: TextView = sheetView.findViewById(R.id.tvSheetDeliveryValue)
        val tvDeliverySub: TextView = sheetView.findViewById(R.id.tvSheetDeliverySub)
        val tvPickupValue: TextView = sheetView.findViewById(R.id.tvSheetPickupValue)
        val tvPickupSub: TextView = sheetView.findViewById(R.id.tvSheetPickupSub)
        val cardNationalShipping: View = sheetView.findViewById(R.id.cardSheetNationalShipping)
        val tvNationalValue: TextView = sheetView.findViewById(R.id.tvSheetNationalValue)
        val tvNationalSub: TextView = sheetView.findViewById(R.id.tvSheetNationalSub)
        val tvReturnValue: TextView = sheetView.findViewById(R.id.tvSheetReturnValue)
        val tvReturnDetail: TextView = sheetView.findViewById(R.id.tvSheetReturnDetail)
        val tvWarrantyBadge: TextView = sheetView.findViewById(R.id.tvSheetWarrantyBadge)
        val tvScheduleStatus: TextView = sheetView.findViewById(R.id.tvSheetScheduleStatus)
        val tvScheduleSummarySheet: TextView = sheetView.findViewById(R.id.tvSheetScheduleSummary)
        val tvReceiptsValue: TextView = sheetView.findViewById(R.id.tvSheetReceiptsValue)
        val btnSheetEdit: View = sheetView.findViewById(R.id.btnSheetEditLogistics)
        val btnSheetEditPolicies: View = sheetView.findViewById(R.id.btnSheetEditPolicies)

        tvTitle.text = tr(R.string.c_informacion_de_la_tienda)
        tvSubtitle.text = if (config.isConfigured) {
            config.getEntityBadgeLabel()
        } else {
            "Sin configurar"
        }

        if (config.offersDelivery) {
            tvDeliveryValue.text = if (config.deliveryFee <= 0.0) {
                "Envío gratis"
            } else {
                CurrencyManager.format(config.deliveryFee, context)
            }
            val deliverySubText = when {
                config.freeDeliveryMinAmount > 0.0 && config.deliveryFee > 0.0 ->
                    "Gratis desde ${CurrencyManager.format(config.freeDeliveryMinAmount, context)}"
                config.deliveryZoneLabel.isNotBlank() -> config.deliveryZoneLabel
                config.preparationTimeLabel.isNotBlank() -> config.preparationTimeLabel
                else -> tr(R.string.c_coordinar_envio_con_la_tienda)
            }
            tvDeliverySub.text = deliverySubText
            tvDeliverySub.visibility = if (deliverySubText.isBlank()) View.GONE else View.VISIBLE
        } else {
            tvDeliveryValue.text = tr(R.string.c_no_aplica)
            val deliverySubText = when {
                config.offersNationalShipping && config.offersStorePickup ->
                    tr(R.string.c_retiro_en_local_y_envios_nacionales)
                config.offersNationalShipping ->
                    tr(R.string.c_solo_envios_a_nivel_nacional)
                config.offersStorePickup ->
                    tr(R.string.c_solo_retiro_en_local)
                else ->
                    tr(R.string.c_sin_servicio_de_delivery)
            }
            tvDeliverySub.text = deliverySubText
            tvDeliverySub.visibility = View.VISIBLE
        }

        if (config.offersStorePickup) {
            tvPickupValue.text = "Retiro en local"
            tvPickupSub.text = config.pickupNote.ifBlank { tr(R.string.c_retiro_en_mostrador) }
            tvPickupSub.visibility = View.VISIBLE
        } else {
            tvPickupValue.text = tr(R.string.c_solo_envios)
            tvPickupSub.text = if (config.isOnlineOnly) "Tienda 100% online" else "Coordinar entrega"
            tvPickupSub.visibility = View.VISIBLE
        }

        if (config.offersNationalShipping) {
            cardNationalShipping.visibility = View.VISIBLE
            tvNationalValue.text = if (config.offersGlobalShipping) tr(R.string.c_a_todo_el_pais_y_al) else tr(R.string.c_disponible_a_todo_el_pais)
            tvNationalSub.text = config.nationalShippingNote.ifBlank { tr(R.string.c_envios_por_agencia_courier_a_coordinar) }
            tvNationalSub.visibility = View.VISIBLE
        } else {
            cardNationalShipping.visibility = View.GONE
        }

        // Política completa de cambios y garantía + badge de garantía verificada
        val returnShort = config.getReturnPolicyShortLabel()
        tvReturnValue.text = returnShort
        val detail = config.returnPolicyDetail.trim()
        if (detail.isNotBlank() && !detail.equals(returnShort, ignoreCase = true)) {
            tvReturnDetail.text = detail
            tvReturnDetail.visibility = View.VISIBLE
        } else {
            tvReturnDetail.visibility = View.GONE
        }
        val warranty = config.warrantySummary.trim()
        if (warranty.isNotBlank()) {
            tvWarrantyBadge.text = "🛡️ $warranty"
            tvWarrantyBadge.visibility = View.VISIBLE
        } else {
            tvWarrantyBadge.visibility = View.GONE
        }

        // Horario de atención (estado en vivo + resumen semanal)
        val liveStatus = ProductStoreScheduleHelper.evaluateLiveStatus(config)
        tvScheduleStatus.text = liveStatus.headline
        val statusColorRes = when (liveStatus.type) {
            ProductStoreScheduleHelper.LiveStatusType.OPEN -> R.color.emerald_700
            ProductStoreScheduleHelper.LiveStatusType.CLOSING_SOON -> R.color.amber_700
            ProductStoreScheduleHelper.LiveStatusType.ORDERS_ONLY -> R.color.purple_700
            else -> R.color.red_600
        }
        tvScheduleStatus.setTextColor(ContextCompat.getColor(context, statusColorRes))
        tvScheduleSummarySheet.text = if (config.weeklySchedule.isEmpty()) {
            tr(R.string.c_horario_de_atencion_sin_configurar)
        } else {
            ProductStoreScheduleHelper.formatWeeklyScheduleSummary(config.weeklySchedule)
        }

        tvReceiptsValue.text = config.getReceiptSummaryLabel()

        btnClose.setOnClickListener { dialog.dismiss() }

        btnSheetEdit.visibility = if (isOwner) View.VISIBLE else View.GONE
        btnSheetEdit.setOnClickListener {
            dialog.dismiss()
            openLogisticsEditor()
        }

        btnSheetEditPolicies.visibility = if (isOwner) View.VISIBLE else View.GONE
        btnSheetEditPolicies.setOnClickListener {
            dialog.dismiss()
            openPoliciesEditor()
        }

        dialog.setContentView(sheetView)
        dialog.show()
    }

    private fun openSafetyDisclaimerSheet() {
        val dialog = BottomSheetDialog(context)
        val sheetView = LayoutInflater.from(context).inflate(
            R.layout.bottom_sheet_store_safety_disclaimer,
            null
        )

        val btnClose: View = sheetView.findViewById(R.id.btnSheetCloseSafety)
        val tvLockedHint: View = sheetView.findViewById(R.id.tvSheetSafetyLockedHint)
        val btnReport: MaterialButton = sheetView.findViewById(R.id.btnSheetReportIrregularity)

        btnClose.setOnClickListener { dialog.dismiss() }
        tvLockedHint.visibility = if (isEditMode) View.VISIBLE else View.GONE
        btnReport.visibility = if (!isOwner) View.VISIBLE else View.GONE
        btnReport.setOnClickListener {
            dialog.dismiss()
            callbacks.onReportProductStore()
        }

        dialog.setContentView(sheetView)
        dialog.show()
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
        val states = arrayOf(
            intArrayOf(android.R.attr.state_checked),
            intArrayOf()
        )
        val bgColors = ColorStateList(
            states,
            intArrayOf(
                ContextCompat.getColor(context, R.color.purple_600),
                ContextCompat.getColor(context, R.color.slate_100)
            )
        )
        val textColors = ColorStateList(
            states,
            intArrayOf(
                ContextCompat.getColor(context, R.color.white),
                ContextCompat.getColor(context, R.color.slate_700)
            )
        )
        val chip = Chip(context).apply {
            text = label
            isCheckable = true
            isChecked = selectedCategoryFilter.equals(filterValue, ignoreCase = true)
            isCheckedIconVisible = false
            chipStrokeWidth = 0f
            chipCornerRadius = 999f
            chipBackgroundColor = bgColors
            setTextColor(textColors)
            textSize = 12.5f
            setEnsureMinTouchTargetSize(false)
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
            tvShowcaseSubtitle.text = tr(R.string.c_aun_sin_productos_en_inventario)
            tvShowcaseViewAllLink.visibility = View.GONE
            rvShowcase.visibility = View.GONE
            layoutShowcaseEmpty.visibility = View.VISIBLE
            tvShowcaseEmptyText.text = if (isEditMode) {
                tr(R.string.c_aun_no_tienes_productos_publicados_agreg)
            } else {
                tr(R.string.c_esta_tienda_esta_actualizando_su_inventa)
            }
            btnShowcaseEmptyAdd.visibility = if (isEditMode) View.VISIBLE else View.GONE
            return
        }

        layoutShowcaseEmpty.visibility = View.GONE
        rvShowcase.visibility = View.VISIBLE
        tvShowcaseViewAllLink.visibility = if (!isEditMode) View.VISIBLE else View.GONE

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
            isEditMode -> tr(R.string.c_toca_para_destacar, eligible.size, if (eligible.size == 1) "producto" else "productos")
            eligible.size == 1 -> "1 producto"
            else -> "${eligible.size} productos"
        }

        showcaseAdapter.submitData(
            visibleProducts = visible,
            featuredProductIds = featuredSet,
            editMode = isEditMode,
            extraCountInCatalog = extraCount
        )
    }

    private fun renderFreeShippingBanner() {
        if (!config.offersDelivery || config.freeDeliveryMinAmount <= 0.0 || config.deliveryFee <= 0.0) {
            tvFreeShippingBanner.visibility = View.GONE
            return
        }
        val sym = CurrencyManager.getSymbol(context)
        val currentCartSubtotal = CartManager.getTotalForStore(currentStoreId)
        val quote = ProductStoreScheduleHelper.calculateShipping(currentCartSubtotal, config, sym)
        tvFreeShippingBanner.visibility = View.VISIBLE
        tvFreeShippingBanner.text = when {
            currentCartSubtotal <= 0.0 ->
                tr(R.string.c_envio_gratis_en_pedidos_desde, CurrencyManager.format(config.freeDeliveryMinAmount, context))
            quote.isFree ->
                tr(R.string.c_tu_carrito_ya_califica_para_envio)
            else ->
                "🛵 ${quote.summaryLabel}"
        }
    }

    private fun renderPoliciesCard() {
        // Ocultar tarjeta redundante en scroll principal para compradores (ya vive en el bottom sheet de información)
        cardPolicies.visibility = if (isEditMode) View.VISIBLE else View.GONE
        btnEditPolicies.visibility = if (isEditMode) View.VISIBLE else View.GONE
        tvScheduleSummary.text = if (config.weeklySchedule.isEmpty()) {
            tr(R.string.c_horario_de_atencion_sin_configurar_2)
        } else {
            "📅 ${ProductStoreScheduleHelper.formatWeeklyScheduleSummary(config.weeklySchedule)}"
        }
        tvReturnPolicyFull.text = if (config.returnPolicyDetail.isBlank()) {
            tr(R.string.c_politica_de_cambios_y_devoluciones_sin)
        } else {
            "🔄 ${config.returnPolicyDetail}"
        }
        tvWarrantySummary.text = "🛡️ ${config.warrantySummary}"
        tvWarrantySummary.visibility = if (config.warrantySummary.isBlank()) View.GONE else View.VISIBLE
    }

    private fun renderSafetyCard() {
        cardSafetyDisclaimer.visibility = View.VISIBLE
    }
}
