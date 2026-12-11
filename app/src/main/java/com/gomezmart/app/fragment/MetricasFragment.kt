package com.gomezmart.app.fragment

import android.content.Intent
import android.graphics.Color
import android.widget.LinearLayout
import com.gomezmart.app.DeudoresActivity
import com.gomezmart.app.GastosActivity
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.featured.FeaturedApi
import com.gomezmart.app.featured.FeaturedPromoteActivity
import com.gomezmart.app.performance.BasePerformanceFragment
import com.gomezmart.app.performance.PerformancePeriod
import com.gomezmart.app.performance.PerformanceUi
import com.gomezmart.app.performance.PerformanceUi.Palette
import com.gomezmart.app.performance.PerformanceUi.Tile
import com.gomezmart.app.performance.StorePerformanceEngine
import com.gomezmart.app.performance.StorePerformanceEngine.Insight
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date

/**
 * Rendimiento de la Tienda (rediseño 2026-12): ganancia real con comparación, salud del negocio,
 * avisos accionables, ventas por día, productos que más dejan, inventario, Mercado y dinero.
 * Lo avanzado (12 meses, ranking completo y PDF) es de los planes de pago.
 */
class MetricasFragment : BasePerformanceFragment() {

    override val system = "PRODUCTS"
    override val defaultName = "Mi tienda"

    private data class Market(val views: Int, val clicks: Int, val pageVisits: Int, val orders: Int, val delivered: Int, val deliveredAmount: Double)

    override suspend fun buildContent(into: LinearLayout, period: PerformancePeriod, isPaid: Boolean): List<Pair<String, String>> = coroutineScope {
        val ctx = requireContext().applicationContext
        val db = AppDatabase.getDatabase(ctx)
        val marketAsync = async { loadMarket(period) }
        val r = withContext(Dispatchers.IO) {
            StorePerformanceEngine.money = { v -> com.gomezmart.app.util.CurrencyManager.format(v, ctx) }
            StorePerformanceEngine.compute(
                sales = db.saleDao().allSales,
                products = db.productDao().allProducts,
                allExpenses = db.expenseDao().getAllExpenses(),
                debtors = db.debtorDao().getAllDebtors(),
                payable = db.businessDebtDao().getTotalOwed() ?: 0.0,
                from = period.from, to = period.to, prevFrom = period.prevFrom, prevTo = period.prevTo,
                now = System.currentTimeMillis()
            )
        }
        val market = marketAsync.await()
        val cur = r.current
        val prev = r.previous

        // 1. Ganancia real
        into.addView(ui.hero(
            theme = PerformanceUi.HERO_STORE,
            label = "Ganancia real " + period.heroSuffix(),
            amount = money(cur.netProfit),
            delta = StorePerformanceEngine.pctChange(cur.netProfit, prev.netProfit),
            seriesNow = if (period.days > 1) r.dailyCurrent else emptyList(),
            seriesBefore = if (period.days > 1) r.dailyPrevious else emptyList(),
            stats = listOf("Ventas" to money(cur.revenue), "Costo + gastos" to money(cur.cost + cur.expenses), "Margen" to "${cur.marginPct}%"),
            footnote = when {
                cur.isEmpty && prev.isEmpty -> "Aún no hay ventas en este periodo. Registra una venta y aquí verás tu ganancia."
                period.days > 1 -> "Línea punteada: ${period.compareLabel().removePrefix("vs ")} a la misma altura"
                else -> null
            }
        ,
            deltaSuffix = period.compareLabel()
        ))

        // 2. Salud
        into.addView(ui.healthCard(r.health.score, r.health.label, r.health.signals))

        // 3. Avisos
        if (r.insights.isNotEmpty()) {
            into.addView(ui.dismissiblePanel("insights_hidden_PRODUCTS", "Lo que debes saber", r.insights.map { ins ->
                val (label, action) = actionFor(ins)
                ui.insightRow(ins.text, label, action)
            }))
        }

        // 4. Ventas por día de la semana
        into.addView(ui.card().apply {
            addView(ui.titleRow("Ventas por día", "Morado: ahora · claro: antes"))
            if (cur.revenue <= 0 && prev.revenue <= 0) addView(ui.empty("Sin ventas para graficar en este periodo."))
            else addView(ui.bars(listOf("Lun", "Mar", "Mié", "Jue", "Vie", "Sáb", "Dom"), r.weekdayCurrent.toList(), r.weekdayPrevious.toList(), Palette.PURPLE, Color.parseColor("#DDD6FE")))
            val peak = r.peakHour?.let { "Hora pico: ${hourLabel(it)} – ${hourLabel((it + 2) % 24)}" }
            val ticketDelta = cur.avgTicket - prev.avgTicket
            val ticket = "Ticket promedio ${money(cur.avgTicket)}" + if (prev.tickets > 0 && kotlin.math.abs(ticketDelta) >= 0.05) " (${if (ticketDelta >= 0) "▲" else "▼"} ${money(kotlin.math.abs(ticketDelta))})" else ""
            addView(ui.text(listOfNotNull(peak, ticket, "${cur.tickets} ventas").joinToString(" · "), 12f, Palette.MUTED))
        })

        // 5. Productos que más dejan
        into.addView(ui.card().apply {
            addView(ui.titleRow("Productos que más te dejan", "por ganancia"))
            val list = r.topByProfit.filter { it.revenue > 0 }
            if (list.isEmpty()) addView(ui.empty("Cuando vendas, aquí verás qué productos te dejan más dinero."))
            val maxProfit = list.firstOrNull()?.profit?.coerceAtLeast(0.01) ?: 1.0
            list.take(if (isPaid) 10 else 3).forEachIndexed { i, p ->
                val marginColor = if (p.marginPct >= 20) Palette.GREEN else Palette.AMBER
                val right = android.text.SpannableStringBuilder(money(p.profit)).append(" · ")
                val start = right.length
                right.append("${p.marginPct}%")
                right.setSpan(android.text.style.ForegroundColorSpan(marginColor), start, right.length, 0)
                addView(ui.rankRow("${i + 1}. ${p.name}", right, (p.profit / maxProfit).toFloat()))
            }
            if (!isPaid && list.size > 3) {
                addView(ui.text("🔒 Ver los ${minOf(list.size, 10)} mejores y sus márgenes con un plan de pago", 12.5f, Palette.PURPLE, bold = true).apply {
                    minHeight = ui.dp(36); gravity = android.view.Gravity.CENTER_VERTICAL
                    setOnClickListener { openPlans() }
                })
            }
        })

        // 6. Inventario
        val inv = r.inventory
        into.addView(ui.card().apply {
            addView(ui.title("Inventario"))
            addView(ui.tiles(listOf(
                Tile("Capital en stock", money(inv.capitalAtCost), "a precio de costo"),
                Tile("Te alcanza para", inv.coverDays?.let { "$it días" } ?: "—", "al ritmo de 30 días"),
                Tile("Por agotarse", "${inv.runningOut.size} productos", "en 7 días o menos", if (inv.runningOut.isNotEmpty()) Palette.RED else Palette.INK, if (inv.runningOut.isNotEmpty()) Color.parseColor("#FEF2F2") else Palette.BG_SOFT),
                Tile("Sin vender +30 días", "${inv.dormantCount} · ${money(inv.dormantCapital)}", "capital detenido", if (inv.dormantCount > 0) Palette.AMBER else Palette.INK, if (inv.dormantCount > 0) Color.parseColor("#FFFBEB") else Palette.BG_SOFT)
            )))
        })

        // 7. Mercado de GoMezMart
        if (market != null) {
            into.addView(ui.card().apply {
                addView(ui.titleRow("Tu tienda en el Mercado", period.heroSuffix().removePrefix("de ")))
                val steps = listOf(
                    "${market.views + market.pageVisits} visitas a tu tienda y productos",
                    "${market.clicks} interesados (carrito, pedido o chat)",
                    "${market.orders} pedidos",
                    "${market.delivered} entregados"
                )
                val values = listOf(market.views + market.pageVisits, market.clicks, market.orders, market.delivered)
                val top = values.first().coerceAtLeast(1)
                val shades = listOf("#EDE9FE", "#C4B5FD", "#8B5CF6", "#5B21B6")
                steps.forEachIndexed { i, s ->
                    addView(ui.rankRow(s, "", (values[i].toFloat() / top).coerceAtLeast(0.04f), Color.parseColor(shades[i]), Palette.BG_SOFT))
                }
                if (market.deliveredAmount > 0) {
                    addView(ui.highlight("${money(market.deliveredAmount)} vendidos por el Mercado de GoMezMart. Son clientes que llegaron por la app."))
                } else {
                    addView(ui.text("Destaca tus productos para aparecer primero en el Mercado.", 12.5f, Palette.MUTED))
                }
            })
        }

        // 8. Dinero
        into.addView(ui.card().apply {
            addView(ui.title("Dinero que entra y sale"))
            val colors = listOf(Color.parseColor("#059669"), Color.parseColor("#2563EB"), Color.parseColor("#F59E0B"), Color.parseColor("#DB2777"), Color.parseColor("#64748B"))
            if (r.paymentMix.isNotEmpty()) {
                addView(ui.stacked(r.paymentMix.take(5).mapIndexed { i, (k, v) -> Triple(k, v, colors[i]) }) { money(it) })
            }
            addView(ui.tiles(listOf(
                Tile("Te deben (fiados)", money(r.receivable), if (r.oldReceivable > 0) "${money(r.oldReceivable)} hace +30 días" else null, Palette.GREEN, noteColor = Palette.AMBER),
                Tile("Debes a proveedores", money(r.payable), null, if (r.payable > 0) Palette.RED else Palette.INK),
                Tile("Gastos del negocio", money(cur.expenses), StorePerformanceEngine.pctChange(cur.expenses, prev.expenses)?.let { "${if (it >= 0) "▲" else "▼"} ${kotlin.math.abs(it)}% ${period.compareLabel()}" }),
                Tile("Unidades vendidas", cur.units.toString(), null)
            )))
        })

        // 9. Avanzado (planes de pago)
        if (isPaid) {
            into.addView(ui.card().apply {
                addView(ui.titleRow("Últimos 12 meses", "ganancia real"))
                val months = r.monthly
                if (months.all { it.second.isEmpty }) addView(ui.empty("Aún no hay historial suficiente."))
                else addView(ui.bars(months.map { it.first }, months.map { it.second.netProfit.coerceAtLeast(0.0) }, null, Palette.PURPLE, Palette.PURPLE_SOFT,
                    months.map { compact(it.second.netProfit) }))
                val best = months.maxByOrNull { it.second.netProfit }
                if (best != null && best.second.netProfit > 0) addView(ui.text("Tu mejor mes: ${best.first} con ${money(best.second.netProfit)} de ganancia.", 12f, Palette.MUTED))
            })
        } else {
            into.addView(ui.lockedCard("Compara 12 meses y descarga tu reporte",
                "Tu ganancia mes a mes, tu mejor temporada, el ranking completo de productos y un PDF para tu banco o socio.") { openPlans() })
        }

        // Reporte PDF
        buildList {
            add("" to "Resumen")
            add("Ventas" to money(cur.revenue))
            add("Costo de lo vendido" to money(cur.cost))
            add("Gastos del negocio" to money(cur.expenses))
            add("Ganancia real" to money(cur.netProfit))
            add("Margen" to "${cur.marginPct}%")
            add("Ventas (tickets)" to cur.tickets.toString())
            add("Ticket promedio" to money(cur.avgTicket))
            StorePerformanceEngine.pctChange(cur.netProfit, prev.netProfit)?.let { add("Ganancia ${period.compareLabel()}" to "${if (it >= 0) "+" else ""}$it%") }
            add("Salud del negocio" to "${r.health.score}/100 (${r.health.label})")
            add("" to "Productos que más dejan")
            r.topByProfit.filter { it.revenue > 0 }.take(10).forEach { add(it.name to "${money(it.profit)} · ${it.marginPct}%") }
            add("" to "Inventario y dinero")
            add("Capital en stock" to money(inv.capitalAtCost))
            add("Productos por agotarse" to inv.runningOut.size.toString())
            add("Sin vender +30 días" to "${inv.dormantCount} (${money(inv.dormantCapital)})")
            add("Te deben" to money(r.receivable))
            add("Debes" to money(r.payable))
            market?.let {
                add("" to "Mercado de GoMezMart")
                add("Visitas" to (it.views + it.pageVisits).toString())
                add("Pedidos" to it.orders.toString())
                add("Vendido por el Mercado" to money(it.deliveredAmount))
            }
            add("" to "Últimos 12 meses")
            r.monthly.forEach { (m, s) -> add(m to money(s.netProfit)) }
        }
    }

    private fun actionFor(ins: Insight): Pair<String?, (() -> Unit)?> = when (ins.action) {
        Insight.Action.DEBTORS -> "Ver fiados" to { startActivity(Intent(requireContext(), DeudoresActivity::class.java)) }
        Insight.Action.EXPENSES -> "Ver gastos" to { startActivity(Intent(requireContext(), GastosActivity::class.java)) }
        Insight.Action.FEATURED -> "Destacar productos" to { activity?.let { FeaturedPromoteActivity.start(it, system, open = FeaturedPromoteActivity.OPEN_PRODUCTS) }; Unit }
        else -> null to null
    }

    private fun hourLabel(h: Int): String = when {
        h == 0 -> "12 am"
        h < 12 -> "$h am"
        h == 12 -> "12 pm"
        else -> "${h - 12} pm"
    }

    private fun compact(v: Double): String = when {
        v <= 0 -> ""
        v >= 1000 -> String.format(PerformancePeriod.LOCALE, "%.1fk", v / 1000)
        else -> v.toInt().toString()
    }

    /** Vistas y clics (servidor) + pedidos del Mercado del periodo. null si no hay sesión real. */
    private suspend fun loadMarket(period: PerformancePeriod): Market? {
        val user = FirebaseAuth.getInstance().currentUser ?: return null
        if (user.isAnonymous) return null
        return withTimeoutOrNull(8000) {
            val days = period.days.coerceIn(1, 90)
            val stats = runCatching { FeaturedApi.businessStats(system, days) }.getOrNull()
                ?.takeIf { it.ok }?.let { FeaturedApi.parseBusinessStats(it.result) }
            val orders = runCatching {
                FirebaseFirestore.getInstance().collection("orders")
                    .whereEqualTo("storeId", user.uid)
                    .limit(500)
                    .get().await().documents
            }.getOrDefault(emptyList())
            val inRange = orders.filter { doc ->
                val ts = when (val t = doc.get("timestamp")) {
                    is Timestamp -> t.toDate().time
                    is Date -> t.time
                    is Number -> t.toLong()
                    else -> 0L
                }
                ts in period.from..period.to
            }
            val delivered = inRange.filter { it.getString("status") == "DELIVERED" }
            Market(
                views = stats?.productViews ?: 0,
                clicks = stats?.productClicks ?: 0,
                pageVisits = stats?.pageVisits ?: 0,
                orders = inRange.count { it.getString("status") !in setOf("CANCELLED", "REJECTED") },
                delivered = delivered.size,
                deliveredAmount = delivered.sumOf { it.getDouble("totalAmount") ?: 0.0 }
            )
        }
    }
}
