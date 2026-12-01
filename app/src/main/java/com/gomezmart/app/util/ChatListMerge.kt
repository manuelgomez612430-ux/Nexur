package com.gomezmart.app.util

/**
 * Lista que muestra el chat abierto.
 *
 * La base local (Room) es la fuente de verdad: cada mensaje que trae se muestra con su estado actual
 * (reloj → ✓ → ✓✓) y en el orden de la consulta (hora y luego id). Solo se agregan al final los mensajes
 * temporales que la pantalla añadió por su cuenta (fotos de chats de pedidos mientras se suben) y que la
 * lista nueva todavía no trae.
 *
 * Antes se conservaban las copias "subiendo" de la lista anterior: un mensaje pendiente se quedaba con el
 * reloj aunque ya estuviera enviado y, al enviar varios seguidos, las copias viejas se apilaban en orden
 * inverso (los nuevos aparecían arriba).
 */
object ChatListMerge {

    fun <T> merge(fromDatabase: List<T>, screenTemps: List<T>, idOf: (T) -> String): List<T> {
        val ids = fromDatabase.mapTo(HashSet()) { idOf(it) }
        return fromDatabase + screenTemps.filter { idOf(it) !in ids }
    }
}
