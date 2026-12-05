package com.gomezmart.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.textfield.TextInputEditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.PopupMenu
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.adapter.FragmentStateAdapter
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.gomezmart.app.data.CartManager
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.databinding.ActivityBuyerHomeBinding
import com.gomezmart.app.fragment.BuyerAccountFragment
import com.gomezmart.app.fragment.BuyerChatsFragment
import com.gomezmart.app.fragment.BuyerMarketplaceFragment
import com.gomezmart.app.fragment.BuyerSettingsFragment
import com.gomezmart.app.util.FavoritesManager
import com.gomezmart.app.util.NexiGuestTourController
import com.gomezmart.app.util.SessionManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class BuyerHomeActivity : BaseActivity() {

    private lateinit var binding: ActivityBuyerHomeBinding
    private val registrations = mutableListOf<ListenerRegistration>()
    private var nexiGuestTourController: NexiGuestTourController? = null

    private val notificationPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        android.util.Log.d("BuyerHomeActivity", "Permiso POST_NOTIFICATIONS concedido: $isGranted")
    }

    private fun checkNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
            if (!com.gomezmart.app.util.NotificationHelper.hasNotificationPermission(this)) {
                notificationPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    override fun shouldShowNexiHotelCompanion(): Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBuyerHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)
        checkNotificationPermission()

        WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false

        applyWindowInsets(binding.mainContentRoot, applyTop = false, applyBottom = false)
        applyWindowInsets(binding.bottomNavInsetWrapper, applyTop = false, applyBottom = true, applyHorizontal = true)

        checkBusinessStatus()
        setupDrawer()
        setupViewPager()
        setupCustomBottomNav()
        startProfileListener()
        updatePublicIdentity()
        FavoritesManager.loadFromFirebase(this)

        startSyncService()
        listenForUnreadMessages()
        listenForNewIncomingMessages()
        listenForActiveOrders()

        nexiGuestTourController = NexiGuestTourController(
            activity = this,
            isGuestSession = { isGuestUser() },
            onNavigateToTab = { tabIndex, scrollToViewId, onReady ->
                navigateToTabForTour(tabIndex, scrollToViewId, onReady)
            },
            onSetInterfaceMenuPreview = { visible, onReady ->
                setInterfaceMenuPreviewForTour(visible, onReady)
            },
            onEnsureMarketplaceTab = {
                navigateToMarketplace()
            }
        )

        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (nexiGuestTourController?.handleBackPressed() == true) {
                    return
                }

                if (binding.drawerBuyerHome.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerBuyerHome.closeDrawer(GravityCompat.START)
                    return
                }

                if (intent.getIntExtra("TARGET_TAB", -1) != -1) {
                    finish()
                    return
                }

                if (binding.buyerViewPager.currentItem != 0) {
                    navigateToMarketplace()
                    return
                }

                // Mover al fondo en lugar de matar el proceso de la app
                moveTaskToBack(true)
            }
        })

        val targetTab = intent.getIntExtra("TARGET_TAB", -1)
        if (targetTab in 0..2) {
            binding.buyerViewPager.post {
                binding.buyerViewPager.setCurrentItem(targetTab, false)
                updateCustomNavUI(targetTab, animate = false)
            }
        }

        maybeTriggerGuestWelcomeTour(intent)
        handleCourtesyLaunchIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val targetTab = intent.getIntExtra("TARGET_TAB", -1)
        if (targetTab in 0..2) {
            binding.buyerViewPager.post {
                binding.buyerViewPager.setCurrentItem(targetTab, false)
                updateCustomNavUI(targetTab, animate = false)
            }
        }
        maybeTriggerGuestWelcomeTour(intent)
        handleCourtesyLaunchIntent(intent)
    }

    private fun handleCourtesyLaunchIntent(sourceIntent: Intent?) {
        if (isGuestUser()) return
        val forceOpen = sourceIntent?.getBooleanExtra("OPEN_COURTESY_CELEBRATION", false) == true
        if (forceOpen) {
            sourceIntent.removeExtra("OPEN_COURTESY_CELEBRATION")
        }
        binding.mainContentRoot.postDelayed({
            if (!isFinishing && !isDestroyed) {
                com.gomezmart.app.util.CourtesyExperienceManager.maybeShowPendingCelebration(
                    activity = this,
                    forceOpen = forceOpen
                )
            }
        }, 420L)
    }

    private fun maybeTriggerGuestWelcomeTour(sourceIntent: Intent?) {
        val fromIntent = sourceIntent?.getBooleanExtra(NexiGuestTourController.EXTRA_START_GUEST_TOUR, false) == true
        if (fromIntent) {
            sourceIntent.removeExtra(NexiGuestTourController.EXTRA_START_GUEST_TOUR)
        }
        val uid = if (isGuestUser()) null else FirebaseAuth.getInstance().currentUser?.uid
        nexiGuestTourController?.scheduleStartIfNeeded(
            fromIntent = fromIntent,
            uid = uid,
            delayMs = 560L
        )
    }

    private fun setupViewPager() {
        binding.buyerViewPager.adapter = object : FragmentStateAdapter(this) {
            override fun getItemCount(): Int = 3
            override fun createFragment(position: Int): Fragment {
                return when (position) {
                    0 -> BuyerMarketplaceFragment()
                    1 -> BuyerChatsFragment()
                    else -> BuyerAccountFragment()
                }
            }
        }
        binding.buyerViewPager.isUserInputEnabled = false // Desactivar deslizamiento táctil horizontal
        binding.buyerViewPager.offscreenPageLimit = 2 // Mantener fragmentos cargados para suavidad
        
        binding.buyerViewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                updateCustomNavUI(position)
                updateBottomNavOrdersBadge()
                if (position == 0) {
                    supportFragmentManager.fragments
                        .filterIsInstance<BuyerMarketplaceFragment>()
                        .firstOrNull()
                        ?.syncStatusBarAppearance()
                } else {
                    WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false
                }
            }
        })
    }

    private fun startSyncService() {
        try {
            SyncManager(this).scheduleOfflineSync()
        } catch (e: Exception) {
            Log.e("BuyerHomeActivity", "Error scheduling offline sync: ${e.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        if (appPrefs.getString("last_active_interface", null) != "MARKET" ||
            appPrefs.getBoolean("login_in_progress", false)
        ) {
            appPrefs.edit()
                .putString("last_active_interface", "MARKET")
                .putBoolean("login_in_progress", false)
                .commit()
        }
        checkBusinessStatus()
        if (!isGuestUser()) {
            binding.mainContentRoot.postDelayed({
                if (!isFinishing && !isDestroyed) {
                    com.gomezmart.app.util.CourtesyExperienceManager.maybeShowPendingCelebration(this)
                }
            }, 460L)
        }
    }

    private fun refreshIndicatorPosition() {
        updateCustomNavUI(currentNavIndex, animate = false)
    }

    private fun hasAnySystemInstalled(): Boolean {
        val manager = com.gomezmart.app.utils.DynamicModuleManager(this)
        return manager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.HOTEL) ||
               manager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.LOANS) ||
               manager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.PRODUCTS)
    }

    private fun checkBusinessStatus() {
        val hasInstalledSystem = hasAnySystemInstalled()
        showGestionButton(hasInstalledSystem)
    }

    private fun listenForUnreadMessages() {
        try {
            SyncManager(this).startRealtimeUnreadCountSync { count ->
                try {
                    if (count > 0) {
                        binding.tvUnreadBadgeChats.visibility = View.VISIBLE
                        binding.tvUnreadBadgeChats.text = if (count > 9) "9+" else count.toString()
                    } else {
                        binding.tvUnreadBadgeChats.visibility = View.GONE
                    }
                } catch (e: Exception) {}
            }?.let { registrations.add(it) }
        } catch (e: Exception) {
            Log.e("BuyerHomeActivity", "Error listenForUnreadMessages: ${e.message}")
        }
    }

    private var activeOrdersCount: Int = 0

    fun getActiveOrdersCount(): Int = activeOrdersCount

    private fun updateBottomNavOrdersBadge() {
        val isOnMarketplace = binding.buyerViewPager.currentItem == 0
        // Badge contextual único: en Mercado ya se muestra sobre el botón de menú hamburguesa,
        // por lo que en la barra inferior solo aparece cuando el usuario está en Mensajes o Cuenta.
        if (activeOrdersCount > 0 && !isOnMarketplace) {
            binding.tvActiveOrdersBadge.visibility = View.VISIBLE
            binding.tvActiveOrdersBadge.text = if (activeOrdersCount > 9) "9+" else activeOrdersCount.toString()
        } else {
            binding.tvActiveOrdersBadge.visibility = View.GONE
        }
    }

    private fun updateActiveOrdersBadges(count: Int) {
        activeOrdersCount = count

        // 1. Badge contextual en la pestaña inferior "Mercado" (solo visible fuera de Mercado)
        updateBottomNavOrdersBadge()

        // 2. Badge en el menú lateral "Mis pedidos / Delivery"
        updateDrawerOrdersBadge(count)

        // 3. Badge sobre el botón de menú hamburguesa en BuyerMarketplaceFragment
        supportFragmentManager.fragments.forEach { fragment ->
            if (fragment is BuyerMarketplaceFragment) {
                fragment.updateActiveOrdersBadge(count)
            }
        }
    }

    private fun updateDrawerOrdersBadge(count: Int) {
        try {
            val ordersItem = binding.navBuyerHome.menu.findItem(R.id.buyer_menu_orders)
            val actionView = ordersItem?.actionView
            val tvBadge = actionView?.findViewById<TextView>(R.id.tvDrawerOrdersBadge)
            if (tvBadge != null) {
                if (count > 0) {
                    tvBadge.visibility = View.VISIBLE
                    tvBadge.text = if (count > 9) "9+" else count.toString()
                } else {
                    tvBadge.visibility = View.GONE
                }
            }
        } catch (_: Exception) {}
    }

    private fun listenForActiveOrders() {
        try {
            SyncManager(this).startRealtimeBuyerActiveOrdersCountSync { count ->
                try {
                    runOnUiThread {
                        if (!isFinishing && !isDestroyed) {
                            updateActiveOrdersBadges(count)
                        }
                    }
                } catch (e: Exception) {}
            }?.let { registrations.add(it) }
        } catch (e: Exception) {
            Log.e("BuyerHomeActivity", "Error listenForActiveOrders: ${e.message}")
        }
    }

    private fun listenForNewIncomingMessages() {
        try {
            val msgRegs = SyncManager(this).startRealtimeMessagesSync()
            registrations.addAll(msgRegs)
        } catch (e: Exception) {
            Log.e("BuyerHomeActivity", "Error listenForNewIncomingMessages: ${e.message}")
        }
    }

    private fun startProfileListener() {
        if (isGuestUser()) return
        val user = FirebaseAuth.getInstance().currentUser ?: return
        val reg = FirebaseFirestore.getInstance().collection("users").document(user.uid).collection("profile").document("info")
            .addSnapshotListener { snapshot, _ ->
                if (snapshot != null && snapshot.exists()) {
                    val name = snapshot.getString("name") ?: snapshot.getString("user_full_name")
                    val photo = snapshot.getString("photoUrl") ?: snapshot.getString("user_photo_url")
                    val phone = snapshot.getString("phone") ?: snapshot.getString("user_phone")
                    val email = snapshot.getString("email") ?: snapshot.getString("user_email") ?: user.email
                    val dni = snapshot.getString("dni") ?: snapshot.getString("user_dni")
                    val address = snapshot.getString("address") ?: snapshot.getString("user_address")
                    
                    if (photo.isNullOrEmpty() && user.photoUrl != null) {
                        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            try {
                                com.gomezmart.app.util.UserProfileSyncHelper.updatePartialProfileSafely(
                                    db = FirebaseFirestore.getInstance(),
                                    uid = user.uid,
                                    photoUrl = user.photoUrl.toString(),
                                    deduplicate = true,
                                    awaitCompletion = false
                                )
                            } catch (_: Exception) {}
                        }
                    }

                    val edit = getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                    edit.putBoolean("is_guest", false)
                    if (!name.isNullOrEmpty()) edit.putString("user_full_name", name)
                    if (!photo.isNullOrEmpty()) edit.putString("user_photo_url", photo)
                    if (!phone.isNullOrEmpty()) edit.putString("user_phone", phone)
                    if (!email.isNullOrEmpty()) edit.putString("user_email", email)
                    if (!dni.isNullOrEmpty()) edit.putString("user_dni", dni)
                    if (!address.isNullOrEmpty()) edit.putString("user_address", address)
                    edit.apply()

                    runOnUiThread { setupDrawer() }
                }
            }
        registrations.add(reg)

        // Datos personales: viven en users/{uid}/private/contact (solo el dueño los lee).
        val contactReg = com.gomezmart.app.util.UserProfileSyncHelper
            .privateContactRef(FirebaseFirestore.getInstance(), user.uid)
            .addSnapshotListener { snapshot, _ ->
                val data = snapshot?.data ?: return@addSnapshotListener
                val sync = com.gomezmart.app.util.UserProfileSyncHelper
                val edit = getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                sync.contactValue(listOf("phone", "user_phone", "phoneE164"), data)?.let { edit.putString("user_phone", it) }
                sync.contactValue(listOf("email", "user_email"), data)?.let { edit.putString("user_email", it) }
                sync.contactValue(listOf("dni", "user_dni"), data)?.let { edit.putString("user_dni", it) }
                sync.contactValue(listOf("address", "user_address"), data)?.let { edit.putString("user_address", it) }
                edit.apply()
            }
        registrations.add(contactReg)
    }

    private fun updatePublicIdentity() {
        if (isGuestUser()) return
        val user = FirebaseAuth.getInstance().currentUser ?: return
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)

        val storedName = appPrefs.getString("user_full_name", null)?.takeIf { it.isNotBlank() } ?: user.displayName
        val realPhoto = appPrefs.getString("user_photo_url", null)?.takeIf { it.isNotBlank() } ?: user.photoUrl?.toString()
        val storedPhone = appPrefs.getString("user_phone", null)?.takeIf { it.isNotBlank() }

        lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            try {
                val firestore = FirebaseFirestore.getInstance()
                // Nunca sobrescribir businessTitle desde la pantalla de Mercado:
                // el rol canónico lo resuelve AccountRoleResolver a partir de los negocios reales en la nube.
                com.gomezmart.app.util.UserProfileSyncHelper.updatePartialProfileSafely(
                    db = firestore,
                    uid = user.uid,
                    fullName = storedName,
                    email = user.email,
                    phone = storedPhone,
                    photoUrl = realPhoto,
                    deduplicate = true,
                    awaitCompletion = false
                )
                com.gomezmart.app.util.AccountRoleResolver.recomputeFromCloudAndPersist(
                    context = this@BuyerHomeActivity,
                    db = firestore,
                    uid = user.uid,
                    userEmail = user.email
                )
            } catch (_: Exception) {}
        }
    }

    private fun showGestionButton(show: Boolean) {
        binding.btnNavSettings.visibility = View.GONE
        binding.btnNavGestion.isVisible = show
        val buttons = listOf(binding.btnNavHome, binding.btnNavChats, binding.btnNavAccount, binding.btnNavGestion)
        val vCount = buttons.count { it.isVisible }
        binding.layoutCustomNav.weightSum = vCount.toFloat()

        binding.layoutCustomNav.post {
            updateCustomNavUI(currentNavIndex, animate = false)
        }
    }

    private fun setupDrawer() {
        binding.navBuyerHome.menu.clear()
        binding.navBuyerHome.inflateMenu(R.menu.menu_buyer_drawer)
        binding.navBuyerHome.itemIconTintList = null
        binding.navBuyerHome.menu.findItem(R.id.buyer_menu_nexi_tour)?.isVisible = true
        updateDrawerOrdersBadge(activeOrdersCount)
        val user = FirebaseAuth.getInstance().currentUser
        if (binding.navBuyerHome.headerCount > 0) {
            val header = binding.navBuyerHome.getHeaderView(0)
            applyWindowInsets(header, applyTop = true, applyBottom = false) // Proteger cabecera lateral
            
            val tvName = header.findViewById<TextView>(R.id.tvBuyerDrawerName)
            val tvEmail = header.findViewById<TextView>(R.id.tvBuyerDrawerEmail)
            val tvBadge = header.findViewById<TextView>(R.id.tvBuyerRoleBadge)
            val ivLogo = header.findViewById<ImageView>(R.id.ivBuyerDrawerLogo)

            if (isGuestUser()) {
                tvName?.text = "Modo Invitado"
                tvEmail?.text = "Sin cuenta registrada"
                tvBadge?.text = "👀 INVITADO"
                ivLogo?.setImageResource(R.drawable.gomezmart_icon)
            } else if (user != null) {
                val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
                tvName?.text = prefs.getString("user_full_name", user.displayName ?: "Comprador")
                tvEmail?.text = prefs.getString("user_email", user.email ?: "")
                tvBadge?.text = "🛒 COMPRADOR"

                val photoUrl = prefs.getString("user_photo_url", null)?.takeIf { it.isNotBlank() } ?: user.photoUrl?.toString()
                if (!photoUrl.isNullOrEmpty() && ivLogo != null) {
                    Glide.with(this).load(photoUrl).circleCrop().into(ivLogo)
                }
            }
        }

        binding.navBuyerHome.setNavigationItemSelectedListener { item ->
            binding.drawerBuyerHome.closeDrawer(GravityCompat.START)
            when (item.itemId) {
                R.id.buyer_menu_bookings -> {
                    if (!requireLoginForGuest("ver tus reservas")) {
                        startActivity(Intent(this, BuyerBookingsActivity::class.java))
                    }
                }
                R.id.buyer_menu_orders -> {
                    if (!requireLoginForGuest("ver tus pedidos")) {
                        startActivity(Intent(this, BuyerOrdersActivity::class.java))
                    }
                }
                R.id.buyer_menu_cart -> {
                    if (!requireLoginForGuest("acceder a tu carrito")) {
                        startActivity(Intent(this, CartCheckoutActivity::class.java).apply {
                            putExtra("STORE_ID", CartManager.currentStoreId)
                            putExtra("STORE_NAME", CartManager.currentStoreName)
                            putExtra("STORE_LOGO", CartManager.currentStoreLogo)
                        })
                    }
                }
                R.id.buyer_menu_categories -> navigateToMarketplace()
                R.id.buyer_menu_nexi_tour -> {
                    navigateToMarketplace()
                    binding.mainContentRoot.postDelayed({
                        nexiGuestTourController?.start(force = true)
                    }, 240L)
                }
                R.id.buyer_menu_join_team -> {
                    if (!requireLoginForGuest("unirte a un equipo")) {
                        com.gomezmart.app.team.TeamJoinFlow.start(this) { openTeamChooser() }
                    }
                }
                R.id.buyer_menu_report_error -> showReportErrorDialog(this)
            }
            true
        }
    }

    // NOTA: El diálogo de reporte de errores vive ahora en BaseActivity
    // (showReportErrorDialog / sendReportViaEmail), de modo que TODA la app
    // puede abrirlo con una sola línea y no hay dos copias que mantener.
    // La implementación anterior específica del comprador se eliminó para evitar
    // que las dos versiones se desincronizasen.

    private var lastActiveNavIndex = 0
    private var currentNavIndex = 0

    private fun setupCustomBottomNav() {
        binding.btnNavSettings.visibility = View.GONE
        binding.btnNavHome.setOnClickListener { hideFloatingInterfaceMenu(); lastActiveNavIndex = 0; navigateToMarketplace() }
        binding.btnNavChats.setOnClickListener { 
            hideFloatingInterfaceMenu(); lastActiveNavIndex = 1; navigateToChats() 
        }
        binding.btnNavAccount.setOnClickListener { 
            hideFloatingInterfaceMenu(); lastActiveNavIndex = 2; navigateToAccount() 
        }
        binding.btnNavGestion.setOnClickListener { 
            showFloatingInterfaceMenu()
        }
        binding.layoutCustomNav.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if ((right - left) != (oldRight - oldLeft) && (right - left) > 0) {
                binding.navIndicatorCustom.post {
                    if (this::binding.isInitialized && !isDestroyed && !isFinishing) {
                        refreshIndicatorPosition()
                    }
                }
            }
        }
        binding.layoutCustomNav.post { updateCustomNavUI(0, animate = false) }
    }

    private fun openMarketBusiness() {
        if (requireLoginForGuest("publicar o administrar tu tienda en el Mercado en Línea")) return
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        val auth = FirebaseAuth.getInstance()

        startActivity(Intent(this, StoreProfileActivity::class.java).apply {
            putExtra("STORE_ID", auth.currentUser?.uid)
            putExtra("IS_OWNER", true)
            putExtra("FORCE_RUBRO", businessType)
            putExtra("STORE_NAME", prefs.getString("${businessType}_name", if (businessType == "LOANS") "" else "Mi Negocio"))
        })
    }

    private fun showFloatingInterfaceMenu() {
        if (binding.cardInterfaceMenuOverlay.visibility == View.VISIBLE) {
            hideFloatingInterfaceMenu()
            return
        }

        updateCustomNavUI(3, animate = false) // Fondo morado activo en "Gestión" (salto instantáneo)

        val optionsBinding = binding.includeInterfaceOptions
        optionsBinding.tvOption1Emoji.text = "🛒"
        optionsBinding.tvOption1Title.text = "Mercado en Línea"
        optionsBinding.tvOption1Subtitle.text = "Descubre y compra productos"

        val dynamicModuleManager = com.gomezmart.app.utils.DynamicModuleManager(this)
        val hasProductsInstalled = dynamicModuleManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.PRODUCTS)
        val hasLoansInstalled = dynamicModuleManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.LOANS)
        val hasHotelInstalled = dynamicModuleManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.HOTEL)

        val installedCount = listOf(hasProductsInstalled, hasLoansInstalled, hasHotelInstalled).count { it }

        val isGuest = isGuestUser()
        optionsBinding.cardOptionMarket.visibility = View.VISIBLE
        optionsBinding.cardOptionSwitchSystem.visibility = View.VISIBLE
        optionsBinding.cardOptionMyCollabs.visibility = View.GONE

        // Restablecer vista inicial
        optionsBinding.layoutInterfaceMainMenu.visibility = View.VISIBLE
        optionsBinding.layoutDownloadedSystemsView.visibility = View.GONE

        binding.viewInterfaceBackdrop.visibility = View.VISIBLE
        binding.cardInterfaceMenuOverlay.visibility = View.VISIBLE
        binding.viewInterfaceBackdrop.alpha = 0f
        binding.viewInterfaceBackdrop.visibility = View.VISIBLE
        binding.viewInterfaceBackdrop.animate().alpha(1f).setDuration(180).start()

        binding.cardInterfaceMenuOverlay.visibility = View.VISIBLE
        binding.cardInterfaceMenuOverlay.translationY = 50f
        binding.cardInterfaceMenuOverlay.alpha = 0f

        optionsBinding.cardOptionMarket.alpha = 1f
        optionsBinding.cardOptionMarket.translationY = 0f
        optionsBinding.cardOptionMarket.translationX = 0f
        optionsBinding.cardOptionSwitchSystem.alpha = 1f
        optionsBinding.cardOptionSwitchSystem.translationY = 0f
        optionsBinding.cardOptionSwitchSystem.translationX = 0f
        optionsBinding.layoutInterfaceMainMenu.alpha = 1f
        optionsBinding.layoutInterfaceMainMenu.translationX = 0f
        optionsBinding.layoutDownloadedSystemsView.alpha = 1f
        optionsBinding.layoutDownloadedSystemsView.translationX = 0f

        binding.cardInterfaceMenuOverlay.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(200)
            .setInterpolator(DecelerateInterpolator())
            .start()

        // Mercado resaltado
        val menuColorActive = ContextCompat.getColor(this, R.color.purple_600)
        val menuBgActive = ContextCompat.getColor(this, R.color.purple_50)
        val menuColorInactive = ContextCompat.getColor(this, R.color.purple_200)
        val menuBgInactive = ContextCompat.getColor(this, R.color.white)

        optionsBinding.cardOptionMarket.apply {
            strokeColor = menuColorActive
            setCardBackgroundColor(menuBgActive)
        }
        optionsBinding.cardOptionSwitchSystem.apply {
            strokeColor = menuColorInactive
            setCardBackgroundColor(menuBgInactive)
        }

        // Colocar la interfaz seleccionada (Mercado en Línea) primero en "Opciones de Interfaz"
        com.gomezmart.app.util.InterfaceMenuOrderHelper.reorderMainInterfaceCards(
            optionsBinding = optionsBinding,
            isBusinessActive = false
        )

        binding.viewInterfaceBackdrop.setOnClickListener {
            hideFloatingInterfaceMenu()
        }

        val dynamicManager = com.gomezmart.app.utils.DynamicModuleManager(this)

        // Comportamiento del botón de Mercado Online
        optionsBinding.cardOptionMarket.setOnClickListener {
            hideFloatingInterfaceMenu()
            navigateToMarketplace()
        }

        // 1. Al presionar "Gestión", mostrar únicamente los sistemas descargados dentro del mismo recuadro
        optionsBinding.cardOptionSwitchSystem.setOnClickListener {
            val hasProducts = dynamicManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.PRODUCTS)
            val hasLoans = dynamicManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.LOANS)
            val hasHotel = dynamicManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.HOTEL)

            optionsBinding.cardSystemProducts.visibility = if (hasProducts) View.VISIBLE else View.GONE
            optionsBinding.cardSystemLoans.visibility = if (hasLoans) View.VISIBLE else View.GONE
            optionsBinding.cardSystemHotel.visibility = if (hasHotel) View.VISIBLE else View.GONE

            // Colocar el último sistema seleccionado primero en "Sistemas Disponibles"
            com.gomezmart.app.util.InterfaceMenuOrderHelper.reorderAvailableSystemCards(
                context = this,
                optionsBinding = optionsBinding
            )

            val anyInstalled = hasProducts || hasLoans || hasHotel
            optionsBinding.tvNoInstalledSystems.visibility = if (anyInstalled) View.GONE else View.VISIBLE
            optionsBinding.tvDownloadedSystemsSubtitle.visibility = if (anyInstalled) View.VISIBLE else View.GONE
            optionsBinding.btnAddNewSystemFromInterface.visibility = if (hasProducts && hasLoans && hasHotel) View.GONE else View.VISIBLE

            val transition = android.transition.TransitionSet().apply {
                ordering = android.transition.TransitionSet.ORDERING_TOGETHER
                addTransition(android.transition.Fade().setDuration(160))
                addTransition(android.transition.ChangeBounds().setDuration(200))
            }
            android.transition.TransitionManager.beginDelayedTransition(
                binding.cardInterfaceMenuOverlay,
                transition
            )
            optionsBinding.layoutInterfaceMainMenu.visibility = View.GONE
            optionsBinding.layoutDownloadedSystemsView.visibility = View.VISIBLE
        }

        // Botón retroceder dentro del recuadro con animación
        optionsBinding.btnBackToInterfaceMenu.setOnClickListener {
            val transition = android.transition.TransitionSet().apply {
                ordering = android.transition.TransitionSet.ORDERING_TOGETHER
                addTransition(android.transition.Fade().setDuration(160))
                addTransition(android.transition.ChangeBounds().setDuration(200))
            }
            android.transition.TransitionManager.beginDelayedTransition(
                binding.cardInterfaceMenuOverlay,
                transition
            )
            optionsBinding.layoutDownloadedSystemsView.visibility = View.GONE
            optionsBinding.layoutInterfaceMainMenu.visibility = View.VISIBLE
        }

        // Selección de sistemas dentro del recuadro
        optionsBinding.cardSystemProducts.setOnClickListener {
            switchToBusinessSystem("PRODUCTS")
        }

        optionsBinding.cardSystemLoans.setOnClickListener {
            switchToBusinessSystem("LOANS")
        }

        optionsBinding.cardSystemHotel.setOnClickListener {
            switchToBusinessSystem("HOTEL")
        }

        optionsBinding.btnAddNewSystemFromInterface.setOnClickListener {
            hideFloatingInterfaceMenu()
            startActivity(Intent(this, DownloadedModulesActivity::class.java))
        }
    }

    private fun switchToBusinessSystem(type: String) {
        hideFloatingInterfaceMenu(immediate = true)
        ensureModuleInstalled(type) {
            com.gomezmart.app.util.SystemLoadingDialog.show(this, type) {
                getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).edit()
                    .putString("business_type", type)
                    .apply()
                com.gomezmart.app.util.InterfaceMenuOrderHelper.recordSystemSelected(this, type)
                val intent = Intent(this, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(intent)
                overridePendingTransition(R.anim.fade_in, R.anim.stay)
                finish()
            }
        }
    }

    private fun hideFloatingInterfaceMenu(immediate: Boolean = false) {
        if (!this::binding.isInitialized || binding.cardInterfaceMenuOverlay.visibility == View.GONE) return

        if (immediate) {
            binding.cardInterfaceMenuOverlay.visibility = View.GONE
            binding.cardInterfaceMenuOverlay.alpha = 1f
            binding.cardInterfaceMenuOverlay.translationY = 0f
            binding.viewInterfaceBackdrop.visibility = View.GONE
            binding.viewInterfaceBackdrop.alpha = 1f
            return
        }

        binding.cardInterfaceMenuOverlay.animate()
            .translationY(40f)
            .alpha(0f)
            .setDuration(160)
            .setInterpolator(AccelerateDecelerateInterpolator())
            .withEndAction {
                if (!this::binding.isInitialized || isDestroyed || isFinishing) return@withEndAction
                binding.cardInterfaceMenuOverlay.visibility = View.GONE
                binding.viewInterfaceBackdrop.visibility = View.GONE
                updateCustomNavUI(lastActiveNavIndex, animate = false) // Salta instantáneamente al último botón
            }
            .start()

        binding.viewInterfaceBackdrop.animate()
            .alpha(0f)
            .setDuration(160)
            .start()
    }

    private fun updateCustomNavUI(index: Int, animate: Boolean = true) {
        binding.btnNavSettings.visibility = View.GONE
        val activeColor = Color.WHITE
        val inactiveColor = Color.parseColor("#94A3B8")
        val buttons = listOf(binding.btnNavHome, binding.btnNavChats, binding.btnNavAccount, binding.btnNavGestion)
        val icons = listOf(binding.tvIconHome, binding.tvIconChats, binding.tvIconAccount, binding.tvIconGestion)
        val labels = listOf(binding.tvLabelHome, binding.tvLabelChats, binding.tvLabelAccount, binding.tvLabelGestion)

        val visibleButtons = buttons.filter { it.isVisible }
        if (visibleButtons.isEmpty()) return

        var targetIdx = index
        if (targetIdx !in buttons.indices || !buttons[targetIdx].isVisible) {
            targetIdx = buttons.indexOf(visibleButtons.firstOrNull() ?: buttons[0])
        }
        currentNavIndex = targetIdx

        labels.forEachIndexed { i, tv ->
            val color = if (i == targetIdx) activeColor else inactiveColor
            if (tv.currentTextColor != color) tv.setTextColor(color)
        }
        icons.forEachIndexed { i, iv ->
            val alpha = if (i == targetIdx) 1.0f else 0.6f
            if (iv.alpha != alpha) iv.alpha = alpha
        }

        val targetView = buttons[targetIdx]

        val applyIndicator = Runnable {
            if (!this::binding.isInitialized || isDestroyed || isFinishing) return@Runnable
            val w = targetView.width
            val x = targetView.x
            if (w <= 0) return@Runnable

            val params = binding.navIndicatorCustom.layoutParams
            if (params.width != w) {
                params.width = w
                binding.navIndicatorCustom.layoutParams = params
                binding.navIndicatorCustom.requestLayout()
            }
            if (binding.navIndicatorCustom.visibility != View.VISIBLE) {
                binding.navIndicatorCustom.visibility = View.VISIBLE
            }

            if (animate) {
                binding.navIndicatorCustom.animate()
                    .translationX(x)
                    .setDuration(120)
                    .setInterpolator(AccelerateDecelerateInterpolator())
                    .start()
            } else {
                binding.navIndicatorCustom.animate().cancel()
                binding.navIndicatorCustom.translationX = x
            }
        }

        val navParentInLayout = (binding.navIndicatorCustom.parent as? View)?.isInLayout == true
        if (targetView.isLaidOut && targetView.width > 0 && !targetView.isInLayout && !binding.navIndicatorCustom.isInLayout && !navParentInLayout) {
            applyIndicator.run()
        } else {
            binding.navIndicatorCustom.post(applyIndicator)
        }
    }

    private fun navigateToMarketplace() { binding.buyerViewPager.setCurrentItem(0, false); updateCustomNavUI(0) }
    private fun navigateToChats() {
        supportFragmentManager.fragments.filterIsInstance<BuyerMarketplaceFragment>().firstOrNull()?.ensureHeaderAlignedIfNearTop()
        binding.buyerViewPager.setCurrentItem(1, false); updateCustomNavUI(1)
    }
    private fun navigateToAccount() {
        supportFragmentManager.fragments.filterIsInstance<BuyerMarketplaceFragment>().firstOrNull()?.ensureHeaderAlignedIfNearTop()
        binding.buyerViewPager.setCurrentItem(2, false); updateCustomNavUI(2)
    }
    private fun navigateToSettings() { binding.buyerViewPager.setCurrentItem(3, false); updateCustomNavUI(3) }
    
    // Función para mostrar el menú de opciones (igual que en MainActivity)





    


    private fun navigateToTabForTour(tabIndex: Int, scrollToViewId: Int?, onReady: () -> Unit) {
        if (!this::binding.isInitialized || isFinishing || isDestroyed) {
            onReady()
            return
        }
        val clamped = tabIndex.coerceIn(0, 2)
        val changed = binding.buyerViewPager.currentItem != clamped
        when (clamped) {
            0 -> navigateToMarketplace()
            1 -> navigateToChats()
            2 -> navigateToAccount()
        }

        val afterTabSettled = Runnable {
            if (!this::binding.isInitialized || isFinishing || isDestroyed) {
                onReady()
            } else if (clamped == 2 && scrollToViewId != null) {
                val accountFragment = supportFragmentManager.fragments
                    .filterIsInstance<BuyerAccountFragment>()
                    .firstOrNull()
                if (accountFragment != null) {
                    accountFragment.scrollToCardForTour(scrollToViewId, onReady)
                } else {
                    binding.mainContentRoot.postDelayed(onReady, 120L)
                }
            } else {
                onReady()
            }
        }

        if (changed) {
            binding.buyerViewPager.postDelayed(afterTabSettled, 150L)
        } else {
            binding.buyerViewPager.post(afterTabSettled)
        }
    }

    private fun setInterfaceMenuPreviewForTour(visible: Boolean, onReady: () -> Unit) {
        if (!this::binding.isInitialized || isFinishing || isDestroyed) {
            onReady()
            return
        }
        if (visible) {
            if (binding.cardInterfaceMenuOverlay.visibility != View.VISIBLE) {
                showFloatingInterfaceMenu()
                binding.cardInterfaceMenuOverlay.postDelayed(onReady, 220L)
            } else {
                onReady()
            }
        } else {
            if (binding.cardInterfaceMenuOverlay.visibility == View.VISIBLE) {
                hideFloatingInterfaceMenu(immediate = true)
                updateCustomNavUI(binding.buyerViewPager.currentItem, animate = false)
            }
            onReady()
        }
    }

    override fun onDestroy() {
        nexiGuestTourController?.destroy()
        nexiGuestTourController = null
        super.onDestroy()
        registrations.forEach { it.remove() }
        registrations.clear()
    }

    fun openDrawer() = binding.drawerBuyerHome.openDrawer(GravityCompat.START)

    /** Tras unirse: la bienvenida lista "Equipos donde colaboras" para entrar. */
    private fun openTeamChooser() {
        startActivity(Intent(this, WelcomeRoleActivity::class.java))
    }

}
