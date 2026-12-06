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

    suspend fun getTokenBestEffort(forceRefresh: Boolean = false): String? {
        return try {
            withTimeoutOrNull(TIMEOUT_MS) {
                FirebaseAppCheck.getInstance().getAppCheckToken(forceRefresh).await()?.token
            }?.takeIf { it.isNotBlank() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.d(TAG, "Token App Check no disponible: ${e.message}")
            null
        }
    }

    suspend fun attachHeader(connection: HttpURLConnection, forceRefresh: Boolean = false) {
        val token = getTokenBestEffort(forceRefresh)
        if (!token.isNullOrBlank()) {
            connection.setRequestProperty(HEADER_NAME, token)
        }
    }
}
