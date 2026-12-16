package com.gomezmart.app.dialog

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import com.gomezmart.app.R
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.io.File
import com.gomezmart.app.util.tr

data class HeaderBgStudioOption(
    val category: String, // "GRADIENT", "COLOR", "PHOTO", "NONE"
    val name: String,
    val value: String,
    val theme: String,
    val previewDrawable: Drawable? = null,
    val previewColor: Int? = null
)

object StoreBackgroundStudioDialog {

    fun createHeaderGradient(gradientId: String, cornerRadius: Float = 0f): Drawable {
        val colors = when (gradientId) {
            "GRADIENT_SUNSET" -> intArrayOf(Color.parseColor("#FF512F"), Color.parseColor("#DD2476"))
            "GRADIENT_OCEAN" -> intArrayOf(Color.parseColor("#0575E6"), Color.parseColor("#021B79"))
            "GRADIENT_EMERALD" -> intArrayOf(Color.parseColor("#11998E"), Color.parseColor("#38EF7D"))
            "GRADIENT_MIDNIGHT" -> intArrayOf(Color.parseColor("#1E293B"), Color.parseColor("#0F172A"))
            "GRADIENT_PURPLE" -> intArrayOf(Color.parseColor("#7F00FF"), Color.parseColor("#E100FF"))
            "GRADIENT_ROYAL" -> intArrayOf(Color.parseColor("#4A00E0"), Color.parseColor("#8E2DE2"))
            "GRADIENT_WARM_GOLD" -> intArrayOf(Color.parseColor("#F7971E"), Color.parseColor("#FFD200"))
            else -> intArrayOf(Color.parseColor("#4F46E5"), Color.parseColor("#7C3AED"))
        }
        return GradientDrawable(GradientDrawable.Orientation.TL_BR, colors).apply {
            this.cornerRadius = cornerRadius
        }
    }

    fun show(
        activity: Activity,
        target: String = "HEADER",
        startCategory: String = "AUTO",
        initialType: String,
        initialValue: String,
        initialOverlay: Double,
        initialTheme: String,
        targetCard: View,
        scrollView: NestedScrollView,
        filesDir: File,
        onApplyLive: (type: String, value: String, overlay: Double, theme: String) -> Unit,
        onSave: (type: String, value: String, overlay: Double, theme: String) -> Unit,
        onRequestImagePicker: (pickerType: String) -> Unit,
        onRequestHexColor: (currentHex: String, onApplied: (hex: String, theme: String) -> Unit) -> Unit,
        onDismissReset: () -> Unit
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val isDesc = target == "DESC"
        val dialog = BottomSheetDialog(activity)
        val sheetView = LayoutInflater.from(activity).inflate(R.layout.bottom_sheet_header_background, null)
        dialog.setContentView(sheetView)

        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        dialog.window?.setDimAmount(0f)

        var isCompactMode = false

        fun getCardScrollY(): Int {
            val targetLoc = IntArray(2)
            val svLoc = IntArray(2)
            targetCard.getLocationOnScreen(targetLoc)
            scrollView.getLocationOnScreen(svLoc)

            val cardAbsoluteTop: Int = if (targetLoc[1] > 0 || targetLoc[0] > 0) {
                (targetLoc[1] - svLoc[1]) + scrollView.scrollY
            } else {
                var top = 0
                var curr: View? = targetCard
                while (curr != null && curr != scrollView) {
                    top += curr.top
                    curr = curr.parent as? View
                }
                top
            }

            val svHeight = scrollView.height.takeIf { it > 0 }
                ?: activity.resources.displayMetrics.heightPixels
            val density = activity.resources.displayMetrics.density

            val sheetLoc = IntArray(2)
            sheetView.getLocationOnScreen(sheetLoc)

            val visibleHeight = if (sheetLoc[1] > svLoc[1] && sheetLoc[1] < svLoc[1] + svHeight) {
                sheetLoc[1] - svLoc[1]
            } else {
                val sheetHeight = sheetView.height.takeIf { it > 0 }
                    ?: if (isCompactMode) (170 * density).toInt() else (360 * density).toInt()
                (svHeight - sheetHeight).coerceAtLeast((svHeight * 0.35).toInt())
            }

            val cardHeight = targetCard.height.takeIf { it > 0 }
                ?: targetCard.measuredHeight.takeIf { it > 0 }
                ?: (140 * density).toInt()

            val margin = if (visibleHeight > cardHeight) {
                (visibleHeight - cardHeight) / 2
            } else {
                (16 * density).toInt()
            }

            return Math.max(0, cardAbsoluteTop - margin)
        }

        fun scrollToFocusCard() {
            scrollView.post {
                scrollView.smoothScrollTo(0, getCardScrollY())
            }
        }
        scrollToFocusCard()

        sheetView.findViewById<TextView>(R.id.tvHeaderBgStudioTitle)?.text =
            if (isDesc) tr(R.string.c_fondo_de_descripcion_2) else tr(R.string.c_fondo_de_cabecera)

        var isSaved = false

        var currentSelectedCategory = when {
            startCategory == "COLORS" || (startCategory == "AUTO" && initialType == "COLOR") -> "COLOR"
            startCategory == "PHOTO" || (startCategory == "AUTO" && initialType == "IMAGE") -> "PHOTO"
            startCategory == "NONE" || (startCategory == "AUTO" && initialType == "NONE") -> "NONE"
            startCategory == "GRADIENTS" || (startCategory == "AUTO" && initialType == "GRADIENT") -> "GRADIENT"
            else -> if (initialType == "COLOR") "COLOR" else if (initialType == "IMAGE") "PHOTO" else if (initialType == "NONE") "NONE" else "GRADIENT"
        }

        var activeOverlay = initialOverlay

        val gradientOptions = listOf(
            HeaderBgStudioOption("GRADIENT", tr(R.string.c_atardecer_calido_sunset), "GRADIENT_SUNSET", "LIGHT", createHeaderGradient("GRADIENT_SUNSET")),
            HeaderBgStudioOption("GRADIENT", tr(R.string.c_oceano_profundo_ocean), "GRADIENT_OCEAN", "LIGHT", createHeaderGradient("GRADIENT_OCEAN")),
            HeaderBgStudioOption("GRADIENT", "🌲 Esmeralda Fresco (Emerald)", "GRADIENT_EMERALD", "LIGHT", createHeaderGradient("GRADIENT_EMERALD")),
            HeaderBgStudioOption("GRADIENT", tr(R.string.c_carbon_nocturno_midnight), "GRADIENT_MIDNIGHT", "LIGHT", createHeaderGradient("GRADIENT_MIDNIGHT")),
            HeaderBgStudioOption("GRADIENT", tr(R.string.c_neon_violeta_purple_glow), "GRADIENT_PURPLE", "LIGHT", createHeaderGradient("GRADIENT_PURPLE")),
            HeaderBgStudioOption("GRADIENT", "👑 Violeta Real (Royal)", "GRADIENT_ROYAL", "LIGHT", createHeaderGradient("GRADIENT_ROYAL")),
            HeaderBgStudioOption("GRADIENT", "✨ Oro Radiante (Warm Gold)", "GRADIENT_WARM_GOLD", "DARK", createHeaderGradient("GRADIENT_WARM_GOLD"))
        )

        val colorOptions = listOf(
            HeaderBgStudioOption("COLOR", "🤍 Blanco Neutro", "#FFFFFF", "DARK", previewColor = Color.WHITE),
            HeaderBgStudioOption("COLOR", tr(R.string.c_carbon_grafito), "#0F172A", "LIGHT", previewColor = Color.parseColor("#0F172A")),
            HeaderBgStudioOption("COLOR", tr(R.string.c_purpura_nexur), "#5B21B6", "LIGHT", previewColor = Color.parseColor("#5B21B6")),
            HeaderBgStudioOption("COLOR", "💙 Azul Marino", "#1E3A8A", "LIGHT", previewColor = Color.parseColor("#1E3A8A")),
            HeaderBgStudioOption("COLOR", "🌲 Verde Bosque", "#065F46", "LIGHT", previewColor = Color.parseColor("#065F46")),
            HeaderBgStudioOption("COLOR", tr(R.string.c_borgona_vino), "#881337", "LIGHT", previewColor = Color.parseColor("#881337")),
            HeaderBgStudioOption("COLOR", tr(R.string.c_crema_calido), "#FEF3C7", "DARK", previewColor = Color.parseColor("#FEF3C7")),
            HeaderBgStudioOption("COLOR", "🌫️ Gris Pizarra", "#334155", "LIGHT", previewColor = Color.parseColor("#334155")),
            HeaderBgStudioOption("COLOR", "🌸 Rosa Pastel", "#FCE7F3", "DARK", previewColor = Color.parseColor("#FCE7F3")),
            HeaderBgStudioOption("COLOR", "🍃 Menta Suave", "#D1FAE5", "DARK", previewColor = Color.parseColor("#D1FAE5")),
            HeaderBgStudioOption("COLOR", "✏️ Hex personalizado...", "HEX_CUSTOM", "AUTO", previewColor = Color.parseColor("#E2E8F0"))
        )

        var activeOptionsList: List<HeaderBgStudioOption> = gradientOptions
        var activeIndex = 0

        if (currentSelectedCategory == "GRADIENT") {
            val found = gradientOptions.indexOfFirst { it.value == initialValue }
            activeIndex = if (found >= 0) found else 0
        } else if (currentSelectedCategory == "COLOR") {
            val found = colorOptions.indexOfFirst { it.value.equals(initialValue, ignoreCase = true) }
            activeIndex = if (found >= 0) found else 0
        }

        val chipGroup = sheetView.findViewById<com.google.android.material.chip.ChipGroup>(R.id.chipGroupHeaderCategories)
        val chipGradients = sheetView.findViewById<com.google.android.material.chip.Chip>(R.id.chipCategoryGradients)
        val chipColors = sheetView.findViewById<com.google.android.material.chip.Chip>(R.id.chipCategoryColors)
        val chipPhoto = sheetView.findViewById<com.google.android.material.chip.Chip>(R.id.chipCategoryPhoto)
        val chipDefault = sheetView.findViewById<com.google.android.material.chip.Chip>(R.id.chipCategoryDefault)

        val cardStepper = sheetView.findViewById<View>(R.id.cardStepperController)
        val btnPrev = sheetView.findViewById<View>(R.id.btnNavPrevHeaderBg)
        val btnNext = sheetView.findViewById<View>(R.id.btnNavNextHeaderBg)
        val tvName = sheetView.findViewById<TextView>(R.id.tvActiveOptionName)
        val tvCounter = sheetView.findViewById<TextView>(R.id.tvActiveOptionCounter)

        val hsvThumbnails = sheetView.findViewById<View>(R.id.hsvThumbnailsContainer)
        val layoutThumbnails = sheetView.findViewById<LinearLayout>(R.id.layoutThumbnailsRow)

        val layoutPhotoControls = sheetView.findViewById<View>(R.id.layoutPhotoControls)
        val btnUploadNewPhoto = sheetView.findViewById<View>(R.id.btnUploadNewHeaderPhoto)
        val btnOverlay30 = sheetView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnOverlay30)
        val btnOverlay45 = sheetView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnOverlay45)
        val btnOverlay60 = sheetView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnOverlay60)
        val btnOverlay75 = sheetView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnOverlay75)

        val btnDiscard = sheetView.findViewById<View>(R.id.btnDiscardHeaderBg)
        val btnSave = sheetView.findViewById<View>(R.id.btnSaveHeaderBg)

        val layoutCollapsible = sheetView.findViewById<View>(R.id.layoutCollapsibleDetails)
        val btnToggleCompact = sheetView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnToggleCompactSheet)
        val btnScrollBg = sheetView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnScrollBackgroundView)

        fun updateOverlayButtonsUI() {
            val density = activity.resources.displayMetrics.density
            val selectedStroke = (2 * density).toInt()
            val normalStroke = (1 * density).toInt()
            listOf(
                btnOverlay30 to 0.30,
                btnOverlay45 to 0.45,
                btnOverlay60 to 0.60,
                btnOverlay75 to 0.75
            ).forEach { (btn, value) ->
                val isSelected = Math.abs(activeOverlay - value) < 0.05
                if (isSelected) {
                    btn.strokeWidth = selectedStroke
                    btn.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.purple_600))
                    btn.setBackgroundColor(Color.parseColor("#EDE9FE"))
                    btn.setTextColor(ContextCompat.getColor(activity, R.color.purple_700))
                } else {
                    btn.strokeWidth = normalStroke
                    btn.strokeColor = ColorStateList.valueOf(Color.parseColor("#CBD5E1"))
                    btn.setBackgroundColor(Color.TRANSPARENT)
                    btn.setTextColor(ContextCompat.getColor(activity, R.color.slate_600))
                }
            }
        }

        fun applyCurrentSelectionLive() {
            if (currentSelectedCategory == "PHOTO") {
                val localBgFile = File(filesDir, if (isDesc) "desc_bg_live.jpg" else "header_bg_live.jpg")
                val photoUrl = when {
                    initialType == "IMAGE" && initialValue.isNotEmpty() -> initialValue
                    localBgFile.exists() -> localBgFile.absolutePath
                    else -> ""
                }

                if (photoUrl.isNotEmpty()) {
                    onApplyLive("IMAGE", photoUrl, activeOverlay, "LIGHT")
                    tvName.text = tr(R.string.c_foto_de_fondo_personalizada)
                    tvCounter.text = tr(R.string.c_oscurecimiento_actual, (activeOverlay * 100).toInt())
                } else {
                    tvName.text = tr(R.string.c_sin_foto_de_fondo)
                    tvCounter.text = tr(R.string.c_toca_abajo_para_elegir_o_tomar)
                }
                return
            }

            if (currentSelectedCategory == "NONE") {
                onApplyLive("NONE", "", 0.45, "DARK")
                tvName.text = tr(R.string.c_fondo_transparente_predeterminado)
                tvCounter.text = if (isDesc) tr(R.string.c_descripcion_limpia_sin_fondo) else tr(R.string.c_vuelve_al_estilo_limpio_original_de)
                return
            }

            if (activeOptionsList.isEmpty()) return
            val option = activeOptionsList[activeIndex.coerceIn(0, activeOptionsList.size - 1)]

            if (option.value == "HEX_CUSTOM") {
                tvName.text = tr(R.string.c_color_hex_personalizado)
                tvCounter.text = tr(R.string.c_toca_para_escribir_tu_codigo_hex)
            } else {
                tvName.text = option.name
                tvCounter.text = tr(R.string.c_opcion_de_en_vivo, activeIndex + 1, activeOptionsList.size)
                onApplyLive(option.category, option.value, activeOverlay, option.theme)
            }

            val density = activity.resources.displayMetrics.density
            for (i in 0 until layoutThumbnails.childCount) {
                val card = layoutThumbnails.getChildAt(i) as? com.google.android.material.card.MaterialCardView ?: continue
                if (i == activeIndex) {
                    card.strokeColor = ContextCompat.getColor(activity, R.color.purple_600)
                    card.strokeWidth = (2.5f * density).toInt()
                    card.cardElevation = 4f
                } else {
                    card.strokeColor = Color.parseColor("#E2E8F0")
                    card.strokeWidth = (1f * density).toInt()
                    card.cardElevation = 0f
                }
            }
        }

        fun populateThumbnails() {
            layoutThumbnails.removeAllViews()
            if (currentSelectedCategory == "PHOTO" || currentSelectedCategory == "NONE") {
                hsvThumbnails.visibility = View.GONE
                return
            }
            hsvThumbnails.visibility = View.VISIBLE
            val density = activity.resources.displayMetrics.density

            activeOptionsList.forEachIndexed { index, option ->
                val card = com.google.android.material.card.MaterialCardView(activity).apply {
                    val w = (54 * density).toInt()
                    val h = (44 * density).toInt()
                    val m = (4 * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(w, h).apply {
                        marginStart = m
                        marginEnd = m
                    }
                    radius = (10 * density)
                    cardElevation = 0f
                    strokeWidth = (1f * density).toInt()
                    strokeColor = Color.parseColor("#E2E8F0")

                    if (option.previewDrawable != null) {
                        background = option.previewDrawable
                    } else if (option.previewColor != null) {
                        setCardBackgroundColor(option.previewColor)
                    }

                    if (option.value == "HEX_CUSTOM") {
                        val tv = TextView(activity).apply {
                            text = tr(R.string.c_hex)
                            textSize = 10.5f
                            typeface = Typeface.DEFAULT_BOLD
                            gravity = Gravity.CENTER
                            setTextColor(Color.parseColor("#475569"))
                        }
                        addView(tv)
                    }

                    setOnClickListener {
                        activeIndex = index
                        if (option.value == "HEX_CUSTOM") {
                            onRequestHexColor(initialValue) { customHex, customTheme ->
                                onApplyLive("COLOR", customHex, activeOverlay, customTheme)
                                tvName.text = tr(R.string.c_color_hex, customHex)
                                tvCounter.text = tr(R.string.c_personalizado_en_vivo)
                            }
                        } else {
                            applyCurrentSelectionLive()
                        }
                    }
                }
                layoutThumbnails.addView(card)
            }
        }

        fun updateStepperHeaderUI() {
            if (activeOptionsList.isEmpty()) return
            val option = activeOptionsList[activeIndex.coerceIn(0, activeOptionsList.size - 1)]
            if (option.value == "HEX_CUSTOM") {
                tvName.text = tr(R.string.c_color_hex_personalizado)
                tvCounter.text = tr(R.string.c_toca_para_escribir_tu_codigo_hex)
            } else {
                tvName.text = option.name
                tvCounter.text = tr(R.string.c_opcion_de_en_vivo, activeIndex + 1, activeOptionsList.size)
            }
            val density = activity.resources.displayMetrics.density
            for (i in 0 until layoutThumbnails.childCount) {
                val card = layoutThumbnails.getChildAt(i) as? com.google.android.material.card.MaterialCardView ?: continue
                if (i == activeIndex) {
                    card.strokeColor = ContextCompat.getColor(activity, R.color.purple_600)
                    card.strokeWidth = (2.5f * density).toInt()
                    card.cardElevation = 4f
                } else {
                    card.strokeColor = Color.parseColor("#E2E8F0")
                    card.strokeWidth = (1f * density).toInt()
                    card.cardElevation = 0f
                }
            }
        }

        fun switchCategory(category: String, isInitialSetup: Boolean = false) {
            currentSelectedCategory = category
            when (category) {
                "GRADIENT" -> {
                    activeOptionsList = gradientOptions
                    if (isInitialSetup && initialType == "GRADIENT") {
                        val found = gradientOptions.indexOfFirst { it.value == initialValue }
                        activeIndex = if (found >= 0) found else 0
                    } else if (!isInitialSetup) {
                        activeIndex = 0
                    }
                    cardStepper.visibility = View.VISIBLE
                    btnPrev.visibility = View.VISIBLE
                    btnNext.visibility = View.VISIBLE
                    hsvThumbnails.visibility = View.VISIBLE
                    layoutPhotoControls.visibility = View.GONE
                    populateThumbnails()
                    if (!isInitialSetup) {
                        applyCurrentSelectionLive()
                    } else {
                        updateStepperHeaderUI()
                    }
                }
                "COLOR" -> {
                    activeOptionsList = colorOptions
                    if (isInitialSetup && initialType == "COLOR") {
                        val found = colorOptions.indexOfFirst { it.value.equals(initialValue, ignoreCase = true) }
                        activeIndex = if (found >= 0) found else 0
                    } else if (!isInitialSetup) {
                        activeIndex = 0
                    }
                    cardStepper.visibility = View.VISIBLE
                    btnPrev.visibility = View.VISIBLE
                    btnNext.visibility = View.VISIBLE
                    hsvThumbnails.visibility = View.VISIBLE
                    layoutPhotoControls.visibility = View.GONE
                    populateThumbnails()
                    if (!isInitialSetup) {
                        applyCurrentSelectionLive()
                    } else {
                        updateStepperHeaderUI()
                    }
                }
                "PHOTO" -> {
                    cardStepper.visibility = View.VISIBLE
                    btnPrev.visibility = View.GONE
                    btnNext.visibility = View.GONE
                    hsvThumbnails.visibility = View.GONE
                    layoutPhotoControls.visibility = View.VISIBLE
                    updateOverlayButtonsUI()
                    if (!isInitialSetup) {
                        applyCurrentSelectionLive()
                    } else {
                        val localBg = File(filesDir, if (isDesc) "desc_bg_live.jpg" else "header_bg_live.jpg")
                        val photoUrl = when {
                            initialType == "IMAGE" && initialValue.isNotEmpty() -> initialValue
                            localBg.exists() -> localBg.absolutePath
                            else -> ""
                        }
                        if (photoUrl.isNotEmpty()) {
                            tvName.text = tr(R.string.c_foto_de_fondo_personalizada)
                            tvCounter.text = tr(R.string.c_oscurecimiento_actual, (activeOverlay * 100).toInt())
                        } else {
                            tvName.text = tr(R.string.c_sin_foto_de_fondo)
                            tvCounter.text = tr(R.string.c_toca_abajo_para_elegir_o_tomar)
                        }
                    }
                }
                "NONE" -> {
                    cardStepper.visibility = View.VISIBLE
                    btnPrev.visibility = View.GONE
                    btnNext.visibility = View.GONE
                    hsvThumbnails.visibility = View.GONE
                    layoutPhotoControls.visibility = View.GONE
                    if (!isInitialSetup) {
                        applyCurrentSelectionLive()
                    } else {
                        tvName.text = tr(R.string.c_fondo_transparente_predeterminado)
                        tvCounter.text = if (isDesc) tr(R.string.c_descripcion_limpia_sin_fondo) else tr(R.string.c_estilo_limpio_original_de_la_tienda)
                    }
                }
            }
            if (!isInitialSetup) {
                sheetView.postDelayed({ scrollToFocusCard() }, 80)
            }
        }

        btnPrev.setOnClickListener {
            if (activeOptionsList.isNotEmpty()) {
                activeIndex = if (activeIndex - 1 < 0) activeOptionsList.size - 1 else activeIndex - 1
                applyCurrentSelectionLive()
            }
        }

        btnNext.setOnClickListener {
            if (activeOptionsList.isNotEmpty()) {
                activeIndex = (activeIndex + 1) % activeOptionsList.size
                applyCurrentSelectionLive()
            }
        }

        btnToggleCompact.setOnClickListener {
            isCompactMode = !isCompactMode
            if (isCompactMode) {
                layoutCollapsible.visibility = View.GONE
                btnToggleCompact.text = tr(R.string.c_opciones_2)
            } else {
                layoutCollapsible.visibility = View.VISIBLE
                btnToggleCompact.text = tr(R.string.c_ver_fondo)
            }
            sheetView.postDelayed({
                scrollToFocusCard()
            }, 60)
        }

        btnScrollBg.setOnClickListener {
            val targetY = getCardScrollY()
            val currentScroll = scrollView.scrollY
            if (Math.abs(currentScroll - targetY) < 40) {
                scrollView.smoothScrollTo(0, 0)
            } else {
                scrollView.smoothScrollTo(0, targetY)
            }
        }

        btnOverlay30.setOnClickListener { activeOverlay = 0.30; updateOverlayButtonsUI(); applyCurrentSelectionLive() }
        btnOverlay45.setOnClickListener { activeOverlay = 0.45; updateOverlayButtonsUI(); applyCurrentSelectionLive() }
        btnOverlay60.setOnClickListener { activeOverlay = 0.60; updateOverlayButtonsUI(); applyCurrentSelectionLive() }
        btnOverlay75.setOnClickListener { activeOverlay = 0.75; updateOverlayButtonsUI(); applyCurrentSelectionLive() }

        btnUploadNewPhoto.setOnClickListener {
            dialog.dismiss()
            onRequestImagePicker(if (isDesc) "DESC_BG" else "HEADER_BG")
        }

        btnDiscard.setOnClickListener {
            dialog.dismiss()
        }

        btnSave.setOnClickListener {
            isSaved = true
            var selectedType = "NONE"
            var selectedValue = ""
            var selectedTheme = "DARK"
            val selectedOverlay = activeOverlay

            when (currentSelectedCategory) {
                "GRADIENT" -> {
                    val opt = gradientOptions[activeIndex.coerceIn(0, gradientOptions.size - 1)]
                    selectedType = "GRADIENT"
                    selectedValue = opt.value
                    selectedTheme = opt.theme
                }
                "COLOR" -> {
                    val opt = colorOptions[activeIndex.coerceIn(0, colorOptions.size - 1)]
                    if (opt.value != "HEX_CUSTOM") {
                        selectedType = "COLOR"
                        selectedValue = opt.value
                        selectedTheme = opt.theme
                    } else {
                        selectedType = "COLOR"
                        selectedValue = initialValue
                        selectedTheme = initialTheme
                    }
                }
                "PHOTO" -> {
                    selectedType = "IMAGE"
                    val localBg = File(filesDir, if (isDesc) "desc_bg_live.jpg" else "header_bg_live.jpg")
                    selectedValue = if (initialValue.isNotEmpty()) initialValue else if (localBg.exists()) localBg.absolutePath else ""
                    selectedTheme = "LIGHT"
                }
                "NONE" -> {
                    selectedType = "NONE"
                    selectedValue = ""
                    selectedTheme = "DARK"
                }
            }

            onSave(selectedType, selectedValue, selectedOverlay, selectedTheme)
            dialog.dismiss()
        }

        dialog.setOnDismissListener {
            if (!isSaved) {
                onDismissReset()
            }
        }

        var isInitializingChips = true
        when (currentSelectedCategory) {
            "COLOR" -> chipColors.isChecked = true
            "PHOTO" -> chipPhoto.isChecked = true
            "NONE" -> chipDefault.isChecked = true
            else -> chipGradients.isChecked = true
        }
        switchCategory(currentSelectedCategory, isInitialSetup = true)
        isInitializingChips = false

        chipGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isInitializingChips) return@setOnCheckedStateChangeListener
            when {
                checkedIds.contains(R.id.chipCategoryGradients) -> switchCategory("GRADIENT")
                checkedIds.contains(R.id.chipCategoryColors) -> switchCategory("COLOR")
                checkedIds.contains(R.id.chipCategoryPhoto) -> switchCategory("PHOTO")
                checkedIds.contains(R.id.chipCategoryDefault) -> switchCategory("NONE")
            }
        }

        dialog.setOnShowListener {
            sheetView.postDelayed({
                scrollToFocusCard()
            }, 100)
            sheetView.postDelayed({
                scrollToFocusCard()
            }, 300)
        }

        dialog.show()
    }
}
