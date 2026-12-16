package com.gomezmart.app.util

import android.os.Looper
import android.util.Log
import com.google.android.gms.tasks.Tasks
import com.google.firebase.appcheck.FirebaseAppCheck
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection

/**
 * Obtiene un token de Firebase App Check de forma best-effort y con timeout corto
 * para adjuntarlo en la cabecera `X-Firebase-AppCheck` de las llamadas HTTP/Callable
 * hacia Cloud Functions, sin bloquear ni crashear en modo offline o pruebas JVM.
 */
object AppCheckHeaderHelper {

    private const val TAG = "AppCheckHeader"
    const val HEADER_NAME = "X-Firebase-AppCheck"
    private const val TIMEOUT_MS = 2500L
    // Play Integrity tarda varios segundos en emitir el PRIMER token tras instalar o abrir la app.
    // Con 2.5 s la llamada salía sin cabecera y las funciones con App Check estricto respondían
    // "Unauthenticated". Las funciones estrictas esperan hasta 12 s.
    const val STRICT_TIMEOUT_MS = 12_000L

    /** Motivo del último fallo al pedir el token (null si el último intento funcionó). */
    @Volatile var lastFailure: String? = null
        private set
    @Volatile private var failureReported = false

    private fun recordFailure(e: Throwable) {
        lastFailure = e.message ?: e.javaClass.simpleName
        Log.w(TAG, "Token App Check no disponible: ${e.message}")
        // Una vez por proceso a Crashlytics: dice si Play Integrity falla en ese teléfono y por qué
        // (Play Store desactualizado, app instalada fuera de Play, dispositivo sin integridad...).
        if (!failureReported) {
            failureReported = true
            ErrorReporter.report(TAG, e, "Play Integrity / App Check no emitió token")
        }
    }

    /** Pide un token por adelantado (al arrancar) para que la primera llamada no espere. */
    fun prewarm() {
        try {
            FirebaseAppCheck.getInstance().setTokenAutoRefreshEnabled(true)
            FirebaseAppCheck.getInstance().getAppCheckToken(false)
                .addOnSuccessListener { lastFailure = null }
                .addOnFailureListener { recordFailure(it) }
        } catch (e: Throwable) {
            Log.d(TAG, "Prewarm App Check no disponible: ${e.message}")
        }
    }

    suspend fun getTokenBestEffort(forceRefresh: Boolean = false, timeoutMs: Long = TIMEOUT_MS): String? {
        return try {
            val token = withTimeoutOrNull(timeoutMs) {
                FirebaseAppCheck.getInstance().getAppCheckToken(forceRefresh).await()?.token
            }?.takeIf { it.isNotBlank() }
            if (token == null) lastFailure = lastFailure ?: tr(com.gomezmart.app.R.string.c_sin_respuesta_de_play_integrity_en, timeoutMs)
            else lastFailure = null
            token
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            recordFailure(e)
            null
        }
    }

    /**
     * Igual que [attachHeader] para código que no es `suspend` y ya corre fuera del hilo principal
     * (por ejemplo AppLocationEngine). En el hilo principal no espera ni adjunta nada.
     */
    fun attachHeaderBlocking(connection: HttpURLConnection, timeoutMs: Long = TIMEOUT_MS) {
        try {
            if (Looper.myLooper() == Looper.getMainLooper()) return
            val token = Tasks.await(
                FirebaseAppCheck.getInstance().getAppCheckToken(false),
                timeoutMs,
                TimeUnit.MILLISECONDS
            )?.token
            if (!token.isNullOrBlank()) {
                connection.setRequestProperty(HEADER_NAME, token)
                lastFailure = null
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Throwable) {
            Log.d(TAG, "Token App Check no adjuntado: ${e.message}")
        }
    }

    suspend fun attachHeader(
        connection: HttpURLConnection,
        forceRefresh: Boolean = false,
        timeoutMs: Long = TIMEOUT_MS
    ) {
        val token = getTokenBestEffort(forceRefresh, timeoutMs)
        if (!token.isNullOrBlank()) {
            connection.setRequestProperty(HEADER_NAME, token)
        }
    }
}
