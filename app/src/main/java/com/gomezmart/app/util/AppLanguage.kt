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
 * Idioma de la app elegido por el usuario. Español es el predeterminado; las traducciones viven en
 * `res/values-en`, `values-pt` y `values-it` (lo que aún no está traducido se ve en español).
 * Cada idioma nuevo también va en `resourceConfigurations` de app/build.gradle.kts.
 *
 * BaseActivity aplica [locale] a cada pantalla. Al cambiarlo se reinicia la app para que todas
 * las pantallas abiertas tomen el idioma nuevo.
 */
object AppLanguage {

    data class Option(val tag: String, val label: String)

    val SPANISH = Option("es", "Español")
    val ENGLISH = Option("en", "English")
    val PORTUGUESE = Option("pt", "Português (Brasil)")
    val ITALIAN = Option("it", "Italiano")
    val ALL = listOf(SPANISH, ENGLISH, PORTUGUESE, ITALIAN)

    private const val PREFS = "AppPrefs"
    private const val KEY = "app_language"

    fun current(context: Context): Option {
        val tag = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)
        return ALL.firstOrNull { it.tag == tag } ?: SPANISH
    }

    /** Locale para la configuración de las pantallas. */
    fun locale(context: Context): Locale = when (current(context).tag) {
        "en" -> Locale.forLanguageTag("en-US")
        "pt" -> Locale.forLanguageTag("pt-BR")
        "it" -> Locale.forLanguageTag("it-IT")
        else -> SpanishInputHelper.getSpanishLocale()
    }

    fun isSpanish(context: Context): Boolean = current(context).tag == "es"

    /**
     * Se agrega al final de los prompts de Nexi/IA: si el usuario eligió otro idioma, la IA le
     * responde en ese idioma. En español devuelve "" (los prompts ya están escritos en español).
     * Las claves JSON y los nombres de acciones no cambian, así el resto del código las sigue leyendo.
     */
    fun aiReplyInstruction(context: Context? = Tr.appContext()): String {
        val ctx = context ?: return ""
        val language = when (current(ctx).tag) {
            "en" -> "English"
            "pt" -> "Brazilian Portuguese"
            "it" -> "Italian"
            else -> return ""
        }
        return "\n\nLANGUAGE: The user chose $language for the app. Write every text meant for the user " +
            "(replies, messages, summaries, descriptions, suggestions) in $language, even though these " +
            "instructions are in Spanish. Keep JSON keys, action/tool names and data values exactly as specified."
    }

    fun set(context: Context, option: Option, syncToCloud: Boolean = true) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, option.tag).commit()
        Tr.invalidate()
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

    /**
     * Al pasar a inglés la moneda pasa a dólares (US$), como pidió Manuel. Sigue pudiendo
     * cambiarse después con el botón de moneda. Los demás idiomas no tocan la moneda.
     */
    fun applyDefaultCurrencyFor(context: Context, option: Option) {
        if (option.tag != ENGLISH.tag) return
        if (CurrencyManager.getCurrency(context).code == "USD") return
        CurrencyManager.setCurrency(context, CurrencyManager.findByCodeAndCountry("USD", "US"))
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
            .setTitle(tr(com.gomezmart.app.R.string.c_idioma_language))
            .setSingleChoiceItems(labels, ALL.indexOf(current).coerceAtLeast(0)) { dialog, which ->
                dialog.dismiss()
                val chosen = ALL[which]
                if (chosen == current) return@setSingleChoiceItems
                set(activity, chosen)
                applyDefaultCurrencyFor(activity, chosen)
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
     * Botones separados de idioma ("🌐 ES") y moneda ("🇵🇪 PEN") para las pantallas de entrada.
     * Cada uno abre su propio selector.
     */
    fun bindLanguageAndCurrencyButtons(activity: Activity, languageButton: TextView, currencyButton: TextView) {
        fun refreshCurrency() {
            val cur = CurrencyManager.getCurrency(activity)
            currencyButton.text = "${cur.flagEmoji} ${cur.code}"
            currencyButton.contentDescription = cur.displayName
        }
        val lang = current(activity)
        languageButton.text = "🌐 ${lang.tag.uppercase(Locale.ROOT)}"
        languageButton.contentDescription = lang.label
        refreshCurrency()
        languageButton.setOnClickListener { showChooser(activity) }
        currencyButton.setOnClickListener {
            CurrencyManager.showCurrencyChooserDialog(activity) { refreshCurrency() }
        }
    }
}
