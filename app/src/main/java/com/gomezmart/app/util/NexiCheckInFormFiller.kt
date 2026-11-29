package com.gomezmart.app.util

/**
 * Interfaz que implementan las actividades de Check-In del hotel para permitir
 * que Nexi actúe como copiloto en pantalla y complete los campos dictados por voz o texto.
 */
interface NexiCheckInFormFiller {
    fun fillGuestData(
        name: String? = null,
        doc: String? = null,
        phone: String? = null,
        origin: String? = null
    ): Boolean
}
