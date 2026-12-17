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

    /**
     * Reservas futuras (o de hoy) aún sin ingresar que coinciden con un nombre o número de habitación.
     * Devuelve la reserva elegida, o un mensaje si no hay ninguna o hay varias parecidas.
     */
    suspend fun findUpcomingReservation(
        context: Context,
        guestName: String?,
        roomNumber: String?
    ): Pair<HotelBookingEntity?, String?> = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).hotelDao()
        val rooms = dao.getAllRoomsOnce().filter { !it.isDeleted }.associateBy { it.id }
        val todayStart = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        var list = dao.getAllBookingsOnce()
            .filter { !it.isDeleted && it.status == "CONFIRMED" && it.checkInDate >= todayStart }
            .sortedBy { it.checkInDate }
        if (list.isEmpty()) return@withContext null to "No hay reservas pendientes de llegada."
        val roomNo = roomNumber?.trim().orEmpty()
        if (roomNo.isNotEmpty()) list = list.filter { rooms[it.roomId]?.number.equals(roomNo, ignoreCase = true) }
        val name = guestName?.trim().orEmpty()
        if (name.isNotEmpty()) {
            val outcome = NexiNameMatcher.match(name, list) { it.guestName }
            if (outcome.ranked.isEmpty()) return@withContext null to "No encontré una reserva a nombre de **$name**."
            if (outcome.ambiguous) {
                return@withContext null to "Hay varias reservas parecidas: " +
                    outcome.ranked.take(5).joinToString(", ") { "${it.guestName} (hab. ${rooms[it.roomId]?.number ?: "?"}, ${formatDate(it.checkInDate)})" } +
                    ". ¿Cuál?"
            }
            return@withContext outcome.best to null
        }
        when {
            list.isEmpty() -> null to "No hay reservas pendientes para la habitación **$roomNo**."
            list.size == 1 -> list.first() to null
            else -> null to "Hay ${list.size} reservas: " +
                list.take(5).joinToString(", ") { "${it.guestName} (hab. ${rooms[it.roomId]?.number ?: "?"}, ${formatDate(it.checkInDate)})" } +
                ". ¿Cuál?"
        }
    }

    private fun nightsOf(b: HotelBookingEntity): Int =
        if (b.checkOutDate > b.checkInDate) ((b.checkOutDate - b.checkInDate + DAY_MS / 2) / DAY_MS).toInt().coerceAtLeast(1)
        else b.initialNightsPaid.coerceAtLeast(1)

    /** Libera la habitación si estaba RESERVED y ya no le queda otra reserva activa. */
    private suspend fun releaseRoomIfFree(context: Context, roomId: String, sm: SyncManager) {
        val dao = AppDatabase.getDatabase(context).hotelDao()
        val room = dao.getRoomById(roomId) ?: return
        if (room.status != "RESERVED") return
        val stillReserved = dao.getAllBookingsOnce().any { !it.isDeleted && it.roomId == roomId && it.status in ACTIVE }
        if (!stillReserved) {
            val free = room.copy(status = "FREE")
            dao.updateRoom(free)
            sm.syncHotelRoomToCloud(free)
        }
    }

    suspend fun cancelReservation(context: Context, bookingId: String): NexiBusinessOperations.OperationResult = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).hotelDao()
        val booking = dao.getBookingById(bookingId)?.takeIf { !it.isDeleted && it.status == "CONFIRMED" }
            ?: return@withContext NexiBusinessOperations.OperationResult(false, "Esa reserva ya no está pendiente.")
        val sm = SyncManager(context)
        val roomBefore = dao.getRoomById(booking.roomId)
        val cancelled = booking.copy(status = "CANCELLED", isSynced = false)
        dao.updateBooking(cancelled)
        sm.syncHotelBookingToCloud(cancelled)
        releaseRoomIfFree(context, booking.roomId, sm)
        sm.scheduleOfflineSync()
        NexiBusinessOperations.OperationResult(
            success = true,
            message = "🗑️ Reserva de **${booking.guestName}** (hab. ${roomBefore?.number ?: "?"}, ${formatDate(booking.checkInDate)}) cancelada." +
                if (booking.deposit > 0) " Tenía un adelanto de ${CurrencyManager.format(booking.deposit, context)}: devuélvelo si corresponde." else "",
            phone = booking.guestPhone.takeIf { it.isNotBlank() },
            undoAction = {
                withContext(Dispatchers.IO) {
                    val restored = booking.copy(isSynced = false)
                    dao.updateBooking(restored)
                    sm.syncHotelBookingToCloud(restored)
                    val room = dao.getRoomById(booking.roomId)
                    if (room != null && (room.status == "FREE" || room.status == "DIRTY")) {
                        val reserved = room.copy(status = "RESERVED")
                        dao.updateRoom(reserved)
                        sm.syncHotelRoomToCloud(reserved)
                    }
                    "↩️ Reserva de **${booking.guestName}** restaurada."
                }
            }
        )
    }

    /** Cambia la fecha, las noches o la habitación de una reserva pendiente, sin cruzarse con otras. */
    suspend fun moveReservation(
        context: Context,
        bookingId: String,
        newCheckIn: Long,
        nights: Int,
        newRoomNumber: String?
    ): NexiBusinessOperations.OperationResult = withContext(Dispatchers.IO) {
        val dao = AppDatabase.getDatabase(context).hotelDao()
        val booking = dao.getBookingById(bookingId)?.takeIf { !it.isDeleted && it.status == "CONFIRMED" }
            ?: return@withContext NexiBusinessOperations.OperationResult(false, "Esa reserva ya no está pendiente.")
        val today = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0) }.timeInMillis
        if (newCheckIn < today) return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_la_fecha_de_llegada_ya_paso))
        val n = nights.coerceIn(1, 365)
        val oldRoom = dao.getRoomById(booking.roomId)
        val room = if (!newRoomNumber.isNullOrBlank() && !newRoomNumber.trim().equals(oldRoom?.number, ignoreCase = true)) {
            dao.getRoomByNumber(newRoomNumber.trim())?.takeIf { !it.isDeleted && it.status != "MAINTENANCE" }
                ?: return@withContext NexiBusinessOperations.OperationResult(false, "No encontré la habitación **${newRoomNumber.trim()}** o está en mantenimiento.")
        } else {
            oldRoom ?: return@withContext NexiBusinessOperations.OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_esa_habitacion))
        }
        val checkOut = newCheckIn + n * DAY_MS
        val others = dao.getAllBookingsOnce().filter { it.id != booking.id }
        if (overlaps(others, room.id, newCheckIn, checkOut)) {
            val free = availableRooms(context, newCheckIn, n).filter { it.id != room.id }
            return@withContext NexiBusinessOperations.OperationResult(
                false,
                "La habitación **${room.number}** ya está ocupada del ${formatDate(newCheckIn)} por $n noche(s)." +
                    if (free.isEmpty()) " No hay otras libres en esas fechas." else " Libres: ${free.take(8).joinToString(", ") { it.number }}."
            )
        }
        val sm = SyncManager(context)
        val moved = booking.copy(
            roomId = room.id,
            checkInDate = newCheckIn,
            checkOutDate = checkOut,
            initialNightsPaid = n,
            totalAmount = room.baseRate * n,
            isSynced = false
        )
        dao.updateBooking(moved)
        sm.syncHotelBookingToCloud(moved)
        if (room.id != booking.roomId) {
            if (room.status == "FREE" || room.status == "DIRTY") {
                val reserved = room.copy(status = "RESERVED")
                dao.updateRoom(reserved)
                sm.syncHotelRoomToCloud(reserved)
            }
            releaseRoomIfFree(context, booking.roomId, sm)
        }
        sm.scheduleOfflineSync()
        NexiBusinessOperations.OperationResult(
            success = true,
            message = "📅 Reserva de **${booking.guestName}** movida: habitación **${room.number}**, del ${formatDate(newCheckIn)} al " +
                "${formatDate(checkOut)} ($n noche(s)). Total **${CurrencyManager.format(moved.totalAmount, context)}**.",
            phone = booking.guestPhone.takeIf { it.isNotBlank() },
            undoAction = {
                withContext(Dispatchers.IO) {
                    val back = booking.copy(isSynced = false)
                    dao.updateBooking(back)
                    sm.syncHotelBookingToCloud(back)
                    if (room.id != booking.roomId) {
                        releaseRoomIfFree(context, room.id, sm)
                        dao.getRoomById(booking.roomId)?.let { r ->
                            if (r.status == "FREE" || r.status == "DIRTY") {
                                val reserved = r.copy(status = "RESERVED")
                                dao.updateRoom(reserved)
                                sm.syncHotelRoomToCloud(reserved)
                            }
                        }
                    }
                    "↩️ Reserva de **${booking.guestName}** vuelta a como estaba."
                }
            }
        )
    }

    fun nightsLabel(b: HotelBookingEntity): Int = nightsOf(b)
}
