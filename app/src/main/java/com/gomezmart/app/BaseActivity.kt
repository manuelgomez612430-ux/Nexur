package com.gomezmart.app

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.os.LocaleList
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.textfield.TextInputEditText
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.data.CartManager
import com.gomezmart.app.util.FloatingCartHelper
import com.gomezmart.app.util.SpanishInputHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import com.gomezmart.app.util.tr

open class BaseActivity : AppCompatActivity() {

    private var accountBanListener: com.google.firebase.firestore.ListenerRegistration? = null
    private var isAccountBanDialogShowing: Boolean = false

    private val globalFocusListener = ViewTreeObserver.OnGlobalFocusChangeListener { _, newFocus ->
        if (newFocus is EditText) {
            SpanishInputHelper.configureEditText(newFocus, attachInlineBarIfPossible = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        try {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
            delegate.localNightMode = AppCompatDelegate.MODE_NIGHT_NO
        } catch (_: Exception) {}
        try {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        } catch (_: Exception) {}
        try {
            enableEdgeToEdge()
        } catch (e: Exception) {
            // Ignorar si el motor MIUI/HyperOS o la versión del sistema no soporta Edge-to-Edge
        }
        super.onCreate(savedInstanceState)
        try {
            window?.decorView?.viewTreeObserver?.addOnGlobalFocusChangeListener(globalFocusListener)
        } catch (_: Exception) {}
    }

    override fun onDestroy() {
        try {
            window?.decorView?.viewTreeObserver?.removeOnGlobalFocusChangeListener(globalFocusListener)
        } catch (_: Exception) {}
        try {
            com.gomezmart.app.util.NexiFloatingCompanionHelper.hide(this)
        } catch (_: Exception) {}
        try {
            FloatingCartHelper.releaseIfOwnedBy(this)
        } catch (_: Exception) {}
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val focusedEditText = currentFocus as? EditText
        if (focusedEditText != null && SpanishInputHelper.dispatchActivityOrDialogKeyEvent(focusedEditText, event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        try {
            SpanishInputHelper.hookAllOpenWindows()
            window?.decorView?.postDelayed({
                try {
                    SpanishInputHelper.hookAllOpenWindows()
                } catch (_: Exception) {}
            }, 80)
        } catch (_: Exception) {}
    }

    private var chosenLocale: Locale? = null

    override fun attachBaseContext(newBase: Context?) {
        if (newBase == null) {
            super.attachBaseContext(null)
            return
        }
        val contextToAttach = try {
            // Idioma elegido por el usuario (Español por defecto). Ver AppLanguage.
            val esLocale = com.gomezmart.app.util.AppLanguage.locale(newBase)
            chosenLocale = esLocale
            Locale.setDefault(esLocale)
            val config = Configuration(newBase.resources.configuration)
            // Letra del sistema limitada (0.85–1.15), sin el "Tamaño de pantalla" agrandado y con el ancho
            // mínimo de diseño en teléfonos angostos, para que nada se descuadre (ver DisplayScaleGuard).
            com.gomezmart.app.util.DisplayScaleGuard.normalize(
                config,
                com.gomezmart.app.util.DisplayScaleGuard.deviceStableDensity()
            )
            config.setLocale(esLocale)
            config.setLocales(LocaleList(esLocale, Locale.forLanguageTag(esLocale.language)))
            newBase.createConfigurationContext(config)
        } catch (e: Exception) {
            newBase
        }
        super.attachBaseContext(contextToAttach)
        try {
            com.google.android.play.core.splitcompat.SplitCompat.installActivity(this)
        } catch (_: Exception) {}
    }

    // Asegurar que si la configuración cambia dinámicamente, se mantenga el bloqueo
    override fun applyOverrideConfiguration(overrideConfiguration: Configuration?) {
        if (overrideConfiguration != null) {
            com.gomezmart.app.util.DisplayScaleGuard.normalize(
                overrideConfiguration,
                com.gomezmart.app.util.DisplayScaleGuard.deviceStableDensity()
            )
            // Puede llamarse antes de tener contexto base: usar el idioma ya leído en attachBaseContext.
            val esLocale = chosenLocale ?: SpanishInputHelper.getSpanishLocale()
            overrideConfiguration.setLocale(esLocale)
            overrideConfiguration.setLocales(LocaleList(esLocale, Locale.forLanguageTag(esLocale.language)))
        }
        super.applyOverrideConfiguration(overrideConfiguration)
    }

    override fun onStart() {
        super.onStart()
        if (shouldShowNexiHotelCompanion()) {
            com.gomezmart.app.util.NexiFloatingCompanionHelper.show(this)
        }
        startAccountBanGuardListener()
        if (shouldEnforceAccountBanGuard()) {
            com.gomezmart.app.util.AppRemoteConfigGuard.attach(this)
        }
        updateCrashlyticsUserContext()
    }

    override fun onStop() {
        stopAccountBanGuardListener()
        com.gomezmart.app.util.AppRemoteConfigGuard.detach(this)
        super.onStop()
    }

    private fun updateCrashlyticsUserContext() {
        try {
            val crashlytics = com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
            val user = try { FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
            val guest = isGuestUser() || user == null || user.isAnonymous
            crashlytics.setUserId(if (guest) "guest" else user.uid)
            crashlytics.setCustomKey("is_guest", guest)
            // Tipo de cuenta (BUYER / SELLER / COLLABORATOR / GUEST): ayuda a separar fallos por módulo. Sin PII.
            val role = if (guest) "GUEST" else
                getSharedPreferences("AppPrefs", MODE_PRIVATE).getString("user_role", null)?.takeIf { it.isNotBlank() } ?: "UNKNOWN"
            crashlytics.setCustomKey("user_role", role)
            crashlytics.setCustomKey("current_screen", this::class.java.simpleName)
        } catch (_: Exception) {}
    }

    private fun shouldEnforceAccountBanGuard(): Boolean {
        val name = this::class.java.simpleName
        return name != "LoginActivity" && name != "RegisterActivity" && name != "SplashActivity"
    }

    private fun startAccountBanGuardListener() {
        stopAccountBanGuardListener()
        if (!shouldEnforceAccountBanGuard() || isGuestUser()) return
        val user = try { FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null } ?: return
        if (user.isAnonymous) return

        accountBanListener = FirebaseFirestore.getInstance()
            .collection("users")
            .document(user.uid)
            .addSnapshotListener { snapshot, _ ->
                if (isFinishing || isDestroyed || isAccountBanDialogShowing) return@addSnapshotListener
                if (com.gomezmart.app.util.ModerationReportHelper.isDocBanned(snapshot)) {
                    val reason = com.gomezmart.app.util.ModerationReportHelper.getBanReason(snapshot)
                    handleAccountSuspendedForceLogout(reason)
                    return@addSnapshotListener
                }
                val accountStatus = snapshot?.getString("accountStatus")?.trim()?.uppercase(Locale.ROOT).orEmpty()
                if (accountStatus == "MERGED" || accountStatus == "DELETED") {
                    handleAccountMergedOrDeletedForceLogout(accountStatus)
                    return@addSnapshotListener
                }
                // Sincroniza cortesías manuales y revocaciones de verificación del Panel Web SuperAdmin en vivo
                com.gomezmart.app.util.BillingManager.syncFromUserDocument(this, snapshot)
                if (this is MainActivity || this is BuyerHomeActivity) {
                    com.gomezmart.app.util.CourtesyExperienceManager.onCourtesySynced(this)
                }
                // Señal ligera (cada 6h) de cuenta real activa hacia el motor de auditoría web
                if (snapshot != null && snapshot.exists()) {
                    com.gomezmart.app.util.UserProfileSyncHelper.recordAppSessionHeartbeatIfNeeded(
                        context = applicationContext,
                        db = FirebaseFirestore.getInstance(),
                        user = user
                    )
                }
            }
    }

    private fun stopAccountBanGuardListener() {
        accountBanListener?.remove()
        accountBanListener = null
    }

    private fun handleAccountMergedOrDeletedForceLogout(accountStatus: String) {
        if (isFinishing || isDestroyed || isAccountBanDialogShowing) return
        isAccountBanDialogShowing = true
        stopAccountBanGuardListener()

        val title = if (accountStatus == "MERGED") "🔄 Cuenta consolidada" else "ℹ️ Sesión finalizada"
        val message = if (accountStatus == "MERGED") {
            "Esta cuenta duplicada fue consolidada con tu cuenta principal para mantener tus datos organizados. Inicia sesión nuevamente con tu cuenta principal."
        } else {
            "Esta cuenta ya no se encuentra activa en GoMezMart. Inicia sesión con tu cuenta vigente."
        }

        val appCtx = applicationContext
        lifecycleScope.launch {
            try {
                com.gomezmart.app.util.SessionManager.signOutCompletely(appCtx)
            } catch (_: Exception) {
                try { FirebaseAuth.getInstance().signOut() } catch (_: Exception) {}
            }
        }
        getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
            .putBoolean("is_guest", false)
            .remove("user_role")
            .apply()

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(tr(R.string.c_entendido)) { _, _ ->
                isAccountBanDialogShowing = false
                lifecycleScope.launch {
                    try {
                        com.gomezmart.app.util.SessionManager.signOutCompletely(appCtx)
                    } catch (_: Exception) {}
                    val intent = Intent(this@BaseActivity, LoginActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    }
                    startActivity(intent)
                    finish()
                }
            }
            .show()
    }

    private fun handleAccountSuspendedForceLogout(reason: String) {
        if (isFinishing || isDestroyed || isAccountBanDialogShowing) return
        isAccountBanDialogShowing = true
        stopAccountBanGuardListener()

        val message = if (reason.isNotBlank()) {
            "Tu cuenta de GoMezMart fue suspendida por moderación.\n\nMotivo: $reason"
        } else {
            "Tu cuenta de GoMezMart fue suspendida temporalmente por incumplir las normas de la comunidad."
        }

        val appCtx = applicationContext
        lifecycleScope.launch {
            try {
                com.gomezmart.app.util.SessionManager.signOutCompletely(appCtx)
            } catch (_: Exception) {
                try { FirebaseAuth.getInstance().signOut() } catch (_: Exception) {}
            }
        }
        getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
            .putBoolean("is_guest", false)
            .remove("user_role")
            .apply()

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_cuenta_suspendida))
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(tr(R.string.c_entendido)) { _, _ ->
                isAccountBanDialogShowing = false
                lifecycleScope.launch {
                    try {
                        com.gomezmart.app.util.SessionManager.signOutCompletely(appCtx)
                    } catch (_: Exception) {}
                    val intent = Intent(this@BaseActivity, LoginActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    }
                    startActivity(intent)
                    finish()
                }
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
        // Íconos de la barra de estado según el fondo real de la pantalla (cabeceras moradas → íconos claros,
        // fondos claros → íconos oscuros). Antes dependía de cada pantalla y muchas quedaban sin contraste.
        try {
            findViewById<View>(android.R.id.content)?.let {
                com.gomezmart.app.util.StatusBarAppearance.syncWithContent(window, it)
            }
        } catch (_: Exception) {}
        if (shouldShowFloatingCart()) {
            FloatingCartHelper.show(this)
        } else {
            FloatingCartHelper.hide()
        }

        if (shouldShowNexiHotelCompanion()) {
            com.gomezmart.app.util.NexiFloatingCompanionHelper.show(this)
        } else {
            com.gomezmart.app.util.NexiFloatingCompanionHelper.hide(this)
        }

        try {
            SpanishInputHelper.configureAllEditTextsInTree(window?.decorView)
        } catch (_: Exception) {}
        com.gomezmart.app.network.FcmHelper.initUserFcm(this)
        com.gomezmart.app.sync.BusinessRealtimeSyncEngine.onActivityResumed(this)
        com.gomezmart.app.util.AppUpdateCoordinator.onActivityResumed(this)
    }

    override fun onPause() {
        com.gomezmart.app.util.AppUpdateCoordinator.onActivityPaused(this)
        super.onPause()
        CartManager.save(this)
    }

    open fun shouldShowNexiHotelCompanion(): Boolean {
        val name = this::class.java.simpleName
        
        // 1. Exclusión total de Mercado, configuración/cuenta, perfil, onboarding, login, chats y utilidades
        val excludedActivities = setOf(
            "MainActivity",
            "ChatActivity",
            "AiChatActivity",
            "MailboxActivity",
            "MessageDetailActivity",
            "LoginActivity",
            "RegisterActivity",
            "SplashActivity",
            "WelcomeRoleActivity",
            "BusinessSelectionActivity",
            "DownloadedModulesActivity",
            "AccountSettingsActivity",
            "NotificationSettingsActivity",
            "SettingsActivity",
            "SystemSettingsActivity",
            "DeleteDataOrAccountActivity",
            "EditProfileActivity",
            "ProfileSetupActivity",
            "CollabAccountActivity",
            "MyBusinessesActivity",
            "TutorialActivity",
            "InstruccionesActivity",
            "FutureVisionActivity",
            "PdfViewerActivity",
            "AddLocationActivity",
            "ManageLocationsActivity",
            "BusinessMapSelectorActivity",
            "OrderTrackingActivity",
            "OrderTrackingFullscreenActivity",
            "StoreEditorActivity",
            "LoanStoreEditorActivity",
            "BuyerHomeActivity",
            "ProductDetailActivity",
            "StoreProfileActivity",
            "LoanStoreProfileActivity",
            "BuyerFavoritesActivity",
            "ViewedHistoryActivity",
            "CartCheckoutActivity",
            "SearchUsersActivity",
            "HotelManageTeamActivity",
            "HotelBookingRequestActivity"
        )
        if (excludedActivities.contains(name) ||
            name.contains("Settings", ignoreCase = true) ||
            name.contains("MapEditor", ignoreCase = true) ||
            name.contains("Graph", ignoreCase = true) ||
            name.contains("Buyer", ignoreCase = true) ||
            name.contains("Market", ignoreCase = true) ||
            name.contains("SearchUsers", ignoreCase = true) ||
            name.contains("Scanner", ignoreCase = true)
        ) {
            return false
        }

        val appPrefs = getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val bizPrefs = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)

        // 2. Exclusión cuando el usuario está en la interfaz de Comprador / Mercado en Línea
        val lastInterface = appPrefs.getString("last_active_interface", "BUSINESS")
        if (lastInterface.equals("BUYER", ignoreCase = true)) {
            return false
        }

        val bType = bizPrefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        val isBusinessSupported = bType == "HOTEL" || bType == "LOANS" || bType == "PRODUCTS" || bType == "SERVICES"
        val isEnabled = appPrefs.getBoolean("hotel_nexi_companion_enabled", true)
        val isRemotelyEnabled = com.gomezmart.app.util.AppRemoteConfigGuard.isNexiEnabledForSystem(this, bType)
        return isBusinessSupported && isEnabled && isRemotelyEnabled
    }

    open fun shouldShowFloatingCart(): Boolean {
        val name = this::class.java.simpleName
        // Whitelist: El carrito flotante solo debe mostrarse en pantallas de navegación/compras del comprador
        val buyerShoppingActivities = listOf(
            "BuyerHomeActivity",
            "ProductDetailActivity",
            "StoreProfileActivity",
            "LoanStoreProfileActivity",
            "BuyerFavoritesActivity",
            "ViewedHistoryActivity"
        )
        return buyerShoppingActivities.contains(name)
    }

    /**
     * Aplica relleno (padding) dinámico para evitar que la UI sea tapada por barras del sistema o recortes de pantalla (notch/cutout).
     */
    fun applyWindowInsets(
        view: View,
        applyTop: Boolean = true,
        applyBottom: Boolean = true,
        applyHorizontal: Boolean = false
    ) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val systemBarsAndCutout = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

            val initialTop = v.getTag(R.id.tag_initial_padding_top) as? Int ?: v.paddingTop.also { v.setTag(R.id.tag_initial_padding_top, it) }
            val initialBottom = v.getTag(R.id.tag_initial_padding_bottom) as? Int ?: v.paddingBottom.also { v.setTag(R.id.tag_initial_padding_bottom, it) }
            val initialLeft = v.getTag(R.id.tag_initial_padding_left) as? Int ?: v.paddingLeft.also { v.setTag(R.id.tag_initial_padding_left, it) }
            val initialRight = v.getTag(R.id.tag_initial_padding_right) as? Int ?: v.paddingRight.also { v.setTag(R.id.tag_initial_padding_right, it) }

            val safeTop = if (applyTop) initialTop + systemBarsAndCutout.top else initialTop
            val safeBottom = if (applyBottom) initialBottom + kotlin.math.max(systemBarsAndCutout.bottom, ime.bottom) else initialBottom
            val safeLeft = if (applyHorizontal) initialLeft + systemBarsAndCutout.left else initialLeft
            val safeRight = if (applyHorizontal) initialRight + systemBarsAndCutout.right else initialRight

            if (v.paddingLeft != safeLeft || v.paddingTop != safeTop || v.paddingRight != safeRight || v.paddingBottom != safeBottom) {
                v.setPadding(safeLeft, safeTop, safeRight, safeBottom)
            }
            insets
        }
        requestInsetsWhenAttached(view)
    }

    /**
     * Aplica márgenes dinámicos para mover elementos enteros lejos de las barras del sistema o recortes de pantalla.
     */
    fun applyWindowInsetsMargins(
        view: View,
        applyTop: Boolean = true,
        applyBottom: Boolean = true,
        applyHorizontal: Boolean = false
    ) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val systemBarsAndCutout = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val params = v.layoutParams as? ViewGroup.MarginLayoutParams ?: return@setOnApplyWindowInsetsListener insets

            val initialTop = v.getTag(R.id.tag_initial_margin_top) as? Int ?: params.topMargin.also { v.setTag(R.id.tag_initial_margin_top, it) }
            val initialBottom = v.getTag(R.id.tag_initial_margin_bottom) as? Int ?: params.bottomMargin.also { v.setTag(R.id.tag_initial_margin_bottom, it) }
            val initialLeft = v.getTag(R.id.tag_initial_margin_left) as? Int ?: params.leftMargin.also { v.setTag(R.id.tag_initial_margin_left, it) }
            val initialRight = v.getTag(R.id.tag_initial_margin_right) as? Int ?: params.rightMargin.also { v.setTag(R.id.tag_initial_margin_right, it) }

            val targetTop = if (applyTop) initialTop + systemBarsAndCutout.top else initialTop
            val targetBottom = if (applyBottom) initialBottom + kotlin.math.max(systemBarsAndCutout.bottom, ime.bottom) else initialBottom
            val targetLeft = if (applyHorizontal) initialLeft + systemBarsAndCutout.left else initialLeft
            val targetRight = if (applyHorizontal) initialRight + systemBarsAndCutout.right else initialRight

            if (params.topMargin != targetTop || params.bottomMargin != targetBottom || params.leftMargin != targetLeft || params.rightMargin != targetRight) {
                params.topMargin = targetTop
                params.bottomMargin = targetBottom
                params.leftMargin = targetLeft
                params.rightMargin = targetRight
                if (v.isInLayout) {
                    v.post { if (v.isAttachedToWindow) v.layoutParams = params }
                } else {
                    v.layoutParams = params
                }
            }
            insets
        }
        requestInsetsWhenAttached(view)
    }

    /**
     * Ajusta la altura de una vista sumándole el tamaño de las barras del sistema y recortes de pantalla.
     * Útil para fondos de cabecera.
     */
    fun applyWindowInsetsHeight(view: View, applyTop: Boolean = true, applyBottom: Boolean = false) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val systemBarsAndCutout = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val params = v.layoutParams

            val initialHeight = v.getTag(R.id.tag_initial_height) as? Int ?: params.height.also { v.setTag(R.id.tag_initial_height, it) }

            var extra = 0
            if (applyTop) extra += systemBarsAndCutout.top
            if (applyBottom) extra += systemBarsAndCutout.bottom

            val targetHeight = if (initialHeight > 0) initialHeight + extra else params.height

            if (params.height != targetHeight) {
                params.height = targetHeight
                if (v.isInLayout) {
                    v.post { if (v.isAttachedToWindow) v.layoutParams = params }
                } else {
                    v.layoutParams = params
                }
            }
            insets
        }
        requestInsetsWhenAttached(view)
    }

    private fun requestInsetsWhenAttached(view: View) {
        if (view.isAttachedToWindow) {
            ViewCompat.requestApplyInsets(view)
        } else {
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    v.removeOnAttachStateChangeListener(this)
                    ViewCompat.requestApplyInsets(v)
                }
                override fun onViewDetachedFromWindow(v: View) = Unit
            })
        }
    }

    /**
     * Inicia una actividad con un efecto de desvanecimiento suave sin parpadeo de fondo.
     */
    fun startActivityWithFade(intent: Intent) {
        startActivity(intent)
        overridePendingTransition(R.anim.fade_in, R.anim.stay)
    }

    private var reportImageUri: android.net.Uri? = null
    private var reportDialogView: View? = null

    private val reportImageLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        val uri = uri ?: return@registerForActivityResult
        reportImageUri = uri
        val view = reportDialogView ?: return@registerForActivityResult
        val previewContainer = view.findViewById<View>(R.id.cardReportPhotoPreviewContainer) ?: return@registerForActivityResult
        val ivPreview = view.findViewById<android.widget.ImageView>(R.id.ivReportPhotoPreview) ?: return@registerForActivityResult
        previewContainer.visibility = View.VISIBLE
        try {
            com.bumptech.glide.Glide.with(this).load(uri).centerCrop().into(ivPreview)
        } catch (e: Exception) { }
    }

    /**
     * Muestra el bottom sheet unificado de reporte de errores / sugerencias.
     * Envía directamente a Firestore (`error_reports`) con captura opcional en Supabase Storage
     * para ser atendido en tiempo real desde el Panel de Administración Web.
     */
    fun showReportErrorDialog(activity: androidx.fragment.app.FragmentActivity) {
        reportImageUri = null
        val bottomSheet = BottomSheetDialog(activity)
        val view = activity.layoutInflater.inflate(R.layout.dialog_report_error, null)
        reportDialogView = view
        bottomSheet.setContentView(view)

        val etDesc = view.findViewById<TextInputEditText>(R.id.etReportDescription)
        val chipBug = view.findViewById<Chip>(R.id.chipReportBug)
        val chipSuggestion = view.findViewById<Chip>(R.id.chipReportSuggestion)
        val btnAttach = view.findViewById<MaterialButton>(R.id.btnAttachReportPhoto)
        val btnRemove = view.findViewById<View>(R.id.btnRemoveReportPhoto)
        val previewContainer = view.findViewById<View>(R.id.cardReportPhotoPreviewContainer)
        val btnSend = view.findViewById<MaterialButton>(R.id.btnSendReport)
        val progressSend = view.findViewById<View>(R.id.progressSendReport)
        val btnCancel = view.findViewById<View>(R.id.btnCancelReport)

        btnAttach?.setOnClickListener {
            reportImageLauncher.launch("image/*")
        }

        btnRemove?.setOnClickListener {
            reportImageUri = null
            previewContainer?.visibility = View.GONE
        }

        btnCancel?.setOnClickListener { bottomSheet.dismiss() }

        btnSend?.setOnClickListener {
            val desc = etDesc?.text.toString().trim()
            if (desc.isEmpty()) {
                Toast.makeText(activity, tr(R.string.c_escribe_los_detalles_del_reporte), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val (categoryCode, categoryLabel) = when {
                chipBug?.isChecked == true -> "BUG" to "🐛 Error / Fallo"
                chipSuggestion?.isChecked == true -> "SUGGESTION" to "💡 Sugerencia"
                else -> "QUESTION" to "❓ Consulta"
            }

            val imageUri = reportImageUri
            btnSend.isEnabled = false
            btnSend.text = ""
            btnCancel?.isEnabled = false
            btnAttach?.isEnabled = false
            progressSend?.visibility = View.VISIBLE

            submitErrorReportToCloud(
                activity = activity,
                categoryCode = categoryCode,
                categoryLabel = categoryLabel,
                description = desc,
                imageUri = imageUri,
                onSuccess = {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        com.gomezmart.app.util.NexiSoundManager.playSuccess(activity)
                        bottomSheet.dismiss()
                        reportDialogView = null
                        Toast.makeText(
                            activity,
                            tr(R.string.c_reporte_enviado_a_soporte_correctamente),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                },
                onError = {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        progressSend?.visibility = View.GONE
                        btnSend.isEnabled = true
                        btnSend.text = tr(R.string.c_enviar_reporte_a_soporte)
                        btnCancel?.isEnabled = true
                        btnAttach?.isEnabled = true
                        Toast.makeText(
                            activity,
                            tr(R.string.c_no_se_pudo_enviar_el_reporte),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            )
        }

        bottomSheet.setOnDismissListener { reportDialogView = null }
        bottomSheet.show()
    }

    private fun submitErrorReportToCloud(
        activity: androidx.fragment.app.FragmentActivity,
        categoryCode: String,
        categoryLabel: String,
        description: String,
        imageUri: android.net.Uri?,
        onSuccess: () -> Unit,
        onError: () -> Unit
    ) {
        val currentUser = FirebaseAuth.getInstance().currentUser
        val isGuest = isGuestUser()
        val uid = if (isGuest) "guest" else (currentUser?.uid ?: "anonymous")
        val prefs = activity.getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val userName = if (isGuest) {
            "Invitado"
        } else {
            prefs.getString("user_full_name", currentUser?.displayName ?: "Usuario") ?: "Usuario"
        }
        val userEmail = if (isGuest) {
            ""
        } else {
            prefs.getString("user_email", currentUser?.email ?: "") ?: ""
        }
        val userPhone = if (isGuest) "" else (prefs.getString("user_phone", "") ?: "")

        val appVersion = try {
            val pInfo = activity.packageManager.getPackageInfo(activity.packageName, 0)
            val vCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pInfo.longVersionCode else @Suppress("DEPRECATION") pInfo.versionCode.toLong()
            "${pInfo.versionName ?: "1.0"} ($vCode)"
        } catch (_: Exception) {
            "desconocida"
        }

        val docRef = FirebaseFirestore.getInstance()
            .collection(com.gomezmart.app.util.ModerationReportHelper.COLLECTION_ERROR_REPORTS)
            .document()

        activity.lifecycleScope.launch(Dispatchers.IO) {
            var screenshotUrl = ""
            if (imageUri != null) {
                try {
                    val tempFile = java.io.File(activity.cacheDir, "error_report_${System.currentTimeMillis()}.jpg")
                    activity.contentResolver.openInputStream(imageUri)?.use { input ->
                        tempFile.outputStream().use { output -> input.copyTo(output) }
                    }
                    if (tempFile.exists() && tempFile.length() > 0L) {
                        // reports/{uid}/errors/...: el uid como segundo segmento (políticas de Storage por dueño).
                        val storagePath = "reports/$uid/errors/${System.currentTimeMillis()}.jpg"
                        screenshotUrl = com.gomezmart.app.network.SupabaseManager.uploadImage(
                            bucket = com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET,
                            path = storagePath,
                            file = tempFile
                        ).orEmpty()
                    }
                    tempFile.delete()
                } catch (_: Exception) {
                    // Continuar guardando el reporte aunque la subida de imagen falle
                }
            }

            val reportMap = hashMapOf<String, Any>(
                "reportId" to docRef.id,
                "uid" to uid,
                "isGuest" to isGuest,
                "categoryCode" to categoryCode,
                "category" to categoryLabel,
                "userName" to userName,
                "userEmail" to userEmail,
                "userPhone" to userPhone,
                "description" to description,
                "screenshotUrl" to screenshotUrl,
                "device" to "${Build.MANUFACTURER} ${Build.MODEL}",
                "androidVersion" to "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})",
                "appVersion" to appVersion,
                "screenName" to activity.javaClass.simpleName,
                "status" to "OPEN",
                "adminReply" to "",
                "timestamp" to System.currentTimeMillis(),
                "createdAt" to com.google.firebase.firestore.FieldValue.serverTimestamp()
            )

            withContext(Dispatchers.Main) {
                docRef.set(reportMap)
                    .addOnSuccessListener { onSuccess() }
                    .addOnFailureListener { onError() }
            }
        }
    }

    @Suppress("unused")
    fun sendReportViaEmail(activity: androidx.fragment.app.FragmentActivity, category: String, description: String, imageUri: android.net.Uri? = null) {
        submitErrorReportToCloud(
            activity = activity,
            categoryCode = "BUG",
            categoryLabel = category,
            description = description,
            imageUri = imageUri,
            onSuccess = {
                Toast.makeText(activity, tr(R.string.c_reporte_enviado_a_soporte_correctamente), Toast.LENGTH_LONG).show()
            },
            onError = {
                Toast.makeText(activity, tr(R.string.c_no_se_pudo_enviar_el_reporte_2), Toast.LENGTH_SHORT).show()
            }
        )
    }

    /**
     * Comprueba si el usuario actual es un invitado
     */
    fun isGuestUser(): Boolean {
        val user = try { FirebaseAuth.getInstance().currentUser } catch (e: Exception) { null }
        val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        
        // Si hay una cuenta real iniciada, definitivamente NO es invitado
        if (user != null && !user.isAnonymous) {
            if (prefs.getBoolean("is_guest", false)) {
                prefs.edit().putBoolean("is_guest", false).apply()
            }
            return false
        }
        
        // Es invitado si activó la opción "is_guest" previamente
        return prefs.getBoolean("is_guest", false)
    }

    /**
     * Muestra un diálogo bloqueando la acción e invitando a iniciar sesión
     * Retorna true si es invitado (la acción debe detenerse), false si es usuario real.
     */
    fun requireLoginForGuest(actionDescription: String = "realizar esta acción"): Boolean {
        if (!isGuestUser()) return false

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_inicia_sesion))
            .setMessage(tr(R.string.c_debes_tener_una_cuenta_registrada_para, actionDescription))
            .setPositiveButton(tr(R.string.c_crear_cuenta_ingresar)) { _, _ ->
                val intent = Intent(this, LoginActivity::class.java)
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                startActivity(intent)
                finish()
            }
            .setNegativeButton(tr(R.string.c_cerrar), null)
            .show()
        return true
    }

    /**
     * Verifica que el módulo dinámico correspondiente a [businessType] esté instalado antes de entrar al sistema.
     * Si no está descargado, bloquea el ingreso y muestra un diálogo con barra de progreso para instalarlo primero.
     */
    fun ensureModuleInstalled(businessType: String, onInstalled: () -> Unit) {
        val dynamicManager = com.gomezmart.app.utils.DynamicModuleManager(this)
        val module = when (businessType) {
            "HOTEL" -> com.gomezmart.app.utils.DynamicFeatureModule.HOTEL
            "LOANS" -> com.gomezmart.app.utils.DynamicFeatureModule.LOANS
            else -> com.gomezmart.app.utils.DynamicFeatureModule.PRODUCTS
        }

        if (dynamicManager.isModuleInstalled(module)) {
            val isLoadable = try {
                Class.forName(module.entryActivityClass)
                true
            } catch (_: Throwable) {
                try {
                    classLoader.loadClass(module.entryActivityClass)
                    true
                } catch (_: Throwable) {
                    false
                }
            }
            if (isLoadable) {
                onInstalled()
                return
            }
        }

        val systemName = when (businessType) {
            "HOTEL" -> "Sistema de Hotel"
            "LOANS" -> "Sistema de Préstamos"
            else -> "Sistema de Productos"
        }

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_no_instalado, systemName))
            .setMessage(tr(R.string.c_tu_aun_no_esta_descargado_en, systemName))
            .setPositiveButton(tr(R.string.c_instalar_sistema)) { _, _ ->
                val dialogLayout = android.widget.LinearLayout(this).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding(60, 40, 60, 40)
                    gravity = android.view.Gravity.CENTER_HORIZONTAL
                }
                val progressBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    isIndeterminate = false
                    max = 100
                    progress = 0
                }
                val statusText = android.widget.TextView(this).apply {
                    text = tr(R.string.c_descargando_e_instalando_0, systemName)
                    textSize = 14f
                    textAlignment = android.widget.TextView.TEXT_ALIGNMENT_CENTER
                    setPadding(0, 24, 0, 0)
                }
                dialogLayout.addView(progressBar)
                dialogLayout.addView(statusText)

                val progressDialog = androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle(tr(R.string.c_descargando, systemName))
                    .setView(dialogLayout)
                    .setCancelable(false)
                    .show()

                dynamicManager.launchOrDownloadModule(
                    module = module,
                    autoLaunchOnSuccess = false,
                    onProgress = { progress ->
                        progressBar.isIndeterminate = false
                        progressBar.progress = progress
                        statusText.text = tr(R.string.c_descargando_e_instalando, systemName, progress)
                    },
                    onSuccess = {
                        if (!isFinishing && !isDestroyed) {
                            progressDialog.dismiss()
                            Toast.makeText(this, tr(R.string.c_instalado_con_exito, systemName), Toast.LENGTH_SHORT).show()
                            onInstalled()
                        }
                    },
                    onError = { err ->
                        if (!isFinishing && !isDestroyed) {
                            progressDialog.dismiss()
                            showModuleInstallErrorDialog(systemName, err)
                        }
                    }
                )
            }
            .setNegativeButton(tr(R.string.c_cancelar)) { _, _ ->
                if (this is MainActivity) {
                    startActivity(Intent(this, BuyerHomeActivity::class.java))
                    finish()
                }
            }
            .setCancelable(false)
            .show()
    }

    protected fun showModuleInstallErrorDialog(systemName: String, errorMessage: String) {
        if (isFinishing || isDestroyed) return
        val isPlayOwnershipError = errorMessage.contains("Google Play", ignoreCase = true) ||
            errorMessage.contains("-15")

        val builder = androidx.appcompat.app.AlertDialog.Builder(this)
        if (isPlayOwnershipError) {
            builder
                .setTitle(tr(R.string.c_descarga_disponible_en_google_play))
                .setMessage(
                    tr(R.string.c_para_descargar_bajo_demanda_la_aplicacio, systemName) +
                        "Si instalaste la app manualmente desde un archivo APK, ábrela en Google Play para obtener la versión completa."
                )
                .setPositiveButton(tr(R.string.c_ir_a_google_play)) { _, _ ->
                    Updater.openPlayStore(this)
                }
                .setNegativeButton(tr(R.string.c_entendido), null)
        } else {
            builder
                .setTitle(tr(R.string.c_no_se_pudo_instalar, systemName))
                .setMessage(errorMessage.ifBlank { "Ocurrió un problema al descargar el módulo. Verifica tu conexión e inténtalo nuevamente." })
                .setPositiveButton(tr(R.string.c_entendido), null)
        }
        builder.show()
    }

    fun safeStartToolActivity(intent: Intent, businessType: String = "HOTEL") {
        val targetClass = intent.component?.className ?: ""
        val resolvedBusinessType = when {
            targetClass.contains("feature_hotel") -> "HOTEL"
            targetClass.contains("feature_loans") -> "LOANS"
            targetClass.contains("feature_products") -> "PRODUCTS"
            else -> businessType
        }

        val dynamicManager = com.gomezmart.app.utils.DynamicModuleManager(this)
        val module = when (resolvedBusinessType) {
            "HOTEL" -> com.gomezmart.app.utils.DynamicFeatureModule.HOTEL
            "LOANS" -> com.gomezmart.app.utils.DynamicFeatureModule.LOANS
            else -> com.gomezmart.app.utils.DynamicFeatureModule.PRODUCTS
        }

        val isTargetClassLoadable = if (targetClass.isNotEmpty()) {
            try {
                Class.forName(targetClass)
                true
            } catch (_: Throwable) {
                try {
                    classLoader.loadClass(targetClass)
                    true
                } catch (_: Throwable) {
                    false
                }
            }
        } else {
            true
        }

        if (!dynamicManager.isModuleInstalled(module) || !isTargetClassLoadable) {
            ensureModuleInstalled(resolvedBusinessType) {
                try {
                    startActivityWithFade(intent)
                } catch (e: Exception) {
                    Toast.makeText(this, tr(R.string.c_instalado_con_exito_vuelve_a_tocar), Toast.LENGTH_SHORT).show()
                }
            }
            return
        }

        try {
            startActivityWithFade(intent)
        } catch (e: android.content.ActivityNotFoundException) {
            ensureModuleInstalled(resolvedBusinessType) {
                try {
                    startActivityWithFade(intent)
                } catch (e2: Exception) {
                    Toast.makeText(this, tr(R.string.c_no_se_pudo_iniciar_el_modulo, e2.message), Toast.LENGTH_SHORT).show()
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_la_pantalla, e.message), Toast.LENGTH_SHORT).show()
        }
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.stay, R.anim.fade_out)
    }
}
