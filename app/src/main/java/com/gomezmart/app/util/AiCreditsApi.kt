package com.gomezmart.app.util

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Llamadas a las Cloud Functions de créditos IA (`redeemAiCreditPurchase`, `syncAiPlanCredits`)
 * usando el protocolo de funciones invocables por HTTPS ({"data": …} → {"result": …}), sin
 * añadir la librería de Firebase Functions.
 */
object AiCreditsApi {

    private const val TAG = "AiCreditsApi"
    private const val BASE_URL = "https://us-central1-naxor-9d571.cloudfunctions.net/"

    /** Resultado de una llamada: `code` es el código estable del servidor (p. ej. PLAY_API_NOT_CONFIGURED). */
    @Volatile private var verificationFailureReported = false

    private fun reportVerificationFailureOnce(function: String, reason: String?) {
        if (verificationFailureReported) return
        verificationFailureReported = true
        ErrorReporter.report(
            "AiCredits",
            IllegalStateException(tr(com.gomezmart.app.R.string.c_play_integrity_sin_token, reason ?: "desconocido")),
            tr(com.gomezmart.app.R.string.c_rechazada_por_verificacion_del_telefono, function)
        )
    }

    /**
     * Mensaje para el usuario cuando, con sesión válida, la función rechaza por falta del sello de
     * Google Play Integrity. null = no es ese caso (se muestra el error normal del servidor). Puro.
     */
    fun verificationFailureMessage(ok: Boolean, code: String, appCheckFailure: String?): String? {
        if (ok || !code.equals("UNAUTHENTICATED", ignoreCase = true) || appCheckFailure == null) return null
        val r = appCheckFailure.lowercase()
        return when {
            r.contains("too many") || r.contains("throttl") ->
                tr(com.gomezmart.app.R.string.c_demasiados_intentos_de_verificacion_en_e)
            r.contains("-14") || r.contains("-15") || r.contains("outdated") || r.contains("-2") && r.contains("play store") ->
                tr(com.gomezmart.app.R.string.c_actualiza_google_play_store_y_servicios)
            r.contains("-3") || r.contains("network") || r.contains("sin respuesta") ->
                tr(com.gomezmart.app.R.string.c_no_se_pudo_verificar_el_telefono)
            else ->
                tr(com.gomezmart.app.R.string.c_este_telefono_no_paso_la_verificacion) +
                    tr(com.gomezmart.app.R.string.c_store_y_servicios_de_google_play)
        }
    }

    data class CallResult(
        val ok: Boolean,
        val result: JSONObject? = null,
        val code: String = "",
        val message: String = ""
    )

    /** sha256(uid) en hex: id de cuenta ofuscado que Play guarda en cada compra. */
    fun obfuscatedAccountId(uid: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(uid.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** Interpreta la respuesta de una función invocable (pura, testeable en JVM con org.json de Android). */
    internal fun parseCallableReply(httpCode: Int, body: JSONObject?): CallResult {
        if (httpCode in 200..299 && body?.has("result") == true) {
            return CallResult(ok = true, result = body.optJSONObject("result") ?: JSONObject())
        }
        val error = body?.optJSONObject("error")
        val details = error?.optJSONObject("details")
        val code = details?.optString("code").orEmpty().ifEmpty { error?.optString("status").orEmpty() }
        val message = error?.optString("message").orEmpty()
            .ifEmpty { tr(com.gomezmart.app.R.string.c_no_se_pudo_conectar_con_el_2, httpCode) }
        return CallResult(ok = false, code = code, message = message)
    }

    suspend fun redeemPurchase(purchaseToken: String, productId: String): CallResult =
        call("redeemAiCreditPurchase", JSONObject().put("purchaseToken", purchaseToken).put("productId", productId))

    suspend fun syncPlanCredits(subscriptionToken: String?): CallResult =
        call(
            "syncAiPlanCredits",
            JSONObject().apply { if (!subscriptionToken.isNullOrBlank()) put("purchaseToken", subscriptionToken) }
        )

    /** Prueba gratuita del Estudio IA (3 créditos, una vez por cuenta; el servidor decide). */
    suspend fun claimFreeTrial(): CallResult = call("claimAiFreeTrial", JSONObject())

    /** Pide al servidor el claim `role: authenticated` para usar Supabase Storage con identidad. */
    suspend fun ensureStorageIdentity(): CallResult = call("ensureSupabaseRoleClaim", JSONObject())

    /** Llama a cualquier función invocable con el token de la sesión (también la usa el equipo). */
    internal suspend fun call(name: String, data: JSONObject): CallResult = withContext(Dispatchers.IO) {
        val first = callOnce(name, data, forceAppCheck = false)
        // Un "Unauthenticated" con sesión válida casi siempre es el token de App Check ausente o
        // vencido: se reintenta una vez forzando un token nuevo.
        if (!first.ok && first.code.equals("UNAUTHENTICATED", ignoreCase = true) &&
            FirebaseAuth.getInstance().currentUser != null
        ) {
            val second = callOnce(name, data, forceAppCheck = true)
            val reason = AppCheckHeaderHelper.lastFailure
            val advice = verificationFailureMessage(second.ok, second.code, reason)
            if (advice != null) {
                // La sesión es válida pero este teléfono no consiguió el sello de Google Play Integrity.
                reportVerificationFailureOnce(name, reason)
                return@withContext second.copy(message = advice)
            }
            return@withContext second
        }
        first
    }

    private suspend fun callOnce(name: String, data: JSONObject, forceAppCheck: Boolean): CallResult = withContext(Dispatchers.IO) {
        val user = FirebaseAuth.getInstance().currentUser
            ?: return@withContext CallResult(false, code = "UNAUTHENTICATED", message = tr(com.gomezmart.app.R.string.c_inicia_sesion_2))
        try {
            val token = user.getIdToken(false).await()?.token
                ?: return@withContext CallResult(false, code = "UNAUTHENTICATED", message = tr(com.gomezmart.app.R.string.c_inicia_sesion_2))
            val conn = (URL(BASE_URL + name).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 15_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Authorization", "Bearer $token")
            }
            AppCheckHeaderHelper.attachHeader(conn, forceAppCheck, AppCheckHeaderHelper.STRICT_TIMEOUT_MS)
            try {
                conn.outputStream.use { it.write(JSONObject().put("data", data).toString().toByteArray(Charsets.UTF_8)) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                parseCallableReply(code, runCatching { JSONObject(raw) }.getOrNull())
            } finally {
                conn.disconnect()
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Fallo llamando a $name: ${e.message}")
            CallResult(false, code = "NETWORK", message = tr(com.gomezmart.app.R.string.c_sin_conexion_lo_intentaremos_de_nuevo))
        }
    }
}
