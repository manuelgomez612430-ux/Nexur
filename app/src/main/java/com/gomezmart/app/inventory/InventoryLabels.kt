package com.gomezmart.app.inventory

import android.graphics.Color
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.util.ProductTypeCatalog
import kotlin.math.roundToInt

/** Textos y colores compartidos por la lista, la ficha rápida y las hojas PRO del Inventario. */
object InventoryLabels {

    object C {
        val BG = Color.parseColor("#F6F5FB")
        val INK = Color.parseColor("#111827")
        val MUTED = Color.parseColor("#5B6170")
        val STROKE = Color.parseColor("#ECEAF3")
        val PURPLE = Color.parseColor("#7C3AED")
        val PURPLE_DARK = Color.parseColor("#5B21B6")
        val PURPLE_SOFT = Color.parseColor("#F1EEFB")
        val GREEN = Color.parseColor("#047857")
        val RED = Color.parseColor("#B91C1C")
        val AMBER = Color.parseColor("#B45309")
        val HERO = Color.parseColor("#1E1B4B")
    }

    /** (texto, fondo) de la insignia según el estado. */
    fun statusColors(s: InventoryInsights.Status): Pair<Int, Int> = when (s) {
        InventoryInsights.Status.AGOTADO -> Color.parseColor("#991B1B") to Color.parseColor("#FEE2E2")
        InventoryInsights.Status.POCO -> Color.parseColor("#92400E") to Color.parseColor("#FEF3C7")
        InventoryInsights.Status.POR_VENCER -> Color.parseColor("#9A3412") to Color.parseColor("#FFEDD5")
        InventoryInsights.Status.SIN_MOVERSE -> Color.parseColor("#374151") to Color.parseColor("#F3F4F6")
        InventoryInsights.Status.OK -> Color.parseColor("#065F46") to Color.parseColor("#ECFDF5")
    }

    fun statusName(s: InventoryInsights.Status): String = when (s) {
        InventoryInsights.Status.AGOTADO -> "Agotado"
        InventoryInsights.Status.POCO -> "Poco stock"
        InventoryInsights.Status.POR_VENCER -> "Por vencer"
        InventoryInsights.Status.SIN_MOVERSE -> "Sin moverse"
        InventoryInsights.Status.OK -> "Stock sano"
    }

    /** "Abarrotes · Estante A2", o para prendas y zapatillas "Calzado · Talla 40 · Negro". */
    fun subtitle(p: ProductEntity, withCode: Boolean = false): String {
        val parts = mutableListOf(p.categoria.ifBlank { "General" })
        val type = ProductTypeCatalog.normalizeTypeCode(p.productType)
        if (type == ProductTypeCatalog.TYPE_CLOTHING || type == ProductTypeCatalog.TYPE_SHOES) {
            val attrs = ProductTypeCatalog.decode(p.productAttributes)
            attrs["size"]?.let { parts.add("Talla $it") }
            attrs["color"]?.let { parts.add(it) }
        }
        if (p.location.isNotBlank()) parts.add(p.location.trim())
        if (withCode) {
            p.codigo.split(",").map { it.trim() }.firstOrNull { it.isNotEmpty() }?.let { parts.add("Cód. $it") }
        }
        return parts.joinToString(" · ")
    }

    /** "gana 18%" (verde si es 15 % o más, ámbar si menos); null si falta el costo. */
    fun marginLabel(marginPct: Double?): Pair<String, Int>? {
        val m = marginPct ?: return null
        val pct = (m * 100).roundToInt()
        return "gana $pct%" to if (pct >= 15) C.GREEN else C.AMBER
    }

    fun businessName(ctx: android.content.Context): String {
        val p = ctx.getSharedPreferences("BusinessPrefs", android.content.Context.MODE_PRIVATE)
        return p.getString("PRODUCTS_name", null)?.takeIf { it.isNotBlank() }
            ?: p.getString("business_name", null)?.takeIf { it.isNotBlank() }
            ?: "Mi tienda"
    }
}
