package com.gomezmart.app.util

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.text.HtmlCompat

/**
 * Gestiona la edición de colores palabra por palabra (o en rangos seleccionados) dentro de un EditText,
 * su serialización a HTML ligero (<font color="#RRGGBB">...</font>) y su renderizado en TextViews.
 */
object RichTextColorHelper {

    data class WordToken(
        val word: String,
        val start: Int,
        val end: Int
    )

    /**
     * Convierte un texto plano + HTML opcional con etiquetas <font color="#..."> en un Spanned
     * listo para mostrarse en un TextView o EditText.
     */
    fun parseStyledText(styledHtml: String?, fallbackPlain: String): Spanned {
        if (styledHtml.isNullOrBlank()) {
            return SpannableStringBuilder(fallbackPlain)
        }
        return try {
            val normalizedHtml = styledHtml.replace("\n", "<br>")
            val spanned = HtmlCompat.fromHtml(normalizedHtml, HtmlCompat.FROM_HTML_MODE_LEGACY)
            // Verificar que el texto plano coincida con fallbackPlain (si fallbackPlain no está vacío)
            if (fallbackPlain.isNotBlank() && spanned.toString().trim() != fallbackPlain.trim()) {
                SpannableStringBuilder(fallbackPlain)
            } else {
                SpannableStringBuilder(spanned)
            }
        } catch (_: Exception) {
            SpannableStringBuilder(fallbackPlain)
        }
    }

    /**
     * Extrae el texto plano limpio sin etiquetas HTML.
     */
    fun extractPlainText(editable: CharSequence): String {
        return editable.toString().trim()
    }

    /**
     * Serializa un Editable con ForegroundColorSpan a HTML ligero (<font color="#RRGGBB">palabra</font>).
     * Si no tiene colores personalizados, devuelve cadena vacía "" para usar el color por defecto.
     */
    fun toStyledHtml(editable: Editable): String {
        val fullText = editable.toString()
        val trimmed = fullText.trim()
        if (trimmed.isEmpty()) return ""

        val trimStart = fullText.indexOf(trimmed)
        val trimEnd = trimStart + trimmed.length

        val spans = editable.getSpans(trimStart, trimEnd, ForegroundColorSpan::class.java)
        if (spans.isEmpty()) return ""

        val sb = StringBuilder()
        var i = trimStart
        while (i < trimEnd) {
            val colorAtI = getEffectiveColorAt(editable, i)
            var j = i + 1
            while (j < trimEnd && getEffectiveColorAt(editable, j) == colorAtI) {
                j++
            }
            val chunk = escapeHtml(fullText.substring(i, j))
            if (colorAtI != null) {
                val hex = String.format("#%06X", 0xFFFFFF and colorAtI)
                sb.append("<font color=\"").append(hex).append("\">").append(chunk).append("</font>")
            } else {
                sb.append(chunk)
            }
            i = j
        }
        return sb.toString()
    }

    private fun getEffectiveColorAt(spanned: Spanned, index: Int): Int? {
        val spans = spanned.getSpans(index, index + 1, ForegroundColorSpan::class.java)
        if (spans.isEmpty()) return null
        return spans.last().foregroundColor
    }

    private fun escapeHtml(text: String): String {
        return text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\n", "<br>")
    }

    /**
     * Aplica un color al rango [start, end) dentro de [editable], dividiendo limpiamente
     * cualquier ForegroundColorSpan previo para evitar solapamientos.
     */
    fun applyColorToRange(editable: Editable, start: Int, end: Int, color: Int?) {
        val safeStart = start.coerceIn(0, editable.length)
        val safeEnd = end.coerceIn(safeStart, editable.length)
        if (safeStart >= safeEnd) return

        val existing = editable.getSpans(safeStart, safeEnd, ForegroundColorSpan::class.java)
        for (span in existing) {
            val sStart = editable.getSpanStart(span)
            val sEnd = editable.getSpanEnd(span)
            val oldColor = span.foregroundColor
            editable.removeSpan(span)
            if (sStart < safeStart) {
                editable.setSpan(
                    ForegroundColorSpan(oldColor),
                    sStart,
                    safeStart,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            if (sEnd > safeEnd) {
                editable.setSpan(
                    ForegroundColorSpan(oldColor),
                    safeEnd,
                    sEnd,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
        }

        if (color != null) {
            editable.setSpan(
                ForegroundColorSpan(color),
                safeStart,
                safeEnd,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    /**
     * Extrae la lista de palabras y sus posiciones [start, end) dentro del texto actual.
     */
    fun tokenizeWords(text: CharSequence): List<WordToken> {
        val result = mutableListOf<WordToken>()
        var i = 0
        val n = text.length
        while (i < n) {
            while (i < n && text[i].isWhitespace()) i++
            if (i >= n) break
            val start = i
            while (i < n && !text[i].isWhitespace()) i++
            val end = i
            result.add(WordToken(text.substring(start, end), start, end))
        }
        return result
    }

    /**
     * Construye el panel interactivo de selección múltiple de palabras + muestras de colores en uso
     * + Rueda de Colores fluida y lo vincula en vivo al [editText].
     */
    fun createWordColorEditorPanel(
        context: Context,
        editText: EditText,
        initialStyledHtml: String?
    ): View {
        val density = context.resources.displayMetrics.density

        // Cargar spans iniciales en el EditText si existen
        if (!initialStyledHtml.isNullOrBlank()) {
            val spanned = parseStyledText(initialStyledHtml, editText.text.toString())
            editText.setText(spanned, TextView.BufferType.SPANNABLE)
            editText.setSelection(editText.text.length)
        }

        // Conjunto de índices de palabras seleccionadas simultáneamente. Vacío = "Todo el texto".
        val selectedWordIndices = linkedSetOf<Int>()
        val recentColors = linkedSetOf<Int>()

        val panel = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (10 * density).toInt(), 0, (4 * density).toInt())
        }

        // Encabezado + indicador de color actual + botón Desmarcar + botón Original
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4 * density).toInt(), 0, (6 * density).toInt())
        }

        val colorPreviewDot = View(context).apply {
            layoutParams = LinearLayout.LayoutParams((20 * density).toInt(), (20 * density).toInt()).apply {
                marginEnd = (8 * density).toInt()
            }
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#7C3AED"))
                setStroke((1.5f * density).toInt(), Color.parseColor("#CBD5E1"))
            }
        }

        val tvTargetHint = TextView(context).apply {
            text = tr(com.gomezmart.app.R.string.c_toca_1_o_mas_palabras)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#334155"))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }

        val btnClearSelection = TextView(context).apply {
            text = tr(com.gomezmart.app.R.string.c_desmarcar)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#7C3AED"))
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 12 * density
                setColor(Color.parseColor("#EDE9FE"))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (6 * density).toInt()
            }
            visibility = View.GONE
        }

        val btnResetColor = TextView(context).apply {
            text = tr(com.gomezmart.app.R.string.c_original)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor("#64748B"))
            setPadding((8 * density).toInt(), (4 * density).toInt(), (8 * density).toInt(), (4 * density).toInt())
            background = GradientDrawable().apply {
                cornerRadius = 12 * density
                setColor(Color.parseColor("#F1F5F9"))
            }
        }

        headerRow.addView(colorPreviewDot)
        headerRow.addView(tvTargetHint)
        headerRow.addView(btnClearSelection)
        headerRow.addView(btnResetColor)
        panel.addView(headerRow)

        // Fila horizontal de fichas de palabras (soporta selección múltiple)
        val wordsScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            setPadding(0, (2 * density).toInt(), 0, (6 * density).toInt())
        }
        val wordsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        wordsScroll.addView(wordsRow)
        panel.addView(wordsScroll)

        // Fila de "Colores usados" para copiar/aplicar el mismo color exacto con un toque
        val usedColorsRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (2 * density).toInt(), 0, (6 * density).toInt())
            visibility = View.GONE
        }
        val tvUsedColorsLabel = TextView(context).apply {
            text = tr(com.gomezmart.app.R.string.c_colores_usados_toca_para_repetir)
            textSize = 11f
            setTextColor(Color.parseColor("#64748B"))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (8 * density).toInt()
            }
        }
        val usedColorsSwatchesContainer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        usedColorsRow.addView(tvUsedColorsLabel)
        usedColorsRow.addView(usedColorsSwatchesContainer)
        panel.addView(usedColorsRow)

        // Rueda de colores fluida
        val colorWheel = ColorWheelPickerView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (230 * density).toInt()
            )
        }
        panel.addView(colorWheel)

        fun updatePreviewDot(color: Int) {
            (colorPreviewDot.background as? GradientDrawable)?.setColor(color)
        }

        val wordChipViews = mutableListOf<TextView>()
        var isApplyingColorSpan = false

        fun updateTargetHintText(tokens: List<WordToken>) {
            btnClearSelection.visibility = if (selectedWordIndices.isNotEmpty()) View.VISIBLE else View.GONE
            tvTargetHint.text = when {
                selectedWordIndices.isEmpty() -> tr(com.gomezmart.app.R.string.c_pintando_todo_el_texto)
                selectedWordIndices.size == 1 -> {
                    val idx = selectedWordIndices.first()
                    val word = tokens.getOrNull(idx)?.word.orEmpty()
                    tr(com.gomezmart.app.R.string.c_pintando_toca_otra_para_unir, word)
                }
                else -> tr(com.gomezmart.app.R.string.c_pintando_palabras_a_la_vez, selectedWordIndices.size)
            }
        }

        fun applyColorToCurrentTargets(pickedColor: Int, updateChipsInPlace: Boolean) {
            updatePreviewDot(pickedColor)
            val editable = editText.text ?: return
            isApplyingColorSpan = true
            try {
                val selStart = editText.selectionStart
                val selEnd = editText.selectionEnd
                if (selStart >= 0 && selEnd > selStart) {
                    applyColorToRange(editable, selStart, selEnd, pickedColor)
                } else {
                    val tokens = tokenizeWords(editable)
                    val validSelected = selectedWordIndices.filter { it in tokens.indices }
                    if (validSelected.isNotEmpty()) {
                        for (idx in validSelected) {
                            val t = tokens[idx]
                            applyColorToRange(editable, t.start, t.end, pickedColor)
                            if (updateChipsInPlace) {
                                wordChipViews.getOrNull(idx)?.setTextColor(pickedColor)
                            }
                        }
                    } else {
                        applyColorToRange(editable, 0, editable.length, pickedColor)
                        if (updateChipsInPlace) {
                            wordChipViews.forEach { it.setTextColor(pickedColor) }
                        }
                    }
                }
            } finally {
                isApplyingColorSpan = false
            }
        }

        fun rebuildUsedColorsSwatches() {
            val editable = editText.text ?: return
            val distinctColors = editable
                .getSpans(0, editable.length, ForegroundColorSpan::class.java)
                .sortedBy { editable.getSpanStart(it) }
                .map { it.foregroundColor }
                .distinct()

            if (distinctColors.isEmpty()) {
                usedColorsSwatchesContainer.removeAllViews()
                usedColorsRow.visibility = View.GONE
                return
            }
            usedColorsRow.visibility = View.VISIBLE

            // Si la cantidad de colores distintos coincide con las vistas actuales, solo actualizar el color en sitio
            if (usedColorsSwatchesContainer.childCount == distinctColors.size) {
                distinctColors.forEachIndexed { index, c ->
                    val swatch = usedColorsSwatchesContainer.getChildAt(index)
                    (swatch.background as? GradientDrawable)?.setColor(c)
                    swatch.setOnClickListener {
                        colorWheel.setSelectedColor(c, notify = false)
                        applyColorToCurrentTargets(c, updateChipsInPlace = true)
                        rebuildUsedColorsSwatches()
                    }
                }
                return
            }

            usedColorsSwatchesContainer.removeAllViews()
            for (c in distinctColors.take(8)) {
                val swatch = View(context).apply {
                    val size = (22 * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(size, size).apply {
                        marginEnd = (6 * density).toInt()
                    }
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(c)
                        setStroke((1.5f * density).toInt(), Color.parseColor("#94A3B8"))
                    }
                    setOnClickListener {
                        colorWheel.setSelectedColor(c, notify = false)
                        applyColorToCurrentTargets(c, updateChipsInPlace = true)
                        rebuildUsedColorsSwatches()
                    }
                }
                usedColorsSwatchesContainer.addView(swatch)
            }
        }

        fun rebuildWordChips() {
            wordsRow.removeAllViews()
            wordChipViews.clear()
            val editable = editText.text ?: return
            val tokens = tokenizeWords(editable)
            selectedWordIndices.retainAll { it in tokens.indices }
            updateTargetHintText(tokens)

            // Chip "Todo el texto"
            val allChip = createWordChip(
                context = context,
                label = "Todo",
                isSelected = selectedWordIndices.isEmpty(),
                wordColor = null
            ) {
                selectedWordIndices.clear()
                rebuildWordChips()
            }
            wordsRow.addView(allChip)

            tokens.forEachIndexed { idx, token ->
                val wordColor = getEffectiveColorAt(editable, token.start)
                val isSelected = selectedWordIndices.contains(idx)
                val chip = createWordChip(
                    context = context,
                    label = if (isSelected) "✓ ${token.word}" else token.word,
                    isSelected = isSelected,
                    wordColor = wordColor
                ) {
                    if (selectedWordIndices.contains(idx)) {
                        selectedWordIndices.remove(idx)
                    } else {
                        selectedWordIndices.add(idx)
                        val latestColor = getEffectiveColorAt(editable, token.start)
                        if (latestColor != null && selectedWordIndices.size == 1) {
                            colorWheel.setSelectedColor(latestColor, notify = false)
                            updatePreviewDot(latestColor)
                        }
                    }
                    rebuildWordChips()
                }
                wordChipViews.add(chip)
                wordsRow.addView(chip)
            }
            rebuildUsedColorsSwatches()
        }

        // Tocar el circulito de color actual también aplica ese color a la selección actual
        colorPreviewDot.setOnClickListener {
            val c = colorWheel.getSelectedColor()
            applyColorToCurrentTargets(c, updateChipsInPlace = true)
            rebuildUsedColorsSwatches()
        }

        btnClearSelection.setOnClickListener {
            selectedWordIndices.clear()
            rebuildWordChips()
        }

        // Al mover el punto en la rueda de colores, pintar en vivo todas las palabras seleccionadas
        colorWheel.onColorChanged = { pickedColor, _ ->
            applyColorToCurrentTargets(pickedColor, updateChipsInPlace = true)
            rebuildUsedColorsSwatches()
        }

        btnResetColor.setOnClickListener {
            val editable = editText.text ?: return@setOnClickListener
            isApplyingColorSpan = true
            try {
                val tokens = tokenizeWords(editable)
                val validSelected = selectedWordIndices.filter { it in tokens.indices }
                if (validSelected.isNotEmpty()) {
                    for (idx in validSelected) {
                        val t = tokens[idx]
                        applyColorToRange(editable, t.start, t.end, null)
                    }
                } else {
                    applyColorToRange(editable, 0, editable.length, null)
                }
                rebuildWordChips()
            } finally {
                isApplyingColorSpan = false
            }
        }

        // Actualizar las fichas de palabras automáticamente cuando el usuario escribe en el EditText
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!isApplyingColorSpan) {
                    rebuildWordChips()
                }
            }
        })

        rebuildWordChips()
        return panel
    }

    private fun createWordChip(
        context: Context,
        label: String,
        isSelected: Boolean,
        wordColor: Int?,
        onClick: () -> Unit
    ): TextView {
        val density = context.resources.displayMetrics.density
        return TextView(context).apply {
            text = label
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            val hPad = (12 * density).toInt()
            val vPad = (6 * density).toInt()
            setPadding(hPad, vPad, hPad, vPad)

            val textColorToUse = wordColor ?: if (isSelected) Color.parseColor("#4F46E5") else Color.parseColor("#1E293B")
            setTextColor(textColorToUse)

            background = GradientDrawable().apply {
                cornerRadius = 16 * density
                setColor(if (isSelected) Color.parseColor("#EDE9FE") else Color.parseColor("#F8FAFC"))
                setStroke(
                    ((if (isSelected) 2f else 1f) * density).toInt(),
                    Color.parseColor(if (isSelected) "#7C3AED" else "#CBD5E1")
                )
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginEnd = (6 * density).toInt()
            }
            setOnClickListener { onClick() }
        }
    }
}
