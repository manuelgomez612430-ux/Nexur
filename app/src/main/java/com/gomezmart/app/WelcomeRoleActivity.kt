package com.gomezmart.app

import com.gomezmart.app.team.TeamAccess
import com.gomezmart.app.team.TeamJoinFlow
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.databinding.ActivityWelcomeRoleBinding
import com.gomezmart.app.util.AccountRoleResolver
import com.gomezmart.app.util.AuthBootstrapRepository
import com.gomezmart.app.util.SessionManager
import com.gomezmart.app.utils.DynamicFeatureModule
import com.gomezmart.app.utils.DynamicModuleManager
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds
import com.gomezmart.app.util.tr

class WelcomeRoleActivity : BaseActivity() {

    private lateinit var binding: ActivityWelcomeRoleBinding
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseFirestore.getInstance()

    private data class ExploreSystemOption(
        val businessType: String,
        val title: String,
        val subtitle: String,
        val iconRes: Int
    )

    private val allExploreOptions = listOf(
        ExploreSystemOption(
            businessType = "PRODUCTS",
            title = "Tienda de Productos",
            subtitle = "Inventario, ventas rápidas y fiados",
            iconRes = R.drawable.logo_sistema_productos
        ),
        ExploreSystemOption(
            businessType = "HOTEL",
            title = "Hospedaje y Hotel",
            subtitle = "Habitaciones, reservas y huéspedes",
            iconRes = R.drawable.logo_sistema_hoteles
        ),
        ExploreSystemOption(
            businessType = "LOANS",
            title = "Servicios de Préstamos",
            subtitle = "Clientes, cuotas y control de cobros",
            iconRes = R.drawable.logo_sistema_prestamos
        )
    )

    private var hasCompletedInitialLoad = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivityWelcomeRoleBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.root, applyTop = true, applyBottom = true)
        binding.tvWelcomeVersion.text = tr(R.string.c_gomezmart_acceso_anticipado)

        checkExistingData()
        setupListeners()
    }

    override fun onResume() {
        super.onResume()
        if (hasCompletedInitialLoad && binding.layoutEnvironmentSelectionContent.visibility == View.VISIBLE) {
            checkExistingData(keepInlineOnEmpty = true)
        }
    }

    private fun checkExistingData(keepInlineOnEmpty: Boolean = false) {
        val user = auth.currentUser
        if (user == null || isGuestUser()) {
            binding.ivWelcomeLogo.visibility = View.VISIBLE
            binding.layoutLoadingSystems.visibility = View.GONE
            binding.layoutEnvironmentSelectionContent.visibility = View.GONE
            binding.layoutRoleSelectionContent.visibility = View.VISIBLE
            return
        }

        if (!keepInlineOnEmpty) {
            binding.ivWelcomeLogo.visibility = View.VISIBLE
            binding.layoutLoadingSystems.visibility = View.VISIBLE
            binding.layoutEnvironmentSelectionContent.visibility = View.GONE
            binding.layoutRoleSelectionContent.visibility = View.GONE
        }

        lifecycleScope.launch {
            try {
                // Arranque paralelo con caché de LoginActivity (0 ms si viene de Login, 1 RTT en arranque en frío)
                val allEnvironments = withTimeoutOrNull(8000.milliseconds) {
                    withContext(Dispatchers.IO) {
                        loadAllEnvironments(user)
                    }
                } ?: withContext(Dispatchers.IO) {
                    loadLocalEnvironmentsOnly(user)
                }

                binding.layoutLoadingSystems.visibility = View.GONE

                val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
                val currentName = appPrefs.getString("user_full_name", user.displayName)
                val currentEmail = appPrefs.getString("user_email", user.email)
                val currentRole = appPrefs.getString("user_role", null)

                // Si el perfil aún no tiene nombre y correo válidos, enviarlo a completar su perfil primero
                if (!SessionManager.isProfileComplete(currentName, currentEmail)) {
                    startActivity(Intent(this@WelcomeRoleActivity, ProfileSetupActivity::class.java))
                    finish()
                    return@launch
                }

                if (allEnvironments.isNotEmpty() || keepInlineOnEmpty) {
                    showInlineEnvironmentSelection(allEnvironments)
                } else if (currentRole == "BUYER") {
                    saveRoleAndProceed("BUYER")
                } else {
                    binding.ivWelcomeLogo.visibility = View.VISIBLE
                    binding.layoutEnvironmentSelectionContent.visibility = View.GONE
                    binding.layoutRoleSelectionContent.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                Log.e("WelcomeRoleActivity", "Error al verificar datos existentes: ${e.message}")
                binding.layoutLoadingSystems.visibility = View.GONE
                val localEnvs = withContext(Dispatchers.IO) { loadLocalEnvironmentsOnly(user) }
                if (localEnvs.isNotEmpty() || keepInlineOnEmpty) {
                    showInlineEnvironmentSelection(localEnvs)
                } else {
                    val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
                    val currentRole = appPrefs.getString("user_role", null)
                    if (currentRole == "BUYER") {
                        saveRoleAndProceed("BUYER")
                    } else {
                        binding.ivWelcomeLogo.visibility = View.VISIBLE
                        binding.layoutEnvironmentSelectionContent.visibility = View.GONE
                        binding.layoutRoleSelectionContent.visibility = View.VISIBLE
                    }
                }
            }
        }
    }

    private suspend fun loadAllEnvironments(user: FirebaseUser): List<EnvironmentItem> {
        val items = mutableListOf<EnvironmentItem>()
        val roomDb = AppDatabase.getDatabase(this)
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val dynamicManager = DynamicModuleManager(this)
        val lastActiveType = bizPrefs.getString("business_type", null)

        // Saneamiento silencioso de nombres genéricos guardados por versiones anteriores
        cleanupLegacyGenericNames(bizPrefs)

        // 0. Reutilizar caché paralela de LoginActivity (0 ms) o consultar todo en paralelo en 1 solo RTT
        val bootstrap = AuthBootstrapRepository.peekValidBootstrap(user.uid)
            ?: AuthBootstrapRepository.fetchSessionBootstrap(db, user)

        val rootDoc = bootstrap.rootDoc
        val profileDoc = bootstrap.profileDoc?.takeIf { it.exists() } ?: rootDoc
        val settingsDocs = bootstrap.settingsDocs
        val collabMemberships = bootstrap.collabMemberships

        // Hidratar caché local del rol canónico inmediatamente para el header
        AccountRoleResolver.cacheFromFirestoreDoc(this, rootDoc)
            ?: AccountRoleResolver.cacheFromFirestoreDoc(this, profileDoc)

        // Sincronizar perfil local con los documentos ya descargados
        if (profileDoc != null && profileDoc.exists()) {
            try {
                val name = profileDoc.getString("name") ?: profileDoc.getString("user_full_name") ?: user.displayName ?: ""
                val rawProfilePhoto = profileDoc.getString("photoUrl") ?: profileDoc.getString("user_photo_url") ?: user.photoUrl?.toString() ?: ""
                // Datos personales: primero users/{uid}/private/contact; profile/info y raíz como respaldo.
                val sync = com.gomezmart.app.util.UserProfileSyncHelper
                val contactSources = arrayOf(sync.fetchPrivateContact(db, user.uid), profileDoc.data, rootDoc?.data)
                val email = sync.contactValue(listOf("email", "user_email"), *contactSources) ?: user.email ?: ""
                val phone = sync.contactValue(listOf("phone", "user_phone", "phoneE164"), *contactSources) ?: ""
                val dni = sync.contactValue(listOf("dni", "user_dni"), *contactSources) ?: ""
                val address = sync.contactValue(listOf("address", "user_address"), *contactSources) ?: ""
                val allowDir = profileDoc.getBoolean("allowDirectorySearch") ?: true
                val shareContact = profileDoc.getBoolean("shareContactWithFriends") ?: false
                val msgPrivacy = profileDoc.getString("messagePrivacy")

                val googlePhoto = user.providerData.firstOrNull { it.providerId == "google.com" }?.photoUrl?.toString()?.takeIf { it.isNotBlank() }
                    ?: GoogleSignIn.getLastSignedInAccount(this)?.photoUrl?.toString()?.takeIf { it.isNotBlank() }
                    ?: appPrefs.getString("google_photo_url", null)?.takeIf { it.isNotBlank() }

                if (!googlePhoto.isNullOrBlank()) {
                    appPrefs.edit().putString("google_photo_url", googlePhoto).apply()
                }

                val finalUserPhoto = googlePhoto ?: rawProfilePhoto
                val wasVerified = appPrefs.getBoolean("is_profile_verified", false)
                SessionManager.saveProfileLocally(
                    context = this,
                    fullName = name,
                    email = email,
                    phone = phone,
                    dni = dni,
                    address = address,
                    photoUrl = finalUserPhoto,
                    allowDirectorySearch = allowDir,
                    shareContactWithFriends = shareContact,
                    messagePrivacy = msgPrivacy,
                    verified = wasVerified || SessionManager.isProfileComplete(name, email)
                )
            } catch (_: Exception) {}
        }

        val rootBizType = (rootDoc?.getString("business_type") ?: rootDoc?.getString("businessType") ?: "").uppercase()
        val rootBizName = rootDoc?.getString("business_name")?.takeIf { AccountRoleResolver.isMeaningfulBusinessName(it) }
        val rootBizLogo = rootDoc?.getString("business_logo_url") ?: rootDoc?.getString("logoUrl")

        // Detección paralela (o 0 ms si `activeModules` ya está guardado)
        val cloudModules = AuthBootstrapRepository.detectCloudActiveModules(db, user.uid, rootDoc)

        // Los datos del teléfono solo cuentan como "mi sistema" si son míos: tras trabajar en el
        // equipo de otro negocio, la base local tiene datos del dueño, no del usuario.
        val localDataIsMine = bizPrefs.getString("local_data_owner_uid", null).let { it == null || it == user.uid }

        // --- 1. SISTEMA DE HOSPEDAJE (HOTEL) ---
        val localRooms = try { roomDb.hotelDao().getAllRoomsOnce().size } catch (_: Exception) { 0 }
        val localBookings = try { roomDb.hotelDao().getAllBookingsOnce().size } catch (_: Exception) { 0 }
        val hasHotelData = (localDataIsMine && (localRooms + localBookings) > 0) || cloudModules.hasHotel
        val hotelSettingDoc = settingsDocs.firstOrNull { it.id.equals("HOTEL", ignoreCase = true) }

        val rawHotelName = listOf(
            hotelSettingDoc?.getString("business_name"),
            hotelSettingDoc?.getString("name"),
            hotelSettingDoc?.getString("HOTEL_name"),
            bizPrefs.getString("HOTEL_name", null),
            if (rootBizType.contains("HOTEL")) rootBizName else null
        ).firstOrNull { AccountRoleResolver.isMeaningfulBusinessName(it) }?.trim()

        val isHotelConfigured = !rawHotelName.isNullOrBlank()
        if (hasHotelData || isHotelConfigured) {
            val hotelLogo: String? = hotelSettingDoc?.getString("business_logo_url")
                ?: hotelSettingDoc?.getString("HOTEL_logo_url")
                ?: bizPrefs.getString("HOTEL_logo_url", null)?.takeIf { it.isNotBlank() }
                ?: (if (rootBizType.contains("HOTEL")) rootBizLogo?.takeIf { it.isNotBlank() } else null)

            items.add(
                EnvironmentItem(
                    id = user.uid,
                    name = rawHotelName ?: "Sistema de Hospedaje",
                    businessType = "HOTEL",
                    logoUrl = hotelLogo,
                    isCollab = false,
                    isOnline = hotelSettingDoc?.getBoolean("is_online")
                        ?: hotelSettingDoc?.getBoolean("is_online_store")
                        ?: false,
                    hasData = hasHotelData,
                    isLastUsed = (lastActiveType == "HOTEL" && !bizPrefs.getBoolean("is_collaborator_mode", false)),
                    isInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.HOTEL),
                    isConfiguredBusiness = isHotelConfigured
                )
            )
        }

        // --- 2. SISTEMA DE PRÉSTAMOS (LOANS) ---
        // Nota: `debtors` pertenece a Tienda/Productos, NO a Préstamos.
        val localLoans = try { roomDb.loanDao().getAllLoansOnce().size } catch (_: Exception) { 0 }
        val localClients = try { roomDb.loanDao().getAllClientsOnce().size } catch (_: Exception) { 0 }
        val hasLoansData = (localDataIsMine && (localLoans + localClients) > 0) || cloudModules.hasLoans
        val loansSettingDoc = settingsDocs.firstOrNull { it.id.equals("LOANS", ignoreCase = true) }

        val rawLoansName = listOf(
            loansSettingDoc?.getString("business_name"),
            loansSettingDoc?.getString("name"),
            loansSettingDoc?.getString("LOANS_name"),
            bizPrefs.getString("LOANS_name", null),
            if (rootBizType.contains("LOAN")) rootBizName else null
        ).firstOrNull { AccountRoleResolver.isMeaningfulBusinessName(it) }?.trim()

        val isLoansConfigured = !rawLoansName.isNullOrBlank()
        if (hasLoansData || isLoansConfigured) {
            val loansLogo: String? = loansSettingDoc?.getString("business_logo_url")
                ?: loansSettingDoc?.getString("LOANS_logo_url")
                ?: bizPrefs.getString("LOANS_logo_url", null)?.takeIf { it.isNotBlank() }

            items.add(
                EnvironmentItem(
                    id = user.uid,
                    name = rawLoansName ?: "Sistema de Préstamos",
                    businessType = "LOANS",
                    logoUrl = loansLogo,
                    isCollab = false,
                    isOnline = loansSettingDoc?.getBoolean("is_online") ?: false,
                    hasData = hasLoansData,
                    isLastUsed = (lastActiveType == "LOANS" && !bizPrefs.getBoolean("is_collaborator_mode", false)),
                    isInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.LOANS),
                    isConfiguredBusiness = isLoansConfigured
                )
            )
        }

        // --- 3. SISTEMA DE TIENDA (PRODUCTS) ---
        val localProducts = try { roomDb.productDao().allProducts.size } catch (_: Exception) { 0 }
        val localSales = try { roomDb.saleDao().allSales.size } catch (_: Exception) { 0 }
        val localDebtors = try { roomDb.debtorDao().getAllDebtors().size } catch (_: Exception) { 0 }
        val hasProductsData = (localDataIsMine && (localProducts + localSales + localDebtors) > 0) || cloudModules.hasProducts
        val productsSettingDoc = settingsDocs.firstOrNull {
            it.id.equals("PRODUCTS", ignoreCase = true) || it.id.equals("STORE", ignoreCase = true)
        }

        val rawProductsName = listOf(
            productsSettingDoc?.getString("business_name"),
            productsSettingDoc?.getString("name"),
            productsSettingDoc?.getString("PRODUCTS_name"),
            bizPrefs.getString("PRODUCTS_name", null),
            if (rootBizType.contains("PRODUCT") || rootBizType.contains("STORE")) rootBizName else null
        ).firstOrNull { AccountRoleResolver.isMeaningfulBusinessName(it) }?.trim()

        val isProductsConfigured = !rawProductsName.isNullOrBlank()
        if (hasProductsData || isProductsConfigured) {
            val productsLogo: String? = productsSettingDoc?.getString("business_logo_url")
                ?: productsSettingDoc?.getString("PRODUCTS_logo_url")
                ?: bizPrefs.getString("PRODUCTS_logo_url", null)?.takeIf { it.isNotBlank() }

            items.add(
                EnvironmentItem(
                    id = user.uid,
                    name = rawProductsName ?: "Sistema de Tienda",
                    businessType = "PRODUCTS",
                    logoUrl = productsLogo,
                    isCollab = false,
                    isOnline = productsSettingDoc?.getBoolean("is_online")
                        ?: productsSettingDoc?.getBoolean("is_online_store")
                        ?: false,
                    hasData = hasProductsData,
                    isLastUsed = ((lastActiveType == "PRODUCTS" || lastActiveType == "STORE") &&
                        !bizPrefs.getBoolean("is_collaborator_mode", false)),
                    isInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.PRODUCTS),
                    isConfiguredBusiness = isProductsConfigured
                )
            )
        }

        // --- 4. COLABORACIONES ---
        collabMemberships.forEach { m ->
            val ownerId = m.ownerUid
            if (ownerId.isNotEmpty() && ownerId != user.uid) {
                val bType = m.businessType
                items.add(
                    EnvironmentItem(
                        id = ownerId,
                        name = m.businessName,
                        businessType = bType,
                        logoUrl = m.logoUrl.ifBlank { null },
                        isCollab = true,
                        role = m.roleLabel,
                        isOnline = true,
                        hasData = true,
                        isLastUsed = (lastActiveType == bType && bizPrefs.getBoolean("is_collaborator_mode", false)),
                        isInstalled = dynamicManager.isModuleInstalled(moduleFor(bType)),
                        isConfiguredBusiness = true
                    )
                )
            }
        }

        return items
            .distinctBy { "${it.businessType}_${it.id}_${it.isCollab}" }
            .sortedWith(
                compareBy<EnvironmentItem> { it.isCollab }
                    .thenByDescending { it.isConfiguredBusiness }
                    .thenByDescending { it.isLastUsed }
            )
    }

    private suspend fun loadLocalEnvironmentsOnly(user: FirebaseUser): List<EnvironmentItem> {
        val items = mutableListOf<EnvironmentItem>()
        val roomDb = AppDatabase.getDatabase(this)
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val dynamicManager = DynamicModuleManager(this)
        val lastActiveType = bizPrefs.getString("business_type", null)
        val localDataIsMine = bizPrefs.getString("local_data_owner_uid", null).let { it == null || it == user.uid }

        cleanupLegacyGenericNames(bizPrefs)

        try {
            val roomsCount = roomDb.hotelDao().getAllRoomsOnce().size
            val bookingsCount = roomDb.hotelDao().getAllBookingsOnce().size
            val hotelName = bizPrefs.getString("HOTEL_name", null)?.takeIf { AccountRoleResolver.isMeaningfulBusinessName(it) }?.trim()
            val hasHotelData = localDataIsMine && (roomsCount + bookingsCount) > 0
            if (hasHotelData || !hotelName.isNullOrBlank()) {
                items.add(
                    EnvironmentItem(
                        id = user.uid,
                        name = hotelName ?: "Sistema de Hospedaje",
                        businessType = "HOTEL",
                        logoUrl = bizPrefs.getString("HOTEL_logo_url", null),
                        isCollab = false,
                        isOnline = false,
                        hasData = hasHotelData,
                        isLastUsed = (lastActiveType == "HOTEL"),
                        isInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.HOTEL),
                        isConfiguredBusiness = !hotelName.isNullOrBlank()
                    )
                )
            }

            val loansCount = roomDb.loanDao().getAllLoansOnce().size
            val clientsCount = roomDb.loanDao().getAllClientsOnce().size
            val loansName = bizPrefs.getString("LOANS_name", null)?.takeIf { AccountRoleResolver.isMeaningfulBusinessName(it) }?.trim()
            val hasLoansData = localDataIsMine && (loansCount + clientsCount) > 0
            if (hasLoansData || !loansName.isNullOrBlank()) {
                items.add(
                    EnvironmentItem(
                        id = user.uid,
                        name = loansName ?: "Sistema de Préstamos",
                        businessType = "LOANS",
                        logoUrl = bizPrefs.getString("LOANS_logo_url", null),
                        isCollab = false,
                        isOnline = false,
                        hasData = hasLoansData,
                        isLastUsed = (lastActiveType == "LOANS"),
                        isInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.LOANS),
                        isConfiguredBusiness = !loansName.isNullOrBlank()
                    )
                )
            }

            val productsCount = roomDb.productDao().allProducts.size
            val salesCount = roomDb.saleDao().allSales.size
            val debtorsCount = roomDb.debtorDao().getAllDebtors().size
            val productsName = bizPrefs.getString("PRODUCTS_name", null)?.takeIf { AccountRoleResolver.isMeaningfulBusinessName(it) }?.trim()
            val hasProductsData = localDataIsMine && (productsCount + salesCount + debtorsCount) > 0
            if (hasProductsData || !productsName.isNullOrBlank()) {
                items.add(
                    EnvironmentItem(
                        id = user.uid,
                        name = productsName ?: "Sistema de Tienda",
                        businessType = "PRODUCTS",
                        logoUrl = bizPrefs.getString("PRODUCTS_logo_url", null),
                        isCollab = false,
                        isOnline = false,
                        hasData = hasProductsData,
                        isLastUsed = (lastActiveType == "PRODUCTS" || lastActiveType == "STORE"),
                        isInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.PRODUCTS),
                        isConfiguredBusiness = !productsName.isNullOrBlank()
                    )
                )
            }
        } catch (_: Exception) {}
        return items
    }

    private fun cleanupLegacyGenericNames(bizPrefs: android.content.SharedPreferences) {
        val editor = bizPrefs.edit()
        var changed = false
        for (type in listOf("HOTEL", "LOANS", "PRODUCTS")) {
            val saved = bizPrefs.getString("${type}_name", null)
            if (!saved.isNullOrBlank() && !AccountRoleResolver.isMeaningfulBusinessName(saved)) {
                editor.remove("${type}_name")
                changed = true
            }
        }
        if (changed) editor.apply()
    }

    private fun showInlineEnvironmentSelection(items: List<EnvironmentItem>) {
        val user = auth.currentUser
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val userName = appPrefs.getString("user_full_name", user?.displayName ?: "Usuario GoMezMart") ?: "Usuario GoMezMart"
        val userEmail = user?.email ?: appPrefs.getString("user_email", "") ?: ""

        binding.tvUserNameInline.text = userName
        binding.tvUserEmailInline.text = userEmail
        bindCanonicalRoleBadge()

        // Foto de perfil de usuario (priorizar foto personal / Google sobre logos de negocio)
        val googlePhoto = user?.providerData?.firstOrNull { it.providerId == "google.com" }?.photoUrl?.toString()?.takeIf { it.isNotBlank() }
            ?: GoogleSignIn.getLastSignedInAccount(this)?.photoUrl?.toString()?.takeIf { it.isNotBlank() }
            ?: appPrefs.getString("google_photo_url", null)?.takeIf { it.isNotBlank() }

        val localPhoto = appPrefs.getString("user_photo_url", null)?.takeIf { it.isNotBlank() }
            ?: user?.photoUrl?.toString()?.takeIf { it.isNotBlank() }

        val isBusinessLogo = !localPhoto.isNullOrBlank() && items.any { !it.logoUrl.isNullOrBlank() && it.logoUrl == localPhoto }

        val photoToDisplay = when {
            !googlePhoto.isNullOrBlank() -> googlePhoto
            !localPhoto.isNullOrBlank() && !isBusinessLogo -> localPhoto
            else -> null
        }

        binding.ivUserPhotoInline.visibility = View.VISIBLE
        if (!photoToDisplay.isNullOrEmpty()) {
            Glide.with(this)
                .load(photoToDisplay)
                .circleCrop()
                .placeholder(R.drawable.gomezmart_icon)
                .into(binding.ivUserPhotoInline)
        } else {
            val initials = getInitials(userName)
            binding.ivUserPhotoInline.setImageBitmap(createInitialsBitmap(initials))
        }

        binding.cardUserProfileInline.setOnClickListener {
            saveRoleAndProceed("BUYER")
        }

        binding.btnCancelAccountInline.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_cerrar_sesion_3))
                .setMessage(tr(R.string.c_deseas_salir_de_para_cambiar_de, userEmail))
                .setPositiveButton(tr(R.string.c_salir)) { _, _ ->
                    lifecycleScope.launch {
                        SessionManager.signOutCompletely(this@WelcomeRoleActivity, forgetFromAccountSwitcher = true)
                        startActivity(Intent(this@WelcomeRoleActivity, LoginActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        })
                        finish()
                    }
                }
                .setNegativeButton(tr(R.string.c_cancelar), null)
                .show()
        }

        val ownedItems = items.filter { !it.isCollab }
        val collabItems = items.filter { it.isCollab }
        val activeOwnedTypes = ownedItems.map { it.businessType }.toSet()
        val exploreItems = allExploreOptions.filter { it.businessType !in activeOwnedTypes }

        // Bloque 2: Tus sistemas activos
        if (ownedItems.isNotEmpty()) {
            binding.layoutOwnedSystemsSection.visibility = View.VISIBLE
            binding.rvEnvironmentsInline.layoutManager = LinearLayoutManager(this)
            binding.rvEnvironmentsInline.adapter = EnvironmentAdapter(
                list = ownedItems,
                onItemClick = { selectedItem -> selectEnvironmentAndLaunch(selectedItem) },
                onMoreClick = { selectedItem ->
                    showManageEnvironmentBottomSheet(selectedItem, ownedItems, collabItems.size)
                }
            )
        } else {
            binding.layoutOwnedSystemsSection.visibility = View.GONE
        }

        // Bloque 3: Equipos donde colaboras
        if (collabItems.isNotEmpty()) {
            binding.layoutCollabSystemsSection.visibility = View.VISIBLE
            binding.rvCollabEnvironments.layoutManager = LinearLayoutManager(this)
            binding.rvCollabEnvironments.adapter = EnvironmentAdapter(
                list = collabItems,
                onItemClick = { selectedItem -> selectEnvironmentAndLaunch(selectedItem) },
                onMoreClick = null
            )
        } else {
            binding.layoutCollabSystemsSection.visibility = View.GONE
        }

        // Unirme a un equipo con el código o QR que da el dueño
        binding.btnJoinTeamWithCode.setOnClickListener {
            TeamJoinFlow.start(this) {
                AuthBootstrapRepository.clearCache()
                recreate()
            }
        }

        // Bloque 4: Explorar otros sistemas (solo los restantes)
        if (exploreItems.isNotEmpty()) {
            binding.layoutExploreSystemsSection.visibility = View.VISIBLE
            binding.rvExploreSystems.layoutManager = LinearLayoutManager(this)
            binding.rvExploreSystems.adapter = ExploreSystemAdapter(exploreItems) { option ->
                launchExploreSystem(option.businessType)
            }
        } else {
            binding.layoutExploreSystemsSection.visibility = View.GONE
        }

        binding.ivWelcomeLogo.visibility = View.GONE
        binding.layoutLoadingSystems.visibility = View.GONE
        binding.layoutRoleSelectionContent.visibility = View.GONE
        binding.layoutEnvironmentSelectionContent.visibility = View.VISIBLE
        hasCompletedInitialLoad = true
    }

    private fun bindCanonicalRoleBadge() {
        val canonical = AccountRoleResolver.readCachedRole(this)
        val style = AccountRoleResolver.getVisualStyle(canonical.accountRole)
        binding.tvUserCanonicalRoleBadge.text = "${canonical.icon} ${canonical.roleLabel}"
        binding.tvUserCanonicalRoleBadge.setTextColor(style.textColor)
        binding.tvUserCanonicalRoleBadge.backgroundTintList = ColorStateList.valueOf(style.backgroundColor)
    }

    private fun launchExploreSystem(businessType: String) {
        ensureModuleInstalled(businessType) {
            AuthBootstrapRepository.setExploringSystem(this, businessType, true)

            getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                .putBoolean("is_profile_verified", true)
                .putString("last_active_interface", "BUSINESS")
                .putBoolean("is_guest", false)
                .putBoolean("login_in_progress", false)
                .apply()

            getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                .putBoolean("is_collaborator_mode", false)
                .putString("business_type", businessType)
                .apply()

            SessionManager.setLoginInProgress(this, false)
            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }

    private fun showManageEnvironmentBottomSheet(
        item: EnvironmentItem,
        allOwnedItems: List<EnvironmentItem>,
        collabCount: Int
    ) {
        val user = auth.currentUser ?: return
        val sheet = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.dialog_manage_environment, null)
        sheet.setContentView(view)

        val ivLogo = view.findViewById<ImageView>(R.id.ivSheetLogo)
        val tvTitle = view.findViewById<TextView>(R.id.tvSheetTitle)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvSheetSubtitle)
        val rowSetPrimary = view.findViewById<View>(R.id.rowSheetSetPrimary)
        val rowUninstall = view.findViewById<View>(R.id.rowSheetUninstallModule)
        val dividerDanger = view.findViewById<View>(R.id.dividerSheetDanger)
        val tvDangerHeader = view.findViewById<TextView>(R.id.tvSheetDangerHeader)
        val tvDeleteIcon = view.findViewById<TextView>(R.id.tvSheetDeleteIcon)
        val tvDeleteTitle = view.findViewById<TextView>(R.id.tvSheetDeleteTitle)
        val tvDeleteSubtitle = view.findViewById<TextView>(R.id.tvSheetDeleteSubtitle)
        val rowDelete = view.findViewById<View>(R.id.rowSheetDeleteAllData)

        val defaultLogo = defaultLogoFor(item.businessType)
        if (!item.logoUrl.isNullOrEmpty()) {
            Glide.with(this).load(item.logoUrl).circleCrop().placeholder(defaultLogo).error(defaultLogo).into(ivLogo)
        } else {
            Glide.with(this).load(defaultLogo).circleCrop().into(ivLogo)
        }

        tvTitle.text = item.name
        tvSubtitle.text = formatEnvironmentStatusSubtitle(item)

        val configuredOwnedCount = allOwnedItems.count { it.isConfiguredBusiness }
        val showSetPrimary = item.isConfiguredBusiness && configuredOwnedCount >= 2
        val showUninstall = item.isInstalled
        rowSetPrimary.visibility = if (showSetPrimary) View.VISIBLE else View.GONE
        rowUninstall.visibility = if (showUninstall) View.VISIBLE else View.GONE

        val hasSafeActionsAbove = showSetPrimary || showUninstall
        dividerDanger.visibility = if (hasSafeActionsAbove) View.VISIBLE else View.GONE

        if (item.isConfiguredBusiness) {
            tvDangerHeader.visibility = View.VISIBLE
            tvDangerHeader.text = tr(R.string.c_zona_de_peligro)
            tvDeleteIcon.text = "⚠️"
            tvDeleteTitle.text = tr(R.string.c_eliminar_negocio_y_todos_sus_datos)
            tvDeleteSubtitle.text = tr(R.string.c_accion_irreversible_requerira_escribir_e)
        } else {
            tvDangerHeader.visibility = if (hasSafeActionsAbove) View.VISIBLE else View.GONE
            tvDangerHeader.text = tr(R.string.c_limpieza_de_datos)
            tvDeleteIcon.text = "🗑️"
            tvDeleteTitle.text = tr(R.string.c_limpiar_datos_de_prueba)
            tvDeleteSubtitle.text = tr(R.string.c_borra_los_registros_de_prueba_de)
        }

        rowSetPrimary.setOnClickListener {
            sheet.dismiss()
            val loading = AlertDialog.Builder(this)
                .setMessage(tr(R.string.c_actualizando_negocio_principal))
                .setCancelable(false)
                .show()
            lifecycleScope.launch {
                try {
                    val resolved = AccountRoleResolver.recomputeFromCloudAndPersist(
                        context = this@WelcomeRoleActivity,
                        db = db,
                        uid = user.uid,
                        userEmail = user.email,
                        preferredBusinessTypeOverride = item.businessType,
                        force = true
                    )
                    if (!isFinishing && !isDestroyed) {
                        loading.dismiss()
                        bindCanonicalRoleBadge()
                        Toast.makeText(
                            this@WelcomeRoleActivity,
                            tr(R.string.c_tu_perfil_ahora_muestra_2, resolved.roleLabel),
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                } catch (_: Exception) {
                    if (!isFinishing && !isDestroyed) {
                        loading.dismiss()
                        Toast.makeText(this@WelcomeRoleActivity, tr(R.string.c_no_se_pudo_actualizar_el_negocio), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        rowUninstall.setOnClickListener {
            sheet.dismiss()
            showUninstallModuleConfirmation(item)
        }

        rowDelete.setOnClickListener {
            sheet.dismiss()
            showDeleteSystemDataConfirmation(
                item = item,
                user = user,
                configuredOwnedCount = configuredOwnedCount,
                collabCount = collabCount
            )
        }

        sheet.show()
    }

    private fun showUninstallModuleConfirmation(item: EnvironmentItem) {
        val friendlyName = systemFriendlyName(item.businessType)
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_desinstalar_modulo_del_telefono))
            .setMessage(
                tr(R.string.c_se_liberara_espacio_en_este_dispositivo, friendlyName) +
                    "Tus datos y tu negocio en la nube se conservan intactos y podrás volver a descargarlo cuando quieras."
            )
            .setPositiveButton(tr(R.string.c_desinstalar_modulo)) { _, _ ->
                DynamicModuleManager(this).uninstallSystemCompletely(moduleFor(item.businessType))
                Toast.makeText(
                    this,
                    tr(R.string.c_modulo_de_desinstalado_tus_datos_en, friendlyName),
                    Toast.LENGTH_LONG
                ).show()
                checkExistingData(keepInlineOnEmpty = true)
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun showDeleteSystemDataConfirmation(
        item: EnvironmentItem,
        user: FirebaseUser,
        configuredOwnedCount: Int,
        collabCount: Int
    ) {
        val friendlyName = systemFriendlyName(item.businessType)
        val dataDetails = when (item.businessType) {
            "HOTEL" -> "Habitaciones, reservas, huéspedes, configuración y colaboradores de este sistema."
            "LOANS" -> "Clientes, préstamos, pagos, configuración y colaboradores de este sistema."
            else -> "Productos, ventas, fiados, tienda online, configuración y colaboradores de este sistema."
        }

        val sheetBinding = com.gomezmart.app.databinding.BottomSheetDeleteBusinessBinding.inflate(layoutInflater)
        val dialog = BottomSheetDialog(this)
        dialog.setContentView(sheetBinding.root)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<android.widget.FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
            if (sheet != null) {
                val behavior = com.google.android.material.bottomsheet.BottomSheetBehavior.from(sheet)
                behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }
        val baseBottom = sheetBinding.contentDeleteBusiness.paddingBottom
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(sheetBinding.contentDeleteBusiness) { v, insets ->
            val bottomInset = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.navigationBars() or
                    androidx.core.view.WindowInsetsCompat.Type.ime()
            ).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + bottomInset)
            insets
        }

        sheetBinding.tvDeleteBusinessSubtitle.text = "${item.name} · $friendlyName"
        sheetBinding.tvDeleteScopeDetails.text = dataDetails
        sheetBinding.btnCloseDeleteSheet.setOnClickListener { dialog.dismiss() }
        sheetBinding.btnCancelDeleteBusiness.setOnClickListener { dialog.dismiss() }

        if (item.isInstalled) {
            sheetBinding.switchAlsoUninstallModule.visibility = View.VISIBLE
            sheetBinding.switchAlsoUninstallModule.isChecked = true
        }

        if (item.isConfiguredBusiness) {
            val remainingOwned = (configuredOwnedCount - 1).coerceAtLeast(0)
            val roleImpactText = when {
                !item.isOnline ->
                    "Sin cambios, porque este negocio estaba en modo privado (sin publicar en el Mercado)."
                remainingOwned > 0 ->
                    "Se actualizará automáticamente a tu otro negocio publicado."
                collabCount > 0 ->
                    "Dejarás el rol público de dueño de «${item.name}» y pasarás a Colaborador."
                else ->
                    "Dejarás el rol público de dueño de «${item.name}» y volverás a Comprador."
            }
            sheetBinding.tvDeleteSheetTitle.text = tr(R.string.c_eliminar_negocio)
            sheetBinding.badgeIrreversible.visibility = View.VISIBLE
            sheetBinding.tvDeleteRoleImpact.text = roleImpactText
            sheetBinding.dotRoleImpact.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(
                    this,
                    if (item.isOnline && remainingOwned == 0) R.color.amber_600 else R.color.purple_600
                )
            )

            if (item.isInstalled) {
                sheetBinding.cardSafeUninstallOption.visibility = View.VISIBLE
                sheetBinding.cardSafeUninstallOption.setOnClickListener {
                    dialog.dismiss()
                    showUninstallModuleConfirmation(item)
                }
            }

            sheetBinding.layoutTypedConfirm.visibility = View.VISIBLE
            sheetBinding.btnConfirmDeleteBusiness.text = tr(R.string.c_eliminar_negocio)

            fun setConfirmEnabled(enabled: Boolean) {
                sheetBinding.btnConfirmDeleteBusiness.isEnabled = enabled
                sheetBinding.btnConfirmDeleteBusiness.backgroundTintList = ColorStateList.valueOf(
                    ContextCompat.getColor(this, if (enabled) R.color.red_600 else R.color.slate_200)
                )
                sheetBinding.btnConfirmDeleteBusiness.setTextColor(
                    ContextCompat.getColor(this, if (enabled) R.color.white else R.color.slate_400)
                )
            }
            setConfirmEnabled(false)

            sheetBinding.etConfirmDelete.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val matches = s?.toString()?.trim().equals("ELIMINAR", ignoreCase = true)
                    setConfirmEnabled(matches)
                }
                override fun afterTextChanged(s: android.text.Editable?) = Unit
            })

            val performConfirmedDelete = {
                if (sheetBinding.btnConfirmDeleteBusiness.isEnabled) {
                    val uninstall = item.isInstalled && sheetBinding.switchAlsoUninstallModule.isChecked
                    dialog.dismiss()
                    executeSystemDeletion(item, user, alsoUninstall = uninstall)
                }
            }
            sheetBinding.btnConfirmDeleteBusiness.setOnClickListener { performConfirmedDelete() }
            sheetBinding.etConfirmDelete.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_DONE) {
                    performConfirmedDelete()
                    true
                } else {
                    false
                }
            }
        } else {
            sheetBinding.tvDeleteSheetTitle.text = tr(R.string.c_limpiar_datos)
            sheetBinding.badgeIrreversible.visibility = View.GONE
            sheetBinding.cardSafeUninstallOption.visibility = View.GONE
            sheetBinding.layoutTypedConfirm.visibility = View.GONE
            sheetBinding.tvDeleteRoleImpact.text = tr(R.string.c_tu_perfil_publico_no_cambiara)
            sheetBinding.btnConfirmDeleteBusiness.text = tr(R.string.c_si_limpiar_datos_2)
            sheetBinding.btnConfirmDeleteBusiness.setOnClickListener {
                val uninstall = item.isInstalled && sheetBinding.switchAlsoUninstallModule.isChecked
                dialog.dismiss()
                executeSystemDeletion(item, user, alsoUninstall = uninstall)
            }
        }

        dialog.show()
    }

    private fun executeSystemDeletion(
        item: EnvironmentItem,
        user: FirebaseUser,
        alsoUninstall: Boolean
    ) {
        val loading = AlertDialog.Builder(this)
            .setMessage(tr(R.string.c_eliminando_datos_de_en_la_nube, item.name))
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            try {
                val updatedRole = AccountRoleResolver.deleteSingleBusiness(
                    context = this@WelcomeRoleActivity,
                    db = db,
                    uid = user.uid,
                    userEmail = user.email,
                    businessType = item.businessType
                )
                if (alsoUninstall) {
                    DynamicModuleManager(this@WelcomeRoleActivity).uninstallSystemCompletely(moduleFor(item.businessType))
                }
                if (!isFinishing && !isDestroyed) {
                    loading.dismiss()
                    bindCanonicalRoleBadge()
                    val toastMsg = if (item.isConfiguredBusiness) {
                        "Negocio eliminado. Tu rol actual es: ${updatedRole.roleLabel}"
                    } else {
                        "Datos de ${systemFriendlyName(item.businessType)} eliminados."
                    }
                    Toast.makeText(this@WelcomeRoleActivity, toastMsg, Toast.LENGTH_LONG).show()
                    checkExistingData(keepInlineOnEmpty = true)
                }
            } catch (e: Exception) {
                if (!isFinishing && !isDestroyed) {
                    loading.dismiss()
                    Toast.makeText(
                        this@WelcomeRoleActivity,
                        tr(R.string.c_error_al_eliminar_datos, e.message),
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    private fun moduleFor(businessType: String): DynamicFeatureModule = when (businessType.uppercase()) {
        "HOTEL" -> DynamicFeatureModule.HOTEL
        "LOANS" -> DynamicFeatureModule.LOANS
        else -> DynamicFeatureModule.PRODUCTS
    }

    private fun defaultLogoFor(businessType: String): Int = when (businessType.uppercase()) {
        "HOTEL" -> R.drawable.logo_sistema_hoteles
        "LOANS" -> R.drawable.logo_sistema_prestamos
        else -> R.drawable.logo_sistema_productos
    }

    private fun systemFriendlyName(businessType: String): String = when (businessType.uppercase()) {
        "HOTEL" -> "Hospedaje"
        "LOANS" -> "Préstamos"
        else -> "Tienda"
    }

    private fun formatEnvironmentStatusSubtitle(item: EnvironmentItem): String {
        val rubro = systemFriendlyName(item.businessType)
        return when {
            item.isCollab -> "$rubro · 🤝 Colaborador (${item.role})"
            item.isConfiguredBusiness && item.isOnline -> "$rubro · 🌐 Publicado · 👑 Dueño"
            item.isConfiguredBusiness -> "$rubro · 🔒 Gestión privada (Sin publicar)"
            else -> "$rubro · 🧪 Datos guardados · Sin publicar"
        }
    }

    private fun getInitials(name: String): String {
        val parts = name.trim().split("\\s+".toRegex()).filter { it.isNotEmpty() }
        return when {
            parts.size >= 2 -> "${parts[0].first().uppercaseChar()}${parts[1].first().uppercaseChar()}"
            parts.size == 1 && parts[0].isNotEmpty() -> "${parts[0].first().uppercaseChar()}"
            else -> "GM"
        }
    }

    private fun createInitialsBitmap(initials: String): Bitmap {
        val size = 120
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#7C3AED")
            style = Paint.Style.FILL
        }
        canvas.drawCircle(size / 2f, size / 2f, size / 2f, bgPaint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = size * 0.42f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val yPos = (canvas.height / 2f - (textPaint.descent() + textPaint.ascent()) / 2f)
        canvas.drawText(initials, canvas.width / 2f, yPos, textPaint)

        return bitmap
    }

    private fun selectEnvironmentAndLaunch(item: EnvironmentItem) {
        ensureModuleInstalled(item.businessType) {
            val appEdit = getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
            val bizEdit = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()

            appEdit.putBoolean("is_profile_verified", true)
            appEdit.putString("last_active_interface", "BUSINESS")

            if (item.isCollab) {
                appEdit.putString("user_role", "COLLABORATOR")
                bizEdit.putBoolean("is_collaborator_mode", true)
                bizEdit.putString("collaborator_owner_id", item.id)
                bizEdit.putString("collaborator_role", item.role)
                bizEdit.putString("business_type", item.businessType)

                getSharedPreferences("CollabPermissions", MODE_PRIVATE).edit()
                    .putString("collab_business_name", item.name)
                    .putString("collab_business_logo", item.logoUrl ?: "")
                    .apply()
            } else {
                AuthBootstrapRepository.setExploringSystem(this, item.businessType, false)
                appEdit.putString("user_role", "SELLER")
                bizEdit.putBoolean("is_collaborator_mode", false)
                bizEdit.putString("business_type", item.businessType)
                if (item.isConfiguredBusiness && AccountRoleResolver.isMeaningfulBusinessName(item.name)) {
                    bizEdit.putString("${item.businessType}_name", item.name)
                }
                if (!item.logoUrl.isNullOrEmpty()) {
                    bizEdit.putString("${item.businessType}_logo_url", item.logoUrl)
                }
            }

            appEdit.putBoolean("is_guest", false)
            appEdit.apply()
            bizEdit.apply()

            val user = auth.currentUser
            if (user != null && !isGuestUser()) {
                // Cambiar de entorno de navegación jamás sobrescribe el rol canónico;
                // solo sincroniza la caché canónica en segundo plano.
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        AccountRoleResolver.recomputeFromCloudAndPersist(
                            context = this@WelcomeRoleActivity,
                            db = db,
                            uid = user.uid,
                            userEmail = user.email
                        )
                    } catch (_: Exception) {}
                }

                val loading = AlertDialog.Builder(this)
                    .setView(android.widget.ProgressBar(this).apply { setPadding(50, 50, 50, 50) })
                    .setMessage(tr(R.string.c_sincronizando_datos_de, item.name))
                    .setCancelable(false)
                    .show()

                lifecycleScope.launch {
                    // Equipo: permisos del servidor antes de sincronizar, y nunca mezclar los datos
                    // locales de dos negocios distintos.
                    if (item.isCollab && !TeamAccess.prepare(this@WelcomeRoleActivity, db, item.id)) {
                        getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                            .putBoolean("is_collaborator_mode", false)
                            .remove("collaborator_owner_id")
                            .apply()
                        loading.dismiss()
                        Toast.makeText(this@WelcomeRoleActivity, tr(R.string.c_ya_no_formas_parte_del_equipo, item.name), Toast.LENGTH_LONG).show()
                        AuthBootstrapRepository.clearCache()
                        recreate()
                        return@launch
                    }
                    if (!item.isCollab) TeamAccess.clear(this@WelcomeRoleActivity)
                    TeamAccess.ensureLocalDataBelongsTo(this@WelcomeRoleActivity, if (item.isCollab) item.id else user.uid, item.isCollab)
                    SyncManager(this@WelcomeRoleActivity).downloadEverythingFromCloud {
                        if (!isFinishing && !isDestroyed) {
                            SessionManager.setLoginInProgress(this@WelcomeRoleActivity, false)
                            loading.dismiss()
                            startActivity(Intent(this@WelcomeRoleActivity, MainActivity::class.java))
                            finish()
                        }
                    }
                }
            } else {
                SessionManager.setLoginInProgress(this, false)
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            }
        }
    }

    inner class EnvironmentAdapter(
        private val list: List<EnvironmentItem>,
        private val onItemClick: (EnvironmentItem) -> Unit,
        private val onMoreClick: ((EnvironmentItem) -> Unit)?
    ) : RecyclerView.Adapter<EnvironmentAdapter.ViewHolder>() {

        inner class ViewHolder(val view: View) : RecyclerView.ViewHolder(view) {
            val ivLogo: ImageView = view.findViewById(R.id.ivEnvLogo)
            val tvName: TextView = view.findViewById(R.id.tvEnvName)
            val tvRole: TextView = view.findViewById(R.id.tvEnvRole)
            val tvMetaLine: TextView = view.findViewById(R.id.tvEnvMetaLine)
            val btnMoreOptions: ImageButton = view.findViewById(R.id.btnEnvMoreOptions)
            val tvArrow: TextView = view.findViewById(R.id.tvEnvArrow)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_select_environment, parent, false)
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = list[position]
            val ctx = holder.itemView.context
            holder.tvName.text = item.name
            holder.tvRole.text = formatEnvironmentStatusSubtitle(item)

            when {
                item.isCollab -> holder.tvRole.setTextColor(ContextCompat.getColor(ctx, R.color.purple_600))
                item.isConfiguredBusiness && item.isOnline -> holder.tvRole.setTextColor(ContextCompat.getColor(ctx, R.color.emerald_600))
                item.isConfiguredBusiness -> holder.tvRole.setTextColor(Color.parseColor("#B45309"))
                else -> holder.tvRole.setTextColor(ContextCompat.getColor(ctx, R.color.slate_600))
            }

            val defaultSystemLogo = defaultLogoFor(item.businessType)
            if (!item.logoUrl.isNullOrEmpty()) {
                Glide.with(ctx)
                    .load(item.logoUrl)
                    .circleCrop()
                    .placeholder(defaultSystemLogo)
                    .error(defaultSystemLogo)
                    .into(holder.ivLogo)
            } else {
                Glide.with(ctx)
                    .load(defaultSystemLogo)
                    .circleCrop()
                    .into(holder.ivLogo)
            }

            val metaParts = mutableListOf<String>()
            if (item.isLastUsed) metaParts.add("⚡ Última sesión")
            if (item.isInstalled) {
                metaParts.add("📦 Listo en este equipo")
            } else {
                metaParts.add("☁️ En la nube · Toca para descargar")
            }
            holder.tvMetaLine.text = metaParts.joinToString(" · ")
            holder.tvMetaLine.setTextColor(
                if (item.isLastUsed) ContextCompat.getColor(ctx, R.color.purple_700)
                else ContextCompat.getColor(ctx, R.color.slate_500)
            )

            if (!item.isCollab && onMoreClick != null) {
                holder.btnMoreOptions.visibility = View.VISIBLE
                holder.tvArrow.visibility = View.GONE
                holder.btnMoreOptions.setOnClickListener { onMoreClick.invoke(item) }
            } else {
                holder.btnMoreOptions.visibility = View.GONE
                holder.tvArrow.visibility = View.VISIBLE
            }

            holder.itemView.setOnClickListener { onItemClick(item) }
        }

        override fun getItemCount(): Int = list.size
    }

    private inner class ExploreSystemAdapter(
        private val list: List<ExploreSystemOption>,
        private val onExploreClick: (ExploreSystemOption) -> Unit
    ) : RecyclerView.Adapter<ExploreSystemAdapter.ViewHolder>() {

        inner class ViewHolder(val view: View) : RecyclerView.ViewHolder(view) {
            val ivLogo: ImageView = view.findViewById(R.id.ivExploreLogo)
            val tvTitle: TextView = view.findViewById(R.id.tvExploreTitle)
            val tvSubtitle: TextView = view.findViewById(R.id.tvExploreSubtitle)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_explore_system, parent, false)
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val option = list[position]
            holder.tvTitle.text = option.title
            holder.tvSubtitle.text = option.subtitle
            Glide.with(holder.itemView.context)
                .load(option.iconRes)
                .circleCrop()
                .into(holder.ivLogo)
            holder.itemView.setOnClickListener { onExploreClick(option) }
        }

        override fun getItemCount(): Int = list.size
    }

    private fun setupListeners() {
        binding.cardSellerRole.setOnClickListener {
            val user = auth.currentUser
            if (user == null || isGuestUser()) {
                showMandatoryAccountDialog()
            } else {
                saveRoleAndProceed("SELLER")
            }
        }

        binding.cardBuyerRole.setOnClickListener {
            saveRoleAndProceed("BUYER")
        }

        binding.btnBackToProfileSetup.setOnClickListener {
            startActivity(Intent(this, ProfileSetupActivity::class.java))
            finish()
        }
    }

    private fun showMandatoryAccountDialog() {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_cuenta_obligatoria))
            .setMessage(tr(R.string.c_para_gestionar_un_negocio_en_gomezmart))
            .setPositiveButton(tr(R.string.c_crear_mi_cuenta)) { _, _ ->
                val intent = Intent(this, LoginActivity::class.java)
                intent.putExtra("FORCE_REGISTER", true)
                startActivity(intent)
                finish()
            }
            .setNegativeButton(tr(R.string.c_luego), null)
            .show()
    }

    private fun saveRoleAndProceed(role: String) {
        getSharedPreferences("AppPrefs", MODE_PRIVATE)
            .edit()
            .putString("user_role", role)
            .putBoolean("is_profile_verified", true)
            .putBoolean("login_in_progress", false)
            .commit()

        if (role == "BUYER") {
            getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
                .edit()
                .remove("business_type")
                .apply()
        }

        proceedWithRole(role)
    }

    private fun proceedWithRole(role: String) {
        val startUpdate = intent.getBooleanExtra("START_UPDATE", false)
        val intent = when (role) {
            "SELLER" -> Intent(this, BusinessSelectionActivity::class.java)
            else -> Intent(this, BuyerHomeActivity::class.java)
        }
        if (startUpdate) intent.putExtra("START_UPDATE", true)
        startActivity(intent)
        finish()
    }
}
