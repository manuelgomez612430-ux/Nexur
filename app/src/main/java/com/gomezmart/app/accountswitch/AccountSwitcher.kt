package com.gomezmart.app.accountswitch

import android.content.Context
import android.os.Build
import com.gomezmart.app.SyncManager
import com.gomezmart.app.SyncWorker
import com.gomezmart.app.util.ErrorReporter
import com.gomezmart.app.util.SessionManager
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.gomezmart.app.util.tr

/**
 * "Cambiar de cuenta": varias cuentas en el mismo teléfono y pasar de una a otra sin cerrar sesión
 * ni escribir la contraseña.
 *
 * Cómo funciona (detalle del servidor en functions/accountSwitch.js):
 *  1. Al guardar una cuenta, el servidor entrega una llave (keyId + secreto). El secreto se cifra
 *     con Android Keystore ([AccountSwitchSecretBox]); nunca se guarda una contraseña.
 *  2. Al cambiar, se manda la llave y el servidor devuelve un token de Firebase para esa cuenta.
 *  3. Con el token en mano se cierra la cuenta actual como en "Cerrar sesión" (se quitan avisos de
 *     este teléfono, se detienen los listeners y se borran los datos locales), se entra a la otra
 *     y LoginActivity carga su perfil igual que en un inicio de sesión normal.
 *
 * Las cuentas guardadas viven en "AccountSwitcherPrefs", que NO se borra al cerrar sesión.
 */
object AccountSwitcher {

    private const val PREFS = "AccountSwitcherPrefs"
    private const val KEY_ACCOUNTS = "accounts"
    private const val KEY_PENDING_ADD = "pending_add_account"
    private const val PENDING_SYNC_WAIT_MS = 20_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    sealed class SwitchResult {
        /** Ya se entró a la otra cuenta: abrir LoginActivity con [com.gomezmart.app.LoginActivity.EXTRA_CONTINUE_ACCOUNT_SWITCH]. */
        object Switched : SwitchResult()
        object AlreadyActive : SwitchResult()
        /** Hay cambios sin subir a la nube: no se cambió (se puede forzar con allowUnsyncedLoss). */
        object PendingLocalChanges : SwitchResult()
        /** La llave ya no sirve: se quitó la cuenta de la lista; hay que iniciar sesión en ella. */
        data class NeedsLogin(val account: SavedAccount, val message: String) : SwitchResult()
        /** No se cambió nada (sin internet, servidor sin configurar…). La cuenta actual sigue igual. */
        data class Failed(val message: String) : SwitchResult()
        /** Se cerró la cuenta anterior pero no se pudo entrar a la nueva: ir a la pantalla de inicio. */
        data class SignedOut(val message: String) : SwitchResult()
    }

    // ── Lista guardada ──────────────────────────────────────────────────────────────────────────

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun accounts(context: Context): List<SavedAccount> =
        SavedAccountList.decode(prefs(context).getString(KEY_ACCOUNTS, null))

    fun orderedAccounts(context: Context): List<SavedAccount> =
        SavedAccountList.ordered(accounts(context), currentRealUser()?.uid)

    private fun saveAll(context: Context, list: List<SavedAccount>) {
        prefs(context).edit().putString(KEY_ACCOUNTS, SavedAccountList.encode(list)).commit()
    }

    /** Hay cuentas guardadas a las que se puede entrar (para el enlace de la pantalla de inicio). */
    fun hasSwitchableAccounts(context: Context): Boolean = accounts(context).any { it.hasKey }

    fun currentRealUser(): FirebaseUser? =
        try { FirebaseAuth.getInstance().currentUser?.takeIf { !it.isAnonymous } } catch (_: Exception) { null }

    /** Solo cuentas reales (no invitados). */
    fun isAvailable(context: Context): Boolean {
        val user = currentRealUser() ?: return false
        val isGuest = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).getBoolean("is_guest", false)
        return user.uid.isNotBlank() && !isGuest
    }

    fun canAddMore(context: Context): Boolean = SavedAccountList.canAddMore(accounts(context))

    private fun deviceLabel(): String =
        listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }.joinToString(" ").take(60)

    private fun localProfile(context: Context, user: FirebaseUser): Triple<String, String, String> {
        val app = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val name = app.getString("user_full_name", null)?.takeIf { !SessionManager.isPlaceholderName(it) }
            ?: user.displayName.orEmpty()
        val email = app.getString("user_email", null)?.takeIf { it.isNotBlank() } ?: user.email.orEmpty()
        val photo = app.getString("user_photo_url", null)?.takeIf { it.isNotBlank() }
            ?: user.photoUrl?.toString().orEmpty()
        return Triple(name, email, photo)
    }

    // ── Guardar la cuenta actual ────────────────────────────────────────────────────────────────

    /**
     * Guarda la cuenta con la sesión actual (si aún no tiene una llave que este teléfono pueda leer)
     * y actualiza su nombre y foto. Devuelve la cuenta guardada.
     */
    suspend fun ensureCurrentSaved(
        context: Context,
        name: String? = null,
        email: String? = null,
        photoUrl: String? = null
    ): Result<SavedAccount> = mutex.withLock {
        withContext(Dispatchers.IO) {
            val user = currentRealUser()
                ?: return@withContext Result.failure(AccountSwitchFailure("UNAUTHENTICATED", tr(com.gomezmart.app.R.string.c_inicia_sesion_primero)))
            val (localName, localEmail, localPhoto) = localProfile(context, user)
            val now = System.currentTimeMillis()
            val list = accounts(context)
            val existing = list.firstOrNull { it.uid == user.uid }
            val readable = existing?.takeIf { it.hasKey }
                ?.let { AccountSwitchSecretBox.decrypt(it.secretCipher, it.secretIv) } != null

            var entry = SavedAccount(
                uid = user.uid,
                name = name?.takeIf { !SessionManager.isPlaceholderName(it) } ?: localName,
                email = email?.takeIf { it.isNotBlank() } ?: localEmail,
                photoUrl = photoUrl?.takeIf { it.isNotBlank() } ?: localPhoto,
                keyId = "",
                secretCipher = "",
                secretIv = "",
                addedAt = existing?.addedAt ?: now,
                lastUsedAt = now
            )
            if (!readable) {
                val registered = AccountSwitchApi.register(deviceLabel(), existing?.keyId)
                    .getOrElse { return@withContext Result.failure(it) }
                val sealed = AccountSwitchSecretBox.encrypt(registered.secret)
                if (sealed == null) {
                    // Sin Keystore no se guarda nada en claro: se anula la llave recién creada.
                    runCatching { AccountSwitchApi.revoke(registered.keyId, registered.secret) }
                    return@withContext Result.failure(
                        AccountSwitchFailure("KEYSTORE", tr(com.gomezmart.app.R.string.c_este_telefono_no_permite_guardar_cuentas))
                    )
                }
                entry = entry.copy(keyId = registered.keyId, secretCipher = sealed.cipherB64, secretIv = sealed.ivB64)
            }
            val updated = SavedAccountList.upsert(list, entry)
            revokeDropped(list, updated, keep = user.uid)
            saveAll(context, updated)
            Result.success(updated.first { it.uid == user.uid })
        }
    }

    /** Si al agregar se pasó del máximo, se anula en el servidor la llave de la cuenta que salió. */
    private suspend fun revokeDropped(before: List<SavedAccount>, after: List<SavedAccount>, keep: String) {
        val afterIds = after.map { it.uid }.toSet()
        before.filter { it.uid !in afterIds && it.uid != keep && it.hasKey }.forEach { dropped ->
            val secret = AccountSwitchSecretBox.decrypt(dropped.secretCipher, dropped.secretIv)
            runCatching { AccountSwitchApi.revoke(dropped.keyId, secret) }
        }
    }

    // ── Agregar otra cuenta ─────────────────────────────────────────────────────────────────────

    /**
     * Prepara "Agregar otra cuenta": guarda la actual, marca que la próxima cuenta que entre se
     * guarde también y cierra la sesión actual (sin quitarla de la lista). Luego hay que abrir
     * LoginActivity.
     */
    suspend fun prepareAddAccount(context: Context): Result<Unit> {
        if (!canAddMore(context) && accounts(context).none { it.uid == currentRealUser()?.uid }) {
            return Result.failure(AccountSwitchFailure("LIMIT", tr(com.gomezmart.app.R.string.c_puedes_tener_hasta_cuentas_en_este, SavedAccountList.MAX_ACCOUNTS)))
        }
        ensureCurrentSaved(context).onFailure { return Result.failure(it) }
        if (!canAddMore(context)) {
            return Result.failure(AccountSwitchFailure("LIMIT", tr(com.gomezmart.app.R.string.c_puedes_tener_hasta_cuentas_en_este_2, SavedAccountList.MAX_ACCOUNTS)))
        }
        if (!waitForLocalChangesUploaded(context)) {
            return Result.failure(AccountSwitchFailure("PENDING_SYNC", PENDING_SYNC_MESSAGE))
        }
        prefs(context).edit().putBoolean(KEY_PENDING_ADD, true).commit()
        SessionManager.signOutCompletely(context.applicationContext)
        return Result.success(Unit)
    }

    /**
     * Lo llama LoginActivity cuando una cuenta termina de entrar. Si el usuario venía de "Agregar
     * otra cuenta", o si ya usa cuentas guardadas en este teléfono, esa cuenta se guarda también.
     */
    fun onLoginCompleted(context: Context, name: String, email: String, photoUrl: String) {
        val appCtx = context.applicationContext
        val pendingAdd = prefs(appCtx).getBoolean(KEY_PENDING_ADD, false)
        val usesSwitcher = accounts(appCtx).isNotEmpty()
        if (!pendingAdd && !usesSwitcher) return
        scope.launch {
            try {
                ensureCurrentSaved(appCtx, name, email, photoUrl)
                    .onFailure { ErrorReporter.report("AccountSwitcher", it, "No se pudo guardar la cuenta en este teléfono") }
            } finally {
                prefs(appCtx).edit().remove(KEY_PENDING_ADD).apply()
            }
        }
    }

    // ── Cambiar ─────────────────────────────────────────────────────────────────────────────────

    /**
     * Cambia a [target]. Primero consigue el token de la otra cuenta (si falla, la cuenta actual
     * queda intacta); recién entonces cierra la actual y entra a la otra.
     */
    suspend fun switchTo(
        context: Context,
        target: SavedAccount,
        allowUnsyncedLoss: Boolean = false
    ): SwitchResult = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val current = currentRealUser()
        if (current?.uid == target.uid) return@withContext SwitchResult.AlreadyActive

        val secret = target.takeIf { it.hasKey }?.let { AccountSwitchSecretBox.decrypt(it.secretCipher, it.secretIv) }
        if (secret == null) {
            removeLocalOnly(appCtx, target.uid)
            return@withContext SwitchResult.NeedsLogin(target, tr(com.gomezmart.app.R.string.c_vuelve_a_iniciar_sesion_en_esta))
        }

        if (current != null && isAvailable(appCtx)) {
            // Para poder volver a esta cuenta después sin contraseña.
            ensureCurrentSaved(appCtx).onFailure {
                return@withContext SwitchResult.Failed(friendlyMessage(it))
            }
            if (!allowUnsyncedLoss && !waitForLocalChangesUploaded(appCtx)) {
                return@withContext SwitchResult.PendingLocalChanges
            }
        }

        val token = AccountSwitchApi.customToken(target.keyId, secret).getOrElse { error ->
            if (error is AccountSwitchFailure && error.needsLogin) {
                removeLocalOnly(appCtx, target.uid)
                return@withContext SwitchResult.NeedsLogin(target, friendlyMessage(error))
            }
            return@withContext SwitchResult.Failed(friendlyMessage(error))
        }

        // Desde aquí se deja la cuenta actual: avisos, listeners, chat y datos locales fuera.
        SessionManager.signOutCompletely(appCtx)
        val signedIn = try {
            withTimeoutOrNull(20_000L) { FirebaseAuth.getInstance().signInWithCustomToken(token).await() } != null
        } catch (e: Exception) {
            ErrorReporter.report("AccountSwitcher", e, "signInWithCustomToken falló")
            false
        }
        if (!signedIn || currentRealUser()?.uid != target.uid) {
            return@withContext SwitchResult.SignedOut(tr(com.gomezmart.app.R.string.c_no_se_pudo_entrar_a_inicia, target.displayName))
        }
        SessionManager.setLoginInProgress(appCtx, true)
        mutex.withLock {
            val list = accounts(appCtx)
            list.firstOrNull { it.uid == target.uid }?.let {
                saveAll(appCtx, SavedAccountList.upsert(list, it.copy(lastUsedAt = System.currentTimeMillis())))
            }
        }
        SwitchResult.Switched
    }

    /**
     * Espera (hasta 20 s) a que se suban los cambios hechos sin internet. Al cambiar de cuenta se
     * borra la base local, así que no se cambia mientras queden cambios sin subir.
     */
    private suspend fun waitForLocalChangesUploaded(context: Context): Boolean {
        if (!SyncWorker.hasPendingLocalChanges(context) && !SyncWorker.isRunning.get()) return true
        runCatching { SyncManager(context).scheduleOfflineSync(immediate = true) }
        val deadline = System.currentTimeMillis() + PENDING_SYNC_WAIT_MS
        while (System.currentTimeMillis() < deadline) {
            delay(1_000L)
            if (!SyncWorker.isRunning.get() && !SyncWorker.hasPendingLocalChanges(context)) return true
        }
        return false
    }

    // ── Quitar ──────────────────────────────────────────────────────────────────────────────────

    /** "Quitar de este teléfono": anula la llave en el servidor y la borra de la lista. */
    suspend fun removeFromPhone(context: Context, uid: String) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val entry = accounts(appCtx).firstOrNull { it.uid == uid } ?: return@withContext
        if (entry.hasKey) {
            val secret = AccountSwitchSecretBox.decrypt(entry.secretCipher, entry.secretIv)
            runCatching { AccountSwitchApi.revoke(entry.keyId, secret) }
        }
        removeLocalOnly(appCtx, uid)
    }

    /** Solo la lista local (la cuenta se borró o la llave ya no sirve). */
    fun removeLocalOnly(context: Context, uid: String) {
        val list = accounts(context)
        if (list.any { it.uid == uid }) saveAll(context, SavedAccountList.remove(list, uid))
        if (list.size <= 1) prefs(context).edit().remove(KEY_PENDING_ADD).apply()
    }

    /**
     * "Cerrar sesión" elegido por el usuario: esta cuenta sale de la lista del teléfono (cerrar
     * sesión debe impedir volver a entrar sin contraseña). Se llama con la sesión todavía activa.
     */
    suspend fun forgetCurrentOnSignOut(context: Context) {
        val uid = currentRealUser()?.uid ?: return
        runCatching { removeFromPhone(context, uid) }
        prefs(context).edit().remove(KEY_PENDING_ADD).apply()
    }

    // ── Mensajes ────────────────────────────────────────────────────────────────────────────────

    val PENDING_SYNC_MESSAGE: String get() =
        tr(com.gomezmart.app.R.string.c_hay_cambios_de_esta_cuenta_que)

    fun friendlyMessage(error: Throwable): String {
        val failure = error as? AccountSwitchFailure
        return when (failure?.code) {
            "NETWORK" -> tr(com.gomezmart.app.R.string.c_sin_conexion_a_internet_conectate_e)
            "SWITCH_NOT_CONFIGURED", "FAILED_PRECONDITION" -> tr(com.gomezmart.app.R.string.c_el_cambio_de_cuenta_aun_no)
            "RATE_LIMITED", "RESOURCE_EXHAUSTED" -> tr(com.gomezmart.app.R.string.c_demasiados_intentos_seguidos_espera_un_m)
            "ACCOUNT_DISABLED" -> tr(com.gomezmart.app.R.string.c_esta_cuenta_esta_deshabilitada)
            null -> error.message?.takeIf { it.isNotBlank() } ?: tr(com.gomezmart.app.R.string.c_no_se_pudo_cambiar_de_cuenta_2)
            else -> failure.message?.takeIf { it.isNotBlank() } ?: tr(com.gomezmart.app.R.string.c_no_se_pudo_cambiar_de_cuenta_2)
        }
    }
}
