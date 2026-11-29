package com.gomezmart.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.gomezmart.app.util.AppUpdateCoordinator

class Updater(private val context: Context) {

    companion object {
        const val UPDATE_REQUEST_CODE = 999

        /**
         * Abre la página de la aplicación directamente en la app de Google Play Store.
         * Si no tiene la app de Play Store instalada, abre el navegador web.
         */
        @JvmOverloads
        fun openPlayStore(context: Context, customUrl: String? = null) {
            val packageName = context.packageName
            val cleanedUrl = customUrl?.trim().orEmpty()

            if (cleanedUrl.isNotEmpty() && !cleanedUrl.contains("play.google.com/store/apps/details?id=$packageName")) {
                try {
                    val customIntent = Intent(Intent.ACTION_VIEW, Uri.parse(cleanedUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    context.startActivity(customIntent)
                    return
                } catch (_: Exception) {}
            }

            val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(marketIntent)
            } catch (_: Exception) {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(cleanedUrl.ifBlank { "https://play.google.com/store/apps/details?id=$packageName" })
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(webIntent)
                } catch (_: Exception) {
                    Toast.makeText(context, "No se pudo abrir Play Store", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    /**
     * Delega al coordinador global y adaptativo [AppUpdateCoordinator].
     * - Con `autoCheck = true`: silencioso sin internet o con red inestable, 1 vez por sesión.
     * - Con `autoCheck = false`: verificación manual desde Ajustes con aviso claro al usuario.
     */
    fun checkAndDownload(autoCheck: Boolean = true) {
        val activity = context as? Activity
        if (activity == null) {
            if (!autoCheck) {
                Toast.makeText(context, "No se pudo abrir el verificador de actualizaciones", Toast.LENGTH_SHORT).show()
            }
            return
        }
        AppUpdateCoordinator.checkForUpdates(activity, autoCheck = autoCheck)
    }
}
