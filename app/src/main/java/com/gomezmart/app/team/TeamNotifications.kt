package com.gomezmart.app.team

import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import com.gomezmart.app.R
import com.gomezmart.app.util.NotificationHelper

/** Aviso al dueño: "X se unió a tu equipo". Al tocarlo abre la pantalla del equipo de ese negocio. */
object TeamNotifications {

    fun showMemberJoined(context: Context, title: String, message: String, businessType: String?) {
        val type = businessType?.takeIf { it.isNotBlank() } ?: "HOTEL"
        val intent = TeamManageActivity.intent(context, type)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val pending = PendingIntent.getActivity(
            context, 3101, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, NotificationHelper.CHANNEL_SYSTEM_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        try {
            manager.notify(3101, notification)
        } catch (_: SecurityException) {
            // Sin permiso de notificaciones: el dueño lo verá al abrir "Mi equipo".
        }
    }
}
