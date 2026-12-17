package com.gomezmart.app

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.view.ContextThemeWrapper
import androidx.appcompat.widget.PopupMenu
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.view.doOnLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.work.*
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.gomezmart.app.data.CollaboratorEntity
import com.gomezmart.app.data.AppDatabase
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.gomezmart.app.databinding.ActivityMainBinding
import com.gomezmart.app.fragment.*
import com.gomezmart.app.util.SessionManager
import com.gomezmart.app.util.FavoritesManager
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import java.io.File
import java.text.SimpleDateFormat
import java.util.*
import java.util.concurrent.TimeUnit
import com.gomezmart.app.util.tr

class MainActivity : BaseActivity() {

    private lateinit var binding: ActivityMainBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    
    private var currentTutorialStep = 0
    private val tutorialSteps = listOf(
        tr(R.string.c_bienvenido_a_gomezmart) to "Hemos actualizado tu sistema para que sea más potente y profesional. Sigue esta guía rápida para conocer las novedades.",
        tr(R.string.c_nuevo_panel_de_control) to "Ahora tienes acceso directo a tus productos, métricas y configuración desde la barra inferior.",
        "Sistema Inteligente" to "El menú lateral se adapta automáticamente a tu tipo de negocio (Tienda, Hotel o Préstamos).",
        "Entorno Colaborativo" to "Invita a tu equipo y asigna permisos específicos para que te ayuden a gestionar tu negocio.",
        "Mercado GoMezMart" to "Tu negocio ahora puede estar online. Actívalo en Ajustes para que aparezca en nuestra red global.",
        tr(R.string.c_buzon_de_mensajes) to "Recibe avisos importantes y mensajes directos en tu nuevo centro de notificaciones.",
        tr(R.string.c_exito_en_tus_cobros) to "Ya puedes empezar. Recuerda que puedes ver esta guía de nuevo en Ajustes."
    )

    private var loadJob: Job? = null
    private val registrations = mutableListOf<ListenerRegistration>()

    private val notificationPermissionLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        Log.d("MainActivity", "Permiso POST_NOTIFICATIONS concedido: $isGranted")
    }

    private fun checkNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!com.gomezmart.app.util.NotificationHelper.hasNotificationPermission(this)) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Nunca abrir un sistema que no está instalado en este teléfono (ver ActiveSystemPolicy)
        if (!checkCurrentModuleInstalled()) return
        androidx.core.view.WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        checkNotificationPermission()

        // Manejar Insets para evitar que la interfaz sea obstruida por botones del sistema, notificaciones o recortes (notch)
        // Quitamos applyTop = true porque los fragmentos manejarán su propia cabecera (Edge-to-Edge)
        applyWindowInsets(binding.mainContentRoot, applyTop = false, applyBottom = false)
        applyWindowInsets(binding.bottomNavInsetWrapper, applyTop = false, applyBottom = true, applyHorizontal = true)
        hideBottomNavWhileKeyboardOpen()
        applyWindowInsetsMargins(binding.cardInterfaceMenuOverlay, applyTop = false, applyBottom = true, applyHorizontal = true)

        setupCompactDrawer()
        setupCustomBottomNav()
        setupGlobalNexiCompanion()

        binding.btnDismissExplorationBanner.setOnClickListener {
            explorationBannerDismissedForType = com.gomezmart.app.util.AccountRoleResolver.normalizeBusinessType(getEffectiveBusinessType())
            binding.layoutExplorationBanner.visibility = View.GONE
        }
        // El botón flotante de Nexi se puede arrastrar: el aviso de exploración le deja espacio donde esté
        binding.root.viewTreeObserver.addOnGlobalLayoutListener { keepExplorationBannerClearOfNexi() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (binding.drawerLayoutMain.isDrawerOpen(GravityCompat.START)) {
                    binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
                    return
                }

                if (lastActiveNavIndex != 0) {
                    navigateToInicio()
                    return
                }

                // Mover al fondo en lugar de matar la app
                moveTaskToBack(true)
            }
        })
        
        if (savedInstanceState != null) {
            lastActiveNavIndex = savedInstanceState.getInt("saved_nav_index", 0)
            binding.layoutCustomNav.post { refreshIndicatorPosition() }
        } else if (checkCurrentModuleInstalled()) {
            navigateToInicio()
        }
        
        // ASEGURAR IDENTIDAD: Registrarse en el buscador global al iniciar
        updatePublicIdentity()
        FavoritesManager.loadFromFirebase(this)

        lifecycleScope.launch {
            try {
                delay(2500)
                subscribeToSalesTopic()
                schedulePeriodicSync()
            } catch (e: Exception) {}
        }
        handleCourtesyLaunchIntent(intent)
        handleNexiQueryIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleCourtesyLaunchIntent(intent)
        handleNexiQueryIntent(intent)
    }


    /** Abre a Nexi con una pregunta ya escrita (avisos de la mañana, cierre de caja). */
    private fun handleNexiQueryIntent(sourceIntent: Intent?) {
        val query = sourceIntent?.getStringExtra(com.gomezmart.app.util.NexiNotifier.EXTRA_NEXI_QUERY)?.takeIf { it.isNotBlank() } ?: return
        sourceIntent.removeExtra(com.gomezmart.app.util.NexiNotifier.EXTRA_NEXI_QUERY)
        if (isGuestUser()) return
        binding.mainContentRoot.postDelayed({
            if (isFinishing || isDestroyed) return@postDelayed
            (supportFragmentManager.findFragmentByTag("NexiHotelBottomSheet") as? androidx.fragment.app.DialogFragment)?.dismissAllowingStateLoss()
            val dialog = com.gomezmart.app.util.NexiHotelBottomSheetDialog().apply {
                initialQuery = query
                onHideCompanionRequested = { refreshGlobalNexiVisibility() }
                onActionCompleted = {
                    binding.nexiHotelCompanionGlobal.playCelebrationAnimation()
                    when (val current = supportFragmentManager.findFragmentById(R.id.mainFragmentContainer)) {
                        is com.gomezmart.app.fragment.HotelHomeFragment -> current.updateDashboard()
                        is com.gomezmart.app.fragment.HomeFragment -> current.refreshFromCopilot()
                        is com.gomezmart.app.fragment.LoansHomeFragment -> current.refreshFromCopilot()
                    }
                }
            }
            dialog.show(supportFragmentManager, "NexiHotelBottomSheet")
        }, 900L)
    }
    private fun handleCourtesyLaunchIntent(sourceIntent: Intent?) {
        if (isGuestUser()) return
        val forceOpen = sourceIntent?.getBooleanExtra("OPEN_COURTESY_CELEBRATION", false) == true
        if (forceOpen) {
            sourceIntent.removeExtra("OPEN_COURTESY_CELEBRATION")
        }
        binding.mainContentRoot.postDelayed({
            if (!isFinishing && !isDestroyed && !isWelcomeDialogShowing) {
                com.gomezmart.app.util.CourtesyExperienceManager.maybeShowPendingCelebration(
                    activity = this,
                    forceOpen = forceOpen
                )
            }
        }, 480L)
    }

    private fun updatePublicIdentity() {
        if (isGuestUser()) return
        val user = auth.currentUser ?: return
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)

        val storedName = appPrefs.getString("user_full_name", null)?.takeIf { it.isNotBlank() } ?: user.displayName
        val realPhoto = appPrefs.getString("user_photo_url", null)?.takeIf { it.isNotBlank() } ?: user.photoUrl?.toString()
        val storedPhone = appPrefs.getString("user_phone", null)?.takeIf { it.isNotBlank() }

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                // El rol canónico jamás se sobrescribe por abrir una interfaz;
                // AccountRoleResolver lo deriva únicamente desde los negocios reales en Firestore.
                com.gomezmart.app.util.UserProfileSyncHelper.updatePartialProfileSafely(
                    db = db,
                    uid = user.uid,
                    fullName = storedName,
                    email = user.email,
                    phone = storedPhone,
                    photoUrl = realPhoto,
                    deduplicate = true,
                    awaitCompletion = false
                )
                com.gomezmart.app.util.AccountRoleResolver.recomputeFromCloudAndPersist(
                    context = this@MainActivity,
                    db = db,
                    uid = user.uid,
                    userEmail = user.email
                )
            } catch (_: Exception) {}
        }
    }

    private fun startCloudSyncListeners() {
        if (isGuestUser()) return
        val user = auth.currentUser ?: return
        
        // 1. Escuchar info del Perfil (Nombre completo desde la cuenta)
        val regProfile = db.collection("users").document(user.uid).collection("profile").document("info")
            .addSnapshotListener { snapshot, _ ->
                if (snapshot != null && snapshot.exists()) {
                    val name = snapshot.getString("name")
                    val photo = snapshot.getString("photoUrl")
                    
                    // Asegurar que Firestore tenga la foto de Google si está vacía
                    if (photo.isNullOrEmpty() && user.photoUrl != null) {
                        lifecycleScope.launch(Dispatchers.IO) {
                            try {
                                com.gomezmart.app.util.UserProfileSyncHelper.updatePartialProfileSafely(
                                    db = db,
                                    uid = user.uid,
                                    photoUrl = user.photoUrl.toString(),
                                    deduplicate = true,
                                    awaitCompletion = false
                                )
                            } catch (_: Exception) {}
                        }
                    }

                    val edit = getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                    if (!name.isNullOrEmpty()) edit.putString("user_full_name", name)
                    if (!photo.isNullOrEmpty()) edit.putString("user_photo_url", photo)
                    edit.apply()
                    
                    // [CORRECCIÓN] Eliminamos updatePublicIdentity() de aquí para evitar bucles infinitos
                    runOnUiThread { updateMenuForBusinessType() }
                }
            }
        registrations.add(regProfile)

        // 2. Escuchar info del Negocio actual (Nombre, Logo y Nombre del Dueño)
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        
        val syncBusinessInfo = { docId: String ->
            val regBiz = db.collection("users").document(user.uid).collection("settings").document(docId)
                .addSnapshotListener { snapshot, _ ->
                    if (snapshot != null && snapshot.exists()) {
                        // Cada sistema (PRODUCTS / HOTEL / LOANS) tiene su propia página: solo se copian los datos
                        // del documento del sistema activo. El documento heredado "business" no se mezcla con
                        // otro sistema (antes ponía el nombre de la financiera en la página del hotel).
                        val isLegacyProductsDoc = docId == "business" && businessType == "PRODUCTS"
                        if (docId != businessType && !isLegacyProductsDoc) return@addSnapshotListener
                        val bizName = snapshot.getString("business_name") ?: snapshot.getString("${docId}_name")
                        val logoUrl = snapshot.getString("business_logo_url")
                        val ownerName = snapshot.getString("business_owner_name")
                        
                        val editor = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                        if (!bizName.isNullOrEmpty()) editor.putString("${businessType}_name", bizName)
                        if (!logoUrl.isNullOrEmpty()) editor.putString("${businessType}_logo_url", logoUrl)
                        
                        // Sincronizar el nombre del dueño con el perfil si este está vacío
                        if (!ownerName.isNullOrEmpty()) {
                            val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
                            if (appPrefs.getString("user_full_name", null).isNullOrEmpty()) {
                                appPrefs.edit().putString("user_full_name", ownerName).apply()
                            }
                        }
                        
                        editor.apply()
                        runOnUiThread { updateMenuForBusinessType() }
                    }
                }
            registrations.add(regBiz)
        }

        syncBusinessInfo(businessType)
        if (businessType != "business") syncBusinessInfo("business") // Fallback

        // 3. Escuchar mensajes nuevos en tiempo real para disparar notificaciones locales
        val msgRegs = SyncManager(this).startRealtimeMessagesSync()
        registrations.addAll(msgRegs)

        // 4. Escuchar contador de mensajes no leídos para la pestaña "Mensajes"
        try {
            val regUnread = SyncManager(this).startRealtimeUnreadCountSync { count ->
                try {
                    if (this::binding.isInitialized && !isDestroyed && !isFinishing) {
                        runOnUiThread {
                            if (count > 0) {
                                binding.tvUnreadBadgeMensajes.visibility = View.VISIBLE
                                binding.tvUnreadBadgeMensajes.text = if (count > 9) "9+" else count.toString()
                            } else {
                                binding.tvUnreadBadgeMensajes.visibility = View.GONE
                            }
                        }
                    }
                } catch (_: Exception) {}
            }
            if (regUnread != null) registrations.add(regUnread)
        } catch (_: Exception) {}
    }

    private fun refreshIndicatorPosition() {
        updateCustomNavUI(lastActiveNavIndex, animate = false)
    }

    private fun checkCollaboratorAccess() {
        if (isGuestUser()) return
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val isCollab = prefs.getBoolean("is_collaborator_mode", false)
        val ownerId = prefs.getString("collaborator_owner_id", null)
        val myUid = auth.currentUser?.uid ?: return

        if (isCollab && ownerId != null) {
            // Lo escribe solo el servidor: si el dueño me quita o me suspende, se refleja aquí.
            val regCollab = db.collection("users").document(myUid)
                .collection("memberships").document(ownerId)
                .addSnapshotListener { snapshot, e ->
                    if (e != null || snapshot == null) return@addSnapshotListener
                    // Sin conexión y sin copia local no se sabe nada: no se expulsa por eso.
                    if (!snapshot.exists() && snapshot.metadata.isFromCache) return@addSnapshotListener
                    val active = com.gomezmart.app.team.TeamAccess.applyMembership(this, snapshot)
                    val currentType = prefs.getString("business_type", null).orEmpty()
                    @Suppress("UNCHECKED_CAST")
                    val types = (snapshot.get("businessTypes") as? List<*>).orEmpty().map { it.toString() }
                    if (!active || (currentType.isNotBlank() && currentType !in types)) {
                        handleCollaboratorLockout(ownerId, suspended = snapshot.getString("status") == "SUSPENDED")
                        return@addSnapshotListener
                    }
                    runOnUiThread { updateMenuForBusinessType() }
                }
            registrations.add(regCollab)
        }
    }

    private fun handleCollaboratorLockout(ownerId: String, suspended: Boolean = false) {
        lifecycleScope.launch(Dispatchers.Main) {
            var ownerName = "el administrador"
            try {
                val ownerDoc = db.collection("users").document(ownerId).get().await()
                ownerName = ownerDoc.getString("business_owner_name") ?: ownerDoc.getString("business_name") ?: ownerName
            } catch (e: Exception) {}

            val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
            prefs.edit().apply { 
                putBoolean("is_collaborator_mode", false)
                remove("collaborator_owner_id")
                apply() 
            }
            com.gomezmart.app.team.TeamAccess.clear(this@MainActivity)
            getSharedPreferences("CollabPermissions", MODE_PRIVATE).edit().clear().apply()
            prefs.edit().remove("local_data_owner_uid").apply()
            
            withContext(Dispatchers.IO) {
                AppDatabase.getDatabase(this@MainActivity).systemMaintenanceDao().clearBusinessDataOnly()
            }
            
            // Cerrar escuchadores activos antes de reiniciar
            registrations.forEach { it.remove() }
            registrations.clear()
            
            startSyncService()

            AlertDialog.Builder(this@MainActivity)
                .setTitle(tr(R.string.c_acceso_revocado))
                .setMessage(if (suspended) tr(R.string.c_pauso_tu_acceso_a_su_negocio, ownerName) else tr(R.string.c_has_sido_retirado_del_sistema_por, ownerName))
                .setCancelable(false)
                .setPositiveButton(tr(R.string.c_entendido)) { _, _ ->
                    val intent = Intent(this@MainActivity, WelcomeRoleActivity::class.java)
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    startActivity(intent)
                    finish()
                }.show()
        }
    }

    fun updateMenuForBusinessType() {
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val businessType = getEffectiveBusinessType()
        val isCollabMode = prefs.getBoolean("is_collaborator_mode", false)
        val collabPrefs = getSharedPreferences("CollabPermissions", MODE_PRIVATE)

        refreshCompactDrawerHeader(businessType, isCollabMode)
        populateCompactDrawerQuickTools(businessType)
        refreshDrawerTeamRows(businessType)

        // --- Navegación Inferior Dinámica (PESO EXACTO: 5 BOTONES) ---
        binding.btnNavInicio.isVisible = true
        binding.btnNavMensajes.isVisible = true
        binding.btnNavConfig.isVisible = false

        if (isCollabMode) {
            binding.btnNavMetricas.isVisible = collabPrefs.getBoolean("can_view_metrics", false)
            binding.btnNavStock.isVisible = collabPrefs.getBoolean("can_manage_rooms", true) || collabPrefs.getBoolean("can_manage_inventory", false)
        } else {
            binding.btnNavMetricas.isVisible = true
            binding.btnNavStock.isVisible = true
        }

        val hasHotel = !prefs.getString("HOTEL_name", "").isNullOrEmpty()
        val hasProducts = !prefs.getString("PRODUCTS_name", "").isNullOrEmpty()
        val hasLoans = !prefs.getString("LOANS_name", "").isNullOrEmpty()
        val hasBiz = hasHotel || hasProducts || hasLoans || !prefs.getString("business_type", "").isNullOrEmpty()
        
        binding.btnNavMarket.isVisible = isCollabMode || hasBiz || isGuestUser()
        
        // CORRECCIÓN: Labels e íconos universales 3D dinámicos para el menú inferior
        binding.tvLabelStock.text = when(businessType) { 
            "HOTEL" -> "Hotel"
            "LOANS" -> "Clientes"
            else -> "Productos" 
        }
        binding.tvIconStock.setImageResource(when(businessType) { 
            "HOTEL" -> R.drawable.ic_gm3d_hotel_map
            "LOANS" -> R.drawable.ic_gm3d_team
            else -> R.drawable.ic_gm3d_delivery
        })

        // Sincronización del indicador
        refreshIndicatorPosition()
    }

    private var lastActiveNavIndex = 0
    private var pendingIndicatorRunnable: Runnable? = null

    /**
     * Con el teclado abierto (buscador de Inventario, etc.) la barra inferior no debe subir encima del
     * teclado tapando la lista: se ocultan sus elementos y el contenedor solo reserva el alto del teclado,
     * así el contenido de la pantalla queda justo por encima de él. Al cerrar el teclado vuelve la barra.
     * Reemplaza el listener de applyWindowInsets para este contenedor (mismo cálculo de relleno).
     */
    private fun hideBottomNavWhileKeyboardOpen() {
        val wrapper = binding.bottomNavInsetWrapper
        val initialLeft = wrapper.paddingLeft
        val initialRight = wrapper.paddingRight
        val initialBottom = wrapper.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(wrapper) { v, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val keyboardOpen = insets.isVisible(WindowInsetsCompat.Type.ime()) && ime.bottom > bars.bottom
            val childVisibility = if (keyboardOpen) View.GONE else View.VISIBLE
            val group = v as android.view.ViewGroup
            for (i in 0 until group.childCount) {
                val child = group.getChildAt(i)
                if (child.visibility != childVisibility) child.visibility = childVisibility
            }
            val left = initialLeft + bars.left
            val right = initialRight + bars.right
            val bottom = initialBottom + kotlin.math.max(bars.bottom, ime.bottom)
            if (v.paddingLeft != left || v.paddingRight != right || v.paddingBottom != bottom) {
                v.setPadding(left, v.paddingTop, right, bottom)
            }
            insets
        }
        ViewCompat.requestApplyInsets(wrapper)
    }

    private fun setupCustomBottomNav() {
        binding.btnNavInicio.setOnClickListener { hideFloatingInterfaceMenu(immediate = true); lastActiveNavIndex = 0; navigateToInicio() }
        binding.btnNavMensajes.setOnClickListener { hideFloatingInterfaceMenu(immediate = true); lastActiveNavIndex = 1; navigateToMensajes() }
        binding.btnNavStock.setOnClickListener { hideFloatingInterfaceMenu(immediate = true); lastActiveNavIndex = 2; navigateToStock() }
        binding.btnNavMetricas.setOnClickListener { hideFloatingInterfaceMenu(immediate = true); lastActiveNavIndex = 3; navigateToMetricas() }
        binding.btnNavMarket.setOnClickListener {
            binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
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
        binding.navIndicatorCustom.post {
            if (this::binding.isInitialized && !isDestroyed && !isFinishing) {
                refreshIndicatorPosition()
            }
        }
    }

    private fun openMarketBusiness() {
        binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        val isCollabMode = prefs.getBoolean("is_collaborator_mode", false)
        if (isCollabMode) {
            val ownerId = prefs.getString("collaborator_owner_id", null)
            startToolActivity(Intent(this, StoreProfileActivity::class.java).apply { 
                putExtra("STORE_ID", ownerId)
                putExtra("IS_OWNER", true)
                putExtra("FORCE_RUBRO", businessType) 
            })
        } else {
            startToolActivity(Intent(this, StoreProfileActivity::class.java).apply { 
                putExtra("STORE_ID", auth.currentUser?.uid)
                putExtra("IS_OWNER", true)
                putExtra("FORCE_RUBRO", businessType)
                putExtra("STORE_NAME", prefs.getString("${businessType}_name", if (businessType == "LOANS") "" else "Mi Negocio"))
            })
        }
    }

    private fun recalculateInterfaceOverlayLayout() {
        val parentW = binding.mainContentRoot.width
        val parentH = binding.mainContentRoot.height
        if (parentW > 0 && parentH > 0) {
            val margins = binding.cardInterfaceMenuOverlay.layoutParams as? android.view.ViewGroup.MarginLayoutParams
            val hMargins = (margins?.leftMargin ?: 0) + (margins?.rightMargin ?: 0)
            val bMargin = margins?.bottomMargin ?: 0
            val maxCardW = (540f * resources.displayMetrics.density).toInt()
            val cardW = minOf((parentW - hMargins).coerceAtLeast(0), maxCardW)
            binding.cardInterfaceMenuOverlay.measure(
                View.MeasureSpec.makeMeasureSpec(cardW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(parentH, View.MeasureSpec.AT_MOST)
            )
            val cardH = binding.cardInterfaceMenuOverlay.measuredHeight
            val leftMargin = margins?.leftMargin ?: 0
            val rightMargin = margins?.rightMargin ?: 0
            val availSpace = (parentW - leftMargin - rightMargin - cardW).coerceAtLeast(0)
            val left = leftMargin + availSpace / 2
            val top = parentH - bMargin - cardH
            binding.cardInterfaceMenuOverlay.layout(left, top, left + cardW, top + cardH)
        }
        binding.cardInterfaceMenuOverlay.requestLayout()
    }

    private fun showFloatingInterfaceMenu(showDirectlyDownloadedSystems: Boolean = false) {
        if (binding.cardInterfaceMenuOverlay.visibility == View.VISIBLE) {
            if (showDirectlyDownloadedSystems) {
                val optionsBinding = binding.includeInterfaceOptions
                optionsBinding.layoutInterfaceMainMenu.visibility = View.GONE
                optionsBinding.layoutDownloadedSystemsView.visibility = View.VISIBLE
                optionsBinding.layoutDownloadedSystemsView.alpha = 1f
                optionsBinding.layoutDownloadedSystemsView.translationX = 0f
                recalculateInterfaceOverlayLayout()
                return
            } else {
                hideFloatingInterfaceMenu()
                return
            }
        }

        updateCustomNavUI(5, animate = false, updateSavedIndex = false) // Salta instantáneamente al botón Interfaz sin sobrescribir la pestaña activa

        val optionsBinding = binding.includeInterfaceOptions
        optionsBinding.tvOption1Emoji.text = "🛒"
        optionsBinding.tvOption1Title.text = tr(R.string.c_mercado_en_linea)
        optionsBinding.tvOption1Subtitle.text = tr(R.string.c_descubre_y_compra_productos)

        val hasProductsInstalled = dynamicModuleManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.PRODUCTS)
        val hasLoansInstalled = dynamicModuleManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.LOANS)
        val hasHotelInstalled = dynamicModuleManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.HOTEL)

        val currentSystem = (getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            .getString("business_type", "PRODUCTS") ?: "PRODUCTS")
            .trim()
            .uppercase()

        optionsBinding.tvCurrentSystemBadge.text = when (currentSystem) {
            "HOTEL" -> tr(R.string.c_sistema_actual_gestion_de_hotel)
            "LOANS" -> tr(R.string.c_sistema_actual_gestion_de_prestamos)
            else -> tr(R.string.c_sistema_actual_gestion_de_productos)
        }
        optionsBinding.tvCurrentSystemBadge.visibility = View.VISIBLE

        // Sistemas instalados distintos al actual (para decidir si se ofrece "Cambiar de sistema")
        val otherSystemsCount = listOf(
            "PRODUCTS" to hasProductsInstalled,
            "LOANS" to hasLoansInstalled,
            "HOTEL" to hasHotelInstalled
        ).count { (type, installed) -> installed && type != currentSystem }
        val hasOtherSystems = otherSystemsCount > 0

        // En Gestión ya estamos dentro de un sistema: mostrar Mercado + Gestionar módulos (+ Cambiar de sistema si hay otros)
        optionsBinding.cardOptionMarket.visibility = View.VISIBLE
        if (hasOtherSystems) {
            optionsBinding.tvSwitchSystemTitle.text = tr(R.string.c_cambiar_de_sistema)
            optionsBinding.tvSwitchSystemSubtitle.text = tr(R.string.c_ir_a_otro_sistema_instalado)
            optionsBinding.cardOptionSwitchSystem.visibility = View.VISIBLE
            optionsBinding.cardOptionSwitchSystem.alpha = 1f
            optionsBinding.cardOptionSwitchSystem.translationX = 0f
            optionsBinding.cardOptionSwitchSystem.translationY = 0f
        } else {
            optionsBinding.cardOptionSwitchSystem.visibility = View.GONE
        }
        optionsBinding.btnManageModulesInterface.visibility = View.VISIBLE
        optionsBinding.cardOptionMyCollabs.visibility = View.GONE

        // Restablecer vista inicial o directa
        if (showDirectlyDownloadedSystems) {
            optionsBinding.layoutInterfaceMainMenu.visibility = View.GONE
            optionsBinding.layoutDownloadedSystemsView.visibility = View.VISIBLE
            optionsBinding.layoutDownloadedSystemsView.alpha = 1f
            optionsBinding.layoutDownloadedSystemsView.translationX = 0f
        } else {
            optionsBinding.layoutInterfaceMainMenu.visibility = View.VISIBLE
            optionsBinding.layoutDownloadedSystemsView.visibility = View.GONE
        }

        // Colores del botón Mercado en Línea (la interfaz activa es Gestión)
        val menuColorInactive = ContextCompat.getColor(this, R.color.purple_200)
        val menuBgInactive = ContextCompat.getColor(this, R.color.white)

        optionsBinding.cardOptionMarket.apply {
            strokeColor = menuColorInactive
            setCardBackgroundColor(menuBgInactive)
        }

        binding.cardInterfaceMenuOverlay.animate().setListener(null).withEndAction(null).cancel()
        binding.viewInterfaceBackdrop.animate().setListener(null).withEndAction(null).cancel()
        binding.viewInterfaceBackdrop.alpha = 0f
        binding.viewInterfaceBackdrop.visibility = View.VISIBLE
        binding.viewInterfaceBackdrop.animate().alpha(1f).setDuration(180).start()

        binding.cardInterfaceMenuOverlay.visibility = View.VISIBLE

        val parentW = binding.mainContentRoot.width
        val parentH = binding.mainContentRoot.height
        if (parentW > 0 && parentH > 0) {
            binding.viewInterfaceBackdrop.measure(
                View.MeasureSpec.makeMeasureSpec(parentW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(parentH, View.MeasureSpec.EXACTLY)
            )
            binding.viewInterfaceBackdrop.layout(0, 0, parentW, parentH)
        }
        recalculateInterfaceOverlayLayout()

        optionsBinding.cardOptionMarket.alpha = 1f
        optionsBinding.cardOptionMarket.translationY = 0f
        optionsBinding.cardOptionMarket.translationX = 0f
        optionsBinding.btnManageModulesInterface.alpha = 1f
        optionsBinding.btnManageModulesInterface.translationY = 0f
        optionsBinding.btnManageModulesInterface.translationX = 0f
        optionsBinding.layoutInterfaceMainMenu.alpha = 1f
        optionsBinding.layoutInterfaceMainMenu.translationX = 0f
        optionsBinding.layoutDownloadedSystemsView.alpha = 1f
        optionsBinding.layoutDownloadedSystemsView.translationX = 0f

        binding.cardInterfaceMenuOverlay.translationY = 50f
        binding.cardInterfaceMenuOverlay.alpha = 0f
        binding.cardInterfaceMenuOverlay.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(200)
            .setInterpolator(DecelerateInterpolator())
            .start()

        binding.viewInterfaceBackdrop.setOnClickListener {
            hideFloatingInterfaceMenu()
        }

        optionsBinding.cardOptionMarket.setOnClickListener {
            hideFloatingInterfaceMenu(immediate = true)
            com.gomezmart.app.util.SystemLoadingDialog.show(this, "MARKET") {
                val intent = Intent(this, BuyerHomeActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(intent)
                overridePendingTransition(R.anim.fade_in, R.anim.stay)
                finish()
            }
        }

        optionsBinding.btnManageModulesInterface.setOnClickListener {
            hideFloatingInterfaceMenu()
            val intent = Intent(this, DownloadedModulesActivity::class.java).putExtra(
                DownloadedModulesActivity.EXTRA_LAUNCHED_FROM_MANAGEMENT,
                true
            )
            startToolActivity(intent)
        }

        if (hasOtherSystems) {
            optionsBinding.cardOptionSwitchSystem.setOnClickListener {
                if (binding.cardInterfaceMenuOverlay.isLaidOut) {
                    val transition = android.transition.TransitionSet().apply {
                        ordering = android.transition.TransitionSet.ORDERING_TOGETHER
                        addTransition(android.transition.Fade().setDuration(160))
                        addTransition(android.transition.ChangeBounds().setDuration(200))
                    }
                    android.transition.TransitionManager.beginDelayedTransition(
                        binding.cardInterfaceMenuOverlay,
                        transition
                    )
                }
                optionsBinding.layoutInterfaceMainMenu.visibility = View.GONE
                optionsBinding.layoutDownloadedSystemsView.visibility = View.VISIBLE
                optionsBinding.layoutDownloadedSystemsView.alpha = 1f
                optionsBinding.layoutDownloadedSystemsView.translationX = 0f
                recalculateInterfaceOverlayLayout()
            }
        } else {
            optionsBinding.cardOptionSwitchSystem.setOnClickListener(null)
        }

        // Botón retroceder dentro del recuadro con transición limpia
        optionsBinding.btnBackToInterfaceMenu.setOnClickListener {
            if (binding.cardInterfaceMenuOverlay.isLaidOut) {
                val transition = android.transition.TransitionSet().apply {
                    ordering = android.transition.TransitionSet.ORDERING_TOGETHER
                    addTransition(android.transition.Fade().setDuration(160))
                    addTransition(android.transition.ChangeBounds().setDuration(200))
                }
                android.transition.TransitionManager.beginDelayedTransition(
                    binding.cardInterfaceMenuOverlay,
                    transition
                )
            }
            optionsBinding.layoutDownloadedSystemsView.visibility = View.GONE
            optionsBinding.layoutInterfaceMainMenu.visibility = View.VISIBLE

            recalculateInterfaceOverlayLayout()
        }

        // Ocultar la tarjeta del sistema actual: solo se listan los demás sistemas para cambiar
        optionsBinding.cardSystemProducts.visibility = if (hasProductsInstalled && currentSystem != "PRODUCTS") View.VISIBLE else View.GONE
        optionsBinding.cardSystemLoans.visibility = if (hasLoansInstalled && currentSystem != "LOANS") View.VISIBLE else View.GONE
        optionsBinding.cardSystemHotel.visibility = if (hasHotelInstalled && currentSystem != "HOTEL") View.VISIBLE else View.GONE
        
        // Resaltar el sistema actual con un borde morado
        
        val colorActive = ContextCompat.getColor(this, R.color.purple_600)
        val colorInactive = ContextCompat.getColor(this, R.color.slate_200)
        val bgActive = ContextCompat.getColor(this, R.color.purple_50)
        val bgInactive = ContextCompat.getColor(this, R.color.white)

        optionsBinding.cardSystemProducts.apply {
            strokeColor = if (currentSystem == "PRODUCTS") colorActive else colorInactive
            setCardBackgroundColor(if (currentSystem == "PRODUCTS") bgActive else bgInactive)
        }
        
        optionsBinding.cardSystemLoans.apply {
            strokeColor = if (currentSystem == "LOANS") colorActive else colorInactive
            setCardBackgroundColor(if (currentSystem == "LOANS") bgActive else bgInactive)
        }
        
        optionsBinding.cardSystemHotel.apply {
            strokeColor = if (currentSystem == "HOTEL") colorActive else colorInactive
            setCardBackgroundColor(if (currentSystem == "HOTEL") bgActive else bgInactive)
        }

        // Colocar el sistema seleccionado primero en "Sistemas Disponibles"
        com.gomezmart.app.util.InterfaceMenuOrderHelper.reorderAvailableSystemCards(
            context = this,
            optionsBinding = optionsBinding,
            prioritizeSystem = currentSystem
        )
        recalculateInterfaceOverlayLayout()

        val anyInstalled = hasOtherSystems
        optionsBinding.tvNoInstalledSystems.text = if (hasProductsInstalled || hasLoansInstalled || hasHotelInstalled) {
            tr(R.string.c_no_tienes_otros_sistemas_instalados_para)
        } else {
            tr(R.string.c_aun_no_tienes_sistemas_descargados_en)
        }
        optionsBinding.tvNoInstalledSystems.visibility = if (anyInstalled) View.GONE else View.VISIBLE
        optionsBinding.tvDownloadedSystemsSubtitle.visibility = if (anyInstalled) View.VISIBLE else View.GONE
        optionsBinding.btnAddNewSystemFromInterface.visibility = if (hasProductsInstalled && hasLoansInstalled && hasHotelInstalled) View.GONE else View.VISIBLE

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
            val intent = Intent(this, DownloadedModulesActivity::class.java).putExtra(
                DownloadedModulesActivity.EXTRA_LAUNCHED_FROM_MANAGEMENT,
                true
            )
            startToolActivity(intent)
        }
    }

    private fun switchToBusinessSystem(type: String) {
        val currentSystem = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        if (currentSystem.equals(type, ignoreCase = true)) {
            hideFloatingInterfaceMenu()
            return
        }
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
        if (!this::binding.isInitialized) return
        binding.cardInterfaceMenuOverlay.animate().setListener(null).withEndAction(null).cancel()
        binding.viewInterfaceBackdrop.animate().setListener(null).withEndAction(null).cancel()
        if (binding.cardInterfaceMenuOverlay.visibility == View.GONE && binding.viewInterfaceBackdrop.visibility == View.GONE) {
            return
        }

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
                updateCustomNavUI(lastActiveNavIndex, animate = false) // Salta instantáneamente al último botón activo
            }
            .start()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("saved_nav_index", lastActiveNavIndex)
    }

    private fun updateCustomNavUI(index: Int, animate: Boolean = true, updateSavedIndex: Boolean = true) {
        val activeColor = Color.parseColor("#6D28D9")
        val inactiveColor = Color.parseColor("#64748B")
        val buttons = listOf(binding.btnNavInicio, binding.btnNavMensajes, binding.btnNavStock, binding.btnNavMetricas, binding.btnNavConfig, binding.btnNavMarket)
        val icons = listOf(binding.tvIconInicio, binding.tvIconMensajes, binding.tvIconStock, binding.tvIconMetricas, binding.tvIconConfig, binding.tvIconMarket)
        val labels = listOf(binding.tvLabelInicio, binding.tvLabelMensajes, binding.tvLabelStock, binding.tvLabelMetricas, binding.tvLabelConfig, binding.tvLabelMarket)
        
        // 1. Identificar el botón objetivo real (debe ser visible)
        val visibleButtons = buttons.filter { it.isVisible }
        if (visibleButtons.isEmpty()) return

        var targetIdx = index
        if (targetIdx !in buttons.indices || !buttons[targetIdx].isVisible) {
            targetIdx = buttons.indexOf(visibleButtons.firstOrNull() ?: buttons[0])
        }
        if (updateSavedIndex) {
            lastActiveNavIndex = targetIdx
        }

        // 2. Sincronización visual inmediata: el botón activo agranda su ícono y oculta el texto
        labels.forEachIndexed { i, tv ->
            val isActive = i == targetIdx
            val desiredVisibility = if (isActive) View.GONE else View.VISIBLE
            if (tv.visibility != desiredVisibility) tv.visibility = desiredVisibility
            val color = if (isActive) activeColor else inactiveColor
            if (tv.currentTextColor != color) tv.setTextColor(color)
        }
        icons.forEachIndexed { i, iv ->
            val isActive = i == targetIdx
            val alpha = if (isActive) 1.0f else 0.82f
            val scale = if (isActive) 1.48f else 0.96f
            if (iv.alpha != alpha) iv.alpha = alpha
            if (animate) {
                iv.animate()
                    .scaleX(scale)
                    .scaleY(scale)
                    .setDuration(160)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.1f))
                    .start()
            } else {
                iv.animate().cancel()
                iv.scaleX = scale
                iv.scaleY = scale
            }
        }

        val targetView = buttons[targetIdx]

        pendingIndicatorRunnable?.let { binding.navIndicatorCustom.removeCallbacks(it) }
        val updateAction = Runnable {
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
        pendingIndicatorRunnable = updateAction

        val navParentInLayout = (binding.navIndicatorCustom.parent as? View)?.isInLayout == true
        if (targetView.isLaidOut && targetView.width > 0 && !targetView.isInLayout && !binding.navIndicatorCustom.isInLayout && !navParentInLayout) {
            updateAction.run()
        } else {
            binding.navIndicatorCustom.post(updateAction)
        }
    }

    private fun replaceFragment(fragment: Fragment) {
        val currentFragment = supportFragmentManager.findFragmentById(R.id.mainFragmentContainer)
        if (currentFragment != null && 
            currentFragment::class.java == fragment::class.java && 
            currentFragment.isAdded && 
            currentFragment.view != null
        ) {
            return
        }

        if (binding.mainFragmentContainer.visibility != View.VISIBLE) {
            binding.mainFragmentContainer.visibility = View.VISIBLE
        }
        if (binding.cardBottomNavContainer.visibility != View.VISIBLE) {
            binding.cardBottomNavContainer.visibility = View.VISIBLE
        }

        try {
            supportFragmentManager.beginTransaction()
                .replace(R.id.mainFragmentContainer, fragment)
                .commitNowAllowingStateLoss()
        } catch (e: Exception) {
            supportFragmentManager.beginTransaction()
                .replace(R.id.mainFragmentContainer, fragment)
                .commitAllowingStateLoss()
        }

        // Pedir un pase normal de layout — SafeFragmentContainer se encarga
        // de corregir hijos con 0×0 sin recursión.
        binding.mainFragmentContainer.requestLayout()
        refreshGlobalNexiVisibility(fragment)
        // Íconos de la barra de estado según el fondo real de la pestaña (antes siempre blancos: invisibles
        // en Inventario y en las demás pestañas claras).
        com.gomezmart.app.util.StatusBarAppearance.syncWithContent(window, binding.mainFragmentContainer)
    }

    fun getGlobalNexiCompanion(): com.gomezmart.app.util.NexiHotelCompanionView? {
        return if (this::binding.isInitialized) binding.nexiHotelCompanionGlobal else null
    }

    private fun setupGlobalNexiCompanion() {
        binding.nexiHotelCompanionGlobal.restorePosition()
        binding.nexiHotelCompanionGlobal.onCompanionClicked = {
            if (!isFinishing && !isDestroyed) {
                val existing = supportFragmentManager.findFragmentByTag("NexiHotelBottomSheet")
                if (existing == null) {
                    val dialog = com.gomezmart.app.util.NexiHotelBottomSheetDialog().apply {
                        onHideCompanionRequested = {
                            refreshGlobalNexiVisibility()
                        }
                        onActionCompleted = {
                            binding.nexiHotelCompanionGlobal.playCelebrationAnimation()
                            when (val current = supportFragmentManager.findFragmentById(R.id.mainFragmentContainer)) {
                                is com.gomezmart.app.fragment.HotelHomeFragment -> current.updateDashboard()
                                is com.gomezmart.app.fragment.HomeFragment -> current.refreshFromCopilot()
                                is com.gomezmart.app.fragment.LoansHomeFragment -> current.refreshFromCopilot()
                            }
                        }
                    }
                    dialog.show(supportFragmentManager, "NexiHotelBottomSheet")
                }
            }
        }
        refreshGlobalNexiVisibility()
    }

    fun refreshGlobalNexiVisibility(targetFragment: Fragment? = null) {
        if (!this::binding.isInitialized) return
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val lastInterface = appPrefs.getString("last_active_interface", "BUSINESS")
        if (lastInterface.equals("BUYER", ignoreCase = true)) {
            binding.nexiHotelCompanionGlobal.stopIdleAnimation()
            binding.nexiHotelCompanionGlobal.visibility = View.GONE
            return
        }

        val bType = getEffectiveBusinessType()
        val isBusinessSupported = bType == "HOTEL" || bType == "LOANS" || bType == "PRODUCTS" || bType == "SERVICES"
        val isRemotelyEnabled = com.gomezmart.app.util.AppRemoteConfigGuard.isNexiEnabledForSystem(this, bType)
        val isNexiEnabled = isBusinessSupported &&
            appPrefs.getBoolean("hotel_nexi_companion_enabled", true) &&
            isRemotelyEnabled

        if (isNexiEnabled) {
            val activeFrag = targetFragment ?: supportFragmentManager.findFragmentById(R.id.mainFragmentContainer)
            val fragName = activeFrag?.javaClass?.simpleName ?: ""
            // Ocultar con reacción divertida en Mensajes, Editor de Mapa y secciones donde Nexi no interviene
            val isExcluded = fragName.contains("Graph", ignoreCase = true) ||
                    fragName.contains("MapEditor", ignoreCase = true) ||
                    fragName.contains("Buyer", ignoreCase = true) ||
                    fragName.contains("Chat", ignoreCase = true) ||
                    fragName.contains("Message", ignoreCase = true) ||
                    fragName.contains("Market", ignoreCase = true) ||
                    fragName.contains("User", ignoreCase = true)

            if (isExcluded) {
                if (binding.nexiHotelCompanionGlobal.visibility == View.VISIBLE) {
                    binding.nexiHotelCompanionGlobal.animateHideForPrivateSection()
                } else {
                    binding.nexiHotelCompanionGlobal.stopIdleAnimation()
                }
            } else {
                binding.nexiHotelCompanionGlobal.animateAppearFromHidden()
                refreshGlobalNexiPersistentAlerts()
                maybeShowPrivateModeNexiTip(bType)
            }
        } else {
            binding.nexiHotelCompanionGlobal.stopIdleAnimation()
            binding.nexiHotelCompanionGlobal.visibility = View.GONE
        }
    }

    fun refreshGlobalNexiPersistentAlerts() {
        if (!this::binding.isInitialized || isFinishing || isDestroyed) return
        lifecycleScope.launch {
            val alerts = com.gomezmart.app.util.NexiAlertCenter.refreshAlerts(this@MainActivity)
            if (!isFinishing && !isDestroyed && this@MainActivity::binding.isInitialized &&
                binding.nexiHotelCompanionGlobal.visibility == View.VISIBLE
            ) {
                binding.nexiHotelCompanionGlobal.syncPersistentAlerts(alerts)
            }
        }
    }

    private fun maybeShowPrivateModeNexiTip(businessType: String) {
        val normType = com.gomezmart.app.util.AccountRoleResolver.normalizeBusinessType(businessType)
        if (normType.isEmpty()) return
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)
        if (isCollab) return
        val isOnline = com.gomezmart.app.util.StorePublishPrefs.isOnline(bizPrefs, normType)
        if (isOnline) return

        val uid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: "guest"
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val tipKey = "nexi_private_role_tip_${uid}_$normType"
        if (appPrefs.getBoolean(tipKey, false)) return

        appPrefs.edit().putBoolean(tipKey, true).apply()
        binding.nexiHotelCompanionGlobal.postDelayed({
            if (!isFinishing && !isDestroyed && binding.nexiHotelCompanionGlobal.visibility == View.VISIBLE) {
                binding.nexiHotelCompanionGlobal.showBubbleMessage(
                    tr(R.string.c_tu_gestion_aqui_es_privada_prepara),
                    durationMs = 7500L
                )
            }
        }, 1200L)
    }

    /**
     * Sistema activo, siempre uno instalado en este teléfono (ver [com.gomezmart.app.util.ActiveSystemPolicy]).
     * Devuelve "" si no hay ninguno instalado: nunca cae a "PRODUCTS" por defecto. En ese caso
     * [checkCurrentModuleInstalled] saca al usuario al Mercado.
     */
    fun getEffectiveBusinessType(): String {
        return dynamicModuleManager.resolveActiveBusinessType().orEmpty()
    }

    private fun autoCorrectBusinessTypeIfNeeded() {
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val currentType = prefs.getString("business_type", null)
        if (!currentType.isNullOrEmpty()) return
        if (!dynamicModuleManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.LOANS)) return

        lifecycleScope.launch(Dispatchers.IO) {
            val dbInstance = AppDatabase.getDatabase(this@MainActivity)
            val loansCount = try { dbInstance.loanDao().getAllLoansOnce().size } catch(e: Exception) { 0 }
            val clientsCount = try { dbInstance.loanDao().getAllClientsOnce().size } catch(e: Exception) { 0 }
            val productsCount = try { dbInstance.productDao().allProducts.size } catch(e: Exception) { 0 }
            val hasLoansPref = prefs.getString("LOANS_name", "")?.isNotEmpty() == true

            if ((loansCount > 0 || clientsCount > 0 || hasLoansPref) && productsCount == 0) {
                prefs.edit().putString("business_type", "LOANS").apply()
                withContext(Dispatchers.Main) {
                    updateMenuForBusinessType()
                    if (checkCurrentModuleInstalled()) {
                        navigateToInicio()
                    }
                }
            }
        }
    }

    private var lastSyncedTelemetrySystem: String? = null
    private var explorationBannerDismissedForType: String? = null

    private fun syncBusinessTelemetryToUserDoc(businessType: String) {
        val normalized = businessType.trim().uppercase()
        if (normalized.isEmpty() || lastSyncedTelemetrySystem == normalized) return
        if (isGuestUser()) return
        if (com.gomezmart.app.util.AuthBootstrapRepository.isExploringSystem(this, normalized)) return
        val user = try { FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null } ?: return
        if (user.isAnonymous) return
        lastSyncedTelemetrySystem = normalized
        try {
            FirebaseFirestore.getInstance()
                .collection("users")
                .document(user.uid)
                .set(
                    mapOf(
                        "active_business_type" to normalized,
                        "used_systems" to com.google.firebase.firestore.FieldValue.arrayUnion(normalized),
                        "app_version" to BuildConfig.VERSION_NAME,
                        "app_version_code" to BuildConfig.VERSION_CODE,
                        "last_active_at" to System.currentTimeMillis()
                    ),
                    com.google.firebase.firestore.SetOptions.merge()
                )
        } catch (_: Exception) {}
    }

    private fun refreshExplorationBanner() {
        if (!this::binding.isInitialized) return
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val isCollab = bizPrefs.getBoolean("is_collaborator_mode", false)
        val activeType = com.gomezmart.app.util.AccountRoleResolver.normalizeBusinessType(getEffectiveBusinessType())

        if (isCollab || activeType.isEmpty() || explorationBannerDismissedForType == activeType ||
            !com.gomezmart.app.util.AuthBootstrapRepository.isExploringSystem(this, activeType)
        ) {
            binding.layoutExplorationBanner.visibility = View.GONE
            return
        }

        lifecycleScope.launch {
            val hasActivated = withContext(Dispatchers.IO) {
                val configuredName = bizPrefs.getString("${activeType}_name", null)
                if (com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(configuredName)) {
                    return@withContext true
                }
                val roomDb = com.gomezmart.app.data.AppDatabase.getDatabase(this@MainActivity)
                try {
                    when (activeType) {
                        "HOTEL" -> roomDb.hotelDao().getAllRoomsOnce().isNotEmpty() ||
                            roomDb.hotelDao().getAllBookingsOnce().isNotEmpty()
                        "LOANS" -> roomDb.loanDao().getAllLoansOnce().isNotEmpty() ||
                            roomDb.loanDao().getAllClientsOnce().isNotEmpty()
                        "PRODUCTS" -> roomDb.productDao().allProducts.isNotEmpty() ||
                            roomDb.saleDao().allSales.isNotEmpty() ||
                            roomDb.debtorDao().getAllDebtors().isNotEmpty()
                        else -> false
                    }
                } catch (_: Exception) {
                    false
                }
            }

            if (isFinishing || isDestroyed || !this@MainActivity::binding.isInitialized) return@launch

            if (hasActivated) {
                com.gomezmart.app.util.AuthBootstrapRepository.setExploringSystem(this@MainActivity, activeType, false)
                binding.layoutExplorationBanner.visibility = View.GONE
                syncBusinessTelemetryToUserDoc(activeType)
            } else {
                binding.tvExplorationBannerText.text = when (activeType) {
                    "HOTEL" -> tr(R.string.c_modo_exploracion_explora_libremente_no_s)
                    "LOANS" -> tr(R.string.c_modo_exploracion_explora_libremente_no_s_2)
                    else -> tr(R.string.c_modo_exploracion_explora_libremente_no_s_3)
                }
                binding.layoutExplorationBanner.visibility = View.VISIBLE
                binding.layoutExplorationBanner.post { keepExplorationBannerClearOfNexi() }
            }
        }
    }

    /**
     * Si el botón flotante de Nexi queda encima del aviso "Modo exploración", agranda el margen interno del aviso
     * del lado donde está Nexi para que el texto y la ✕ no queden tapados. Sin Nexi encima, vuelve al margen normal.
     */
    private fun keepExplorationBannerClearOfNexi() {
        if (!::binding.isInitialized || isFinishing || isDestroyed) return
        val banner = binding.layoutExplorationBanner
        if (banner.visibility != View.VISIBLE || banner.width == 0) return
        val density = resources.displayMetrics.density
        val basePadding = (14 * density).toInt()
        val gap = (8 * density).toInt()
        var start = basePadding
        var end = basePadding
        val nexi = com.gomezmart.app.util.NexiFloatingCompanionHelper.getCompanion(this)
        if (nexi != null && nexi.visibility == View.VISIBLE && nexi.width > 0) {
            val b = IntArray(2).also { banner.getLocationInWindow(it) }
            val n = IntArray(2).also { nexi.getLocationInWindow(it) }
            val overlapsVertically = n[1] + nexi.height > b[1] && n[1] < b[1] + banner.height
            if (overlapsVertically) {
                val nexiCenter = n[0] + nexi.width / 2
                if (nexiCenter > b[0] + banner.width / 2) {
                    end = maxOf(basePadding, b[0] + banner.width - n[0] + gap)
                } else {
                    start = maxOf(basePadding, n[0] + nexi.width - b[0] + gap)
                }
            }
        }
        if (banner.paddingStart != start || banner.paddingEnd != end) {
            banner.setPaddingRelative(start, banner.paddingTop, end, banner.paddingBottom)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!checkCurrentModuleInstalled()) {
            return
        }
        refreshDrawerSwitchAccountRow()
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        if (appPrefs.getString("last_active_interface", null) != "BUSINESS" ||
            appPrefs.getBoolean("login_in_progress", false)
        ) {
            appPrefs.edit()
                .putString("last_active_interface", "BUSINESS")
                .putBoolean("login_in_progress", false)
                .apply()
        }
        syncBusinessTelemetryToUserDoc(getEffectiveBusinessType())
        autoCorrectBusinessTypeIfNeeded()
        if (binding.mainFragmentContainer.visibility != View.VISIBLE) {
            binding.mainFragmentContainer.visibility = View.VISIBLE
        }
        if (binding.cardBottomNavContainer.visibility != View.VISIBLE) {
            binding.cardBottomNavContainer.visibility = View.VISIBLE
        }
        hideFloatingInterfaceMenu(immediate = true)
        updateMenuForBusinessType()
        refreshExplorationBanner()
        val activeFrag = supportFragmentManager.findFragmentById(R.id.mainFragmentContainer)
        val expectedType = getEffectiveBusinessType()
        val isFragMismatched = when (activeFrag) {
            is HotelHomeFragment, is HotelRoomsFragment, is HotelMetricsFragment -> expectedType != "HOTEL"
            is LoansHomeFragment, is LoansClientsFragment, is LoansMetricsFragment -> expectedType != "LOANS"
            is HomeFragment, is StockFragment, is MetricasFragment -> expectedType != "PRODUCTS"
            else -> false
        }
        if (activeFrag == null || isFragMismatched) {
            navigateToInicio()
        }
        binding.mainContentRoot.post {
            if (!this::binding.isInitialized || isDestroyed || isFinishing) return@post
            ViewCompat.requestApplyInsets(binding.bottomNavInsetWrapper)
            ViewCompat.requestApplyInsets(binding.navigationViewMain)
            ViewCompat.requestApplyInsets(binding.compactDrawer.layoutDrawerHeader)
            ViewCompat.requestApplyInsets(binding.compactDrawer.layoutDrawerFooter)
        }
        SyncManager(this).scheduleOfflineSync()
        checkAndShowGuestSystemWelcome()
        refreshGlobalNexiVisibility()
        if (!isGuestUser() && !isWelcomeDialogShowing) {
            binding.mainContentRoot.postDelayed({
                if (!isFinishing && !isDestroyed && !isWelcomeDialogShowing) {
                    com.gomezmart.app.util.CourtesyExperienceManager.maybeShowPendingCelebration(this)
                }
            }, 520L)
        }
    }

    override fun onPause() {
        if (this::binding.isInitialized) {
            binding.nexiHotelCompanionGlobal.saveCurrentPosition()
        }
        sectionSwipeNavigator?.abort()
        super.onPause()
    }

    // ── Deslizar a izquierda/derecha para cambiar de sección (Inicio, Mensajes, Inventario/Habitaciones/
    // Clientes y Métricas), en el mismo orden que la barra inferior. Solo en los sistemas, no en el Mercado.
    private var sectionSwipeNavigator: com.gomezmart.app.util.SectionSwipeNavigator? = null

    private fun sectionSwipe(): com.gomezmart.app.util.SectionSwipeNavigator? {
        if (!this::binding.isInitialized) return null
        sectionSwipeNavigator?.let { return it }
        return com.gomezmart.app.util.SectionSwipeNavigator(
            binding.mainFragmentContainer,
            object : com.gomezmart.app.util.SectionSwipeNavigator.Callbacks {
                override fun canSwipeNow(): Boolean {
                    if (isFinishing || isDestroyed) return false
                    if (binding.drawerLayoutMain.isDrawerOpen(GravityCompat.START)) return false
                    if (binding.cardInterfaceMenuOverlay.isVisible || binding.viewInterfaceBackdrop.isVisible) return false
                    if (binding.mainFragmentContainer.visibility != View.VISIBLE ||
                        binding.cardBottomNavContainer.visibility != View.VISIBLE) return false
                    val frag = supportFragmentManager.findFragmentById(R.id.mainFragmentContainer) ?: return false
                    if ((frag as? com.gomezmart.app.util.SectionSwipeNavigator.Blocker)?.blocksSectionSwipe() == true) return false
                    return currentSectionIndex() != null
                }

                override fun overlayViews(): List<View> = listOf(
                    binding.nexiHotelCompanionGlobal,
                    binding.cardInterfaceMenuOverlay,
                    binding.viewInterfaceBackdrop
                )

                override fun neighborSection(direction: Int): Int? {
                    val current = currentSectionIndex() ?: return null
                    val sections = visibleSectionIndices()
                    val pos = sections.indexOf(current)
                    if (pos < 0) return null
                    return sections.getOrNull(pos + direction)
                }

                override fun currentSectionView(): View? {
                    val frag = supportFragmentManager.findFragmentById(R.id.mainFragmentContainer) ?: return null
                    swipeBaseFragment = frag
                    return frag.view
                }

                override fun attachSection(index: Int): View? {
                    detachSection()
                    val frag = createSectionFragment(index) ?: return null
                    return try {
                        // Se agrega encima de la actual (sin reemplazarla) para que ambas se vean al arrastrar
                        supportFragmentManager.beginTransaction()
                            .setReorderingAllowed(true)
                            .add(R.id.mainFragmentContainer, frag)
                            .commitNowAllowingStateLoss()
                        swipePeekFragment = frag
                        frag.view
                    } catch (e: Exception) {
                        Log.w("MainActivity", "No se pudo abrir la sección al deslizar: ${e.message}")
                        null
                    }
                }

                override fun detachSection() {
                    val peek = swipePeekFragment ?: return
                    swipePeekFragment = null
                    try {
                        supportFragmentManager.beginTransaction().remove(peek).commitNowAllowingStateLoss()
                    } catch (e: Exception) {
                        supportFragmentManager.beginTransaction().remove(peek).commitAllowingStateLoss()
                    }
                    // La sección de al lado pudo cambiar a Nexi o la barra de estado: se devuelven a la actual
                    swipeBaseFragment?.let { base ->
                        refreshGlobalNexiVisibility(base)
                        com.gomezmart.app.util.StatusBarAppearance.syncWithContent(window, binding.mainFragmentContainer)
                    }
                }

                override fun commitSection(index: Int) {
                    val newFrag = swipePeekFragment ?: return
                    val old = swipeBaseFragment
                    swipePeekFragment = null
                    swipeBaseFragment = null
                    if (old != null && old.isAdded) {
                        try {
                            supportFragmentManager.beginTransaction().remove(old).commitNowAllowingStateLoss()
                        } catch (e: Exception) {
                            supportFragmentManager.beginTransaction().remove(old).commitAllowingStateLoss()
                        }
                    }
                    hideFloatingInterfaceMenu(immediate = true)
                    lastActiveNavIndex = index
                    updateCustomNavUI(index)
                    refreshGlobalNexiVisibility(newFrag)
                    com.gomezmart.app.util.StatusBarAppearance.syncWithContent(window, binding.mainFragmentContainer)
                }
            }
        ).also { sectionSwipeNavigator = it }
    }

    private var swipeBaseFragment: Fragment? = null
    private var swipePeekFragment: Fragment? = null

    /** La misma pantalla que abre cada botón de la barra inferior, según el sistema. */
    private fun createSectionFragment(index: Int): Fragment? {
        val bType = getEffectiveBusinessType()
        return when (index) {
            0 -> when (bType) { "HOTEL" -> HotelHomeFragment(); "LOANS" -> LoansHomeFragment(); else -> HomeFragment() }
            1 -> com.gomezmart.app.fragment.BuyerChatsFragment()
            2 -> when (bType) { "HOTEL" -> HotelRoomsFragment(); "LOANS" -> LoansClientsFragment(); else -> StockFragment() }
            3 -> when (bType) { "HOTEL" -> HotelMetricsFragment(); "LOANS" -> LoansMetricsFragment(); else -> MetricasFragment() }
            else -> null
        }
    }

    /** Secciones de la barra inferior que este usuario ve (los colaboradores pueden no tener todas). */
    private fun visibleSectionIndices(): List<Int> = listOf(
        0 to binding.btnNavInicio,
        1 to binding.btnNavMensajes,
        2 to binding.btnNavStock,
        3 to binding.btnNavMetricas
    ).filter { it.second.isVisible }.map { it.first }

    /** Sección que se ve ahora según el fragmento abierto (no según el último botón, por si difiere). */
    private fun currentSectionIndex(): Int? =
        when (supportFragmentManager.findFragmentById(R.id.mainFragmentContainer)) {
            is HomeFragment, is HotelHomeFragment, is LoansHomeFragment -> 0
            is com.gomezmart.app.fragment.BuyerChatsFragment -> 1
            is StockFragment, is HotelRoomsFragment, is LoansClientsFragment -> 2
            is MetricasFragment, is HotelMetricsFragment, is LoansMetricsFragment -> 3
            else -> null
        }

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        val swipe = sectionSwipe()
        if (swipe != null && swipe.onTouchEvent(ev) { super.dispatchTouchEvent(it) }) return true
        return super.dispatchTouchEvent(ev)
    }

    private var isUninstalledDialogShowing = false
    private var isWelcomeDialogShowing = false

    /**
     * Regla estricta: nunca se abre un sistema que no está instalado en este teléfono.
     * Si el guardado ya no está instalado se cambia a otro instalado; si no queda ninguno, se va al Mercado
     * (desde ahí se puede descargar un sistema) y se devuelve false.
     */
    private fun checkCurrentModuleInstalled(): Boolean {
        val active = dynamicModuleManager.resolveActiveBusinessType()
        if (active != null) {
            if (binding.mainFragmentContainer.visibility != View.VISIBLE) {
                binding.mainFragmentContainer.visibility = View.VISIBLE
            }
            if (binding.cardBottomNavContainer.visibility != View.VISIBLE) {
                binding.cardBottomNavContainer.visibility = View.VISIBLE
            }
            return true
        }
        exitToMarketNoSystemInstalled()
        return false
    }

    private var isExitingToMarket = false

    private fun exitToMarketNoSystemInstalled() {
        if (isExitingToMarket || isFinishing || isDestroyed) return
        isExitingToMarket = true
        android.util.Log.w("MainActivity", "Ningún sistema instalado en este teléfono; se abre el Mercado")
        binding.mainFragmentContainer.visibility = View.GONE
        binding.cardBottomNavContainer.visibility = View.GONE
        getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
            .putString("last_active_interface", "MARKET")
            .commit()
        Toast.makeText(
            this,
            tr(R.string.c_no_tienes_ningun_sistema_instalado_en),
            Toast.LENGTH_LONG
        ).show()
        startActivity(Intent(this, BuyerHomeActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        })
        finish()
    }

    fun navigateToInicio() {
        if (!checkCurrentModuleInstalled()) return
        val bType = getEffectiveBusinessType()
        replaceFragment(when(bType) { "HOTEL" -> HotelHomeFragment(); "LOANS" -> LoansHomeFragment(); else -> HomeFragment() })
        updateCustomNavUI(0)
    }

    fun navigateToMensajes() {
        val frag = com.gomezmart.app.fragment.BuyerChatsFragment()
        replaceFragment(frag)
        updateCustomNavUI(1)
    }

    fun navigateToStock(forceGraph: Boolean = false) {
        if (!checkCurrentModuleInstalled()) return
        if (forceGraph) getSharedPreferences("HotelPrefs", MODE_PRIVATE).edit().putBoolean("FORCE_MAP_VIEW", true).apply()
        val bType = getEffectiveBusinessType()
        replaceFragment(when(bType) { "HOTEL" -> HotelRoomsFragment(); "LOANS" -> LoansClientsFragment(); else -> StockFragment() })
        updateCustomNavUI(2)
    }

    fun navigateToMetricas() {
        if (!checkCurrentModuleInstalled()) return
        val bType = getEffectiveBusinessType()
        replaceFragment(when(bType) { "HOTEL" -> HotelMetricsFragment(); "LOANS" -> LoansMetricsFragment(); else -> MetricasFragment() })
        updateCustomNavUI(3)
    }


    fun openSideMenu() = binding.drawerLayoutMain.openDrawer(GravityCompat.START)
    fun navigateToGestion() = binding.drawerLayoutMain.openDrawer(GravityCompat.START)
    private fun startSyncService() {
        if (isGuestUser()) return
        try {
            SyncManager(this).scheduleOfflineSync()
        } catch (e: Exception) {
            Log.e("MainActivity", "Error scheduling offline sync: ${e.message}")
        }
    }
    private fun subscribeToSalesTopic() {
        if (isGuestUser()) return
        val userId = auth.currentUser?.uid ?: return
        FirebaseMessaging.getInstance().subscribeToTopic("sales_$userId")
    }

    private val dynamicModuleManager by lazy { com.gomezmart.app.utils.DynamicModuleManager(this) }

    private data class DrawerQuickTile(
        val label: String,
        @androidx.annotation.DrawableRes val iconRes: Int,
        val onClick: () -> Unit
    )

    private var isUpdatingNexiSwitch = false

    private fun setupCompactDrawer() {
        val drawer = binding.compactDrawer
        val density = resources.displayMetrics.density

        // Evitar que NavigationView (ScrimInsetsFrameLayout) consuma los WindowInsets antes de llegar al contenido del drawer
        ViewCompat.setOnApplyWindowInsetsListener(binding.navigationViewMain) { _, insets ->
            insets
        }

        val headerTopBasePx = (16f * density).toInt()
        val headerBaseLeft = drawer.layoutDrawerHeader.paddingLeft
        val headerBaseRight = drawer.layoutDrawerHeader.paddingRight
        val headerBaseBottom = drawer.layoutDrawerHeader.paddingBottom
        drawer.layoutDrawerHeader.setPadding(headerBaseLeft, headerTopBasePx, headerBaseRight, headerBaseBottom)
        ViewCompat.setOnApplyWindowInsetsListener(drawer.layoutDrawerHeader) { v, insets ->
            val topInset = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            ).top
            val targetTop = headerTopBasePx + topInset
            if (v.paddingTop != targetTop) {
                v.setPadding(headerBaseLeft, targetTop, headerBaseRight, headerBaseBottom)
            }
            insets
        }

        val footerBaseLeft = drawer.layoutDrawerFooter.paddingLeft
        val footerBaseTop = drawer.layoutDrawerFooter.paddingTop
        val footerBaseRight = drawer.layoutDrawerFooter.paddingRight
        val footerBaseBottom = drawer.layoutDrawerFooter.paddingBottom
        val footerExtraBottomPx = (16f * density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(drawer.layoutDrawerFooter) { v, insets ->
            val navInsets = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            val targetBottom = footerBaseBottom + navInsets.bottom + footerExtraBottomPx
            if (v.paddingBottom != targetBottom) {
                v.setPadding(footerBaseLeft, footerBaseTop, footerBaseRight, targetBottom)
            }
            insets
        }

        val requestDrawerInsets = {
            ViewCompat.requestApplyInsets(binding.navigationViewMain)
            ViewCompat.requestApplyInsets(drawer.layoutDrawerHeader)
            ViewCompat.requestApplyInsets(drawer.layoutDrawerFooter)
        }
        if (binding.navigationViewMain.isAttachedToWindow) {
            requestDrawerInsets()
        } else {
            binding.navigationViewMain.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    requestDrawerInsets()
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }

        drawer.btnDrawerSync.setOnClickListener {
            binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
            if (!requireLoginForGuest(tr(R.string.c_sincronizar_tus_datos_en_la_nube))) {
                Toast.makeText(this, tr(R.string.c_sincronizando_datos_con_la_nube), Toast.LENGTH_SHORT).show()
                SyncManager(this).scheduleOfflineSync()
            }
        }

        drawer.btnDrawerCollabAccount.setOnClickListener {
            binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
            startToolActivity(Intent(this, CollabAccountActivity::class.java))
        }

        drawer.rowDrawerNexi.setOnClickListener {
            drawer.switchDrawerNexi.isChecked = !drawer.switchDrawerNexi.isChecked
        }

        drawer.switchDrawerNexi.setOnCheckedChangeListener { _, isChecked ->
            if (isUpdatingNexiSwitch) return@setOnCheckedChangeListener
            val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
            appPrefs.edit().putBoolean("hotel_nexi_companion_enabled", isChecked).apply()
            if (isChecked) {
                com.gomezmart.app.util.NexiSoundManager.playPop(this)
                Toast.makeText(this, tr(R.string.c_asistente_nexi_activado_en_pantalla), Toast.LENGTH_SHORT).show()
            } else {
                com.gomezmart.app.util.NexiSoundManager.playDismiss(this)
                Toast.makeText(this, tr(R.string.c_asistente_nexi_ocultado_de_la_pantalla), Toast.LENGTH_SHORT).show()
            }
            refreshGlobalNexiVisibility()
        }

        drawer.rowDrawerAccount.setOnClickListener {
            binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
            val isCollabMode = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
                .getBoolean("is_collaborator_mode", false)
            if (isCollabMode) {
                startToolActivity(Intent(this, CollabAccountActivity::class.java))
            } else if (!requireLoginForGuest(tr(R.string.c_configurar_tu_cuenta))) {
                startToolActivity(Intent(this, AccountSettingsActivity::class.java))
            }
        }

        drawer.rowDrawerTeam.setOnClickListener {
            binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
            val type = getEffectiveBusinessType()
            if (type.isNotBlank() && !requireLoginForGuest(tr(R.string.c_gestionar_tu_equipo))) {
                startToolActivity(com.gomezmart.app.team.TeamManageActivity.intent(this, type))
            }
        }

        drawer.rowDrawerTeamWork.setOnClickListener {
            binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
            if (!requireLoginForGuest(tr(R.string.c_ver_las_tareas_y_pagos_del))) {
                startToolActivity(
                    com.gomezmart.app.team.TeamWorkActivity.intent(
                        this,
                        businessType = getEffectiveBusinessType().takeIf { it.isNotBlank() }
                    )
                )
            }
        }

        drawer.rowDrawerReport.setOnClickListener {
            binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
            showReportErrorDialog(this)
        }

        drawer.rowDrawerSwitchAccount.setOnClickListener {
            binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
            com.gomezmart.app.accountswitch.AccountSwitcherSheet.show(this)
        }
        refreshDrawerSwitchAccountRow()

        drawer.rowDrawerLogout.setOnClickListener {
            binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
            showLogoutDialog()
        }
    }

    /** "Cambiar de cuenta" solo con una cuenta real (no invitado). */
    private fun refreshDrawerSwitchAccountRow() {
        binding.compactDrawer.rowDrawerSwitchAccount.visibility =
            if (!isGuestUser() && com.gomezmart.app.accountswitch.AccountSwitcher.isAvailable(this)) View.VISIBLE else View.GONE
    }

    /**
     * Filas "Equipo" y "Tareas y pagos del equipo" del menú lateral (el drawer es un layout propio:
     * los menús menu_*_drawer.xml no se usan). Nada para invitados.
     * - Dueño: "Equipo" siempre; "Tareas y pagos" con plan que admite colaboradores o si el servidor
     *   ya dijo que el negocio tiene trabajo en equipo.
     * - Colaborador: "Mis tareas y pagos" siempre; "Equipo" no.
     */
    private var lastTeamWorkStatusKey: String? = null
    private var lastTeamWorkStatusAt = 0L

    private fun refreshDrawerTeamRows(businessType: String) {
        val drawer = binding.compactDrawer
        val type = businessType.trim().uppercase()
        if (isGuestUser() || type.isBlank()) {
            drawer.rowDrawerTeam.isVisible = false
            drawer.rowDrawerTeamWork.isVisible = false
            return
        }
        val isCollab = com.gomezmart.app.team.TeamAccess.isCollaboratorMode(this)
        val ownerUid = com.gomezmart.app.team.TeamWork.currentOwnerUid(this)
        drawer.rowDrawerTeam.isVisible = !isCollab
        drawer.tvDrawerTeamWork.text = if (isCollab) tr(R.string.c_mis_tareas_y_pagos) else tr(R.string.c_tareas_y_pagos_del_equipo)

        fun applyTeamWorkVisibility(serverEnabled: Boolean) {
            if (!this::binding.isInitialized) return
            val planAllowsTeam = com.gomezmart.app.util.BillingManager.getMaxCollaborators(
                com.gomezmart.app.util.BillingManager.getActiveTier(this)
            ) > 0
            binding.compactDrawer.rowDrawerTeamWork.isVisible = isCollab || planAllowsTeam || serverEnabled
        }
        applyTeamWorkVisibility(com.gomezmart.app.team.TeamWork.cachedEnabled(this, ownerUid, type))

        if (ownerUid.isNullOrBlank()) return
        val key = "${ownerUid}_$type"
        val now = System.currentTimeMillis()
        if (key == lastTeamWorkStatusKey && now - lastTeamWorkStatusAt < 5 * 60_000L) return
        lastTeamWorkStatusKey = key
        lastTeamWorkStatusAt = now
        lifecycleScope.launch {
            val status = runCatching {
                com.gomezmart.app.team.TeamWork.refreshStatus(this@MainActivity, ownerUid, type)
            }.getOrNull() ?: return@launch
            if (isFinishing || isDestroyed || isGuestUser()) return@launch
            applyTeamWorkVisibility(status.enabled)
        }
    }

    private fun refreshCompactDrawerHeader(activeSystem: String, isCollabMode: Boolean) {
        val drawer = binding.compactDrawer
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val collabPrefs = getSharedPreferences("CollabPermissions", MODE_PRIVATE)
        val normalizedSystem = activeSystem.trim().uppercase()

        drawer.btnDrawerCollabAccount.isVisible = isCollabMode

        val displayName = if (isCollabMode) {
            val businessName = collabPrefs.getString("collab_business_name", "Negocio Externo")
                .orEmpty()
                .ifBlank { "Negocio Externo" }
            val collabName = collabPrefs.getString("collab_name", "Colaborador")
                .orEmpty()
                .ifBlank { "Colaborador" }
            "$collabName · $businessName"
        } else {
            val bizName = if (normalizedSystem != "PRODUCTS") {
                prefs.getString("${normalizedSystem}_name", "Mi Negocio")
            } else {
                prefs.getString("${normalizedSystem}_name", null) ?: prefs.getString("business_name", "Mi Negocio")
            }
            if (bizName.isNullOrBlank()) "Mi Negocio" else bizName
        }

        drawer.tvDrawerBusinessName.text = displayName
        drawer.tvDrawerBusinessInitial.text = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "G"
        drawer.tvDrawerBusinessInitial.visibility = View.GONE
        drawer.ivDrawerBusinessLogo.visibility = View.VISIBLE

        drawer.tvDrawerSystemBadge.text = when (normalizedSystem) {
            "HOTEL" -> "Sistema · Hotelería"
            "LOANS" -> "Sistema · Préstamos"
            else -> "Sistema · Productos"
        }

        val defaultDrawerLogo = when (normalizedSystem) {
            "HOTEL" -> R.drawable.logo_sistema_hoteles
            "LOANS" -> R.drawable.logo_sistema_prestamos
            else -> R.drawable.logo_sistema_productos
        }

        if (isCollabMode) {
            val collabLogo = collabPrefs.getString("collab_business_logo", null)?.trim().orEmpty()
            if (collabLogo.isNotEmpty()) {
                Glide.with(this)
                    .load(collabLogo)
                    .circleCrop()
                    .placeholder(defaultDrawerLogo)
                    .error(defaultDrawerLogo)
                    .into(drawer.ivDrawerBusinessLogo)
            } else {
                Glide.with(this).load(defaultDrawerLogo).circleCrop().into(drawer.ivDrawerBusinessLogo)
            }
        } else {
            val logoUrl = prefs.getString("${normalizedSystem}_logo_url", null)?.trim().orEmpty()
            val logoPath = prefs.getString("${normalizedSystem}_logo_local", null)?.trim().orEmpty()
            val localLogoFile = logoPath.takeIf { it.isNotEmpty() }?.let { File(it) }?.takeIf { it.exists() }

            when {
                logoUrl.isNotEmpty() -> {
                    Glide.with(this)
                        .load(logoUrl)
                        .circleCrop()
                        .placeholder(defaultDrawerLogo)
                        .error(defaultDrawerLogo)
                        .into(drawer.ivDrawerBusinessLogo)
                }
                localLogoFile != null -> {
                    Glide.with(this)
                        .load(localLogoFile)
                        .circleCrop()
                        .placeholder(defaultDrawerLogo)
                        .error(defaultDrawerLogo)
                        .into(drawer.ivDrawerBusinessLogo)
                }
                else -> {
                    Glide.with(this).load(defaultDrawerLogo).circleCrop().into(drawer.ivDrawerBusinessLogo)
                }
            }
        }

        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val isNexiOn = appPrefs.getBoolean("hotel_nexi_companion_enabled", true)
        isUpdatingNexiSwitch = true
        drawer.switchDrawerNexi.isChecked = isNexiOn
        isUpdatingNexiSwitch = false
    }

    private fun populateCompactDrawerQuickTools(activeSystem: String) {
        val drawer = binding.compactDrawer
        val grid = drawer.gridDrawerQuickTools
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val collabPrefs = getSharedPreferences("CollabPermissions", MODE_PRIVATE)
        val isCollabMode = prefs.getBoolean("is_collaborator_mode", false)
        val normalizedSystem = activeSystem.trim().uppercase()

        val tiles = mutableListOf<DrawerQuickTile>()
        when (normalizedSystem) {
            "HOTEL" -> {
                if (!isCollabMode) {
                    tiles.add(
                        DrawerQuickTile(tr(R.string.c_mi_pagina_hotel), R.drawable.ic_nav_market_24) {
                            openMarketBusiness()
                        }
                    )
                }
                if (!isCollabMode || collabPrefs.getBoolean("can_view_history", true)) {
                    tiles.add(
                        DrawerQuickTile("Huéspedes", R.drawable.ic_exp_people) {
                            startToolActivity(Intent().setClassName(packageName, "com.gomezmart.feature_hotel.HotelGuestHistoryActivity"))
                        }
                    )
                }
                if (!isCollabMode || collabPrefs.getBoolean("can_manage_failures", true)) {
                    tiles.add(
                        DrawerQuickTile("Mantenimiento", R.drawable.ic_exp_wrench) {
                            startToolActivity(Intent().setClassName(packageName, "com.gomezmart.feature_hotel.HotelMaintenanceActivity"))
                        }
                    )
                }
                if (!isCollabMode || collabPrefs.getBoolean("can_manage_tools", true)) {
                    tiles.add(
                        DrawerQuickTile("Herramientas", R.drawable.ic_apps_24) {
                            startToolActivity(Intent().setClassName(packageName, "com.gomezmart.feature_hotel.HotelToolsActivity"))
                        }
                    )
                }
            }
            "LOANS" -> {
                if (!isCollabMode) {
                    tiles.add(
                        DrawerQuickTile(tr(R.string.c_mi_pagina_web), R.drawable.ic_loans_market_24) {
                            openMarketBusiness()
                        }
                    )
                }
                tiles.add(
                    DrawerQuickTile("Cobranzas", R.drawable.ic_loans_collections_24) {
                        startToolActivity(Intent().setClassName(packageName, "com.gomezmart.feature_loans.LoansCollectionsActivity"))
                    }
                )
                if (!isCollabMode || collabPrefs.getBoolean("can_view_metrics", false)) {
                    tiles.add(
                        DrawerQuickTile("Reportes", R.drawable.ic_pos_history_24) {
                            lastActiveNavIndex = 3
                            navigateToMetricas()
                        }
                    )
                }
                tiles.add(
                    DrawerQuickTile("Clientes", R.drawable.ic_exp_people) {
                        startToolActivity(Intent().setClassName(packageName, "com.gomezmart.feature_loans.LoansClientsActivity"))
                    }
                )
            }
            else -> {
                if (!isCollabMode) {
                    tiles.add(
                        DrawerQuickTile("Mi Tienda Web", R.drawable.ic_nav_market_24) {
                            openMarketBusiness()
                        }
                    )
                }
                tiles.add(
                    DrawerQuickTile("Mi ticketera", R.drawable.ic_exp_receipt) {
                        startToolActivity(Intent(this, EmitirComprobanteActivity::class.java))
                    }
                )
                tiles.add(
                    DrawerQuickTile("Lista Compras", R.drawable.ic_cart_add_24) {
                        startToolActivity(Intent(this, ListaComprasActivity::class.java))
                    }
                )
                tiles.add(
                    DrawerQuickTile("Calculadora", R.drawable.ic_pos_cashbox_24) {
                        startToolActivity(Intent(this, AsignadorDePreciosActivity::class.java))
                    }
                )
                if (!isCollabMode || collabPrefs.getBoolean("can_view_history", true)) {
                    tiles.add(
                        DrawerQuickTile("Historial Ventas", R.drawable.ic_pos_history_24) {
                            startToolActivity(Intent(this, SalesHistoryActivity::class.java))
                        }
                    )
                }
                tiles.add(
                    DrawerQuickTile("Clientes", R.drawable.ic_exp_people) {
                        startToolActivity(Intent(this, CustomersActivity::class.java))
                    }
                )
            }
        }

        grid.removeAllViews()
        grid.columnCount = 2
        drawer.tvDrawerQuickTitle.isVisible = tiles.isNotEmpty()
        grid.isVisible = tiles.isNotEmpty()

        val marginPx = (4f * resources.displayMetrics.density).toInt()
        tiles.forEachIndexed { index, tile ->
            val tileView = layoutInflater.inflate(R.layout.item_drawer_quick_tile, grid, false)
            val ivIcon = tileView.findViewById<ImageView>(R.id.ivDrawerTileIcon)
            val tvLabel = tileView.findViewById<TextView>(R.id.tvDrawerTileLabel)
            val cardTile = tileView.findViewById<View>(R.id.cardDrawerTile) ?: tileView

            ivIcon?.setImageResource(tile.iconRes)
            tvLabel?.text = tile.label
            cardTile.setOnClickListener {
                binding.drawerLayoutMain.closeDrawer(GravityCompat.START)
                tile.onClick()
            }

            val params = android.widget.GridLayout.LayoutParams(
                android.widget.GridLayout.spec(index / 2),
                android.widget.GridLayout.spec(index % 2, 1f)
            ).apply {
                width = 0
                height = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                setMargins(marginPx, marginPx, marginPx, marginPx)
            }
            grid.addView(tileView, params)
        }
    }



    private fun startToolActivity(intent: Intent) { safeStartToolActivity(intent, getEffectiveBusinessType()) }

    fun checkPinAndNavigate(onSuccess: () -> Unit) {
        if (!com.gomezmart.app.util.SecurityPinStore.hasPin(this)) { onSuccess(); return }
        val etPin = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD; hint = tr(R.string.c_escribe_el_pin) }
        AlertDialog.Builder(this).setTitle(tr(R.string.c_acceso_restringido)).setMessage(tr(R.string.c_ingresa_tu_pin)).setView(etPin).setPositiveButton(tr(R.string.c_entrar)) { _, _ -> if (com.gomezmart.app.util.SecurityPinStore.verifyPin(this, etPin.text.toString())) onSuccess() else Toast.makeText(this, tr(R.string.c_pin_incorrecto), Toast.LENGTH_SHORT).show() }.setNegativeButton(tr(R.string.c_cancelar), null).show()
    }

    private fun showLogoutDialog() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_cerrar_sesion))
            .setMessage(tr(R.string.c_deseas_salir))
            .setPositiveButton(tr(R.string.c_salir)) { _, _ ->
                lifecycleScope.launch {
                    SessionManager.signOutCompletely(this@MainActivity, forgetFromAccountSwitcher = true)
                    startActivity(Intent(this@MainActivity, LoginActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                    finish()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun switchToPersonalBusiness() {
        if (requireLoginForGuest(tr(R.string.c_cambiar_de_negocio_en_la_nube))) return
        val user = auth.currentUser ?: return
        lifecycleScope.launch {
            val loading = AlertDialog.Builder(this@MainActivity).setMessage(tr(R.string.c_cambiando)).setCancelable(false).show()
            try {
                val settingsSnap = db.collection("users").document(user.uid).collection("settings").get().await()
                val ownBusinesses = settingsSnap.documents.filter { doc -> doc.id != "business" && (doc.getString("business_name") ?: "").isNotEmpty() }
                withContext(Dispatchers.IO) { AppDatabase.getDatabase(this@MainActivity).systemMaintenanceDao().clearBusinessDataOnly() }
                getSharedPreferences("CollabPermissions", MODE_PRIVATE).edit().clear().apply()
                getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit().putBoolean("is_collaborator_mode", false).remove("collaborator_owner_id").putString("local_data_owner_uid", user.uid).apply()
                com.gomezmart.app.team.TeamAccess.clear(this@MainActivity)
                loading.dismiss()
                if (ownBusinesses.size == 1) { getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit().putString("business_type", ownBusinesses[0].id).apply(); com.gomezmart.app.sync.BusinessRealtimeSyncEngine.ensureStarted(this@MainActivity); startSyncService(); updateMenuForBusinessType(); navigateToInicio(); SyncManager(this@MainActivity).scheduleOfflineSync() }
                else if (ownBusinesses.size > 1) { val intent = Intent(this@MainActivity, MyBusinessesActivity::class.java); intent.putExtra("OWN_ONLY_MODE", true); intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK; startActivity(intent); finish() }
                else { startActivity(Intent(this@MainActivity, BusinessSelectionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)); finish() }
            } catch (e: Exception) { loading.dismiss() }
        }
    }

    private fun showCollaborationsDialog() {
        if (requireLoginForGuest(tr(R.string.c_ver_colaboraciones))) return
        val uid = auth.currentUser?.uid ?: return
        lifecycleScope.launch {
            val list = com.gomezmart.app.team.TeamRepository.loadMyMemberships(db, uid)
            if (list.isEmpty()) { Toast.makeText(this@MainActivity, tr(R.string.c_aun_no_colaboras_en_ningun_equipo), Toast.LENGTH_SHORT).show(); return@launch }
            val items = list.map { "${it.businessName} (${it.roleLabel})" }.toTypedArray()
            AlertDialog.Builder(this@MainActivity).setTitle(tr(R.string.c_tus_colaboraciones))
                .setItems(items) { _, which -> val m = list[which]; switchToCollaborativeEnvironment(m.ownerUid, m.businessType, m.businessName) }
                .setNegativeButton(tr(R.string.c_cancelar), null).show()
        }
    }

    private fun switchToCollaborativeEnvironment(ownerId: String, businessType: String, name: String? = null) {
        if (isGuestUser() || ownerId.isBlank()) return
        lifecycleScope.launch {
            getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit().apply { putBoolean("is_collaborator_mode", true); putString("collaborator_owner_id", ownerId); putString("business_type", businessType); apply() }
            if (!com.gomezmart.app.team.TeamAccess.prepare(this@MainActivity, db, ownerId)) {
                getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit().putBoolean("is_collaborator_mode", false).remove("collaborator_owner_id").apply()
                Toast.makeText(this@MainActivity, tr(R.string.c_ya_no_tienes_acceso_a_ese), Toast.LENGTH_LONG).show()
                return@launch
            }
            com.gomezmart.app.team.TeamAccess.ensureLocalDataBelongsTo(this@MainActivity, ownerId, enteringTeam = true)
            if (name != null) getSharedPreferences("CollabPermissions", MODE_PRIVATE).edit().putString("collab_business_name", name).apply()
            com.gomezmart.app.sync.BusinessRealtimeSyncEngine.ensureStarted(this@MainActivity)
            startSyncService(); updateMenuForBusinessType(); navigateToInicio(); SyncManager(this@MainActivity).scheduleOfflineSync()
        }
    }

    private var isCourtesyReceiverRegistered = false
    private val courtesyReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshActiveSystemPlanStatus()
        }
    }

    private fun refreshActiveSystemPlanStatus() {
        supportFragmentManager.fragments.forEach { frag ->
            when (frag) {
                is HomeFragment -> frag.refreshPlanStatus()
                is HotelHomeFragment -> frag.refreshPlanStatus()
                is LoansHomeFragment -> frag.refreshPlanStatus()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!isCourtesyReceiverRegistered) {
            try {
                ContextCompat.registerReceiver(
                    this,
                    courtesyReceiver,
                    android.content.IntentFilter(com.gomezmart.app.util.CourtesyExperienceManager.ACTION_COURTESY_GRANTED),
                    ContextCompat.RECEIVER_NOT_EXPORTED
                )
                isCourtesyReceiverRegistered = true
            } catch (_: Exception) {}
        }

        lifecycleScope.launch {
            try {
                // Retardo de seguridad para dispositivos con GMS inestable (Honor/Huawei)
                delay(2500)
                // Si la pantalla ya pasó por onStop durante la espera, no se abren listeners que nadie
                // cerraría (quedaban huérfanos y se duplicaban en el siguiente onStart).
                if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) return@launch
                
                // Activar sincronización en segundo plano
                startSyncService()
                
                // ASEGURAR IDENTIDAD: Registrarse en el buscador global al iniciar
                updatePublicIdentity()
                
                checkCollaboratorAccess()
                startCloudSyncListeners()
            } catch (e: Exception) {
                Log.e("MainActivity", "Error starting background services: ${e.message}")
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (isCourtesyReceiverRegistered) {
            try {
                unregisterReceiver(courtesyReceiver)
            } catch (_: Exception) {}
            isCourtesyReceiverRegistered = false
        }
        if (this::binding.isInitialized && binding.drawerLayoutMain.isDrawerOpen(GravityCompat.START)) {
            binding.drawerLayoutMain.closeDrawer(GravityCompat.START, false)
        }
        // Ya NO detenemos los escuchadores al salir, para que lleguen notificaciones en segundo plano
        
        // Limpiar escuchadores de la actividad para evitar fugas
        registrations.forEach { it.remove() }
        registrations.clear()
    }

    override fun onDestroy() {
        super.onDestroy()
        // Ya no detenemos el servicio para que siga notificando
    }

    private fun schedulePeriodicSync() {
        if (isGuestUser()) {
            try {
                WorkManager.getInstance(this).cancelUniqueWork("periodic_sync")
            } catch (e: Exception) {}
            return
        }
        // IMPORTANTE: Sin constraint de red el trabajo se ejecutaba cada 15 min
        // aunque no hubiera conexión, fallando ~40 escrituras y agotando la
        // batería y los datos móviles. Ahora solo corre con red disponible.
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .setRequiresBatteryNotLow(true)
            .build()

        val syncRequest = PeriodicWorkRequestBuilder<SyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()

        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            "periodic_sync",
            ExistingPeriodicWorkPolicy.KEEP,
            syncRequest
        )
    }
    fun startInteractiveTutorial() { showTutorialDialog() }
    fun startDirectScanner() {
        val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_ALL_FORMATS)
            .enableAutoZoom()
            .build()

        com.gomezmart.app.util.CodeScannerHelper.startScan(this, options)
            .addOnSuccessListener { barcode ->
                val code = barcode.rawValue?.trim().orEmpty()
                if (code.isNotEmpty()) {
                    val intent = Intent(this, VentasActivity::class.java).apply {
                        putExtra("EXTRA_SCANNED_CODE", code)
                    }
                    startActivityWithFade(intent)
                }
            }
    }

    fun manualSync() { SyncManager(this).scheduleOfflineSync() }
    private fun showTutorialDialog() { currentTutorialStep = 0; showNextTutorialStep() }
    private fun showNextTutorialStep() { if (currentTutorialStep < tutorialSteps.size) { val step = tutorialSteps[currentTutorialStep]; AlertDialog.Builder(this, R.style.Theme_Gomezmart_Dialog).setTitle(step.first).setMessage(step.second).setCancelable(false).setPositiveButton(if (currentTutorialStep == tutorialSteps.size - 1) "Empezar" else "Siguiente") { _, _ -> currentTutorialStep++; showNextTutorialStep() }.create().show() } }

    private fun checkAndShowGuestSystemWelcome() {
        if (isUninstalledDialogShowing || isWelcomeDialogShowing) return
        val currentType = getEffectiveBusinessType()
        val module = when (currentType) {
            "HOTEL" -> com.gomezmart.app.utils.DynamicFeatureModule.HOTEL
            "LOANS" -> com.gomezmart.app.utils.DynamicFeatureModule.LOANS
            else -> com.gomezmart.app.utils.DynamicFeatureModule.PRODUCTS
        }
        if (!dynamicModuleManager.isModuleInstalled(module)) return

        val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val flagKey = "has_shown_guest_system_welcome_$currentType"
        val justInstalledKey = "just_installed_module_$currentType"
        val hasShown = prefs.getBoolean(flagKey, false)
        val justInstalled = prefs.getBoolean(justInstalledKey, false)

        if (!hasShown || justInstalled) {
            isWelcomeDialogShowing = true
            prefs.edit()
                .putBoolean(flagKey, true)
                .putBoolean(justInstalledKey, false)
                .putBoolean("just_installed_module", false)
                .apply()

            binding.btnNavMarket.visibility = View.VISIBLE
            highlightInterfazButton()

            val dialogView = layoutInflater.inflate(R.layout.dialog_guest_system_welcome, null)
            val dialog = AlertDialog.Builder(this, R.style.Theme_Gomezmart_Dialog)
                .setView(dialogView)
                .setCancelable(false)
                .create()

            dialog.setOnDismissListener {
                isWelcomeDialogShowing = false
            }

            val btnOk = dialogView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnGuestWelcomeOk)
            btnOk?.setOnClickListener {
                dialog.dismiss()
                highlightInterfazButton()
            }

            dialog.show()
        }
    }

    private fun highlightInterfazButton() {
        binding.btnNavMarket.visibility = View.VISIBLE
        binding.btnNavMarket.post {
            val scaleX = ObjectAnimator.ofFloat(binding.btnNavMarket, "scaleX", 1f, 1.35f, 1f, 1.35f, 1f)
            val scaleY = ObjectAnimator.ofFloat(binding.btnNavMarket, "scaleY", 1f, 1.35f, 1f, 1.35f, 1f)
            AnimatorSet().apply {
                playTogether(scaleX, scaleY)
                duration = 1400
                start()
            }
        }
    }

}
