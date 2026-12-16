package com.gomezmart.app.util

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.text.Normalizer
import java.util.Locale

/**
 * Cliente de Gobernanza de Identidad Canónica (Canonical Identity & Directory Governance).
 *
 * Responsabilidades:
 * 1. Normalización determinista de teléfono a E.164 y validación de handles `@username`.
 * 2. Invocación autenticada a las Cloud Functions v2 HTTPS Callable (`claimUserIdentity`, `deleteMyAccount`)
 *    usando el protocolo oficial de Firebase Functions (`{"data": ...}` + `Authorization: Bearer <idToken>`).
 */
object IdentityGovernanceClient {

    private const val TAG = "IdentityGovernance"
    private const val FUNCTIONS_BASE_URL = "https://us-central1-naxor-9d571.cloudfunctions.net"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000

    private val USERNAME_REGEX = Regex("^[a-z0-9][a-z0-9._]{1,28}[a-z0-9]$")
    private val COMBINING_DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")

    sealed class ClaimIdentityOutcome {
        data class Success(
            val username: String,
            val phoneE164: String,
            val emailNormalized: String
        ) : ClaimIdentityOutcome()

        data class AlreadyExists(val message: String) : ClaimIdentityOutcome()
        data class InvalidArgument(val message: String) : ClaimIdentityOutcome()
        data class TransientError(val message: String) : ClaimIdentityOutcome()
    }

    data class AuthorizedUserContact(
        val authorized: Boolean = false,
        val contactType: String = "PRIVATE", // BUSINESS | FRIEND | BUSINESS_AND_FRIEND | SELF | PRIVATE
        val businessType: String = "",
        val businessName: String = "",
        val businessPhone: String = "",
        val businessAddress: String = "",
        val personalEmail: String = "",
        val personalPhone: String = "",
        val isFriend: Boolean = false
    )

    private val EMAIL_PROVIDER_TOKENS = listOf(
        "gmail", "hotmail", "outlook", "yahoo", "icloud", "live", "proton", "correo"
    )
    private val LONG_DIGIT_RUN = Regex("\\d{4,}")

    /**
     * Determina si un `@username` es un alias público seguro para mostrarse en el perfil (Opción A).
     * Oculta automáticamente handles vacíos, con `@`, autogenerados (`nexur.`, `u.`, `user.`),
     * con trazas de correo electrónico o bloques largos de dígitos típicos de correos personales.
     */
    /**
     * Privacidad: el @usuario puede venir del correo, así que solo se muestra (o se usa para buscar)
     * entre amigos, o a uno mismo. Un no amigo puede escribir como solicitud de mensaje, pero no lo ve.
     * Devuelve el handle sin "@" o null si no corresponde mostrarlo.
     */
    fun visibleHandleFor(
        rawHandle: String?,
        displayName: String?,
        isFriend: Boolean,
        isSelf: Boolean = false
    ): String? {
        if (!isFriend && !isSelf) return null
        if (!isSafePublicHandle(rawHandle, displayName)) return null
        return rawHandle?.trim()?.removePrefix("@")?.takeIf { it.isNotBlank() }
    }

    fun isSafePublicHandle(rawHandle: String?, displayName: String? = null): Boolean {
        val clean = rawHandle?.trim()?.lowercase(Locale.ROOT)?.removePrefix("@").orEmpty()
        if (!isValidUsername(clean)) return false
        if (clean.contains("@")) return false
        if (clean.startsWith("nexur.") || clean.startsWith("user.") || clean.startsWith("u.")) return false
        if (EMAIL_PROVIDER_TOKENS.any { clean.contains(it) }) return false
        if (LONG_DIGIT_RUN.containsMatchIn(clean)) return false

        // Si tenemos nombre público y el handle tiene separadores o dígitos pero cero coincidencia con el nombre,
        // probablemente fue auto-derivado del prefijo de un correo distinto al nombre visible.
        val cleanName = displayName?.trim().orEmpty()
        if (cleanName.length >= 3) {
            val nameTokens = normalizeSlugSource(cleanName)
                .split(".")
                .filter { it.length >= 3 }
            if (nameTokens.isNotEmpty()) {
                val handleCompact = clean.replace(".", "").replace("_", "")
                val matchesName = nameTokens.any { token ->
                    handleCompact.contains(token) || token.contains(handleCompact.take(4))
                }
                val looksLikeEmailLocal = clean.count { it == '.' } >= 2 || clean.any { it.isDigit() }
                if (!matchesName && looksLikeEmailLocal) return false
            }
        }
        return true
    }

    /**
     * Normaliza un teléfono crudo al estándar internacional E.164 (por defecto Perú `+51`).
     * Devuelve cadena vacía si la entrada no contiene un número válido.
     */
    fun normalizePhoneE164(rawPhone: String?, defaultCountryDial: String = "51"): String {
        val raw = rawPhone?.trim().orEmpty()
        if (raw.isEmpty()) return ""
        val hasPlus = raw.startsWith("+")
        val digits = raw.replace(Regex("\\D+"), "")
        if (digits.length < 7 || digits.length > 15) return ""
        if (hasPlus) return "+$digits"
        if (digits.startsWith("00") && digits.length >= 10) {
            return "+${digits.substring(2)}"
        }
        val dial = defaultCountryDial.replace(Regex("\\D+"), "").ifBlank { "51" }
        if (digits.length == 9 && dial == "51") {
            return "+51$digits"
        }
        if (digits.startsWith(dial) && digits.length in 10..15) {
            return "+$digits"
        }
        return "+$dial$digits"
    }

    /**
     * Valida si un handle (con o sin `@` inicial) cumple las reglas del registro global `usernames/{handle}`.
     */
    fun isValidUsername(rawHandle: String?): Boolean {
        val clean = rawHandle?.trim()?.lowercase(Locale.ROOT)?.removePrefix("@").orEmpty()
        if (clean.length !in 3..30) return false
        if (clean.contains("..")) return false
        return USERNAME_REGEX.matches(clean)
    }

    /**
     * Genera un handle base determinista y legible a partir del nombre público, correo o UID.
     */
    fun generateBaseUsername(displayName: String?, email: String?, uid: String = ""): String {
        val fromName = normalizeSlugSource(displayName)
        val fromEmail = normalizeSlugSource(email?.substringBefore("@"))
        val fallback = "user.${uid.lowercase(Locale.ROOT).take(6).ifBlank { "nx" }}"

        var base = when {
            fromName.length >= 3 -> fromName
            fromEmail.length >= 3 -> fromEmail
            else -> fallback
        }
        base = base.take(22).trim('.', '_')
        if (base.length < 3) {
            base = "${base}usr".take(6)
        }
        return base
    }

    private fun normalizeSlugSource(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val nfd = Normalizer.normalize(raw.trim().lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return COMBINING_DIACRITICS.replace(nfd, "")
            .replace(Regex("[^a-z0-9]+"), ".")
            .replace(Regex("\\.+"), ".")
            .trim('.')
    }

    /**
     * Invoca la Cloud Function transaccional `claimUserIdentity` para reservar atómicamente:
     * - `@username` único en `usernames/{handle}`
     * - hashes SHA-256 en `identity_claims/{email|phone}_{hash}`
     * - `accountStatus = "ACTIVE"` en `users/{uid}` y espejo en `user_directory/{uid}`.
     */
    suspend fun claimUserIdentity(
        displayName: String,
        email: String,
        phone: String = "",
        requestedUsername: String = "",
        defaultCountryDial: String = "51",
        allowDirectorySearch: Boolean = true,
        shareContactWithFriends: Boolean = false,
        businessTitle: String = "Comprador",
        photoUrl: String = "",
        businessLogoUrl: String = ""
    ): ClaimIdentityOutcome = withContext(Dispatchers.IO) {
        val payload = JSONObject().apply {
            put("displayName", displayName)
            put("email", email)
            put("phone", normalizePhoneE164(phone, defaultCountryDial))
            if (requestedUsername.isNotBlank()) put("username", requestedUsername.trim().lowercase(Locale.ROOT).removePrefix("@"))
            put("defaultCountryDial", defaultCountryDial)
            put("allowDirectorySearch", allowDirectorySearch)
            put("shareContactWithFriends", shareContactWithFriends)
            put("businessTitle", businessTitle.ifBlank { "Comprador" })
            put("photoUrl", photoUrl)
            put("businessLogoUrl", businessLogoUrl)
        }

        val response = invokeCallable("claimUserIdentity", payload)
        if (response.isSuccess) {
            val result = response.resultJson
            return@withContext ClaimIdentityOutcome.Success(
                username = result?.optString("username", "").orEmpty(),
                phoneE164 = result?.optString("phoneE164", "").orEmpty(),
                emailNormalized = result?.optString("emailNormalized", "").orEmpty()
            )
        }

        return@withContext when (response.errorStatus) {
            "ALREADY_EXISTS" -> ClaimIdentityOutcome.AlreadyExists(
                response.errorMessage.ifBlank { tr(com.gomezmart.app.R.string.c_el_correo_telefono_o_usuario_ya) }
            )
            "INVALID_ARGUMENT" -> ClaimIdentityOutcome.InvalidArgument(
                response.errorMessage.ifBlank { tr(com.gomezmart.app.R.string.c_los_datos_ingresados_no_son_validos) }
            )
            else -> ClaimIdentityOutcome.TransientError(
                response.errorMessage.ifBlank { tr(com.gomezmart.app.R.string.c_no_se_pudo_verificar_la_identidad) }
            )
        }
    }

    /**
     * Invoca la Cloud Function `deleteMyAccount` que ejecuta borrado atómico con Admin SDK:
     * elimina subcolecciones, libera `usernames/{handle}` e `identity_claims`, elimina `user_directory/{uid}`,
     * escribe Tombstone en `chat_status` y elimina al usuario en Firebase Auth.
     */
    suspend fun deleteMyAccount(): Result<Unit> = withContext(Dispatchers.IO) {
        val response = invokeCallable("deleteMyAccount", JSONObject())
        if (response.isSuccess) {
            Result.success(Unit)
        } else {
            Result.failure(
                IllegalStateException(
                    response.errorMessage.ifBlank { tr(com.gomezmart.app.R.string.c_no_se_pudo_eliminar_la_cuenta, response.errorStatus) }
                )
            )
        }
    }

    /**
     * Solicita al backend (`getAuthorizedUserContact`) el contacto autorizado según reglas de privacidad:
     * - Tienda publicada -> devuelve contacto COMERCIAL (teléfono y dirección del negocio, nunca correo personal).
     * - Amigo confirmado con `shareContactWithFriends == true` -> autoriza contacto personal.
     * - Otros -> `authorized = false`, `contactType = "PRIVATE"`.
     */
    suspend fun fetchAuthorizedUserContact(targetUid: String): AuthorizedUserContact =
        withContext(Dispatchers.IO) {
            if (targetUid.isBlank()) return@withContext AuthorizedUserContact()
            val payload = JSONObject().put("targetUid", targetUid.trim())
            val response = invokeCallable("getAuthorizedUserContact", payload)
            if (!response.isSuccess || response.resultJson == null) {
                return@withContext AuthorizedUserContact()
            }
            val r = response.resultJson
            AuthorizedUserContact(
                authorized = r.optBoolean("authorized", false),
                contactType = r.optString("contactType", "PRIVATE"),
                businessType = r.optString("businessType", ""),
                businessName = r.optString("businessName", ""),
                businessPhone = r.optString("businessPhone", ""),
                businessAddress = r.optString("businessAddress", ""),
                personalEmail = r.optString("personalEmail", ""),
                personalPhone = r.optString("personalPhone", ""),
                isFriend = r.optBoolean("isFriend", false)
            )
        }

    private data class CallableResponse(
        val isSuccess: Boolean,
        val resultJson: JSONObject? = null,
        val errorStatus: String = "",
        val errorMessage: String = ""
    )

    private suspend fun invokeCallable(functionName: String, data: JSONObject): CallableResponse {
        val currentUser = FirebaseAuth.getInstance().currentUser
            ?: return CallableResponse(false, errorStatus = "UNAUTHENTICATED", errorMessage = tr(com.gomezmart.app.R.string.c_sesion_no_iniciada))

        val idToken = try {
            currentUser.getIdToken(false).await()?.token.orEmpty()
        } catch (e: Exception) {
            Log.w(TAG, "Error obteniendo ID token para $functionName: ${e.message}")
            ""
        }
        if (idToken.isBlank()) {
            return CallableResponse(false, errorStatus = "UNAUTHENTICATED", errorMessage = tr(com.gomezmart.app.R.string.c_token_de_sesion_no_disponible))
        }

        var conn: HttpURLConnection? = null
        return try {
            val url = URL("$FUNCTIONS_BASE_URL/$functionName")
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setRequestProperty("Authorization", "Bearer $idToken")
            }
            AppCheckHeaderHelper.attachHeader(conn)

            val body = JSONObject().put("data", data).toString()
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { writer ->
                writer.write(body)
                writer.flush()
            }

            val statusCode = conn.responseCode
            val stream = if (statusCode in 200..299) conn.inputStream else conn.errorStream
            val rawText = if (stream != null) {
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            } else {
                ""
            }

            val json = try {
                if (rawText.isNotBlank()) JSONObject(rawText) else JSONObject()
            } catch (_: Exception) {
                JSONObject()
            }

            if (statusCode in 200..299 && !json.has("error")) {
                val resultObj = json.optJSONObject("result") ?: json.optJSONObject("data") ?: JSONObject()
                CallableResponse(isSuccess = true, resultJson = resultObj)
            } else {
                val errObj = json.optJSONObject("error")
                val errStatus = errObj?.optString("status", "HTTP_$statusCode").orEmpty()
                val errMessage = errObj?.optString("message", rawText.take(200)).orEmpty()
                Log.w(TAG, "$functionName falló ($statusCode / $errStatus): $errMessage")
                CallableResponse(isSuccess = false, errorStatus = errStatus, errorMessage = errMessage)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Excepción llamando a $functionName: ${e.message}")
            CallableResponse(false, errorStatus = "UNAVAILABLE", errorMessage = e.message ?: tr(com.gomezmart.app.R.string.c_error_de_red))
        } finally {
            conn?.disconnect()
        }
    }
}
