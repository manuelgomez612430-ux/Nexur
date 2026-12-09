package com.gomezmart.app.util

import android.content.pm.PackageManager
import com.google.mlkit.common.MlKitException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Paso 2: errores reales visibles (prueba gratis, cámara/escáner, deliverys). */
class FreeTrialVerificationTest {

    @Test
    fun respuestaCorrecta_noSeToca() =
        assertNull(AiCreditsApi.verificationFailureMessage(true, "", "cualquier cosa"))

    @Test
    fun otroErrorDelServidor_noSeDisfraza() =
        assertNull(AiCreditsApi.verificationFailureMessage(false, "RESOURCE_EXHAUSTED", "fallo"))

    @Test
    fun unauthenticatedConTokenValido_noSeDisfraza() =
        // Sin fallo de App Check el UNAUTHENTICATED es de sesión: se muestra el error normal.
        assertNull(AiCreditsApi.verificationFailureMessage(false, "UNAUTHENTICATED", null))

    @Test
    fun sinTokenDePlayIntegrity_explicaElMotivo() {
        val msg = AiCreditsApi.verificationFailureMessage(false, "UNAUTHENTICATED", "App attestation failed.")
        assertNotNull(msg)
        assertTrue(msg!!.contains("Play Store"))
    }

    @Test
    fun demasiadosIntentos_pideEsperar() =
        assertTrue(AiCreditsApi.verificationFailureMessage(false, "unauthenticated", "Too many attempts.")!!.contains("Espera"))

    @Test
    fun playDesactualizado_pideActualizar() =
        assertTrue(AiCreditsApi.verificationFailureMessage(false, "UNAUTHENTICATED", "-15: PLAY_SERVICES_VERSION_OUTDATED")!!
            .startsWith("Actualiza"))

    @Test
    fun sinRespuesta_esConexion() =
        assertTrue(AiCreditsApi.verificationFailureMessage(false, "UNAUTHENTICATED", "Sin respuesta de Play Integrity en 12000 ms")!!
            .contains("conexión"))
}

class ScannerFailureTest {

    @Test
    fun cancelado_sinAvisoNiRegistro() {
        val a = CodeScannerHelper.failureAction(MlKitException.CODE_SCANNER_CANCELLED)
        assertNull(a.userMessage)
        assertFalse(a.report)
    }

    @Test
    fun moduloFaltante_loPideYAvisa() {
        listOf(MlKitException.UNAVAILABLE, MlKitException.CODE_SCANNER_UNAVAILABLE).forEach {
            val a = CodeScannerHelper.failureAction(it)
            assertTrue(a.requestModule)
            assertNotNull(a.userMessage)
            assertFalse(a.report)
        }
    }

    @Test
    fun permisoDeCamaraDePlay_avisaSinRegistrar() {
        val a = CodeScannerHelper.failureAction(MlKitException.CODE_SCANNER_CAMERA_PERMISSION_NOT_GRANTED)
        assertTrue(a.userMessage!!.contains("permiso"))
        assertFalse(a.report)
    }

    @Test
    fun errorDesconocido_avisaYRegistra() {
        val a = CodeScannerHelper.failureAction(null)
        assertNotNull(a.userMessage)
        assertTrue(a.report)
    }
}

class CameraPermissionTest {
    @Test
    fun concedido() = assertTrue(CameraPermissionRules.isGranted(intArrayOf(PackageManager.PERMISSION_GRANTED)))

    @Test
    fun denegado() = assertFalse(CameraPermissionRules.isGranted(intArrayOf(PackageManager.PERMISSION_DENIED)))

    @Test
    fun dialogoCancelado() = assertFalse(CameraPermissionRules.isGranted(intArrayOf()))
}

class OrderErrorMessagesTest {

    @Test
    fun indiceEnConstruccion_noEsListaVacia() =
        assertTrue(OrderErrorMessages.loadFailure("FAILED_PRECONDITION").contains("preparando"))

    @Test
    fun sinPermiso_loDice() {
        assertTrue(OrderErrorMessages.loadFailure("PERMISSION_DENIED").contains("permiso"))
        assertTrue(OrderErrorMessages.updateFailure("PERMISSION_DENIED").contains("permiso"))
    }

    @Test
    fun noMuestraTextoTecnico() {
        listOf(null, "INTERNAL", "ABORTED").forEach {
            assertFalse(OrderErrorMessages.updateFailure(it).contains("Exception"))
            assertFalse(OrderErrorMessages.loadFailure(it).contains("Exception"))
        }
    }

    @Test
    fun redNoSeRegistra_restoSi() {
        assertFalse(OrderErrorMessages.shouldReport("UNAVAILABLE"))
        assertFalse(OrderErrorMessages.shouldReport("DEADLINE_EXCEEDED"))
        assertTrue(OrderErrorMessages.shouldReport("FAILED_PRECONDITION"))
        assertTrue(OrderErrorMessages.shouldReport("PERMISSION_DENIED"))
        assertTrue(OrderErrorMessages.shouldReport(null))
    }
}

/** Paso 1: saneamientos de chat y sesión. */
class ChatSanitizationRegressionTest {
    private val day = 24L * 60L * 60L * 1000L
    private val now = 1_800_000_000_000L

    @Test
    fun fallidoReciente_vuelveALaColaUnaVez() {
        assertTrue(ChatRelayManager.shouldRequeueFailed(now - day, now, alreadyRequeuedThisProcess = false))
        assertFalse(ChatRelayManager.shouldRequeueFailed(now - day, now, alreadyRequeuedThisProcess = true))
    }

    @Test
    fun fallidoAntiguo_noSeReenvia() =
        assertFalse(ChatRelayManager.shouldRequeueFailed(now - 4 * day, now, false))

    @Test
    fun sinHora_noSeReenvia() = assertFalse(ChatRelayManager.shouldRequeueFailed(0L, now, false))

    @Test
    fun completarLastMessageAt_soloCuandoFaltaYHayDatos() {
        assertTrue(ChatRelayManager.needsLastMessageAtBackfill(false, false, 2, now))
        assertFalse(ChatRelayManager.needsLastMessageAtBackfill(true, false, 2, now))
        assertFalse(ChatRelayManager.needsLastMessageAtBackfill(false, true, 2, now))
        assertFalse(ChatRelayManager.needsLastMessageAtBackfill(false, false, 1, now))
        assertFalse(ChatRelayManager.needsLastMessageAtBackfill(false, false, 2, 0L))
    }

    @Test
    fun cambioDeSesion() {
        assertTrue(ChatRelayManager.sessionChanged("a", null))   // cerrar sesión
        assertTrue(ChatRelayManager.sessionChanged(null, "a"))   // entrar
        assertTrue(ChatRelayManager.sessionChanged("a", "b"))    // cambiar de cuenta
        assertFalse(ChatRelayManager.sessionChanged("a", "a"))   // refresco de token
    }

    @Test
    fun motivoDesconocido_noDiceSinConexion() =
        assertFalse(ChatRelayManager.describeSendFailure(null).contains("Verifica tu conexión"))

    @Test
    fun clavesHeredadasConPunto_seDetectan() =
        assertEquals(listOf("lastReadAt.x"), ChatRelayManager.legacyFlatStatusKeys(listOf("lastReadAt", "lastReadAt.x")))
}
