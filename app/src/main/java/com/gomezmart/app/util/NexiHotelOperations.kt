package com.gomezmart.app.util

import android.content.Context
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelRoomEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Reservas a futuro hechas por Nexi (mismo registro que la pantalla Reservas, sin cruces de fechas). */
object NexiHotelOperations {

    private const val DAY_MS = 24L * 60L * 60L * 1000L
    private val ACTIVE = setOf("CONFIRMED", "CHECKED_IN")

    /** Acepta "dd/MM/yyyy", "dd/MM", "yyyy-MM-dd", "hoy", "mañana" y "pasado mañana". */
    fun parseDate(raw: String?, now: Long = System.currentTimeMillis()): Long? {
        val t = NexiNameMatcher.normalize(raw.orEmpty())
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 14); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        when (t) {
            "" -> return null
            "hoy" -> return cal.timeInMillis
            "manana" -> return cal.apply { add(Calendar.DAY_OF_YEAR, 1) }.timeInMillis
            "pasado manana" -> return cal.apply { add(Calendar.DAY_OF_YEAR, 2) }.timeInMillis
        }
        val s = raw.orEmpty().trim()
        Regex("^(\\d{4})-(\\d{1,2})-(\\d{1,2})$").find(s)?.let { m ->
            return cal.apply { set(m.groupValues[1].toInt(), m.groupValues[2].toInt() - 1, m.groupValues[3].toInt()) }.timeInMillis
        }
        Regex("^(\\d{1,2})[/-](\\d{1,2})(?:[/-](\\d{2,4}))?$").find(s)?.let { m ->
            val day = m.groupValues[1].toInt()
            val month = m.groupValues[2].toInt() - 1
            if (day !in 1..31 || month !in 0..11) return null
            val yearRaw = m.groupValues[3]
            val year = when {
                yearRaw.isBlank() -> cal.get(Calendar.YEAR)
                yearRaw.length == 2 -> 2000 + yearRaw.toInt()
                else -> yearRaw.toInt()
            }
            val out = Calendar.getInstance().apply { timeInMillis = cal.timeInMillis; set(year, month, day) }
            // "dd/MM" sin año que ya pasó → el próximo año.
            if (yearRaw.isBlank() && out.timeInMillis < now - DAY_MS) out.add(Calendar.YEAR, 1)
            return out.timeInMillis
        }
        return null
    }

    fun formatDate(ms: Long): String = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(ms))

    /** true si [from, to) se cruza con otra reserva o estadía activa de la habitación. */
    fun overlaps(bookings: List<HotelBookingEntity>, roomId: String, from: Long, to: Long): Boolean =
        bookings.any {
            !it.isDeleted && it.roomId == roomId && it.status in ACTIVE &&
                it.checkInDate < to && (if (it.checkOutDate > 0) it.checkOutDate else it.checkInDate + DAY_MS) > from
        }

    /** Habitaciones sin cruce de fechas ni mantenimiento, para elegir o sugerir. */
    suspend fun availableRooms(context: Context, from: Long, nights: Int): List<HotelRoomEntity> = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).hotelDao()
        val bookings = dao.getAllBookingsOnce()
        val to = from + nights.coerceAtLeast(1) * DAY_MS
        dao.getAllRoomsOnce()
            .filter { !it.isDeleted && it.status != "MAINTENANCE" && !overlaps(bookings, it.id, from, to) }
            .sortedBy { it.number.toIntOrNull() ?: Int.MAX_VALUE }
    }

    suspend fun createReservation(
        context: Context,
        roomId: String,
        guestName: String,
        guestPhone: String,
        checkIn: Long,
        nights: Int,
        deposit: Double
    ): NexiBusinessOperations.OperationResult = withContext(Dispatchers.IO) {
        val name = guestName.trim()
        if (name.length < 2) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_dime_el_nombre_del_huesped))
        val n = nights.coerceIn(1, 365)
        val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0) }.timeInMillis
        if (checkIn < today) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_la_fecha_de_llegada_ya_paso))
        val db = AppDatabase.getDatabase(context)
        val dao = db.hotelDao()
        val room = dao.getRoomById(roomId)?.takeIf { !it.isDeleted }
            ?: return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_esa_habitacion))
        val checkOut = checkIn + n * DAY_MS
        if (overlaps(dao.getAllBookingsOnce(), room.id, checkIn, checkOut)) {
            return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_la_habitacion_ya_esta_ocupada_o, room.number))
        }
        val total = room.baseRate * n
        val booking = HotelBookingEntity(
            roomId = room.id,
            guestName = name.split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } },
            guestPhone = guestPhone.trim(),
            guestNationality = "NACIONAL",
            checkInDate = checkIn,
            checkOutDate = checkOut,
            initialNightsPaid = n,
            deposit = deposit.coerceAtLeast(0.0),
            totalAmount = total,
            status = "CONFIRMED",
            notes = "Reserva registrada por Nexi"
        )
        dao.insertBooking(booking)
        val sm = SyncManager(context)
        val roomBefore = room
        if (room.status == "FREE" || room.status == "DIRTY") {
            val reserved = room.copy(status = "RESERVED")
            dao.updateRoom(reserved)
            sm.syncHotelRoomToCloud(reserved)
        }
        sm.syncHotelBookingToCloud(booking)
        sm.scheduleOfflineSync()
        NexiBusinessOperations.OperationResult(
            success = true,
            message = "📅 **Reserva confirmada:** ${booking.guestName} en la habitación **${room.number}**, del " +
                "${formatDate(checkIn)} al ${formatDate(checkOut)} ($n noche(s)). Total **${CurrencyManager.format(total, context)}**" +
                (if (deposit > 0) ", adelanto ${CurrencyManager.format(deposit, context)}" else "") + ".",
            phone = booking.guestPhone.takeIf { it.isNotBlank() },
            undoAction = {
                withContext(Dispatchers.IO) {
                    val cancelled = booking.copy(status = "CANCELLED", isSynced = false)
                    dao.updateBooking(cancelled)
                    sm.syncHotelBookingToCloud(cancelled)
                    if (roomBefore.status == "FREE" || roomBefore.status == "DIRTY") {
                        dao.updateRoom(roomBefore.copy())
                        sm.syncHotelRoomToCloud(roomBefore)
                    }
                    tr(com.gomezmart.app.R.string.c_reserva_de_cancelada, booking.guestName)
                }
            }
        )
    }
}
