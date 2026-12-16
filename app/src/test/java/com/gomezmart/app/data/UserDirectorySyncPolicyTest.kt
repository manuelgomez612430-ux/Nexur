package com.gomezmart.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDirectorySyncPolicyTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_800_000_000_000L

    @Test
    fun primeraVezOSinCursor_cargaCompleta() {
        assertTrue(UserDirectorySyncPolicy.needsFullRefresh(0L, 5L, now))
        assertTrue(UserDirectorySyncPolicy.needsFullRefresh(now - day, 0L, now))
    }

    @Test
    fun dentroDeLosSieteDias_noRecarga() {
        assertFalse(UserDirectorySyncPolicy.needsFullRefresh(now - 3 * day, now, now))
        assertFalse(UserDirectorySyncPolicy.needsFullRefresh(now - 7 * day, now, now))
    }

    @Test
    fun pasadosSieteDiasOrelojAtrasado_recarga() {
        assertTrue(UserDirectorySyncPolicy.needsFullRefresh(now - 7 * day - 1, now, now))
        assertTrue(UserDirectorySyncPolicy.needsFullRefresh(now + 60_000, now, now))
    }

    @Test
    fun deslizar_soloUnaVezCadaQuinceMinutos() {
        val min = 60_000L
        assertTrue(UserDirectorySyncPolicy.allowManualFullRefresh(0L, now))
        assertFalse(UserDirectorySyncPolicy.allowManualFullRefresh(now - 5 * min, now))
        assertTrue(UserDirectorySyncPolicy.allowManualFullRefresh(now - 15 * min, now))
        assertTrue(UserDirectorySyncPolicy.allowManualFullRefresh(now + min, now))
    }
}
