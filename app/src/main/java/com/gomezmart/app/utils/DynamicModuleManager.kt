package com.gomezmart.app.utils

import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.google.android.play.core.splitinstall.SplitInstallManager
import com.google.android.play.core.splitinstall.SplitInstallManagerFactory
import com.google.android.play.core.splitinstall.SplitInstallRequest
import com.google.android.play.core.splitinstall.SplitInstallStateUpdatedListener
import com.google.android.play.core.splitinstall.model.SplitInstallErrorCode
import com.google.android.play.core.splitinstall.model.SplitInstallSessionStatus
import com.gomezmart.app.util.tr

enum class DynamicFeatureModule(val moduleName: String, val entryActivityClass: String) {
    HOTEL("feature_hotel", "com.gomezmart.feature_hotel.HotelToolsActivity"),
    LOANS("feature_loans", "com.gomezmart.feature_loans.LoansClientsActivity"),
    PRODUCTS("feature_products", "com.gomezmart.feature_products.InventarioActivity")
}

class DynamicModuleManager(private val context: Context) {

    private val splitInstallManager: SplitInstallManager = SplitInstallManagerFactory.create(context)

    fun isSplitInstalledOnDevice(module: DynamicFeatureModule): Boolean {
        // A. Verificación nativa por PackageInfo.splitNames
        try {
            val packageInfo = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    context.packageName,
                    android.content.pm.PackageManager.PackageInfoFlags.of(0)
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            val splitNames = packageInfo.splitNames
            if (splitNames != null && splitNames.contains(module.moduleName)) {
                return true
            }
        } catch (_: Throwable) {}

        // B. Verificación por ClassLoader
        try {
            Class.forName(module.entryActivityClass)
            return true
        } catch (_: Throwable) {}

        try {
            context.classLoader.loadClass(module.entryActivityClass)
            return true
        } catch (_: Throwable) {}

        // C. SplitInstallManager (protegido contra dispositivos sin GMS o Play Core roto)
        try {
            if (splitInstallManager.installedModules.contains(module.moduleName)) {
                return true
            }
        } catch (_: Throwable) {}

        return false
    }

    fun isModuleInstalled(module: DynamicFeatureModule): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        // 1. Si el usuario lo desinstaló explícitamente en la app, RESPETAR la desinstalación siempre
        val isLocallyUninstalled = prefs.getBoolean("uninstalled_${module.moduleName}", false)
        if (isLocallyUninstalled) return false

        // 2. Verificación nativa en el dispositivo o en ClassLoader (criterio definitivo)
        if (isSplitInstalledOnDevice(module)) {
            if (!prefs.getBoolean("installed_${module.moduleName}", false)) {
                prefs.edit().putBoolean("installed_${module.moduleName}", true).commit()
            }
            return true
        }

        // Si no está físicamente en el dispositivo, no se puede ejecutar
        return false
    }

    fun hasAnyModuleInstalled(): Boolean {
        return DynamicFeatureModule.entries.any { isModuleInstalled(it) }
    }

    fun firstInstalledBusinessType(): String? {
        return when {
            isModuleInstalled(DynamicFeatureModule.PRODUCTS) -> "PRODUCTS"
            isModuleInstalled(DynamicFeatureModule.HOTEL) -> "HOTEL"
            isModuleInstalled(DynamicFeatureModule.LOANS) -> "LOANS"
            else -> null
        }
    }

    /** Sistemas (PRODUCTS, HOTEL, LOANS) instalados en este teléfono. */
    fun installedBusinessTypes(): List<String> {
        return DynamicFeatureModule.entries.filter { isModuleInstalled(it) }.map { businessTypeOf(it) }
    }

    /**
     * Valida el sistema guardado en `BusinessPrefs.business_type` contra lo instalado (ver
     * [com.gomezmart.app.util.ActiveSystemPolicy]). Si ya no está instalado lo cambia por otro instalado; si no
     * hay ninguno, borra el guardado para que nunca se abra un sistema no instalado. Devuelve el sistema válido
     * o null (ir al Mercado o al selector).
     */
    fun resolveActiveBusinessType(): String? {
        val bizPrefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val saved = bizPrefs.getString("business_type", null)
        val configured = com.gomezmart.app.util.ActiveSystemPolicy.ALL_SYSTEMS.filter {
            !bizPrefs.getString("${it}_name", null).isNullOrBlank()
        }
        val resolved = com.gomezmart.app.util.ActiveSystemPolicy.resolve(saved, installedBusinessTypes(), configured)
        if (resolved != saved) {
            val edit = bizPrefs.edit()
            if (resolved == null) edit.remove("business_type") else edit.putString("business_type", resolved)
            edit.commit()
        }
        return resolved
    }

    /**
     * Marca un módulo como desinstalado de forma síncrona e inmediata, cancela cualquier
     * sesión de descarga pendiente en Play Core y solicita la eliminación definitiva del split APK.
     */
    fun uninstallModule(module: DynamicFeatureModule) {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean("uninstalled_${module.moduleName}", true)
            .putBoolean("installed_${module.moduleName}", false)
            .commit()

        // Cancelar cualquier descarga o instalación pendiente de este módulo para evitar reinstalación automática
        try {
            splitInstallManager.sessionStates.addOnSuccessListener { states ->
                states.forEach { state ->
                    if (state.moduleNames().contains(module.moduleName)) {
                        val status = state.status()
                        if (status == SplitInstallSessionStatus.PENDING ||
                            status == SplitInstallSessionStatus.DOWNLOADING ||
                            status == SplitInstallSessionStatus.REQUIRES_USER_CONFIRMATION
                        ) {
                            try {
                                splitInstallManager.cancelInstall(state.sessionId())
                            } catch (_: Exception) {}
                        }
                    }
                }
            }
        } catch (_: Exception) {}

        // Solicitar a Google Play la desinstalación diferida definitiva del split APK
        try {
            splitInstallManager.deferredUninstall(listOf(module.moduleName))
        } catch (_: Exception) {}
    }

    /**
     * Desinstala un sistema de este teléfono sin dejar rastro (ver [com.gomezmart.app.util.SystemUninstallPlan]):
     * quita el módulo (Play Core), su estado de interfaz local, lo saca del orden reciente, cambia el sistema
     * activo a otro instalado o deja la interfaz en el Mercado si no queda ninguno, y en el perfil de la nube
     * deja de figurar como sistema activo. NO borra datos del negocio ni `activeModules`.
     * Devuelve el resultado para que la pantalla decida a dónde ir.
     */
    fun uninstallSystemCompletely(module: DynamicFeatureModule): com.gomezmart.app.util.SystemUninstallPlan.Result {
        val type = businessTypeOf(module)
        uninstallModule(module)

        val bizPrefs = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
        val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val configured = com.gomezmart.app.util.ActiveSystemPolicy.ALL_SYSTEMS.filter {
            !bizPrefs.getString("${it}_name", null).isNullOrBlank()
        }
        val result = com.gomezmart.app.util.SystemUninstallPlan.plan(
            uninstalled = type,
            savedActive = bizPrefs.getString("business_type", null),
            remainingInstalled = installedBusinessTypes(),
            configured = configured,
            recentOrder = bizPrefs.getString("recent_systems_order", null).orEmpty().split(",")
        )

        bizPrefs.edit().apply {
            if (result.newActive == null) remove("business_type") else putString("business_type", result.newActive)
            if (result.recentOrder.isEmpty()) remove("recent_systems_order")
            else putString("recent_systems_order", result.recentOrder.joinToString(","))
            result.businessPrefKeysToRemove.forEach { remove(it) }
        }.commit()
        appPrefs.edit().apply {
            result.appPrefFlagsToReset.forEach { putBoolean(it, false) }
            if (result.goToMarket) putString("last_active_interface", "MARKET")
        }.commit()

        syncCloudActiveSystemAfterUninstall(type)
        return result
    }

    /** Si el perfil de la nube muestra el sistema desinstalado como activo, lo cambia al que quedó (o lo borra). */
    private fun syncCloudActiveSystemAfterUninstall(type: String) {
        try {
            val user = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser ?: return
            if (user.isAnonymous) return
            val ref = com.google.firebase.firestore.FirebaseFirestore.getInstance().collection("users").document(user.uid)
            ref.get().addOnSuccessListener { snap ->
                val cloudPlan = com.gomezmart.app.util.SystemUninstallPlan.plan(
                    uninstalled = type,
                    savedActive = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).getString("business_type", null),
                    remainingInstalled = installedBusinessTypes(),
                    cloudActive = snap.getString("active_business_type")
                )
                val newCloud = cloudPlan.cloudActiveBusinessType ?: return@addOnSuccessListener
                val value: Any = if (newCloud.isEmpty()) com.google.firebase.firestore.FieldValue.delete() else newCloud
                ref.update("active_business_type", value)
            }
        } catch (_: Exception) {}
    }

    /**
     * Re-envía la solicitud de deferredUninstall a Google Play en cada inicio de la app
     * para cualquier módulo que el usuario desinstaló y cuyo split APK aún siga pendiente de purga.
     */
    fun reapplyPendingUninstalls() {
        try {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val installedInPlay = try { splitInstallManager.installedModules } catch (_: Exception) { emptySet() }
            val pending = DynamicFeatureModule.entries
                .filter { module ->
                    prefs.getBoolean("uninstalled_${module.moduleName}", false) &&
                        installedInPlay.contains(module.moduleName)
                }
                .map { it.moduleName }
            if (pending.isNotEmpty()) {
                splitInstallManager.deferredUninstall(pending)
            }
        } catch (_: Exception) {}
    }

    private fun markModuleInstalled(module: DynamicFeatureModule) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putBoolean("uninstalled_${module.moduleName}", false)
            .putBoolean("installed_${module.moduleName}", true)
            .commit()
    }

    fun launchOrDownloadModule(
        module: DynamicFeatureModule,
        autoLaunchOnSuccess: Boolean = true,
        onProgress: (progressPercent: Int) -> Unit = {},
        onSuccess: () -> Unit = {},
        onError: (message: String) -> Unit = {}
    ) {
        val bType = when (module) {
            DynamicFeatureModule.HOTEL -> "HOTEL"
            DynamicFeatureModule.LOANS -> "LOANS"
            else -> "PRODUCTS"
        }

        // Si ya está físicamente en el dispositivo (split APK aún presente antes de purga de Play o build local)
        if (isSplitInstalledOnDevice(module)) {
            // Si antes se pidió a Google Play quitar este módulo (deferredUninstall), esa orden sigue pendiente
            // aunque el archivo aún esté en el teléfono, y Play lo borra en la próxima actualización de la app.
            // Volver a pedir la instalación registra que el usuario lo quiere y deja el módulo en su lugar.
            if (context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .getBoolean("uninstalled_${module.moduleName}", false)
            ) {
                try {
                    splitInstallManager.startInstall(SplitInstallRequest.newBuilder().addModule(module.moduleName).build())
                } catch (_: Exception) {}
            }
            // Cambiar a un sistema que ya estaba activado no es una instalación nueva: el aviso
            // "¡Tu sistema ha sido activado!" sale una sola vez por sistema (se reinicia al desinstalarlo).
            val modulePrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val alreadyActivated = modulePrefs.getBoolean("installed_${module.moduleName}", false) &&
                !modulePrefs.getBoolean("uninstalled_${module.moduleName}", false)
            val handler = android.os.Handler(android.os.Looper.getMainLooper())
            handler.postDelayed({ onProgress(35) }, 150)
            handler.postDelayed({ onProgress(75) }, 350)
            handler.postDelayed({
                markModuleInstalled(module)
                if (!alreadyActivated) {
                    context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).edit()
                        .putBoolean("just_installed_module", true)
                        .putBoolean("just_installed_module_$bType", true)
                        .putBoolean("has_shown_guest_system_welcome_$bType", false)
                        .commit()
                }
                onProgress(100)
                if (autoLaunchOnSuccess) {
                    launchModuleEntry(module)
                }
                onSuccess()
            }, 600)
            return
        }

        val request = SplitInstallRequest.newBuilder()
            .addModule(module.moduleName)
            .build()

        var listener: SplitInstallStateUpdatedListener? = null
        listener = SplitInstallStateUpdatedListener { state ->
            when (state.status()) {
                SplitInstallSessionStatus.DOWNLOADING -> {
                    val total = state.totalBytesToDownload()
                    val downloaded = state.bytesDownloaded()
                    val progress = if (total > 0) ((downloaded * 100) / total).toInt() else 0
                    onProgress(progress)
                }
                SplitInstallSessionStatus.INSTALLING -> {
                    onProgress(100)
                }
                SplitInstallSessionStatus.INSTALLED -> {
                    listener?.let { splitInstallManager.unregisterListener(it) }
                    markModuleInstalled(module)

                    context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).edit()
                        .putBoolean("just_installed_module", true)
                        .putBoolean("just_installed_module_$bType", true)
                        .putBoolean("has_shown_guest_system_welcome_$bType", false)
                        .commit()

                    if (autoLaunchOnSuccess) {
                        launchModuleEntry(module)
                    }
                    onSuccess()
                }
                SplitInstallSessionStatus.FAILED -> {
                    listener?.let { splitInstallManager.unregisterListener(it) }
                    val errorCode = state.errorCode()
                    val msg = if (errorCode == SplitInstallErrorCode.APP_NOT_OWNED) {
                        "Para instalar este módulo adicional, la aplicación debe estar instalada desde Google Play Store."
                    } else {
                        "Error de instalación (código: $errorCode)"
                    }
                    onError(msg)
                }
                SplitInstallSessionStatus.CANCELED -> {
                    listener?.let { splitInstallManager.unregisterListener(it) }
                    onError("Descarga cancelada")
                }
                else -> {}
            }
        }

        splitInstallManager.registerListener(listener)

        splitInstallManager.startInstall(request)
            .addOnFailureListener { exception ->
                listener?.let { splitInstallManager.unregisterListener(it) }
                val errorMsg = exception.message ?: ""
                val msg = if (errorMsg.contains("-15")) {
                    "Para instalar este módulo adicional, la aplicación debe estar instalada desde Google Play Store."
                } else {
                    errorMsg.ifEmpty { "Error al iniciar instalación desde Google Play" }
                }
                onError(msg)
            }
    }

    companion object {
        const val PREFS_NAME = "DynamicModulesPrefs"

        fun businessTypeOf(module: DynamicFeatureModule): String = when (module) {
            DynamicFeatureModule.HOTEL -> "HOTEL"
            DynamicFeatureModule.LOANS -> "LOANS"
            DynamicFeatureModule.PRODUCTS -> "PRODUCTS"
        }
    }

    fun launchModuleEntry(module: DynamicFeatureModule) {
        try {
            val bType = when (module) {
                DynamicFeatureModule.HOTEL -> "HOTEL"
                DynamicFeatureModule.LOANS -> "LOANS"
                DynamicFeatureModule.PRODUCTS -> "PRODUCTS"
            }
            context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE).edit()
                .putString("business_type", bType)
                .apply()
            context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).edit()
                .putString("last_active_interface", "BUSINESS")
                .apply()

            val intent = Intent(context, com.gomezmart.app.MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            }
            context.startActivity(intent)
            if (context is android.app.Activity) {
                context.finish()
            }
        } catch (_: Exception) {
            Toast.makeText(context, tr(com.gomezmart.app.R.string.c_no_se_pudo_iniciar_el_modulo_2, module.moduleName), Toast.LENGTH_SHORT).show()
        }
    }
}