package com.gomezmart.app.pos

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DividerItemDecoration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.databinding.ItemPosQuickSuggestionBinding
import com.gomezmart.app.databinding.SheetPosQuickSaleBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.ProductCardVisualHelper
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.max
import com.gomezmart.app.util.tr

interface PosQuickSaleSheetHost {
    fun getUnregisteredSuggestions(): List<UnregisteredProductSuggestion>
    fun onQuickSaleAdded(
        name: String,
        unitPrice: Double,
        quantity: Int,
        photoPath: String?,
        openCheckoutImmediately: Boolean
    )
}

class PosQuickSaleSheet : BottomSheetDialogFragment() {

    private var _binding: SheetPosQuickSaleBinding? = null
    private val binding get() = _binding!!

    private var quantity: Int = 1
    private var selectedPhotoPath: String? = null
    private var pendingCameraFile: File? = null
    private var allSuggestions: List<UnregisteredProductSuggestion> = emptyList()
    private var suppressSuggestionsOnce: Boolean = false
    private lateinit var suggestionsAdapter: SuggestionsAdapter

    private val host: PosQuickSaleSheetHost?
        get() = activity as? PosQuickSaleSheetHost

    private val pickGalleryLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            savePickedUri(uri)
        }
    }

    private val requestCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted: Boolean ->
        if (granted) {
            launchCameraCapture()
        } else {
            Toast.makeText(
                requireContext(),
                tr(com.gomezmart.app.R.string.c_permiso_de_camara_necesario_para_tomar),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private val takePictureLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { success: Boolean ->
        val file = pendingCameraFile
        pendingCameraFile = null
        if (success && file != null && file.exists() && file.length() > 0L) {
            savePickedUri(Uri.fromFile(file))
        } else {
            file?.delete()
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = SheetPosQuickSaleBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }

        // Edge-to-edge: sumar navigationBars / IME al padding inferior base
        val baseBottom = binding.rootQuickSaleSheet.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(binding.rootQuickSaleSheet) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val imeBottom = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottom + max(navBottom, imeBottom))
            insets
        }
        ViewCompat.requestApplyInsets(binding.rootQuickSaleSheet)

        val ctx = requireContext()
        val sym = CurrencyManager.getCurrency(ctx).symbol
        binding.tilQuickSalePrice.prefixText = "$sym "

        allSuggestions = host?.getUnregisteredSuggestions().orEmpty()
        setupSuggestionsList()
        setupListeners()
        renderPhotoSlot()
        updateSuggestions("")
        updatePreview()

        // Enfocar el campo de nombre al abrir
        binding.etQuickSaleName.postDelayed({
            if (_binding == null || !isAdded) return@postDelayed
            binding.etQuickSaleName.requestFocus()
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(binding.etQuickSaleName, InputMethodManager.SHOW_IMPLICIT)
        }, 120L)
    }

    private fun setupSuggestionsList() {
        suggestionsAdapter = SuggestionsAdapter { suggestion ->
            suppressSuggestionsOnce = true
            binding.etQuickSaleName.setText(suggestion.name)
            binding.etQuickSaleName.setSelection(suggestion.name.length)

            val priceText = if (suggestion.lastPrice % 1.0 == 0.0) {
                suggestion.lastPrice.toInt().toString()
            } else {
                String.format(Locale.US, "%.2f", suggestion.lastPrice)
            }
            binding.etQuickSalePrice.setText(priceText)
            binding.etQuickSalePrice.setSelection(priceText.length)
            binding.cardQuickSuggestions.visibility = View.GONE

            // Cargar foto guardada si existe; si no tiene, mostrar "Producto sin foto · Agregar foto"
            selectedPhotoPath = PosUnregisteredPhotoStore.getPhotoPath(requireContext(), suggestion.name)
            renderPhotoSlot()
            updatePreview()
        }
        binding.rvQuickSuggestions.layoutManager = LinearLayoutManager(requireContext())
        binding.rvQuickSuggestions.adapter = suggestionsAdapter
        binding.rvQuickSuggestions.addItemDecoration(
            DividerItemDecoration(requireContext(), DividerItemDecoration.VERTICAL)
        )
    }

    private fun setupListeners() {
        binding.cardQuickPhotoSlot.setOnClickListener {
            if (selectedPhotoPath == null) showPhotoSourceChooser()
        }
        binding.btnQuickAddPhoto.setOnClickListener { showPhotoSourceChooser() }
        binding.btnQuickChangePhoto.setOnClickListener { showPhotoSourceChooser() }
        binding.btnQuickRemovePhoto.setOnClickListener {
            selectedPhotoPath = null
            renderPhotoSlot()
        }

        binding.etQuickSaleName.addTextChangedListener { editable ->
            if (suppressSuggestionsOnce) {
                suppressSuggestionsOnce = false
                return@addTextChangedListener
            }
            updateSuggestions(editable?.toString().orEmpty())
        }

        binding.etQuickSalePrice.addTextChangedListener {
            updatePreview()
        }

        binding.btnQuickQtyPlus.setOnClickListener {
            if (parsePrice() <= 0.0) return@setOnClickListener
            quantity++
            updatePreview()
        }

        binding.btnQuickQtyMinus.setOnClickListener {
            if (parsePrice() <= 0.0 || quantity <= 1) return@setOnClickListener
            quantity--
            updatePreview()
        }

        binding.btnQuickAddToCart.setOnClickListener { submit(openCheckout = false) }
        binding.btnQuickAddAndPay.setOnClickListener { submit(openCheckout = true) }
    }

    private fun showPhotoSourceChooser() {
        val ctx = requireContext()
        val options = arrayOf(tr(com.gomezmart.app.R.string.c_tomar_foto_con_camara_2), tr(com.gomezmart.app.R.string.c_elegir_de_la_galeria))
        AlertDialog.Builder(ctx)
            .setTitle(tr(com.gomezmart.app.R.string.c_agregar_foto_del_producto))
            .setItems(options) { _, which ->
                when (which) {
                    0 -> launchCameraCapture()
                    1 -> pickGalleryLauncher.launch("image/*")
                }
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
            .show()
    }

    private fun launchCameraCapture() {
        val ctx = requireContext()
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        try {
            val tmp = PosUnregisteredPhotoStore.createTempCameraFile(ctx)
            pendingCameraFile = tmp
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.provider", tmp)
            takePictureLauncher.launch(uri)
        } catch (e: Exception) {
            pendingCameraFile = null
            Toast.makeText(ctx, tr(com.gomezmart.app.R.string.c_no_se_pudo_abrir_la_camara_2, e.message ?: "error"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun savePickedUri(uri: Uri) {
        val ctx = requireContext().applicationContext
        val currentName = binding.etQuickSaleName.text?.toString()?.trim().orEmpty()
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val savedPath = PosUnregisteredPhotoStore.savePhotoFromUri(ctx, uri, currentName.ifBlank { null })
            withContext(Dispatchers.Main) {
                if (_binding == null || !isAdded) return@withContext
                if (savedPath != null) {
                    selectedPhotoPath = savedPath
                    renderPhotoSlot()
                    suggestionsAdapter.notifyDataSetChanged()
                } else {
                    Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_no_se_pudo_guardar_la_foto), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun renderPhotoSlot() {
        if (_binding == null) return
        val file = selectedPhotoPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
        if (file != null) {
            binding.layoutQuickPhotoEmpty.visibility = View.GONE
            binding.layoutQuickPhotoPreview.visibility = View.VISIBLE
            ProductCardVisualHelper.loadProductImage(
                imageView = binding.ivQuickSalePhoto,
                model = file,
                centerCrop = false,
                preferThumbnail = false
            )
        } else {
            Glide.with(binding.ivQuickSalePhoto).clear(binding.ivQuickSalePhoto)
            binding.layoutQuickPhotoPreview.visibility = View.GONE
            binding.layoutQuickPhotoEmpty.visibility = View.VISIBLE
        }
    }

    private fun updateSuggestions(query: String) {
        if (_binding == null) return
        if (allSuggestions.isEmpty()) {
            binding.cardQuickSuggestions.visibility = View.GONE
            return
        }
        val filtered = PosUnregisteredHistory.filter(allSuggestions, query)
        if (filtered.isEmpty()) {
            binding.cardQuickSuggestions.visibility = View.GONE
        } else {
            suggestionsAdapter.submit(filtered)
            binding.cardQuickSuggestions.visibility = View.VISIBLE
        }
    }

    private fun parsePrice(): Double {
        return binding.etQuickSalePrice.text?.toString()
            ?.trim()
            ?.replace(",", ".")
            ?.toDoubleOrNull()
            ?: 0.0
    }

    private fun updatePreview() {
        if (_binding == null) return
        val price = parsePrice()
        val hasValidPrice = price > 0.0

        // Si se borra o invalida el precio, las unidades vuelven a 1 y se bloquean
        if (!hasValidPrice && quantity != 1) {
            quantity = 1
        }
        binding.tvQuickSaleQty.text = quantity.toString()

        // Bloqueo de unidades si no hay precio válido
        binding.layoutQuickQtyBox.alpha = if (hasValidPrice) 1f else 0.38f
        binding.btnQuickQtyPlus.isEnabled = hasValidPrice
        binding.btnQuickQtyPlus.isClickable = hasValidPrice

        // El botón para bajar unidades solo aparece y se habilita a partir de 2 unidades (con precio válido)
        val canDecrease = hasValidPrice && quantity >= 2
        binding.btnQuickQtyMinus.visibility = if (canDecrease) View.VISIBLE else View.INVISIBLE
        binding.btnQuickQtyMinus.isEnabled = canDecrease
        binding.btnQuickQtyMinus.isClickable = canDecrease

        binding.btnQuickAddToCart.isEnabled = hasValidPrice
        binding.btnQuickAddAndPay.isEnabled = hasValidPrice
        binding.btnQuickAddToCart.alpha = if (hasValidPrice) 1f else 0.45f
        binding.btnQuickAddAndPay.alpha = if (hasValidPrice) 1f else 0.45f

        if (hasValidPrice) {
            val totalStr = CurrencyManager.format(price * quantity, requireContext())
            binding.btnQuickAddAndPay.text = tr(com.gomezmart.app.R.string.c_cobrar, totalStr)
        } else {
            binding.btnQuickAddAndPay.text = tr(com.gomezmart.app.R.string.c_cobrar_ahora)
        }
    }

    private fun submit(openCheckout: Boolean) {
        val price = parsePrice()
        if (price <= 0.0) return
        val name = binding.etQuickSaleName.text?.toString()?.trim().orEmpty().ifEmpty { "Venta rápida" }
        val finalPhotoPath = PosUnregisteredPhotoStore.bindPhotoToName(requireContext(), selectedPhotoPath, name)
            ?: PosUnregisteredPhotoStore.getPhotoPath(requireContext(), name)
        dismiss()
        host?.onQuickSaleAdded(name, price, quantity, finalPhotoPath, openCheckout)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private inner class SuggestionsAdapter(
        private val onSelected: (UnregisteredProductSuggestion) -> Unit
    ) : RecyclerView.Adapter<SuggestionsAdapter.VH>() {

        private var items: List<UnregisteredProductSuggestion> = emptyList()

        fun submit(newItems: List<UnregisteredProductSuggestion>) {
            items = newItems
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val b = ItemPosQuickSuggestionBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return VH(b)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val ctx = holder.binding.root.context
            holder.binding.tvSuggestionName.text = item.name
            holder.binding.tvSuggestionPrice.text = CurrencyManager.format(item.lastPrice, ctx)

            val savedPath = PosUnregisteredPhotoStore.getPhotoPath(ctx, item.name)
            val file = savedPath?.let { File(it) }?.takeIf { it.exists() && it.length() > 0L }
            if (file != null) {
                holder.binding.ivSuggestionPhoto.visibility = View.VISIBLE
                holder.binding.tvSuggestionIcon.visibility = View.GONE
                ProductCardVisualHelper.loadProductImage(
                    imageView = holder.binding.ivSuggestionPhoto,
                    model = file,
                    centerCrop = false,
                    preferThumbnail = false
                )
            } else {
                Glide.with(holder.binding.ivSuggestionPhoto).clear(holder.binding.ivSuggestionPhoto)
                holder.binding.ivSuggestionPhoto.visibility = View.GONE
                holder.binding.tvSuggestionIcon.visibility = View.VISIBLE
            }

            holder.binding.root.setOnClickListener { onSelected(item) }
        }

        inner class VH(val binding: ItemPosQuickSuggestionBinding) : RecyclerView.ViewHolder(binding.root)
    }

    companion object {
        const val TAG = "PosQuickSaleSheet"
    }
}
