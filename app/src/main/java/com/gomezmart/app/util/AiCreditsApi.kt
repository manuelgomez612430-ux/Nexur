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
            IllegalStateException("Play Integrity sin token: ${reason ?: "desconocido"}"),
            "$function rechazada por verificación del teléfono"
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
                "Demasiados intentos de verificación en este teléfono. Espera unos minutos y vuelve a intentarlo."
            r.contains("-14") || r.contains("-15") || r.contains("outdated") || r.contains("-2") && r.contains("play store") ->
                "Actualiza Google Play Store y Servicios de Google Play y vuelve a intentarlo."
            r.contains("-3") || r.contains("network") || r.contains("sin respuesta") ->
                "No se pudo verificar el teléfono con Google Play (conexión lenta). Inténtalo de nuevo."
            else ->
                "Este teléfono no pasó la verificación de seguridad de Google Play. Actualiza Google Play " +
                    "Store y Servicios de Google Play, y usa la app instalada desde Play Store."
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
            .ifEmpty { "No se pudo conectar con el servidor (código $httpCode)." }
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
            ?: return@withContext CallResult(false, code = "UNAUTHENTICATED", message = "Inicia sesión.")
        try {
            val token = user.getIdToken(false).await()?.token
                ?: return@withContext CallResult(false, code = "UNAUTHENTICATED", message = "Inicia sesión.")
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
            CallResult(false, code = "NETWORK", message = "Sin conexión. Lo intentaremos de nuevo más tarde.")
        }
    }
}
