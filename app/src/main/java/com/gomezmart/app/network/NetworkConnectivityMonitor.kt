package com.gomezmart.app.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import com.gomezmart.app.SyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Monitor reactivo de conectividad REALMENTE validada (`NET_CAPABILITY_INTERNET` +
 * `NET_CAPABILITY_VALIDATED`) con debounce de 1.5 s para redes móviles inestables.
 *
 * Cuando el teléfono recupera internet estable:
 *  1. Dispara la subida inmediata de la cola offline (`SyncWorker`).
 *  2. Notifica a listeners registrados (motor tiempo real + verificador de actualizaciones).
 */
object NetworkConnectivityMonitor {

    private const val TAG = "NetConnMonitor"
    private const val RECONNECT_DEBOUNCE_MS = 1_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _isOnlineValidated = MutableStateFlow(false)
    val isOnlineValidated: StateFlow<Boolean> = _isOnlineValidated.asStateFlow()

    private val validatedReconnectListeners = CopyOnWriteArraySet<() -> Unit>()

    @Volatile
    private var initialized = false

    @Volatile
    private var appContextRef: Context? = null

    @Volatile
    private var reconnectDebounceJob: Job? = null

    fun init(context: Context) {
        if (initialized) return
        synchronized(this) {
            if (initialized) return
            val appCtx = context.applicationContext
            appContextRef = appCtx
            _isOnlineValidated.value = isCurrentlyOnlineValidated(appCtx)

            try {
                val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                if (cm != null) {
                    cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                        override fun onAvailable(network: Network) {
                            evaluateAndDispatch(appCtx, cm.getNetworkCapabilities(network))
                        }

                        override fun onCapabilitiesChanged(
                            network: Network,
                            networkCapabilities: NetworkCapabilities
                        ) {
                            evaluateAndDispatch(appCtx, networkCapabilities)
                        }

                        override fun onLost(network: Network) {
                            val stillOnline = isCurrentlyOnlineValidated(appCtx)
                            _isOnlineValidated.value = stillOnline
                            if (!stillOnline) {
                                reconnectDebounceJob?.cancel()
                            }
                        }

                        override fun onUnavailable() {
                            _isOnlineValidated.value = false
                            reconnectDebounceJob?.cancel()
                        }
                    })
                }
                initialized = true
            } catch (e: Exception) {
                Log.e(TAG, "Error registering network callback: ${e.message}")
            }
        }
    }

    fun registerOnValidatedOnlineListener(listener: () -> Unit): () -> Unit {
        validatedReconnectListeners.add(listener)
        return { validatedReconnectListeners.remove(listener) }
    }

    fun isCurrentlyOnlineValidated(context: Context): Boolean {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeNetwork = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(activeNetwork) ?: return false
            hasValidatedInternet(caps)
        } catch (_: Exception) {
            false
        }
    }

    private fun hasValidatedInternet(caps: NetworkCapabilities?): Boolean {
        if (caps == null) return false
        val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        return hasInternet && isValidated
    }

    private fun evaluateAndDispatch(appCtx: Context, caps: NetworkCapabilities?) {
        val wasOnline = _isOnlineValidated.value
        val nowOnline = hasValidatedInternet(caps)
        _isOnlineValidated.value = nowOnline

        if (!wasOnline && nowOnline) {
            reconnectDebounceJob?.cancel()
            reconnectDebounceJob = scope.launch {
                delay(RECONNECT_DEBOUNCE_MS)
                if (!isCurrentlyOnlineValidated(appCtx)) return@launch
                Log.d(TAG, "Conexión estable validada: disparando sincronización offline y listeners.")
                try {
                    SyncManager(appCtx).scheduleOfflineSync(immediate = true)
                } catch (e: Exception) {
                    Log.e(TAG, "Error scheduling sync on reconnect: ${e.message}")
                }
                validatedReconnectListeners.forEach { listener ->
                    try {
                        listener()
                    } catch (e: Exception) {
                        Log.e(TAG, "Error in reconnect listener: ${e.message}")
                    }
                }
            }
        } else if (!nowOnline) {
            reconnectDebounceJob?.cancel()
        }
    }
}
