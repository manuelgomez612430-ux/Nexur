package com.gomezmart.app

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
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.databinding.ActivityWelcomeRoleBinding
import com.gomezmart.app.util.SessionManager
import com.gomezmart.app.utils.DynamicFeatureModule
import com.gomezmart.app.utils.DynamicModuleManager
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

class WelcomeRoleActivity : BaseActivity() {

    private lateinit var binding: ActivityWelcomeRoleBinding
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseFirestore.getInstance()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = ActivityWelcomeRoleBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.root, applyTop = true, applyBottom = true)

        checkExistingData()
        setupListeners()
    }

    private fun checkExistingData() {
        val user = auth.currentUser
        if (user == null || isGuestUser()) {
            binding.layoutLoadingSystems.visibility = View.GONE
            binding.layoutEnvironmentSelectionContent.visibility = View.GONE
            binding.layoutRoleSelectionContent.visibility = View.VISIBLE
            return
        }

        binding.layoutLoadingSystems.visibility = View.VISIBLE
        binding.layoutEnvironmentSelectionContent.visibility = View.GONE
        binding.layoutRoleSelectionContent.visibility = View.GONE

        lifecycleScope.launch {
            try {
                // Timeout amplio de 15 segundos para garantizar que en cualquier red se verifiquen los datos de la nube
                val allEnvironments = withTimeoutOrNull(15000.milliseconds) {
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

                if (allEnvironments.isNotEmpty()) {
                    // Mostrar siempre la pantalla con los datos guardados del usuario y los entornos disponibles
                    showInlineEnvironmentSelection(allEnvironments)
                } else if (currentRole == "BUYER") {
                    // Si la cuenta registrada es de comprador y no tiene negocios
                    saveRoleAndProceed("BUYER")
                } else {
                    // Cuenta verdaderamente nueva sin negocios ni datos creados aún
                    binding.layoutEnvironmentSelectionContent.visibility = View.GONE
                    binding.layoutRoleSelectionContent.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                Log.e("WelcomeRoleActivity", "Error al verificar datos existentes: ${e.message}")
                binding.layoutLoadingSystems.visibility = View.GONE
                val localEnvs = withContext(Dispatchers.IO) { loadLocalEnvironmentsOnly(user) }
                if (localEnvs.isNotEmpty()) {
                    showInlineEnvironmentSelection(localEnvs)
                } else {
                    val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
                    val currentRole = appPrefs.getString("user_role", null)
                    if (currentRole == "BUYER") {
                        saveRoleAndProceed("BUYER")
                    } else {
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

        // 0. Sincronizar datos de perfil desde Firestore
        var rawProfilePhoto = ""
        try {
            var profileDoc = db.collection("users").document(user.uid).collection("profile").document("info").get().await()
            if (!profileDoc.exists()) {
                profileDoc = db.collection("users").document(user.uid).get().await()
            }
            if (profileDoc.exists()) {
                val name = profileDoc.getString("name") ?: profileDoc.getString("user_full_name") ?: user.displayName ?: ""
                rawProfilePhoto = profileDoc.getString("photoUrl") ?: profileDoc.getString("user_photo_url") ?: user.photoUrl?.toString() ?: ""
                val email = profileDoc.getString("email") ?: profileDoc.getString("user_email") ?: user.email ?: ""
                val phone = profileDoc.getString("phone") ?: profileDoc.getString("user_phone") ?: ""
                val dni = profileDoc.getString("dni") ?: profileDoc.getString("user_dni") ?: ""
                val address = profileDoc.getString("address") ?: profileDoc.getString("user_address") ?: ""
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
            }
        } catch (_: Exception) {}

        // Obtener datos del rootDoc (users/{uid})
        var rootBizType = ""
        var rootBizName = ""
        var rootBizLogo: String? = null
        try {
            val rootDoc = db.collection("users").document(user.uid).get().await()
            if (rootDoc.exists()) {
                rootBizType = (rootDoc.getString("business_type") ?: rootDoc.getString("businessType") ?: "").uppercase()
                rootBizName = rootDoc.getString("business_name") ?: ""
                rootBizLogo = rootDoc.getString("business_logo_url") ?: rootDoc.getString("logoUrl")
            }
        } catch (_: Exception) {}

        // Obtener documentos de configuración en Firestore (users/{uid}/settings)
        val settingsDocs = try {
            db.collection("users").document(user.uid).collection("settings").get().await().documents
        } catch (_: Exception) {
            emptyList()
        }

        // --- 1. EVALUAR SISTEMA DE HOSPEDAJE (HOTEL) ---
        val localRooms = try { roomDb.hotelDao().getAllRoomsOnce().size } catch (_: Exception) { 0 }
        val localBookings = try { roomDb.hotelDao().getAllBookingsOnce().size } catch (_: Exception) { 0 }
        var cloudHotelCount = 0
        try {
            val r = db.collection("users").document(user.uid).collection("hotel_rooms").limit(1).get().await()
            val b = db.collection("users").document(user.uid).collection("hotel_bookings").limit(1).get().await()
            cloudHotelCount = r.size() + b.size()
        } catch (_: Exception) {}

        val hasHotelData = (localRooms + localBookings + cloudHotelCount) > 0
        val hotelPref = bizPrefs.getString("HOTEL_name", "")?.takeIf { it.isNotBlank() }
        val hotelSettingDoc = settingsDocs.firstOrNull { it.id.equals("HOTEL", ignoreCase = true) }

        val hotelLogo: String? = hotelSettingDoc?.getString("business_logo_url")
            ?: hotelSettingDoc?.getString("HOTEL_logo_url")
            ?: bizPrefs.getString("HOTEL_logo_url", null)?.takeIf { it.isNotBlank() }
            ?: bizPrefs.getString("business_logo_url", null)?.takeIf { it.isNotBlank() }
            ?: (if (rootBizType.contains("HOTEL")) rootBizLogo?.takeIf { it.isNotBlank() } else null)

        val hotelName = hotelSettingDoc?.getString("business_name")
            ?: hotelSettingDoc?.getString("name")
            ?: hotelSettingDoc?.getString("HOTEL_name")
            ?: hotelPref
            ?: (if (rootBizType.contains("HOTEL") && rootBizName.isNotBlank()) rootBizName else null)
            ?: "Sistema de Hospedaje"

        val isHotelOnline = hotelSettingDoc?.getBoolean("is_online") ?: hotelSettingDoc?.getBoolean("is_online_store") ?: false
        val isHotelInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.HOTEL)
        val isHotelLastUsed = (lastActiveType == "HOTEL")

        if (hasHotelData || hotelSettingDoc != null || !hotelPref.isNullOrBlank() || rootBizType.contains("HOTEL")) {
            items.add(
                EnvironmentItem(
                    id = user.uid,
                    name = hotelName,
                    businessType = "HOTEL",
                    logoUrl = hotelLogo,
                    isCollab = false,
                    isOnline = isHotelOnline,
                    hasData = hasHotelData,
                    isLastUsed = isHotelLastUsed,
                    isInstalled = isHotelInstalled
                )
            )
        }

        // --- 2. EVALUAR SISTEMA DE PRÉSTAMOS (LOANS) ---
        val localLoans = try { roomDb.loanDao().getAllLoansOnce().size } catch (_: Exception) { 0 }
        val localClients = try { roomDb.loanDao().getAllClientsOnce().size } catch (_: Exception) { 0 }
        val localDebtors = try { roomDb.debtorDao().getAllDebtors().size } catch (_: Exception) { 0 }
        var cloudLoansCount = 0
        try {
            val l = db.collection("users").document(user.uid).collection("loans").limit(1).get().await()
            val c = db.collection("users").document(user.uid).collection("loan_clients").limit(1).get().await()
            val d = db.collection("users").document(user.uid).collection("debtors").limit(1).get().await()
            cloudLoansCount = l.size() + c.size() + d.size()
        } catch (_: Exception) {}

        val hasLoansData = (localLoans + localClients + localDebtors + cloudLoansCount) > 0
        val loansPref = bizPrefs.getString("LOANS_name", "")?.takeIf { it.isNotBlank() }
        val loansSettingDoc = settingsDocs.firstOrNull { it.id.equals("LOANS", ignoreCase = true) }

        val loansLogo: String? = loansSettingDoc?.getString("business_logo_url")
            ?: loansSettingDoc?.getString("LOANS_logo_url")
            ?: bizPrefs.getString("LOANS_logo_url", null)?.takeIf { it.isNotBlank() }

        val loansName = loansSettingDoc?.getString("business_name")
            ?: loansSettingDoc?.getString("name")
            ?: loansSettingDoc?.getString("LOANS_name")
            ?: loansPref
            ?: (if (rootBizType.contains("LOAN") && rootBizName.isNotBlank()) rootBizName else null)
            ?: "Sistema de Préstamos"

        val isLoansOnline = loansSettingDoc?.getBoolean("is_online") ?: false
        val isLoansInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.LOANS)
        val isLoansLastUsed = (lastActiveType == "LOANS")

        if (hasLoansData || loansSettingDoc != null || !loansPref.isNullOrBlank() || rootBizType.contains("LOAN")) {
            items.add(
                EnvironmentItem(
                    id = user.uid,
                    name = loansName,
                    businessType = "LOANS",
                    logoUrl = loansLogo,
                    isCollab = false,
                    isOnline = isLoansOnline,
                    hasData = hasLoansData,
                    isLastUsed = isLoansLastUsed,
                    isInstalled = isLoansInstalled
                )
            )
        }

        // --- 3. EVALUAR SISTEMA DE TIENDA (PRODUCTS) ---
        val localProducts = try { roomDb.productDao().allProducts.size } catch (_: Exception) { 0 }
        val localSales = try { roomDb.saleDao().allSales.size } catch (_: Exception) { 0 }
        var cloudProductsCount = 0
        try {
            val p = db.collection("users").document(user.uid).collection("products").limit(1).get().await()
            val s = db.collection("users").document(user.uid).collection("sales").limit(1).get().await()
            cloudProductsCount = p.size() + s.size()
        } catch (_: Exception) {}

        val hasProductsData = (localProducts + localSales + cloudProductsCount) > 0
        val productsPref = bizPrefs.getString("PRODUCTS_name", "")?.takeIf { it.isNotBlank() }
        val productsSettingDoc = settingsDocs.firstOrNull {
            it.id.equals("PRODUCTS", ignoreCase = true) || it.id.equals("STORE", ignoreCase = true)
        }

        val productsLogo: String? = productsSettingDoc?.getString("business_logo_url")
            ?: productsSettingDoc?.getString("PRODUCTS_logo_url")
            ?: bizPrefs.getString("PRODUCTS_logo_url", null)?.takeIf { it.isNotBlank() }

        val productsName = productsSettingDoc?.getString("business_name")
            ?: productsSettingDoc?.getString("name")
            ?: productsSettingDoc?.getString("PRODUCTS_name")
            ?: productsPref
            ?: (if ((rootBizType.contains("PRODUCT") || rootBizType.contains("STORE")) && rootBizName.isNotBlank()) rootBizName else null)
            ?: "Sistema de Tienda"

        val isProductsOnline = productsSettingDoc?.getBoolean("is_online") ?: productsSettingDoc?.getBoolean("is_online_store") ?: false
        val isProductsInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.PRODUCTS)
        val isProductsLastUsed = (lastActiveType == "PRODUCTS" || lastActiveType == "STORE")

        if (hasProductsData || productsSettingDoc != null || !productsPref.isNullOrBlank() || rootBizType.contains("PRODUCT") || rootBizType.contains("STORE")) {
            items.add(
                EnvironmentItem(
                    id = user.uid,
                    name = productsName,
                    businessType = "PRODUCTS",
                    logoUrl = productsLogo,
                    isCollab = false,
                    isOnline = isProductsOnline,
                    hasData = hasProductsData,
                    isLastUsed = isProductsLastUsed,
                    isInstalled = isProductsInstalled
                )
            )
        }

        // --- 4. COLABORACIONES (access_keys) ---
        try {
            val email = (user.email ?: appPrefs.getString("user_email", ""))?.lowercase()?.trim() ?: ""
            if (email.isNotEmpty()) {
                val colabsSnap = db.collection("access_keys").whereEqualTo("email", email).get().await()
                colabsSnap.documents.forEach { doc ->
                    val ownerId = doc.getString("ownerId") ?: ""
                    if (ownerId.isNotEmpty() && ownerId != user.uid) {
                        val bType = (doc.getString("businessType") ?: "HOTEL").uppercase()
                        val mod = when (bType) {
                            "HOTEL" -> DynamicFeatureModule.HOTEL
                            "LOANS" -> DynamicFeatureModule.LOANS
                            else -> DynamicFeatureModule.PRODUCTS
                        }
                        items.add(
                            EnvironmentItem(
                                id = ownerId,
                                name = doc.getString("businessName") ?: "Colaboración",
                                businessType = bType,
                                logoUrl = doc.getString("collab_business_logo"),
                                isCollab = true,
                                role = doc.getString("role") ?: "EQUIPO",
                                isOnline = true,
                                hasData = true,
                                isLastUsed = (lastActiveType == bType && bizPrefs.getBoolean("is_collaborator_mode", false)),
                                isInstalled = dynamicManager.isModuleInstalled(mod)
                            )
                        )
                    }
                }
            }
        } catch (_: Exception) {}

        // Ordenar: primero los negocios donde es Dueño (!isCollab), y debajo los sistemas de Colaboración
        return items
            .distinctBy { "${it.businessType}_${it.id}_${it.isCollab}" }
            .sortedBy { it.isCollab }
    }

    private suspend fun loadLocalEnvironmentsOnly(user: FirebaseUser): List<EnvironmentItem> {
        val items = mutableListOf<EnvironmentItem>()
        val roomDb = AppDatabase.getDatabase(this)
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val dynamicManager = DynamicModuleManager(this)
        val lastActiveType = bizPrefs.getString("business_type", null)

        try {
            val roomsCount = roomDb.hotelDao().getAllRoomsOnce().size
            val hasHotelPref = bizPrefs.getString("HOTEL_name", "")?.isNotEmpty() == true
            if (roomsCount > 0 || hasHotelPref || lastActiveType == "HOTEL") {
                val name = bizPrefs.getString("HOTEL_name", "")?.takeIf { it.isNotBlank() } ?: "Sistema de Hospedaje"
                items.add(
                    EnvironmentItem(
                        id = user.uid,
                        name = name,
                        businessType = "HOTEL",
                        logoUrl = bizPrefs.getString("HOTEL_logo_url", null) ?: bizPrefs.getString("business_logo_url", null),
                        isCollab = false,
                        isOnline = false,
                        hasData = roomsCount > 0,
                        isLastUsed = (lastActiveType == "HOTEL"),
                        isInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.HOTEL)
                    )
                )
            }

            val loansCount = roomDb.loanDao().getAllLoansOnce().size
            val clientsCount = roomDb.loanDao().getAllClientsOnce().size
            val debtorsCount = roomDb.debtorDao().getAllDebtors().size
            val hasLoansPref = bizPrefs.getString("LOANS_name", "")?.isNotEmpty() == true
            if (loansCount > 0 || clientsCount > 0 || debtorsCount > 0 || hasLoansPref || lastActiveType == "LOANS") {
                val name = bizPrefs.getString("LOANS_name", "")?.takeIf { it.isNotBlank() } ?: "Sistema de Préstamos"
                items.add(
                    EnvironmentItem(
                        id = user.uid,
                        name = name,
                        businessType = "LOANS",
                        logoUrl = bizPrefs.getString("LOANS_logo_url", null),
                        isCollab = false,
                        isOnline = false,
                        hasData = (loansCount + clientsCount + debtorsCount) > 0,
                        isLastUsed = (lastActiveType == "LOANS"),
                        isInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.LOANS)
                    )
                )
            }

            val productsCount = roomDb.productDao().allProducts.size
            val salesCount = roomDb.saleDao().allSales.size
            val hasProductsPref = bizPrefs.getString("PRODUCTS_name", "")?.isNotEmpty() == true
            if (productsCount > 0 || salesCount > 0 || hasProductsPref || lastActiveType == "PRODUCTS" || lastActiveType == "STORE") {
                val name = bizPrefs.getString("PRODUCTS_name", "")?.takeIf { it.isNotBlank() } ?: "Sistema de Tienda"
                items.add(
                    EnvironmentItem(
                        id = user.uid,
                        name = name,
                        businessType = "PRODUCTS",
                        logoUrl = bizPrefs.getString("PRODUCTS_logo_url", null),
                        isCollab = false,
                        isOnline = false,
                        hasData = (productsCount + salesCount) > 0,
                        isLastUsed = (lastActiveType == "PRODUCTS" || lastActiveType == "STORE"),
                        isInstalled = dynamicManager.isModuleInstalled(DynamicFeatureModule.PRODUCTS)
                    )
                )
            }
        } catch (_: Exception) {}
        return items
    }

    private fun showInlineEnvironmentSelection(items: List<EnvironmentItem>) {
        val user = auth.currentUser
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val userName = appPrefs.getString("user_full_name", user?.displayName ?: "Usuario Gomezmart") ?: "Usuario Gomezmart"
        val userEmail = user?.email ?: appPrefs.getString("user_email", "") ?: ""

        binding.tvUserNameInline.text = userName
        binding.tvUserEmailInline.text = userEmail

        // 1. Extraer foto oficial de Google (desde providerData, GoogleSignIn o AppPrefs)
        val googlePhoto = user?.providerData?.firstOrNull { it.providerId == "google.com" }?.photoUrl?.toString()?.takeIf { it.isNotBlank() }
            ?: GoogleSignIn.getLastSignedInAccount(this)?.photoUrl?.toString()?.takeIf { it.isNotBlank() }
            ?: appPrefs.getString("google_photo_url", null)?.takeIf { it.isNotBlank() }

        // 2. Foto guardada localmente
        val localPhoto = appPrefs.getString("user_photo_url", null)?.takeIf { it.isNotBlank() }
            ?: user?.photoUrl?.toString()?.takeIf { it.isNotBlank() }

        // 3. Comprobar si localPhoto coincide con el logo de algún negocio mostrado abajo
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

        binding.btnAddNewSystemInline.setOnClickListener {
            startActivity(Intent(this, BusinessSelectionActivity::class.java))
        }

        binding.btnCancelAccountInline.setOnClickListener {
            lifecycleScope.launch {
                SessionManager.signOutCompletely(this@WelcomeRoleActivity)
                startActivity(Intent(this@WelcomeRoleActivity, LoginActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                })
                finish()
            }
        }

        binding.rvEnvironmentsInline.layoutManager = LinearLayoutManager(this)
        binding.rvEnvironmentsInline.adapter = EnvironmentAdapter(items) { selectedItem ->
            selectEnvironmentAndLaunch(selectedItem)
        }

        binding.layoutLoadingSystems.visibility = View.GONE
        binding.layoutRoleSelectionContent.visibility = View.GONE
        binding.layoutEnvironmentSelectionContent.visibility = View.VISIBLE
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
            color = Color.parseColor("#7C3AED") // Purple 600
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

            val newTitle: String
            if (item.isCollab) {
                newTitle = "Colaborador en ${item.name}"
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
                newTitle = if (item.isOnline) "Dueño de ${item.name}" else "Gestor de ${item.name}"
                appEdit.putString("user_role", "SELLER")
                bizEdit.putBoolean("is_collaborator_mode", false)
                bizEdit.putString("business_type", item.businessType)
                bizEdit.putString("${item.businessType}_name", item.name)
                if (!item.logoUrl.isNullOrEmpty()) {
                    bizEdit.putString("${item.businessType}_logo_url", item.logoUrl)
                }
            }

            appEdit.putBoolean("is_guest", false)
            appEdit.apply()
            bizEdit.apply()

            val user = auth.currentUser
            if (user != null && !isGuestUser()) {
                val titleUpdate = mapOf("businessTitle" to newTitle)
                db.collection("users").document(user.uid).collection("profile").document("info")
                    .set(titleUpdate, SetOptions.merge())
                db.collection("users").document(user.uid)
                    .set(titleUpdate, SetOptions.merge())

                val loading = AlertDialog.Builder(this)
                    .setView(android.widget.ProgressBar(this).apply { setPadding(50, 50, 50, 50) })
                    .setMessage("Sincronizando datos de ${item.name}...")
                    .setCancelable(false)
                    .show()

                SyncManager(this).downloadEverythingFromCloud {
                    if (!isFinishing && !isDestroyed) {
                        SessionManager.setLoginInProgress(this, false)
                        loading.dismiss()
                        startActivity(Intent(this, MainActivity::class.java))
                        finish()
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
        private val onItemClick: (EnvironmentItem) -> Unit
    ) : RecyclerView.Adapter<EnvironmentAdapter.ViewHolder>() {

        inner class ViewHolder(val view: View) : RecyclerView.ViewHolder(view) {
            val ivLogo: ImageView = view.findViewById(R.id.ivEnvLogo)
            val tvName: TextView = view.findViewById(R.id.tvEnvName)
            val tvRole: TextView = view.findViewById(R.id.tvEnvRole)
            val tvType: TextView = view.findViewById(R.id.tvEnvType)
            val tvDataStatus: TextView = view.findViewById(R.id.tvEnvDataStatus)
            val tvLastUsed: TextView = view.findViewById(R.id.tvEnvLastUsed)
            val tvModuleStatus: TextView = view.findViewById(R.id.tvEnvModuleStatus)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_select_environment, parent, false)
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = list[position]
            holder.tvName.text = item.name

            when {
                item.isCollab -> {
                    holder.tvRole.text = "🛎️ Colaborador (${item.role})"
                    holder.tvRole.setTextColor(ContextCompat.getColor(holder.itemView.context, R.color.purple_600))
                }
                item.isOnline -> {
                    holder.tvRole.text = "👔 Dueño del Negocio"
                    holder.tvRole.setTextColor(ContextCompat.getColor(holder.itemView.context, R.color.emerald_600))
                }
                else -> {
                    holder.tvRole.text = "💼 Administrador"
                    holder.tvRole.setTextColor(ContextCompat.getColor(holder.itemView.context, R.color.sky_600))
                }
            }

            holder.tvType.text = when (item.businessType) {
                "HOTEL" -> "Hospedaje y Turismo 🏨"
                "LOANS" -> "Servicios de Préstamos 💰"
                "SERVICES" -> "Servicios Profesionales ⚙️"
                else -> "Tienda de Productos 🛒"
            }

            // Icono oficial del sistema (NUNCA el logo genérico de GM)
            val defaultSystemLogo = when (item.businessType) {
                "HOTEL" -> R.drawable.logo_sistema_hoteles
                "LOANS" -> R.drawable.logo_sistema_prestamos
                else -> R.drawable.logo_sistema_productos
            }

            if (!item.logoUrl.isNullOrEmpty()) {
                Glide.with(holder.itemView.context)
                    .load(item.logoUrl)
                    .circleCrop()
                    .placeholder(defaultSystemLogo)
                    .error(defaultSystemLogo)
                    .into(holder.ivLogo)
            } else {
                Glide.with(holder.itemView.context)
                    .load(defaultSystemLogo)
                    .circleCrop()
                    .into(holder.ivLogo)
            }

            // Indicador de Datos Guardados
            if (item.hasData) {
                holder.tvDataStatus.text = "🟢 Con datos"
                holder.tvDataStatus.setTextColor(Color.parseColor("#047857"))
                holder.tvDataStatus.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#DCFCE7"))
            } else {
                holder.tvDataStatus.text = "⚪ Sin datos"
                holder.tvDataStatus.setTextColor(Color.parseColor("#64748B"))
                holder.tvDataStatus.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F1F5F9"))
            }

            // Indicador de Última Sesión
            if (item.isLastUsed) {
                holder.tvLastUsed.visibility = View.VISIBLE
                holder.tvLastUsed.text = "⚡ Última sesión activa"
                holder.tvLastUsed.setTextColor(Color.parseColor("#7C3AED"))
                holder.tvLastUsed.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F3E8FF"))
            } else {
                holder.tvLastUsed.visibility = View.GONE
            }

            // Indicador de Módulo Instalado
            if (item.isInstalled) {
                holder.tvModuleStatus.text = "📦 Instalado"
                holder.tvModuleStatus.setTextColor(Color.parseColor("#0369A1"))
                holder.tvModuleStatus.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#E0F2FE"))
            } else {
                holder.tvModuleStatus.text = "⬇️ Descargar"
                holder.tvModuleStatus.setTextColor(Color.parseColor("#B45309"))
                holder.tvModuleStatus.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
            }

            holder.itemView.setOnClickListener { onItemClick(item) }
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
            .setTitle("Cuenta Obligatoria 💼")
            .setMessage("Para gestionar un negocio en GoMezMart es necesario crear una cuenta. Esto asegura que tus productos, préstamos y ventas estén siempre a salvo en la nube.")
            .setPositiveButton("Crear mi Cuenta") { _, _ ->
                val intent = Intent(this, LoginActivity::class.java)
                intent.putExtra("FORCE_REGISTER", true)
                startActivity(intent)
                finish()
            }
            .setNegativeButton("Luego", null)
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
