package com.gomezmart.feature_hotel

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelExtraProductEntity
import com.gomezmart.app.databinding.ActivityHotelExtraProductsBinding
import com.gomezmart.app.databinding.BottomSheetAddHotelExtraProductBinding
import com.gomezmart.app.databinding.ItemHotelExtraProductBinding
import com.gomezmart.app.dialog.HotelExtraSaleSheet
import com.gomezmart.app.dialog.ProductAiPhotoStudioSheet
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductMarketplacePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import java.util.UUID
import com.gomezmart.app.util.tr

class HotelExtraProductsActivity : BaseActivity() {

    companion object {
        const val EXTRA_PREFILL_BARCODE = "extra_prefill_barcode"
    }

    private lateinit var binding: ActivityHotelExtraProductsBinding
    private val database by lazy { AppDatabase.getDatabase(this) }
    private lateinit var adapter: HotelExtraProductsAdapter

    private var allProducts: List<HotelExtraProductEntity> = emptyList()
    private var searchQuery: String = ""

    // Gestión de fotos para el BottomSheet activo
    private var pendingCameraFile: File? = null
    private var activePhotoReadyCallback: ((File) -> Unit)? = null

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchCameraInternal()
        } else {
            Toast.makeText(this, tr(R.string.c_necesitas_permiso_de_camara_para_tomar), Toast.LENGTH_SHORT).show()
        }
    }

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success ->
        val file = pendingCameraFile
        if (success && file != null && file.exists() && file.length() > 0L) {
            lifecycleScope.launch {
                val optimized = withContext(Dispatchers.IO) { optimizeImageFile(file) }
                activePhotoReadyCallback?.invoke(optimized)
            }
        } else {
            file?.delete()
        }
    }

    private val pickGalleryLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val savedFile = withContext(Dispatchers.IO) { copyUriToLocalFile(uri) }
            if (savedFile != null) {
                activePhotoReadyCallback?.invoke(savedFile)
            } else {
                Toast.makeText(this@HotelExtraProductsActivity, tr(R.string.c_no_se_pudo_cargar_la_imagen), Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityHotelExtraProductsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.appBarExtraProducts, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.rvExtraProducts, applyTop = false, applyBottom = true)
        applyWindowInsetsMargins(binding.fabAddExtraProduct, applyTop = false, applyBottom = true)

        setupToolbar()
        setupList()
        setupActions()
        observeProducts()

        val prefillCode = intent.getStringExtra(EXTRA_PREFILL_BARCODE)?.trim().orEmpty()
        if (prefillCode.isNotEmpty()) {
            binding.root.post {
                showProductSheet(existing = null, prefillBarcode = prefillCode)
            }
        }
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbarExtraProducts)
        binding.toolbarExtraProducts.setNavigationOnClickListener { finish() }
    }

    private fun setupList() {
        adapter = HotelExtraProductsAdapter(
            onEdit = { item -> showProductSheet(existing = item) },
            onRestock = { item -> showRestockDialog(item) },
            onQuickSell = { item ->
                HotelExtraSaleSheet.showChargeSheet(
                    context = this,
                    lifecycleScope = lifecycleScope,
                    preselectedProduct = item,
                    onOpenAddProductWithCode = { code -> showProductSheet(existing = null, prefillBarcode = code) }
                )
            }
        )
        binding.rvExtraProducts.layoutManager = LinearLayoutManager(this)
        binding.rvExtraProducts.adapter = adapter
    }

    private fun setupActions() {
        binding.fabAddExtraProduct.setOnClickListener { showProductSheet(existing = null) }
        binding.btnEmptyAddExtra.setOnClickListener { showProductSheet(existing = null) }

        binding.btnScanQrSellHeader.setOnClickListener {
            HotelExtraSaleSheet.startQuickScanAndSell(
                context = this,
                lifecycleScope = lifecycleScope,
                onOpenAddProductWithCode = { code -> showProductSheet(existing = null, prefillBarcode = code) }
            )
        }

        binding.etSearchExtras.doAfterTextChanged { editable ->
            searchQuery = editable?.toString()?.trim().orEmpty()
            applyFilter()
        }
    }

    private fun observeProducts() {
        lifecycleScope.launch {
            database.hotelDao().getAllExtraProducts().collectLatest { list ->
                allProducts = list
                val totalItems = list.size
                val unitsInStock = list.filter { it.trackStock }.sumOf { it.stock.coerceAtLeast(0) }
                val lowStockCount = list.count { it.trackStock && it.stock <= 3 }

                binding.tvExtrasCountTotal.text = totalItems.toString()
                binding.tvExtrasUnitsInStock.text = unitsInStock.toString()
                binding.tvExtrasLowStock.text = lowStockCount.toString()

                applyFilter()
            }
        }
    }

    private fun applyFilter() {
        val q = searchQuery.lowercase(Locale.getDefault())
        val filtered = if (q.isEmpty()) {
            allProducts
        } else {
            allProducts.filter { item ->
                item.name.lowercase(Locale.getDefault()).contains(q) ||
                    item.description.lowercase(Locale.getDefault()).contains(q) ||
                    item.barcode.lowercase(Locale.getDefault()).contains(q)
            }
        }
        adapter.submitList(filtered)
        val isEmpty = allProducts.isEmpty()
        binding.layoutEmptyExtras.isVisible = isEmpty
        binding.rvExtraProducts.isVisible = !isEmpty
    }

    private fun showRestockDialog(product: HotelExtraProductEntity) {
        val density = resources.displayMetrics.density
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val hPad = (20 * density).toInt()
            val vPad = (12 * density).toInt()
            setPadding(hPad, vPad, hPad, 0)
        }

        val etAdd = EditText(this).apply {
            hint = tr(R.string.c_cantidad_a_sumar_ej_10)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText("10")
            setSelection(text.length)
        }

        val quickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (10 * density).toInt() }
        }

        listOf(5, 10, 24).forEach { amount ->
            val chipBtn = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "+$amount"
                textSize = 12f
                insetTop = 0
                insetBottom = 0
                minimumHeight = 0
                minHeight = (36 * density).toInt()
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = (6 * density).toInt()
                }
                setOnClickListener {
                    etAdd.setText(amount.toString())
                    etAdd.setSelection(etAdd.text.length)
                }
            }
            quickRow.addView(chipBtn)
        }

        container.addView(quickRow)
        container.addView(etAdd)

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_reponer_stock, product.name))
            .setMessage(tr(R.string.c_stock_actual_und, product.stock))
            .setView(container)
            .setPositiveButton(tr(R.string.c_sumar_al_stock_2)) { _, _ ->
                val delta = etAdd.text.toString().trim().toIntOrNull() ?: 0
                if (delta <= 0) {
                    Toast.makeText(this, tr(R.string.c_ingresa_una_cantidad_mayor_a_0), Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    val updated = product.copy(
                        stock = product.stock + delta,
                        updatedAt = System.currentTimeMillis(),
                        isSynced = false
                    )
                    withContext(Dispatchers.IO) {
                        database.hotelDao().updateExtraProduct(updated)
                        SyncManager(applicationContext).syncHotelExtraProductToCloud(updated)
                    }
                    Toast.makeText(
                        this@HotelExtraProductsActivity,
                        tr(R.string.c_stock_actualizado_und, updated.stock),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun showProductSheet(
        existing: HotelExtraProductEntity? = null,
        prefillBarcode: String = ""
    ) {
        val dialog = BottomSheetDialog(this)
        val sheetBinding = BottomSheetAddHotelExtraProductBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)

        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<FrameLayout>(com.google.android.material.R.id.design_bottom_sheet)
            bottomSheet?.setBackgroundColor(Color.TRANSPARENT)
            bottomSheet?.let { bs ->
                val behavior = BottomSheetBehavior.from(bs)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }

        val initialBottomPad = sheetBinding.contentAddExtraSheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(sheetBinding.contentAddExtraSheet) { v, insets ->
            val navBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            val bottom = maxOf(navBars.bottom, ime.bottom)
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, initialBottomPad + bottom)
            insets
        }

        val symbol = CurrencyManager.getSymbol(this)
        sheetBinding.tilExtraPrice.hint = tr(R.string.c_precio, symbol)

        val editingProductId = existing?.id
        var nameDuplicateJob: Job? = null
        var barcodeDuplicateJob: Job? = null

        fun triggerNameDuplicateCheck(rawName: String, fromAi: Boolean, debounceMs: Long = 250L) {
            nameDuplicateJob?.cancel()
            val normalized = rawName.trim().lowercase(Locale.getDefault())
            if (normalized.isEmpty()) {
                sheetBinding.tvExtraDuplicateNameHint.isVisible = false
                return
            }
            nameDuplicateJob = lifecycleScope.launch {
                if (debounceMs > 0L) delay(debounceMs)
                val duplicate = withContext(Dispatchers.IO) {
                    database.hotelDao().getAllExtraProductsOnce().firstOrNull { item ->
                        !item.isDeleted &&
                            item.id != editingProductId &&
                            item.name.trim().lowercase(Locale.getDefault()) == normalized
                    }
                }
                if (!dialog.isShowing) return@launch
                if (duplicate != null) {
                    sheetBinding.tvExtraDuplicateNameHint.text = if (fromAi) {
                        "⚠️ Nexi detectó que ya existe un producto extra con este nombre: ${duplicate.name}"
                    } else {
                        "⚠️ Ya existe un producto extra con este nombre: ${duplicate.name}"
                    }
                    sheetBinding.tvExtraDuplicateNameHint.isVisible = true
                } else {
                    sheetBinding.tvExtraDuplicateNameHint.isVisible = false
                }
            }
        }

        fun triggerBarcodeDuplicateCheck(rawBarcode: String, debounceMs: Long = 250L) {
            barcodeDuplicateJob?.cancel()
            val normalized = rawBarcode.trim().lowercase(Locale.getDefault())
            if (normalized.isEmpty()) {
                sheetBinding.tvExtraDuplicateBarcodeHint.isVisible = false
                sheetBinding.tilExtraBarcode.error = null
                return
            }
            barcodeDuplicateJob = lifecycleScope.launch {
                if (debounceMs > 0L) delay(debounceMs)
                val duplicate = withContext(Dispatchers.IO) {
                    database.hotelDao().getAllExtraProductsOnce().firstOrNull { item ->
                        !item.isDeleted &&
                            item.id != editingProductId &&
                            item.barcode.trim().isNotEmpty() &&
                            item.barcode.trim().lowercase(Locale.getDefault()) == normalized
                    }
                }
                if (!dialog.isShowing) return@launch
                if (duplicate != null) {
                    sheetBinding.tvExtraDuplicateBarcodeHint.text = tr(R.string.c_este_codigo_ya_pertenece_a, duplicate.name)
                    sheetBinding.tvExtraDuplicateBarcodeHint.isVisible = true
                } else {
                    sheetBinding.tvExtraDuplicateBarcodeHint.isVisible = false
                    sheetBinding.tilExtraBarcode.error = null
                }
            }
        }

        var currentPhotoPath: String = existing?.photoPath.orEmpty()
        var currentPhotoUrl: String = existing?.photoUrl.orEmpty()

        fun refreshPhotoPreview() {
            val localFile = currentPhotoPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
            val source: Any? = localFile ?: currentPhotoUrl.takeIf { it.isNotBlank() }
            if (source != null) {
                sheetBinding.ivAddExtraPhotoPreview.isVisible = true
                sheetBinding.layoutAddExtraPhotoPlaceholder.isVisible = false
                Glide.with(this)
                    .load(source)
                    .centerCrop()
                    .into(sheetBinding.ivAddExtraPhotoPreview)
            } else {
                sheetBinding.ivAddExtraPhotoPreview.isVisible = false
                sheetBinding.layoutAddExtraPhotoPlaceholder.isVisible = true
            }
        }

        fun launchAiStudioWithFile(referenceFile: File) {
            ProductAiPhotoStudioSheet.show(
                context = this,
                lifecycleScope = lifecycleScope,
                sourceFiles = listOf(referenceFile),
                productName = sheetBinding.etExtraName.text?.toString()?.trim().orEmpty(),
                category = "Tienda de Hotel / Minibar",
                format = ProductMarketplacePolicy.CardFormat.SQUARE_1_1,
                mode = ProductAiPhotoStudioSheet.StudioMode.STUDY_AND_CREATE_IMAGE,
                onPhotosSelected = { selectedPaths ->
                    val chosen = selectedPaths.firstOrNull()?.takeIf { it.isNotBlank() }
                    if (chosen != null) {
                        val destFile = copyFileToHotelExtrasDir(File(chosen))
                        currentPhotoPath = destFile?.absolutePath ?: chosen
                        currentPhotoUrl = ""
                        refreshPhotoPreview()
                    }
                },
                onProductInfo = { info ->
                    var aiFilledName = false
                    if (sheetBinding.etExtraName.text.isNullOrBlank() && info.productName.isNotBlank()) {
                        sheetBinding.etExtraName.setText(info.productName)
                        aiFilledName = true
                    }
                    if (info.description.isNotBlank()) {
                        sheetBinding.etExtraDescription.setText(info.description)
                    }
                    if (sheetBinding.etExtraPrice.text.isNullOrBlank() && info.hasPrice) {
                        sheetBinding.etExtraPrice.setText(String.format(Locale.US, "%.2f", info.priceSuggestedPen))
                    }
                    val candidateName = if (aiFilledName) {
                        info.productName
                    } else {
                        sheetBinding.etExtraName.text?.toString().orEmpty()
                    }
                    if (candidateName.isNotBlank()) {
                        triggerNameDuplicateCheck(candidateName, fromAi = true, debounceMs = 0L)
                    }
                },
                onUpgradeProRequested = {
                    BillingManager.showSubscriptionBottomSheet(this, null)
                }
            )
        }

        if (existing != null) {
            sheetBinding.tvAddExtraTitle.text = tr(R.string.c_editar_producto_adicional)
            sheetBinding.btnSaveExtraProduct.text = tr(R.string.c_guardar_cambios)
            sheetBinding.btnDeleteExtraProduct.isVisible = true
            sheetBinding.etExtraName.setText(existing.name)
            sheetBinding.etExtraPrice.setText(String.format(Locale.US, "%.2f", existing.price))
            sheetBinding.etExtraStock.setText(existing.stock.toString())
            sheetBinding.swTrackExtraStock.isChecked = existing.trackStock
            sheetBinding.etExtraBarcode.setText(existing.barcode)
            sheetBinding.etExtraDescription.setText(existing.description)
        } else {
            sheetBinding.tvAddExtraTitle.text = tr(R.string.c_nuevo_producto_adicional)
            sheetBinding.btnSaveExtraProduct.text = tr(R.string.c_guardar_producto)
            sheetBinding.btnDeleteExtraProduct.isVisible = false
            if (prefillBarcode.isNotBlank()) {
                sheetBinding.etExtraBarcode.setText(prefillBarcode)
            }
        }

        sheetBinding.etExtraName.doAfterTextChanged { editable ->
            sheetBinding.tilExtraName.error = null
            triggerNameDuplicateCheck(editable?.toString().orEmpty(), fromAi = false)
        }

        sheetBinding.etExtraBarcode.doAfterTextChanged { editable ->
            sheetBinding.tilExtraBarcode.error = null
            triggerBarcodeDuplicateCheck(editable?.toString().orEmpty())
        }

        fun updateStockFieldEnabled() {
            val enabled = sheetBinding.swTrackExtraStock.isChecked
            sheetBinding.tilExtraStock.isEnabled = enabled
            sheetBinding.tilExtraStock.alpha = if (enabled) 1f else 0.45f
        }
        updateStockFieldEnabled()
        sheetBinding.swTrackExtraStock.setOnCheckedChangeListener { _, _ -> updateStockFieldEnabled() }

        refreshPhotoPreview()

        sheetBinding.btnCloseAddExtra.setOnClickListener { dialog.dismiss() }

        fun requestCameraForSheet(openAiAfter: Boolean) {
            activePhotoReadyCallback = { file ->
                currentPhotoPath = file.absolutePath
                currentPhotoUrl = ""
                refreshPhotoPreview()
                if (openAiAfter) {
                    launchAiStudioWithFile(file)
                }
            }
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                launchCameraInternal()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        }

        fun requestGalleryForSheet(openAiAfter: Boolean) {
            activePhotoReadyCallback = { file ->
                currentPhotoPath = file.absolutePath
                currentPhotoUrl = ""
                refreshPhotoPreview()
                if (openAiAfter) {
                    launchAiStudioWithFile(file)
                }
            }
            pickGalleryLauncher.launch("image/*")
        }

        sheetBinding.btnExtraPhotoCamera.setOnClickListener { requestCameraForSheet(openAiAfter = false) }
        sheetBinding.btnExtraPhotoGallery.setOnClickListener { requestGalleryForSheet(openAiAfter = false) }
        sheetBinding.cardAddExtraPhoto.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_foto_del_producto))
                .setItems(arrayOf("📷 Tomar foto", "🖼️ Elegir de galería", "✨ Crear foto y datos con IA")) { _, which ->
                    when (which) {
                        0 -> requestCameraForSheet(openAiAfter = false)
                        1 -> requestGalleryForSheet(openAiAfter = false)
                        2 -> sheetBinding.btnExtraPhotoAiStudio.performClick()
                    }
                }
                .show()
        }

        sheetBinding.btnExtraPhotoAiStudio.setOnClickListener {
            val existingLocal = currentPhotoPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
            if (existingLocal != null) {
                launchAiStudioWithFile(existingLocal)
            } else {
                AlertDialog.Builder(this)
                    .setTitle(tr(R.string.c_foto_de_referencia_para_la_ia))
                    .setMessage(tr(R.string.c_toma_o_elige_una_foto_rapida))
                    .setPositiveButton(tr(R.string.c_tomar_foto)) { _, _ -> requestCameraForSheet(openAiAfter = true) }
                    .setNeutralButton(tr(R.string.c_galeria)) { _, _ -> requestGalleryForSheet(openAiAfter = true) }
                    .setNegativeButton(tr(R.string.c_cancelar), null)
                    .show()
            }
        }

        sheetBinding.btnScanExtraBarcode.setOnClickListener {
            val options = GmsBarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_ALL_FORMATS)
                .build()
            GmsBarcodeScanning.getClient(this, options)
                .startScan()
                .addOnSuccessListener { barcode ->
                    val raw = barcode.rawValue?.trim().orEmpty()
                    if (raw.isNotEmpty()) {
                        sheetBinding.etExtraBarcode.setText(raw)
                        triggerBarcodeDuplicateCheck(raw, debounceMs = 0L)
                    }
                }
                .addOnFailureListener {
                    Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_el_escaner), Toast.LENGTH_SHORT).show()
                }
        }

        sheetBinding.btnDeleteExtraProduct.setOnClickListener {
            val target = existing ?: return@setOnClickListener
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_eliminar_producto))
                .setMessage(tr(R.string.c_seguro_que_deseas_eliminar_de_la, target.name))
                .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                    lifecycleScope.launch {
                        val deleted = target.copy(
                            isDeleted = true,
                            isSynced = false,
                            updatedAt = System.currentTimeMillis()
                        )
                        withContext(Dispatchers.IO) {
                            database.hotelDao().updateExtraProduct(deleted)
                            SyncManager(applicationContext).syncHotelExtraProductToCloud(deleted)
                        }
                        dialog.dismiss()
                        Toast.makeText(this@HotelExtraProductsActivity, tr(R.string.c_producto_eliminado), Toast.LENGTH_SHORT).show()
                    }
                }
                .setNegativeButton(tr(R.string.c_cancelar), null)
                .show()
        }

        sheetBinding.btnSaveExtraProduct.setOnClickListener {
            val name = sheetBinding.etExtraName.text?.toString()?.trim().orEmpty()
            val price = sheetBinding.etExtraPrice.text?.toString()?.trim()?.replace(",", ".")?.toDoubleOrNull() ?: 0.0
            val trackStock = sheetBinding.swTrackExtraStock.isChecked
            val stock = if (trackStock) {
                (sheetBinding.etExtraStock.text?.toString()?.trim()?.toIntOrNull() ?: 0).coerceAtLeast(0)
            } else {
                0
            }
            val barcode = sheetBinding.etExtraBarcode.text?.toString()?.trim().orEmpty()
            val description = sheetBinding.etExtraDescription.text?.toString()?.trim().orEmpty()

            if (name.isEmpty()) {
                sheetBinding.tilExtraName.error = tr(R.string.c_ingresa_el_nombre_del_producto)
                return@setOnClickListener
            }
            sheetBinding.tilExtraName.error = null

            if (price <= 0.0) {
                sheetBinding.tilExtraPrice.error = tr(R.string.c_ingresa_un_precio_valido)
                return@setOnClickListener
            }
            sheetBinding.tilExtraPrice.error = null

            sheetBinding.btnSaveExtraProduct.isEnabled = false
            lifecycleScope.launch {
                if (barcode.isNotEmpty()) {
                    val normalizedCode = barcode.lowercase(Locale.getDefault())
                    val barcodeOwner = withContext(Dispatchers.IO) {
                        database.hotelDao().getAllExtraProductsOnce().firstOrNull { item ->
                            !item.isDeleted &&
                                item.id != editingProductId &&
                                item.barcode.trim().isNotEmpty() &&
                                item.barcode.trim().lowercase(Locale.getDefault()) == normalizedCode
                        }
                    }
                    if (barcodeOwner != null) {
                        val msg = "Este código ya pertenece a: ${barcodeOwner.name}"
                        sheetBinding.tilExtraBarcode.error = msg
                        sheetBinding.tvExtraDuplicateBarcodeHint.text = "⚠️ $msg"
                        sheetBinding.tvExtraDuplicateBarcodeHint.isVisible = true
                        sheetBinding.btnSaveExtraProduct.isEnabled = true
                        return@launch
                    }
                }
                sheetBinding.tilExtraBarcode.error = null

                val now = System.currentTimeMillis()
                val entity = if (existing != null) {
                    existing.copy(
                        name = name,
                        description = description,
                        price = price,
                        stock = stock,
                        trackStock = trackStock,
                        barcode = barcode,
                        photoPath = currentPhotoPath,
                        photoUrl = currentPhotoUrl,
                        updatedAt = now,
                        isSynced = false,
                        isDeleted = false
                    )
                } else {
                    HotelExtraProductEntity(
                        name = name,
                        description = description,
                        price = price,
                        stock = stock,
                        trackStock = trackStock,
                        barcode = barcode,
                        photoPath = currentPhotoPath,
                        photoUrl = currentPhotoUrl,
                        updatedAt = now,
                        isSynced = false,
                        isDeleted = false
                    )
                }
                withContext(Dispatchers.IO) {
                    database.hotelDao().insertExtraProduct(entity)
                    SyncManager(applicationContext).syncHotelExtraProductToCloud(entity)
                }
                dialog.dismiss()
                Toast.makeText(
                    this@HotelExtraProductsActivity,
                    if (existing != null) "Producto actualizado" else "Producto guardado",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }

        dialog.setOnDismissListener {
            nameDuplicateJob?.cancel()
            barcodeDuplicateJob?.cancel()
            activePhotoReadyCallback = null
        }

        dialog.show()
        ViewCompat.requestApplyInsets(sheetBinding.contentAddExtraSheet)

        if (existing == null && prefillBarcode.isNotBlank()) {
            triggerBarcodeDuplicateCheck(prefillBarcode, debounceMs = 0L)
        }
    }

    private fun getHotelExtrasDir(): File {
        val dir = File(filesDir, "hotel_extras")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun launchCameraInternal() {
        val photoFile = File(getHotelExtrasDir(), "extra_${UUID.randomUUID()}.jpg")
        pendingCameraFile = photoFile
        val uri = FileProvider.getUriForFile(this, "${packageName}.provider", photoFile)
        takePictureLauncher.launch(uri)
    }

    private fun copyUriToLocalFile(uri: Uri): File? {
        return try {
            val dest = File(getHotelExtrasDir(), "extra_${UUID.randomUUID()}.jpg")
            contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
            if (dest.exists() && dest.length() > 0L) optimizeImageFile(dest) else null
        } catch (_: Exception) {
            null
        }
    }

    private fun copyFileToHotelExtrasDir(source: File): File? {
        if (!source.exists()) return null
        return try {
            val dest = File(getHotelExtrasDir(), "extra_ai_${UUID.randomUUID()}.jpg")
            source.copyTo(dest, overwrite = true)
            dest
        } catch (_: Exception) {
            null
        }
    }

    private fun optimizeImageFile(file: File): File {
        return try {
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, opts)
            val maxDim = 1024
            var sample = 1
            while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bitmap = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return file
            FileOutputStream(file).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            }
            bitmap.recycle()
            file
        } catch (_: Exception) {
            file
        }
    }

    private class HotelExtraProductsAdapter(
        private val onEdit: (HotelExtraProductEntity) -> Unit,
        private val onRestock: (HotelExtraProductEntity) -> Unit,
        private val onQuickSell: (HotelExtraProductEntity) -> Unit
    ) : ListAdapter<HotelExtraProductEntity, HotelExtraProductsAdapter.VH>(DIFF) {

        companion object {
            private val DIFF = object : DiffUtil.ItemCallback<HotelExtraProductEntity>() {
                override fun areItemsTheSame(oldItem: HotelExtraProductEntity, newItem: HotelExtraProductEntity) =
                    oldItem.id == newItem.id

                override fun areContentsTheSame(oldItem: HotelExtraProductEntity, newItem: HotelExtraProductEntity) =
                    oldItem == newItem
            }
        }

        inner class VH(val b: ItemHotelExtraProductBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemHotelExtraProductBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return VH(b)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = getItem(position)
            val ctx = holder.itemView.context

            holder.b.tvExtraItemName.text = item.name
            holder.b.tvExtraItemPrice.text = CurrencyManager.format(item.price, ctx)

            if (item.description.isNotBlank()) {
                holder.b.tvExtraItemDesc.isVisible = true
                holder.b.tvExtraItemDesc.text = item.description
            } else {
                holder.b.tvExtraItemDesc.isVisible = false
            }

            if (item.trackStock) {
                holder.b.btnExtraRestock.isVisible = true
                holder.b.tvExtraItemStockBadge.text = if (item.stock > 0) "Stock: ${item.stock}" else "Agotado"
                val color = when {
                    item.stock <= 0 -> ContextCompat.getColor(ctx, R.color.red_600)
                    item.stock <= 3 -> ContextCompat.getColor(ctx, R.color.orange_700)
                    else -> ContextCompat.getColor(ctx, R.color.emerald_700)
                }
                holder.b.tvExtraItemStockBadge.setTextColor(color)
            } else {
                holder.b.btnExtraRestock.isVisible = false
                holder.b.tvExtraItemStockBadge.text = tr(R.string.c_sin_limite)
                holder.b.tvExtraItemStockBadge.setTextColor(ContextCompat.getColor(ctx, R.color.slate_600))
            }

            holder.b.tvExtraItemBarcodeBadge.isVisible = item.barcode.isNotBlank()

            val localFile = item.photoPath.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
            val imageSource: Any? = localFile ?: item.photoUrl.takeIf { it.isNotBlank() }
            if (imageSource != null) {
                holder.b.ivExtraItemPhoto.isVisible = true
                holder.b.tvExtraItemEmoji.isVisible = false
                Glide.with(ctx)
                    .load(imageSource)
                    .centerCrop()
                    .into(holder.b.ivExtraItemPhoto)
            } else {
                holder.b.ivExtraItemPhoto.isVisible = false
                holder.b.tvExtraItemEmoji.isVisible = true
            }

            holder.b.root.setOnClickListener { onEdit(item) }
            holder.b.btnExtraItemEdit.setOnClickListener { onEdit(item) }
            holder.b.btnExtraRestock.setOnClickListener { onRestock(item) }
            holder.b.btnExtraQuickSell.setOnClickListener { onQuickSell(item) }
        }
    }
}
