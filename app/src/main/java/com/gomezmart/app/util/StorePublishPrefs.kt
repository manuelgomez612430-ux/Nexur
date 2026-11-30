package com.gomezmart.app.util

import android.content.SharedPreferences

/**
 * Lee si la tienda de un tipo de negocio está publicada según BusinessPrefs.
 *
 * Orden: "<TIPO>_is_online" → "is_online_store" → "is_online". El último solo existe en
 * instalaciones restauradas por un login anterior que copiaba el campo de la nube tal cual;
 * se usa únicamente si es el tipo de negocio activo, para no mezclar el estado de otro negocio.
 */
object StorePublishPrefs {
    fun isOnline(prefs: SharedPreferences, businessType: String): Boolean {
        val type = businessType.uppercase()
        val typedKey = "${type}_is_online"
        if (prefs.contains(typedKey)) return prefs.getBoolean(typedKey, false)
        if (prefs.contains("is_online_store")) return prefs.getBoolean("is_online_store", false)
        val activeType = prefs.getString("business_type", null)?.uppercase()
        return activeType == type && prefs.getBoolean("is_online", false)
    }
}
