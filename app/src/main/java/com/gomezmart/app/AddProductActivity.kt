package com.gomezmart.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.media.ToneGenerator
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.canhub.cropper.CropImageContract
import com.canhub.cropper.CropImageContractOptions
import com.canhub.cropper.CropImageOptions
import com.canhub.cropper.CropImageView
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
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.CurrencyManager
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
        val notifyFollowers: Boolean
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

    private var pendingCameraFile: File? = null
    private var pendingCameraUri: Uri? = null
    private var cropTargetIndex: Int = -1

    // ---------------------------------------------------------------------
    // LAUNCHERS
    // ---------------------------------------------------------------------

    private val requestCameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchCamera()
            else Toast.makeText(this, "Permiso de cámara necesario para tomar fotos", Toast.LENGTH_SHORT).show()
        }

    private val takePhotoLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        val uri = pendingCameraUri
        if (success && uri != null && pendingCameraFile?.exists() == true) {
            startCrop(uri, cropTargetIndex)
        } else {
            pendingCameraFile?.delete()
        }
    }

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) startCrop(uri, cropTargetIndex)
    }

    private val cropImageLauncher = registerForActivityResult(CropImageContract()) { result ->
        if (!result.isSuccessful) {
            if (result.error != null) {
                Toast.makeText(this, "No se pudo recortar la foto", Toast.LENGTH_SHORT).show()
            }
            return@registerForActivityResult
        }
        val output = result.uriContent ?: return@registerForActivityResult
        val target = cropTargetIndex
        lifecycleScope.launch {
            val path = withContext(Dispatchers.IO) { copyUriToProductFile(output, target) }
            if (path == null) {
                Toast.makeText(this@AddProductActivity, "No se pudo guardar la foto", Toast.LENGTH_SHORT).show()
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

        setupListeners()
        setupCategories()
        applyFormatToggle()
        applyMode(isMarketMode, fromUser = false)
        renderPhotoSlots()
        refreshCodesUI()

        val productId = intent.getStringExtra(EXTRA_PRODUCT_ID)
        if (productId != null) {
            binding.tvAddProductTitle.text = "Editar producto"
            binding.btnSaveAndNext.visibility = View.GONE
            loadProduct(productId)
        } else {
            binding.etProdNombre.requestFocus()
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
                Toast.makeText(this@AddProductActivity, "No se encontró el producto", Toast.LENGTH_SHORT).show()
                return@launch
            }
            currentProduct = p
            binding.etProdNombre.setText(p.nombre)
            binding.etProdDescripcion.setText(p.descripcion)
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
                binding.cbShowBatchCost.isChecked = true
                binding.etProdCosto.setText(formatNumber(p.precioCosto))
                hasDetails = true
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

        binding.cbShowBatchCost.setOnCheckedChangeListener { _, checked ->
            binding.layoutProdCostoContainer.visibility = if (checked) View.VISIBLE else View.GONE
            updateProfitPreview()
        }
        binding.btnInfoCosto.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("¿Qué es el costo?")
                .setMessage("Es lo que tú pagaste por el producto. El sistema lo usa para decirte cuánta ganancia real tienes.")
                .setPositiveButton("Entendido", null).show()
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
            GmsBarcodeScanning.getClient(this, options).startScan()
                .addOnSuccessListener { barcode -> barcode.rawValue?.let { validarYAgregarCodigo(it) } }
                .addOnFailureListener { Toast.makeText(this, "No se pudo abrir el escáner", Toast.LENGTH_SHORT).show() }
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

        binding.btnAiStudio.setOnClickListener { openAiStudio() }

        binding.btnConfirmAdd.setOnClickListener { saveProduct(andNext = false) }
        binding.btnSaveAndNext.setOnClickListener { saveProduct(andNext = true) }
    }

    private fun setMoreDetailsExpanded(expanded: Boolean) {
        binding.layoutMoreDetails.visibility = if (expanded) View.VISIBLE else View.GONE
        binding.tvMoreDetailsToggle.text = if (expanded) {
            "▾ Más detalles"
        } else {
            "▸ Más detalles (costo, código, ubicación, vencimiento…)"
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
    }

    private fun applyFormatToggle() {
        val targetId = if (cardFormat == CardFormat.LANDSCAPE_16_9) R.id.btnFormatLandscape else R.id.btnFormatSquare
        if (binding.toggleCardFormat.checkedButtonId != targetId) binding.toggleCardFormat.check(targetId)
    }

    private fun onFormatChanged(newFormat: CardFormat) {
        cardFormat = newFormat
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(PREF_LAST_FORMAT, newFormat.code).apply()
        renderPhotoSlots()
        if (photoSlots.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Formato ${newFormat.label}")
                .setMessage("Tus fotos se recortaron en otro formato. ¿Quieres recortar la portada ahora para que encaje en ${newFormat.code}? Las demás puedes recortarlas tocándolas.")
                .setPositiveButton("Recortar portada") { _, _ -> recropSlot(0) }
                .setNegativeButton("Después", null)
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
                tvPending.text = "⏳ Por subir"
                ProductCardVisualHelper.loadProductImage(iv, ProductCardVisualHelper.resolveModel(slot.path, slot.url))
                card.strokeColor = ContextCompat.getColor(this, if (index == 0) R.color.purple_600 else R.color.slate_200)
                card.strokeWidth = ((if (index == 0) 2f else 1f) * d).toInt()
                card.setOnClickListener { showSlotOptions(index) }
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
                        showImageSourceOptions()
                    } else {
                        Toast.makeText(this, "Primero agrega la foto anterior", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            container.addView(view)
        }
    }

    private fun showSlotOptions(index: Int) {
        if (index !in photoSlots.indices) return
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        actions.add("✂️ Volver a recortar" to { recropSlot(index) })
        actions.add("🔄 Reemplazar foto" to { cropTargetIndex = index; showImageSourceOptions() })
        if (index > 0) actions.add("★ Marcar como portada" to { moveSlot(index, 0) })
        if (index > 0) actions.add("◀ Mover a la izquierda" to { moveSlot(index, index - 1) })
        if (index < photoSlots.size - 1) actions.add("▶ Mover a la derecha" to { moveSlot(index, index + 1) })
        actions.add("🗑️ Eliminar" to { removeSlot(index) })

        AlertDialog.Builder(this)
            .setTitle(if (index == 0) "Portada" else "Foto ${index + 1}")
            .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions.getOrNull(which)?.second?.invoke() }
            .show()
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
                Toast.makeText(this@AddProductActivity, "No se pudo preparar la foto. Revisa tu conexión.", Toast.LENGTH_SHORT).show()
            } else {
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
                if (f.exists()) return FileProvider.getUriForFile(this, "$packageName.provider", f)
            }
            val remote = listOf(slot.url, path).firstOrNull { ProductMarketplacePolicy.isHttpUrl(it) } ?: return null
            val downloaded = Glide.with(applicationContext).downloadOnly().load(remote).submit().get()
            val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: cacheDir
            val temp = File(dir, "recrop_${System.currentTimeMillis()}.jpg")
            downloaded.copyTo(temp, overwrite = true)
            FileProvider.getUriForFile(this, "$packageName.provider", temp)
        } catch (e: Exception) {
            android.util.Log.w("AddProduct", "No se pudo resolver foto para recorte: ${e.message}")
            null
        }
    }

    private fun showImageSourceOptions() {
        AlertDialog.Builder(this)
            .setTitle("Agregar foto")
            .setItems(arrayOf("📸 Tomar foto", "🖼️ Elegir de galería")) { _, which ->
                if (which == 0) checkCameraPermissionAndLaunch() else pickImageLauncher.launch("image/*")
            }
            .show()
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
            val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: cacheDir
            val file = File(dir, "cam_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", file)
            pendingCameraFile = file
            pendingCameraUri = uri
            takePhotoLauncher.launch(uri)
        } catch (e: Exception) {
            Toast.makeText(this, "Error al abrir la cámara", Toast.LENGTH_SHORT).show()
        }
    }

    /** Recorte obligatorio con proporción fija al formato del producto. */
    private fun startCrop(uri: Uri, targetIndex: Int) {
        cropTargetIndex = targetIndex
        val format = cardFormat
        val options = CropImageOptions().apply {
            guidelines = CropImageView.Guidelines.ON
            cropShape = CropImageView.CropShape.RECTANGLE
            fixAspectRatio = true
            aspectRatioX = format.aspectX
            aspectRatioY = format.aspectY
            allowRotation = true
            allowFlipping = true
            activityTitle = "Recortar foto (${format.code})"
            outputRequestWidth = format.outputWidth
            outputRequestHeight = format.outputHeight
            outputRequestSizeOptions = CropImageView.RequestSizeOptions.RESIZE_EXACT
            outputCompressFormat = Bitmap.CompressFormat.JPEG
            outputCompressQuality = 90
            borderCornerThickness = 6f
            borderCornerLength = 20f
            borderCornerOffset = 20f
            showProgressBar = true
            activityMenuIconColor = Color.WHITE
            backgroundColor = Color.parseColor("#CC000000")
        }
        try {
            cropImageLauncher.launch(CropImageContractOptions(uri, options))
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudo abrir el editor de recorte", Toast.LENGTH_SHORT).show()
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
        val cover = photoSlots.firstOrNull()
        if (cover == null) {
            Toast.makeText(this, "Primero agrega una foto real del producto (portada)", Toast.LENGTH_SHORT).show()
            return
        }
        val name = binding.etProdNombre.text?.toString()?.trim().orEmpty()
        val category = binding.autoProdCategoria.text?.toString()?.trim().orEmpty()
        lifecycleScope.launch {
            val sourceFile = withContext(Dispatchers.IO) { resolveSlotToLocalFile(cover) }
            if (sourceFile == null) {
                Toast.makeText(this@AddProductActivity, "No se pudo preparar la foto base. Revisa tu conexión.", Toast.LENGTH_SHORT).show()
                return@launch
            }
            ProductAiPhotoStudioSheet.show(
                context = this@AddProductActivity,
                lifecycleScope = lifecycleScope,
                sourceFile = sourceFile,
                productName = name,
                category = category,
                format = cardFormat,
                onPhotosSelected = { paths -> applyAiPhotos(paths) },
                onUpgradeProRequested = { openPlans() }
            )
        }
    }

    private fun resolveSlotToLocalFile(slot: PhotoSlot): File? {
        return try {
            val path = slot.path.trim()
            if (path.isNotEmpty() && !path.startsWith("content://") && !ProductMarketplacePolicy.isHttpUrl(path)) {
                val f = File(path.removePrefix("file://"))
                if (f.exists()) return f
            }
            val dir = getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: cacheDir
            val temp = File(dir, "ai_src_${System.currentTimeMillis()}.jpg")
            if (path.startsWith("content://")) {
                contentResolver.openInputStream(Uri.parse(path))?.use { input ->
                    FileOutputStream(temp).use { input.copyTo(it) }
                } ?: return null
                return temp
            }
            val remote = listOf(slot.url, path).firstOrNull { ProductMarketplacePolicy.isHttpUrl(it) } ?: return null
            val downloaded = Glide.with(applicationContext).downloadOnly().load(remote).submit().get()
            downloaded.copyTo(temp, overwrite = true)
            temp
        } catch (e: Exception) {
            null
        }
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
        Toast.makeText(this, "✨ ${aiSlots.size} foto(s) IA agregadas", Toast.LENGTH_SHORT).show()
    }

    private fun openPlans() {
        try {
            if (billingManager == null) billingManager = BillingManager(this) { _, _ -> }
            BillingManager.showSubscriptionBottomSheet(this, billingManager)
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudieron abrir los planes", Toast.LENGTH_SHORT).show()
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
            publishToMarketplace = isMarketMode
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
        binding.tvReqSummary.text = if (r.meetsMarketplaceRequirements) {
            "🌐 Listo: aparecerá en el Mercado al guardar."
        } else {
            "${r.completedCount}/${r.totalRequiredCount} · Si guardas así quedará como 📦 Solo interno."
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
            binding.layoutProdNombre.error = "Escribe el nombre del producto"
            binding.etProdNombre.requestFocus()
            return null
        }
        val rawCat = binding.autoProdCategoria.text?.toString()?.trim().orEmpty()
        // En modo rápido la categoría por defecto es "General"; en Mercado se exige una real (requisito).
        val category = if (rawCat.isNotBlank()) rawCat else if (isMarketMode) "" else "General"
        val stock = binding.etProdStock.text?.toString()?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 1
        val sale = parseDecimal(binding.etProdVenta.text?.toString()).coerceAtLeast(0.0)
        val cost = if (binding.cbShowBatchCost.isChecked) parseDecimal(binding.etProdCosto.text?.toString()).coerceAtLeast(0.0) else 0.0
        val location = if (binding.cbShowLocation.isChecked) binding.etProdLocation.text?.toString()?.trim().orEmpty() else ""
        val desc = binding.etProdDescripcion.text?.toString()?.trim().orEmpty()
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
            notifyFollowers = isMarketMode && binding.cbNotifyFollowers.isChecked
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
                    .setTitle("Producto existente")
                    .setMessage("Ya tienes \"${existing.nombre}\". ¿Sumar el stock a ese producto?")
                    .setPositiveButton("Sí, unificar") { _, _ -> unificarProductos(existing, editing, form, andNext) }
                    .setNegativeButton("No", null)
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
                Toast.makeText(this@AddProductActivity, "No se pudo guardar el producto", Toast.LENGTH_LONG).show()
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
        }
        product.codigo = form.codes
        product.nombre = form.name
        product.categoria = form.category
        product.stock = form.stock
        product.precioCosto = form.cost
        product.precioVenta = form.sale
        product.location = form.location
        product.descripcion = form.description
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
                    "\"${product.nombre}\" quedó como 📦 Solo interno. Falta: ${missing.joinToString(", ")}",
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
                .setTitle("Guardado como 📦 Solo interno")
                .setMessage(
                    "Para que aparezca en el Mercado le falta:\n\n• " + missing.joinToString("\n• ") +
                        "\n\nCuando lo completes se publicará solo."
                )
                .setPositiveButton("Entendido") { _, _ -> finish() }
                .setNegativeButton("Completar ahora") { _, _ ->
                    currentProduct = product
                    binding.tvAddProductTitle.text = "Editar producto"
                    binding.btnSaveAndNext.visibility = View.GONE
                    binding.btnDeleteProduct.visibility = View.VISIBLE
                }
                .setCancelable(false)
                .show()
        } else {
            val msg = if (eligibility.isPublishedInMarketplace) "Producto guardado · 🌐 En Mercado" else "Producto guardado"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    /** Limpia nombre, precio, fotos y códigos; mantiene categoría y modo; foco en Nombre. */
    private fun resetFormForNext() {
        binding.etProdNombre.setText("")
        binding.etProdVenta.setText("")
        binding.etProdStock.setText("1")
        binding.etProdCosto.setText("")
        binding.etProdDescripcion.setText("")
        binding.etProdExpiration.setText("")
        binding.etProdLocation.setText("")
        addedCodes.clear()
        refreshCodesUI()
        photoSlots.clear()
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
                Toast.makeText(this@AddProductActivity, "No se pudo unificar", Toast.LENGTH_SHORT).show()
                return@launch
            }
            Toast.makeText(this@AddProductActivity, "Productos unificados", Toast.LENGTH_SHORT).show()
            if (andNext && editing == null) {
                savedInSessionCount++
                binding.tvSavedCounter.visibility = View.VISIBLE
                binding.tvSavedCounter.text = "✓ Guardado ($savedInSessionCount agregados)"
                resetFormForNext()
            } else {
                finish()
            }
        }
    }

    private fun showDeleteConfirmation(p: ProductEntity) {
        AlertDialog.Builder(this)
            .setTitle("Eliminar")
            .setMessage("¿Borrar ${p.nombre}?")
            .setPositiveButton("Sí") { _, _ ->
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
            .setNegativeButton("No", null)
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
        val costo = if (binding.cbShowBatchCost.isChecked) parseDecimal(binding.etProdCosto.text?.toString()) else 0.0
        if (venta > 0 && costo > 0) {
            val ganancia = venta - costo
            val porcentaje = (ganancia / venta) * 100
            binding.cardProfitPreview.visibility = View.VISIBLE
            binding.tvProfitPreview.text = "Ganancia estimada: ${CurrencyManager.format(ganancia, this)} (${String.format(Locale.getDefault(), "%.1f%%", porcentaje)})"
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
            Toast.makeText(this, "Este código ya está en la lista", Toast.LENGTH_SHORT).show()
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
                    .setTitle("Código duplicado")
                    .setMessage("Este código ya pertenece al producto:\n\n${owner.nombre}")
                    .setPositiveButton("Entendido", null)
                    .show()
                beep(error = true)
            } else {
                beep(error = false)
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

    private fun beep(error: Boolean) {
        try {
            val tg = ToneGenerator(android.media.AudioManager.STREAM_RING, 100)
            tg.startTone(if (error) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_BEEP, if (error) 400 else 150)
        } catch (_: Exception) {
        }
    }

    private fun parseDecimal(raw: String?): Double =
        raw?.trim()?.replace(",", ".")?.toDoubleOrNull()?.takeIf { it.isFinite() } ?: 0.0

    private fun formatNumber(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else String.format(Locale.US, "%.2f", value)
}
