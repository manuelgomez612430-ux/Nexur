package com.gomezmart.app.util

import android.app.Activity
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.gomezmart.app.data.OrderModel

/**
 * Lo que el negocio ve del comprador en un pedido (pedidos confiables) y el diálogo de motivo
 * obligatorio para rechazar, anular o marcar «No se presentó».
 */
object OrderBuyerTrustUi {

    private fun statInt(order: OrderModel, key: String): Int =
        (order.buyerStats[key] as? Number)?.toInt() ?: 0

    private fun statBool(order: OrderModel, key: String): Boolean = order.buyerStats[key] == true

    /** Nombre para listas y chats: el apodo; el nombre real solo dentro del detalle del pedido. */
    fun publicName(order: OrderModel): String = order.buyerNickname.ifBlank { order.buyerName }

    /** "⚠ Comprador sin verificar" o "3 pedidos recibidos · 1 no se presentó · ✔ celular verificado". Pura. */
    fun trustLine(order: OrderModel): String {
        val parts = mutableListOf<String>()
        if (order.buyerUnverified || (!order.buyerVerified && order.placedVia != "server" && order.buyerStats.isEmpty())) {
            parts.add(tr(com.gomezmart.app.R.string.c_comprador_sin_verificar))
        }
        if (order.buyerStats.isNotEmpty()) {
            val delivered = statInt(order, "delivered")
            val noShow = statInt(order, "noShow")
            parts.add(if (delivered == 1) "1 pedido recibido" else "$delivered pedidos recibidos")
            parts.add(if (noShow == 0) tr(com.gomezmart.app.R.string.c_0_no_se_presento) else tr(com.gomezmart.app.R.string.c_no_se_presento_2, noShow))
            if (statBool(order, "phoneVerified")) parts.add("✔ celular verificado")
            if (statBool(order, "emailVerified")) parts.add("✔ correo verificado")
        }
        return parts.joinToString(" · ")
    }

    /** "💳 Efectivo · 📝 Tocar el timbre". Pura. */
    fun extrasLine(order: OrderModel): String {
        val parts = mutableListOf<String>()
        val pay = when (order.paymentMethod) {
            "YAPE_PLIN" -> "Yape / Plin"
            "CARD_ON_DELIVERY" -> tr(com.gomezmart.app.R.string.c_tarjeta_al_recibir)
            "CASH" -> "Efectivo"
            else -> ""
        }
        if (order.deliveryType == "SHIPPING") {
            parts.add(tr(com.gomezmart.app.R.string.c_envio_a_costo_a_coordinar, listOf(order.deliveryCity, order.deliveryCountry).filter { it.isNotBlank() }.joinToString(", ").ifBlank { "coordinar" }))
        }
        if (pay.isNotEmpty()) parts.add("💳 $pay")
        if (order.buyerPhone.isNotBlank()) parts.add("📞 ${order.buyerPhone}")
        if (order.buyerNote.isNotBlank()) parts.add("📝 ${order.buyerNote}")
        return parts.joinToString("\n")
    }

    fun canMarkNoShow(status: String?): Boolean =
        status in listOf(OrderChatFlowHelper.STATUS_ACCEPTED, OrderChatFlowHelper.STATUS_READY_FOR_PICKUP, OrderChatFlowHelper.STATUS_EN_ROUTE)

    const val NO_SHOW_OPTION = "🚷 El cliente no se presentó / no contestó"

    /**
     * Motivo obligatorio para rechazar o anular. Si el pedido ya fue aceptado, el negocio puede
     * elegir «No se presentó» (afecta la reputación del comprador).
     * onPick(targetStatus, reason): targetStatus es CANCELLED o NO_SHOW.
     */
    fun showSellerReasonDialog(
        activity: Activity,
        currentStatus: String?,
        onPick: (String, String) -> Unit
    ) {
        val pending = OrderChatFlowHelper.normalizeStatus(currentStatus) == OrderChatFlowHelper.STATUS_PENDING
        val options = mutableListOf<String>()
        if (canMarkNoShow(OrderChatFlowHelper.normalizeStatus(currentStatus))) options.add(NO_SHOW_OPTION)
        options.addAll(listOf("Sin stock disponible", "Local cerrado", "No puedo atender ahora", tr(com.gomezmart.app.R.string.c_pedido_sospechoso_o_de_broma), "Otro motivo…"))
        AlertDialog.Builder(activity)
            .setTitle(if (pending) tr(com.gomezmart.app.R.string.c_por_que_rechazas_el_pedido) else tr(com.gomezmart.app.R.string.c_por_que_anulas_el_pedido))
            .setItems(options.toTypedArray()) { _, which ->
                val chosen = options[which]
                when (chosen) {
                    NO_SHOW_OPTION -> confirmNoShow(activity) { onPick(STATUS_NO_SHOW, tr(com.gomezmart.app.R.string.c_el_cliente_no_se_presento)) }
                    "Otro motivo…" -> askFreeReason(activity) { onPick(OrderChatFlowHelper.STATUS_CANCELLED, it) }
                    else -> onPick(OrderChatFlowHelper.STATUS_CANCELLED, chosen)
                }
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_volver), null)
            .show()
    }

    /** Motivo obligatorio cuando el comprador cancela. */
    fun showBuyerReasonDialog(activity: Activity, onPick: (String) -> Unit) {
        val options = arrayOf(tr(com.gomezmart.app.R.string.c_cambie_de_opinion), tr(com.gomezmart.app.R.string.c_pedi_por_error), "Tarda demasiado", "Otro motivo…")
        AlertDialog.Builder(activity)
            .setTitle(tr(com.gomezmart.app.R.string.c_por_que_cancelas_el_pedido))
            .setItems(options) { _, which ->
                if (which == options.lastIndex) askFreeReason(activity, onPick) else onPick(options[which])
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_volver), null)
            .show()
    }

    private fun confirmNoShow(activity: Activity, onYes: () -> Unit) {
        AlertDialog.Builder(activity)
            .setTitle(tr(com.gomezmart.app.R.string.c_marcar_no_se_presento))
            .setMessage(tr(com.gomezmart.app.R.string.c_usalo_solo_si_el_cliente_no))
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_si_no_se_presento)) { _, _ -> onYes() }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
            .show()
    }

    private fun askFreeReason(activity: Activity, onReason: (String) -> Unit) {
        val input = EditText(activity).apply {
            hint = tr(com.gomezmart.app.R.string.c_escribe_el_motivo)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            filters = arrayOf(android.text.InputFilter.LengthFilter(200))
        }
        val pad = (20 * activity.resources.displayMetrics.density).toInt()
        val box = FrameLayout(activity).apply { setPadding(pad, pad / 2, pad, 0); addView(input) }
        AlertDialog.Builder(activity)
            .setTitle(tr(com.gomezmart.app.R.string.c_motivo))
            .setView(box)
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_listo)) { _, _ ->
                val text = input.text.toString().trim()
                if (text.length < 3) {
                    Toast.makeText(activity, tr(com.gomezmart.app.R.string.c_el_motivo_es_obligatorio), Toast.LENGTH_SHORT).show()
                } else {
                    onReason(text)
                }
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
            .show()
    }

    const val STATUS_NO_SHOW = "NO_SHOW"
}
