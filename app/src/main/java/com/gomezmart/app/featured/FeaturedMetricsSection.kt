package com.gomezmart.app.featured

import android.app.Activity
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.R
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

/**
 * Sección «⭐ Destacados en el Mercado» dentro de Métricas (tienda, hotel y préstamos): es el lugar
 * principal para destacar.
 *
 * - Sin destacados: las dos opciones (Destacar productos / Destacar página).
 * - Con productos destacados: cada uno con días restantes, vistas y clics, y «Destacar más».
 * - Página destacada: «Página destacada» (y «Verificada» si la verificación está activa; solo se lee
 *   `marketplace_stores/{uid}_{RUBRO}.isVerified`, la calcula el servidor) con visitas y vistas de 30 días.
 *
 * Se recarga cada vez que la pantalla vuelve a primer plano (p. ej. tras comprar).
 */
class FeaturedMetricsSection private constructor(
    private val activity: Activity,
    private val owner: LifecycleOwner,
    private val businessType: String,
    private val body: LinearLayout
) {
    private var job: Job? = null

    companion object {
        private const val TAG_CARD = "featured_metrics_section"
        private const val MAX_ROWS = 5

        /** Inserta la sección arriba del primer NestedScrollView de [root]. */
        fun attach(activity: Activity, owner: LifecycleOwner, root: View, businessType: String) {
            val user = FirebaseAuth.getInstance().currentUser ?: return
            if (user.isAnonymous) return
            val scroll = findScroll(root) ?: return
            val column = scroll.getChildAt(0) as? LinearLayout ?: return
            if (column.findViewWithTag<View>(TAG_CARD) != null) return
            val d = activity.resources.displayMetrics.density
            val body = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * d).toInt(), (12 * d).toInt(), (14 * d).toInt(), (12 * d).toInt())
            }
            val card = MaterialCardView(activity).apply {
                tag = TAG_CARD
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (10 * d).toInt(); bottomMargin = (6 * d).toInt() }
                radius = 16 * d
                cardElevation = 0f
                strokeWidth = (1 * d).toInt()
                strokeColor = ContextCompat.getColor(activity, R.color.purple_200)
                setCardBackgroundColor(ContextCompat.getColor(activity, R.color.purple_50))
                addView(body)
            }
            column.addView(card, 0)
            val section = FeaturedMetricsSection(activity, owner, businessType, body)
            section.renderLoading()
            owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onResume(owner: LifecycleOwner) = section.load()
                override fun onDestroy(owner: LifecycleOwner) { section.job?.cancel() }
            })
        }

        private fun findScroll(v: View): androidx.core.widget.NestedScrollView? {
            if (v is androidx.core.widget.NestedScrollView) return v
            if (v is ViewGroup) for (i in 0 until v.childCount) findScroll(v.getChildAt(i))?.let { return it }
            return null
        }
    }

    private val d = activity.resources.displayMetrics.density
    private val productWord = when (businessType) {
        "HOTEL" -> "habitaciones"
        "LOANS" -> "servicios"
        else -> "productos"
    }

    private fun load() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        job?.cancel()
        job = owner.lifecycleScope.launch {
            val verifiedAsync = async {
                runCatching {
                    FirebaseFirestore.getInstance().collection("marketplace_stores")
                        .document("${uid}_$businessType").get().await().getBoolean("isVerified") == true
                }.getOrDefault(false)
            }
            val mine = FeaturedApi.myFeatured(businessType)
            val stats = FeaturedApi.businessStats(businessType, 30)
            val verified = verifiedAsync.await()
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (!mine.ok) {
                render(emptyList(), null, verified, error = mine.message)
                return@launch
            }
            render(
                campaigns = FeaturedApi.parseCampaigns(mine.result),
                stats = if (stats.ok) FeaturedApi.parseBusinessStats(stats.result) else null,
                verified = verified,
                error = null
            )
        }
    }

    private fun renderLoading() {
        body.removeAllViews()
        body.addView(title())
        body.addView(text("Cargando…", 12f, R.color.slate_500))
    }

    private fun render(
        campaigns: List<FeaturedApi.MyCampaign>,
        stats: FeaturedApi.BusinessStats?,
        verified: Boolean,
        error: String?
    ) {
        body.removeAllViews()
        body.addView(title())
        val now = System.currentTimeMillis()
        val running = campaigns.filter { it.running && it.featuredUntil > now }
        val products = running.filter { it.kind == FeaturedApi.KIND_PRODUCT }
        val page = running.firstOrNull { it.kind == FeaturedApi.KIND_PAGE }

        if (error != null) body.addView(text(error, 12f, R.color.slate_500))

        // ---- Página ----
        if (page != null) {
            body.addView(chips(buildList {
                add("⭐ Página destacada" to R.color.purple_800)
                if (verified) add("✔ Verificada" to R.color.emerald_700)
            }))
            body.addView(text("Quedan ${daysLeft(page.featuredUntil, now)} · ${page.impressions} vistas · ${page.clicks} clics en Destacados", 12f, R.color.slate_600))
        } else if (verified) {
            body.addView(chips(listOf("✔ Verificada" to R.color.emerald_700)))
        }
        if (stats != null) {
            body.addView(text(
                "Últimos 30 días: ${stats.pageVisits} visitas a tu página · ${stats.productViews} vistas y ${stats.productClicks} clics en tus $productWord",
                12f, R.color.slate_600
            ))
        }

        // ---- Productos destacados ----
        if (products.isNotEmpty()) {
            body.addView(text("Tus $productWord destacados", 13f, R.color.slate_900, bold = true, top = 10))
            products.sortedBy { it.featuredUntil }.take(MAX_ROWS).forEach { c ->
                body.addView(text(
                    "• ${c.name.ifBlank { "Sin nombre" }} — ${daysLeft(c.featuredUntil, now)} · ${c.impressions} vistas · ${c.clicks} clics",
                    12f, R.color.slate_700
                ))
            }
            if (products.size > MAX_ROWS) {
                body.addView(text("y ${products.size - MAX_ROWS} más", 12f, R.color.slate_500))
            }
        } else if (page == null) {
            body.addView(text(
                "Sal primero en todo el Mercado: tus $productWord o tu página aparecen en la fila «Destacados», también en búsquedas y categorías.",
                12f, R.color.slate_600, top = 2
            ))
        }

        // ---- Acciones ----
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (10 * d).toInt() }
        }
        row.addView(button(
            if (products.isEmpty()) "Destacar $productWord" else "Destacar más",
            filled = true
        ) { FeaturedPromoteActivity.start(activity, businessType, open = FeaturedPromoteActivity.OPEN_PRODUCTS) })
        row.addView(button(
            if (page == null) "Destacar página" else "Extender página",
            filled = false
        ) { FeaturedPromoteActivity.start(activity, businessType, open = FeaturedPromoteActivity.OPEN_PAGE) })
        body.addView(row)
        body.addView(text("📈 Ver rendimiento completo ›", 12f, R.color.purple_700, bold = true, top = 8).apply {
            minHeight = (32 * d).toInt()
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { FeaturedPromoteActivity.start(activity, businessType, tab = FeaturedPromoteActivity.TAB_STATS) }
        })
    }

    private fun daysLeft(until: Long, now: Long): String {
        val days = ((until - now + 86_399_999L) / 86_400_000L).toInt().coerceAtLeast(1)
        return if (days == 1) "1 día" else "$days días"
    }

    private fun title() = text("⭐ Destacados en el Mercado", 15f, R.color.purple_800, bold = true)

    private fun text(value: String, size: Float, color: Int, bold: Boolean = false, top: Int = 4) =
        TextView(activity).apply {
            text = value
            textSize = size
            setTextColor(ContextCompat.getColor(activity, color))
            if (bold) setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = (top * d).toInt() }
        }

    private fun chips(items: List<Pair<String, Int>>) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { topMargin = (6 * d).toInt() }
        items.forEach { (label, color) ->
            addView(TextView(activity).apply {
                text = label
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(activity, color))
                setBackgroundResource(R.drawable.bg_featured_stat_tile)
                setPadding((8 * d).toInt(), (3 * d).toInt(), (8 * d).toInt(), (3 * d).toInt())
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { marginEnd = (6 * d).toInt() }
            })
        }
    }

    private fun button(label: String, filled: Boolean, onClick: () -> Unit): MaterialButton {
        val style = if (filled) com.google.android.material.R.attr.materialButtonStyle
        else com.google.android.material.R.attr.materialButtonOutlinedStyle
        return MaterialButton(activity, null, style).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            insetTop = 0
            insetBottom = 0
            minHeight = (44 * d).toInt()
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (filled) marginEnd = (8 * d).toInt()
            }
            setOnClickListener { onClick() }
        }
    }
}
