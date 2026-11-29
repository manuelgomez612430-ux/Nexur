package com.gomezmart.app.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.activity.result.ActivityResultLauncher
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialInterruptedException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.GetCredentialUnsupportedException
import androidx.credentials.exceptions.NoCredentialException
import com.gomezmart.app.R
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInClient
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.FirebaseTooManyRequestsException
import com.google.firebase.crashlytics.FirebaseCrashlytics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetAddress
import kotlin.time.Duration.Companion.milliseconds

/**
 * Gestor unificado de inicio de sesión y vinculación con Google.
 *
 * - Usa Android Credential Manager (`GetSignInWithGoogleOption`) como flujo principal moderno.
 * - Incluye fallback automático al flujo clásico de `GoogleSignIn` para dispositivos con
 *   Google Play Services antiguo o sin proveedor de Credential Manager.
 * - Verifica salida real a internet/DNS (evitando falsos positivos de Wi-Fi sin acceso o
 *   errores crípticos código 7).
 * - Clasifica cada error con mensajes claros y reporta incidencias reales a Crashlytics.
 */
object GoogleAuthHelper {

    private const val TAG = "GoogleAuthHelper"
    private const val FALLBACK_WEB_CLIENT_ID =
        "147763245278-arn7adv7ko9jhdrfli1os4fqa8fqtb8f.apps.googleusercontent.com"

    data class GoogleAccountPayload(
        val idToken: String,
        val email: String,
        val displayName: String,
        val photoUrl: String
    )

    sealed class GoogleSignInOutcome {
        data class Success(val account: GoogleAccountPayload) : GoogleSignInOutcome()
        data object Cancelled : GoogleSignInOutcome()
        data object FallbackToLegacy : GoogleSignInOutcome()
        data class Error(
            val userMessage: String,
            val isNetworkError: Boolean = false,
            val code: String? = null
        ) : GoogleSignInOutcome()
    }

    enum class NetworkCheckResult {
        ONLINE,
        OFFLINE,
        NO_INTERNET_ACCESS
    }

    /**
     * Resuelve el Web Client ID referenciando directamente `R.string.default_web_client_id`
     * para que el resource shrinker de R8 nunca lo elimine en builds Release.
     */
    fun resolveWebClientId(context: Context): String {
        return try {
            context.getString(R.string.default_web_client_id)
                .trim()
                .ifBlank { FALLBACK_WEB_CLIENT_ID }
        } catch (_: Exception) {
            FALLBACK_WEB_CLIENT_ID
        }
    }

    /**
     * Verifica conectividad real:
     * 1. Si no hay transporte con `NET_CAPABILITY_INTERNET` -> `OFFLINE`.
     * 2. Si `NET_CAPABILITY_VALIDATED` es `true` -> `ONLINE` (0 ms).
     * 3. Si el transporte existe pero no está validado (p. ej. portal cautivo, router sin internet
     *    o DNS roto en emulador/VPN), comprueba resolución DNS contra `accounts.google.com`
     *    en 2 segundos antes de dar error.
     */
    suspend fun checkInternetForGoogleAuth(context: Context): NetworkCheckResult {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return NetworkCheckResult.OFFLINE
        val network = cm.activeNetwork ?: return NetworkCheckResult.OFFLINE
        val caps = cm.getNetworkCapabilities(network) ?: return NetworkCheckResult.OFFLINE

        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return NetworkCheckResult.OFFLINE
        }
        if (caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
            return NetworkCheckResult.ONLINE
        }

        val dnsReachable = withContext(Dispatchers.IO) {
            withTimeoutOrNull(2000.milliseconds) {
                try {
                    InetAddress.getByName("accounts.google.com") != null
                } catch (_: Exception) {
                    false
                }
            } ?: false
        }
        return if (dnsReachable) NetworkCheckResult.ONLINE else NetworkCheckResult.NO_INTERNET_ACCESS
    }

    /**
     * Lanza el flujo moderno de Sign in with Google mediante Credential Manager.
     * Si el dispositivo no soporta Credential Manager o falla por configuración de proveedor,
     * devuelve `GoogleSignInOutcome.FallbackToLegacy` para reintentar con el flujo clásico.
     */
    suspend fun requestGoogleSignIn(activity: Activity): GoogleSignInOutcome {
        when (checkInternetForGoogleAuth(activity)) {
            NetworkCheckResult.OFFLINE -> {
                return GoogleSignInOutcome.Error(
                    userMessage = "No tienes conexión a internet. Revisa tu Wi-Fi o datos móviles.",
                    isNetworkError = true,
                    code = "OFFLINE"
                )
            }
            NetworkCheckResult.NO_INTERNET_ACCESS -> {
                return GoogleSignInOutcome.Error(
                    userMessage = "Tu red está conectada pero sin salida a internet (DNS sin respuesta). Verifica tu Wi-Fi o cambia de red.",
                    isNetworkError = true,
                    code = "NO_DNS"
                )
            }
            NetworkCheckResult.ONLINE -> Unit
        }

        val webClientId = resolveWebClientId(activity)
        val credentialManager = CredentialManager.create(activity)
        val signInWithGoogleOption = GetSignInWithGoogleOption.Builder(webClientId).build()
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(signInWithGoogleOption)
            .build()

        return try {
            val response = credentialManager.getCredential(
                context = activity,
                request = request
            )
            val credential = response.credential
            if (credential is CustomCredential &&
                credential.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
            ) {
                val googleCred = GoogleIdTokenCredential.createFrom(credential.data)
                val idToken = googleCred.idToken.trim()
                if (idToken.isBlank()) {
                    Log.e(TAG, "Credential Manager returned blank Google ID token")
                    GoogleSignInOutcome.FallbackToLegacy
                } else {
                    GoogleSignInOutcome.Success(
                        GoogleAccountPayload(
                            idToken = idToken,
                            email = googleCred.id,
                            displayName = googleCred.displayName.orEmpty(),
                            photoUrl = googleCred.profilePictureUri?.toString().orEmpty()
                        )
                    )
                }
            } else {
                Log.w(TAG, "Unexpected credential type: ${credential.type}")
                GoogleSignInOutcome.FallbackToLegacy
            }
        } catch (e: GetCredentialCancellationException) {
            val msg = e.message.orEmpty().lowercase()
            Log.i(TAG, "Credential Manager cancelled: ${e.message}")
            if (msg.contains("network") || msg.contains("connectivity") || msg.contains("timeout")) {
                GoogleSignInOutcome.Error(
                    userMessage = "No se pudo conectar con los servidores de Google. Revisa tu conexión a internet.",
                    isNetworkError = true,
                    code = "CM_NETWORK"
                )
            } else {
                GoogleSignInOutcome.Cancelled
            }
        } catch (e: GetCredentialUnsupportedException) {
            Log.w(TAG, "Credential Manager unsupported, falling back to legacy GoogleSignIn: ${e.message}")
            GoogleSignInOutcome.FallbackToLegacy
        } catch (e: GetCredentialProviderConfigurationException) {
            Log.w(TAG, "Credential Manager provider missing, falling back to legacy GoogleSignIn: ${e.message}")
            GoogleSignInOutcome.FallbackToLegacy
        } catch (e: NoCredentialException) {
            Log.w(TAG, "NoCredentialException in Credential Manager, falling back to legacy GoogleSignIn: ${e.message}")
            GoogleSignInOutcome.FallbackToLegacy
        } catch (e: GoogleIdTokenParsingException) {
            Log.e(TAG, "Invalid Google ID token from Credential Manager", e)
            recordCrashlytics("cm_parse_error", e)
            GoogleSignInOutcome.FallbackToLegacy
        } catch (e: GetCredentialInterruptedException) {
            Log.w(TAG, "Credential Manager interrupted: ${e.message}")
            GoogleSignInOutcome.Error(
                userMessage = "La conexión con Google se interrumpió. Intenta nuevamente.",
                isNetworkError = true,
                code = "CM_INTERRUPTED"
            )
        } catch (e: GetCredentialException) {
            val msg = e.message.orEmpty()
            val lower = msg.lowercase()
            Log.e(TAG, "Credential Manager error (${e.type}): $msg", e)
            when {
                lower.contains("network") || lower.contains("connectivity") ||
                    lower.contains("timeout") || lower.contains("unable to resolve host") ||
                    lower.contains("7:") -> {
                    GoogleSignInOutcome.Error(
                        userMessage = "No se pudo conectar con Google. Revisa tu conexión a internet e intenta de nuevo.",
                        isNetworkError = true,
                        code = "CM_NETWORK"
                    )
                }
                else -> {
                    recordCrashlytics("cm_${e.type}", e)
                    GoogleSignInOutcome.FallbackToLegacy
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error in Credential Manager, falling back to legacy", e)
            recordCrashlytics("cm_unexpected", e)
            GoogleSignInOutcome.FallbackToLegacy
        }
    }

    @Suppress("DEPRECATION")
    fun buildLegacySignInClient(context: Context): GoogleSignInClient {
        val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
            .requestIdToken(resolveWebClientId(context))
            .requestEmail()
            .build()
        return GoogleSignIn.getClient(context, gso)
    }

    /**
     * Lanza el selector clásico de GoogleSignIn sin quedarse colgado indefinidamente
     * en `signOut()` y protegiendo el ciclo de vida de la Activity.
     */
    @Suppress("DEPRECATION")
    suspend fun launchLegacySignInSafely(
        activity: Activity,
        client: GoogleSignInClient,
        launcher: ActivityResultLauncher<Intent>
    ) {
        if (GoogleSignIn.getLastSignedInAccount(activity) != null) {
            withContext(Dispatchers.IO) {
                withTimeoutOrNull(1500.milliseconds) {
                    try {
                        client.signOut().await()
                    } catch (_: Exception) {}
                }
            }
        }
        if (!activity.isFinishing && !activity.isDestroyed) {
            launcher.launch(client.signInIntent)
        }
    }

    /**
     * Procesa el Intent devuelto por el flujo clásico de `GoogleSignIn` incluso cuando
     * `resultCode == RESULT_CANCELED`, ya que Google Play Services envía allí códigos
     * como `7` (NETWORK_ERROR), `10` (DEVELOPER_ERROR) y `12500` (SIGN_IN_FAILED).
     */
    @Suppress("DEPRECATION")
    fun parseLegacyGoogleSignInResult(data: Intent?): GoogleSignInOutcome {
        if (data == null) {
            return GoogleSignInOutcome.Cancelled
        }
        val task = GoogleSignIn.getSignedInAccountFromIntent(data)
        return try {
            val account = task.getResult(ApiException::class.java)
            val idToken = account?.idToken?.trim().orEmpty()
            if (idToken.isBlank()) {
                GoogleSignInOutcome.Error(
                    userMessage = "No se recibió el token de tu cuenta de Google. Intenta de nuevo.",
                    isNetworkError = false,
                    code = "EMPTY_TOKEN"
                )
            } else {
                GoogleSignInOutcome.Success(
                    GoogleAccountPayload(
                        idToken = idToken,
                        email = account?.email.orEmpty(),
                        displayName = account?.displayName.orEmpty(),
                        photoUrl = account?.photoUrl?.toString().orEmpty()
                    )
                )
            }
        } catch (e: ApiException) {
            val code = e.statusCode
            Log.e(TAG, "Legacy Google Sign-In ApiException code=$code msg=${e.message}", e)
            when (code) {
                12501, CommonStatusCodes.CANCELED -> GoogleSignInOutcome.Cancelled
                CommonStatusCodes.NETWORK_ERROR, CommonStatusCodes.TIMEOUT -> {
                    GoogleSignInOutcome.Error(
                        userMessage = "No hay salida a los servidores de Google (código $code). Verifica tu Wi-Fi o datos móviles.",
                        isNetworkError = true,
                        code = code.toString()
                    )
                }
                CommonStatusCodes.DEVELOPER_ERROR -> {
                    recordCrashlytics("legacy_code_10", e)
                    GoogleSignInOutcome.Error(
                        userMessage = "Error de verificación con Google (código 10). Actualiza GoMezMart desde Google Play o inicia con correo.",
                        isNetworkError = false,
                        code = "10"
                    )
                }
                12500 -> {
                    recordCrashlytics("legacy_code_12500", e)
                    GoogleSignInOutcome.Error(
                        userMessage = "Google Play Services no pudo completar el acceso (código 12500). Verifica tu cuenta de Google o actualiza Google Play Services.",
                        isNetworkError = false,
                        code = "12500"
                    )
                }
                12502 -> {
                    GoogleSignInOutcome.Error(
                        userMessage = "Ya hay un inicio de sesión en curso. Espera un momento e intenta otra vez.",
                        isNetworkError = false,
                        code = "12502"
                    )
                }
                CommonStatusCodes.SIGN_IN_REQUIRED, CommonStatusCodes.INVALID_ACCOUNT -> {
                    GoogleSignInOutcome.Error(
                        userMessage = "Tu cuenta de Google requiere verificación en los ajustes del teléfono (código $code).",
                        isNetworkError = false,
                        code = code.toString()
                    )
                }
                else -> {
                    recordCrashlytics("legacy_code_$code", e)
                    GoogleSignInOutcome.Error(
                        userMessage = "No pude conectar con Google (código $code). Intenta nuevamente.",
                        isNetworkError = false,
                        code = code.toString()
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unexpected error parsing legacy GoogleSignIn result", e)
            recordCrashlytics("legacy_parse_unexpected", e)
            GoogleSignInOutcome.Error(
                userMessage = "No se pudo completar el inicio de sesión con Google. Intenta nuevamente.",
                isNetworkError = false,
                code = "UNEXPECTED"
            )
        }
    }

    /**
     * Traduce errores de `FirebaseAuth.signInWithCredential` / `linkWithCredential` en mensajes
     * precisos (en lugar de mostrar siempre "revisa tu conexión") y los registra en Crashlytics.
     *
     * @return Pair(mensajeParaUsuario, esErrorDeRed)
     */
    fun formatFirebaseGoogleAuthError(
        exception: Exception?,
        isLinking: Boolean = false
    ): Pair<String, Boolean> {
        Log.e(TAG, "Firebase Google auth failed (linking=$isLinking): ${exception?.message}", exception)
        return when (exception) {
            is FirebaseNetworkException -> {
                "Sin conexión estable con Firebase. Revisa tu internet e intenta nuevamente." to true
            }
            is FirebaseAuthUserCollisionException -> {
                val msg = if (isLinking) {
                    "Esta cuenta de Google ya está vinculada a otro usuario de GoMezMart."
                } else {
                    "Este correo ya está registrado con otro método. Inicia sesión con correo y contraseña."
                }
                msg to false
            }
            is FirebaseAuthInvalidCredentialsException -> {
                recordCrashlytics("firebase_invalid_cred_${exception.errorCode}", exception)
                "La credencial de Google expiró o no es válida (${exception.errorCode}). Intenta de nuevo." to false
            }
            is FirebaseAuthInvalidUserException -> {
                recordCrashlytics("firebase_invalid_user_${exception.errorCode}", exception)
                "Esta cuenta no está disponible (${exception.errorCode}). Contacta a soporte si persiste." to false
            }
            is FirebaseTooManyRequestsException -> {
                "Demasiados intentos seguidos. Espera unos minutos e intenta de nuevo." to false
            }
            is FirebaseAuthException -> {
                recordCrashlytics("firebase_auth_${exception.errorCode}", exception)
                "Error de autenticación con Google (${exception.errorCode}). Intenta nuevamente." to false
            }
            else -> {
                if (exception != null) {
                    recordCrashlytics("firebase_google_unknown", exception)
                }
                val action = if (isLinking) "vincular tu cuenta de Google" else "iniciar sesión con Google"
                "No se pudo $action. Intenta nuevamente." to false
            }
        }
    }

    /**
     * Limpia el estado de credenciales activas en Credential Manager al cerrar sesión.
     */
    suspend fun clearCredentialStateSafely(context: Context) {
        withContext(Dispatchers.IO) {
            withTimeoutOrNull(1500.milliseconds) {
                try {
                    CredentialManager.create(context.applicationContext)
                        .clearCredentialState(ClearCredentialStateRequest())
                } catch (e: Exception) {
                    Log.d(TAG, "clearCredentialState skipped: ${e.message}")
                }
            }
        }
    }

    private fun recordCrashlytics(code: String, error: Throwable) {
        try {
            val crashlytics = FirebaseCrashlytics.getInstance()
            crashlytics.setCustomKey("google_signin_error_code", code)
            crashlytics.recordException(error)
        } catch (_: Exception) {}
    }
}
