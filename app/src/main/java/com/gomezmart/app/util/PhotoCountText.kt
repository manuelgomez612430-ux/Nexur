package com.gomezmart.app.util

/** Textos de las etiquetas de cantidad de fotos (sin dependencias de Android, probados con tests JVM). */
object PhotoCountText {
    /** Galería deslizable: "📷 2/3" = viendo la foto 2 de 3 (vacío si hay 0 o 1 foto). */
    fun pill(current: Int, total: Int): String =
        if (total <= 1) "" else "📷 ${(current + 1).coerceIn(1, total)}/$total"

    /** Tarjeta (no deslizable): "📷 3" = el producto tiene 3 fotos (vacío si hay 0 o 1). */
    fun available(total: Int): String =
        if (total <= 1) "" else "📷 $total"

    /** Texto para lectores de pantalla. */
    fun description(current: Int?, total: Int): String =
        if (current == null) "$total fotos" else tr(com.gomezmart.app.R.string.c_foto_de, current + 1, total)
}
