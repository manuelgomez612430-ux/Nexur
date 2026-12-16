package com.gomezmart.app.util

import android.content.Context
import android.view.View
import android.widget.Toast
import com.google.firebase.auth.FirebaseAuth

/**
 * Bloqueo de acciones del dueño sobre su propio negocio cuando lo visita como cliente
 * (seguirse, comprar, reservar, pedir delivery, solicitar préstamo, calificarse o chatear consigo).
 */
object OwnBusinessGuard {

    const val MESSAGE = "🏪 Es tu propio negocio"

    fun isOwnBusiness(storeOwnerUid: String?): Boolean {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return false
        return !storeOwnerUid.isNullOrBlank() && uid == storeOwnerUid
    }

    fun notifyBlocked(context: Context, action: String? = null) {
        val msg = if (action.isNullOrBlank()) MESSAGE else tr(com.gomezmart.app.R.string.c_no_puedes, MESSAGE, action)
        Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
    }

    /** Muestra el botón atenuado y reemplaza su acción por el aviso "Es tu propio negocio". */
    fun lock(view: View?, action: String? = null) {
        if (view == null) return
        view.alpha = 0.45f
        view.setOnClickListener { notifyBlocked(it.context, action) }
    }
}
