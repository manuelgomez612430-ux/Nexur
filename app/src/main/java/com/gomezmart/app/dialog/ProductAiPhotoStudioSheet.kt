package com.gomezmart.app.dialog

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.constraintlayout.widget.ConstraintLayout
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.gomezmart.app.R
import com.gomezmart.app.util.AppRemoteConfigGuard
import com.gomezmart.app.util.NexiCharacterAnimator
import com.gomezmart.app.util.ProductAiPhotoStudioClient
import com.gomezmart.app.util.ProductCardVisualHelper
import com.gomezmart.app.util.ProductLocalPhotoStudio
import com.gomezmart.app.util.ProductMarketplacePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * BottomSheet del Estudio Fotográfico IA para Productos.
 * - Las 3 propuestas se crean en el teléfono (ProductLocalPhotoStudio): recorte con ML Kit + fondos comerciales.
 * - Nexi animado mientras se generan (1-3 s; la primera vez puede descargar el modelo de recorte).
 * - 3 variantes con checkbox, comparar con el original, regenerar o descartar.
 * - Al confirmar entrega las rutas locales (ya ajustadas al formato) para cargarlas en los slots.
 * - Errores amables: sesión (401), Pro (403 PRO_REQUIRED), límite diario (429 DAILY_LIMIT), servidor (5xx).
 */
object ProductAiPhotoStudioSheet {

    private val LOADING_STEPS = listOf(
        "Nexi está recortando tu producto…",
        "Ajustando la luz de estudio…",
        "Montando la vitrina comercial…",
        "Preparando la escena realista…",
        "Agregando sombras y reflejos…"
    )

    fun show(
        context: Context,
        lifecycleScope: LifecycleCoroutineScope,
        sourceFile: File,
        productName: String,
        category: String,
        format: ProductMarketplacePolicy.CardFormat,
        onPhotosSelected: (List<String>) -> Unit,
        onUpgradeProRequested: (() -> Unit)? = null
    ) {
        if (!AppRemoteConfigGuard.canUseProductAiStudio(context)) {
            showProUpsellDialog(
                context = context,
                message = "El Estudio Fotográfico IA transforma tus fotos en catálogo profesional y está disponible solo en el Plan Empresarial. Mientras tanto puedes seguir recortando tus fotos manualmente en 1:1 o 16:9.",
                onUpgradeProRequested = onUpgradeProRequested
            )
            return
        }

        val dialog = BottomSheetDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_ai_photo_studio, null)
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        val tvTierBadge = view.findViewById<TextView>(R.id.tvAiStudioTierBadge)
        val btnClose = view.findViewById<View>(R.id.btnCloseAiStudio)
        val layoutLoading = view.findViewById<View>(R.id.layoutAiStudioLoading)
        val tvLoadingTitle = view.findViewById<TextView>(R.id.tvAiStudioLoadingTitle)
        val nexiAvatar = view.findViewById<View>(R.id.nexiAiStudioAvatar)
        val layoutError = view.findViewById<View>(R.id.layoutAiStudioError)
        val tvErrorMsg = view.findViewById<TextView>(R.id.tvAiStudioErrorMessage)
        val btnRetry = view.findViewById<MaterialButton>(R.id.btnAiStudioRetry)
        val layoutResults = view.findViewById<View>(R.id.layoutAiStudioResults)
        val containerRow = view.findViewById<LinearLayout>(R.id.containerAiVariantsRow)
        val btnRegenerate = view.findViewById<MaterialButton>(R.id.btnAiStudioRegenerate)
        val btnApply = view.findViewById<MaterialButton>(R.id.btnAiStudioApply)
        val btnCompare = view.findViewById<MaterialButton>(R.id.btnAiStudioCompare)
        val btnDiscard = view.findViewById<MaterialButton>(R.id.btnAiStudioDiscard)

        tvTierBadge.text = "EMPRESARIAL 👑"

        val nexiAnimator = runCatching { NexiCharacterAnimator(nexiAvatar) }.getOrNull()
        val handler = Handler(Looper.getMainLooper())
        var loadingStep = 0
        val loadingTicker = object : Runnable {
            override fun run() {
                tvLoadingTitle.text = LOADING_STEPS[loadingStep % LOADING_STEPS.size]
                loadingStep++
                handler.postDelayed(this, 2_400L)
            }
        }

        var currentVariants: List<ProductAiPhotoStudioClient.GeneratedVariant> = emptyList()
        val generatedFiles = mutableSetOf<String>()
        val selectedIndices = linkedSetOf<Int>()
        val variantImageViews = mutableListOf<ImageView>()
        var showingOriginal = false
        var applied = false
        var runningJob: Job? = null
        var variation = 0

        fun setLoading(loading: Boolean) {
            layoutLoading.visibility = if (loading) View.VISIBLE else View.GONE
            handler.removeCallbacks(loadingTicker)
            if (loading) {
                loadingStep = 0
                handler.post(loadingTicker)
                runCatching {
                    nexiAnimator?.startLivingLoop()
                    nexiAnimator?.setThinkingMode(true)
                }
            } else {
                runCatching { nexiAnimator?.setThinkingMode(false) }
            }
        }

        fun updateApplyButton() {
            val count = selectedIndices.size
            btnApply.isEnabled = count > 0
            btnApply.text = when (count) {
                0 -> "Selecciona al menos 1"
                1 -> "Usar 1 foto IA"
                else -> "Usar $count fotos IA"
            }
        }

        fun refreshCompareImages() {
            variantImageViews.forEachIndexed { index, iv ->
                val model: Any? = if (showingOriginal) sourceFile else currentVariants.getOrNull(index)?.localFilePath?.let { File(it) }
                ProductCardVisualHelper.loadProductImage(iv, model)
            }
            btnCompare.text = if (showingOriginal) "✨ Ver fotos IA" else "👁 Ver original"
        }

        fun renderVariants(variants: List<ProductAiPhotoStudioClient.GeneratedVariant>) {
            currentVariants = variants
            variants.forEach { generatedFiles.add(it.localFilePath) }
            selectedIndices.clear()
            variants.indices.forEach { selectedIndices.add(it) }
            containerRow.removeAllViews()
            variantImageViews.clear()
            showingOriginal = false

            val d = context.resources.displayMetrics.density
            variants.forEachIndexed { index, variant ->
                val wrapper = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (index > 0) marginStart = (8 * d).toInt()
                    }
                }
                val card = MaterialCardView(context).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                    radius = 14 * d
                    cardElevation = 1 * d
                    setCardBackgroundColor(ContextCompat.getColor(context, R.color.slate_50))
                    isClickable = true
                    isFocusable = true
                }
                val ratioHost = ConstraintLayout(context).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                val iv = ImageView(context).apply {
                    id = View.generateViewId()
                    layoutParams = ConstraintLayout.LayoutParams(0, 0).apply {
                        dimensionRatio = format.constraintRatio
                        topToTop = ConstraintLayout.LayoutParams.PARENT_ID
                        bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                        startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                        endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                    }
                }
                ratioHost.addView(iv)
                card.addView(ratioHost)
                variantImageViews.add(iv)
                ProductCardVisualHelper.loadProductImage(iv, File(variant.localFilePath))

                val checkBox = MaterialCheckBox(context).apply {
                    text = variant.label
                    textSize = 11f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    isChecked = true
                    setTextColor(ContextCompat.getColor(context, R.color.slate_800))
                    gravity = Gravity.CENTER_VERTICAL
                }

                fun refreshSelection() {
                    val isSelected = selectedIndices.contains(index)
                    card.strokeWidth = if (isSelected) (2.5f * d).toInt() else (1f * d).toInt()
                    card.strokeColor = ContextCompat.getColor(context, if (isSelected) R.color.purple_600 else R.color.slate_200)
                    iv.alpha = if (isSelected) 1f else 0.55f
                    if (checkBox.isChecked != isSelected) checkBox.isChecked = isSelected
                }

                fun toggle(selected: Boolean) {
                    if (selected) selectedIndices.add(index) else selectedIndices.remove(index)
                    refreshSelection()
                    updateApplyButton()
                }

                card.setOnClickListener { toggle(!selectedIndices.contains(index)) }
                checkBox.setOnCheckedChangeListener { _, checked ->
                    if (checked != selectedIndices.contains(index)) toggle(checked)
                }

                refreshSelection()
                wrapper.addView(card)
                wrapper.addView(checkBox)
                containerRow.addView(wrapper)
            }
            refreshCompareImages()
            updateApplyButton()
        }

        fun showError(message: String, retryable: Boolean) {
            setLoading(false)
            layoutResults.visibility = View.GONE
            layoutError.visibility = View.VISIBLE
            tvErrorMsg.text = message
            btnRetry.visibility = if (retryable) View.VISIBLE else View.GONE
        }

        fun runGeneration() {
            runningJob?.cancel()
            setLoading(true)
            layoutError.visibility = View.GONE
            layoutResults.visibility = View.GONE

            runningJob = lifecycleScope.launch {
                // Recorte y montaje en el teléfono: sin costo por imagen.
                val result = ProductLocalPhotoStudio.generateThreeVariants(
                    context = context,
                    sourceFile = sourceFile,
                    format = format,
                    variation = variation
                )
                if (!dialog.isShowing) {
                    if (result is ProductAiPhotoStudioClient.StudioResult.Success) {
                        deleteFiles(result.variants.map { it.localFilePath })
                    }
                    return@launch
                }
                when (result) {
                    is ProductAiPhotoStudioClient.StudioResult.Success -> {
                        // Al regenerar, las propuestas anteriores no elegidas se descartan.
                        val previous = currentVariants.map { it.localFilePath }
                        setLoading(false)
                        layoutError.visibility = View.GONE
                        layoutResults.visibility = View.VISIBLE
                        renderVariants(result.variants)
                        generatedFiles.removeAll(previous.toSet())
                        deleteFiles(previous)
                    }
                    is ProductAiPhotoStudioClient.StudioResult.ProRequired -> {
                        setLoading(false)
                        dialog.dismiss()
                        showProUpsellDialog(context, result.message, onUpgradeProRequested)
                    }
                    is ProductAiPhotoStudioClient.StudioResult.DailyLimit -> showError("⏳ ${result.message}", retryable = false)
                    is ProductAiPhotoStudioClient.StudioResult.SessionInvalid -> showError("🔒 ${result.message}", retryable = true)
                    is ProductAiPhotoStudioClient.StudioResult.Error -> showError(result.message, result.retryable)
                }
            }
        }

        btnClose.setOnClickListener { dialog.dismiss() }
        btnRetry.setOnClickListener { runGeneration() }
        btnRegenerate.setOnClickListener {
            variation++ // otra paleta de fondos para Vitrina y Escena
            runGeneration()
        }
        btnDiscard.setOnClickListener { dialog.dismiss() }
        btnCompare.setOnClickListener {
            showingOriginal = !showingOriginal
            refreshCompareImages()
        }
        btnApply.setOnClickListener {
            val chosen = selectedIndices
                .sorted()
                .mapNotNull { idx -> currentVariants.getOrNull(idx)?.localFilePath }
                .take(ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
            if (chosen.isNotEmpty()) {
                applied = true
                generatedFiles.removeAll(chosen.toSet())
                dialog.dismiss()
                onPhotosSelected(chosen)
            }
        }
        dialog.setOnDismissListener {
            runningJob?.cancel()
            handler.removeCallbacksAndMessages(null)
            runCatching { nexiAnimator?.stop() }
            // Borrar del disco las propuestas que no se usaron.
            deleteFiles(generatedFiles.toList())
            generatedFiles.clear()
            if (!applied) selectedIndices.clear()
        }

        dialog.show()
        runGeneration()
    }

    private fun deleteFiles(paths: List<String>) {
        if (paths.isEmpty()) return
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            paths.forEach { runCatching { File(it).delete() } }
        }
    }

    private fun showProUpsellDialog(
        context: Context,
        message: String,
        onUpgradeProRequested: (() -> Unit)?
    ) {
        val builder = AlertDialog.Builder(context)
            .setTitle("✨ Función Pro / Empresarial")
            .setMessage(message)
            .setNegativeButton("Seguir con recorte manual", null)
        if (onUpgradeProRequested != null) {
            builder.setPositiveButton("Ver Planes Pro") { _, _ -> onUpgradeProRequested() }
        }
        builder.show()
    }
}
