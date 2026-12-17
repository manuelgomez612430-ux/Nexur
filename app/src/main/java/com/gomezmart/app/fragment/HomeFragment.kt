package com.gomezmart.app.fragment

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.util.Log
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Bundle
import android.view.GestureDetector
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.gomezmart.app.*
import com.gomezmart.app.adapter.RecentActivityAdapter
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.AppMessage
import com.gomezmart.app.data.OrderModel
import com.gomezmart.app.data.QuickAction
import com.gomezmart.app.databinding.FragmentHomeBinding
import com.gomezmart.app.databinding.ItemOrderCardBinding
import kotlinx.coroutines.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val homeBinding get() = _binding!!
    private val database: AppDatabase?
        get() = context?.applicationContext?.let { AppDatabase.getDatabase(it) }
    private val db = FirebaseFirestore.getInstance()
    private var activityFilters = mutableSetOf<String>()
    private lateinit var quickActionsAdapter: QuickActionsAdapter
    private val registrations = mutableListOf<ListenerRegistration>()
    private var syncEventsJob: kotlinx.coroutines.Job? = null
    private var billingManager: com.gomezmart.app.util.BillingManager? = null
    private var isStoreVerified: Boolean = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return homeBinding.root
    }

    override fun onStart() {
        super.onStart()
        listenForNewMessages()
        attachPlanProListener()
        syncEventsJob?.cancel()
        syncEventsJob = viewLifecycleOwner.lifecycleScope.launch {
            com.gomezmart.app.sync.BusinessRealtimeSyncEngine.events.collect { ev ->
                if (ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.SALES ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.INVENTORY ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.EXPENSES ||
                    ev.domain == com.gomezmart.app.sync.BusinessRealtimeSyncEngine.SyncDomain.UPLOAD_COMPLETED
                ) {
                    if (_binding != null) loadDashboardData()
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        // Limpieza agresiva de escuchadores para evitar calentamiento en segundo plano
        syncEventsJob?.cancel()
        syncEventsJob = null
        registrations.forEach { it.remove() }
        registrations.clear()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        
        // Manejar insets para la cabecera (Edge-to-Edge)
        // Nota: layoutVentaActions ya está por encima de cardBottomNavContainer (que absorbe el inset inferior),
        // por lo que no debemos volver a sumarle el inset de la barra de navegación.
        val base = activity as? BaseActivity
        base?.applyWindowInsetsHeight(homeBinding.topHeaderBackground, applyTop = true, applyBottom = false)
        base?.applyWindowInsets(homeBinding.headerTitle, applyTop = true, applyBottom = false)

        loadUserLogo()
        loadActivityFilters()
        updateUIForBusinessType()
        setupListeners()
        setupParaHoyListeners()
        setupPlanProButton()
        com.gomezmart.app.dialog.AiCreditsStoreSheet.bindChip(this, homeBinding.btnAiCreditsChip) { billingManager }
        setupActivityListeners()
        loadDashboardData()
        renderMarketHero()
    }

    private fun listenForNewMessages() {
        val ctx = context ?: return
        if (SyncManager(ctx).isGuestUser()) return
        val userId = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val prefs = ctx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val lastRead = prefs.getLong("last_mailbox_read_time", 0L)

        // Solo hace falta saber si hay algo nuevo: lectura única acotada (últimos 20 por fuente) con la
        // caché compartida de comunicados, en vez de 2 listeners vivos sobre colecciones completas.
        viewLifecycleOwner.lifecycleScope.launch {
            val snap = runCatching {
                com.gomezmart.app.util.SystemAnnouncementsRepository.load(
                    FirebaseFirestore.getInstance(), userId,
                    com.gomezmart.app.util.SystemAnnouncementsRepository.LIST_MAX_AGE_MS
                )
            }.getOrNull() ?: return@launch
            val messages = (snap.global + snap.private).mapNotNull { doc ->
                try {
                    AppMessage(doc.id, doc.getString("title") ?: "", doc.getString("content") ?: "", doc.get("timestamp"))
                } catch (e: Exception) { null }
            }
            checkIfAnyNew(messages, lastRead)
        }
    }

    private fun checkIfAnyNew(messages: List<AppMessage>, lastRead: Long) {
        val ctx = context ?: return
        val hasNew = messages.any { message ->
            val ts = when (val t = message.timestamp) {
                is Timestamp -> t.toDate().time
                is String -> try { t.toLong() } catch (e: Exception) { 0L }
                is Long -> t
                else -> 0L
            }
            ts > lastRead
        }
        if (hasNew) {
            ctx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                .edit().putBoolean("has_new_message", true).apply()
        }
    }

    override fun onResume() {
        super.onResume()
        updateCollabBadge()
        updatePlanProButtonUI()
        loadUserLogo()
        renderMarketHero()
        (activity as? MainActivity)?.refreshGlobalNexiVisibility()
    }

    fun refreshFromCopilot() {
        if (!isAdded || _binding == null) return
        lastDashboardLoad = 0
        loadDashboardData()
    }

    private fun setupPlanProButton() {
        val ctx = context ?: return
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        if (bizPrefs.getBoolean("is_collaborator_mode", false)) {
            homeBinding.btnProductsPlanPro.visibility = View.GONE
            return
        }

        homeBinding.btnProductsPlanPro.visibility = View.VISIBLE
        homeBinding.btnProductsPlanPro.setOnClickListener {
            val baseActivity = activity as? BaseActivity
            if (baseActivity?.requireLoginForGuest(tr(com.gomezmart.app.R.string.c_obtener_el_plan_profesional_y_la)) == true) return@setOnClickListener
            val hasCourtesy = com.gomezmart.app.util.BillingManager.hasActiveCourtesyPlan(ctx)
            val activeTier = com.gomezmart.app.util.BillingManager.getActiveTier(ctx)
            if (hasCourtesy) {
                com.gomezmart.app.util.CourtesyExperienceManager.showCourtesyExperienceDialog(
                    requireActivity(),
                    isFirstCelebration = false
                )
            } else if (isStoreVerified || activeTier != com.gomezmart.app.util.BillingManager.TIER_FREE) {
                showVerifiedStoreInfoDialog()
            } else {
                showSubscriptionBottomSheet()
            }
        }

        billingManager = com.gomezmart.app.util.BillingManager(ctx) { verified, _ ->
            isStoreVerified = verified
            if (_binding != null && isAdded) activity?.runOnUiThread { updatePlanProButtonUI() }
        }
        billingManager?.startConnection()
        updatePlanProButtonUI()
    }

    private fun attachPlanProListener() {
        val ctx = context ?: return
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        if (bizPrefs.getBoolean("is_collaborator_mode", false)) return
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (!uid.isNullOrEmpty() && !SyncManager(ctx).isGuestUser()) {
            val bType = bizPrefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
            val reg = FirebaseFirestore.getInstance().collection("users").document(uid)
                .collection("settings").document(bType)
                .addSnapshotListener { doc, _ ->
                    val safeCtx = context ?: return@addSnapshotListener
                    if (doc != null && doc.exists()) {
                        isStoreVerified = doc.getBoolean("is_verified") ?: false
                        val tier = doc.getString("subscription_tier")
                        if (!tier.isNullOrEmpty()) {
                            safeCtx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).edit()
                                .putString("subscription_tier", tier)
                                .apply()
                        }
                        if (_binding != null && isAdded) updatePlanProButtonUI()
                    }
                }
            registrations.add(reg)
        }
    }

    fun refreshPlanStatus() {
        if (_binding != null && isAdded) updatePlanProButtonUI()
    }

    private fun updatePlanProButtonUI() {
        val ctx = context ?: return
        val b = _binding ?: return
        val hasCourtesy = com.gomezmart.app.util.BillingManager.hasActiveCourtesyPlan(ctx)
        val tier = com.gomezmart.app.util.BillingManager.getActiveTier(ctx)
        val hasActivePlan = hasCourtesy || tier != com.gomezmart.app.util.BillingManager.TIER_FREE
        if (hasActivePlan) {
            b.btnProductsPlanPro.text = when {
                hasCourtesy -> com.gomezmart.app.util.CourtesyExperienceManager.formatCompactCountdownBadge(ctx)
                tier == com.gomezmart.app.util.BillingManager.TIER_VIP_30 -> "👑 Plan Empresarial Activo ✔"
                else -> "🛡️ Plan Profesional Activo ✔"
            }
            val textColorRes = if (hasCourtesy && tier == com.gomezmart.app.util.BillingManager.TIER_VIP_30) R.color.amber_700 else R.color.emerald_700
            val strokeColorRes = if (hasCourtesy && tier == com.gomezmart.app.util.BillingManager.TIER_VIP_30) R.color.orange_200 else R.color.emerald_200
            val bgColorRes = if (hasCourtesy && tier == com.gomezmart.app.util.BillingManager.TIER_VIP_30) R.color.amber_50 else R.color.emerald_50
            b.btnProductsPlanPro.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, textColorRes))
            b.btnProductsPlanPro.strokeColor = ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(ctx, strokeColorRes))
            b.btnProductsPlanPro.backgroundTintList = ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(ctx, bgColorRes))
        } else {
            b.btnProductsPlanPro.text = tr(com.gomezmart.app.R.string.c_comprar_plan_profesional)
            b.btnProductsPlanPro.setTextColor(androidx.core.content.ContextCompat.getColor(ctx, R.color.purple_700))
            b.btnProductsPlanPro.strokeColor = ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(ctx, R.color.purple_200))
            b.btnProductsPlanPro.backgroundTintList = ColorStateList.valueOf(androidx.core.content.ContextCompat.getColor(ctx, R.color.purple_50))
        }
    }

    private fun showSubscriptionBottomSheet() {
        val act = activity ?: return
        com.gomezmart.app.util.BillingManager.showSubscriptionBottomSheet(act, billingManager)
    }

    private fun showVerifiedStoreInfoDialog() {
        val act = activity ?: return
        com.gomezmart.app.util.CourtesyExperienceManager.showActivePlanDashboardSheet(
            activity = act,
            billingManager = billingManager,
            isFirstCelebration = false
        )
    }

    private fun updateCollabBadge() {
        val ctx = context ?: return
        val prefs = ctx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val hasNew = prefs.getBoolean("has_new_request", false)
        if (_binding != null) {
            homeBinding.viewCollabBadgeMain.visibility = if (hasNew) View.VISIBLE else View.GONE
        }
    }

    private fun clearCollabBadge() {
        val ctx = context ?: return
        ctx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            .edit().putBoolean("has_new_request", false).apply()
        if (_binding != null) {
            homeBinding.viewCollabBadgeMain.visibility = View.GONE
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            loadDashboardData()
        }
    }



    private fun loadActivityFilters() {
        val prefs = requireContext().getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val saved = prefs.getString("activity_filters_v2", "TODOS") ?: "TODOS"
        activityFilters = saved.split(",").filter { it.isNotEmpty() }.toMutableSet()
        if (activityFilters.isEmpty()) activityFilters.add("TODOS")
    }

    private fun updateUIForBusinessType() {
        val prefs = requireContext().getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "PRODUCTS")
        
        if (businessType == "SERVICES") {
            homeBinding.tvRealizarVentaText.text = tr(com.gomezmart.app.R.string.c_registrar_servicio)
        } else {
            homeBinding.tvRealizarVentaText.text = tr(com.gomezmart.app.R.string.c_realizar_venta)
        }
    }

    private fun setupListeners() {
        homeBinding.cardMarketHero.setOnClickListener {
            handleMarketClick()
        }
        homeBinding.btnIrVentas.setOnClickListener { startToolActivity(Intent(requireContext(), VentasActivity::class.java)) }
        homeBinding.btnScanVenta.setOnClickListener { (activity as? MainActivity)?.startDirectScanner() }

        homeBinding.ivLogoHome.setOnClickListener { 
            clearCollabBadge()
            (activity as? MainActivity)?.navigateToGestion()
        }
        homeBinding.cardLogoHome.setOnClickListener { 
            clearCollabBadge()
            (activity as? MainActivity)?.navigateToGestion()
        }
        homeBinding.btnInfoDashboard.setOnClickListener { showFinancialInfoDialog() }

        homeBinding.btnGastosCentral.setOnClickListener {
            startToolActivity(
                GastosActivity.createIntent(
                    requireContext(),
                    com.gomezmart.app.expenses.ExpenseSystemContext.PRODUCTS
                )
            )
        }
        homeBinding.btnGastosCentral.setOnLongClickListener {
            com.gomezmart.app.expenses.QuickExpenseBottomSheet
                .newInstance(com.gomezmart.app.expenses.ExpenseSystemContext.PRODUCTS)
                .show(childFragmentManager, com.gomezmart.app.expenses.QuickExpenseBottomSheet.TAG)
            true
        }

        homeBinding.btnDeliveriesCentral.setOnClickListener {
            if (!com.gomezmart.app.util.AppRemoteConfigGuard.isFeatureEnabled(requireContext(), "products_delivery", true)) {
                Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_delivery_se_encuentra_en_mantenimiento_t), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            startToolActivity(Intent(requireContext(), DeliveriesActivity::class.java))
        }

        homeBinding.btnCompromisosCentral.setOnClickListener {
            startToolActivity(Intent(requireContext(), CommitmentsActivity::class.java))
        }

        homeBinding.btnCajaCentral.setOnClickListener {
            startToolActivity(Intent(requireContext(), CajaActivity::class.java))
        }

        homeBinding.btnDeudoresCentral.setOnClickListener {
            startToolActivity(Intent(requireContext(), DeudoresActivity::class.java))
        }

        homeBinding.btnHistorialCentral.setOnClickListener {
            startToolActivity(Intent(requireContext(), SalesHistoryActivity::class.java))
        }

        homeBinding.cardDashboard.setOnClickListener { 
            (activity as? MainActivity)?.checkPinAndNavigate { 
                (activity as? MainActivity)?.navigateToMetricas()
            }
        }
    }

    private fun handleMarketClick() {
        val baseActivity = activity as? BaseActivity
        if (baseActivity?.requireLoginForGuest(tr(com.gomezmart.app.R.string.c_publicar_o_editar_tu_tienda_en)) == true) return
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val ctx = context ?: return
        val prefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val storeName = prefs.getString("PRODUCTS_name", prefs.getString("business_name", "Mi Tienda")) ?: "Mi Tienda"
        startToolActivity(Intent(requireContext(), StoreProfileActivity::class.java).apply {
            putExtra("STORE_ID", uid)
            putExtra("IS_OWNER", true)
            putExtra("FORCE_RUBRO", "PRODUCTS")
            putExtra("STORE_NAME", storeName)
        })
    }

    private fun renderMarketHero() {
        val ctx = context ?: return
        val b = _binding ?: return
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)

        if (isCollab) {
            b.cardMarketHero.visibility = View.GONE
        } else {
            b.cardMarketHero.visibility = View.VISIBLE
            val isOnline = com.gomezmart.app.util.StorePublishPrefs.isOnline(bizPrefs, "PRODUCTS")
            if (isOnline) {
                b.tvMarketHeroTag.text = tr(com.gomezmart.app.R.string.c_tienda_publicada_rol_dueno)
                b.tvMarketHeroTitle.text = tr(com.gomezmart.app.R.string.c_mi_tienda_catalogo_online)
                b.tvMarketHeroSubtitle.text = tr(com.gomezmart.app.R.string.c_visible_en_el_mercado_edita_vitrina)
                b.tvMarketHeroAction.text = tr(com.gomezmart.app.R.string.c_abrir_editor_en_vivo)
                loadWeeklyPageVisits()
            } else {
                b.tvMarketHeroTag.text = tr(com.gomezmart.app.R.string.c_modo_privado_sin_publicar)
                b.tvMarketHeroTitle.text = tr(com.gomezmart.app.R.string.c_prepara_y_publica_tu_tienda)
                b.tvMarketHeroSubtitle.text = tr(com.gomezmart.app.R.string.c_gestiona_en_privado_sin_prisa_al)
                b.tvMarketHeroAction.text = tr(com.gomezmart.app.R.string.c_preparar_pagina)
            }
        }
    }

    /**
     * "N visitas esta semana" en la tarjeta de la página, con los contadores diarios de
     * `store_metrics/{uid}_PRODUCTS/days/{yyyyMMdd}` (campo pageVisits). Como mucho 7 lecturas,
     * y el resultado se guarda 1 hora para no volver a leer en cada apertura del inicio.
     */
    private fun loadWeeklyPageVisits() {
        val ctx = context ?: return
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val prefs = ctx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val cachedAt = prefs.getLong("home_week_visits_at", 0L)
        if (System.currentTimeMillis() - cachedAt in 0 until 60L * 60 * 1000) {
            renderWeeklyVisits(prefs.getInt("home_week_visits", 0))
            return
        }
        val fmt = SimpleDateFormat("yyyyMMdd", Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
        val fromKey = fmt.format(Date(System.currentTimeMillis() - 6L * 24 * 60 * 60 * 1000))
        FirebaseFirestore.getInstance().collection("store_metrics").document("${uid}_PRODUCTS")
            .collection("days")
            .orderBy(com.google.firebase.firestore.FieldPath.documentId())
            .startAt(fromKey)
            .limit(8)
            .get()
            .addOnSuccessListener { snap ->
                val total = snap.documents.sumOf { (it.getLong("pageVisits") ?: 0L).toInt() }
                context?.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)?.edit()
                    ?.putInt("home_week_visits", total)
                    ?.putLong("home_week_visits_at", System.currentTimeMillis())
                    ?.apply()
                renderWeeklyVisits(total)
            }
            .addOnFailureListener { Log.w("HomeFragment", "No se pudieron leer las visitas de la semana", it) }
    }

    private fun renderWeeklyVisits(total: Int) {
        val b = _binding ?: return
        if (total <= 0) return
        b.tvMarketHeroSubtitle.text = if (total == 1) tr(com.gomezmart.app.R.string.c_1_visita_esta_semana_edita_vitrina)
            else tr(com.gomezmart.app.R.string.c_visitas_esta_semana_edita_vitrina_y, total)
    }

    private fun renderDebtorsBadge(overdue: Int) {
        val b = _binding ?: return
        if (!isAdded) return
        val tv = b.tvDeudoresBadge
        if (overdue <= 0) { tv.visibility = View.GONE; return }
        tv.text = if (overdue > 99) "99+" else overdue.toString()
        tv.background = pillBackground(R.color.red_600)
        tv.visibility = View.VISIBLE
    }

    private fun loadUserLogo() {
        if (_binding == null || !isAdded) return
        
        val prefs = requireContext().getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        val cloudLogo = prefs.getString("${businessType}_logo_url", null)
        val localPath = prefs.getString("business_logo_local", null)
        
        val defaultLogo = when (businessType.uppercase()) {
            "HOTEL" -> R.drawable.logo_sistema_hoteles
            "LOANS" -> R.drawable.logo_sistema_prestamos
            else -> R.drawable.logo_sistema_productos
        }
        val localFile = localPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
        val glide = Glide.with(this)

        when {
            // 1. Prioridad: Logo en la nube
            !cloudLogo.isNullOrBlank() -> {
                glide.load(cloudLogo.trim())
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .circleCrop()
                    .placeholder(defaultLogo)
                    .error(defaultLogo)
                    .into(homeBinding.ivLogoHome)
            }
            // 2. Respaldo: Logo local
            localFile != null -> {
                glide.load(localFile)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .circleCrop()
                    .placeholder(defaultLogo)
                    .error(defaultLogo)
                    .into(homeBinding.ivLogoHome)
            }
            // 3. Fallback: Logo oficial por defecto según el sistema
            else -> {
                glide.load(defaultLogo)
                    .circleCrop()
                    .into(homeBinding.ivLogoHome)
            }
        }
    }

    private fun startToolActivity(intent: Intent) {
        (activity as? BaseActivity)?.startActivityWithFade(intent)
    }

    private var lastDashboardLoad: Long = 0
    private fun loadDashboardData() {
        val now = System.currentTimeMillis()
        if (now - lastDashboardLoad < 1000) return
        lastDashboardLoad = now
        
        val bizPrefs = requireContext().getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val collabPrefs = requireContext().getSharedPreferences("CollabPermissions", Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)

        val businessType = bizPrefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        val systemName = bizPrefs.getString("${businessType}_name", "") ?: ""
        val businessName = bizPrefs.getString("business_name", "") ?: ""

        val userFullName = requireContext().getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).getString("user_full_name", null) ?: FirebaseAuth.getInstance().currentUser?.displayName ?: "Usuario"
        val resolvedBizLabel = systemName.ifBlank { businessName }.takeIf { it.isNotBlank() && !it.equals("Mi Negocio", ignoreCase = true) }

        val todayFmt = SimpleDateFormat("dd MMM", Locale.forLanguageTag("es-PE"))
        homeBinding.tvHeaderTodayPill.text = todayFmt.format(Date()).replaceFirstChar { it.uppercase() }
        homeBinding.tvVersionFooterMain.text = tr(com.gomezmart.app.R.string.c_gomezmart_pos_acceso_anticipado)

        if (isCollab) {
            val collabName = collabPrefs.getString("collab_name", "Colaborador")
            homeBinding.tvMainBusinessName.text = tr(com.gomezmart.app.R.string.c_hola, collabName)
            homeBinding.tvWelcomeSubtitle.visibility = View.VISIBLE
            homeBinding.tvWelcomeSubtitle.text = resolvedBizLabel?.let { "Colaborador · $it" } ?: "Modo colaborador"
        } else {
            homeBinding.tvMainBusinessName.text = tr(com.gomezmart.app.R.string.c_hola, userFullName)
            homeBinding.tvWelcomeSubtitle.visibility = View.VISIBLE
            homeBinding.tvWelcomeSubtitle.text = resolvedBizLabel ?: tr(com.gomezmart.app.R.string.c_panel_de_control)
        }
        
        val currency = com.gomezmart.app.util.CurrencyManager.getSymbol(requireContext())
        val capital = com.gomezmart.app.util.SafePrefs.float(bizPrefs, "business_capital", 0f)

        lifecycleScope.launch(Dispatchers.Main) {
            try {
                val dbInstance = database ?: return@launch
                val calendar = Calendar.getInstance()
                calendar.set(Calendar.HOUR_OF_DAY, 0)
                calendar.set(Calendar.MINUTE, 0)
                calendar.set(Calendar.SECOND, 0)
                calendar.set(Calendar.MILLISECOND, 0)
                val startOfToday = calendar.timeInMillis

                val totalSales = withContext(Dispatchers.IO) { dbInstance.saleDao().getSalesAmountFrom(startOfToday) }
                val totalProfit = withContext(Dispatchers.IO) { dbInstance.saleDao().getProfitFrom(startOfToday) }
                val totalExpenses = withContext(Dispatchers.IO) { dbInstance.expenseDao().getExpensesAmountFrom(startOfToday) ?: 0.0 }

                if (_binding != null) {
                    homeBinding.tvVentasHoyMain.text = com.gomezmart.app.util.CurrencyManager.format(totalSales, currency)
                    homeBinding.tvUtilidadHoyMain.text = com.gomezmart.app.util.CurrencyManager.format(totalProfit, currency)
                    homeBinding.tvGastosHoyMain.text = "- ${com.gomezmart.app.util.CurrencyManager.format(totalExpenses, currency)}"
                    homeBinding.tvCapitalMain.text = com.gomezmart.app.util.CurrencyManager.format(capital.toDouble(), currency)
                }

                // Venta de hoy frente a ayer (ayer = desde el inicio de ayer menos lo de hoy).
                val startOfYesterday = startOfToday - 24L * 60 * 60 * 1000
                val sinceYesterday = withContext(Dispatchers.IO) { dbInstance.saleDao().getSalesAmountFrom(startOfYesterday) }
                renderSalesVsYesterday(totalSales, sinceYesterday - totalSales)

                // Caja abierta/cerrada y productos agotados: consultas locales baratas.
                val cajaOpen = withContext(Dispatchers.IO) {
                    runCatching { dbInstance.cashDao()?.getOpenSession() != null }.getOrNull()
                }
                val outOfStock = withContext(Dispatchers.IO) {
                    runCatching { dbInstance.productDao()?.getAgotados()?.size ?: 0 }.getOrDefault(0)
                }
                renderCajaBadge(cajaOpen)
                // Deudores con cobro vencido o de hoy y saldo pendiente (consulta local de Room).
                val overdueDebtors = withContext(Dispatchers.IO) {
                    runCatching {
                        dbInstance.debtorDao()?.getPendingCollections(startOfToday + 24L * 60 * 60 * 1000)
                            ?.count { it.deudaTotal > 0.009 } ?: 0
                    }.getOrDefault(0)
                }
                renderDebtorsBadge(overdueDebtors)
                paraHoyOutOfStock = outOfStock
                renderParaHoy()
                loadPendingOrdersCount()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    // ---- Inicio de Tienda: venta vs ayer, panel "Para hoy" y etiquetas de Caja/Delivery ----

    private var paraHoyOutOfStock = 0
    private var paraHoyPendingOrders = 0

    private fun pillBackground(colorRes: Int): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = 8f * resources.displayMetrics.density
            setColor(androidx.core.content.ContextCompat.getColor(requireContext(), colorRes))
        }

    private fun renderSalesVsYesterday(today: Double, yesterday: Double) {
        if (_binding == null || !isAdded) return
        val tv = homeBinding.tvVentasVsAyer
        if (yesterday <= 0.0) { tv.visibility = View.GONE; return }
        val pct = ((today - yesterday) / yesterday * 100).let { Math.round(it).toInt() }
        val up = pct >= 0
        tv.text = if (up) "▲ $pct% vs ayer" else "▼ ${-pct}% vs ayer"
        tv.setTextColor(androidx.core.content.ContextCompat.getColor(requireContext(),
            if (up) R.color.emerald_700 else R.color.red_600))
        tv.visibility = View.VISIBLE
    }

    private fun renderCajaBadge(open: Boolean?) {
        if (_binding == null || !isAdded) return
        val tv = homeBinding.tvCajaBadge
        if (open == null) { tv.visibility = View.GONE; return }
        tv.text = if (open) "ABIERTA" else "CERRADA"
        tv.background = pillBackground(if (open) R.color.emerald_700 else R.color.slate_400)
        tv.visibility = View.VISIBLE
    }

    private fun renderDeliveryBadge(newOrders: Int) {
        if (_binding == null || !isAdded) return
        val tv = homeBinding.tvDeliveryBadge
        if (newOrders <= 0) { tv.visibility = View.GONE; return }
        tv.text = if (newOrders > 99) "99+ NUEVOS" else "$newOrders NUEVOS"
        tv.background = pillBackground(R.color.orange_500)
        tv.visibility = View.VISIBLE
    }

    private fun isParaHoyHidden(): Boolean =
        requireContext().getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            .getBoolean("home_para_hoy_hidden", false)

    private fun setParaHoyHidden(hidden: Boolean) {
        requireContext().getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).edit()
            .putBoolean("home_para_hoy_hidden", hidden).apply()
        renderParaHoy()
    }

    private fun renderParaHoy() {
        if (_binding == null || !isAdded) return
        val pending = paraHoyPendingOrders
        val out = paraHoyOutOfStock
        val total = pending + out
        homeBinding.rowParaHoyPedidos.visibility = if (pending > 0) View.VISIBLE else View.GONE
        homeBinding.tvParaHoyPedidos.text =
            if (pending == 1) tr(com.gomezmart.app.R.string.c_1_pedido_espera_envio) else tr(com.gomezmart.app.R.string.c_pedidos_esperan_envio, pending)
        homeBinding.rowParaHoyAgotados.visibility = if (out > 0) View.VISIBLE else View.GONE
        homeBinding.tvParaHoyAgotados.text =
            if (out == 1) "1 producto agotado" else "$out productos agotados"
        val hidden = isParaHoyHidden()
        homeBinding.cardParaHoy.visibility = if (total > 0 && !hidden) View.VISIBLE else View.GONE
        homeBinding.tvShowParaHoy.visibility = if (total > 0 && hidden) View.VISIBLE else View.GONE
        homeBinding.tvShowParaHoy.text = tr(com.gomezmart.app.R.string.c_para_hoy_mostrar, total)
    }

    private fun setupParaHoyListeners() {
        homeBinding.btnHideParaHoy.setOnClickListener { setParaHoyHidden(true) }
        homeBinding.tvShowParaHoy.setOnClickListener { setParaHoyHidden(false) }
        homeBinding.rowParaHoyPedidos.setOnClickListener { homeBinding.btnDeliveriesCentral.performClick() }
        homeBinding.rowParaHoyAgotados.setOnClickListener {
            try {
                startToolActivity(Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_products.InventarioActivity"))
            } catch (e: Exception) {
                Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_no_se_pudo_abrir_el_inventario), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Cuenta los pedidos que esperan envío con una consulta de conteo (1 lectura por cada 1000),
     * con la misma tienda que usa DeliveriesActivity. Si falla, el panel y la etiqueta se omiten.
     */
    private fun loadPendingOrdersCount() {
        val ctx = context ?: return
        val storeId = if (com.gomezmart.app.team.TeamAccess.isCollaboratorMode(ctx)) {
            if (!com.gomezmart.app.team.TeamAccess.can(ctx, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) return
            com.gomezmart.app.team.TeamAccess.ownerUid(ctx) ?: return
        } else FirebaseAuth.getInstance().currentUser?.uid ?: return
        val orders = FirebaseFirestore.getInstance().collection("orders").whereEqualTo("storeId", storeId)
        orders.whereIn("status", listOf("PENDING", "ACCEPTED", "READY_FOR_PICKUP"))
            .count().get(com.google.firebase.firestore.AggregateSource.SERVER)
            .addOnSuccessListener { snap ->
                paraHoyPendingOrders = snap.count.toInt()
                renderParaHoy()
            }
            .addOnFailureListener { Log.w("HomeFragment", "Conteo de pedidos por enviar falló", it) }
        orders.whereEqualTo("status", "PENDING")
            .count().get(com.google.firebase.firestore.AggregateSource.SERVER)
            .addOnSuccessListener { snap -> renderDeliveryBadge(snap.count.toInt()) }
            .addOnFailureListener { Log.w("HomeFragment", "Conteo de pedidos nuevos falló", it) }
    }

    fun refreshQuickActions() {
        if (!isAdded) return
        loadDashboardData()
    }

    private fun showFinancialInfoDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle(tr(com.gomezmart.app.R.string.c_dashboard_financiero))
            .setMessage(tr(com.gomezmart.app.R.string.c_resumen_de_tus_operaciones_de_hoy))
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_cerrar), null).show()
    }

    fun checkPinAndNavigate(onSuccess: () -> Unit) {
        if (!com.gomezmart.app.util.SecurityPinStore.hasPin(requireContext())) { onSuccess(); return }
        val etPin = android.widget.EditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = tr(com.gomezmart.app.R.string.c_escribe_el_pin)
        }
        AlertDialog.Builder(requireContext())
            .setTitle(tr(com.gomezmart.app.R.string.c_acceso_restringido))
            .setMessage(tr(com.gomezmart.app.R.string.c_para_ver_esta_seccion_ingresa_tu))
            .setView(etPin)
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_entrar)) { _, _ ->
                if (com.gomezmart.app.util.SecurityPinStore.verifyPin(requireContext(), etPin.text.toString())) onSuccess()
                else Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_pin_incorrecto), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null).show()
    }

    private fun setupActivityListeners() {
    }

    override fun onDestroyView() {
        super.onDestroyView()
        billingManager?.destroy()
        billingManager = null
        _binding = null
    }
}
