package com.gomezmart.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.max

/**
 * Operaciones de negocio reales compartidas para Nexi (Hotel, Productos y Préstamos).
 * Ejecuta mutaciones directas en Room + SyncManager con soporte para deshacer (rollback).
 */
object NexiBusinessOperations {

    data class HotelAccountSummary(
        val room: HotelRoomEntity,
        val booking: HotelBookingEntity,
        val charges: List<HotelChargeEntity>,
        val payments: List<HotelPaymentEntity>,
        val totalAccount: Double,
        val totalPaid: Double,
        val balance: Double
    )

    data class OperationResult(
        val success: Boolean,
        val message: String,
        val receiptText: String? = null,
        val phone: String? = null,
        val undoAction: (suspend () -> String)? = null
    )

    // =========================================================================
    // HOTEL OPERATIONS
    // =========================================================================

    suspend fun getHotelAccountSummary(
        context: Context,
        bookingId: String? = null,
        roomNumber: String? = null
    ): HotelAccountSummary? = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val hotelDao = db.hotelDao()

        val booking: HotelBookingEntity? = when {
            !bookingId.isNullOrBlank() -> hotelDao.getAllBookingsOnce().firstOrNull { it.id == bookingId }
            !roomNumber.isNullOrBlank() -> {
                val room = hotelDao.getRoomByNumber(roomNumber.trim())
                if (room != null) hotelDao.getActiveBookingForRoom(room.id) else null
            }
            else -> null
        }
        if (booking == null) return@withContext null
        val room = hotelDao.getRoomById(booking.roomId) ?: return@withContext null

        val charges = hotelDao.getChargesForBooking(booking.id).first()
        val payments = hotelDao.getPaymentsForBooking(booking.id).first()

        val totalAccount = booking.totalAmount + charges.sumOf { it.amount }
        val effectiveDeposit = if (payments.isEmpty()) booking.deposit else 0.0
        val totalPaid = payments.sumOf { it.amount } + effectiveDeposit
        val balance = (totalAccount - totalPaid).coerceAtLeast(0.0)

        HotelAccountSummary(
            room = room,
            booking = booking,
            charges = charges,
            payments = payments,
            totalAccount = totalAccount,
            totalPaid = totalPaid,
            balance = balance
        )
    }

    suspend fun performHotelCheckOut(
        context: Context,
        bookingId: String,
        collectAmount: Double = 0.0,
        paymentMethod: String = "EFECTIVO"
    ): OperationResult = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val hotelDao = db.hotelDao()
        val syncManager = SyncManager(context)

        val summary = getHotelAccountSummary(context, bookingId = bookingId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_la_reserva_activa_para))

        if (collectAmount > 0.01 && PaymentGuard.exceedsPending(collectAmount, summary.balance)) {
            return@withContext OperationResult(false, "⚠️ " + PaymentGuard.overpaymentMessage(context, summary.balance))
        }

        val booking = summary.booking
        val room = summary.room
        val previousRoomStatus = room.status
        val previousBookingStatus = booking.status

        var createdPayment: HotelPaymentEntity? = null
        if (collectAmount > 0.01) {
            val payment = HotelPaymentEntity(
                bookingId = booking.id,
                amount = collectAmount,
                nightsPaid = 0,
                timestamp = System.currentTimeMillis(),
                isSynced = false
            )
            hotelDao.insertPayment(payment)
            syncManager.syncHotelPaymentToCloud(payment)
            createdPayment = payment
        }

        val updatedBooking = booking.copy(
            status = "CHECKED_OUT",
            timestamp = System.currentTimeMillis(),
            isSynced = false
        )
        hotelDao.updateBooking(updatedBooking)
        syncManager.syncHotelBookingToCloud(updatedBooking)

        val updatedRoom = room.copy(
            status = "DIRTY",
            isSynced = false
        )
        hotelDao.updateRoom(updatedRoom)
        syncManager.syncHotelRoomToCloud(updatedRoom)

        val allPayments = if (createdPayment != null) summary.payments + createdPayment else summary.payments
        val receipt = buildHotelReceiptText(context, updatedBooking, summary.charges, allPayments)
        val cur = CurrencyManager.format(collectAmount, context)
        val msg = if (collectAmount > 0.01) {
            tr(com.gomezmart.app.R.string.c_salida_registrada_en_hab_cobre_y, room.number, booking.guestName, cur, paymentMethod)
        } else {
            tr(com.gomezmart.app.R.string.c_salida_registrada_en_hab_la_habitacion, room.number, booking.guestName)
        }

        OperationResult(
            success = true,
            message = msg,
            receiptText = receipt,
            phone = booking.guestPhone,
            undoAction = {
                withContext(Dispatchers.IO) {
                    createdPayment?.let { p ->
                        hotelDao.deletePayment(p)
                    }
                    val restoredBooking = updatedBooking.copy(status = previousBookingStatus, isSynced = false)
                    hotelDao.updateBooking(restoredBooking)
                    syncManager.syncHotelBookingToCloud(restoredBooking)
                    val restoredRoom = updatedRoom.copy(status = previousRoomStatus, isSynced = false)
                    hotelDao.updateRoom(restoredRoom)
                    syncManager.syncHotelRoomToCloud(restoredRoom)
                    tr(com.gomezmart.app.R.string.c_salida_anulada_hab_vuelve_a_estar, room.number, booking.guestName)
                }
            }
        )
    }

    suspend fun extendHotelStay(
        context: Context,
        bookingId: String,
        extraNights: Int
    ): OperationResult = withContext(Dispatchers.IO) {
        if (extraNights <= 0) {
            return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_indica_al_menos_1_noche_para))
        }
        val db = AppDatabase.getDatabase(context)
        val hotelDao = db.hotelDao()
        val syncManager = SyncManager(context)

        val summary = getHotelAccountSummary(context, bookingId = bookingId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_la_reserva_activa))

        val booking = summary.booking
        val room = summary.room
        val extraAmount = room.baseRate * extraNights
        val oldCheckOut = booking.checkOutDate
        val oldTotal = booking.totalAmount

        // Si ya estaba vencida varios días, extendemos desde ahora o desde checkOutDate (el mayor)
        // para garantizar que la salida realmente quede en el futuro y resuelva la emergencia.
        val now = System.currentTimeMillis()
        val baseTime = max(booking.checkOutDate, now)
        val cal = Calendar.getInstance().apply {
            timeInMillis = baseTime
            add(Calendar.DAY_OF_YEAR, extraNights)
            // Mantener hora estándar de check-out si venía de una fecha previa
            if (booking.checkOutDate > 0L) {
                val origCal = Calendar.getInstance().apply { timeInMillis = booking.checkOutDate }
                set(Calendar.HOUR_OF_DAY, origCal.get(Calendar.HOUR_OF_DAY))
                set(Calendar.MINUTE, origCal.get(Calendar.MINUTE))
            }
        }
        val newCheckOut = cal.timeInMillis

        val charge = HotelChargeEntity(
            bookingId = booking.id,
            concept = "Extensión de estancia ($extraNights ${if (extraNights == 1) "noche" else "noches"})",
            amount = extraAmount,
            timestamp = System.currentTimeMillis(),
            isSynced = false
        )
        hotelDao.insertCharge(charge)
        syncManager.syncHotelChargeToCloud(charge)

        val updatedBooking = booking.copy(
            checkOutDate = newCheckOut,
            isSynced = false
        )
        hotelDao.updateBooking(updatedBooking)
        syncManager.syncHotelBookingToCloud(updatedBooking)

        val df = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
        val extraFmt = CurrencyManager.format(extraAmount, context)
        val msg = "🌙 **Hab. ${room.number} extendida +$extraNights ${if (extraNights == 1) "noche" else "noches"}** (${booking.guestName}).\nNueva salida: **${df.format(Date(newCheckOut))}** · Cargo añadido: **$extraFmt**."

        OperationResult(
            success = true,
            message = msg,
            phone = booking.guestPhone,
            undoAction = {
                withContext(Dispatchers.IO) {
                    hotelDao.deleteCharge(charge)
                    val reverted = updatedBooking.copy(
                        checkOutDate = oldCheckOut,
                        totalAmount = oldTotal,
                        isSynced = false
                    )
                    hotelDao.updateBooking(reverted)
                    syncManager.syncHotelBookingToCloud(reverted)
                    tr(com.gomezmart.app.R.string.c_extension_deshecha_en_hab, room.number)
                }
            }
        )
    }

    suspend fun registerHotelPayment(
        context: Context,
        bookingId: String,
        amount: Double,
        nightsPaid: Int = 0,
        paymentMethod: String = "EFECTIVO"
    ): OperationResult = withContext(Dispatchers.IO) {
        if (amount <= 0.0) {
            return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_el_monto_del_pago_debe_ser))
        }
        val db = AppDatabase.getDatabase(context)
        val hotelDao = db.hotelDao()
        val syncManager = SyncManager(context)

        val summary = getHotelAccountSummary(context, bookingId = bookingId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_la_reserva_activa_para_2))
        if (PaymentGuard.exceedsPending(amount, summary.balance)) {
            return@withContext OperationResult(false, "⚠️ " + PaymentGuard.overpaymentMessage(context, summary.balance))
        }

        val payment = HotelPaymentEntity(
            bookingId = summary.booking.id,
            amount = amount,
            nightsPaid = nightsPaid,
            timestamp = System.currentTimeMillis(),
            isSynced = false
        )
        hotelDao.insertPayment(payment)
        syncManager.syncHotelPaymentToCloud(payment)

        val newBalance = (summary.balance - amount).coerceAtLeast(0.0)
        val paidFmt = CurrencyManager.format(amount, context)
        val balFmt = CurrencyManager.format(newBalance, context)
        val msg = if (newBalance <= 0.01) {
            tr(com.gomezmart.app.R.string.c_pago_de_registrado_en_hab_cuenta, paidFmt, paymentMethod, summary.room.number)
        } else {
            tr(com.gomezmart.app.R.string.c_abono_de_registrado_en_hab_saldo, paidFmt, paymentMethod, summary.room.number, balFmt)
        }

        OperationResult(
            success = true,
            message = msg,
            phone = summary.booking.guestPhone,
            undoAction = {
                withContext(Dispatchers.IO) {
                    hotelDao.deletePayment(payment)
                    tr(com.gomezmart.app.R.string.c_pago_de_eliminado_de_hab, paidFmt, summary.room.number)
                }
            }
        )
    }

    suspend fun addHotelCharge(
        context: Context,
        bookingId: String,
        concept: String,
        amount: Double
    ): OperationResult = withContext(Dispatchers.IO) {
        if (amount <= 0.0 || concept.isBlank()) {
            return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_indica_el_concepto_y_monto_del))
        }
        val db = AppDatabase.getDatabase(context)
        val hotelDao = db.hotelDao()
        val syncManager = SyncManager(context)

        val summary = getHotelAccountSummary(context, bookingId = bookingId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_una_reserva_activa_para))

        val charge = HotelChargeEntity(
            bookingId = summary.booking.id,
            concept = concept.trim(),
            amount = amount,
            timestamp = System.currentTimeMillis(),
            isSynced = false
        )
        hotelDao.insertCharge(charge)
        syncManager.syncHotelChargeToCloud(charge)

        val amtFmt = CurrencyManager.format(amount, context)
        OperationResult(
            success = true,
            message = tr(com.gomezmart.app.R.string.c_consumo_cargado_a_hab, summary.room.number, charge.concept, amtFmt),
            undoAction = {
                withContext(Dispatchers.IO) {
                    hotelDao.deleteCharge(charge)
                    tr(com.gomezmart.app.R.string.c_consumo_eliminado_de_hab, charge.concept, summary.room.number)
                }
            }
        )
    }

    suspend fun markHotelRoomClean(
        context: Context,
        roomId: String? = null,
        roomNumber: String? = null
    ): OperationResult = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val hotelDao = db.hotelDao()
        val syncManager = SyncManager(context)

        val room = when {
            !roomId.isNullOrBlank() -> hotelDao.getRoomById(roomId)
            !roomNumber.isNullOrBlank() -> hotelDao.getRoomByNumber(roomNumber.trim())
            else -> null
        } ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_esa_habitacion))

        val oldStatus = room.status
        val oldLastCleaned = room.lastCleaned
        val newStatus = when (room.status) {
            "OCCUPIED" -> "OCCUPIED"
            "RESERVED" -> "RESERVED"
            else -> "FREE"
        }
        val updated = room.copy(
            status = newStatus,
            lastCleaned = System.currentTimeMillis(),
            isSynced = false
        )
        hotelDao.updateRoom(updated)
        syncManager.syncHotelRoomToCloud(updated)

        val label = when (newStatus) {
            "FREE" -> "lista y **Disponible**"
            "RESERVED" -> "**Limpia** (reservada)"
            else -> "**Limpia** (ocupada)"
        }
        OperationResult(
            success = true,
            message = tr(com.gomezmart.app.R.string.c_hab_marcada_como, room.number, label),
            undoAction = {
                withContext(Dispatchers.IO) {
                    val reverted = updated.copy(status = oldStatus, lastCleaned = oldLastCleaned, isSynced = false)
                    hotelDao.updateRoom(reverted)
                    syncManager.syncHotelRoomToCloud(reverted)
                    tr(com.gomezmart.app.R.string.c_hab_restaurada_a_su_estado_anterior, room.number)
                }
            }
        )
    }

    suspend fun resolveMaintenanceReport(
        context: Context,
        reportId: String
    ): OperationResult = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val hotelDao = db.hotelDao()
        val syncManager = SyncManager(context)

        val report = hotelDao.getAllMaintenanceReports().first().firstOrNull { it.id == reportId }
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_ese_reporte_de_averia))

        val updatedReport = report.copy(status = "FIXED", isSynced = false)
        hotelDao.updateMaintenanceReport(updatedReport)
        syncManager.syncHotelMaintenanceToCloud(updatedReport)

        val room = hotelDao.getRoomById(report.roomId)
        var revertedRoomOldStatus: String? = null
        if (room != null && room.status == "MAINTENANCE") {
            val remainingForRoom = hotelDao.getAllMaintenanceReports().first()
                .count { it.roomId == room.id && it.status == "PENDING" && it.id != report.id }
            if (remainingForRoom == 0) {
                revertedRoomOldStatus = room.status
                val updatedRoom = room.copy(status = "FREE", isSynced = false)
                hotelDao.updateRoom(updatedRoom)
                syncManager.syncHotelRoomToCloud(updatedRoom)
            }
        }

        val roomLabel = room?.let { "Hab. ${it.number}" } ?: "la habitación"
        OperationResult(
            success = true,
            message = "🔧 **Avería resuelta en $roomLabel:** ${report.description}." +
                if (revertedRoomOldStatus != null) " La habitación volvió a **Disponible**." else "",
            undoAction = {
                withContext(Dispatchers.IO) {
                    val back = updatedReport.copy(status = "PENDING", isSynced = false)
                    hotelDao.updateMaintenanceReport(back)
                    syncManager.syncHotelMaintenanceToCloud(back)
                    if (room != null && revertedRoomOldStatus != null) {
                        val backRoom = room.copy(status = revertedRoomOldStatus, isSynced = false)
                        hotelDao.updateRoom(backRoom)
                        syncManager.syncHotelRoomToCloud(backRoom)
                    }
                    tr(com.gomezmart.app.R.string.c_reporte_de_averia_vuelto_a_pendiente)
                }
            }
        )
    }

    suspend fun performQuickCheckIn(
        context: Context,
        roomId: String,
        guestName: String,
        guestDoc: String,
        guestPhone: String,
        nights: Int,
        deposit: Double
    ): OperationResult = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val hotelDao = db.hotelDao()
        val syncManager = SyncManager(context)

        val room = hotelDao.getRoomById(roomId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion_seleccionada))
        if (!HotelRoomMarketplaceReadiness.isRoomFree(room.status)) {
            return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_la_hab_ya_no_esta_disponible, room.number))
        }
        val cleanName = guestName.trim()
        if (cleanName.isBlank()) {
            return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_escribe_el_nombre_del_huesped_para))
        }

        val safeNights = nights.coerceAtLeast(1)
        val now = System.currentTimeMillis()
        val checkOutCal = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, safeNights)
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val totalAmount = room.baseRate * safeNights
        val safeDeposit = deposit.coerceAtLeast(0.0)
        if (PaymentGuard.exceedsPending(safeDeposit, totalAmount)) {
            return@withContext OperationResult(
                false,
                tr(com.gomezmart.app.R.string.c_el_adelanto_no_puede_ser_mayor, CurrencyManager.format(totalAmount, context))
            )
        }

        val booking = HotelBookingEntity(
            id = UUID.randomUUID().toString(),
            roomId = room.id,
            guestName = cleanName,
            guestDoc = guestDoc.trim(),
            guestPhone = guestPhone.trim(),
            checkInDate = now,
            checkOutDate = checkOutCal.timeInMillis,
            deposit = safeDeposit,
            initialNightsPaid = if (room.baseRate > 0 && safeDeposit >= room.baseRate) (safeDeposit / room.baseRate).toInt() else 0,
            totalAmount = totalAmount,
            status = "CHECKED_IN",
            timestamp = now,
            isSynced = false
        )
        hotelDao.insertBooking(booking)
        syncManager.syncHotelBookingToCloud(booking)

        var initPayment: HotelPaymentEntity? = null
        if (safeDeposit > 0.01) {
            val payment = HotelPaymentEntity(
                bookingId = booking.id,
                amount = safeDeposit,
                nightsPaid = booking.initialNightsPaid,
                timestamp = now,
                isSynced = false
            )
            hotelDao.insertPayment(payment)
            syncManager.syncHotelPaymentToCloud(payment)
            initPayment = payment
        }

        val oldStatus = room.status
        val updatedRoom = room.copy(status = "OCCUPIED", isSynced = false)
        hotelDao.updateRoom(updatedRoom)
        syncManager.syncHotelRoomToCloud(updatedRoom)

        val totalFmt = CurrencyManager.format(totalAmount, context)
        val depFmt = CurrencyManager.format(safeDeposit, context)
        val msg = "🔑 **Ingreso registrado en Hab. ${room.number}**\nHuésped: **$cleanName** · **$safeNights** ${if (safeNights == 1) "noche" else "noches"} ($totalFmt)" +
            if (safeDeposit > 0.01) " · Adelanto: **$depFmt**." else "."

        OperationResult(
            success = true,
            message = msg,
            phone = booking.guestPhone,
            undoAction = {
                withContext(Dispatchers.IO) {
                    initPayment?.let { hotelDao.deletePayment(it) }
                    hotelDao.deleteBooking(booking)
                    val restoredRoom = updatedRoom.copy(status = oldStatus, isSynced = false)
                    hotelDao.updateRoom(restoredRoom)
                    syncManager.syncHotelRoomToCloud(restoredRoom)
                    "↩️ Ingreso cancelado: **Hab. ${room.number}** vuelve a estar disponible."
                }
            }
        )
    }

    fun buildHotelReceiptText(
        context: Context,
        booking: HotelBookingEntity,
        charges: List<HotelChargeEntity>,
        payments: List<HotelPaymentEntity>
    ): String {
        val sb = StringBuilder()
        sb.append("🏨 *COMPROBANTE DE ESTANCIA*\n")
        sb.append("----------------------------\n")
        sb.append("*Huésped:* ${booking.guestName}\n")
        if (booking.guestDoc.isNotBlank()) sb.append("*Doc:* ${booking.guestDoc}\n")
        sb.append("----------------------------\n")
        sb.append("- Estancia: ${CurrencyManager.format(booking.totalAmount, context)}\n")
        charges.forEach {
            sb.append("- ${it.concept}: ${CurrencyManager.format(it.amount, context)}\n")
        }
        val total = booking.totalAmount + charges.sumOf { it.amount }
        val effectiveDeposit = if (payments.isEmpty()) booking.deposit else 0.0
        val totalPaid = payments.sumOf { it.amount } + effectiveDeposit
        val balance = (total - totalPaid).coerceAtLeast(0.0)
        sb.append("----------------------------\n")
        sb.append("*TOTAL:* ${CurrencyManager.format(total, context)}\n")
        sb.append("*PAGADO:* ${CurrencyManager.format(totalPaid, context)}\n")
        if (balance > 0.01) {
            sb.append("*PENDIENTE:* ${CurrencyManager.format(balance, context)}\n")
        }
        sb.append(tr(com.gomezmart.app.R.string.c_gracias_por_su_preferencia))
        return sb.toString()
    }

    // =========================================================================
    // PRODUCTS OPERATIONS
    // =========================================================================

    suspend fun performQuickSale(
        context: Context,
        productId: String,
        quantity: Int,
        paymentMethod: String = "EFECTIVO"
    ): OperationResult = withContext(Dispatchers.IO) {
        if (quantity <= 0) {
            return@withContext OperationResult(false, "La cantidad debe ser mayor a 0.")
        }
        val db = AppDatabase.getDatabase(context)
        val productDao = db.productDao()
        val saleDao = db.saleDao()
        val syncManager = SyncManager(context)

        val product = productDao.getProductById(productId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_ese_producto))
        if (product.stock < quantity) {
            return@withContext OperationResult(
                false,
                tr(com.gomezmart.app.R.string.c_stock_insuficiente_de_disponible, product.nombre, product.stock)
            )
        }

        val oldStock = product.stock
        val total = product.precioVenta * quantity
        val sale = SaleEntity(
            id = UUID.randomUUID().toString(),
            transactionId = UUID.randomUUID().toString(),
            productId = product.id,
            nombreProducto = product.nombre,
            categoria = product.categoria,
            cantidad = quantity,
            precioVenta = product.precioVenta,
            costoUnitario = product.precioCosto,
            total = total,
            paymentMethod = paymentMethod,
            timestamp = System.currentTimeMillis(),
            isSynced = false
        )
        // Venta y descuento de stock juntos; el stock se descuenta en la base, sin pisar el producto.
        db.runInTransaction {
            saleDao.insert(sale)
            productDao.adjustStock(product.id, -quantity)
        }
        syncManager.syncSaleToCloud(sale)

        val updatedProduct = productDao.getProductById(product.id) ?: product.copy(
            stock = (product.stock - quantity).coerceAtLeast(0),
            isSynced = false
        )
        syncManager.syncProductToCloud(updatedProduct)

        val totalFmt = CurrencyManager.format(total, context)
        OperationResult(
            success = true,
            message = tr(com.gomezmart.app.R.string.c_venta_registrada_stock_restante, quantity, product.nombre, totalFmt, paymentMethod, updatedProduct.stock),
            undoAction = {
                withContext(Dispatchers.IO) {
                    // Anulación lógica (isDeleted) para que también se borre en la nube; antes se
                    // borraba solo en el teléfono y la venta podía volver con la sincronización.
                    val voided = sale.copy(isDeleted = true, isSynced = false)
                    db.runInTransaction {
                        saleDao.update(voided)
                        productDao.adjustStock(product.id, quantity)
                    }
                    syncManager.syncSaleToCloud(voided)
                    val restored = productDao.getProductById(product.id)
                    restored?.let { syncManager.syncProductToCloud(it) }
                    tr(com.gomezmart.app.R.string.c_venta_anulada_y_stock_de_devuelto, product.nombre, restored?.stock ?: oldStock)
                }
            }
        )
    }

    suspend fun payDebtorBalance(
        context: Context,
        debtorId: String,
        amount: Double,
        concept: String = "Abono registrado con Nexi"
    ): OperationResult = withContext(Dispatchers.IO) {
        if (amount <= 0.0) {
            return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_el_monto_del_abono_debe_ser))
        }
        val db = AppDatabase.getDatabase(context)
        val debtorDao = db.debtorDao()
        val syncManager = SyncManager(context)

        val debtor = debtorDao.getDebtorById(debtorId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_a_ese_cliente_deudor))

        val oldDebt = debtor.deudaTotal
        val oldFechaCobro = debtor.fechaCobro
        if (PaymentGuard.exceedsPending(amount, oldDebt)) {
            return@withContext OperationResult(false, "⚠️ " + PaymentGuard.overpaymentMessage(context, oldDebt))
        }
        val appliedAmount = amount.coerceAtMost(oldDebt)
        val newDebt = (oldDebt - appliedAmount).coerceAtLeast(0.0)

        val detail = DebtDetailEntity(
            debtorId = debtor.id,
            concepto = concept,
            monto = -appliedAmount,
            fecha = System.currentTimeMillis(),
            isSynced = false
        )
        debtorDao.insertDebtDetail(detail)

        val updatedDebtor = debtor.copy(
            deudaTotal = newDebt,
            fechaCobro = if (newDebt <= 0.01) 0L else debtor.fechaCobro,
            ultimaActualizacion = System.currentTimeMillis(),
            isSynced = false
        )
        debtorDao.updateDebtor(updatedDebtor)
        syncManager.syncDebtorToCloud(updatedDebtor)

        val paidFmt = CurrencyManager.format(appliedAmount, context)
        val remFmt = CurrencyManager.format(newDebt, context)
        val msg = if (newDebt <= 0.01) {
            tr(com.gomezmart.app.R.string.c_deuda_liquidada_de_saldo_en_cero, debtor.nombre, paidFmt)
        } else {
            tr(com.gomezmart.app.R.string.c_abono_de_registrado_a_deuda_restante, paidFmt, debtor.nombre, remFmt)
        }

        OperationResult(
            success = true,
            message = msg,
            phone = debtor.telefono,
            undoAction = {
                withContext(Dispatchers.IO) {
                    debtorDao.deleteDebtDetailById(detail.id)
                    val restored = updatedDebtor.copy(
                        deudaTotal = oldDebt,
                        fechaCobro = oldFechaCobro,
                        isSynced = false
                    )
                    debtorDao.updateDebtor(restored)
                    syncManager.syncDebtorToCloud(restored)
                    "↩️ Abono revertido: **${debtor.nombre}** vuelve a deber **${CurrencyManager.format(oldDebt, context)}**."
                }
            }
        )
    }

    suspend fun restockProduct(
        context: Context,
        productId: String,
        addQuantity: Int
    ): OperationResult = withContext(Dispatchers.IO) {
        if (addQuantity <= 0) {
            return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_indica_cuantas_unidades_deseas_sumar_al))
        }
        val db = AppDatabase.getDatabase(context)
        val productDao = db.productDao()
        val syncManager = SyncManager(context)

        val product = productDao.getProductById(productId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_ese_producto))

        val oldStock = product.stock
        val newStock = oldStock + addQuantity
        val updated = product.copy(
            stock = newStock,
            timestamp = System.currentTimeMillis(),
            isSynced = false
        )
        productDao.update(updated)
        syncManager.syncProductToCloud(updated)

        OperationResult(
            success = true,
            message = tr(com.gomezmart.app.R.string.c_stock_actualizado_de_uds_ahora_tienes, product.nombre, addQuantity, newStock),
            undoAction = {
                withContext(Dispatchers.IO) {
                    val reverted = updated.copy(stock = oldStock, isSynced = false)
                    productDao.update(reverted)
                    syncManager.syncProductToCloud(reverted)
                    tr(com.gomezmart.app.R.string.c_stock_de_restaurado_a, product.nombre, oldStock)
                }
            }
        )
    }

    /**
     * Nexi registra un producto nuevo (mismo guardado que la pantalla de Inventario: producto,
     * movimiento y sincronización). La foto se agrega después desde la ficha.
     */
    suspend fun createProduct(
        context: Context,
        name: String,
        price: Double,
        cost: Double,
        stock: Int,
        category: String
    ): Pair<OperationResult, String?> = withContext(Dispatchers.IO) {
        val cleanName = name.trim().replace(Regex("\\s+"), " ")
        if (cleanName.length < 2) return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_dime_el_nombre_del_producto)) to null
        if (price <= 0.0) return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_dime_el_precio_de_venta_de, cleanName)) to null
        val db = AppDatabase.getDatabase(context)
        val dao = db.productDao()
        val existing = dao.allProducts.firstOrNull { !it.isDeleted && NexiNameMatcher.normalize(it.nombre) == NexiNameMatcher.normalize(cleanName) }
        if (existing != null) {
            return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_ya_tienes_en_el_inventario_stock, existing.nombre, existing.stock)) to null
        }
        val product = ProductEntity().apply {
            nombre = cleanName.replaceFirstChar { it.uppercase() }
            categoria = category.trim().ifBlank { "General" }
            precioVenta = price
            precioCosto = cost.coerceAtLeast(0.0)
            this.stock = stock.coerceAtLeast(0)
            timestamp = System.currentTimeMillis()
            isSynced = false
        }
        product.marketplaceEligible = ProductMarketplacePolicy.evaluateEntity(product).isPublishedInMarketplace
        dao.insert(product)
        val log = MovementLogEntity(
            type = "PRODUCT_CREATED",
            title = "Nuevo Producto",
            description = tr(com.gomezmart.app.R.string.c_registrado_por_nexi, product.categoria, product.nombre),
            value = "Stock: ${product.stock}",
            colorHex = "#8E44AD",
            iconRes = android.R.drawable.ic_menu_edit
        )
        db.movementLogDao().insert(log)
        val sm = SyncManager(context)
        sm.syncLogToCloud(log)
        sm.syncProductToCloud(product)
        sm.scheduleOfflineSync()
        OperationResult(
            success = true,
            message = tr(com.gomezmart.app.R.string.c_registre_precio_costo_stock_categoria, product.nombre, CurrencyManager.format(price, context), CurrencyManager.format(product.precioCosto, context), product.stock, product.categoria),
            undoAction = {
                withContext(Dispatchers.IO) {
                    val removed = product.copy(isDeleted = true, isSynced = false, timestamp = System.currentTimeMillis())
                    dao.update(removed)
                    sm.syncProductToCloud(removed)
                    tr(com.gomezmart.app.R.string.c_quite_del_inventario, product.nombre)
                }
            }
        ) to product.id
    }

    suspend fun markCommitmentPaid(
        context: Context,
        commitmentId: String
    ): OperationResult = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val dao = db.commitmentDao()
        val item = dao.getCommitmentById(commitmentId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_ese_compromiso))

        val updated = item.copy(isPaid = true, isSynced = false)
        dao.updateCommitment(updated)
        val amtFmt = CurrencyManager.format(item.amount, context)
        OperationResult(
            success = true,
            message = tr(com.gomezmart.app.R.string.c_compromiso_pagado, item.description, amtFmt),
            undoAction = {
                withContext(Dispatchers.IO) {
                    dao.updateCommitment(updated.copy(isPaid = false, isSynced = false))
                    "↩️ Compromiso **${item.description}** vuelto a pendiente."
                }
            }
        )
    }

    suspend fun getProductsCashSummary(context: Context): String = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val startOfDay = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val salesToday = db.saleDao().getSalesAmountFrom(startOfDay)
        val profitToday = db.saleDao().getProfitFrom(startOfDay)
        val expensesToday = try {
            db.expenseDao().getExpensesAmountFrom(startOfDay) ?: 0.0
        } catch (_: Exception) { 0.0 }
        val netCash = salesToday - expensesToday

        "📊 **Resumen de Caja Hoy**\n\n" +
            "• Ventas: **${CurrencyManager.format(salesToday, context)}**\n" +
            "• Utilidad est.: **${CurrencyManager.format(profitToday, context)}**\n" +
            "• Gastos: **${CurrencyManager.format(expensesToday, context)}**\n" +
            "• Balance neto: **${CurrencyManager.format(netCash, context)}**"
    }

    // =========================================================================
    // LOANS OPERATIONS
    // =========================================================================

    suspend fun collectLoanInstallment(
        context: Context,
        installmentId: String,
        amountToPay: Double,
        accountName: String = "Efectivo"
    ): OperationResult = withContext(Dispatchers.IO) {
        if (amountToPay <= 0.0) {
            return@withContext OperationResult(false, "El monto a cobrar debe ser mayor a 0.")
        }
        val db = AppDatabase.getDatabase(context)
        val loanDao = db.loanDao()
        val syncManager = SyncManager(context)

        val inst = loanDao.getInstallmentById(installmentId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_la_cuota_indicada))
        val loan = loanDao.getLoanById(inst.loanId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_el_prestamo_asociado))
        val client = loanDao.getClientById(loan.clientId)

        val oldAmountPaid = inst.amountPaid
        val oldInstStatus = inst.status
        val oldLoanStatus = loan.status

        val remaining = (inst.amount - inst.amountPaid).coerceAtLeast(0.0)
        if (PaymentGuard.exceedsPending(amountToPay, remaining)) {
            return@withContext OperationResult(false, "⚠️ " + PaymentGuard.overpaymentMessage(context, remaining))
        }
        val applied = amountToPay
        val newPaid = inst.amountPaid + applied
        val newStatus = if (newPaid + 0.01 >= inst.amount) "PAID" else "PARTIAL"

        val updatedInst = inst.copy(
            amountPaid = newPaid,
            status = newStatus,
            isSynced = false
        )
        loanDao.updateInstallment(updatedInst)

        val payment = LoanPaymentEntity(
            id = UUID.randomUUID().toString(),
            loanId = loan.id,
            installmentId = inst.id,
            amount = applied,
            montoAbonado = applied,
            type = 0,
            accountName = accountName,
            timestamp = System.currentTimeMillis(),
            isSynced = false
        )
        loanDao.insertPayment(payment)

        val allInstallments = loanDao.getInstallmentsByLoanSync(loan.id)
        val allPaid = allInstallments.isNotEmpty() && allInstallments.all { it.status == "PAID" }
        val now = System.currentTimeMillis()
        val hasOverdue = allInstallments.any { it.status != "PAID" && it.dueDate in 1 until now }
        val nextLoanStatus = when {
            allPaid -> "PAID"
            hasOverdue -> "OVERDUE"
            else -> "ACTIVE"
        }
        val updatedLoan = loan.copy(status = nextLoanStatus, isSynced = false)
        loanDao.updateLoan(updatedLoan)
        syncManager.syncLoanToCloud(updatedLoan)

        val clientName = client?.name ?: "Cliente"
        val paidFmt = CurrencyManager.format(applied, context)
        val remAfter = (inst.amount - newPaid).coerceAtLeast(0.0)
        val msg = if (newStatus == "PAID") {
            "💰 **Cuota #${inst.installmentNumber} cobrada ($paidFmt · $accountName)** de **$clientName**." +
                if (allPaid) "\n🎉 ¡Préstamo **100% pagado**!" else ""
        } else {
            tr(com.gomezmart.app.R.string.c_abono_parcial_de_en_cuota_de, paidFmt, accountName, inst.installmentNumber, clientName, CurrencyManager.format(remAfter, context))
        }

        OperationResult(
            success = true,
            message = msg,
            phone = client?.phone,
            undoAction = {
                withContext(Dispatchers.IO) {
                    loanDao.deletePayment(payment)
                    loanDao.updateInstallment(updatedInst.copy(amountPaid = oldAmountPaid, status = oldInstStatus, isSynced = false))
                    val revertedLoan = updatedLoan.copy(status = oldLoanStatus, isSynced = false)
                    loanDao.updateLoan(revertedLoan)
                    syncManager.syncLoanToCloud(revertedLoan)
                    tr(com.gomezmart.app.R.string.c_cobro_de_revertido_en_cuota_de, paidFmt, inst.installmentNumber, clientName)
                }
            }
        )
    }

    suspend fun postponeLoanInstallment(
        context: Context,
        installmentId: String,
        extraDays: Int
    ): OperationResult = withContext(Dispatchers.IO) {
        if (extraDays <= 0) {
            return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_indica_al_menos_1_dia_para))
        }
        val db = AppDatabase.getDatabase(context)
        val loanDao = db.loanDao()
        val syncManager = SyncManager(context)

        val inst = loanDao.getInstallmentById(installmentId)
            ?: return@withContext OperationResult(false, tr(com.gomezmart.app.R.string.c_no_encontre_esa_cuota))
        val loan = loanDao.getLoanById(inst.loanId)
        val client = loan?.let { loanDao.getClientById(it.clientId) }

        val oldDueDate = inst.dueDate
        val baseTime = max(oldDueDate, System.currentTimeMillis())
        val cal = Calendar.getInstance().apply {
            timeInMillis = baseTime
            add(Calendar.DAY_OF_YEAR, extraDays)
        }
        val newDueDate = cal.timeInMillis

        val updated = inst.copy(dueDate = newDueDate, isSynced = false)
        loanDao.updateInstallment(updated)
        loan?.let { syncManager.syncLoanToCloud(it) }

        val df = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
        val clientName = client?.name ?: "Cliente"
        OperationResult(
            success = true,
            message = tr(com.gomezmart.app.R.string.c_cuota_de_prorrogada_nueva_fecha, inst.installmentNumber, clientName, extraDays, if (extraDays == 1) "día" else "días", df.format(Date(newDueDate))),
            phone = client?.phone,
            undoAction = {
                withContext(Dispatchers.IO) {
                    loanDao.updateInstallment(updated.copy(dueDate = oldDueDate, isSynced = false))
                    loan?.let { syncManager.syncLoanToCloud(it) }
                    tr(com.gomezmart.app.R.string.c_prorroga_deshecha_en_cuota_de, inst.installmentNumber, clientName)
                }
            }
        )
    }

    suspend fun getLoansTodaySummary(context: Context): String = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val loanDao = db.loanDao()
        val now = System.currentTimeMillis()
        val endOfToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59); set(Calendar.MILLISECOND, 999)
        }.timeInMillis
        val startOfToday = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val loans = loanDao.getAllLoansOnce().filter { it.status == "ACTIVE" || it.status == "OVERDUE" }
        val activeLoanIds = loans.map { it.id }.toSet()
        val installments = loanDao.getAllInstallmentsOnce().filter { it.loanId in activeLoanIds && it.status != "PAID" }

        val overdue = installments.filter { it.dueDate in 1 until startOfToday }
        val dueToday = installments.filter { it.dueDate in startOfToday..endOfToday }
        val totalToCollect = installments.sumOf { (it.amount - it.amountPaid).coerceAtLeast(0.0) }
        val overdueSum = overdue.sumOf { (it.amount - it.amountPaid).coerceAtLeast(0.0) }
        val todaySum = dueToday.sumOf { (it.amount - it.amountPaid).coerceAtLeast(0.0) }

        "💵 **Resumen de Cartera**\n\n" +
            "• Préstamos activos: **${loans.size}**\n" +
            "• Saldo total por cobrar: **${CurrencyManager.format(totalToCollect, context)}**\n" +
            "• Cuotas vencidas: **${overdue.size}** (${CurrencyManager.format(overdueSum, context)})\n" +
            tr(com.gomezmart.app.R.string.c_cobros_de_hoy, dueToday.size, CurrencyManager.format(todaySum, context))
    }

    // =========================================================================
    // COMMUNICATION HELPERS
    // =========================================================================

    fun buildWhatsAppIntent(context: Context, phone: String?, message: String): Intent? {
        val clean = phone?.replace(" ", "")?.replace("-", "")?.trim().orEmpty()
        if (clean.isEmpty() || clean == "-") {
            return Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, message)
            }
        }
        val formatted = CurrencyManager.formatWhatsAppNumber(clean, context)
        val encoded = URLEncoder.encode(message, "UTF-8")
        return Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$formatted&text=$encoded"))
    }

    fun buildDialIntent(phone: String?): Intent? {
        val clean = phone?.trim().orEmpty()
        if (clean.isEmpty() || clean == "-") return null
        return Intent(Intent.ACTION_DIAL, Uri.parse("tel:$clean"))
    }
}
