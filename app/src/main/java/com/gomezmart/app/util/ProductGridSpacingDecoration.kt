package com.gomezmart.app.util

import android.graphics.Rect
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager

/**
 * Separación uniforme para grillas de productos (normal o escalonada): `spacingDp` entre tarjetas.
 * Cada tarjeta recibe la mitad del espacio por lado, así el hueco entre dos tarjetas es `spacingDp`.
 */
class ProductGridSpacingDecoration(spacingDp: Float, density: Float) : RecyclerView.ItemDecoration() {

    private val half = (spacingDp * density / 2f).toInt()

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        outRect.set(half, half, half, half)
    }

    companion object {
        /** Aplica la decoración una sola vez (evita duplicarla al reconfigurar la lista). */
        fun applyTo(recyclerView: RecyclerView, spacingDp: Float = 10f) {
            for (i in 0 until recyclerView.itemDecorationCount) {
                if (recyclerView.getItemDecorationAt(i) is ProductGridSpacingDecoration) return
            }
            recyclerView.addItemDecoration(
                ProductGridSpacingDecoration(spacingDp, recyclerView.resources.displayMetrics.density)
            )
        }

        /** StaggeredGridLayoutManager(2, VERTICAL) con GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS. */
        fun staggeredTwoColumns(): StaggeredGridLayoutManager =
            StaggeredGridLayoutManager(2, StaggeredGridLayoutManager.VERTICAL).apply {
                gapStrategy = StaggeredGridLayoutManager.GAP_HANDLING_MOVE_ITEMS_BETWEEN_SPANS
            }
    }
}
