package com.gomezmart.app.util

import android.app.Activity
import android.view.LayoutInflater
import android.widget.Button
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.gomezmart.app.R

/**
 * Gestor del diálogo visual de Registro de Cambios y Novedades (Changelog).
 * Muestra detalladamente al usuario las mejoras de seguridad, privacidad,
 * optimización de rendimiento y actualizaciones de módulos del ecosistema GómezMart.
 */
object ChangelogDialogHelper {

    fun show(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_changelog, null)
        dialog.setContentView(view)

        view.findViewById<Button>(R.id.btnCloseChangelog)?.setOnClickListener {
            dialog.dismiss()
        }

        dialog.show()
    }
}
