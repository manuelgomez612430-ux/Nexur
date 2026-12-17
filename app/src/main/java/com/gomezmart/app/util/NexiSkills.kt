package com.gomezmart.app.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.gomezmart.app.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Habilidades de Nexi que calcula la app (sin IA): pedido al proveedor, recordatorios de deuda,
 * avisos del día, pronóstico, ruta de cobro, puntaje de clientes, reporte del mes, mensajes de
 * clientes del Mercado y tareas del equipo. La IA solo decide cuándo usarlas y redacta.
 */
object NexiSkills {

    private const val DAY = 24L * 60 * 60 * 1000

    private fun money(context: Context, v: Double) = CurrencyManager.format(v, context)

    fun startOfDay(offset: Int = 0, now: Long = System.currentTimeMillis()): Long = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, offset)
    }.timeInMillis

    fun businessName(context: Context, businessType: String): String {
        val p = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        return p.getString("${businessType}_name", null)?.takeIf { it.isNotBlank() }
            ?: p.getString("business_name", null)?.takeIf { it.isNotBlank() }
            ?: "GoMezMart"
    }

    // ------------------------------------------------------------------ 1. PEDIDO AL PROVEEDOR

    data class RestockLine(val name: String, val stock: Int, val dailyRate: Double, val daysLeft: Double?, val suggested: Int)

    /** Pura: cuánto pedir para cubrir [coverDays] según el ritmo de venta. */
    fun suggestRestock(stock: Int, unitsSold: Int, windowDays: Int, coverDays: Int = 14): RestockLine? {
        val rate = if (windowDays > 0) unitsSold.toDouble() / windowDays else 0.0
        val daysLeft = if (rate > 0) stock / rate else null
        val need = ceil(rate * coverDays - stock).toInt()
        val lowWithoutSales = rate == 0.0 && stock <= 0
        if (need <= 0 && !lowWithoutSales) return null
        if (daysLeft != null && daysLeft > 7 && stock > 5) return null
        return RestockLine("", stock, rate, daysLeft, need.coerceAtLeast(if (lowWithoutSales) 0 else 1))
    }

    suspend fun restockList(context: Context): List<RestockLine> = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val units = db.saleDao().getTopSellingProductIds(startOfDay(-14), 1000).associate { it.productId to it.totalUnits }
        db.productDao().allProducts.filter { !it.isDeleted }.mapNotNull { p ->
            suggestRestock(p.stock, units[p.id] ?: 0, 14)?.copy(name = p.nombre)
        }.filter { it.suggested > 0 }
            .sortedWith(compareBy<RestockLine> { it.daysLeft ?: 0.0 }.thenByDescending { it.dailyRate })
            .take(30)
    }

    suspend fun supplierOrderText(context: Context): Pair<String, String?> {
        val list = restockList(context)
        if (list.isEmpty()) {
            val idleLow = withContext(Dispatchers.IO) { AppDatabase.getDatabase(context).productDao().getPocoStock().size }
            return ("No hace falta pedir nada por ahora: con lo que vendes, tu stock alcanza para más de una semana." +
                if (idleLow > 0) " Tienes $idleLow producto(s) con poco stock, pero casi no se venden o les alcanza más de una semana, así que no urge reponerlos." else "") to null
        }
        val summary = "Para cubrir unas 2 semanas de venta te conviene pedir:\n" + list.joinToString("\n") { l ->
            val left = l.daysLeft?.let { if (it < 1) "se acaba hoy" else "alcanza ~${it.roundToInt()} día(s)" } ?: "agotado"
            "- ${l.name}: ${l.suggested} u. (tienes ${l.stock}, $left)"
        }
        val order = "Hola, buen día. Quisiera hacer el siguiente pedido para ${businessName(context, "PRODUCTS")}:\n" +
            list.joinToString("\n") { "• ${it.suggested} × ${it.name}" } + "\n¿Me confirma precios y fecha de entrega? Gracias."
        return summary to order
    }

    // ------------------------------------------------------------------ 2. RECORDAR A LOS QUE DEBEN

    data class DebtReminder(val name: String, val phone: String, val amount: Double, val detail: String)

    suspend fun debtReminders(context: Context, businessType: String): List<DebtReminder> = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        if (businessType == "LOANS") {
            val dao = db.loanDao()
            val clients = dao.getAllClientsOnce().filter { !it.isDeleted }.associateBy { it.id }
            val loans = dao.getAllLoansOnce().filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }.associateBy { it.id }
            val now = System.currentTimeMillis()
            dao.getAllInstallmentsOnce()
                .filter { !it.isDeleted && it.loanId in loans && it.status != "PAID" && it.dueDate in 1 until startOfDay(1) && it.amount - it.amountPaid > 0.009 }
                .groupBy { loans[it.loanId]!!.clientId }
                .mapNotNull { (cid, list) ->
                    val c = clients[cid] ?: return@mapNotNull null
                    val late = TimeUnit.MILLISECONDS.toDays((now - list.minOf { it.dueDate }).coerceAtLeast(0))
                    DebtReminder(c.name, c.phone, list.sumOf { it.amount - it.amountPaid },
                        if (late > 0) "${list.size} cuota(s), hasta $late día(s) de atraso" else "cuota de hoy")
                }.sortedByDescending { it.amount }
        } else {
            db.debtorDao().getAllDebtors().filter { !it.isDeleted && it.deudaTotal > 0.004 }
                .sortedByDescending { it.deudaTotal }
                .map { DebtReminder(it.nombre, it.telefono, it.deudaTotal, "saldo pendiente") }
        }
    }

    fun reminderMessage(context: Context, businessType: String, r: DebtReminder): String {
        val biz = businessName(context, businessType)
        return if (businessType == "LOANS") {
            "Hola ${r.name}, te saluda $biz. Te recordamos que tienes un pago pendiente de ${money(context, r.amount)} (${r.detail}). Avísanos cuando puedas pagar. ¡Gracias!"
        } else {
            "Hola ${r.name}, te saluda $biz. Te recordamos tu saldo pendiente de ${money(context, r.amount)}. Cuando puedas, pásate o avísanos para coordinar el pago. ¡Gracias!"
        }
    }

    // ------------------------------------------------------------------ 3. AVISOS DEL DÍA

    /** (clave única del día, texto). Solo lo importante; vacío si todo está bien. */
    suspend fun insights(context: Context, businessType: String, now: Long = System.currentTimeMillis()): List<Pair<String, String>> = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val out = mutableListOf<Pair<String, String>>()
        when (businessType) {
            "HOTEL" -> {
                val rooms = db.hotelDao().getAllRoomsOnce().associate { it.id to it.number }
                db.hotelDao().getAllBookingsOnce()
                    .filter { !it.isDeleted && it.status == "CHECKED_IN" && it.checkOutDate in 1 until now - 30 * 60 * 1000 }
                    .forEach { b ->
                        val mins = TimeUnit.MILLISECONDS.toMinutes(now - b.checkOutDate)
                        val late = if (mins >= 120) "${mins / 60} h" else "$mins min"
                        out += "late_out_${b.id}" to "La habitación ${rooms[b.roomId] ?: "?"} (${b.guestName}) debía salir hace $late."
                    }
                val arrivals = db.hotelDao().getAllBookingsOnce()
                    .count { !it.isDeleted && it.status == "CONFIRMED" && it.checkInDate in startOfDay(0, now) until startOfDay(1, now) }
                if (arrivals > 0) out += "arrivals" to "Hoy llegan $arrivals reserva(s). Revisa que las habitaciones estén limpias."
            }
            "LOANS" -> {
                val r = debtReminders(context, "LOANS")
                val late = r.filter { !it.detail.startsWith("cuota de hoy") }
                if (late.isNotEmpty()) out += "late_${late.size}" to "${late.size} cliente(s) atrasado(s) por ${money(context, late.sumOf { it.amount })}. Puedo prepararte los recordatorios."
            }
            else -> {
                restockList(context).filter { (it.daysLeft ?: 0.0) <= 2.0 && it.dailyRate > 0 }.take(3).forEach { l ->
                    val txt = if ((l.daysLeft ?: 0.0) < 1) "se te acaba hoy" else "te quedan unos ${l.daysLeft!!.roundToInt()} día(s)"
                    out += "stock_${l.name}" to "${l.name}: $txt al ritmo de venta (tienes ${l.stock})."
                }
                val hour = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
                if (hour >= 14) {
                    val elapsed = now - startOfDay(0, now)
                    val today = db.saleDao().getSalesAmountInRange(startOfDay(0, now), now)
                    val past = (1..4).map { w -> db.saleDao().getSalesAmountInRange(startOfDay(-7 * w, now), startOfDay(-7 * w, now) + elapsed) }
                    val avg = past.average()
                    if (avg > 0 && past.count { it > 0 } >= 2) {
                        val pct = ((today / avg - 1) * 100).roundToInt()
                        val day = SimpleDateFormat("EEEE", Locale("es")).format(Date(now))
                        if (pct <= -40) out += "sales_low" to "Hoy vas ${-pct} % por debajo de un $day normal a esta hora (${money(context, today)} contra ${money(context, avg)})."
                        if (pct >= 50) out += "sales_high" to "¡Buen día! Vas $pct % por encima de un $day normal a esta hora (${money(context, today)})."
                    }
                }
            }
        }
        out
    }

    // ------------------------------------------------------------------ 4. PRONÓSTICO

    /** Pura: promedio por día de la semana (índice 1..7 de Calendar) con las semanas observadas. */
    fun weekdayAverages(dailyTotals: Map<Long, Double>, weeks: Int): Map<Int, Double> {
        val sums = mutableMapOf<Int, Double>()
        dailyTotals.forEach { (dayStart, total) ->
            val dow = Calendar.getInstance().apply { timeInMillis = dayStart }.get(Calendar.DAY_OF_WEEK)
            sums[dow] = (sums[dow] ?: 0.0) + total
        }
        return (1..7).associateWith { (sums[it] ?: 0.0) / weeks.coerceAtLeast(1) }
    }

    suspend fun forecast(context: Context, businessType: String): String = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        when (businessType) {
            "LOANS" -> {
                val dao = db.loanDao()
                val active = dao.getAllLoansOnce().filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }.map { it.id }.toSet()
                val pend = dao.getAllInstallmentsOnce().filter { !it.isDeleted && it.loanId in active && it.status != "PAID" && it.amount - it.amountPaid > 0.009 }
                val next7 = pend.filter { it.dueDate in startOfDay() until startOfDay(7) }
                val late = pend.filter { it.dueDate in 1 until startOfDay() }
                "Próximos 7 días: deberías cobrar ${money(context, next7.sumOf { it.amount - it.amountPaid })} en ${next7.size} cuota(s).\n" +
                    "Además hay ${money(context, late.sumOf { it.amount - it.amountPaid })} vencido en ${late.size} cuota(s).\n" +
                    (1..7).joinToString("\n") { d ->
                        val from = startOfDay(d - 1)
                        val day = SimpleDateFormat("EEE d", Locale("es")).format(Date(from))
                        val sum = next7.filter { it.dueDate in from until from + DAY }.sumOf { it.amount - it.amountPaid }
                        "- $day: ${money(context, sum)}"
                    }
            }
            "HOTEL" -> {
                val rooms = db.hotelDao().getAllRoomsOnce().count { !it.isDeleted }.coerceAtLeast(1)
                val bookings = db.hotelDao().getAllBookingsOnce().filter { !it.isDeleted && (it.status == "CONFIRMED" || it.status == "CHECKED_IN") }
                var nights = 0
                var revenue = 0.0
                val lines = (0 until 7).map { d ->
                    val from = startOfDay(d)
                    val occ = bookings.filter { it.checkInDate < from + DAY && it.checkOutDate > from }
                    nights += occ.size
                    revenue += occ.sumOf { b ->
                        val n = ((b.checkOutDate - b.checkInDate) / DAY).toInt().coerceAtLeast(1)
                        b.totalAmount / n
                    }
                    "- ${SimpleDateFormat("EEE d", Locale("es")).format(Date(from))}: ${occ.size} de $rooms habitaciones (${occ.size * 100 / rooms} %)"
                }
                "Próximos 7 días con lo ya reservado: $nights noches ocupadas de ${rooms * 7} (${nights * 100 / (rooms * 7)} %), unos ${money(context, revenue)} en hospedaje.\n" +
                    lines.joinToString("\n")
            }
            else -> {
                val sales = db.saleDao().getSalesInRange(startOfDay(-28), startOfDay() - 1)
                val byDay = sales.groupBy { startOfDay(0, it.timestamp) }.mapValues { e -> e.value.sumOf { it.total } }
                val avg = weekdayAverages(byDay, 4)
                val days = (0 until 7).map { startOfDay(it) }
                val total = days.sumOf { d -> avg[Calendar.getInstance().apply { timeInMillis = d }.get(Calendar.DAY_OF_WEEK)] ?: 0.0 }
                if (total <= 0.0) return@withContext "Todavía no hay ventas suficientes de las últimas 4 semanas para pronosticar."
                val restock = restockList(context).take(5)
                "Con tus últimas 4 semanas, en los próximos 7 días venderías unos ${money(context, total)}.\n" +
                    days.joinToString("\n") { d ->
                        val dow = Calendar.getInstance().apply { timeInMillis = d }.get(Calendar.DAY_OF_WEEK)
                        "- ${SimpleDateFormat("EEE d", Locale("es")).format(Date(d))}: ${money(context, avg[dow] ?: 0.0)}"
                    } +
                    (if (restock.isNotEmpty()) "\nPara esa semana conviene reponer: " + restock.joinToString(", ") { "${it.name} (${it.suggested})" } else "")
            }
        }
    }

    // ------------------------------------------------------------------ 8. RUTA DE COBRO Y PUNTAJE

    /** Pura: puntaje 0-100 según cuotas vencidas pagadas a tiempo y atraso actual. */
    fun punctualityScore(dueCount: Int, paidDueCount: Int, openLateCount: Int, maxDaysLate: Long): Int {
        if (dueCount == 0) return 100
        val base = 100.0 * paidDueCount / dueCount
        return (base - openLateCount * 5 - maxDaysLate.coerceAtMost(60) * 1.0).roundToInt().coerceIn(0, 100)
    }

    fun scoreLabel(score: Int) = when {
        score >= 85 -> "Excelente"
        score >= 65 -> "Bueno"
        score >= 40 -> "Regular"
        else -> "Riesgoso"
    }

    suspend fun clientScores(context: Context): List<Triple<String, Int, String>> = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).loanDao()
        val clients = dao.getAllClientsOnce().filter { !it.isDeleted }.associateBy { it.id }
        val loans = dao.getAllLoansOnce().filter { !it.isDeleted }.associateBy { it.id }
        val now = System.currentTimeMillis()
        dao.getAllInstallmentsOnce().filter { !it.isDeleted && it.loanId in loans && it.dueDate in 1 until now }
            .groupBy { loans[it.loanId]!!.clientId }
            .mapNotNull { (cid, list) ->
                val c = clients[cid] ?: return@mapNotNull null
                val open = list.filter { it.status != "PAID" && it.amount - it.amountPaid > 0.009 }
                val maxLate = open.maxOfOrNull { TimeUnit.MILLISECONDS.toDays(now - it.dueDate) } ?: 0L
                val s = punctualityScore(list.size, list.size - open.size, open.size, maxLate)
                Triple(c.name, s, "${list.size - open.size}/${list.size} cuotas vencidas pagadas" + if (open.isNotEmpty()) ", atraso de hasta $maxLate día(s)" else "")
            }.sortedByDescending { it.second }
    }

    suspend fun collectionRoute(context: Context): String = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).loanDao()
        val clients = dao.getAllClientsOnce().filter { !it.isDeleted }.associateBy { it.id }
        val loans = dao.getAllLoansOnce().filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }.associateBy { it.id }
        val now = System.currentTimeMillis()
        val due = dao.getAllInstallmentsOnce().filter {
            !it.isDeleted && it.loanId in loans && it.status != "PAID" && it.amount - it.amountPaid > 0.009 && it.dueDate in 1 until startOfDay(1)
        }
        if (due.isEmpty()) return@withContext "Hoy no tienes cobros pendientes ni vencidos. 🎉"
        data class Stop(val name: String, val zone: String, val address: String, val amount: Double, val daysLate: Long)
        val stops = due.groupBy { loans[it.loanId]!!.clientId }.mapNotNull { (cid, list) ->
            val c = clients[cid] ?: return@mapNotNull null
            val addr = c.address?.trim().orEmpty()
            val zone = addr.split(",", "-").lastOrNull { it.isNotBlank() }?.trim()?.takeIf { addr.isNotBlank() } ?: "Sin dirección"
            Stop(c.name, zone, addr, list.sumOf { it.amount - it.amountPaid }, TimeUnit.MILLISECONDS.toDays((now - list.minOf { it.dueDate }).coerceAtLeast(0)))
        }
        // Por zona (las zonas con más por cobrar primero) y dentro de cada zona, el más atrasado primero.
        val zones = stops.groupBy { it.zone }.toList().sortedByDescending { (_, l) -> l.sumOf { it.amount } }
        var n = 0
        "Ruta de cobro de hoy: ${stops.size} cliente(s), ${money(context, stops.sumOf { it.amount })} en total.\n" +
            zones.joinToString("\n") { (zone, list) ->
                "📍 $zone (${money(context, list.sumOf { it.amount })})\n" + list.sortedWith(compareByDescending<Stop> { it.daysLate }.thenByDescending { it.amount })
                    .joinToString("\n") { s ->
                        n++
                        "  $n. ${s.name}: ${money(context, s.amount)}" + (if (s.daysLate > 0) " · ${s.daysLate} día(s) de atraso" else " · vence hoy") +
                            (if (s.address.isNotBlank()) " · ${s.address}" else "")
                    }
            }
    }

    // ------------------------------------------------------------------ 6. REPORTE DEL MES (PDF)

    fun isPaidPlan(context: Context): Boolean =
        BillingManager.isPaidTier(BillingManager.getActiveTier(context)) ||
            BillingManager.hasActiveCourtesyPlan(context)

    suspend fun monthReport(context: Context, businessType: String): Intent = withContext(Dispatchers.IO) {
        val month = SimpleDateFormat("MMMM yyyy", Locale("es")).format(Date()).replaceFirstChar { it.uppercase() }
        val rows = mutableListOf<Pair<String, String>>()
        fun section(title: String, body: String) {
            rows += "" to title
            body.lines().map { it.trim().removePrefix("- ").removePrefix("• ") }.filter { it.isNotBlank() }.forEach { line ->
                val idx = line.indexOf(':')
                if (idx in 1..55 && line.length - idx < 40) rows += line.substring(0, idx).trim() to line.substring(idx + 1).trim()
                else line.chunked(90).forEach { rows += it to "" }
            }
        }
        val run: suspend (String, Map<String, String>) -> String = { tool, args ->
            NexiToolbox.run(context, businessType, tool, org.json.JSONObject(args)).replace("**", "")
        }
        when (businessType) {
            "LOANS" -> {
                section("Cartera", run("cartera", emptyMap()))
                section("Cobros vencidos", run("cobros", mapOf("tipo" to "vencidos")))
                section("Clientes", run("consejos", emptyMap()))
            }
            "HOTEL" -> {
                section("Ocupación de hoy", run("ocupacion", emptyMap()))
                section("Últimos 30 días", run("consejos", emptyMap()))
            }
            else -> {
                section("Ventas del mes", run("ventas", mapOf("periodo" to "mes")))
                section("Deudores", run("deudores", emptyMap()))
                section("Productos", run("consejos", emptyMap()))
            }
        }
        NexiGoals.progressLine(context, businessType)?.let { section("Meta del mes", it.removePrefix("🎯 ")) }
        val dir = File(context.cacheDir, "exports").apply { mkdirs() }
        val file = File(dir, "Reporte_${businessType}_${System.currentTimeMillis()}.pdf")
        com.gomezmart.app.performance.PerformanceReportPdf.write(file, businessName(context, businessType), "Reporte de $month", rows)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.provider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "Reporte de $month - ${businessName(context, businessType)}")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        Intent.createChooser(send, "Compartir reporte").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    // ------------------------------------------------------------------ 7. MENSAJES DE CLIENTES DEL MERCADO

    data class CustomerChat(val customerUid: String, val name: String, val lastMessages: List<String>)

    /** Conversaciones del chat del negocio que esperan respuesta (null si no se pudo leer). */
    suspend fun waitingCustomers(context: Context): List<CustomerChat>? = withContext(Dispatchers.IO) {
        val owner = com.gomezmart.app.businesschat.BusinessChat.inboxOwnerUid(context) ?: return@withContext null
        try {
            val db = com.google.firebase.firestore.FirebaseFirestore.getInstance()
            val threads = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                com.google.android.gms.tasks.Tasks.await(
                    db.collection("business_inbox").document(owner).collection("threads")
                        .orderBy("lastMessageAt", com.google.firebase.firestore.Query.Direction.DESCENDING).limit(30).get()
                )
            } ?: return@withContext null
            threads.documents.map { com.gomezmart.app.businesschat.BusinessChat.threadFrom(it) }
                .filter { it.waitingReply }
                .take(6)
                .map { t ->
                    val msgs = try {
                        com.google.android.gms.tasks.Tasks.await(
                            db.collection("business_inbox").document(owner).collection("threads").document(t.customerUid)
                                .collection("messages").orderBy("timestamp", com.google.firebase.firestore.Query.Direction.DESCENDING).limit(4).get()
                        ).documents.reversed().map { d ->
                            val who = if (d.getString("side") == com.gomezmart.app.businesschat.BusinessChat.SIDE_BUSINESS) "Tú" else "Cliente"
                            "$who: ${d.getString("message").orEmpty().take(200)}"
                        }
                    } catch (_: Exception) { listOf("Cliente: ${t.lastMessage.take(200)}") }
                    CustomerChat(t.customerUid, t.customerName.ifBlank { "Cliente" }, msgs)
                }
        } catch (e: Exception) {
            android.util.Log.w("NexiSkills", "No se pudo leer el chat del negocio: ${e.message}")
            null
        }
    }

    suspend fun customerMessagesText(context: Context): String {
        val list = waitingCustomers(context) ?: return "No pude leer los mensajes de tus clientes ahora (sin conexión o sin permiso)."
        if (list.isEmpty()) return "No tienes mensajes de clientes esperando respuesta. 👌"
        return "Clientes esperando respuesta:\n" + list.joinToString("\n") { c -> "• ${c.name}:\n" + c.lastMessages.joinToString("\n") { "   $it" } }
    }

    // ------------------------------------------------------------------ 5. TAREAS DEL EQUIPO

    fun guessTaskKind(businessType: String, title: String): String {
        val t = NexiNameMatcher.normalize(title)
        return when {
            businessType == "HOTEL" && Regex("limpi|aseo|tender|sabanas").containsMatchIn(t) -> "CLEANING"
            businessType == "HOTEL" && Regex("arregl|repar|manten|foco|cano|ducha|tv|aire").containsMatchIn(t) -> "MAINTENANCE"
            businessType == "PRODUCTS" && Regex("repon|stock|ordena|anaquel|almacen").containsMatchIn(t) -> "RESTOCK"
            businessType == "PRODUCTS" && Regex("pedido|entreg|delivery").containsMatchIn(t) -> "ORDER"
            businessType == "LOANS" && Regex("cobr").containsMatchIn(t) -> "COLLECTION"
            else -> "GENERAL"
        }
    }

    suspend fun teamTasksText(context: Context, businessType: String): String = withContext(Dispatchers.IO) {
        val owner = com.gomezmart.app.team.TeamWork.currentOwnerUid(context) ?: return@withContext "Inicia sesión para ver las tareas del equipo."
        try {
            val snap = kotlinx.coroutines.withTimeoutOrNull(10_000L) {
                com.google.android.gms.tasks.Tasks.await(
                    com.google.firebase.firestore.FirebaseFirestore.getInstance().collection("users").document(owner)
                        .collection("team_tasks").orderBy("createdAt", com.google.firebase.firestore.Query.Direction.DESCENDING).limit(40).get()
                )
            } ?: return@withContext "No pude leer las tareas del equipo ahora."
            val tasks = snap.documents.map { com.gomezmart.app.team.TeamWork.parseTask(it) }.filter { it.businessType == businessType }
            val open = tasks.filter { it.isOpen }
            val doneToday = tasks.filter { it.status == "DONE" && it.completedAt >= startOfDay() }
            if (open.isEmpty() && doneToday.isEmpty()) return@withContext "No hay tareas del equipo abiertas ni terminadas hoy."
            buildString {
                if (open.isNotEmpty()) append("Abiertas:\n").append(open.take(12).joinToString("\n") { "- ${it.title} → ${it.assigneeLabel()} (${it.statusLabel})" })
                if (doneToday.isNotEmpty()) {
                    if (isNotEmpty()) append("\n")
                    append("Terminadas hoy:\n").append(doneToday.take(12).joinToString("\n") { "- ${it.title} ✓ ${it.completedByName}" })
                }
            }
        } catch (e: Exception) {
            "No pude leer las tareas del equipo (${e.message?.take(60)})."
        }
    }
}

/** Avisos durante el día (cada 3 horas, de 9 a 21 h). Cada aviso sale una sola vez por día. */
class NexiInsightsWorker(
    private val appContext: Context,
    params: androidx.work.WorkerParameters
) : androidx.work.CoroutineWorker(appContext, params) {

    companion object {
        private const val UNIQUE = "nexi_insights"
        private const val PREFS = "NexiInsights"

        fun enabled(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled", true)

        fun setEnabled(context: Context, on: Boolean) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("enabled", on).apply()
            if (on) schedule(context) else try {
                androidx.work.WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE)
            } catch (_: Exception) {}
        }

        fun schedule(context: Context) {
            if (!enabled(context)) return
            try {
                val req = androidx.work.PeriodicWorkRequestBuilder<NexiInsightsWorker>(3, TimeUnit.HOURS)
                    .setInitialDelay(45, TimeUnit.MINUTES)
                    .build()
                androidx.work.WorkManager.getInstance(context.applicationContext)
                    .enqueueUniquePeriodicWork(UNIQUE, androidx.work.ExistingPeriodicWorkPolicy.KEEP, req)
            } catch (_: Exception) {}
        }
    }

    override suspend fun doWork(): Result {
        if (!enabled(appContext)) return Result.success()
        val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        if (hour !in 9..21) return Result.success()
        val bType = NexiMemory.currentBusiness(appContext)
        val items = try { NexiSkills.insights(appContext, bType) } catch (_: Exception) { emptyList() }
        if (items.isEmpty()) return Result.success()
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val day = NexiSkills.startOfDay().toString()
        val sent = prefs.getStringSet("sent_$day", emptySet()).orEmpty()
        val fresh = items.filter { it.first !in sent }.take(3)
        if (fresh.isEmpty()) return Result.success()
        prefs.edit().apply {
            prefs.all.keys.filter { it.startsWith("sent_") && it != "sent_$day" }.forEach { remove(it) }
            putStringSet("sent_$day", sent + fresh.map { it.first })
        }.apply()
        val text = fresh.joinToString("\n") { "• ${it.second}" }
        NexiNotifier.show(appContext, 7201, "💡 Nexi te avisa", text, "¿qué avisos tengo?")
        return Result.success()
    }
}
