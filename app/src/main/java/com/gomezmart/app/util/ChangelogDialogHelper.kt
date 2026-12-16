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

        // La insignia muestra la etiqueta de lanzamiento en lugar del número de versión.
        view.findViewById<android.widget.TextView>(R.id.tvChangelogVersion)?.text = tr(R.string.c_acceso_anticipado)

        view.findViewById<Button>(R.id.btnCloseChangelog)?.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }
}
