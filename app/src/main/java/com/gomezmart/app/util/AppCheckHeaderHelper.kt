package com.gomezmart.app.util

import android.util.Log
import com.google.firebase.appcheck.FirebaseAppCheck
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

    /** Pide un token por adelantado (al arrancar) para que la primera llamada no espere. */
    fun prewarm() {
        try {
            FirebaseAppCheck.getInstance().setTokenAutoRefreshEnabled(true)
            FirebaseAppCheck.getInstance().getAppCheckToken(false)
                .addOnFailureListener { Log.w(TAG, "Prewarm App Check falló: ${it.message}") }
        } catch (e: Throwable) {
            Log.d(TAG, "Prewarm App Check no disponible: ${e.message}")
        }
    }

    suspend fun getTokenBestEffort(forceRefresh: Boolean = false, timeoutMs: Long = TIMEOUT_MS): String? {
        return try {
            withTimeoutOrNull(timeoutMs) {
                FirebaseAppCheck.getInstance().getAppCheckToken(forceRefresh).await()?.token
            }?.takeIf { it.isNotBlank() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Token App Check no disponible: ${e.message}")
            null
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
