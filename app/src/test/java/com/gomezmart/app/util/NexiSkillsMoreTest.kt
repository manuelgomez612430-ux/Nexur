package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class NexiSkillsMoreTest {

    // Miércoles 16 de diciembre de 2026, 10:00
    private fun now() = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 16, 10, 0, 0); set(Calendar.MILLISECOND, 0) }
    private fun p(s: String) = NexiSkillsMore.parse(NexiNameMatcher.normalize(s), now())
    private fun at(spec: String?) = Calendar.getInstance().apply { timeInMillis = spec!!.split(":")[1].toLong() }

    @Test
    fun copiaYVacaciones() {
        assertEquals("backup:now", p("haz una copia de seguridad"))
        assertEquals("backup:status", p("¿cuándo fue mi última copia?"))
        assertEquals("vacation:on:7", p("me voy de vacaciones una semana"))
        assertEquals("vacation:on:3", p("pon la tienda en vacaciones por 3 dias"))
        assertEquals("vacation:off", p("reabre la tienda"))
    }

    @Test
    fun recordatorios() {
        val luz = p("recuérdame pagar la luz el 5")
        assertTrue(luz!!.endsWith(":pagar la luz"))
        assertEquals(5, at(luz).get(Calendar.DAY_OF_MONTH)); assertEquals(Calendar.JANUARY, at(luz).get(Calendar.MONTH)); assertEquals(9, at(luz).get(Calendar.HOUR_OF_DAY))
        val prov = p("mañana a las 3 recuérdame llamar al proveedor")
        assertEquals(17, at(prov).get(Calendar.DAY_OF_MONTH)); assertEquals(15, at(prov).get(Calendar.HOUR_OF_DAY))
        assertTrue(prov!!.endsWith(":llamar al proveedor"))
        assertEquals(now().timeInMillis + 2 * 3_600_000, at(p("avisame en 2 horas de sacar el pan")).timeInMillis)
        assertEquals(Calendar.FRIDAY, at(p("recuerdame el viernes cobrarle a juan")).get(Calendar.DAY_OF_WEEK))
        assertNull(p("recuerdame cerrar la caja"))
    }

    @Test
    fun mercadoPermisosYNegocio() {
        assertEquals("market:hide:cinturon bufalo", p("oculta el cinturón búfalo del Mercado"))
        assertEquals("perm:deny:cash:que ana no pueda ver la caja", p("que Ana no pueda ver la caja"))
        assertEquals("perm:allow:expenses:dale permiso a luis para los gastos", p("dale permiso a Luis para los gastos"))
        assertEquals("biz:phone:987654321", p("cambia el teléfono del negocio a 987 654 321"))
        assertEquals("biz:hours:08:00-20:00", p("mi horario es de 8 a 8"))
        assertEquals("biz:hours:07:00-22:00", p("abro a las 7 y cierro a las 10 de la noche"))
        assertEquals("howto:receipt", p("¿cómo emito una boleta?"))
        assertEquals("howto:expense", p("como anoto un gasto"))
        assertEquals("howto:debt", p("como fio a un cliente"))
        assertEquals("howto:orders", p("como atiendo los pedidos"))
        assertEquals("howto:team", p("como invito a alguien a mi equipo"))
        assertNull(p("como voy hoy"))
        assertNull(p("como me fue esta semana"))
        assertNull(p("cuanto vendi hoy"))
        assertNull(p("cierra la caja"))
    }
}
