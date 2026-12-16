package com.gomezmart.app.view

import android.graphics.Typeface
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.gomezmart.app.R
import com.gomezmart.app.util.tr

/**
 * Sección "Detalles del producto" (talla, color, marca, garantía…) en la ficha del Mercado.
 * Se inserta justo debajo de la descripción; si el producto no tiene detalles, no se muestra.
 */
object ProductDetailsSectionBinder {

    private const val SECTION_TAG = "product_details_section"

    fun bind(anchor: TextView, rows: List<Pair<String, String>>) {
        val parent = anchor.parent as? ViewGroup ?: return
        val existing = parent.findViewWithTag<LinearLayout>(SECTION_TAG)
        if (rows.isEmpty()) {
            existing?.visibility = View.GONE
            return
        }
        val section = existing ?: createSection(anchor, parent)
        section.visibility = View.VISIBLE
        while (section.childCount > 1) section.removeViewAt(1)
        rows.forEach { (label, value) -> section.addView(row(section, label, value)) }
    }

    private fun createSection(anchor: TextView, parent: ViewGroup): LinearLayout {
        val ctx = anchor.context
        val section = LinearLayout(ctx).apply {
            tag = SECTION_TAG
            orientation = LinearLayout.VERTICAL
        }
        section.addView(TextView(ctx).apply {
            text = tr(R.string.c_detalles_del_producto)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(ctx, R.color.slate_900))
        })
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(anchor, 20) }
        parent.addView(section, parent.indexOfChild(anchor) + 1, params)
        return section
    }

    private fun row(section: LinearLayout, label: String, value: String): View {
        val ctx = section.context
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(section, 6), 0, dp(section, 6))
            addView(TextView(ctx).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(ContextCompat.getColor(ctx, R.color.slate_500))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.4f))
            addView(TextView(ctx).apply {
                text = value
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(ContextCompat.getColor(ctx, R.color.slate_900))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f))
        }
    }

    private fun dp(view: View, v: Int): Int = (v * view.resources.displayMetrics.density).toInt()
}
