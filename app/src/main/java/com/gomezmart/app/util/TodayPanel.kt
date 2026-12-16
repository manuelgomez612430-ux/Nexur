package com.gomezmart.app.util

import android.content.Context
import android.view.View
import android.widget.TextView

/**
 * Paneles "Hoy" de los inicios (Hospedaje, Préstamos): se muestran solo si hay algo pendiente,
 * tienen botón Ocultar y, ocultos, dejan una pastilla "Etiqueta (N) · Mostrar" para volver.
 * El estado oculto se guarda en AppPrefs con la clave que pase cada pantalla.
 */
object TodayPanel {

    private const val PREFS = "AppPrefs"

    fun isHidden(context: Context, prefKey: String): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(prefKey, false)

    fun setHidden(context: Context, prefKey: String, hidden: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(prefKey, hidden).apply()
    }

    /** Conecta el botón Ocultar y la pastilla; [onChange] vuelve a pintar el panel. */
    fun setup(context: Context, hideButton: View, showPill: View, prefKey: String, onChange: () -> Unit) {
        val appCtx = context.applicationContext
        hideButton.setOnClickListener { setHidden(appCtx, prefKey, true); onChange() }
        showPill.setOnClickListener { setHidden(appCtx, prefKey, false); onChange() }
    }

    /** Muestra la tarjeta o la pastilla según el total pendiente y si el usuario la ocultó. */
    fun render(context: Context, card: View, showPill: TextView, prefKey: String, pillLabel: String, total: Int) {
        val hidden = isHidden(context, prefKey)
        card.visibility = if (total > 0 && !hidden) View.VISIBLE else View.GONE
        showPill.visibility = if (total > 0 && hidden) View.VISIBLE else View.GONE
        showPill.text = tr(com.gomezmart.app.R.string.c_mostrar, pillLabel, total)
        showPill.contentDescription = tr(com.gomezmart.app.R.string.c_mostrar_el_panel, pillLabel)
    }
}
