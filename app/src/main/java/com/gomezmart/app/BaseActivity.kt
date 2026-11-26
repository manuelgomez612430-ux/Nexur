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

    override fun attachBaseContext(newBase: Context?) {
        if (newBase == null) {
            super.attachBaseContext(null)
            return
        }
        val contextToAttach = try {
            val esLocale = SpanishInputHelper.getSpanishLocale()
            Locale.setDefault(esLocale)
            val config = Configuration(newBase.resources.configuration)
            config.fontScale = 1.0f
            config.setLocale(esLocale)
            config.setLocales(LocaleList(esLocale, Locale.forLanguageTag("es")))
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
            overrideConfiguration.fontScale = 1.0f
            val esLocale = SpanishInputHelper.getSpanishLocale()
            overrideConfiguration.setLocale(esLocale)
            overrideConfiguration.setLocales(LocaleList(esLocale, Locale.forLanguageTag("es")))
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
                }
            }
    }

    private fun stopAccountBanGuardListener() {
        accountBanListener?.remove()
        accountBanListener = null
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

        try {
            FirebaseAuth.getInstance().signOut()
        } catch (_: Exception) {}
        getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
            .putBoolean("is_guest", false)
            .remove("user_role")
            .apply()

        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("🚫 Cuenta suspendida")
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton("Entendido") { _, _ ->
                isAccountBanDialogShowing = false
                val intent = Intent(this, LoginActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                }
                startActivity(intent)
                finish()
            }
            .show()
    }

    override fun onResume() {
        super.onResume()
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
    }

    override fun onPause() {
        super.onPause()
        CartManager.save(this)
    }

    open fun shouldShowNexiHotelCompanion(): Boolean {
        val name = this::class.java.simpleName
        
        // 1. Exclusión total de Mercado, pantallas de clientes/compradores y lista de usuarios
        val excludedActivities = listOf(
            "MainActivity",
            "ChatActivity",
            "AiChatActivity",
            "BuyerHomeActivity",
            "ProductDetailActivity",
            "StoreProfileActivity",
            "LoanStoreProfileActivity",
            "BuyerFavoritesActivity",
            "ViewedHistoryActivity",
            "CartCheckoutActivity",
            "SearchUsersActivity",
            "SearchBusinessActivity",
            "HotelManageTeamActivity"
        )
        if (excludedActivities.contains(name) ||
            name.contains("MapEditor", ignoreCase = true) ||
            name.contains("Graph", ignoreCase = true) ||
            name.contains("Buyer", ignoreCase = true) ||
            name.contains("Market", ignoreCase = true) ||
            name.contains("SearchUsers", ignoreCase = true)
        ) {
            return false
        }

        val appPrefs = getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val bizPrefs = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)

        // 2. Exclusión para cuentas o entornos que son solo clientes o compradores
        val lastInterface = appPrefs.getString("last_active_interface", "BUSINESS")
        if (lastInterface.equals("BUYER", ignoreCase = true)) {
            return false
        }

        val userRole = appPrefs.getString("user_role", "SELLER")
        if (userRole.equals("BUYER", ignoreCase = true) || userRole.equals("CLIENT", ignoreCase = true)) {
            return false
        }

        val isHotel = bizPrefs.getString("business_type", "") == "HOTEL"
        val isEnabled = appPrefs.getBoolean("hotel_nexi_companion_enabled", true)
        return isHotel && isEnabled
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
     * Aplica relleno (padding) dinámico para evitar que la UI sea tapada por barras del sistema.
     * [AJUSTE] Ahora se pega al borde de los botones sin dejar espacio extra.
     */
    fun applyWindowInsets(view: View, applyTop: Boolean = true, applyBottom: Boolean = true) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val statusBars = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            
            val initialTop = v.getTag(R.id.tag_initial_padding_top) as? Int ?: v.paddingTop.also { v.setTag(R.id.tag_initial_padding_top, it) }
            val initialBottom = v.getTag(R.id.tag_initial_padding_bottom) as? Int ?: v.paddingBottom.also { v.setTag(R.id.tag_initial_padding_bottom, it) }

            val safeTop = if (applyTop) initialTop + statusBars.top else initialTop
            val safeBottom = if (applyBottom) initialBottom + kotlin.math.max(navBars.bottom, ime.bottom) else initialBottom

            v.setPadding(v.paddingLeft, safeTop, v.paddingRight, safeBottom)
            insets
        }
        ViewCompat.requestApplyInsets(view)
    }

    /**
     * Aplica márgenes dinámicos para mover elementos enteros lejos de las barras del sistema.
     * [AJUSTE] Ahora se pega al borde de los botones sin dejar espacio extra.
     */
    fun applyWindowInsetsMargins(view: View, applyTop: Boolean = true, applyBottom: Boolean = true) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val statusBars = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val params = v.layoutParams as? ViewGroup.MarginLayoutParams ?: return@setOnApplyWindowInsetsListener insets
            
            val initialTop = v.getTag(R.id.tag_initial_margin_top) as? Int ?: params.topMargin.also { v.setTag(R.id.tag_initial_margin_top, it) }
            val initialBottom = v.getTag(R.id.tag_initial_margin_bottom) as? Int ?: params.bottomMargin.also { v.setTag(R.id.tag_initial_margin_bottom, it) }

            val targetTop = if (applyTop) initialTop + statusBars.top else initialTop
            val targetBottom = if (applyBottom) initialBottom + kotlin.math.max(navBars.bottom, ime.bottom) else initialBottom

            if (params.topMargin != targetTop || params.bottomMargin != targetBottom) {
                params.topMargin = targetTop
                params.bottomMargin = targetBottom
                if (v.isInLayout) {
                    v.post { if (v.isAttachedToWindow) v.layoutParams = params }
                } else {
                    v.layoutParams = params
                }
            }
            insets
        }
        ViewCompat.requestApplyInsets(view)
    }

    /**
     * Ajusta la altura de una vista sumándole el tamaño de las barras del sistema.
     * Útil para fondos de cabecera.
     */
    fun applyWindowInsetsHeight(view: View, applyTop: Boolean = true, applyBottom: Boolean = false) {
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val statusBars = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val params = v.layoutParams
            
            val initialHeight = v.getTag(R.id.tag_initial_height) as? Int ?: params.height.also { v.setTag(R.id.tag_initial_height, it) }

            var extra = 0
            if (applyTop) extra += statusBars.top
            if (applyBottom) extra += navBars.bottom
            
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
        ViewCompat.requestApplyInsets(view)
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
                Toast.makeText(activity, "Escribe los detalles del reporte ⚠️", Toast.LENGTH_SHORT).show()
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
                            "Reporte enviado a soporte correctamente ✅",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                },
                onError = {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        progressSend?.visibility = View.GONE
                        btnSend.isEnabled = true
                        btnSend.text = "ENVIAR REPORTE A SOPORTE 🚀"
                        btnCancel?.isEnabled = true
                        btnAttach?.isEnabled = true
                        Toast.makeText(
                            activity,
                            "No se pudo enviar el reporte. Revisa tu conexión e inténtalo de nuevo.",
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
                        val storagePath = "reports/errors/${uid}_${System.currentTimeMillis()}.jpg"
                        screenshotUrl = com.gomezmart.app.network.SupabaseManager.uploadImage(
                            bucket = "naxor-imagenes-usuarios",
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
                Toast.makeText(activity, "Reporte enviado a soporte correctamente ✅", Toast.LENGTH_LONG).show()
            },
            onError = {
                Toast.makeText(activity, "No se pudo enviar el reporte", Toast.LENGTH_SHORT).show()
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
            .setTitle("Inicia sesión")
            .setMessage("Debes tener una cuenta registrada para $actionDescription.")
            .setPositiveButton("Crear cuenta / Ingresar") { _, _ ->
                val intent = Intent(this, LoginActivity::class.java)
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                startActivity(intent)
                finish()
            }
            .setNegativeButton("Cerrar", null)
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
            .setTitle("📥 $systemName no instalado")
            .setMessage("Tu $systemName aún no está descargado en este dispositivo.\n\nPresiona 'Instalar Sistema' para descargarlo e ingresar.")
            .setPositiveButton("Instalar Sistema") { _, _ ->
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
                    text = "Descargando e instalando $systemName: 0%"
                    textSize = 14f
                    textAlignment = android.widget.TextView.TEXT_ALIGNMENT_CENTER
                    setPadding(0, 24, 0, 0)
                }
                dialogLayout.addView(progressBar)
                dialogLayout.addView(statusText)

                val progressDialog = androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("Descargando $systemName 🚀")
                    .setView(dialogLayout)
                    .setCancelable(false)
                    .show()

                dynamicManager.launchOrDownloadModule(
                    module = module,
                    autoLaunchOnSuccess = false,
                    onProgress = { progress ->
                        progressBar.isIndeterminate = false
                        progressBar.progress = progress
                        statusText.text = "Descargando e instalando $systemName: $progress%"
                    },
                    onSuccess = {
                        if (!isFinishing && !isDestroyed) {
                            progressDialog.dismiss()
                            Toast.makeText(this, "$systemName instalado con éxito ✅", Toast.LENGTH_SHORT).show()
                            onInstalled()
                        }
                    },
                    onError = { err ->
                        if (!isFinishing && !isDestroyed) {
                            progressDialog.dismiss()
                            Toast.makeText(this, "Error al instalar: $err", Toast.LENGTH_LONG).show()
                        }
                    }
                )
            }
            .setNegativeButton("Cancelar") { _, _ ->
                if (this is MainActivity) {
                    startActivity(Intent(this, BuyerHomeActivity::class.java))
                    finish()
                }
            }
            .setCancelable(false)
            .show()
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
                    Toast.makeText(this, "Instalado con éxito. Vuelve a tocar la opción para ingresar.", Toast.LENGTH_SHORT).show()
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
                    Toast.makeText(this, "No se pudo iniciar el módulo: ${e2.message}", Toast.LENGTH_SHORT).show()
                }
            }
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudo abrir la pantalla: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    override fun finish() {
        super.finish()
        overridePendingTransition(R.anim.stay, R.anim.fade_out)
    }
}
