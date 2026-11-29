package com.gomezmart.app.util

/**
 * Reglas puras (100 % testeables sin dependencias Android) para la detección adaptativa
 * de nuevas versiones de GoMezMart en Play Store y `app_config/global`.
 */
object AppUpdatePolicy {

    const val SESSION_RESET_AFTER_BACKGROUND_MS = 30L * 60L * 1000L // 30 minutos en segundo plano = nueva sesión
    const val MIN_CHECK_RETRY_INTERVAL_MS = 12_000L
    const val CHECK_TIMEOUT_MS = 4_000L

    enum class UpdateSource {
        PLAY_STORE,
        REMOTE_CONFIG
    }

    data class UpdatePromptCandidate(
        val source: UpdateSource,
        val availableVersionCode: Int,
        val title: String,
        val message: String,
        val storeUrl: String? = null
    )

    fun shouldResetSessionOnForeground(
        lastBackgroundedAtMs: Long,
        nowMs: Long
    ): Boolean {
        if (lastBackgroundedAtMs <= 0L) return false
        return (nowMs - lastBackgroundedAtMs) >= SESSION_RESET_AFTER_BACKGROUND_MS
    }

    fun shouldRunAutoCheck(
        isOnlineValidated: Boolean,
        isBlockingRemoteDialogActive: Boolean,
        isDismissedInCurrentSession: Boolean,
        isPromptCurrentlyShowing: Boolean,
        isCheckInFlight: Boolean,
        lastCheckAttemptMs: Long,
        nowMs: Long
    ): Boolean {
        if (!isOnlineValidated) return false
        if (isBlockingRemoteDialogActive) return false
        if (isDismissedInCurrentSession) return false
        if (isPromptCurrentlyShowing) return false
        if (isCheckInFlight) return false
        if (lastCheckAttemptMs > 0L && (nowMs - lastCheckAttemptMs) < MIN_CHECK_RETRY_INTERVAL_MS) {
            return false
        }
        return true
    }

    fun resolveCandidate(
        currentVersionCode: Int,
        playStoreUpdateAvailable: Boolean,
        playStoreAvailableVersionCode: Int,
        remoteRecommendedVersionCode: Int,
        remoteTitle: String?,
        remoteMessage: String?,
        remoteUrl: String?
    ): UpdatePromptCandidate? {
        val defaultTitle = "¡Nueva versión disponible!"
        val defaultMessage =
            "Actualiza GoMezMart en Google Play para tener las últimas mejoras, funciones y sincronización en tiempo real."

        if (playStoreUpdateAvailable) {
            val resolvedCode = if (playStoreAvailableVersionCode > currentVersionCode) {
                playStoreAvailableVersionCode
            } else {
                maxOf(currentVersionCode + 1, remoteRecommendedVersionCode)
            }
            return UpdatePromptCandidate(
                source = UpdateSource.PLAY_STORE,
                availableVersionCode = resolvedCode,
                title = remoteTitle?.takeIf { it.isNotBlank() } ?: defaultTitle,
                message = remoteMessage?.takeIf { it.isNotBlank() } ?: defaultMessage,
                storeUrl = remoteUrl?.takeIf { it.isNotBlank() }
            )
        }

        if (remoteRecommendedVersionCode > currentVersionCode) {
            return UpdatePromptCandidate(
                source = UpdateSource.REMOTE_CONFIG,
                availableVersionCode = remoteRecommendedVersionCode,
                title = remoteTitle?.takeIf { it.isNotBlank() } ?: defaultTitle,
                message = remoteMessage?.takeIf { it.isNotBlank() } ?: defaultMessage,
                storeUrl = remoteUrl?.takeIf { it.isNotBlank() }
            )
        }

        return null
    }
}
