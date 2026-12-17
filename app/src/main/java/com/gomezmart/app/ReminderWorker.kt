package com.gomezmart.app

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.CommitmentEntity
import com.gomezmart.app.data.HotelToolEntity
import com.gomezmart.app.util.NotificationSounds
import java.util.*
import com.gomezmart.app.util.tr

class ReminderWorker(val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    override suspend fun doWork(): Result {
        val database = AppDatabase.getDatabase(context)
        
        val now = Calendar.getInstance()
        val hour = now.get(Calendar.HOUR_OF_DAY)

        // Una sola tanda de avisos por día, aunque WorkManager repita la corrida (reinicio, reprogramación).
        val runPrefs = context.getSharedPreferences("ReminderRuns", Context.MODE_PRIVATE)
        val todayKey = ReminderScheduler.dayKey(now.timeInMillis, TimeZone.getDefault())
        if (runPrefs.getString("last_run_day", null) == todayKey) return Result.success()
        runPrefs.edit().putString("last_run_day", todayKey).apply()
        
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 23)
        cal.set(Calendar.MINUTE, 59)
        val timeLimit = cal.timeInMillis
        
        // 0. Nexi te habla primero: resumen de la mañana del negocio activo (sin IA).
        var nexiBriefingShown = false
        if (ReminderScheduler.isMorningRun(hour)) {
            try {
                val bType = context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
                    .getString("business_type", "PRODUCTS") ?: "PRODUCTS"
                val monday = java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_WEEK) == java.util.Calendar.MONDAY
                // Los lunes, el aviso de la mañana trae el resumen de la semana pasada.
                val text = if (monday) com.gomezmart.app.util.NexiSkillsPlus.weekText(context, bType.uppercase()).replace("**", "").replace("📅 Tu semana (últimos 7 días)\n", "Tu semana: ")
                    else com.gomezmart.app.util.NexiBriefing.build(context, bType)
                if (text != null) {
                    com.gomezmart.app.util.NexiNotifier.show(context, 5002, "☀️ Buen día, soy Nexi", text, if (monday) "resumen de la semana" else "¿cómo voy hoy?")
                    nexiBriefingShown = true
                }
            } catch (_: Exception) {}
        }

        // 1. Deudores
        val pendingDebtors = database.debtorDao().getPendingCollections(timeLimit)
        if (pendingDebtors.isNotEmpty()) {
            val totalAmount = pendingDebtors.sumOf { it.deudaTotal }
            showReminderNotification(pendingDebtors.size, totalAmount, "COBRAR", 2002)
        }

        // 2. Deudas Propias
        val pendingBusinessDebts = database.businessDebtDao().getUpcomingPayments(timeLimit)
        if (pendingBusinessDebts.isNotEmpty()) {
            val totalAmount = pendingBusinessDebts.sumOf { it.montoTotal - it.montoPagado }
            showReminderNotification(pendingBusinessDebts.size, totalAmount, "PAGAR_BIZ", 2003)
        }

        // 3. Gastos programados / recurrentes (Tienda, Hotel y Préstamos)
        val pendingExpenses = database.expenseDao().getPendingExpenses(timeLimit)
        val pendingLoanExpenses = try {
            database.loanDao().getPendingLoanExpenses(timeLimit)
        } catch (_: Exception) { emptyList() }
        val totalPendingCount = pendingExpenses.size + pendingLoanExpenses.size
        if (totalPendingCount > 0) {
            val totalAmount = pendingExpenses.sumOf { it.monto } + pendingLoanExpenses.sumOf { it.amount }
            showReminderNotification(totalPendingCount, totalAmount, "PAGAR_GASTO", 2004)
        }

        // 4. Préstamos
        val pendingLoans = database.loanDao().getPendingCollections(timeLimit)
        if (pendingLoans.isNotEmpty()) {
            val totalAmount = pendingLoans.sumOf { it.amount - it.amountPaid }
            if (ReminderScheduler.isMorningRun(hour)) { if (!nexiBriefingShown) showMorningSummary(pendingLoans.size, totalAmount) }
            else showLoanNotification(pendingLoans.size, totalAmount)
        }

        // 5. Herramientas (Activos)
        checkToolExpirations(database)
        
        // 6. Compromisos (NUEVO)
        checkCommitments(database)

        return Result.success()
    }

    private suspend fun checkCommitments(database: AppDatabase) {
        val commitments = database.commitmentDao().getActiveCommitmentsOnce()
        val prefs = context.getSharedPreferences("CommitmentNotifs", Context.MODE_PRIVATE)
        val now = Calendar.getInstance()
        
        val currentMonth = now.get(Calendar.MONTH)
        val currentYear = now.get(Calendar.YEAR)
        
        for (c in commitments) {
            // Logic for MONTH START (First run of the month)
            val monthKey = "month_start_${c.id}_${currentMonth}_${currentYear}"
            if (!prefs.getBoolean(monthKey, false)) {
                showCommitmentNotification(c, "Este mes toca pagar: ${c.description}", 10000 + c.id.hashCode())
                prefs.edit().putBoolean(monthKey, true).apply()
            }

            // Logic for 7 DAYS BEFORE and SAME DAY
            when(c.frequency) {
                "FIXED" -> {
                    // Normalizar ambos a las 00:00 para comparar días exactos
                    val todayNormalized = Calendar.getInstance().apply { 
                        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    }
                    val dueNormalized = Calendar.getInstance().apply {
                        timeInMillis = c.dueDate
                        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    }
                    
                    val diffMs = dueNormalized.timeInMillis - todayNormalized.timeInMillis
                    val diffDays = (diffMs / (1000 * 60 * 60 * 24)).toInt()
                    
                    if (diffDays == 7) {
                        val key = "7days_${c.id}_${currentYear}"
                        if (!prefs.getBoolean(key, false)) {
                            showCommitmentNotification(c, tr(R.string.c_faltan_7_dias_para, c.description), 20000 + c.id.hashCode())
                            prefs.edit().putBoolean(key, true).apply()
                        }
                    } else if (diffDays == 0) {
                        val key = "today_${c.id}_${currentYear}"
                        if (!prefs.getBoolean(key, false)) {
                            showCommitmentNotification(c, tr(R.string.c_hoy_vence, c.description), 30000 + c.id.hashCode())
                            prefs.edit().putBoolean(key, true).apply()
                        }
                    }
                }
                "MONTHLY" -> {
                    val todayNormalized = Calendar.getInstance().apply { 
                        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    }
                    val dueInCurrentMonth = Calendar.getInstance().apply {
                        set(Calendar.DAY_OF_MONTH, c.recurringDay)
                        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    }
                    
                    val diffMs = dueInCurrentMonth.timeInMillis - todayNormalized.timeInMillis
                    val diffDays = (diffMs / (1000 * 60 * 60 * 24)).toInt()

                    if (diffDays == 7) {
                        val key = "7days_${c.id}_${currentMonth}_${currentYear}"
                        if (!prefs.getBoolean(key, false)) {
                            showCommitmentNotification(c, tr(R.string.c_faltan_7_dias_para, c.description), 20000 + c.id.hashCode())
                            prefs.edit().putBoolean(key, true).apply()
                        }
                    } else if (diffDays == 0) {
                        val key = "today_${c.id}_${currentMonth}_${currentYear}"
                        if (!prefs.getBoolean(key, false)) {
                            showCommitmentNotification(c, tr(R.string.c_hoy_vence, c.description), 30000 + c.id.hashCode())
                            prefs.edit().putBoolean(key, true).apply()
                        }
                    }
                }
            }
        }
    }

    private fun showCommitmentNotification(commitment: CommitmentEntity, message: String, notificationId: Int) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = NotificationSounds.CH_COMMITMENTS
        NotificationSounds.ensureChannels(context)

        val intent = android.content.Intent(context, CommitmentsActivity::class.java)
        val pendingIntent = android.app.PendingIntent.getActivity(context, notificationId, intent, android.app.PendingIntent.FLAG_IMMUTABLE)

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle(tr(R.string.c_recordatorio_de_compromiso))
            .setContentText("$message (${com.gomezmart.app.util.CurrencyManager.format(commitment.amount, context)})")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        NotificationSounds.applySound(builder, context, NotificationSounds.Kind.RECORDATORIO)

        notificationManager.notify(notificationId, builder.build())
    }

    private fun showMorningSummary(count: Int, total: Double) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = NotificationSounds.CH_MORNING_SUMMARY
        NotificationSounds.ensureChannels(context)

        val dynamicManager = com.gomezmart.app.utils.DynamicModuleManager(context)
        val intent = if (dynamicManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.LOANS)) {
            android.content.Intent().setClassName(context.packageName, "com.gomezmart.feature_loans.LoansCollectionsActivity")
        } else {
            android.content.Intent(context, MainActivity::class.java)
        }
        val pendingIntent = android.app.PendingIntent.getActivity(context, 5001, intent, android.app.PendingIntent.FLAG_IMMUTABLE)

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle(tr(R.string.c_buen_dia_resumen_de_hoy))
            .setContentText(tr(R.string.c_hoy_tienes_cobros_pendientes, count, com.gomezmart.app.util.CurrencyManager.format(total, context)))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        NotificationSounds.applySound(builder, context, NotificationSounds.Kind.AVISO)

        notificationManager.notify(5001, builder.build())
    }

    private fun showLoanNotification(count: Int, total: Double) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = NotificationSounds.CH_LOAN_COLLECTIONS
        NotificationSounds.ensureChannels(context)

        val dynamicManager = com.gomezmart.app.utils.DynamicModuleManager(context)
        val intent = if (dynamicManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.LOANS)) {
            android.content.Intent().setClassName(context.packageName, "com.gomezmart.feature_loans.LoansCollectionsActivity")
        } else {
            android.content.Intent(context, MainActivity::class.java)
        }
        val pendingIntent = android.app.PendingIntent.getActivity(context, 4001, intent, android.app.PendingIntent.FLAG_IMMUTABLE)

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle(tr(R.string.c_cobros_de_prestamos))
            .setContentText(tr(R.string.c_tienes_cuotas_por_cobrar_hoy_total, count, com.gomezmart.app.util.CurrencyManager.format(total, context)))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        NotificationSounds.applySound(builder, context, NotificationSounds.Kind.RECORDATORIO)

        notificationManager.notify(4001, builder.build())
    }

    private suspend fun checkToolExpirations(database: AppDatabase) {
        val activeTools = database.hotelToolDao().getAllActiveToolsOnce()
        val prefs = context.getSharedPreferences("ToolNotifs", Context.MODE_PRIVATE)
        val now = Calendar.getInstance().apply { 
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val currentYear = now.get(Calendar.YEAR)
        val dayOfYear = now.get(Calendar.DAY_OF_YEAR)

        for (tool in activeTools) {
            if (tool.expiryDate > 0L) {
                val expiryNormalized = Calendar.getInstance().apply {
                    timeInMillis = tool.expiryDate
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                }

                val diffMs = expiryNormalized.timeInMillis - now.timeInMillis
                val diffDays = (diffMs / (1000 * 60 * 60 * 24)).toInt()

                // Intervalos: 7, 5, 2, 1 y hoy (0)
                val intervals = listOf(7, 5, 2, 1, 0)
                if (diffDays in intervals) {
                    val notifKey = "tool_${tool.id}_${diffDays}_${currentYear}_${dayOfYear}"
                    if (!prefs.getBoolean(notifKey, false)) {
                        val message = when (diffDays) {
                            0 -> tr(R.string.c_hoy_vence_la_vida_util_de, tool.name, tool.code)
                            1 -> tr(R.string.c_manana_vence_la_vida_util_de, tool.name)
                            else -> tr(R.string.c_faltan_dias_para_renovar, diffDays, tool.name)
                        }
                        showToolNotification(message, 35000 + tool.id.hashCode() + diffDays)
                        prefs.edit().putBoolean(notifKey, true).apply()
                    }
                }
            }
        }
    }

    private fun showToolNotification(message: String, notificationId: Int) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = NotificationSounds.CH_TOOL_ALERTS
        NotificationSounds.ensureChannels(context)

        val dynamicManager = com.gomezmart.app.utils.DynamicModuleManager(context)
        val intent = if (dynamicManager.isModuleInstalled(com.gomezmart.app.utils.DynamicFeatureModule.HOTEL)) {
            Intent().setClassName(context.packageName, "com.gomezmart.feature_hotel.HotelToolsActivity")
        } else {
            Intent(context, MainActivity::class.java)
        }
        val pendingIntent = PendingIntent.getActivity(context, notificationId, intent, PendingIntent.FLAG_IMMUTABLE)

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle(tr(R.string.c_control_de_vida_util))
            .setContentText(message)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        NotificationSounds.applySound(builder, context, NotificationSounds.Kind.RECORDATORIO)

        notificationManager.notify(notificationId, builder.build())
    }

    private fun showReminderNotification(count: Int, total: Double, type: String, notificationId: Int) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channelId = NotificationSounds.CH_DEBT_REMINDERS
        NotificationSounds.ensureChannels(context)

        val activityClass = when(type) {
            "COBRAR" -> DeudoresActivity::class.java
            "PAGAR_BIZ" -> BusinessDebtsActivity::class.java
            else -> GastosActivity::class.java
        }
        val intent = android.content.Intent(context, activityClass).apply {
            flags = android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK
        }
        val pendingIntent = android.app.PendingIntent.getActivity(context, notificationId, intent, android.app.PendingIntent.FLAG_IMMUTABLE)

        val title = if (type == "COBRAR") "📅 ¡Hoy toca cobrar!" else "💸 ¡Hoy toca pagar!"
        val content = "Tienes $count compromisos hoy por un total de ${com.gomezmart.app.util.CurrencyManager.format(total, context)}."

        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle(title)
            .setContentText(content)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        NotificationSounds.applySound(builder, context, NotificationSounds.Kind.RECORDATORIO)

        notificationManager.notify(notificationId, builder.build())
    }
}
