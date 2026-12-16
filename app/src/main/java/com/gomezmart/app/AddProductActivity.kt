package com.gomezmart.app

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.MovementLogEntity
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.databinding.ActivityAddProductBinding
import com.gomezmart.app.dialog.ProductAiPhotoStudioSheet
import com.gomezmart.app.dialog.StoreFullScreenGalleryDialog
import com.gomezmart.app.util.AppRemoteConfigGuard
import com.gomezmart.app.util.AppSounds
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.GeminiHelper
import com.gomezmart.app.util.NexiQuotaManager
import com.gomezmart.app.util.ProductCardVisualHelper
import com.gomezmart.app.util.ProductMarketplacePolicy
import com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat
import com.gomezmart.app.util.ProductMarketplacePolicy.PhotoSlot
import com.gomezmart.app.util.VoiceRecognitionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

/**
 * Ficha de producto con 2 modos:
 * - ⚡ Rápido (solo inventario): nombre, precio, stock y categoría; `publishToMarketplace=false`, sin foto.
 * - 🌐 Para Mercado: gestor de 1 a 3 fotos recortadas (1:1 o 16:9), barra de requisitos en vivo.
 *   Si se guarda sin cumplirlos, queda como "📦 Solo interno" y se le indica qué le falta.
 *
 * Barra fija: "+ Guardar y otro" (alta en serie) y "Guardar producto".
 */
class AddProductActivity : BaseActivity() {

    companion object {
        const val EXTRA_PRODUCT_ID = "PRODUCT_ID"
        /** Opcional: "MARKET" o "QUICK" para forzar el modo inicial de un producto nuevo. */
        const val EXTRA_START_MODE = "START_MODE"
        const val EXTRA_PREFILL_NAME = "PREFILL_NAME"
        const val EXTRA_PREFILL_PRICE = "PREFILL_PRICE"
        const val EXTRA_PREFILL_PHOTO_PATH = "PREFILL_PHOTO_PATH"
        private const val PREFS = "AddProductPrefs"
        private const val PREF_LAST_MODE_MARKET = "last_mode_market"
        private const val PREF_LAST_FORMAT = "last_card_format"
    }

    /** Datos del formulario capturados en el hilo principal antes de guardar. */
    private data class FormSnapshot(
        val name: String,
        val category: String,
        val stock: Int,
        val sale: Double,
        val cost: Double,
        val location: String,
        val description: String,
        val codes: String,
        val expiration: Long,
        val market: Boolean,
        val format: CardFormat,
        val slots: List<PhotoSlot>,
        val aiEnhanced: Boolean,
        val notifyFollowers: Boolean,
        val productType: String = "",
        val productAttributes: String = ""
    )

    private lateinit var binding: ActivityAddProductBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private val voiceHelper by lazy { VoiceRecognitionHelper(this) }
    private var billingManager: BillingManager? = null

    private var currentProduct: ProductEntity? = null
    private val addedCodes = mutableListOf<String>()

    private val photoSlots = mutableListOf<PhotoSlot>()
    private var cardFormat: CardFormat = CardFormat.SQUARE_1_1
    private var isMarketMode = false
    private var aiEnhanced = false
    private var savedInSessionCount = 0
    private var isSaving = false
    private lateinit var productTypeForm: com.gomezmart.app.view.ProductTypeFormController

    private enum class CropSource { NONE, GALLERY, CAMERA, RECROP }

    private var pendingCameraFile: File? = null
    private var pendingCameraUri: Uri? = null
    private var cropTargetIndex: Int = -1
    private val pendingCropQueue = ArrayDeque<Uri>()
    private var cropBatchTotal = 0
    private var cropBatchCurrent = 0
    private var galleryPickMaxAllowed = 1
    private var currentCropSource: CropSource = CropSource.NONE
    private var pendingAiStudioMode: ProductAiPhotoStudioSheet.StudioMode =
        ProductAiPhotoStudioSheet.StudioMode.STUDY_AND_CREATE_IMAGE

    // ---------------------------------------------------------------------
    // LAUNCHERS
    // ---------------------------------------------------------------------

    private val requestCameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchCamera()
            else Toast.makeText(this, tr(R.string.c_permiso_de_camara_necesario_para_tomar), Toast.LENGTH_SHORT).show()
        }

    private val takePhotoLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = pendingCameraUri
        if (success && uri != null && pendingCameraFile?.exists() == true) {
            pendingCropQueue.clear()
            cropBatchTotal = 1
            cropBatchCurrent = 1
            currentCropSource = CropSource.CAMERA
            startCrop(uri, cropTargetIndex)
        } else {
            pendingCameraFile?.delete()
        }
    }

    private val pickSingleImageLauncher =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri != null) handleGallerySelection(listOf(uri))
        }

    /**
     * Extiende PickMultipleVisualMedia para activar selección ordenada (`EXTRA_PICK_IMAGES_IN_ORDER`),
     * mostrando los números de orden (1, 2, 3) en el selector del sistema y respetando ese orden al
     * llenar los espacios del panel (1 = Portada, 2, 3).
     */
    private class OrderedPickMultipleVisualMedia(
        maxItems: Int
    ) : ActivityResultContracts.PickMultipleVisualMedia(maxItems) {
        override fun createIntent(context: Context, input: PickVisualMediaRequest): Intent {
            return super.createIntent(context, input).apply {
                when (action) {
                    MediaStore.ACTION_PICK_IMAGES -> putExtra(EXTRA_PICK_IMAGES_IN_ORDER, true)
                    ActivityResultContracts.PickVisualMedia.ACTION_SYSTEM_FALLBACK_PICK_IMAGES ->
                        putExtra(EXTRA_SYSTEM_FALLBACK_PICK_IMAGES_IN_ORDER, true)
                }
            }
        }

        private companion object {
            const val EXTRA_PICK_IMAGES_IN_ORDER = "android.provider.extra.PICK_IMAGES_IN_ORDER"
            const val EXTRA_SYSTEM_FALLBACK_PICK_IMAGES_IN_ORDER =
                "androidx.activity.result.contract.extra.PICK_IMAGES_IN_ORDER"
        }
    }

    private val pickUpToTwoImagesLauncher =
        registerForActivityResult(OrderedPickMultipleVisualMedia(2)) { uris ->
            handleGallerySelection(uris)
        }

    private val pickUpToThreeImagesLauncher =
        registerForActivityResult(
            OrderedPickMultipleVisualMedia(ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
        ) { uris ->
            handleGallerySelection(uris)
        }

    private val pickAiReferenceImagesLauncher =
        registerForActivityResult(
            OrderedPickMultipleVisualMedia(ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
        ) { uris ->
            handleAiReferenceSelection(uris)
        }

    private val cropImageLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { activityResult ->
        if (activityResult.resultCode != RESULT_OK) {
            val userWentBack = activityResult.data?.getBooleanExtra(ProductPhotoCropActivity.EXTRA_USER_BACK, false) == true
            val previousSource = currentCropSource
            pendingCropQueue.clear()
            cropBatchTotal = 0
            cropBatchCurrent = 0
            currentCropSource = CropSource.NONE
            if (previousSource == CropSource.CAMERA) {
                pendingCameraFile?.delete()
                pendingCameraFile = null
            }
            if (userWentBack && previousSource == CropSource.GALLERY) {
                val remaining = if (cropTargetIndex in photoSlots.indices) {
                    1
                } else {
                    (ProductMarketplacePolicy.MAX_PRODUCT_IMAGES - photoSlots.size)
                        .coerceIn(0, galleryPickMaxAllowed)
                }
                if (remaining > 0) {
                    launchGalleryPicker(remaining)
                }
            }
            return@registerForActivityResult
        }
        val data = activityResult.data
        val output = data?.let {
            IntentCompat.getParcelableExtra(it, ProductPhotoCropActivity.EXTRA_RESULT_URI, Uri::class.java)
        } ?: run {
            pendingCropQueue.clear()
            cropBatchTotal = 0
            cropBatchCurrent = 0
            currentCropSource = CropSource.NONE
            return@registerForActivityResult
        }
        val chosenFormat = CardFormat.fromCode(
            data.getStringExtra(ProductPhotoCropActivity.EXTRA_RESULT_FORMAT_CODE) ?: cardFormat.code
        )
        if (chosenFormat != cardFormat) {
            cardFormat = chosenFormat
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putString(PREF_LAST_FORMAT, chosenFormat.code).apply()
            applyFormatToggle()
        }
        val target = cropTargetIndex
        lifecycleScope.launch {
            val path = withContext(Dispatchers.IO) { copyUriToProductFile(output, target) }
            if (path == null) {
                pendingCropQueue.clear()
                cropBatchTotal = 0
                cropBatchCurrent = 0
                Toast.makeText(this@AddProductActivity, tr(R.string.c_no_se_pudo_guardar_la_foto), Toast.LENGTH_SHORT).show()
                return@launch
            }
            // URL vacía = pendiente de subir (la URL anterior del slot se limpia en Supabase al sincronizar).
            val newSlot = PhotoSlot(path = path, url = "")
            if (target in photoSlots.indices) {
                photoSlots[target] = newSlot
            } else if (photoSlots.size < ProductMarketplacePolicy.MAX_PRODUCT_IMAGES) {
                photoSlots.add(newSlot)
            }
            pendingCameraFile?.takeIf { it.absolutePath != path }?.delete()
            pendingCameraFile = null
            renderPhotoSlots()
            updateRequirements()
            processNextPendingCrop()
        }
    }

    // ---------------------------------------------------------------------
    // CICLO DE VIDA
    // ---------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityAddProductBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, 0)
            binding.layoutBottomActions.setPadding(
                binding.layoutBottomActions.paddingLeft,
                binding.layoutBottomActions.paddingTop,
                binding.layoutBottomActions.paddingRight,
                bars.bottom + (12 * resources.displayMetrics.density).toInt()
            )
            insets
        }

        val prefix = CurrencyManager.getPrefix(this)
        binding.layoutProdVenta.prefixText = prefix
        binding.layoutProdCosto.prefixText = prefix

        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        cardFormat = CardFormat.fromCode(prefs.getString(PREF_LAST_FORMAT, CardFormat.SQUARE_1_1.code))
        isMarketMode = when (intent.getStringExtra(EXTRA_START_MODE)) {
            "MARKET" -> true
            "QUICK" -> false
            else -> prefs.getBoolean(PREF_LAST_MODE_MARKET, false)
        }

        productTypeForm = com.gomezmart.app.view.ProductTypeFormController(binding.containerProductType)
        setupListeners()
        setupCategories()
        applyFormatToggle()
        applyMode(isMarketMode, fromUser = false)
        renderPhotoSlots()
        refreshCodesUI()

        val productId = intent.getStringExtra(EXTRA_PRODUCT_ID)
        if (productId != null) {
            binding.tvAddProductTitle.text = tr(R.string.c_editar_producto)
            binding.btnSaveAndNext.visibility = View.GONE
            loadProduct(productId)
        } else {
            val prefillName = intent.getStringExtra(EXTRA_PREFILL_NAME)?.trim().orEmpty()
            val prefillPrice = intent.getDoubleExtra(EXTRA_PREFILL_PRICE, 0.0)
            val prefillPhoto = intent.getStringExtra(EXTRA_PREFILL_PHOTO_PATH)?.trim().orEmpty()
            if (prefillName.isNotEmpty()) {
                binding.etProdNombre.setText(prefillName)
            }
            if (prefillPrice > 0.0) {
                binding.etProdVenta.setText(formatNumber(prefillPrice))
            }
            if (prefillPhoto.isNotEmpty() && java.io.File(prefillPhoto).exists()) {
                photoSlots.clear()
                photoSlots.add(PhotoSlot(path = prefillPhoto, url = ""))
                renderPhotoSlots()
                updateRequirements()
            }
            if (prefillName.isEmpty()) {
                binding.etProdNombre.requestFocus()
            } else {
                binding.etProdStock.requestFocus()
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { voiceHelper.destroy() }
        billingManager?.destroy()
        billingManager = null
    }

    // ---------------------------------------------------------------------
    // CARGA DE PRODUCTO EXISTENTE
    // ---------------------------------------------------------------------

    private fun loadProduct(id: String) {
        lifecycleScope.launch {
            val p = withContext(Dispatchers.IO) { runCatching { database.productDao().getProductById(id) }.getOrNull() }
            if (p == null) {
                Toast.makeText(this@AddProductActivity, tr(R.string.c_no_se_encontro_el_producto), Toast.LENGTH_SHORT).show()
                return@launch
            }
            currentProduct = p
            binding.etProdNombre.setText(p.nombre)
            binding.etProdDescripcion.setText(p.descripcion)
            productTypeForm.setValues(p.productType, com.gomezmart.app.util.ProductTypeCatalog.decode(p.productAttributes))
            binding.autoProdCategoria.setText(p.categoria, false)
            binding.etProdStock.setText(p.stock.toString())
            binding.etProdVenta.setText(if (p.precioVenta > 0) formatNumber(p.precioVenta) else "")
            addedCodes.clear()
            p.codigo.split(",").map { it.trim() }.filter { it.isNotBlank() }.let { addedCodes.addAll(it) }
            refreshCodesUI()

            var hasDetails = false
            if (p.location.isNotEmpty()) {
                binding.cbShowLocation.isChecked = true
                binding.etProdLocation.setText(p.location)
                hasDetails = true
            }
            if (p.precioCosto > 0) {
                binding.etProdCosto.setText(formatNumber(p.precioCosto))
            }
            if (p.expirationDate > 0) {
                binding.cbShowExpiration.isChecked = true
                binding.etProdExpiration.setText(SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(p.expirationDate)))
                hasDetails = true
            }
            if (p.descripcion.isNotBlank() || addedCodes.isNotEmpty()) hasDetails = true
            setMoreDetailsExpanded(hasDetails)

            photoSlots.clear()
            photoSlots.addAll(ProductMarketplacePolicy.readSlots(p))
            cardFormat = CardFormat.fromCode(p.cardAspectRatio)
            aiEnhanced = p.aiEnhanced
            applyFormatToggle()
            applyMode(p.publishToMarketplace, fromUser = false)
            renderPhotoSlots()
            updateRequirements()
            binding.btnDeleteProduct.visibility = View.VISIBLE
            binding.cbNotifyFollowers.isChecked = false
        }
    }

    // ---------------------------------------------------------------------
    // LISTENERS
    // ---------------------------------------------------------------------

    private fun setupListeners() {
        binding.btnBackAddProduct.setOnClickListener { finish() }
        binding.btnDeleteProduct.setOnClickListener { currentProduct?.let { showDeleteConfirmation(it) } }

        binding.toggleProductMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                val market = checkedId == R.id.btnModeMarket
                if (market != isMarketMode) applyMode(market, fromUser = true)
            }
        }
        binding.toggleCardFormat.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked) {
                val newFormat = if (checkedId == R.id.btnFormatLandscape) CardFormat.LANDSCAPE_16_9 else CardFormat.SQUARE_1_1
                if (newFormat != cardFormat) onFormatChanged(newFormat)
            }
        }

        binding.tvMoreDetailsToggle.setOnClickListener {
            setMoreDetailsExpanded(binding.layoutMoreDetails.visibility != View.VISIBLE)
        }

        binding.btnInfoCosto.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_que_es_el_costo))
                .setMessage(tr(R.string.c_es_lo_que_tu_pagaste_por))
                .setPositiveButton(tr(R.string.c_entendido), null).show()
        }
        binding.cbShowExpiration.setOnCheckedChangeListener { _, checked ->
            binding.layoutProdExpiration.visibility = if (checked) View.VISIBLE else View.GONE
        }
        binding.cbShowLocation.setOnCheckedChangeListener { _, checked ->
            binding.layoutProdLocation.visibility = if (checked) View.VISIBLE else View.GONE
        }
        binding.etProdExpiration.setOnClickListener { showExpirationDatePicker() }

        binding.btnScanCode.setOnClickListener {
            val options = GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                .enableAutoZoom()
                .build()
            // El ayudante explica el fallo (módulo de Google Play sin descargar, permiso) y lo registra.
            com.gomezmart.app.util.CodeScannerHelper.startScan(this, options)
                .addOnSuccessListener { barcode -> barcode.rawValue?.let { validarYAgregarCodigo(it) } }
        }
        binding.btnGenerateCode.setOnClickListener { generarCodigoAutomatico() }

        binding.layoutProdNombre.setEndIconOnClickListener {
            voiceHelper.startListening { text ->
                if (text.isNotBlank()) {
                    binding.etProdNombre.setText(text.trim().replaceFirstChar { it.uppercase() })
                    binding.etProdNombre.setSelection(binding.etProdNombre.text?.length ?: 0)
                }
            }
        }

        binding.etProdNombre.addTextChangedListener { binding.layoutProdNombre.error = null; updateRequirements() }
        binding.etProdVenta.addTextChangedListener { updateProfitPreview(); updateRequirements() }
        binding.etProdCosto.addTextChangedListener { updateProfitPreview() }
        binding.autoProdCategoria.addTextChangedListener { updateRequirements(); refreshCategoryChipSelection() }
        binding.etProdDescripcion.addTextChangedListener { binding.layoutProdNotas.error = null; updateRequirements() }

        binding.btnAiStudio.setOnClickListener { openAiStudio() }
        binding.btnGenerateDescriptionAi.setOnClickListener { generateDescriptionWithNexi() }

        binding.btnConfirmAdd.setOnClickListener { saveProduct(andNext = false) }
        binding.btnSaveAndNext.setOnClickListener { saveProduct(andNext = true) }
        setupMarketSteps()
    }

    // ---------------------------------------------------------------------
    // PASOS DE "PARA MERCADO" (producto nuevo): 1 Fotos y datos · 2 Detalles del tipo · 3 Envío y Mercado.
    // Modo Rápido y la edición de un producto existente siguen en una sola pantalla.
    // "Guardar" y "+ Guardar y otro" funcionan en cualquier paso, con la misma validación.
    // ---------------------------------------------------------------------

    private var marketStep = 1
    private var shippingLoaded = false
    private var storeConfig: com.gomezmart.app.data.ProductStoreConfig? = null

    private fun isMarketWizard(): Boolean =
        isMarketMode && currentProduct == null && intent.getStringExtra(EXTRA_PRODUCT_ID) == null

    private fun setupMarketSteps() {
        binding.btnStepNext.setOnClickListener {
            val next = when (marketStep) {
                1 -> if (productTypeForm.hasDetailFields()) 2 else 3
                else -> 3
            }
            showMarketStep(next)
        }
        binding.btnStepBack.setOnClickListener {
            val prev = when (marketStep) {
                3 -> if (productTypeForm.hasDetailFields()) 2 else 1
                else -> 1
            }
            showMarketStep(prev)
        }
        binding.tvStep1.setOnClickListener { showMarketStep(1) }
        binding.tvStep2.setOnClickListener { if (productTypeForm.hasDetailFields()) showMarketStep(2) }
        binding.tvStep3.setOnClickListener { showMarketStep(3) }
        binding.btnEditShipping.setOnClickListener { openShippingEditor() }
        productTypeForm.onTypeChanged = { if (isMarketWizard()) renderStepBar() }
        applyMarketSteps()
    }

    private fun showMarketStep(step: Int) {
        marketStep = step.coerceIn(1, 3)
        applyMarketSteps()
        binding.scrollAddProduct.post { binding.scrollAddProduct.smoothScrollTo(0, 0) }
    }

    /** Muestra u oculta las tarjetas según el modo y el paso. */
    private fun applyMarketSteps() {
        if (!::binding.isInitialized || !::productTypeForm.isInitialized) return
        val wizard = isMarketWizard()
        binding.layoutStepBar.visibility = if (wizard) View.VISIBLE else View.GONE
        binding.layoutStepNav.visibility = if (wizard) View.VISIBLE else View.GONE
        if (!wizard) {
            binding.cardMarketplaceSection.visibility = if (isMarketMode) View.VISIBLE else View.GONE
            binding.cardMainData.visibility = View.VISIBLE
            binding.cardProductType.visibility = View.VISIBLE
            productTypeForm.setSections(showPicker = true, showDetails = true)
            binding.cardShippingSummary.visibility = View.GONE
            binding.cardFeatureOnPublish.visibility = View.GONE
            binding.cardMoreDetails.visibility = View.VISIBLE
            return
        }
        if (marketStep == 2 && !productTypeForm.hasDetailFields()) marketStep = 3
        val s1 = marketStep == 1
        val s2 = marketStep == 2
        val s3 = marketStep == 3
        binding.cardMarketplaceSection.visibility = if (s1) View.VISIBLE else View.GONE
        binding.cardMainData.visibility = if (s1) View.VISIBLE else View.GONE
        binding.cardProductType.visibility = if (s1 || s2) View.VISIBLE else View.GONE
        productTypeForm.setSections(showPicker = s1, showDetails = s2)
        binding.cardShippingSummary.visibility = if (s3) View.VISIBLE else View.GONE
        binding.cardFeatureOnPublish.visibility = if (s3) View.VISIBLE else View.GONE
        binding.cardMoreDetails.visibility = if (s3) View.VISIBLE else View.GONE
        binding.btnStepBack.visibility = if (s1) View.INVISIBLE else View.VISIBLE
        binding.btnStepNext.visibility = if (s3) View.INVISIBLE else View.VISIBLE
        if (s3 && !shippingLoaded) loadShippingSummary()
        renderStepBar()
    }

    private fun renderStepBar() {
        val hasDetails = productTypeForm.hasDetailFields()
        val d = resources.displayMetrics.density
        listOf(binding.tvStep1 to 1, binding.tvStep2 to 2, binding.tvStep3 to 3).forEach { (tv, n) ->
            val (bg, fg) = when {
                n == marketStep -> R.color.purple_600 to R.color.white
                n == 2 && !hasDetails -> R.color.slate_100 to R.color.slate_400
                n < marketStep -> R.color.emerald_50 to R.color.emerald_700
                else -> R.color.slate_100 to R.color.slate_600
            }
            tv.background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 12f * d
                setColor(ContextCompat.getColor(this@AddProductActivity, bg))
            }
            tv.setTextColor(ContextCompat.getColor(this@AddProductActivity, fg))
        }
        binding.tvStep2.text = if (hasDetails) "2 · Detalles del tipo" else "2 · Sin detalles"
    }

    /** Resumen de la entrega de la tienda (users/{uid}/settings/PRODUCTS → product_store_config). */
    private fun loadShippingSummary() {
        val uid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid
        if (uid == null) {
            binding.tvShippingSummary.text = tr(R.string.c_inicia_sesion_para_ver_como_entregas)
            return
        }
        shippingLoaded = true
        com.google.firebase.firestore.FirebaseFirestore.getInstance()
            .collection("users").document(uid).collection("settings").document("PRODUCTS")
            .get()
            .addOnSuccessListener { doc ->
                @Suppress("UNCHECKED_CAST")
                val raw = doc.get("product_store_config") as? Map<String, Any>
                storeConfig = com.gomezmart.app.data.ProductStoreConfig.fromFirestoreMap(raw)
                renderShippingSummary()
            }
            .addOnFailureListener {
                shippingLoaded = false
                binding.tvShippingSummary.text = tr(R.string.c_no_se_pudo_cargar_la_entrega)
            }
    }

    private fun renderShippingSummary() {
        val c = storeConfig ?: return
        val lines = mutableListOf<String>()
        if (c.offersStorePickup) lines += "🏪 Retiro en tienda"
        if (c.offersDelivery) {
            val fee = if (c.deliveryFee > 0) CurrencyManager.format(c.deliveryFee, this) else "gratis"
            val zone = c.deliveryZoneLabel.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
            lines += "🛵 Delivery local ($fee)$zone"
        }
        if (c.offersNationalShipping) lines += "📦 Envío nacional"
        if (c.offersGlobalShipping) lines += "🌎 Envío internacional"
        binding.tvShippingSummary.text = if (lines.isEmpty()) {
            "Aún no configuraste cómo entregas. Sin esto, los compradores no sabrán cómo recibir el producto."
        } else lines.joinToString("\n")
    }

    /** Edita la entrega de la tienda con el mismo editor de la página del negocio. */
    private fun openShippingEditor() {
        val uid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: return
        val current = storeConfig ?: com.gomezmart.app.data.ProductStoreConfig()
        com.gomezmart.app.dialog.ProductStoreLogisticsDialog.show(this, current) { updated ->
            storeConfig = updated
            renderShippingSummary()
            val fields = mutableMapOf<String, Any>("product_store_config" to updated.toFirestoreMap())
            if (updated.isOnlineOnly) {
                val zone = updated.deliveryZoneLabel.ifBlank { "Envíos a domicilio" }
                fields["business_address"] = "Tienda online · $zone"
                fields["latitude"] = 0.0
                fields["longitude"] = 0.0
            }
            com.google.firebase.firestore.FirebaseFirestore.getInstance()
                .collection("users").document(uid).collection("settings").document("PRODUCTS")
                .set(fields, com.google.firebase.firestore.SetOptions.merge())
                .addOnFailureListener {
                    Toast.makeText(this, tr(R.string.c_no_se_pudo_guardar_el_envio), Toast.LENGTH_SHORT).show()
                }
        }
    }

    /** Días elegidos en "Destacar al publicar" (0 = no por ahora). */
    private fun featureDaysOnPublish(): Int = when (binding.toggleFeatureOnPublish.checkedButtonId) {
        R.id.btnFeature7 -> 7
        R.id.btnFeature30 -> 30
        else -> 0
    }

    private fun generateDescriptionWithNexi() {
        val name = binding.etProdNombre.text?.toString()?.trim().orEmpty()
        if (name.isEmpty()) {
            binding.layoutProdNombre.error = tr(R.string.c_escribe_el_nombre_del_producto_primero)
            binding.etProdNombre.requestFocus()
            return
        }
        val status = NexiQuotaManager.getQuotaStatus(this)
        if (!status.canMakeQuery) {
            NexiQuotaManager.showUpgradeOrLimitDialog(this)
            return
        }
        val category = binding.autoProdCategoria.text?.toString()?.trim().orEmpty()
        val price = binding.etProdVenta.text?.toString()?.trim().orEmpty()
        val existingNotes = binding.etProdDescripcion.text?.toString()?.trim().orEmpty()

        val btn = binding.btnGenerateDescriptionAi
        btn.isEnabled = false
        btn.text = tr(R.string.c_redactando)

        val prompt = buildString {
            append("Redacta una descripción comercial breve, clara y persuasiva en español para vender este producto en un catálogo de tienda local.\n")
            append("Producto: $name\n")
            if (category.isNotEmpty()) append("Categoría: $category\n")
            if (price.isNotEmpty()) append("Precio referencial: S/ $price\n")
            if (existingNotes.isNotEmpty()) append("Notas del vendedor: $existingNotes\n")
            append("Reglas: máximo 280 caracteres, 1 solo párrafo natural, destaca qué es y su principal beneficio o uso, sin comillas, sin asteriscos, sin hashtags ni emojis excesivos.")
        }

        lifecycleScope.launch {
            val raw = try {
                withContext(Dispatchers.IO) { GeminiHelper.askRaw(this@AddProductActivity, prompt) }
            } catch (_: Exception) {
                null
            }
            if (isFinishing || isDestroyed) return@launch
            btn.isEnabled = true
            btn.text = tr(R.string.c_redactar_con_nexi)

            val cleaned = raw
                ?.replace("**", "")
                ?.replace("*", "")
                ?.trim()
                ?.trim('"', '“', '”')
                ?.take(500)
                .orEmpty()

            if (cleaned.length < 10) {
                Toast.makeText(
                    this@AddProductActivity,
                    tr(R.string.c_no_se_pudo_redactar_ahora_verifica),
                    Toast.LENGTH_SHORT
                ).show()
                return@launch
            }

            NexiQuotaManager.consumeQuery(this@AddProductActivity)
            binding.etProdDescripcion.setText(cleaned)
            binding.etProdDescripcion.setSelection(cleaned.length)
            binding.layoutProdNotas.error = null

            val after = NexiQuotaManager.getQuotaStatus(this@AddProductActivity)
            val toastMsg = if (after.isFreeTrial) {
                if (after.remaining > 0) {
                    "✨ Descripción redactada (${after.remaining} prueba${if (after.remaining == 1) "" else "s"} gratis restante${if (after.remaining == 1) "" else "s"})"
                } else {
                    "✨ Descripción redactada · Usaste tus ${after.limit} pruebas gratis de Nexi"
                }
            } else {
                "✨ Descripción redactada con Nexi"
            }
            Toast.makeText(this@AddProductActivity, toastMsg, Toast.LENGTH_SHORT).show()
        }
    }

    private fun setMoreDetailsExpanded(expanded: Boolean) {
        binding.layoutMoreDetails.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.tvMoreDetailsToggle.text = if (expanded) {
            "▾ Más detalles"
        } else {
            "▸ Más detalles (código, ubicación, vencimiento…)"
        }
    }

    // ---------------------------------------------------------------------
    // MODO Y FORMATO
    // ---------------------------------------------------------------------

    private fun applyMode(market: Boolean, fromUser: Boolean) {
        isMarketMode = market
        val targetId = if (market) R.id.btnModeMarket else R.id.btnModeQuick
        if (binding.toggleProductMode.checkedButtonId != targetId) binding.toggleProductMode.check(targetId)
        binding.cardMarketplaceSection.visibility = if (market) View.VISIBLE else View.GONE
        // La descripción solo se pide cuando se publica en el Mercado.
        binding.layoutDescriptionSection.visibility = if (market) View.VISIBLE else View.GONE
        binding.tvModeHint.text = if (market) {
            "Se publica en el Mercado cuando cumple: foto, nombre, precio y categoría."
        } else {
            "Solo inventario: no se publica en el Mercado y no necesita foto."
        }
        if (fromUser && currentProduct == null) {
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(PREF_LAST_MODE_MARKET, market).apply()
        }
        updateRequirements()
        applyMarketSteps()
    }

    private fun applyFormatToggle() {
        val targetId = if (cardFormat == CardFormat.LANDSCAPE_16_9) R.id.btnFormatLandscape else R.id.btnFormatSquare
        if (binding.toggleCardFormat.checkedButtonId != targetId) binding.toggleCardFormat.check(targetId)
    }

    /**
     * Tamaño elegido en el aviso del Estudio IA: se aplica sin preguntar por recortes, porque las
     * fotos IA ya salen en ese formato.
     */
    /**
     * Datos que Nexi reconoció de la foto: llena solo lo que está vacío (no pisa lo que escribiste).
     * Nombre, categoría, descripción y precio de referencia en soles.
     */
    private fun applyAiProductInfo(info: com.gomezmart.app.util.ProductAiPhotoStudioClient.ProductAnalysis) {
        val filled = mutableListOf<String>()
        if (binding.etProdNombre.text.isNullOrBlank() && info.productName.isNotBlank()) {
            binding.etProdNombre.setText(info.productName)
            filled += "nombre"
        }
        if (binding.autoProdCategoria.text.isNullOrBlank() && info.category.isNotBlank()) {
            binding.autoProdCategoria.setText(info.category, false)
            filled += "categoría"
        }
        val currentDesc = binding.etProdDescripcion.text?.toString().orEmpty()
        if (!ProductMarketplacePolicy.isValidDescription(currentDesc) && info.description.isNotBlank()) {
            binding.etProdDescripcion.setText(info.description)
            filled += "descripción"
        }
        if (parseDecimal(binding.etProdVenta.text?.toString()) <= 0.0 && info.hasPrice) {
            binding.etProdVenta.setText(com.gomezmart.app.util.CurrencyManager.formatNumber(info.priceSuggestedPen))
            filled += "precio de referencia"
        }
        updateRequirements()
        val msg = if (filled.isEmpty()) {
            "Nexi no cambió nada: ya tenías esos datos."
        } else {
            "✨ Nexi completó: ${filled.joinToString(", ")}. Revísalos antes de guardar."
        }
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    private fun applyFormatFromAiStudio(newFormat: CardFormat) {
        if (newFormat == cardFormat) return
        cardFormat = newFormat
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PREF_LAST_FORMAT, newFormat.code).apply()
        applyFormatToggle()
        renderPhotoSlots()
    }

    private fun onFormatChanged(newFormat: CardFormat) {
        cardFormat = newFormat
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PREF_LAST_FORMAT, newFormat.code).apply()
        renderPhotoSlots()
        if (photoSlots.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_formato, newFormat.label))
                .setMessage(tr(R.string.c_tus_fotos_se_recortaron_en_otro, newFormat.code))
                .setPositiveButton(tr(R.string.c_recortar_portada)) { _, _ -> recropSlot(0) }
                .setNegativeButton(tr(R.string.c_despues), null)
                .show()
        }
    }

    // ---------------------------------------------------------------------
    // GESTOR DE 3 SLOTS
    // ---------------------------------------------------------------------

    private fun renderPhotoSlots() {
        val container = binding.containerPhotoSlots
        container.removeAllViews()
        val d = resources.displayMetrics.density
        for (index in 0 until ProductMarketplacePolicy.MAX_PRODUCT_IMAGES) {
            val view = LayoutInflater.from(this).inflate(R.layout.item_product_photo_slot, container, false)
            val card = view as MaterialCardView
            (card.layoutParams as? android.widget.LinearLayout.LayoutParams)?.let { lp ->
                if (index > 0) lp.marginStart = (8 * d).toInt()
                card.layoutParams = lp
            }
            val iv = view.findViewById<ImageView>(R.id.ivSlotPhoto)
            val tvPlaceholder = view.findViewById<TextView>(R.id.tvSlotPlaceholder)
            val tvBadge = view.findViewById<TextView>(R.id.tvSlotBadge)
            val tvPending = view.findViewById<TextView>(R.id.tvSlotPending)
            ProductCardVisualHelper.applyRatio(iv, cardFormat)

            val slot = photoSlots.getOrNull(index)
            if (slot != null) {
                tvPlaceholder.visibility = View.GONE
                tvBadge.visibility = View.VISIBLE
                tvBadge.text = if (index == 0) "★ Portada" else "${index + 1}"
                tvPending.visibility = if (slot.url.isBlank()) View.VISIBLE else View.GONE
                tvPending.text = tr(R.string.c_por_subir)
                ProductCardVisualHelper.loadProductImage(iv, ProductCardVisualHelper.resolveModel(slot.path, slot.url))
                card.strokeColor = ContextCompat.getColor(this, if (index == 0) R.color.purple_600 else R.color.slate_200)
                card.strokeWidth = ((if (index == 0) 2f else 1f) * d).toInt()
                card.setOnClickListener { showSlotOptions(index) }
                // Pulsación larga: ver la foto en grande directamente.
                card.setOnLongClickListener { openSlotPreview(index); true }
            } else {
                Glide.with(this).clear(iv)
                iv.setImageDrawable(null)
                tvBadge.visibility = View.GONE
                tvPending.visibility = View.GONE
                tvPlaceholder.visibility = View.VISIBLE
                val isNextFree = index == photoSlots.size
                tvPlaceholder.text = if (index == 0) "＋\nPortada*" else "＋\nOpcional"
                card.alpha = if (isNextFree) 1f else 0.5f
                card.strokeColor = ContextCompat.getColor(this, R.color.slate_200)
                card.setOnClickListener {
                    if (isNextFree) {
                        cropTargetIndex = photoSlots.size
                        showImageSourceOptions(allowMultiple = true)
                    } else {
                        Toast.makeText(this, tr(R.string.c_primero_agrega_la_foto_anterior), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            container.addView(view)
        }
    }

    private fun showSlotOptions(index: Int) {
        val slot = photoSlots.getOrNull(index) ?: return

        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_photo_slot_options, null)
        sheet.setContentView(view)
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }

        val density = resources.displayMetrics.density
        val baseBottomPad = (24 * density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPad + navBottom)
            insets
        }

        val cardThumb = view.findViewById<View>(R.id.cardSlotThumbPreview)
        val ivThumb = view.findViewById<ImageView>(R.id.ivSlotOptionThumb)
        val tvTitle = view.findViewById<TextView>(R.id.tvSlotOptionTitle)
        val tvBadge = view.findViewById<TextView>(R.id.tvSlotOptionBadge)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvSlotOptionSubtitle)
        val btnClose = view.findViewById<View>(R.id.btnCloseSlotOptions)
        val cardRedesignAi = view.findViewById<View>(R.id.cardSlotRedesignAi)
        val cardPreview = view.findViewById<View>(R.id.cardSlotPreview)
        val cardRecrop = view.findViewById<View>(R.id.cardSlotRecrop)
        val cardReplace = view.findViewById<View>(R.id.cardSlotReplace)
        val layoutOrderSection = view.findViewById<View>(R.id.layoutSlotOrderSection)
        val cardMakeCover = view.findViewById<View>(R.id.cardSlotMakeCover)
        val cardMoveLeft = view.findViewById<View>(R.id.cardSlotMoveLeft)
        val cardMoveRight = view.findViewById<View>(R.id.cardSlotMoveRight)
        val cardDelete = view.findViewById<View>(R.id.cardSlotDelete)

        ProductCardVisualHelper.loadProductImage(
            ivThumb,
            ProductCardVisualHelper.resolveModel(slot.path, slot.url)
        )
        val isCover = index == 0
        tvTitle.text = if (isCover) "Portada" else "Foto ${index + 1}"
        tvBadge.visibility = if (isCover) View.VISIBLE else View.GONE
        tvSubtitle.text = tr(R.string.c_foto_de_toca_la_miniatura_para, index + 1, photoSlots.size)

        val canMakeCover = index > 0
        val canMoveLeft = index > 0
        val canMoveRight = index < photoSlots.size - 1
        layoutOrderSection.visibility = if (canMakeCover || canMoveLeft || canMoveRight) View.VISIBLE else View.GONE
        cardMakeCover.visibility = if (canMakeCover) View.VISIBLE else View.GONE
        cardMoveLeft.visibility = if (canMoveLeft) View.VISIBLE else View.GONE
        cardMoveRight.visibility = if (canMoveRight) View.VISIBLE else View.GONE

        // Si el botón derecho está oculto, quitar el margen final del botón izquierdo para alinear perfectamente
        (cardMoveLeft.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
            lp.marginEnd = if (canMoveRight) (8 * density).toInt() else 0
            cardMoveLeft.layoutParams = lp
        }

        btnClose.setOnClickListener { sheet.dismiss() }
        cardThumb.setOnClickListener {
            sheet.dismiss()
            openSlotPreview(index)
        }
        cardRedesignAi.setOnClickListener {
            sheet.dismiss()
            redesignSlotWithAi(index)
        }
        cardPreview.setOnClickListener {
            sheet.dismiss()
            openSlotPreview(index)
        }
        cardRecrop.setOnClickListener {
            sheet.dismiss()
            recropSlot(index)
        }
        cardReplace.setOnClickListener {
            sheet.dismiss()
            cropTargetIndex = index
            showImageSourceOptions(allowMultiple = false)
        }
        cardMakeCover.setOnClickListener {
            sheet.dismiss()
            moveSlot(index, 0)
        }
        cardMoveLeft.setOnClickListener {
            sheet.dismiss()
            moveSlot(index, index - 1)
        }
        cardMoveRight.setOnClickListener {
            sheet.dismiss()
            moveSlot(index, index + 1)
        }
        cardDelete.setOnClickListener {
            sheet.dismiss()
            removeSlot(index)
        }

        sheet.show()
    }

    /**
     * Abre las fotos del producto a pantalla completa (zoom con pellizco y deslizar entre ellas),
     * empezando en la tocada. Sirve para fotos locales aún no subidas y para las del Estudio IA.
     */
    private fun openSlotPreview(index: Int) {
        if (index !in photoSlots.indices) return
        val sources = mutableListOf<String>()
        var start = 0
        photoSlots.forEachIndexed { i, slot ->
            val path = slot.path.trim()
            val source = when {
                path.isNotEmpty() && ProductCardVisualHelper.resolveModel(path, null) != null -> path
                slot.url.isNotBlank() -> slot.url.trim()
                else -> ""
            }
            if (source.isNotEmpty()) {
                if (i == index) start = sources.size
                sources.add(source)
            }
        }
        if (sources.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_la_foto), Toast.LENGTH_SHORT).show()
            return
        }
        StoreFullScreenGalleryDialog.show(this, sources, start)
    }

    private fun moveSlot(from: Int, to: Int) {
        if (from !in photoSlots.indices || to !in photoSlots.indices || from == to) return
        val item = photoSlots.removeAt(from)
        photoSlots.add(to, item)
        renderPhotoSlots()
    }

    private fun removeSlot(index: Int) {
        if (index !in photoSlots.indices) return
        photoSlots.removeAt(index)
        if (photoSlots.isEmpty()) aiEnhanced = false
        renderPhotoSlots()
        updateRequirements()
    }

    /** Vuelve a recortar un slot. Si la foto es remota, la descarga primero a caché. */
    private fun recropSlot(index: Int) {
        val slot = photoSlots.getOrNull(index) ?: return
        cropTargetIndex = index
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) { resolveSlotToLocalUri(slot) }
            if (uri == null) {
                Toast.makeText(this@AddProductActivity, tr(R.string.c_no_se_pudo_preparar_la_foto), Toast.LENGTH_SHORT).show()
            } else {
                pendingCropQueue.clear()
                cropBatchTotal = 1
                cropBatchCurrent = 1
                currentCropSource = CropSource.RECROP
                startCrop(uri, index)
            }
        }
    }

    private fun resolveSlotToLocalUri(slot: PhotoSlot): Uri? {
        return try {
            val path = slot.path.trim()
            if (path.startsWith("content://")) return Uri.parse(path)
            if (path.isNotEmpty() && !ProductMarketplacePolicy.isHttpUrl(path)) {
                val f = File(path.removePrefix("file://"))
                if (f.exists()) {
                    return try {
                        FileProvider.getUriForFile(this, "$packageName.provider", f)
                    } catch (_: IllegalArgumentException) {
                        val safeDir = File(cacheDir, "share_images").apply { mkdirs() }
                        val copy = File(safeDir, "recrop_legacy_${System.currentTimeMillis()}.jpg")
                        f.copyTo(copy, overwrite = true)
                        FileProvider.getUriForFile(this, "$packageName.provider", copy)
                    }
                }
            }
            val remote = listOf(slot.url, path).firstOrNull { ProductMarketplacePolicy.isHttpUrl(it) } ?: return null
            val downloaded = Glide.with(applicationContext).downloadOnly().load(remote).submit().get()
            val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                ?: File(cacheDir, "share_images").apply { mkdirs() }
            val temp = File(dir, "recrop_${System.currentTimeMillis()}.jpg")
            downloaded.copyTo(temp, overwrite = true)
            FileProvider.getUriForFile(this, "$packageName.provider", temp)
        } catch (e: Exception) {
            android.util.Log.w("AddProduct", "No se pudo resolver foto para recorte: ${e.message}")
            null
        }
    }

    private fun showImageSourceOptions(allowMultiple: Boolean) {
        val remaining = if (allowMultiple) {
            (ProductMarketplacePolicy.MAX_PRODUCT_IMAGES - photoSlots.size).coerceIn(1, ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
        } else {
            1
        }
        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_photo_source_picker, null)
        sheet.setContentView(view)
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }

        val density = resources.displayMetrics.density
        val baseBottomPad = (24 * density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPad + navBottom)
            insets
        }

        val tvTitle = view.findViewById<TextView>(R.id.tvPhotoSourceTitle)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvPhotoSourceSubtitle)
        val tvGalleryBadge = view.findViewById<TextView>(R.id.tvGalleryLimitBadge)
        val tvGallerySubtitle = view.findViewById<TextView>(R.id.tvGallerySubtitle)
        val btnClose = view.findViewById<View>(R.id.btnClosePhotoSource)
        val cardCamera = view.findViewById<View>(R.id.cardPickCamera)
        val cardGallery = view.findViewById<View>(R.id.cardPickGallery)

        if (allowMultiple) {
            tvTitle.text = if (remaining > 1) "Agregar fotos" else "Agregar foto"
            tvSubtitle.text = tr(R.string.c_elige_como_quieres_anadir_las_fotos)
        } else {
            tvTitle.text = tr(R.string.c_reemplazar_foto)
            tvSubtitle.text = tr(R.string.c_elige_una_nueva_imagen_para_este)
        }

        if (remaining > 1) {
            tvGalleryBadge.visibility = View.VISIBLE
            tvGalleryBadge.text = tr(R.string.c_hasta, remaining)
            tvGallerySubtitle.text = tr(R.string.c_selecciona_una_o_varias_desde_tus)
        } else {
            tvGalleryBadge.visibility = View.GONE
            tvGallerySubtitle.text = tr(R.string.c_selecciona_una_foto_desde_tus_albumes)
        }

        btnClose.setOnClickListener { sheet.dismiss() }
        cardCamera.setOnClickListener {
            sheet.dismiss()
            checkCameraPermissionAndLaunch()
        }
        cardGallery.setOnClickListener {
            sheet.dismiss()
            launchGalleryPicker(remaining)
        }

        sheet.show()
    }

    private fun launchGalleryPicker(maxSelectable: Int) {
        val clamped = maxSelectable.coerceIn(1, ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
        galleryPickMaxAllowed = clamped
        val request = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        try {
            when (clamped) {
                1 -> pickSingleImageLauncher.launch(request)
                2 -> pickUpToTwoImagesLauncher.launch(request)
                else -> pickUpToThreeImagesLauncher.launch(request)
            }
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_la_galeria), Toast.LENGTH_SHORT).show()
        }
    }

    /**
     * El selector nativo del sistema solo dibuja números de orden (`1`, `2`, `3`) con
     * `EXTRA_PICK_IMAGES_IN_ORDER` a partir de Android 15 (API 35) o Android 11–14 con
     * extensión R >= 12 (módulo MediaProvider actualizado). En versiones anteriores el
     * selector del sistema ignora el extra y solo muestra checks (✓).
     */
    private fun isSystemOrderedSelectionSupported(): Boolean {
        if (!ActivityResultContracts.PickVisualMedia.isPhotoPickerAvailable(this)) return false
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 12)
    }

    private fun handleGallerySelection(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val maxAllowed = galleryPickMaxAllowed.coerceIn(1, ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
        if (uris.size > maxAllowed) {
            Toast.makeText(
                this,
                tr(R.string.c_maximo_foto_s_se_usaran_las, maxAllowed, maxAllowed),
                Toast.LENGTH_SHORT
            ).show()
        }
        val selected = uris.take(maxAllowed)
        if (selected.size > 1 && !isSystemOrderedSelectionSupported()) {
            val startSlotIndex = if (cropTargetIndex in photoSlots.indices) cropTargetIndex else photoSlots.size
            showPhotoOrderSheet(
                uris = selected,
                startSlotIndex = startSlotIndex,
                confirmLabel = "Continuar (${selected.size} fotos)",
                onReselect = { launchGalleryPicker(maxAllowed) },
                onConfirm = { ordered -> startGalleryBatchCrop(ordered) }
            )
            return
        }
        startGalleryBatchCrop(selected)
    }

    private fun startGalleryBatchCrop(selected: List<Uri>) {
        if (selected.isEmpty()) return
        pendingCropQueue.clear()
        if (selected.size > 1) {
            pendingCropQueue.addAll(selected.drop(1))
        }
        cropBatchTotal = selected.size
        cropBatchCurrent = 1
        currentCropSource = CropSource.GALLERY
        startCrop(selected.first(), cropTargetIndex)
    }

    /**
     * Muestra el orden exacto (`1`, `2`, `3`) con el que las fotos seleccionadas entrarán
     * en el panel y permite reordenarlas con un toque o flechas antes de continuar.
     */
    private fun showPhotoOrderSheet(
        uris: List<Uri>,
        startSlotIndex: Int,
        confirmLabel: String,
        onReselect: () -> Unit,
        onConfirm: (List<Uri>) -> Unit
    ) {
        if (uris.size < 2 || isFinishing || isDestroyed) {
            onConfirm(uris)
            return
        }
        val ordered = uris.toMutableList()
        var swapSourceIndex: Int? = null

        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_photo_order_sheet, null)
        sheet.setContentView(view)
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }

        val density = resources.displayMetrics.density
        val baseBottomPad = (24 * density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPad + navBottom)
            insets
        }

        val tvSubtitle = view.findViewById<TextView>(R.id.tvPhotoOrderSubtitle)
        val tvHint = view.findViewById<TextView>(R.id.tvPhotoOrderHint)
        val container = view.findViewById<LinearLayout>(R.id.containerOrderCards)
        val btnClose = view.findViewById<View>(R.id.btnClosePhotoOrder)
        val btnReselect = view.findViewById<MaterialButton>(R.id.btnPhotoOrderReselect)
        val btnConfirm = view.findViewById<MaterialButton>(R.id.btnPhotoOrderConfirm)

        tvSubtitle.text = if (startSlotIndex == 0) {
            "Así irán en tu panel. La #1 será la portada."
        } else {
            val endNum = startSlotIndex + ordered.size
            "Así llenarán los espacios ${startSlotIndex + 1} a $endNum del panel."
        }
        btnConfirm.text = confirmLabel

        fun renderOrderCards(popIndexA: Int = -1, popIndexB: Int = -1) {
            container.removeAllViews()
            val selectedIdx = swapSourceIndex
            tvHint.text = if (selectedIdx != null) {
                val selectedNumber = startSlotIndex + selectedIdx + 1
                "Toca otra foto para intercambiar con la #$selectedNumber"
            } else {
                "Toca dos fotos para intercambiarlas o usa las flechas"
            }

            ordered.forEachIndexed { idx, uri ->
                val itemView = LayoutInflater.from(this).inflate(R.layout.item_photo_order_card, container, false)
                (itemView.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                    if (idx > 0) lp.marginStart = (10 * density).toInt()
                    itemView.layoutParams = lp
                }

                val card = itemView.findViewById<MaterialCardView>(R.id.cardOrderPhoto)
                val iv = itemView.findViewById<ImageView>(R.id.ivOrderPhoto)
                val tvNum = itemView.findViewById<TextView>(R.id.tvOrderNumber)
                val tvRole = itemView.findViewById<TextView>(R.id.tvOrderRole)
                val btnLeft = itemView.findViewById<View>(R.id.btnOrderMoveLeft)
                val btnRight = itemView.findViewById<View>(R.id.btnOrderMoveRight)

                val panelSlot = startSlotIndex + idx
                val orderNumber = panelSlot + 1
                tvNum.text = orderNumber.toString()
                tvRole.text = if (panelSlot == 0) "★ Portada" else "Foto $orderNumber"

                val isSelectedForSwap = selectedIdx == idx
                card.strokeColor = ContextCompat.getColor(
                    this,
                    when {
                        isSelectedForSwap -> R.color.purple_600
                        panelSlot == 0 -> R.color.purple_200
                        else -> R.color.slate_200
                    }
                )
                card.strokeWidth = ((if (isSelectedForSwap) 2.5f else if (panelSlot == 0) 2f else 1.5f) * density).toInt()
                card.scaleX = if (isSelectedForSwap) 1.03f else 1f
                card.scaleY = if (isSelectedForSwap) 1.03f else 1f

                Glide.with(this)
                    .load(uri)
                    .centerCrop()
                    .into(iv)

                card.setOnClickListener {
                    val currentSource = swapSourceIndex
                    when {
                        currentSource == null -> {
                            swapSourceIndex = idx
                            renderOrderCards()
                        }
                        currentSource == idx -> {
                            swapSourceIndex = null
                            renderOrderCards()
                        }
                        else -> {
                            val tmp = ordered[currentSource]
                            ordered[currentSource] = ordered[idx]
                            ordered[idx] = tmp
                            swapSourceIndex = null
                            renderOrderCards(popIndexA = currentSource, popIndexB = idx)
                        }
                    }
                }

                val canMoveLeft = idx > 0
                btnLeft.isEnabled = canMoveLeft
                btnLeft.alpha = if (canMoveLeft) 1f else 0.35f
                btnLeft.setOnClickListener {
                    if (idx > 0) {
                        val tmp = ordered[idx - 1]
                        ordered[idx - 1] = ordered[idx]
                        ordered[idx] = tmp
                        swapSourceIndex = null
                        renderOrderCards(popIndexA = idx - 1, popIndexB = idx)
                    }
                }

                val canMoveRight = idx < ordered.lastIndex
                btnRight.isEnabled = canMoveRight
                btnRight.alpha = if (canMoveRight) 1f else 0.35f
                btnRight.setOnClickListener {
                    if (idx < ordered.lastIndex) {
                        val tmp = ordered[idx + 1]
                        ordered[idx + 1] = ordered[idx]
                        ordered[idx] = tmp
                        swapSourceIndex = null
                        renderOrderCards(popIndexA = idx, popIndexB = idx + 1)
                    }
                }

                if (idx == popIndexA || idx == popIndexB) {
                    card.scaleX = 0.94f
                    card.scaleY = 0.94f
                    card.animate()
                        .scaleX(1f)
                        .scaleY(1f)
                        .setDuration(180L)
                        .start()
                }

                container.addView(itemView)
            }
        }

        renderOrderCards()

        btnClose.setOnClickListener { sheet.dismiss() }
        btnReselect.setOnClickListener {
            sheet.dismiss()
            onReselect()
        }
        btnConfirm.setOnClickListener {
            sheet.dismiss()
            onConfirm(ordered.toList())
        }

        sheet.show()
    }

    private fun processNextPendingCrop() {
        if (pendingCropQueue.isEmpty() || photoSlots.size >= ProductMarketplacePolicy.MAX_PRODUCT_IMAGES) {
            pendingCropQueue.clear()
            cropBatchTotal = 0
            cropBatchCurrent = 0
            currentCropSource = CropSource.NONE
            return
        }
        val nextUri = pendingCropQueue.removeFirst()
        cropBatchCurrent++
        startCrop(nextUri, photoSlots.size)
    }

    private fun checkCameraPermissionAndLaunch() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchCamera()
        } else {
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchCamera() {
        try {
            val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES)
                ?: File(cacheDir, "share_images").apply { mkdirs() }
            val file = File(dir, "cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
            pendingCameraFile = file
            pendingCameraUri = uri
            takePhotoLauncher.launch(uri)
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_error_al_abrir_la_camara), Toast.LENGTH_SHORT).show()
        }
    }

    /** Recorte obligatorio con selector en vivo de formato 1:1 o 16:9. */
    private fun startCrop(uri: Uri, targetIndex: Int) {
        cropTargetIndex = targetIndex
        val title = when {
            cropBatchTotal > 1 && targetIndex == 0 -> "Portada ($cropBatchCurrent/$cropBatchTotal)"
            cropBatchTotal > 1 -> "Foto ${targetIndex + 1} ($cropBatchCurrent/$cropBatchTotal)"
            targetIndex == 0 -> "Recortar portada"
            else -> "Foto ${targetIndex + 1}"
        }
        try {
            cropImageLauncher.launch(
                ProductPhotoCropActivity.createIntent(
                    context = this,
                    sourceUri = uri,
                    format = cardFormat,
                    title = title
                )
            )
        } catch (e: Exception) {
            pendingCropQueue.clear()
            cropBatchTotal = 0
            cropBatchCurrent = 0
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_el_editor), Toast.LENGTH_SHORT).show()
        }
    }

    private fun copyUriToProductFile(uri: Uri, slotIndex: Int): String? {
        return try {
            val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: filesDir
            val file = File(dir, "prod_${System.currentTimeMillis()}_${slotIndex.coerceAtLeast(0)}.jpg")
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(file).use { output -> input.copyTo(output) }
            } ?: return null
            if (file.length() > 0) file.absolutePath else null
        } catch (e: Exception) {
            android.util.Log.w("AddProduct", "Error copiando recorte: ${e.message}")
            null
        }
    }

    // ---------------------------------------------------------------------
    // ESTUDIO IA
    // ---------------------------------------------------------------------

    private fun openAiStudio() {
        if (!AppRemoteConfigGuard.canUseProductAiStudio(this)) {
            // El Estudio IA es para todo gestor con cuenta (se paga con créditos IA).
            ProductAiPhotoStudioSheet.showProUpsellDialog(
                context = this,
                message = "Inicia sesión con tu cuenta de negocio para usar el Estudio Fotográfico IA. Mientras tanto puedes recortar tus fotos manualmente en 1:1 o 16:9.",
                onUpgradeProRequested = null
            )
            return
        }
        showAiStudioLauncherSheet()
    }

    /**
     * Hoja rediseñada «Estudio fotográfico IA»:
     * - Botón discreto (?) con la explicación de cómo Nexi analiza la foto e investiga en línea.
     * - Selector de fotos base cuando ya hay fotos cargadas en el panel.
     * - 3 opciones claras:
     *   1) Estudiar y crear imagen para el mercado
     *   2) Solo crear imagen
     *   3) Solo investigar
     */
    private fun showAiStudioLauncherSheet() {
        val currentSlots = photoSlots.take(ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
        val hasLoadedPhotos = currentSlots.isNotEmpty()
        var useLoadedPhotos = hasLoadedPhotos

        val sheet = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_ai_studio_launcher, null)
        sheet.setContentView(view)
        sheet.behavior.skipCollapsed = true
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }

        val density = resources.displayMetrics.density
        val baseBottomPad = (24 * density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPad + navBottom)
            insets
        }

        val btnInfo = view.findViewById<View>(R.id.btnAiLauncherInfo)
        val btnClose = view.findViewById<View>(R.id.btnCloseAiLauncher)
        val layoutSourceToggle = view.findViewById<View>(R.id.layoutAiSourceToggle)
        val layoutNoPhotosHint = view.findViewById<View>(R.id.layoutAiNoPhotosHint)
        val cardSourceLoaded = view.findViewById<MaterialCardView>(R.id.cardSourceLoaded)
        val cardSourceGallery = view.findViewById<MaterialCardView>(R.id.cardSourceGallery)
        val tvSourceLoaded = view.findViewById<TextView>(R.id.tvSourceLoadedLabel)
        val tvSourceGallery = view.findViewById<TextView>(R.id.tvSourceGalleryLabel)
        val cardStudyAndImage = view.findViewById<View>(R.id.cardAiModeStudyAndImage)
        val cardImageOnly = view.findViewById<View>(R.id.cardAiModeImageOnly)
        val cardResearchOnly = view.findViewById<View>(R.id.cardAiModeResearchOnly)

        btnInfo.setOnClickListener {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(tr(R.string.c_estudio_fotografico_ia))
                .setMessage(
                    tr(R.string.c_nexi_va_a_ver_tu_foto) +
                        "• Estudiar y crear imagen para el mercado: investiga tu producto y genera fotos comerciales (1 crédito por foto lograda).\n\n" +
                        "• Solo crear imagen: genera fotos comerciales directamente sin investigar los datos (1 crédito por foto lograda).\n\n" +
                        "• Solo investigar: analiza tu foto y rellena los datos del producto sin costo de créditos."
                )
                .setPositiveButton(tr(R.string.c_entendido), null)
                .show()
        }

        if (hasLoadedPhotos) {
            layoutSourceToggle.visibility = View.VISIBLE
            layoutNoPhotosHint.visibility = View.GONE
            tvSourceLoaded.text = if (currentSlots.size == 1) {
                "Foto cargada (1)"
            } else {
                "Fotos cargadas (${currentSlots.size})"
            }

            fun refreshSourceToggle() {
                val activeBg = ContextCompat.getColor(this, R.color.white)
                val inactiveBg = Color.TRANSPARENT
                val activeStroke = ContextCompat.getColor(this, R.color.purple_200)
                val activeText = ContextCompat.getColor(this, R.color.purple_700)
                val inactiveText = ContextCompat.getColor(this, R.color.slate_600)

                cardSourceLoaded.setCardBackgroundColor(if (useLoadedPhotos) activeBg else inactiveBg)
                cardSourceLoaded.cardElevation = if (useLoadedPhotos) 1f * density else 0f
                cardSourceLoaded.strokeWidth = if (useLoadedPhotos) (1f * density).toInt() else 0
                cardSourceLoaded.strokeColor = activeStroke
                tvSourceLoaded.setTextColor(if (useLoadedPhotos) activeText else inactiveText)
                tvSourceLoaded.setTypeface(null, if (useLoadedPhotos) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)

                cardSourceGallery.setCardBackgroundColor(if (!useLoadedPhotos) activeBg else inactiveBg)
                cardSourceGallery.cardElevation = if (!useLoadedPhotos) 1f * density else 0f
                cardSourceGallery.strokeWidth = if (!useLoadedPhotos) (1f * density).toInt() else 0
                cardSourceGallery.strokeColor = activeStroke
                tvSourceGallery.setTextColor(if (!useLoadedPhotos) activeText else inactiveText)
                tvSourceGallery.setTypeface(null, if (!useLoadedPhotos) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }

            refreshSourceToggle()
            cardSourceLoaded.setOnClickListener {
                useLoadedPhotos = true
                refreshSourceToggle()
            }
            cardSourceGallery.setOnClickListener {
                useLoadedPhotos = false
                refreshSourceToggle()
            }
        } else {
            layoutSourceToggle.visibility = View.GONE
            layoutNoPhotosHint.visibility = View.VISIBLE
        }

        fun launchMode(mode: ProductAiPhotoStudioSheet.StudioMode) {
            pendingAiStudioMode = mode
            sheet.dismiss()
            if (hasLoadedPhotos && useLoadedPhotos) {
                runAiStudioWithSlots(currentSlots, mode)
            } else {
                launchAiReferencePicker()
            }
        }

        btnClose.setOnClickListener { sheet.dismiss() }
        cardStudyAndImage.setOnClickListener { launchMode(ProductAiPhotoStudioSheet.StudioMode.STUDY_AND_CREATE_IMAGE) }
        cardImageOnly.setOnClickListener { launchMode(ProductAiPhotoStudioSheet.StudioMode.CREATE_IMAGE_ONLY) }
        cardResearchOnly.setOnClickListener { launchMode(ProductAiPhotoStudioSheet.StudioMode.RESEARCH_ONLY) }

        sheet.show()
    }

    private fun launchAiReferencePicker() {
        try {
            pickAiReferenceImagesLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_la_galeria), Toast.LENGTH_SHORT).show()
        }
    }

    private fun runAiStudioWithSlots(
        slots: List<PhotoSlot>,
        mode: ProductAiPhotoStudioSheet.StudioMode = ProductAiPhotoStudioSheet.StudioMode.STUDY_AND_CREATE_IMAGE
    ) {
        val name = binding.etProdNombre.text?.toString()?.trim().orEmpty()
        val category = binding.autoProdCategoria.text?.toString()?.trim().orEmpty()
        lifecycleScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                slots.mapIndexedNotNull { idx, slot -> resolveSlotToLocalFile(slot, idx) }
            }
            if (isFinishing || isDestroyed) {
                resolved.filter { it.second }.forEach { runCatching { it.first.delete() } }
                return@launch
            }
            if (resolved.isEmpty()) {
                Toast.makeText(this@AddProductActivity, tr(R.string.c_no_se_pudo_preparar_la_foto_2), Toast.LENGTH_SHORT).show()
                return@launch
            }
            ProductAiPhotoStudioSheet.show(
                context = this@AddProductActivity,
                lifecycleScope = lifecycleScope,
                sourceFiles = resolved.map { it.first },
                productName = name,
                category = category,
                format = cardFormat,
                onPhotosSelected = { paths -> applyAiPhotos(paths) },
                onUpgradeProRequested = { openPlans() },
                tempFilesToCleanup = resolved.filter { it.second }.map { it.first },
                onFormatChosen = { chosen -> applyFormatFromAiStudio(chosen) },
                onProductInfo = { info -> applyAiProductInfo(info) },
                mode = mode
            )
        }
    }

    private fun handleAiReferenceSelection(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val maxRefs = ProductMarketplacePolicy.MAX_PRODUCT_IMAGES
        if (uris.size > maxRefs) {
            Toast.makeText(this, tr(R.string.c_maximo_fotos_de_referencia_se_usaran, maxRefs, maxRefs), Toast.LENGTH_SHORT).show()
        }
        val selectedUris = uris.take(maxRefs)
        if (selectedUris.size > 1 && !isSystemOrderedSelectionSupported()) {
            showPhotoOrderSheet(
                uris = selectedUris,
                startSlotIndex = 0,
                confirmLabel = "Usar este orden (${selectedUris.size})",
                onReselect = { launchAiReferencePicker() },
                onConfirm = { ordered -> launchAiStudioWithReferenceUris(ordered, pendingAiStudioMode) }
            )
            return
        }
        launchAiStudioWithReferenceUris(selectedUris, pendingAiStudioMode)
    }

    private fun launchAiStudioWithReferenceUris(
        selectedUris: List<Uri>,
        mode: ProductAiPhotoStudioSheet.StudioMode = ProductAiPhotoStudioSheet.StudioMode.STUDY_AND_CREATE_IMAGE
    ) {
        if (selectedUris.isEmpty()) return
        val name = binding.etProdNombre.text?.toString()?.trim().orEmpty()
        val category = binding.autoProdCategoria.text?.toString()?.trim().orEmpty()
        lifecycleScope.launch {
            val tempFiles = withContext(Dispatchers.IO) {
                val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: cacheDir
                val ts = System.currentTimeMillis()
                selectedUris.mapIndexedNotNull { idx, uri ->
                    runCatching {
                        val file = File(dir, "ai_ref_${ts}_$idx.jpg")
                        contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(file).use { input.copyTo(it) }
                        } ?: return@mapIndexedNotNull null
                        if (file.length() > 0L) file else {
                            file.delete()
                            null
                        }
                    }.getOrNull()
                }
            }
            if (isFinishing || isDestroyed) {
                tempFiles.forEach { runCatching { it.delete() } }
                return@launch
            }
            if (tempFiles.isEmpty()) {
                Toast.makeText(this@AddProductActivity, tr(R.string.c_no_se_pudieron_preparar_las_fotos), Toast.LENGTH_SHORT).show()
                return@launch
            }
            ProductAiPhotoStudioSheet.show(
                context = this@AddProductActivity,
                lifecycleScope = lifecycleScope,
                sourceFiles = tempFiles,
                productName = name,
                category = category,
                format = cardFormat,
                onPhotosSelected = { paths -> applyAiPhotos(paths) },
                onUpgradeProRequested = { openPlans() },
                tempFilesToCleanup = tempFiles,
                onFormatChosen = { chosen -> applyFormatFromAiStudio(chosen) },
                onProductInfo = { info -> applyAiProductInfo(info) },
                mode = mode
            )
        }
    }

    /** Devuelve (archivo local, esCopiaTemporal). Solo las copias temporales se borran al cerrar el sheet. */
    private fun resolveSlotToLocalFile(slot: PhotoSlot, index: Int): Pair<File, Boolean>? {
        return try {
            val path = slot.path.trim()
            if (path.isNotEmpty() && !path.startsWith("content://") && !ProductMarketplacePolicy.isHttpUrl(path)) {
                val f = File(path.removePrefix("file://"))
                if (f.exists()) return f to false
            }
            val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: cacheDir
            val temp = File(dir, "ai_src_${System.currentTimeMillis()}_$index.jpg")
            if (path.startsWith("content://")) {
                contentResolver.openInputStream(Uri.parse(path))?.use { input ->
                    FileOutputStream(temp).use { input.copyTo(it) }
                } ?: return null
                return temp to true
            }
            val remote = listOf(slot.url, path).firstOrNull { ProductMarketplacePolicy.isHttpUrl(it) } ?: return null
            val downloaded = Glide.with(applicationContext).downloadOnly().load(remote).submit().get()
            downloaded.copyTo(temp, overwrite = true)
            temp to true
        } catch (e: Exception) {
            null
        }
    }

    /** Rediseña únicamente la foto del slot elegido con IA (1 crédito) y la reemplaza en su mismo lugar. */
    private fun redesignSlotWithAi(index: Int) {
        val slot = photoSlots.getOrNull(index) ?: return
        if (!AppRemoteConfigGuard.canUseProductAiStudio(this)) {
            ProductAiPhotoStudioSheet.showProUpsellDialog(
                context = this,
                message = "Inicia sesión con tu cuenta de negocio para usar el Estudio Fotográfico IA. Mientras tanto puedes seguir recortando tus fotos manualmente en 1:1 o 16:9.",
                onUpgradeProRequested = null
            )
            return
        }
        val name = binding.etProdNombre.text?.toString()?.trim().orEmpty()
        val category = binding.autoProdCategoria.text?.toString()?.trim().orEmpty()
        lifecycleScope.launch {
            val resolved = withContext(Dispatchers.IO) { resolveSlotToLocalFile(slot, index) }
            if (isFinishing || isDestroyed) {
                if (resolved?.second == true) runCatching { resolved.first.delete() }
                return@launch
            }
            if (resolved == null) {
                Toast.makeText(this@AddProductActivity, tr(R.string.c_no_se_pudo_preparar_la_foto), Toast.LENGTH_SHORT).show()
                return@launch
            }
            ProductAiPhotoStudioSheet.show(
                context = this@AddProductActivity,
                lifecycleScope = lifecycleScope,
                sourceFiles = listOf(resolved.first),
                productName = name,
                category = category,
                format = cardFormat,
                onPhotosSelected = { paths -> replaceSlotWithAiPhoto(index, paths.firstOrNull()) },
                onUpgradeProRequested = { openPlans() },
                tempFilesToCleanup = if (resolved.second) listOf(resolved.first) else emptyList(),
                onFormatChosen = { chosen -> applyFormatFromAiStudio(chosen) },
                onProductInfo = null,
                mode = ProductAiPhotoStudioSheet.StudioMode.REDESIGN_SINGLE_IMAGE
            )
        }
    }

    /** Reemplaza únicamente el slot indicado con la foto rediseñada por IA, sin mover ni alterar las demás. */
    private fun replaceSlotWithAiPhoto(index: Int, path: String?) {
        if (path.isNullOrBlank() || !File(path).exists()) return
        val newSlot = PhotoSlot(path = path, url = "")
        if (index in photoSlots.indices) {
            photoSlots[index] = newSlot
        } else if (photoSlots.size < ProductMarketplacePolicy.MAX_PRODUCT_IMAGES) {
            photoSlots.add(newSlot)
        }
        aiEnhanced = true
        renderPhotoSlots()
        updateRequirements()
        val label = if (index == 0) "Portada" else "Foto ${index + 1}"
        Toast.makeText(this, tr(R.string.c_redisenada_con_ia, label), Toast.LENGTH_SHORT).show()
    }

    /** Las fotos IA elegidas ocupan los primeros slots; las fotos previas completan los restantes. */
    private fun applyAiPhotos(paths: List<String>) {
        val aiSlots = paths.filter { it.isNotBlank() && File(it).exists() }
            .map { PhotoSlot(path = it, url = "") }
        if (aiSlots.isEmpty()) return
        val merged = (aiSlots + photoSlots).take(ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
        photoSlots.clear()
        photoSlots.addAll(merged)
        aiEnhanced = true
        renderPhotoSlots()
        updateRequirements()
        Toast.makeText(this, tr(R.string.c_foto_s_ia_agregadas, aiSlots.size), Toast.LENGTH_SHORT).show()
    }

    private fun openPlans() {
        try {
            if (billingManager == null) billingManager = BillingManager(this) { _, _ -> }
            BillingManager.showSubscriptionBottomSheet(this, billingManager)
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudieron_abrir_los_planes), Toast.LENGTH_SHORT).show()
        }
    }

    // ---------------------------------------------------------------------
    // REQUISITOS EN VIVO
    // ---------------------------------------------------------------------

    private fun currentEligibility(): ProductMarketplacePolicy.EligibilityResult =
        ProductMarketplacePolicy.evaluateForMarketplace(
            nombre = binding.etProdNombre.text?.toString(),
            categoria = binding.autoProdCategoria.text?.toString(),
            precioVenta = parseDecimal(binding.etProdVenta.text?.toString()),
            hasValidPhoto = photoSlots.isNotEmpty(),
            publishToMarketplace = isMarketMode,
            descripcion = binding.etProdDescripcion.text?.toString(),
            requireDescription = true
        )

    private fun updateRequirements() {
        if (!::binding.isInitialized || !isMarketMode) return
        val r = currentEligibility()
        fun mark(tv: TextView, ok: Boolean, label: String) {
            tv.text = if (ok) "✓$label" else "○$label"
            tv.setTextColor(ContextCompat.getColor(this, if (ok) R.color.emerald_700 else R.color.slate_400))
        }
        mark(binding.tvReqPhoto, r.hasValidPhoto, "Foto")
        mark(binding.tvReqName, r.hasValidName, "Nombre")
        mark(binding.tvReqPrice, r.hasValidPrice, "Precio")
        mark(binding.tvReqCategory, r.hasValidCategory, "Categoría")
        mark(binding.tvReqDescription, r.hasValidDescription, "Descripción")
        binding.tvReqSummary.text = if (r.meetsMarketplaceRequirements) {
            "🌐 Listo: aparecerá en el Mercado al guardar."
        } else {
            when {
                !r.hasValidDescription && r.completedCount == r.totalRequiredCount - 1 ->
                    "${r.completedCount}/${r.totalRequiredCount} · Solo falta la descripción para publicar."
                !r.hasValidDescription ->
                    "${r.completedCount}/${r.totalRequiredCount} · La descripción es obligatoria para el Mercado."
                else ->
                    "${r.completedCount}/${r.totalRequiredCount} · Si guardas así quedará como 📦 Solo interno."
            }
        }
        binding.tvReqSummary.setTextColor(
            ContextCompat.getColor(this, if (r.meetsMarketplaceRequirements) R.color.emerald_700 else R.color.slate_500)
        )
    }

    // ---------------------------------------------------------------------
    // CATEGORÍAS
    // ---------------------------------------------------------------------

    private fun setupCategories() {
        lifecycleScope.launch {
            val (all, recent) = withContext(Dispatchers.IO) {
                val dao = database.productDao()
                val a = runCatching { dao.uniqueCategories.filter { it.isNotBlank() } }.getOrDefault(emptyList())
                val r = runCatching { dao.getRecentCategories(6) }.getOrDefault(emptyList())
                a to r
            }
            binding.autoProdCategoria.setAdapter(
                ArrayAdapter(this@AddProductActivity, android.R.layout.simple_dropdown_item_1line, all)
            )
            renderCategoryChips(recent.ifEmpty { all.take(6) })
        }
    }

    private fun renderCategoryChips(categories: List<String>) {
        val group = binding.chipsRecentCategories
        group.removeAllViews()
        categories.distinct().forEach { cat ->
            val chip = Chip(this).apply {
                text = cat
                isCheckable = true
                isCheckedIconVisible = false
                setOnClickListener {
                    binding.autoProdCategoria.setText(cat, false)
                    binding.autoProdCategoria.setSelection(cat.length)
                }
            }
            group.addView(chip)
        }
        refreshCategoryChipSelection()
    }

    private fun refreshCategoryChipSelection() {
        val current = binding.autoProdCategoria.text?.toString()?.trim().orEmpty()
        for (i in 0 until binding.chipsRecentCategories.childCount) {
            val chip = binding.chipsRecentCategories.getChildAt(i) as? Chip ?: continue
            chip.isChecked = chip.text.toString().equals(current, ignoreCase = true)
        }
    }

    // ---------------------------------------------------------------------
    // GUARDADO
    // ---------------------------------------------------------------------

    private fun captureForm(): FormSnapshot? {
        val name = binding.etProdNombre.text?.toString()?.trim().orEmpty()
        if (name.isBlank()) {
            if (isMarketWizard() && marketStep != 1) showMarketStep(1)
            binding.layoutProdNombre.error = tr(R.string.c_escribe_el_nombre_del_producto)
            binding.etProdNombre.requestFocus()
            return null
        }
        val rawCat = binding.autoProdCategoria.text?.toString()?.trim().orEmpty()
        // En modo rápido la categoría por defecto es "General"; en Mercado se exige una real (requisito).
        val category = if (rawCat.isNotBlank()) rawCat else if (isMarketMode) "" else "General"
        val stock = binding.etProdStock.text?.toString()?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 1
        val sale = parseDecimal(binding.etProdVenta.text?.toString()).coerceAtLeast(0.0)
        val cost = parseDecimal(binding.etProdCosto.text?.toString()).coerceAtLeast(0.0)
        val location = if (binding.cbShowLocation.isChecked) binding.etProdLocation.text?.toString()?.trim().orEmpty() else ""
        val desc = binding.etProdDescripcion.text?.toString()?.trim().orEmpty()
        // Para el Mercado la descripción es obligatoria (los compradores necesitan saber qué es).
        if (isMarketMode && !ProductMarketplacePolicy.isValidDescription(desc)) {
            if (isMarketWizard() && marketStep != 1) showMarketStep(1)
            binding.layoutProdNotas.error =
                tr(R.string.c_describe_el_producto_min_letras_si, ProductMarketplacePolicy.MIN_DESCRIPTION_LENGTH)
            binding.etProdDescripcion.requestFocus()
            Toast.makeText(this, tr(R.string.c_falta_la_descripcion_del_producto), Toast.LENGTH_SHORT).show()
            return null
        }
        val expStr = binding.etProdExpiration.text?.toString()?.trim().orEmpty()
        val exp = if (binding.cbShowExpiration.isChecked && expStr.isNotEmpty()) {
            runCatching { SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).parse(expStr)?.time ?: 0L }.getOrDefault(0L)
        } else 0L

        return FormSnapshot(
            name = name,
            category = category,
            stock = stock,
            sale = sale,
            cost = cost,
            location = location,
            description = desc,
            codes = addedCodes.joinToString(","),
            expiration = exp,
            market = isMarketMode,
            format = cardFormat,
            slots = photoSlots.toList(),
            aiEnhanced = aiEnhanced && photoSlots.isNotEmpty(),
            notifyFollowers = isMarketMode && binding.cbNotifyFollowers.isChecked,
            productType = productTypeForm.typeCodeForSave(),
            productAttributes = productTypeForm.attributesJsonForSave()
        )
    }

    private fun saveProduct(andNext: Boolean) {
        if (isSaving) return
        val form = captureForm() ?: return
        isSaving = true
        setSavingUi(true)
        lifecycleScope.launch {
            val existing = withContext(Dispatchers.IO) {
                runCatching { database.productDao().getProductByName(form.name) }.getOrNull()
            }
            val editing = currentProduct
            if (existing != null && existing.id != (editing?.id ?: "")) {
                isSaving = false
                setSavingUi(false)
                AlertDialog.Builder(this@AddProductActivity)
                    .setTitle(tr(R.string.c_producto_existente))
                    .setMessage(tr(R.string.c_ya_tienes_sumar_el_stock_a, existing.nombre))
                    .setPositiveButton(tr(R.string.c_si_unificar)) { _, _ -> unificarProductos(existing, editing, form, andNext) }
                    .setNegativeButton(tr(R.string.c_no), null)
                    .show()
                return@launch
            }
            if (andNext && editing == null) {
                // Guarda en segundo plano y deja el formulario listo para el siguiente.
                resetFormForNext()
                isSaving = false
                setSavingUi(false)
            }
            val saved = withContext(Dispatchers.IO) { runCatching { persistProduct(editing, form) }.getOrNull() }
            if (saved == null) {
                isSaving = false
                setSavingUi(false)
                Toast.makeText(this@AddProductActivity, tr(R.string.c_no_se_pudo_guardar_el_producto), Toast.LENGTH_LONG).show()
                return@launch
            }
            onSaved(saved, form, andNext && editing == null)
        }
    }

    private fun setSavingUi(saving: Boolean) {
        binding.btnConfirmAdd.isEnabled = !saving
        binding.btnSaveAndNext.isEnabled = !saving
    }

    /** Persiste en Room y lanza la sincronización. Se ejecuta en Dispatchers.IO. */
    private suspend fun persistProduct(editing: ProductEntity?, form: FormSnapshot): ProductEntity {
        val isNew = editing == null
        val changes = mutableListOf<String>()
        val product = editing ?: ProductEntity(form.codes, form.name, form.category, form.stock, form.cost, form.sale)
        if (editing != null) {
            if (editing.nombre != form.name) changes.add("Nombre")
            if (editing.categoria != form.category) changes.add("Categoría")
            if (editing.stock != form.stock) changes.add("Stock (${editing.stock} -> ${form.stock})")
            if (editing.precioVenta != form.sale) {
                changes.add("Precio (${CurrencyManager.format(editing.precioVenta, this)} -> ${CurrencyManager.format(form.sale, this)})")
            }
            if (editing.precioCosto != form.cost) changes.add("Costo")
            if (editing.codigo != form.codes) changes.add("Código")
            if (editing.expirationDate != form.expiration) changes.add("Vencimiento")
            if (editing.publishToMarketplace != form.market) changes.add(if (form.market) "Mercado activado" else "Mercado desactivado")
            if (ProductMarketplacePolicy.readSlots(editing) != form.slots) changes.add("Fotos")
            if (editing.productType != form.productType || editing.productAttributes != form.productAttributes) changes.add("Detalles del producto")
        }
        product.codigo = form.codes
        product.nombre = form.name
        product.categoria = form.category
        product.stock = form.stock
        product.precioCosto = form.cost
        product.precioVenta = form.sale
        product.location = form.location
        product.descripcion = form.description
        product.productType = form.productType
        product.productAttributes = form.productAttributes
        product.expirationDate = form.expiration
        product.publishToMarketplace = form.market
        product.cardAspectRatio = form.format.code
        product.aiEnhanced = form.aiEnhanced
        ProductMarketplacePolicy.writeSlots(product, form.slots)
        product.marketplaceEligible = ProductMarketplacePolicy.evaluateEntity(product).isPublishedInMarketplace
        product.timestamp = System.currentTimeMillis()
        product.isSynced = false

        val dao = database.productDao()
        if (isNew) dao.insert(product) else dao.update(product)

        val log = MovementLogEntity(
            type = if (isNew) "PRODUCT_CREATED" else "PRODUCT_UPDATED",
            title = if (isNew) "Nuevo Producto" else "Producto Modificado",
            description = if (isNew) "${product.categoria.ifBlank { "Sin categoría" }}: ${product.nombre}"
            else "En ${product.nombre} se cambió: ${changes.joinToString(", ").ifBlank { "detalles" }}",
            value = if (isNew) "Stock: ${product.stock}" else "Stock act: ${product.stock}",
            colorHex = "#8E44AD",
            iconRes = android.R.drawable.ic_menu_edit
        )
        database.movementLogDao().insert(log)
        val sm = SyncManager(applicationContext)
        sm.syncLogToCloud(log)
        sm.syncProductToCloud(
            product,
            notifyFollowers = form.notifyFollowers && product.marketplaceEligible
        )
        sm.scheduleOfflineSync()
        return product
    }

    private fun onSaved(product: ProductEntity, form: FormSnapshot, continueAdding: Boolean) {
        val eligibility = ProductMarketplacePolicy.evaluateEntity(product)
        val missing = eligibility.missingReasons
        if (continueAdding) {
            savedInSessionCount++
            binding.tvSavedCounter.visibility = View.VISIBLE
            binding.tvSavedCounter.text = if (savedInSessionCount == 1) {
                "✓ Guardado (1 agregado)"
            } else {
                "✓ Guardado ($savedInSessionCount agregados)"
            }
            if (form.market && missing.isNotEmpty()) {
                Toast.makeText(
                    this,
                    tr(R.string.c_quedo_como_solo_interno_falta, product.nombre, missing.joinToString(", ")),
                    Toast.LENGTH_LONG
                ).show()
            }
            refreshRecentCategories()
            return
        }
        isSaving = false
        setSavingUi(false)
        if (form.market && missing.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_guardado_como_solo_interno))
                .setMessage(
                    tr(R.string.c_para_que_aparezca_en_el_mercado) + missing.joinToString("\n• ") +
                        "\n\nCuando lo completes se publicará solo."
                )
                .setPositiveButton(tr(R.string.c_entendido)) { _, _ -> finish() }
                .setNegativeButton(tr(R.string.c_completar_ahora)) { _, _ ->
                    currentProduct = product
                    binding.tvAddProductTitle.text = tr(R.string.c_editar_producto)
                    binding.btnSaveAndNext.visibility = View.GONE
                    binding.btnDeleteProduct.visibility = View.VISIBLE
                    applyMarketSteps()
                }
                .setCancelable(false)
                .show()
        } else {
            val msg = if (eligibility.isPublishedInMarketplace) "Producto guardado · 🌐 En Mercado" else "Producto guardado"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            // "Destacar al publicar": abre el flujo de Destacados con este producto ya marcado.
            val featureDays = if (form.market && eligibility.isPublishedInMarketplace) featureDaysOnPublish() else 0
            if (featureDays > 0) {
                startActivity(
                    com.gomezmart.app.featured.FeaturedPromoteActivity.intent(
                        this, "PRODUCTS", open = com.gomezmart.app.featured.FeaturedPromoteActivity.OPEN_PRODUCTS
                    )
                        .putExtra(com.gomezmart.app.featured.FeaturedPromoteActivity.EXTRA_PRESELECT_PRODUCT_ID, product.id)
                        .putExtra(com.gomezmart.app.featured.FeaturedPromoteActivity.EXTRA_DAYS, featureDays)
                )
            }
            finish()
        }
    }

    /** Limpia nombre, precio, fotos y códigos; mantiene categoría y modo; foco en Nombre. */
    private fun resetFormForNext() {
        if (isMarketWizard()) {
            binding.toggleFeatureOnPublish.check(R.id.btnFeatureNone)
            showMarketStep(1)
        }
        binding.etProdNombre.setText("")
        binding.etProdVenta.setText("")
        binding.etProdStock.setText("1")
        binding.etProdCosto.setText("")
        productTypeForm.setValues(productTypeForm.selectedType, emptyMap())
        binding.etProdDescripcion.setText("")
        binding.etProdExpiration.setText("")
        binding.etProdLocation.setText("")
        addedCodes.clear()
        refreshCodesUI()
        photoSlots.clear()
        pendingCropQueue.clear()
        cropBatchTotal = 0
        cropBatchCurrent = 0
        aiEnhanced = false
        renderPhotoSlots()
        updateRequirements()
        binding.scrollAddProduct.smoothScrollTo(0, 0)
        binding.etProdNombre.requestFocus()
    }

    private fun refreshRecentCategories() {
        lifecycleScope.launch {
            val recent = withContext(Dispatchers.IO) {
                runCatching { database.productDao().getRecentCategories(6) }.getOrDefault(emptyList())
            }
            if (recent.isNotEmpty()) renderCategoryChips(recent)
        }
    }

    private fun unificarProductos(target: ProductEntity, editing: ProductEntity?, form: FormSnapshot, andNext: Boolean) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val oldStock = target.stock
                    val codes = target.codigo.split(",").map { it.trim() }.filter { it.isNotBlank() }.toMutableList()
                    form.codes.split(",").map { it.trim() }.forEach { if (it.isNotBlank() && !codes.contains(it)) codes.add(it) }
                    target.codigo = codes.joinToString(",")
                    target.stock += form.stock
                    if (form.cost > 0) target.precioCosto = form.cost
                    if (form.sale > 0) target.precioVenta = form.sale
                    if (form.slots.isNotEmpty()) {
                        ProductMarketplacePolicy.writeSlots(target, form.slots)
                        target.cardAspectRatio = form.format.code
                        target.aiEnhanced = form.aiEnhanced
                    }
                    if (form.market) target.publishToMarketplace = true
                    if (form.location.isNotBlank()) target.location = form.location
                    if (form.description.isNotBlank()) target.descripcion = form.description
                    if (form.productAttributes.isNotBlank()) {
                        target.productType = form.productType
                        target.productAttributes = form.productAttributes
                    }
                    if (form.expiration > 0) target.expirationDate = form.expiration
                    target.marketplaceEligible = ProductMarketplacePolicy.evaluateEntity(target).isPublishedInMarketplace
                    target.isSynced = false
                    database.productDao().update(target)

                    val log = MovementLogEntity(
                        type = "PRODUCT_UPDATED",
                        title = "Productos Unificados",
                        description = "Se sumó stock a ${target.nombre}. Cambio: $oldStock -> ${target.stock}",
                        value = "+${form.stock} uds",
                        colorHex = "#8E44AD",
                        iconRes = android.R.drawable.ic_menu_edit
                    )
                    database.movementLogDao().insert(log)
                    val sm = SyncManager(applicationContext)
                    sm.syncLogToCloud(log)
                    sm.syncProductToCloud(target)
                    if (editing != null && editing.id != target.id) {
                        editing.isDeleted = true
                        editing.isSynced = false
                        database.productDao().update(editing)
                        sm.deleteProductFromCloud(editing.id)
                    }
                    sm.scheduleOfflineSync()
                    true
                }.getOrDefault(false)
            }
            if (!ok) {
                Toast.makeText(this@AddProductActivity, tr(R.string.c_no_se_pudo_unificar), Toast.LENGTH_SHORT).show()
                return@launch
            }
            Toast.makeText(this@AddProductActivity, tr(R.string.c_productos_unificados), Toast.LENGTH_SHORT).show()
            if (andNext && editing == null) {
                savedInSessionCount++
                binding.tvSavedCounter.visibility = View.VISIBLE
                binding.tvSavedCounter.text = tr(R.string.c_guardado_agregados, savedInSessionCount)
                resetFormForNext()
            } else {
                finish()
            }
        }
    }

    private fun showDeleteConfirmation(p: ProductEntity) {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar_2))
            .setMessage(tr(R.string.c_borrar_2, p.nombre))
            .setPositiveButton(tr(R.string.c_si)) { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching {
                            p.isDeleted = true
                            p.isSynced = false
                            database.productDao().update(p)
                            val log = MovementLogEntity(
                                type = "PRODUCT_DELETED",
                                title = "Producto Eliminado",
                                description = p.nombre,
                                value = "ELIMINADO",
                                colorHex = "#E11D48",
                                iconRes = android.R.drawable.ic_menu_delete,
                                timestamp = System.currentTimeMillis()
                            )
                            database.movementLogDao().insert(log)
                            val sm = SyncManager(applicationContext)
                            sm.syncLogToCloud(log)
                            sm.deleteProductFromCloud(p.id)
                            sm.scheduleOfflineSync()
                        }
                    }
                    finish()
                }
            }
            .setNegativeButton(tr(R.string.c_no), null)
            .show()
    }

    // ---------------------------------------------------------------------
    // CÓDIGOS, PRECIOS, FECHAS
    // ---------------------------------------------------------------------

    private fun showExpirationDatePicker() {
        val cal = Calendar.getInstance()
        android.app.DatePickerDialog(this, { _, year, month, day ->
            cal.set(Calendar.YEAR, year)
            cal.set(Calendar.MONTH, month)
            cal.set(Calendar.DAY_OF_MONTH, day)
            binding.etProdExpiration.setText(SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(cal.time))
        }, cal.get(Calendar.YEAR), cal.get(Calendar.MONTH), cal.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun updateProfitPreview() {
        val venta = parseDecimal(binding.etProdVenta.text?.toString())
        val costo = parseDecimal(binding.etProdCosto.text?.toString())
        if (venta > 0 && costo > 0) {
            val ganancia = venta - costo
            val porcentaje = (ganancia / venta) * 100
            binding.cardProfitPreview.visibility = View.VISIBLE
            binding.tvProfitPreview.text = tr(R.string.c_ganancia_estimada, CurrencyManager.format(ganancia, this), String.format(Locale.getDefault(), "%.1f%%", porcentaje))
            if (ganancia < 0) {
                binding.cardProfitPreview.setCardBackgroundColor(ColorStateList.valueOf(getColor(R.color.red_700)))
                binding.tvProfitPreview.setTextColor(Color.WHITE)
            } else {
                binding.cardProfitPreview.setCardBackgroundColor(ColorStateList.valueOf(getColor(R.color.emerald_50)))
                binding.tvProfitPreview.setTextColor(getColor(R.color.emerald_600))
            }
        } else {
            binding.cardProfitPreview.visibility = View.GONE
        }
    }

    private fun refreshCodesUI() {
        binding.layoutCodesPreview.removeAllViews()
        binding.tvEmptyCodesHint.visibility = if (addedCodes.isEmpty()) View.VISIBLE else View.GONE
        addedCodes.toList().forEach { code ->
            val codeView = LayoutInflater.from(this).inflate(R.layout.item_code_preview, binding.layoutCodesPreview, false)
            codeView.findViewById<TextView>(R.id.tvCodeValue).text = code
            val ivBarcode = codeView.findViewById<ImageView>(R.id.ivCodeBarcode)
            try {
                val matrix = MultiFormatWriter().encode(code, BarcodeFormat.CODE_128, 600, 150)
                val bmp = Bitmap.createBitmap(matrix.width, matrix.height, Bitmap.Config.RGB_565)
                for (x in 0 until matrix.width) {
                    for (y in 0 until matrix.height) {
                        bmp.setPixel(x, y, if (matrix.get(x, y)) Color.BLACK else Color.WHITE)
                    }
                }
                ivBarcode.setImageBitmap(bmp)
            } catch (e: Exception) {
                ivBarcode.visibility = View.GONE
            }
            codeView.findViewById<View>(R.id.btnRemoveCode).setOnClickListener {
                addedCodes.remove(code)
                refreshCodesUI()
            }
            binding.layoutCodesPreview.addView(codeView)
        }
    }

    private fun validarYAgregarCodigo(code: String) {
        if (addedCodes.contains(code)) {
            Toast.makeText(this, tr(R.string.c_este_codigo_ya_esta_en_la), Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val owner = withContext(Dispatchers.IO) {
                runCatching {
                    database.productDao().allProducts.find { it.codigo.split(",").map { c -> c.trim() }.contains(code) }
                }.getOrNull()
            }
            if (owner != null && owner.id != (currentProduct?.id ?: "")) {
                AlertDialog.Builder(this@AddProductActivity)
                    .setTitle(tr(R.string.c_codigo_duplicado))
                    .setMessage(tr(R.string.c_este_codigo_ya_pertenece_al_producto, owner.nombre))
                    .setPositiveButton(tr(R.string.c_entendido), null)
                    .show()
                AppSounds.play(this@AddProductActivity, AppSounds.Sound.ERROR)
            } else {
                AppSounds.play(this@AddProductActivity, AppSounds.Sound.ESCANEO)
                addedCodes.add(code)
                refreshCodesUI()
            }
        }
    }

    private fun generarCodigoAutomatico() {
        lifecycleScope.launch {
            val next = withContext(Dispatchers.IO) {
                var max = 0
                runCatching { database.productDao().allProducts }.getOrDefault(emptyList()).forEach { p ->
                    p.codigo.split(",").forEach { part ->
                        val digits = part.trim().filter { it.isDigit() }
                        if (digits.isNotEmpty() && digits.length <= 10) {
                            digits.toIntOrNull()?.let { n -> if (n > max) max = n }
                        }
                    }
                }
                String.format(Locale.US, "775%010d", max + 1)
            }
            validarYAgregarCodigo(next)
        }
    }

    private fun parseDecimal(raw: String?): Double =
        raw?.trim()?.replace(",", ".")?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0

    private fun formatNumber(value: Double): String = CurrencyManager.formatNumber(value)
}
