package com.gomezmart.app.performance

import com.gomezmart.app.data.ExpenseEntity
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelChargeEntity
import com.gomezmart.app.data.HotelPaymentEntity
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.HotelRoomTypeEntity
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt
import com.gomezmart.app.util.tr

/** Cálculo puro del Rendimiento del Hospedaje (ocupación, tarifa promedio, ingreso por habitación…). */
object HotelPerformanceEngine {

    private const val DAY = StorePerformanceEngine.DAY_MS

    data class Summary(
        val income: Double,
        val expenses: Double,
        val nightsSold: Int,
        val roomNightsAvailable: Int,
        val stays: Int,
        val avgStay: Double
    ) {
        val net: Double get() = income - expenses
        val marginPct: Int get() = if (income > 0) ((net / income) * 100).roundToInt() else 0
        val occupancyPct: Int get() = if (roomNightsAvailable > 0) ((nightsSold * 100.0) / roomNightsAvailable).roundToInt().coerceIn(0, 100) else 0
        /** Tarifa promedio por noche vendida (ADR). */
        val adr: Double get() = if (nightsSold > 0) income / nightsSold else 0.0
        /** Ingreso por habitación disponible por noche (RevPAR). */
        val revPar: Double get() = if (roomNightsAvailable > 0) income / roomNightsAvailable else 0.0
        val isEmpty: Boolean get() = income <= 0 && expenses <= 0 && nightsSold == 0
    }

    data class TypeRank(val name: String, val rooms: Int, val income: Double, val occupancyPct: Int)

    data class Result(
        val current: Summary,
        val previous: Summary,
        val dailyIncomeNow: List<Double>,
        val dailyIncomeBefore: List<Double>,
        val weekdayOccupancy: IntArray,
        val byType: List<TypeRank>,
        val extras: Double,
        val guests: Int,
        val returningPct: Int,
        val cancelPct: Int,
        val pendingNow: Double,
        val pendingGuests: Int,
        val upcoming7: Int,
        val upcomingDeposits: Double,
        val idleRooms: List<Pair<String, Int>>,
        val weekendAhead: Int?,
        val health: StorePerformanceEngine.Health,
        val insights: List<StorePerformanceEngine.Insight>,
        val monthly: List<Pair<String, Summary>>,
        val monthIncome: Double
    )

    fun businessExpenses(all: List<ExpenseEntity>) = all.filter {
        !it.isDeleted && it.isPaid && !it.isPersonal && it.businessSystem.equals("HOTEL", ignoreCase = true)
    }

    /** Ingreso cobrado: pagos + anticipos de reservas que aún no tienen pagos registrados. */
    fun income(payments: List<HotelPaymentEntity>, bookings: List<HotelBookingEntity>, from: Long, to: Long): Double {
        val paidBookings = payments.map { it.bookingId }.toSet()
        return payments.filter { it.timestamp in from..to }.sumOf { it.amount } +
            bookings.filter { it.timestamp in from..to && it.status != "CANCELLED" && it.id !in paidBookings }.sumOf { it.deposit }
    }

    /** Noches que una reserva ocupa dentro de [from, to]. */
    fun nightsIn(b: HotelBookingEntity, from: Long, to: Long, now: Long): Int {
        if (b.status == "CANCELLED" || b.checkInDate <= 0) return 0
        val end = when {
            b.checkOutDate > b.checkInDate -> b.checkOutDate
            b.status == "CHECKED_IN" -> maxOf(now, b.checkInDate + DAY)
            else -> b.checkInDate + DAY
        }
        val s = maxOf(b.checkInDate, from)
        val e = minOf(end, to + 1)
        if (e <= s) return 0
        return ((e - s + DAY / 2) / DAY).toInt().coerceAtLeast(if (b.checkInDate in from..to) 1 else 0)
    }

    fun summarize(
        payments: List<HotelPaymentEntity>, bookings: List<HotelBookingEntity>, rooms: Int,
        expenses: List<ExpenseEntity>, from: Long, to: Long, now: Long
    ): Summary {
        val days = (((to - from) / DAY) + 1).toInt().coerceAtLeast(1)
        val nights = bookings.sumOf { nightsIn(it, from, to, now) }
        val arrivals = bookings.filter { it.status != "CANCELLED" && it.checkInDate in from..to }
        val stayLengths = arrivals.map { b ->
            if (b.checkOutDate > b.checkInDate) ((b.checkOutDate - b.checkInDate + DAY / 2) / DAY).toInt().coerceAtLeast(1) else 1
        }
        return Summary(
            income = income(payments, bookings, from, to),
            expenses = expenses.filter { it.fecha in from..to }.sumOf { it.monto },
            nightsSold = nights,
            roomNightsAvailable = rooms * days,
            stays = arrivals.size,
            avgStay = if (stayLengths.isNotEmpty()) stayLengths.average() else 0.0
        )
    }

    fun compute(
        payments: List<HotelPaymentEntity>,
        bookings: List<HotelBookingEntity>,
        rooms: List<HotelRoomEntity>,
        types: List<HotelRoomTypeEntity>,
        charges: List<HotelChargeEntity>,
        allExpenses: List<ExpenseEntity>,
        from: Long, to: Long, prevFrom: Long, prevTo: Long, now: Long,
        tz: TimeZone = TimeZone.getDefault()
    ): Result {
        val pays = payments.filter { !it.isDeleted }
        val books = bookings.filter { !it.isDeleted }
        val liveRooms = rooms.filter { !it.isDeleted }
        val roomCount = liveRooms.size
        val expenses = businessExpenses(allExpenses)
        val cur = summarize(pays, books, roomCount, expenses, from, to, now)
        val prev = summarize(pays, books, roomCount, expenses, prevFrom, prevTo, now)
        val days = (((to - from) / DAY) + 1).toInt().coerceIn(1, 366)

        fun dailyIncome(start: Long): List<Double> {
            var acc = 0.0
            return (0 until days).map { i -> acc += income(pays, books, start + i * DAY, start + (i + 1) * DAY - 1); acc }
        }

        // Ocupación promedio por día de semana (0 = lunes) dentro del periodo
        val occSum = IntArray(7); val occCount = IntArray(7)
        val cal = Calendar.getInstance(tz)
        for (i in 0 until days) {
            val dayStart = from + i * DAY
            if (dayStart > now) break
            cal.timeInMillis = dayStart
            val w = (cal.get(Calendar.DAY_OF_WEEK) + 5) % 7
            val occupied = books.count { nightsIn(it, dayStart, dayStart + DAY - 1, now) > 0 }
            occSum[w] += if (roomCount > 0) (occupied * 100 / roomCount).coerceAtMost(100) else 0
            occCount[w]++
        }
        val weekdayOcc = IntArray(7) { if (occCount[it] > 0) occSum[it] / occCount[it] else 0 }

        // Rendimiento por tipo de habitación
        val typeName = types.associate { it.id to it.name }
        val roomType = liveRooms.associate { it.id to (it.roomTypeId?.let(typeName::get) ?: it.type.ifBlank { "Otra" }) }
        val bookingRoom = books.associate { it.id to it.roomId }
        val incomeByType = HashMap<String, Double>()
        pays.filter { it.timestamp in from..to }.forEach { p ->
            val t = roomType[bookingRoom[p.bookingId]] ?: return@forEach
            incomeByType[t] = (incomeByType[t] ?: 0.0) + p.amount
        }
        val byType = liveRooms.groupBy { roomType[it.id] ?: "Otra" }.map { (name, rs) ->
            val ids = rs.map { it.id }.toSet()
            val nights = books.filter { it.roomId in ids }.sumOf { nightsIn(it, from, to, now) }
            val available = rs.size * days
            TypeRank(name, rs.size, incomeByType[name] ?: 0.0, if (available > 0) (nights * 100 / available).coerceAtMost(100) else 0)
        }.sortedByDescending { it.income }

        val extras = charges.filter { !it.isDeleted && it.timestamp in from..to }.sumOf { it.amount }

        // Huéspedes
        fun guestKey(b: HotelBookingEntity) = b.guestDoc.trim().ifBlank { b.guestName.trim().lowercase(Locale.ROOT) }
        val arrivals = books.filter { it.status != "CANCELLED" && it.checkInDate in from..to }
        val guests = arrivals.map(::guestKey).filter { it.isNotBlank() }.toSet()
        val earlier = books.filter { it.status != "CANCELLED" && it.checkInDate in 1 until from }.map(::guestKey).toSet()
        val returningPct = if (guests.isNotEmpty()) (guests.count { it in earlier } * 100 / guests.size) else 0
        val created = books.filter { it.timestamp in from..to }
        val cancelPct = if (created.isNotEmpty()) created.count { it.status == "CANCELLED" } * 100 / created.size else 0

        // Pendiente de huéspedes alojados ahora
        // Misma regla que la ficha del huésped: estancia + consumos - pagos (antes faltaban los consumos).
        val paysByBooking = pays.groupBy { it.bookingId }
        val chargesByBooking = charges.filter { !it.isDeleted }.groupBy { it.bookingId }
        val inHouse = books.filter { it.status == "CHECKED_IN" }
        val pendingList = inHouse.map { b ->
            com.gomezmart.app.util.PaymentGuard.hotelPendingBalance(
                b, chargesByBooking[b.id].orEmpty(), paysByBooking[b.id].orEmpty()
            )
        }
        val pendingNow = pendingList.sum()
        val pendingGuests = pendingList.count { it > 0.009 }

        val upcoming = books.filter { it.status == "CONFIRMED" && it.checkInDate in now..(now + 7 * DAY) }

        // Habitaciones sin alquilar hace 7+ días
        val lastUse = books.filter { it.status != "CANCELLED" }.groupBy { it.roomId }
            .mapValues { (_, bs) -> bs.maxOf { b -> if (b.status == "CHECKED_IN") now else maxOf(b.checkOutDate, b.checkInDate) } }
        val idle = liveRooms.filter { it.status != "OCCUPIED" && it.status != "MAINTENANCE" }.mapNotNull { r ->
            val last = lastUse[r.id] ?: return@mapNotNull null
            val d = ((now - last) / DAY).toInt()
            if (d >= 7) r.number.ifBlank { "?" } to d else null
        }.sortedByDescending { it.second }

        // Ocupación reservada del próximo viernes y sábado
        val weekendAhead = run {
            if (roomCount == 0) return@run null
            val c = Calendar.getInstance(tz).apply { timeInMillis = now; set(Calendar.HOUR_OF_DAY, 12) }
            while (c.get(Calendar.DAY_OF_WEEK) != Calendar.FRIDAY) c.add(Calendar.DAY_OF_YEAR, 1)
            val fri = c.timeInMillis
            val friOcc = books.count { it.status != "CANCELLED" && nightsIn(it, fri, fri + 1, now) > 0 }
            val satOcc = books.count { it.status != "CANCELLED" && nightsIn(it, fri + DAY, fri + DAY + 1, now) > 0 }
            ((friOcc + satOcc) * 50 / roomCount).coerceAtMost(100)
        }

        val health = health(cur, prev, pendingNow)
        val insights = insights(cur, weekdayOcc, days, idle, pendingNow, pendingGuests, weekendAhead)

        val monthly = run {
            val names = listOf("Ene", "Feb", "Mar", "Abr", "May", "Jun", "Jul", "Ago", "Sep", "Oct", "Nov", "Dic")
            val c = Calendar.getInstance(tz).apply {
                timeInMillis = now; set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0); add(Calendar.MONTH, -11)
            }
            (0 until 12).map {
                val s = c.timeInMillis
                val label = names[c.get(Calendar.MONTH)]
                c.add(Calendar.MONTH, 1)
                label to summarize(pays, books, roomCount, expenses, s, minOf(c.timeInMillis - 1, now), now)
            }
        }

        return Result(
            cur, prev, dailyIncome(from), dailyIncome(prevFrom), weekdayOcc, byType, extras,
            guests.size, returningPct, cancelPct, pendingNow, pendingGuests, upcoming.size, upcoming.sumOf { it.deposit },
            idle, weekendAhead, health, insights, monthly, monthly.last().second.income
        )
    }

    fun health(cur: Summary, prev: Summary, pending: Double): StorePerformanceEngine.Health {
        if (cur.isEmpty) return StorePerformanceEngine.Health(0, "Sin movimientos", listOf(false to "Registra reservas y pagos para calcular tu salud"))
        val signals = mutableListOf<Pair<Boolean, String>>()
        var score = 0
        val occ = cur.occupancyPct
        score += when { occ >= 65 -> 25; occ >= 40 -> 16; else -> 6 }
        signals += if (occ >= 50) true to "Ocupación de $occ%" else false to "Ocupación baja ($occ%)"
        val growth = StorePerformanceEngine.pctChange(cur.net, prev.net)
        score += when { growth == null -> 15; growth >= 5 -> 25; growth >= -5 -> 17; else -> 6 }
        if (growth != null) signals += if (growth >= 0) true to "Ganas más que el periodo anterior" else false to "Ganas ${-growth}% menos que el periodo anterior"
        val m = cur.marginPct
        score += when { m >= 40 -> 25; m >= 20 -> 17; m >= 0 -> 8; else -> 0 }
        signals += if (m >= 20) true to "Margen sano ($m%)" else false to "Margen bajo ($m%): revisa gastos"
        val ratio = if (cur.income > 0) pending / cur.income else 0.0
        score += when { ratio <= 0.1 -> 25; ratio <= 0.3 -> 15; else -> 5 }
        if (pending > 0.009) signals += (ratio <= 0.1) to "Pendiente de cobro a huéspedes alojados"
        val label = when { score >= 75 -> "Buena"; score >= 50 -> "Regular"; else -> "En riesgo" }
        return StorePerformanceEngine.Health(score.coerceIn(0, 100), label, signals)
    }

    private val WEEKDAYS = listOf("lunes", "martes", "miércoles", "jueves", "viernes", "sábados", "domingos")

    fun insights(
        cur: Summary, weekdayOcc: IntArray, days: Int, idle: List<Pair<String, Int>>,
        pending: Double, pendingGuests: Int, weekendAhead: Int?
    ): List<StorePerformanceEngine.Insight> {
        val out = mutableListOf<StorePerformanceEngine.Insight>()
        if (pending > 0.009) out += StorePerformanceEngine.Insight(tr(com.gomezmart.app.R.string.c_pendientes_de_ahora_cobra_antes_del, StorePerformanceEngine.money(pending), pendingGuests, if (pendingGuests == 1) "huésped alojado" else "huéspedes alojados"))
        if (weekendAhead != null && weekendAhead >= 80) out += StorePerformanceEngine.Insight(tr(com.gomezmart.app.R.string.c_este_fin_de_semana_ya_tienes, weekendAhead))
        idle.firstOrNull()?.let { (room, d) ->
            out += StorePerformanceEngine.Insight(tr(com.gomezmart.app.R.string.c_hab_lleva_dias_sin_alquilarse_revisala, room, d), StorePerformanceEngine.Insight.Action.FEATURED)
        }
        if (days >= 14) {
            val withData = weekdayOcc.indices.filter { weekdayOcc[it] > 0 }
            if (withData.size >= 4) {
                val low = withData.minByOrNull { weekdayOcc[it] }!!
                val high = withData.maxByOrNull { weekdayOcc[it] }!!
                if (weekdayOcc[high] - weekdayOcc[low] >= 30) out += StorePerformanceEngine.Insight(tr(com.gomezmart.app.R.string.c_los_solo_llenas_una_tarifa_especial, WEEKDAYS[low], weekdayOcc[low]))
            }
        }
        return out.take(4)
    }
}
