package com.gomezmart.app.performance

import com.gomezmart.app.data.HotelBookingEntity
import com.gomezmart.app.data.HotelPaymentEntity
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.LoanEntity
import com.gomezmart.app.data.LoanInstallmentEntity
import com.gomezmart.app.data.LoanPaymentEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class HotelLoansPerformanceEngineTest {

    private val tz = TimeZone.getTimeZone("America/Lima")
    private val day = StorePerformanceEngine.DAY_MS
    private val start: Long = Calendar.getInstance(tz).apply { clear(); set(2026, Calendar.DECEMBER, 1, 0, 0) }.timeInMillis

    @Test
    fun hotelOccupancyAdrAndRevPar() {
        val rooms = listOf(HotelRoomEntity(id = "r1", number = "101"), HotelRoomEntity(id = "r2", number = "102"))
        // 10 días, 2 habitaciones = 20 noches disponibles. Se venden 5 noches por S/ 300.
        val b = HotelBookingEntity(id = "b1", roomId = "r1", guestName = "Ana", checkInDate = start + 12 * 3600_000L,
            checkOutDate = start + 5 * day + 12 * 3600_000L, totalAmount = 300.0, status = "CHECKED_OUT", timestamp = start)
        val p = HotelPaymentEntity(bookingId = "b1", amount = 300.0, timestamp = start + day)
        val to = start + 10 * day - 1
        val r = HotelPerformanceEngine.compute(listOf(p), listOf(b), rooms, emptyList(), emptyList(), emptyList(),
            start, to, start - 10 * day, start - 1, start + 20 * day, tz)
        assertEquals(5, r.current.nightsSold)
        assertEquals(25, r.current.occupancyPct)
        assertEquals(60.0, r.current.adr, 0.001)
        assertEquals(15.0, r.current.revPar, 0.001)
        assertEquals(1, r.current.stays)
    }

    @Test
    fun hotelPendienteIncluyeConsumos() {
        val rooms = listOf(HotelRoomEntity(id = "r1", number = "101"))
        // Estancia 300 + consumo 40, pagó 200 → debe 140 (antes salía 100, sin el consumo).
        val b = HotelBookingEntity(id = "b1", roomId = "r1", guestName = "Ana", checkInDate = start,
            checkOutDate = start + 3 * day, totalAmount = 300.0, deposit = 200.0, status = "CHECKED_IN", timestamp = start)
        val p = HotelPaymentEntity(bookingId = "b1", amount = 200.0, timestamp = start)
        val c = com.gomezmart.app.data.HotelChargeEntity(bookingId = "b1", concept = "Bebidas", amount = 40.0, timestamp = start + day)
        val r = HotelPerformanceEngine.compute(listOf(p), listOf(b), rooms, emptyList(), listOf(c), emptyList(),
            start, start + 10 * day - 1, start - 10 * day, start - 1, start + 2 * day, tz)
        assertEquals(140.0, r.pendingNow, 0.001)
        assertEquals(1, r.pendingGuests)
    }

    @Test
    fun loansInterestCollectionAndAging() {
        val now = start + 20 * day
        val loan = LoanEntity(id = "L1", clientId = "c1", amount = 100.0, totalToPay = 120.0, startDate = start)
        val insts = listOf(
            LoanInstallmentEntity(loanId = "L1", amount = 60.0, amountPaid = 60.0, dueDate = start + 5 * day, status = "PAID"),
            LoanInstallmentEntity(loanId = "L1", amount = 60.0, amountPaid = 0.0, dueDate = start + 10 * day, status = "PENDING")
        )
        val pays = listOf(LoanPaymentEntity(loanId = "L1", amount = 60.0, type = 0, timestamp = start + 5 * day))
        val r = LoansPerformanceEngine.compute(listOf(loan), insts, pays, emptyList(), emptyList(),
            start, now, start - 21 * day, start - 1, now, tz)
        assertEquals(10.0, r.current.interest, 0.001) // 60 × 20/120
        assertEquals(50, r.current.collectionPct)
        assertEquals(60.0, r.aging.d8to30, 0.001)
        assertEquals(50.0, r.capitalInStreet, 0.001)
        assertTrue(r.aging.moraPct > 99.0)
    }
}
