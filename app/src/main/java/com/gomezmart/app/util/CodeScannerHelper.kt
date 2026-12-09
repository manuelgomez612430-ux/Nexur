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

    /** Qué hacer ante un fallo del escáner. */
    data class FailureAction(
        val userMessage: String?,
        val requestModule: Boolean,
        val report: Boolean
    )

    /** Decide aviso, descarga del módulo y registro según el código de ML Kit. Puro, para tests. */
    fun failureAction(errorCode: Int?): FailureAction = when (errorCode) {
        // El usuario cerró el escáner: no es un error.
        MlKitException.CODE_SCANNER_CANCELLED -> FailureAction(null, requestModule = false, report = false)
        MlKitException.UNAVAILABLE, MlKitException.CODE_SCANNER_UNAVAILABLE -> FailureAction(
            "Google Play está descargando el escáner. Inténtalo de nuevo en unos segundos.",
            requestModule = true, report = false
        )
        MlKitException.CODE_SCANNER_CAMERA_PERMISSION_NOT_GRANTED -> FailureAction(
            "Activa el permiso de cámara para Servicios de Google Play y vuelve a intentarlo.",
            requestModule = false, report = false
        )
        MlKitException.CODE_SCANNER_TASK_IN_PROGRESS -> FailureAction(
            "El escáner ya está abierto. Ciérralo e inténtalo de nuevo.",
            requestModule = false, report = false
        )
        MlKitException.CODE_SCANNER_GOOGLE_PLAY_SERVICES_VERSION_TOO_OLD -> FailureAction(
            "Actualiza Servicios de Google Play para usar el escáner.",
            requestModule = false, report = true
        )
        else -> FailureAction(
            "No se pudo abrir el escáner. Actualiza Servicios de Google Play e inténtalo de nuevo.",
            requestModule = false, report = true
        )
    }

    /** Abre el escáner. Los oyentes de éxito del llamador siguen funcionando igual. */
    fun startScan(context: Context, options: GmsBarcodeScannerOptions): Task<Barcode> {
        val appCtx = context.applicationContext
        val scanner = GmsBarcodeScanning.getClient(context, options)
        return scanner.startScan().addOnFailureListener { e ->
            val code = (e as? MlKitException)?.errorCode
            val action = failureAction(code)
            if (action.requestModule) requestModuleDownload(appCtx)
            if (action.report) ErrorReporter.report(TAG, e, "No se pudo abrir el escáner (código ${code ?: "?"})")
            action.userMessage?.let { Toast.makeText(appCtx, it, Toast.LENGTH_LONG).show() }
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
            }.addOnFailureListener { ErrorReporter.report(TAG, it, "No se pudo consultar el módulo del escáner") }
        } catch (e: Exception) {
            ErrorReporter.report(TAG, e, "No se pudo pedir el módulo del escáner")
        }
    }
}
