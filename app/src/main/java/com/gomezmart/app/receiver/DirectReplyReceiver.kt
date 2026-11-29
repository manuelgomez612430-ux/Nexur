package com.gomezmart.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.RemoteInput
import com.gomezmart.app.util.ChatRelayManager
import com.gomezmart.app.util.NotificationHelper
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * Receptor de difusión para gestionar la Respuesta Rápida Directa (Inline Reply)
 * y el botón "Marcar como leído" desde la notificación de Android.
 */
class DirectReplyReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_DIRECT_REPLY = "com.gomezmart.app.ACTION_DIRECT_REPLY"
        const val ACTION_MARK_AS_READ = "com.gomezmart.app.ACTION_MARK_AS_READ"
        const val ACTION_DISMISS_NOTIFICATION = "com.gomezmart.app.ACTION_DISMISS_NOTIFICATION"
        private const val TAG = "DirectReplyReceiver"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val chatId = intent.getStringExtra("CHAT_ID") ?: ""
        val senderId = intent.getStringExtra("SENDER_ID") ?: ""
        val senderKey = intent.getStringExtra("SENDER_KEY") ?: senderId
        val senderName = intent.getStringExtra("SENDER_NAME") ?: "Usuario"
        val senderPhoto = intent.getStringExtra("SENDER_PHOTO")
        val notificationId = intent.getIntExtra("NOTIFICATION_ID", senderKey.hashCode())

        when (action) {
            ACTION_DISMISS_NOTIFICATION -> {
                Log.d(TAG, "Notificación descartada por el usuario. Limpiando historial de $senderKey")
                if (senderKey.isNotBlank()) NotificationHelper.clearChatHistory(senderKey)
                if (senderId.isNotBlank() && senderId != senderKey) NotificationHelper.clearChatHistory(senderId)
                if (senderName.isNotBlank() && senderName != senderKey) NotificationHelper.clearChatHistory(senderName)
            }

            ACTION_MARK_AS_READ -> {
                Log.d(TAG, "Marcando como leído chat=$chatId sender=$senderId")
                if (senderKey.isNotBlank()) NotificationHelper.clearChatHistory(senderKey)
                if (senderId.isNotBlank() && senderId != senderKey) NotificationHelper.clearChatHistory(senderId)
                if (senderName.isNotBlank() && senderName != senderKey) NotificationHelper.clearChatHistory(senderName)
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
                manager.cancel(notificationId)

                val myUid = FirebaseAuth.getInstance().currentUser?.uid
                if (!myUid.isNullOrEmpty() && chatId.isNotEmpty()) {
                    ChatRelayManager.markChatAsRead(context, chatId, senderId)
                }
            }

            ACTION_DIRECT_REPLY -> {
                val remoteInput = RemoteInput.getResultsFromIntent(intent)
                val replyText = remoteInput?.getCharSequence(NotificationHelper.KEY_TEXT_REPLY)?.toString()?.trim()

                if (replyText.isNullOrEmpty()) {
                    Log.w(TAG, "Texto de respuesta vacío")
                    return
                }

                val myUser = FirebaseAuth.getInstance().currentUser
                if (myUser == null || myUser.isAnonymous) {
                    Log.w(TAG, "Usuario no autenticado para responder")
                    return
                }
                val myUid = myUser.uid

                // 1. Mostrar de inmediato la respuesta en la notificación (Requisito de Android OS para cerrar el spinner)
                NotificationHelper.recordSelfReply(context, senderId, senderName, replyText, chatId, senderPhoto)

                val pendingResult = goAsync()
                // 2. Guardar en Room local y despachar por Store-and-Forward Relay
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val targetChatId = if (chatId.isNotEmpty()) {
                            chatId
                        } else {
                            ChatRelayManager.buildDirectChatId(myUid, senderId)
                        }
                        ChatRelayManager.sendDirectMessage(
                            context = context.applicationContext,
                            chatId = targetChatId,
                            otherUid = senderId,
                            otherName = senderName,
                            otherPhoto = senderPhoto ?: "",
                            messageText = replyText,
                            messageType = "TEXT"
                        )
                    } catch (e: Exception) {
                        Log.e(TAG, "Error en corrutina de respuesta directa: ${e.message}")
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
