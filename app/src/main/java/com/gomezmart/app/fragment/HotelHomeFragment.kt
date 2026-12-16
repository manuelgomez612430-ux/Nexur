package com.gomezmart.app.fragment

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentChange
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.gomezmart.app.*
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.HotelTool
import com.gomezmart.app.databinding.BottomSheetRoomSelectionBinding
import com.gomezmart.app.databinding.FragmentHotelHomeBinding
import com.gomezmart.app.databinding.ItemHotelToolCardBinding
import com.gomezmart.app.databinding.ItemSheetRoomChoiceBinding
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.NexiHotelBottomSheetDialog
import com.gomezmart.app.util.NotificationHelper
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import com.gomezmart.app.util.tr

private const val HOTEL_HOY_PREF = "home_hotel_hoy_hidden"

class HotelHomeFragment : Fragment() {

    private var _binding: FragmentHotelHomeBinding? = null
    private val binding get() = _binding!!
    private val database: AppDatabase?
        get() = context?.applicationContext?.let { AppDatabase.getDatabase(it) }
    private val hotelRegistrations = mutableListOf<ListenerRegistration>()
    
    private var hasNewBooking = false
    private var hasNewCollabRequest = false
    private var hotelHoyPendingRequests = 0
    private var hotelHoyCheckouts = 0

    private fun setupHotelHoy() {
        val b = _binding ?: return
        com.gomezmart.app.util.TodayPanel.setup(requireContext(), b.btnHideHotelHoy, b.tvShowHotelHoy, HOTEL_HOY_PREF) { renderHotelHoy() }
        b.rowHotelHoyReservas.setOnClickListener { b.cardToolBookings.performClick() }
        b.rowHotelHoySalidas.setOnClickListener { b.cardQuickSalida.performClick() }
    }

    private fun renderHotelHoy() {
        val b = _binding ?: return
        val ctx = context ?: return
        val requests = hotelHoyPendingRequests
        val checkouts = hotelHoyCheckouts
        b.rowHotelHoyReservas.visibility = if (requests > 0) View.VISIBLE else View.GONE
        b.tvHotelHoyReservas.text = if (requests == 1) tr(com.gomezmart.app.R.string.c_1_reserva_nueva_por_confirmar) else tr(com.gomezmart.app.R.string.c_reservas_nuevas_por_confirmar, requests)
        b.rowHotelHoySalidas.visibility = if (checkouts > 0) View.VISIBLE else View.GONE
        b.tvHotelHoySalidas.text = if (checkouts == 1) tr(com.gomezmart.app.R.string.c_1_salida_hoy) else tr(com.gomezmart.app.R.string.c_salidas_hoy, checkouts)
        com.gomezmart.app.util.TodayPanel.render(ctx, b.cardHotelHoy, b.tvShowHotelHoy, HOTEL_HOY_PREF, "Hoy", requests + checkouts)
    }
    private var billingManager: BillingManager? = null
    private var isStoreVerified = false

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentHotelHomeBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // El lector de DNI viene con el sistema hotelero: se descarga al usarlo, no al instalar la app.
        com.gomezmart.app.util.DniReaderModule.ensureDownloaded(requireContext())
        setupHeader()
        setupPlanProButton()
        com.gomezmart.app.dialog.AiCreditsStoreSheet.bindChip(this, binding.btnAiCreditsChip) { billingManager }
        setupBentoActions()
        setupHotelHoy()
        setupNexiCompanion()
        updateDashboard()
        updateWelcomeMessage()
    }

    fun refreshNexiVisibility() {
        if (_binding == null || !isAdded) return
        binding.nexiHotelCompanion.visibility = View.GONE
        (activity as? com.gomezmart.app.MainActivity)?.refreshGlobalNexiVisibility()
    }

    private fun setupNexiCompanion() {
        binding.nexiHotelCompanion.visibility = View.GONE
        checkProactiveAlerts()
    }

    private fun checkProactiveAlerts() {
        viewLifecycleOwner.lifecycleScope.launch {
            kotlinx.coroutines.delay(900)
            if (_binding != null && isAdded) {
                val ctx = context ?: return@launch
                val alerts = com.gomezmart.app.util.NexiAlertCenter.refreshAlerts(ctx)
                val companion = (activity as? com.gomezmart.app.MainActivity)?.getGlobalNexiCompanion()
                companion?.syncPersistentAlerts(alerts)
                if (alerts.none { it.severity == com.gomezmart.app.util.NexiAlertSeverity.EMERGENCY }) {
                    val legacyAlert = com.gomezmart.app.util.NexiHotelBrain.checkProactiveAlerts(ctx)
                    if (!legacyAlert.hasAlertBadge && legacyAlert.bubbleMessage != null) {
                        companion?.showBubbleMessage(legacyAlert.bubbleMessage, 4200L)
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (hotelRegistrations.isEmpty()) {
            checkBookingRequests()
            attachPlanProListener()
        }
    }

    private fun setupBentoActions() {
        val b = _binding ?: return

        // Contadores de Estado de Ocupación (tocar cualquier número muestra qué habitaciones corresponden)
        b.layoutStatOccupied.setOnClickListener { showRoomStatusOverviewSheet(RoomStatusCategory.OCCUPIED) }
        b.layoutStatFree.setOnClickListener { showRoomStatusOverviewSheet(RoomStatusCategory.FREE) }
        b.layoutStatReserved.setOnClickListener { showRoomStatusOverviewSheet(RoomStatusCategory.RESERVED) }
        b.layoutStatDirty.setOnClickListener { showRoomStatusOverviewSheet(RoomStatusCategory.DIRTY) }

        // Acciones Rápidas del Día
        b.cardQuickHospedar.setOnClickListener { handleQuickHospedar() }
        b.cardQuickSalida.setOnClickListener { handleQuickSalida() }
        b.cardQuickLimpieza.setOnClickListener { handleQuickLimpieza() }

        // Hero: Subir negocio al mercado / Mi página web
        b.cardMarketHero.setOnClickListener {
            if (!com.gomezmart.app.util.AppRemoteConfigGuard.isFeatureEnabled(requireContext(), "hotel_online_bookings", true)) {
                Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_las_reservas_online_del_mercado_estan), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            handleMarketClick()
        }

        // Operativa principal: Reservas, Tienda / Extras, Averías, Clientes
        b.cardToolBookings.setOnClickListener {
            startToolActivity(Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_hotel.HotelBookingsActivity"))
        }
        b.cardToolExtras.setOnClickListener {
            startToolActivity(Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_hotel.HotelExtraProductsActivity"))
        }
        b.btnQuickSellExtra.setOnClickListener {
            val safeCtx = context ?: return@setOnClickListener
            com.gomezmart.app.dialog.HotelExtraSaleSheet.startQuickScanAndSell(
                context = safeCtx,
                lifecycleScope = viewLifecycleOwner.lifecycleScope,
                onOpenCatalog = {
                    startToolActivity(Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelExtraProductsActivity"))
                },
                onOpenAddProductWithCode = { code ->
                    startToolActivity(
                        Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelExtraProductsActivity")
                            .putExtra("extra_prefill_barcode", code)
                    )
                }
            )
        }
        b.cardToolMaintenance.setOnClickListener {
            startToolActivity(Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_hotel.HotelMaintenanceActivity"))
        }
        b.cardToolGuests.setOnClickListener {
            startToolActivity(Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_hotel.HotelGuestHistoryActivity"))
        }

        // Acciones Adicionales: Cuentas, Herramientas, Colaboradores
        b.cardToolPayments.setOnClickListener {
            startToolActivity(Intent(requireContext(), BusinessDebtsActivity::class.java))
        }
        b.cardToolInventory.setOnClickListener {
            startToolActivity(Intent().setClassName(requireContext().packageName, "com.gomezmart.feature_hotel.HotelToolsActivity"))
        }
        b.cardToolExpenses.setOnClickListener {
            startToolActivity(
                com.gomezmart.app.GastosActivity.createIntent(
                    requireContext(),
                    com.gomezmart.app.expenses.ExpenseSystemContext.HOTEL
                )
            )
        }
        b.cardToolExpenses.setOnLongClickListener {
            com.gomezmart.app.expenses.QuickExpenseBottomSheet
                .newInstance(com.gomezmart.app.expenses.ExpenseSystemContext.HOTEL)
                .show(childFragmentManager, com.gomezmart.app.expenses.QuickExpenseBottomSheet.TAG)
            true
        }
        b.cardToolTeam.setOnClickListener {
            startToolActivity(com.gomezmart.app.team.TeamManageActivity.intent(requireContext(), "HOTEL"))
        }

        renderTools()
    }

    private fun handleMarketClick() {
        val baseActivity = activity as? BaseActivity
        if (baseActivity?.requireLoginForGuest(tr(com.gomezmart.app.R.string.c_publicar_o_editar_tu_negocio_en)) != true) {
            val uid = FirebaseAuth.getInstance().currentUser?.uid
            val openLivePage = {
                startToolActivity(Intent(requireContext(), StoreProfileActivity::class.java).apply {
                    putExtra("STORE_ID", uid)
                    putExtra("IS_OWNER", true)
                    putExtra("FORCE_RUBRO", "HOTEL")
                })
            }
            val ctx = context ?: return
            val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            val isHotelOnline = bizPrefs.getBoolean("HOTEL_is_online", bizPrefs.getBoolean("is_online_store", false))
            val savedHotelName = bizPrefs.getString("HOTEL_name", "") ?: ""
            val hasStartedWorkingOnPage = savedHotelName.isNotBlank() && !savedHotelName.equals("Mi Negocio", ignoreCase = true)
            val hideIntroDialog = bizPrefs.getBoolean("HOTEL_hide_create_page_intro", false) || hasStartedWorkingOnPage

            if (isHotelOnline || hideIntroDialog) {
                openLivePage()
            } else {
                val density = resources.displayMetrics.density
                val dialogContainer = android.widget.LinearLayout(requireContext()).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    val hPad = (24 * density).toInt()
                    val topPad = (12 * density).toInt()
                    setPadding(hPad, topPad, hPad, 0)
                }
                val cbDontShowAgain = android.widget.CheckBox(requireContext()).apply {
                    text = tr(com.gomezmart.app.R.string.c_no_volver_a_mostrar_otra_vez)
                    textSize = 13.5f
                }
                dialogContainer.addView(cbDontShowAgain)

                androidx.appcompat.app.AlertDialog.Builder(requireContext())
                    .setTitle(tr(com.gomezmart.app.R.string.c_crear_pagina_de_negocio))
                    .setMessage(tr(com.gomezmart.app.R.string.c_antes_de_subir_al_mercado_tu))
                    .setView(dialogContainer)
                    .setNegativeButton(tr(com.gomezmart.app.R.string.c_salir)) { _, _ ->
                        if (cbDontShowAgain.isChecked) {
                            bizPrefs.edit().putBoolean("HOTEL_hide_create_page_intro", true).apply()
                            renderTools()
                        }
                    }
                    .setPositiveButton(tr(com.gomezmart.app.R.string.c_crear_mi_pagina)) { _, _ ->
                        if (cbDontShowAgain.isChecked) {
                            bizPrefs.edit().putBoolean("HOTEL_hide_create_page_intro", true).apply()
                        }
                        openLivePage()
                    }
                    .show()
            }
        }
    }

    private fun renderTools() {
        val ctx = context ?: return
        val b = _binding ?: return
        if (!isAdded) return
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val collabPrefs = ctx.getSharedPreferences("CollabPermissions", Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)

        // Hero: Mi página / Subir al mercado
        if (isCollab) {
            b.cardMarketHero.visibility = View.GONE
        } else {
            b.cardMarketHero.visibility = View.VISIBLE
            val isHotelOnline = bizPrefs.getBoolean("HOTEL_is_online", bizPrefs.getBoolean("is_online_store", false))
            if (isHotelOnline) {
                b.tvMarketHeroTag.text = tr(com.gomezmart.app.R.string.c_pagina_publicada_rol_dueno)
                b.tvMarketHeroTitle.text = tr(com.gomezmart.app.R.string.c_mi_pagina_catalogo_online)
                b.tvMarketHeroSubtitle.text = tr(com.gomezmart.app.R.string.c_visible_en_el_mercado_gestiona_vitrina)
                b.tvMarketHeroAction.text = tr(com.gomezmart.app.R.string.c_ver_en_vivo)
            } else {
                b.tvMarketHeroTag.text = tr(com.gomezmart.app.R.string.c_modo_privado_sin_publicar)
                b.tvMarketHeroTitle.text = tr(com.gomezmart.app.R.string.c_prepara_y_publica_tu_hospedaje)
                b.tvMarketHeroSubtitle.text = tr(com.gomezmart.app.R.string.c_gestiona_en_privado_sin_prisa_al)
                b.tvMarketHeroAction.text = tr(com.gomezmart.app.R.string.c_preparar_pagina)
            }
        }

        // Permisos del Bento principal
        val canBookings = !isCollab || collabPrefs.getBoolean("can_manage_bookings", true)
        val canExtras = !isCollab || collabPrefs.getBoolean("can_manage_bookings", true) || collabPrefs.getBoolean("can_manage_tools", true)
        val canFailures = !isCollab || collabPrefs.getBoolean("can_manage_failures", true)
        val canHistory = !isCollab || collabPrefs.getBoolean("can_view_history", true)

        b.cardToolBookings.visibility = if (canBookings) View.VISIBLE else View.GONE
        b.cardToolExtras.visibility = if (canExtras) View.VISIBLE else View.GONE
        b.cardToolMaintenance.visibility = if (canFailures) View.VISIBLE else View.GONE
        b.cardToolGuests.visibility = if (canHistory) View.VISIBLE else View.GONE
        b.layoutBentoRightCol.visibility = if (canFailures || canHistory) View.VISIBLE else View.GONE
        b.layoutBentoMain.visibility = if (canBookings || canExtras) View.VISIBLE else View.GONE

        // Permisos de herramientas adicionales
        val canPayments = !isCollab || collabPrefs.getBoolean("can_manage_debts", false)
        val canInventory = !isCollab || collabPrefs.getBoolean("can_manage_tools", true)
        val canExpenses = !isCollab || collabPrefs.getBoolean("can_manage_debts", true)
        val canTeam = !isCollab || collabPrefs.getBoolean("can_manage_team", false)

        b.cardToolPayments.visibility = if (canPayments) View.VISIBLE else View.GONE
        b.cardToolInventory.visibility = if (canInventory) View.VISIBLE else View.GONE
        b.layoutRowTools1.visibility = if (canPayments || canInventory) View.VISIBLE else View.GONE

        b.cardToolExpenses.visibility = if (canExpenses) View.VISIBLE else View.GONE
        b.cardToolTeam.visibility = if (canTeam) View.VISIBLE else View.GONE
        b.layoutRowTools2.visibility = if (canExpenses || canTeam) View.VISIBLE else View.GONE

        val hasExtraTools = canPayments || canInventory || canExpenses || canTeam
        b.tvExtraToolsTitle.visibility = if (hasExtraTools) View.VISIBLE else View.GONE
        b.cardToolsDock.visibility = if (hasExtraTools) View.VISIBLE else View.GONE

        // Badges en vivo
        b.badgeBookings.visibility = if (hasNewBooking) View.VISIBLE else View.GONE
        b.badgeTeam.visibility = if (hasNewCollabRequest) View.VISIBLE else View.GONE
    }

    private fun checkBookingRequests() {
        val ctx = context ?: return
        if (com.gomezmart.app.SyncManager(ctx).isGuestUser()) return
        // Las solicitudes están en el hotel del dueño: el colaborador escucha las del dueño (si su rol lo permite).
        val userId = if (com.gomezmart.app.team.TeamAccess.isCollaboratorMode(ctx)) {
            if (!com.gomezmart.app.team.TeamAccess.canReadCollection(ctx, "booking_requests")) return
            com.gomezmart.app.team.TeamAccess.ownerUid(ctx) ?: return
        } else FirebaseAuth.getInstance().currentUser?.uid ?: return
        val reg = FirebaseFirestore.getInstance().collection("users").document(userId)
            .collection("booking_requests")
            .whereEqualTo("status", "PENDING")
            .addSnapshotListener { snapshot, e ->
                if (e != null || snapshot == null || !isAdded || _binding == null) return@addSnapshotListener

                hasNewBooking = !snapshot.isEmpty
                hotelHoyPendingRequests = snapshot.size()
                renderTools()
                renderHotelHoy()

                val safeCtx = context ?: return@addSnapshotListener
                if (hasNewBooking && !snapshot.metadata.hasPendingWrites()) {
                    for (change in snapshot.documentChanges) {
                        if (change.type == DocumentChange.Type.ADDED) {
                            val name = change.document.getString("guestName") ?: "Alguien"
                            NotificationHelper.showMessageNotification(safeCtx, tr(com.gomezmart.app.R.string.c_nueva_solicitud_de_reserva), tr(com.gomezmart.app.R.string.c_desea_reservar_una_habitacion, name))
                        }
                    }
                }
            }
        hotelRegistrations.add(reg)
    }

    private fun setupHeader() {
        val base = activity as? BaseActivity
        base?.applyWindowInsets(binding.layoutHotelHeader, applyTop = true, applyBottom = false)
        base?.applyWindowInsetsHeight(binding.hotelHeaderBackground, applyTop = true, applyBottom = false)

        // Velo morado del alto de la barra de estado: aparece al desplazar para que el contenido
        // no se vea por debajo de la hora y la batería.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.viewHotelStatusBarScrim) { v, insets ->
            val top = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
            if (v.layoutParams.height != top) v.layoutParams = v.layoutParams.apply { height = top }
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(binding.viewHotelStatusBarScrim)
        binding.scrollHotelContent.setOnScrollChangeListener { _: androidx.core.widget.NestedScrollView, _: Int, scrollY: Int, _: Int, _: Int ->
            val scrim = _binding?.viewHotelStatusBarScrim ?: return@setOnScrollChangeListener
            val range = (scrim.height.coerceAtLeast(1) * 2).toFloat()
            scrim.alpha = (scrollY / range).coerceIn(0f, 1f)
        }

        binding.btnMenuHotel.setOnClickListener { (activity as? MainActivity)?.openSideMenu() }
        binding.cardRoomsMap.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            startToolActivity(Intent().setClassName(ctx.packageName, "com.gomezmart.feature_hotel.HotelInteractiveMapActivity"))
        }
    }

    private fun setupPlanProButton() {
        val ctx = context ?: return
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)
        if (isCollab) {
            binding.btnHotelPlanPro.visibility = View.GONE
            return
        }

        binding.btnHotelPlanPro.visibility = View.VISIBLE
        binding.btnHotelPlanPro.setOnClickListener {
            val baseActivity = activity as? BaseActivity
            if (baseActivity?.requireLoginForGuest(tr(com.gomezmart.app.R.string.c_obtener_el_plan_profesional_y_la)) == true) return@setOnClickListener
            val hasCourtesy = BillingManager.hasActiveCourtesyPlan(ctx)
            val activeTier = BillingManager.getActiveTier(ctx)
            if (hasCourtesy) {
                com.gomezmart.app.util.CourtesyExperienceManager.showCourtesyExperienceDialog(
                    requireActivity(),
                    isFirstCelebration = false
                )
            } else if (isStoreVerified || activeTier != BillingManager.TIER_FREE) {
                showVerifiedStoreInfoDialog()
            } else {
                showSubscriptionBottomSheet()
            }
        }

        billingManager = BillingManager(ctx) { verified, _ ->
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
            val reg = FirebaseFirestore.getInstance().collection("users").document(uid)
                .collection("settings").document("HOTEL")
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
            hotelRegistrations.add(reg)
        }
    }

    fun refreshPlanStatus() {
        if (_binding != null && isAdded) updatePlanProButtonUI()
    }

    private fun updatePlanProButtonUI() {
        val ctx = context ?: return
        val hasCourtesy = BillingManager.hasActiveCourtesyPlan(ctx)
        val tier = BillingManager.getActiveTier(ctx)
        val hasActivePlan = hasCourtesy || tier != BillingManager.TIER_FREE
        if (hasActivePlan) {
            binding.btnHotelPlanPro.text = when {
                hasCourtesy -> com.gomezmart.app.util.CourtesyExperienceManager.formatCompactCountdownBadge(ctx)
                tier == BillingManager.TIER_VIP_30 -> "👑 Plan Empresarial Activo ✔"
                else -> "🛡️ Plan Profesional Activo ✔"
            }
            val textColorRes = if (hasCourtesy && tier == BillingManager.TIER_VIP_30) R.color.amber_700 else R.color.emerald_700
            val strokeColorRes = if (hasCourtesy && tier == BillingManager.TIER_VIP_30) R.color.orange_200 else R.color.emerald_200
            val bgColorRes = if (hasCourtesy && tier == BillingManager.TIER_VIP_30) R.color.amber_50 else R.color.emerald_50
            binding.btnHotelPlanPro.setTextColor(ContextCompat.getColor(ctx, textColorRes))
            binding.btnHotelPlanPro.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, strokeColorRes))
            binding.btnHotelPlanPro.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, bgColorRes))
        } else {
            binding.btnHotelPlanPro.text = tr(com.gomezmart.app.R.string.c_comprar_plan_profesional)
            binding.btnHotelPlanPro.setTextColor(ContextCompat.getColor(ctx, R.color.purple_700))
            binding.btnHotelPlanPro.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.purple_200))
            binding.btnHotelPlanPro.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.purple_50))
        }
    }

    private fun showSubscriptionBottomSheet() {
        val act = activity ?: return
        BillingManager.showSubscriptionBottomSheet(act, billingManager)
    }

    private fun showVerifiedStoreInfoDialog() {
        val act = activity ?: return
        com.gomezmart.app.util.CourtesyExperienceManager.showActivePlanDashboardSheet(
            activity = act,
            billingManager = billingManager,
            isFirstCelebration = false
        )
    }

    private fun startToolActivity(intent: Intent) {
        val base = activity as? BaseActivity
        if (base != null) {
            base.safeStartToolActivity(intent, "HOTEL")
        } else {
            try {
                startActivity(intent)
            } catch (e: Exception) {
                context?.let { Toast.makeText(it, tr(com.gomezmart.app.R.string.c_error_al_abrir_la_opcion, e.message), Toast.LENGTH_SHORT).show() }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        updatePlanProButtonUI()
        updateWelcomeMessage()
        renderTools()
    }

    private fun updateWelcomeMessage() {
        val ctx = context ?: return
        val b = _binding ?: return
        val appPrefs = ctx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val bizPrefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val collabPrefs = ctx.getSharedPreferences("CollabPermissions", Context.MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)
        val bType = bizPrefs.getString("business_type", "HOTEL") ?: "HOTEL"
        val bName = bizPrefs.getString("${bType}_name", "Mi Negocio") ?: "Mi Negocio"

        if (isCollab) {
            val collabName = collabPrefs.getString("collab_name", "Colaborador")
            val collabRole = collabPrefs.getString("collab_role", "EQUIPO")
            b.tvWelcome.text = tr(com.gomezmart.app.R.string.c_hola_2, collabName)
            b.tvHotelDate.text = tr(com.gomezmart.app.R.string.c_rol, collabRole)
        } else {
            val userFullName = appPrefs.getString("user_full_name", null)?.takeIf { it.isNotBlank() }
                ?: bizPrefs.getString("${bType}_owner_name", null)?.takeIf { it.isNotBlank() }
                ?: FirebaseAuth.getInstance().currentUser?.displayName?.takeIf { it.isNotBlank() }
                ?: bName
            b.tvWelcome.text = tr(com.gomezmart.app.R.string.c_hola_2, userFullName)
            val sdf = SimpleDateFormat("EEEE, d 'de' MMMM", Locale("es", "PE"))
            b.tvHotelDate.text = sdf.format(Date()).replaceFirstChar { it.uppercase() }
        }
    }

    fun updateDashboard() {
        val dbInstance = database ?: return
        val appCtx = context?.applicationContext ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            combine(dbInstance.hotelDao().getAllRooms(), dbInstance.hotelDao().getAllBookings()) { rooms, bookings -> Pair(rooms, bookings) }
                .collectLatest { (rooms, bookings) ->
                    val confirmedRoomIds = bookings.filter { it.status == "CONFIRMED" }.map { it.roomId }.toSet()
                    val roomsToHeal = rooms.mapNotNull { room ->
                        val normalized = com.gomezmart.app.util.HotelRoomMarketplaceReadiness.normalizeRoomStatus(room.status)
                        val fixedStatus = if (normalized == "RESERVED" && room.id !in confirmedRoomIds) "FREE" else normalized
                        if (fixedStatus != room.status) room.copy(status = fixedStatus, isSynced = false) else null
                    }
                    if (roomsToHeal.isNotEmpty()) {
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            dbInstance.hotelDao().updateRooms(roomsToHeal)
                            val sm = SyncManager(appCtx)
                            roomsToHeal.forEach { sm.syncHotelRoomToCloud(it) }
                        }
                        return@collectLatest
                    }

                    _binding?.let { b ->
                        val total = rooms.size
                        val occupied = rooms.count { it.status == "OCCUPIED" }
                        // Misma regla que Nexi, la página del negocio y el Mercado
                        val free = rooms.count { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
                        val reserved = bookings.count { it.status == "CONFIRMED" }

                        val startOfToday = Calendar.getInstance().apply {
                            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                        val dirtyCount = rooms.count { it.status == "DIRTY" || it.status == "MAINTENANCE" || it.lastCleaned < startOfToday }

                        b.tvStatOccupied.text = occupied.toString()
                        b.tvStatFree.text = free.toString()
                        b.tvStatReserved.text = reserved.toString()
                        b.tvStatDirty.text = dirtyCount.toString()

                        val occupancyPercent = if (total > 0) ((occupied.toDouble() / total) * 100).toInt() else 0
                        b.tvOccupancyBadge.text = tr(com.gomezmart.app.R.string.c_ocupado, occupancyPercent)
                        b.progressOccupancy.progress = occupancyPercent

                        b.tvQuickLimpiezaLabel.text = if (dirtyCount > 0) "Aseo ($dirtyCount)" else tr(com.gomezmart.app.R.string.c_aseo_al_dia)
                        b.tvRoomsSummary.text = tr(com.gomezmart.app.R.string.c_de_habitaciones_disponibles, free, total)

                        // Salidas de hoy (incluye las vencidas): huéspedes alojados con salida hasta el fin del día.
                        val endOfToday = startOfToday + 24L * 60 * 60 * 1000
                        hotelHoyCheckouts = bookings.count {
                            it.status == "CHECKED_IN" && it.checkOutDate in 1 until endOfToday
                        }
                        renderHotelHoy()
                    }
                }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            dbInstance.hotelDao().getAllExtraProducts().collectLatest { extras ->
                _binding?.tvExtrasBadge?.text = when {
                    extras.isEmpty() -> "TIENDA"
                    extras.size == 1 -> "1 prod."
                    else -> "${extras.size} prod."
                }
            }
        }
    }

    private fun handleQuickHospedar() {
        val safeCtx = context ?: return
        val dbInstance = database ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val rooms = dbInstance.hotelDao().getAllRooms().first()
            val freeRooms = rooms.filter { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
            if (freeRooms.isEmpty()) {
                Toast.makeText(safeCtx, tr(com.gomezmart.app.R.string.c_no_hay_habitaciones_libres_en_este), Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (freeRooms.size == 1) {
                val selected = freeRooms[0]
                val i = Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelCheckInActivity")
                i.putExtra("ROOM_ID", selected.id)
                i.putExtra("ROOM_NUMBER", selected.number)
                i.putExtra("BASE_RATE", selected.baseRate)
                startToolActivity(i)
            } else {
                showRoomSelectionBottomSheet(
                    title = tr(com.gomezmart.app.R.string.c_hospedar_en_habitacion),
                    subtitle = tr(com.gomezmart.app.R.string.c_elige_una_habitacion_para_registrar_al),
                    countText = "${freeRooms.size} Libres",
                    rooms = freeRooms,
                    badgeFormatter = { com.gomezmart.app.util.CurrencyManager.format(it.baseRate, safeCtx) },
                    badgeColorRes = R.color.emerald_700
                ) { selected, dialog ->
                    dialog.dismiss()
                    val i = Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelCheckInActivity")
                    i.putExtra("ROOM_ID", selected.id)
                    i.putExtra("ROOM_NUMBER", selected.number)
                    i.putExtra("BASE_RATE", selected.baseRate)
                    startToolActivity(i)
                }
            }
        }
    }

    private fun handleQuickSalida() {
        val safeCtx = context ?: return
        val dbInstance = database ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val rooms = dbInstance.hotelDao().getAllRooms().first()
            val occupiedRooms = rooms.filter { it.status == "OCCUPIED" }
            if (occupiedRooms.isEmpty()) {
                Toast.makeText(safeCtx, tr(com.gomezmart.app.R.string.c_no_hay_habitaciones_ocupadas_en_este), Toast.LENGTH_SHORT).show()
                return@launch
            }
            showRoomSelectionBottomSheet(
                title = "Dar Salida / Cobro",
                subtitle = tr(com.gomezmart.app.R.string.c_selecciona_la_habitacion_ocupada_para_ge),
                countText = "${occupiedRooms.size} Ocupadas",
                rooms = occupiedRooms,
                badgeFormatter = { "Gestionar ➔" },
                badgeColorRes = R.color.red_700
            ) { selected, dialog ->
                dialog.dismiss()
                val intent = Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelManageRoomActivity")
                intent.putExtra("ROOM_ID", selected.id)
                intent.putExtra("ROOM_NUMBER", selected.number)
                startToolActivity(intent)
            }
        }
    }

    private fun handleQuickLimpieza() {
        val safeCtx = context ?: return
        val dbInstance = database ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val rooms = dbInstance.hotelDao().getAllRooms().first()
            val startOfToday = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val dirtyRooms = rooms.filter { it.status == "DIRTY" || it.status == "MAINTENANCE" || it.lastCleaned < startOfToday }
            if (dirtyRooms.isEmpty()) {
                Toast.makeText(safeCtx, tr(com.gomezmart.app.R.string.c_todas_las_habitaciones_estan_aseadas), Toast.LENGTH_SHORT).show()
                return@launch
            }
            showRoomSelectionBottomSheet(
                title = tr(com.gomezmart.app.R.string.c_habitaciones_por_asear),
                subtitle = tr(com.gomezmart.app.R.string.c_toca_para_marcar_como_limpia_y),
                countText = "${dirtyRooms.size} Por Asear",
                rooms = dirtyRooms,
                badgeFormatter = { "Marcar limpia ✨" },
                badgeColorRes = R.color.orange_700
            ) { selected, dialog ->
                dialog.dismiss()
                viewLifecycleOwner.lifecycleScope.launch {
                    val newStatus = if (selected.status == "OCCUPIED") "OCCUPIED" else "FREE"
                    val updated = selected.copy(status = newStatus, lastCleaned = System.currentTimeMillis())
                    dbInstance.hotelDao().updateRoom(updated)
                    SyncManager(safeCtx.applicationContext).syncHotelRoomToCloud(updated)
                }
            }
        }
    }

    private fun makeRoundedPill(
        ctx: Context,
        fillColorRes: Int,
        strokeColorRes: Int? = null,
        radiusDp: Float = 12f,
        strokeWidthDp: Float = 1f
    ): android.graphics.drawable.GradientDrawable {
        val density = ctx.resources.displayMetrics.density
        return android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = radiusDp * density
            setColor(ContextCompat.getColor(ctx, fillColorRes))
            if (strokeColorRes != null) {
                setStroke((strokeWidthDp * density).toInt().coerceAtLeast(1), ContextCompat.getColor(ctx, strokeColorRes))
            }
        }
    }

    private data class SheetTheme(
        val accentBarRes: Int,
        val softBgRes: Int,
        val strokeRes: Int,
        val textRes: Int,
        val headerIcon: String
    )

    private fun themeForColor(badgeColorRes: Int): SheetTheme = when (badgeColorRes) {
        R.color.red_700, R.color.red_600 -> SheetTheme(
            accentBarRes = R.color.red_500,
            softBgRes = R.color.red_50,
            strokeRes = R.color.red_200,
            textRes = R.color.red_700,
            headerIcon = "🔑"
        )
        R.color.sky_700, R.color.sky_600 -> SheetTheme(
            accentBarRes = R.color.sky_600,
            softBgRes = R.color.sky_50,
            strokeRes = R.color.sky_200,
            textRes = R.color.sky_700,
            headerIcon = "📅"
        )
        R.color.orange_700, R.color.orange_600 -> SheetTheme(
            accentBarRes = R.color.orange_500,
            softBgRes = R.color.orange_50,
            strokeRes = R.color.orange_200,
            textRes = R.color.orange_700,
            headerIcon = "🧹"
        )
        else -> SheetTheme(
            accentBarRes = R.color.emerald_500,
            softBgRes = R.color.emerald_50,
            strokeRes = R.color.emerald_200,
            textRes = R.color.emerald_700,
            headerIcon = "✓"
        )
    }

    private fun showRoomSelectionBottomSheet(
        title: String,
        subtitle: String,
        countText: String,
        rooms: List<HotelRoomEntity>,
        badgeFormatter: (HotelRoomEntity) -> String,
        badgeColorRes: Int,
        onRoomSelected: (HotelRoomEntity, BottomSheetDialog) -> Unit
    ) {
        val safeCtx = context ?: return
        val dialog = BottomSheetDialog(safeCtx)
        val sheetBinding = BottomSheetRoomSelectionBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)
        dialog.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)

        val theme = themeForColor(badgeColorRes)
        sheetBinding.tvSheetHeaderIcon.text = theme.headerIcon
        sheetBinding.tvSheetHeaderIcon.setTextColor(ContextCompat.getColor(safeCtx, theme.textRes))
        sheetBinding.tvSheetHeaderIcon.background = makeRoundedPill(safeCtx, theme.softBgRes, theme.strokeRes, 14f)
        sheetBinding.tvSheetTitle.text = title
        sheetBinding.tvSheetSubtitle.text = subtitle
        sheetBinding.tvSheetCountBadge.text = countText
        sheetBinding.tvSheetCountBadge.setTextColor(ContextCompat.getColor(safeCtx, theme.textRes))
        sheetBinding.tvSheetCountBadge.background = makeRoundedPill(safeCtx, theme.softBgRes, theme.strokeRes, 20f)

        val sortedRooms = rooms.sortedWith(
            compareBy<HotelRoomEntity>({ it.floor }, { it.number.toIntOrNull() ?: Int.MAX_VALUE }, { it.number })
        )

        if (sortedRooms.isEmpty()) {
            sheetBinding.rvSheetRooms.visibility = View.GONE
            sheetBinding.layoutSheetEmpty.visibility = View.VISIBLE
            sheetBinding.tvSheetEmptyIcon.text = theme.headerIcon
            sheetBinding.tvSheetEmptyIcon.background = makeRoundedPill(safeCtx, theme.softBgRes, theme.strokeRes, 28f)
            sheetBinding.tvSheetEmptySub.visibility = View.GONE
        } else {
            sheetBinding.rvSheetRooms.visibility = View.VISIBLE
            sheetBinding.layoutSheetEmpty.visibility = View.GONE
            sheetBinding.rvSheetRooms.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(safeCtx)
            sheetBinding.rvSheetRooms.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    val itemBinding = ItemSheetRoomChoiceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                    return object : RecyclerView.ViewHolder(itemBinding.root) {}
                }

                override fun getItemCount() = sortedRooms.size

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    val room = sortedRooms[position]
                    val itemBinding = ItemSheetRoomChoiceBinding.bind(holder.itemView)

                    itemBinding.viewSheetRoomAccent.setBackgroundColor(ContextCompat.getColor(safeCtx, theme.accentBarRes))
                    itemBinding.tvSheetRoomEmoji.text = room.number.ifBlank { "?" }
                    itemBinding.tvSheetRoomEmoji.setTextColor(ContextCompat.getColor(safeCtx, theme.textRes))
                    itemBinding.tvSheetRoomEmoji.background = makeRoundedPill(safeCtx, theme.softBgRes, theme.strokeRes, 13f)

                    itemBinding.tvSheetRoomName.text = tr(com.gomezmart.app.R.string.c_habitacion, room.number)
                    val floorText = if (room.floor > 0) " · Piso ${room.floor}" else ""
                    itemBinding.tvSheetRoomDetail.text = "${room.type}$floorText"

                    itemBinding.tvSheetRoomBadge.text = badgeFormatter(room)
                    itemBinding.tvSheetRoomBadge.setTextColor(ContextCompat.getColor(safeCtx, theme.textRes))
                    itemBinding.tvSheetRoomBadge.background = makeRoundedPill(safeCtx, theme.softBgRes, theme.strokeRes, 10f)

                    itemBinding.root.setOnClickListener {
                        onRoomSelected(room, dialog)
                    }
                }
            }
        }
        dialog.show()
    }

    private enum class RoomStatusCategory {
        OCCUPIED, FREE, RESERVED, DIRTY
    }

    private sealed class StatusSheetEntry {
        data class FloorHeader(val label: String) : StatusSheetEntry()
        data class RoomRow(
            val numberBadge: String,
            val title: String,
            val detail: String,
            val badgeText: String,
            val theme: SheetTheme,
            val onClick: () -> Unit
        ) : StatusSheetEntry()
    }

    private data class StatusSheetSpec(
        val title: String,
        val subtitle: String,
        val countText: String,
        val theme: SheetTheme,
        val emptyText: String,
        val emptySub: String,
        val entries: List<StatusSheetEntry>
    )

    private fun showRoomStatusOverviewSheet(initialCategory: RoomStatusCategory) {
        val safeCtx = context ?: return
        val dbInstance = database ?: return

        val dialog = BottomSheetDialog(safeCtx)
        val sheetBinding = BottomSheetRoomSelectionBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)
        dialog.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(android.graphics.Color.TRANSPARENT)

        sheetBinding.layoutSheetStatusTabs.visibility = View.VISIBLE
        sheetBinding.layoutSheetStatusTabs.background = makeRoundedPill(safeCtx, R.color.slate_100, R.color.slate_200, 16f)
        sheetBinding.rvSheetRooms.layoutManager = androidx.recyclerview.widget.LinearLayoutManager(safeCtx)

        val dateFmt = SimpleDateFormat("dd/MM", Locale.getDefault())
        var currentCategory = initialCategory

        fun sortRooms(list: List<HotelRoomEntity>): List<HotelRoomEntity> =
            list.sortedWith(
                compareBy<HotelRoomEntity>({ it.floor }, { it.number.toIntOrNull() ?: Int.MAX_VALUE }, { it.number })
            )

        fun buildEntriesWithFloors(
            rooms: List<HotelRoomEntity>,
            toRow: (HotelRoomEntity) -> StatusSheetEntry.RoomRow
        ): List<StatusSheetEntry> {
            val distinctFloors = rooms.map { it.floor }.distinct()
            if (distinctFloors.size <= 1) return rooms.map(toRow)
            val result = mutableListOf<StatusSheetEntry>()
            rooms.groupBy { it.floor }.toSortedMap().forEach { (floor, floorRooms) ->
                val label = if (floor > 0) "PISO $floor" else "OTRAS HABITACIONES"
                result.add(StatusSheetEntry.FloorHeader("$label  ·  ${floorRooms.size}"))
                floorRooms.forEach { result.add(toRow(it)) }
            }
            return result
        }

        fun styleSegmentTab(
            tabView: View,
            labelView: TextView,
            selected: Boolean,
            accentStrokeRes: Int
        ) {
            if (selected) {
                tabView.background = makeRoundedPill(safeCtx, R.color.white, accentStrokeRes, 12f, 1.2f)
                tabView.elevation = 2f * safeCtx.resources.displayMetrics.density
                labelView.setTextColor(ContextCompat.getColor(safeCtx, R.color.slate_900))
                labelView.setTypeface(null, android.graphics.Typeface.BOLD)
            } else {
                tabView.background = null
                tabView.elevation = 0f
                labelView.setTextColor(ContextCompat.getColor(safeCtx, R.color.slate_500))
                labelView.setTypeface(null, android.graphics.Typeface.NORMAL)
            }
        }

        fun renderCategory(category: RoomStatusCategory) {
            currentCategory = category
            viewLifecycleOwner.lifecycleScope.launch {
                val rooms = sortRooms(dbInstance.hotelDao().getAllRooms().first())
                val bookings = dbInstance.hotelDao().getAllBookings().first()
                if (!dialog.isShowing || !isAdded) return@launch

                val roomsById = rooms.associateBy { it.id }
                val activeCheckInsByRoom = bookings
                    .filter { it.status == "CHECKED_IN" }
                    .associateBy { it.roomId }

                val startOfToday = Calendar.getInstance().apply {
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                }.timeInMillis

                val occupiedRooms = rooms.filter { it.status == "OCCUPIED" }
                val freeRooms = rooms.filter { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
                val confirmedBookings = bookings
                    .filter { it.status == "CONFIRMED" }
                    .sortedBy { it.checkInDate }
                val dirtyRooms = rooms.filter {
                    it.status == "DIRTY" || it.status == "MAINTENANCE" || it.lastCleaned < startOfToday
                }

                // Actualizar los 4 segmentos superiores
                sheetBinding.tvTabOccupiedCount.text = occupiedRooms.size.toString()
                sheetBinding.tvTabFreeCount.text = freeRooms.size.toString()
                sheetBinding.tvTabReservedCount.text = confirmedBookings.size.toString()
                sheetBinding.tvTabDirtyCount.text = dirtyRooms.size.toString()

                styleSegmentTab(sheetBinding.tabSheetOccupied, sheetBinding.tvTabOccupiedLabel, category == RoomStatusCategory.OCCUPIED, R.color.red_200)
                styleSegmentTab(sheetBinding.tabSheetFree, sheetBinding.tvTabFreeLabel, category == RoomStatusCategory.FREE, R.color.emerald_200)
                styleSegmentTab(sheetBinding.tabSheetReserved, sheetBinding.tvTabReservedLabel, category == RoomStatusCategory.RESERVED, R.color.sky_200)
                styleSegmentTab(sheetBinding.tabSheetDirty, sheetBinding.tvTabDirtyLabel, category == RoomStatusCategory.DIRTY, R.color.orange_200)

                val spec = when (category) {
                    RoomStatusCategory.OCCUPIED -> {
                        val theme = themeForColor(R.color.red_700)
                        val entries = buildEntriesWithFloors(occupiedRooms) { room ->
                            val activeBooking = activeCheckInsByRoom[room.id]
                            val guestLine = if (activeBooking != null) {
                                val outStr = if (activeBooking.checkOutDate > 0L) " · Salida ${dateFmt.format(Date(activeBooking.checkOutDate))}" else ""
                                "${activeBooking.guestName}$outStr"
                            } else {
                                "${room.type} · Ocupada"
                            }
                            StatusSheetEntry.RoomRow(
                                numberBadge = room.number.ifBlank { "?" },
                                title = tr(com.gomezmart.app.R.string.c_habitacion, room.number),
                                detail = guestLine,
                                badgeText = "Gestionar",
                                theme = theme
                            ) {
                                dialog.dismiss()
                                val intent = Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelManageRoomActivity")
                                intent.putExtra("ROOM_ID", room.id)
                                intent.putExtra("ROOM_NUMBER", room.number)
                                startToolActivity(intent)
                            }
                        }
                        StatusSheetSpec(
                            title = "Habitaciones Ocupadas",
                            subtitle = tr(com.gomezmart.app.R.string.c_toca_una_habitacion_para_ver_cuenta),
                            countText = "${occupiedRooms.size} ${if (occupiedRooms.size == 1) "Ocupada" else "Ocupadas"}",
                            theme = theme,
                            emptyText = tr(com.gomezmart.app.R.string.c_no_hay_habitaciones_ocupadas),
                            emptySub = "Todas las habitaciones están desocupadas en este momento.",
                            entries = entries
                        )
                    }
                    RoomStatusCategory.FREE -> {
                        val theme = themeForColor(R.color.emerald_700)
                        val entries = buildEntriesWithFloors(freeRooms) { room ->
                            val floorText = if (room.floor > 0) " · Piso ${room.floor}" else ""
                            val rateText = com.gomezmart.app.util.CurrencyManager.format(room.baseRate, safeCtx)
                            StatusSheetEntry.RoomRow(
                                numberBadge = room.number.ifBlank { "?" },
                                title = tr(com.gomezmart.app.R.string.c_habitacion, room.number),
                                detail = "${room.type}$floorText",
                                badgeText = rateText,
                                theme = theme
                            ) {
                                dialog.dismiss()
                                val i = Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelCheckInActivity")
                                i.putExtra("ROOM_ID", room.id)
                                i.putExtra("ROOM_NUMBER", room.number)
                                i.putExtra("BASE_RATE", room.baseRate)
                                startToolActivity(i)
                            }
                        }
                        StatusSheetSpec(
                            title = "Habitaciones Libres",
                            subtitle = tr(com.gomezmart.app.R.string.c_toca_una_habitacion_disponible_para_hosp),
                            countText = "${freeRooms.size} ${if (freeRooms.size == 1) "Libre" else "Libres"}",
                            theme = theme,
                            emptyText = tr(com.gomezmart.app.R.string.c_no_hay_habitaciones_libres),
                            emptySub = "Cuando liberes una habitación aparecerá aquí de inmediato.",
                            entries = entries
                        )
                    }
                    RoomStatusCategory.RESERVED -> {
                        val theme = themeForColor(R.color.sky_700)
                        val entries = confirmedBookings.map { booking ->
                            val room = roomsById[booking.roomId]
                            val roomNum = room?.number?.ifBlank { "?" } ?: "📅"
                            val roomTitle = room?.let { "Habitación ${it.number}" } ?: tr(com.gomezmart.app.R.string.c_habitacion_por_asignar)
                            val dateStr = if (booking.checkInDate > 0L) dateFmt.format(Date(booking.checkInDate)) else "Sin fecha"
                            StatusSheetEntry.RoomRow(
                                numberBadge = roomNum,
                                title = roomTitle,
                                detail = "${booking.guestName} · Llegada $dateStr",
                                badgeText = "Ver reserva",
                                theme = theme
                            ) {
                                dialog.dismiss()
                                startToolActivity(
                                    Intent().setClassName(safeCtx.packageName, "com.gomezmart.feature_hotel.HotelBookingsActivity")
                                )
                            }
                        }
                        StatusSheetSpec(
                            title = tr(com.gomezmart.app.R.string.c_habitaciones_en_reserva),
                            subtitle = tr(com.gomezmart.app.R.string.c_toca_una_reserva_para_hacer_check),
                            countText = "${confirmedBookings.size} ${if (confirmedBookings.size == 1) "Reserva" else "Reservas"}",
                            theme = theme,
                            emptyText = tr(com.gomezmart.app.R.string.c_no_hay_reservas_activas),
                            emptySub = "Las reservas confirmadas aparecerán listadas en esta vista.",
                            entries = entries
                        )
                    }
                    RoomStatusCategory.DIRTY -> {
                        val theme = themeForColor(R.color.orange_700)
                        val entries = buildEntriesWithFloors(dirtyRooms) { room ->
                            val reason = when {
                                room.status == "MAINTENANCE" -> "En mantenimiento"
                                room.status == "DIRTY" -> "Sucia · requiere limpieza"
                                room.status == "OCCUPIED" -> "Ocupada · aseo pendiente hoy"
                                else -> tr(com.gomezmart.app.R.string.c_pendiente_de_aseo_hoy)
                            }
                            StatusSheetEntry.RoomRow(
                                numberBadge = room.number.ifBlank { "?" },
                                title = tr(com.gomezmart.app.R.string.c_habitacion, room.number),
                                detail = "${room.type} · $reason",
                                badgeText = "Limpiar ✨",
                                theme = theme
                            ) {
                                viewLifecycleOwner.lifecycleScope.launch {
                                    val newStatus = when (room.status) {
                                        "OCCUPIED" -> "OCCUPIED"
                                        "RESERVED" -> "RESERVED"
                                        else -> "FREE"
                                    }
                                    val updated = room.copy(status = newStatus, lastCleaned = System.currentTimeMillis())
                                    dbInstance.hotelDao().updateRoom(updated)
                                    SyncManager(safeCtx.applicationContext).syncHotelRoomToCloud(updated)
                                    renderCategory(currentCategory)
                                }
                            }
                        }
                        StatusSheetSpec(
                            title = tr(com.gomezmart.app.R.string.c_habitaciones_por_limpiar),
                            subtitle = tr(com.gomezmart.app.R.string.c_toca_una_habitacion_para_marcarla_como),
                            countText = "${dirtyRooms.size} Por limpiar",
                            theme = theme,
                            emptyText = tr(com.gomezmart.app.R.string.c_todo_limpio_y_al_dia),
                            emptySub = "No quedan habitaciones pendientes de aseo hoy.",
                            entries = entries
                        )
                    }
                }

                // Aplicar identidad de color al encabezado
                sheetBinding.tvSheetHeaderIcon.text = spec.theme.headerIcon
                sheetBinding.tvSheetHeaderIcon.setTextColor(ContextCompat.getColor(safeCtx, spec.theme.textRes))
                sheetBinding.tvSheetHeaderIcon.background = makeRoundedPill(safeCtx, spec.theme.softBgRes, spec.theme.strokeRes, 14f)
                sheetBinding.tvSheetTitle.text = spec.title
                sheetBinding.tvSheetSubtitle.text = spec.subtitle
                sheetBinding.tvSheetCountBadge.text = spec.countText
                sheetBinding.tvSheetCountBadge.setTextColor(ContextCompat.getColor(safeCtx, spec.theme.textRes))
                sheetBinding.tvSheetCountBadge.background = makeRoundedPill(safeCtx, spec.theme.softBgRes, spec.theme.strokeRes, 20f)

                if (spec.entries.isEmpty()) {
                    sheetBinding.rvSheetRooms.visibility = View.GONE
                    sheetBinding.layoutSheetEmpty.visibility = View.VISIBLE
                    sheetBinding.tvSheetEmptyIcon.text = spec.theme.headerIcon
                    sheetBinding.tvSheetEmptyIcon.setTextColor(ContextCompat.getColor(safeCtx, spec.theme.textRes))
                    sheetBinding.tvSheetEmptyIcon.background = makeRoundedPill(safeCtx, spec.theme.softBgRes, spec.theme.strokeRes, 28f)
                    sheetBinding.tvSheetEmpty.text = spec.emptyText
                    sheetBinding.tvSheetEmptySub.text = spec.emptySub
                    sheetBinding.tvSheetEmptySub.visibility = View.VISIBLE
                } else {
                    sheetBinding.rvSheetRooms.visibility = View.VISIBLE
                    sheetBinding.layoutSheetEmpty.visibility = View.GONE
                    sheetBinding.rvSheetRooms.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                        private val TYPE_HEADER = 0
                        private val TYPE_ROW = 1

                        override fun getItemViewType(position: Int): Int =
                            if (spec.entries[position] is StatusSheetEntry.FloorHeader) TYPE_HEADER else TYPE_ROW

                        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                            return if (viewType == TYPE_HEADER) {
                                val density = parent.context.resources.displayMetrics.density
                                val tv = TextView(parent.context).apply {
                                    layoutParams = ViewGroup.MarginLayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.WRAP_CONTENT
                                    ).apply {
                                        topMargin = (10 * density).toInt()
                                        bottomMargin = (4 * density).toInt()
                                        marginStart = (22 * density).toInt()
                                        marginEnd = (22 * density).toInt()
                                    }
                                    textSize = 11f
                                    letterSpacing = 0.08f
                                    setTypeface(null, android.graphics.Typeface.BOLD)
                                    setTextColor(ContextCompat.getColor(parent.context, R.color.slate_400))
                                }
                                object : RecyclerView.ViewHolder(tv) {}
                            } else {
                                val itemBinding = ItemSheetRoomChoiceBinding.inflate(LayoutInflater.from(parent.context), parent, false)
                                object : RecyclerView.ViewHolder(itemBinding.root) {}
                            }
                        }

                        override fun getItemCount() = spec.entries.size

                        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                            when (val entry = spec.entries[position]) {
                                is StatusSheetEntry.FloorHeader -> {
                                    (holder.itemView as TextView).text = entry.label
                                }
                                is StatusSheetEntry.RoomRow -> {
                                    val itemBinding = ItemSheetRoomChoiceBinding.bind(holder.itemView)
                                    itemBinding.viewSheetRoomAccent.setBackgroundColor(ContextCompat.getColor(safeCtx, entry.theme.accentBarRes))
                                    itemBinding.tvSheetRoomEmoji.text = entry.numberBadge
                                    itemBinding.tvSheetRoomEmoji.setTextColor(ContextCompat.getColor(safeCtx, entry.theme.textRes))
                                    itemBinding.tvSheetRoomEmoji.background = makeRoundedPill(safeCtx, entry.theme.softBgRes, entry.theme.strokeRes, 13f)

                                    itemBinding.tvSheetRoomName.text = entry.title
                                    itemBinding.tvSheetRoomDetail.text = entry.detail
                                    itemBinding.tvSheetRoomBadge.text = entry.badgeText
                                    itemBinding.tvSheetRoomBadge.setTextColor(ContextCompat.getColor(safeCtx, entry.theme.textRes))
                                    itemBinding.tvSheetRoomBadge.background = makeRoundedPill(safeCtx, entry.theme.softBgRes, entry.theme.strokeRes, 10f)
                                    itemBinding.root.setOnClickListener { entry.onClick() }
                                }
                            }
                        }
                    }
                }
            }
        }

        sheetBinding.tabSheetOccupied.setOnClickListener { if (currentCategory != RoomStatusCategory.OCCUPIED) renderCategory(RoomStatusCategory.OCCUPIED) }
        sheetBinding.tabSheetFree.setOnClickListener { if (currentCategory != RoomStatusCategory.FREE) renderCategory(RoomStatusCategory.FREE) }
        sheetBinding.tabSheetReserved.setOnClickListener { if (currentCategory != RoomStatusCategory.RESERVED) renderCategory(RoomStatusCategory.RESERVED) }
        sheetBinding.tabSheetDirty.setOnClickListener { if (currentCategory != RoomStatusCategory.DIRTY) renderCategory(RoomStatusCategory.DIRTY) }

        dialog.show()
        renderCategory(initialCategory)
    }

    fun refreshQuickActions() { renderTools() }

    override fun onStop() {
        super.onStop()
        hotelRegistrations.forEach { it.remove() }
        hotelRegistrations.clear()
    }

    override fun onDestroyView() {
        super.onDestroyView()
        billingManager?.destroy()
        billingManager = null
        _binding = null
    }
}
