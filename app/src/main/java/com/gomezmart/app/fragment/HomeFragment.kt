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

class HomeFragment : Fragment() {

    private var _binding: FragmentHomeBinding? = null
    private val homeBinding get() = _binding!!
    private val database: AppDatabase?
        get() = context?.applicationContext?.let { AppDatabase.getDatabase(it) }
    private val db = FirebaseFirestore.getInstance()
    private var activityFilters = mutableSetOf<String>()
    private lateinit var quickActionsAdapter: QuickActionsAdapter
    private val registrations = mutableListOf<ListenerRegistration>()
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
        val ctx = context ?: return
        val sm = SyncManager(ctx)
        sm.startRealtimeSalesSync { loadDashboardData() }?.let { registrations.add(it) }
    }

    override fun onStop() {
        super.onStop()
        // Limpieza agresiva de escuchadores para evitar calentamiento en segundo plano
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

        // 1. Escuchar mensajes globales
        val regGlobal = FirebaseFirestore.getInstance().collection("app_messages")
            .addSnapshotListener { snapshot, _ ->
                val messages = snapshot?.documents?.mapNotNull { doc ->
                    try {
                        val id = doc.id
                        val title = doc.getString("title") ?: ""
                        val content = doc.getString("content") ?: ""
                        val timestamp = doc.get("timestamp")
                        AppMessage(id, title, content, timestamp)
                    } catch (e: Exception) { null }
                } ?: emptyList()
                checkIfAnyNew(messages, lastRead)
            }
        registrations.add(regGlobal)

        // 2. Escuchar mensajes privados
        val regPrivate = FirebaseFirestore.getInstance().collection("users").document(userId).collection("messages")
            .addSnapshotListener { snapshotPriv, _ ->
                val messages = snapshotPriv?.documents?.mapNotNull { doc ->
                    try {
                        val id = doc.id
                        val title = doc.getString("title") ?: ""
                        val content = doc.getString("content") ?: ""
                        val timestamp = doc.get("timestamp")
                        AppMessage(id, title, content, timestamp)
                    } catch (e: Exception) { null }
                } ?: emptyList()
                checkIfAnyNew(messages, lastRead)
            }
        registrations.add(regPrivate)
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
            if (baseActivity?.requireLoginForGuest("obtener el Plan Profesional y la insignia oficial") == true) return@setOnClickListener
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
            b.btnProductsPlanPro.text = "⭐ Comprar Plan Profesional"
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
        val ctx = context ?: return
        val act = activity ?: return
        val tier = com.gomezmart.app.util.BillingManager.getActiveTier(ctx)
        val isVip = tier == com.gomezmart.app.util.BillingManager.TIER_VIP_30
        val title = if (isVip) "¡Plan Empresarial VIP Activo! 👑" else "¡Plan Profesional Activo! 🛡️"
        val msg = if (isVip) {
            "Tu negocio cuenta con el Plan Empresarial VIP (1.5 GB en la Nube, Posicionamiento Top en el Mercado e IA ampliada)."
        } else {
            "Tu negocio cuenta con el Plan Profesional (250 MB en la Nube e Insignia Oficial de Verificación). ¿Deseas ver los beneficios del Plan Empresarial VIP (S/ 30/mes)?"
        }
        val builder = AlertDialog.Builder(ctx)
            .setTitle(title)
            .setMessage(msg)
            .setIcon(R.drawable.ic_verified_official)
            .setPositiveButton("Excelente", null)
        if (!isVip) {
            builder.setNeutralButton("Ver Plan VIP (S/ 30)") { _, _ ->
                com.gomezmart.app.util.BillingManager.showSubscriptionBottomSheet(act, billingManager, com.gomezmart.app.util.BillingManager.TIER_VIP_30)
            }
        }
        builder.show()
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
            homeBinding.tvRealizarVentaText.text = "REGISTRAR SERVICIO"
        } else {
            homeBinding.tvRealizarVentaText.text = "REALIZAR VENTA"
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
                Toast.makeText(requireContext(), "Delivery se encuentra en mantenimiento temporal.", Toast.LENGTH_SHORT).show()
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
        if (baseActivity?.requireLoginForGuest("publicar o editar tu tienda en el Mercado en Línea") == true) return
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
                b.tvMarketHeroTag.text = "🌐 TIENDA PUBLICADA · ROL DUEÑO"
                b.tvMarketHeroTitle.text = "Mi Tienda & Catálogo Online"
                b.tvMarketHeroSubtitle.text = "Visible en el Mercado · Edita vitrina, ofertas y pedidos"
                b.tvMarketHeroAction.text = "✏️ Abrir Editor en Vivo ➔"
            } else {
                b.tvMarketHeroTag.text = "🔒 MODO PRIVADO · SIN PUBLICAR"
                b.tvMarketHeroTitle.text = "Prepara y publica tu tienda"
                b.tvMarketHeroSubtitle.text = "Gestiona en privado sin prisa · Al publicar activas tu rol Dueño"
                b.tvMarketHeroAction.text = "Preparar página ➔"
            }
        }
    }

    private fun loadUserLogo() {
        if (_binding == null || !isAdded) return
        
        val prefs = requireContext().getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        val cloudLogo = prefs.getString("${businessType}_logo_url", null)
        val localPath = prefs.getString("business_logo_local", null)
        
        val glide = Glide.with(this)
        
        when {
            // 1. Prioridad: Logo en la nube
            !cloudLogo.isNullOrEmpty() -> {
                glide.load(cloudLogo)
                    .diskCacheStrategy(DiskCacheStrategy.ALL)
                    .circleCrop()
                    .into(homeBinding.ivLogoHome)
            }
            // 2. Respaldo: Logo local
            !localPath.isNullOrEmpty() -> {
                val file = File(localPath)
                if (file.exists()) {
                    glide.load(file)
                        .diskCacheStrategy(DiskCacheStrategy.ALL)
                        .circleCrop()
                        .into(homeBinding.ivLogoHome)
                }
            }
            // 3. Fallback: Logo oficial por defecto según el sistema
            else -> {
                val defaultLogo = when (businessType) {
                    "HOTEL" -> R.drawable.logo_sistema_hoteles
                    "LOANS" -> R.drawable.logo_sistema_prestamos
                    else -> R.drawable.logo_sistema_productos
                }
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
        val appVer = runCatching {
            requireContext().packageManager.getPackageInfo(requireContext().packageName, 0).versionName
        }.getOrNull()
        if (!appVer.isNullOrBlank()) {
            homeBinding.tvVersionFooterMain.text = "GoMezMart POS · v$appVer"
        }

        if (isCollab) {
            val collabName = collabPrefs.getString("collab_name", "Colaborador")
            homeBinding.tvMainBusinessName.text = "¡Hola, $collabName!"
            homeBinding.tvWelcomeSubtitle.visibility = View.VISIBLE
            homeBinding.tvWelcomeSubtitle.text = resolvedBizLabel?.let { "Colaborador · $it" } ?: "Modo colaborador"
        } else {
            homeBinding.tvMainBusinessName.text = "¡Hola, $userFullName!"
            homeBinding.tvWelcomeSubtitle.visibility = View.VISIBLE
            homeBinding.tvWelcomeSubtitle.text = resolvedBizLabel ?: "Panel de control"
        }
        
        val currency = bizPrefs.getString("currency_symbol", "S/") ?: "S/"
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
                    homeBinding.tvVentasHoyMain.text = "$currency ${String.format(Locale.getDefault(), "%.2f", totalSales)}"
                    homeBinding.tvUtilidadHoyMain.text = "$currency ${String.format(Locale.getDefault(), "%.2f", totalProfit)}"
                    homeBinding.tvGastosHoyMain.text = "- $currency ${String.format(Locale.getDefault(), "%.2f", totalExpenses)}"
                    homeBinding.tvCapitalMain.text = "$currency ${String.format(Locale.getDefault(), "%.2f", capital)}"
                }
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }
    }

    fun refreshQuickActions() {
        if (!isAdded) return
        loadDashboardData()
    }

    private fun showFinancialInfoDialog() {
        AlertDialog.Builder(requireContext())
            .setTitle("Dashboard Financiero")
            .setMessage("Resumen de tus operaciones de hoy.")
            .setPositiveButton("Cerrar", null).show()
    }

    fun checkPinAndNavigate(onSuccess: () -> Unit) {
        val prefs = requireContext().getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val savedPin = prefs.getString("user_pin", "") ?: ""
        if (savedPin.isEmpty()) { onSuccess(); return }
        val etPin = android.widget.EditText(requireContext()).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = "Escribe el PIN"
        }
        AlertDialog.Builder(requireContext())
            .setTitle("Acceso Restringido")
            .setMessage("Para ver esta sección, ingresa tu PIN de seguridad:")
            .setView(etPin)
            .setPositiveButton("Entrar") { _, _ ->
                if (etPin.text.toString() == savedPin) onSuccess()
                else Toast.makeText(requireContext(), "PIN Incorrecto", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancelar", null).show()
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
