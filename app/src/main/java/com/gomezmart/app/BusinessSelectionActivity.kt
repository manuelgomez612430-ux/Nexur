package com.gomezmart.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.activity.addCallback
import androidx.appcompat.app.AlertDialog
import com.gomezmart.app.databinding.ActivityBusinessSelectionBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.tr

class BusinessSelectionActivity : BaseActivity() {

    private lateinit var binding: ActivityBusinessSelectionBinding
    private var selectedType = ""
    private var currentStep = 1 // 1: Category, 2: Specialty

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityBusinessSelectionBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.root, applyTop = true, applyBottom = true)

        onBackPressedDispatcher.addCallback(this) {
            handleBackNavigation()
        }

        setupListeners()
        updateUI()
        updateCurrencyBadge()
    }

    private fun handleBackNavigation() {
        if (currentStep == 2) {
            goBackToStep1()
        } else {
            // Si es la actividad raíz (venimos del Splash o Login), permitir volver al selector de roles
            if (isTaskRoot) {
                startActivity(Intent(this, WelcomeRoleActivity::class.java))
            }
            finish()
        }
    }

    private fun setupListeners() {
        // STEP 1
        binding.cardProductsCategory.setOnClickListener {
            checkUserAndProceed {
                selectedType = "PRODUCTS"
                saveAndContinue()
            }
        }

        binding.cardServicesCategory.setOnClickListener {
            checkUserAndProceed {
                currentStep = 2
                updateUI()
            }
        }

        // STEP 2
        binding.cardLoans.setOnClickListener {
            selectedType = "LOANS"
            updateUI()
        }

        binding.cardHotel.setOnClickListener {
            selectedType = "HOTEL"
            updateUI()
        }

        binding.btnBackSelection.setOnClickListener {
            onBackPressedDispatcher.onBackPressed()
        }

        binding.btnConfirmSelection.setOnClickListener {
            if (selectedType.isNotEmpty()) {
                saveAndContinue()
            }
        }

        binding.cardActiveCurrency.setOnClickListener {
            com.gomezmart.app.util.CurrencyManager.showCurrencyChooserDialog(this) {
                updateCurrencyBadge()
            }
        }
    }

    private fun checkUserAndProceed(onSuccess: () -> Unit) {
        if (isGuestUser()) {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_acceso_a_sistema_en_modo_invitado))
                .setMessage(tr(R.string.c_estas_intentando_entrar_a_un_sistema))
                .setPositiveButton(tr(R.string.c_iniciar_sesion_2)) { _, _ ->
                    val intent = Intent(this, LoginActivity::class.java)
                    intent.putExtra("FORCE_REGISTER", true)
                    startActivity(intent)
                    finish()
                }
                .setNeutralButton(tr(R.string.c_entrar_de_todas_maneras)) { _, _ ->
                    onSuccess()
                }
                .setNegativeButton(tr(R.string.c_cerrar), null)
                .show()
        } else {
            onSuccess()
        }
    }

    private fun goBackToStep1() {
        currentStep = 1
        selectedType = ""
        updateUI()
    }

    private fun updateCurrencyBadge() {
        val cur = com.gomezmart.app.util.CurrencyManager.getCurrency(this)
        binding.tvActiveCurrencyFlag.text = cur.flagEmoji
        val shortName = cur.displayName.split("•").lastOrNull()?.trim() ?: cur.code
        binding.tvActiveCurrencyText.text = tr(R.string.c_moneda, shortName)
    }

    private fun updateUI() {
        if (currentStep == 1) {
            binding.layoutStep1.visibility = View.VISIBLE
            binding.layoutStep2Services.visibility = View.GONE
            binding.btnBackSelection.visibility = View.VISIBLE
            binding.btnConfirmSelection.visibility = View.GONE
            binding.tvSelectionTitle.text = tr(R.string.c_que_vamos_a_gestionar_hoy)
            binding.tvSelectionSubtitle.text = tr(R.string.c_selecciona_el_tipo_de_rubro_para)
        } else {
            binding.layoutStep1.visibility = View.GONE
            binding.layoutStep2Services.visibility = View.VISIBLE
            binding.btnBackSelection.visibility = View.VISIBLE
            binding.btnConfirmSelection.visibility = View.VISIBLE
            binding.tvSelectionTitle.text = tr(R.string.c_servicios_especializados)
            binding.tvSelectionSubtitle.text = tr(R.string.c_en_que_area_se_especializa_tu)
            
            // Highlight specialty cards
            val isLoans = selectedType == "LOANS"
            val isHotel = selectedType == "HOTEL"

            val purpleColor = androidx.core.content.ContextCompat.getColor(this, R.color.purple_600)
            val slateBorderColor = androidx.core.content.ContextCompat.getColor(this, R.color.slate_200)

            binding.cardLoans.setStrokeColor(android.content.res.ColorStateList.valueOf(if (isLoans) purpleColor else slateBorderColor))
            binding.cardLoans.strokeWidth = if (isLoans) (resources.displayMetrics.density * 2.5f).toInt() else (resources.displayMetrics.density * 1.5f).toInt()
            binding.cardLoans.cardElevation = if (isLoans) resources.displayMetrics.density * 6f else resources.displayMetrics.density * 2f
            binding.ivCheckLoans.visibility = if (isLoans) View.VISIBLE else View.GONE

            binding.cardHotel.setStrokeColor(android.content.res.ColorStateList.valueOf(if (isHotel) purpleColor else slateBorderColor))
            binding.cardHotel.strokeWidth = if (isHotel) (resources.displayMetrics.density * 2.5f).toInt() else (resources.displayMetrics.density * 1.5f).toInt()
            binding.cardHotel.cardElevation = if (isHotel) resources.displayMetrics.density * 6f else resources.displayMetrics.density * 2f
            binding.ivCheckHotel.visibility = if (isHotel) View.VISIBLE else View.GONE
        }
    }

    private fun saveAndContinue() {
        ensureModuleInstalled(selectedType) {
            if (isGuestUser()) {
                proceedToMain(isExploring = true)
            } else {
                checkCloudDataAndProceed()
            }
        }
    }

    private fun checkCloudDataAndProceed() {
        if (isGuestUser()) {
            proceedToMain(isExploring = true)
            return
        }
        val userId = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid
        if (userId == null) {
            proceedToMain(isExploring = true)
            return
        }

        // Diálogo de verificación
        val loading = androidx.appcompat.app.AlertDialog.Builder(this)
            .setMessage(tr(R.string.c_verificando_datos_en_la_nube))
            .setCancelable(false)
            .show()

        val db = com.google.firebase.firestore.FirebaseFirestore.getInstance()
        val collectionName = when (selectedType) {
            "LOANS" -> "loans"
            "HOTEL" -> "hotel_rooms"
            else -> "products"
        }

        db.collection("users").document(userId).collection(collectionName).limit(1).get()
            .addOnSuccessListener { snapshot ->
                loading.dismiss()
                if (!snapshot.isEmpty) {
                    showRestoreDataDialog()
                } else {
                    val savedName = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                        .getString("${selectedType}_name", null)
                    val isConfigured = com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(savedName)
                    proceedToMain(isExploring = !isConfigured)
                }
            }
            .addOnFailureListener {
                loading.dismiss()
                proceedToMain(isExploring = true)
            }
    }

    private fun showRestoreDataDialog() {
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_datos_encontrados))
            .setMessage(tr(R.string.c_hemos_detectado_informacion_guardada_en))
            .setPositiveButton(tr(R.string.c_si_restaurar)) { _, _ ->
                performFullSync()
            }
            .setNegativeButton(tr(R.string.c_empezar_de_cero)) { _, _ ->
                proceedToMain(isExploring = true)
            }
            .show()
    }

    private fun performFullSync() {
        val loading = androidx.appcompat.app.AlertDialog.Builder(this)
            .setMessage(tr(R.string.c_descargando_toda_tu_informacion))
            .setCancelable(false)
            .show()

        SyncManager(this).downloadEverythingFromCloud {
            loading.dismiss()
            proceedToMain(isExploring = false)
        }
    }

    private fun proceedToMain(isExploring: Boolean = false) {
        com.gomezmart.app.util.SystemLoadingDialog.show(this, selectedType) {
            com.gomezmart.app.util.SessionManager.setLoginInProgress(this, false)
            val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
            appPrefs.edit()
                .putString("last_active_interface", "BUSINESS")
                .putBoolean("is_profile_verified", true)
                .apply()

            val prefs = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            prefs.edit()
                .putBoolean("is_collaborator_mode", false)
                .putString("business_type", selectedType)
                .apply()

            // En Modo Exploración NO se guarda configuración ni se altera el rol público
            // hasta que el usuario cree su primer registro real o configure su negocio.
            com.gomezmart.app.util.AuthBootstrapRepository.setExploringSystem(this, selectedType, isExploring)
            com.gomezmart.app.util.InterfaceMenuOrderHelper.recordSystemSelected(this, selectedType)

            startActivity(Intent(this, MainActivity::class.java))
            finish()
        }
    }
}
