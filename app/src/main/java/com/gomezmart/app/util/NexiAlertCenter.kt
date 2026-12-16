package com.gomezmart.app.util

import android.content.Context
import com.gomezmart.app.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Centro unificado y persistente de alertas proactivas de Nexi para los 3 sistemas
 * (Hotel, Productos y Préstamos).
 *
 * REGLA DE PERSISTENCIA:
 * - Una emergencia (EMERGENCY) o aviso operativo (WARNING) NUNCA se borra al abrir o cerrar Nexi.
 * - Solo desaparece cuando la condición real en la base de datos (Room) deja de existir.
 * - Soporta múltiples alertas simultáneas priorizadas por severidad.
 */
object NexiAlertCenter {

    private val _alerts = MutableStateFlow<List<NexiAlert>>(emptyList())
    val alertsFlow: StateFlow<List<NexiAlert>> = _alerts.asStateFlow()

    val currentAlerts: List<NexiAlert>
        get() = _alerts.value

    fun getEmergencies(): List<NexiAlert> =
        _alerts.value.filter { it.severity == NexiAlertSeverity.EMERGENCY }

    fun getActionableAlerts(): List<NexiAlert> =
        _alerts.value.filter { it.severity == NexiAlertSeverity.EMERGENCY || it.severity == NexiAlertSeverity.WARNING }

    fun hasActiveEmergency(): Boolean = getEmergencies().isNotEmpty()

    fun getPrimaryAlert(): NexiAlert? = getActionableAlerts().firstOrNull()

    fun resolveModule(context: Context): NexiBusinessModule {
        val prefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        return when (prefs.getString("business_type", "PRODUCTS")) {
            "HOTEL" -> NexiBusinessModule.HOTEL
            "LOANS" -> NexiBusinessModule.LOANS
            else -> NexiBusinessModule.PRODUCTS
        }
    }

    /**
     * Re-evalúa las alertas reales directamente desde Room para el negocio activo.
     */
    suspend fun refreshAlerts(context: Context): List<NexiAlert> = withContext(Dispatchers.IO) {
        val module = resolveModule(context)
        val computed = when (module) {
            NexiBusinessModule.HOTEL -> computeHotelAlerts(context)
            NexiBusinessModule.PRODUCTS -> computeProductsAlerts(context)
            NexiBusinessModule.LOANS -> computeLoansAlerts(context)
        }
        val sorted = computed.sortedByDescending { it.severity.priority }
        _alerts.value = sorted
        sorted
    }

    /**
     * Versión pura para pruebas unitarias (ordena alertas por prioridad).
     */
    fun prioritizeAlerts(alerts: List<NexiAlert>): List<NexiAlert> {
        return alerts.sortedByDescending { it.severity.priority }
    }

    // =========================================================================
    // HOTEL ALERTS
    // =========================================================================

    private suspend fun computeHotelAlerts(context: Context): List<NexiAlert> {
        val db = AppDatabase.getDatabase(context)
        val hotelDao = db.hotelDao()
        val rooms = hotelDao.getAllRoomsOnce()
        if (rooms.isEmpty()) return emptyList()

        val roomById = rooms.associateBy { it.id }
        val bookings = hotelDao.getAllBookingsOnce()
        val now = System.currentTimeMillis()
        val result = mutableListOf<NexiAlert>()

        // 1. EMERGENCIAS: TODAS las salidas vencidas (CHECKED_IN con checkOutDate < now)
        val overdueBookings = bookings
            .filter { it.status == "CHECKED_IN" && it.checkOutDate in 1 until now }
            .sortedBy { it.checkOutDate }

        for (booking in overdueBookings) {
            val room = roomById[booking.roomId] ?: continue
            val charges = hotelDao.getChargesForBooking(booking.id).first()
            val payments = hotelDao.getPaymentsForBooking(booking.id).first()
            val totalAccount = booking.totalAmount + charges.sumOf { it.amount }
            val effectiveDeposit = if (payments.isEmpty()) booking.deposit else 0.0
            val totalPaid = payments.sumOf { it.amount } + effectiveDeposit
            val balance = (totalAccount - totalPaid).coerceAtLeast(0.0)

            val overdueMins = ((now - booking.checkOutDate) / 60_000L).coerceAtLeast(1L)
            val overdueLabel = when {
                overdueMins >= 1440 -> "${overdueMins / 1440}d ${(overdueMins % 1440) / 60}h"
                overdueMins >= 60 -> "${overdueMins / 60}h ${overdueMins % 60}m"
                else -> "${overdueMins}m"
            }

            val balFmt = CurrencyManager.format(balance, context)
            val totalFmt = CurrencyManager.format(totalAccount, context)
            val metaLine = if (balance > 0.01) {
                "Vencida hace $overdueLabel · Pendiente: $balFmt"
            } else {
                "Vencida hace $overdueLabel · Saldada ($totalFmt)"
            }

            // Con equipo (PRO / Empresarial): al liberar, el servidor pide la limpieza y avisa a
            // administración y Limpieza (functions/teamWork.js, habitación → DIRTY).
            val teamCleaning = balance <= 0.01 && com.gomezmart.app.team.TeamWork.cachedEnabled(
                context, com.gomezmart.app.team.TeamWork.currentOwnerUid(context), "HOTEL"
            )
            val actions = mutableListOf<NexiInlineAction>()
            actions.add(
                NexiInlineAction(
                    label = if (teamCleaning) "🧹 Liberar y pedir limpieza" else "✅ Dar salida",
                    type = NexiInlineActionType.HOTEL_CHECK_OUT,
                    style = NexiActionStyle.DANGER,
                    roomId = room.id,
                    roomNumber = room.number,
                    bookingId = booking.id,
                    entityName = booking.guestName,
                    phone = booking.guestPhone,
                    amount = balance,
                    baseRate = room.baseRate,
                    requiresInlineForm = true
                )
            )
            actions.add(
                NexiInlineAction(
                    label = "🌙 +1 Noche",
                    type = NexiInlineActionType.HOTEL_EXTEND_STAY,
                    style = NexiActionStyle.PRIMARY,
                    roomId = room.id,
                    roomNumber = room.number,
                    bookingId = booking.id,
                    entityName = booking.guestName,
                    extraDays = 1,
                    baseRate = room.baseRate,
                    requiresInlineForm = false
                )
            )
            if (balance > 0.01) {
                actions.add(
                    NexiInlineAction(
                        label = "💰 Cobrar $balFmt",
                        type = NexiInlineActionType.HOTEL_REGISTER_PAYMENT,
                        style = NexiActionStyle.SUCCESS,
                        roomId = room.id,
                        roomNumber = room.number,
                        bookingId = booking.id,
                        entityName = booking.guestName,
                        amount = balance,
                        requiresInlineForm = true
                    )
                )
            }
            if (booking.guestPhone.isNotBlank() && booking.guestPhone != "-") {
                actions.add(
                    NexiInlineAction(
                        label = "💬 WhatsApp",
                        type = NexiInlineActionType.HOTEL_WHATSAPP_GUEST,
                        style = NexiActionStyle.WHATSAPP,
                        roomId = room.id,
                        roomNumber = room.number,
                        bookingId = booking.id,
                        entityName = booking.guestName,
                        phone = booking.guestPhone,
                        amount = balance
                    )
                )
                actions.add(
                    NexiInlineAction(
                        label = "📞 Llamar",
                        type = NexiInlineActionType.HOTEL_CALL_GUEST,
                        style = NexiActionStyle.SECONDARY,
                        roomId = room.id,
                        roomNumber = room.number,
                        bookingId = booking.id,
                        entityName = booking.guestName,
                        phone = booking.guestPhone
                    )
                )
            }
            actions.add(
                NexiInlineAction(
                    label = "Ver ficha ›",
                    type = NexiInlineActionType.HOTEL_OPEN_ROOM,
                    style = NexiActionStyle.LINK,
                    roomId = room.id,
                    roomNumber = room.number,
                    bookingId = booking.id
                )
            )

            result.add(
                NexiAlert(
                    id = "hotel_overdue_${booking.id}",
                    module = NexiBusinessModule.HOTEL,
                    severity = NexiAlertSeverity.EMERGENCY,
                    badgeLabel = "SALIDA VENCIDA",
                    bubbleShortText = "⚠️ Hab. ${room.number} vencida",
                    title = tr(com.gomezmart.app.R.string.c_habitacion_3, room.number, booking.guestName),
                    detailedMessage = tr(com.gomezmart.app.R.string.c_atencion_la_habitacion_tiene_su_salida, room.number, booking.guestName),
                    metadataLine = metaLine,
                    entityId = booking.id,
                    roomId = room.id,
                    roomNumber = room.number,
                    bookingId = booking.id,
                    guestOrClientName = booking.guestName,
                    phone = booking.guestPhone,
                    pendingBalance = balance,
                    baseRate = room.baseRate,
                    actions = actions
                )
            )
        }

        // 2. WARNING: Salidas en menos de 2 horas
        val upcomingBookings = bookings
            .filter { it.status == "CHECKED_IN" && it.checkOutDate in now..(now + 2 * 3600_000L) }
            .sortedBy { it.checkOutDate }
        val timeFmt = SimpleDateFormat("HH:mm", Locale.getDefault())
        for (booking in upcomingBookings) {
            val room = roomById[booking.roomId] ?: continue
            val charges = hotelDao.getChargesForBooking(booking.id).first()
            val payments = hotelDao.getPaymentsForBooking(booking.id).first()
            val totalAccount = booking.totalAmount + charges.sumOf { it.amount }
            val effectiveDeposit = if (payments.isEmpty()) booking.deposit else 0.0
            val balance = (totalAccount - (payments.sumOf { it.amount } + effectiveDeposit)).coerceAtLeast(0.0)

            val actions = mutableListOf(
                NexiInlineAction(
                    label = "✅ Dar salida",
                    type = NexiInlineActionType.HOTEL_CHECK_OUT,
                    style = NexiActionStyle.PRIMARY,
                    roomId = room.id,
                    roomNumber = room.number,
                    bookingId = booking.id,
                    entityName = booking.guestName,
                    phone = booking.guestPhone,
                    amount = balance,
                    requiresInlineForm = true
                ),
                NexiInlineAction(
                    label = "🌙 +1 Noche",
                    type = NexiInlineActionType.HOTEL_EXTEND_STAY,
                    style = NexiActionStyle.SECONDARY,
                    roomId = room.id,
                    roomNumber = room.number,
                    bookingId = booking.id,
                    entityName = booking.guestName,
                    extraDays = 1,
                    baseRate = room.baseRate
                )
            )
            if (booking.guestPhone.isNotBlank() && booking.guestPhone != "-") {
                actions.add(
                    NexiInlineAction(
                        label = "💬 Avisar",
                        type = NexiInlineActionType.HOTEL_WHATSAPP_GUEST,
                        style = NexiActionStyle.WHATSAPP,
                        roomId = room.id,
                        roomNumber = room.number,
                        bookingId = booking.id,
                        entityName = booking.guestName,
                        phone = booking.guestPhone,
                        amount = balance
                    )
                )
            }
            actions.add(
                NexiInlineAction(
                    label = "Ver ficha ›",
                    type = NexiInlineActionType.HOTEL_OPEN_ROOM,
                    style = NexiActionStyle.LINK,
                    roomId = room.id,
                    roomNumber = room.number
                )
            )

            result.add(
                NexiAlert(
                    id = "hotel_upcoming_${booking.id}",
                    module = NexiBusinessModule.HOTEL,
                    severity = NexiAlertSeverity.WARNING,
                    badgeLabel = "PRÓXIMA SALIDA",
                    bubbleShortText = "⏱️ Hab. ${room.number} sale ${timeFmt.format(Date(booking.checkOutDate))}",
                    title = tr(com.gomezmart.app.R.string.c_habitacion_3, room.number, booking.guestName),
                    detailedMessage = tr(com.gomezmart.app.R.string.c_la_habitacion_tiene_salida_programada_a, room.number, timeFmt.format(Date(booking.checkOutDate)), booking.guestName),
                    metadataLine = if (balance > 0.01) "Saldo pendiente: ${CurrencyManager.format(balance, context)}" else "Cuenta saldada",
                    entityId = booking.id,
                    roomId = room.id,
                    roomNumber = room.number,
                    bookingId = booking.id,
                    guestOrClientName = booking.guestName,
                    phone = booking.guestPhone,
                    pendingBalance = balance,
                    baseRate = room.baseRate,
                    actions = actions
                )
            )
        }

        // 3. WARNING: Habitaciones sucias pendientes de aseo (> 1h o cualquier DIRTY)
        val dirtyRooms = rooms.filter { it.status == "DIRTY" }
        for (room in dirtyRooms) {
            val isLongDirty = room.lastCleaned == 0L || (now - room.lastCleaned) > 3600_000L
            result.add(
                NexiAlert(
                    id = "hotel_dirty_${room.id}",
                    module = NexiBusinessModule.HOTEL,
                    severity = if (isLongDirty) NexiAlertSeverity.WARNING else NexiAlertSeverity.INFO,
                    badgeLabel = "LIMPIEZA PENDIENTE",
                    bubbleShortText = "🧹 Hab. ${room.number} por limpiar",
                    title = tr(com.gomezmart.app.R.string.c_habitacion_en_limpieza, room.number),
                    detailedMessage = tr(com.gomezmart.app.R.string.c_la_habitacion_esta_marcada_como_sucia, room.number),
                    metadataLine = "Tipo: ${room.type} · Tarifa: ${CurrencyManager.format(room.baseRate, context)}",
                    entityId = room.id,
                    roomId = room.id,
                    roomNumber = room.number,
                    actions = listOf(
                        NexiInlineAction(
                            label = "✨ Marcar Limpia",
                            type = NexiInlineActionType.HOTEL_MARK_CLEAN,
                            style = NexiActionStyle.SUCCESS,
                            roomId = room.id,
                            roomNumber = room.number
                        )
                    )
                )
            )
        }

        // 4. WARNING: Averías pendientes
        val pendingMaintenance = hotelDao.getAllMaintenanceReports().first().filter { it.status == "PENDING" }
        for (report in pendingMaintenance.take(3)) {
            val room = roomById[report.roomId]
            val roomLabel = room?.let { "Hab. ${it.number}" } ?: "Habitación"
            result.add(
                NexiAlert(
                    id = "hotel_maint_${report.id}",
                    module = NexiBusinessModule.HOTEL,
                    severity = NexiAlertSeverity.WARNING,
                    badgeLabel = "AVERÍA PENDIENTE",
                    bubbleShortText = "🔧 Avería $roomLabel",
                    title = tr(com.gomezmart.app.R.string.c_averia_en, roomLabel),
                    detailedMessage = tr(com.gomezmart.app.R.string.c_reporte_pendiente_en, roomLabel, report.description),
                    entityId = report.id,
                    roomId = room?.id,
                    roomNumber = room?.number,
                    actions = listOf(
                        NexiInlineAction(
                            label = "✅ Marcar Reparada",
                            type = NexiInlineActionType.HOTEL_RESOLVE_MAINTENANCE,
                            style = NexiActionStyle.SUCCESS,
                            entityId = report.id,
                            roomId = room?.id,
                            roomNumber = room?.number
                        ),
                        NexiInlineAction(
                            label = tr(com.gomezmart.app.R.string.c_ver_averias),
                            type = NexiInlineActionType.HOTEL_OPEN_MAINTENANCE,
                            style = NexiActionStyle.LINK
                        )
                    )
                )
            )
        }

        return result
    }

    // =========================================================================
    // PRODUCTS ALERTS
    // =========================================================================

    private suspend fun computeProductsAlerts(context: Context): List<NexiAlert> {
        val db = AppDatabase.getDatabase(context)
        val endOfToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999)
        }.timeInMillis
        val result = mutableListOf<NexiAlert>()

        // 1. EMERGENCIAS: Deudores con fecha de cobro vencida o para hoy
        val dueDebtors = db.debtorDao().getPendingCollections(endOfToday)
            .filter { it.deudaTotal > 0.01 }
            .sortedBy { it.fechaCobro }

        for (debtor in dueDebtors.take(5)) {
            val debtFmt = CurrencyManager.format(debtor.deudaTotal, context)
            val actions = mutableListOf(
                NexiInlineAction(
                    label = "💰 Cobrar $debtFmt",
                    type = NexiInlineActionType.PRODUCTS_PAY_DEBTOR,
                    style = NexiActionStyle.DANGER,
                    entityId = debtor.id,
                    entityName = debtor.nombre,
                    phone = debtor.telefono,
                    amount = debtor.deudaTotal,
                    requiresInlineForm = true
                )
            )
            if (debtor.telefono.isNotBlank() && debtor.telefono != "-") {
                actions.add(
                    NexiInlineAction(
                        label = "💬 WhatsApp",
                        type = NexiInlineActionType.PRODUCTS_WHATSAPP_DEBTOR,
                        style = NexiActionStyle.WHATSAPP,
                        entityId = debtor.id,
                        entityName = debtor.nombre,
                        phone = debtor.telefono,
                        amount = debtor.deudaTotal
                    )
                )
            }
            actions.add(
                NexiInlineAction(
                    label = "Deudores ›",
                    type = NexiInlineActionType.PRODUCTS_OPEN_DEBTORS,
                    style = NexiActionStyle.LINK
                )
            )

            result.add(
                NexiAlert(
                    id = "prod_debtor_${debtor.id}",
                    module = NexiBusinessModule.PRODUCTS,
                    severity = NexiAlertSeverity.EMERGENCY,
                    badgeLabel = "COBRO PENDIENTE",
                    bubbleShortText = "⚠️ Cobrar a ${debtor.nombre.substringBefore(" ")}",
                    title = "Deudor · ${debtor.nombre}",
                    detailedMessage = tr(com.gomezmart.app.R.string.c_tiene_un_cobro_vencido_o_programado, debtor.nombre, debtFmt),
                    metadataLine = "Deuda total: $debtFmt",
                    entityId = debtor.id,
                    guestOrClientName = debtor.nombre,
                    phone = debtor.telefono,
                    pendingBalance = debtor.deudaTotal,
                    actions = actions
                )
            )
        }

        // 2. EMERGENCIAS: Compromisos vencidos o de hoy sin pagar
        val dueCommitments = db.commitmentDao().getActiveCommitmentsOnce()
            .filter { it.dueDate in 1..endOfToday }
            .sortedBy { it.dueDate }

        for (item in dueCommitments.take(4)) {
            val amtFmt = CurrencyManager.format(item.amount, context)
            result.add(
                NexiAlert(
                    id = "prod_commit_${item.id}",
                    module = NexiBusinessModule.PRODUCTS,
                    severity = NexiAlertSeverity.EMERGENCY,
                    badgeLabel = "COMPROMISO HOY",
                    bubbleShortText = "⚠️ Pago: ${item.description.take(18)}",
                    title = item.description,
                    detailedMessage = tr(com.gomezmart.app.R.string.c_tienes_un_compromiso_pendiente_para_hoy, item.description, amtFmt),
                    metadataLine = "Monto: $amtFmt",
                    entityId = item.id,
                    pendingBalance = item.amount,
                    actions = listOf(
                        NexiInlineAction(
                            label = "✅ Marcar Pagado",
                            type = NexiInlineActionType.PRODUCTS_PAY_COMMITMENT,
                            style = NexiActionStyle.SUCCESS,
                            entityId = item.id,
                            entityName = item.description,
                            amount = item.amount
                        ),
                        NexiInlineAction(
                            label = "↗️ Compromisos",
                            type = NexiInlineActionType.PRODUCTS_OPEN_COMMITMENTS,
                            style = NexiActionStyle.LINK
                        )
                    )
                )
            )
        }

        // 3. WARNING: Productos agotados
        val outOfStock = db.productDao().getAgotados()
        for (prod in outOfStock.take(3)) {
            result.add(
                NexiAlert(
                    id = "prod_oos_${prod.id}",
                    module = NexiBusinessModule.PRODUCTS,
                    severity = NexiAlertSeverity.WARNING,
                    badgeLabel = "SIN EXISTENCIAS",
                    bubbleShortText = "📦 Agotado: ${prod.nombre.take(16)}",
                    title = "${prod.nombre} (0 uds)",
                    detailedMessage = tr(com.gomezmart.app.R.string.c_se_quedo_sin_existencias_0_unidades, prod.nombre),
                    metadataLine = "Precio venta: ${CurrencyManager.format(prod.precioVenta, context)}",
                    entityId = prod.id,
                    actions = listOf(
                        NexiInlineAction(
                            label = "📦 Reponer",
                            type = NexiInlineActionType.PRODUCTS_RESTOCK_PRODUCT,
                            style = NexiActionStyle.PRIMARY,
                            entityId = prod.id,
                            entityName = prod.nombre,
                            quantity = 10,
                            requiresInlineForm = true
                        ),
                        NexiInlineAction(
                            label = "Inventario ›",
                            type = NexiInlineActionType.PRODUCTS_OPEN_INVENTORY,
                            style = NexiActionStyle.LINK
                        )
                    )
                )
            )
        }

        return result
    }

    // =========================================================================
    // LOANS ALERTS
    // =========================================================================

    private suspend fun computeLoansAlerts(context: Context): List<NexiAlert> {
        val db = AppDatabase.getDatabase(context)
        val loanDao = db.loanDao()
        val startOfToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val endOfToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999)
        }.timeInMillis

        val rawLoans = loanDao.getAllLoansOnce().filter { it.status == "ACTIVE" || it.status == "OVERDUE" }
        if (rawLoans.isEmpty()) return emptyList()

        // Autocuración previa: si algún préstamo tiene más cuotas activas de las que declara su plan
        // (por ejemplo un Pago Único con cuotas zombis previas), reconciliamos y sincronizamos.
        val allActiveInsts = loanDao.getAllInstallmentsOnce().groupBy { it.loanId }
        val needsSanitize = rawLoans.any { loan ->
            val expected = if (loan.frequency == "NONE" || loan.installmentsCount <= 1) 1 else loan.installmentsCount
            (allActiveInsts[loan.id]?.size ?: 0) > expected
        }
        if (needsSanitize) {
            loanDao.sanitizeAllLoans()
            if (loanDao.getDeletedInstallments().isNotEmpty()) {
                com.gomezmart.app.SyncManager(context).scheduleOfflineSync()
            }
        }

        val loans = loanDao.getAllLoansOnce().filter { it.status == "ACTIVE" || it.status == "OVERDUE" }
        if (loans.isEmpty()) return emptyList()
        val loanById = loans.associateBy { it.id }
        val clientsById = loanDao.getAllClientsOnce().associateBy { it.id }

        val pendingInstallments = loanDao.getPendingCollections(endOfToday)
            .filter { inst ->
                inst.dueDate > 0L &&
                    inst.loanId in loanById.keys &&
                    (inst.amount - inst.amountPaid) > 0.01
            }
            .sortedBy { it.dueDate }

        val df = SimpleDateFormat("dd/MM", Locale.getDefault())
        val result = mutableListOf<NexiAlert>()

        for (inst in pendingInstallments.take(6)) {
            val loan = loanById[inst.loanId] ?: continue
            val client = clientsById[loan.clientId]
            val clientName = client?.name ?: "Cliente"
            val phone = client?.phone.orEmpty()
            val remaining = (inst.amount - inst.amountPaid).coerceAtLeast(0.0)
            val remFmt = CurrencyManager.format(remaining, context)
            val isOverdue = inst.dueDate in 1 until startOfToday
            val isSinglePayment = loan.frequency == "NONE" || loan.installmentsCount <= 1
            val itemConcept = if (isSinglePayment) "Pago único" else "Cuota #${inst.installmentNumber}"

            val actions = mutableListOf(
                NexiInlineAction(
                    label = "💰 Cobrar $remFmt",
                    type = NexiInlineActionType.LOANS_COLLECT_INSTALLMENT,
                    style = if (isOverdue) NexiActionStyle.DANGER else NexiActionStyle.SUCCESS,
                    entityId = inst.id,
                    entityName = clientName,
                    phone = phone,
                    amount = remaining,
                    concept = itemConcept,
                    requiresInlineForm = true
                ),
                NexiInlineAction(
                    label = tr(com.gomezmart.app.R.string.c_1_dia),
                    type = NexiInlineActionType.LOANS_POSTPONE_INSTALLMENT,
                    style = NexiActionStyle.SECONDARY,
                    entityId = inst.id,
                    entityName = clientName,
                    extraDays = 1
                )
            )
            if (phone.isNotBlank() && phone != "-") {
                actions.add(
                    NexiInlineAction(
                        label = "💬 WhatsApp",
                        type = NexiInlineActionType.LOANS_WHATSAPP_CLIENT,
                        style = NexiActionStyle.WHATSAPP,
                        entityId = inst.id,
                        entityName = clientName,
                        phone = phone,
                        amount = remaining,
                        concept = itemConcept
                    )
                )
                actions.add(
                    NexiInlineAction(
                        label = "📞 Llamar",
                        type = NexiInlineActionType.LOANS_CALL_CLIENT,
                        style = NexiActionStyle.SECONDARY,
                        entityId = inst.id,
                        entityName = clientName,
                        phone = phone
                    )
                )
            }
            actions.add(
                NexiInlineAction(
                    label = "↗️ Cobros",
                    type = NexiInlineActionType.LOANS_OPEN_COLLECTIONS,
                    style = NexiActionStyle.LINK
                )
            )

            result.add(
                NexiAlert(
                    id = "loan_inst_${inst.id}",
                    module = NexiBusinessModule.LOANS,
                    severity = if (isOverdue) NexiAlertSeverity.EMERGENCY else NexiAlertSeverity.WARNING,
                    badgeLabel = when {
                        isOverdue && isSinglePayment -> "PAGO VENCIDO"
                        isOverdue -> "CUOTA VENCIDA"
                        else -> "COBRO DE HOY"
                    },
                    bubbleShortText = if (isOverdue) "⚠️ ${clientName.substringBefore(" ")} vencida" else "💵 Cobrar a ${clientName.substringBefore(" ")}",
                    title = "$clientName · $itemConcept",
                    detailedMessage = if (isOverdue) {
                        tr(com.gomezmart.app.R.string.c_tiene_vencido_desde_el_por, clientName, itemConcept, df.format(Date(inst.dueDate)), remFmt)
                    } else {
                        tr(com.gomezmart.app.R.string.c_hoy_vence_de_por, itemConcept, clientName, remFmt)
                    },
                    metadataLine = "Monto pendiente: $remFmt · Fecha: ${df.format(Date(inst.dueDate))}",
                    entityId = inst.id,
                    guestOrClientName = clientName,
                    phone = phone,
                    pendingBalance = remaining,
                    actions = actions
                )
            )
        }

        return result
    }
}
