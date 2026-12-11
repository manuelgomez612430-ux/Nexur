package com.gomezmart.app.fragment

import android.content.Intent
import android.graphics.Color
import android.widget.LinearLayout
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.MetricsDetailActivity
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.featured.FeaturedApi
import com.gomezmart.app.performance.BasePerformanceFragment
import com.gomezmart.app.performance.LoansPerformanceEngine
import com.gomezmart.app.performance.PerformancePeriod
import com.gomezmart.app.performance.PerformanceUi
import com.gomezmart.app.performance.PerformanceUi.Palette
import com.gomezmart.app.performance.PerformanceUi.Tile
import com.gomezmart.app.performance.StorePerformanceEngine
import com.gomezmart.app.util.CurrencyManager
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * Rendimiento de Préstamos (rediseño 2026-12): intereses ganados, cobranza del periodo, cartera,
 * mora por antigüedad, cobros de las próximas semanas y clientes. Lo avanzado (12 meses y PDF)
 * es de los planes de pago. El análisis detallado anterior sigue en MetricsDetailActivity.
 */
class LoansMetricsFragment : BasePerformanceFragment() {

    override val system = "LOANS"
    override val defaultName = "Mis préstamos"
    override val showMenuButton = true

    override suspend fun buildContent(into: LinearLayout, period: PerformancePeriod, isPaid: Boolean): List<Pair<String, String>> = coroutineScope {
        val ctx = requireContext().applicationContext
        val db = AppDatabase.getDatabase(ctx)
        val statsAsync = async { loadStats(period) }
        val r = withContext(Dispatchers.IO) {
            StorePerformanceEngine.money = { v -> CurrencyManager.format(v, ctx) }
            val dao = db.loanDao()
            LoansPerformanceEngine.compute(
                loansAll = dao.getAllLoansOnce(),
                installmentsAll = dao.getAllInstallmentsOnce(),
                paymentsAll = dao.getAllPaymentsOnce(),
                expensesAll = dao.getAllLoanExpensesOnce(),
                clientsAll = dao.getAllClientsOnce(),
                from = period.from, to = period.to, prevFrom = period.prevFrom, prevTo = period.prevTo,
                now = System.currentTimeMillis()
            )
        }
        val stats = statsAsync.await()
        val cur = r.current
        val prev = r.previous
        val theme = PerformanceUi.HERO_LOANS

        // 1. Intereses ganados + cobranza
        val goal = cur.collectionPct?.let { pct ->
            ui.heroGoal(theme, "Cobranza: ${money(cur.expectedPaid)} de ${money(cur.expected)}", "$pct%", pct / 100f, null)
        }
        into.addView(ui.hero(
            theme = theme,
            label = "Ganancia real " + period.heroSuffix(),
            amount = money(cur.net),
            delta = StorePerformanceEngine.pctChange(cur.net, prev.net),
            seriesNow = if (period.days > 1) r.dailyNow else emptyList(),
            seriesBefore = if (period.days > 1) r.dailyBefore else emptyList(),
            stats = listOf("Intereses" to money(cur.interest), "Cobrado" to money(cur.collected), "Prestado" to money(cur.lent)),
            footnote = if (cur.isEmpty) "Aún no hay cobros ni préstamos en este periodo." else "Ganancia = intereses y moras cobrados − gastos (${money(cur.expenses)})",
            extra = goal,
            deltaSuffix = period.compareLabel()
        ))

        // 2. Indicadores de cartera
        into.addView(ui.tiles(listOf(
            Tile("Capital en la calle", money(r.capitalInStreet), "${r.activeLoans} préstamos activos", bg = Color.WHITE),
            Tile("Mora (cuotas vencidas)", String.format(Locale.US, "%.1f%%", r.aging.moraPct), money(r.aging.overdue) + " vencido",
                if (r.aging.moraPct >= 10) Palette.RED else Palette.INK, Color.WHITE),
            Tile("Rentabilidad del capital", String.format(Locale.US, "%.1f%%", r.returnPct), "intereses ÷ capital, en el periodo", bg = Color.WHITE),
            Tile("Por cobrar (total)", money(r.aging.total), "cuotas pendientes", bg = Color.WHITE)
        )))

        // 3. Salud
        into.addView(ui.healthCard(r.health.score, r.health.label, r.health.signals))

        // 4. Avisos
        if (r.insights.isNotEmpty()) {
            into.addView(ui.dismissiblePanel("insights_hidden_LOANS", "Lo que debes saber", r.insights.map { ui.insightRow(it.text, null, null) }))
        }

        // 5. Salud de la cartera
        into.addView(ui.card().apply {
            addView(ui.titleRow("Salud de la cartera", money(r.aging.total)))
            if (r.aging.total <= 0.009) addView(ui.empty("No tienes cuotas pendientes."))
            else addView(ui.stacked(listOf(
                Triple("Al día", r.aging.current, Color.parseColor("#059669")),
                Triple("1–7 días", r.aging.d1to7, Color.parseColor("#F59E0B")),
                Triple("8–30 días", r.aging.d8to30, Color.parseColor("#EA580C")),
                Triple("+30 días", r.aging.over30, Color.parseColor("#991B1B"))
            )) { money(it) })
            addView(ui.text("Ver detalle de capital y cobros →", 13f, Palette.PURPLE, bold = true).apply {
                minHeight = ui.dp(36); gravity = android.view.Gravity.CENTER_VERTICAL
                setOnClickListener {
                    val i = Intent(requireContext(), MetricsDetailActivity::class.java)
                    (activity as? BaseActivity)?.startActivityWithFade(i) ?: startActivity(i)
                }
            })
        })

        // 6. Cobros próximos
        into.addView(ui.card().apply {
            addView(ui.titleRow("Cobros próximas 4 semanas", "esperado"))
            if (r.next4Weeks.all { it <= 0 }) addView(ui.empty("No hay cuotas por vencer en las próximas 4 semanas."))
            else addView(ui.bars(listOf("Esta sem.", "Sem. 2", "Sem. 3", "Sem. 4"), r.next4Weeks, null,
                Color.parseColor("#16A34A"), Color.parseColor("#BBF7D0"), r.next4Weeks.map { compact(it) }))
        })

        // 7. Clientes
        into.addView(ui.card().apply {
            addView(ui.title("Clientes"))
            addView(ui.tiles(listOf(
                Tile("Activos", r.activeClients.toString()),
                Tile("Pagan puntual", "${r.punctualPct}%"),
                Tile("Renuevan", "${r.renewPct}%")
            ), columns = 3))
            r.best?.let { addView(ui.rankRow("Mejor cliente: ${it.name}", it.detail, 1f, Color.parseColor("#16A34A"), Color.parseColor("#DCFCE7"))) }
            r.riskiest?.let { addView(ui.rankRow("Mayor riesgo: ${it.name}", it.detail, 1f, Palette.RED, Color.parseColor("#FEE2E2"))) }
            stats?.let { s ->
                val visits = s.pageVisits + s.productViews
                if (visits > 0) addView(ui.highlight("$visits personas vieron tus préstamos en el Mercado de GoMezMart y ${s.productClicks} mostraron interés."))
            }
        })

        // 8. Avanzado
        if (isPaid) {
            into.addView(ui.card().apply {
                addView(ui.titleRow("Últimos 12 meses", "intereses ganados"))
                val months = r.monthly
                if (months.all { it.second.isEmpty }) addView(ui.empty("Aún no hay historial suficiente."))
                else addView(ui.bars(months.map { it.first }, months.map { it.second.interest }, null, Color.parseColor("#16A34A"), Color.parseColor("#BBF7D0"),
                    months.map { compact(it.second.interest) }))
                val lent = months.sumOf { it.second.lent }
                val interest = months.sumOf { it.second.interest }
                if (lent > 0) addView(ui.text("En 12 meses prestaste ${money(lent)} y ganaste ${money(interest)} en intereses.", 12f, Palette.MUTED))
            })
        } else {
            into.addView(ui.lockedCard("Historial de 12 meses y reporte",
                "Intereses mes a mes, cuánto prestaste y cuánto recuperaste, y un PDF de tu cartera para socios o el banco.") { openPlans() })
        }

        buildList {
            add("" to "Resumen")
            add("Intereses y moras cobrados" to money(cur.interest))
            add("Gastos" to money(cur.expenses))
            add("Ganancia real" to money(cur.net))
            add("Total cobrado" to money(cur.collected))
            add("Total prestado" to money(cur.lent))
            cur.collectionPct?.let { add("Cobranza de lo que vencía" to "$it%") }
            add("Salud del negocio" to "${r.health.score}/100 (${r.health.label})")
            add("" to "Cartera")
            add("Capital en la calle" to money(r.capitalInStreet))
            add("Préstamos activos" to r.activeLoans.toString())
            add("Al día" to money(r.aging.current))
            add("Vencido 1–7 días" to money(r.aging.d1to7))
            add("Vencido 8–30 días" to money(r.aging.d8to30))
            add("Vencido +30 días" to money(r.aging.over30))
            add("Mora" to String.format(Locale.US, "%.1f%%", r.aging.moraPct))
            add("" to "Clientes")
            add("Clientes activos" to r.activeClients.toString())
            add("Pagan puntual" to "${r.punctualPct}%")
            add("" to "Últimos 12 meses (intereses)")
            r.monthly.forEach { (m, s) -> add(m to money(s.interest)) }
        }
    }

    private fun compact(v: Double): String = when {
        v <= 0 -> ""
        v >= 1000 -> String.format(PerformancePeriod.LOCALE, "%.1fk", v / 1000)
        else -> v.toInt().toString()
    }

    private suspend fun loadStats(period: PerformancePeriod): FeaturedApi.BusinessStats? {
        val user = FirebaseAuth.getInstance().currentUser ?: return null
        if (user.isAnonymous) return null
        return withTimeoutOrNull(8000) {
            runCatching { FeaturedApi.businessStats(system, period.days.coerceIn(1, 90)) }.getOrNull()
                ?.takeIf { it.ok }?.let { FeaturedApi.parseBusinessStats(it.result) }
        }
    }
}
