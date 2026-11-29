package com.gomezmart.app.network

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.gomezmart.app.util.ChatBackupManager
import java.util.concurrent.TimeUnit

/**
 * Worker encargado de respaldar automáticamente el texto cifrado de chats en la nube
 * (tanto de forma incremental con debounce tras enviar/recibir mensajes, como periódicamente).
 */
class ChatBackupWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val uid = com.gomezmart.app.util.ChatRelayManager.getCurrentUid() ?: return Result.success()
        if (!ChatBackupManager.isBackupEnabled(applicationContext, uid)) {
            return Result.success()
        }

        val forceTextOnly = inputData.getBoolean(KEY_FORCE_TEXT_ONLY, false)
        return when (ChatBackupManager.performBackup(applicationContext, forceTextOnly = forceTextOnly)) {
            is ChatBackupManager.BackupOutcome.Success,
            is ChatBackupManager.BackupOutcome.NothingToBackup -> Result.success()
            is ChatBackupManager.BackupOutcome.QuotaExceeded -> {
                // Si falló con multimedia, intentar al menos respaldo de texto ligero (pocos KB)
                if (!forceTextOnly) {
                    ChatBackupManager.performBackup(applicationContext, forceTextOnly = true)
                }
                applicationContext.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("chat_backup_quota_warning", true).apply()
                Result.success()
            }
            is ChatBackupManager.BackupOutcome.Error -> {
                if (runAttemptCount < 3) Result.retry() else Result.failure()
            }
        }
    }

    companion object {
        private const val UNIQUE_WORK_NAME = "periodic_chat_backup_work"
        private const val DEBOUNCED_WORK_NAME = "debounced_chat_text_backup_work"
        private const val KEY_FORCE_TEXT_ONLY = "force_text_only"

        /**
         * Agenda un respaldo incremental ligero (solo texto cifrado ~KB) con debounce de 15 s
         * para proteger los mensajes recién enviados o recibidos sin saturar la red.
         */
        fun enqueueDebouncedTextBackup(context: Context) {
            val uid = com.gomezmart.app.util.ChatRelayManager.getCurrentUid() ?: return
            if (!ChatBackupManager.isBackupEnabled(context, uid)) return
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val request = OneTimeWorkRequestBuilder<ChatBackupWorker>()
                    .setInitialDelay(15, TimeUnit.SECONDS)
                    .setConstraints(constraints)
                    .setInputData(workDataOf(KEY_FORCE_TEXT_ONLY to !ChatBackupManager.isIncludeMedia(context, uid)))
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    .enqueueUniqueWork(DEBOUNCED_WORK_NAME, ExistingWorkPolicy.REPLACE, request)
            } catch (_: Exception) {}
        }

        fun syncSchedule(
            context: Context,
            enabled: Boolean,
            frequency: String,
            wifiOnly: Boolean
        ) {
            val wm = WorkManager.getInstance(context.applicationContext)
            if (!enabled || frequency == ChatBackupManager.FREQ_MANUAL) {
                wm.cancelUniqueWork(UNIQUE_WORK_NAME)
                return
            }

            val intervalDays = if (frequency == ChatBackupManager.FREQ_WEEKLY) 7L else 1L
            val networkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(networkType)
                .setRequiresBatteryNotLow(true)
                .build()

            val request = PeriodicWorkRequestBuilder<ChatBackupWorker>(intervalDays, TimeUnit.DAYS)
                .setConstraints(constraints)
                .build()

            wm.enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
