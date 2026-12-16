package com.gomezmart.app.inventory

import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.data.SaleEntity
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt
import com.gomezmart.app.util.tr

/**
 * Cálculos del Inventario sin nada de Android (se prueban en app/src/test):
 * estado de cada producto según sus ventas de los últimos 30 días, resumen del valor de la
 * mercadería, sugerencia de reposición, orden "Más urgente" y resultado del conteo físico.
 */
object InventoryInsights {

    const val DEFAULT_LOW_THRESHOLD = 5
    const val WINDOW_DAYS = 30
    const val RESTOCK_COVER_DAYS = 14
    const val SOON_DAYS = 7
    const val DAY_MS = 86_400_000L

    enum class Status { AGOTADO, POCO, POR_VENCER, SIN_MOVERSE, OK }

    data class ProductInsight(
        val productId: String,
        val stock: Int,
        /** Unidades vendidas en los últimos 30 días. */
        val sold30: Int,
        val salesPerDay: Double,
        /** Días que dura el stock al ritmo actual; null si no se vendió nada en 30 días. */
        val daysLeft: Double?,
        val lastSaleAt: Long?,
        val daysSinceLastSale: Int?,
        /** (precio − costo) / precio; null si falta el precio o el costo. */
        val marginPct: Double?,
        /** Días hasta el vencimiento (negativo = ya venció); null si no tiene fecha. */
        val daysToExpire: Int?,
        val status: Status
    )

    data class Summary(
        val productCount: Int,
        val units: Int,
        val invested: Double,
        val saleValue: Double,
        val potentialProfit: Double,
        val counts: Map<Status, Int>,
        val healthyFraction: Float,
        val lowFraction: Float,
        val outFraction: Float,
        /** Lo que cuesta reponer los agotados y los de poco stock. */
        val urgentRestockCost: Double
    ) {
        fun count(s: Status): Int = counts[s] ?: 0
    }

    data class RestockLine(
        val productId: String,
        val name: String,
        val stock: Int,
        val quantity: Int,
        val unitCost: Double,
        val status: Status,
        val daysLeft: Double?,
        val perWeek: Double
    ) {
        val cost: Double get() = quantity * unitCost
    }

    data class CountResult(
        val counted: Int,
        val total: Int,
        val matching: Int,
        val missingUnits: Int,
        val missingValue: Double,
        val surplusUnits: Int,
        val surplusValue: Double
    ) {
        val differences: Int get() = counted - matching
    }

    // ------------------------------------------------------------------

    /**
     * @param recentSales ventas (de cualquier fecha; solo se cuentan las de los últimos 30 días).
     * @param lastSaleByProduct última venta conocida de cada producto (puede ser más antigua que 30 días).
     */
    fun analyze(
        products: List<ProductEntity>,
        recentSales: List<SaleEntity>,
        lastSaleByProduct: Map<String, Long>,
        lowThreshold: Int,
        now: Long
    ): Map<String, ProductInsight> {
        val from = now - WINDOW_DAYS * DAY_MS
        val sold = HashMap<String, Int>()
        val last = HashMap<String, Long>(lastSaleByProduct)
        for (s in recentSales) {
            if (s.isDeleted || s.productId.isBlank()) continue
            if (s.timestamp > (last[s.productId] ?: Long.MIN_VALUE)) last[s.productId] = s.timestamp
            if (s.timestamp < from || s.timestamp > now) continue
            sold[s.productId] = (sold[s.productId] ?: 0) + s.cantidad.coerceAtLeast(0)
        }
        return products.associate { p ->
            p.id to insightFor(p, sold[p.id] ?: 0, last[p.id], lowThreshold, now)
        }
    }

    fun insightFor(p: ProductEntity, sold30: Int, lastSaleAt: Long?, lowThreshold: Int, now: Long): ProductInsight {
        val perDay = sold30.toDouble() / WINDOW_DAYS
        val daysLeft = if (perDay > 0) max(p.stock, 0) / perDay else null
        val daysSince = lastSaleAt?.let { floor((now - it).toDouble() / DAY_MS).toInt().coerceAtLeast(0) }
        val margin = marginPct(p.precioCosto, p.precioVenta)
        val daysToExpire = if (p.expirationDate > 0) daysUntil(p.expirationDate, now) else null
        val recentlyAdded = p.timestamp > 0 && now - p.timestamp < WINDOW_DAYS * DAY_MS
        val status = when {
            p.stock <= 0 -> Status.AGOTADO
            p.stock <= lowThreshold || (daysLeft != null && daysLeft <= SOON_DAYS) -> Status.POCO
            daysToExpire != null && daysToExpire <= SOON_DAYS -> Status.POR_VENCER
            sold30 == 0 && (lastSaleAt != null || !recentlyAdded) -> Status.SIN_MOVERSE
            else -> Status.OK
        }
        return ProductInsight(p.id, p.stock, sold30, perDay, daysLeft, lastSaleAt, daysSince, margin, daysToExpire, status)
    }

    fun marginPct(cost: Double, price: Double): Double? =
        if (price > 0 && cost > 0) (price - cost) / price else null

    /** Días enteros que faltan (ceil): vence en 5 h = 1 día; ya vencido = negativo o 0. */
    fun daysUntil(time: Long, now: Long): Int = ceil((time - now).toDouble() / DAY_MS).toInt()

    fun summarize(
        products: List<ProductEntity>,
        insights: Map<String, ProductInsight>,
        lowThreshold: Int
    ): Summary {
        val active = products.filter { !it.isDeleted }
        val counts = Status.values().associateWith { 0 }.toMutableMap()
        var urgent = 0.0
        active.forEach { p ->
            val ins = insights[p.id] ?: return@forEach
            counts[ins.status] = (counts[ins.status] ?: 0) + 1
            if (ins.status == Status.AGOTADO || ins.status == Status.POCO) {
                urgent += suggestedQuantity(ins, lowThreshold) * p.precioCosto.coerceAtLeast(0.0)
            }
        }
        val n = active.size
        val out = counts[Status.AGOTADO] ?: 0
        val low = counts[Status.POCO] ?: 0
        val invested = active.sumOf { it.precioCosto.coerceAtLeast(0.0) * it.stock.coerceAtLeast(0) }
        val saleValue = active.sumOf { it.precioVenta.coerceAtLeast(0.0) * it.stock.coerceAtLeast(0) }
        return Summary(
            productCount = n,
            units = active.sumOf { it.stock.coerceAtLeast(0) },
            invested = invested,
            saleValue = saleValue,
            potentialProfit = saleValue - invested,
            counts = counts,
            healthyFraction = if (n == 0) 0f else (n - out - low).toFloat() / n,
            lowFraction = if (n == 0) 0f else low.toFloat() / n,
            outFraction = if (n == 0) 0f else out.toFloat() / n,
            urgentRestockCost = urgent
        )
    }

    /** max(ceil(ventas/día × 14) − stock, umbral − stock, 0). */
    fun suggestedQuantity(ins: ProductInsight, lowThreshold: Int): Int {
        val stock = ins.stock.coerceAtLeast(0)
        val byDemand = ceil(ins.salesPerDay * RESTOCK_COVER_DAYS - 1e-9).toInt() - stock
        return maxOf(byDemand, lowThreshold - stock, 0)
    }

    fun restockList(
        products: List<ProductEntity>,
        insights: Map<String, ProductInsight>,
        lowThreshold: Int
    ): List<RestockLine> = products.asSequence()
        .filter { !it.isDeleted }
        .mapNotNull { p ->
            val ins = insights[p.id] ?: return@mapNotNull null
            val q = suggestedQuantity(ins, lowThreshold)
            if (q <= 0) null else RestockLine(
                p.id, p.nombre, p.stock, q, p.precioCosto.coerceAtLeast(0.0), ins.status, ins.daysLeft, ins.salesPerDay * 7
            )
        }
        .sortedWith(compareBy<RestockLine> { urgencyRank(it.status) }.thenBy { it.daysLeft ?: Double.MAX_VALUE }.thenBy { it.name.lowercase() })
        .toList()

    private fun urgencyRank(s: Status): Int = when (s) {
        Status.AGOTADO -> 0
        Status.POCO -> 1
        Status.POR_VENCER -> 2
        else -> 3
    }

    /** Agotados → poco stock (por días restantes) → por vencer (por días) → el resto por nombre. */
    fun urgencyComparator(insights: Map<String, ProductInsight>): Comparator<ProductEntity> =
        Comparator { a, b ->
            val ia = insights[a.id]; val ib = insights[b.id]
            val ra = ia?.let { urgencyRank(it.status) } ?: 3
            val rb = ib?.let { urgencyRank(it.status) } ?: 3
            if (ra != rb) return@Comparator ra.compareTo(rb)
            val byKey = when (ra) {
                1 -> compareValues(ia?.daysLeft ?: Double.MAX_VALUE, ib?.daysLeft ?: Double.MAX_VALUE)
                    .takeIf { it != 0 } ?: a.stock.compareTo(b.stock)
                2 -> compareValues(ia?.daysToExpire ?: Int.MAX_VALUE, ib?.daysToExpire ?: Int.MAX_VALUE)
                else -> 0
            }
            if (byKey != 0) byKey else a.nombre.lowercase().compareTo(b.nombre.lowercase())
        }

    /** Texto de la insignia de la fila. */
    fun badgeText(ins: ProductInsight): String = when (ins.status) {
        Status.AGOTADO -> "Agotado"
        Status.POCO -> "Quedan ${ins.stock}" + (ins.daysLeft?.let { " · ~${daysLabel(it)}" } ?: "")
        Status.POR_VENCER -> expiryText(ins.daysToExpire ?: 0)
        Status.SIN_MOVERSE -> ins.daysSinceLastSale?.let { tr(com.gomezmart.app.R.string.c_sin_ventas_dias, it) } ?: tr(com.gomezmart.app.R.string.c_sin_ventas_en_30_dias)
        Status.OK -> tr(com.gomezmart.app.R.string.c_en_stock, ins.stock)
    }

    fun daysLabel(days: Double): String {
        val d = max(1, days.roundToInt())
        return if (d == 1) "1 día" else "$d días"
    }

    fun expiryText(days: Int): String = when {
        days < 0 -> "Vencido"
        days == 0 -> tr(com.gomezmart.app.R.string.c_vence_hoy_2)
        days == 1 -> tr(com.gomezmart.app.R.string.c_vence_manana)
        else -> tr(com.gomezmart.app.R.string.c_vence_en_dias, days)
    }

    /** @param counted productId → unidades contadas (solo los ya contados). */
    fun countResult(products: List<ProductEntity>, counted: Map<String, Int>): CountResult {
        val active = products.filter { !it.isDeleted }
        var matching = 0; var missU = 0; var missV = 0.0; var surU = 0; var surV = 0.0; var n = 0
        active.forEach { p ->
            val c = counted[p.id] ?: return@forEach
            n++
            val diff = c - p.stock.coerceAtLeast(0)
            val cost = p.precioCosto.coerceAtLeast(0.0)
            when {
                diff == 0 -> matching++
                diff < 0 -> { missU += -diff; missV += -diff * cost }
                else -> { surU += diff; surV += diff * cost }
            }
        }
        return CountResult(n, active.size, matching, missU, missV, surU, surV)
    }
}
