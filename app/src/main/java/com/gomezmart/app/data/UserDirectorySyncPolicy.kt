package com.gomezmart.app.data

/**
 * Cuándo bajar el directorio de usuarios COMPLETO (`user_directory`).
 *
 * Una carga completa lee un documento por cada usuario de la app, así que su costo crece con
 * usuarios × usuarios. Los cambios del día a día ya llegan por el listener de `updatedAt > cursor`;
 * la carga completa solo sirve para podar cuentas borradas mientras la app estaba cerrada.
 * - Automática: cada 7 días (antes cada 3).
 * - Al deslizar para refrescar: como máximo una vez cada 15 minutos. Antes cada gesto leía a todos
 *   los usuarios, y cualquiera podía repetirlo sin límite.
 */
object UserDirectorySyncPolicy {
    const val FULL_REFRESH_INTERVAL_MS = 7L * 24 * 60 * 60 * 1000
    const val MANUAL_REFRESH_COOLDOWN_MS = 15L * 60 * 1000

    fun needsFullRefresh(lastFullAt: Long, cursor: Long, now: Long): Boolean {
        if (lastFullAt <= 0L || cursor <= 0L) return true
        val age = now - lastFullAt
        // Reloj cambiado hacia atrás (edad negativa): mejor recargar.
        return age !in 0..FULL_REFRESH_INTERVAL_MS
    }

    fun allowManualFullRefresh(lastFullAt: Long, now: Long): Boolean {
        if (lastFullAt <= 0L) return true
        val age = now - lastFullAt
        return age !in 0 until MANUAL_REFRESH_COOLDOWN_MS
    }
}
