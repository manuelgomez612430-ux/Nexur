package com.gomezmart.app.accountswitch

import android.util.Log
import com.gomezmart.app.util.AiCreditsApi
import com.gomezmart.app.util.AppCheckHeaderHelper
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import com.gomezmart.app.util.tr

/**
 * Llamadas a las Cloud Functions de "Cambiar de cuenta" (accountSwitchRegister, accountSwitchToken,
 * accountSwitchRevoke) con el protocolo de funciones invocables ({"data": …} → {"result": …}).
 * La sesión es opcional: para cambiar desde la pantalla de inicio no hay sesión.
 */
internal object AccountSwitchApi {

    private const val TAG = "AccountSwitchApi"
    private const val BASE_URL = "https://us-central1-naxor-9d571.cloudfunctions.net/"

    data class Registered(val keyId: String, val secret: String)

    suspend fun register(deviceLabel: String, replaceKeyId: String?): Result<Registered> {
        val data = JSONObject().put("deviceLabel", deviceLabel)
        if (!replaceKeyId.isNullOrBlank()) data.put("replaceKeyId", replaceKeyId)
        val reply = call("accountSwitchRegister", data, withSession = true)
        if (!reply.ok) return Result.failure(AccountSwitchFailure(reply.code, reply.message))
        val keyId = reply.result?.optString("keyId").orEmpty()
        val secret = reply.result?.optString("secret").orEmpty()
        if (keyId.isBlank() || secret.isBlank()) {
            return Result.failure(AccountSwitchFailure("INTERNAL", tr(com.gomezmart.app.R.string.c_respuesta_incompleta_del_servidor)))
        }
        return Result.success(Registered(keyId, secret))
    }

    suspend fun customToken(keyId: String, secret: String): Result<String> {
        val reply = call(
            "accountSwitchToken",
            JSONObject().put("keyId", keyId).put("secret", secret),
            withSession = true
        )
        if (!reply.ok) return Result.failure(AccountSwitchFailure(reply.code, reply.message))
        val token = reply.result?.optString("token").orEmpty()
        return if (token.isBlank()) {
            Result.failure(AccountSwitchFailure("INTERNAL", tr(com.gomezmart.app.R.string.c_respuesta_incompleta_del_servidor)))
        } else {
            Result.success(token)
        }
    }

    suspend fun revoke(keyId: String, secret: String?) {
        val data = JSONObject().put("keyId", keyId)
        if (!secret.isNullOrBlank()) data.put("secret", secret)
        call("accountSwitchRevoke", data, withSession = true)
    }

    private suspend fun call(name: String, data: JSONObject, withSession: Boolean): AiCreditsApi.CallResult =
        withContext(Dispatchers.IO) {
            try {
                val user = if (withSession) FirebaseAuth.getInstance().currentUser else null
                val idToken = user?.takeIf { !it.isAnonymous }?.let {
                    runCatching { it.getIdToken(false).await()?.token }.getOrNull()
                }
                val conn = (URL(BASE_URL + name).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 15_000
                    readTimeout = 25_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                    if (!idToken.isNullOrBlank()) setRequestProperty("Authorization", "Bearer $idToken")
                }
                AppCheckHeaderHelper.attachHeader(conn)
                try {
                    conn.outputStream.use { it.write(JSONObject().put("data", data).toString().toByteArray(Charsets.UTF_8)) }
                    val code = conn.responseCode
                    val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                    val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                    AiCreditsApi.parseCallableReply(code, runCatching { JSONObject(raw) }.getOrNull())
                } finally {
                    conn.disconnect()
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Fallo llamando a $name: ${e.message}")
                AiCreditsApi.CallResult(false, code = "NETWORK", message = tr(com.gomezmart.app.R.string.c_sin_conexion_a_internet))
            }
        }
}

/** Error con el código estable del servidor (KEY_INVALID, ACCOUNT_GONE, NETWORK, …). */
class AccountSwitchFailure(val code: String, message: String) : Exception(message) {
    /** La llave ya no sirve: hay que iniciar sesión de nuevo en esa cuenta. */
    val needsLogin: Boolean
        get() = code in setOf("KEY_INVALID", "KEY_REVOKED", "KEY_EXPIRED", "ACCOUNT_GONE", "NOT_FOUND")
}
