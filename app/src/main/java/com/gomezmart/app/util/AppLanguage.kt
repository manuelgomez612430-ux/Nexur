package com.gomezmart.app.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Idioma de la app elegido por el usuario. Español es el predeterminado; los textos en inglés
 * viven en `res/values-en/strings.xml` (lo que aún no está traducido se ve en español).
 *
 * BaseActivity aplica [locale] a cada pantalla. Al cambiarlo se reinicia la app para que todas
 * las pantallas abiertas tomen el idioma nuevo.
 */
object AppLanguage {

    data class Option(val tag: String, val label: String)

    val SPANISH = Option("es", "Español")
    val ENGLISH = Option("en", "English")
    val ALL = listOf(SPANISH, ENGLISH)

    private const val PREFS = "AppPrefs"
    private const val KEY = "app_language"

    fun current(context: Context): Option {
        val tag = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        return ALL.firstOrNull { it.tag == tag } ?: SPANISH
    }

    /** Locale para la configuración de las pantallas. */
    fun locale(context: Context): Locale = when (current(context).tag) {
        "en" -> Locale.forLanguageTag("en-US")
        else -> SpanishInputHelper.getSpanishLocale()
    }

    fun isSpanish(context: Context): Boolean = current(context).tag == "es"

    fun set(context: Context, option: Option, syncToCloud: Boolean = true) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, option.tag).commit()
        if (!syncToCloud) return
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        CoroutineScope(Dispatchers.IO).launch {
            try {
                UserProfileSyncHelper.updatePartialProfileSafely(
                    db = FirebaseFirestore.getInstance(),
                    uid = uid,
                    extraFields = mapOf("language" to option.tag),
                    deduplicate = true,
                    awaitCompletion = false
                )
            } catch (_: Exception) {
            }
        }
    }

    /** Toma el idioma guardado en la nube (al iniciar sesión en otro teléfono). */
    fun applyFromCloud(context: Context, tag: String?) {
        val option = ALL.firstOrNull { it.tag == tag?.trim()?.lowercase(Locale.ROOT) } ?: return
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, option.tag).apply()
    }

    /** Selector de idioma. Si cambia, reinicia la app desde [restartTo] (o recrea la pantalla). */
    fun showChooser(activity: Activity, restartTo: Class<out Activity>? = null) {
        val current = current(activity)
        val labels = ALL.map { it.label }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle("Idioma / Language")
            .setSingleChoiceItems(labels, ALL.indexOf(current).coerceAtLeast(0)) { dialog, which ->
                dialog.dismiss()
                val chosen = ALL[which]
                if (chosen == current) return@setSingleChoiceItems
                set(activity, chosen)
                if (restartTo != null) {
                    activity.startActivity(
                        Intent(activity, restartTo).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    )
                    activity.finish()
                } else {
                    activity.recreate()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * Píldora "🌐 Español · S/ PEN" para las pantallas de entrada: al tocarla se elige idioma y
     * luego moneda.
     */
    fun bindLanguageCurrencyPill(activity: Activity, pill: TextView) {
        fun refresh() {
            val cur = CurrencyManager.getCurrency(activity)
            pill.text = "🌐 ${current(activity).label} · ${cur.flagEmoji} ${cur.code}"
        }
        refresh()
        pill.setOnClickListener {
            val labels = arrayOf("🌐 Idioma / Language", "💱 País y moneda / Currency")
            AlertDialog.Builder(activity)
                .setItems(labels) { _, which ->
                    if (which == 0) showChooser(activity) else CurrencyManager.showCurrencyChooserDialog(activity) { refresh() }
                }
                .show()
        }
    }
}
