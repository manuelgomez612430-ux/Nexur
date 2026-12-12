package com.gomezmart.app

import android.content.Context
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.TimeUnit

/**
 * Programa [ReminderWorker] una vez al día, a primera hora (8:00 hora del teléfono).
 *
 * Antes el worker existía pero nadie lo encolaba, así que los recordatorios de cobranzas, pagos,
 * gastos, herramientas, compromisos y el resumen de la mañana nunca salían. Ahora se programa al
 * arrancar la app con trabajo único (KEEP): abrir la app varias veces no duplica avisos ni mueve
 * la hora. Android puede retrasarlo un poco cuando el teléfono está en reposo.
 */
object ReminderScheduler {
    private const val TAG = "ReminderScheduler"
    const val UNIQUE_WORK_NAME = "gomezmart_daily_reminders"
    const val RUN_HOUR = 8

    fun schedule(context: Context) {
        try {
            val delayMs = delayUntilNextRun(System.currentTimeMillis(), TimeZone.getDefault(), RUN_HOUR)
            val request = PeriodicWorkRequestBuilder<ReminderWorker>(1, TimeUnit.DAYS)
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .addTag(UNIQUE_WORK_NAME)
                .build()
            WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        } catch (e: Exception) {
            Log.w(TAG, "No se pudieron programar los recordatorios: ${e.message}")
        }
    }

    /** Milisegundos desde [nowMillis] hasta la próxima vez que el reloj marque [hour]:00 en [timeZone]. */
    fun delayUntilNextRun(nowMillis: Long, timeZone: TimeZone, hour: Int = RUN_HOUR): Long {
        val next = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (timeInMillis <= nowMillis) add(Calendar.DAY_OF_YEAR, 1)
        }
        return next.timeInMillis - nowMillis
    }

    /**
     * El resumen de la mañana sale en la corrida de la mañana. WorkManager no garantiza el minuto
     * exacto (antes se pedía `hora == 8`, que casi nunca coincidía), así que vale cualquier hora
     * entre las 5 y las 11.
     */
    fun isMorningRun(hourOfDay: Int): Boolean = hourOfDay in 5..11

    /** Clave del día para no repetir los avisos si el worker corre dos veces el mismo día. */
    fun dayKey(nowMillis: Long, timeZone: TimeZone): String {
        val c = Calendar.getInstance(timeZone).apply { timeInMillis = nowMillis }
        return "${c.get(Calendar.YEAR)}-${c.get(Calendar.DAY_OF_YEAR)}"
    }
}
