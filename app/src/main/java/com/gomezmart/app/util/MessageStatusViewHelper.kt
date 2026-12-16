package com.gomezmart.app.util

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import android.widget.ImageView
import androidx.core.widget.ImageViewCompat
import com.gomezmart.app.R

/**
 * Renderizador unificado de estados de entrega estilo WhatsApp en toda la app:
 * - PENDING / UPLOADING -> Reloj (aún no enviado al servidor)
 * - SENT                -> 1 check gris/blanco (en servidor, aún no llega al receptor)
 * - DELIVERED           -> 2 checks grises/blancos (recibido en teléfono del receptor)
 * - READ                -> 2 checks AZULES notorios (leído por el receptor)
 * - FAILED              -> Ícono de alerta roja (tocar para reintentar)
 */
object MessageStatusViewHelper {

    enum class Surface {
        DARK_BUBBLE,   // Burbuja propia morada o overlay oscuro sobre foto
        LIGHT_CARD     // Lista de chats o tarjeta de producto blanca
    }

    fun bind(
        iconView: ImageView?,
        rawStatus: String?,
        isReadFlag: Boolean = false,
        surface: Surface = Surface.DARK_BUBBLE
    ) {
        if (iconView == null) return
        val status = if (isReadFlag) "READ" else (rawStatus ?: "PENDING").uppercase()

        val (drawableRes, tintHex, description) = when (status) {
            "PENDING", "UPLOADING" -> Triple(
                R.drawable.ic_msg_status_clock,
                if (surface == Surface.DARK_BUBBLE) "#E9D5FF" else "#94A3B8",
                "Enviando mensaje"
            )
            "FAILED" -> Triple(
                R.drawable.ic_msg_status_error,
                if (surface == Surface.DARK_BUBBLE) "#FCA5A5" else "#EF4444",
                tr(R.string.c_error_al_enviar_toca_para_reintentar)
            )
            "READ" -> Triple(
                R.drawable.ic_msg_status_check_double,
                // Azul brillante de alto contraste sobre burbuja morada y azul WhatsApp intenso sobre blanco
                if (surface == Surface.DARK_BUBBLE) "#00E5FF" else "#0284C7",
                tr(R.string.c_mensaje_leido)
            )
            "DELIVERED" -> Triple(
                R.drawable.ic_msg_status_check_double,
                if (surface == Surface.DARK_BUBBLE) "#EDE9FE" else "#94A3B8",
                "Mensaje entregado"
            )
            else -> Triple( // SENT
                R.drawable.ic_msg_status_check_single,
                if (surface == Surface.DARK_BUBBLE) "#E9D5FF" else "#94A3B8",
                "Mensaje enviado"
            )
        }

        iconView.visibility = View.VISIBLE
        iconView.setImageResource(drawableRes)
        iconView.contentDescription = description
        ImageViewCompat.setImageTintList(iconView, ColorStateList.valueOf(Color.parseColor(tintHex)))
    }
}
