package com.gomezmart.app

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.preference.PreferenceManager
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.google.android.play.core.splitcompat.SplitCompat
import com.google.firebase.FirebaseApp
import com.gomezmart.app.data.CartManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration as OSMConfig
import java.io.File

class GomezmartApplication : Application() {
    companion object {
        private const val INTERNAL_INTENT_PREFS = "InternalIntentPrefs"
        private const val KEY_INTERNAL_INTENT_TOKEN = "internal_launch_token"
        const val EXTRA_INTERNAL_LAUNCH_TOKEN = "INTERNAL_LAUNCH_TOKEN"

        @Volatile
        private var cachedInternalIntentToken: String? = null
        private val tokenLock = Any()

        /**
         * Secreto privado por instalación para autenticar PendingIntents internos (p. ej. notificaciones
         * de chat que reenvían hacia ChatActivity vía SplashActivity). Sobrevive a cold starts y se
         * rota al cerrar sesión para invalidar notificaciones previas.
         */
        fun getInternalIntentToken(context: Context): String {
            cachedInternalIntentToken?.let { return it }
            synchronized(tokenLock) {
                cachedInternalIntentToken?.let { return it }
                val prefs = context.applicationContext.getSharedPreferences(INTERNAL_INTENT_PREFS, Context.MODE_PRIVATE)
                val existing = prefs.getString(KEY_INTERNAL_INTENT_TOKEN, null)?.takeIf { it.length >= 32 }
                if (existing != null) {
                    cachedInternalIntentToken = existing
                    return existing
                }
                val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                val created = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                prefs.edit().putString(KEY_INTERNAL_INTENT_TOKEN, created).commit()
                cachedInternalIntentToken = created
                return created
            }
        }

        fun rotateInternalIntentToken(context: Context) {
            synchronized(tokenLock) {
                val bytes = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
                val created = android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
                context.applicationContext.getSharedPreferences(INTERNAL_INTENT_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_INTERNAL_INTENT_TOKEN, created)
                    .commit()
                cachedInternalIntentToken = created
            }
        }

        fun attachInternalIntentToken(context: Context, intent: android.content.Intent): android.content.Intent {
            intent.putExtra(EXTRA_INTERNAL_LAUNCH_TOKEN, getInternalIntentToken(context))
            return intent
        }

        fun hasValidInternalIntentToken(context: Context, intent: android.content.Intent?): Boolean {
            val provided = intent?.getStringExtra(EXTRA_INTERNAL_LAUNCH_TOKEN)?.takeIf { it.isNotBlank() } ?: return false
            val expected = getInternalIntentToken(context)
            return java.security.MessageDigest.isEqual(
                provided.toByteArray(Charsets.UTF_8),
                expected.toByteArray(Charsets.UTF_8)
            )
        }

        @Volatile
        private var isOsmConfigured = false
        private val osmLock = Any()

        fun ensureOsmConfigured(context: Context) {
            if (isOsmConfigured) return
            synchronized(osmLock) {
                if (isOsmConfigured) return
                try {
                    val appContext = context.applicationContext
                    val osmConfig = OSMConfig.getInstance()
                    osmConfig.userAgentValue = appContext.packageName

                    @Suppress("DEPRECATION")
                    val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
                    osmConfig.load(appContext, prefs)

                    // Redirigir el almacenamiento de mapas a la caché interna para evitar bloqueos en Redmi/MIUI
                    val basePath = File(appContext.cacheDir, "osmdroid")
                    if (!basePath.exists()) basePath.mkdirs()
                    osmConfig.osmdroidBasePath = basePath

                    val tilePath = File(basePath, "tiles")
                    if (!tilePath.exists()) tilePath.mkdirs()
                    osmConfig.osmdroidTileCache = tilePath
                    isOsmConfigured = true
                } catch (e: Exception) {
                    Log.e("GomezmartApp", "OSMConfig error: ${e.message}")
                }
            }
        }
    }

    private fun reportStartupError(step: String, e: Exception) {
        Log.e("GomezmartApp", "Startup step '$step' failed: ${e.message}", e)
        try {
            com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance().apply {
                log("Startup step failed: $step")
                recordException(e)
            }
        } catch (_: Exception) {}
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        SplitCompat.install(this)
        // Textos del código en el idioma elegido (ver util/Tr).
        com.gomezmart.app.util.Tr.init(this)
    }

    override fun onCreate() {
        super.onCreate()
        com.gomezmart.app.util.CurrencyViewFixer.install(this)
        com.gomezmart.app.util.CurrencyManager.healStoredSymbol(this)
        // Al arrancar el proceso no hay ningún chat abierto. Si la app se cerró con un chat en pantalla, la
        // marca podía quedar guardada y ese chat dejaba de avisar (y sus mensajes llegaban como leídos).
        try {
            getSharedPreferences("AppPrefs", MODE_PRIVATE).edit().remove("current_chat_id").commit()
        } catch (_: Exception) {}

        try {
            FirebaseApp.initializeApp(this)
            val appCheck = com.google.firebase.appcheck.FirebaseAppCheck.getInstance()
            appCheck.installAppCheckProviderFactory(AppCheckProvider.factory())
            com.gomezmart.app.util.AppCheckHeaderHelper.prewarm()
            try {
                val crashlytics = com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                crashlytics.setCrashlyticsCollectionEnabled(true)
                crashlytics.setCustomKey("app_version_name", BuildConfig.VERSION_NAME)
                crashlytics.setCustomKey("app_version_code", BuildConfig.VERSION_CODE)
            } catch (_: Exception) {}
        } catch (e: Exception) {
            Log.e("GomezmartApp", "FirebaseApp init error: ${e.message}")
        }

        // Canales de notificación con sonido propio (y retiro de los canales antiguos sin sonido de marca).
        // Se hace al arrancar para que también los push que muestra el sistema (app en segundo plano)
        // encuentren su canal. Los sonidos de la app se precargan para que suenen al instante.
        try {
            com.gomezmart.app.util.NotificationSounds.ensureChannels(this)
            com.gomezmart.app.util.AppSounds.preload(this)
        } catch (e: Exception) {
            Log.w("GomezmartApp", "Sonidos no inicializados: ${e.message}")
        }

        // Recordatorios diarios (cobranzas, pagos, gastos, herramientas, compromisos y resumen de la mañana).
        ReminderScheduler.schedule(this)
        com.gomezmart.app.util.NexiInsightsWorker.schedule(this)

        // Forzar modo claro en toda la aplicación (Safe point)
        try {
            AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO)
        } catch (e: Exception) {
            Log.e("GomezmartApp", "NightMode error: ${e.message}")
        }

        // Monitor reactivo de conectividad real (NET_CAPABILITY_VALIDATED)
        com.gomezmart.app.network.NetworkConnectivityMonitor.init(this)
        com.gomezmart.app.network.NetworkConnectivityMonitor.registerOnValidatedOnlineListener {
            com.gomezmart.app.sync.BusinessRealtimeSyncEngine.onNetworkReconnected(applicationContext)
        }
        try {
            com.google.firebase.auth.FirebaseAuth.getInstance().addAuthStateListener { firebaseAuth ->
                val u = firebaseAuth.currentUser
                if (u == null || u.isAnonymous) {
                    com.gomezmart.app.sync.BusinessRealtimeSyncEngine.stopAll()
                    com.gomezmart.app.sync.PendingSettingsSyncStore.clear(applicationContext)
                }
            }
        } catch (_: Exception) {}

        // Bloquear orientación en vertical (Portrait), registrar breadcrumbs en Crashlytics
        // y coordinar el ciclo de vida foreground/background para sync tiempo real + actualizaciones
        var startedActivitiesCount = 0
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                if (!activity.javaClass.name.contains("GmsBarcodeScanning")) {
                    try {
                        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                    } catch (_: Exception) {}
                }
            }
            override fun onActivityStarted(activity: Activity) {
                if (startedActivitiesCount == 0) {
                    com.gomezmart.app.util.AppUpdateCoordinator.onAppForegrounded()
                }
                startedActivitiesCount++
            }
            override fun onActivityResumed(activity: Activity) {
                try {
                    val screenName = activity.javaClass.simpleName
                    val crashlytics = com.google.firebase.crashlytics.FirebaseCrashlytics.getInstance()
                    crashlytics.setCustomKey("last_screen", screenName)
                    crashlytics.log("Screen resumed: $screenName")
                } catch (_: Exception) {}
                // Buzón de chat activo en cualquier pantalla mientras la app está abierta (no hace nada si
                // ya está activo para esta cuenta o si no hay sesión).
                try {
                    com.gomezmart.app.util.ChatRelayManager.onAppForegrounded(activity.applicationContext)
                } catch (_: Exception) {}
            }
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivityStopped(activity: Activity) {
                startedActivitiesCount = (startedActivitiesCount - 1).coerceAtLeast(0)
                if (startedActivitiesCount == 0 && !activity.isChangingConfigurations) {
                    com.gomezmart.app.sync.BusinessRealtimeSyncEngine.onAppBackgrounded()
                    com.gomezmart.app.util.AppUpdateCoordinator.onAppBackgrounded()
                    com.gomezmart.app.util.ChatRelayManager.onAppBackgrounded()
                }
            }
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })

        // Mover I/O de arranque (carrito, osmdroid, Room y SyncManager) fuera del hilo principal
        try {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    CartManager.load(applicationContext)
                } catch (e: Exception) {
                    Log.e("GomezmartApp", "CartManager load error: ${e.message}")
                }

                ensureOsmConfigured(applicationContext)

                // Re-enviar deferredUninstall a Google Play para cualquier módulo previamente desinstalado
                try {
                    com.gomezmart.app.utils.DynamicModuleManager(applicationContext).reapplyPendingUninstalls()
                } catch (_: Exception) {}

                // Cada paso va en su propio try: si uno falla, los demás siguen ejecutándose
                // y el error queda registrado en Logcat y Crashlytics.
                try {
                    val db = com.gomezmart.app.data.AppDatabase.getDatabase(applicationContext)
                    db.loanDao().sanitizeAllLoans()
                } catch (e: Exception) {
                    reportStartupError("sanitizeAllLoans", e)
                }
                try {
                    // Migrar chats heredados de AppDatabase -> gomezmart_chats.db dedicada antes de abrir Mensajes
                    com.gomezmart.app.data.ChatDatabaseMigrator.migrateFromLegacyAppDatabaseIfNeeded(applicationContext)
                } catch (e: Exception) {
                    reportStartupError("ChatDatabaseMigrator", e)
                }
                try {
                    SyncManager(applicationContext).scheduleOfflineSync()
                } catch (e: Exception) {
                    reportStartupError("scheduleOfflineSync", e)
                }

                // Si la base local tuvo que ser recreada (actualización desde una
                // versión muy antigua), la nube conserva la copia: se avisa al
                // usuario para que no se preocupe y no vuelva a perder datos.
                try {
                    val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
                    if (prefs.getBoolean("db_was_recreated", false)) {
                        prefs.edit().putBoolean("db_was_recreated", false).apply()
                    }
                } catch (ignored: Exception) {}
            }
        } catch (ignored: Exception) {}
    }
}
