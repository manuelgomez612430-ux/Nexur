package com.gomezmart.app.util

import android.util.Log
import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlin.coroutines.cancellation.CancellationException

/**
 * Para errores que la app puede tolerar (no deben cerrar la pantalla) pero que no deben
 * desaparecer en silencio: quedan en Logcat y llegan a Crashlytics como error no fatal.
 *
 * Usar en lugar de `catch (e: Exception) {}` cuando se pierde una escritura de datos
 * (préstamos, cuentas, ventas, sincronización, borrado de datos del usuario).
 */
object ErrorReporter {
    fun report(tag: String, error: Throwable, message: String = "") {
        // Cancelar una corrutina es un flujo normal, no un error.
        if (error is CancellationException) return
        Log.w(tag, message.ifBlank { error.message ?: error.javaClass.simpleName }, error)
        try {
            val crashlytics = FirebaseCrashlytics.getInstance()
            if (message.isNotBlank()) crashlytics.log("$tag: $message")
            crashlytics.recordException(error)
        } catch (_: Exception) {
            // Crashlytics no disponible (tests o Firebase sin inicializar): basta con Logcat.
        }
    }
}
