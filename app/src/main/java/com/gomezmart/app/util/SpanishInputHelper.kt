package com.gomezmart.app.util

import android.app.Dialog
import android.os.LocaleList
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import java.util.Locale

/**
 * Configura los campos de texto (EditText) en Español (Perú) y soporta combinaciones de tildes
 * sin agregar barras ni botones adicionales a la interfaz.
 */
object SpanishInputHelper {

    private const val TAG_CONFIGURED = -0x711DE01
    private var globalPendingDeadAccent = false

    private val acuteMap = mapOf(
        'a' to 'á', 'e' to 'é', 'i' to 'í', 'o' to 'ó', 'u' to 'ú',
        'A' to 'Á', 'E' to 'É', 'I' to 'Í', 'O' to 'Ó', 'U' to 'Ú',
        'n' to 'ñ', 'N' to 'Ñ'
    )

    private val tildeNMap = mapOf(
        'n' to 'ñ', 'N' to 'Ñ',
        'a' to 'á', 'e' to 'é', 'i' to 'í', 'o' to 'ó', 'u' to 'ú',
        'A' to 'Á', 'E' to 'É', 'I' to 'Í', 'O' to 'Ó', 'U' to 'Ú'
    )

    fun getSpanishLocale(): Locale = Locale.forLanguageTag("es-PE")

    fun configureEditText(editText: EditText, @Suppress("UNUSED_PARAMETER") attachInlineBarIfPossible: Boolean = false) {
        if (editText.getTag(TAG_CONFIGURED) == true) return
        editText.setTag(TAG_CONFIGURED, true)

        // 1. Forzar sugerencias de teclado e idioma del corrector a Español (Perú)
        try {
            editText.imeHintLocales = LocaleList(
                Locale.forLanguageTag("es-PE"),
                Locale.forLanguageTag("es")
            )
        } catch (_: Exception) {}

        // 2. Asegurar que los campos de texto normales permitan autocorrección y caracteres con tilde
        val inputType = editText.inputType
        val inputClass = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        val isPassword = variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
        val isEmailOrUri = variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS ||
                variation == InputType.TYPE_TEXT_VARIATION_URI

        val isNormalText = inputClass == InputType.TYPE_CLASS_TEXT && !isPassword && !isEmailOrUri
        if (isNormalText) {
            editText.inputType = inputType or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
        }

        // 3. Interceptar eventos de teclado físico / emulador que envían caracteres con tilde
        var pendingDeadAccent = false
        editText.setOnKeyListener { v, keyCode, event ->
            val et = v as? EditText ?: return@setOnKeyListener false
            if (handleHardwareKeyEvent(et, keyCode, event, pendingDeadAccent) { pendingDeadAccent = it }) {
                return@setOnKeyListener true
            }
            false
        }

        // 4. TextWatcher para combinar secuencias de tilde ('a -> á, ´a -> á, ~n -> ñ)
        var isReplacing = false
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (isReplacing || s == null || s.length < 2) return
                val cursor = editText.selectionStart.takeIf { it >= 2 && it <= s.length } ?: return
                val prevChar = s[cursor - 2]
                val lastChar = s[cursor - 1]

                val replacement: Char? = when (prevChar) {
                    '´', '\u0301', '\'', '`' -> acuteMap[lastChar]
                    '~' -> tildeNMap[lastChar]
                    else -> null
                }

                if (replacement != null) {
                    isReplacing = true
                    try {
                        s.replace(cursor - 2, cursor, replacement.toString())
                        val newCursor = (cursor - 1).coerceAtMost(s.length)
                        editText.setSelection(newCursor)
                    } finally {
                        isReplacing = false
                    }
                }
            }
        })
    }

    fun dispatchActivityOrDialogKeyEvent(focusedEditText: EditText?, event: KeyEvent): Boolean {
        val et = focusedEditText ?: return false
        return handleHardwareKeyEvent(et, event.keyCode, event, globalPendingDeadAccent) {
            globalPendingDeadAccent = it
        }
    }

    @Suppress("DEPRECATION")
    private fun handleHardwareKeyEvent(
        et: EditText,
        keyCode: Int,
        event: KeyEvent,
        pendingDeadAccent: Boolean,
        setPendingDeadAccent: (Boolean) -> Unit
    ): Boolean {
        if (event.action == KeyEvent.ACTION_MULTIPLE) {
            val chars = event.characters
            if (!chars.isNullOrEmpty()) {
                insertTextAtCursor(et, chars)
                return true
            }
            if (event.unicodeChar > 0) {
                insertTextAtCursor(et, event.unicodeChar.toChar().toString())
                return true
            }
        }

        if (event.action != KeyEvent.ACTION_DOWN) return false

        val unicode = event.unicodeChar

        if ((unicode and KeyCharacterMap.COMBINING_ACCENT) != 0) {
            setPendingDeadAccent(true)
            return true
        }

        if (unicode == 0x00B4 || unicode == 0x0301) {
            setPendingDeadAccent(true)
            return true
        }

        if (pendingDeadAccent && unicode > 0) {
            val ch = unicode.toChar()
            val accented = acuteMap[ch]
            setPendingDeadAccent(false)
            if (accented != null) {
                insertTextAtCursor(et, accented.toString())
                return true
            }
        }

        if (keyCode == KeyEvent.KEYCODE_UNKNOWN && unicode > 31) {
            insertTextAtCursor(et, unicode.toChar().toString())
            return true
        }

        return false
    }

    private fun insertTextAtCursor(et: EditText, textToInsert: String) {
        val editable = et.text ?: return
        val start = et.selectionStart.coerceAtLeast(0)
        val end = et.selectionEnd.coerceAtLeast(0)
        val min = minOf(start, end)
        val max = maxOf(start, end)
        editable.replace(min, max, textToInsert)
        et.setSelection((min + textToInsert.length).coerceAtMost(editable.length))
    }

    fun configureAllEditTextsInTree(root: View?) {
        if (root == null) return
        if (root is EditText) {
            configureEditText(root)
            return
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                configureAllEditTextsInTree(root.getChildAt(i))
            }
        }
    }

    fun hookAllOpenWindows() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            try {
                val views = android.view.inspector.WindowInspector.getGlobalWindowViews()
                for (decor in views) {
                    configureAllEditTextsInTree(decor)
                    if (decor.getTag(TAG_CONFIGURED) != true) {
                        decor.setTag(TAG_CONFIGURED, true)
                        decor.viewTreeObserver?.addOnGlobalFocusChangeListener { _, newFocus ->
                            if (newFocus is EditText) {
                                configureEditText(newFocus)
                            }
                        }
                    }
                }
            } catch (_: Exception) {}
        }
    }

    fun attachToDialog(dialog: Dialog) {
        dialog.setOnKeyListener { d, _, event ->
            val focused = (d as? Dialog)?.window?.currentFocus as? EditText
            dispatchActivityOrDialogKeyEvent(focused, event)
        }
    }
}
