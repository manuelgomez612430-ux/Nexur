package com.gomezmart.feature_hotel.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class DniOcrParserTest {

    private val today: Calendar = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 3) }

    @Test
    fun reversoConMrz_leeTodosLosDatos() {
        val text = """
            I<PER45678912<5<<<<<<<<<<<<<<<
            9003157M3105201PER<<<<<<<<<<<6
            QUISPE<MAMANI<<ROSA<ELENA<<<<<
        """.trimIndent()
        val r = DniOcrParser.parse(text, today)
        assertEquals("45678912", r.dni)
        assertEquals("QUISPE MAMANI", r.surnames)
        assertEquals("ROSA ELENA", r.givenNames)
        assertEquals("M", r.sex)
        assertEquals("1990-03-15", r.birthDate)
        assertEquals(36, r.age)
        assertTrue(r.fromMrz)
    }

    @Test
    fun mrzConEspaciosYLetraOEnFecha() {
        val text = "I<PER 12345678 <1<<<<<<<<<<<<<<<\n85O7O9OF3001011PER<<<<<<<<<<<2\nLOPEZ<<ANA<<<<<<<<<<<<<<<<<<<<"
        val r = DniOcrParser.parse(text, today)
        assertEquals("12345678", r.dni)
        assertEquals("F", r.sex)
        assertEquals("1985-07-09", r.birthDate)
        assertEquals(41, r.age)
        assertEquals("LOPEZ", r.surnames)
        assertEquals("ANA", r.givenNames)
    }

    @Test
    fun anversoConEtiquetas() {
        val text = """
            REPÚBLICA DEL PERÚ
            DOCUMENTO NACIONAL DE IDENTIDAD
            DNI 70123456 - 3
            Primer Apellido
            GARCIA
            Segundo Apellido
            TORRES
            Pre Nombres
            JUAN CARLOS
            Fecha de Nacimiento
            25 12 2001
            Sexo
            M
            Fecha de Emisión
            10 05 2020
            Fecha de Caducidad
            10 05 2028
        """.trimIndent()
        val r = DniOcrParser.parse(text, today)
        assertEquals("70123456", r.dni)
        assertEquals("GARCIA TORRES", r.surnames)
        assertEquals("JUAN CARLOS", r.givenNames)
        assertEquals("M", r.sex)
        assertEquals("2001-12-25", r.birthDate)
        assertEquals(24, r.age)
    }

    @Test
    fun textoSinDatos() {
        val r = DniOcrParser.parse("hola mundo", today)
        assertNull(r.dni)
        assertNull(r.birthDate)
    }

    @Test
    fun procedenciasMasUsadasPrimero() {
        val list = GuestOriginCatalog.buildOrderedList(mapOf("cusco" to 5, "Trujillo" to 2))
        assertEquals("Cusco, Perú", list[0])
        assertEquals("Trujillo", list[1])
        assertEquals(1, list.count { it == "Cusco, Perú" })
    }
}
