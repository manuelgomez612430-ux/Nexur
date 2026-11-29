package com.gomezmart.app.network

import android.content.Context
import android.util.Log
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.google.firebase.messaging.FirebaseMessaging
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

object FcmHelper {

    private const val TAG = "FcmHelper"
    private const val INIT_COOLDOWN_MS = 15 * 60 * 1000L

    @Volatile
    private var lastInitUserId: String? = null

    @Volatile
    private var lastInitTimestampMs: Long = 0L

    /**
     * Inicializa las suscripciones FCM de Google Play Services y registra el token del usuario en Firestore.
     * Evita re-suscripciones y escrituras redundantes en cada cambio de pantalla usando un cooldown en memoria.
     */
    fun initUserFcm(context: Context, force: Boolean = false) {
        val user = try { FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        if (user == null || user.isAnonymous) return

        val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        if (appPrefs.getBoolean("login_in_progress", false)) {
            return
        }

        val userId = user.uid
        val now = System.currentTimeMillis()
        if (!force && userId == lastInitUserId && (now - lastInitTimestampMs) < INIT_COOLDOWN_MS) {
            return
        }
        lastInitUserId = userId
        lastInitTimestampMs = now

        CoroutineScope(Dispatchers.IO).launch {
            try {
                // 1. Suscribir al canal personal del usuario para recibir notificaciones directas (chats, pedidos, ventas)
                FirebaseMessaging.getInstance().subscribeToTopic("user_$userId")
                    .addOnSuccessListener { Log.d(TAG, "Suscrito a tópico personal: user_$userId") }
                    .addOnFailureListener { Log.e(TAG, "Error al suscribir a tópico user_$userId: ${it.message}") }

                // 2. Suscribir al canal de ventas de negocio
                FirebaseMessaging.getInstance().subscribeToTopic("sales_$userId")
                    .addOnSuccessListener { Log.d(TAG, "Suscrito a tópico de ventas: sales_$userId") }

                // 3. Re-suscribir a tópicos de tiendas seguidas (para recibir novedades)
                FirebaseFirestore.getInstance().collection("users").document(userId)
                    .collection("followed_stores").get()
                    .addOnSuccessListener { snap ->
                        snap.documents.forEach { doc ->
                            val sId = doc.getString("storeId")?.takeIf { it.isNotBlank() } ?: doc.id
                            if (sId.isNotBlank()) {
                                FirebaseMessaging.getInstance().subscribeToTopic("store_$sId")
                            }
                        }
                    }

                // 4. Obtener token de Google Play Services y guardarlo en Firestore
                FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                    if (task.isSuccessful && task.result != null) {
                        val token = task.result
                        Log.d(TAG, "Token FCM obtenido: $token")
                        saveTokenToFirestore(userId, token)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error initUserFcm: ${e.message}")
            }
        }
    }

    private fun saveTokenToFirestore(userId: String, token: String) {
        val tokenData = mapOf(
            "fcmToken" to token,
            "lastTokenUpdate" to FieldValue.serverTimestamp()
        )
        val db = FirebaseFirestore.getInstance()
        db.collection("users").document(userId).set(tokenData, SetOptions.merge())
        db.collection("users").document(userId).collection("profile").document("info").set(tokenData, SetOptions.merge())
    }

    /**
     * Despacha una notificación Push vía Cloud Functions (FCM HTTP v1 oficial).
     * Para mensajes de chat (`type == "chat"`), la Cloud Function `onChatInboxMessageCreated`
     * ya dispara el push automáticamente al escribir en `chat_inbox/{uid}/pending`, por lo que
     * evitamos duplicados y eliminamos el antiguo endpoint legacy muerto `fcm.googleapis.com/fcm/send`.
     */
    fun sendPushNotification(
        targetUserId: String,
        title: String,
        message: String,
        type: String = "chat",
        chatId: String? = null,
        senderId: String? = null,
        senderPhoto: String? = null
    ) {
        if (targetUserId.isBlank()) return
        // Los mensajes directos de chat disparan push directamente desde Cloud Function
        // `onChatInboxMessageCreated` sobre `chat_inbox/{targetUserId}/pending/{msgId}`.
        if (type.equals("chat", ignoreCase = true) || type.equals("message", ignoreCase = true)) {
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val payload = hashMapOf<String, Any>(
                    "title" to title,
                    "content" to message,
                    "message" to message,
                    "type" to type,
                    "timestamp" to FieldValue.serverTimestamp(),
                    "createdAt" to System.currentTimeMillis()
                )
                if (!chatId.isNullOrBlank()) payload["chatId"] = chatId
                if (!senderId.isNullOrBlank()) payload["senderId"] = senderId
                if (!senderPhoto.isNullOrBlank()) payload["senderPhoto"] = senderPhoto

                FirebaseFirestore.getInstance()
                    .collection("users")
                    .document(targetUserId)
                    .collection("messages")
                    .add(payload)
            } catch (e: Exception) {
                Log.e(TAG, "Error encolando notificación push en Firestore: ${e.message}")
            }
        }
    }

    fun sendTopicPushNotification(
        topic: String,
        title: String,
        message: String,
        type: String = "store_update",
        storeId: String? = null,
        storeName: String? = null,
        storeType: String? = null
    ) {
        if (topic.isBlank()) return
        Log.d(TAG, "Topic push delegada al backend FCM v1 ($topic / $type)")
    }
}
