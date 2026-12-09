package com.gomezmart.app.util

import android.content.pm.PackageManager

/** Reglas puras del permiso de cámara (para tests). */
object CameraPermissionRules {
    /** Concedido solo si hay respuesta y todas las respuestas son "concedido" (vacío = diálogo cancelado). */
    fun isGranted(grantResults: IntArray): Boolean =
        grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
}
