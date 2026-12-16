package com.gomezmart.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import com.bumptech.glide.Glide
import com.gomezmart.app.databinding.ActivitySettingsBinding
import java.io.File
import java.io.FileOutputStream
import com.gomezmart.app.util.tr

class SettingsActivity : BaseActivity() {

    private lateinit var binding: ActivitySettingsBinding
    private var selectedLogoUri: Uri? = null

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let {
            selectedLogoUri = it
            showSelectedLogo(it)
            Toast.makeText(this, tr(R.string.c_foto_seleccionada), Toast.LENGTH_SHORT).show()
        }
    }

    private fun showSelectedLogo(uri: Any) {
        Glide.with(this)
            .load(uri)
            .centerCrop()
            .into(binding.ivBusinessLogo)
        
        binding.ivBusinessLogo.alpha = 1.0f
        binding.ivBusinessLogo.setPadding(0, 0, 0, 0) // Quitar padding para que se vea redondeado completo
        binding.ivBusinessLogo.imageTintList = null
    }

    private fun showPlaceholderLogo() {
        binding.ivBusinessLogo.setImageResource(android.R.drawable.ic_menu_gallery)
        binding.ivBusinessLogo.alpha = 0.5f
        val padding = (40 * resources.displayMetrics.density).toInt()
        binding.ivBusinessLogo.setPadding(padding, padding, padding, padding)
        binding.ivBusinessLogo.imageTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.slate_400))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)
        // Barras del sistema: la app dibuja de borde a borde (BaseActivity); sin esto la cabecera queda bajo la hora
        // y los botones de abajo bajo la barra de navegación.
        applyWindowInsets(binding.appBarSettings, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.root, applyTop = false, applyBottom = true)

        loadSettings()

        binding.toolbarSettings.setNavigationOnClickListener { finish() }
        binding.btnSaveSettingsToolbar.setOnClickListener { saveSettings() }
        
        val pickAction = { pickImageLauncher.launch("image/*") }
        binding.cardBusinessLogo.setOnClickListener { pickAction() }
        binding.btnChangeLogoFab.setOnClickListener { pickAction() }
        
        binding.btnInfoCapital.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_que_es_el_capital))
                .setMessage(tr(R.string.c_es_el_dinero_total_que_has))
                .setPositiveButton(tr(R.string.c_entendido), null).show()
        }

        binding.etCurrencySymbol.isFocusable = false
        binding.etCurrencySymbol.isClickable = true
        binding.etCurrencySymbol.setOnClickListener {
            showCurrencyChooser()
        }
    }

    private fun showCurrencyChooser() {
        val options = com.gomezmart.app.util.CurrencyManager.ALL_CURRENCIES
        val labels = options.map { "${it.flagEmoji}  ${it.displayName}" }.toTypedArray()
        val current = com.gomezmart.app.util.CurrencyManager.getCurrency(this)
        val currentIndex = com.gomezmart.app.util.CurrencyManager.indexOf(current)

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_selecciona_la_moneda_de_tu_negocio))
            .setSingleChoiceItems(labels, currentIndex) { dialog, which ->
                val chosen = options[which]
                binding.etCurrencySymbol.setText(chosen.symbol)
                com.gomezmart.app.util.CurrencyManager.setCurrency(this, chosen, syncToCloud = true)
                dialog.dismiss()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun loadSettings() {
        val prefs = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        
        // --- REDISEÑO CONTEXTUAL PREMIUM ---
        val systemLabel = when(businessType) {
            "HOTEL" -> "Hospedaje"
            "LOANS" -> "Préstamos"
            else -> "Negocio"
        }
        
        binding.toolbarSettings.title = ""
        binding.txtToolbarTitle.text = tr(R.string.c_configuracion_de_negocio_virtual)
        binding.tvSystemTypeLabel.text = tr(R.string.c_panel_de_configuracion_publica, systemLabel)
        
        // Cargar datos EXCLUSIVOS
        binding.etBusinessName.setText(prefs.getString("${businessType}_name", ""))
        binding.etBusinessDescription.setText(prefs.getString("${businessType}_description", ""))
        binding.etBusinessRuc.setText(prefs.getString("${businessType}_ruc", ""))
        binding.etBusinessAddress.setText(prefs.getString("${businessType}_address", ""))
        binding.etBusinessPhone.setText(prefs.getString("${businessType}_phone", ""))
        
        binding.etOwnerName.setText(prefs.getString("${businessType}_owner_name", ""))
        binding.etOwnerDni.setText(prefs.getString("${businessType}_owner_dni", ""))
        
        // Cargar moneda con CurrencyManager
        val currentCurrency = com.gomezmart.app.util.CurrencyManager.getCurrency(this)
        binding.etCurrencySymbol.setText(currentCurrency.symbol)
        com.gomezmart.app.util.SecurityPinStore.migrateLegacyIfNeeded(this)
        binding.etSecurityPin.setText("")
        refreshPinRemoveOption()
        binding.switchPublishStore.isChecked = prefs.getBoolean("${businessType}_is_published", false)

        val logoPath = prefs.getString("${businessType}_logo_local", null)
        if (!logoPath.isNullOrEmpty()) {
            val file = File(logoPath)
            if (file.exists()) showSelectedLogo(file)
            else showPlaceholderLogo()
        } else {
            showPlaceholderLogo()
        }
    }

    /** Si hay PIN, muestra un botón en el campo para quitarlo (pidiendo el PIN actual). */
    private fun refreshPinRemoveOption() {
        val til = binding.tilSecurityPin
        if (com.gomezmart.app.util.SecurityPinStore.hasPin(this)) {
            binding.etSecurityPin.hint = tr(R.string.c_pin_activo_vacio_mantener)
            til.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_CUSTOM
            til.setEndIconDrawable(R.drawable.ic_delete_outline_24)
            til.endIconContentDescription = "Quitar PIN"
            til.setEndIconOnClickListener { askRemovePin() }
        } else {
            binding.etSecurityPin.hint = null
            til.endIconMode = com.google.android.material.textfield.TextInputLayout.END_ICON_NONE
        }
    }

    private fun askRemovePin() {
        val etPin = android.widget.EditText(this).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD
            hint = tr(R.string.c_pin_actual)
        }
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_quitar_pin))
            .setMessage(tr(R.string.c_escribe_tu_pin_actual_para_quitarlo))
            .setView(etPin)
            .setPositiveButton(tr(R.string.c_quitar_2)) { _, _ ->
                if (com.gomezmart.app.util.SecurityPinStore.verifyPin(this, etPin.text.toString())) {
                    com.gomezmart.app.util.SecurityPinStore.clearPin(this)
                    binding.etSecurityPin.setText("")
                    refreshPinRemoveOption()
                    Toast.makeText(this, tr(R.string.c_pin_quitado), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, tr(R.string.c_pin_incorrecto_2), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun saveSettings() {
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        
        val name = binding.etBusinessName.text.toString().trim()
        val description = binding.etBusinessDescription.text.toString().trim()
        val ruc = binding.etBusinessRuc.text.toString().trim()
        val address = binding.etBusinessAddress.text.toString().trim()
        val phone = binding.etBusinessPhone.text.toString().trim()
        
        val ownerName = binding.etOwnerName.text.toString().trim()
        val ownerDni = binding.etOwnerDni.text.toString().trim()
        
        val currency = binding.etCurrencySymbol.text.toString().trim()
        val pin = binding.etSecurityPin.text.toString().trim()
        val isPublished = binding.switchPublishStore.isChecked

        if (name.isNotEmpty()) {
            
            var localPath = prefs.getString("${businessType}_logo_local", null)
            selectedLogoUri?.let { uri ->
                localPath = saveImageToInternalStorage(uri, businessType)
            }

            prefs.edit().apply {
                // Guardar en el perfil EXCLUSIVO del sistema actual
                putString("${businessType}_name", name)
                putString("${businessType}_description", description)
                putString("${businessType}_ruc", ruc)
                putString("${businessType}_address", address)
                putString("${businessType}_phone", phone)
                putString("${businessType}_owner_name", ownerName)
                putString("${businessType}_owner_dni", ownerDni)
                putString("${businessType}_currency", currency)
                putBoolean("${businessType}_is_published", isPublished)
                putString("${businessType}_logo_local", localPath)

                // Sincronizar campos globales
                putString("business_name", name)
                putString("business_address", address)
                putString("business_phone", phone)
                putString("business_ruc", ruc)
                putString("currency_symbol", currency)
                putBoolean("is_online_store", isPublished)
                
                apply()
            }
            if (pin.isNotEmpty()) {
                com.gomezmart.app.util.SecurityPinStore.savePin(this, pin)
            }

            com.gomezmart.app.util.CurrencyManager.setCurrency(
                this,
                com.gomezmart.app.util.CurrencyManager.findBySymbol(currency),
                syncToCloud = true
            )
            
            // Sincronizar con la nube
            SyncManager(this).syncBusinessSettingsToCloud()
            
            Toast.makeText(this, tr(R.string.c_perfil_de_negocio_actualizado_con_exito), Toast.LENGTH_SHORT).show()
            finish()
        } else {
            Toast.makeText(this, tr(R.string.c_por_favor_cuentanos_el_nombre_de), Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveImageToInternalStorage(uri: Uri, type: String): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri)
            val file = File(filesDir, "logo_${type.lowercase()}.png")
            val outputStream = FileOutputStream(file)
            inputStream?.copyTo(outputStream)
            inputStream?.close()
            outputStream.close()
            file.absolutePath
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}
