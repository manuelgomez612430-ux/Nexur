package com.gomezmart.app.util

import android.app.Activity
import android.view.LayoutInflater
import android.widget.Button
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.gomezmart.app.R

/**
 * Gestor del diálogo de Novedades (Changelog): muestra lo nuevo de la versión instalada.
 * El contenido vive en res/layout/dialog_changelog.xml; actualízalo en cada versión.
 */
object ChangelogDialogHelper {

    fun show(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_changelog, null)
        dialog.setContentView(view)

        // La insignia muestra siempre la versión instalada.
        runCatching {
            @Suppress("DEPRECATION")
            val versionName = activity.packageManager.getPackageInfo(activity.packageName, 0).versionName
            if (!versionName.isNullOrBlank()) {
                view.findViewById<android.widget.TextView>(R.id.tvChangelogVersion)?.text = "v$versionName"
            }
        }

        view.findViewById<Button>(R.id.btnCloseChangelog)?.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }
}
