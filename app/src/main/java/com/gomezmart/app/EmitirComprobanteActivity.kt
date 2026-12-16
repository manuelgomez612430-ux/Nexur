package com.gomezmart.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.data.SaleEntity
import com.gomezmart.app.databinding.ActivityEmitirComprobanteBinding
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.ComprobantePdfGenerator
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ThermalPrinterManager
import com.gomezmart.app.util.UserPlanVisualHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import com.gomezmart.app.util.tr

class EmitirComprobanteActivity : BaseActivity() {

    private data class SimulatedItem(
        val id: String,
        val name: String,
        val unitPrice: Double,
        var quantity: Int
    )

    private lateinit var binding: ActivityEmitirComprobanteBinding
    private val database by lazy { AppDatabase.getDatabase(this) }

    private var selectedPaperFormat: String = ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_58MM
    private var selectedDocType: String = DOC_NOTA_VENTA
    private var selectedPrinterName: String = ""
    private var selectedPrinterAddress: String = ""
    private var currencySymbol: String = "S/"

    private var canUseCustomLogo: Boolean = false
    private var activeDetailedTier: String = BillingManager.TIER_FREE
    private var resolvedCloudDetailedTier: String? = null
    private var cloudLogoUrl: String? = null
    private var savedUseBusinessLogoPref: Boolean = false
    private val userEditedFields = mutableSetOf<Int>()
    private var isPopulatingForm: Boolean = false
    private var pendingActionAfterBtPermission: (() -> Unit)? = null

    private var gomezmartMonoLogo: Bitmap? = null
    private var gomezmartColorLogo: Bitmap? = null
    private var currentThermalLogoBitmap: Bitmap? = null
    private var currentA4LogoBitmap: Bitmap? = null
    private var logoLoadJob: Job? = null

    private val simulatedItems = mutableListOf(
        SimulatedItem(
            id = SIM_DEFAULT_ID,
            name = "Producto de ejemplo",
            unitPrice = 25.00,
            quantity = 1
        )
    )

    private val bluetoothConnectPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val pending = pendingActionAfterBtPermission
        pendingActionAfterBtPermission = null
        if (granted) {
            pending?.invoke()
        } else {
            Toast.makeText(
                this,
                tr(R.string.c_se_necesita_el_permiso_de_dispositivos),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEmitirComprobanteBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyEdgeToEdgeInsets()
        loadInitialState()
        setupListeners()
        renderPrinterStatus()
        updatePaperFormatUi()
        updateDocTypeUi()
        renderSimulatedItems()
        refreshPreviewLogo()
        refreshTicketPreview()
        syncPlanAndBusinessProfileFromCloud()
    }

    override fun onResume() {
        super.onResume()
        refreshPlanEligibility()
        ViewCompat.requestApplyInsets(binding.layoutTicketeraHeader)
        ViewCompat.requestApplyInsets(binding.layoutBottomActions)
    }

    private fun applyEdgeToEdgeInsets() {
        val headerBaseTop = binding.layoutTicketeraHeader.paddingTop
        val headerBaseLeft = binding.layoutTicketeraHeader.paddingLeft
        val headerBaseRight = binding.layoutTicketeraHeader.paddingRight
        val headerBaseBottom = binding.layoutTicketeraHeader.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.layoutTicketeraHeader) { view, insets ->
            val topBars = insets.getInsets(
                WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(
                headerBaseLeft,
                headerBaseTop + topBars.top,
                headerBaseRight,
                headerBaseBottom
            )
            insets
        }

        val bottomBaseTop = binding.layoutBottomActions.paddingTop
        val bottomBaseLeft = binding.layoutBottomActions.paddingLeft
        val bottomBaseRight = binding.layoutBottomActions.paddingRight
        val bottomBaseBottom = binding.layoutBottomActions.paddingBottom

        ViewCompat.setOnApplyWindowInsetsListener(binding.layoutBottomActions) { view, insets ->
            val navAndCutout = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val safeBottom = max(navAndCutout.bottom, ime.bottom)
            view.setPadding(
                bottomBaseLeft,
                bottomBaseTop,
                bottomBaseRight,
                bottomBaseBottom + safeBottom
            )
            insets
        }

        ViewCompat.requestApplyInsets(binding.layoutTicketeraHeader)
        ViewCompat.requestApplyInsets(binding.layoutBottomActions)
    }

    private fun loadInitialState() {
        val bizPrefs = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        currencySymbol = bizPrefs.getString("currency_symbol", "S/")?.takeIf { it.isNotBlank() } ?: "S/"

        val config = ComprobantePdfGenerator.loadConfig(this)
        selectedPaperFormat = config.paperFormat
        selectedPrinterName = config.printerName
        selectedPrinterAddress = config.printerAddress
        savedUseBusinessLogoPref = config.useBusinessLogo

        isPopulatingForm = true
        binding.etBusinessName.setText(config.businessName)
        binding.etBusinessRuc.setText(config.ruc)
        binding.etBusinessAddress.setText(config.address)
        binding.etBusinessPhone.setText(config.phone)
        binding.etSerieBoleta.setText(config.boletaSeries)
        binding.etSerieFactura.setText(config.facturaSeries)
        binding.etFooterMessage.setText(config.footerMessage)

        when (selectedPaperFormat) {
            ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_80MM ->
                binding.chipGroupPaperFormat.check(R.id.chipFormat80mm)
            ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_A4 ->
                binding.chipGroupPaperFormat.check(R.id.chipFormatA4)
            else ->
                binding.chipGroupPaperFormat.check(R.id.chipFormat58mm)
        }

        binding.chipGroupDocType.check(R.id.chipDocNotaVenta)
        isPopulatingForm = false

        refreshPlanEligibility(initialUseLogo = config.useBusinessLogo)
    }

    private fun refreshPlanEligibility(initialUseLogo: Boolean? = null) {
        val localActiveTier = BillingManager.normalizeTier(BillingManager.getActiveTier(this))
        val cloudTier = resolvedCloudDetailedTier?.let { BillingManager.normalizeTier(it) } ?: BillingManager.TIER_FREE
        val effectiveTier = if (BillingManager.getTierRank(cloudTier) > BillingManager.getTierRank(localActiveTier)) {
            cloudTier
        } else {
            localActiveTier
        }
        activeDetailedTier = effectiveTier
        canUseCustomLogo = BillingManager.canUseCustomTicketLogo(effectiveTier)
        val planDisplayName = BillingManager.getDisplayName(effectiveTier)

        isPopulatingForm = true
        binding.tvProLogoBadge.text = tr(R.string.c_desde_basico)
        if (canUseCustomLogo) {
            binding.cardProLogoBadge.visibility = View.GONE
            binding.tvUseLogoHelper.text =
                tr(R.string.c_muestra_el_logo_de_tu_negocio, planDisplayName)
            if (initialUseLogo != null) {
                binding.switchUseBusinessLogo.isChecked = initialUseLogo
            }
        } else {
            binding.cardProLogoBadge.visibility = View.VISIBLE
            binding.tvUseLogoHelper.text =
                tr(R.string.c_en_plan_gratuito_los_tickets_muestran, BillingManager.PLAN_FALLBACK_PRICES[BillingManager.TIER_BASIC] ?: "S/ 19.90")
            binding.switchUseBusinessLogo.isChecked = false
        }
        isPopulatingForm = false
    }

    private fun syncPlanAndBusinessProfileFromCloud() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid?.takeIf { it.isNotBlank() } ?: return
        lifecycleScope.launch(Dispatchers.IO) {
            val db = FirebaseFirestore.getInstance()

            // 1. Resolver plan real desde users/{uid} (fallback user_directory/{uid})
            val userDoc = runCatching {
                db.collection("users").document(uid).get().await()
            }.getOrNull()
            var planState = UserPlanVisualHelper.resolveFromDocument(userDoc)
            if (!BillingManager.canUseCustomTicketLogo(planState.detailedTier)) {
                val dirDoc = runCatching {
                    db.collection("user_directory").document(uid).get().await()
                }.getOrNull()
                val dirState = UserPlanVisualHelper.resolveFromDocument(dirDoc)
                if (BillingManager.canUseCustomTicketLogo(dirState.detailedTier)) {
                    planState = dirState
                }
            }

            // 2. Precargar perfil del negocio desde users/{uid}/settings/PRODUCTS (fallback settings/business)
            val bizPrefs = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            val bType = bizPrefs.getString("business_type", "PRODUCTS")
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: "PRODUCTS"

            val settingsDocs = buildList {
                val primaryDocId = if (bType == "SERVICES") "PRODUCTS" else bType
                runCatching {
                    db.collection("users").document(uid)
                        .collection("settings").document(primaryDocId)
                        .get().await()
                }.getOrNull()?.takeIf { it.exists() }?.let { add(it) }

                if (primaryDocId != "PRODUCTS") {
                    runCatching {
                        db.collection("users").document(uid)
                            .collection("settings").document("PRODUCTS")
                            .get().await()
                    }.getOrNull()?.takeIf { it.exists() }?.let { add(it) }
                }

                runCatching {
                    db.collection("users").document(uid)
                        .collection("settings").document("business")
                        .get().await()
                }.getOrNull()?.takeIf { it.exists() }?.let { add(it) }
            }

            fun pickField(vararg keys: String): String {
                for (doc in settingsDocs) {
                    for (key in keys) {
                        val value = doc.getString(key)?.trim()
                        if (!value.isNullOrBlank()) return value
                    }
                }
                return ""
            }

            val remoteName = pickField("business_name", "name", "storeName")
            val remoteAddress = pickField("business_address", "address")
            val remotePhone = pickField("business_phone", "phone")
            val remoteRuc = pickField("business_ruc", "ruc")
            val remoteLogoUrl = pickField("business_logo_url", "logoUrl")

            // Cachear en BusinessPrefs solo los campos que todavía no estaban configurados localmente
            val editor = bizPrefs.edit()
            var prefsChanged = false
            if (remoteName.isNotBlank() && bizPrefs.getString("business_name", null).isNullOrBlank()) {
                editor.putString("business_name", remoteName)
                if (bizPrefs.getString("${bType}_name", null).isNullOrBlank()) {
                    editor.putString("${bType}_name", remoteName)
                }
                prefsChanged = true
            }
            if (remoteAddress.isNotBlank() && bizPrefs.getString("business_address", null).isNullOrBlank()) {
                editor.putString("business_address", remoteAddress)
                if (bizPrefs.getString("${bType}_address", null).isNullOrBlank()) {
                    editor.putString("${bType}_address", remoteAddress)
                }
                prefsChanged = true
            }
            if (remotePhone.isNotBlank() && bizPrefs.getString("business_phone", null).isNullOrBlank()) {
                editor.putString("business_phone", remotePhone)
                if (bizPrefs.getString("${bType}_phone", null).isNullOrBlank()) {
                    editor.putString("${bType}_phone", remotePhone)
                }
                prefsChanged = true
            }
            if (remoteRuc.isNotBlank() && bizPrefs.getString("business_ruc", null).isNullOrBlank()) {
                editor.putString("business_ruc", remoteRuc)
                if (bizPrefs.getString("${bType}_ruc", null).isNullOrBlank()) {
                    editor.putString("${bType}_ruc", remoteRuc)
                }
                prefsChanged = true
            }
            if (remoteLogoUrl.isNotBlank() && bizPrefs.getString("business_logo_url", null).isNullOrBlank()) {
                editor.putString("business_logo_url", remoteLogoUrl)
                if (bizPrefs.getString("${bType}_logo_url", null).isNullOrBlank()) {
                    editor.putString("${bType}_logo_url", remoteLogoUrl)
                }
                prefsChanged = true
            }
            if (prefsChanged) {
                editor.apply()
            }

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                resolvedCloudDetailedTier = planState.detailedTier
                if (remoteLogoUrl.isNotBlank()) {
                    cloudLogoUrl = remoteLogoUrl
                }

                isPopulatingForm = true
                if (remoteName.isNotBlank() && R.id.etBusinessName !in userEditedFields) {
                    val currentName = binding.etBusinessName.text?.toString()?.trim().orEmpty()
                    if (currentName.isBlank() || currentName.equals("MI NEGOCIO", ignoreCase = true)) {
                        binding.etBusinessName.setText(remoteName)
                    }
                }
                if (remoteRuc.isNotBlank() && R.id.etBusinessRuc !in userEditedFields) {
                    if (binding.etBusinessRuc.text?.toString()?.trim().isNullOrBlank()) {
                        binding.etBusinessRuc.setText(remoteRuc)
                    }
                }
                if (remoteAddress.isNotBlank() && R.id.etBusinessAddress !in userEditedFields) {
                    if (binding.etBusinessAddress.text?.toString()?.trim().isNullOrBlank()) {
                        binding.etBusinessAddress.setText(remoteAddress)
                    }
                }
                if (remotePhone.isNotBlank() && R.id.etBusinessPhone !in userEditedFields) {
                    if (binding.etBusinessPhone.text?.toString()?.trim().isNullOrBlank()) {
                        binding.etBusinessPhone.setText(remotePhone)
                    }
                }
                isPopulatingForm = false

                val initialSwitchState = if (R.id.switchUseBusinessLogo !in userEditedFields) {
                    savedUseBusinessLogoPref
                } else {
                    null
                }
                refreshPlanEligibility(initialUseLogo = initialSwitchState)
                refreshPreviewLogo()
                refreshTicketPreview()
            }
        }
    }

    private fun setupListeners() {
        binding.btnBackEmitir.setOnClickListener { finish() }

        binding.btnConnectPrinter.setOnClickListener {
            ensureBluetoothPermissionThen {
                showPairedPrintersDialog()
            }
        }

        binding.tvDisconnectPrinter.setOnClickListener {
            selectedPrinterName = ""
            selectedPrinterAddress = ""
            ComprobantePdfGenerator.saveConfig(this, buildCurrentConfig())
            renderPrinterStatus()
            Toast.makeText(this, tr(R.string.c_ticketera_bluetooth_desvinculada), Toast.LENGTH_SHORT).show()
        }

        binding.chipGroupPaperFormat.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isPopulatingForm) return@setOnCheckedStateChangeListener
            val id = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            selectedPaperFormat = when (id) {
                R.id.chipFormat80mm -> ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_80MM
                R.id.chipFormatA4 -> ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_A4
                else -> ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_58MM
            }
            updatePaperFormatUi()
            refreshPreviewLogo()
            refreshTicketPreview()
        }

        binding.chipGroupDocType.setOnCheckedStateChangeListener { _, _ ->
            if (isPopulatingForm) return@setOnCheckedStateChangeListener
            selectedDocType = DOC_NOTA_VENTA
            if (!binding.chipDocNotaVenta.isChecked) {
                isPopulatingForm = true
                binding.chipGroupDocType.check(R.id.chipDocNotaVenta)
                isPopulatingForm = false
            }
            updateDocTypeUi()
            refreshTicketPreview()
        }

        binding.chipDocBoleta.setOnClickListener {
            Toast.makeText(
                this,
                tr(R.string.c_boleta_electronica_disponible_proximamen),
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.chipDocFactura.setOnClickListener {
            Toast.makeText(
                this,
                tr(R.string.c_factura_electronica_disponible_proximame),
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnPickInventoryProduct.setOnClickListener {
            openInventoryProductPicker()
        }

        fun attachLivePreviewWatcher(editText: EditText) {
            editText.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (!isPopulatingForm) {
                        userEditedFields.add(editText.id)
                        refreshTicketPreview()
                    }
                }
            })
        }
        attachLivePreviewWatcher(binding.etBusinessName)
        attachLivePreviewWatcher(binding.etBusinessRuc)
        attachLivePreviewWatcher(binding.etBusinessAddress)
        attachLivePreviewWatcher(binding.etBusinessPhone)
        attachLivePreviewWatcher(binding.etSerieBoleta)
        attachLivePreviewWatcher(binding.etSerieFactura)
        attachLivePreviewWatcher(binding.etFooterMessage)

        binding.switchUseBusinessLogo.setOnCheckedChangeListener { buttonView, isChecked ->
            if (isPopulatingForm) return@setOnCheckedChangeListener
            userEditedFields.add(R.id.switchUseBusinessLogo)
            if (isChecked && !canUseCustomLogo) {
                isPopulatingForm = true
                buttonView.isChecked = false
                isPopulatingForm = false
                showProLogoRequiredDialog()
                return@setOnCheckedChangeListener
            }
            refreshPreviewLogo()
            refreshTicketPreview()
        }

        binding.btnPrintTest.setOnClickListener {
            handlePrintTestClick()
        }

        binding.btnSaveTicketera.setOnClickListener {
            val updated = buildCurrentConfig()
            ComprobantePdfGenerator.saveConfig(this, updated)
            Toast.makeText(this, tr(R.string.c_configuracion_de_mi_ticketera_guardada), Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderPrinterStatus() {
        if (selectedPrinterAddress.isNotBlank()) {
            val displayName = selectedPrinterName.ifBlank { "Ticketera Bluetooth" }
            binding.tvPrinterStatus.text = tr(R.string.c_vinculada, displayName)
            binding.tvPrinterSubstatus.text = tr(R.string.c_bluetooth, selectedPrinterAddress)
            binding.btnConnectPrinter.text = tr(R.string.c_cambiar)
            binding.tvDisconnectPrinter.visibility = View.VISIBLE
        } else {
            binding.tvPrinterStatus.text = tr(R.string.c_sin_ticketera_bluetooth_vinculada)
            binding.tvPrinterSubstatus.text = tr(R.string.c_conecta_una_impresora_termica_bluetooth)
            binding.btnConnectPrinter.text = tr(R.string.c_conectar)
            binding.tvDisconnectPrinter.visibility = View.GONE
        }
    }

    private fun ensureBluetoothPermissionThen(onGranted: () -> Unit) {
        if (ThermalPrinterManager.hasBluetoothConnectPermission(this)) {
            onGranted()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            pendingActionAfterBtPermission = onGranted
            bluetoothConnectPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            onGranted()
        }
    }

    private fun showPairedPrintersDialog() {
        val printers = ThermalPrinterManager.getPairedPrinters(this)
        if (printers.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_sin_impresoras_bluetooth_emparejadas))
                .setMessage(
                    tr(R.string.c_primero_empareja_tu_ticketera_termica_de) +
                        "(PIN habitual: 0000 o 1234). Luego regresa aquí y pulsa Conectar."
                )
                .setPositiveButton(tr(R.string.c_abrir_bluetooth)) { _, _ ->
                    try {
                        startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    } catch (_: Exception) {
                        Toast.makeText(this, tr(R.string.c_abre_ajustes_bluetooth_en_tu_telefono), Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(tr(R.string.c_entendido), null)
                .show()
            return
        }

        val labels = printers.map { "${it.name}\n${it.address}" }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_selecciona_tu_ticketera_bluetooth))
            .setItems(labels) { _, which ->
                val chosen = printers[which]
                selectedPrinterName = chosen.name
                selectedPrinterAddress = chosen.address
                ComprobantePdfGenerator.saveConfig(this, buildCurrentConfig())
                renderPrinterStatus()
                Toast.makeText(this, tr(R.string.c_ticketera_vinculada, chosen.name), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun updatePaperFormatUi() {
        val isA4 = selectedPaperFormat == ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_A4
        binding.cardThermalPaper.visibility = if (isA4) View.GONE else View.VISIBLE
        binding.cardA4Paper.visibility = if (isA4) View.VISIBLE else View.GONE

        when (selectedPaperFormat) {
            ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_58MM -> {
                binding.cardThermalPaper.minimumWidth = dpToPx(220)
                binding.tvTicketPreviewBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                binding.tvPreviewFormatBadge.text = tr(R.string.c_58_mm_termico_b_n)
            }
            ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_80MM -> {
                binding.cardThermalPaper.minimumWidth = dpToPx(260)
                binding.tvTicketPreviewBody.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                binding.tvPreviewFormatBadge.text = tr(R.string.c_80_mm_termico_b_n)
            }
            else -> {
                binding.tvPreviewFormatBadge.text = tr(R.string.c_a4_documento_pdf)
            }
        }
    }

    private fun updateDocTypeUi() {
        selectedDocType = DOC_NOTA_VENTA
        binding.cardSunatNotice.visibility = View.VISIBLE
    }

    private fun buildCurrentConfig(): ComprobantePdfGenerator.ComprobanteConfig {
        val cleanBoleta = binding.etSerieBoleta.text?.toString()?.trim()
            .orEmpty()
            .ifBlank { ComprobantePdfGenerator.ComprobanteConfig.DEFAULT_SERIE_BOLETA }
            .uppercase(Locale.ROOT)
        val cleanFactura = binding.etSerieFactura.text?.toString()?.trim()
            .orEmpty()
            .ifBlank { ComprobantePdfGenerator.ComprobanteConfig.DEFAULT_SERIE_FACTURA }
            .uppercase(Locale.ROOT)

        return ComprobantePdfGenerator.ComprobanteConfig(
            businessName = binding.etBusinessName.text?.toString()?.trim().orEmpty(),
            ruc = binding.etBusinessRuc.text?.toString()?.trim().orEmpty(),
            address = binding.etBusinessAddress.text?.toString()?.trim().orEmpty(),
            phone = binding.etBusinessPhone.text?.toString()?.trim().orEmpty(),
            boletaSeries = cleanBoleta,
            facturaSeries = cleanFactura,
            footerMessage = binding.etFooterMessage.text?.toString()?.trim().orEmpty(),
            paperFormat = selectedPaperFormat,
            useBusinessLogo = canUseCustomLogo && binding.switchUseBusinessLogo.isChecked,
            printerName = selectedPrinterName,
            printerAddress = selectedPrinterAddress
        )
    }

    private fun buildCurrentTicketPayload(
        config: ComprobantePdfGenerator.ComprobanteConfig
    ): ThermalPrinterManager.TicketPayload {
        val series = config.resolveSeries(selectedDocType)
        val customerName = if (selectedDocType == DOC_FACTURA) {
            "Cliente de prueba S.A.C."
        } else {
            "Cliente de prueba"
        }
        val customerDoc = when (selectedDocType) {
            DOC_FACTURA -> "20123456789"
            DOC_BOLETA -> "12345678"
            else -> "---"
        }
        val lineItems = simulatedItems.map {
            ThermalPrinterManager.TicketLineItem(
                name = it.name,
                quantity = it.quantity,
                unitPrice = it.unitPrice
            )
        }
        return ThermalPrinterManager.TicketPayload(
            docType = selectedDocType,
            seriesNumber = "$series-000001",
            config = config,
            customerName = customerName,
            customerDoc = customerDoc,
            items = lineItems,
            currencySymbol = currencySymbol,
            isSimulation = true,
            logoBitmap = currentThermalLogoBitmap,
            showGoMezMartFooter = !config.useBusinessLogo
        )
    }

    private fun refreshTicketPreview() {
        val config = buildCurrentConfig()
        val payload = buildCurrentTicketPayload(config)
        if (selectedPaperFormat == ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_A4) {
            renderA4Preview(payload)
        } else {
            binding.tvTicketPreviewBody.text = ThermalPrinterManager.formatPlainTextTicket(payload)
        }
    }

    private fun renderA4Preview(payload: ThermalPrinterManager.TicketPayload) {
        val cfg = payload.config
        val docTypeUpper = payload.docType.trim().uppercase(Locale.ROOT)
        val currency = payload.currencySymbol.ifBlank { "S/" }

        val businessName = cfg.businessName.trim().ifBlank { "MI NEGOCIO" }.uppercase(Locale.getDefault())
        binding.tvA4BusinessName.text = businessName

        val cleanRuc = cfg.ruc.trim()
        if (cleanRuc.isNotBlank()) {
            binding.tvA4BusinessRuc.visibility = View.VISIBLE
            binding.tvA4BusinessRuc.text = tr(R.string.c_ruc, cleanRuc)
            binding.tvA4DocRucHeader.visibility = View.VISIBLE
            binding.tvA4DocRucHeader.text = tr(R.string.c_ruc_2, cleanRuc)
        } else {
            binding.tvA4BusinessRuc.visibility = View.GONE
            binding.tvA4DocRucHeader.visibility = View.GONE
        }

        val cleanAddress = cfg.address.trim()
        if (cleanAddress.isNotBlank()) {
            binding.tvA4BusinessAddress.visibility = View.VISIBLE
            binding.tvA4BusinessAddress.text = cleanAddress
        } else {
            binding.tvA4BusinessAddress.visibility = View.GONE
        }

        val cleanPhone = cfg.phone.trim()
        if (cleanPhone.isNotBlank()) {
            binding.tvA4BusinessPhone.visibility = View.VISIBLE
            binding.tvA4BusinessPhone.text = tr(R.string.c_tel, cleanPhone)
        } else {
            binding.tvA4BusinessPhone.visibility = View.GONE
        }

        binding.tvA4DocTypeTitle.text = when (docTypeUpper) {
            DOC_BOLETA -> "BOLETA DE VENTA\nELECTRÓNICA"
            DOC_FACTURA -> "FACTURA\nELECTRÓNICA"
            else -> "NOTA DE VENTA"
        }
        binding.tvA4SeriesNumber.text = payload.seriesNumber.trim()
        binding.cardA4SimBanner.visibility = if (payload.isSimulation) View.VISIBLE else View.GONE

        val dateStr = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault()).format(Date())
        binding.tvA4DateTime.text = dateStr
        binding.tvA4CustomerName.text = tr(R.string.c_cliente, payload.customerName.trim().ifBlank { "CLIENTE VARIOS" })
        val customerDoc = payload.customerDoc.trim()
        if (customerDoc.isNotBlank() && customerDoc != "---") {
            binding.tvA4CustomerDoc.visibility = View.VISIBLE
            binding.tvA4CustomerDoc.text = tr(R.string.c_documento, customerDoc)
        } else {
            binding.tvA4CustomerDoc.visibility = View.GONE
        }

        // Poblar tabla estructurada dinámicamente con los ítems del simulador
        val itemsContainer = binding.layoutA4ItemsContainer
        itemsContainer.removeAllViews()
        var grandTotal = 0.0

        if (payload.items.isEmpty()) {
            val emptyRow = TextView(this).apply {
                text = tr(R.string.c_sin_productos_en_la_simulacion)
                setTextColor(Color.parseColor("#64748B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                gravity = Gravity.CENTER
                setPadding(dpToPx(6), dpToPx(8), dpToPx(6), dpToPx(8))
            }
            itemsContainer.addView(emptyRow)
        } else {
            payload.items.forEachIndexed { idx, item ->
                val qty = max(0, item.quantity)
                val lineTotal = qty * item.unitPrice
                grandTotal += lineTotal

                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dpToPx(6), dpToPx(5), dpToPx(6), dpToPx(5))
                    if (idx % 2 == 1) {
                        setBackgroundColor(Color.parseColor("#F8FAFC"))
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                val tvQty = TextView(this).apply {
                    text = qty.toString()
                    setTextColor(Color.parseColor("#0F172A"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams(dpToPx(34), ViewGroup.LayoutParams.WRAP_CONTENT)
                }

                val tvDesc = TextView(this).apply {
                    text = item.name.trim().ifBlank { "Producto" }
                    setTextColor(Color.parseColor("#0F172A"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                    setPadding(dpToPx(4), 0, dpToPx(4), 0)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }

                val tvUnit = TextView(this).apply {
                    text = "$currency ${CurrencyManager.formatNumberGrouped(item.unitPrice)}"
                    setTextColor(Color.parseColor("#334155"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(dpToPx(54), ViewGroup.LayoutParams.WRAP_CONTENT)
                }

                val tvImporte = TextView(this).apply {
                    text = "$currency ${CurrencyManager.formatNumberGrouped(lineTotal)}"
                    setTextColor(Color.parseColor("#0F172A"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
                    setTypeface(typeface, Typeface.BOLD)
                    gravity = Gravity.END
                    layoutParams = LinearLayout.LayoutParams(dpToPx(58), ViewGroup.LayoutParams.WRAP_CONTENT)
                }

                row.addView(tvQty)
                row.addView(tvDesc)
                row.addView(tvUnit)
                row.addView(tvImporte)
                itemsContainer.addView(row)

                val divider = View(this).apply {
                    setBackgroundColor(Color.parseColor("#E2E8F0"))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1)
                }
                itemsContainer.addView(divider)
            }
        }

        // Totales
        val showTaxBreakdown = docTypeUpper == DOC_BOLETA || docTypeUpper == DOC_FACTURA
        if (showTaxBreakdown) {
            val subtotal = grandTotal / 1.18
            val igv = grandTotal - subtotal
            binding.layoutA4SubtotalRow.visibility = View.VISIBLE
            binding.layoutA4IgvRow.visibility = View.VISIBLE
            binding.tvA4Subtotal.text = "$currency ${CurrencyManager.formatNumberGrouped(subtotal)}"
            binding.tvA4Igv.text = "$currency ${CurrencyManager.formatNumberGrouped(igv)}"
        } else {
            binding.layoutA4SubtotalRow.visibility = View.GONE
            binding.layoutA4IgvRow.visibility = View.GONE
        }
        binding.tvA4Total.text = "$currency ${CurrencyManager.formatNumberGrouped(grandTotal)}"

        // Pie de página
        val footer = cfg.footerMessage.trim()
        if (footer.isNotBlank()) {
            binding.tvA4FooterMessage.visibility = View.VISIBLE
            binding.tvA4FooterMessage.text = footer
        } else {
            binding.tvA4FooterMessage.visibility = View.GONE
        }

        binding.tvA4LegalNotice.text = when {
            docTypeUpper == DOC_NOTA_VENTA || docTypeUpper.isBlank() ->
                "Documento interno de control. No válido como comprobante SUNAT."
            payload.isSimulation ->
                "Vista previa en modo simulación. Emisión oficial requiere activar Facturación SUNAT."
            else ->
                "Representación impresa de la $docTypeUpper ELECTRÓNICA."
        }
        binding.tvA4GoMezMartBrand.visibility = if (payload.showGoMezMartFooter) View.VISIBLE else View.GONE
    }

    private fun refreshPreviewLogo() {
        val useOwnLogo = canUseCustomLogo && binding.switchUseBusinessLogo.isChecked
        val isA4 = selectedPaperFormat == ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_A4
        val maxLogoWidth = when (selectedPaperFormat) {
            ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_58MM -> 220
            else -> 280
        }
        val modeLabel = if (isA4) "Logo en documento A4" else "Logo térmico B/N"
        val planDisplayName = BillingManager.getDisplayName(activeDetailedTier)

        logoLoadJob?.cancel()
        logoLoadJob = lifecycleScope.launch(Dispatchers.IO) {
            var resolvedMono: Bitmap? = null
            var resolvedA4: Bitmap? = null
            var caption: String

            if (useOwnLogo) {
                val logoUrl = resolveActiveBusinessLogoUrl()
                if (!logoUrl.isNullOrBlank()) {
                    val fetched = runCatching {
                        Glide.with(applicationContext)
                            .asBitmap()
                            .load(logoUrl)
                            .submit(320, 320)
                            .get()
                    }.getOrNull()
                    if (fetched != null) {
                        resolvedMono = ThermalPrinterManager.toThermalMonochromePreview(
                            source = fetched,
                            maxWidthPx = maxLogoWidth
                        )
                        resolvedA4 = ThermalPrinterManager.trimLogoWhitespace(fetched)
                        caption = "$modeLabel: Tu empresa (Plan $planDisplayName)"
                    } else {
                        resolvedMono = loadGoMezMartMonoLogo(maxLogoWidth)
                        resolvedA4 = loadGoMezMartColorLogo()
                        caption = "$modeLabel: GoMezMart (no se pudo cargar tu logo · Plan $planDisplayName)"
                    }
                } else {
                    resolvedMono = loadGoMezMartMonoLogo(maxLogoWidth)
                    resolvedA4 = loadGoMezMartColorLogo()
                    caption = "$modeLabel: GoMezMart (sube un logo en tu perfil · Plan $planDisplayName)"
                }
            } else {
                resolvedMono = loadGoMezMartMonoLogo(maxLogoWidth)
                resolvedA4 = loadGoMezMartColorLogo()
                caption = "$modeLabel: GoMezMart (Plan $planDisplayName)"
            }

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                currentThermalLogoBitmap = resolvedMono
                currentA4LogoBitmap = resolvedA4 ?: resolvedMono

                if (resolvedMono != null) {
                    binding.ivTicketPreviewLogo.visibility = View.VISIBLE
                    binding.ivTicketPreviewLogo.setImageBitmap(resolvedMono)
                } else {
                    binding.ivTicketPreviewLogo.visibility = View.GONE
                }

                val a4Logo = currentA4LogoBitmap
                if (a4Logo != null) {
                    binding.ivA4PreviewLogo.visibility = View.VISIBLE
                    binding.ivA4PreviewLogo.setImageBitmap(a4Logo)
                } else {
                    binding.ivA4PreviewLogo.visibility = View.GONE
                }

                binding.tvTicketLogoCaption.text = caption
            }
        }
    }

    private fun loadGoMezMartColorLogo(): Bitmap? {
        val cached = gomezmartColorLogo
        if (cached != null && !cached.isRecycled) {
            return cached
        }
        val raw = runCatching {
            BitmapFactory.decodeResource(resources, R.drawable.logotipo_de_gomezmart)
        }.getOrNull() ?: return null
        val trimmed = ThermalPrinterManager.trimLogoWhitespace(raw)
        gomezmartColorLogo = trimmed
        return trimmed
    }

    private fun loadGoMezMartMonoLogo(maxWidthPx: Int): Bitmap? {
        val cached = gomezmartMonoLogo
        if (cached != null && !cached.isRecycled && cached.width <= maxWidthPx) {
            return cached
        }
        val raw = runCatching {
            BitmapFactory.decodeResource(resources, R.drawable.logotipo_de_gomezmart)
        }.getOrNull() ?: return null
        val mono = ThermalPrinterManager.toThermalMonochromePreview(raw, maxWidthPx = maxWidthPx)
        gomezmartMonoLogo = mono
        return mono
    }

    private fun resolveActiveBusinessLogoUrl(): String? {
        val prefs = getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val bType = prefs.getString("business_type", "PRODUCTS") ?: "PRODUCTS"
        return prefs.getString("${bType}_logo_url", null)?.trim()?.takeIf { it.isNotBlank() }
            ?: prefs.getString("business_logo_url", null)?.trim()?.takeIf { it.isNotBlank() }
            ?: cloudLogoUrl?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun showProLogoRequiredDialog() {
        val basicPrice = BillingManager.PLAN_FALLBACK_PRICES[BillingManager.TIER_BASIC] ?: "S/ 19.90"
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_logo_propio_en_tickets))
            .setMessage(
                tr(R.string.c_personalizar_tus_tickets_con_el_logo) +
                    "Plan Básico ($basicPrice/mes) en adelante (Básico, Profesional, Empresarial y VIP).\n\n" +
                    "En el plan Gratuito tus comprobantes se imprimen con el logo oficial de GoMezMart."
            )
            .setPositiveButton(tr(R.string.c_ver_planes_2)) { _, _ ->
                BillingManager.showSubscriptionBottomSheet(this, BillingManager(this), BillingManager.TIER_BASIC)
            }
            .setNegativeButton(tr(R.string.c_ahora_no), null)
            .show()
    }

    private fun renderSimulatedItems() {
        val container = binding.layoutSimulatedItems
        container.removeAllViews()

        if (simulatedItems.isEmpty()) {
            val emptyTv = TextView(this).apply {
                text = tr(R.string.c_sin_productos_en_la_simulacion_elige)
                setTextColor(Color.parseColor("#64748B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dpToPx(6), 0, dpToPx(6))
            }
            container.addView(emptyTv)
            binding.tvSimulationTotal.text = "$currencySymbol 0.00"
            return
        }

        simulatedItems.forEachIndexed { index, item ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dpToPx(10), dpToPx(8), dpToPx(10), dpToPx(8))
                setBackgroundColor(Color.parseColor("#F8FAFC"))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    if (index > 0) topMargin = dpToPx(6)
                }
            }

            val infoCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dpToPx(8)
                }
            }

            val tvName = TextView(this).apply {
                text = item.name
                setTextColor(Color.parseColor("#0F172A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
            }

            val subtotal = item.unitPrice * item.quantity
            val tvPrice = TextView(this).apply {
                text = tr(R.string.c_c_u_subtotal, currencySymbol, CurrencyManager.formatNumberGrouped(item.unitPrice), currencySymbol, CurrencyManager.formatNumberGrouped(subtotal))
                setTextColor(Color.parseColor("#64748B"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            }

            infoCol.addView(tvName)
            infoCol.addView(tvPrice)
            row.addView(infoCol)

            val btnMinus = createStepperButton("−") {
                if (item.quantity > 1) {
                    item.quantity -= 1
                    renderSimulatedItems()
                    refreshTicketPreview()
                }
            }
            val tvQty = TextView(this).apply {
                text = item.quantity.toString()
                setTextColor(Color.parseColor("#0F172A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                minWidth = dpToPx(28)
            }
            val btnPlus = createStepperButton("+") {
                item.quantity += 1
                renderSimulatedItems()
                refreshTicketPreview()
            }
            val btnRemove = createStepperButton("✕", textColor = Color.parseColor("#DC2626")) {
                simulatedItems.removeAt(index)
                renderSimulatedItems()
                refreshTicketPreview()
            }

            row.addView(btnMinus)
            row.addView(tvQty)
            row.addView(btnPlus)
            row.addView(btnRemove)
            container.addView(row)
        }

        val total = simulatedItems.sumOf { it.unitPrice * it.quantity }
        binding.tvSimulationTotal.text = "$currencySymbol ${CurrencyManager.formatNumberGrouped(total)}"
    }

    private fun createStepperButton(
        label: String,
        textColor: Int = Color.parseColor("#334155"),
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(dpToPx(32), dpToPx(32)).apply {
                marginStart = dpToPx(2)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun openInventoryProductPicker() {
        // Lectura 100% solo-consulta desde Room: JAMÁS modifica stock, ventas ni caja.
        lifecycleScope.launch(Dispatchers.IO) {
            val products = runCatching { database.productDao().allProducts }.getOrDefault(emptyList())
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                if (products.isEmpty()) {
                    Toast.makeText(
                        this@EmitirComprobanteActivity,
                        tr(R.string.c_aun_no_tienes_productos_en_tu),
                        Toast.LENGTH_LONG
                    ).show()
                    return@withContext
                }
                showInventoryPickerDialog(products)
            }
        }
    }

    private fun showInventoryPickerDialog(allProducts: List<ProductEntity>) {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dpToPx(16), dpToPx(12), dpToPx(16), dpToPx(8))
        }

        val etSearch = EditText(this).apply {
            hint = tr(R.string.c_buscar_producto_por_nombre_o_codigo)
            setSingleLine(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        }
        root.addView(etSearch)

        val filtered = allProducts.toMutableList()
        val displayLabels = filtered.map { formatProductPickerRow(it) }.toMutableList()
        val listAdapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, displayLabels)

        val listView = ListView(this).apply {
            adapter = listAdapter
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dpToPx(320)
            ).apply {
                topMargin = dpToPx(8)
            }
        }
        root.addView(listView)

        val dialog = AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_elegir_producto_solo_simulacion))
            .setView(root)
            .setNegativeButton(tr(R.string.c_cerrar), null)
            .create()

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val query = s?.toString()?.trim().orEmpty().lowercase(Locale.getDefault())
                filtered.clear()
                if (query.isEmpty()) {
                    filtered.addAll(allProducts)
                } else {
                    filtered.addAll(
                        allProducts.filter {
                            it.nombre.lowercase(Locale.getDefault()).contains(query) ||
                                it.codigo.lowercase(Locale.getDefault()).contains(query) ||
                                it.categoria.lowercase(Locale.getDefault()).contains(query)
                        }
                    )
                }
                displayLabels.clear()
                displayLabels.addAll(filtered.map { formatProductPickerRow(it) })
                listAdapter.notifyDataSetChanged()
            }
        })

        listView.setOnItemClickListener { _, _, position, _ ->
            val picked = filtered.getOrNull(position) ?: return@setOnItemClickListener
            addProductToSimulation(picked)
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun formatProductPickerRow(product: ProductEntity): String {
        val price = "$currencySymbol ${CurrencyManager.formatNumberGrouped(product.precioVenta)}"
        val codeSuffix = if (product.codigo.isNotBlank()) " · ${product.codigo}" else ""
        return "${product.nombre}\n$price$codeSuffix"
    }

    private fun addProductToSimulation(product: ProductEntity) {
        // Si solo estaba el producto de ejemplo inicial, lo reemplazamos por el producto real elegido.
        if (simulatedItems.size == 1 && simulatedItems[0].id == SIM_DEFAULT_ID) {
            simulatedItems.clear()
        }
        val existing = simulatedItems.firstOrNull { it.id == product.id }
        if (existing != null) {
            existing.quantity += 1
        } else {
            simulatedItems.add(
                SimulatedItem(
                    id = product.id,
                    name = product.nombre.ifBlank { "Producto" },
                    unitPrice = product.precioVenta.coerceAtLeast(0.0),
                    quantity = 1
                )
            )
        }
        renderSimulatedItems()
        refreshTicketPreview()
    }

    private fun handlePrintTestClick() {
        if (simulatedItems.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_agrega_al_menos_un_producto_para), Toast.LENGTH_SHORT).show()
            return
        }

        val config = buildCurrentConfig()
        if (config.paperFormat == ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_A4) {
            printSimulatedPdfA4(config, openViewerInsteadOfPrintManager = false)
            return
        }

        if (config.printerAddress.isNotBlank()) {
            ensureBluetoothPermissionThen {
                printSimulatedThermalBluetooth(config)
            }
        } else {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_sin_ticketera_bluetooth_vinculada_2))
                .setMessage(
                    "Vincula una ticketera térmica Bluetooth para imprimir en ${
                        if (config.paperFormat == ComprobantePdfGenerator.ComprobanteConfig.PAPER_FORMAT_80MM) "80 mm" else "58 mm"
                    }, o abre una vista previa PDF simulada."
                )
                .setPositiveButton(tr(R.string.c_conectar_ticketera)) { _, _ ->
                    ensureBluetoothPermissionThen { showPairedPrintersDialog() }
                }
                .setNeutralButton(tr(R.string.c_abrir_pdf_simulado)) { _, _ ->
                    printSimulatedPdfA4(config, openViewerInsteadOfPrintManager = true)
                }
                .setNegativeButton(tr(R.string.c_cancelar), null)
                .show()
        }
    }

    private fun printSimulatedThermalBluetooth(config: ComprobantePdfGenerator.ComprobanteConfig) {
        val payload = buildCurrentTicketPayload(config)
        binding.btnPrintTest.isEnabled = false
        binding.btnPrintTest.text = tr(R.string.c_imprimiendo)

        lifecycleScope.launch {
            val result = ThermalPrinterManager.printEscPosBluetooth(
                context = this@EmitirComprobanteActivity,
                macAddress = config.printerAddress,
                payload = payload
            )
            if (isFinishing || isDestroyed) return@launch
            binding.btnPrintTest.isEnabled = true
            binding.btnPrintTest.text = tr(R.string.c_imprimir_prueba)

            result.onSuccess {
                Toast.makeText(
                    this@EmitirComprobanteActivity,
                    tr(R.string.c_ticket_de_prueba_enviado_a, config.printerName.ifBlank { "tu ticketera" }),
                    Toast.LENGTH_SHORT
                ).show()
            }.onFailure { err ->
                Toast.makeText(
                    this@EmitirComprobanteActivity,
                    err.message ?: "No se pudo conectar con la ticketera Bluetooth",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun printSimulatedPdfA4(
        config: ComprobantePdfGenerator.ComprobanteConfig,
        openViewerInsteadOfPrintManager: Boolean
    ) {
        val simSales = buildSimulationSaleEntities(config)
        binding.btnPrintTest.isEnabled = false
        binding.btnPrintTest.text = tr(R.string.c_generando)

        lifecycleScope.launch(Dispatchers.IO) {
            val pdfFile = ComprobantePdfGenerator(this@EmitirComprobanteActivity)
                .generateComprobantePdf(
                    transactions = simSales,
                    isSimulation = true,
                    configOverride = config
                )
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                binding.btnPrintTest.isEnabled = true
                binding.btnPrintTest.text = tr(R.string.c_imprimir_prueba)

                if (pdfFile != null && pdfFile.exists()) {
                    if (openViewerInsteadOfPrintManager) {
                        val intent = Intent(this@EmitirComprobanteActivity, PdfViewerActivity::class.java).apply {
                            putExtra("PDF_PATH", pdfFile.absolutePath)
                            putExtra("PDF_TITLE", "Vista previa (Simulación)")
                            putExtra("GUEST_NAME", simSales.firstOrNull()?.customerName ?: "Cliente de prueba")
                        }
                        startActivity(intent)
                    } else {
                        ThermalPrinterManager.printPdfWithAndroidPrintManager(
                            activity = this@EmitirComprobanteActivity,
                            pdfFile = pdfFile,
                            jobName = "GoMezMart_Prueba_${selectedDocType}"
                        )
                    }
                } else {
                    Toast.makeText(
                        this@EmitirComprobanteActivity,
                        tr(R.string.c_no_se_pudo_generar_el_pdf),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun buildSimulationSaleEntities(
        config: ComprobantePdfGenerator.ComprobanteConfig
    ): List<SaleEntity> {
        val now = System.currentTimeMillis()
        val series = config.resolveSeries(selectedDocType)
        val customerName = if (selectedDocType == DOC_FACTURA) {
            "Cliente de prueba S.A.C."
        } else {
            "Cliente de prueba"
        }
        val customerDoc = when (selectedDocType) {
            DOC_FACTURA -> "20123456789"
            DOC_BOLETA -> "12345678"
            else -> "---"
        }
        val customerAddress = if (selectedDocType == DOC_NOTA_VENTA) "---" else "Av. Principal 123, Ciudad"

        return simulatedItems.map { item ->
            SaleEntity(
                transactionId = "PREVIEW_SIM",
                productId = item.id,
                nombreProducto = item.name,
                categoria = "Simulación",
                cantidad = item.quantity,
                precioVenta = item.unitPrice,
                costoUnitario = 0.0,
                total = item.unitPrice * item.quantity,
                paymentMethod = "EFECTIVO",
                timestamp = now,
                documentType = selectedDocType,
                series = series,
                correlative = 1,
                customerDoc = customerDoc,
                customerName = customerName,
                customerAddress = customerAddress
            )
        }
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }

    companion object {
        private const val DOC_NOTA_VENTA = "NOTA_VENTA"
        private const val DOC_BOLETA = "BOLETA"
        private const val DOC_FACTURA = "FACTURA"
        private const val SIM_DEFAULT_ID = "SIM_DEFAULT"
    }
}
