package com.gomezmart.app

import com.gomezmart.app.util.NexiHotelBrain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class NexiHotelBrainTest {

    @Test
    fun testNormalizeSpanishNumbers() {
        val test1 = NexiHotelBrain.normalizeSpanishNumbers("Quiero alquilar la habitación dos")
        assertEquals("quiero alquilar la habitacion 2", test1)

        val test2 = NexiHotelBrain.normalizeSpanishNumbers("alquilar la dos")
        assertEquals("alquilar la 2", test2)

        val test3 = NexiHotelBrain.normalizeSpanishNumbers("hospedar en la ciento dos")
        assertEquals("hospedar en la 102", test3)

        val test4 = NexiHotelBrain.normalizeSpanishNumbers("dar la tres")
        assertEquals("dar la 3", test4)
    }

    @Test
    fun testHostingIntentDetection() {
        val queries = listOf(
            "Quiero alquilar la habitacion 2",
            "Quiero alquilar la habitación dos",
            "alquilar la 2",
            "hospedar en la dos",
            "vamos a hospedar a alguien en la habitacion",
            "dar la habitacion 2",
            "ocupar la dos"
        )

        for (raw in queries) {
            val normalized = NexiHotelBrain.normalizeSpanishNumbers(raw.trim())
            val q = normalized.lowercase(Locale.ROOT)
            val isHostingIntent = q.contains("alquilar") || q.contains("alquiler") || q.contains("alquilo") ||
                    q.contains("alquila") || q.contains("alquíla") || q.contains("hospeda") || q.contains("hospedar") ||
                    q.contains("hospedaje") || q.contains("hospedo") || q.contains("alojar") || q.contains("alojamiento") ||
                    q.contains("aloja") || q.contains("alojo") || q.contains("ocupar") || q.contains("ocupa") ||
                    q.contains("ocupo") || q.contains("ingresar") || q.contains("ingreso") || q.contains("entrada") ||
                    q.contains("dar habitacion") || q.contains("dar habitación") || q.contains("dar la ") ||
                    q.contains("dar el ") || q.contains("dar cuarto") || q.contains("asignar") || q.contains("meter a") ||
                    q.contains("pasar a") || q.contains("quedarse") || q.contains("tomar habitacion") ||
                    q.contains("tomar habitación") || q.contains("quiero la habitacion") || q.contains("quiero la habitación") ||
                    q.contains("quiero habitacion") || q.contains("quiero habitación") || q.contains("quiero la ") ||
                    q.contains("dame la ") || q.contains("checkin") || q.contains("check-in") || q.contains("check in")

            assertTrue("Expected hosting intent for: $raw (normalized: $normalized)", isHostingIntent)
        }
    }

    @Test
    fun testRoomExtractionFromHostingQuery() {
        val raw = "Quiero alquilar la habitación dos"
        val normalized = NexiHotelBrain.normalizeSpanishNumbers(raw.trim())
        val q = normalized.lowercase(Locale.ROOT)

        val specificRoomMatch = Regex("(?:(?:habitación|habitacion|hab|cuarto|la|el|en la|en el|en|número|numero)\\s+)?(\\d{1,4}[a-zA-Z]?)\\b").find(q)
        val roomNumber = specificRoomMatch?.groupValues?.get(1)

        assertEquals("2", roomNumber)
    }
}
