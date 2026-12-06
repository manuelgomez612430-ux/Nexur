package com.gomezmart.app

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Patterns
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.gomezmart.app.databinding.ActivityRegisterBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.FavoritesManager
import com.gomezmart.app.util.GoogleAuthHelper
import com.gomezmart.app.util.SessionManager
import com.gomezmart.app.util.UserNameGenerator
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class RegisterActivity : BaseActivity() {

    private lateinit var binding: ActivityRegisterBinding
    private val auth by lazy { FirebaseAuth.getInstance() }
    private val db by lazy { FirebaseFirestore.getInstance() }

    // Pasos del ViewFlipper:
    // 0 -> Datos básicos (Correo, Nombres, Apellidos)
    // 1 -> Datos opcionales faltantes (Celular, DNI)
    // 2 -> Contraseña (solo en registro por correo)
    // 3 -> Confirmación de todos los datos + Privacidad y Red Global
    private var currentStep = 0
    private var isGoogleMode = false
    private var googlePhotoUrl = ""

    private val googleSignInClient by lazy {
        GoogleAuthHelper.buildLegacySignInClient(this)
    }

    private val googleSignInLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        handleGoogleSignInOutcome(GoogleAuthHelper.parseLegacyGoogleSignInResult(result.data))
    }

    private fun handleGoogleSignInOutcome(outcome: GoogleAuthHelper.GoogleSignInOutcome) {
        when (outcome) {
            is GoogleAuthHelper.GoogleSignInOutcome.Success -> {
                handleGoogleAccountSelection(
                    idToken = outcome.account.idToken,
                    displayName = outcome.account.displayName,
                    email = outcome.account.email,
                    photoUrl = outcome.account.photoUrl
                )
            }
            is GoogleAuthHelper.GoogleSignInOutcome.Cancelled -> Unit
            is GoogleAuthHelper.GoogleSignInOutcome.FallbackToLegacy -> {
                lifecycleScope.launch {
                    GoogleAuthHelper.launchLegacySignInSafely(
                        activity = this@RegisterActivity,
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityRegisterBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.gomezmart.app.util.AppLanguage.bindLanguageAndCurrencyButtons(this, binding.tvLanguageButton, binding.tvCurrencyButton)

        onBackPressedDispatcher.addCallback(this) {
            handleBackNavigation()
        }

        configureSystemBarsAndInsets()
        setupListeners()
        setupValidation()
        setupPrivacySwitches()

        // Si viene redirigido desde LoginActivity tras elegir una cuenta Google nueva
        if (intent.getBooleanExtra("EXTRA_GOOGLE_PREFILL", false)) {
            val currentUser = auth.currentUser
            if (currentUser != null) {
                SessionManager.setLoginInProgress(this, true)
                prefillFromGoogleUser(
                    displayName = currentUser.displayName ?: "",
                    email = currentUser.email ?: "",
                    photoUrl = currentUser.photoUrl?.toString() ?: ""
                )
                return
            }
        }

        updateStepUI()
    }

    private fun configureSystemBarsAndInsets() {
        try {
            WindowInsetsControllerCompat(window, window.decorView).isAppearanceLightStatusBars = false
        } catch (_: Exception) {}

        val density = resources.displayMetrics.density
        val baseBottomPadding = (32 * density).toInt()
        val baseBackMarginTop = (12 * density).toInt()
        val baseHeaderHeight = (88 * density).toInt()

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootRegisterContainer) { _, insets ->
            val sysBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())

            val backLp = binding.btnBackRegister.layoutParams as? androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
            if (backLp != null) {
                backLp.topMargin = sysBars.top + baseBackMarginTop
                binding.btnBackRegister.layoutParams = backLp
            }

            val bgLp = binding.bgTopRegister.layoutParams
            if (bgLp != null) {
                bgLp.height = sysBars.top + baseHeaderHeight
                binding.bgTopRegister.layoutParams = bgLp
            }

            val bottomInset = maxOf(sysBars.bottom, ime.bottom)
            binding.layoutRegisterContent.setPadding(
                binding.layoutRegisterContent.paddingLeft,
                binding.layoutRegisterContent.paddingTop,
                binding.layoutRegisterContent.paddingRight,
                bottomInset + baseBottomPadding
            )
            insets
        }
        ViewCompat.requestApplyInsets(binding.rootRegisterContainer)
    }

    private fun handleGoogleAccountSelection(
        idToken: String,
        displayName: String,
        email: String,
        photoUrl: String
    ) {
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        val loading = AlertDialog.Builder(this)
            .setMessage("Verificando cuenta de Google...")
            .setCancelable(false)
            .show()

        SessionManager.setLoginInProgress(this, true)

        auth.signInWithCredential(credential).addOnCompleteListener { authTask ->
            if (!authTask.isSuccessful) {
                SessionManager.setLoginInProgress(this, false)
                loading.dismiss()
                val (message, _) = GoogleAuthHelper.formatFirebaseGoogleAuthError(
                    exception = authTask.exception,
                    isLinking = false
                )
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
                return@addOnCompleteListener
            }

            val uid = auth.currentUser?.uid
            if (uid == null) {
                SessionManager.setLoginInProgress(this, false)
                loading.dismiss()
                return@addOnCompleteListener
            }

            lifecycleScope.launch {
                try {
                    val profileDoc = db.collection("users").document(uid).collection("profile").document("info").get().await()
                    val rootDoc = db.collection("users").document(uid).get().await()
                    // Datos personales: primero users/{uid}/private/contact; profile/info y raíz como respaldo.
                    val sync = com.gomezmart.app.util.UserProfileSyncHelper
                    val contact = sync.fetchPrivateContact(db, uid)
                    val contactSources = arrayOf(contact, profileDoc.data, rootDoc.data)
                    loading.dismiss()

                    val savedName = profileDoc.getString("name")
                        ?: profileDoc.getString("user_full_name")
                        ?: rootDoc.getString("name")
                        ?: rootDoc.getString("user_full_name")
                        ?: ""
                    val savedEmail = sync.contactValue(listOf("email", "user_email"), *contactSources)
                        ?: email

                    // Si la cuenta ya existe en la nube con nombre y correo completos -> ofrecer iniciar sesión
                    if ((profileDoc.exists() || rootDoc.exists()) && SessionManager.isProfileComplete(savedName, savedEmail)) {
                        AlertDialog.Builder(this@RegisterActivity)
                            .setTitle("Cuenta Existente")
                            .setMessage("Esta cuenta de Google ya está registrada en GoMezMart. ¿Deseas iniciar sesión?")
                            .setCancelable(false)
                            .setPositiveButton("Iniciar Sesión") { _, _ ->
                                lifecycleScope.launch {
                                    SessionManager.clearSessionData(this@RegisterActivity)
                                    SessionManager.setLoginInProgress(this@RegisterActivity, true)

                                    val savedPhoto = profileDoc.getString("photoUrl")
                                        ?: profileDoc.getString("user_photo_url")
                                        ?: rootDoc.getString("photoUrl")
                                        ?: photoUrl
                                    val savedPhone = sync.contactValue(listOf("phone", "user_phone", "phoneE164"), *contactSources) ?: ""
                                    val savedDni = sync.contactValue(listOf("dni", "user_dni"), *contactSources) ?: ""
                                    val savedAddress = sync.contactValue(listOf("address", "user_address"), *contactSources) ?: ""
                                    val allowDir = profileDoc.getBoolean("allowDirectorySearch")
                                        ?: rootDoc.getBoolean("allowDirectorySearch")
                                        ?: true
                                    val shareContact = profileDoc.getBoolean("shareContactWithFriends")
                                        ?: rootDoc.getBoolean("shareContactWithFriends")
                                        ?: false
                                    val msgPrivacy = profileDoc.getString("messagePrivacy")
                                        ?: rootDoc.getString("messagePrivacy")

                                    SessionManager.saveProfileLocally(
                                        context = this@RegisterActivity,
                                        fullName = savedName,
                                        email = savedEmail,
                                        phone = savedPhone,
                                        dni = savedDni,
                                        address = savedAddress,
                                        photoUrl = savedPhoto,
                                        allowDirectorySearch = allowDir,
                                        shareContactWithFriends = shareContact,
                                        messagePrivacy = msgPrivacy,
                                        verified = true
                                    )
                                    FavoritesManager.loadFromFirebase(this@RegisterActivity)
                                    SessionManager.setLoginInProgress(this@RegisterActivity, false)

                                    val intent = Intent(this@RegisterActivity, WelcomeRoleActivity::class.java).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                                    }
                                    startActivity(intent)
                                    finish()
                                }
                            }
                            .setNegativeButton("Usar otra cuenta") { _, _ ->
                                lifecycleScope.launch {
                                    SessionManager.signOutCompletely(this@RegisterActivity)
                                    isGoogleMode = false
                                    currentStep = 0
                                    binding.vfRegisterSteps.displayedChild = 0
                                    updateStepUI()
                                }
                            }
                            .show()
                    } else {
                        // Cuenta nueva con Google: autocompletar datos y llevar al paso de datos opcionales / confirmación
                        prefillFromGoogleUser(displayName, email, photoUrl)
                    }
                } catch (_: Exception) {
                    loading.dismiss()
                    prefillFromGoogleUser(displayName, email, photoUrl)
                }
            }
        }
    }

    private fun prefillFromGoogleUser(displayName: String, email: String, photoUrl: String) {
        val nameParts = displayName.trim().split("\\s+".toRegex())
        val firstName = nameParts.firstOrNull() ?: ""
        val lastName = if (nameParts.size > 1) nameParts.drop(1).joinToString(" ") else ""

        binding.etRegNames.setText(firstName)
        binding.etRegSurnames.setText(lastName)
        binding.etRegEmail.setText(email)
        googlePhotoUrl = photoUrl
        isGoogleMode = true

        // Si Google ya nos dio nombre, apellido y correo válidos, pasamos directo a pedir los datos faltantes (Paso 1)
        // Si faltara el apellido en la cuenta de Google, se queda en el Paso 0 con todo prellenado para que lo complete.
        currentStep = if (firstName.isNotEmpty() && lastName.isNotEmpty() && Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            1
        } else {
            0
        }
        binding.vfRegisterSteps.displayedChild = currentStep
        updateStepUI()
    }

    private fun setupPrivacySwitches() {
        binding.switchKeepSensitiveDataPrivate.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                binding.tvSensitivePrivacyStatus.text =
                    "🔒 Datos protegidos: En la red global lo único que se mostrará será tu foto de perfil y tu nombre. Tu celular, DNI y correo se mantienen ocultos y solo para ti."
            } else {
                binding.tvSensitivePrivacyStatus.text =
                    "🤝 Compartir con amigos: En la red global solo se verá tu nombre y foto, pero las personas que aceptes en tu lista de amigos podrán ver tu número de contacto."
            }
        }

        binding.switchAppearInGlobalNetwork.setOnCheckedChangeListener { _, isChecked ->
            if (isChecked) {
                binding.tvGlobalNetworkExplanation.text =
                    "✅ Visible en la red global: Cualquier persona (amigos, familiares o cualquier usuario del mundo) podrá encontrarte fácilmente mostrando solo tu nombre y foto de perfil.\n\nSi lo desactivas, tu cuenta será privada y podrás usar tu código QR para que te agreguen como amigo."
            } else {
                binding.tvGlobalNetworkExplanation.text =
                    "🔒 Cuenta Privada: No aparecerás en las búsquedas de la red global y será difícil encontrarte. Podrás usar tu código QR personal para ser agregado directamente en la lista de amigos."
            }
        }

        binding.btnEditBasicData.setOnClickListener {
            currentStep = 0
            binding.vfRegisterSteps.displayedChild = 0
            updateStepUI()
        }
    }

    private fun setupValidation() {
        val watcher = object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { updateButtonState() }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        }

        binding.etRegNames.addTextChangedListener(watcher)
        binding.etRegSurnames.addTextChangedListener(watcher)
        binding.etRegPhone.addTextChangedListener(watcher)
        binding.etRegEmail.addTextChangedListener(watcher)
        binding.etRegPassword.addTextChangedListener(watcher)
        binding.etRegConfirm.addTextChangedListener(watcher)

        updateButtonState()
    }

    private fun updateButtonState() {
        val names = binding.etRegNames.text.toString().trim()
        val surnames = binding.etRegSurnames.text.toString().trim()
        val phone = binding.etRegPhone.text.toString().trim()
        val email = binding.etRegEmail.text.toString().trim()
        val password = binding.etRegPassword.text.toString()
        val confirm = binding.etRegConfirm.text.toString()

        val isBasicValid = names.isNotEmpty() && surnames.isNotEmpty()
        val isEmailValid = Patterns.EMAIL_ADDRESS.matcher(email).matches()
        val cleanPhoneDigits = phone.replace(Regex("[^0-9]"), "")
        val isPhoneValid = phone.isEmpty() || (cleanPhoneDigits.length in 7..15)
        val isPasswordValid = password.length >= 8 && !password.contains(" ") && password == confirm

        if (password.isEmpty()) {
            binding.layoutRegPassword.helperText = "Mínimo 8 caracteres, sin espacios"
            binding.layoutRegPassword.setHelperTextColor(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.slate_500)))
        } else if (password.contains(" ")) {
            binding.layoutRegPassword.helperText = "❌ La contraseña no debe contener espacios"
            binding.layoutRegPassword.setHelperTextColor(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.red_500)))
        } else if (password.length < 8) {
            binding.layoutRegPassword.helperText = "❌ Faltan ${8 - password.length} caracteres"
            binding.layoutRegPassword.setHelperTextColor(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.red_500)))
        } else {
            val isWeak = password.matches(Regex("^[0-9]+$")) || password.matches(Regex("^[a-zA-Z]+$"))
            if (isWeak) {
                binding.layoutRegPassword.helperText = "⚠️ Contraseña débil. Sugerimos combinar letras, números o símbolos."
                binding.layoutRegPassword.setHelperTextColor(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.orange_500)))
            } else {
                binding.layoutRegPassword.helperText = "✅ Contraseña segura"
                binding.layoutRegPassword.setHelperTextColor(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.emerald_500)))
            }
        }

        val isValid = when (currentStep) {
            0 -> isBasicValid && isEmailValid
            1 -> isPhoneValid
            2 -> isPasswordValid
            3 -> isBasicValid && isEmailValid && isPhoneValid
            else -> false
        }

        binding.btnCompleteRegistration.isEnabled = isValid
        val color = if (isValid) ContextCompat.getColor(this, R.color.purple_600) else ContextCompat.getColor(this, R.color.slate_300)
        binding.btnCompleteRegistration.backgroundTintList = ColorStateList.valueOf(color)
    }

    private fun populateConfirmationSummary() {
        val names = binding.etRegNames.text.toString().trim()
        val surnames = binding.etRegSurnames.text.toString().trim()
        val email = binding.etRegEmail.text.toString().trim()
        val phone = binding.etRegPhone.text.toString().trim()

        binding.tvConfirmFullName.text = "$names $surnames".trim()
        binding.tvConfirmEmail.text = email
        binding.tvConfirmPhone.text = if (phone.isNotEmpty()) "📱 Celular: $phone (Privado)" else "📱 Celular: No especificado (Opcional)"
        binding.tvConfirmDni.visibility = android.view.View.GONE

        if (googlePhotoUrl.isNotEmpty()) {
            Glide.with(this)
                .load(googlePhotoUrl)
                .circleCrop()
                .placeholder(R.drawable.gomezmart_icon)
                .into(binding.ivConfirmPhoto)
        } else {
            binding.ivConfirmPhoto.setImageResource(R.drawable.gomezmart_icon)
        }
    }

    private fun updateStepUI() {
        val totalSteps = if (isGoogleMode) 3 else 4
        val displayStep = when {
            isGoogleMode && currentStep == 0 -> 1
            isGoogleMode && currentStep == 1 -> 2
            isGoogleMode && currentStep == 3 -> 3
            else -> currentStep + 1
        }
        binding.tvStepIndicator.text = "Paso $displayStep de $totalSteps"

        when (currentStep) {
            0 -> {
                binding.tvStepDescription.text = if (isGoogleMode) {
                    "Verifica tu nombre y apellidos obtenidos de tu cuenta de Google."
                } else {
                    "¡Vamos a crear tu cuenta!\nIngresa tu correo, nombres y apellidos."
                }
                binding.btnCompleteRegistration.text = "Siguiente"
            }
            1 -> {
                binding.tvStepDescription.text = if (isGoogleMode) {
                    "Hemos autocompletado tus datos de Google ✨\nSi deseas, ingresa tu número de celular (opcional)."
                } else {
                    "Ingresa un número de celular (opcional) para poder contactarte si es necesario."
                }
                binding.btnCompleteRegistration.text = "Siguiente"
            }
            2 -> {
                binding.tvStepDescription.text = "Crea una contraseña segura de al menos 8 caracteres (sin espacios)."
                binding.btnCompleteRegistration.text = "Siguiente"
            }
            3 -> {
                populateConfirmationSummary()
                binding.tvStepDescription.text = "Confirma tus datos y elige tus preferencias de privacidad en la red global."
                binding.btnCompleteRegistration.text = "Confirmar y Crear Cuenta ✨"
            }
        }
        binding.vfRegisterSteps.requestLayout()
        binding.scrollRegisterRoot.post {
            binding.scrollRegisterRoot.scrollTo(0, 0)
        }
        updateButtonState()
    }

    private fun handleBackNavigation() {
        when (currentStep) {
            3 -> {
                currentStep = if (isGoogleMode) 1 else 2
                binding.vfRegisterSteps.displayedChild = currentStep
                updateStepUI()
            }
            2 -> {
                currentStep = 1
                binding.vfRegisterSteps.displayedChild = currentStep
                updateStepUI()
            }
            1 -> {
                currentStep = 0
                binding.vfRegisterSteps.displayedChild = currentStep
                updateStepUI()
            }
            else -> {
                if (isGoogleMode || auth.currentUser != null) {
                    lifecycleScope.launch {
                        SessionManager.signOutCompletely(this@RegisterActivity)
                        startActivity(Intent(this@RegisterActivity, LoginActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                        })
                        finish()
                    }
                } else {
                    finish()
                }
            }
        }
    }

    private fun setupListeners() {
        binding.btnBackRegister.setOnClickListener {
            handleBackNavigation()
        }

        binding.btnGoogleRegister.setOnClickListener {
            if (!isNetworkAvailable()) {
                Toast.makeText(this, "Sin conexión a internet. Verifica tu red.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            lifecycleScope.launch {
                val outcome = GoogleAuthHelper.requestGoogleSignIn(this@RegisterActivity)
                handleGoogleSignInOutcome(outcome)
            }
        }

        binding.btnCompleteRegistration.setOnClickListener {
            if (!isNetworkAvailable()) {
                Toast.makeText(this, "Sin conexión a internet.", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            when (currentStep) {
                0 -> {
                    currentStep = 1
                    binding.vfRegisterSteps.displayedChild = currentStep
                    updateStepUI()
                }
                1 -> {
                    currentStep = if (isGoogleMode) 3 else 2
                    binding.vfRegisterSteps.displayedChild = currentStep
                    updateStepUI()
                }
                2 -> {
                    currentStep = 3
                    binding.vfRegisterSteps.displayedChild = currentStep
                    updateStepUI()
                }
                3 -> {
                    if (isGoogleMode) {
                        completeGoogleRegistration()
                    } else {
                        registerWithEmail()
                    }
                }
            }
        }
    }

    private fun registerWithEmail() {
        val loading = AlertDialog.Builder(this).setMessage("Creando cuenta...").setCancelable(false).show()
        val email = binding.etRegEmail.text.toString().trim()
        val password = binding.etRegPassword.text.toString().trim()

        lifecycleScope.launch {
            SessionManager.clearSessionData(this@RegisterActivity)
            SessionManager.setLoginInProgress(this@RegisterActivity, true)

            auth.createUserWithEmailAndPassword(email, password).addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    // Verificación del correo: necesaria para ser colaborador de un negocio
                    // (reglas: isCollaboratorOf exige email_verified). Si falla, se reenvía desde Ajustes.
                    auth.currentUser?.sendEmailVerification()
                        ?.addOnSuccessListener {
                            Toast.makeText(
                                this@RegisterActivity,
                                "Te enviamos un enlace a $email para verificar tu correo.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    saveProfileAndProceed(loading)
                } else {
                    SessionManager.setLoginInProgress(this@RegisterActivity, false)
                    loading.dismiss()
                    val ex = task.exception
                    if (ex is com.google.firebase.auth.FirebaseAuthUserCollisionException) {
                        AlertDialog.Builder(this@RegisterActivity)
                            .setTitle("Cuenta ya registrada")
                            .setMessage("El correo $email ya pertenece a una cuenta existente (con correo o con Google). Inicia sesión para acceder a tu cuenta sin crear duplicados.")
                            .setPositiveButton("Ir a Iniciar Sesión") { _, _ ->
                                startActivity(Intent(this@RegisterActivity, LoginActivity::class.java).apply {
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                                })
                                finish()
                            }
                            .setNegativeButton("Usar otro correo", null)
                            .show()
                    } else {
                        Toast.makeText(this@RegisterActivity, "Error: ${ex?.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun completeGoogleRegistration() {
        val loading = AlertDialog.Builder(this).setMessage("Confirmando tu cuenta...").setCancelable(false).show()
        saveProfileAndProceed(loading)
    }

    private fun saveProfileAndProceed(loadingDialog: AlertDialog) {
        val user = auth.currentUser
        if (user == null) {
            SessionManager.setLoginInProgress(this, false)
            loadingDialog.dismiss()
            return
        }

        val names = binding.etRegNames.text.toString().trim()
        val surnames = binding.etRegSurnames.text.toString().trim()
        var fullName = "$names $surnames".trim()
        if (fullName.isBlank() || fullName.equals("Usuario Gomezmart", ignoreCase = true) || fullName.equals("Usuario GoMezMart", ignoreCase = true)) {
            fullName = UserNameGenerator.getOrGenerateName(this, null, user.uid)
        }
        val rawPhone = binding.etRegPhone.text.toString().trim()
        val normalizedPhone = com.gomezmart.app.util.IdentityGovernanceClient.normalizePhoneE164(rawPhone)
        val phoneToStore = normalizedPhone.ifBlank { rawPhone }
        val dni = ""
        val email = user.email ?: binding.etRegEmail.text.toString().trim()

        val keepSensitivePrivate = binding.switchKeepSensitiveDataPrivate.isChecked
        val shareContactWithFriends = !keepSensitivePrivate
        val allowDirectorySearch = binding.switchAppearInGlobalNetwork.isChecked

        lifecycleScope.launch {
            try {
                // 1. Reclamar identidad atómicamente en servidor (previene duplicados por correo/teléfono E.164 y asigna @username)
                val claimOutcome = com.gomezmart.app.util.IdentityGovernanceClient.claimUserIdentity(
                    displayName = fullName,
                    email = email,
                    phone = phoneToStore,
                    allowDirectorySearch = allowDirectorySearch,
                    shareContactWithFriends = shareContactWithFriends,
                    businessTitle = "Comprador",
                    photoUrl = googlePhotoUrl
                )

                var assignedUsername = ""
                when (claimOutcome) {
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.AlreadyExists -> {
                        SessionManager.setLoginInProgress(this@RegisterActivity, false)
                        loadingDialog.dismiss()
                        AlertDialog.Builder(this@RegisterActivity)
                            .setTitle("Dato ya registrado 🚫")
                            .setMessage(claimOutcome.message)
                            .setPositiveButton("Entendido", null)
                            .show()
                        return@launch
                    }
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.InvalidArgument -> {
                        SessionManager.setLoginInProgress(this@RegisterActivity, false)
                        loadingDialog.dismiss()
                        Toast.makeText(this@RegisterActivity, claimOutcome.message, Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.Success -> {
                        assignedUsername = claimOutcome.username
                    }
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.TransientError -> {
                        // Fallback offline/transitorio: validar teléfono en Firestore si ingresó uno
                        if (phoneToStore.isNotEmpty()) {
                            // Las reglas prohíben listar `users`: si la consulta es rechazada no se bloquea el registro
                            // (la unicidad real del teléfono la garantiza claimUserIdentity en el servidor).
                            val duplicatePhoneQuery = runCatching {
                                db.collection("users")
                                    .whereEqualTo("phone", phoneToStore)
                                    .get().await()
                            }.getOrNull()
                            val duplicate = duplicatePhoneQuery?.documents?.find { it.id != user.uid }
                            if (duplicate != null) {
                                loadingDialog.dismiss()
                                Toast.makeText(this@RegisterActivity, "Este número de celular ya está registrado en otra cuenta 🚫", Toast.LENGTH_LONG).show()
                                return@launch
                            }
                        }
                    }
                }

                // Lo elegido en la píldora de idioma/moneda; si no eligió nada, lo detectado del teléfono.
                val detectedCurrency = CurrencyManager.getCurrency(this@RegisterActivity)
                CurrencyManager.setCurrency(this@RegisterActivity, detectedCurrency, syncToCloud = false)

                val extraFields = mapOf<String, Any>(
                    "language" to com.gomezmart.app.util.AppLanguage.current(this@RegisterActivity).tag,
                    "country" to detectedCurrency.countryName,
                    "country_code" to detectedCurrency.countryCode,
                    "currency_code" to detectedCurrency.code,
                    "currency_symbol" to detectedCurrency.symbol
                )

                com.gomezmart.app.util.UserProfileSyncHelper.publishProfileAtomic(
                    db = db,
                    uid = user.uid,
                    fullName = fullName,
                    email = email,
                    phone = phoneToStore,
                    dni = dni,
                    photoUrl = googlePhotoUrl,
                    businessTitle = "Comprador",
                    allowDirectorySearch = allowDirectorySearch,
                    shareContactWithFriends = shareContactWithFriends,
                    extraFields = extraFields,
                    awaitCompletion = true
                )

                SessionManager.saveProfileLocally(
                    context = this@RegisterActivity,
                    fullName = fullName,
                    email = email,
                    phone = phoneToStore,
                    dni = dni,
                    photoUrl = googlePhotoUrl,
                    allowDirectorySearch = allowDirectorySearch,
                    shareContactWithFriends = shareContactWithFriends,
                    verified = true
                )
                if (assignedUsername.isNotBlank()) {
                    getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                        .putString("user_username", assignedUsername)
                        .apply()
                }
                SessionManager.setLoginInProgress(this@RegisterActivity, false)
                com.gomezmart.app.util.NexiGuestTourController.markPendingForNewUser(this@RegisterActivity, user.uid)

                loadingDialog.dismiss()
                Toast.makeText(this@RegisterActivity, "¡Cuenta creada exitosamente! 🎉", Toast.LENGTH_LONG).show()

                // Ir a WelcomeRoleActivity para que el usuario elija si va a Comprar o Gestionar un Negocio
                val intent = Intent(this@RegisterActivity, WelcomeRoleActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                }
                startActivity(intent)
                finish()
            } catch (e: Exception) {
                loadingDialog.dismiss()
                Toast.makeText(this@RegisterActivity, "Error al guardar perfil: ${e.message}", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val net = cm.activeNetwork ?: return false
        val cap = cm.getNetworkCapabilities(net) ?: return false
        return cap.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }
}
