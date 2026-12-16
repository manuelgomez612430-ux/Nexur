package com.gomezmart.app.dialog

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.LifecycleCoroutineScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.gomezmart.app.R
import com.gomezmart.app.util.AiCreditsManager
import com.gomezmart.app.util.AiFreeTrialCard
import com.gomezmart.app.util.AppRemoteConfigGuard
import com.gomezmart.app.util.NexiCharacterAnimator
import com.gomezmart.app.util.NexiAvatarView
import com.gomezmart.app.util.ProductAiPhotoStudioClient
import com.gomezmart.app.util.ProductCardVisualHelper
import com.gomezmart.app.util.ProductMarketplacePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import com.gomezmart.app.util.tr

/**
 * BottomSheet del Estudio Fotográfico IA para Productos (Vertex AI, se paga con créditos IA:
 * 3 por producto, 1 por foto lograda; si no alcanza, abre la tienda sin perder las fotos elegidas).
 * - Envía de 1 a 3 fotos reales de referencia del producto y genera 3 perspectivas distintas:
 *   1) Producto y Caja en fondo blanco
 *   2) Solo el producto en un escenario acorde
 *   3) Otra perspectiva del producto en un segundo escenario
 * - Máximo 1 regeneración confirmada por sesión.
 */
object ProductAiPhotoStudioSheet {

    enum class StudioMode {
        /** Analiza el producto en línea (rellena datos) y luego genera fotos comerciales. */
        STUDY_AND_CREATE_IMAGE,
        /** Salta la investigación y pasa directo a configurar y generar fotos comerciales. */
        CREATE_IMAGE_ONLY,
        /** Rediseña únicamente 1 foto específica (1 crédito) para reemplazarla en su mismo espacio. */
        REDESIGN_SINGLE_IMAGE,
        /** Solo investiga el producto en línea para rellenar los datos (sin generar fotos). */
        RESEARCH_ONLY
    }

    private const val MAX_REGENERATIONS_PER_SESSION = 1

    /** Etapas visibles con su ánimo de Nexi (nunca se queda solo "pensando"). */
    private data class LoadingStep(val text: String, val mood: NexiAvatarView.Mood)

    private val ANALYSIS_STEPS = listOf(
        LoadingStep("Nexi está mirando tu producto…", NexiAvatarView.Mood.TYPING_WATCH),
        LoadingStep("Leyendo la marca y la etiqueta…", NexiAvatarView.Mood.RESEARCHING),
        LoadingStep("Investigando el producto en línea…", NexiAvatarView.Mood.RESEARCHING),
        LoadingStep("Buscando precio de referencia en Perú…", NexiAvatarView.Mood.MONEY_HAPPY),
        LoadingStep("Escribiendo una descripción para tus clientes…", NexiAvatarView.Mood.SPEAKING)
    )

    private fun generationSteps(count: Int, boxOnly: Boolean): List<LoadingStep> = buildList {
        add(LoadingStep("Preparando el estudio de fotos…", NexiAvatarView.Mood.THINKING))
        val names = if (boxOnly) {
            listOf("la caja en fondo blanco", "la caja en escenario", "la caja desde otro ángulo")
        } else {
            listOf("el producto en fondo blanco", "el producto en escenario", "otra perspectiva")
        }
        names.take(count.coerceIn(1, 3)).forEachIndexed { i, name ->
            add(LoadingStep("Creando foto ${i + 1}: $name…", if (i % 2 == 0) NexiAvatarView.Mood.SPARKLE_CLEAN else NexiAvatarView.Mood.SPEAKING))
        }
        add(LoadingStep("Cuidando que marca y textos queden iguales…", NexiAvatarView.Mood.TYPING_WATCH))
        add(LoadingStep("Ajustando luz y sombras…", NexiAvatarView.Mood.SPARKLE_CLEAN))
    }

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
        show(
            context = context,
            lifecycleScope = lifecycleScope,
            sourceFiles = listOf(sourceFile),
            productName = productName,
            category = category,
            format = format,
            onPhotosSelected = onPhotosSelected,
            onUpgradeProRequested = onUpgradeProRequested
        )
    }

    fun show(
        context: Context,
        lifecycleScope: LifecycleCoroutineScope,
        sourceFiles: List<File>,
        productName: String,
        category: String,
        format: ProductMarketplacePolicy.CardFormat,
        onPhotosSelected: (List<String>) -> Unit,
        onUpgradeProRequested: (() -> Unit)? = null,
        tempFilesToCleanup: List<File> = emptyList(),
        /** Tamaño elegido en el aviso de confirmación: para sincronizar el selector de la pantalla. */
        onFormatChosen: ((ProductMarketplacePolicy.CardFormat) -> Unit)? = null,
        /** Datos reconocidos por la IA (nombre, categoría, descripción, precio) para llenar el formulario. */
        onProductInfo: ((ProductAiPhotoStudioClient.ProductAnalysis) -> Unit)? = null,
        /** Modo inicial elegido en el Estudio Fotográfico IA. */
        mode: StudioMode = StudioMode.STUDY_AND_CREATE_IMAGE
    ) {
        // Puede cambiarse en el aviso de confirmación antes de generar.
        var format = format
        var activeMode = mode
        val limitedSources = sourceFiles
            .filter { it.exists() && it.length() > 0L }
            .take(ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)

        if (!AppRemoteConfigGuard.canUseProductAiStudio(context)) {
            deleteFiles(tempFilesToCleanup.map { it.absolutePath })
            showProUpsellDialog(
                context = context,
                message = "Inicia sesión con tu cuenta de negocio para usar el Estudio Fotográfico IA. Mientras tanto puedes seguir recortando tus fotos manualmente en 1:1 o 16:9.",
                onUpgradeProRequested = null
            )
            return
        }

        if (limitedSources.isEmpty()) {
            deleteFiles(tempFilesToCleanup.map { it.absolutePath })
            return
        }

        val dialog = BottomSheetDialog(context)
        val view = LayoutInflater.from(context).inflate(R.layout.bottom_sheet_ai_photo_studio, null)
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.setOnShowListener {
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }
        val baseBottomPad = (24 * context.resources.displayMetrics.density).toInt()
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPad + navBottom)
            insets
        }

        val tvStudioTitle = view.findViewById<TextView>(R.id.tvAiStudioTitle)
        val tvTierBadge = view.findViewById<TextView>(R.id.tvAiStudioTierBadge)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvAiStudioSubtitle)
        val btnClose = view.findViewById<View>(R.id.btnCloseAiStudio)
        val layoutLoading = view.findViewById<View>(R.id.layoutAiStudioLoading)
        val tvLoadingTitle = view.findViewById<TextView>(R.id.tvAiStudioLoadingTitle)
        val tvLoadingSubtitle = view.findViewById<TextView>(R.id.tvAiStudioLoadingSubtitle)
        val nexiAvatar = view.findViewById<View>(R.id.nexiAiStudioAvatar)
        val layoutConfig = view.findViewById<View>(R.id.layoutAiStudioConfig)
        val cardRecognizedProduct = view.findViewById<View>(R.id.cardAiRecognizedProduct)
        val tvConfigProductName = view.findViewById<TextView>(R.id.tvConfigProductName)
        val layoutConfigMetaRow = view.findViewById<View>(R.id.layoutConfigMetaRow)
        val tvConfigBrandModel = view.findViewById<TextView>(R.id.tvConfigBrandModel)
        val tvConfigCategory = view.findViewById<TextView>(R.id.tvConfigCategory)
        val layoutConfigPriceRow = view.findViewById<View>(R.id.layoutConfigPriceRow)
        val tvConfigPrice = view.findViewById<TextView>(R.id.tvConfigPrice)
        val tvConfigPriceRange = view.findViewById<TextView>(R.id.tvConfigPriceRange)
        val layoutConfigDescription = view.findViewById<View>(R.id.layoutConfigDescription)
        val tvConfigDescription = view.findViewById<TextView>(R.id.tvConfigDescription)
        val tvConfigBoxOnlyNote = view.findViewById<TextView>(R.id.tvConfigBoxOnlyNote)
        val layoutConfigAutoFill = view.findViewById<View>(R.id.layoutConfigAutoFill)
        val rowConfigAutoFill = view.findViewById<View>(R.id.rowConfigAutoFill)
        val cbConfigApplyInfo = view.findViewById<MaterialCheckBox>(R.id.cbConfigApplyInfo)
        val tvConfigModeNote = view.findViewById<TextView>(R.id.tvConfigModeNote)
        val layoutConfigGenerationOptions = view.findViewById<View>(R.id.layoutConfigGenerationOptions)
        val layoutConfigCountSection = view.findViewById<View>(R.id.layoutConfigCountSection)
        val cardCount1 = view.findViewById<MaterialCardView>(R.id.cardCount1)
        val tvCount1Title = view.findViewById<TextView>(R.id.tvCount1Title)
        val tvCount1Sub = view.findViewById<TextView>(R.id.tvCount1Sub)
        val cardCount2 = view.findViewById<MaterialCardView>(R.id.cardCount2)
        val tvCount2Title = view.findViewById<TextView>(R.id.tvCount2Title)
        val tvCount2Sub = view.findViewById<TextView>(R.id.tvCount2Sub)
        val cardCount3 = view.findViewById<MaterialCardView>(R.id.cardCount3)
        val tvCount3Title = view.findViewById<TextView>(R.id.tvCount3Title)
        val tvCount3Sub = view.findViewById<TextView>(R.id.tvCount3Sub)
        val cardFormatSquare = view.findViewById<MaterialCardView>(R.id.cardFormatSquare)
        val previewFormatSquare = view.findViewById<MaterialCardView>(R.id.previewFormatSquare)
        val tvFormatSquareTitle = view.findViewById<TextView>(R.id.tvFormatSquareTitle)
        val tvFormatSquareSub = view.findViewById<TextView>(R.id.tvFormatSquareSub)
        val cardFormatLandscape = view.findViewById<MaterialCardView>(R.id.cardFormatLandscape)
        val previewFormatLandscape = view.findViewById<MaterialCardView>(R.id.previewFormatLandscape)
        val tvFormatLandscapeTitle = view.findViewById<TextView>(R.id.tvFormatLandscapeTitle)
        val tvFormatLandscapeSub = view.findViewById<TextView>(R.id.tvFormatLandscapeSub)
        val cardConfigCredits = view.findViewById<MaterialCardView>(R.id.cardConfigCredits)
        val tvConfigCostTitle = view.findViewById<TextView>(R.id.tvConfigCostTitle)
        val tvConfigCreditStatus = view.findViewById<TextView>(R.id.tvConfigCreditStatus)
        val tvConfigBalanceBreakdown = view.findViewById<TextView>(R.id.tvConfigBalanceBreakdown)
        val btnConfigPrimary = view.findViewById<MaterialButton>(R.id.btnConfigPrimary)
        val btnConfigSecondary = view.findViewById<MaterialButton>(R.id.btnConfigSecondary)
        val layoutError = view.findViewById<View>(R.id.layoutAiStudioError)
        val tvErrorMsg = view.findViewById<TextView>(R.id.tvAiStudioErrorMessage)
        val btnRetry = view.findViewById<MaterialButton>(R.id.btnAiStudioRetry)
        val layoutResults = view.findViewById<View>(R.id.layoutAiStudioResults)
        val tvResultsHint = view.findViewById<TextView>(R.id.tvAiStudioResultsHint)
        val containerRow = view.findViewById<LinearLayout>(R.id.containerAiVariantsRow)
        val btnRegenerate = view.findViewById<MaterialButton>(R.id.btnAiStudioRegenerate)
        val btnApply = view.findViewById<MaterialButton>(R.id.btnAiStudioApply)
        val btnCompare = view.findViewById<MaterialButton>(R.id.btnAiStudioCompare)
        val btnDiscard = view.findViewById<MaterialButton>(R.id.btnAiStudioDiscard)
        val btnBuyCredits = view.findViewById<MaterialButton>(R.id.btnAiStudioBuyCredits)

        val refCountLabel = if (limitedSources.size == 1) {
            "1 foto de referencia"
        } else {
            "${limitedSources.size} fotos de referencia"
        }
        // Análisis del producto (datos para el formulario y contexto para las fotos).
        var analysis: ProductAiPhotoStudioClient.ProductAnalysis? = null
        var photoCount = if (activeMode == StudioMode.REDESIGN_SINGLE_IMAGE) 1 else 3
        var wallet: AiCreditsManager.Wallet? = AiCreditsManager.cachedWallet(context)
        var lastChargeNote: String? = null
        fun renderSubtitle() {
            val balance = wallet?.let { "Saldo: ${it.total} créditos · " }.orEmpty()
            val charge = lastChargeNote?.let { "\n$it" }.orEmpty()
            when (activeMode) {
                StudioMode.RESEARCH_ONLY -> {
                    tvTierBadge.text = tr(R.string.c_investigacion_ia)
                    tvSubtitle.text = tr(R.string.c_nexi_investiga_tu_producto_en_linea, refCountLabel)
                }
                StudioMode.REDESIGN_SINGLE_IMAGE -> {
                    tvTierBadge.text = tr(R.string.c_1_credito_ia)
                    tvSubtitle.text = tr(R.string.c_rediseno_individual_nexi_mejora_fondo_lu, balance, charge)
                }
                StudioMode.CREATE_IMAGE_ONLY -> {
                    tvTierBadge.text = tr(R.string.c_creditos_ia_2)
                    tvSubtitle.text = tr(R.string.c_nexi_crea_fotos_comerciales_listas_para, refCountLabel, balance, charge)
                }
                StudioMode.STUDY_AND_CREATE_IMAGE -> {
                    tvTierBadge.text = tr(R.string.c_creditos_ia_2)
                    tvSubtitle.text = tr(R.string.c_nexi_reconoce_el_producto_y_crea, refCountLabel, balance, charge)
                }
            }
        }
        renderSubtitle()

        val nexiAnimator = runCatching { NexiCharacterAnimator(nexiAvatar) }.getOrNull()
        val nexiView = nexiAvatar as? NexiAvatarView
        val handler = Handler(Looper.getMainLooper())
        var loadingStep = 0
        var activeSteps: List<LoadingStep> = ANALYSIS_STEPS

        fun updateLoadingTitleSmoothly(newText: String, immediate: Boolean) {
            tvLoadingTitle.animate().cancel()
            if (immediate || tvLoadingTitle.text.isNullOrBlank()) {
                tvLoadingTitle.text = newText
                tvLoadingTitle.alpha = 1f
                tvLoadingTitle.translationY = 0f
                return
            }
            if (tvLoadingTitle.text.toString() == newText) return
            val shiftPx = 5f * context.resources.displayMetrics.density
            tvLoadingTitle.animate()
                .alpha(0f)
                .translationY(-shiftPx)
                .setDuration(150L)
                .withEndAction {
                    if (!dialog.isShowing) return@withEndAction
                    tvLoadingTitle.text = newText
                    tvLoadingTitle.translationY = shiftPx
                    tvLoadingTitle.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setDuration(220L)
                        .start()
                }
                .start()
        }

        val loadingTicker = object : Runnable {
            override fun run() {
                val step = activeSteps[loadingStep % activeSteps.size]
                updateLoadingTitleSmoothly(step.text, immediate = loadingStep == 0)
                runCatching { nexiView?.setMood(step.mood) }
                loadingStep++
                handler.postDelayed(this, 2_900L)
            }
        }
        /** Reacción corta de Nexi y vuelta suave a reposo (sin reiniciar a IDLE bruscamente). */
        fun nexiReact(mood: NexiAvatarView.Mood, durationMs: Long = 1_600L) {
            runCatching {
                nexiView?.startAnimationLoop()
                nexiView?.setMood(mood)
            }
            handler.postDelayed({ runCatching { nexiView?.setMood(NexiAvatarView.Mood.IDLE) } }, durationMs)
        }

        var currentVariants: List<ProductAiPhotoStudioClient.GeneratedVariant> = emptyList()
        val generatedFiles = mutableSetOf<String>()
        val selectedIndices = linkedSetOf<Int>()
        val variantImageViews = mutableListOf<ImageView>()
        var showingOriginal = false
        var applied = false
        var runningJob: Job? = null
        var isGenerating = false
        var regenerationsUsed = 0

        fun refreshRegenerateButton() {
            val canRegenerate = !isGenerating && regenerationsUsed < MAX_REGENERATIONS_PER_SESSION
            btnRegenerate.isEnabled = canRegenerate
            btnRegenerate.text = if (regenerationsUsed >= MAX_REGENERATIONS_PER_SESSION) {
                "Reintento usado"
            } else {
                "Regenerar"
            }
        }

        fun setLoading(loading: Boolean, subtitleText: String? = null) {
            isGenerating = loading
            layoutLoading.visibility = if (loading) View.VISIBLE else View.GONE
            if (subtitleText != null) {
                tvLoadingSubtitle.text = subtitleText
            }
            btnRetry.isEnabled = !loading
            refreshRegenerateButton()
            handler.removeCallbacks(loadingTicker)
            if (loading) {
                loadingStep = 0
                runCatching { nexiView?.startAnimationLoop() }
                handler.post(loadingTicker)
            } else {
                tvLoadingTitle.animate().cancel()
                tvLoadingTitle.alpha = 1f
                tvLoadingTitle.translationY = 0f
                runCatching { nexiView?.setMood(NexiAvatarView.Mood.IDLE) }
            }
        }

        fun updateApplyButton() {
            val count = selectedIndices.size
            btnApply.isEnabled = count > 0
            btnApply.text = when {
                count == 0 -> "Selecciona al menos 1"
                activeMode == StudioMode.REDESIGN_SINGLE_IMAGE -> "Usar foto rediseñada"
                count == 1 -> "Usar 1 foto IA"
                else -> "Usar $count fotos IA"
            }
        }

        fun refreshCompareImages() {
            variantImageViews.forEachIndexed { index, iv ->
                val variant = currentVariants.getOrNull(index)
                val model: Any? = if (showingOriginal) {
                    val originalPath = variant?.sourceFilePath
                    if (!originalPath.isNullOrBlank()) File(originalPath)
                    else limitedSources.getOrNull(index) ?: limitedSources.first()
                } else {
                    variant?.localFilePath?.let { File(it) }
                }
                ProductCardVisualHelper.loadProductImage(iv, model)
            }
            btnCompare.text = if (showingOriginal) {
                if (currentVariants.size == 1) "✨ Ver foto IA" else "✨ Ver fotos IA"
            } else {
                "👁 Ver original"
            }
        }

        fun renderVariants(variants: List<ProductAiPhotoStudioClient.GeneratedVariant>) {
            currentVariants = variants
            variants.forEach { generatedFiles.add(it.localFilePath) }
            selectedIndices.clear()
            variants.indices.forEach { selectedIndices.add(it) }
            containerRow.removeAllViews()
            variantImageViews.clear()
            showingOriginal = false

            val singleVariant = variants.size == 1
            tvResultsHint.text = if (singleVariant) {
                "Revisa tu foto rediseñada (puedes comparar con la original o regenerar):"
            } else {
                "Toca las fotos que deseas subir (puedes elegir 1, 2 o las 3):"
            }

            val d = context.resources.displayMetrics.density
            variants.forEachIndexed { index, variant ->
                val wrapper = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = if (singleVariant) {
                        val widthDp = if (format == ProductMarketplacePolicy.CardFormat.LANDSCAPE_16_9) 280 else 210
                        LinearLayout.LayoutParams((widthDp * d).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT)
                    } else {
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (index > 0) marginStart = (8 * d).toInt()
                        }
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

        var needsCredits = false
        var configVisible = false
        var configIsRegeneration = false
        var chosenCount = photoCount
        var chosenFormat = format
        var applyInfo = true
        var refreshConfigCreditsUi: (() -> Unit)? = null

        fun showError(message: String, retryable: Boolean) {
            setLoading(false)
            configVisible = false
            layoutConfig.visibility = View.GONE
            tvStudioTitle.text = tr(R.string.c_estudio_fotografico_ia_2)
            nexiReact(
                if (message.contains("internet", ignoreCase = true) || message.contains("conexión", ignoreCase = true)) {
                    NexiAvatarView.Mood.OFFLINE_CONFUSED
                } else {
                    NexiAvatarView.Mood.ALERT
                }
            )
            needsCredits = false
            btnBuyCredits.visibility = View.GONE
            btnRetry.text = tr(R.string.c_reintentar)
            layoutResults.visibility = View.GONE
            layoutError.visibility = View.VISIBLE
            tvErrorMsg.text = message
            btnRetry.visibility = if (retryable) View.VISIBLE else View.GONE
        }

        /** Sin saldo: la hoja sigue abierta con las fotos elegidas; se compra y se genera aquí mismo. */
        fun showNeedCredits(message: String) {
            showError("✨ $message", retryable = false)
            needsCredits = true
            btnBuyCredits.visibility = View.VISIBLE
            if (wallet?.canGenerate == true) {
                btnRetry.text = tr(R.string.c_generar_ahora)
                btnRetry.visibility = View.VISIBLE
            }
        }

        // Saldo en tiempo real: hasta que Firestore responda no se permite generar.
        var walletLive = false

        val freeTrialCard = AiFreeTrialCard(view.findViewById(R.id.cardAiFreeTrial))
        val walletRegistration = AiCreditsManager.listenWallet(context, includeCached = false) { w ->
            if (!dialog.isShowing) return@listenWallet
            wallet = w
            freeTrialCard.render(w)
            walletLive = true
            renderSubtitle()
            if (configVisible) {
                refreshConfigCreditsUi?.invoke()
            }
            if (needsCredits && w.canGenerate && !isGenerating) {
                tvErrorMsg.text = tr(R.string.c_ya_tienes_creditos_genera_tus_fotos, w.total)
                btnRetry.text = tr(R.string.c_generar_ahora)
                btnRetry.visibility = View.VISIBLE
            }
        }

        btnBuyCredits.setOnClickListener {
            val activity = context as? android.app.Activity ?: return@setOnClickListener
            AiCreditsStoreSheet.show(activity)
        }

        fun runGeneration() {
            if (isGenerating) return
            if ((wallet?.total ?: Int.MAX_VALUE) < photoCount) {
                showNeedCredits("Necesitas $photoCount crédito${if (photoCount == 1) "" else "s"} IA para crear las fotos. Tienes ${wallet?.total ?: 0}.")
                return
            }
            activeSteps = generationSteps(photoCount, analysis?.isBoxOnly == true)
            needsCredits = false
            configVisible = false
            layoutConfig.visibility = View.GONE
            tvStudioTitle.text = tr(R.string.c_estudio_fotografico_ia_2)
            btnBuyCredits.visibility = View.GONE
            runningJob?.cancel()
            setLoading(
                loading = true,
                subtitleText = "Manteniendo fielmente la forma, color y etiqueta de tu producto real (6-12 seg)."
            )
            layoutError.visibility = View.GONE
            layoutResults.visibility = View.GONE

            runningJob = lifecycleScope.launch {
                val result = ProductAiPhotoStudioClient.generateThreeCommercialVariants(
                    context = context,
                    sourceFiles = limitedSources,
                    productName = productName.ifBlank { analysis?.productName.orEmpty() },
                    category = category.ifBlank { analysis?.category.orEmpty() },
                    format = format,
                    photoCount = photoCount,
                    productInfo = analysis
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
                        result.wallet?.let { w ->
                            wallet = AiCreditsManager.Wallet(w.planCredits, w.purchasedCredits, w.rewardCredits)
                        }
                        if (result.creditsCharged > 0) {
                            lastChargeNote = "Se usaron ${result.creditsCharged} crédito${if (result.creditsCharged == 1) "" else "s"}" +
                                if (result.creditsCharged < photoCount) " (se devolvieron los de fotos no logradas)." else "."
                        }
                        renderSubtitle()
                        android.widget.Toast.makeText(
                            context,
                            buildString {
                                append("✨ Se cobraron ${result.creditsCharged} crédito${if (result.creditsCharged == 1) "" else "s"}")
                                result.wallet?.let { w -> append(" · Te quedan ${w.total}") }
                            },
                            android.widget.Toast.LENGTH_LONG
                        ).show()
                        renderVariants(result.variants)
                        nexiReact(NexiAvatarView.Mood.HAPPY, 1_800L)
                        generatedFiles.removeAll(previous.toSet())
                        deleteFiles(previous)
                    }
                    is ProductAiPhotoStudioClient.StudioResult.ProRequired -> {
                        setLoading(false)
                        dialog.dismiss()
                        showProUpsellDialog(context, result.message, onUpgradeProRequested)
                    }
                    is ProductAiPhotoStudioClient.StudioResult.InsufficientCredits -> {
                        result.wallet?.let { w -> wallet = AiCreditsManager.Wallet(w.planCredits, w.purchasedCredits, w.rewardCredits) }
                        renderSubtitle()
                        showNeedCredits(result.message)
                    }
                    is ProductAiPhotoStudioClient.StudioResult.DailyLimit -> showError("⏳ ${result.message}", retryable = false)
                    is ProductAiPhotoStudioClient.StudioResult.SessionInvalid -> showError("🔒 ${result.message}", retryable = true)
                    is ProductAiPhotoStudioClient.StudioResult.Error -> showError(result.message, result.retryable)
                }
            }
        }

        val d = context.resources.displayMetrics.density
        val colorWhite = ContextCompat.getColor(context, R.color.white)
        val colorPurple50 = ContextCompat.getColor(context, R.color.purple_50)
        val colorPurple100 = ContextCompat.getColor(context, R.color.purple_100)
        val colorPurple600 = ContextCompat.getColor(context, R.color.purple_600)
        val colorPurple700 = ContextCompat.getColor(context, R.color.purple_700)
        val colorSlate50 = ContextCompat.getColor(context, R.color.slate_50)
        val colorSlate100 = ContextCompat.getColor(context, R.color.slate_100)
        val colorSlate200 = ContextCompat.getColor(context, R.color.slate_200)
        val colorSlate400 = ContextCompat.getColor(context, R.color.slate_400)
        val colorSlate500 = ContextCompat.getColor(context, R.color.slate_500)
        val colorSlate600 = ContextCompat.getColor(context, R.color.slate_600)
        val colorSlate800 = ContextCompat.getColor(context, R.color.slate_800)
        val colorEmerald50 = ContextCompat.getColor(context, R.color.emerald_50)
        val colorEmerald200 = ContextCompat.getColor(context, R.color.emerald_200)
        val colorEmerald700 = ContextCompat.getColor(context, R.color.emerald_700)
        val colorAmber50 = ContextCompat.getColor(context, R.color.amber_50)
        val colorAmber600 = ContextCompat.getColor(context, R.color.amber_600)
        val colorAmber700 = ContextCompat.getColor(context, R.color.amber_700)
        val colorOrange200 = ContextCompat.getColor(context, R.color.orange_200)

        fun updateCountCardsUi() {
            val items = listOf(
                Triple(1, cardCount1, tvCount1Title to tvCount1Sub),
                Triple(2, cardCount2, tvCount2Title to tvCount2Sub),
                Triple(3, cardCount3, tvCount3Title to tvCount3Sub)
            )
            items.forEach { (count, card, texts) ->
                val selected = chosenCount == count
                card.setCardBackgroundColor(if (selected) colorPurple50 else colorWhite)
                card.strokeColor = if (selected) colorPurple600 else colorSlate200
                card.strokeWidth = ((if (selected) 2f else 1f) * d).toInt()
                texts.first.setTextColor(if (selected) colorPurple700 else colorSlate800)
                texts.second.setTextColor(if (selected) colorPurple600 else colorSlate500)
            }
        }

        fun updateFormatCardsUi() {
            val isSquare = chosenFormat == ProductMarketplacePolicy.CardFormat.SQUARE_1_1
            cardFormatSquare.setCardBackgroundColor(if (isSquare) colorPurple50 else colorWhite)
            cardFormatSquare.strokeColor = if (isSquare) colorPurple600 else colorSlate200
            cardFormatSquare.strokeWidth = ((if (isSquare) 2f else 1f) * d).toInt()
            previewFormatSquare.setCardBackgroundColor(if (isSquare) colorPurple100 else colorSlate100)
            previewFormatSquare.strokeColor = if (isSquare) colorPurple600 else colorSlate400
            tvFormatSquareTitle.setTextColor(if (isSquare) colorPurple700 else colorSlate800)
            tvFormatSquareSub.setTextColor(if (isSquare) colorPurple600 else colorSlate500)

            val isLandscape = !isSquare
            cardFormatLandscape.setCardBackgroundColor(if (isLandscape) colorPurple50 else colorWhite)
            cardFormatLandscape.strokeColor = if (isLandscape) colorPurple600 else colorSlate200
            cardFormatLandscape.strokeWidth = ((if (isLandscape) 2f else 1f) * d).toInt()
            previewFormatLandscape.setCardBackgroundColor(if (isLandscape) colorPurple100 else colorSlate100)
            previewFormatLandscape.strokeColor = if (isLandscape) colorPurple600 else colorSlate400
            tvFormatLandscapeTitle.setTextColor(if (isLandscape) colorPurple700 else colorSlate800)
            tvFormatLandscapeSub.setTextColor(if (isLandscape) colorPurple600 else colorSlate500)
        }

        fun updateCreditsAndButtonsUi() {
            val info = analysis
            if (activeMode == StudioMode.RESEARCH_ONLY) {
                layoutConfigGenerationOptions.visibility = View.GONE
                btnConfigPrimary.isEnabled = true
                btnConfigPrimary.backgroundTintList = ColorStateList.valueOf(colorPurple600)
                btnConfigPrimary.text = tr(R.string.c_rellenar_datos_del_producto)
                btnConfigSecondary.visibility = View.VISIBLE
                btnConfigSecondary.text = tr(R.string.c_tambien_crear_fotos_comerciales)
                return
            }

            layoutConfigGenerationOptions.visibility = View.VISIBLE
            val current = wallet
            if (!walletLive || current == null) {
                tvConfigCostTitle.text = tr(R.string.c_costo_credito, chosenCount, if (chosenCount == 1) "" else "s")
                tvConfigCreditStatus.text = tr(R.string.c_verificando)
                tvConfigCreditStatus.setBackgroundResource(R.drawable.bg_pill_slate_light)
                tvConfigCreditStatus.setTextColor(colorSlate600)
                tvConfigBalanceBreakdown.text = tr(R.string.c_consultando_tu_saldo_de_creditos_ia)
                cardConfigCredits.setCardBackgroundColor(colorSlate50)
                cardConfigCredits.strokeColor = colorSlate200
                btnConfigPrimary.isEnabled = false
                btnConfigPrimary.backgroundTintList = ColorStateList.valueOf(colorPurple600)
                btnConfigPrimary.text = tr(R.string.c_consultando_saldo)
            } else {
                val p = AiCreditsManager.previewStudioSpend(current, cost = chosenCount, photos = chosenCount)
                tvConfigCostTitle.text = tr(R.string.c_costo_credito, p.cost, if (p.cost == 1) "" else "s")
                tvConfigBalanceBreakdown.text =
                    tr(R.string.c_tu_saldo_credito_plan_comprados, p.total, if (p.total == 1) "" else "s", p.planCredits, p.purchasedCredits)
                if (p.enough) {
                    cardConfigCredits.setCardBackgroundColor(colorEmerald50)
                    cardConfigCredits.strokeColor = colorEmerald200
                    tvConfigCreditStatus.setBackgroundResource(R.drawable.bg_pill_emerald_light)
                    tvConfigCreditStatus.setTextColor(colorEmerald700)
                    tvConfigCreditStatus.text = tr(R.string.c_te_quedaran, p.remainingTotal)
                    btnConfigPrimary.isEnabled = true
                    btnConfigPrimary.backgroundTintList = ColorStateList.valueOf(colorPurple600)
                    btnConfigPrimary.text = when {
                        activeMode == StudioMode.REDESIGN_SINGLE_IMAGE && !configIsRegeneration ->
                            "✨ Rediseñar foto (1 crédito)"
                        configIsRegeneration && chosenCount == 1 ->
                            "✨ Regenerar 1 foto"
                        configIsRegeneration ->
                            "✨ Regenerar $chosenCount fotos"
                        else ->
                            "✨ Generar $chosenCount foto${if (chosenCount == 1) "" else "s"}"
                    }
                } else {
                    cardConfigCredits.setCardBackgroundColor(colorAmber50)
                    cardConfigCredits.strokeColor = colorOrange200
                    tvConfigCreditStatus.setBackgroundResource(R.drawable.bg_pill_amber_light)
                    tvConfigCreditStatus.setTextColor(colorAmber700)
                    tvConfigCreditStatus.text = tr(R.string.c_te_faltan, p.cost - p.total)
                    btnConfigPrimary.isEnabled = true
                    btnConfigPrimary.backgroundTintList = ColorStateList.valueOf(colorAmber600)
                    btnConfigPrimary.text = tr(R.string.c_conseguir_creditos)
                }
            }

            if (configIsRegeneration) {
                btnConfigSecondary.visibility = View.VISIBLE
                btnConfigSecondary.text = tr(R.string.c_volver_a_mis_fotos)
            } else if (info != null && onProductInfo != null) {
                btnConfigSecondary.visibility = View.VISIBLE
                btnConfigSecondary.text = tr(R.string.c_solo_llenar_datos_sin_gastar_creditos)
            } else {
                btnConfigSecondary.visibility = View.GONE
            }
        }
        refreshConfigCreditsUi = ::updateCreditsAndButtonsUi

        cardCount1.setOnClickListener {
            chosenCount = 1
            updateCountCardsUi()
            updateCreditsAndButtonsUi()
        }
        cardCount2.setOnClickListener {
            chosenCount = 2
            updateCountCardsUi()
            updateCreditsAndButtonsUi()
        }
        cardCount3.setOnClickListener {
            chosenCount = 3
            updateCountCardsUi()
            updateCreditsAndButtonsUi()
        }
        cardFormatSquare.setOnClickListener {
            chosenFormat = ProductMarketplacePolicy.CardFormat.SQUARE_1_1
            updateFormatCardsUi()
        }
        cardFormatLandscape.setOnClickListener {
            chosenFormat = ProductMarketplacePolicy.CardFormat.LANDSCAPE_16_9
            updateFormatCardsUi()
        }
        rowConfigAutoFill.setOnClickListener {
            cbConfigApplyInfo.isChecked = !cbConfigApplyInfo.isChecked
        }
        cbConfigApplyInfo.setOnCheckedChangeListener { _, checked ->
            applyInfo = checked
        }

        /**
         * Muestra la pantalla de configuración / confirmación integrada dentro del mismo BottomSheet
         * (sin abrir un AlertDialog encima), con saldo reactivo en tiempo real.
         */
        fun confirmGeneration(isRegeneration: Boolean = false) {
            if (isGenerating) return
            configIsRegeneration = isRegeneration
            configVisible = true
            val isSingleRedesign = activeMode == StudioMode.REDESIGN_SINGLE_IMAGE
            chosenCount = if (isSingleRedesign) 1 else photoCount
            chosenFormat = format
            val info = analysis
            applyInfo = info != null
            layoutConfigCountSection.visibility = if (isSingleRedesign) View.GONE else View.VISIBLE

            tvStudioTitle.text = when {
                isRegeneration && isSingleRedesign -> "Regenerar foto IA"
                isRegeneration -> "Regenerar fotos IA"
                isSingleRedesign -> "Rediseñar foto con IA"
                activeMode == StudioMode.RESEARCH_ONLY -> "Datos encontrados por Nexi"
                else -> "Estudio Fotográfico IA"
            }

            // 1) Tarjeta de reconocimiento de producto
            if (info != null && !isSingleRedesign) {
                cardRecognizedProduct.visibility = View.VISIBLE
                tvConfigModeNote.visibility = View.GONE
                tvConfigProductName.text = info.productName

                val bm = listOf(info.brand, info.model).filter { it.isNotBlank() }.joinToString(" · ")
                tvConfigBrandModel.visibility = if (bm.isNotBlank()) View.VISIBLE else View.GONE
                tvConfigBrandModel.text = bm
                tvConfigCategory.visibility = if (info.category.isNotBlank()) View.VISIBLE else View.GONE
                tvConfigCategory.text = info.category
                layoutConfigMetaRow.visibility = if (bm.isNotBlank() || info.category.isNotBlank()) View.VISIBLE else View.GONE

                if (info.hasPrice) {
                    layoutConfigPriceRow.visibility = View.VISIBLE
                    tvConfigPrice.text = tr(R.string.c_ref_2, com.gomezmart.app.util.CurrencyManager.format(info.priceSuggestedPen, "S/"))
                    if (info.priceMinPen > 0 && info.priceMaxPen > 0) {
                        tvConfigPriceRange.visibility = View.VISIBLE
                        tvConfigPriceRange.text = tr(R.string.c_rango, com.gomezmart.app.util.CurrencyManager.format(info.priceMinPen, "S/"), com.gomezmart.app.util.CurrencyManager.format(info.priceMaxPen, "S/"))
                    } else {
                        tvConfigPriceRange.visibility = View.GONE
                    }
                } else {
                    layoutConfigPriceRow.visibility = View.GONE
                }

                if (activeMode == StudioMode.RESEARCH_ONLY && info.description.isNotBlank()) {
                    layoutConfigDescription.visibility = View.VISIBLE
                    tvConfigDescription.text = info.description
                } else {
                    layoutConfigDescription.visibility = View.GONE
                }

                tvConfigBoxOnlyNote.visibility = if (info.isBoxOnly && activeMode != StudioMode.RESEARCH_ONLY) {
                    View.VISIBLE
                } else {
                    View.GONE
                }

                val showAutoFill = onProductInfo != null && activeMode != StudioMode.RESEARCH_ONLY && !isRegeneration
                layoutConfigAutoFill.visibility = if (showAutoFill) View.VISIBLE else View.GONE
                cbConfigApplyInfo.isChecked = true
            } else {
                cardRecognizedProduct.visibility = View.GONE
                tvConfigModeNote.visibility = View.VISIBLE
                tvConfigModeNote.text = when {
                    isSingleRedesign -> "Nexi rediseñará únicamente esta foto con fondo comercial e iluminación profesional, manteniendo fiel tu producto."
                    activeMode == StudioMode.CREATE_IMAGE_ONLY -> "Modo solo imagen · elige cuántas fotos comerciales y el formato ideal para tu producto."
                    else -> "No pude reconocer el producto esta vez; igual puedo crear las fotos comerciales usando tus fotos reales."
                }
            }

            updateCountCardsUi()
            updateFormatCardsUi()
            updateCreditsAndButtonsUi()

            setLoading(false)
            layoutError.visibility = View.GONE
            layoutResults.visibility = View.GONE
            layoutConfig.alpha = 0f
            layoutConfig.visibility = View.VISIBLE
            layoutConfig.animate().alpha(1f).setDuration(180L).start()
        }

        btnConfigPrimary.setOnClickListener {
            val info = analysis
            if (activeMode == StudioMode.RESEARCH_ONLY) {
                if (info != null) onProductInfo?.invoke(info)
                dialog.dismiss()
                return@setOnClickListener
            }
            val current = wallet ?: return@setOnClickListener
            if (current.total < chosenCount) {
                val activity = context as? android.app.Activity ?: return@setOnClickListener
                AiCreditsStoreSheet.show(activity)
                return@setOnClickListener
            }
            if (applyInfo && info != null && !configIsRegeneration) {
                onProductInfo?.invoke(info)
            }
            photoCount = chosenCount
            if (chosenFormat != format) {
                format = chosenFormat
                onFormatChosen?.invoke(chosenFormat)
            }
            if (configIsRegeneration) {
                if (regenerationsUsed >= MAX_REGENERATIONS_PER_SESSION) return@setOnClickListener
                regenerationsUsed++
                refreshRegenerateButton()
            }
            runGeneration()
        }

        btnConfigSecondary.setOnClickListener {
            val info = analysis
            when {
                activeMode == StudioMode.RESEARCH_ONLY -> {
                    activeMode = StudioMode.STUDY_AND_CREATE_IMAGE
                    renderSubtitle()
                    confirmGeneration(isRegeneration = false)
                }
                configIsRegeneration -> {
                    configVisible = false
                    layoutConfig.visibility = View.GONE
                    layoutResults.visibility = View.VISIBLE
                    tvStudioTitle.text = tr(R.string.c_estudio_fotografico_ia_2)
                }
                info != null && onProductInfo != null -> {
                    onProductInfo.invoke(info)
                    android.widget.Toast.makeText(context, tr(R.string.c_datos_completados_por_nexi_sin_costo), android.widget.Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
            }
        }

        /** Paso 1: Nexi reconoce el producto (gratis) y luego muestra la pantalla de configuración o datos. */
        fun runAnalysis() {
            if (isGenerating) return
            activeSteps = ANALYSIS_STEPS
            configVisible = false
            layoutConfig.visibility = View.GONE
            tvStudioTitle.text = tr(R.string.c_estudio_fotografico_ia_2)
            setLoading(
                loading = true,
                subtitleText = "Nexi observa tu foto e investiga referencias en línea para completar los datos (3-8 seg)."
            )
            layoutError.visibility = View.GONE
            layoutResults.visibility = View.GONE
            runningJob = lifecycleScope.launch {
                val result = ProductAiPhotoStudioClient.analyzeProduct(limitedSources, productName, category)
                if (!dialog.isShowing) return@launch
                setLoading(false)
                when (result) {
                    is ProductAiPhotoStudioClient.AnalysisResult.Success -> {
                        analysis = result.analysis
                        nexiReact(NexiAvatarView.Mood.HAPPY)
                        confirmGeneration(isRegeneration = false)
                    }
                    is ProductAiPhotoStudioClient.AnalysisResult.Failure -> {
                        nexiReact(NexiAvatarView.Mood.OFFLINE_CONFUSED)
                        if (activeMode == StudioMode.RESEARCH_ONLY) {
                            showError(result.message, retryable = true)
                        } else {
                            confirmGeneration(isRegeneration = false)
                        }
                    }
                }
            }
        }

        btnClose.setOnClickListener { dialog.dismiss() }
        btnRetry.setOnClickListener {
            if (activeMode == StudioMode.RESEARCH_ONLY) runAnalysis()
            else confirmGeneration()
        }
        btnRegenerate.setOnClickListener {
            if (isGenerating || regenerationsUsed >= MAX_REGENERATIONS_PER_SESSION) return@setOnClickListener
            confirmGeneration(isRegeneration = true)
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
            walletRegistration?.remove()
            runningJob?.cancel()
            handler.removeCallbacksAndMessages(null)
            runCatching { nexiAnimator?.stop() }
            // Borrar del disco las propuestas que no se usaron y las copias temporales de referencia.
            deleteFiles(generatedFiles.toList() + tempFilesToCleanup.map { it.absolutePath })
            generatedFiles.clear()
            if (!applied) selectedIndices.clear()
        }

        dialog.show()
        when (activeMode) {
            StudioMode.CREATE_IMAGE_ONLY,
            StudioMode.REDESIGN_SINGLE_IMAGE -> confirmGeneration()
            StudioMode.STUDY_AND_CREATE_IMAGE,
            StudioMode.RESEARCH_ONLY -> runAnalysis()
        }
    }

    private fun deleteFiles(paths: List<String>) {
        if (paths.isEmpty()) return
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            paths.forEach { runCatching { File(it).delete() } }
        }
    }

    fun showProUpsellDialog(
        context: Context,
        message: String = "El Estudio Fotográfico IA transforma tus fotos en catálogo profesional y está disponible solo en el Plan Empresarial. Mientras tanto puedes seguir recortando tus fotos manualmente en 1:1 o 16:9.",
        onUpgradeProRequested: (() -> Unit)?
    ) {
        val builder = AlertDialog.Builder(context)
            .setTitle(tr(R.string.c_funcion_pro_empresarial))
            .setMessage(message)
            .setNegativeButton(tr(R.string.c_seguir_con_recorte_manual), null)
        if (onUpgradeProRequested != null) {
            builder.setPositiveButton(tr(R.string.c_ver_planes_pro)) { _, _ -> onUpgradeProRequested() }
        }
        builder.show()
    }
}
