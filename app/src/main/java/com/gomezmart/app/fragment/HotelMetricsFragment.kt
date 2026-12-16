package com.gomezmart.app.fragment

import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.featured.FeaturedApi
import com.gomezmart.app.featured.FeaturedPromoteActivity
import com.gomezmart.app.performance.BasePerformanceFragment
import com.gomezmart.app.performance.HotelPerformanceEngine
import com.gomezmart.app.performance.PerformancePeriod
import com.gomezmart.app.performance.PerformanceUi
import com.gomezmart.app.performance.PerformanceUi.Palette
import com.gomezmart.app.performance.PerformanceUi.Tile
import com.gomezmart.app.performance.StorePerformanceEngine
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.SafePrefs
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.gomezmart.app.util.tr

/**
 * Rendimiento del Hospedaje (rediseño 2026-12): ganancia con meta del mes, ocupación, tarifa
 * promedio por noche, ingreso por habitación, ocupación por día, tipos de habitación, huéspedes
 * y dinero pendiente. Lo avanzado (12 meses y temporadas, PDF) es de los planes de pago.
 */
class HotelMetricsFragment : BasePerformanceFragment() {

    override val system = "HOTEL"
    override val defaultName = "Mi hospedaje"
    override val showMenuButton = true

    override suspend fun buildContent(into: LinearLayout, period: PerformancePeriod, isPaid: Boolean): List<Pair<String, String>> = coroutineScope {
        val ctx = requireContext().applicationContext
        val db = AppDatabase.getDatabase(ctx)
        val statsAsync = async { loadStats(period) }
        val r = withContext(Dispatchers.IO) {
            StorePerformanceEngine.money = { v -> CurrencyManager.format(v, ctx) }
            val dao = db.hotelDao()
            HotelPerformanceEngine.compute(
                payments = dao.getAllPaymentsFlow().first(),
                bookings = dao.getAllBookingsOnce(),
                rooms = dao.getAllRoomsOnce(),
                types = dao.getAllRoomTypesOnce(),
                charges = dao.getAllChargesFlow().first(),
                allExpenses = db.expenseDao().getAllExpenses(),
                from = period.from, to = period.to, prevFrom = period.prevFrom, prevTo = period.prevTo,
                now = System.currentTimeMillis()
            )
        }
        val stats = statsAsync.await()
        val cur = r.current
        val prev = r.previous
        val theme = PerformanceUi.HERO_HOTEL

        // 1. Ganancia + meta del mes
        val prefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val goal = if (prefs.getBoolean("hotel_monthly_target_customized", false)) SafePrefs.float(prefs, "hotel_monthly_target", 0f).toDouble() else 0.0
        val goalView = if (goal > 0) {
            val cal = java.util.Calendar.getInstance()
            val dayOfMonth = cal.get(java.util.Calendar.DAY_OF_MONTH)
            val daysInMonth = cal.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
            val projected = r.monthIncome / dayOfMonth * daysInMonth
            val pct = (r.monthIncome / goal * 100).toInt()
            ui.heroGoal(theme, tr(com.gomezmart.app.R.string.c_meta_del_mes, money(goal)), "$pct%", (r.monthIncome / goal).toFloat(),
                if (r.monthIncome >= goal) tr(com.gomezmart.app.R.string.c_meta_alcanzada) else tr(com.gomezmart.app.R.string.c_a_este_ritmo_cierras_el_mes, money(projected))).apply {
                isClickable = true
                setOnClickListener { showGoalDialog() }
            }
        } else null
        into.addView(ui.hero(
            theme = theme,
            label = "Ganancia real " + period.heroSuffix(),
            amount = money(cur.net),
            delta = StorePerformanceEngine.pctChange(cur.net, prev.net),
            seriesNow = if (period.days > 1) r.dailyIncomeNow else emptyList(),
            seriesBefore = if (period.days > 1) r.dailyIncomeBefore else emptyList(),
            stats = listOf("Ingresos" to money(cur.income), "Gastos" to money(cur.expenses), "Margen" to "${cur.marginPct}%"),
            footnote = if (cur.isEmpty) tr(com.gomezmart.app.R.string.c_aun_no_hay_movimientos_en_este) else null,
            extra = goalView,
            deltaSuffix = period.compareLabel()
        ))
        if (goal <= 0) {
            into.addView(ui.text(tr(com.gomezmart.app.R.string.c_fijar_una_meta_de_ingresos_del), 13f, Palette.PURPLE, bold = true).apply {
                minHeight = ui.dp(40); gravity = android.view.Gravity.CENTER_VERTICAL
                setOnClickListener { showGoalDialog() }
            })
        }

        // 2. Indicadores hoteleros
        val occDelta = if (prev.roomNightsAvailable > 0 && !prev.isEmpty) cur.occupancyPct - prev.occupancyPct else null
        into.addView(ui.tiles(listOf(
            Tile("Ocupación", "${cur.occupancyPct}%", occDelta?.let { "${if (it >= 0) "▲" else "▼"} ${kotlin.math.abs(it)} pts ${period.compareLabel()}" } ?: "${cur.nightsSold} noches vendidas",
                bg = Color.WHITE, noteColor = if ((occDelta ?: 0) >= 0) Palette.GREEN else Palette.RED),
            Tile(tr(com.gomezmart.app.R.string.c_precio_prom_por_noche), money(cur.adr), "lo que cobras por noche", bg = Color.WHITE),
            Tile(tr(com.gomezmart.app.R.string.c_ingreso_por_habitacion), money(cur.revPar), "por noche disponible", bg = Color.WHITE),
            Tile(tr(com.gomezmart.app.R.string.c_estadia_promedio), if (cur.stays > 0) String.format(PerformancePeriod.LOCALE, "%.1f noches", cur.avgStay) else "—", "${cur.nightsSold} noches vendidas", bg = Color.WHITE)
        )))

        // 3. Salud
        into.addView(ui.healthCard(r.health.score, r.health.label, r.health.signals))

        // 4. Avisos
        if (r.insights.isNotEmpty()) {
            into.addView(ui.dismissiblePanel("insights_hidden_HOTEL", tr(com.gomezmart.app.R.string.c_lo_que_debes_saber), r.insights.map { ins ->
                if (ins.action == StorePerformanceEngine.Insight.Action.FEATURED)
                    ui.insightRow(ins.text, "Destacar") { activity?.let { FeaturedPromoteActivity.start(it, system, open = FeaturedPromoteActivity.OPEN_PRODUCTS) } }
                else ui.insightRow(ins.text, null, null)
            }))
        }

        // 5. Ocupación por día
        into.addView(ui.card().apply {
            addView(ui.titleRow(tr(com.gomezmart.app.R.string.c_ocupacion_por_dia), "promedio del periodo"))
            if (r.weekdayOccupancy.all { it == 0 }) addView(ui.empty(tr(com.gomezmart.app.R.string.c_aun_no_hay_noches_ocupadas_en)))
            else addView(ui.bars(listOf("Lun", "Mar", "Mié", "Jue", "Vie", "Sáb", "Dom"), r.weekdayOccupancy.map { it.toDouble() }, null,
                Color.parseColor("#0284C7"), Color.parseColor("#BAE6FD"), r.weekdayOccupancy.map { "$it%" }))
        })

        // 6. Tipos de habitación
        if (r.byType.isNotEmpty()) {
            into.addView(ui.card().apply {
                addView(ui.title(tr(com.gomezmart.app.R.string.c_que_habitacion_rinde_mas)))
                val top = r.byType.maxOf { it.income }.coerceAtLeast(0.01)
                r.byType.take(if (isPaid) 10 else 4).forEach { t ->
                    addView(ui.rankRow("${t.name} (${t.rooms})", "${money(t.income)} · ${t.occupancyPct}% ocup.", (t.income / top).toFloat(), Color.parseColor("#0284C7"), Color.parseColor("#E0F2FE")))
                }
                if (r.extras > 0) {
                    val share = if (cur.income > 0) (r.extras / cur.income * 100) else 0.0
                    addView(ui.text(tr(com.gomezmart.app.R.string.c_extras_y_minibar_de_tus_ingresos, money(r.extras), String.format(PerformancePeriod.LOCALE, "%.1f", share)), 12f, Palette.MUTED))
                }
            })
        }

        // 7. Huéspedes
        into.addView(ui.card().apply {
            addView(ui.title(tr(com.gomezmart.app.R.string.c_tus_huespedes)))
            addView(ui.tiles(listOf(
                Tile("Llegadas", cur.stays.toString()),
                Tile("Vuelven", "${r.returningPct}%"),
                Tile("Cancelan", "${r.cancelPct}%", valueColor = if (r.cancelPct >= 15) Palette.RED else Palette.INK)
            ), columns = 3))
            if (r.upcoming7 > 0) addView(ui.text(tr(com.gomezmart.app.R.string.c_proximos_7_dias_reservas_confirmadas_en, r.upcoming7, money(r.upcomingDeposits)), 12.5f, Palette.MUTED))
            stats?.let { s ->
                val visits = s.pageVisits + s.productViews
                if (visits > 0) addView(ui.highlight(tr(com.gomezmart.app.R.string.c_personas_vieron_tu_hospedaje_en_el, visits, s.productClicks)))
            }
        })

        // 8. Dinero pendiente
        into.addView(ui.card().apply {
            addView(ui.title("Dinero pendiente"))
            addView(ui.tiles(listOf(
                Tile("Por cobrar a alojados", money(r.pendingNow), "${r.pendingGuests} huéspedes", if (r.pendingNow > 0) Palette.GREEN else Palette.INK),
                Tile(tr(com.gomezmart.app.R.string.c_anticipos_por_llegar), money(r.upcomingDeposits), "próximos 7 días")
            )))
        })

        // 9. Avanzado
        if (isPaid) {
            into.addView(ui.card().apply {
                addView(ui.titleRow(tr(com.gomezmart.app.R.string.c_ultimos_12_meses), "ingresos"))
                val months = r.monthly
                if (months.all { it.second.isEmpty }) addView(ui.empty(tr(com.gomezmart.app.R.string.c_aun_no_hay_historial_suficiente)))
                else addView(ui.bars(months.map { it.first }, months.map { it.second.income }, null, Color.parseColor("#0284C7"), Color.parseColor("#BAE6FD"),
                    months.map { "${it.second.occupancyPct}%" }))
                val high = months.filter { !it.second.isEmpty }.maxByOrNull { it.second.occupancyPct }
                val low = months.filter { !it.second.isEmpty }.minByOrNull { it.second.occupancyPct }
                if (high != null && low != null && high != low) {
                    addView(ui.text(tr(com.gomezmart.app.R.string.c_temporada_alta_ocupacion_temporada_baja, high.first, high.second.occupancyPct, low.first, low.second.occupancyPct), 12f, Palette.MUTED))
                }
                if (cur.adr > 0 && r.weekdayOccupancy.drop(4).take(2).average() >= 85) {
                    addView(ui.highlight(tr(com.gomezmart.app.R.string.c_precio_sugerido_para_viernes_y_sabado, money(cur.adr * 1.1))))
                }
            })
        } else {
            into.addView(ui.lockedCard(tr(com.gomezmart.app.R.string.c_temporadas_y_precio_sugerido),
                tr(com.gomezmart.app.R.string.c_compara_12_meses_detecta_tu_temporada)) { openPlans() })
        }

        buildList {
            add("" to "Resumen")
            add("Ingresos" to money(cur.income))
            add("Gastos" to money(cur.expenses))
            add("Ganancia real" to money(cur.net))
            add("Margen" to "${cur.marginPct}%")
            add("Ocupación" to "${cur.occupancyPct}%")
            add("Noches vendidas" to cur.nightsSold.toString())
            add(tr(com.gomezmart.app.R.string.c_precio_promedio_por_noche) to money(cur.adr))
            add(tr(com.gomezmart.app.R.string.c_ingreso_por_habitacion_disponible) to money(cur.revPar))
            add(tr(com.gomezmart.app.R.string.c_salud_del_negocio) to "${r.health.score}/100 (${r.health.label})")
            add("" to "Tipos de habitación")
            r.byType.forEach { add("${it.name} (${it.rooms})" to "${money(it.income)} · ${it.occupancyPct}%") }
            add("" to "Huéspedes y cobros")
            add("Llegadas" to cur.stays.toString())
            add(tr(com.gomezmart.app.R.string.c_huespedes_que_vuelven) to "${r.returningPct}%")
            add("Cancelaciones" to "${r.cancelPct}%")
            add("Por cobrar a alojados" to money(r.pendingNow))
            add("" to "Últimos 12 meses")
            r.monthly.forEach { (m, s) -> add(m to "${money(s.income)} · ${s.occupancyPct}%") }
        }
    }

    private suspend fun loadStats(period: PerformancePeriod): FeaturedApi.BusinessStats? {
        val user = FirebaseAuth.getInstance().currentUser ?: return null
        if (user.isAnonymous) return null
        return withTimeoutOrNull(8000) {
            runCatching { FeaturedApi.businessStats(system, period.days.coerceIn(1, 90)) }.getOrNull()
                ?.takeIf { it.ok }?.let { FeaturedApi.parseBusinessStats(it.result) }
        }
    }

    private fun showGoalDialog() {
        val ctx = context ?: return
        val prefs = ctx.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val current = if (prefs.getBoolean("hotel_monthly_target_customized", false)) SafePrefs.float(prefs, "hotel_monthly_target", 0f).toDouble() else 0.0
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            if (current > 0) setText(CurrencyManager.formatNumber(current))
            hint = tr(com.gomezmart.app.R.string.c_ej_3000)
            setPadding(ui.dp(20), ui.dp(14), ui.dp(20), ui.dp(14))
        }
        val b = AlertDialog.Builder(ctx)
            .setTitle(tr(com.gomezmart.app.R.string.c_meta_de_ingresos_del_mes))
            .setMessage(tr(com.gomezmart.app.R.string.c_cuanto_quieres_cobrar_este_mes))
            .setView(input)
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_guardar)) { _, _ ->
                val v = input.text.toString().replace(",", "").toDoubleOrNull()
                if (v != null && v > 0) {
                    prefs.edit().putFloat("hotel_monthly_target", v.toFloat()).putBoolean("hotel_monthly_target_customized", true).apply()
                    reload()
                } else Toast.makeText(ctx, tr(com.gomezmart.app.R.string.c_ingresa_un_monto_valido), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
        if (current > 0) b.setNeutralButton(tr(com.gomezmart.app.R.string.c_quitar_meta)) { _, _ ->
            prefs.edit().remove("hotel_monthly_target").remove("hotel_monthly_target_customized").apply()
            reload()
        }
        b.show()
    }
}
