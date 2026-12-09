package com.gomezmart.app.network

import android.content.Context
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.gomezmart.app.util.ChatRelayManager
import java.util.concurrent.TimeUnit

/**
 * Worker de bandeja de salida (Outbox) que garantiza la entrega automática de mensajes
 * guardados localmente en estado PENDING (reloj) apenas el dispositivo recupera internet.
 */
class ChatOutboxWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        return try {
            val remaining = ChatRelayManager.flushPendingOutbox(applicationContext)
            if (remaining > 0 && runAttemptCount < 5) {
                Log.d(TAG, "Quedan $remaining mensajes pendientes, reintentando con backoff...")
                Result.retry()
            } else {
                Result.success()
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Error en ChatOutboxWorker: ${e.message}")
            if (runAttemptCount < 5) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val TAG = "ChatOutboxWorker"
        private const val WORK_NAME = "chat_outbox_flush_once"

        fun enqueueNow(context: Context) {
            try {
                val constraints = Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build()
                val req = OneTimeWorkRequestBuilder<ChatOutboxWorker>()
                    .setConstraints(constraints)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext)
                    // APPEND_OR_REPLACE: antes REPLACE cancelaba el Worker que estaba enviando (cada envío
                    // lo volvía a encolar) y ese mensaje quedaba a medias.
                    .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, req)
            } catch (e: Exception) {
                Log.w(TAG, "No se pudo encolar ChatOutboxWorker: ${e.message}")
            }
        }
    }
}
