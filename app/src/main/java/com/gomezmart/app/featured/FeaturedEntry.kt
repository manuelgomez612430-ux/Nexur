package com.gomezmart.app.featured

import android.app.Activity
import android.view.View
import com.google.android.material.button.MaterialButton
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

/**
 * Botones de entrada a «Destacar en el Mercado» desde el sistema de cada negocio.
 * Si el dueño no tiene productos destacados, el botón lo invita a destacar uno.
 */
object FeaturedEntry {

    /**
     * Pone arriba de una pantalla de métricas una tarjeta «Rendimiento en el Mercado» que abre
     * la pestaña Rendimiento (y Destacar). Busca el primer NestedScrollView de [root].
     */
    fun insertMetricsCard(activity: Activity, root: View, businessType: String) {
        if (FirebaseAuth.getInstance().currentUser?.isAnonymous != false) return
        val scroll = findScroll(root) ?: return
        val column = scroll.getChildAt(0) as? android.widget.LinearLayout ?: return
        if (column.findViewWithTag<View>(TAG_CARD) != null) return
        val ctx = activity
        val d = ctx.resources.displayMetrics.density
        val card = com.google.android.material.card.MaterialCardView(ctx).apply {
            tag = TAG_CARD
            layoutParams = android.widget.LinearLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (10 * d).toInt(); bottomMargin = (6 * d).toInt() }
            radius = 16 * d
            cardElevation = 0f
            strokeWidth = (1 * d).toInt()
            strokeColor = androidx.core.content.ContextCompat.getColor(ctx, com.gomezmart.app.R.color.purple_200)
            setCardBackgroundColor(androidx.core.content.ContextCompat.getColor(ctx, com.gomezmart.app.R.color.purple_50))
            isClickable = true
            isFocusable = true
            setOnClickListener { FeaturedPromoteActivity.start(activity, businessType, tab = FeaturedPromoteActivity.TAB_STATS) }
            addView(android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
                addView(android.widget.TextView(ctx).apply {
                    text = "📈 Rendimiento en el Mercado  ›"
                    textSize = 15f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(androidx.core.content.ContextCompat.getColor(ctx, com.gomezmart.app.R.color.purple_800))
                })
                addView(android.widget.TextView(ctx).apply {
                    text = "Visitas a tu página, vistas y clics de tus productos y cómo rinden tus destacados."
                    textSize = 12f
                    setTextColor(androidx.core.content.ContextCompat.getColor(ctx, com.gomezmart.app.R.color.slate_600))
                })
            })
        }
        column.addView(card, 0)
    }

    private const val TAG_CARD = "featured_metrics_entry"

    private fun findScroll(v: View): androidx.core.widget.NestedScrollView? {
        if (v is androidx.core.widget.NestedScrollView) return v
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) findScroll(v.getChildAt(i))?.let { return it }
        }
        return null
    }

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
                promote.text = if (active == 0) "⭐ Destaca un producto y sal primero en el Mercado"
                else "⭐ $active destacado${if (active == 1) "" else "s"} · Destacar más"
            }
    }
}
