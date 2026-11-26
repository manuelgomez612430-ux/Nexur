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

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHomeBinding.inflate(inflater, container, false)
        return homeBinding.root
    }

    override fun onStart() {
        super.onStart()
        listenForNewMessages()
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
        setupActivityListeners()
        loadDashboardData()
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

    private var hasPlayedNexiWave = false

    override fun onResume() {
        super.onResume()
        updateCollabBadge()
        loadUserLogo()
        if (_binding != null) {
            val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            homeBinding.nexiHomeAvatar.isNightMode = hour >= 20 || hour < 6
            homeBinding.nexiHomeAvatar.startAnimationLoop()
            if (!hasPlayedNexiWave) {
                hasPlayedNexiWave = true
                homeBinding.nexiHomeAvatar.postDelayed({
                    if (_binding != null && isAdded) {
                        homeBinding.nexiHomeAvatar.triggerWave(1.6f)
                    }
                }, 420L)
            }
        }
    }

    override fun onPause() {
        super.onPause()
        _binding?.nexiHomeAvatar?.stopAnimationLoop()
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
            _binding?.nexiHomeAvatar?.startAnimationLoop()
        } else {
            _binding?.nexiHomeAvatar?.stopAnimationLoop()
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
        
        homeBinding.cardNexiAssistant.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            com.gomezmart.app.util.NexiSoundManager.playPop(ctx)
            homeBinding.nexiHomeAvatar.triggerHop(5.2f, 0.34f)
            homeBinding.nexiHomeAvatar.postDelayed({
                if (isAdded) {
                    startToolActivity(Intent(requireContext(), AiChatActivity::class.java))
                }
            }, 140L)
        }

        homeBinding.btnGastosCentral.setOnClickListener {
            startToolActivity(Intent(requireContext(), GastosActivity::class.java))
        }

        homeBinding.btnDeliveriesCentral.setOnClickListener {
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
        val capital = bizPrefs.getFloat("business_capital", 0f)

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

                    val formattedSales = "$currency ${String.format(Locale.getDefault(), "%.2f", totalSales)}"
                    val formattedProfit = "$currency ${String.format(Locale.getDefault(), "%.2f", totalProfit)}"
                    homeBinding.tvNexiHomeTip.text = when {
                        totalSales > 0.0 && totalProfit > 0.0 ->
                            "Llevas $formattedSales en ventas y $formattedProfit de utilidad hoy. ¿Analizamos tus números?"
                        totalExpenses > 0.0 ->
                            "Registraste gastos hoy. Pregúntame cómo optimizar tu margen y stock ✨"
                        else ->
                            "¿Listo para vender? Pregúntame sobre ventas, stock o finanzas ✨"
                    }
                    homeBinding.nexiHomeAvatar.setMood(
                        if (totalProfit > 0.0) com.gomezmart.app.util.NexiAvatarView.Mood.MONEY_HAPPY
                        else com.gomezmart.app.util.NexiAvatarView.Mood.IDLE
                    )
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
        _binding?.nexiHomeAvatar?.stopAnimationLoop()
        super.onDestroyView()
        _binding = null
    }
}
