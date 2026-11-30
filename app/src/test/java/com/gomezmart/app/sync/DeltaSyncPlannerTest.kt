package com.gomezmart.app.sync

import com.gomezmart.app.sync.DeltaSyncPlanner.Mode
import org.junit.Assert.assertEquals
import org.junit.Test

class DeltaSyncPlannerTest {

    private val now = 1_800_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun banderaApagada_siempreCargaCompleta() {
        assertEquals(Mode.FULL, DeltaSyncPlanner.modeFor(enabled = false, cursorMs = now, lastFullMs = now, nowMs = now))
    }

    @Test
    fun sinCursorOSinCargaCompleta_cargaCompleta() {
        assertEquals(Mode.FULL, DeltaSyncPlanner.modeFor(true, cursorMs = 0L, lastFullMs = now, nowMs = now))
        assertEquals(Mode.FULL, DeltaSyncPlanner.modeFor(true, cursorMs = now, lastFullMs = 0L, nowMs = now))
    }

    @Test
    fun cargaCompletaReciente_soloCambios() {
        assertEquals(Mode.DELTA, DeltaSyncPlanner.modeFor(true, cursorMs = now - day, lastFullMs = now - 3 * day, nowMs = now))
        // Colección ya cargada pero sin documentos sellados (marcador).
        assertEquals(Mode.DELTA, DeltaSyncPlanner.modeFor(true, cursorMs = 1L, lastFullMs = now - day, nowMs = now))
    }

    @Test
    fun cargaCompletaVieja_oRelojHaciaAtras_cargaCompleta() {
        assertEquals(Mode.FULL, DeltaSyncPlanner.modeFor(true, cursorMs = now, lastFullMs = now - 26 * day, nowMs = now))
        assertEquals(Mode.FULL, DeltaSyncPlanner.modeFor(true, cursorMs = now, lastFullMs = now + day, nowMs = now))
    }

    @Test
    fun consultaConMargen_yNuncaNegativa() {
        assertEquals(now - DeltaSyncPlanner.CURSOR_OVERLAP_MS, DeltaSyncPlanner.querySinceMs(now))
        assertEquals(0L, DeltaSyncPlanner.querySinceMs(1L))
    }

    @Test
    fun cursorSoloAvanza_yQuedaMarcado() {
        assertEquals(500L, DeltaSyncPlanner.advancedCursor(500L, 100L))
        assertEquals(900L, DeltaSyncPlanner.advancedCursor(500L, 900L))
        assertEquals(DeltaSyncPlanner.INITIALIZED_MARKER_MS, DeltaSyncPlanner.advancedCursor(0L, 0L))
    }

    @Test
    fun cursorInicialDeBorrados_esElMenorDeLasColecciones() {
        assertEquals(300L, DeltaSyncPlanner.initialDeletionCursor(listOf(900L, 300L, 0L, 700L)))
        assertEquals(0L, DeltaSyncPlanner.initialDeletionCursor(listOf(0L)))
        assertEquals(0L, DeltaSyncPlanner.initialDeletionCursor(emptyList()))
    }
}
