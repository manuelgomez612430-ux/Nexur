package com.gomezmart.app.util

import android.content.Context
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelChargeEntity
import com.gomezmart.app.data.HotelPaymentEntity
import kotlin.math.roundToLong

/**
 * Reglas comunes para registrar pagos contra una deuda (hotel, deudores, préstamos, Nexi).
 * Un pago nunca puede superar lo pendiente: así la caja y las ganancias no se inflan.
 */
object PaymentGuard {

    /** Compara en céntimos para evitar errores de redondeo con Double. */
    private fun cents(value: Double): Long = (value * 100.0).roundToLong()

    /** true si [amount] supera lo [pending] (más de 1 céntimo de diferencia). */
    fun exceedsPending(amount: Double, pending: Double): Boolean =
        cents(amount) > cents(pending.coerceAtLeast(0.0))

    /** true si ya no queda nada por cobrar. */
    fun isSettled(pending: Double): Boolean = cents(pending) <= 0L

    /** Mensaje claro para mostrar al usuario cuando se intenta pagar de más. */
    fun overpaymentMessage(context: Context, pending: Double): String =
        if (isSettled(pending)) {
            tr(com.gomezmart.app.R.string.c_esta_cuenta_ya_esta_pagada_no)
        } else {
            tr(com.gomezmart.app.R.string.c_el_pago_no_puede_ser_mayor, CurrencyManager.format(pending.coerceAtLeast(0.0), context))
        }

    /** Total pagado de una reserva de hotel (misma regla que la ficha del huésped). */
    fun hotelTotalPaid(booking: HotelBookingEntity, payments: List<HotelPaymentEntity>): Double {
        // Si hay pagos registrados, ese es el historial oficial; si no, el adelanto del check-in.
        val effectiveDeposit = if (payments.isEmpty()) booking.deposit else 0.0
        return payments.sumOf { it.amount } + effectiveDeposit
    }

    /** Saldo pendiente de una reserva: estancia + consumos - pagos. Nunca negativo. */
    fun hotelPendingBalance(
        booking: HotelBookingEntity,
        charges: List<HotelChargeEntity>,
        payments: List<HotelPaymentEntity>
    ): Double {
        val totalAccount = booking.totalAmount + charges.sumOf { it.amount }
        return (totalAccount - hotelTotalPaid(booking, payments)).coerceAtLeast(0.0)
    }
}
