package com.gomezmart.app.util

/**
 * Avisos de la pantalla de pedidos y deliverys según el código real de Firestore. Antes la lista quedaba
 * vacía sin aviso (error de consulta ignorado) o salía el texto técnico del error. Puro, para tests.
 */
object OrderErrorMessages {

    /** Al cargar la lista de pedidos. */
    fun loadFailure(code: String?): String = when (code) {
        "FAILED_PRECONDITION" -> tr(com.gomezmart.app.R.string.c_la_lista_de_pedidos_se_esta)
        "PERMISSION_DENIED" -> tr(com.gomezmart.app.R.string.c_tu_cuenta_no_tiene_permiso_para)
        "UNAVAILABLE", "DEADLINE_EXCEEDED" -> tr(com.gomezmart.app.R.string.c_sin_conexion_con_el_servidor_los)
        "UNAUTHENTICATED" -> tr(com.gomezmart.app.R.string.c_tu_sesion_vencio_cierra_sesion_y)
        else -> tr(com.gomezmart.app.R.string.c_no_se_pudieron_cargar_los_pedidos)
    }

    /** Al cambiar el estado de un pedido (aceptar, en camino, entregado, cancelar). */
    fun updateFailure(code: String?): String = when (code) {
        "PERMISSION_DENIED" -> tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_cambiar_este)
        "NOT_FOUND" -> tr(com.gomezmart.app.R.string.c_este_pedido_ya_no_existe)
        "UNAVAILABLE", "DEADLINE_EXCEEDED" -> tr(com.gomezmart.app.R.string.c_sin_conexion_el_cambio_no_se)
        "UNAUTHENTICATED" -> tr(com.gomezmart.app.R.string.c_tu_sesion_vencio_cierra_sesion_y)
        else -> tr(com.gomezmart.app.R.string.c_no_se_pudo_actualizar_el_pedido)
    }

    /** Errores que conviene registrar en Crashlytics (los de red son pasajeros). */
    fun shouldReport(code: String?): Boolean = code != "UNAVAILABLE" && code != "DEADLINE_EXCEEDED"
}
