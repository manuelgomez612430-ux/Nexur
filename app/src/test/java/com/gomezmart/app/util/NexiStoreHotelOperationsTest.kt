package com.gomezmart.app.util

import com.gomezmart.app.data.HotelBookingEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class NexiStoreHotelOperationsTest {

    private val day = 24L * 60 * 60 * 1000

    @Test
    fun `ticket items round trip and drop bad rows`() {
        val items = listOf("a" to 2, "b" to 1)
        assertEquals(items, NexiStoreOperations.decodeItems(NexiStoreOperations.encodeItems(items)))
        assertEquals(listOf("x" to 3), NexiStoreOperations.decodeItems("x|3;|2;y|0;z|abc"))
        assertTrue(NexiStoreOperations.decodeItems(null).isEmpty())
    }

    @Test
    fun `parse relative and explicit dates`() {
        val now = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 16, 10, 0) }.timeInMillis
        val tomorrow = NexiHotelOperations.parseDate("mañana", now)!!
        assertEquals(17, Calendar.getInstance().apply { timeInMillis = tomorrow }.get(Calendar.DAY_OF_MONTH))
        val explicit = Calendar.getInstance().apply { timeInMillis = NexiHotelOperations.parseDate("24/12/2026", now)!! }
        assertEquals(24, explicit.get(Calendar.DAY_OF_MONTH))
        assertEquals(Calendar.DECEMBER, explicit.get(Calendar.MONTH))
        // dd/MM ya pasado → próximo año
        val past = Calendar.getInstance().apply { timeInMillis = NexiHotelOperations.parseDate("05/01", now)!! }
        assertEquals(2027, past.get(Calendar.YEAR))
        assertNull(NexiHotelOperations.parseDate("32/13", now))
        assertNull(NexiHotelOperations.parseDate("algún día", now))
    }

    @Test
    fun `overlap ignores cancelled and other rooms`() {
        val start = 1_000L * day
        val bookings = listOf(
            HotelBookingEntity(roomId = "r1", checkInDate = start, checkOutDate = start + 2 * day, status = "CONFIRMED"),
            HotelBookingEntity(roomId = "r1", checkInDate = start + 5 * day, checkOutDate = start + 6 * day, status = "CANCELLED"),
            HotelBookingEntity(roomId = "r2", checkInDate = start, checkOutDate = start + 9 * day, status = "CHECKED_IN")
        )
        assertTrue(NexiHotelOperations.overlaps(bookings, "r1", start + day, start + 3 * day))
        assertFalse(NexiHotelOperations.overlaps(bookings, "r1", start + 2 * day, start + 4 * day)) // sale el día que llega
        assertFalse(NexiHotelOperations.overlaps(bookings, "r1", start + 5 * day, start + 6 * day))
        assertTrue(NexiHotelOperations.overlaps(bookings, "r2", start + 3 * day, start + 4 * day))
    }
}
