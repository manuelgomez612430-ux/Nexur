package com.gomezmart.app.util

import android.content.Context
import android.util.Log
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * Lector de la foto del DNI (ML Kit vía Google Play services) como parte del sistema hotelero.
 *
 * El modelo no viene en la app ni se descarga al instalarla: se pide a Google Play services
 * solo cuando el negocio usa el sistema hotelero (al abrir su inicio o el registro de huéspedes).
 * Quien no usa hoteles nunca lo descarga. Más adelante otros sistemas pueden pedirlo igual.
 */
object DniReaderModule {
    private const val TAG = "DniReaderModule"
    @Volatile private var requested = false

    /** Pide la descarga en segundo plano si aún no está en el teléfono. Seguro de llamar varias veces. */
    fun ensureDownloaded(context: Context) {
        if (requested) return
        requested = true
        val appCtx = context.applicationContext
        val recognizer = try {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        } catch (e: Exception) {
            Log.w(TAG, "Lector de DNI no disponible: ${e.message}")
            requested = false
            return
        }
        val client = ModuleInstall.getClient(appCtx)
        client.areModulesAvailable(recognizer)
            .addOnSuccessListener { response ->
                if (response.areModulesAvailable()) {
                    recognizer.close()
                    return@addOnSuccessListener
                }
                val request = ModuleInstallRequest.newBuilder().addApi(recognizer).build()
                client.installModules(request)
                    .addOnSuccessListener { Log.d(TAG, "Descarga del lector de DNI pedida") }
                    .addOnFailureListener { e ->
                        Log.w(TAG, "No se pudo pedir la descarga del lector de DNI: ${e.message}")
                        requested = false
                    }
                    .addOnCompleteListener { recognizer.close() }
            }
            .addOnFailureListener { e ->
                Log.w(TAG, "No se pudo consultar el lector de DNI: ${e.message}")
                requested = false
                recognizer.close()
            }
    }
}
