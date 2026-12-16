package com.gomezmart.app.util

import android.content.Context
import android.content.Intent
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.ExpenseEntity
import com.gomezmart.app.data.HotelChargeEntity
import com.gomezmart.app.data.HotelMaintenanceEntity
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.MovementLogEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Cerebro operativo y motor de decisiones de Nexi para el Sistema Hotelero.
 * Conecta intenciones del usuario con acciones directas en la base de datos (Room/Firestore).
 */
object NexiHotelBrain {

    enum class ReactionType {
        NONE, MONEY, CLEAN, FULL_HOTEL, OFFLINE, URGENT
    }

    data class NexiResponse(
        val message: String,
        val soundType: SoundType = SoundType.POP,
        val navigationIntent: Intent? = null,
        val actionCompleted: Boolean = false,
        val isError: Boolean = false,
        val reactionType: ReactionType = ReactionType.NONE,
        val inlineActions: List<NexiInlineAction> = emptyList(),
        val pendingInlineForm: NexiInlineAction? = null,
        val undoToken: NexiUndoToken? = null,
        /** Más acciones pedidas en el mismo mensaje; se confirman una por una después de pendingInlineForm. */
        val queuedInlineForms: List<NexiInlineAction> = emptyList(),
        /** false si la app respondió sola sin llamar a la IA (no gasta cuota ni créditos). */
        val usedAi: Boolean = true
    )

    enum class SoundType {
        POP, SUCCESS, THINKING, ALERT, NONE
    }

    suspend fun getHotelOverview(context: Context): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val rooms = db.hotelDao().getAllRoomsOnce()
        if (rooms.isEmpty()) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_aun_no_tienes_habitaciones_registradas_e),
                soundType = SoundType.ALERT
            )
        }

        val total = rooms.size
        val free = rooms.count { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
        val occupied = rooms.count { it.status == "OCCUPIED" }
        val dirty = rooms.count { it.status == "DIRTY" }
        val maintenance = rooms.count { it.status == "MAINTENANCE" }
        val reserved = rooms.count { it.status == "RESERVED" }

        val occupancyPercent = if (total > 0) (occupied * 100) / total else 0

        val sb = StringBuilder()
        sb.append(tr(com.gomezmart.app.R.string.c_resumen_operativo_del_hotel))
        sb.append(tr(com.gomezmart.app.R.string.c_ocupacion_de_habs, occupancyPercent, occupied, total))
        sb.append("🟢 **Disponibles:** $free\n")
        if (dirty > 0) sb.append("🧹 **Por limpiar:** $dirty\n")
        if (maintenance > 0) sb.append("🔧 **Mantenimiento:** $maintenance\n")
        if (reserved > 0) sb.append("📅 **Reservadas:** $reserved\n")

        sb.append(tr(com.gomezmart.app.R.string.c_puedes_pedirme_caja_de_hoy_anota))

        NexiResponse(
            message = sb.toString(),
            soundType = SoundType.POP
        )
    }

    suspend fun getAvailableRooms(context: Context): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val rooms = db.hotelDao().getAllRoomsOnce()
        val freeRooms = rooms.filter { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }

        if (freeRooms.isEmpty()) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_actualmente_no_tienes_ninguna_habitacion),
                soundType = SoundType.ALERT
            )
        }

        val roomNumbers = freeRooms.joinToString(", ") { "Hab. ${it.number}" }
        NexiResponse(
            message = tr(com.gomezmart.app.R.string.c_habitaciones_disponibles_quieres_que_pre, freeRooms.size, roomNumbers, freeRooms.first().number),
            soundType = SoundType.SUCCESS
        )
    }

    suspend fun getRoomsNeedingCleaning(context: Context): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val rooms = db.hotelDao().getAllRoomsOnce()
        val dirtyRooms = rooms.filter { it.status == "DIRTY" }

        if (dirtyRooms.isEmpty()) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_buenas_noticias_no_hay_habitaciones_pend),
                soundType = SoundType.SUCCESS
            )
        }

        val list = dirtyRooms.joinToString(", ") { "Hab. ${it.number}" }
        NexiResponse(
            message = tr(com.gomezmart.app.R.string.c_habitaciones_pendientes_de_aseo_puedes_d, dirtyRooms.size, list, dirtyRooms.first().number),
            soundType = SoundType.ALERT
        )
    }

    suspend fun getOccupiedRooms(context: Context): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val rooms = db.hotelDao().getAllRoomsOnce()
        val occupiedRooms = rooms.filter { it.status == "OCCUPIED" }

        if (occupiedRooms.isEmpty()) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_actualmente_no_hay_ninguna_habitacion_oc),
                soundType = SoundType.POP
            )
        }

        val sb = StringBuilder()
        sb.append("🏨 **Habitaciones Ocupadas (${occupiedRooms.size}):**\n\n")
        for (room in occupiedRooms) {
            val booking = db.hotelDao().getActiveBookingForRoom(room.id)
            val guest = booking?.guestName?.takeIf { it.isNotBlank() } ?: tr(com.gomezmart.app.R.string.c_huesped_sin_registrar)
            sb.append("• **Hab. ${room.number}:** $guest\n")
        }
        sb.append(tr(com.gomezmart.app.R.string.c_puedes_consultarme_quien_esta_en_la, occupiedRooms.first().number, occupiedRooms.first().number))

        NexiResponse(
            message = sb.toString(),
            soundType = SoundType.POP
        )
    }

    suspend fun getRoomDetails(context: Context, roomNumber: String): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val cleanNumber = roomNumber.replace(Regex("[^0-9a-zA-Z]"), "").trim()
        val room = db.hotelDao().getRoomByNumber(cleanNumber)
        if (room == null) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion_en_el, roomNumber),
                soundType = SoundType.ALERT
            )
        }

        val currencySymbol = CurrencyManager.getCurrency(context).symbol
        val statusText = when (room.status) {
            "FREE" -> "🟢 Libre / Disponible"
            "OCCUPIED" -> "🔴 Ocupada"
            "DIRTY" -> "🧹 Sucia / Por limpiar"
            "MAINTENANCE" -> "🔧 En mantenimiento"
            "RESERVED" -> "📅 Reservada"
            else -> room.status
        }

        val sb = StringBuilder()
        sb.append(tr(com.gomezmart.app.R.string.c_detalle_de_habitacion, room.number))
        sb.append("• **Estado:** $statusText\n")
        sb.append("• **Tipo:** ${room.type}\n")
        sb.append("• **Piso:** ${room.floor}\n")
        sb.append("• **Tarifa base:** ${CurrencyManager.format(room.baseRate, currencySymbol)}\n")

        if (room.status == "OCCUPIED") {
            val booking = db.hotelDao().getActiveBookingForRoom(room.id)
            if (booking != null) {
                sb.append(tr(com.gomezmart.app.R.string.c_huesped_2, booking.guestName))
                if (booking.guestPhone.isNotBlank()) sb.append(tr(com.gomezmart.app.R.string.c_telefono_2, booking.guestPhone))
                sb.append("• **Total cuenta:** ${CurrencyManager.format(booking.totalAmount, currencySymbol)}\n")
            }
        }

        NexiResponse(
            message = sb.toString(),
            soundType = SoundType.POP
        )
    }

    suspend fun getHotelRates(context: Context): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val rooms = db.hotelDao().getAllRoomsOnce()
        if (rooms.isEmpty()) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_aun_no_tienes_habitaciones_registradas_p),
                soundType = SoundType.ALERT
            )
        }

        val currencySymbol = CurrencyManager.getCurrency(context).symbol
        val types = rooms.groupBy { it.type }
        val sb = StringBuilder()
        sb.append(tr(com.gomezmart.app.R.string.c_tarifario_de_habitaciones))
        for ((type, list) in types) {
            val minRate = list.minOfOrNull { it.baseRate } ?: 0.0
            val maxRate = list.maxOfOrNull { it.baseRate } ?: 0.0
            val rateStr = if (minRate == maxRate) {
                CurrencyManager.format(minRate, currencySymbol)
            } else {
                "${CurrencyManager.format(minRate, currencySymbol)} - ${CurrencyManager.format(maxRate, currencySymbol)}"
            }
            sb.append("• **$type:** $rateStr (${list.size} habs)\n")
        }

        NexiResponse(
            message = sb.toString(),
            soundType = SoundType.POP
        )
    }

    fun getHelpOrGreeting(userQuery: String): NexiResponse {
        val q = userQuery.lowercase(Locale.ROOT)
            .replace("á", "a").replace("é", "e").replace("í", "i").replace("ó", "o").replace("ú", "u")

        val isGreeting = q in listOf(
            "hola", "buenas", "buen dia", "buenos dias", "buenas tardes", "buenas noches",
            "hey", "hola!", "holaa", "ola", "saludos", "que tal", "que tal?", "como estas", "como estas?"
        ) || q.startsWith("hola ") || q.startsWith("buenos ") || q.startsWith("buenas ") ||
                q.contains("quien eres") || q.contains("que eres") ||
                q.contains("como te llamas")

        if (isGreeting) {
            return NexiResponse(
                message = "¡Hola! 👋 Soy **Nexi**, tu asistente y copiloto inteligente del Hotel ✨.\n\n" +
                        "Estoy aquí para ayudarte a operar tu hotel rápidamente por voz o texto:\n\n" +
                        "• 🟢 **Habitaciones:** Pregúntame *\"¿Qué habitaciones están libres?\"* o *\"¿Cuáles están ocupadas?\"*\n" +
                        "• ✍️ **Hospedaje:** *\"Alquilar la 101 a Carlos\"* o *\"Hospedar en la 202\"*\n" +
                        "• 🧹 **Limpieza:** *\"Habitaciones por limpiar\"* o *\"101 limpia\"*\n" +
                        "• 💰 **Caja y Gastos:** *\"Caja de hoy\"* o *\"Anotar gasto 15 en jabón\"*\n" +
                        "• 🔑 **Salidas:** *\"Salida de la 101\"* o *\"Liquidar habitación\"*\n\n" +
                        tr(com.gomezmart.app.R.string.c_que_orden_o_consulta_deseas_realizar),
                soundType = SoundType.POP
            )
        }

        return NexiResponse(
            message = "Estoy a tu servicio en el hotel 🏨✨. Puedes ordenarme:\n\n" +
                    "• *\"Habitaciones libres\"* o *\"Habitaciones ocupadas\"*\n" +
                    "• *\"Alquilar habitación\"* o *\"Hospedar en la 101\"*\n" +
                    "• *\"Habitación 101 limpia\"* o *\"Reportar avería en la 102\"*\n" +
                    "• *\"Salida de la 101\"*\n" +
                    "• *\"Caja de hoy\"* o *\"Gasto 20 soles en víveres\"*\n" +
                    tr(com.gomezmart.app.R.string.c_ver_reservas_o_ver_mapa_interactivo),
            soundType = SoundType.POP
        )
    }

    suspend fun updateRoomStatusByNumber(context: Context, roomNumber: String, newStatus: String): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val cleanNumber = roomNumber.replace(Regex("[^0-9a-zA-Z]"), "").trim()
        val room = db.hotelDao().getRoomByNumber(cleanNumber)

        if (room == null) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion_en_el, roomNumber),
                soundType = SoundType.ALERT
            )
        }

        val updated = room.copy(status = newStatus, lastCleaned = System.currentTimeMillis())
        db.hotelDao().updateRoom(updated)
        try {
            SyncManager(context.applicationContext).syncHotelRoomToCloud(updated)
        } catch (_: Exception) {}

        val statusLabel = when (newStatus) {
            "FREE" -> "Disponible 🟢"
            "DIRTY" -> "En Limpieza 🧹"
            "MAINTENANCE" -> "Mantenimiento 🔧"
            "RESERVED" -> "Reservada 📅"
            "OCCUPIED" -> "Ocupada 🔴"
            else -> newStatus
        }

        NexiResponse(
            message = tr(com.gomezmart.app.R.string.c_listo_la_habitacion_ahora_figura_como, room.number, statusLabel),
            soundType = SoundType.SUCCESS,
            actionCompleted = true
        )
    }

    suspend fun reportMaintenance(context: Context, roomNumber: String, issue: String): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val cleanNumber = roomNumber.replace(Regex("[^0-9a-zA-Z]"), "").trim()
        val room = if (cleanNumber.isNotEmpty()) db.hotelDao().getRoomByNumber(cleanNumber) else null

        val report = HotelMaintenanceEntity(
            roomId = room?.id ?: "",
            description = if (room != null) "Hab. ${room.number}: $issue" else issue,
            status = "PENDING",
            reportedBy = "Nexi • Asistente",
            timestamp = System.currentTimeMillis()
        )

        db.hotelDao().insertMaintenanceReport(report)
        if (room != null) {
            val updated = room.copy(status = "MAINTENANCE")
            db.hotelDao().updateRoom(updated)
            try {
                SyncManager(context.applicationContext).syncHotelRoomToCloud(updated)
            } catch (_: Exception) {}
        }
        try {
            SyncManager(context.applicationContext).syncHotelMaintenanceToCloud(report)
        } catch (_: Exception) {}

        NexiResponse(
            message = tr(com.gomezmart.app.R.string.c_reporte_registrado_exitosamente_la_habit, report.description),
            soundType = SoundType.SUCCESS,
            actionCompleted = true
        )
    }

    suspend fun getGuestInRoom(context: Context, roomNumber: String): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val cleanNumber = roomNumber.replace(Regex("[^0-9a-zA-Z]"), "").trim()
        val room = db.hotelDao().getRoomByNumber(cleanNumber)
        if (room == null) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion_2, roomNumber),
                soundType = SoundType.ALERT
            )
        }

        val booking = db.hotelDao().getActiveBookingForRoom(room.id)
        if (booking == null) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_la_habitacion_no_tiene_ningun_huesped, room.number, room.status),
                soundType = SoundType.POP
            )
        }

        val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        val checkInStr = sdf.format(Date(booking.checkInDate))
        val checkOutStr = if (booking.checkOutDate > 0) sdf.format(Date(booking.checkOutDate)) else "Sin definir"

        val msg = "👤 **Huésped en Habitación ${room.number}:**\n\n" +
                "• **Nombre:** ${booking.guestName}\n" +
                "• **Doc:** ${booking.guestDoc}\n" +
                "• **Entrada:** $checkInStr\n" +
                "• **Salida estimada:** $checkOutStr\n" +
                "• **Total hospedaje:** ${CurrencyManager.format(booking.totalAmount, context)}"

        NexiResponse(
            message = msg,
            soundType = SoundType.POP
        )
    }

    suspend fun processCheckOut(context: Context, roomNumber: String, confirm: Boolean = false): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val cleanNumber = roomNumber.replace(Regex("[^0-9a-zA-Z]"), "").trim()
        val room = db.hotelDao().getRoomByNumber(cleanNumber)
        if (room == null) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion_para_liquidar, roomNumber),
                soundType = SoundType.ALERT
            )
        }

        val booking = db.hotelDao().getActiveBookingForRoom(room.id)
        if (booking == null) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_la_habitacion_no_tiene_ningun_huesped_2, room.number, room.status),
                soundType = SoundType.ALERT
            )
        }

        val totalCharges = db.hotelDao().getTotalCharges(booking.id) ?: 0.0
        val totalPayments = db.hotelDao().getTotalPayments(booking.id) ?: 0.0
        val totalGeneral = booking.totalAmount + totalCharges
        val saldoPendiente = totalGeneral - totalPayments

        if (!confirm && saldoPendiente > 0.01) {
            val msg = "💳 **Liquidación de Salida - Habitación ${room.number}:**\n\n" +
                    "• **Huésped:** ${booking.guestName}\n" +
                    "• **Hospedaje base:** ${CurrencyManager.format(booking.totalAmount, context)}\n" +
                    (if (totalCharges > 0) "• **Consumos extras:** ${CurrencyManager.format(totalCharges, context)}\n" else "") +
                    "• **Pagado a la fecha:** ${CurrencyManager.format(totalPayments, context)}\n" +
                    "⚠️ **Saldo por cobrar:** ${CurrencyManager.format(saldoPendiente, context)}\n\n" +
                    tr(com.gomezmart.app.R.string.c_escribe_o_di_confirmar_salida_para, room.number)
            return@withContext NexiResponse(
                message = msg,
                soundType = SoundType.ALERT
            )
        }

        // Ejecutar Check-out
        db.hotelDao().updateRoomStatus(room.id, "DIRTY")
        val updatedBooking = booking.copy(status = "CHECKED_OUT")
        db.hotelDao().updateBooking(updatedBooking)
        try {
            val sm = SyncManager(context.applicationContext)
            sm.syncHotelBookingToCloud(updatedBooking)
            db.hotelDao().getRoomById(room.id)?.let { sm.syncHotelRoomToCloud(it) }
        } catch (_: Exception) {}

        NexiResponse(
            message = tr(com.gomezmart.app.R.string.c_salida_registrada_para_habitacion_el_hue, room.number, booking.guestName),
            soundType = SoundType.SUCCESS,
            actionCompleted = true
        )
    }

    // ==========================================
    // 1. CONTROL DE CAJA Y GASTOS OPERATIVOS
    // ==========================================

    suspend fun registerExpense(
        context: Context,
        amount: Double,
        concept: String,
        category: String = "Hotel",
        businessSystem: String = "HOTEL"
    ): NexiResponse = withContext(Dispatchers.IO) {
        if (amount <= 0.0) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_el_monto_del_gasto_debe_ser_2),
                soundType = SoundType.ALERT
            )
        }
        val cleanConcept = concept.trim().ifEmpty { "Gasto operativo" }
        val db = AppDatabase.getDatabase(context)
        val (inferredIcon, inferredColor) = com.gomezmart.app.expenses.ExpenseCategoryCatalog.inferKeyAndColor("$category $cleanConcept")

        val expense = ExpenseEntity(
            id = UUID.randomUUID().toString(),
            concepto = cleanConcept,
            monto = amount,
            categoria = category,
            fecha = System.currentTimeMillis(),
            esFijo = false,
            isSynced = false,
            isDeleted = false,
            isPaid = true,
            isPersonal = false,
            iconKey = inferredIcon,
            colorHex = inferredColor,
            businessSystem = businessSystem
        )
        db.expenseDao().insert(expense)

        val log = MovementLogEntity(
            id = UUID.randomUUID().toString(),
            type = "EXPENSE",
            title = tr(com.gomezmart.app.R.string.c_gasto_registrado_por_nexi_2),
            description = cleanConcept,
            value = "- ${CurrencyManager.format(amount, context)}",
            timestamp = System.currentTimeMillis(),
            colorHex = "#E53935",
            referenceId = expense.id,
            isSynced = false,
            isDeleted = false
        )
        db.movementLogDao().insert(log)

        try {
            val sm = SyncManager(context.applicationContext)
            sm.syncExpenseToCloud(expense)
            sm.syncLogToCloud(log)
        } catch (_: Exception) {}

        NexiResponse(
            message = "💸 **Gasto Registrado con Éxito:**\n\n" +
                    "• **Concepto:** $cleanConcept\n" +
                    "• **Monto:** ${CurrencyManager.format(amount, context)}\n" +
                    "• **Categoría:** $category\n\n" +
                    tr(com.gomezmart.app.R.string.c_se_desconto_de_la_caja_del),
            soundType = SoundType.SUCCESS,
            actionCompleted = true
        )
    }

    suspend fun getDailyFinancialSummary(context: Context): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)

        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0); cal.set(Calendar.MILLISECOND, 0)
        val startOfDay = cal.timeInMillis
        cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59); cal.set(Calendar.SECOND, 59); cal.set(Calendar.MILLISECOND, 999)
        val endOfDay = cal.timeInMillis

        // Ingresos por cobros de hotel
        val allPayments = try { db.hotelDao().getAllPaymentsFlow().first() } catch (_: Exception) { emptyList() }
        val todayPayments = allPayments.filter { it.timestamp in startOfDay..endOfDay }
        val totalIngresosHospedaje = todayPayments.sumOf { it.amount }

        // Consumos extras de habitaciones registrados hoy
        val allCharges = try { db.hotelDao().getAllChargesFlow().first() } catch (_: Exception) { emptyList() }
        val todayCharges = allCharges.filter { it.timestamp in startOfDay..endOfDay }
        val totalConsumos = todayCharges.sumOf { it.amount }

        // Gastos operativos registrados hoy
        val todayExpenses = try { db.expenseDao().getExpensesInRange(startOfDay, endOfDay) } catch (_: Exception) { emptyList() }
        val totalGastos = todayExpenses.sumOf { it.monto }

        val saldoNeto = totalIngresosHospedaje - totalGastos

        val sb = StringBuilder()
        sb.append(tr(com.gomezmart.app.R.string.c_balance_y_arqueo_de_caja_de))
        sb.append("📥 **Ingresos Hospedaje:** ${CurrencyManager.format(totalIngresosHospedaje, context)} (${todayPayments.size} cobro${if (todayPayments.size == 1) "" else "s"})\n")
        if (todayCharges.isNotEmpty()) {
            sb.append("🛒 **Consumos Extras:** ${CurrencyManager.format(totalConsumos, context)} (${todayCharges.size} consumo${if (todayCharges.size == 1) "" else "s"})\n")
        }
        sb.append("📤 **Gastos Operativos:** ${CurrencyManager.format(totalGastos, context)} (${todayExpenses.size} salida${if (todayExpenses.size == 1) "" else "s"})\n")
        sb.append("━━━━━━━━━━━━━━━━━━━━\n")
        val iconBalance = if (saldoNeto >= 0) "💵" else "⚠️"
        sb.append(tr(com.gomezmart.app.R.string.c_saldo_neto_en_caja, iconBalance, CurrencyManager.format(saldoNeto, context)))

        if (todayExpenses.isNotEmpty()) {
            sb.append(tr(com.gomezmart.app.R.string.c_ultimos_gastos_de_hoy))
            todayExpenses.take(3).forEach {
                sb.append("• ${it.concepto}: ${CurrencyManager.format(it.monto, context)}\n")
            }
        }

        NexiResponse(
            message = sb.toString(),
            soundType = if (saldoNeto >= 0) SoundType.SUCCESS else SoundType.ALERT
        )
    }

    // ==========================================
    // 2. CARGOS EXTRAS Y FRIGOBAR / CONSUMOS
    // ==========================================

    suspend fun addExtraChargeToRoom(
        context: Context,
        roomNumber: String,
        concept: String,
        amount: Double
    ): NexiResponse = withContext(Dispatchers.IO) {
        val cleanNumber = roomNumber.replace(Regex("[^0-9a-zA-Z]"), "").trim()
        val db = AppDatabase.getDatabase(context)
        val room = db.hotelDao().getRoomByNumber(cleanNumber)

        if (room == null) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion_en_el_2, roomNumber),
                soundType = SoundType.ALERT
            )
        }

        val booking = db.hotelDao().getActiveBookingForRoom(room.id)
        if (booking == null) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_la_habitacion_no_tiene_un_huesped, room.number, room.status),
                soundType = SoundType.ALERT
            )
        }

        if (amount <= 0.0) {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_el_monto_del_consumo_debe_ser),
                soundType = SoundType.ALERT
            )
        }

        val cleanConcept = concept.trim().ifEmpty { "Consumo frigobar / extra" }
        val charge = HotelChargeEntity(
            id = UUID.randomUUID().toString(),
            bookingId = booking.id,
            concept = cleanConcept,
            amount = amount,
            timestamp = System.currentTimeMillis(),
            isSynced = false,
            isDeleted = false
        )
        db.hotelDao().insertCharge(charge)

        try {
            SyncManager(context.applicationContext).syncHotelChargeToCloud(charge)
        } catch (_: Exception) {}

        val totalChargesNow = (db.hotelDao().getTotalCharges(booking.id) ?: 0.0)

        NexiResponse(
            message = "🛒 **Consumo Agregado Exitosamente:**\n\n" +
                    "• **Habitación:** ${room.number}\n" +
                    "• **Huésped:** ${booking.guestName}\n" +
                    "• **Detalle:** $cleanConcept\n" +
                    "• **Monto:** ${CurrencyManager.format(amount, context)}\n\n" +
                    tr(com.gomezmart.app.R.string.c_total_consumos_acumulados_en_la_habitaci, CurrencyManager.format(totalChargesNow, context)),
            soundType = SoundType.SUCCESS,
            actionCompleted = true
        )
    }

    // ==========================================
    // 3. HOSPEDAJE RÁPIDO ASISTIDO
    // ==========================================

    private suspend fun findRoomFlexible(db: AppDatabase, roomQuery: String): HotelRoomEntity? {
        val cleanNumber = roomQuery.replace(Regex("[^0-9a-zA-Z]"), "").trim()
        val direct = db.hotelDao().getRoomByNumber(cleanNumber)
        if (direct != null) return direct

        val allRooms = db.hotelDao().getAllRoomsOnce()
        return allRooms.firstOrNull {
            it.number.equals(cleanNumber, ignoreCase = true) ||
                    it.number.trimStart('0') == cleanNumber.trimStart('0') ||
                    it.number.replace(Regex("[^0-9a-zA-Z]"), "").equals(cleanNumber, ignoreCase = true)
        }
    }

    fun normalizeSpanishNumbers(text: String): String {
        var result = text.lowercase(Locale.ROOT)
            .replace("á", "a").replace("é", "e").replace("í", "i").replace("ó", "o").replace("ú", "u")

        val compounds = listOf(
            "ciento diez" to "110", "ciento nueve" to "109", "ciento ocho" to "108",
            "ciento siete" to "107", "ciento seis" to "106", "ciento cinco" to "105",
            "ciento cuatro" to "104", "ciento tres" to "103", "ciento dos" to "102",
            "ciento uno" to "101", "ciento un" to "101", "ciento" to "100", "cien" to "100",
            "doscientos diez" to "210", "doscientos nueve" to "209", "doscientos ocho" to "208",
            "doscientos siete" to "207", "doscientos seis" to "206", "doscientos cinco" to "205",
            "doscientos cuatro" to "204", "doscientos tres" to "203", "doscientos dos" to "202",
            "doscientos uno" to "201", "doscientos un" to "201", "doscientos" to "200",
            "trescientos diez" to "310", "trescientos nueve" to "309", "trescientos ocho" to "308",
            "trescientos siete" to "307", "trescientos seis" to "306", "trescientos cinco" to "305",
            "trescientos cuatro" to "304", "trescientos tres" to "303", "trescientos dos" to "302",
            "trescientos uno" to "301", "trescientos un" to "301", "trescientos" to "300",
            "cuatrocientos" to "400", "quinientos" to "500",
            "veintiuno" to "21", "veintiun" to "21", "veintidos" to "22", "veintitres" to "23",
            "veinticuatro" to "24", "veinticinco" to "25", "veintiseis" to "26", "veintisiete" to "27",
            "veintiocho" to "28", "veintinueve" to "29", "veinte" to "20",
            "diecinueve" to "19", "dieciocho" to "18", "diecisiete" to "17", "dieciseis" to "16",
            "quince" to "15", "catorce" to "14", "trece" to "13", "doce" to "12", "once" to "11",
            "diez" to "10", "nueve" to "9", "ocho" to "8", "siete" to "7", "seis" to "6",
            "cinco" to "5", "cuatro" to "4", "tres" to "3", "dos" to "2", "uno" to "1", "un" to "1", "una" to "1"
        )

        for ((word, digit) in compounds) {
            result = result.replace(Regex("\\b$word\\b"), digit)
        }
        return result
    }

    suspend fun prepareQuickCheckIn(
        context: Context,
        roomNumber: String? = null,
        guestName: String? = null,
        guestDoc: String? = null
    ): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)

        val room = if (!roomNumber.isNullOrBlank()) {
            findRoomFlexible(db, roomNumber) ?: return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion_para_preparar, roomNumber),
                soundType = SoundType.ALERT
            )
        } else {
            val freeRooms = db.hotelDao().getAllRoomsOnce().filter { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
            if (freeRooms.isEmpty()) {
                return@withContext NexiResponse(
                    message = tr(com.gomezmart.app.R.string.c_no_hay_habitaciones_libres_disponibles_e),
                    soundType = SoundType.ALERT
                )
            }
            freeRooms.first()
        }

        if (room.status == "OCCUPIED") {
            val booking = db.hotelDao().getActiveBookingForRoom(room.id)
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_la_habitacion_ya_esta_ocupada_por, room.number, booking?.guestName ?: "otro huésped"),
                soundType = SoundType.ALERT
            )
        }

        if (room.status == "DIRTY") {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_la_habitacion_figura_como_en_limpieza, room.number, room.number),
                soundType = SoundType.ALERT
            )
        }

        if (room.status == "MAINTENANCE") {
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_la_habitacion_esta_en_mantenimiento_y, room.number),
                soundType = SoundType.ALERT
            )
        }

        // Construir Intent hacia HotelCheckInActivity con datos precargados
        val intent = Intent().apply {
            setClassName(context.packageName, "com.gomezmart.feature_hotel.HotelCheckInActivity")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            putExtra("ROOM_ID", room.id)
            putExtra("ROOM_NUMBER", room.number)
            putExtra("BASE_RATE", room.baseRate)
            if (!guestName.isNullOrBlank()) putExtra("GUEST_NAME", guestName.trim())
            if (!guestDoc.isNullOrBlank()) putExtra("GUEST_DOC", guestDoc.trim())
        }

        val guestText = if (!guestName.isNullOrBlank()) " para **${guestName.trim()}**" else ""
        NexiResponse(
            message = tr(com.gomezmart.app.R.string.c_preparando_hospedaje_rapido_en_habitacio, guestText, room.number, CurrencyManager.format(room.baseRate, context)),
            soundType = SoundType.SUCCESS,
            navigationIntent = intent
        )
    }

    // ==========================================
    // FLUJO GUIADO Y ACOMPAÑAMIENTO CONVERSACIONAL (COPILOTO)
    // ==========================================

    data class GuidedCheckInSession(
        var roomId: String? = null,
        var roomNumber: String? = null,
        var baseRate: Double = 0.0,
        var guestName: String? = null,
        var guestDoc: String? = null,
        var guestPhone: String? = null,
        var guestOrigin: String? = null,
        var currentStep: Step = Step.NONE
    ) {
        enum class Step {
            NONE,
            ASK_ROOM,
            ASK_NAME,
            ASK_DOC,
            ASK_MORE_OR_CONFIRM
        }

        fun isActive(): Boolean = currentStep != Step.NONE

        fun reset() {
            roomId = null
            roomNumber = null
            baseRate = 0.0
            guestName = null
            guestDoc = null
            guestPhone = null
            guestOrigin = null
            currentStep = Step.NONE
        }
    }

    val activeCheckInSession = GuidedCheckInSession()

    suspend fun startGuidedCheckIn(
        context: Context,
        roomNumber: String? = null,
        guestName: String? = null,
        guestDoc: String? = null
    ): NexiResponse = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        activeCheckInSession.reset()

        // 1. Si ya se indicó una habitación
        if (!roomNumber.isNullOrBlank()) {
            val room = findRoomFlexible(db, roomNumber)
            if (room == null) {
                return@withContext NexiResponse(
                    message = tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion_en_que, roomNumber),
                    soundType = SoundType.ALERT
                )
            }
            if (room.status == "OCCUPIED") {
                val booking = db.hotelDao().getActiveBookingForRoom(room.id)
                return@withContext NexiResponse(
                    message = tr(com.gomezmart.app.R.string.c_la_habitacion_ya_esta_ocupada_por_2, room.number, booking?.guestName ?: "otro huésped"),
                    soundType = SoundType.ALERT
                )
            }
            if (room.status == "DIRTY") {
                return@withContext NexiResponse(
                    message = tr(com.gomezmart.app.R.string.c_la_habitacion_figura_en_limpieza_si, room.number, room.number),
                    soundType = SoundType.ALERT
                )
            }
            if (room.status == "MAINTENANCE") {
                return@withContext NexiResponse(
                    message = tr(com.gomezmart.app.R.string.c_la_habitacion_esta_en_mantenimiento_por, room.number),
                    soundType = SoundType.ALERT
                )
            }

            activeCheckInSession.roomId = room.id
            activeCheckInSession.roomNumber = room.number
            activeCheckInSession.baseRate = room.baseRate

            // Si además ya dio el nombre
            if (!guestName.isNullOrBlank()) {
                activeCheckInSession.guestName = guestName.trim()

                // Si además ya dio el DNI
                if (!guestDoc.isNullOrBlank()) {
                    activeCheckInSession.guestDoc = guestDoc.trim()
                    activeCheckInSession.currentStep = GuidedCheckInSession.Step.ASK_MORE_OR_CONFIRM
                    return@withContext NexiResponse(
                        message = "¡Excelente! Tengo los datos principales:\n\n" +
                                "• **Habitación:** ${activeCheckInSession.roomNumber}\n" +
                                "• **Huésped:** ${activeCheckInSession.guestName}\n" +
                                "• **DNI:** ${activeCheckInSession.guestDoc}\n" +
                                "• **Tarifa:** ${CurrencyManager.format(activeCheckInSession.baseRate, context)} / noche\n\n" +
                                tr(com.gomezmart.app.R.string.c_deseas_que_anotemos_su_telefono_y),
                        soundType = SoundType.POP
                    )
                } else {
                    activeCheckInSession.currentStep = GuidedCheckInSession.Step.ASK_DOC
                    return@withContext NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_anotado_cual_es_su_numero_de, activeCheckInSession.guestName),
                        soundType = SoundType.POP
                    )
                }
            } else {
                activeCheckInSession.currentStep = GuidedCheckInSession.Step.ASK_NAME
                return@withContext NexiResponse(
                    message = "¡Con gusto te acompaño en el hospedaje! 🏨\n" +
                            "Habitación **${room.number}** seleccionada (Tarifa: ${CurrencyManager.format(room.baseRate, context)} / noche).\n\n" +
                            tr(com.gomezmart.app.R.string.c_cual_es_el_nombre_completo_del),
                    soundType = SoundType.POP
                )
            }
        }

        // Si no indicó habitación, mostramos las libres
        val freeRooms = db.hotelDao().getAllRoomsOnce().filter { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
        if (freeRooms.isEmpty()) {
            activeCheckInSession.reset()
            return@withContext NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_actualmente_no_tienes_habitaciones_libre),
                soundType = SoundType.ALERT
            )
        }

        val freeList = freeRooms.joinToString(", ") { "Hab. ${it.number}" }
        activeCheckInSession.currentStep = GuidedCheckInSession.Step.ASK_ROOM
        NexiResponse(
            message = "¡Con gusto te acompaño en el hospedaje paso a paso! 🏨\n\n" +
                    "🟢 **Habitaciones libres:** $freeList\n\n" +
                    tr(com.gomezmart.app.R.string.c_en_cual_de_ellas_deseas_hospedar),
            soundType = SoundType.POP
        )
    }

    suspend fun handleGuidedCheckInStep(context: Context, q: String, originalQuery: String): NexiResponse? = withContext(Dispatchers.IO) {
        if (!activeCheckInSession.isActive()) return@withContext null
        val db = AppDatabase.getDatabase(context)

        when (activeCheckInSession.currentStep) {
            GuidedCheckInSession.Step.ASK_ROOM -> {
                val roomMatch = Regex("\\b(\\d{1,4}[a-zA-Z]?)\\b").find(q)
                if (roomMatch == null) {
                    return@withContext NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_por_favor_indicame_el_numero_de),
                        soundType = SoundType.ALERT
                    )
                }
                val roomNum = roomMatch.value
                val room = findRoomFlexible(db, roomNum)
                if (room == null) {
                    return@withContext NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion_cual_otra, roomNum),
                        soundType = SoundType.ALERT
                    )
                }
                if (room.status == "OCCUPIED") {
                    return@withContext NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_la_habitacion_esta_ocupada_por_favor, room.number),
                        soundType = SoundType.ALERT
                    )
                }
                if (room.status == "DIRTY") {
                    return@withContext NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_la_habitacion_esta_en_limpieza_si, room.number, room.number),
                        soundType = SoundType.ALERT
                    )
                }
                if (room.status == "MAINTENANCE") {
                    return@withContext NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_la_habitacion_esta_en_mantenimiento_por_2, room.number),
                        soundType = SoundType.ALERT
                    )
                }

                activeCheckInSession.roomId = room.id
                activeCheckInSession.roomNumber = room.number
                activeCheckInSession.baseRate = room.baseRate
                activeCheckInSession.currentStep = GuidedCheckInSession.Step.ASK_NAME

                NexiResponse(
                    message = tr(com.gomezmart.app.R.string.c_habitacion_lista_tarifa_noche_cual_es, room.number, CurrencyManager.format(room.baseRate, context)),
                    soundType = SoundType.POP
                )
            }

            GuidedCheckInSession.Step.ASK_NAME -> {
                var name = originalQuery.trim()
                val prefixes = listOf("se llama ", "su nombre es ", "el huesped es ", "el huésped es ", "a nombre de ", "es ")
                for (p in prefixes) {
                    if (name.lowercase(Locale.ROOT).startsWith(p)) {
                        name = name.substring(p.length).trim()
                        break
                    }
                }
                name = name.replace(Regex("[^a-zA-ZáéíóúÁÉÍÓÚñÑ ]"), "").trim()
                if (name.length < 2) {
                    return@withContext NexiResponse(
                        message = tr(com.gomezmart.app.R.string.c_por_favor_dime_el_nombre_del),
                        soundType = SoundType.ALERT
                    )
                }

                activeCheckInSession.guestName = name.split(" ").filter { it.isNotBlank() }.joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
                activeCheckInSession.currentStep = GuidedCheckInSession.Step.ASK_DOC

                NexiResponse(
                    message = tr(com.gomezmart.app.R.string.c_anotado_cual_es_su_numero_de_2, activeCheckInSession.guestName),
                    soundType = SoundType.POP
                )
            }

            GuidedCheckInSession.Step.ASK_DOC -> {
                val isSkip = q.contains("omitir") || q.contains("luego") || q.contains("después") ||
                        q.contains("despues") || q.contains("no tiene") || q.contains("paso") || q.contains("ninguno")

                if (isSkip) {
                    activeCheckInSession.guestDoc = null
                } else {
                    val docMatch = Regex("\\b(\\d{8}|\\d{9,12})\\b").find(q)
                    if (docMatch != null) {
                        activeCheckInSession.guestDoc = docMatch.value
                    } else {
                        val cleanDoc = q.replace("dni", "").replace("documento", "").trim()
                        if (cleanDoc.length in 4..15) {
                            activeCheckInSession.guestDoc = cleanDoc
                        }
                    }
                }

                activeCheckInSession.currentStep = GuidedCheckInSession.Step.ASK_MORE_OR_CONFIRM
                val docText = if (!activeCheckInSession.guestDoc.isNullOrBlank()) "• **DNI:** ${activeCheckInSession.guestDoc}\n" else tr(com.gomezmart.app.R.string.c_dni_pendiente_de_escaneo)

                NexiResponse(
                    message = "¡Excelente! Tenemos los datos principales:\n\n" +
                            "• **Habitación:** ${activeCheckInSession.roomNumber}\n" +
                            "• **Huésped:** ${activeCheckInSession.guestName}\n" +
                            docText +
                            "• **Tarifa:** ${CurrencyManager.format(activeCheckInSession.baseRate, context)} / noche\n\n" +
                            tr(com.gomezmart.app.R.string.c_deseas_que_anotemos_su_telefono_y),
                    soundType = SoundType.POP
                )
            }

            GuidedCheckInSession.Step.ASK_MORE_OR_CONFIRM -> {
                val wantsToOpen = q.contains("abrir") || q.contains("ficha") || q.contains("firma") ||
                        q.contains("listo") || q.contains("así") || q.contains("asi") || q.contains("ya") ||
                        q.contains("no") || q.contains("ninguno") || q.contains("suficiente") || q.contains("terminar")

                val phoneMatch = Regex("\\b(9\\d{8}|\\d{7,9})\\b").find(q)
                if (phoneMatch != null) activeCheckInSession.guestPhone = phoneMatch.value

                val originMatch = Regex("(?:de|desde|procedencia|viene de)\\s+([a-zA-ZáéíóúÁÉÍÓÚñÑ ]+)").find(q)
                if (originMatch != null) {
                    activeCheckInSession.guestOrigin = originMatch.groupValues[1].trim().replaceFirstChar { it.uppercase() }
                }

                val intent = Intent().apply {
                    setClassName(context.packageName, "com.gomezmart.feature_hotel.HotelCheckInActivity")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    putExtra("ROOM_ID", activeCheckInSession.roomId)
                    putExtra("ROOM_NUMBER", activeCheckInSession.roomNumber)
                    putExtra("BASE_RATE", activeCheckInSession.baseRate)
                    activeCheckInSession.guestName?.let { putExtra("GUEST_NAME", it) }
                    activeCheckInSession.guestDoc?.let { putExtra("GUEST_DOC", it) }
                    activeCheckInSession.guestPhone?.let { putExtra("GUEST_PHONE", it) }
                    activeCheckInSession.guestOrigin?.let { putExtra("GUEST_ORIGIN", it) }
                }

                val room = activeCheckInSession.roomNumber
                val guest = activeCheckInSession.guestName
                activeCheckInSession.reset()

                NexiResponse(
                    message = tr(com.gomezmart.app.R.string.c_todo_listo_abriendo_el_registro_de, guest, room),
                    soundType = SoundType.SUCCESS,
                    navigationIntent = intent,
                    actionCompleted = true
                )
            }

            GuidedCheckInSession.Step.NONE -> null
        }
    }

    // ==========================================
    // 5. ALERTAS PROACTIVAS INTELIGENTES (NEXI CENTINELA)
    // ==========================================

    enum class AlertSeverity {
        URGENT,   // Punto rojo (#EF4444)
        NOTICE,   // Punto violeta/morado (#8B5CF6)
        NORMAL    // Sin punto
    }

    data class ProactiveAlert(
        val hasAlertBadge: Boolean,
        val bubbleMessage: String?,
        val detailedMessage: String? = null,
        val actionText: String? = null,
        val targetRoomId: String? = null,
        val targetRoomNumber: String? = null,
        val actionType: String? = null, // "OPEN_ROOM", "OPEN_BOOKINGS", "OPEN_MAINTENANCE", "CLEAN_ROOM"
        val severity: AlertSeverity = AlertSeverity.NORMAL
    )

    var currentProactiveAlert: ProactiveAlert? = null

    fun clearCurrentAlert() {
        currentProactiveAlert = null
    }

    suspend fun checkProactiveAlerts(context: Context): ProactiveAlert = withContext(Dispatchers.IO) {
        NexiAlertCenter.refreshAlerts(context)
        val db = AppDatabase.getDatabase(context)
        val rooms = db.hotelDao().getAllRoomsOnce()
        if (rooms.isEmpty()) {
            currentProactiveAlert = null
            return@withContext ProactiveAlert(false, null)
        }

        val now = System.currentTimeMillis()
        val bookings = db.hotelDao().getAllBookingsOnce()

        // 1. Alerta Crítica: Salida Vencida
        val overdueBooking = bookings.firstOrNull { it.status == "CHECKED_IN" && it.checkOutDate in 1 until now }
        if (overdueBooking != null) {
            val overdueRoom = rooms.firstOrNull { it.id == overdueBooking.roomId }
            val roomNum = overdueRoom?.number ?: ""
            val alert = ProactiveAlert(
                hasAlertBadge = true,
                bubbleMessage = "⚠️ Hab. $roomNum: ¡salida vencida!",
                detailedMessage = tr(com.gomezmart.app.R.string.c_atencion_la_habitacion_tiene_su_salida_2, roomNum, overdueBooking.guestName),
                actionText = "👉 Gestionar Habitación $roomNum",
                targetRoomId = overdueRoom?.id,
                targetRoomNumber = roomNum,
                actionType = "OPEN_ROOM",
                severity = AlertSeverity.URGENT
            )
            currentProactiveAlert = alert
            return@withContext alert
        }

        // 2. Alerta Preventiva: Salida en menos de 2 horas
        val upcomingBooking = bookings.firstOrNull { it.status == "CHECKED_IN" && it.checkOutDate in now..(now + 2 * 3600 * 1000L) }
        if (upcomingBooking != null) {
            val upcomingRoom = rooms.firstOrNull { it.id == upcomingBooking.roomId }
            val roomNum = upcomingRoom?.number ?: ""
            val alert = ProactiveAlert(
                hasAlertBadge = true,
                bubbleMessage = "⏱️ Hab. $roomNum: entrega en < 2h",
                detailedMessage = tr(com.gomezmart.app.R.string.c_la_habitacion_tiene_su_salida_programada, roomNum, upcomingBooking.guestName),
                actionText = "👉 Ver Habitación $roomNum",
                targetRoomId = upcomingRoom?.id,
                targetRoomNumber = roomNum,
                actionType = "OPEN_ROOM",
                severity = AlertSeverity.NOTICE
            )
            currentProactiveAlert = alert
            return@withContext alert
        }

        // 3. Alerta de Operaciones: Habitación en limpieza por más de 1 hora
        val dirtyRooms = rooms.filter { it.status == "DIRTY" }
        val longCleaning = dirtyRooms.firstOrNull { (now - it.lastCleaned) > 3600 * 1000L }
        if (longCleaning != null) {
            val alert = ProactiveAlert(
                hasAlertBadge = true,
                bubbleMessage = "🧹 Hab. ${longCleaning.number} lleva > 1h sucia",
                detailedMessage = tr(com.gomezmart.app.R.string.c_la_habitacion_lleva_mas_de_1, longCleaning.number),
                actionText = "👉 Marcar Hab. ${longCleaning.number} como limpia",
                targetRoomId = longCleaning.id,
                targetRoomNumber = longCleaning.number,
                actionType = "CLEAN_ROOM",
                severity = AlertSeverity.URGENT
            )
            currentProactiveAlert = alert
            return@withContext alert
        }

        // 4. Salidas programadas del día
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 0); cal.set(Calendar.MINUTE, 0); cal.set(Calendar.SECOND, 0)
        val startOfDay = cal.timeInMillis
        cal.set(Calendar.HOUR_OF_DAY, 23); cal.set(Calendar.MINUTE, 59); cal.set(Calendar.SECOND, 59)
        val endOfDay = cal.timeInMillis

        val departuresToday = bookings.filter { it.status == "CHECKED_IN" && it.checkOutDate in startOfDay..endOfDay }
        if (departuresToday.isNotEmpty()) {
            val alert = ProactiveAlert(
                hasAlertBadge = true,
                bubbleMessage = "${departuresToday.size} salida${if (departuresToday.size > 1) "s" else ""} programada${if (departuresToday.size > 1) "s" else ""} hoy ⏱️",
                detailedMessage = tr(com.gomezmart.app.R.string.c_tienes_salida_s_de_huespedes_programada, departuresToday.size),
                actionText = "👉 Ver Salidas de Hoy",
                actionType = "OPEN_BOOKINGS",
                severity = AlertSeverity.NOTICE
            )
            currentProactiveAlert = alert
            return@withContext alert
        }

        // 5. Averías pendientes de mantenimiento
        val pendingMaintenance = db.hotelDao().getAllMaintenanceReports().first().filter { it.status == "PENDING" }
        if (pendingMaintenance.isNotEmpty()) {
            val alert = ProactiveAlert(
                hasAlertBadge = true,
                bubbleMessage = "${pendingMaintenance.size} avería${if (pendingMaintenance.size > 1) "s" else ""} pendiente${if (pendingMaintenance.size > 1) "s" else ""} 🔧",
                detailedMessage = tr(com.gomezmart.app.R.string.c_tienes_reporte_s_de_averia_pendiente, pendingMaintenance.size),
                actionText = "👉 Ver Averías Pendientes",
                actionType = "OPEN_MAINTENANCE",
                severity = AlertSeverity.NOTICE
            )
            currentProactiveAlert = alert
            return@withContext alert
        }

        // 6. Estado General Positivo
        val freeCount = rooms.count { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
        val alert = ProactiveAlert(
            hasAlertBadge = false,
            bubbleMessage = if (freeCount > 0) "$freeCount habs libres listas 🏨✨" else tr(com.gomezmart.app.R.string.c_hotel_al_100),
            detailedMessage = if (freeCount > 0) "¡Todo en orden! Tienes **$freeCount habitaciones libres** y limpias listas para nuevos huéspedes 🏨✨." else tr(com.gomezmart.app.R.string.c_excelente_el_hotel_esta_al_100),
            severity = AlertSeverity.NORMAL
        )
        currentProactiveAlert = null
        return@withContext alert
    }

    // ==========================================
    // PROCESAMIENTO INTELIGENTE DE ÓRDENES Y VOZ
    // ==========================================

    suspend fun processQuery(context: Context, query: String): NexiResponse = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext NexiResponse(tr(com.gomezmart.app.R.string.c_escribe_o_dicta_tu_consulta), SoundType.POP)
        }

        // 100% IA REAL (sin respuestas predeterminadas ni fallback local).
        // Si la IA no se conecta, NexiAiAgent devuelve un diagnóstico detallado del error.
        NexiAiAgent.processQueryWithAi(context, cleanQuery)
    }

    private suspend fun tryParseExpense(context: Context, q: String): NexiResponse? {
        val isExpenseIntent = q.startsWith("gasto") || q.startsWith("gasté") || q.startsWith("gaste") ||
                q.startsWith("anota") || q.startsWith("anotar") || q.startsWith("registra") || q.startsWith("compré") ||
                q.startsWith("compre") || q.startsWith("pago de") || q.contains("gasto de") || q.contains("gasté ") ||
                q.contains("anota ")

        if (!isExpenseIntent) return null

        // Buscar monto numérico
        val amountMatch = Regex("(?:s\\/?\\.?\\s*)?(\\d+(?:\\.\\d+)?)\\s*(?:soles|sol|s\\/)?").find(q) ?: return null
        val amount = amountMatch.groupValues[1].toDoubleOrNull() ?: return null
        if (amount <= 0.0) return null

        // Extraer concepto (lo que viene después de "en", "de", "para", "por")
        var concept = ""
        val splitWords = listOf(" en ", " de ", " para ", " por ")
        for (sw in splitWords) {
            val idx = q.indexOf(sw)
            if (idx != -1) {
                concept = q.substring(idx + sw.length).trim()
                break
            }
        }
        if (concept.isBlank()) {
            concept = q.replace(amountMatch.value, "").replace("gasto", "").replace("gasté", "")
                .replace("anota", "").replace("registra", "").replace("soles", "").trim()
        }
        if (concept.isBlank()) concept = "Gasto operativo"

        return registerExpense(context, amount, concept.replaceFirstChar { it.uppercase() }, "Hotel")
    }

    private suspend fun tryParseExtraCharge(context: Context, q: String): NexiResponse? {
        val isChargeIntent = (q.contains("carga") || q.contains("cargar") || q.contains("consumo") ||
                q.contains("frigobar") || q.contains("agrega") || q.contains("sumar")) &&
                (q.contains("hab") || q.contains("habitación") || q.contains("habitacion") || Regex("\\b\\d{1,4}[a-zA-Z]?\\b").containsMatchIn(q))

        if (!isChargeIntent) return null

        // Extraer número de habitación
        val roomMatch = Regex("(?:hab|habitación|habitacion|a la|en la)\\s*(\\d{1,4}[a-zA-Z]?)").find(q)
            ?: Regex("\\b(\\d{1,4}[a-zA-Z]?)\\b").find(q) ?: return null
        val roomNumber = roomMatch.groupValues[1]

        // Extraer monto
        val amountMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*(?:soles|sol|s\\/)").find(q)
            ?: Regex("(?:s\\/?\\.?\\s*)(\\d+(?:\\.\\d+)?)").find(q)
        val amount = amountMatch?.groupValues?.get(1)?.toDoubleOrNull() ?: return null
        if (amount <= 0.0) return null

        // Extraer concepto limpio
        var concept = q
            .replace(roomMatch.value, "")
            .replace(amountMatch.value, "")
            .replace("carga", "").replace("cargar", "").replace("agrega", "").replace("sumar", "")
            .replace("soles", "").replace("sol", "")
            .replace("habitación", "").replace("habitacion", "").replace("hab", "")
            .trim()

        concept = concept
            .removePrefix("a la ").removePrefix("en la ").removePrefix("a ").removePrefix("en ")
            .removePrefix("de ").removePrefix("por ").removePrefix("para ")
            .removeSuffix(" a la").removeSuffix(" en la").removeSuffix(" a").removeSuffix(" en")
            .removeSuffix(" de").removeSuffix(" por").removeSuffix(" para")
            .trim()

        if (concept.isBlank() || concept.length < 2) {
            concept = if (q.contains("frigobar")) "Consumo frigobar" else "Consumo extra"
        }

        return addExtraChargeToRoom(context, roomNumber, concept.replaceFirstChar { it.uppercase() }, amount)
    }

    private suspend fun askGeminiWithHotelContext(context: Context, userQuery: String): NexiResponse {
        val db = AppDatabase.getDatabase(context)
        val rooms = db.hotelDao().getAllRoomsOnce()
        // Resolución local inteligente instantánea (0 ms, sin bloqueos de red)
        return resolveLocalHotelAssistantResponse(userQuery, rooms)
    }

    private fun resolveLocalHotelAssistantResponse(
        userQuery: String,
        rooms: List<HotelRoomEntity>
    ): NexiResponse {
        val q = userQuery.lowercase(Locale.ROOT)
            .replace("á", "a").replace("é", "e").replace("í", "i").replace("ó", "o").replace("ú", "u")

        val total = rooms.size
        val free = rooms.count { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
        val occupied = rooms.count { it.status == "OCCUPIED" }
        val dirty = rooms.count { it.status == "DIRTY" }
        val maintenance = rooms.count { it.status == "MAINTENANCE" }

        if (q.contains("piso") || q.contains("pisos")) {
            val byFloor = rooms.groupBy { it.floor }
            val sb = StringBuilder(tr(com.gomezmart.app.R.string.c_distribucion_por_pisos))
            for ((floor, fRooms) in byFloor.toSortedMap()) {
                val fFree = fRooms.count { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
                val fOcc = fRooms.count { it.status == "OCCUPIED" }
                sb.append("• **Piso $floor:** ${fRooms.size} habs ($fFree libres, $fOcc ocupadas)\n")
            }
            return NexiResponse(message = sb.toString(), soundType = SoundType.POP)
        }

        if (q.contains("tipo") || q.contains("tipos")) {
            val byType = rooms.groupBy { it.type }
            val sb = StringBuilder(tr(com.gomezmart.app.R.string.c_tipos_de_habitacion_2))
            for ((type, tRooms) in byType) {
                val tFree = tRooms.count { com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(it.status) }
                sb.append("• **$type:** ${tRooms.size} habitaciones ($tFree disponibles)\n")
            }
            return NexiResponse(message = sb.toString(), soundType = SoundType.POP)
        }

        if (q.contains("cuanto") || q.contains("cuantos") || q.contains("cuantas") || q.contains("total")) {
            return NexiResponse(
                message = "🏨 El hotel cuenta con un total de **$total habitaciones**:\n\n" +
                        "• 🟢 **$free** disponibles\n" +
                        "• 🔴 **$occupied** ocupadas\n" +
                        "• 🧹 **$dirty** pendientes de aseo\n" +
                        if (maintenance > 0) "• 🔧 **$maintenance** en mantenimiento\n" else "",
                soundType = SoundType.POP
            )
        }

        if (q.contains("gracias") || q.contains("muchas gracias") || q.contains("genial") || q.contains("perfecto")) {
            return NexiResponse(
                message = tr(com.gomezmart.app.R.string.c_con_mucho_gusto_estoy_siempre_lista),
                soundType = SoundType.SUCCESS
            )
        }

        return getHelpOrGreeting(userQuery)
    }

    data class VoiceAudioResult(
        val transcription: String,
        val response: NexiResponse
    )

    suspend fun processVoiceAudio(context: Context, audioBytes: ByteArray): VoiceAudioResult = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val rooms = db.hotelDao().getAllRoomsOnce()
        val roomList = rooms.take(20).joinToString(", ") { it.number }

        val prompt = """
            Eres el transcriptor de voz y asistente operativo de Nexi en el Hotel Nexur / GoMezMart.
            Escucha atentamente el audio adjunto grabado por el recepcionista o administrador.
            
            Habitaciones existentes en el hotel: [$roomList].
            
            TAREA:
            1. Transcribe textualmente lo que dijo el usuario en español con máxima fidelidad, prestando especial atención a:
               - Números de habitación (ej: 101, 102, 201, habitación 2, hab dos).
               - Montos de dinero y soles (ej: 25 soles, 15 soles).
               - Conceptos de gastos (limpieza, cloro, comida, pasajes) y caja/balance.
               - Consumos de habitación o frigobar (ej: 2 aguas, gaseosa).
               - Alquiler de habitación, hospedaje, salida, limpieza o mantenimiento.
            2. Si el usuario no habló o solo hay silencio/ruido ininteligible, responde con JSON donde transcription sea "".
            
            Responde ÚNICAMENTE en este formato JSON puro sin bloques markdown:
            {
              "transcription": "texto exacto que dijo el usuario"
            }
        """.trimIndent()

        val jsonRaw = try {
            GeminiDirectClient.generateWithAudio(
                context = context,
                model = GeminiHelper.PRIMARY_MODEL,
                prompt = prompt,
                audioBytes = audioBytes,
                mimeType = "audio/mp4"
            )
        } catch (_: Exception) {
            null
        }

        val transcription = if (!jsonRaw.isNullOrBlank()) {
            try {
                val cleanJson = jsonRaw.substringAfter("{").substringBeforeLast("}")
                val obj = org.json.JSONObject("{$cleanJson}")
                obj.optString("transcription", "").trim()
            } catch (_: Exception) {
                jsonRaw.replace("```json", "").replace("```", "").trim()
            }
        } else ""

        if (transcription.isBlank()) {
            return@withContext VoiceAudioResult(
                transcription = "",
                response = NexiResponse(
                    message = tr(com.gomezmart.app.R.string.c_no_alcance_a_escucharte_con_claridad),
                    soundType = SoundType.ALERT
                )
            )
        }

        val resultResponse = processQuery(context, transcription)
        VoiceAudioResult(
            transcription = transcription,
            response = resultResponse
        )
    }
}
