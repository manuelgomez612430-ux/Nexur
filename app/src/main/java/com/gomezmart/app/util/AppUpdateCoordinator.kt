package com.gomezmart.app.util

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.util.Log
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.Window
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.install.model.UpdateAvailability
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.BuildConfig
import com.gomezmart.app.R
import com.gomezmart.app.Updater
import com.gomezmart.app.network.NetworkConnectivityMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Coordinador global y adaptativo de avisos de actualización de la aplicación.
 *
 * - Se invoca desde `BaseActivity.onResume()` (funciona en cualquier interfaz excepto Splash/Login/Register)
 *   y cuando el teléfono recupera internet estable (`NetworkConnectivityMonitor`).
 * - 100 % seguro en modo offline o internet inestable: verifica `NET_CAPABILITY_VALIDATED`,
 *   aplica timeout estricto de 4 s y nunca muestra errores ni bloquea al usuario en `autoCheck = true`.
 * - Detección dual:
 *    1) Google Play Store (`AppUpdateManager`, automático en cada publicación en Play Store).
 *    2) Respaldo/complemento en `app_config/global` (`recommended_version_code`).
 * - Si el usuario pulsa "Más tarde" o cierra el aviso, no vuelve a interrumpir en la sesión actual;
 *   en la próxima apertura de la app (o tras >30 min en segundo plano) vuelve a avisar hasta que actualice.
 */
object AppUpdateCoordinator {

    private const val TAG = "AppUpdateCoord"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checkInFlight = AtomicBoolean(false)

    @Volatile
    private var activeActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var activeDialog: Dialog? = null

    @Volatile
    private var dismissedInCurrentSession: Boolean = false

    @Volatile
    private var lastCheckAttemptMs: Long = 0L

    @Volatile
    private var lastBackgroundedAtMs: Long = 0L

    @Volatile
    private var networkReconnectHooked: Boolean = false

    private val excludedScreens = setOf(
        "SplashActivity",
        "LoginActivity",
        "RegisterActivity"
    )

    fun onAppBackgrounded() {
        lastBackgroundedAtMs = System.currentTimeMillis()
    }

    fun onAppForegrounded() {
        val now = System.currentTimeMillis()
        if (AppUpdatePolicy.shouldResetSessionOnForeground(lastBackgroundedAtMs, now)) {
            dismissedInCurrentSession = false
            lastCheckAttemptMs = 0L
        }
    }

    fun onActivityResumed(activity: Activity) {
        if (activity::class.java.simpleName in excludedScreens) return
        activeActivityRef = WeakReference(activity)
        ensureNetworkReconnectHook()
        checkForUpdates(activity, autoCheck = true)
    }

    fun onActivityPaused(activity: Activity) {
        if (activeActivityRef?.get() === activity) {
            try {
                if (activeDialog?.isShowing == true) {
                    activeDialog?.dismiss()
                }
            } catch (_: Exception) {}
            activeDialog = null
        }
    }

    private fun ensureNetworkReconnectHook() {
        if (networkReconnectHooked) return
        synchronized(this) {
            if (networkReconnectHooked) return
            networkReconnectHooked = true
            NetworkConnectivityMonitor.registerOnValidatedOnlineListener {
                val act = activeActivityRef?.get() ?: return@registerOnValidatedOnlineListener
                if (!act.isFinishing && !act.isDestroyed && act::class.java.simpleName !in excludedScreens) {
                    checkForUpdates(act, autoCheck = true)
                }
            }
        }
    }

    /**
     * Ejecuta la verificación de actualizaciones.
     * @param autoCheck true = silencioso si offline/inestable y máximo 1 vez por sesión si se descarta;
     *                  false = verificación manual solicitada por el usuario desde Ajustes.
     */
    fun checkForUpdates(activity: Activity, autoCheck: Boolean = true) {
        if (activity.isFinishing || activity.isDestroyed) return

        val appCtx = activity.applicationContext
        val online = NetworkConnectivityMonitor.isCurrentlyOnlineValidated(appCtx)

        if (!online) {
            if (!autoCheck) {
                activity.runOnUiThread {
                    if (!activity.isFinishing && !activity.isDestroyed) {
                        Toast.makeText(
                            activity,
                            "Sin conexión a internet para verificar actualizaciones",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            return
        }

        val now = System.currentTimeMillis()
        if (autoCheck) {
            val allowed = AppUpdatePolicy.shouldRunAutoCheck(
                isOnlineValidated = online,
                isBlockingRemoteDialogActive = AppRemoteConfigGuard.isBlockingDialogShowing(),
                isDismissedInCurrentSession = dismissedInCurrentSession,
                isPromptCurrentlyShowing = activeDialog?.isShowing == true,
                isCheckInFlight = checkInFlight.get(),
                lastCheckAttemptMs = lastCheckAttemptMs,
                nowMs = now
            )
            if (!allowed) return
        } else {
            if (activeDialog?.isShowing == true) return
            if (checkInFlight.get()) return
        }

        if (!checkInFlight.compareAndSet(false, true)) return
        lastCheckAttemptMs = now

        val activityRef = WeakReference(activity)
        scope.launch {
            try {
                // 1) Consulta automática en Google Play Store con timeout estricto de 4 s
                val playResult = withTimeoutOrNull(AppUpdatePolicy.CHECK_TIMEOUT_MS) {
                    queryPlayStoreUpdate(appCtx)
                }

                // 2) Complemento / respaldo desde app_config/global (cacheado + refresh rápido si hace falta)
                val remoteMeta = resolveRemoteUpdateMeta(appCtx, forceRemoteFetch = !autoCheck || playResult == null)

                val candidate = AppUpdatePolicy.resolveCandidate(
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    playStoreUpdateAvailable = playResult?.first == true,
                    playStoreAvailableVersionCode = playResult?.second ?: 0,
                    remoteRecommendedVersionCode = remoteMeta.recommendedVersionCode,
                    remoteTitle = remoteMeta.title,
                    remoteMessage = remoteMeta.message,
                    remoteUrl = remoteMeta.updateUrl
                )

                withContext(Dispatchers.Main) {
                    val act = activityRef.get()
                    if (act == null || act.isFinishing || act.isDestroyed) return@withContext
                    if (AppRemoteConfigGuard.isBlockingDialogShowing()) return@withContext

                    if (candidate != null) {
                        showUpdateDialog(act, candidate)
                    } else if (!autoCheck) {
                        Toast.makeText(
                            act,
                            "Tienes la última versión de GoMezMart instalada ✅",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Verificación de actualización omitida por red/entorno: ${e.message}")
                if (!autoCheck) {
                    withContext(Dispatchers.Main) {
                        val act = activityRef.get()
                        if (act != null && !act.isFinishing && !act.isDestroyed) {
                            Toast.makeText(
                                act,
                                "No se pudo verificar en este momento. Intenta con mejor señal.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } finally {
                checkInFlight.set(false)
            }
        }
    }

    private suspend fun queryPlayStoreUpdate(context: Context): Pair<Boolean, Int>? {
        return suspendCancellableCoroutine { cont ->
            try {
                val manager = AppUpdateManagerFactory.create(context)
                manager.appUpdateInfo
                    .addOnSuccessListener { info ->
                        if (cont.isActive) {
                            val available = info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE
                            cont.resume(available to info.availableVersionCode())
                        }
                    }
                    .addOnFailureListener {
                        if (cont.isActive) {
                            cont.resume(null)
                        }
                    }
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }

    private data class RemoteUpdateMeta(
        val recommendedVersionCode: Int,
        val title: String,
        val message: String,
        val updateUrl: String
    )

    private suspend fun resolveRemoteUpdateMeta(
        context: Context,
        forceRemoteFetch: Boolean
    ): RemoteUpdateMeta {
        var cached = AppRemoteConfigGuard.getCachedRecommendedUpdate(context)
        if (forceRemoteFetch && NetworkConnectivityMonitor.isCurrentlyOnlineValidated(context)) {
            withTimeoutOrNull(AppUpdatePolicy.CHECK_TIMEOUT_MS) {
                try {
                    val snap = FirebaseFirestore.getInstance()
                        .collection("app_config")
                        .document("global")
                        .get()
                        .await()
                    if (snap.exists()) {
                        val recCode = when (val raw = snap.get("recommended_version_code")) {
                            is Number -> raw.toInt()
                            is String -> raw.toIntOrNull() ?: 0
                            else -> 0
                        }
                        val title = snap.getString("recommended_update_title")?.trim()
                            ?: snap.getString("update_title")?.trim().orEmpty()
                        val msg = snap.getString("recommended_update_message")?.trim()
                            ?: snap.getString("update_message")?.trim().orEmpty()
                        val url = snap.getString("update_url")?.trim().orEmpty()
                        cached = AppRemoteConfigGuard.CachedRecommendedUpdate(
                            recommendedVersionCode = recCode,
                            title = title,
                            message = msg,
                            updateUrl = url
                        )
                    }
                } catch (_: Exception) {}
            }
        }
        return RemoteUpdateMeta(
            recommendedVersionCode = cached.recommendedVersionCode,
            title = cached.title,
            message = cached.message,
            updateUrl = cached.updateUrl
        )
    }

    fun showUpdateDialog(
        activity: Activity,
        candidate: AppUpdatePolicy.UpdatePromptCandidate
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (activeDialog?.isShowing == true) return

        try {
            val dialog = Dialog(activity)
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
            val view = LayoutInflater.from(activity).inflate(R.layout.dialog_app_update_available, null)
            dialog.setContentView(view)
            dialog.setCancelable(true)
            dialog.setCanceledOnTouchOutside(true)

            dialog.window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }

            val tvTitle = view.findViewById<TextView>(R.id.tvUpdateDialogTitle)
            val tvMessage = view.findViewById<TextView>(R.id.tvUpdateDialogMessage)
            val nexiAvatar = view.findViewById<NexiAvatarView>(R.id.nexiUpdateAvatar)
            val btnNow = view.findViewById<MaterialButton>(R.id.btnUpdateNow)
            val btnLater = view.findViewById<MaterialButton>(R.id.btnUpdateLater)
            val btnClose = view.findViewById<TextView>(R.id.btnCloseUpdateDialog)

            tvTitle?.text = candidate.title
            tvMessage?.text = candidate.message
            nexiAvatar?.setMood(NexiAvatarView.Mood.HAPPY)

            val dismissForSession = {
                dismissedInCurrentSession = true
                try {
                    dialog.dismiss()
                } catch (_: Exception) {}
            }

            btnNow?.setOnClickListener {
                dismissedInCurrentSession = true
                try {
                    dialog.dismiss()
                } catch (_: Exception) {}
                Updater.openPlayStore(activity, candidate.storeUrl)
            }

            btnLater?.setOnClickListener { dismissForSession() }
            btnClose?.setOnClickListener { dismissForSession() }
            dialog.setOnCancelListener { dismissedInCurrentSession = true }
            dialog.setOnDismissListener {
                if (activeDialog === dialog) {
                    activeDialog = null
                }
            }

            activeDialog = dialog
            dialog.show()
        } catch (e: Exception) {
            Log.e(TAG, "Error mostrando tarjeta de actualización: ${e.message}")
        }
    }
}
