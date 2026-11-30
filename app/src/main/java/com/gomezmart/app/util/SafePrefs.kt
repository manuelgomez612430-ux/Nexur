package com.gomezmart.app.util

import android.content.SharedPreferences

/**
 * Lecturas numéricas que no cierran la app si la clave quedó guardada con otro tipo.
 *
 * BusinessPrefs se llena desde la nube (login y sincronización en tiempo real): un entero de
 * Firestore llega como Long y un decimal como Double, así que la misma clave puede quedar como
 * Long o Float según el valor. `getFloat` sobre un Long (o al revés) lanza ClassCastException.
 */
object SafePrefs {
    fun number(prefs: SharedPreferences, key: String, default: Double): Double =
        when (val raw = runCatching { prefs.all[key] }.getOrNull()) {
            is Number -> raw.toDouble()
            is String -> raw.toDoubleOrNull() ?: default
            else -> default
        }

    fun float(prefs: SharedPreferences, key: String, default: Float): Float =
        number(prefs, key, default.toDouble()).toFloat()
}
