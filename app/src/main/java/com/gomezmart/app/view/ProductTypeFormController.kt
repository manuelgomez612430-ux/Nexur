package com.gomezmart.app.view

import android.content.Context
import android.text.InputType
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.gomezmart.app.R
import com.gomezmart.app.util.ProductTypeCatalog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.gomezmart.app.util.tr

/**
 * Selector "Tipo de producto" (General, Prenda, Zapatillas, Electrónico) y los campos
 * de "Detalles del producto" del tipo elegido, dentro del formulario de producto.
 * Construye sus vistas en [container]; la pantalla solo lee y escribe valores.
 */
class ProductTypeFormController(private val container: LinearLayout) {

    private val context: Context = container.context
    private val chipGroup = ChipGroup(context)
    private val fieldsBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val inputs = LinkedHashMap<String, EditText>()
    /** Valores escritos, para no perderlos al cambiar de tipo (talla/color se comparten). */
    private val cache = HashMap<String, String>()

    var selectedType: String = ProductTypeCatalog.TYPE_GENERAL
        private set

    init {
        container.removeAllViews()
        container.addView(label(tr(R.string.c_tipo_de_producto)))
        chipGroup.isSingleSelection = true
        chipGroup.isSelectionRequired = true
        chipGroup.chipSpacingHorizontal = dp(6)
        ProductTypeCatalog.TYPES.forEach { type ->
            val chip = Chip(context).apply {
                id = ViewGroup.generateViewId()
                text = "${type.emoji} ${type.label}"
                tag = type.code
                isCheckable = true
                isCheckedIconVisible = false
            }
            chipGroup.addView(chip)
        }
        container.addView(HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(chipGroup)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(4)
        })
        container.addView(fieldsBox)
        chipGroup.setOnCheckedStateChangeListener { group, ids ->
            val code = ids.firstOrNull()?.let { group.findViewById<Chip>(it)?.tag as? String } ?: return@setOnCheckedStateChangeListener
            if (code != selectedType) {
                showType(code)
                onTypeChanged?.invoke(code)
            }
        }
        setValues(ProductTypeCatalog.TYPE_GENERAL, emptyMap())
    }

    /** Carga un producto: tipo + detalles guardados. */
    fun setValues(typeCode: String?, values: Map<String, String>) {
        cache.clear()
        cache.putAll(values)
        val code = ProductTypeCatalog.typeFor(typeCode).code
        checkChip(code)
        showType(code)
    }

    fun reset() = setValues(ProductTypeCatalog.TYPE_GENERAL, emptyMap())

    /** true si el tipo elegido tiene detalles que llenar (tallas, números, marca...). */
    fun hasDetailFields(): Boolean = ProductTypeCatalog.typeFor(selectedType).fields.isNotEmpty()

    /**
     * Pasos de "Para Mercado": el paso 1 muestra solo el selector de tipo y el paso 2 solo los
     * detalles. Fuera de los pasos se ven los dos (modo Rápido y edición).
     */
    fun setSections(showPicker: Boolean, showDetails: Boolean) {
        for (i in 0 until container.childCount) {
            val child = container.getChildAt(i)
            child.visibility = when {
                child === fieldsBox -> if (showDetails) View.VISIBLE else View.GONE
                else -> if (showPicker) View.VISIBLE else View.GONE
            }
        }
    }

    /** Avisa cuando cambia el tipo (para saber si el paso 2 hace falta). */
    var onTypeChanged: ((String) -> Unit)? = null

    /** Código para guardar ("" = General) y JSON de detalles. */
    fun typeCodeForSave(): String = ProductTypeCatalog.normalizeTypeCode(selectedType)

    fun attributesJsonForSave(): String {
        saveInputsToCache()
        return ProductTypeCatalog.encode(selectedType, cache)
    }

    private fun checkChip(code: String) {
        for (i in 0 until chipGroup.childCount) {
            val chip = chipGroup.getChildAt(i) as? Chip ?: continue
            if (chip.tag == code && !chip.isChecked) chip.isChecked = true
        }
    }

    private fun saveInputsToCache() {
        inputs.forEach { (key, input) -> cache[key] = input.text?.toString()?.trim().orEmpty() }
    }

    private fun showType(code: String) {
        saveInputsToCache()
        selectedType = code
        inputs.clear()
        fieldsBox.removeAllViews()
        val type = ProductTypeCatalog.typeFor(code)
        if (type.fields.isEmpty()) return
        fieldsBox.addView(label("Detalles del producto").apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(10)
        })
        fieldsBox.addView(TextView(context).apply {
            text = tr(R.string.c_se_muestran_en_el_mercado_llena)
            setTextColor(ContextCompat.getColor(context, R.color.slate_500))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
        })
        type.fields.forEach { field -> fieldsBox.addView(buildField(field)) }
    }

    private fun buildField(field: ProductTypeCatalog.Field): TextInputLayout {
        val hasSuggestions = field.suggestions.isNotEmpty()
        val layout = TextInputLayout(
            context, null,
            if (hasSuggestions) com.google.android.material.R.attr.textInputOutlinedExposedDropdownMenuStyle
            else com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = field.label
            if (field.hint.isNotBlank()) placeholderText = field.hint
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        val input: EditText = if (hasSuggestions) {
            MaterialAutoCompleteTextView(layout.context).apply {
                setAdapter(ArrayAdapter(context, android.R.layout.simple_list_item_1, field.suggestions))
                threshold = 0
                setOnClickListener { showDropDown() }
            }
        } else {
            TextInputEditText(layout.context)
        }
        input.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        input.isSingleLine = true
        input.filters = arrayOf(android.text.InputFilter.LengthFilter(ProductTypeCatalog.MAX_VALUE_LENGTH))
        val saved = cache[field.key].orEmpty()
        if (input is MaterialAutoCompleteTextView) input.setText(saved, false) else input.setText(saved)
        layout.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        inputs[field.key] = input
        return layout
    }

    private fun label(text: String) = TextView(context).apply {
        this.text = text
        setTextColor(ContextCompat.getColor(context, R.color.slate_600))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
