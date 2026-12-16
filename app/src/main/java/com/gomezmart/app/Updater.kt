package com.gomezmart.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import com.gomezmart.app.util.AppUpdateCoordinator
import com.gomezmart.app.util.tr

class Updater(private val context: Context) {

    companion object {
        const val UPDATE_REQUEST_CODE = 999

        /**
         * Valida que una URL de actualización remota apunte únicamente a la ficha oficial de
         * GoMezMart / Nexur en Google Play (lista blanca estricta contra phishing/redirección).
         */
        fun resolveSafePlayStoreUrl(context: Context, rawUrl: String?): String {
            val defaultUrl = "https://play.google.com/store/apps/details?id=com.naxor.app"
            val cleaned = rawUrl?.trim().orEmpty()
            if (cleaned.isEmpty()) return defaultUrl
            val allowedPackages = setOf("com.naxor.app", context.packageName)
            val allowedExact = allowedPackages.flatMap { pkg ->
                listOf(
                    "https://play.google.com/store/apps/details?id=$pkg",
                    "market://details?id=$pkg"
                )
            }.toSet()
            return if (cleaned in allowedExact) cleaned else defaultUrl
        }

        /**
         * Abre la página de la aplicación directamente en la app de Google Play Store.
         * Si no tiene la app de Play Store instalada, abre el navegador web.
         */
        @JvmOverloads
        fun openPlayStore(context: Context, customUrl: String? = null) {
            val packageName = context.packageName
            val safeWebUrl = resolveSafePlayStoreUrl(context, customUrl)
                .takeIf { it.startsWith("https://") }
                ?: "https://play.google.com/store/apps/details?id=$packageName"

            val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$packageName")).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            try {
                context.startActivity(marketIntent)
            } catch (_: Exception) {
                val webIntent = Intent(
                    Intent.ACTION_VIEW,
                    Uri.parse(safeWebUrl)
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                try {
                    context.startActivity(webIntent)
                } catch (_: Exception) {
                    Toast.makeText(context, tr(R.string.c_no_se_pudo_abrir_play_store), Toast.LENGTH_SHORT).show()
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
                Toast.makeText(context, tr(R.string.c_no_se_pudo_abrir_el_verificador), Toast.LENGTH_SHORT).show()
            }
            return
        }
        AppUpdateCoordinator.checkForUpdates(activity, autoCheck = autoCheck)
    }
}
