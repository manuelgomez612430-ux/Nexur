package com.gomezmart.app.team

import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat
import com.gomezmart.app.R
import com.gomezmart.app.util.NotificationHelper
import com.gomezmart.app.util.NotificationSounds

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
        NotificationHelper.ensureChannels(context)
        val notification = NotificationCompat.Builder(context, NotificationHelper.CHANNEL_SYSTEM_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .also { NotificationSounds.applySound(it, context, NotificationSounds.Kind.AVISO) }
            .build()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        try {
            manager.notify(3101, notification)
        } catch (_: SecurityException) {
            // Sin permiso de notificaciones: el dueño lo verá al abrir "Mi equipo".
        }
    }

    /**
     * Aviso del trabajo en equipo (tarea, pago, venta, actividad). Llega solo a quien le toca; si el
     * teléfono tiene otra cuenta abierta, no se muestra. Al tocarlo abre el Centro de equipo.
     */
    fun showTeamWork(context: Context, data: Map<String, String>) {
        val recipient = data["recipientUid"].orEmpty()
        val current = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid
        if (recipient.isNotBlank() && recipient != current) return
        val title = data["title"].orEmpty().ifBlank { "Equipo" }
        val message = data["message"].orEmpty()
        val event = data["event"].orEmpty()
        val tab = when {
            event.startsWith("PAYROLL") -> TeamWorkActivity.TAB_PAY
            event.startsWith("TASK") -> if (TeamAccess.isCollaboratorMode(context) && !TeamAccess.can(context, TeamPermissions.TEAM_TASKS)) TeamWorkActivity.TAB_MINE else TeamWorkActivity.TAB_TEAM
            else -> TeamWorkActivity.TAB_ACTIVITY
        }
        val intent = TeamWorkActivity.intent(context, tab, data["businessType"]).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val id = 3200 + ((data["refId"] ?: title).hashCode() and 0x3FF)
        val pending = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        NotificationHelper.ensureChannels(context)
        val isSaleEvent = event.equals("SALE", ignoreCase = true)
        val channelId = if (isSaleEvent) NotificationHelper.CHANNEL_SALES_ID else NotificationHelper.CHANNEL_SYSTEM_ID
        val soundKind = if (isSaleEvent) NotificationSounds.Kind.VENTA else NotificationSounds.Kind.AVISO
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .also { NotificationSounds.applySound(it, context, soundKind) }
            .build()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // Sin permiso de notificaciones: lo verá en el Centro de equipo.
        }
    }
}
