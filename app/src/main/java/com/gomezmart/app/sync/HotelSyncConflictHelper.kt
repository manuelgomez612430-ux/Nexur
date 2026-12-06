package com.gomezmart.app.sync

/**
 * Reglas puras para sincronización confiable del módulo Hotel (dueño ↔ recepción).
 *
 * - Genera sellos `updatedAt` estrictamente crecientes por entidad en cada edición local,
 *   para que el marcado condicional `WHERE id = :id AND updatedAt = :sentUpdatedAt` nunca
 *   pise una edición concurrente hecha mientras se subía la versión anterior.
 * - Resuelve marcas de tiempo efectivas con compatibilidad total hacia atrás para documentos
 *   antiguos (apps viejas o panel web sin `updatedAt`), cayendo en `syncUpdatedAt` o en el
 *   timestamp heredado de la entidad.
 */
object HotelSyncConflictHelper {

    fun nextLocalUpdatedAt(
        previousUpdatedAt: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        val safeNow = if (nowMs > 0L) nowMs else 1L
        return if (previousUpdatedAt >= safeNow) previousUpdatedAt + 1L else safeNow
    }

    fun resolveLocalUpdatedAt(updatedAt: Long, fallbackTimestamp: Long = 0L): Long {
        return when {
            updatedAt > 0L -> updatedAt
            fallbackTimestamp > 0L -> fallbackTimestamp
            else -> 0L
        }
    }

    fun resolveRemoteUpdatedAt(
        syncUpdatedAtMs: Long,
        remoteUpdatedAt: Long,
        fallbackTimestamp: Long = 0L
    ): Long {
        val explicit = maxOf(syncUpdatedAtMs, remoteUpdatedAt)
        return when {
            explicit > 0L -> explicit
            fallbackTimestamp > 0L -> fallbackTimestamp
            else -> 0L
        }
    }

    fun shouldScheduleRetryAfterConditionalMark(updatedRows: Int): Boolean = updatedRows == 0
}
