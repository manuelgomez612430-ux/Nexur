package com.gomezmart.app.util

import android.content.Context
import com.gomezmart.app.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Más habilidades de Nexi calculadas por la app (sin IA): arqueo del día, precios con poco
 * margen, promociones para lo que no se vende, clientes que dejaron de venir, tarifa del hotel
 * según lo reservado, cuánto prestarle a un cliente y el resumen de la semana.
 */
object NexiSkillsPlus {

    private const val DAY = 24L * 60 * 60 * 1000
    private fun money(context: Context, v: Double) = CurrencyManager.format(v, context)

    // ------------------------------------------------------------------ 1. CERRAR EL DÍA

    /** Arqueo armado de la caja abierta (o null si no hay caja abierta). */
    suspend fun cashCloseText(context: Context): String? {
        val (_, s) = NexiStoreOperations.openCashSummary(context) ?: return null
        return buildString {
            append("🧾 **Arqueo del turno**\n")
            append("- Fondo inicial: ${money(context, s.initialAmount)}\n")
            append("- Ventas en efectivo: ${money(context, s.cashSales)}\n")
            if (s.digitalSales > 0) append("- Yape / Plin / transferencias: ${money(context, s.digitalSales)} (no van en la caja)\n")
            if (s.cardSales > 0) append("- Tarjeta: ${money(context, s.cardSales)}\n")
            if (s.otherSales > 0) append("- Otros medios: ${money(context, s.otherSales)}\n")
            if (s.manualIn > 0) append("- Ingresos de dinero: ${money(context, s.manualIn)}\n")
            if (s.expenses > 0) append("- Gastos pagados de la caja: −${money(context, s.expenses)}\n")
            if (s.manualOut > 0) append("- Retiros: −${money(context, s.manualOut)}\n")
            append("Ventas totales: **${money(context, s.totalSales)}** en ${s.ticketCount} ticket(s).\n")
            append("En la caja debería haber **${money(context, s.expectedCash)}** en efectivo. Cuéntalo y confirma.")
        }
    }

    // ------------------------------------------------------------------ 2. PRECIOS

    /** Pura: precio sugerido para llegar al margen [target] (0.3 = 30 %), redondeado a 0.10. */
    fun suggestedPrice(cost: Double, target: Double): Double {
        if (cost <= 0) return 0.0
        val raw = cost / (1 - target.coerceIn(0.05, 0.8))
        return ceil(raw * 10 - 1e-9) / 10.0
    }

    data class PriceTip(val id: String, val name: String, val cost: Double, val price: Double, val margin: Double, val suggested: Double, val reason: String)

    suspend fun priceTips(context: Context): List<PriceTip> = withContext(Dispatchers.IO) {
        val products = AppDatabase.getDatabase(context).productDao().allProducts.filter { !it.isDeleted && it.precioCosto > 0 && it.precioVenta > 0 }
        if (products.isEmpty()) return@withContext emptyList()
        val margins = products.map { (it.precioVenta - it.precioCosto) / it.precioVenta }.sorted()
        // Meta: el margen típico de la tienda (mediana), entre 20 % y 40 %.
        val target = margins[margins.size / 2].coerceIn(0.20, 0.40)
        products.mapNotNull { p ->
            val m = (p.precioVenta - p.precioCosto) / p.precioVenta
            val reason = when {
                p.precioVenta <= p.precioCosto -> "lo vendes al costo o perdiendo"
                m < 0.10 -> "ganas solo ${(m * 100).roundToInt()} %"
                else -> return@mapNotNull null
            }
            PriceTip(p.id, p.nombre, p.precioCosto, p.precioVenta, m, suggestedPrice(p.precioCosto, target), reason)
        }.sortedBy { it.margin }.take(15)
    }

    suspend fun priceTipsText(context: Context): String {
        val tips = priceTips(context)
        if (tips.isEmpty()) return "Tus precios están bien: ningún producto deja menos de 10 % de ganancia. 👍"
        return "Productos con muy poco margen (te conviene subirles el precio):\n" + tips.joinToString("\n") {
            "- ${it.name}: cuesta ${money(context, it.cost)}, lo vendes a ${money(context, it.price)} (${it.reason}). Sugerido: ${money(context, it.suggested)}"
        }
    }

    // ------------------------------------------------------------------ 3. PROMOCIONES

    data class IdleProduct(val id: String, val name: String, val stock: Int, val price: Double, val cost: Double, val promoPrice: Double, val tiedUp: Double)

    /** Pura: precio de oferta (15 % menos) sin bajar del costo + 5 %. */
    fun promoPrice(price: Double, cost: Double): Double {
        val off = price * 0.85
        val floor = if (cost > 0) cost * 1.05 else 0.0
        return (kotlin.math.floor(maxOf(off, floor) * 10 + 1e-9) / 10.0).coerceAtMost(price)
    }

    suspend fun idleProducts(context: Context): List<IdleProduct> = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val sold = db.saleDao().getTopSellingProductIds(NexiSkills.startOfDay(-30), 5000).map { it.productId }.toSet()
        db.productDao().allProducts
            .filter { !it.isDeleted && it.stock > 0 && it.precioVenta > 0 && it.id !in sold }
            .map { IdleProduct(it.id, it.nombre, it.stock, it.precioVenta, it.precioCosto, promoPrice(it.precioVenta, it.precioCosto), it.stock * (if (it.precioCosto > 0) it.precioCosto else it.precioVenta)) }
            .filter { it.promoPrice < it.price }
            .sortedByDescending { it.tiedUp }
            .take(10)
    }

    suspend fun idleText(context: Context): String {
        val list = idleProducts(context)
        if (list.isEmpty()) return "Todo lo que tienes en stock se vendió en los últimos 30 días. 👌"
        return "Sin ventas en 30 días (mercadería parada por unos ${money(context, list.sumOf { it.tiedUp })}). Oferta sugerida, 15 % menos sin perder:\n" +
            list.joinToString("\n") { "- ${it.name} (${it.stock} u.): de ${money(context, it.price)} a ${money(context, it.promoPrice)}" }
    }

    fun promoMessage(context: Context, list: List<IdleProduct>): String =
        "🔥 ¡Ofertas en ${NexiSkills.businessName(context, "PRODUCTS")}! Solo por esta semana:\n" +
            list.take(8).joinToString("\n") { "• ${it.name}: ~${money(context, it.price)}~ ahora ${money(context, it.promoPrice)}" } +
            "\n¡Te esperamos!"

    // ------------------------------------------------------------------ 5. CLIENTES FRECUENTES

    data class Regular(val name: String, val phone: String, val visits: Int, val lastAt: Long, val detail: String)

    /** Pura: ¿dejó de venir? (tiene historial y ya pasó más del doble de su tiempo normal entre visitas). */
    fun isAway(visitTimes: List<Long>, now: Long, minDays: Int = 10): Boolean {
        if (visitTimes.size < 3) return false
        val sorted = visitTimes.sorted()
        val avgGap = (sorted.last() - sorted.first()).toDouble() / (sorted.size - 1)
        val since = now - sorted.last()
        return since > maxOf(avgGap * 2, minDays * DAY.toDouble())
    }

    suspend fun awayClients(context: Context, businessType: String): List<Regular> = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val now = System.currentTimeMillis()
        when (businessType) {
            "HOTEL" -> db.hotelDao().getAllBookingsOnce()
                .filter { !it.isDeleted && it.status == "CHECKED_OUT" && it.guestName.isNotBlank() }
                .groupBy { it.guestDoc.ifBlank { NexiNameMatcher.normalize(it.guestName) } }
                .values.filter { it.size >= 2 }
                .mapNotNull { stays ->
                    val last = stays.maxBy { it.checkOutDate }
                    if (now - last.checkOutDate < 45 * DAY) return@mapNotNull null
                    Regular(last.guestName, stays.firstOrNull { it.guestPhone.isNotBlank() }?.guestPhone.orEmpty(), stays.size, last.checkOutDate,
                        "${stays.size} estadías, la última hace ${TimeUnit.MILLISECONDS.toDays(now - last.checkOutDate)} días")
                }
            "LOANS" -> {
                val dao = db.loanDao()
                val loans = dao.getAllLoansOnce().filter { !it.isDeleted }
                val scores = NexiSkills.clientScores(context).associate { it.first to it.second }
                dao.getAllClientsOnce().filter { !it.isDeleted }.mapNotNull { c ->
                    val mine = loans.filter { it.clientId == c.id }
                    if (mine.isEmpty() || mine.any { it.status == "ACTIVE" || it.status == "OVERDUE" }) return@mapNotNull null
                    val score = scores[c.name] ?: 100
                    if (score < 65) return@mapNotNull null
                    val last = mine.maxOf { it.startDate }
                    Regular(c.name, c.phone, mine.size, last, "${mine.size} préstamo(s) pagado(s), puntaje $score/100, sin préstamo activo")
                }
            }
            else -> {
                val visits = mutableMapOf<String, MutableList<Long>>()
                val names = mutableMapOf<String, String>()
                db.saleDao().getSalesInRange(now - 120 * DAY, now).filter { it.customerName.isNotBlank() }
                    .groupBy { it.transactionId.ifBlank { it.id } }.values.forEach { tx ->
                        val n = tx.first().customerName
                        val key = NexiNameMatcher.normalize(n)
                        names[key] = n
                        visits.getOrPut(key) { mutableListOf() }.add(tx.first().timestamp)
                    }
                val debtors = db.debtorDao().getAllDebtors().filter { !it.isDeleted }
                val phones = debtors.associate { NexiNameMatcher.normalize(it.nombre) to it.telefono }
                db.debtorDao().getAllDebtDetails().filter { it.fecha >= now - 120 * DAY && it.monto > 0 }.forEach { d ->
                    val debtor = debtors.firstOrNull { it.id == d.debtorId } ?: return@forEach
                    val key = NexiNameMatcher.normalize(debtor.nombre)
                    names[key] = debtor.nombre
                    visits.getOrPut(key) { mutableListOf() }.add(d.fecha)
                }
                visits.mapNotNull { (key, times) ->
                    val days = times.map { NexiSkills.startOfDay(0, it) }.distinct()
                    if (!isAway(days, now)) return@mapNotNull null
                    Regular(names[key].orEmpty(), phones[key].orEmpty(), days.size, days.max(),
                        "${days.size} visitas, la última hace ${TimeUnit.MILLISECONDS.toDays(now - days.max())} días")
                }
            }
        }.sortedByDescending { it.visits }.take(10)
    }

    fun inviteMessage(context: Context, businessType: String, r: Regular): String {
        val biz = NexiSkills.businessName(context, businessType)
        return when (businessType) {
            "HOTEL" -> "Hola ${r.name}, te saluda $biz. ¡Te extrañamos! Si vuelves a viajar por aquí, escríbenos y te guardamos una habitación con precio especial de cliente frecuente."
            "LOANS" -> "Hola ${r.name}, te saluda $biz. Por ser buen cliente y pagar puntual, tienes un nuevo préstamo pre-aprobado si lo necesitas. Escríbenos y lo coordinamos."
            else -> "Hola ${r.name}, te saluda $biz. ¡Hace días que no te vemos! Pásate cuando quieras, te esperamos con novedades."
        }
    }

    suspend fun awayText(context: Context, businessType: String): String {
        val list = awayClients(context, businessType)
        if (list.isEmpty()) return when (businessType) {
            "LOANS" -> "No hay clientes buenos sin préstamo activo ahora."
            "HOTEL" -> "No hay huéspedes frecuentes que lleven tiempo sin venir."
            else -> "No hay clientes frecuentes que hayan dejado de venir (Nexi los reconoce por el nombre en la boleta o en Deudores)."
        }
        return (if (businessType == "LOANS") "Buenos clientes sin préstamo activo (puedes ofrecerles otro):\n" else "Clientes frecuentes que llevan tiempo sin volver:\n") +
            list.joinToString("\n") { "- ${it.name}: ${it.detail}" + if (it.phone.isBlank()) " (sin teléfono)" else "" }
    }

    // ------------------------------------------------------------------ 6. HOTEL: TARIFA SEGÚN LO RESERVADO

    /** Pura: cambio sugerido de tarifa según la ocupación ya reservada (0.0 a 1.0). */
    fun rateChange(occupancy: Double): Int = when {
        occupancy >= 0.9 -> 15
        occupancy >= 0.75 -> 10
        occupancy <= 0.25 -> -10
        else -> 0
    }

    suspend fun hotelRatesText(context: Context): String = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val rooms = db.hotelDao().getAllRoomsOnce().filter { !it.isDeleted }
        if (rooms.isEmpty()) return@withContext "Todavía no tienes habitaciones registradas."
        val avgRate = rooms.map { it.baseRate }.filter { it > 0 }.average().takeIf { !it.isNaN() } ?: 0.0
        val bookings = db.hotelDao().getAllBookingsOnce().filter { !it.isDeleted && (it.status == "CONFIRMED" || it.status == "CHECKED_IN") }
        val lines = (0 until 14).mapNotNull { d ->
            val from = NexiSkills.startOfDay(d)
            val occ = bookings.count { it.checkInDate < from + DAY && it.checkOutDate > from }.toDouble() / rooms.size
            val change = rateChange(occ)
            if (change == 0) null else {
                val day = java.text.SimpleDateFormat("EEE d", java.util.Locale("es")).format(java.util.Date(from))
                val newRate = if (avgRate > 0) " (≈ ${money(context, avgRate * (1 + change / 100.0))} por noche)" else ""
                "- $day: ${(occ * 100).roundToInt()} % reservado → " + (if (change > 0) "sube $change %" else "baja ${-change} % o haz una promo") + newRate
            }
        }
        if (lines.isEmpty()) "En los próximos 14 días la ocupación reservada es normal: mantén tus tarifas (promedio ${money(context, avgRate)})."
        else "Según lo ya reservado en los próximos 14 días (tarifa promedio ${money(context, avgRate)}):\n" + lines.joinToString("\n") +
            "\nCámbialo en el precio de la reserva o en tus tipos de habitación."
    }

    // ------------------------------------------------------------------ 7. PRÉSTAMOS: ¿LE PRESTO?

    /** Pura: monto máximo recomendado según su puntaje y lo que ya pagó bien. 0 = no prestarle. */
    fun maxLoanFor(score: Int, biggestPaid: Double, hasActiveLate: Boolean): Double = when {
        hasActiveLate || score < 40 -> 0.0
        biggestPaid <= 0 -> 0.0
        score >= 85 -> biggestPaid * 1.5
        score >= 65 -> biggestPaid * 1.2
        else -> biggestPaid * 0.8
    }

    suspend fun loanAdviceText(context: Context, name: String): String = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).loanDao()
        val clients = dao.getAllClientsOnce().filter { !it.isDeleted }
        val match = NexiNameMatcher.match(name, clients) { it.name }
        val c = match.unique ?: return@withContext if (match.ranked.isEmpty()) "No encontré a \"$name\" entre tus clientes. Si es nuevo, empieza con un monto pequeño y cuotas cortas."
        else "¿Cuál de ellos? " + match.ranked.take(5).joinToString(", ") { it.name }
        val loans = dao.getAllLoansOnce().filter { !it.isDeleted && it.clientId == c.id }
        if (loans.isEmpty()) return@withContext "${c.name} todavía no tiene préstamos contigo: empieza con un monto pequeño y cuotas cortas para conocerlo."
        val score = NexiSkills.clientScores(context).firstOrNull { it.first == c.name }?.second ?: 100
        val inst = dao.getAllInstallmentsOnce().filter { !it.isDeleted && it.loanId in loans.map { l -> l.id } }
        val now = System.currentTimeMillis()
        val activeLate = inst.any { it.status != "PAID" && it.dueDate in 1 until now && it.amount - it.amountPaid > 0.009 }
        val biggestPaid = loans.filter { it.status == "PAID" }.maxOfOrNull { it.amount } ?: 0.0
        val max = maxLoanFor(score, biggestPaid, activeLate)
        val avgInstallment = inst.filter { it.status == "PAID" }.map { it.amount }.average().takeIf { !it.isNaN() }
        buildString {
            append("**${c.name}** · puntaje $score/100 (${NexiSkills.scoreLabel(score)}), ${loans.size} préstamo(s).\n")
            when {
                activeLate -> append("Ahora tiene cuotas atrasadas: **no le prestes más** hasta que se ponga al día.")
                biggestPaid <= 0 -> append("Todavía no terminó de pagar ningún préstamo: espera a que termine el actual antes de darle otro.")
                max <= 0 -> append("Su historial de pagos es malo: **no se recomienda** prestarle.")
                else -> {
                    append("Le prestaría hasta **${money(context, max)}** (su préstamo más grande ya pagado fue de ${money(context, biggestPaid)}).")
                    avgInstallment?.let { append("\nCuotas que viene pagando bien: unos ${money(context, it)}. No le pongas cuotas mucho más altas.") }
                }
            }
        }
    }

    // ------------------------------------------------------------------ 8. RESUMEN DE LA SEMANA

    fun pct(now: Double, before: Double): String = when {
        before <= 0 && now <= 0 -> "igual"
        before <= 0 -> "nuevo"
        else -> ((now / before - 1) * 100).roundToInt().let { if (it >= 0) "+$it %" else "$it %" }
    }

    suspend fun weekText(context: Context, businessType: String): String = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val end = NexiSkills.startOfDay(1)
        val start = NexiSkills.startOfDay(-6)
        val prevStart = start - 7 * DAY
        when (businessType) {
            "HOTEL" -> {
                val rooms = db.hotelDao().getAllRoomsOnce().count { !it.isDeleted }.coerceAtLeast(1)
                val bookings = db.hotelDao().getAllBookingsOnce().filter { !it.isDeleted && it.status != "CANCELLED" }
                fun nights(from: Long) = (0 until 7).sumOf { d -> val day = from + d * DAY; bookings.count { it.checkInDate < day + DAY && it.checkOutDate > day } }
                val now = nights(start); val before = nights(prevStart)
                "📅 **Tu semana** (últimos 7 días)\nNoches ocupadas: $now de ${rooms * 7} (${now * 100 / (rooms * 7)} %), ${pct(now.toDouble(), before.toDouble())} que la semana anterior ($before)."
            }
            "LOANS" -> {
                val pays = db.loanDao().getAllPaymentsOnce().filter { it.type == 0 }
                fun sum(a: Long, b: Long) = pays.filter { it.timestamp in a until b }.sumOf { it.amount + it.lateFeeAmount }
                val now = sum(start, end); val before = sum(prevStart, start)
                "📅 **Tu semana** (últimos 7 días)\nCobrado: **${money(context, now)}**, ${pct(now, before)} que la semana anterior (${money(context, before)})."
            }
            else -> {
                val now = db.saleDao().getSalesInRange(start, end - 1)
                val before = db.saleDao().getSalesInRange(prevStart, start - 1)
                val profit = now.sumOf { it.total - it.costoUnitario * it.cantidad }
                val profitBefore = before.sumOf { it.total - it.costoUnitario * it.cantidad }
                val top = now.groupBy { it.nombreProducto }.mapValues { e -> e.value.sumOf { it.cantidad } }.entries.sortedByDescending { it.value }.take(3)
                "📅 **Tu semana** (últimos 7 días)\nVentas: **${money(context, now.sumOf { it.total })}** (${pct(now.sumOf { it.total }, before.sumOf { it.total })} que la semana anterior).\n" +
                    "Ganancia: ${money(context, profit)} (${pct(profit, profitBefore)}).\n" +
                    (if (top.isNotEmpty()) "Lo que más salió: " + top.joinToString(", ") { "${it.key} (${it.value})" } + "." else "No hubo ventas esta semana.")
            }
        }
    }
}
