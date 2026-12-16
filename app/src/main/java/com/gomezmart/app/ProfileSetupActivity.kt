package com.gomezmart.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.core.content.FileProvider
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.gomezmart.app.databinding.ActivityProfileSetupBinding
import com.gomezmart.app.network.SupabaseManager
import com.gomezmart.app.util.SessionManager
import com.gomezmart.app.util.UserNameGenerator
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.io.File
import com.gomezmart.app.util.tr

class ProfileSetupActivity : BaseActivity() {

    private lateinit var binding: ActivityProfileSetupBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    private var selectedPhotoUri: Uri? = null
    private var photoFile: File? = null
    private var initialPhotoUrl: String? = null

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            selectedPhotoUri = uri
            binding.pbSetupProfilePhotoLoading.visibility = View.VISIBLE
            Glide.with(this).load(uri).circleCrop()
                .listener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                        binding.pbSetupProfilePhotoLoading.visibility = View.GONE
                        return false
                    }
                    override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                        binding.pbSetupProfilePhotoLoading.visibility = View.GONE
                        return false
                    }
                })
                .into(binding.ivSetupProfilePhoto)
        }
    }

    private val takePhotoLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            photoFile?.let {
                selectedPhotoUri = Uri.fromFile(it)
                binding.pbSetupProfilePhotoLoading.visibility = View.VISIBLE
                Glide.with(this).load(it).circleCrop()
                    .listener(object : RequestListener<Drawable> {
                        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                            binding.pbSetupProfilePhotoLoading.visibility = View.GONE
                            return false
                        }
                        override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                            binding.pbSetupProfilePhotoLoading.visibility = View.GONE
                            return false
                        }
                    })
                    .into(binding.ivSetupProfilePhoto)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProfileSetupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.root, applyTop = true, applyBottom = true)

        SessionManager.setLoginInProgress(this, true)

        onBackPressedDispatcher.addCallback(this) {
            Toast.makeText(this@ProfileSetupActivity, tr(R.string.c_por_favor_completa_tu_perfil_para), Toast.LENGTH_SHORT).show()
        }

        setupListeners()
        loadExistingData()
    }

    private fun loadExistingData() {
        val user = auth.currentUser ?: return
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)

        val existingName = appPrefs.getString("user_full_name", user.displayName) ?: ""
        val existingPhone = appPrefs.getString("user_phone", "") ?: ""
        val existingEmail = appPrefs.getString("user_email", user.email) ?: ""
        initialPhotoUrl = appPrefs.getString("user_photo_url", user.photoUrl?.toString())

        if (existingEmail.isNotEmpty()) {
            binding.etSetupEmail.setText(existingEmail)
        }

        if (existingName.isNotEmpty()) {
            val parts = existingName.split(" ", limit = 2)
            binding.etSetupNames.setText(parts[0])
            if (parts.size > 1) binding.etSetupSurnames.setText(parts[1])
        }

        if (existingPhone.isNotEmpty()) {
            binding.etSetupPhone.setText(existingPhone)
        }

        if (!initialPhotoUrl.isNullOrEmpty()) {
            binding.pbSetupProfilePhotoLoading.visibility = View.VISIBLE
            Glide.with(this).load(initialPhotoUrl).circleCrop()
                .listener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                        binding.pbSetupProfilePhotoLoading.visibility = View.GONE
                        return false
                    }
                    override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                        binding.pbSetupProfilePhotoLoading.visibility = View.GONE
                        return false
                    }
                })
                .into(binding.ivSetupProfilePhoto)
        } else {
            binding.pbSetupProfilePhotoLoading.visibility = View.GONE
        }

        // Si ya tiene nombre completo y correo (el celular es opcional), habilitar botón de mantener
        val cleanExistingDigits = existingPhone.replace(Regex("[^0-9]"), "")
        if ((existingName.contains(" ") && existingEmail.isNotEmpty()) && (existingPhone.isEmpty() || cleanExistingDigits.length in 7..15)) {
            binding.btnSetupKeepInfo.visibility = View.VISIBLE
        }

        validateFormRealtime()
    }

    private fun setupListeners() {
        binding.btnSetupChangePhoto.setOnClickListener { showPhotoOptionsDialog() }
        binding.btnSetupSave.setOnClickListener { validateAndSave() }
        binding.btnSetupKeepInfo.setOnClickListener {
            getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                .putBoolean("is_guest", false)
                .putBoolean("is_profile_verified", true)
                .putBoolean("login_in_progress", false)
                .commit()
            navigateToHome()
        }

        binding.btnBackToLogin.setOnClickListener {
            lifecycleScope.launch {
                SessionManager.signOutCompletely(this@ProfileSetupActivity)
                startActivity(Intent(this@ProfileSetupActivity, LoginActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                })
                finish()
            }
        }

        binding.etSetupEmail.addTextChangedListener { validateFormRealtime() }
        binding.etSetupNames.addTextChangedListener { validateFormRealtime() }
        binding.etSetupSurnames.addTextChangedListener { validateFormRealtime() }
        binding.etSetupPhone.addTextChangedListener { validateFormRealtime() }
    }

    private fun validateFormRealtime() {
        val email = binding.etSetupEmail.text.toString().trim()
        val names = binding.etSetupNames.text.toString().trim()
        val surnames = binding.etSetupSurnames.text.toString().trim()
        val phone = binding.etSetupPhone.text.toString().trim()

        val isEmailValid = android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()
        val cleanPhoneDigits = phone.replace(Regex("[^0-9]"), "")
        val isPhoneValid = phone.isEmpty() || (cleanPhoneDigits.length in 7..15)
        val isFormValid = isEmailValid && names.isNotEmpty() && surnames.isNotEmpty() && isPhoneValid

        binding.btnSetupSave.isEnabled = isFormValid
        binding.btnSetupSave.alpha = if (isFormValid) 1.0f else 0.5f
    }

    private fun showPhotoOptionsDialog() {
        val options = arrayOf("📸 Tomar Foto", tr(R.string.c_elegir_de_galeria))
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_foto_de_perfil))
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
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        photoFile = File(getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES), "profile_setup_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.provider", photoFile!!)
        intent.putExtra(MediaStore.EXTRA_OUTPUT, uri)
        takePhotoLauncher.launch(intent)
    }

    private fun validateAndSave() {
        val email = binding.etSetupEmail.text.toString().trim()
        val names = binding.etSetupNames.text.toString().trim()
        val surnames = binding.etSetupSurnames.text.toString().trim()
        val phone = binding.etSetupPhone.text.toString().trim()

        if (email.isEmpty() || !android.util.Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            Toast.makeText(this, tr(R.string.c_ingresa_un_correo_electronico_valido), Toast.LENGTH_SHORT).show()
            return
        }

        if (names.isEmpty() || surnames.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_completa_tus_nombres_y_apellidos), Toast.LENGTH_SHORT).show()
            return
        }

        val cleanPhoneDigits = phone.replace(Regex("[^0-9]"), "")
        if (phone.isNotEmpty() && cleanPhoneDigits.length !in 7..15) {
            Toast.makeText(this, tr(R.string.c_si_ingresas_un_celular_debe_ser), Toast.LENGTH_LONG).show()
            return
        }

        var fullName = "$names $surnames".trim()
        if (fullName.isBlank() || fullName.equals("Usuario Gomezmart", ignoreCase = true) || fullName.equals("Usuario GoMezMart", ignoreCase = true)) {
            fullName = UserNameGenerator.getOrGenerateName(this, null, auth.currentUser?.uid)
        }
        saveAll(fullName, phone, email)
    }

    private fun saveAll(fullName: String, phone: String, email: String) {
        val loading = AlertDialog.Builder(this).setMessage(tr(R.string.c_guardando_perfil)).setCancelable(false).show()

        lifecycleScope.launch {
            try {
                val userId = auth.currentUser?.uid ?: run {
                    loading.dismiss()
                    return@launch
                }

                val normalizedPhone = if (phone.isNotBlank()) {
                    com.gomezmart.app.util.IdentityGovernanceClient.normalizePhoneE164(phone)
                } else {
                    ""
                }
                if (phone.isNotBlank() && normalizedPhone.isBlank()) {
                    loading.dismiss()
                    Toast.makeText(this@ProfileSetupActivity, tr(R.string.c_si_ingresas_un_celular_debe_ser), Toast.LENGTH_LONG).show()
                    return@launch
                }

                var finalPhotoUrl = initialPhotoUrl?.trim().orEmpty()

                // 1. Subir foto si se seleccionó una nueva
                selectedPhotoUri?.let { uri ->
                    val file = if (uri.scheme == "file") File(uri.path!!) else saveUriToFile(uri)
                    file?.let {
                        val path = "profiles/$userId/profile_v2.jpg"
                        finalPhotoUrl = SupabaseManager.uploadImage(com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET, path, it) ?: finalPhotoUrl
                    }
                }

                // 2. Reclamar identidad canónica (@username + email + teléfono E.164) antes de persistir
                val claimOutcome = com.gomezmart.app.util.IdentityGovernanceClient.claimUserIdentity(
                    displayName = fullName,
                    email = email,
                    phone = normalizedPhone,
                    allowDirectorySearch = true,
                    photoUrl = finalPhotoUrl
                )
                when (claimOutcome) {
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.AlreadyExists -> {
                        loading.dismiss()
                        AlertDialog.Builder(this@ProfileSetupActivity)
                            .setTitle(tr(R.string.c_datos_ya_registrados))
                            .setMessage(claimOutcome.message)
                            .setPositiveButton(tr(R.string.c_entendido), null)
                            .show()
                        return@launch
                    }
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.InvalidArgument -> {
                        loading.dismiss()
                        Toast.makeText(this@ProfileSetupActivity, claimOutcome.message, Toast.LENGTH_LONG).show()
                        return@launch
                    }
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.Success -> {
                        if (claimOutcome.username.isNotBlank()) {
                            getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                                .putString("user_username", claimOutcome.username)
                                .apply()
                        }
                    }
                    is com.gomezmart.app.util.IdentityGovernanceClient.ClaimIdentityOutcome.TransientError -> {
                        // Fallback offline/transitorio: validar duplicado de teléfono E.164 en Firestore
                        if (normalizedPhone.isNotEmpty()) {
                            // Las reglas prohíben listar `users`: si la consulta es rechazada no se bloquea el guardado
                            // (la unicidad real del teléfono la garantiza claimUserIdentity en el servidor).
                            val duplicatePhoneQuery = runCatching {
                                db.collection("users")
                                .whereEqualTo("phoneE164", normalizedPhone)
                                .get().await()
                            }.getOrNull()
                            val duplicate = duplicatePhoneQuery?.documents?.find {
                                it.id != userId && it.getString("accountStatus") !in setOf("DELETED", "MERGED")
                            }
                            if (duplicate != null) {
                                loading.dismiss()
                                Toast.makeText(this@ProfileSetupActivity, tr(R.string.c_este_numero_de_celular_ya_esta_2), Toast.LENGTH_LONG).show()
                                return@launch
                            }
                        }
                    }
                }

                val detectedCurrency = com.gomezmart.app.util.CurrencyManager.getCurrency(this@ProfileSetupActivity)
                val extraFields = mapOf<String, Any>(
                    "country" to detectedCurrency.countryName,
                    "country_code" to detectedCurrency.countryCode,
                    "currency_code" to detectedCurrency.code,
                    "currency_symbol" to detectedCurrency.symbol
                )

                com.gomezmart.app.util.UserProfileSyncHelper.publishProfileAtomic(
                    db = db,
                    uid = userId,
                    fullName = fullName,
                    email = email,
                    phone = normalizedPhone,
                    photoUrl = finalPhotoUrl,
                    allowDirectorySearch = true,
                    extraFields = extraFields,
                    awaitCompletion = true
                )

                // 3. Guardar en SharedPreferences
                SessionManager.saveProfileLocally(
                    context = this@ProfileSetupActivity,
                    fullName = fullName,
                    email = email,
                    phone = normalizedPhone,
                    photoUrl = finalPhotoUrl,
                    verified = true
                )
                SessionManager.setLoginInProgress(this@ProfileSetupActivity, false)

                loading.dismiss()
                Toast.makeText(this@ProfileSetupActivity, tr(R.string.c_perfil_guardado_con_exito), Toast.LENGTH_SHORT).show()
                navigateToHome()

            } catch (e: Exception) {
                loading.dismiss()
                Log.e("ProfileSetup", "Error saving: ${e.message}")
                Toast.makeText(this@ProfileSetupActivity, tr(R.string.c_error_al_guardar, e.message), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun saveUriToFile(uri: Uri): File? {
        return try {
            val inputStream = contentResolver.openInputStream(uri)
            val file = File(cacheDir, "temp_profile.jpg")
            file.outputStream().use { output -> inputStream?.copyTo(output) }
            file
        } catch (_: Exception) { null }
    }

    private fun navigateToHome() {
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val bizPrefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)

        val role = appPrefs.getString("user_role", null)
        val bizType = bizPrefs.getString("business_type", null)

        val intent = when (role) {
            "SELLER", "COLLABORATOR" -> if (bizType != null) {
                Intent(this, MainActivity::class.java)
            } else {
                Intent(this, WelcomeRoleActivity::class.java)
            }
            "BUYER" -> Intent(this, BuyerHomeActivity::class.java)
            else -> Intent(this, WelcomeRoleActivity::class.java)
        }

        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
        startActivity(intent)
        finish()
    }
}
