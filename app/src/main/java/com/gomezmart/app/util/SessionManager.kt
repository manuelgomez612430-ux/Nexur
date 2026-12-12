package com.gomezmart.app.util

import android.content.Context
import android.util.Patterns
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.CartManager
import com.google.android.gms.auth.api.signin.GoogleSignIn
import com.google.android.gms.auth.api.signin.GoogleSignInOptions
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

object SessionManager {

    fun isPlaceholderName(name: String?): Boolean {
        val cleanName = name?.trim() ?: ""
        if (cleanName.isBlank()) return true
        return cleanName.equals("Usuario", ignoreCase = true) ||
            cleanName.equals("Usuario Gomezmart", ignoreCase = true) ||
            cleanName.equals("Usuario GoMezMart", ignoreCase = true)
    }

    /**
     * Verifica si el nombre completo y correo cumplen los requisitos mínimos para considerar
     * el perfil completo (correo válido + al menos un nombre real).
     */
    fun isProfileComplete(fullName: String?, email: String?): Boolean {
        val cleanEmail = email?.trim() ?: ""
        if (isPlaceholderName(fullName) || cleanEmail.isBlank()) return false
        return Patterns.EMAIL_ADDRESS.matcher(cleanEmail).matches()
    }

    /**
     * Marca si el usuario se encuentra en medio del proceso de inicio de sesión o registro.
     * Si la app se cierra mientras está en true, SplashActivity reiniciará desde LoginActivity.
     */
    fun setLoginInProgress(context: Context, inProgress: Boolean) {
        context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("login_in_progress", inProgress)
            .commit()
    }

    fun isLoginInProgress(context: Context): Boolean {
        return context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            .getBoolean("login_in_progress", false)
    }

    /**
     * Guarda los datos del perfil en AppPrefs de manera consistente.
     */
    fun saveProfileLocally(
        context: Context,
        fullName: String,
        email: String,
        phone: String = "",
        dni: String = "",
        address: String = "",
        photoUrl: String = "",
        allowDirectorySearch: Boolean = true,
        shareContactWithFriends: Boolean = false,
        messagePrivacy: String? = null,
        verified: Boolean = true
    ) {
        val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val wasVerified = prefs.getBoolean("is_profile_verified", false)
        prefs.edit().apply {
            putBoolean("is_guest", false)
            if (!isPlaceholderName(fullName)) putString("user_full_name", fullName.trim())
            if (email.isNotBlank()) putString("user_email", email.trim())
            if (phone.isNotBlank()) putString("user_phone", phone.trim())
            if (dni.isNotBlank()) putString("user_dni", dni.trim())
            if (address.isNotBlank()) putString("user_address", address.trim())
            if (photoUrl.isNotBlank()) putString("user_photo_url", photoUrl.trim())
            putBoolean("allow_directory_search", allowDirectorySearch)
            putBoolean("share_contact_with_friends", shareContactWithFriends)
            if (!messagePrivacy.isNullOrBlank()) putString("message_privacy", messagePrivacy)
            putBoolean("is_profile_verified", verified || wasVerified)
            commit()
        }
    }

    private const val META_PREFS = "SessionMetaPrefs"
    private const val KEY_LAST_AUTH_UID = "last_authenticated_uid"
    private const val KEY_SESSION_DATA_CLEAN = "session_data_clean"

    fun markAuthenticatedUid(context: Context, uid: String) {
        if (uid.isBlank()) return
        context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_AUTH_UID, uid)
            .putBoolean(KEY_SESSION_DATA_CLEAN, false)
            .apply()
    }

    /**
     * Limpia los datos locales únicamente cuando cambia el UID autenticado o cuando existen datos
     * previos sin limpiar de otra cuenta/sesión. Si el mismo usuario vuelve a iniciar sesión o si
     * la sesión local ya quedó limpia tras un cierre de sesión previo, evita un borrado innecesario
     * de Room y disco (0 ms).
     */
    suspend fun clearSessionDataIfNeeded(context: Context, newUid: String): Boolean {
        val meta = context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
        val lastUid = meta.getString(KEY_LAST_AUTH_UID, null)
        val isClean = meta.getBoolean(KEY_SESSION_DATA_CLEAN, false)

        if (lastUid == newUid && newUid.isNotBlank()) {
            return false
        }
        if (isClean && lastUid.isNullOrBlank()) {
            return false
        }

        clearSessionData(context)
        return true
    }

    /**
     * Cierra completamente la sesión de Firebase Auth, Google Sign-In y limpia toda la base
     * de datos local, caché y SharedPreferences de forma atómica y con timeouts para evitar bloqueos.
     *
     * [forgetFromAccountSwitcher] = true solo cuando el USUARIO elige "Cerrar sesión": esa cuenta
     * sale también de "Cambiar de cuenta" (para que no se pueda volver a entrar sin contraseña).
     * Al cambiar de cuenta, o en cierres forzados (suspensión, etc.), la lista no se toca.
     */
    suspend fun signOutCompletely(
        context: Context,
        forgetFromAccountSwitcher: Boolean = false
    ) = withContext(Dispatchers.IO) {
        AuthBootstrapRepository.clearCache()

        if (forgetFromAccountSwitcher) {
            try {
                withTimeoutOrNull(4000.milliseconds) {
                    com.gomezmart.app.accountswitch.AccountSwitcher.forgetCurrentOnSignOut(context)
                }
            } catch (_: Exception) {}
        }

        // Antes de salir: este teléfono deja de recibir avisos de la cuenta (necesita la sesión activa).
        try {
            com.gomezmart.app.network.FcmHelper.unregisterDevice(context)
        } catch (_: Exception) {}

        try {
            FirebaseAuth.getInstance().signOut()
        } catch (_: Exception) {}

        try {
            GoogleAuthHelper.clearCredentialStateSafely(context)
        } catch (_: Exception) {}

        try {
            withTimeoutOrNull(1500.milliseconds) {
                @Suppress("DEPRECATION")
                val gso = GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN).build()
                @Suppress("DEPRECATION")
                GoogleSignIn.getClient(context.applicationContext, gso).signOut().await()
            }
        } catch (_: Exception) {}

        try {
            CartManager.clear()
        } catch (_: Exception) {}

        try {
            withTimeoutOrNull(2500.milliseconds) {
                clearSessionData(context)
            }
        } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("SessionManager", e, "clearSessionData falló al cerrar sesión") }

        try {
            context.getSharedPreferences(META_PREFS, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_LAST_AUTH_UID)
                .putBoolean(KEY_SESSION_DATA_CLEAN, true)
                .commit()
        } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("SessionManager", e, "No se marcó la sesión como limpia") }
    }

    /**
     * Limpia absolutamente todos los datos locales de la aplicación.
     * Útil al cerrar sesión para que el próximo usuario encuentre una cuenta vacía.
     */
    suspend fun clearSessionData(context: Context) = withContext(Dispatchers.IO) {
        AuthBootstrapRepository.clearCache()
        UserProfileSyncHelper.clearSyncCache()
        AccountRoleResolver.clearThrottleCache()
        ApiTokenStore.clearCache()
        ChatBackupKeyStore.clearCache()
        try {
            com.gomezmart.app.GomezmartApplication.rotateInternalIntentToken(context)
        } catch (_: Exception) {}
        try {
            com.gomezmart.app.sync.PendingSettingsSyncStore.clear(context)
        } catch (_: Exception) {}
        try {
            com.gomezmart.app.team.TeamAccess.clear(context)
        } catch (_: Exception) {}
        // 1. Limpiar Base de Datos Room (negocio + chats)
        try {
            withTimeoutOrNull(1500.milliseconds) {
                val database = AppDatabase.getDatabase(context)
                database.clearAllTables()
            }
            // Room quedó vacío: la sincronización por cambios debe volver a cargar todo.
            com.gomezmart.app.sync.DeltaSyncCursorStore.clearAll(context)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        try {
            withTimeoutOrNull(1500.milliseconds) {
                com.gomezmart.app.data.ChatDatabase.getInstance(context).clearAllTables()
            }
        } catch (_: Exception) {}

        // 2. Limpiar todos los SharedPreferences de sesión conocidos (con commit para garantizar persistencia inmediata).
        // IMPORTANTE: NO incluir "DynamicModulesPrefs" aquí porque el estado de módulos instalados/desinstalados
        // pertenece al dispositivo, no a la sesión del usuario. Borrarlo haría reaparecer módulos desinstalados
        // cada vez que el usuario cierra sesión o cambia de cuenta.
        val sharedPrefs = listOf(
            "BusinessPrefs",
            "AppPrefs",
            "CommitmentNotifs",
            "HotelToolsPrefs",
            "DocumentPrefs",
            "CollabPermissions",
            "TeamAccess",
            "BuyerPrefs",
            "HotelPrefs",
            "AiChatPrefs",
            "NexiQuotaPrefs",
            "ChatBackupPrefs",
            "NotificationPrefs",
            "SessionPrefs",
            "StorePublishPrefs"
        )

        sharedPrefs.forEach { prefName ->
            try {
                context.getSharedPreferences(prefName, Context.MODE_PRIVATE)
                    .edit()
                    .clear()
                    .commit()
            } catch (_: Exception) {}
        }

        // 3. Limpiar archivos de usuario y backups locales (sin borrar directorios internos de Firebase/Firestore/WorkManager/OsmDroid)
        try {
            context.filesDir.listFiles()?.forEach { file ->
                if (file.isFile) {
                    val lower = file.name.lowercase()
                    if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                        lower.endsWith(".png") || lower.endsWith(".webp") ||
                        lower.endsWith(".pdf") || lower.startsWith("logo_") ||
                        lower.startsWith("camera_capture_")
                    ) {
                        file.delete()
                    }
                } else if (file.isDirectory && file.name in setOf("chat_media", "camera_captures", "crop_temp", "expense_receipts", "product_photos")) {
                    file.deleteRecursively()
                }
            }
            try {
                java.io.File(context.noBackupFilesDir, "db_backups").deleteRecursively()
            } catch (_: Exception) {}
            context.cacheDir.listFiles()?.forEach { child ->
                if (child.name != "osmdroid") {
                    child.deleteRecursively()
                }
            }
            context.getExternalFilesDir(null)?.listFiles()?.forEach { child ->
                child.deleteRecursively()
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}
