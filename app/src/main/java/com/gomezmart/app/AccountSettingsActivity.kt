package com.gomezmart.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.location.Geocoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.google.android.gms.location.LocationServices
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.CartManager
import com.gomezmart.app.data.StoreModel
import com.gomezmart.app.databinding.ActivityAccountSettingsBinding
import com.gomezmart.app.databinding.ItemBusinessProfileBinding
import com.gomezmart.app.network.SupabaseManager
import com.gomezmart.app.util.SessionManager
import com.gomezmart.app.util.GoogleAuthHelper
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.*
import com.gomezmart.app.util.tr

class AccountSettingsActivity : BaseActivity() {

    private lateinit var binding: ActivityAccountSettingsBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    private var profileRegistration: ListenerRegistration? = null
    private var contactRegistration: ListenerRegistration? = null
    private var userRootRegistration: ListenerRegistration? = null
    private var billingManager: com.gomezmart.app.util.BillingManager? = null
    private var latestIdentityState = com.gomezmart.app.util.UserPlanVisualHelper.IdentityPlanState()
    private var selectedPhotoUri: Uri? = null
    private var photoFile: File? = null
    private var initialPhotoUrl: String? = null
    private var isUpdatingPrivacyUi = false
    private var currentMessagePrivacy = com.gomezmart.app.data.MessagePrivacy.EVERYONE_WITH_REQUEST

    private lateinit var systemsAdapter: SystemsAdapter

    private val googleSignInClient by lazy {
        GoogleAuthHelper.buildLegacySignInClient(this)
    }

    private val googleSignInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        handleGoogleLinkOutcome(GoogleAuthHelper.parseLegacyGoogleSignInResult(result.data))
    }

    private fun handleGoogleLinkOutcome(outcome: GoogleAuthHelper.GoogleSignInOutcome) {
        when (outcome) {
            is GoogleAuthHelper.GoogleSignInOutcome.Success -> {
                linkAccountWithGoogle(outcome.account.idToken)
            }
            is GoogleAuthHelper.GoogleSignInOutcome.Cancelled -> Unit
            is GoogleAuthHelper.GoogleSignInOutcome.FallbackToLegacy -> {
                lifecycleScope.launch {
                    GoogleAuthHelper.launchLegacySignInSafely(
                        activity = this@AccountSettingsActivity,
                        client = googleSignInClient,
                        launcher = googleSignInLauncher
                    )
                }
            }
            is GoogleAuthHelper.GoogleSignInOutcome.Error -> {
                Toast.makeText(this, outcome.userMessage, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun updateGoogleLinkStatus() {
        val user = auth.currentUser
        val isGuest = user == null || user.isAnonymous || isGuestUser()

        if (isGuest || user == null) {
            binding.tvEditAccountEmail.text = tr(R.string.c_sin_correo_modo_invitado)
            binding.tvEditGoogleStatus.text = tr(R.string.c_no_vinculado_con_google)
            binding.tvEditGoogleStatus.setTextColor(getColor(R.color.slate_400))
            binding.ivGoogleLinkedCheck.visibility = View.GONE
            binding.btnLinkGoogle.visibility = View.VISIBLE
            binding.btnLinkGoogle.isEnabled = true
            binding.btnLinkGoogle.alpha = 1.0f
            binding.btnLinkGoogle.text = tr(R.string.c_vincular)
            return
        }

        binding.tvEditAccountEmail.text = user.email ?: "Sin correo"
        val isLinked = user.providerData.any { it.providerId == GoogleAuthProvider.PROVIDER_ID }

        if (isLinked) {
            binding.tvEditGoogleStatus.text = tr(R.string.c_vinculado_con_google)
            binding.tvEditGoogleStatus.setTextColor(getColor(R.color.emerald_600))
            binding.ivGoogleLinkedCheck.visibility = View.VISIBLE
            binding.btnLinkGoogle.visibility = View.GONE
        } else {
            binding.tvEditGoogleStatus.text = tr(R.string.c_no_vinculado_con_google)
            binding.tvEditGoogleStatus.setTextColor(getColor(R.color.slate_400))
            binding.ivGoogleLinkedCheck.visibility = View.GONE
            binding.btnLinkGoogle.visibility = View.VISIBLE
            binding.btnLinkGoogle.text = tr(R.string.c_vincular)
        }
    }

    private fun startGoogleSignInForLinking() {
        lifecycleScope.launch {
            val outcome = GoogleAuthHelper.requestGoogleSignIn(this@AccountSettingsActivity)
            handleGoogleLinkOutcome(outcome)
        }
    }

    private fun linkAccountWithGoogle(idToken: String) {
        val user = auth.currentUser ?: return
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        val loading = AlertDialog.Builder(this).setMessage(tr(R.string.c_vinculando_cuenta)).show()

        user.linkWithCredential(credential).addOnCompleteListener { task ->
            loading.dismiss()
            if (task.isSuccessful) {
                val linkedUser = auth.currentUser
                if (linkedUser != null) {
                    val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
                    val name = appPrefs.getString("user_full_name", null)?.takeIf { it.isNotBlank() } ?: linkedUser.displayName ?: ""
                    val photo = appPrefs.getString("user_photo_url", null)?.takeIf { it.isNotBlank() } ?: linkedUser.photoUrl?.toString() ?: ""
                    val email = linkedUser.email ?: ""

                    appPrefs.edit().apply {
                        putBoolean("is_guest", false)
                        if (name.isNotBlank()) putString("user_full_name", name)
                        if (photo.isNotBlank()) putString("user_photo_url", photo)
                        if (email.isNotBlank()) putString("user_email", email)
                        apply()
                    }

                    lifecycleScope.launch(Dispatchers.IO) {
                        try {
                            com.gomezmart.app.util.UserProfileSyncHelper.updatePartialProfileSafely(
                                db = db,
                                uid = linkedUser.uid,
                                fullName = name.takeIf { it.isNotBlank() },
                                email = email.takeIf { it.isNotBlank() },
                                photoUrl = photo.takeIf { it.isNotBlank() },
                                deduplicate = false,
                                awaitCompletion = false
                            )
                        } catch (_: Exception) {}
                    }

                    SyncManager(this).scheduleOfflineSync()
                    loadUserData()
                    loadSavedSystems()
                }
                Toast.makeText(this, tr(R.string.c_cuenta_vinculada_con_exito), Toast.LENGTH_SHORT).show()
                updateGoogleLinkStatus()
            } else {
                val (message, _) = GoogleAuthHelper.formatFirebaseGoogleAuthError(
                    exception = task.exception,
                    isLinking = true
                )
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            selectedPhotoUri = uri
            binding.pbProfilePhotoLoading.visibility = View.VISIBLE
            Glide.with(this).load(uri).circleCrop()
                .listener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                        binding.pbProfilePhotoLoading.visibility = View.GONE
                        return false
                    }
                    override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                        binding.pbProfilePhotoLoading.visibility = View.GONE
                        return false
                    }
                })
                .into(binding.ivProfileImage)
            binding.ivProfileImage.visibility = View.VISIBLE
        }
    }

    private val takePhotoLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            photoFile?.let {
                selectedPhotoUri = Uri.fromFile(it)
                binding.pbProfilePhotoLoading.visibility = View.VISIBLE
                Glide.with(this).load(it).circleCrop()
                    .listener(object : RequestListener<Drawable> {
                        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                            binding.pbProfilePhotoLoading.visibility = View.GONE
                            return false
                        }
                        override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                            binding.pbProfilePhotoLoading.visibility = View.GONE
                            return false
                        }
                    })
                    .into(binding.ivProfileImage)
                binding.ivProfileImage.visibility = View.VISIBLE
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityAccountSettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets en el AppBarLayout (en lugar de comprimir el MaterialToolbar de altura fija)
        applyWindowInsets(binding.appBarAccountSettings, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.root, applyTop = false, applyBottom = true)

        binding.toolbarAccountSettings.setNavigationOnClickListener { finish() }

        setupRecyclerView()
        loadUserData()
        setupListeners()

        billingManager = com.gomezmart.app.util.BillingManager(this) { _, _ ->
            if (!isFinishing && !isDestroyed) {
                runOnUiThread { renderPlanAndVerificationCard() }
            }
        }.also { it.startConnection() }

        // Diferir consultas pesadas (Firestore y Room DB) hasta terminar la animación de entrada (180ms)
        binding.root.postDelayed({
            if (!isFinishing && !isDestroyed) {
                syncRemoteProfileAndRole()
                loadSavedSystems()
            }
        }, 200L)
    }

    private fun setupRecyclerView() {
        systemsAdapter = SystemsAdapter { store ->
            switchSystem(store)
        }
        binding.rvSavedSystems.layoutManager = LinearLayoutManager(this)
        binding.rvSavedSystems.adapter = systemsAdapter

        // Pre-cargar el sistema local activo inmediatamente para evitar saltos de diseño tras la transición
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val activeType = bizPrefs.getString("business_type", null)
        if (!activeType.isNullOrEmpty()) {
            val isGuest = isGuestUser() || auth.currentUser == null || auth.currentUser?.isAnonymous == true
            val userId = if (isGuest) "guest" else (auth.currentUser?.uid ?: "")
            val activeName = bizPrefs.getString("${activeType}_name", "")
                ?.takeIf { it.isNotBlank() }
                ?: bizPrefs.getString("business_name", "")
                ?.takeIf { it.isNotBlank() }
                ?: when (activeType) {
                    "LOANS" -> tr(R.string.c_sistema_de_prestamos)
                    "HOTEL" -> tr(R.string.c_hospedaje_y_hotel)
                    else -> tr(R.string.c_tienda_de_productos)
                }
            val activeLogo = bizPrefs.getString("${activeType}_logo_url", "")
                ?.takeIf { it.isNotBlank() }
                ?: if (activeType.equals("PRODUCTS", ignoreCase = true)) {
                    bizPrefs.getString("business_logo_url", "")?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            val isOnline = if (isGuest) false else bizPrefs.getBoolean("is_online_store", false)

            binding.rvSavedSystems.visibility = View.VISIBLE
            binding.layoutEmptySystems.visibility = View.GONE
            systemsAdapter.setItems(
                listOf(
                    StoreModel(
                        id = userId,
                        name = activeName,
                        businessType = activeType.uppercase(),
                        logoUrl = activeLogo,
                        address = "",
                        phone = if (isOnline) "ONLINE" else "OFFLINE"
                    )
                )
            )
        }
    }

    private fun loadUserData() {
        val user = auth.currentUser
        val isGuest = isGuestUser() || user == null || user.isAnonymous

        if (isGuest) {
            binding.cardGuestBannerAccountSettings.visibility = View.VISIBLE
            binding.btnGuestLoginInSettings.setOnClickListener {
                val intent = Intent(this, LoginActivity::class.java)
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                startActivity(intent)
                finish()
            }

            binding.tvProfileNameDisplay.text = "Modo Invitado"
            binding.tvProfileEmailDisplay.text = tr(R.string.c_sin_cuenta_registrada)
            binding.tvProfileInitial.text = "?"
            binding.tvUserAccountType.text = tr(R.string.c_invitado)

            // Ocultar campos de información personal, plan/verificación, privacidad y contraseña para Modo Invitado
            binding.tvHeaderPlanVerification.visibility = View.GONE
            binding.cardPlanAndVerificationContainer.visibility = View.GONE
            binding.viewProfileGoldRing.visibility = View.GONE
            binding.ivProfileVerifiedBadge.visibility = View.GONE
            binding.tvProfilePlanBadge.visibility = View.GONE
            binding.tvHeaderPersonalInfo.visibility = View.GONE
            binding.cardPersonalInfoContainer.visibility = View.GONE
            binding.tvHeaderPrivacySettings.visibility = View.GONE
            binding.cardPrivacySettingsContainer.visibility = View.GONE
            binding.cardPasswordSettingsContainer.visibility = View.GONE

            binding.btnChangeProfilePhoto.isEnabled = false
            binding.btnChangeProfilePhoto.alpha = 0.5f

            binding.btnLinkGoogle.isEnabled = true
            binding.btnLinkGoogle.alpha = 1.0f

            binding.tvSignOutLabel.text = tr(R.string.c_salir_del_modo_invitado)
            binding.cardSwitchAccount.visibility = View.GONE

            updateGoogleLinkStatus()
            return
        } else {
            binding.cardGuestBannerAccountSettings.visibility = View.GONE
            binding.tvHeaderPlanVerification.visibility = View.VISIBLE
            binding.cardPlanAndVerificationContainer.visibility = View.VISIBLE
            binding.tvHeaderPersonalInfo.visibility = View.VISIBLE
            binding.cardPersonalInfoContainer.visibility = View.VISIBLE
            binding.tvHeaderPrivacySettings.visibility = View.VISIBLE
            binding.cardPrivacySettingsContainer.visibility = View.VISIBLE
            binding.cardPasswordSettingsContainer.visibility = View.VISIBLE

            binding.etFullName.isEnabled = true
            binding.etDni.isEnabled = true
            binding.etPhone.isEnabled = true
            binding.etAddress.isEnabled = true
            binding.btnSaveProfile.isEnabled = true
            binding.btnSaveProfile.alpha = 1.0f

            binding.btnChangeProfilePhoto.isEnabled = true
            binding.btnChangeProfilePhoto.alpha = 1.0f

            binding.btnLinkGoogle.isEnabled = true
            binding.btnLinkGoogle.alpha = 1.0f

            binding.etAccountPassword.isEnabled = true
            binding.btnSaveAccountPassword.isEnabled = true
            binding.btnSaveAccountPassword.alpha = 1.0f

            binding.tvSignOutLabel.text = tr(R.string.c_cerrar_sesion)
            binding.cardSwitchAccount.visibility =
                if (com.gomezmart.app.accountswitch.AccountSwitcher.isAvailable(this)) View.VISIBLE else View.GONE
        }

        binding.tvProfileEmailDisplay.text = user.email
        updateGoogleLinkStatus()
        updateEmailVerificationNotice(user)

        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val nameToDisplay = com.gomezmart.app.util.UserNameGenerator.getOrGenerateName(this, appPrefs.getString("user_full_name", user.displayName), user.uid)

        val textInputLayouts = listOf(binding.etFullName, binding.etDni, binding.etPhone, binding.etAddress)
            .mapNotNull { it.parent?.parent as? com.google.android.material.textfield.TextInputLayout }
        textInputLayouts.forEach { it.isHintAnimationEnabled = false }

        binding.etFullName.setText(nameToDisplay)
        binding.tvProfileNameDisplay.text = nameToDisplay
        binding.tvProfileInitial.text = if (nameToDisplay.isNotEmpty()) nameToDisplay[0].uppercaseChar().toString() else "?"

        binding.etPhone.setText(appPrefs.getString("user_phone", ""))
        binding.etDni.setText(appPrefs.getString("user_dni", ""))
        binding.etAddress.setText(appPrefs.getString("user_address", ""))

        binding.root.post {
            textInputLayouts.forEach { it.isHintAnimationEnabled = true }
        }

        initialPhotoUrl = appPrefs.getString("user_photo_url", user.photoUrl?.toString())
        if (!initialPhotoUrl.isNullOrEmpty()) {
            binding.ivProfileImage.visibility = View.VISIBLE
            Glide.with(this).load(initialPhotoUrl).circleCrop().into(binding.ivProfileImage)
        } else {
            binding.ivProfileImage.visibility = View.GONE
        }

        val cachedRole = com.gomezmart.app.util.AccountRoleResolver.readCachedRole(this)
        binding.tvUserAccountType.text = cachedRole.roleLabel.uppercase(Locale.ROOT)
        try {
            binding.tvUserAccountRoleIcon.text = cachedRole.icon
        } catch (_: Exception) {}

        isUpdatingPrivacyUi = true
        binding.switchAllowDirectorySearch.isChecked = appPrefs.getBoolean("allow_directory_search", true)
        binding.switchShareContactWithFriends.isChecked = appPrefs.getBoolean("share_contact_with_friends", false)
        currentMessagePrivacy = com.gomezmart.app.data.MessagePrivacy.fromValue(
            appPrefs.getString("message_privacy", com.gomezmart.app.data.MessagePrivacy.EVERYONE_WITH_REQUEST.value)
        )
        binding.tvMessagePrivacyCurrent.text = currentMessagePrivacy.label
        isUpdatingPrivacyUi = false

        val localActiveTier = com.gomezmart.app.util.BillingManager.getActiveTier(this)
        val hasCourtesy = com.gomezmart.app.util.BillingManager.hasActiveCourtesyPlan(this)
        latestIdentityState = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromLocalCache(
            rawPlanTier = localActiveTier,
            planExpiresAt = if (hasCourtesy) com.gomezmart.app.util.BillingManager.getCourtesyExpiresAt(this) else 0L,
            rawVerificationStatus = appPrefs.getString("user_verification_status", null),
            rawIsVerified = appPrefs.getBoolean("user_is_verified", false)
        )
        renderPlanAndVerificationCard()

        updateCurrencyUI()
    }

    private fun renderPlanAndVerificationCard() {
        val state = latestIdentityState
        val planTier = state.planTier
        val activeCanonicalTier = com.gomezmart.app.util.BillingManager.normalizeTier(
            state.detailedTier.takeIf { it.isNotBlank() && it != com.gomezmart.app.util.BillingManager.TIER_FREE }
                ?: com.gomezmart.app.util.BillingManager.getActiveTier(this)
        )
        val hasCourtesy = com.gomezmart.app.util.BillingManager.hasActiveCourtesyPlan(this)

        com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
            avatarCard = binding.cardProfileAvatarRing,
            planTier = planTier,
            size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.PROFILE_HERO,
            outerGoldRingView = binding.viewProfileGoldRing
        )
        com.gomezmart.app.util.UserPlanVisualHelper.applyPlanBadge(binding.tvProfilePlanBadge, planTier, compact = true)
        com.gomezmart.app.util.UserPlanVisualHelper.applyPlanBadge(binding.tvAccountPlanCardPill, planTier, compact = true)
        com.gomezmart.app.util.UserPlanVisualHelper.applyVerifiedBadge(binding.ivProfileVerifiedBadge, state.isOfficiallyVerified)

        val borderColor = when (activeCanonicalTier) {
            com.gomezmart.app.util.BillingManager.TIER_VIP -> android.graphics.Color.parseColor("#7C3AED")
            com.gomezmart.app.util.BillingManager.TIER_BUSINESS -> com.gomezmart.app.util.UserPlanVisualHelper.COLOR_PREMIUM_GOLD_STROKE
            com.gomezmart.app.util.BillingManager.TIER_PRO -> com.gomezmart.app.util.UserPlanVisualHelper.COLOR_PRO_BLUE_STROKE
            com.gomezmart.app.util.BillingManager.TIER_BASIC -> android.graphics.Color.parseColor("#059669")
            else -> android.graphics.Color.parseColor("#E2E8F0")
        }
        binding.cardPlanAndVerificationContainer.strokeColor = borderColor

        binding.tvAccountPlanTitle.text = when (activeCanonicalTier) {
            com.gomezmart.app.util.BillingManager.TIER_VIP ->
                if (hasCourtesy) tr(R.string.c_plan_vip_cortesia) else "💎 Plan VIP Activo"
            com.gomezmart.app.util.BillingManager.TIER_BUSINESS ->
                if (hasCourtesy) tr(R.string.c_plan_empresarial_cortesia) else "👑 Plan Empresarial Activo"
            com.gomezmart.app.util.BillingManager.TIER_PRO ->
                if (hasCourtesy) tr(R.string.c_plan_profesional_cortesia_2) else "🛡️ Plan Profesional Activo"
            com.gomezmart.app.util.BillingManager.TIER_BASIC ->
                if (hasCourtesy) tr(R.string.c_plan_basico_cortesia) else tr(R.string.c_plan_basico_activo)
            else -> "Plan Gratuito"
        }

        binding.tvAccountPlanSubtitle.text = when {
            com.gomezmart.app.util.BillingManager.isPaidTier(activeCanonicalTier) && hasCourtesy -> {
                val time = com.gomezmart.app.util.CourtesyExperienceManager.computeTimeRemaining(
                    com.gomezmart.app.util.BillingManager.getCourtesyExpiresAt(this),
                    com.gomezmart.app.util.BillingManager.getCourtesyGrantedAt(this)
                )
                val remLabel = if (time.daysLeft == 1) tr(R.string.c_1_dia_restante) else tr(R.string.c_dias_restantes, time.daysLeft)
                tr(R.string.c_activo_hasta_el_2, remLabel, time.formattedExpiryDate)
            }
            activeCanonicalTier == com.gomezmart.app.util.BillingManager.TIER_VIP ->
                tr(R.string.c_5_gb_nube_15_colaboradores_250)
            activeCanonicalTier == com.gomezmart.app.util.BillingManager.TIER_BUSINESS ->
                tr(R.string.c_1_5_gb_nube_5_colaboradores)
            activeCanonicalTier == com.gomezmart.app.util.BillingManager.TIER_PRO ->
                tr(R.string.c_500_mb_nube_2_colaboradores_sync)
            activeCanonicalTier == com.gomezmart.app.util.BillingManager.TIER_BASIC ->
                tr(R.string.c_150_mb_nube_logo_propio_en)
            else ->
                tr(R.string.c_local_20_mb_nube_mejora_desde)
        }

        binding.btnManagePlan.setOnClickListener {
            if (planTier.isPaidOrCourtesy) {
                com.gomezmart.app.util.CourtesyExperienceManager.showActivePlanDashboardSheet(this, isFirstCelebration = false)
            } else {
                com.gomezmart.app.dialog.SubscriptionPlansBottomSheet.show(
                    this,
                    billingManager,
                    com.gomezmart.app.util.BillingManager.TIER_BUSINESS
                )
            }
        }

        // Estado de Verificación Oficial (desacoplado del plan + Opción A si vence el plan)
        when {
            state.verificationStatus == com.gomezmart.app.util.UserPlanVisualHelper.VerificationStatus.REVOKED -> {
                binding.ivVerificationStatusIcon.alpha = 0.35f
                binding.tvVerificationStatusTitle.text = tr(R.string.c_verificacion_revocada)
                binding.tvVerificationStatusTitle.setTextColor(android.graphics.Color.parseColor("#B91C1C"))
                binding.tvVerificationStatusSubtitle.text = tr(R.string.c_tu_insignia_oficial_fue_retirada_por)
                binding.btnVerificationAction.visibility = View.GONE
            }
            state.isVerificationPausedByPlan -> {
                binding.ivVerificationStatusIcon.alpha = 0.55f
                binding.tvVerificationStatusTitle.text = tr(R.string.c_verificacion_pausada_plan_vencido)
                binding.tvVerificationStatusTitle.setTextColor(android.graphics.Color.parseColor("#B45309"))
                binding.tvVerificationStatusSubtitle.text =
                    tr(R.string.c_tu_cuenta_sigue_aprobada_renueva_tu)
                binding.btnVerificationAction.visibility = View.VISIBLE
                binding.btnVerificationAction.text = tr(R.string.c_renovar_para_reactivar)
                binding.btnVerificationAction.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#D97706"))
                binding.btnVerificationAction.setOnClickListener {
                    com.gomezmart.app.dialog.SubscriptionPlansBottomSheet.show(this, billingManager, com.gomezmart.app.util.BillingManager.TIER_PRO)
                }
            }
            // Plan vencido pero dentro de los 30 días de gracia: la ✓ sigue visible hasta la fecha.
            state.isOfficiallyVerified && state.verificationGraceUntil > System.currentTimeMillis() -> {
                binding.ivVerificationStatusIcon.alpha = 1.0f
                binding.tvVerificationStatusTitle.text = tr(R.string.c_verificacion_oficial_activa)
                binding.tvVerificationStatusTitle.setTextColor(android.graphics.Color.parseColor("#B45309"))
                // Long.MAX_VALUE = gracia confirmada por el servidor sin fecha conocida.
                val until = state.verificationGraceUntil
                binding.tvVerificationStatusSubtitle.text = if (until < Long.MAX_VALUE / 2) {
                    val dateText = java.text.SimpleDateFormat("d 'de' MMMM 'de' yyyy", Locale("es", "PE"))
                        .format(Date(until))
                    tr(R.string.c_verificacion_activa_hasta_el_renueva_tu, dateText)
                } else {
                    tr(R.string.c_tu_plan_vencio_renueva_tu_plan)
                }
                binding.btnVerificationAction.visibility = View.VISIBLE
                binding.btnVerificationAction.text = tr(R.string.c_renovar_para_mantener)
                binding.btnVerificationAction.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#D97706"))
                binding.btnVerificationAction.setOnClickListener {
                    com.gomezmart.app.dialog.SubscriptionPlansBottomSheet.show(this, billingManager, com.gomezmart.app.util.BillingManager.TIER_PRO)
                }
            }
            state.isOfficiallyVerified -> {
                binding.ivVerificationStatusIcon.alpha = 1.0f
                binding.tvVerificationStatusTitle.text = tr(R.string.c_verificacion_oficial_activa)
                binding.tvVerificationStatusTitle.setTextColor(android.graphics.Color.parseColor("#047857"))
                val scopeMsg = if (state.verifiedScope.equals("STORE", ignoreCase = true)) {
                    tr(R.string.c_tu_tienda_publicada_y_perfil_muestran)
                } else {
                    tr(R.string.c_tu_cuenta_muestra_la_insignia_azul)
                }
                binding.tvVerificationStatusSubtitle.text = scopeMsg
                binding.btnVerificationAction.visibility = View.VISIBLE
                binding.btnVerificationAction.text = tr(R.string.c_ver_estado_oficial)
                binding.btnVerificationAction.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#059669"))
                binding.btnVerificationAction.setOnClickListener {
                    com.gomezmart.app.util.VerificationRequestHelper.openOrPrompt(this) { renderPlanAndVerificationCard() }
                }
            }
            state.verificationStatus == com.gomezmart.app.util.UserPlanVisualHelper.VerificationStatus.PENDING -> {
                binding.ivVerificationStatusIcon.alpha = 0.85f
                binding.tvVerificationStatusTitle.text = tr(R.string.c_solicitud_en_revision)
                binding.tvVerificationStatusTitle.setTextColor(android.graphics.Color.parseColor("#1D4ED8"))
                binding.tvVerificationStatusSubtitle.text =
                    tr(R.string.c_el_equipo_de_gomezmart_esta_revisando)
                binding.btnVerificationAction.visibility = View.VISIBLE
                binding.btnVerificationAction.text = tr(R.string.c_ver_cancelar_solicitud)
                binding.btnVerificationAction.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#475569"))
                binding.btnVerificationAction.setOnClickListener {
                    com.gomezmart.app.util.VerificationRequestHelper.openOrPrompt(this) { renderPlanAndVerificationCard() }
                }
            }
            state.verificationStatus == com.gomezmart.app.util.UserPlanVisualHelper.VerificationStatus.REJECTED -> {
                binding.ivVerificationStatusIcon.alpha = 0.45f
                binding.tvVerificationStatusTitle.text = tr(R.string.c_solicitud_no_aprobada)
                binding.tvVerificationStatusTitle.setTextColor(android.graphics.Color.parseColor("#B91C1C"))
                val reason = state.rejectionReason.takeIf { it.isNotBlank() }?.let { "Motivo: $it" }
                    ?: tr(R.string.c_revisa_los_datos_de_tu_perfil)
                binding.tvVerificationStatusSubtitle.text = reason
                binding.btnVerificationAction.visibility = View.VISIBLE
                val eligible = com.gomezmart.app.util.UserPlanVisualHelper.canRequestVerification(planTier)
                binding.btnVerificationAction.text = if (eligible) "Volver a solicitar ✓" else "Ver planes GoMezMart"
                binding.btnVerificationAction.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#2563EB"))
                binding.btnVerificationAction.setOnClickListener {
                    com.gomezmart.app.util.VerificationRequestHelper.openOrPrompt(this) { renderPlanAndVerificationCard() }
                }
            }
            com.gomezmart.app.util.UserPlanVisualHelper.canRequestVerification(planTier) -> {
                binding.ivVerificationStatusIcon.alpha = 0.9f
                binding.tvVerificationStatusTitle.text = tr(R.string.c_verificacion_oficial_disponible)
                binding.tvVerificationStatusTitle.setTextColor(android.graphics.Color.parseColor("#0F172A"))
                binding.tvVerificationStatusSubtitle.text =
                    tr(R.string.c_con_tu_plan_puedes_solicitar_la, com.gomezmart.app.util.BillingManager.getDisplayName(activeCanonicalTier))
                binding.btnVerificationAction.visibility = View.VISIBLE
                binding.btnVerificationAction.text = tr(R.string.c_solicitar_verificacion)
                val ctaColor = when (activeCanonicalTier) {
                    com.gomezmart.app.util.BillingManager.TIER_VIP -> android.graphics.Color.parseColor("#7C3AED")
                    com.gomezmart.app.util.BillingManager.TIER_BUSINESS -> com.gomezmart.app.util.UserPlanVisualHelper.COLOR_PREMIUM_GOLD_STROKE
                    else -> com.gomezmart.app.util.UserPlanVisualHelper.COLOR_PRO_BLUE_STROKE
                }
                binding.btnVerificationAction.backgroundTintList = android.content.res.ColorStateList.valueOf(ctaColor)
                binding.btnVerificationAction.setOnClickListener {
                    com.gomezmart.app.util.VerificationRequestHelper.openOrPrompt(this) { renderPlanAndVerificationCard() }
                }
            }
            else -> {
                binding.ivVerificationStatusIcon.alpha = 0.35f
                binding.tvVerificationStatusTitle.text = tr(R.string.c_verificacion_oficial_desde_profesional)
                binding.tvVerificationStatusTitle.setTextColor(android.graphics.Color.parseColor("#334155"))
                binding.tvVerificationStatusSubtitle.text =
                    tr(R.string.c_disponible_con_plan_profesional_empresar)
                binding.btnVerificationAction.visibility = View.VISIBLE
                binding.btnVerificationAction.text = tr(R.string.c_ver_planes_gomezmart)
                binding.btnVerificationAction.backgroundTintList = android.content.res.ColorStateList.valueOf(android.graphics.Color.parseColor("#7C3AED"))
                binding.btnVerificationAction.setOnClickListener {
                    com.gomezmart.app.dialog.SubscriptionPlansBottomSheet.show(this, billingManager, com.gomezmart.app.util.BillingManager.TIER_PRO)
                }
            }
        }
    }

    private fun syncRemoteProfileAndRole() {
        val user = auth.currentUser ?: return
        if (isGuestUser() || user.isAnonymous) return
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)

        // Escuchar documento raíz `users/{uid}` en tiempo real para Plan (Normal/Pro/Premium), Verificación y nombre canónico
        userRootRegistration?.remove()
        userRootRegistration = db.collection("users").document(user.uid)
            .addSnapshotListener { rootSnap, _ ->
                if (isFinishing || isDestroyed || rootSnap == null || !rootSnap.exists()) return@addSnapshotListener
                com.gomezmart.app.util.BillingManager.syncFromUserDocument(this, rootSnap)
                latestIdentityState = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromDocument(rootSnap)
                renderPlanAndVerificationCard()

                val rootCanonicalName = com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveFromUserDocument(rootSnap)
                if (com.gomezmart.app.util.CanonicalUserIdentityResolver.isUsablePersonName(rootCanonicalName)) {
                    binding.tvProfileNameDisplay.text = rootCanonicalName
                    binding.tvProfileInitial.text = rootCanonicalName[0].uppercaseChar().toString()
                    if (binding.etFullName.text?.toString() != rootCanonicalName && !binding.etFullName.hasFocus()) {
                        binding.etFullName.setText(rootCanonicalName)
                    }
                    if (appPrefs.getString("user_full_name", "") != rootCanonicalName) {
                        appPrefs.edit().putString("user_full_name", rootCanonicalName).apply()
                    }
                }
            }

        // Escuchar cambios en tiempo real del perfil en Firestore
        profileRegistration?.remove()
        profileRegistration = db.collection("users").document(user.uid).collection("profile").document("info")
            .addSnapshotListener { snapshot, _ ->
                if (isFinishing || isDestroyed || snapshot == null || !snapshot.exists()) return@addSnapshotListener

                val firestoreName = com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveFromUserDocument(snapshot)
                    .takeIf { it.isNotBlank() }
                val firestorePhoto = snapshot.getString("photoUrl")
                val firestoreEmail = snapshot.getString("email") ?: user.email
                val firestorePhone = snapshot.getString("phone") ?: snapshot.getString("user_phone")
                val firestoreDni = snapshot.getString("dni") ?: snapshot.getString("user_dni")
                val firestoreAddress = snapshot.getString("address") ?: snapshot.getString("user_address")

                val finalName = com.gomezmart.app.util.UserNameGenerator.getOrGenerateName(this, firestoreName ?: user.displayName, user.uid)
                val finalPhoto = firestorePhoto?.takeIf { it.isNotBlank() } ?: user.photoUrl?.toString()

                binding.tvProfileNameDisplay.text = finalName
                if (binding.etFullName.text?.toString() != finalName && !binding.etFullName.hasFocus()) {
                    binding.etFullName.setText(finalName)
                }
                if (!firestorePhone.isNullOrBlank() && binding.etPhone.text?.toString() != firestorePhone && !binding.etPhone.hasFocus()) {
                    binding.etPhone.setText(firestorePhone)
                }
                if (firestoreDni != null && binding.etDni.text?.toString() != firestoreDni && !binding.etDni.hasFocus()) {
                    binding.etDni.setText(firestoreDni)
                }
                if (firestoreAddress != null && binding.etAddress.text?.toString() != firestoreAddress && !binding.etAddress.hasFocus()) {
                    binding.etAddress.setText(firestoreAddress)
                }
                binding.tvProfileEmailDisplay.text = firestoreEmail
                binding.tvProfileInitial.text = if (finalName.isNotEmpty()) finalName[0].uppercaseChar().toString() else "?"

                if (!finalPhoto.isNullOrEmpty()) {
                    binding.ivProfileImage.visibility = View.VISIBLE
                    if (finalPhoto != initialPhotoUrl) {
                        initialPhotoUrl = finalPhoto
                        Glide.with(this).load(finalPhoto).circleCrop().into(binding.ivProfileImage)
                    }
                } else {
                    initialPhotoUrl = null
                    binding.ivProfileImage.visibility = View.GONE
                }

                val allowDir = snapshot.getBoolean("allowDirectorySearch") ?: true
                val shareContact = snapshot.getBoolean("shareContactWithFriends") ?: false
                val msgPrivacy = com.gomezmart.app.data.MessagePrivacy.fromValue(snapshot.getString("messagePrivacy"))

                isUpdatingPrivacyUi = true
                binding.switchAllowDirectorySearch.isChecked = allowDir
                binding.switchShareContactWithFriends.isChecked = shareContact
                currentMessagePrivacy = msgPrivacy
                binding.tvMessagePrivacyCurrent.text = msgPrivacy.label
                isUpdatingPrivacyUi = false

                appPrefs.edit().apply {
                    putBoolean("allow_directory_search", allowDir)
                    putBoolean("share_contact_with_friends", shareContact)
                    putString("message_privacy", msgPrivacy.value)
                    if (!firestorePhone.isNullOrBlank()) putString("user_phone", firestorePhone)
                    if (!firestoreDni.isNullOrBlank()) putString("user_dni", firestoreDni)
                    if (!firestoreAddress.isNullOrBlank()) putString("user_address", firestoreAddress)
                    apply()
                }

                val cloudCurrCode = snapshot.getString("currency_code")
                if (!cloudCurrCode.isNullOrBlank()) {
                    com.gomezmart.app.util.CurrencyManager.setCurrency(this@AccountSettingsActivity, com.gomezmart.app.util.CurrencyManager.findByCode(cloudCurrCode), syncToCloud = false)
                    updateCurrencyUI()
                }
            }

        // Datos personales: viven en users/{uid}/private/contact (solo el dueño los lee). Lo de
        // profile/info de arriba queda solo como respaldo de cuentas aún no migradas.
        contactRegistration?.remove()
        contactRegistration = com.gomezmart.app.util.UserProfileSyncHelper.privateContactRef(db, user.uid)
            .addSnapshotListener { snapshot, _ ->
                if (isFinishing || isDestroyed) return@addSnapshotListener
                val data = snapshot?.data ?: return@addSnapshotListener
                val sync = com.gomezmart.app.util.UserProfileSyncHelper
                val cPhone = sync.contactValue(listOf("phone", "user_phone", "phoneE164"), data)
                val cEmail = sync.contactValue(listOf("email", "user_email"), data)
                val cDni = (data["dni"] as? String) ?: (data["user_dni"] as? String)
                val cAddress = (data["address"] as? String) ?: (data["user_address"] as? String)
                if (!cPhone.isNullOrBlank() && binding.etPhone.text?.toString() != cPhone && !binding.etPhone.hasFocus()) {
                    binding.etPhone.setText(cPhone)
                }
                if (cDni != null && binding.etDni.text?.toString() != cDni && !binding.etDni.hasFocus()) {
                    binding.etDni.setText(cDni)
                }
                if (cAddress != null && binding.etAddress.text?.toString() != cAddress && !binding.etAddress.hasFocus()) {
                    binding.etAddress.setText(cAddress)
                }
                if (!cEmail.isNullOrBlank()) binding.tvProfileEmailDisplay.text = cEmail
                appPrefs.edit().apply {
                    if (!cPhone.isNullOrBlank()) putString("user_phone", cPhone)
                    if (!cDni.isNullOrBlank()) putString("user_dni", cDni)
                    if (!cAddress.isNullOrBlank()) putString("user_address", cAddress)
                    if (!cEmail.isNullOrBlank()) putString("user_email", cEmail)
                    apply()
                }
            }

        // Recalcular y mostrar el rol canónico único de la cuenta desde Firestore
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val resolved = kotlinx.coroutines.withTimeoutOrNull(4500L) {
                    com.gomezmart.app.util.AccountRoleResolver.recomputeFromCloudAndPersist(
                        context = this@AccountSettingsActivity,
                        db = db,
                        uid = user.uid,
                        userEmail = user.email,
                        force = true
                    )
                } ?: com.gomezmart.app.util.AccountRoleResolver.readCachedRole(this@AccountSettingsActivity)

                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    binding.tvUserAccountType.text = resolved.roleLabel.uppercase(Locale.ROOT)
                    try {
                        binding.tvUserAccountRoleIcon.text = resolved.icon
                    } catch (_: Exception) {}
                }
            } catch (_: Exception) {
                val fallback = com.gomezmart.app.util.AccountRoleResolver.readCachedRole(this@AccountSettingsActivity)
                withContext(Dispatchers.Main) {
                    if (!isFinishing && !isDestroyed) {
                        binding.tvUserAccountType.text = fallback.roleLabel.uppercase(Locale.ROOT)
                        try {
                            binding.tvUserAccountRoleIcon.text = fallback.icon
                        } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    private fun loadSavedSystems() {
        val user = auth.currentUser
        val isGuest = isGuestUser() || user == null || user.isAnonymous
        val userId = if (isGuest) "guest" else (user?.uid ?: "")
        val userEmail = if (isGuest) "" else (user?.email?.lowercase() ?: "")
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val roomDb = AppDatabase.getDatabase(this)
        val dynamicManager = com.gomezmart.app.utils.DynamicModuleManager(this)

        lifecycleScope.launch(Dispatchers.IO) {
            val items = mutableListOf<StoreModel>()

            // 1. Cargar desde SharedPreferences locales solo si tiene nombre real configurado (no en Modo Exploración vacío)
            try {
                val activeType = com.gomezmart.app.util.AccountRoleResolver.normalizeBusinessType(
                    bizPrefs.getString("business_type", null)
                )
                if (activeType.isNotEmpty() &&
                    !com.gomezmart.app.util.AuthBootstrapRepository.isExploringSystem(this@AccountSettingsActivity, activeType)
                ) {
                    val module = when(activeType) {
                        "HOTEL" -> com.gomezmart.app.utils.DynamicFeatureModule.HOTEL
                        "LOANS" -> com.gomezmart.app.utils.DynamicFeatureModule.LOANS
                        else -> com.gomezmart.app.utils.DynamicFeatureModule.PRODUCTS
                    }
                    val configuredName = bizPrefs.getString("${activeType}_name", "")
                        ?.takeIf { com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(it) }
                    if (dynamicManager.isModuleInstalled(module) && !configuredName.isNullOrBlank()) {
                        val activeLogo = bizPrefs.getString("${activeType}_logo_url", "")
                            ?.takeIf { it.isNotBlank() }
                            ?: if (activeType.equals("PRODUCTS", ignoreCase = true)) {
                                bizPrefs.getString("business_logo_url", "")?.takeIf { it.isNotBlank() }
                            } else {
                                null
                            }
                        val isOnline = if (isGuest) false else bizPrefs.getBoolean("is_online_store", false)

                        items.add(
                            StoreModel(
                                id = userId,
                                name = configuredName,
                                businessType = activeType,
                                logoUrl = activeLogo,
                                address = "",
                                phone = if (isOnline) "ONLINE" else "OFFLINE"
                            )
                        )
                    }
                }
            } catch (e: Exception) { }

            if (!isGuest && userId.isNotEmpty()) {
                // 2. Cargar desde Firestore settings con timeout (Solo cuentas registradas)
                try {
                    val settingsSnap = kotlinx.coroutines.withTimeoutOrNull(3000L) {
                        db.collection("users").document(userId).collection("settings").get().await()
                    }
                    settingsSnap?.documents?.forEach { doc ->
                        if (doc.id == "business") return@forEach
                        val name = doc.getString("business_name") 
                            ?: doc.getString("${doc.id}_name") 
                            ?: doc.getString("${doc.getString("business_type")}_name") 
                            ?: ""
                        val type = (doc.getString("business_type") ?: doc.id).uppercase()
                        val logo = doc.getString("business_logo_url")?.takeIf { it.isNotBlank() }
                            ?: doc.getString("${doc.id}_logo_url")?.takeIf { it.isNotBlank() }
                            ?: doc.getString("${type}_logo_url")?.takeIf { it.isNotBlank() }
                        val isOnlineStore = doc.getBoolean("is_online") ?: doc.getBoolean("is_online_store") ?: false

                        val module = when(type) {
                            "HOTEL" -> com.gomezmart.app.utils.DynamicFeatureModule.HOTEL
                            "LOANS" -> com.gomezmart.app.utils.DynamicFeatureModule.LOANS
                            else -> com.gomezmart.app.utils.DynamicFeatureModule.PRODUCTS
                        }
                        if (dynamicManager.isModuleInstalled(module) &&
                            com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(name)
                        ) {
                            items.add(
                                StoreModel(
                                    id = userId,
                                    name = name,
                                    businessType = type,
                                    logoUrl = logo,
                                    address = doc.getString("business_address") ?: "",
                                    phone = if (isOnlineStore) "ONLINE" else "OFFLINE"
                                )
                            )
                        }
                    }
                } catch (e: Exception) { }

                // 3. Cargar Colaboraciones de Firestore con timeout (Solo cuentas registradas)
                try {
                    val memberships = kotlinx.coroutines.withTimeoutOrNull(3000L) {
                        com.gomezmart.app.team.TeamRepository.loadMyMemberships(db, userId)
                    }.orEmpty()
                    memberships.forEach { m ->
                        items.add(
                            StoreModel(
                                id = m.ownerUid,
                                name = m.businessName,
                                businessType = m.businessType.uppercase(),
                                phone = "COLLAB",
                                description = m.roleLabel,
                                logoUrl = m.logoUrl.ifBlank { null }
                            )
                        )
                    }
                } catch (e: Exception) { }
            }

            // 4. Cargar sistemas con datos locales Room DB si aún no están listados (solo si el módulo está instalado)
            try {
                if (dynamicManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.LOANS)) {
                    val loansCount = roomDb.loanDao().getAllLoansOnce().size
                    val clientsCount = roomDb.loanDao().getAllClientsOnce().size
                    if ((loansCount > 0 || clientsCount > 0) && items.none { it.businessType.equals("LOANS", ignoreCase = true) }) {
                        val name = bizPrefs.getString("LOANS_name", "")?.takeIf { it.isNotBlank() } ?: "Sistema de Préstamos"
                        val logo = bizPrefs.getString("LOANS_logo_url", "")?.takeIf { it.isNotBlank() }
                        items.add(StoreModel(id = userId.ifEmpty { "guest" }, name = name, businessType = "LOANS", logoUrl = logo, phone = "OFFLINE"))
                    }
                }

                if (dynamicManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.HOTEL)) {
                    val roomsCount = roomDb.hotelDao().getAllRoomsOnce().size
                    val bookingsCount = roomDb.hotelDao().getAllBookingsOnce().size
                    if ((roomsCount > 0 || bookingsCount > 0) && items.none { it.businessType.equals("HOTEL", ignoreCase = true) }) {
                        val name = bizPrefs.getString("HOTEL_name", "")
                            ?.takeIf { com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(it) }
                            ?: tr(R.string.c_hospedaje_y_hotel)
                        val logo = bizPrefs.getString("HOTEL_logo_url", "")?.takeIf { it.isNotBlank() }
                        items.add(StoreModel(id = userId.ifEmpty { "guest" }, name = name, businessType = "HOTEL", logoUrl = logo, phone = "OFFLINE"))
                    }
                }

                if (dynamicManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.PRODUCTS)) {
                    val productsCount = roomDb.productDao().allProducts.size
                    val salesCount = roomDb.saleDao().allSales.size
                    val debtorsCount = roomDb.debtorDao().getAllDebtors().size
                    if ((productsCount > 0 || salesCount > 0 || debtorsCount > 0) && items.none { it.businessType.equals("PRODUCTS", ignoreCase = true) }) {
                        val name = bizPrefs.getString("PRODUCTS_name", "")
                            ?.takeIf { com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(it) }
                            ?: tr(R.string.c_tienda_de_productos)
                        val logo = bizPrefs.getString("PRODUCTS_logo_url", "")?.takeIf { it.isNotBlank() }
                            ?: bizPrefs.getString("business_logo_url", "")?.takeIf { it.isNotBlank() }
                        items.add(StoreModel(id = userId.ifEmpty { "guest" }, name = name, businessType = "PRODUCTS", logoUrl = logo, phone = "OFFLINE"))
                    }
                }
            } catch (e: Exception) { }

            val mergedByKey = LinkedHashMap<String, StoreModel>()
            items.forEach { candidate ->
                val key = "${candidate.businessType.uppercase()}_${candidate.id}"
                val existing = mergedByKey[key]
                if (existing == null) {
                    mergedByKey[key] = candidate
                } else {
                    mergedByKey[key] = existing.copy(
                        name = candidate.name.takeIf { it.isNotBlank() } ?: existing.name,
                        logoUrl = candidate.logoUrl?.takeIf { it.isNotBlank() } ?: existing.logoUrl,
                        address = candidate.address.takeIf { it.isNotBlank() } ?: existing.address,
                        phone = if (existing.phone == "COLLAB" || candidate.phone == "COLLAB") {
                            "COLLAB"
                        } else if (candidate.phone == "ONLINE" || existing.phone == "ONLINE") {
                            "ONLINE"
                        } else {
                            candidate.phone
                        }
                    )
                }
            }
            val fullList = mergedByKey.values.toList()
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                if (fullList.isEmpty()) {
                    binding.rvSavedSystems.visibility = View.GONE
                    binding.layoutEmptySystems.visibility = View.VISIBLE
                } else {
                    binding.rvSavedSystems.visibility = View.VISIBLE
                    binding.layoutEmptySystems.visibility = View.GONE
                    systemsAdapter.setItems(fullList)
                }
            }
        }
    }

    private fun setupListeners() {
        binding.btnChangeProfilePhoto.setOnClickListener { showPhotoOptionsDialog() }
        binding.btnSaveProfile.setOnClickListener { validateAndSaveProfile() }
        binding.btnSaveAccountPassword.setOnClickListener { validateAndSavePassword() }
        
        binding.layoutAddress.setEndIconOnClickListener { detectCurrentCity() }
        binding.btnLinkGoogle.setOnClickListener { startGoogleSignInForLinking() }

        binding.btnDownloadManagementSystem.setOnClickListener {
            val intent = Intent(this, DownloadedModulesActivity::class.java)
            startActivity(intent)
        }
        binding.btnManageAllModules.setOnClickListener {
            val intent = Intent(this, DownloadedModulesActivity::class.java)
            startActivity(intent)
        }

        binding.cardCheckUpdateAccount.setOnClickListener {
            Updater(this).checkAndDownload(autoCheck = false)
        }

        binding.cardViewChangelog.setOnClickListener {
            com.gomezmart.app.util.ChangelogDialogHelper.show(this)
        }

        binding.cardSwitchAccount.setOnClickListener {
            com.gomezmart.app.accountswitch.AccountSwitcherSheet.show(this)
        }
        binding.cardSignOutAccount.setOnClickListener { showSignOutConfirmationDialog() }
        binding.cardBuyerProfileSettings.setOnClickListener { showBuyerProfileOptions() }
        binding.cardOpenDeleteOptions.setOnClickListener {
            val intent = Intent(this, DeleteDataOrAccountActivity::class.java)
            startActivity(intent)
        }

        binding.switchAllowDirectorySearch.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingPrivacyUi) savePrivacySettings(allowDirectory = isChecked)
        }
        binding.switchShareContactWithFriends.setOnCheckedChangeListener { _, isChecked ->
            if (!isUpdatingPrivacyUi) savePrivacySettings(shareContact = isChecked)
        }
        binding.layoutMessagePrivacySelector.setOnClickListener {
            showMessagePrivacyDialog()
        }
        binding.layoutCurrencySelector.setOnClickListener {
            showCurrencySelectionDialog()
        }
        binding.tvLanguageCurrentDisplay.text = com.gomezmart.app.util.AppLanguage.current(this).label
        binding.layoutLanguageSelector.setOnClickListener {
            // Reinicia desde la pantalla de inicio para que todas las pantallas tomen el idioma.
            com.gomezmart.app.util.AppLanguage.showChooser(this, restartTo = SplashActivity::class.java)
        }
    }

    private fun updateCurrencyUI() {
        val currency = com.gomezmart.app.util.CurrencyManager.getCurrency(this)
        binding.tvCurrencyFlagEmoji.text = currency.flagEmoji
        binding.tvCurrencyCurrentDisplay.text = currency.displayName
    }

    private fun showCurrencySelectionDialog() {
        val options = com.gomezmart.app.util.CurrencyManager.ALL_CURRENCIES
        val labels = options.map { "${it.flagEmoji}  ${it.displayName}" }.toTypedArray()
        val current = com.gomezmart.app.util.CurrencyManager.getCurrency(this)
        val currentIndex = com.gomezmart.app.util.CurrencyManager.indexOf(current)

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_selecciona_tu_pais_y_moneda))
            .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
                val chosen = options[which]
                com.gomezmart.app.util.CurrencyManager.setCurrency(this, chosen, syncToCloud = true)
                updateCurrencyUI()
                Toast.makeText(this, tr(R.string.c_moneda_actualizada_a, chosen.displayName), Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun showMessagePrivacyDialog() {
        val options = com.gomezmart.app.data.MessagePrivacy.entries
        val labels = options.map { it.label }.toTypedArray()
        val currentIndex = options.indexOf(currentMessagePrivacy).coerceAtLeast(0)

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_quien_puede_enviarme_mensajes))
            .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
                val chosen = options[which]
                currentMessagePrivacy = chosen
                binding.tvMessagePrivacyCurrent.text = chosen.label
                savePrivacySettings(messagePrivacy = chosen)
                dialog.dismiss()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun savePrivacySettings(
        allowDirectory: Boolean = binding.switchAllowDirectorySearch.isChecked,
        shareContact: Boolean = binding.switchShareContactWithFriends.isChecked,
        messagePrivacy: com.gomezmart.app.data.MessagePrivacy = currentMessagePrivacy
    ) {
        val userId = auth.currentUser?.uid ?: return
        if (isGuestUser()) return

        getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
            .putBoolean("allow_directory_search", allowDirectory)
            .putBoolean("share_contact_with_friends", shareContact)
            .putString("message_privacy", messagePrivacy.value)
            .apply()

        lifecycleScope.launch {
            try {
                com.gomezmart.app.util.UserProfileSyncHelper.updatePartialProfileSafely(
                    db = db,
                    uid = userId,
                    allowDirectorySearch = allowDirectory,
                    shareContactWithFriends = shareContact,
                    messagePrivacy = messagePrivacy.value,
                    deduplicate = false,
                    awaitCompletion = true
                )
                Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_privacidad_actualizada), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_no_se_pudo_guardar_privacidad_en), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun validateAndSavePassword() {
        if (requireLoginForGuest(tr(R.string.c_configurar_una_contrasena))) return
        val newPassword = binding.etAccountPassword.text.toString().trim()
        if (newPassword.length < 6) {
            Toast.makeText(this, tr(R.string.c_la_contrasena_debe_tener_al_menos), Toast.LENGTH_SHORT).show()
            return
        }

        val user = auth.currentUser ?: return
        val loading = AlertDialog.Builder(this).setMessage(tr(R.string.c_guardando_contrasena)).setCancelable(false).show()

        val isEmailLinked = user.providerData.any { it.providerId == EmailAuthProvider.PROVIDER_ID }

        if (isEmailLinked) {
            user.updatePassword(newPassword).addOnCompleteListener { task ->
                loading.dismiss()
                if (task.isSuccessful) {
                    Toast.makeText(this, tr(R.string.c_contrasena_actualizada_con_exito), Toast.LENGTH_SHORT).show()
                    binding.etAccountPassword.setText("")
                } else {
                    Toast.makeText(this, tr(R.string.c_error, task.exception?.message), Toast.LENGTH_LONG).show()
                }
            }
        } else {
            val email = user.email ?: run {
                loading.dismiss()
                Toast.makeText(this, tr(R.string.c_no_se_encontro_correo_electronico_asocia), Toast.LENGTH_SHORT).show()
                return
            }
            val credential = EmailAuthProvider.getCredential(email, newPassword)
            user.linkWithCredential(credential).addOnCompleteListener { task ->
                loading.dismiss()
                if (task.isSuccessful) {
                    Toast.makeText(this, tr(R.string.c_contrasena_creada_y_vinculada_con_exito), Toast.LENGTH_SHORT).show()
                    binding.etAccountPassword.setText("")
                    updateGoogleLinkStatus()
                } else {
                    Toast.makeText(this, tr(R.string.c_error_al_crear_contrasena, task.exception?.message), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * Cuentas con correo y contraseña sin verificar: muestra el aviso y deja reenviar el enlace
     * (con espera de 60 s entre envíos). Recarga el usuario para ver si ya lo verificó.
     */
    private fun updateEmailVerificationNotice(user: com.google.firebase.auth.FirebaseUser) {
        val notice = binding.tvEmailVerificationNotice
        val usesPassword = user.providerData.any { it.providerId == EmailAuthProvider.PROVIDER_ID }
        if (user.isAnonymous || !usesPassword || user.isEmailVerified || user.email.isNullOrBlank()) {
            notice.visibility = View.GONE
            return
        }
        notice.visibility = View.VISIBLE
        user.reload().addOnSuccessListener {
            if (auth.currentUser?.isEmailVerified == true) notice.visibility = View.GONE
        }
        notice.setOnClickListener {
            val now = System.currentTimeMillis()
            if (now - lastVerificationEmailAt < 60_000L) {
                Toast.makeText(this, tr(R.string.c_ya_te_lo_enviamos_revisa_tu), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            lastVerificationEmailAt = now
            val current = auth.currentUser ?: return@setOnClickListener
            current.sendEmailVerification()
                .addOnSuccessListener {
                    Toast.makeText(this, tr(R.string.c_enlace_enviado_a_abrelo_y_vuelve, current.email), Toast.LENGTH_LONG).show()
                }
                .addOnFailureListener { e ->
                    lastVerificationEmailAt = 0L
                    Toast.makeText(this, tr(R.string.c_no_se_pudo_enviar, e.message), Toast.LENGTH_LONG).show()
                }
        }
    }

    private var lastVerificationEmailAt = 0L

    private fun showPhotoOptionsDialog() {
        if (requireLoginForGuest(tr(R.string.c_cambiar_tu_foto_de_perfil))) return
        val options = arrayOf("📸 Tomar Foto", tr(R.string.c_elegir_de_galeria))
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_cambiar_foto_de_perfil))
            .setItems(options) { _, which ->
                if (which == 0) checkCameraPermission() else pickImageLauncher.launch("image/*")
            }
            .show()
    }

    private fun checkCameraPermission() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 101)
        } else {
            launchCamera()
        }
    }

    private fun launchCamera() {
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        photoFile = File(getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES), "profile_edit_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.provider", photoFile!!)
        intent.putExtra(MediaStore.EXTRA_OUTPUT, uri)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        takePhotoLauncher.launch(intent)
    }

    private fun detectCurrentCity() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 202)
            return
        }

        val loading = AlertDialog.Builder(this).setMessage(tr(R.string.c_detectando_ubicacion)).show()
        
        LocationServices.getFusedLocationProviderClient(this).lastLocation.addOnSuccessListener { loc ->
            loading.dismiss()
            if (loc != null) {
                try {
                    val geocoder = Geocoder(this, Locale.getDefault())
                    val addresses = geocoder.getFromLocation(loc.latitude, loc.longitude, 1)
                    if (!addresses.isNullOrEmpty()) {
                        val addr = addresses[0]
                        val city = addr.locality ?: addr.subAdminArea ?: ""
                        val state = addr.adminArea ?: ""
                        val country = addr.countryName ?: ""
                        val postalCode = addr.postalCode ?: ""
                        
                        val displayText = listOfNotNull(city, state, country, postalCode)
                            .filter { it.isNotEmpty() }
                            .joinToString(", ")
                        
                        binding.etAddress.setText(displayText)
                        Toast.makeText(this, tr(R.string.c_ubicacion_detectada, city), Toast.LENGTH_SHORT).show()
                    }
                } catch (e: Exception) {
                    Toast.makeText(this, tr(R.string.c_error_al_obtener_ciudad), Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, tr(R.string.c_no_se_pudo_obtener_ubicacion_gps), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun validateAndSaveProfile() {
        if (requireLoginForGuest(tr(R.string.c_guardar_tu_perfil_en_la_nube))) return
        val fullName = binding.etFullName.text.toString().trim()
        val phone = binding.etPhone.text.toString().trim()
        val dni = binding.etDni.text.toString().trim()
        val address = binding.etAddress.text.toString().trim()

        if (fullName.isEmpty() || phone.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_nombre_y_celular_son_obligatorios), Toast.LENGTH_SHORT).show()
            return
        }

        saveAllProfileInfo(fullName, phone, dni, address)
    }

    private fun saveAllProfileInfo(fullName: String, phone: String, dni: String, address: String) {
        if (isGuestUser()) return
        val loading = AlertDialog.Builder(this).setMessage(tr(R.string.c_guardando_cambios_de_cuenta)).setCancelable(false).show()
        // Se leen en el hilo principal antes de lanzar el trabajo en segundo plano.
        val allowDirectorySearch = binding.switchAllowDirectorySearch.isChecked
        val shareContactWithFriends = binding.switchShareContactWithFriends.isChecked

        lifecycleScope.launch {
            try {
                val user = auth.currentUser ?: run {
                    loading.dismiss()
                    return@launch
                }
                val userId = user.uid
                val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)

                val normalizedPhone = com.gomezmart.app.util.IdentityGovernanceClient.normalizePhoneE164(phone)
                if (phone.isNotBlank() && normalizedPhone.isBlank()) {
                    loading.dismiss()
                    Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_ingresa_un_numero_de_celular_valido), Toast.LENGTH_LONG).show()
                    return@launch
                }
                val phoneToSave = normalizedPhone.ifBlank { phone.trim() }

                var finalPhotoUrl = initialPhotoUrl?.trim().orEmpty()

                selectedPhotoUri?.let { uri ->
                    val file = if (uri.scheme == "file") File(uri.path!!) else withContext(Dispatchers.IO) { saveUriToFile(uri) }
                    file?.let {
                        val path = "profiles/$userId/profile_edit.jpg"
                        finalPhotoUrl = SupabaseManager.uploadImage(com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET, path, it) ?: finalPhotoUrl
                    }
                }

                // 1. Validar y reclamar identidad canónica en el servidor (libera teléfono anterior y bloquea duplicados)
                val claimOutcome = com.gomezmart.app.util.IdentityGovernanceClient.claimUserIdentity(
                    displayName = fullName,
                    email = user.email.orEmpty(),
                    phone = phoneToSave,
                    allowDirectorySearch = allowDirectorySearch,
                    shareContactWithFriends = shareContactWithFriends,
                    photoUrl = finalPhotoUrl
                )

                when (claimOutcome) {
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.AlreadyExists -> {
                        loading.dismiss()
                        AlertDialog.Builder(this@AccountSettingsActivity)
                            .setTitle(tr(R.string.c_numero_ya_registrado))
                            .setMessage(claimOutcome.message)
                            .setPositiveButton(tr(R.string.c_entendido), null)
                            .show()
                        return@launch
                    }
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.InvalidArgument -> {
                        loading.dismiss()
                        Toast.makeText(this@AccountSettingsActivity, claimOutcome.message, Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.Success -> {
                        if (claimOutcome.username.isNotBlank()) {
                            appPrefs.edit().putString("user_username", claimOutcome.username).apply()
                        }
                    }
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.TransientError -> {
                        // Fallback seguro si no hay conexión momentánea con Cloud Functions: verificar por E.164 antes de guardar
                        val oldPhone = com.gomezmart.app.util.IdentityGovernanceClient.normalizePhoneE164(
                            appPrefs.getString("user_phone", "")
                        )
                        if (phoneToSave.isNotBlank() && phoneToSave != oldPhone) {
                            // Las reglas prohíben listar `users`: si la consulta es rechazada no se bloquea el guardado
                            // (la unicidad real del teléfono la garantiza claimUserIdentity en el servidor).
                            val duplicatePhoneQuery = runCatching {
                                db.collection("users")
                                .whereEqualTo("phoneE164", phoneToSave)
                                .get().await()
                            }.getOrNull()
                            val duplicate = duplicatePhoneQuery?.documents?.find {
                                it.id != userId && it.getString("accountStatus") !in setOf("DELETED", "MERGED")
                            }
                            if (duplicate != null) {
                                loading.dismiss()
                                Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_este_numero_de_celular_ya_esta), Toast.LENGTH_LONG).show()
                                return@launch
                            }
                        }
                    }
                }

                // 2. Escritura atómica y no destructiva sobre users/{uid} + users/{uid}/profile/info
                com.gomezmart.app.util.UserProfileSyncHelper.updatePartialProfileSafely(
                    db = db,
                    uid = userId,
                    fullName = fullName,
                    email = user.email?.takeIf { it.isNotBlank() },
                    phone = phoneToSave,
                    dni = dni,
                    address = address,
                    photoUrl = finalPhotoUrl.takeIf { it.isNotBlank() },
                    allowDirectorySearch = allowDirectorySearch,
                    shareContactWithFriends = shareContactWithFriends,
                    messagePrivacy = currentMessagePrivacy.value,
                    allowClearDniAndAddress = true,
                    deduplicate = false,
                    awaitCompletion = true
                )

                appPrefs.edit().apply {
                    putString("user_full_name", fullName)
                    if (finalPhotoUrl.isNotBlank()) putString("user_photo_url", finalPhotoUrl)
                    putString("user_phone", phoneToSave)
                    putString("user_dni", dni)
                    putString("user_address", address)
                    apply()
                }
                selectedPhotoUri = null

                withContext(Dispatchers.Main) {
                    loading.dismiss()
                    Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_informacion_de_cuenta_actualizada), Toast.LENGTH_SHORT).show()
                    loadUserData()
                }

            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    loading.dismiss()
                    Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_error, e.message), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun saveUriToFile(uri: Uri): File? {
        return try {
            val file = File(cacheDir, "temp_account_settings_profile.jpg")
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            inputStream.use { input -> file.outputStream().use { output -> input.copyTo(output) } }
            file
        } catch (e: Exception) { null }
    }

    private fun switchSystem(store: StoreModel) {
        ensureModuleInstalled(store.businessType) {
            if (store.phone == "COLLAB") {
                switchToCollaborativeEnvironment(store.id, store.businessType, store.name, store.logoUrl)
                return@ensureModuleInstalled
            }

            val loading = AlertDialog.Builder(this)
                .setMessage(tr(R.string.c_cambiando_a, store.name))
                .setCancelable(false)
                .show()

            lifecycleScope.launch {
                try {
                    if (!isGuestUser()) {
                        withContext(Dispatchers.IO) {
                            AppDatabase.getDatabase(this@AccountSettingsActivity).systemMaintenanceDao().clearBusinessDataOnly()
                        }
                    }

                    val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
                prefs.edit().apply {
                    putString("business_type", store.businessType)
                    putBoolean("is_collaborator_mode", false)
                    remove("collaborator_owner_id")
                    com.gomezmart.app.team.TeamAccess.clear(this@AccountSettingsActivity)
                    // Un nombre vacío o genérico no pisa el nombre real (antes la Tienda pasaba a "MI TIENDA").
                    if (com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(store.name)) {
                        putString("${store.businessType}_name", store.name)
                    }
                    if (!store.logoUrl.isNullOrEmpty()) {
                        putString("${store.businessType}_logo_url", store.logoUrl)
                    }
                    apply()
                }

                if (!isGuestUser()) {
                    SyncManager(this@AccountSettingsActivity).downloadBusinessSettingsFromCloud(store.businessType)
                    SyncManager(this@AccountSettingsActivity).downloadEverythingFromCloud {
                        if (!isFinishing && !isDestroyed) {
                            loading.dismiss()
                            val intent = Intent(this@AccountSettingsActivity, MainActivity::class.java)
                            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                            startActivity(intent)
                            finish()
                        }
                    }
                } else {
                    loading.dismiss()
                    val intent = Intent(this@AccountSettingsActivity, MainActivity::class.java)
                    intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                    startActivity(intent)
                    finish()
                }
                } catch (e: Exception) {
                    loading.dismiss()
                }
            }
        }
    }

    private fun switchToCollaborativeEnvironment(ownerId: String, businessType: String, name: String? = null, logo: String? = null) {
        val loading = AlertDialog.Builder(this)
            .setMessage(tr(R.string.c_entrando_como_colaborador))
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    AppDatabase.getDatabase(this@AccountSettingsActivity).systemMaintenanceDao().clearBusinessDataOnly()
                }

                getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit().apply {
                    putBoolean("is_collaborator_mode", true)
                    putString("collaborator_owner_id", ownerId)
                    putString("business_type", businessType)
                    apply()
                }

                val collabPrefs = getSharedPreferences("CollabPermissions", MODE_PRIVATE)
                collabPrefs.edit().clear().apply()
                collabPrefs.edit().apply {
                    if (name != null) putString("collab_business_name", name)
                    if (logo != null) putString("collab_business_logo", logo)
                    apply()
                }

                // Mis permisos en ese negocio (sin ellos no se sincroniza lo que no puedo ver).
                val db = com.google.firebase.firestore.FirebaseFirestore.getInstance()
                if (!com.gomezmart.app.team.TeamAccess.prepare(this@AccountSettingsActivity, db, ownerId)) {
                    getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                        .putBoolean("is_collaborator_mode", false).remove("collaborator_owner_id").apply()
                    loading.dismiss()
                    android.widget.Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_ya_no_tienes_acceso_a_ese), android.widget.Toast.LENGTH_LONG).show()
                    return@launch
                }
                getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit().putString("local_data_owner_uid", ownerId).apply()

                SyncManager(this@AccountSettingsActivity).downloadEverythingFromCloud {
                    if (!isFinishing && !isDestroyed) {
                        loading.dismiss()
                        val intent = Intent(this@AccountSettingsActivity, MainActivity::class.java)
                        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        startActivity(intent)
                        finish()
                    }
                }
            } catch (e: Exception) {
                loading.dismiss()
            }
        }
    }

    private fun showSignOutConfirmationDialog() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_cerrar_sesion_2))
            .setMessage(tr(R.string.c_estas_seguro_de_que_deseas_cerrar))
            .setPositiveButton(tr(R.string.c_si_cerrar_sesion)) { _, _ ->
                signOutAndGoToLogin()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun signOutAndGoToLogin() {
        lifecycleScope.launch {
            try {
                SessionManager.signOutCompletely(this@AccountSettingsActivity, forgetFromAccountSwitcher = true)

                val intent = Intent(this@AccountSettingsActivity, LoginActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(intent)
                finish()
            } catch (e: Exception) {
                Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_error_al_cerrar_sesion, e.message), Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        billingManager?.destroy()
        billingManager = null
        profileRegistration?.remove()
        contactRegistration?.remove()
        userRootRegistration?.remove()
    }

    private fun showOwnedBusinessOptionsDialog(store: StoreModel, ownedCount: Int, collabCount: Int) {
        if (auth.currentUser == null || isGuestUser()) return

        val options = mutableListOf<String>()
        if (ownedCount > 1) {
            options.add(tr(R.string.c_mostrar_como_negocio_principal_en_mi))
        }
        options.add(tr(R.string.c_eliminar_este_negocio_y_todos_sus))

        AlertDialog.Builder(this)
            .setTitle(store.name)
            .setItems(options.toTypedArray()) { _, which ->
                val chosen = options[which]
                if (chosen.startsWith("⭐")) {
                    setPrimaryBusinessForRole(store)
                } else {
                    confirmDeleteSingleBusiness(store, remainingOwnedCount = (ownedCount - 1).coerceAtLeast(0), collabCount = collabCount)
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun setPrimaryBusinessForRole(store: StoreModel) {
        val user = auth.currentUser ?: return
        val loading = AlertDialog.Builder(this).setMessage(tr(R.string.c_actualizando_rol_principal)).setCancelable(false).show()
        lifecycleScope.launch {
            try {
                val resolved = com.gomezmart.app.util.AccountRoleResolver.recomputeFromCloudAndPersist(
                    context = this@AccountSettingsActivity,
                    db = db,
                    uid = user.uid,
                    userEmail = user.email,
                    preferredBusinessTypeOverride = store.businessType,
                    force = true
                )
                loading.dismiss()
                binding.tvUserAccountType.text = resolved.roleLabel.uppercase(Locale.ROOT)
                try { binding.tvUserAccountRoleIcon.text = resolved.icon } catch (_: Exception) {}
                Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_tu_perfil_ahora_muestra, resolved.roleLabel), Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                loading.dismiss()
                Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_no_se_pudo_actualizar_el_negocio), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun confirmDeleteSingleBusiness(store: StoreModel, remainingOwnedCount: Int, collabCount: Int) {
        val user = auth.currentUser ?: return
        val msg = com.gomezmart.app.util.AccountRoleResolver.buildDeleteBusinessWarningMessage(
            businessName = store.name,
            remainingOwnedCount = remainingOwnedCount,
            activeCollabCount = collabCount
        )
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar, store.name))
            .setMessage(msg)
            .setPositiveButton(tr(R.string.c_si_eliminar_negocio)) { _, _ ->
                val loading = AlertDialog.Builder(this)
                    .setMessage(tr(R.string.c_eliminando_datos_de_y_actualizando_tu, store.name))
                    .setCancelable(false)
                    .show()
                lifecycleScope.launch {
                    try {
                        val updatedRole = com.gomezmart.app.util.AccountRoleResolver.deleteSingleBusiness(
                            context = this@AccountSettingsActivity,
                            db = db,
                            uid = user.uid,
                            userEmail = user.email,
                            businessType = store.businessType
                        )
                        loading.dismiss()
                        binding.tvUserAccountType.text = updatedRole.roleLabel.uppercase(Locale.ROOT)
                        try { binding.tvUserAccountRoleIcon.text = updatedRole.icon } catch (_: Exception) {}
                        loadSavedSystems()
                        Toast.makeText(
                            this@AccountSettingsActivity,
                            tr(R.string.c_negocio_eliminado_tu_rol_actual_es, updatedRole.roleLabel),
                            Toast.LENGTH_LONG
                        ).show()
                    } catch (e: Exception) {
                        loading.dismiss()
                        Toast.makeText(this@AccountSettingsActivity, tr(R.string.c_error_al_eliminar_negocio, e.message), Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    inner class SystemsAdapter(private val onClick: (StoreModel) -> Unit) : RecyclerView.Adapter<SystemsAdapter.ViewHolder>() {
        private var items = listOf<StoreModel>()
        fun setItems(list: List<StoreModel>) { items = list; notifyDataSetChanged() }

        inner class ViewHolder(val b: ItemBusinessProfileBinding) : RecyclerView.ViewHolder(b.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(ItemBusinessProfileBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            with(holder.b) {
                tvBusinessName.text = item.name

                if (item.phone == "COLLAB") {
                    tvBusinessType.text = tr(R.string.c_participando_como, item.description)
                    tvBusinessType.setTextColor(root.context.getColor(R.color.purple_600))
                    tvBusinessStatus.visibility = View.VISIBLE
                    tvBusinessStatus.text = tr(R.string.c_entorno_compartido)
                    tvBusinessStatus.setTextColor(root.context.getColor(R.color.sky_600))
                    btnBusinessOptions.visibility = View.GONE
                } else {
                    tvBusinessType.text = when(item.businessType) {
                        "HOTEL" -> tr(R.string.c_hospedaje_y_turismo)
                        "LOANS" -> tr(R.string.c_servicios_de_prestamos)
                        else -> tr(R.string.c_tienda_de_productos_2)
                    }
                    tvBusinessType.setTextColor(root.context.getColor(R.color.slate_500))

                    if (item.phone == "ONLINE") {
                        tvBusinessStatus.visibility = View.VISIBLE
                        tvBusinessStatus.text = tr(R.string.c_tienda_online_activa)
                        tvBusinessStatus.setTextColor(root.context.getColor(R.color.emerald_600))
                    } else {
                        tvBusinessStatus.visibility = View.GONE
                    }

                    val canManageOwned = !isGuestUser() && auth.currentUser != null
                    btnBusinessOptions.visibility = if (canManageOwned) View.VISIBLE else View.GONE
                    btnBusinessOptions.setOnClickListener {
                        val ownedCount = items.count { it.phone != "COLLAB" }
                        val collabCount = items.count { it.phone == "COLLAB" }
                        showOwnedBusinessOptionsDialog(item, ownedCount, collabCount)
                    }
                }

                val defaultSystemLogo = defaultSystemLogoFor(item.businessType)
                val logoUrl = item.logoUrl?.trim().orEmpty()
                if (logoUrl.isNotEmpty()) {
                    Glide.with(ivBusinessLogo.context)
                        .load(logoUrl)
                        .circleCrop()
                        .placeholder(defaultSystemLogo)
                        .error(defaultSystemLogo)
                        .into(ivBusinessLogo)
                } else {
                    Glide.with(ivBusinessLogo.context)
                        .load(defaultSystemLogo)
                        .circleCrop()
                        .into(ivBusinessLogo)
                }

                root.setOnClickListener { onClick(item) }
            }
        }
        override fun getItemCount() = items.size
    }

    private fun defaultSystemLogoFor(businessType: String?): Int = when (businessType?.uppercase()) {
        "HOTEL" -> R.drawable.logo_sistema_hoteles
        "LOANS" -> R.drawable.logo_sistema_prestamos
        else -> R.drawable.logo_sistema_productos
    }

    /** Ajustes → Perfil de comprador: editar o borrar (Ley 29733). */
    private fun showBuyerProfileOptions() {
        if (requireLoginForGuest(tr(R.string.c_gestionar_tu_perfil_de_comprador))) return
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_perfil_de_comprador))
            .setItems(arrayOf(tr(R.string.c_ver_o_editar), tr(R.string.c_borrar_mi_perfil_de_comprador))) { _, which ->
                if (which == 0) {
                    startActivity(com.gomezmart.app.buyer.BuyerProfileActivity.intent(this))
                } else {
                    confirmDeleteBuyerProfile()
                }
            }
            .setNegativeButton(tr(R.string.c_cerrar), null)
            .show()
    }

    private fun confirmDeleteBuyerProfile() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_borrar_tu_perfil_de_comprador))
            .setMessage(
                tr(R.string.c_borraremos_tu_nombre_real_tu_celular) +
                    tr(R.string.c_para_volver_a_pedir_tendras_que) +
                    tr(R.string.c_conservamos_solo_tu_historial_de_entrega) +
                    "de tu celular para que no se use en otra cuenta. Los pedidos ya hechos borran sus datos " +
                    "de entrega a los 30 días de cerrarse."
            )
            .setPositiveButton(tr(R.string.c_borrar)) { _, _ ->
                lifecycleScope.launch {
                    val r = com.gomezmart.app.buyer.BuyerProfileApi.deleteProfile()
                    Toast.makeText(
                        this@AccountSettingsActivity,
                        if (r.ok) tr(R.string.c_perfil_de_comprador_borrado) else r.message.ifBlank { tr(R.string.c_no_se_pudo_borrar_intenta_de) },
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }
}
