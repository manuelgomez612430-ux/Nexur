package com.gomezmart.app.util

/**
 * Avisos de la pantalla de pedidos y deliverys según el código real de Firestore. Antes la lista quedaba
 * vacía sin aviso (error de consulta ignorado) o salía el texto técnico del error. Puro, para tests.
 */
object OrderErrorMessages {

    /** Al cargar la lista de pedidos. */
    fun loadFailure(code: String?): String = when (code) {
        "FAILED_PRECONDITION" -> "La lista de pedidos se está preparando en el servidor. Vuelve a abrirla en unos minutos."
        "PERMISSION_DENIED" -> "Tu cuenta no tiene permiso para ver estos pedidos."
        "UNAVAILABLE", "DEADLINE_EXCEEDED" -> "Sin conexión con el servidor. Los pedidos se cargarán al volver la conexión."
        "UNAUTHENTICATED" -> "Tu sesión venció. Cierra sesión y vuelve a entrar."
        else -> "No se pudieron cargar los pedidos. Inténtalo de nuevo."
    }

    /** Al cambiar el estado de un pedido (aceptar, en camino, entregado, cancelar). */
    fun updateFailure(code: String?): String = when (code) {
        "PERMISSION_DENIED" -> "No tienes permiso para cambiar este pedido (o ya cambió de estado). Actualiza la lista."
        "NOT_FOUND" -> "Este pedido ya no existe."
        "UNAVAILABLE", "DEADLINE_EXCEEDED" -> "Sin conexión. El cambio no se guardó; inténtalo de nuevo."
        "UNAUTHENTICATED" -> "Tu sesión venció. Cierra sesión y vuelve a entrar."
        else -> "No se pudo actualizar el pedido. Inténtalo de nuevo."
    }

    /** Errores que conviene registrar en Crashlytics (los de red son pasajeros). */
    fun shouldReport(code: String?): Boolean = code != "UNAVAILABLE" && code != "DEADLINE_EXCEEDED"
}
