package com.gomezmart.app.fragment

import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.ConnectivityManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import android.location.Geocoder
import android.Manifest
import android.content.pm.PackageManager
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.QuerySnapshot
import com.google.firebase.firestore.Source
import android.widget.TextView
import com.google.gson.Gson
import com.google.firebase.auth.FirebaseAuth
import com.gomezmart.app.*
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.data.SocialRepository
import com.gomezmart.app.data.StoreModel
import com.gomezmart.app.data.StoreUpdate
import com.gomezmart.app.databinding.*
import com.gomezmart.app.util.GlideHelper
import com.gomezmart.app.util.MarketplaceGeoHelper
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.*
import kotlin.math.abs

class BuyerMarketplaceFragment : Fragment() {

    private var _binding: FragmentBuyerMarketplaceBinding? = null
    private val binding get() = _binding!!
    private val db = FirebaseFirestore.getInstance()
    
    private lateinit var marketplaceAdapter: MarketplaceAdapter
    private lateinit var storesAdapter: StoreAdapter
    private lateinit var recentlyViewedAdapter: RecentlyViewedAdapter
    private lateinit var recentShopsAdapter: RecentShopsAdapter
    private lateinit var followedUpdatesAdapter: FollowedUpdatesAdapter
    private lateinit var searchSuggestionsAdapter: SearchSuggestionsAdapter
    
    companion object {
        @Volatile
        var needsMarketplaceRefresh: Boolean = false

        private const val MARKETPLACE_CACHE_PREFS = "marketplace_index_cache"
        private const val KEY_STORES_SERVER_AT = "stores_server_at"
        private const val KEY_STORES_TRUNCATED = "stores_truncated"
        /**
         * Tiempo durante el que reabrir el Mercado usa solo la caché local. Corto a propósito: con 10 min
         * (1.5.72) un teléfono seguía sin ver productos nuevos aunque se cerrara la app.
         */
        private const val STORES_FRESH_MS = 15L * 1000
        private val sharedStoreLogoCache = java.util.concurrent.ConcurrentHashMap<String, String>()
        /** id de las tarjetas de hospedaje en el Mercado. */
        private const val HOTEL_STORE_CARD_PREFIX = com.gomezmart.app.util.HotelMarketplaceHelper.HOTEL_STORE_CARD_PREFIX
    }

    private var allMarketplaceProducts = mutableListOf<MarketplaceProduct>()
    private var allMarketplaceProductsGlobal = mutableListOf<MarketplaceProduct>()
    private var hotelRoomTypesByStore: Map<String, List<MarketplaceProduct>> = emptyMap()
    private var allStores = mutableListOf<StoreModel>()
    private var allPublishedStoresGlobal = mutableListOf<StoreModel>()
    private var lastGeoResult = MarketplaceGeoHelper.GeoFilterResult(emptyList())
    private var publishedStoreKeys = setOf<Pair<String, String>>()
    private var unpublishedStoreKeys = setOf<Pair<String, String>>()
    private var hasLoadedStoresFromServer = false
    private var storesSnapWasTruncated = false
    @Volatile private var usingProductIndex = false
    private var followedStoreIds = emptySet<String>()
    private var followedStoreUpdates = listOf<StoreUpdate>()
    private var currentMode = "ALL"

    private var currentScope = MarketplaceGeoHelper.MarketScope.NATIONAL
    private var buyerCity = ""
    private var buyerRegion = ""
    private var buyerPostalCode = ""
    private var buyerCountry = ""
    private var buyerLat = 0.0
    private var buyerLng = 0.0
    
    private var buyerAccuracyMode = com.gomezmart.app.util.AppLocationEngine.ACCURACY_APPROXIMATE
    private var isDetectingLocation = false

    private val locationPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            detectUserLocation(userInitiated = true)
        } else {
            // Sin permiso GPS: resolver ubicación general automática (país + ciudad) sin bloquear al usuario
            resolveGeneralLocationSilently(showToast = true)
        }
    }
    
    private var isLoadingData = false
    private var lastLoadTime: Long = 0

    // Paginación y búsqueda
    private val PAGE_SIZE = 15
    private var visibleProductLimit = 15
    private var visibleStoreLimit = 15
    private var searchQuery = ""

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentBuyerMarketplaceBinding.inflate(inflater, container, false)
        return binding.root
    }

    private var appBarVerticalOffset: Int = 0
    private var isHeaderCollapsedForStatusBar: Boolean = false

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        // Tasas de cambio para el modo Global (caché de 12 h; sin costo si ya están en el teléfono).
        viewLifecycleOwner.lifecycleScope.launch {
            val hadRates = com.gomezmart.app.util.ExchangeRates.hasRates()
            com.gomezmart.app.util.ExchangeRates.ensureLoaded(requireContext().applicationContext)
            if (!hadRates && _binding != null && currentScope == MarketplaceGeoHelper.MarketScope.GLOBAL &&
                com.gomezmart.app.util.ExchangeRates.hasRates()
            ) {
                if (::marketplaceAdapter.isInitialized) marketplaceAdapter.notifyDataSetChanged()
                if (::recentlyViewedAdapter.isInitialized) recentlyViewedAdapter.notifyDataSetChanged()
                updateLocationUI()
            }
        }
        
        // Manejar insets para la cabecera morada (Edge-to-Edge) y ajustar el scrim superior cuando la cabecera se oculta
        binding.appBarMarketplace.isLiftOnScroll = false
        binding.appBarMarketplace.setLiftable(false)
        (activity as? BaseActivity)?.applyWindowInsets(binding.layoutPurpleHeader, applyTop = true, applyBottom = false)

        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.viewStatusBarScrim) { scrimView, insets ->
            val statusBarHeight = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
            if (scrimView.layoutParams.height != statusBarHeight) {
                scrimView.layoutParams = scrimView.layoutParams.apply { height = statusBarHeight }
            }
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(binding.viewStatusBarScrim)

        binding.appBarMarketplace.addOnOffsetChangedListener { appBarLayout, verticalOffset ->
            if (_binding == null) return@addOnOffsetChangedListener
            appBarVerticalOffset = verticalOffset
            if (verticalOffset < 0) {
                binding.swipeRefreshMarketplace.isEnabled = false
            }
            val totalRange = appBarLayout.totalScrollRange.coerceAtLeast(1)
            val collapseFraction = (-verticalOffset).toFloat() / totalRange.toFloat()
            binding.viewStatusBarScrim.alpha = ((collapseFraction - 0.55f) / 0.35f).coerceIn(0f, 0.96f)

            val shouldUseLightStatusBar = collapseFraction > 0.72f
            if (shouldUseLightStatusBar != isHeaderCollapsedForStatusBar) {
                isHeaderCollapsedForStatusBar = shouldUseLightStatusBar
                syncStatusBarAppearance()
            }
        }

        loadSavedLocation()
        setupRecyclerViews()
        setupCategoryTabs()
        setupListeners()
        
        // Solicitar permiso de ubicación explícito al entrar al Mercado
        checkAndPromptLocationPermission()

        // Sincronizar badge de pedidos activos sobre el botón de menú
        updateActiveOrdersBadge((activity as? BuyerHomeActivity)?.getActiveOrdersCount() ?: 0)

        // Cargar datos solo si es la primera vez
        if (allStores.isEmpty()) {
            loadData()
        } else {
            loadFollowedStoresUpdates()
        }
    }

    fun syncStatusBarAppearance() {
        val act = activity ?: return
        if (!isResumed) return
        androidx.core.view.WindowInsetsControllerCompat(act.window, act.window.decorView)
            .isAppearanceLightStatusBars = isHeaderCollapsedForStatusBar
    }

    fun ensureHeaderAlignedIfNearTop() {
        val b = _binding ?: return
        val totalRange = b.appBarMarketplace.totalScrollRange.coerceAtLeast(1)
        if (b.nsvMarketplaceMain.scrollY == 0 && appBarVerticalOffset < 0 && -appBarVerticalOffset < totalRange / 2) {
            b.appBarMarketplace.setExpanded(true, false)
        }
    }

    fun updateActiveOrdersBadge(count: Int) {
        val b = _binding ?: return
        if (count > 0) {
            b.tvMenuActiveOrdersBadge.visibility = View.VISIBLE
            b.tvMenuActiveOrdersBadge.text = if (count > 9) "9+" else count.toString()
        } else {
            b.tvMenuActiveOrdersBadge.visibility = View.GONE
        }
    }

    private fun checkAndPromptLocationPermission() {
        val ctx = context ?: return
        if (com.gomezmart.app.util.AppLocationEngine.hasAnyLocationPermission(ctx)) {
            detectUserLocation(userInitiated = false)
        } else {
            // Detectar automáticamente país + región + ciudad en segundo plano sin popups invasivos
            resolveGeneralLocationSilently(showToast = false)
        }
    }

    private fun applyResolvedLocation(
        loc: com.gomezmart.app.util.AppLocationEngine.ResolvedUserLocation,
        showToast: Boolean = false
    ) {
        if (!isAdded || _binding == null) return
        val locationChanged = loc.cleanCity != buyerCity ||
            loc.region != buyerRegion ||
            loc.resolvedCountryName != buyerCountry ||
            loc.lat != buyerLat ||
            loc.lng != buyerLng ||
            loc.accuracyMode != buyerAccuracyMode

        buyerCity = loc.cleanCity
        buyerRegion = loc.region
        buyerPostalCode = loc.postalCode
        buyerCountry = loc.resolvedCountryName
        buyerLat = loc.lat
        buyerLng = loc.lng
        buyerAccuracyMode = loc.accuracyMode

        updateLocationUI()
        if (allPublishedStoresGlobal.isNotEmpty()) {
            applyScopeFilterToCurrentCache()
        } else if (locationChanged || allStores.isEmpty()) {
            loadData(isPullToRefresh = false)
        }

        if (showToast) {
            val modeLabel = if (loc.isPrecise) "GPS preciso" else "Ubicación general"
            Toast.makeText(
                requireContext(),
                "${loc.formattedLabel()} ($modeLabel) 📍",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun resolveGeneralLocationSilently(showToast: Boolean = false) {
        val ctx = context?.applicationContext ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val resolved = com.gomezmart.app.util.AppLocationEngine.resolveGeneralLocation(
                context = ctx,
                forceRefresh = showToast
            )
            if (isAdded && _binding != null) {
                applyResolvedLocation(resolved, showToast = showToast)
            }
        }
    }

    private fun loadSavedLocation() {
        val ctx = context ?: return
        val prefs = ctx.getSharedPreferences("BuyerPrefs", Context.MODE_PRIVATE)
        currentScope = MarketplaceGeoHelper.MarketScope.fromKey(prefs.getString("buyer_market_scope", "NATIONAL"))
        val cached = com.gomezmart.app.util.AppLocationEngine.getCachedLocation(ctx)
        buyerCity = cached.cleanCity
        buyerRegion = cached.region
        buyerPostalCode = cached.postalCode
        buyerCountry = cached.resolvedCountryName
        buyerLat = cached.lat
        buyerLng = cached.lng
        buyerAccuracyMode = cached.accuracyMode
        updateLocationUI()
    }

    private fun updateLocationUI() {
        if (_binding == null) return
        val countryCode = MarketplaceGeoHelper.resolveCountryCode(buyerCountry)
        val flag = MarketplaceGeoHelper.countryFlagEmoji(countryCode)
        val countryName = MarketplaceGeoHelper.resolveCountryName(buyerCountry, countryCode)
        val cityLabel = MarketplaceGeoHelper.cleanCityLabel(buyerCity)

        binding.tvCurrentLocation.text = when (currentScope) {
            MarketplaceGeoHelper.MarketScope.LOCAL -> {
                getString(R.string.mk_location_local, cityLabel.ifEmpty { countryName })
            }
            MarketplaceGeoHelper.MarketScope.NATIONAL -> {
                getString(R.string.mk_location_national, flag, cityLabel.ifEmpty { countryName })
            }
            MarketplaceGeoHelper.MarketScope.GLOBAL -> getString(R.string.mk_scope_global)
        }

        // Actualizar etiquetas y estado visual de la barra 3-en-1: Local / Nacional / Global
        // La ciudad exacta se muestra arriba en tvCurrentLocation; aquí la pastilla siempre dice "Local".
        binding.btnScopeLocal.text = getString(R.string.mk_scope_local)
        binding.btnScopeNational.text = getString(R.string.mk_scope_national, flag)
        binding.btnScopeGlobal.text = getString(R.string.mk_scope_global)

        val ctx = context ?: return
        val activeColor = ContextCompat.getColor(ctx, R.color.white)
        val idleColor = ContextCompat.getColor(ctx, R.color.slate_600)
        val scopeButtons = listOf(
            binding.btnScopeLocal to MarketplaceGeoHelper.MarketScope.LOCAL,
            binding.btnScopeNational to MarketplaceGeoHelper.MarketScope.NATIONAL,
            binding.btnScopeGlobal to MarketplaceGeoHelper.MarketScope.GLOBAL
        )
        scopeButtons.forEach { (btn, scope) ->
            if (scope == currentScope) {
                btn.setBackgroundResource(R.drawable.bg_marketplace_chip_active)
                btn.setTextColor(activeColor)
                btn.setTypeface(null, Typeface.BOLD)
            } else {
                btn.background = null
                btn.setTextColor(idleColor)
                btn.setTypeface(null, Typeface.NORMAL)
            }
        }

        val regionLabel = MarketplaceGeoHelper.cleanCityLabel(buyerRegion)
        binding.tvRecentShopsTitle.text = when (currentScope) {
            MarketplaceGeoHelper.MarketScope.LOCAL -> when {
                lastGeoResult.usedRegionFallback && regionLabel.isNotEmpty() -> getString(R.string.mk_businesses_in, regionLabel)
                cityLabel.isNotEmpty() -> getString(R.string.mk_businesses_in, cityLabel)
                else -> getString(R.string.mk_businesses_near_you)
            }
            MarketplaceGeoHelper.MarketScope.NATIONAL -> getString(R.string.mk_businesses_in, countryName)
            MarketplaceGeoHelper.MarketScope.GLOBAL ->
                if (com.gomezmart.app.util.ExchangeRates.hasRates()) {
                    getString(R.string.mk_businesses_world_rates)
                } else {
                    getString(R.string.mk_businesses_world)
                }
        }
    }

    private fun setMarketScope(newScope: MarketplaceGeoHelper.MarketScope) {
        if (currentScope == newScope) return
        currentScope = newScope
        requireContext().getSharedPreferences("BuyerPrefs", Context.MODE_PRIVATE)
            .edit()
            .putString("buyer_market_scope", newScope.key)
            .apply()
        visibleProductLimit = PAGE_SIZE
        visibleStoreLimit = PAGE_SIZE
        updateLocationUI()
        applyScopeFilterToCurrentCache()
        // Entrar o salir de Global cambia cómo se muestran los precios (conversión ≈) aunque los
        // productos sean los mismos, y DiffUtil no los volvería a pintar.
        if (::marketplaceAdapter.isInitialized) marketplaceAdapter.notifyDataSetChanged()
        if (::recentlyViewedAdapter.isInitialized) recentlyViewedAdapter.notifyDataSetChanged()
    }

    private fun applyScopeFilterToCurrentCache() {
        if (_binding == null) return
        val result = MarketplaceGeoHelper.filterAndRankStores(
            allPublishedStores = allPublishedStoresGlobal,
            scope = currentScope,
            buyerCity = buyerCity,
            buyerRegion = buyerRegion,
            buyerCountry = buyerCountry,
            buyerLat = buyerLat,
            buyerLng = buyerLng
        )
        lastGeoResult = result

        allStores.clear()
        allStores.addAll(result.stores)

        val scopedStoreRank = result.stores.withIndex().associate { (idx, s) ->
            (s.id to s.businessType.uppercase(Locale.ROOT)) to idx
        }
        val scopedStoreIds = result.stores.map { it.id }.toSet()

        val filteredProducts = allMarketplaceProductsGlobal
            .filter { p ->
                val pairKey = p.storeId to p.storeType.uppercase(Locale.ROOT)
                pairKey in scopedStoreRank || p.storeId in scopedStoreIds
            }
            .sortedWith(
                compareBy<MarketplaceProduct> { p ->
                    scopedStoreRank[p.storeId to p.storeType.uppercase(Locale.ROOT)] ?: Int.MAX_VALUE
                }.thenByDescending { it.isStoreVerified }
            )

        allMarketplaceProducts.clear()
        allMarketplaceProducts.addAll(filteredProducts)

        recentShopsAdapter.updateData(allStores.take(10))

        // Refrescar encabezados con el resultado geográfico real (ej. si aplicó respaldo regional)
        updateLocationUI()

        // Banner contextual en alcance LOCAL:
        // - Si no se conoce la ciudad o la ubicación actual es solo aproximada por red: ofrecer 1 toque para GPS exacto.
        // - Si hay respaldo regional con GPS preciso: aviso compacto de 1 línea.
        val cityLabel = MarketplaceGeoHelper.cleanCityLabel(buyerCity)
        val regionLabel = MarketplaceGeoHelper.cleanCityLabel(buyerRegion)
        val isApproxOnly = buyerAccuracyMode != com.gomezmart.app.util.AppLocationEngine.ACCURACY_PRECISE
        if (currentScope == MarketplaceGeoHelper.MarketScope.LOCAL && cityLabel.isBlank()) {
            binding.cardLocalScopeFallback.visibility = View.VISIBLE
            binding.tvLocalScopeFallbackText.text =
                "Activa el GPS para detectar tu ciudad y ver tiendas cercanas."
            binding.layoutLocalFallbackActions.visibility = View.VISIBLE
        } else if (currentScope == MarketplaceGeoHelper.MarketScope.LOCAL && isApproxOnly) {
            binding.cardLocalScopeFallback.visibility = View.VISIBLE
            binding.tvLocalScopeFallbackText.text =
                "Ubicación estimada por red ($cityLabel). Activa el GPS para detectar tu ciudad exacta."
            binding.layoutLocalFallbackActions.visibility = View.VISIBLE
        } else if (currentScope == MarketplaceGeoHelper.MarketScope.LOCAL && result.usedRegionFallback && regionLabel.isNotBlank()) {
            binding.cardLocalScopeFallback.visibility = View.VISIBLE
            binding.tvLocalScopeFallbackText.text =
                "Sin tiendas exactas en $cityLabel; mostrando negocios cercanos en $regionLabel."
            binding.layoutLocalFallbackActions.visibility = View.GONE
        } else {
            binding.cardLocalScopeFallback.visibility = View.GONE
        }

        filterDataByMode()
    }

    private fun showMarketplaceScopeBottomSheet() {
        if (!isAdded) return
        val ctx = requireContext()
        val sheetBinding = BottomSheetMarketplaceScopeBinding.inflate(layoutInflater)
        val dialog = BottomSheetDialog(ctx)
        dialog.setContentView(sheetBinding.root)

        val cached = com.gomezmart.app.util.AppLocationEngine.getCachedLocation(ctx)
        val countryCode = cached.resolvedCountryCode
        val flag = MarketplaceGeoHelper.countryFlagEmoji(countryCode)
        val countryName = cached.resolvedCountryName
        val cityLabel = cached.cleanCity

        sheetBinding.tvSheetCountryFlag.text = flag
        sheetBinding.tvSheetLocationTitle.text = if (cityLabel.isNotEmpty()) {
            "$cityLabel, $countryName"
        } else {
            countryName
        }
        sheetBinding.tvSheetLocationRegion.text = when {
            cached.region.isNotEmpty() && !cached.region.equals(cityLabel, ignoreCase = true) ->
                "${cached.region} · $countryName"
            cached.isPrecise -> "Coordenadas GPS activas"
            else -> "Detectada automáticamente por red"
        }

        if (cached.isPrecise) {
            sheetBinding.tvSheetAccuracyBadge.text = "GPS preciso"
            sheetBinding.tvSheetAccuracyBadge.setTextColor(ContextCompat.getColor(ctx, R.color.emerald_600))
            sheetBinding.tvSheetAccuracyHint.text =
                "Tu GPS está activo para mostrar tiendas locales, distancias exactas y acelerar entregas."
        } else {
            sheetBinding.tvSheetAccuracyBadge.text = "General"
            sheetBinding.tvSheetAccuracyBadge.setTextColor(ContextCompat.getColor(ctx, R.color.purple_700))
            sheetBinding.tvSheetAccuracyHint.text =
                "Activa el GPS preciso para ver distancias exactas en km y acelerar tus entregas."
        }

        sheetBinding.btnSheetDetectGps.setOnClickListener {
            dialog.dismiss()
            detectUserLocation(userInitiated = true)
        }
        sheetBinding.btnSheetManageAddresses.setOnClickListener {
            dialog.dismiss()
            startActivity(Intent(ctx, ManageLocationsActivity::class.java))
        }

        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        dialog.show()
    }

    private fun detectUserLocation(userInitiated: Boolean = true) {
        val ctx = context ?: return
        if (isDetectingLocation) return

        if (!com.gomezmart.app.util.AppLocationEngine.hasAnyLocationPermission(ctx)) {
            if (userInitiated) {
                locationPermissionLauncher.launch(
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    )
                )
            } else {
                resolveGeneralLocationSilently(showToast = false)
            }
            return
        }

        // Si el GPS del sistema está apagado y el usuario pidió actualizar, avisar y usar ubicación general mientras tanto
        if (userInitiated && !com.gomezmart.app.util.AppLocationEngine.isSystemLocationEnabled(ctx)) {
            Toast.makeText(
                ctx,
                "Enciende la Ubicación del teléfono para GPS preciso; actualizando por red...",
                Toast.LENGTH_SHORT
            ).show()
            resolveGeneralLocationSilently(showToast = true)
            return
        }

        isDetectingLocation = true
        if (userInitiated && _binding != null) {
            binding.btnLocalUseGps.isEnabled = false
            binding.btnLocalUseGps.text = getString(R.string.mk_gps_getting)
        }

        val appCtx = ctx.applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val resolved = com.gomezmart.app.util.AppLocationEngine.resolvePreciseGpsLocation(appCtx)
                    ?: com.gomezmart.app.util.AppLocationEngine.resolveGeneralLocation(appCtx, forceRefresh = userInitiated)
                if (isAdded && _binding != null) {
                    applyResolvedLocation(resolved, showToast = userInitiated)
                }
            } finally {
                isDetectingLocation = false
                if (isAdded && _binding != null) {
                    binding.btnLocalUseGps.isEnabled = true
                    binding.btnLocalUseGps.text = getString(R.string.mk_gps_detect)
                }
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == 101 && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            detectUserLocation(userInitiated = true)
        }
    }

    override fun onResume() {
        super.onResume()
        syncStatusBarAppearance()
        
        val oldCity = buyerCity
        val oldZip = buyerPostalCode
        val oldCountry = buyerCountry
        loadSavedLocation()
        
        if (needsMarketplaceRefresh || buyerCity != oldCity || buyerPostalCode != oldZip || buyerCountry != oldCountry || allStores.isEmpty()) {
            val isRefreshOnly = needsMarketplaceRefresh && allStores.isNotEmpty()
            needsMarketplaceRefresh = false
            loadData(isPullToRefresh = isRefreshOnly)
        } else {
            loadRecentlyViewed()
            loadFollowedStoresUpdates()
        }
    }

    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun setupCategoryTabs() {
        binding.hsvCategoryTabs.setOnTouchListener { v, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            false
        }

        val tabs = listOf(
            binding.tabAll to "ALL",
            binding.tabProducts to "PRODUCTS",
            binding.tabHotel to "HOTEL",
            binding.tabLoans to "LOANS",
            binding.tabFollowing to "FOLLOWING"
        )
        tabs.forEach { (view, mode) ->
            view.setOnClickListener {
                if (currentMode == mode) return@setOnClickListener
                currentMode = mode
                updateTabStyles()
                filterDataByMode()
            }
        }
        updateTabStyles()
    }

    private fun updateTabStyles() {
        val ctx = context ?: return
        val tabs = listOf(
            binding.tabAll to "ALL",
            binding.tabProducts to "PRODUCTS",
            binding.tabHotel to "HOTEL",
            binding.tabLoans to "LOANS",
            binding.tabFollowing to "FOLLOWING"
        )
        val activeTextColor = ContextCompat.getColor(ctx, R.color.white)
        val idleTextColor = ContextCompat.getColor(ctx, R.color.slate_600)
        tabs.forEach { (view, mode) ->
            if (mode == currentMode) {
                view.setBackgroundResource(R.drawable.bg_marketplace_chip_active)
                view.setTextColor(activeTextColor)
                view.setTypeface(null, Typeface.BOLD)
                view.elevation = 2f * resources.displayMetrics.density
                view.alpha = 1.0f
            } else {
                view.setBackgroundResource(R.drawable.bg_marketplace_chip_idle)
                view.setTextColor(idleTextColor)
                view.setTypeface(null, Typeface.NORMAL)
                view.elevation = 0f
                view.alpha = 1.0f
            }
        }
    }

    private fun filterDataByMode() {
        lifecycleScope.launch {
            filterDataByModeAsync()
        }
    }

    private suspend fun filterDataByModeAsync() {
        if (_binding == null) return
        
        val q = searchQuery.lowercase(Locale.getDefault()).trim()
        val currentProductsCopy = ArrayList(allMarketplaceProducts)
        val hotelRoomTypesCopy = hotelRoomTypesByStore
        val currentStoresCopy = ArrayList(allStores)
        val followedIdsCopy = followedStoreIds
        val mode = currentMode

        val (useProductGrid, filteredProducts, filteredStores) = withContext(Dispatchers.Default) {
            if (mode == "FOLLOWING") {
                val followedProducts = currentProductsCopy.filter { it.storeId in followedIdsCopy }
                val followedStores = currentStoresCopy.filter { it.id in followedIdsCopy }
                if (followedProducts.isNotEmpty()) {
                    val filtered = if (q.isEmpty()) followedProducts else followedProducts.filter {
                        com.gomezmart.app.util.HotelMarketplaceHelper.matchesSearchQuery(it, q, hotelRoomTypesCopy)
                    }
                    Triple(true, filtered, emptyList<StoreModel>())
                } else {
                    val filtered = if (q.isEmpty()) followedStores else followedStores.filter {
                        it.name.lowercase(Locale.getDefault()).contains(q) ||
                        it.address.lowercase(Locale.getDefault()).contains(q) ||
                        it.description.lowercase(Locale.getDefault()).contains(q)
                    }
                    Triple(false, emptyList<MarketplaceProduct>(), filtered)
                }
            } else {
                val modeProducts = if (mode == "ALL") {
                    currentProductsCopy
                } else {
                    currentProductsCopy.filter { it.storeType == mode }
                }

                val useGrid = mode == "ALL" || mode == "HOTEL" || mode == "PRODUCTS" || modeProducts.isNotEmpty()

                if (useGrid) {
                    val filtered = if (q.isEmpty()) {
                        modeProducts
                    } else {
                        modeProducts.filter {
                            com.gomezmart.app.util.HotelMarketplaceHelper.matchesSearchQuery(it, q, hotelRoomTypesCopy)
                        }
                    }
                    Triple(true, filtered, emptyList<StoreModel>())
                } else {
                    val modeStores = currentStoresCopy.filter { it.businessType == mode }
                    val filtered = if (q.isEmpty()) {
                        modeStores
                    } else {
                        modeStores.filter {
                            it.name.lowercase(Locale.getDefault()).contains(q) ||
                            it.address.lowercase(Locale.getDefault()).contains(q) ||
                            it.description.lowercase(Locale.getDefault()).contains(q)
                        }
                    }
                    Triple(false, emptyList<MarketplaceProduct>(), filtered)
                }
            }
        }

        if (_binding == null) return

        val showFollowedUpdates = q.isEmpty() && (currentMode == "ALL" || currentMode == "FOLLOWING") && followedStoreUpdates.isNotEmpty()
        binding.layoutFollowedUpdatesHeader.visibility = if (showFollowedUpdates) View.VISIBLE else View.GONE
        binding.rvFollowedUpdates.visibility = if (showFollowedUpdates) View.VISIBLE else View.GONE

        if (useProductGrid) {
            val showRecentShops = q.isEmpty() && currentMode == "ALL" && allStores.isNotEmpty()
            binding.layoutRecentShopsHeader.visibility = if (showRecentShops) View.VISIBLE else View.GONE
            binding.rvRecentShops.visibility = if (showRecentShops) View.VISIBLE else View.GONE
            binding.layoutRecentlyViewedHeader.visibility = if (q.isEmpty() && currentMode == "ALL" && recentlyViewedAdapter.itemCount > 0) View.VISIBLE else View.GONE
            binding.rvRecentlyViewed.visibility = if (q.isEmpty() && currentMode == "ALL" && recentlyViewedAdapter.itemCount > 0) View.VISIBLE else View.GONE

            val resolvedCountryName = MarketplaceGeoHelper.resolveCountryName(
                buyerCountry,
                MarketplaceGeoHelper.resolveCountryCode(buyerCountry)
            )
            val scopeExploreLabel = when (currentScope) {
                MarketplaceGeoHelper.MarketScope.LOCAL -> {
                    val c = MarketplaceGeoHelper.cleanCityLabel(buyerCity)
                    val r = MarketplaceGeoHelper.cleanCityLabel(buyerRegion)
                    when {
                        lastGeoResult.usedRegionFallback && r.isNotEmpty() -> getString(R.string.mk_explore_in, r)
                        c.isNotEmpty() -> getString(R.string.mk_explore_in, c)
                        else -> getString(R.string.mk_explore_near)
                    }
                }
                MarketplaceGeoHelper.MarketScope.NATIONAL -> getString(R.string.mk_explore_in, resolvedCountryName)
                MarketplaceGeoHelper.MarketScope.GLOBAL -> getString(R.string.mk_explore_world)
            }
            val feedTitle = when {
                q.isNotEmpty() -> getString(R.string.mk_results_for, q)
                currentMode == "FOLLOWING" -> "De tiendas que sigues"
                currentMode == "HOTEL" -> "Alojamientos disponibles"
                currentMode == "PRODUCTS" -> when (currentScope) {
                    MarketplaceGeoHelper.MarketScope.GLOBAL -> getString(R.string.mk_products_world)
                    MarketplaceGeoHelper.MarketScope.NATIONAL -> getString(R.string.mk_products_in, resolvedCountryName)
                    MarketplaceGeoHelper.MarketScope.LOCAL -> getString(R.string.mk_products_zone)
                }
                currentMode == "LOANS" -> "Servicios de préstamos"
                else -> scopeExploreLabel
            }
            binding.tvMainFeedTitle.text = feedTitle
            binding.tvMainFeedCount.text = resources.getQuantityString(R.plurals.mk_available_count, filteredProducts.size, filteredProducts.size)
            binding.tvMainFeedCount.visibility = if (filteredProducts.isNotEmpty()) View.VISIBLE else View.GONE
            binding.layoutMainFeedHeader.visibility = if (filteredProducts.isNotEmpty()) View.VISIBLE else View.GONE
            
            if (binding.rvMarketplaceGrid.adapter != marketplaceAdapter) {
                binding.rvMarketplaceGrid.adapter = marketplaceAdapter
            }
            ensureMarketplaceStaggeredGrid()
            
            if (filteredProducts.isEmpty()) {
                binding.layoutEmptyMarketplace.visibility = View.VISIBLE
                val localCity = MarketplaceGeoHelper.cleanCityLabel(buyerCity)
                val emptyTitle = when {
                    currentMode == "FOLLOWING" -> getString(R.string.mk_empty_following_title)
                    currentScope == MarketplaceGeoHelper.MarketScope.LOCAL && localCity.isNotEmpty() && q.isEmpty() ->
                        getString(R.string.mk_empty_no_business_in, localCity)
                    currentMode == "HOTEL" -> getString(R.string.mk_empty_no_hotels)
                    currentMode == "PRODUCTS" -> getString(R.string.mk_empty_no_products)
                    currentMode == "LOANS" -> getString(R.string.mk_empty_no_services)
                    else -> getString(R.string.mk_empty_nothing)
                }
                val emptySub = when {
                    currentMode == "FOLLOWING" -> getString(R.string.mk_empty_following_sub)
                    currentScope == MarketplaceGeoHelper.MarketScope.LOCAL && localCity.isNotEmpty() && q.isEmpty() ->
                        getString(R.string.mk_empty_try_wider)
                    currentMode == "HOTEL" -> getString(R.string.mk_empty_soon_hotels)
                    currentMode == "PRODUCTS" -> getString(R.string.mk_empty_soon_products_here)
                    currentMode == "LOANS" -> getString(R.string.mk_empty_soon_loans)
                    else -> getString(R.string.mk_empty_soon_products)
                }
                binding.tvEmptyMarketplaceTitle.text = emptyTitle
                binding.tvEmptyMarketplaceSub.text = emptySub
                binding.rvMarketplaceGrid.visibility = View.GONE
            } else {
                binding.layoutEmptyMarketplace.visibility = View.GONE
                binding.rvMarketplaceGrid.visibility = View.VISIBLE
            }
            
            // Intercala 1:1 y 16:9 y equilibra columnas de la grilla escalonada.
            val displayedProducts = com.gomezmart.app.util.MarketplaceGridOrganizer
                .arrange(filteredProducts) { it.storeType != "HOTEL" && it.resolvedCardFormat() == com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat.LANDSCAPE_16_9 }
                .take(visibleProductLimit)
            marketplaceAdapter.updateData(displayedProducts)
            
            updatePaginationUI(filteredProducts.size, visibleProductLimit)
        } else {
            binding.layoutRecentShopsHeader.visibility = View.GONE
            binding.rvRecentShops.visibility = View.GONE
            binding.layoutRecentlyViewedHeader.visibility = View.GONE
            binding.rvRecentlyViewed.visibility = View.GONE

            val storeFeedTitle = when {
                q.isNotEmpty() -> getString(R.string.mk_businesses_for, q)
                currentMode == "HOTEL" -> getString(R.string.mk_hotels_title)
                currentMode == "LOANS" -> getString(R.string.mk_loans_title)
                currentMode == "FOLLOWING" -> getString(R.string.mk_following_title)
                else -> getString(R.string.mk_businesses_available)
            }
            binding.tvMainFeedTitle.text = storeFeedTitle
            binding.tvMainFeedCount.text = resources.getQuantityString(R.plurals.mk_business_count, filteredStores.size, filteredStores.size)
            binding.tvMainFeedCount.visibility = if (filteredStores.isNotEmpty()) View.VISIBLE else View.GONE
            binding.layoutMainFeedHeader.visibility = if (filteredStores.isNotEmpty()) View.VISIBLE else View.GONE
            
            if (binding.rvMarketplaceGrid.adapter != storesAdapter) {
                binding.rvMarketplaceGrid.adapter = storesAdapter
                binding.rvMarketplaceGrid.layoutManager = LinearLayoutManager(requireContext())
            }
            
            if (filteredStores.isEmpty()) {
                binding.layoutEmptyMarketplace.visibility = View.VISIBLE
                if (currentMode == "FOLLOWING") {
                    binding.tvEmptyMarketplaceTitle.text = getString(R.string.mk_empty_following_title)
                    binding.tvEmptyMarketplaceSub.text = getString(R.string.mk_empty_following_sub)
                } else {
                    binding.tvEmptyMarketplaceTitle.text = getString(R.string.mk_empty_no_business)
                    binding.tvEmptyMarketplaceSub.text = getString(R.string.mk_empty_soon_business)
                }
                binding.rvMarketplaceGrid.visibility = View.GONE
            } else {
                binding.layoutEmptyMarketplace.visibility = View.GONE
                binding.rvMarketplaceGrid.visibility = View.VISIBLE
            }
            
            val displayedStores = filteredStores.take(visibleStoreLimit)
            storesAdapter.setStores(displayedStores)
            
            updatePaginationUI(filteredStores.size, visibleStoreLimit)
        }
    }

    private fun updatePaginationUI(totalItems: Int, currentLimit: Int) {
        if (_binding == null) return
        if (totalItems > currentLimit) {
            binding.btnLoadMoreMarketplace.visibility = View.VISIBLE
            binding.tvNoMoreProductsMarketplace.visibility = View.GONE
        } else if (totalItems > 0) {
            binding.btnLoadMoreMarketplace.visibility = View.GONE
            binding.tvNoMoreProductsMarketplace.visibility = View.VISIBLE
        } else {
            binding.btnLoadMoreMarketplace.visibility = View.GONE
            binding.tvNoMoreProductsMarketplace.visibility = View.GONE
        }
    }

    private fun setupRecyclerViews() {
        searchSuggestionsAdapter = SearchSuggestionsAdapter { product ->
            openProductDetail(product)
            clearSearchAndHideKeyboard()
        }
        binding.rvSearchResultsList.layoutManager = LinearLayoutManager(requireContext())
        binding.rvSearchResultsList.adapter = searchSuggestionsAdapter

        marketplaceAdapter = MarketplaceAdapter { openProductDetail(it) }
        storesAdapter = StoreAdapter { 
            val intent = Intent(requireContext(), StoreProfileActivity::class.java).apply {
                putExtra("STORE_ID", it.id)
                putExtra("STORE_NAME", it.name)
                putExtra("FORCE_RUBRO", it.businessType)
            }
            (activity as? BaseActivity)?.startActivityWithFade(intent)
        }
        recentShopsAdapter = RecentShopsAdapter { 
            val intent = Intent(requireContext(), StoreProfileActivity::class.java).apply {
                putExtra("STORE_ID", it.id)
                putExtra("STORE_NAME", it.name)
                putExtra("FORCE_RUBRO", it.businessType)
            }
            (activity as? BaseActivity)?.startActivityWithFade(intent)
        }
        binding.rvRecentShops.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.rvRecentShops.adapter = recentShopsAdapter

        followedUpdatesAdapter = FollowedUpdatesAdapter { update ->
            if (!update.productId.isNullOrBlank()) {
                val matched = allMarketplaceProducts.firstOrNull { it.id == update.productId && it.storeId == update.storeId }
                if (matched != null) {
                    openProductDetail(matched)
                    return@FollowedUpdatesAdapter
                }
            }
            val intent = Intent(requireContext(), StoreProfileActivity::class.java).apply {
                putExtra("STORE_ID", update.storeId)
                putExtra("STORE_NAME", update.storeName)
                putExtra("FORCE_RUBRO", update.storeType)
            }
            (activity as? BaseActivity)?.startActivityWithFade(intent)
        }
        binding.rvFollowedUpdates.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.rvFollowedUpdates.adapter = followedUpdatesAdapter
        
        val itemTouchInterceptor = object : RecyclerView.OnItemTouchListener {
            private var startX = 0f
            private var startY = 0f
            private val touchSlop = ViewConfiguration.get(requireContext()).scaledTouchSlop
            private var parentViewPager: ViewPager2? = null

            override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
                if (parentViewPager == null) {
                    parentViewPager = activity?.findViewById(R.id.buyerViewPager)
                }

                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        startX = e.x
                        startY = e.y
                        // Bloquear temporalmente la navegación por pestañas de ViewPager2 para evitar cambiar al Chat accidentalmente
                        parentViewPager?.isUserInputEnabled = false
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = abs(e.x - startX)
                        val dy = abs(e.y - startY)
                        if (dx > touchSlop || dy > touchSlop) {
                            if (dy > dx) {
                                // Desplazamiento predominantemente vertical -> permitir a NestedScrollView desplazarse
                                rv.parent.requestDisallowInterceptTouchEvent(false)
                            } else {
                                // Desplazamiento predominantemente horizontal -> mantener evento para la lista horizontal
                                rv.parent.requestDisallowInterceptTouchEvent(true)
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        // Restaurar la navegación del ViewPager2
                        parentViewPager?.isUserInputEnabled = true
                        rv.parent.requestDisallowInterceptTouchEvent(false)
                    }
                }
                return false
            }
            override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {}
            override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}
        }
        
        binding.rvRecentShops.addOnItemTouchListener(itemTouchInterceptor)
        binding.rvFollowedUpdates.addOnItemTouchListener(itemTouchInterceptor)

        recentlyViewedAdapter = RecentlyViewedAdapter { openProductDetail(it) }
        binding.rvRecentlyViewed.apply {
            setHasFixedSize(false)
            setItemViewCacheSize(10)
            layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
            adapter = recentlyViewedAdapter
            addOnItemTouchListener(itemTouchInterceptor)
        }

        binding.rvRecentShops.apply {
            setHasFixedSize(false)
            setItemViewCacheSize(10)
        }

        binding.rvMarketplaceGrid.apply {
            setHasFixedSize(false)
            setItemViewCacheSize(20)
            recycledViewPool.setMaxRecycledViews(0, 30)
            adapter = marketplaceAdapter
        }
        ensureMarketplaceStaggeredGrid()
    }

    /** Grilla escalonada de 2 columnas con separación de 10dp (se configura una sola vez). */
    private fun ensureMarketplaceStaggeredGrid() {
        if (_binding == null) return
        val rv = binding.rvMarketplaceGrid
        if (rv.layoutManager !is androidx.recyclerview.widget.StaggeredGridLayoutManager) {
            rv.layoutManager = com.gomezmart.app.util.ProductGridSpacingDecoration.staggeredTwoColumns()
        }
        com.gomezmart.app.util.ProductGridSpacingDecoration.applyTo(rv, 10f)
    }

    private fun openProductDetail(p: MarketplaceProduct) {
        // Hospedajes: abre la vista previa rápida (BottomSheet minimalista con portada, logo,
        // 2 tipos de habitación lado a lado y acciones: Ver página, Consultar y Cerrar).
        if (com.gomezmart.app.util.HotelMarketplaceHelper.isHotelStoreCard(p) ||
            (p.storeType == "HOTEL" && p.roomTypeId.isNotBlank())
        ) {
            val hostActivity = activity ?: return
            val cached = com.gomezmart.app.dialog.HotelMarketplacePreviewSheet.getCachedMedia(p.storeId)
            val matchingStore = allStores.firstOrNull {
                it.id == p.storeId && it.businessType.equals("HOTEL", ignoreCase = true)
            } ?: allPublishedStoresGlobal.firstOrNull {
                it.id == p.storeId && it.businessType.equals("HOTEL", ignoreCase = true)
            }
            val bestCover = p.photoUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: matchingStore?.coverUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: cached?.coverUrl?.takeIf { it.isNotBlank() }
            val bestLogo = p.storeLogoUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: matchingStore?.logoUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: cached?.logoUrl?.takeIf { it.isNotBlank() }
            val enrichedCard = p.copy(
                photoUrl = bestCover ?: p.photoUrl,
                storeLogoUrl = bestLogo ?: p.storeLogoUrl
            )
            com.gomezmart.app.dialog.HotelMarketplacePreviewSheet.show(
                activity = hostActivity,
                hotelCard = enrichedCard,
                roomTypes = hotelRoomTypesByStore[p.storeId].orEmpty()
            )
            return
        }
        saveToRecentlyViewed(p)
        val intent = Intent(requireContext(), ProductDetailActivity::class.java).apply {
            putExtra("PROD_ID", p.id)
            putExtra("PROD_NAME", p.name)
            putExtra("PROD_DESC", p.description)
            putExtra("PROD_PRICE", p.price)
            putExtra("PROD_CAT", p.category)
            putExtra("PROD_PHOTO", p.photoUrl)
            putExtra("PROD_ASPECT", p.cardAspectRatio)
            putStringArrayListExtra("PROD_PHOTOS", ArrayList(p.resolvedPhotoUrls()))
            putExtra("STORE_ID", p.storeId)
            putExtra("STORE_NAME", p.storeName)
            putExtra("STORE_ADDR", p.storeAddress)
            putExtra("STORE_LOGO", p.storeLogoUrl)
            putExtra("STORE_TYPE", p.storeType)
            putExtra("STORE_VERIFIED", p.isStoreVerified)
            putExtra("STORE_PLAN_TIER", p.storePlanTier)
            putExtra("STORE_PLAN_EXPIRES_AT", p.storePlanExpiresAt)
        }
        (activity as? BaseActivity)?.startActivityWithFade(intent)
    }

    private fun saveToRecentlyViewed(product: MarketplaceProduct) {
        val appContext = context?.applicationContext ?: return
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            try {
                val prefs = appContext.getSharedPreferences("BuyerPrefs", Context.MODE_PRIVATE)
                val json = prefs.getString("recently_viewed", null)
                val gson = Gson()
                val list: MutableList<MarketplaceProduct> = if (json != null) gson.fromJson(json, Array<MarketplaceProduct>::class.java)?.toMutableList() ?: mutableListOf() else mutableListOf()
                list.removeAll { it.id == product.id }
                list.add(0, product)
                if (list.size > 10) list.removeAt(list.size - 1)
                prefs.edit().putString("recently_viewed", gson.toJson(list)).apply()
            } catch (e: Exception) {}
        }
    }

    private fun loadRecentlyViewed() {
        val appContext = context?.applicationContext ?: return
        val productsSnapshot = ArrayList(allMarketplaceProducts)
        val publishedKeysSnapshot = publishedStoreKeys
        val unpublishedKeysSnapshot = unpublishedStoreKeys
        val serverLoaded = hasLoadedStoresFromServer
        val truncated = storesSnapWasTruncated
        val storeCurrencyById = allPublishedStoresGlobal.associate { it.id to it.currencyCode }
        viewLifecycleOwner.lifecycleScope.launch {
            val enrichedList = withContext(Dispatchers.IO) {
                try {
                    val prefs = appContext.getSharedPreferences("BuyerPrefs", Context.MODE_PRIVATE)
                    val json = prefs.getString("recently_viewed", null)
                    val list: List<MarketplaceProduct> = if (json != null) Gson().fromJson(json, Array<MarketplaceProduct>::class.java)?.toList() ?: emptyList() else emptyList()
                    list.filter { recent ->
                        if (recent.storeId.isBlank() || recent.storeId == "local") return@filter false
                        val key = recent.storeId to recent.storeType.uppercase(Locale.ROOT)
                        if (key in unpublishedKeysSnapshot) return@filter false
                        if (serverLoaded && !truncated && key !in publishedKeysSnapshot) return@filter false
                        true
                    }.map { recent ->
                        val live = productsSnapshot.firstOrNull { it.id == recent.id && (recent.storeId.isBlank() || it.storeId == recent.storeId) }
                        // Los vistos antes de guardar la moneda no la traen (Gson la deja null).
                        @Suppress("SENSELESS_COMPARISON", "UNNECESSARY_SAFE_CALL")
                        val savedCurrency: String = recent.currencyCode?.takeIf { it.isNotBlank() }.orEmpty()
                        val currency = live?.currencyCode?.takeIf { it.isNotBlank() }
                            ?: savedCurrency.ifBlank { storeCurrencyById[recent.storeId].orEmpty() }
                        if (live != null) {
                            recent.copy(averageRating = live.averageRating, reviewCount = live.reviewCount, currencyCode = currency)
                        } else {
                            recent.copy(currencyCode = currency)
                        }
                    }
                } catch (e: Exception) {
                    emptyList()
                }
            }

            if (!isAdded || _binding == null) return@launch

            if (enrichedList.isEmpty()) {
                binding.layoutRecentlyViewedHeader.visibility = View.GONE
                binding.rvRecentlyViewed.visibility = View.GONE
                recentlyViewedAdapter.updateData(emptyList())
            } else {
                if (currentMode == "ALL" && searchQuery.isEmpty()) {
                    binding.layoutRecentlyViewedHeader.visibility = View.VISIBLE
                    binding.rvRecentlyViewed.visibility = View.VISIBLE
                }
                recentlyViewedAdapter.updateData(enrichedList.take(4))
            }
        }
    }

    private var lastTopSwipeTime = 0L

    private fun setupListeners() {
        // Mecánica de doble desliz consecutivo en el tope para evitar refrescos accidentales
        binding.swipeRefreshMarketplace.setDistanceToTriggerSync(350)
        binding.swipeRefreshMarketplace.isEnabled = false

        binding.nsvMarketplaceMain.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            if (scrollY > 0) {
                binding.swipeRefreshMarketplace.isEnabled = false
            }
        }

        binding.nsvMarketplaceMain.setOnTouchListener { _, event ->
            if (binding.nsvMarketplaceMain.scrollY == 0 && appBarVerticalOffset == 0) {
                if (event.action == MotionEvent.ACTION_DOWN) {
                    val now = System.currentTimeMillis()
                    if (now - lastTopSwipeTime < 2500) {
                        binding.swipeRefreshMarketplace.isEnabled = true
                    } else {
                        lastTopSwipeTime = now
                        binding.swipeRefreshMarketplace.isEnabled = false
                    }
                }
            } else {
                binding.swipeRefreshMarketplace.isEnabled = false
            }
            false
        }

        binding.swipeRefreshMarketplace.setOnRefreshListener {
            visibleProductLimit = PAGE_SIZE
            visibleStoreLimit = PAGE_SIZE
            loadData(isPullToRefresh = true)
        }
        binding.btnOpenMenu.setOnClickListener { (activity as? BuyerHomeActivity)?.openDrawer() }
        binding.tvViewHistory.setOnClickListener {
            startActivity(Intent(requireContext(), ViewedHistoryActivity::class.java))
        }
        binding.btnLocationSelector.setOnClickListener {
            showMarketplaceScopeBottomSheet()
        }
        binding.btnScopeLocal.setOnClickListener {
            setMarketScope(MarketplaceGeoHelper.MarketScope.LOCAL)
        }
        binding.btnScopeNational.setOnClickListener {
            setMarketScope(MarketplaceGeoHelper.MarketScope.NATIONAL)
        }
        binding.btnScopeGlobal.setOnClickListener {
            setMarketScope(MarketplaceGeoHelper.MarketScope.GLOBAL)
        }
        binding.btnLocalUseGps.setOnClickListener {
            detectUserLocation(userInitiated = true)
        }
        binding.btnFavorites.setOnClickListener {
            startActivity(Intent(requireContext(), BuyerFavoritesActivity::class.java))
        }
        binding.etSearchMarketplace.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                binding.appBarMarketplace.setExpanded(true, true)
                expandSearchBar(true)
                binding.btnSearchClearMarketplace.visibility = View.VISIBLE
                if (searchQuery.isNotEmpty()) {
                    binding.layoutSearchSuggestions.visibility = View.VISIBLE
                    hideMainFeedViews()
                }
            } else {
                if (searchQuery.isEmpty()) {
                    expandSearchBar(false)
                }
                binding.layoutSearchSuggestions.visibility = View.GONE
                restoreMainFeedViews()
            }
        }

        binding.etSearchMarketplace.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER && event.action == android.view.KeyEvent.ACTION_DOWN)) {
                performSearchSubmit()
                true
            } else false
        }

        binding.btnSearchClearMarketplace.setOnClickListener {
            clearSearchAndHideKeyboard()
        }

        binding.etSearchMarketplace.addTextChangedListener { text ->
            onSearchInputChanged(text.toString())
        }

        binding.btnLoadMoreMarketplace.setOnClickListener {
            if (currentMode == "ALL") {
                visibleProductLimit += PAGE_SIZE
            } else {
                visibleStoreLimit += PAGE_SIZE
            }
            filterDataByMode()
        }
    }

    private var searchJob: Job? = null

    private fun onSearchInputChanged(text: String) {
        searchQuery = text.trim()
        
        // La "X" permanece visible mientras la barra esté expandida en modo búsqueda
        if (isSearchBarExpanded) {
            binding.btnSearchClearMarketplace.visibility = View.VISIBLE
        }

        if (searchQuery.isNotEmpty()) {
            expandSearchBar(true)
            binding.btnSearchClearMarketplace.visibility = View.VISIBLE
            binding.layoutSearchSuggestions.visibility = View.VISIBLE
            hideMainFeedViews()
            
            searchJob?.cancel()
            searchJob = lifecycleScope.launch {
                delay(100)
                val q = searchQuery.lowercase(Locale.getDefault())
                val productsCopy = ArrayList(allMarketplaceProducts)
                val hotelRoomTypesCopy = hotelRoomTypesByStore
                val filtered = withContext(Dispatchers.Default) {
                    productsCopy.filter { p ->
                        com.gomezmart.app.util.HotelMarketplaceHelper.matchesSearchQuery(p, q, hotelRoomTypesCopy)
                    }
                }
                if (!isActive || _binding == null) return@launch
                searchSuggestionsAdapter.updateData(filtered)
                binding.tvNoSearchResults.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
                binding.rvSearchResultsList.visibility = if (filtered.isNotEmpty()) View.VISIBLE else View.GONE
            }
        } else {
            searchJob?.cancel()
            binding.layoutSearchSuggestions.visibility = View.GONE
            restoreMainFeedViews()
            
            // Filtrado asincrónico fluido al borrar la última letra
            searchJob = lifecycleScope.launch {
                filterDataByModeAsync()
            }
        }
    }

    private var isSearchBarExpanded = false

    private fun expandSearchBar(expand: Boolean) {
        if (_binding == null || isSearchBarExpanded == expand) return
        isSearchBarExpanded = expand
        binding.btnSearchClearMarketplace.visibility = if (expand) View.VISIBLE else View.GONE
    }

    private fun performSearchSubmit() {
        searchJob?.cancel()
        hideKeyboard()
        binding.etSearchMarketplace.clearFocus()
        binding.layoutSearchSuggestions.visibility = View.GONE
        restoreMainFeedViews()
        filterDataByMode()
        if (searchQuery.isEmpty()) {
            expandSearchBar(false)
        }
    }

    private fun clearSearchAndHideKeyboard() {
        searchJob?.cancel()
        searchQuery = ""
        binding.etSearchMarketplace.setText("")
        binding.etSearchMarketplace.clearFocus()
        binding.btnSearchClearMarketplace.visibility = View.GONE
        binding.layoutSearchSuggestions.visibility = View.GONE
        expandSearchBar(false)
        hideKeyboard()
        restoreMainFeedViews()
        filterDataByMode()
    }

    private fun hideMainFeedViews() {
        binding.layoutRecentShopsHeader.visibility = View.GONE
        binding.rvRecentShops.visibility = View.GONE
        binding.layoutFollowedUpdatesHeader.visibility = View.GONE
        binding.rvFollowedUpdates.visibility = View.GONE
        binding.layoutRecentlyViewedHeader.visibility = View.GONE
        binding.rvRecentlyViewed.visibility = View.GONE
        binding.layoutMainFeedHeader.visibility = View.GONE
        binding.rvMarketplaceGrid.visibility = View.GONE
        binding.btnLoadMoreMarketplace.visibility = View.GONE
        binding.tvNoMoreProductsMarketplace.visibility = View.GONE
    }

    private fun restoreMainFeedViews() {
        binding.rvMarketplaceGrid.visibility = View.VISIBLE
    }

    private fun hideKeyboard() {
        val imm = requireContext().getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.etSearchMarketplace.windowToken, 0)
    }

    inner class SearchSuggestionsAdapter(
        private val onClick: (MarketplaceProduct) -> Unit
    ) : RecyclerView.Adapter<SearchSuggestionsAdapter.ViewHolder>() {

        private var items = listOf<MarketplaceProduct>()

        fun updateData(newList: List<MarketplaceProduct>) {
            if (items == newList) return
            val diffCallback = object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = items.size
                override fun getNewListSize(): Int = newList.size
                override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                    items[oldPos].id == newList[newPos].id && items[oldPos].storeId == newList[newPos].storeId
                override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean = items[oldPos] == newList[newPos]
            }
            val diffResult = DiffUtil.calculateDiff(diffCallback)
            items = newList.toList()
            diffResult.dispatchUpdatesTo(this)
        }

        inner class ViewHolder(val view: View) : RecyclerView.ViewHolder(view) {
            val tvName: TextView = view.findViewById(R.id.tvSuggestionName)
            val tvDetails: TextView = view.findViewById(R.id.tvSuggestionStoreAndPrice)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = layoutInflater.inflate(R.layout.item_search_suggestion, parent, false)
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            holder.tvName.text = item.name
            val ratingText = if (item.reviewCount > 0) " • ★ ${String.format(Locale.US, "%.1f", item.averageRating)} (${item.reviewCount})" else ""
            holder.tvDetails.text = if (com.gomezmart.app.util.HotelMarketplaceHelper.isHotelStoreCard(item)) {
                "Hospedaje • ${if (item.isAvailable) "Disponible" else "Sin disponibilidad"}$ratingText"
            } else {
                "${item.storeName} • ${com.gomezmart.app.util.CurrencyManager.format(item.price, com.gomezmart.app.util.CurrencyManager.intlSymbolFor(item.currencyCode))}$ratingText"
            }
            holder.itemView.setOnClickListener { onClick(item) }
        }

        override fun getItemCount() = items.size
    }

    private fun isNetworkAvailable(): Boolean {
        val connectivityManager = requireContext().getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = connectivityManager.activeNetwork ?: return false
        val capabilities = connectivityManager.getNetworkCapabilities(network) ?: return false
        return capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun loadData(isPullToRefresh: Boolean = false) {
        if (!isAdded || _binding == null || isLoadingData) return
        
        isLoadingData = true
        lastLoadTime = System.currentTimeMillis()
        visibleProductLimit = PAGE_SIZE
        visibleStoreLimit = PAGE_SIZE
        loadFollowedStoresUpdates()
        
        if (isPullToRefresh) {
            binding.swipeRefreshMarketplace.isRefreshing = true
        } else {
            // Ocultar el contenido principal durante la carga para evitar colisión visual
            binding.nsvMarketplaceMain.visibility = View.INVISIBLE
            binding.nsvMarketplaceMain.alpha = 0f
            binding.layoutLoadingStores.visibility = View.VISIBLE
            binding.layoutLoadingStores.alpha = 1f
            marketplaceAdapter.resetAnimation()
            storesAdapter.resetAnimation()
        }
        
        viewLifecycleOwner.lifecycleScope.launch {
            var renderedAny = false
            try {
                // 1. CARGA ULTRA RÁPIDA DESDE EL ÍNDICE DEDICADO `marketplace_stores` (CACHÉ 0ms)
                if (!isPullToRefresh) {
                    try {
                        val mktCacheSnap = db.collection("marketplace_stores").limit(200).get(Source.CACHE).await()
                        if (_binding != null && mktCacheSnap != null && !mktCacheSnap.isEmpty) {
                            processAndRenderMarketplaceIndex(mktCacheSnap, isPullToRefresh = false, enrichRatings = false, cacheOnly = true)
                            renderedAny = true
                        }
                    } catch (_: Exception) {
                        // Sin caché aún; intentará caché legacy o servidor
                    }
                    if (!renderedAny) {
                        try {
                            val cacheSnap = com.gomezmart.app.util.StoreSettingsAccess.publishedSettingsGroup(db).limit(200).get(Source.CACHE).await()
                            if (_binding != null && cacheSnap != null && !cacheSnap.isEmpty) {
                                processAndRenderStoresAndProducts(cacheSnap, isPullToRefresh = false, enrichRatings = false, cacheOnly = true)
                                renderedAny = true
                            }
                        } catch (_: Exception) {}
                    }
                }

                // Costos: si la caché local tiene datos de hace menos de STORES_FRESH_MS, no se vuelve a
                // pedir al servidor al reabrir el Mercado. Deslizar para refrescar siempre consulta.
                if (!isPullToRefresh && renderedAny && allMarketplaceProductsGlobal.isNotEmpty() && isServerSnapshotFresh()) {
                    hasLoadedStoresFromServer = true
                    storesSnapWasTruncated = marketplaceCachePrefs()?.getBoolean(KEY_STORES_TRUNCATED, false) ?: false
                    if (!usingProductIndex) enrichRatingsFromReviews(cacheOnly = true)
                    return@launch
                }

                if (!isNetworkAvailable()) {
                    binding.swipeRefreshMarketplace.isRefreshing = false
                    isLoadingData = false
                    showErrorMessage("Sin conexión a internet. Comprueba tu conexión e intenta nuevamente.")
                    return@launch
                }

                // 2. SINCRONIZACIÓN CON EL SERVIDOR (Prioridad: índice dedicado `marketplace_stores`)
                var loadedFromIndex = false
                try {
                    val mktServerSnap = db.collection("marketplace_stores").limit(200).get(Source.DEFAULT).await()
                    if (_binding != null && mktServerSnap != null && !mktServerSnap.isEmpty) {
                        hasLoadedStoresFromServer = true
                        storesSnapWasTruncated = mktServerSnap.size() >= 200
                        processAndRenderMarketplaceIndex(mktServerSnap, isPullToRefresh = isPullToRefresh, enrichRatings = true)
                        renderedAny = true
                        loadedFromIndex = true
                        markServerSnapshotLoaded(storesSnapWasTruncated)
                    }
                } catch (e: Exception) {
                    android.util.Log.w("BuyerMarketplaceFragment", "Fallback a settings por error en marketplace_stores: ${e.message}")
                }

                // 3. Respaldo transparente a `collectionGroup("settings")` si el índice aún no devuelve documentos
                if (!loadedFromIndex && _binding != null) {
                    var serverSnap: QuerySnapshot? = null
                    try {
                        serverSnap = com.gomezmart.app.util.StoreSettingsAccess.publishedSettingsGroup(db).limit(200).get(Source.DEFAULT).await()
                    } catch (e: Exception) {
                        android.util.Log.e("BuyerMarketplaceFragment", "Error querying collectionGroup settings: ${e.message}")
                    }

                    if (_binding != null && serverSnap != null) {
                        hasLoadedStoresFromServer = true
                        storesSnapWasTruncated = serverSnap.size() >= 200
                        processAndRenderStoresAndProducts(serverSnap, isPullToRefresh = isPullToRefresh, enrichRatings = true)
                        renderedAny = true
                        markServerSnapshotLoaded(storesSnapWasTruncated)
                    }
                }

                // Si no se obtuvieron productos (por reglas de permisos o filtrado), ejecutar respaldo SOLO sobre tiendas publicadas.
                // Con el índice de productos no hace falta: si viene vacío es que no hay productos publicados.
                if (_binding != null && !usingProductIndex && allMarketplaceProductsGlobal.isEmpty() && allPublishedStoresGlobal.isNotEmpty()) {
                    loadDirectInventoryFallback()
                    renderedAny = true
                }

            } catch (e: Exception) {
                e.printStackTrace()
            } finally {
                isLoadingData = false
                if (_binding != null) {
                    binding.swipeRefreshMarketplace.isRefreshing = false
                    binding.swipeRefreshMarketplace.isEnabled = false

                    if (!isPullToRefresh) {
                        if (!renderedAny || allMarketplaceProducts.isEmpty()) {
                            filterDataByMode()
                        }

                        // Ocultar pantalla de carga con desvanecimiento suave y revelar productos
                        binding.layoutLoadingStores.animate()
                            .alpha(0f)
                            .setDuration(250)
                            .withEndAction {
                                if (_binding != null) binding.layoutLoadingStores.visibility = View.GONE
                            }
                            .start()

                        binding.nsvMarketplaceMain.visibility = View.VISIBLE
                        binding.nsvMarketplaceMain.animate()
                            .alpha(1f)
                            .setDuration(350)
                            .start()
                    }
                }
            }
        }
    }

    private fun isStorePublished(doc: DocumentSnapshot): Boolean {
        if (doc.id == "business_info") return false
        if (com.gomezmart.app.util.ModerationReportHelper.isDocBanned(doc)) return false
        return when (val raw = doc.get("is_online")) {
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true)
            else -> false
        }
    }

    private fun isMatchingStoreForCollection(store: StoreModel, collName: String): Boolean {
        val sType = store.businessType.uppercase(Locale.ROOT)
        return when (collName) {
            "hotel_rooms", "hotel_room_types" -> sType == "HOTEL"
            "inventory", "products" -> sType != "HOTEL" && sType != "LOANS"
            else -> true
        }
    }

    private fun marketplaceCachePrefs(): android.content.SharedPreferences? =
        context?.applicationContext?.getSharedPreferences(MARKETPLACE_CACHE_PREFS, Context.MODE_PRIVATE)

    private fun isServerSnapshotFresh(): Boolean {
        val loadedAt = marketplaceCachePrefs()?.getLong(KEY_STORES_SERVER_AT, 0L) ?: 0L
        val age = System.currentTimeMillis() - loadedAt
        return loadedAt > 0L && age in 0 until STORES_FRESH_MS
    }

    private fun markServerSnapshotLoaded(truncated: Boolean) {
        marketplaceCachePrefs()?.edit()
            ?.putLong(KEY_STORES_SERVER_AT, System.currentTimeMillis())
            ?.putBoolean(KEY_STORES_TRUNCATED, truncated)
            ?.apply()
    }

    /**
     * Productos del Mercado. Primero el índice `marketplace_products` (caché local + solo cambios);
     * si aún no existe, la carga antigua por `collectionGroup`.
     *
     * @param cacheOnly true = solo caché local, sin lecturas cobradas (pintado instantáneo).
     */
    private suspend fun fetchAllProductsParallel(
        publishedStores: List<StoreModel>,
        cacheOnly: Boolean = false
    ): List<MarketplaceProduct> {
        if (publishedStores.isEmpty()) return emptyList()
        val appCtx = context?.applicationContext ?: return emptyList()

        val indexDocs = runCatching {
            com.gomezmart.app.util.MarketplaceProductIndex.load(appCtx, db, cacheOnly)
        }.getOrNull()
        if (indexDocs != null) {
            usingProductIndex = true
            return withContext(Dispatchers.Default) { buildProductsFromIndex(indexDocs, publishedStores) }
        }
        usingProductIndex = false
        return fetchLegacyProducts(publishedStores, cacheOnly)
    }

    private fun buildProductsFromIndex(
        indexDocs: List<DocumentSnapshot>,
        publishedStores: List<StoreModel>
    ): List<MarketplaceProduct> {
        val storesById = publishedStores.groupBy { it.id }
        return indexDocs.mapNotNull { pDoc ->
            val ownerUid = pDoc.getString("ownerUid").orEmpty()
            val productId = pDoc.getString("productId").orEmpty()
            val coll = pDoc.getString("sourceCollection").orEmpty()
            if (ownerUid.isBlank() || productId.isBlank()) return@mapNotNull null
            val store = storesById[ownerUid]?.firstOrNull { isMatchingStoreForCollection(it, coll) }
                ?: return@mapNotNull null
            // El país ya no se filtra aquí: lo hace el alcance (Local/Nacional/Global) en
            // applyScopeFilterToCurrentCache, así el modo Global también muestra productos de otros países.
            // Hospedajes: solo tipos de habitación (planes). Las habitaciones sueltas ya no van al Mercado.
            if (coll == "hotel_rooms") return@mapNotNull null
            if (coll == "hotel_room_types") return@mapNotNull buildHotelRoomTypeFromIndex(pDoc, store, ownerUid, productId)
            val isHotel = store.businessType.equals("HOTEL", ignoreCase = true)
            buildMarketplaceProductFromDoc(pDoc, store, ownerUid, isHotel, productId)
        }
    }

    /**
     * Reemplaza los tipos de habitación de cada hospedaje por una única tarjeta del negocio
     * (portada, logo, aro según plan e insignia de verificación) y guarda sus tipos aparte
     * para la vista previa rápida (BottomSheet) y la búsqueda.
     */
    private fun withHotelStoreCards(products: List<MarketplaceProduct>, stores: List<StoreModel>): List<MarketplaceProduct> {
        val collapsed = com.gomezmart.app.util.HotelMarketplaceHelper.collapseHotelsIntoStoreCards(products, stores)
        hotelRoomTypesByStore = collapsed.hotelRoomTypesByStore
        return collapsed.feedItems
    }

    /** Tarjeta de un tipo de habitación publicado por el servidor (`sourceCollection = hotel_room_types`). */
    private fun buildHotelRoomTypeFromIndex(
        pDoc: DocumentSnapshot,
        store: StoreModel,
        ownerUid: String,
        typeId: String
    ): MarketplaceProduct? = runCatching {
        val name = pDoc.getString("nombre")?.takeIf { it.isNotBlank() } ?: return@runCatching null
        val photoUrls = com.gomezmart.app.util.ProductMarketplacePolicy.extractPhotoUrlsFromDocument(pDoc)
        MarketplaceProduct(
            id = typeId,
            name = name,
            category = name,
            price = pDoc.getDouble("precio") ?: pDoc.getDouble("baseRate") ?: 0.0,
            description = pDoc.getString("descripcion").orEmpty(),
            photoUrl = photoUrls.firstOrNull(),
            storeId = ownerUid,
            storeName = store.name.ifBlank { "Hospedaje" },
            storeAddress = store.address.ifBlank { "Sin dirección" },
            storeLogoUrl = store.logoUrl,
            storeType = "HOTEL",
            averageRating = store.averageRating,
            reviewCount = store.reviewCount,
            isStoreVerified = store.isVerified,
            storePlanTier = store.ownerPlanTier,
            storePlanExpiresAt = store.ownerPlanExpiresAt,
            photoUrls = photoUrls,
            roomTypeId = typeId,
            priceFrom = pDoc.getBoolean("hasCustomRates") == true,
            isAvailable = pDoc.getBoolean("available") != false,
            hotelAvailable = pDoc.getBoolean("hotelAvailable") ?: (pDoc.getBoolean("available") != false),
            currencyCode = listingCurrency(pDoc, store)
        )
    }.getOrNull()

    private suspend fun fetchLegacyProducts(
        publishedStores: List<StoreModel>,
        cacheOnly: Boolean
    ): List<MarketplaceProduct> = coroutineScope {
        val source = if (cacheOnly) Source.CACHE else Source.DEFAULT
        // Sin "hotel_rooms": las habitaciones sueltas ya no van al Mercado (solo tipos, desde el índice).
        val collections = listOf("inventory", "products")
        val jobs = collections.map { coll ->
            async(Dispatchers.IO) {
                try {
                    val snap = db.collectionGroup(coll).limit(150).get(source).await()
                    snap.documents.mapNotNull { pDoc ->
                        if (pDoc.getBoolean("isDeleted") == true) return@mapNotNull null
                        if (com.gomezmart.app.util.ModerationReportHelper.isDocHiddenByAdmin(pDoc)) return@mapNotNull null
                        val pathParts = pDoc.reference.path.split("/")
                        val sId = pDoc.getString("storeId")
                            ?: pDoc.getString("userId")
                            ?: pDoc.getString("ownerId")
                            ?: if (pathParts.size >= 2) pathParts[1] else ""

                        if (sId.isBlank()) return@mapNotNull null
                        val store = publishedStores.firstOrNull { it.id == sId && isMatchingStoreForCollection(it, coll) }
                            ?: return@mapNotNull null


                        val isHotel = coll == "hotel_rooms" || store.businessType.equals("HOTEL", ignoreCase = true)
                        buildMarketplaceProductFromDoc(pDoc, store, sId, isHotel)
                    }
                } catch (e: Exception) {
                    android.util.Log.e("BuyerMarketplace", "Error fetching collectionGroup $coll: ${e.message}")
                    emptyList()
                }
            }
        }
        val results = jobs.awaitAll().flatten()
        if (results.isNotEmpty() || cacheOnly) {
            results
        } else {
            fetchFallbackProducts(publishedStores)
        }
    }

    /**
     * Construye el [MarketplaceProduct] desde un documento de Firestore con galería (1-3 fotos),
     * formato de tarjeta y banderas de publicación. Devuelve null si el producto no es elegible
     * para el Mercado público (solo inventario, sin foto, sin precio, etc.).
     */
    /** Moneda original del anuncio: la que guardó el producto o, si no, la del negocio. */
    private fun listingCurrency(pDoc: DocumentSnapshot, store: StoreModel): String =
        (pDoc.getString("currencyCode") ?: pDoc.getString("currency_code"))
            ?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.length == 3 }
            ?: store.currencyCode.trim().uppercase(Locale.ROOT).ifBlank { "PEN" }

    /** Precio del anuncio: moneda original; en Global, además la conversión aproximada. */
    private fun priceText(ctx: Context, p: MarketplaceProduct, suffix: String = ""): CharSequence =
        com.gomezmart.app.util.ExchangeRates.listingPriceText(
            ctx, p.price, p.currencyCode,
            global = currentScope == MarketplaceGeoHelper.MarketScope.GLOBAL,
            suffix = suffix
        )

    private fun buildMarketplaceProductFromDoc(
        pDoc: DocumentSnapshot,
        store: StoreModel,
        storeId: String,
        isHotel: Boolean,
        productId: String = pDoc.id
    ): MarketplaceProduct? {
        return try {
            if (!com.gomezmart.app.util.ProductMarketplacePolicy.isDocumentEligibleForPublicMarketplace(pDoc, isHotelOrLoan = isHotel)) {
                return null
            }
            val price = pDoc.getDouble("precioVenta")
                ?: pDoc.getDouble("precio")
                ?: pDoc.getDouble("baseRate")
                ?: 0.0
            val name = if (isHotel) {
                "Habitación ${pDoc.getString("number") ?: productId}"
            } else {
                pDoc.getString("nombre") ?: pDoc.getString("name") ?: pDoc.getString("title") ?: "Producto"
            }
            val sLogo = pDoc.getString("storeLogo")
                ?: pDoc.getString("storeLogoUrl")
                ?: pDoc.getString("logoUrl")
                ?: store.logoUrl
            val photoUrls = com.gomezmart.app.util.ProductMarketplacePolicy.extractPhotoUrlsFromDocument(pDoc)
            val publish = pDoc.getBoolean("publishToMarketplace") ?: true

            MarketplaceProduct(
                id = productId,
                name = name,
                category = pDoc.getString("categoria")?.takeIf { it.isNotBlank() } ?: pDoc.getString("type") ?: "General",
                price = price,
                description = pDoc.getString("descripcion") ?: pDoc.getString("description") ?: "",
                photoUrl = photoUrls.firstOrNull() ?: pDoc.getString("photoUrl"),
                storeId = storeId,
                storeName = store.name.ifBlank { pDoc.getString("storeName") ?: "Tienda GoMezMart" },
                storeAddress = store.address.ifBlank { "Sin dirección" },
                storeLogoUrl = sLogo,
                storeType = if (isHotel) "HOTEL" else store.businessType,
                averageRating = pDoc.getDouble("average_rating") ?: 0.0,
                reviewCount = (pDoc.getLong("review_count") ?: 0L).toInt(),
                isStoreVerified = store.isVerified,
                storePlanTier = store.ownerPlanTier,
                storePlanExpiresAt = store.ownerPlanExpiresAt,
                photoUrls = photoUrls,
                cardAspectRatio = com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat
                    .fromCode(pDoc.getString("cardAspectRatio")).code,
                publishToMarketplace = publish,
                marketplaceEligible = true,
                aiEnhanced = pDoc.getBoolean("aiEnhanced") ?: false,
                currencyCode = listingCurrency(pDoc, store)
            )
        } catch (e: Exception) {
            android.util.Log.w("BuyerMarketplace", "Producto ${pDoc.id} ignorado: ${e.message}")
            null
        }
    }

    private suspend fun fetchFallbackProducts(publishedStores: List<StoreModel>): List<MarketplaceProduct> = withContext(Dispatchers.IO) {
        if (publishedStores.isEmpty()) return@withContext emptyList()
        val fallback = mutableListOf<MarketplaceProduct>()

        for (store in publishedStores.take(40)) {
            val colls = when (store.businessType.uppercase(Locale.ROOT)) {
                "HOTEL", "LOANS" -> emptyList()
                else -> listOf("inventory", "products")
            }
            for (collName in colls) {
                try {
                    val subSnap = db.collection("users").document(store.id).collection(collName).limit(50).get().await()
                    subSnap.documents.forEach { pDoc ->
                        if (pDoc.getBoolean("isDeleted") == true) return@forEach
                        val isHotel = collName == "hotel_rooms" || store.businessType.equals("HOTEL", ignoreCase = true)
                        buildMarketplaceProductFromDoc(pDoc, store, store.id, isHotel)?.let { fallback.add(it) }
                    }
                } catch (e: Exception) {}
            }
        }
        fallback
    }

    private var enrichRatingsJob: Job? = null

    private suspend fun processAndRenderMarketplaceIndex(
        mktSnap: QuerySnapshot,
        isPullToRefresh: Boolean = false,
        enrichRatings: Boolean = true,
        cacheOnly: Boolean = false
    ) {
        val appCtx = context?.applicationContext
        val myUid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
        val dirUsersByUid = withContext(Dispatchers.IO) {
            if (appCtx != null) {
                runCatching {
                    com.gomezmart.app.data.AppDatabase.getDatabase(appCtx)
                        .directoryUserDao().getAllUsersOnce("").associateBy { it.uid }
                }.getOrDefault(emptyMap())
            } else emptyMap()
        }
        val myLocalPlan = if (appCtx != null) com.gomezmart.app.util.BillingManager.getActiveTier(appCtx) else com.gomezmart.app.util.BillingManager.TIER_FREE
        val myLocalExp = if (appCtx != null && com.gomezmart.app.util.BillingManager.hasActiveCourtesyPlan(appCtx)) {
            com.gomezmart.app.util.BillingManager.getCourtesyExpiresAt(appCtx)
        } else 0L
        val myLocalVerifStatus = appCtx?.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            ?.getString("user_verification_status", null)

        val (globalStores, pubKeys) = withContext(Dispatchers.Default) {
            val parsed = mutableListOf<StoreModel>()
            val keys = mutableSetOf<Pair<String, String>>()

            for (doc in mktSnap.documents) {
                val ownerUid = doc.getString("ownerUid")?.trim().orEmpty()
                val sType = doc.getString("businessType")?.trim()?.uppercase(Locale.ROOT).orEmpty().ifBlank { "PRODUCTS" }
                val sName = doc.getString("name")?.trim().orEmpty()
                if (ownerUid.isEmpty() || sName.isEmpty()) continue

                val baseDesc = doc.getString("description").orEmpty()
                val enrichedDesc = buildEnrichedStoreDescription(doc, sType, baseDesc)
                val city = MarketplaceGeoHelper.cleanCityLabel(doc.getString("city"))
                val region = doc.getString("region").orEmpty()
                val countryName = doc.getString("countryName").orEmpty()
                val countryCode = doc.getString("countryCode").orEmpty()
                val currencyCode = doc.getString("currencyCode").orEmpty().ifBlank { "PEN" }

                val ownerDir = dirUsersByUid[ownerUid]
                val rawPlan = doc.getString("ownerPlanTier")?.takeIf { it.isNotBlank() }
                    ?: ownerDir?.planTier?.takeIf { it.isNotBlank() }
                    ?: if (ownerUid == myUid) myLocalPlan else null
                val rawExp = (doc.get("ownerPlanExpiresAt") as? Number)?.toLong()
                    ?: ownerDir?.planExpiresAt
                    ?: if (ownerUid == myUid) myLocalExp else 0L
                val rawVerifStatus = doc.getString("verificationStatus")?.takeIf { it.isNotBlank() }
                    ?: ownerDir?.verificationStatus?.takeIf { it.isNotBlank() }
                    ?: if (ownerUid == myUid) myLocalVerifStatus else null
                val rawIsVerif = ownerDir?.isVerified ?: (doc.getBoolean("isVerified") ?: false)
                val resolvedIdentity = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromStoreModel(
                    ownerPlanTier = rawPlan,
                    ownerPlanExpiresAt = rawExp,
                    rawVerificationStatus = rawVerifStatus,
                    rawIsVerified = rawIsVerif
                )

                keys.add(ownerUid to sType)
                parsed.add(
                    StoreModel(
                        id = ownerUid,
                        name = sName,
                        category = doc.getString("category").orEmpty().ifBlank { "Tienda" },
                        address = doc.getString("address").orEmpty().ifBlank { "Sin dirección" },
                        phone = doc.getString("phone").orEmpty(),
                        logoUrl = doc.getString("logoUrl")?.takeIf { it.isNotBlank() },
                        coverUrl = doc.getString("coverUrl")?.takeIf { it.isNotBlank() },
                        description = enrichedDesc,
                        ownerName = doc.getString("ownerName").orEmpty(),
                        creationDate = (doc.get("creationDate") as? Number)?.toLong() ?: 0L,
                        businessType = sType,
                        latitude = (doc.get("latitude") as? Number)?.toDouble() ?: 0.0,
                        longitude = (doc.get("longitude") as? Number)?.toDouble() ?: 0.0,
                        city = city,
                        region = region,
                        postalCode = doc.getString("postalCode").orEmpty(),
                        country = MarketplaceGeoHelper.resolveCountryName(countryName, countryCode),
                        countryCode = MarketplaceGeoHelper.resolveCountryCode(countryName, countryCode, currencyCode),
                        currencyCode = currencyCode,
                        averageRating = (doc.get("averageRating") as? Number)?.toDouble() ?: 0.0,
                        reviewCount = (doc.get("reviewCount") as? Number)?.toInt() ?: 0,
                        followersCount = (doc.get("followersCount") as? Number)?.toInt() ?: 0,
                        isVerified = resolvedIdentity.isOfficiallyVerified,
                        ownerPlanTier = resolvedIdentity.planTier.rawCode,
                        ownerPlanExpiresAt = resolvedIdentity.planExpiresAt,
                        verificationStatus = resolvedIdentity.verificationStatus.rawCode,
                        logoFrameId = doc.getString("logoFrameId")
                            ?: doc.getString("business_logo_frame").orEmpty()
                    )
                )
            }
            val deduped = deduplicateStores(parsed)
            deduped.forEach { keys.add(it.id to it.businessType.uppercase(Locale.ROOT)) }
            deduped to keys.toSet()
        }

        publishedStoreKeys = pubKeys
        unpublishedStoreKeys = emptySet()
        finalizeGlobalStoresAndLoadProducts(globalStores, isPullToRefresh, enrichRatings, cacheOnly)
    }

    private fun buildEnrichedStoreDescription(doc: DocumentSnapshot, sType: String, baseDesc: String): String {
        return if (sType == "LOANS") {
            @Suppress("UNCHECKED_CAST")
            val rawLoanCfg = doc.get("loan_config") as? Map<String, Any>
            if (rawLoanCfg != null) {
                val cfg = com.gomezmart.app.data.LoanStoreConfig.fromFirestoreMap(rawLoanCfg)
                if (cfg.isConditionsConfigured) {
                    val sym = cfg.getCurrencySymbol()
                    val pShort = com.gomezmart.app.data.LoanStoreConfig.formatInterestPeriodShort(cfg.interestPeriod)
                    val summaryLine = String.format(
                        Locale.US,
                        "%s %,.0f – %s %,.0f · %.1f%%/%s",
                        sym, cfg.minAmount, sym, cfg.maxAmount, cfg.interestRatePercent, pShort
                    )
                    if (baseDesc.isNotBlank()) "$summaryLine · $baseDesc" else summaryLine
                } else baseDesc
            } else baseDesc
        } else if (sType == "PRODUCTS") {
            @Suppress("UNCHECKED_CAST")
            val rawProdCfg = doc.get("product_store_config") as? Map<String, Any>
            if (rawProdCfg != null) {
                val cfg = com.gomezmart.app.data.ProductStoreConfig.fromFirestoreMap(rawProdCfg)
                val status = com.gomezmart.app.util.ProductStoreScheduleHelper.evaluateLiveStatus(cfg)
                val dot = if (status.isOpenForImmediateDelivery) "🟢" else "🔴"
                val deliveryTag = when {
                    cfg.offersDelivery && cfg.deliveryFee <= 0.0 -> "🛵 Envío gratis"
                    cfg.offersDelivery -> "🛵 Delivery"
                    cfg.offersStorePickup -> "🏪 Retiro en tienda"
                    else -> ""
                }
                val prefix = listOf("$dot ${status.shortMarketplaceTag}", deliveryTag)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                if (baseDesc.isNotBlank()) "$prefix · $baseDesc" else prefix
            } else baseDesc
        } else baseDesc
    }

    private suspend fun processAndRenderStoresAndProducts(
        storesSnap: QuerySnapshot,
        isPullToRefresh: Boolean = false,
        enrichRatings: Boolean = true,
        cacheOnly: Boolean = false
    ) {
        val appCtx = context?.applicationContext
        val myUid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
        val dirUsersByUid = withContext(Dispatchers.IO) {
            if (appCtx != null) {
                runCatching {
                    com.gomezmart.app.data.AppDatabase.getDatabase(appCtx)
                        .directoryUserDao().getAllUsersOnce("").associateBy { it.uid }
                }.getOrDefault(emptyMap())
            } else emptyMap()
        }
        val myLocalPlan = if (appCtx != null) com.gomezmart.app.util.BillingManager.getActiveTier(appCtx) else com.gomezmart.app.util.BillingManager.TIER_FREE
        val myLocalExp = if (appCtx != null && com.gomezmart.app.util.BillingManager.hasActiveCourtesyPlan(appCtx)) {
            com.gomezmart.app.util.BillingManager.getCourtesyExpiresAt(appCtx)
        } else 0L
        val myLocalVerifStatus = appCtx?.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            ?.getString("user_verification_status", null)

        val (newStoresList, seenPublishedKeys, seenUnpublishedKeys) = withContext(Dispatchers.Default) {
            val userDocsMap = mutableMapOf<String, MutableList<DocumentSnapshot>>()
            for (doc in storesSnap.documents) {
                val pathParts = doc.reference.path.split("/")
                if (pathParts.size < 2) continue
                val sId = pathParts[1]
                userDocsMap.getOrPut(sId) { mutableListOf() }.add(doc)
            }

            val filteredStores = mutableListOf<StoreModel>()
            val pubKeys = mutableSetOf<Pair<String, String>>()
            val unpubKeys = mutableSetOf<Pair<String, String>>()

            for ((sId, docs) in userDocsMap) {
                for (mainDoc in docs) {
                    val sType = (mainDoc.getString("business_type") ?: mainDoc.id).uppercase(Locale.ROOT)
                    val key = sId to sType

                    if (!isStorePublished(mainDoc)) {
                        unpubKeys.add(key)
                        continue
                    }

                    val sName = mainDoc.getString("business_name")
                        ?: mainDoc.getString("${mainDoc.id}_name")
                        ?: mainDoc.getString("name")
                        ?: mainDoc.getString("title")
                        ?: continue

                    val cleanName = sName.trim()
                    if (cleanName.isBlank() || cleanName.equals("Mi Negocio", ignoreCase = true) || cleanName.equals("Tienda GomezMart", ignoreCase = true)) {
                        unpubKeys.add(key)
                        continue
                    }

                    val sCity = MarketplaceGeoHelper.cleanCityLabel(mainDoc.getString("business_city"))
                    val sRegion = mainDoc.getString("business_region") ?: ""
                    val sZip = mainDoc.getString("business_postal_code") ?: ""
                    val sCountry = mainDoc.getString("business_country") ?: ""
                    val sCurrency = mainDoc.getString("currency_code") ?: "PEN"
                    val sCountryCode = MarketplaceGeoHelper.resolveCountryCode(
                        sCountry,
                        mainDoc.getString("business_country_code"),
                        sCurrency
                    )

                    val sLogo = extractStoreLogoUrl(docs, sType)
                    pubKeys.add(key)

                    val baseDesc = mainDoc.getString("business_description") ?: ""
                    val enrichedDesc = buildEnrichedStoreDescription(mainDoc, sType, baseDesc)

                    val ownerDir = dirUsersByUid[sId]
                    val rawPlan = mainDoc.getString("ownerPlanTier")?.takeIf { it.isNotBlank() }
                        ?: ownerDir?.planTier?.takeIf { it.isNotBlank() }
                        ?: if (sId == myUid) myLocalPlan else null
                    val rawExp = (mainDoc.get("ownerPlanExpiresAt") as? Number)?.toLong()
                        ?: ownerDir?.planExpiresAt
                        ?: if (sId == myUid) myLocalExp else 0L
                    val rawVerifStatus = mainDoc.getString("verificationStatus")?.takeIf { it.isNotBlank() }
                        ?: ownerDir?.verificationStatus?.takeIf { it.isNotBlank() }
                        ?: if (sId == myUid) myLocalVerifStatus else null
                    val rawIsVerif = ownerDir?.isVerified
                        ?: com.gomezmart.app.util.ModerationReportHelper.isGroupVerified(docs, sType)
                    val resolvedIdentity = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromStoreModel(
                        ownerPlanTier = rawPlan,
                        ownerPlanExpiresAt = rawExp,
                        rawVerificationStatus = rawVerifStatus,
                        rawIsVerified = rawIsVerif
                    )

                    val sCover = mainDoc.getString("business_cover_url")?.takeIf { it.isNotBlank() }
                        ?: docs.firstNotNullOfOrNull { it.getString("business_cover_url")?.takeIf { u -> u.isNotBlank() } }

                    filteredStores.add(StoreModel(
                        id = sId,
                        name = sName,
                        address = mainDoc.getString("business_address") ?: "Sin dirección",
                        logoUrl = sLogo,
                        coverUrl = sCover,
                        description = enrichedDesc,
                        ownerName = mainDoc.getString("business_owner_name") ?: "",
                        creationDate = mainDoc.getLong("creation_date") ?: 0L,
                        businessType = sType,
                        latitude = (mainDoc.get("latitude") as? Number)?.toDouble() ?: 0.0,
                        longitude = (mainDoc.get("longitude") as? Number)?.toDouble() ?: 0.0,
                        city = sCity,
                        region = sRegion,
                        postalCode = sZip,
                        country = MarketplaceGeoHelper.resolveCountryName(sCountry, sCountryCode),
                        countryCode = sCountryCode,
                        currencyCode = sCurrency,
                        averageRating = mainDoc.getDouble("average_rating") ?: 0.0,
                        reviewCount = (mainDoc.getLong("review_count") ?: 0L).toInt(),
                        followersCount = (mainDoc.getLong("followers_count") ?: 0L).toInt(),
                        isVerified = resolvedIdentity.isOfficiallyVerified,
                        ownerPlanTier = resolvedIdentity.planTier.rawCode,
                        ownerPlanExpiresAt = resolvedIdentity.planExpiresAt,
                        verificationStatus = resolvedIdentity.verificationStatus.rawCode,
                        logoFrameId = mainDoc.getString("business_logo_frame").orEmpty()
                            .ifBlank { docs.firstNotNullOfOrNull { it.getString("business_logo_frame")?.takeIf { f -> f.isNotBlank() } }.orEmpty() }
                    ))
                }
            }
            val deduped = deduplicateStores(filteredStores)
            deduped.forEach { pubKeys.add(it.id to it.businessType.uppercase(Locale.ROOT)) }
            unpubKeys.removeAll(pubKeys)
            Triple(deduped, pubKeys.toSet(), unpubKeys.toSet())
        }

        publishedStoreKeys = seenPublishedKeys
        unpublishedStoreKeys = seenUnpublishedKeys
        finalizeGlobalStoresAndLoadProducts(newStoresList, isPullToRefresh, enrichRatings, cacheOnly)
    }

    private suspend fun finalizeGlobalStoresAndLoadProducts(
        globalStores: List<StoreModel>,
        isPullToRefresh: Boolean,
        enrichRatings: Boolean,
        cacheOnly: Boolean = false
    ) {
        val storesChanged = globalStores != allPublishedStoresGlobal
        if (storesChanged) {
            allPublishedStoresGlobal.clear()
            allPublishedStoresGlobal.addAll(globalStores)
        }

        if (_binding != null && storesChanged) {
            loadRecentlyViewed()
        }

        val rawProducts = fetchAllProductsParallel(allPublishedStoresGlobal, cacheOnly)

        if (_binding == null) return

        val existingOrderMap = if (!isPullToRefresh && allMarketplaceProductsGlobal.isNotEmpty()) {
            allMarketplaceProductsGlobal.withIndex().associate { (index, item) ->
                val key = if (item.id.isNotBlank() && item.id != "local") item.id else "${item.storeId}_${item.name.trim().lowercase(Locale.ROOT)}"
                key to index
            }
        } else {
            emptyMap()
        }

        val verifiedStoreIds = allPublishedStoresGlobal.filter { it.isVerified }.map { it.id }.toSet()
        val uniqueProducts = withContext(Dispatchers.Default) {
            val deduped = rawProducts.distinctBy { p ->
                if (p.id.isNotBlank() && p.id != "local") p.id else "${p.storeId}_${p.name.trim().lowercase(Locale.ROOT)}"
            }
            if (existingOrderMap.isEmpty()) {
                deduped.shuffled().sortedByDescending { p ->
                    p.storeId in verifiedStoreIds
                }
            } else {
                deduped.sortedBy { p ->
                    val key = if (p.id.isNotBlank() && p.id != "local") p.id else "${p.storeId}_${p.name.trim().lowercase(Locale.ROOT)}"
                    existingOrderMap[key] ?: Int.MAX_VALUE
                }
            }
        }

        allMarketplaceProductsGlobal.clear()
        allMarketplaceProductsGlobal.addAll(withHotelStoreCards(uniqueProducts, allPublishedStoresGlobal))

        if (isPullToRefresh) {
            marketplaceAdapter.resetAnimation()
            storesAdapter.resetAnimation()
        }

        applyScopeFilterToCurrentCache()

        // Con el índice las estrellas ya vienen calculadas por el servidor: no se leen 500 reseñas.
        if (enrichRatings && !usingProductIndex) {
            enrichRatingsFromReviews()
        }
    }

    /** @param cacheOnly true = reseñas desde la caché local (sin lecturas cobradas), sin respaldo por tienda. */
    private fun enrichRatingsFromReviews(cacheOnly: Boolean = false) {
        enrichRatingsJob?.cancel()
        enrichRatingsJob = viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            try {
                // Deduplicar por userId (manteniendo la reseña más reciente) para coincidir con StoreProfileActivity y ProductDetailActivity
                val storeRatings = mutableMapOf<String, MutableMap<String, Pair<Long, Int>>>()
                val productRatings = mutableMapOf<String, MutableMap<String, Pair<Long, Int>>>()
                var fetchedFullGroup = false

                fun recordRating(
                    map: MutableMap<String, MutableMap<String, Pair<Long, Int>>>,
                    targetKey: String,
                    doc: DocumentSnapshot
                ) {
                    val rawRating = (doc.get("rating") as? Number)?.toInt() ?: return
                    val rating = rawRating.coerceIn(1, 5)
                    val userKey = doc.getString("userId")?.takeIf { it.isNotBlank() } ?: doc.id
                    val ts = (doc.get("timestamp") as? Number)?.toLong() ?: 0L
                    val userMap = map.getOrPut(targetKey) { mutableMapOf() }
                    val prev = userMap[userKey]
                    if (prev == null || ts >= prev.first) {
                        userMap[userKey] = ts to rating
                    }
                }

                val reviewsSnap = runCatching {
                    db.collectionGroup("reviews").limit(500)
                        .get(if (cacheOnly) Source.CACHE else Source.DEFAULT).await()
                }.getOrNull()

                if (reviewsSnap != null && !reviewsSnap.isEmpty) {
                    fetchedFullGroup = !cacheOnly && reviewsSnap.size() < 500
                    for (doc in reviewsSnap.documents) {
                        if (com.gomezmart.app.util.ModerationReportHelper.isDocHiddenByAdmin(doc)) continue
                        val parts = doc.reference.path.split("/")
                        if (parts.size == 4 && parts[0] == "users" && parts[2] == "reviews") {
                            recordRating(storeRatings, parts[1], doc)
                        } else if (parts.size == 6 && parts[0] == "users" && parts[4] == "reviews") {
                            val key = "${parts[1]}_${parts[3]}"
                            recordRating(productRatings, key, doc)
                        }
                    }
                } else if (!cacheOnly) {
                    val storesCopy = withContext(Dispatchers.Main) { ArrayList(allStores).take(25) }
                    if (storesCopy.isNotEmpty()) {
                        coroutineScope {
                            storesCopy.map { store ->
                                async {
                                    runCatching {
                                        val snap = db.collection("users").document(store.id)
                                            .collection("reviews").get().await()
                                        if (!snap.isEmpty) {
                                            synchronized(storeRatings) {
                                                snap.documents.forEach { doc ->
                                                    if (!com.gomezmart.app.util.ModerationReportHelper.isDocHiddenByAdmin(doc)) {
                                                        recordRating(storeRatings, store.id, doc)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                }

                if (storeRatings.isEmpty() && productRatings.isEmpty() && !fetchedFullGroup) return@launch

                withContext(Dispatchers.Main) {
                    if (!isAdded || _binding == null) return@withContext

                    var storesUpdated = false
                    for (i in allPublishedStoresGlobal.indices) {
                        val s = allPublishedStoresGlobal[i]
                        val ratingsMap = storeRatings[s.id]
                        if (!ratingsMap.isNullOrEmpty()) {
                            val ratings = ratingsMap.values.map { it.second }
                            val avg = kotlin.math.round(ratings.average() * 10.0) / 10.0
                            if (s.averageRating != avg || s.reviewCount != ratings.size) {
                                allPublishedStoresGlobal[i] = s.copy(averageRating = avg, reviewCount = ratings.size)
                                storesUpdated = true
                            }
                        } else if (fetchedFullGroup && (s.reviewCount != 0 || s.averageRating != 0.0)) {
                            allPublishedStoresGlobal[i] = s.copy(averageRating = 0.0, reviewCount = 0)
                            storesUpdated = true
                        }
                    }

                    var productsUpdated = false
                    for (i in allMarketplaceProductsGlobal.indices) {
                        val p = allMarketplaceProductsGlobal[i]
                        val ratingsMap = if (com.gomezmart.app.util.HotelMarketplaceHelper.isHotelStoreCard(p)) {
                            storeRatings[p.storeId]
                        } else {
                            productRatings["${p.storeId}_${p.id}"]
                        }
                        if (!ratingsMap.isNullOrEmpty()) {
                            val ratings = ratingsMap.values.map { it.second }
                            val avg = kotlin.math.round(ratings.average() * 10.0) / 10.0
                            if (p.averageRating != avg || p.reviewCount != ratings.size) {
                                allMarketplaceProductsGlobal[i] = p.copy(averageRating = avg, reviewCount = ratings.size)
                                productsUpdated = true
                            }
                        } else if (fetchedFullGroup && (p.reviewCount != 0 || p.averageRating != 0.0)) {
                            allMarketplaceProductsGlobal[i] = p.copy(averageRating = 0.0, reviewCount = 0)
                            productsUpdated = true
                        }
                    }
                    if (productsUpdated) {
                        loadRecentlyViewed()
                    }

                    if (storesUpdated || productsUpdated) {
                        applyScopeFilterToCurrentCache()
                    }
                }
            } catch (e: Exception) {
                android.util.Log.d("BuyerMarketplace", "No se pudieron enriquecer reseñas: ${e.message}")
            }
        }
    }

    private fun toStandardCountryName(c: String): String {
        val trimmed = c.trim()
        if (trimmed.length == 2) {
            try {
                val nameEs = Locale("", trimmed.uppercase(Locale.ROOT)).getDisplayCountry(Locale("es"))
                if (nameEs.isNotBlank()) return nameEs
            } catch (e: Exception) {}
        }
        return trimmed
    }

    private fun extractStoreLogoUrl(docs: List<DocumentSnapshot>, sType: String): String? {
        val logoFields = listOf(
            "business_logo_url",
            "${sType}_logo_url",
            "HOTEL_logo_url",
            "PRODUCTS_logo_url",
            "LOANS_logo_url",
            "logoUrl",
            "businessLogoUrl",
            "collab_business_logo",
            "photoUrl"
        )

        for (doc in docs) {
            for (field in logoFields) {
                val value = doc.getString(field)
                if (!value.isNullOrBlank()) {
                    if (value.startsWith("http://") || value.startsWith("https://")) {
                        return value
                    }
                }
            }
        }
        
        for (doc in docs) {
            for (field in logoFields) {
                val value = doc.getString(field)
                if (!value.isNullOrBlank()) return value
            }
        }

        return null
    }

    // Compartida entre aperturas del Mercado: evita repetir hasta 3 lecturas por tienda sin logo.
    private val storeLogoCache get() = sharedStoreLogoCache

    private fun loadStoreLogoAsync(storeId: String, onLoaded: (String) -> Unit) {
        if (storeId.isBlank() || storeId == "local") return
        val cached = storeLogoCache[storeId]
        if (cached != null) {
            if (cached.isNotEmpty()) onLoaded(cached)
            return
        }

        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            try {
                var foundLogo: String? = null
                
                try {
                    val profileDoc = db.collection("users").document(storeId).collection("profile").document("info").get().await()
                    if (profileDoc.exists()) {
                        foundLogo = profileDoc.getString("photoUrl") 
                            ?: profileDoc.getString("businessLogoUrl") 
                            ?: profileDoc.getString("business_logo_url")
                            ?: profileDoc.getString("HOTEL_logo_url")
                    }
                } catch (e: Exception) {}

                if (foundLogo.isNullOrEmpty()) {
                    try {
                        val rootDoc = db.collection("users").document(storeId).get().await()
                        if (rootDoc.exists()) {
                            foundLogo = rootDoc.getString("businessLogoUrl") 
                                ?: rootDoc.getString("business_logo_url") 
                                ?: rootDoc.getString("photoUrl")
                                ?: rootDoc.getString("HOTEL_logo_url")
                        }
                    } catch (e: Exception) {}
                }

                if (foundLogo.isNullOrEmpty()) {
                    try {
                        val settingsSnap = com.gomezmart.app.util.StoreSettingsAccess.visibleSettings(db, storeId).get().await()
                        if (!settingsSnap.isEmpty) {
                            foundLogo = extractStoreLogoUrl(settingsSnap.documents, "HOTEL")
                        }
                    } catch (e: Exception) {}
                }

                val finalLogo = foundLogo ?: ""
                storeLogoCache[storeId] = finalLogo

                if (finalLogo.isNotEmpty()) {
                    withContext(Dispatchers.Main) {
                        onLoaded(finalLogo)
                    }
                }
            } catch (e: Exception) {
                storeLogoCache[storeId] = ""
            }
        }
    }

    private fun isSameCountry(c1: String, c2: String): Boolean {
        if (c1.isBlank() || c2.isBlank()) return true
        val code1 = MarketplaceGeoHelper.resolveCountryCode(c1)
        val code2 = MarketplaceGeoHelper.resolveCountryCode(c2)
        if (code1.isNotEmpty() && code2.isNotEmpty()) return code1 == code2
        val norm1 = MarketplaceGeoHelper.normalizeGeo(c1)
        val norm2 = MarketplaceGeoHelper.normalizeGeo(c2)
        return norm1 == norm2 || norm1.contains(norm2) || norm2.contains(norm1)
    }

    private fun deduplicateStores(rawList: List<StoreModel>): List<StoreModel> {
        val result = mutableListOf<StoreModel>()
        for (store in rawList) {
            val existingIdx = result.indexOfFirst { existing -> isSimilarStore(existing, store) }
            if (existingIdx != -1) {
                val existing = result[existingIdx]
                val preferred = when {
                    !store.logoUrl.isNullOrEmpty() && store.logoUrl.startsWith("http") && (existing.logoUrl.isNullOrEmpty() || !existing.logoUrl.startsWith("http")) -> store
                    !store.logoUrl.isNullOrEmpty() && existing.logoUrl.isNullOrEmpty() -> store
                    store.creationDate > existing.creationDate -> store
                    store.name.length > existing.name.length -> store
                    else -> existing
                }
                val bestPlan = listOf(existing, store).maxByOrNull {
                    com.gomezmart.app.util.UserPlanVisualHelper.PlanTier.fromRaw(it.ownerPlanTier).ordinal
                } ?: preferred
                result[existingIdx] = preferred.copy(
                    isVerified = existing.isVerified || store.isVerified,
                    ownerPlanTier = bestPlan.ownerPlanTier,
                    ownerPlanExpiresAt = bestPlan.ownerPlanExpiresAt,
                    verificationStatus = if (existing.isVerified || store.isVerified) "APPROVED" else preferred.verificationStatus,
                    logoFrameId = preferred.logoFrameId.ifBlank { existing.logoFrameId.ifBlank { store.logoFrameId } }
                )
            } else {
                result.add(store)
            }
        }
        return result
    }

    private fun isSimilarStore(s1: StoreModel, s2: StoreModel): Boolean {
        if (s1.id.isNotBlank() && s1.id == s2.id && s1.businessType == s2.businessType) return true
        
        val n1 = normalizeTextForComparison(s1.name)
        val n2 = normalizeTextForComparison(s2.name)
        
        val a1 = normalizeTextForComparison(s1.address)
        val a2 = normalizeTextForComparison(s2.address)

        if (a1.isBlank() || a2.isBlank() || a1 == "sin direccion" || a2 == "sin direccion") {
            // Si no hay dirección suficiente, comparar nombres muy parecidos del mismo tipo
            if (s1.businessType == s2.businessType && (n1 == n2 || n1.contains(n2) || n2.contains(n1))) return true
            return false
        }

        val nums1 = Regex("\\b\\d+\\b").findAll(a1).map { it.value }.toSet()
        val nums2 = Regex("\\b\\d+\\b").findAll(a2).map { it.value }.toSet()
        val shareNumber = nums1.isNotEmpty() && nums2.isNotEmpty() && nums1.intersect(nums2).isNotEmpty()

        val stopWords = setOf("hospedaje", "tienda", "hotel", "boutique", "hostal", "resort", "prestamos", "servicios")
        val words1 = n1.split("\\s+".toRegex()).filter { it.length > 3 && it !in stopWords }.toSet()
        val words2 = n2.split("\\s+".toRegex()).filter { it.length > 3 && it !in stopWords }.toSet()
        val shareNameKeyword = words1.intersect(words2).isNotEmpty()

        if (shareNumber && shareNameKeyword && s1.businessType == s2.businessType) return true

        val cleanAddr1 = a1.replace(Regex("\\b(calle|av|avenida|jr|jiron|pasaje|psj|n°|no|de|el|la|peru|loreto|requena)\\b"), "").replace("\\s+".toRegex(), "")
        val cleanAddr2 = a2.replace(Regex("\\b(calle|av|avenida|jr|jiron|pasaje|psj|n°|no|de|el|la|peru|loreto|requena)\\b"), "").replace("\\s+".toRegex(), "")

        if (cleanAddr1.length > 4 && cleanAddr2.length > 4 && s1.businessType == s2.businessType) {
            if (cleanAddr1 == cleanAddr2 || cleanAddr1.contains(cleanAddr2) || cleanAddr2.contains(cleanAddr1)) {
                return true
            }
        }

        return false
    }

    private fun normalizeTextForComparison(text: String): String {
        return java.text.Normalizer.normalize(text.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD)
            .replace("\\p{InCombiningDiacriticalMarks}+".toRegex(), "")
            .trim()
    }

    private suspend fun loadDirectInventoryFallback() {
        val publishedStoresSnapshot = withContext(Dispatchers.Main) { ArrayList(allPublishedStoresGlobal) }
        if (publishedStoresSnapshot.isEmpty()) return

        val fallbackProducts = fetchFallbackProducts(publishedStoresSnapshot)
        if (fallbackProducts.isNotEmpty()) {
            val uniqueFallback = fallbackProducts.distinctBy { p ->
                if (p.id.isNotBlank() && p.id != "local") p.id else "${p.storeId}_${p.name.trim().lowercase(Locale.ROOT)}"
            }
            withContext(Dispatchers.Main) {
                if (_binding != null) {
                    allMarketplaceProductsGlobal.clear()
                    allMarketplaceProductsGlobal.addAll(
                        withHotelStoreCards(uniqueFallback.shuffled(), allPublishedStoresGlobal)
                    )
                    applyScopeFilterToCurrentCache()
                }
            }
        }
    }

    private fun showErrorMessage(message: String) {
        if (_binding == null) return
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
    }

    // --- ADAPTERS ---
    inner class MarketplaceAdapter(private val onClick: (MarketplaceProduct) -> Unit) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var items = listOf<MarketplaceProduct>()

        private val VIEW_TYPE_PRODUCT = 0
        private val VIEW_TYPE_HOTEL = 1

        fun resetAnimation() {}

        fun updateData(newList: List<MarketplaceProduct>) {
            val next = newList.toList()
            if (items == next) return
            val diffCallback = object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = items.size
                override fun getNewListSize(): Int = next.size
                override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean =
                    items[oldPos].id == next[newPos].id && items[oldPos].storeId == next[newPos].storeId
                override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean = items[oldPos] == next[newPos]
            }
            val diffResult = DiffUtil.calculateDiff(diffCallback)
            items = next
            diffResult.dispatchUpdatesTo(this)
        }

        inner class ProductViewHolder(val b: ItemMarketplaceGridProductBinding) : RecyclerView.ViewHolder(b.root)
        inner class HotelViewHolder(val b: ItemMarketplaceGridHotelBinding) : RecyclerView.ViewHolder(b.root)

        override fun getItemViewType(position: Int): Int {
            return if (com.gomezmart.app.util.HotelMarketplaceHelper.isHotelStoreCard(items[position])) {
                VIEW_TYPE_HOTEL
            } else {
                VIEW_TYPE_PRODUCT
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return if (viewType == VIEW_TYPE_HOTEL) {
                HotelViewHolder(ItemMarketplaceGridHotelBinding.inflate(inflater, parent, false))
            } else {
                ProductViewHolder(ItemMarketplaceGridProductBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val p = items[position]
            when (holder) {
                is HotelViewHolder -> bindHotelCard(holder.b, p)
                is ProductViewHolder -> bindProductCard(holder.b, p)
            }
        }

        private fun bindHotelCard(b: ItemMarketplaceGridHotelBinding, p: MarketplaceProduct) {
            with(b) {
                val ctx = root.context
                tvHotelName.text = p.name.ifBlank { p.storeName.ifBlank { root.context.getString(R.string.mk_lodging) } }
                cardHotelGrid.tag = p.storeId

                val cachedMedia = com.gomezmart.app.dialog.HotelMarketplacePreviewSheet.getCachedMedia(p.storeId)

                // Portada de fondo (soporta HTTP, Data URI, Base64 o degradado elegante si aún no tiene)
                val coverUrl = p.photoUrl?.trim()?.takeIf { it.isNotEmpty() }
                    ?: p.resolvedPhotoUrls().firstOrNull()
                    ?: cachedMedia?.coverUrl?.takeIf { it.isNotBlank() }
                com.gomezmart.app.dialog.HotelMarketplacePreviewSheet.loadImageSmart(
                    context = ivHotelCover.context,
                    rawUrl = coverUrl,
                    imageView = ivHotelCover,
                    fallbackRes = R.drawable.bg_hotel_cover_fallback
                )

                // Logo circular centrado + aro de plan + insignia oficial (sin filtrar por http)
                val logoUrl = p.storeLogoUrl?.trim()?.takeIf { it.isNotEmpty() }
                    ?: cachedMedia?.logoUrl?.takeIf { it.isNotBlank() }
                com.gomezmart.app.dialog.HotelMarketplacePreviewSheet.loadImageSmart(
                    context = ivHotelLogo.context,
                    rawUrl = logoUrl,
                    imageView = ivHotelLogo,
                    fallbackRes = R.drawable.gomezmart_icon,
                    progressBar = pbHotelLogoLoading
                )

                // Si el índice aún no trae el logo o la portada real, resolverlos desde `settings/HOTEL`
                if ((logoUrl.isNullOrBlank() || coverUrl.isNullOrBlank()) && p.storeId.isNotBlank()) {
                    val expectedStoreId = p.storeId
                    com.gomezmart.app.dialog.HotelMarketplacePreviewSheet.resolveHotelMediaAsync(
                        scope = viewLifecycleOwner.lifecycleScope,
                        storeId = expectedStoreId
                    ) { media ->
                        if (_binding == null || cardHotelGrid.tag != expectedStoreId) return@resolveHotelMediaAsync
                        if (logoUrl.isNullOrBlank() && media.logoUrl.isNotBlank()) {
                            com.gomezmart.app.dialog.HotelMarketplacePreviewSheet.loadImageSmart(
                                context = ivHotelLogo.context,
                                rawUrl = media.logoUrl,
                                imageView = ivHotelLogo,
                                fallbackRes = R.drawable.gomezmart_icon,
                                progressBar = pbHotelLogoLoading
                            )
                        }
                        if (coverUrl.isNullOrBlank() && media.coverUrl.isNotBlank()) {
                            com.gomezmart.app.dialog.HotelMarketplacePreviewSheet.loadImageSmart(
                                context = ivHotelCover.context,
                                rawUrl = media.coverUrl,
                                imageView = ivHotelCover,
                                fallbackRes = R.drawable.bg_hotel_cover_fallback
                            )
                        }
                    }
                }

                val planTier = com.gomezmart.app.util.UserPlanVisualHelper.resolveEffectivePlanTier(
                    publicPlanTier = p.storePlanTier,
                    publicPlanExpiresAt = p.storePlanExpiresAt
                )
                com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                    avatarCard = cardHotelLogo,
                    planTier = planTier,
                    size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.PROFILE_HERO,
                    outerGoldRingView = viewHotelPlanRing
                )
                com.gomezmart.app.util.UserPlanVisualHelper.applyVerifiedBadge(
                    ivHotelVerifiedBadge,
                    p.isStoreVerified
                )

                // Estado minimalista (Disponible / Sin disponibilidad) + calificación solo si existe
                val available = p.isAvailable
                viewHotelStatusDot.background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(
                        ContextCompat.getColor(
                            ctx,
                            if (available) R.color.emerald_500 else R.color.slate_400
                        )
                    )
                }
                tvHotelStatus.text = root.context.getString(if (available) R.string.mk_available else R.string.mk_unavailable)
                tvHotelStatus.setTextColor(
                    ContextCompat.getColor(
                        ctx,
                        if (available) R.color.emerald_700 else R.color.slate_500
                    )
                )
                if (p.reviewCount > 0) {
                    tvHotelRating.visibility = View.VISIBLE
                    tvHotelRating.text = "★ ${String.format(Locale.US, "%.1f", p.averageRating)}"
                } else {
                    tvHotelRating.visibility = View.GONE
                }

                root.setOnClickListener { onClick(p) }
            }
        }

        private fun bindProductCard(b: ItemMarketplaceGridProductBinding, p: MarketplaceProduct) {
            with(b) {
                tvProductName.visibility = View.VISIBLE
                tvProductName.text = p.name
                tvProductPrice.text = priceText(root.context, p)

                if (p.reviewCount > 0) {
                    tvProductRating.visibility = View.VISIBLE
                    tvProductRating.text = "★ ${String.format(Locale.US, "%.1f", p.averageRating)} (${p.reviewCount})"
                    tvProductRating.setBackgroundResource(R.drawable.bg_pill_amber_light)
                    tvProductRating.setTextColor(ContextCompat.getColor(root.context, R.color.amber_700))
                } else {
                    tvProductRating.visibility = View.GONE
                }
                tvProductStore.text = p.storeName
                ivProductStoreVerified.visibility = if (p.isStoreVerified) View.VISIBLE else View.GONE
                val density = root.resources.displayMetrics.density
                cardProductStoreLogo.strokeColor = ContextCompat.getColor(root.context, R.color.slate_200)
                cardProductStoreLogo.strokeWidth = (0.75f * density).toInt().coerceAtLeast(1)
                cardProductGrid.strokeColor = ContextCompat.getColor(root.context, R.color.marketplace_card_stroke)
                cardProductGrid.strokeWidth = (1f * density).toInt()

                val format = p.resolvedCardFormat()
                com.gomezmart.app.util.ProductCardVisualHelper.applyRatio(ivProductImage, format)
                val urls = p.resolvedPhotoUrls()
                val pill = com.gomezmart.app.util.ProductCardVisualHelper.photosAvailableBadge(urls.size)
                tvProductPhotoCount.visibility = if (pill.isEmpty()) View.GONE else View.VISIBLE
                tvProductPhotoCount.text = pill
                pbProductLoadingGrid.visibility = View.GONE
                // fitCenter sobre #F8FAFC: las fotos legacy sin recortar se ven completas.
                com.gomezmart.app.util.ProductCardVisualHelper.loadProductImage(
                    ivProductImage,
                    com.gomezmart.app.util.ProductCardVisualHelper.resolveModel(null, urls.firstOrNull() ?: p.photoUrl),
                    preferThumbnail = true
                )

                val logoToLoad = p.storeLogoUrl?.takeIf { it.startsWith("http") }
                GlideHelper.loadImageWithProgressBar(
                    context = ivProductStoreLogo.context,
                    url = logoToLoad,
                    imageView = ivProductStoreLogo,
                    progressBar = pbProductStoreLogoLoading,
                    errorPlaceholder = R.drawable.gomezmart_icon
                )
                root.setOnClickListener { onClick(p) }
            }
        }
        override fun getItemCount() = items.size
    }

    inner class RecentlyViewedAdapter(private val onClick: (MarketplaceProduct) -> Unit) : RecyclerView.Adapter<RecentlyViewedAdapter.ViewHolder>() {
        private var items = listOf<MarketplaceProduct>()

        fun updateData(newList: List<MarketplaceProduct>) {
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

        inner class ViewHolder(val b: ItemRecentlyViewedBinding) : RecyclerView.ViewHolder(b.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(ItemRecentlyViewedBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val p = items[position]
            with(holder.b) {
                root.alpha = 1f
                root.translationX = 0f

                if (p.storeType == "HOTEL") {
                    tvRecentProductName.visibility = View.VISIBLE
                    tvRecentProductName.text = p.storeName.ifEmpty { root.context.getString(R.string.mk_lodging) }
                    tvRecentProductPrice.text = priceText(root.context, p, root.context.getString(R.string.mk_per_night))
                } else {
                    tvRecentProductName.visibility = View.VISIBLE
                    tvRecentProductName.text = p.name
                    tvRecentProductPrice.text = priceText(root.context, p)
                }
                if (p.reviewCount > 0) {
                    tvRecentProductRating.visibility = View.VISIBLE
                    tvRecentProductRating.text = "★ ${String.format(Locale.US, "%.1f", p.averageRating)} (${p.reviewCount})"
                    tvRecentProductRating.setBackgroundResource(R.drawable.bg_pill_amber_light)
                    tvRecentProductRating.setTextColor(ContextCompat.getColor(root.context, R.color.amber_700))
                } else {
                    tvRecentProductRating.visibility = View.GONE
                }
                
                // Mismo formato que la tarjeta del producto (1:1 o 16:9) y foto completa, sin recorte.
                // Miniatura de 480 px si existe (menos descarga); si falla, la foto completa.
                com.gomezmart.app.util.ProductCardVisualHelper.applyRatio(
                    ivRecentProductImage,
                    com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat.fromCode(p.cardAspectRatio)
                )
                com.gomezmart.app.util.ProductCardVisualHelper.loadProductImage(
                    imageView = ivRecentProductImage,
                    model = p.photoUrl?.takeIf { it.isNotBlank() },
                    preferThumbnail = true
                )
                    
                root.setOnClickListener { onClick(p) }
            }
        }
        override fun getItemCount() = items.size
    }

    inner class StoreAdapter(private val onClick: (StoreModel) -> Unit) : RecyclerView.Adapter<StoreAdapter.ViewHolder>() {
        private var items = listOf<StoreModel>()

        fun resetAnimation() {}

        fun setStores(newList: List<StoreModel>) {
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

        inner class ViewHolder(val b: ItemStoreBinding) : RecyclerView.ViewHolder(b.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(ItemStoreBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val s = items[position]
            with(holder.b) {
                root.alpha = 1f
                root.translationY = 0f

                val identity = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromStoreModel(
                    ownerPlanTier = s.ownerPlanTier,
                    ownerPlanExpiresAt = s.ownerPlanExpiresAt,
                    rawVerificationStatus = s.verificationStatus,
                    rawIsVerified = s.isVerified
                )
                tvStoreName.text = s.name
                ivStoreVerified.visibility = if (identity.isOfficiallyVerified) View.VISIBLE else View.GONE
                ivStoreLogoVerifiedOverlay.visibility = if (identity.isOfficiallyVerified) View.VISIBLE else View.GONE
                tvStoreVerifiedPill.visibility = if (identity.isOfficiallyVerified) View.VISIBLE else View.GONE
                com.gomezmart.app.util.UserPlanVisualHelper.applyStorePlanBadge(
                    tvStorePlanBadge,
                    identity.planTier,
                    compact = true
                )
                com.gomezmart.app.util.UserPlanVisualHelper.applyStoreCardStroke(
                    cardStoreItem,
                    identity.planTier,
                    ContextCompat.getColor(root.context, R.color.slate_200)
                )
                if (identity.planTier.isPaidOrCourtesy) {
                    com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                        avatarCard = cardStoreLogo,
                        planTier = identity.planTier,
                        size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                        outerGoldRingView = viewStoreLogoOuterRing,
                        customFrameId = s.logoFrameId
                    )
                } else {
                    val density = root.resources.displayMetrics.density
                    com.gomezmart.app.util.AvatarFrameViewHelper.clearFrame(viewStoreLogoOuterRing)
                    viewStoreLogoOuterRing.visibility = View.GONE
                    cardStoreLogo.strokeColor = ContextCompat.getColor(root.context, R.color.slate_200)
                    cardStoreLogo.strokeWidth = (1f * density).toInt()
                }
                tvStoreCategory.text = when (s.businessType.uppercase(Locale.ROOT)) {
                    "HOTEL" -> "Hospedaje y Turismo"
                    "LOANS" -> "Servicios de Préstamos"
                    else -> "Tienda de Productos"
                }
                val geoBadge = MarketplaceGeoHelper.formatStoreGeoBadge(s, currentScope, buyerLat, buyerLng)
                tvStoreAddress.text = if (s.address.isNotBlank() && !s.address.equals("Sin dirección", ignoreCase = true)) {
                    "$geoBadge · ${s.address}"
                } else {
                    geoBadge
                }
                tvStoreRating.visibility = View.VISIBLE
                if (s.reviewCount > 0) {
                    tvStoreRating.text = "★ ${String.format(Locale.US, "%.1f", s.averageRating)} (${s.reviewCount})"
                    tvStoreRating.setBackgroundResource(R.drawable.bg_pill_amber_light)
                    tvStoreRating.setTextColor(android.graphics.Color.parseColor("#B45309"))
                } else {
                    tvStoreRating.text = "☆ 0.0 (0)"
                    tvStoreRating.setBackgroundResource(R.drawable.bg_pill_slate_light)
                    tvStoreRating.setTextColor(ContextCompat.getColor(root.context, R.color.slate_500))
                }
                if (s.followersCount > 0) {
                    tvStoreFollowers.visibility = View.VISIBLE
                    tvStoreFollowers.text = "👥 ${s.followersCount}"
                } else {
                    tvStoreFollowers.visibility = View.GONE
                }
                GlideHelper.loadImageWithProgressBar(
                    context = ivStoreLogo.context,
                    url = s.logoUrl,
                    imageView = ivStoreLogo,
                    progressBar = null,
                    errorPlaceholder = R.drawable.gomezmart_icon
                )
                root.setOnClickListener { onClick(s) }
            }
        }
        override fun getItemCount() = items.size
    }

    inner class RecentShopsAdapter(private val onClick: (StoreModel) -> Unit) : RecyclerView.Adapter<RecentShopsAdapter.ViewHolder>() {
        private var items = listOf<StoreModel>()

        fun updateData(newList: List<StoreModel>) {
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

        inner class ViewHolder(val b: ItemStoreHorizontalBinding) : RecyclerView.ViewHolder(b.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(ItemStoreHorizontalBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val s = items[position]
            with(holder.b) {
                root.alpha = 1f
                root.translationY = 0f

                val identity = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromStoreModel(
                    ownerPlanTier = s.ownerPlanTier,
                    ownerPlanExpiresAt = s.ownerPlanExpiresAt,
                    rawVerificationStatus = s.verificationStatus,
                    rawIsVerified = s.isVerified
                )
                tvStoreNameSmall.text = s.name
                ivStoreVerifiedSmall.visibility = if (identity.isOfficiallyVerified) View.VISIBLE else View.GONE
                ivStoreLogoVerifiedOverlay.visibility = View.GONE
                com.gomezmart.app.util.UserPlanVisualHelper.applyStorePlanBadge(
                    tvStorePlanBadgeSmall,
                    identity.planTier,
                    compact = true
                )
                com.gomezmart.app.util.UserPlanVisualHelper.applyStoreCardStroke(
                    cardStoreHorizontal,
                    identity.planTier,
                    ContextCompat.getColor(root.context, R.color.marketplace_card_stroke)
                )
                if (identity.planTier.isPaidOrCourtesy) {
                    com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                        avatarCard = cardStoreLogoSmall,
                        planTier = identity.planTier,
                        size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                        outerGoldRingView = viewStoreLogoSmallOuterRing,
                        customFrameId = s.logoFrameId
                    )
                } else {
                    val density = root.resources.displayMetrics.density
                    com.gomezmart.app.util.AvatarFrameViewHelper.clearFrame(viewStoreLogoSmallOuterRing)
                    viewStoreLogoSmallOuterRing.visibility = View.GONE
                    cardStoreLogoSmall.strokeColor = ContextCompat.getColor(root.context, R.color.slate_200)
                    cardStoreLogoSmall.strokeWidth = (1f * density).toInt()
                }

                tvStoreDateSmall.text = when (s.businessType.uppercase(Locale.ROOT)) {
                    "HOTEL" -> "Hotelería"
                    "LOANS" -> "Préstamos"
                    else -> "Productos"
                }

                if (s.reviewCount > 0) {
                    tvStoreRatingSmall.visibility = View.VISIBLE
                    tvStoreRatingSmall.text = "★ ${String.format(Locale.US, "%.1f", s.averageRating)} (${s.reviewCount})"
                    tvStoreRatingSmall.setBackgroundResource(R.drawable.bg_pill_amber_light)
                    tvStoreRatingSmall.setTextColor(ContextCompat.getColor(root.context, R.color.amber_700))
                } else {
                    tvStoreRatingSmall.visibility = View.VISIBLE
                    tvStoreRatingSmall.text = root.context.getString(R.string.mk_new)
                    tvStoreRatingSmall.setBackgroundResource(R.drawable.bg_pill_purple_light)
                    tvStoreRatingSmall.setTextColor(ContextCompat.getColor(root.context, R.color.purple_700))
                }
                val geoBadge = MarketplaceGeoHelper.formatStoreGeoBadge(s, currentScope, buyerLat, buyerLng)
                if (geoBadge.isNotBlank()) {
                    tvStoreGeoSmall.visibility = View.VISIBLE
                    tvStoreGeoSmall.text = geoBadge
                } else {
                    tvStoreGeoSmall.visibility = View.GONE
                }
                GlideHelper.loadImageWithProgressBar(
                    context = ivStoreLogoSmall.context,
                    url = s.logoUrl,
                    imageView = ivStoreLogoSmall,
                    progressBar = pbStoreLogoSmallLoading,
                    errorPlaceholder = R.drawable.gomezmart_icon
                )
                root.setOnClickListener { onClick(s) }
            }
        }
        override fun getItemCount() = items.size
    }

    private fun loadFollowedStoresUpdates() {
        val currentUser = FirebaseAuth.getInstance().currentUser
        if (currentUser == null || currentUser.isAnonymous) {
            followedStoreIds = emptySet()
            followedStoreUpdates = emptyList()
            if (_binding != null) {
                followedUpdatesAdapter.updateData(emptyList())
                if (currentMode == "FOLLOWING") filterDataByMode()
                else {
                    binding.layoutFollowedUpdatesHeader.visibility = View.GONE
                    binding.rvFollowedUpdates.visibility = View.GONE
                }
            }
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val (ids, updates) = SocialRepository.fetchFollowedStoresData(db, currentUser.uid)
            if (!isAdded || _binding == null) return@launch
            followedStoreIds = ids
            followedStoreUpdates = updates
            followedUpdatesAdapter.updateData(updates)
            val showBanner = searchQuery.isEmpty() && (currentMode == "ALL" || currentMode == "FOLLOWING") && updates.isNotEmpty()
            binding.layoutFollowedUpdatesHeader.visibility = if (showBanner) View.VISIBLE else View.GONE
            binding.rvFollowedUpdates.visibility = if (showBanner) View.VISIBLE else View.GONE
            if (currentMode == "FOLLOWING") {
                filterDataByMode()
            }
        }
    }

    inner class FollowedUpdatesAdapter(private val onClick: (StoreUpdate) -> Unit) : RecyclerView.Adapter<FollowedUpdatesAdapter.ViewHolder>() {
        private var items = listOf<StoreUpdate>()
        fun updateData(newList: List<StoreUpdate>) {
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
        inner class ViewHolder(val b: ItemStoreUpdateBinding) : RecyclerView.ViewHolder(b.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
            ItemStoreUpdateBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        )
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            with(holder.b) {
                tvUpdateStoreName.text = item.storeName.ifBlank { "Tienda GoMezMart" }
                val sdf = SimpleDateFormat("dd MMM • HH:mm", Locale.forLanguageTag("es-PE"))
                tvUpdateTime.text = if (item.createdAt > 0) sdf.format(Date(item.createdAt)) else "Reciente"
                tvUpdateTitle.text = item.title
                tvUpdateMessage.text = item.message
                tvUpdateMessage.visibility = if (item.message.isBlank()) View.GONE else View.VISIBLE

                when (item.type) {
                    "NEW_PRODUCT" -> {
                        tvUpdateTypeBadge.text = root.context.getString(R.string.mk_badge_product)
                        tvUpdateTypeBadge.setBackgroundResource(R.drawable.bg_pill_emerald_light)
                        tvUpdateTypeBadge.setTextColor(ContextCompat.getColor(root.context, R.color.emerald_700))
                    }
                    "PROMO" -> {
                        tvUpdateTypeBadge.text = root.context.getString(R.string.mk_badge_offer)
                        tvUpdateTypeBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                        tvUpdateTypeBadge.setTextColor(android.graphics.Color.parseColor("#B45309"))
                    }
                    else -> {
                        tvUpdateTypeBadge.text = root.context.getString(R.string.mk_badge_announcement)
                        tvUpdateTypeBadge.setBackgroundResource(R.drawable.bg_pill_purple_light)
                        tvUpdateTypeBadge.setTextColor(ContextCompat.getColor(root.context, R.color.purple_700))
                    }
                }

                if (!item.storeLogoUrl.isNullOrBlank()) {
                    Glide.with(ivUpdateStoreLogo)
                        .load(item.storeLogoUrl)
                        .apply(GlideHelper.getOptions(ivUpdateStoreLogo.context, showPlaceholder = false))
                        .circleCrop()
                        .into(ivUpdateStoreLogo)
                } else {
                    ivUpdateStoreLogo.setImageResource(R.drawable.gomezmart_icon)
                }

                if (!item.imageUrl.isNullOrBlank()) {
                    cardUpdateThumb.visibility = View.VISIBLE
                    Glide.with(ivUpdateThumb)
                        .load(item.imageUrl)
                        .apply(GlideHelper.getOptions(ivUpdateThumb.context, showPlaceholder = false))
                        .centerCrop()
                        .into(ivUpdateThumb)
                } else {
                    cardUpdateThumb.visibility = View.GONE
                }

                root.setOnClickListener { onClick(item) }
            }
        }
        override fun getItemCount() = items.size
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}