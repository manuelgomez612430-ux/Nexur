package com.gomezmart.app.util

/**
 * Reglas puras para el indicador en tiempo real de "escribiendo..." estilo WhatsApp:
 * - Ventana de expiración automática (TTL) para evitar estados atascados si el otro usuario pierde red.
 * - Tolerancia a desfase de reloj entre dispositivos.
 * - Throttling de latidos (heartbeat) para minimizar escrituras en Firestore.
 */
object ChatTypingHelper {

    /** Tiempo máximo que se considera activo un latido de escritura sin renovación. */
    const val TYPING_TTL_MS = 6_500L

    /** Intervalo mínimo entre envíos de "estoy escribiendo" mientras el usuario teclea. */
    const val HEARTBEAT_INTERVAL_MS = 3_500L

    /** Tiempo de inactividad tras la última tecla para enviar "dejó de escribir". */
    const val IDLE_STOP_DELAY_MS = 2_800L

    /**
     * Calcula cuántos milisegundos le quedan de vigencia a un timestamp de escritura remoto.
     * Retorna 0L si no está escribiendo o si ya expiró.
     */
    fun remainingActiveMs(typingTimestampMs: Long, nowMs: Long): Long {
        if (typingTimestampMs <= 0L) return 0L
        val elapsed = nowMs - typingTimestampMs
        return when {
            elapsed >= TYPING_TTL_MS -> 0L
            // Si el reloj local va ligeramente atrasado respecto al servidor, mantener vigencia completa
            elapsed < 0L -> TYPING_TTL_MS
            else -> (TYPING_TTL_MS - elapsed).coerceAtLeast(0L)
        }
    }

    /** Indica si corresponde emitir un nuevo latido de escritura al servidor. */
    fun shouldSendHeartbeat(isCurrentlyMarkedTyping: Boolean, lastSentAtMs: Long, nowMs: Long): Boolean {
        if (!isCurrentlyMarkedTyping) return true
        return (nowMs - lastSentAtMs) >= HEARTBEAT_INTERVAL_MS
    }
}
