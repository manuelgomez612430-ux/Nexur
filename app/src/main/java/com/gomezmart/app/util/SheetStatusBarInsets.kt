package com.gomezmart.app.util

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.material.bottomsheet.BottomSheetDialog

/**
 * Hojas a pantalla completa en edge-to-edge: cuando la hoja llega arriba, su contenido quedaba bajo
 * la barra de estado (hora/notificaciones) y cortaba el título, la X o el saldo. Suma a [content]
 * el alto de la barra de estado que la hoja tiene encima (0 si la hoja no llega arriba).
 */
object SheetStatusBarInsets {
    /** Para hojas sin OnShowListener propio. */
    fun apply(dialog: BottomSheetDialog, content: View) {
        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?: return@setOnShowListener
            attach(dialog, sheet, content)
        }
    }

    /** Llamar desde un OnShowListener existente, con la hoja ya creada. */
    fun attach(dialog: BottomSheetDialog, sheet: View, content: View) {
        val basePadTop = content.paddingTop
        val root = dialog.window?.decorView ?: sheet
        var statusTop = ViewCompat.getRootWindowInsets(root)
            ?.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())?.top ?: 0
        fun update() {
            // Posición en pantalla: la hoja puede tener margen superior propio (Planes).
            val loc = IntArray(2)
            sheet.getLocationOnScreen(loc)
            val overlap = (statusTop - loc[1]).coerceAtLeast(0)
            val target = basePadTop + overlap
            if (content.paddingTop != target) {
                content.setPadding(content.paddingLeft, target, content.paddingRight, content.paddingBottom)
            }
        }
        root.viewTreeObserver.addOnGlobalLayoutListener {
            ViewCompat.getRootWindowInsets(root)
                ?.getInsets(WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout())
                ?.top?.let { statusTop = it }
            update()
        }
        sheet.post { update() }
    }
}
