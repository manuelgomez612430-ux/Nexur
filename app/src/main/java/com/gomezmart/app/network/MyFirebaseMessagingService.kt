package com.gomezmart.app.network

import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.gomezmart.app.util.NotificationHelper

class MyFirebaseMessagingService : FirebaseMessagingService() {

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)

        Log.d("FCM", "Mensaje FCM recibido de: ${remoteMessage.from}")

        // 1. Procesar payload de datos (Data Payload)
        if (remoteMessage.data.isNotEmpty()) {
            val type = (remoteMessage.data["type"] ?: "sale").lowercase()
            val title = remoteMessage.data["title"]
                ?: remoteMessage.notification?.title
                ?: remoteMessage.data["businessName"]
                ?: "GoMezMart"
            val message = remoteMessage.data["message"]
                ?: remoteMessage.notification?.body
                ?: remoteMessage.data["total"]
                ?: "Tienes una nueva notificación"
            val chatId = remoteMessage.data["chatId"]
            val senderId = remoteMessage.data["senderId"]
            val senderPhoto = remoteMessage.data["senderPhoto"]
            val storeId = remoteMessage.data["storeId"]
            val storeName = remoteMessage.data["storeName"]
            val storeType = remoteMessage.data["storeType"]
            val announcementId = remoteMessage.data["announcementId"]

            if (type == "courtesy_gift") {
                val inboxIntent = android.content.Intent("com.gomezmart.app.NEW_CHAT_MESSAGE").apply {
                    putExtra("chatId", "SYSTEM_ANNOUNCEMENTS_CHAT")
                    putExtra("senderId", "SYSTEM_NOTIFICATIONS")
                    setPackage(packageName)
                }
                sendBroadcast(inboxIntent)
                val courtesyIntent = android.content.Intent("com.gomezmart.app.COURTESY_GRANTED").apply {
                    setPackage(packageName)
                }
                sendBroadcast(courtesyIntent)
                NotificationHelper.showCourtesyGiftNotification(
                    context = applicationContext,
                    title = title,
                    message = message,
                    dedupKey = announcementId
                )
                return
            }

            val isSystemChannel = type in setOf("system", "system_announcement", "support_reply", "moderation") ||
                chatId == "SYSTEM_ANNOUNCEMENTS_CHAT" ||
                senderId == "SYSTEM_NOTIFICATIONS"

            if (isSystemChannel) {
                val localIntent = android.content.Intent("com.gomezmart.app.NEW_CHAT_MESSAGE").apply {
                    putExtra("chatId", "SYSTEM_ANNOUNCEMENTS_CHAT")
                    putExtra("senderId", "SYSTEM_NOTIFICATIONS")
                    setPackage(packageName)
                }
                sendBroadcast(localIntent)
                NotificationHelper.showSystemAnnouncementNotification(
                    context = applicationContext,
                    title = title,
                    message = message,
                    dedupKey = announcementId
                )
                return
            }

            // Solicitudes de amistad (recibida / aceptada): notificación propia que abre Mensajes.
            if (type == "friend_request") {
                val target = remoteMessage.data["recipientUid"].orEmpty()
                val currentUid = FirebaseAuth.getInstance().currentUser?.uid
                if (target.isNotBlank() && currentUid != target) return
                NotificationHelper.showFriendRequestNotification(
                    context = applicationContext,
                    title = title,
                    message = message,
                    kind = remoteMessage.data["kind"],
                    otherUid = remoteMessage.data["otherUid"]
                )
                return
            }

            // Nuevo seguidor en la página del usuario/dueño: notificación que abre su lista de seguidores.
            if (type == "new_follower") {
                val target = remoteMessage.data["recipientUid"].orEmpty()
                val currentUid = FirebaseAuth.getInstance().currentUser?.uid
                if (target.isNotBlank() && currentUid != target) return
                NotificationHelper.showNewFollowerNotification(
                    context = applicationContext,
                    title = title,
                    message = message,
                    storeId = storeId ?: target,
                    storeName = storeName,
                    storeType = storeType,
                    followerUid = remoteMessage.data["followerUid"]
                )
                return
            }

            // Aviso de chat dirigido a otra cuenta que usó este teléfono antes: no mostrarlo.
            val recipientUid = remoteMessage.data["recipientUid"].orEmpty()
            if (type in setOf("chat", "message") && recipientUid.isNotBlank()) {
                val currentUid = FirebaseAuth.getInstance().currentUser?.uid
                if (currentUid != recipientUid) {
                    Log.d("FCM", "Aviso de chat para otra cuenta descartado")
                    return
                }
            }

            when (type) {
                "chat", "message" -> {
                    // Descarga inmediata en ventana FCM para confirmar DELIVERED (✓✓) al emisor en milisegundos
                    try {
                        kotlinx.coroutines.runBlocking {
                            kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                com.gomezmart.app.util.ChatRelayManager.pullPendingInboxNow(applicationContext)
                            }
                        }
                    } catch (_: Exception) {}
                    // Respaldo con WorkManager por si la red falló durante la ventana FCM
                    ChatRelayPullWorker.enqueueNow(applicationContext)
                    val incomingMsgType = remoteMessage.data["messageType"].orEmpty().uppercase()
                    val isSilentControlEvent = incomingMsgType == "MESSAGE_EDIT" ||
                        (incomingMsgType == "REACTION" && message.isBlank())
                    // La lista y el chat se actualizan solos desde la base local (sin aviso interno aparte)
                    if (!isSilentControlEvent) {
                        showChatNotificationIfNeeded(title, message, chatId, senderId, senderPhoto, remoteMessage.data["messageId"], remoteMessage.data["muted"] == "1")
                    }
                }
                "order" -> NotificationHelper.showOrderNotification(applicationContext, title)
                "sale" -> NotificationHelper.showSaleNotification(applicationContext, message, title)
                "request" -> NotificationHelper.showRequestNotification(applicationContext, title)
                "team_joined" -> com.gomezmart.app.team.TeamNotifications.showMemberJoined(applicationContext, title, message, remoteMessage.data["businessType"])
                "team_work" -> com.gomezmart.app.team.TeamNotifications.showTeamWork(applicationContext, remoteMessage.data)
                "store_update" -> NotificationHelper.showStoreUpdateNotification(applicationContext, title, message, storeId, storeName, storeType)
                else -> {
                    if (!chatId.isNullOrBlank()) {
                        try {
                            kotlinx.coroutines.runBlocking {
                                kotlinx.coroutines.withTimeoutOrNull(4500L) {
                                    com.gomezmart.app.util.ChatRelayManager.pullPendingInboxNow(applicationContext)
                                }
                            }
                        } catch (_: Exception) {}
                        ChatRelayPullWorker.enqueueNow(applicationContext)
                    }
                    // La lista y el chat se actualizan solos desde la base local (sin aviso interno aparte)
                    showChatNotificationIfNeeded(title, message, chatId, senderId, senderPhoto, remoteMessage.data["messageId"], remoteMessage.data["muted"] == "1")
                }
            }
            return
        }

        // 2. Procesar notificación directa de sistema (Notification Payload)
        remoteMessage.notification?.let {
            val title = it.title ?: "GoMezMart"
            val body = it.body ?: "Nueva notificación recibida"
            val localIntent = android.content.Intent("com.gomezmart.app.NEW_CHAT_MESSAGE").apply {
                setPackage(packageName)
            }
            sendBroadcast(localIntent)
            NotificationHelper.showSystemAnnouncementNotification(applicationContext, title, body)
        }
    }

    /**
     * Notificación de chat solo cuando sirve: no si el chat está abierto, silenciado, el remitente bloqueado
     * o el mensaje ya se leyó (en este u otro dispositivo). Ver ChatRelayManager.shouldShowChatNotification.
     */
    private fun showChatNotificationIfNeeded(
        title: String?,
        message: String?,
        chatId: String?,
        senderId: String?,
        senderPhoto: String?,
        messageId: String?,
        mutedByServer: Boolean = false
    ) {
        if (mutedByServer) return
        val show = try {
            kotlinx.coroutines.runBlocking {
                com.gomezmart.app.util.ChatRelayManager.shouldShowChatNotification(applicationContext, senderId, messageId)
            }
        } catch (_: Exception) {
            true
        }
        if (show) {
            NotificationHelper.showMessageNotification(applicationContext, title ?: "", message ?: "", chatId, senderId, senderPhoto)
        }
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        Log.d("FCM", "Nuevo FCM Token generado")
        try {
            val uid = FirebaseAuth.getInstance().currentUser?.uid
            val user = FirebaseAuth.getInstance().currentUser
            if (!uid.isNullOrBlank() && user?.isAnonymous != true) {
                FcmHelper.registerDeviceToken(applicationContext, uid, token)
            }
        } catch (_: Exception) {}
    }
}
