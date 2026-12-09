package com.gomezmart.app.util

import android.content.Context
import android.widget.Toast
import com.google.android.gms.common.moduleinstall.ModuleInstall
import com.google.android.gms.common.moduleinstall.ModuleInstallRequest
import com.google.android.gms.tasks.Task
import com.google.mlkit.common.MlKitException
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning

/**
 * Escáner de códigos de Google (ML Kit code scanner). Usa un módulo de Servicios de Google Play que el
 * teléfono descarga aparte: si aún no está, `startScan()` falla con UNAVAILABLE y antes en varias
 * pantallas no pasaba nada (sin aviso) o salía "No se pudo abrir el escáner" sin explicación.
 *
 * Aquí se pide la descarga del módulo, se explica el motivo y el fallo queda en Crashlytics.
 */
object CodeScannerHelper {

    private const val TAG = "CodeScanner"

    /** Abre el escáner. Los oyentes de éxito del llamador siguen funcionando igual. */
    fun startScan(context: Context, options: GmsBarcodeScannerOptions): Task<Barcode> {
        val appCtx = context.applicationContext
        val scanner = GmsBarcodeScanning.getClient(context, options)
        return scanner.startScan().addOnFailureListener { e ->
            val code = (e as? MlKitException)?.errorCode
            when (code) {
                // El usuario cerró el escáner: no es un error.
                MlKitException.CODE_SCANNER_CANCELLED -> Unit
                MlKitException.UNAVAILABLE, MlKitException.CODE_SCANNER_UNAVAILABLE -> {
                    requestModuleDownload(appCtx)
                    Toast.makeText(
                        appCtx,
                        "Google Play está descargando el escáner. Inténtalo de nuevo en unos segundos.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                MlKitException.CODE_SCANNER_CAMERA_PERMISSION_NOT_GRANTED -> Toast.makeText(
                    appCtx,
                    "Activa el permiso de cámara para Servicios de Google Play y vuelve a intentarlo.",
                    Toast.LENGTH_LONG
                ).show()
                else -> {
                    ErrorReporter.report(TAG, e, "No se pudo abrir el escáner (código ${code ?: "?"})")
                    Toast.makeText(
                        appCtx,
                        "No se pudo abrir el escáner. Actualiza Servicios de Google Play e inténtalo de nuevo.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }

    /** Pide a Google Play el módulo del escáner (sin efecto si ya está instalado). */
    fun requestModuleDownload(context: Context) {
        try {
            val scanner = GmsBarcodeScanning.getClient(context.applicationContext)
            val client = ModuleInstall.getClient(context.applicationContext)
            client.areModulesAvailable(scanner).addOnSuccessListener { res ->
                if (!res.areModulesAvailable()) {
                    client.installModules(ModuleInstallRequest.newBuilder().addApi(scanner).build())
                        .addOnFailureListener { ErrorReporter.report(TAG, it, "Google Play no instaló el módulo del escáner") }
                }
            }
        } catch (e: Exception) {
            ErrorReporter.report(TAG, e, "No se pudo pedir el módulo del escáner")
        }
    }
}
