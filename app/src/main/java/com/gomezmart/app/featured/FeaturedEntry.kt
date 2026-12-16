package com.gomezmart.app.featured

import android.app.Activity
import android.view.View
import com.google.android.material.button.MaterialButton
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.util.tr

/**
 * Accesos secundarios a «Destacar en el Mercado» (p. ej. Inventario); llevan a la misma pantalla.
 * Si el dueño no tiene productos destacados, el botón lo invita a destacar uno.
 */
object FeaturedEntry {

    // El lugar principal para destacar está en Métricas: ver FeaturedMetricsSection.

    fun bind(activity: Activity, container: View, promote: MaterialButton, stats: MaterialButton, businessType: String) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (uid.isNullOrBlank() || FirebaseAuth.getInstance().currentUser?.isAnonymous == true) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        promote.setOnClickListener {
            FeaturedPromoteActivity.start(activity, businessType, open = FeaturedPromoteActivity.OPEN_PRODUCTS)
        }
        stats.setOnClickListener {
            FeaturedPromoteActivity.start(activity, businessType, tab = FeaturedPromoteActivity.TAB_STATS)
        }
        // Solo igualdad (sin índice compuesto); se filtra la vigencia aquí.
        FirebaseFirestore.getInstance().collection("featured_campaigns")
            .whereEqualTo("ownerUid", uid)
            .limit(100)
            .get()
            .addOnSuccessListener { snap ->
                if (activity.isFinishing || activity.isDestroyed) return@addOnSuccessListener
                val now = Timestamp.now()
                val active = snap.documents.count { d ->
                    d.getString("kind").orEmpty().ifBlank { "PRODUCT" } == "PRODUCT" &&
                        d.getString("businessType").orEmpty().ifBlank { businessType } == businessType &&
                        d.getBoolean("isFeatured") == true &&
                        (d.getTimestamp("featuredUntil")?.let { it > now } == true)
                }
                promote.text = if (active == 0) tr(com.gomezmart.app.R.string.c_destaca_un_producto_y_sal_primero)
                else tr(com.gomezmart.app.R.string.c_destacado_destacar_mas, active, if (active == 1) "" else "s")
            }
    }
}
