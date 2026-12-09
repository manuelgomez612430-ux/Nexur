package com.gomezmart.app.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import com.bumptech.glide.Glide
import com.gomezmart.app.R
import com.gomezmart.app.SplashActivity
import com.gomezmart.app.receiver.DirectReplyReceiver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

object NotificationHelper {

    // Canales categorizados
    const val CHANNEL_CHATS_ID = "gomezmart_chats"
    const val CHANNEL_ORDERS_ID = "gomezmart_orders"
    const val CHANNEL_SALES_ID = "gomezmart_sales"
    const val CHANNEL_SYSTEM_ID = "gomezmart_system"
    const val CHANNEL_ANNOUNCEMENTS_ID = "gomezmart_announcements_v2"
    private const val CHANNEL_FALLBACK_ID = "gomezmart_notifications"
    private const val SYSTEM_ANNOUNCEMENT_NOTIFICATION_TAG = "gomezmart_sys_announcement"
    private val recentSystemAnnouncements = ConcurrentHashMap<String, Long>()

    // Constante para respuesta rápida directa
    const val KEY_TEXT_REPLY = "key_text_reply"

    // Estructuras para control inteligente de ráfagas, caché de avatares y mensajes acumulados
    private data class ThrottleState(
        var soundCount: Int = 0,
        var lastMsgTimestamp: Long = 0L,
        var lastSoundTimestamp: Long = 0L
    )
    private val soundThrottleMap = ConcurrentHashMap<String, ThrottleState>()
    private val activeChatMessagesMap = ConcurrentHashMap<String, MutableList<NotificationCompat.MessagingStyle.Message>>()
    private val avatarCache = ConcurrentHashMap<String, Bitmap>()
    private val recentMessagesMap = ConcurrentHashMap<String, Long>()

    /** Ids de mensajes de chat ya avisados (el buzón y el push pueden avisar el mismo mensaje). */
    private val notifiedChatMessageIds = java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, Long>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 300
        }
    )

    /** true solo la primera vez que se pide avisar el mensaje [messageId] en este proceso. */
    fun claimChatMessageNotification(messageId: String?): Boolean {
        val id = messageId?.trim().orEmpty()
        if (id.isEmpty()) return true
        synchronized(notifiedChatMessageIds) {
            if (notifiedChatMessageIds.containsKey(id)) return false
            notifiedChatMessageIds[id] = System.currentTimeMillis()
        }
        return true
    }

    fun clearChatHistory(senderKey: String) {
        if (senderKey.isNotBlank()) {
            activeChatMessagesMap.remove(senderKey)
            soundThrottleMap.remove(senderKey)
            recentMessagesMap.keys.removeAll { it.startsWith("$senderKey:::") }
        }
    }

    /**
     * Quita la notificación de un chat y su historial en memoria. Es el único punto para hacerlo:
     * se llama al leer el chat (en este teléfono o en otro), al borrarlo o al vaciarlo.
     * Acepta el uid tal como llegó o el canónico (cuentas negocio/dueño unificadas) y limpia ambos.
     */
    fun cancelChatNotification(context: Context, otherUid: String) {
        if (otherUid.isBlank()) return
        val keys = setOf(otherUid, ChatRelayManager.canonicalizeOtherUid(otherUid)).filter { it.isNotBlank() }
        val manager = getManager(context)
        keys.forEach { key ->
            clearChatHistory(key)
            try { manager.cancel(key.hashCode()) } catch (_: Exception) {}
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun getManager(context: Context): NotificationManager {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // 1. Canal de Chats y Mensajes Directos (Conversaciones)
            val chatsChannel = NotificationChannel(
                CHANNEL_CHATS_ID,
                "Mensajes y Chats 💬",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Mensajes directos de clientes, compradores y amigos"
                enableLights(true)
                lightColor = Color.parseColor("#7C3AED")
                enableVibration(true)
                setShowBadge(true)
            }

            // 2. Canal de Pedidos y Envíos
            val ordersChannel = NotificationChannel(
                CHANNEL_ORDERS_ID,
                "Pedidos y Envíos 🛵",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alertas de pedidos nuevos y estado de entregas"
                enableLights(true)
                lightColor = Color.parseColor("#2563EB")
                enableVibration(true)
                setShowBadge(true)
            }

            // 3. Canal de Ventas y Finanzas
            val salesChannel = NotificationChannel(
                CHANNEL_SALES_ID,
                "Ventas y Cobros 💰",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Notificaciones de cobros, ventas registradas y movimientos de caja"
                enableLights(true)
                lightColor = Color.parseColor("#16A34A")
                enableVibration(true)
                setShowBadge(true)
            }

            // 4. Canal de Sistema y Novedades (legacy)
            val systemChannel = NotificationChannel(
                CHANNEL_SYSTEM_ID,
                "Avisos y Novedades 🚀",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Actualizaciones de la app, colaboraciones y noticias"
                enableLights(true)
                lightColor = Color.parseColor("#7C3AED")
                enableVibration(true)
                setShowBadge(true)
            }

            // 5. Canal dedicado de Comunicados Oficiales y Soporte (Alta prioridad + Heads-up)
            val announcementsChannel = NotificationChannel(
                CHANNEL_ANNOUNCEMENTS_ID,
                "Comunicados GoMezMart 📢",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Comunicados oficiales, respuestas de soporte y avisos de moderación"
                enableLights(true)
                lightColor = Color.parseColor("#7C3AED")
                enableVibration(true)
                setShowBadge(true)
            }

            // Registrar todos los canales
            manager.createNotificationChannels(
                listOf(chatsChannel, ordersChannel, salesChannel, systemChannel, announcementsChannel)
            )
        }
        return manager
    }

    private fun isNotificationEnabled(context: Context, categoryKey: String): Boolean {
        val prefs = context.getSharedPreferences("NotificationPrefs", Context.MODE_PRIVATE)
        val masterAll = prefs.getBoolean("notify_all", true)
        if (!masterAll) return false
        return prefs.getBoolean(categoryKey, true)
    }

    /**
     * Limpia el texto del remitente quitando prefijos repetitivos como "Nuevo mensaje de ... 💬"
     */
    private fun cleanSenderName(rawTitle: String): String {
        return rawTitle
            .replace("Nuevo mensaje de", "", ignoreCase = true)
            .replace("Mensaje de", "", ignoreCase = true)
            .replace("💬", "")
            .trim()
            .ifEmpty { "Usuario" }
    }

    /**
     * Genera un avatar circular nítido con la inicial del remitente
     * y el color corporativo o personalizado.
     */
    fun createLetterAvatar(
        context: Context,
        name: String,
        sizeDp: Int = 64,
        bgColor: String = "#7C3AED"
    ): Bitmap {
        val density = context.resources.displayMetrics.density
        val sizePx = (sizeDp * density).toInt().coerceAtLeast(48)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor(bgColor)
            style = Paint.Style.FILL
        }

        val radius = sizePx / 2f
        canvas.drawCircle(radius, radius, radius, paint)

        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = sizePx * 0.44f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }

        val initial = name.trim().take(1).uppercase().ifEmpty { "U" }
        val fontMetrics = textPaint.fontMetrics
        val yOffset = (fontMetrics.descent + fontMetrics.ascent) / 2
        val y = radius - yOffset

        canvas.drawText(initial, radius, y, textPaint)
        return bitmap
    }

    /**
     * Obtiene el avatar propio del usuario logueado ("Yo"), con su foto de perfil
     * o con su inicial en tono esmeralda (#059669) para diferenciarlo de inmediato de los mensajes entrantes.
     */
    fun getSelfAvatar(context: Context): Bitmap {
        val cached = avatarCache["me"]
        if (cached != null) return cached

        val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val myName = appPrefs.getString("user_full_name", "Yo") ?: "Yo"
        val myPhoto = appPrefs.getString("user_photo_url", "")
        val fallback = createLetterAvatar(context, myName, bgColor = "#059669")
        avatarCache["me"] = fallback

        if (!myPhoto.isNullOrBlank()) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val downloaded = Glide.with(context.applicationContext)
                        .asBitmap()
                        .load(myPhoto)
                        .circleCrop()
                        .submit(128, 128)
                        .get()
                    if (downloaded != null) {
                        avatarCache["me"] = downloaded
                    }
                } catch (_: Exception) {}
            }
        }
        return fallback
    }

    /**
     * Muestra la notificación de chat con diseño nativo de conversación (MessagingStyle),
     * avatar circular estilizado, respuesta rápida directa (Inline Reply) y control de ráfagas.
     */
    fun showMessageNotification(
        context: Context,
        title: String,
        message: String,
        chatId: String? = null,
        senderId: String? = null,
        senderPhoto: String? = null
    ) {
        if (!isNotificationEnabled(context, "notify_chats")) return

        val cleanName = cleanSenderName(title)
        // Clave canónica: la misma que usa el chat al abrirse o leerse para quitar esta notificación
        val senderKey = senderId?.takeIf { it.isNotBlank() }
            ?.let { ChatRelayManager.canonicalizeOtherUid(it).ifBlank { it } }
            ?: cleanName
        val now = System.currentTimeMillis()
        val trimmedMsg = message.trim()

        if (trimmedMsg.isEmpty()) return

        // No registrar contenido privado del mensaje en Logcat.
        Log.d("NotificationHelper", "Mostrando notificación de chat (key=$senderKey)")

        // 1. Deduplicación inteligente contra entregas duplicadas (Firestore Sync + FCM Push + Cloud Functions)
        val dedupKey = "${senderKey}:::${trimmedMsg}"
        val lastSeen = recentMessagesMap[dedupKey] ?: 0L
        if (now - lastSeen < 60_000L) {
            Log.d("NotificationHelper", "Mensaje duplicado descartado para $senderKey dentro de 60s")
            return
        }
        recentMessagesMap[dedupKey] = now

        // Limpieza periódica de recentMessagesMap si acumula muchas entradas
        if (recentMessagesMap.size > 80) {
            recentMessagesMap.entries.removeIf { (now - it.value) > 180_000L }
        }

        // 2. Control inteligente de ráfagas de sonido (Smart Sound Throttling / Antispam):
        // - Si el usuario envía mensajes seguidos, suenan los primeros 2 o 3 mensajes.
        // - Si sigue enviando mensajes en ráfaga rápida (<12s entre mensajes), los siguientes
        //   se actualizan visualmente en la misma tarjeta en SILENCIO (sin sonar ni vibrar).
        // - Si descansa más de 12 segundos y vuelve a escribir (o insiste por más de 25s), vuelve a sonar.
        val throttle = soundThrottleMap.getOrPut(senderKey) { ThrottleState() }
        val shouldPlaySound: Boolean
        synchronized(throttle) {
            val timeSinceLastMsg = now - throttle.lastMsgTimestamp
            val timeSinceLastSound = now - throttle.lastSoundTimestamp

            if (timeSinceLastMsg > 12000L) {
                // Pausa detectada: reiniciamos el contador de ráfaga
                throttle.soundCount = 1
                throttle.lastSoundTimestamp = now
                shouldPlaySound = true
            } else {
                // Ráfaga continua de mensajes
                if (throttle.soundCount < 3) {
                    throttle.soundCount++
                    throttle.lastSoundTimestamp = now
                    shouldPlaySound = true
                } else if (timeSinceLastSound > 25000L) {
                    // Si lleva insistiendo continuamente más de 25 segundos sin pausa, emitir aviso sonoro recordatorio
                    throttle.lastSoundTimestamp = now
                    shouldPlaySound = true
                } else {
                    // Silenciar ráfaga excesiva
                    shouldPlaySound = false
                }
            }
            throttle.lastMsgTimestamp = now
        }

        // 3. Obtener o generar Avatar circular
        val avatar = avatarCache[senderKey] ?: createLetterAvatar(context, cleanName)

        // 4. Agregar mensaje al historial con Person remitente ("Mensaje de ...")
        val senderDisplayName = "Mensaje de $cleanName"
        val senderPerson = Person.Builder()
            .setName(senderDisplayName)
            .setKey(senderKey)
            .setIcon(IconCompat.createWithBitmap(avatar))
            .build()

        val history = activeChatMessagesMap.getOrPut(senderKey) { mutableListOf() }
        synchronized(history) {
            // Limpiar mensajes expirados (> 2 horas) para no acumular mensajes antiguos en la tarjeta
            history.removeAll { (now - it.timestamp) > 7_200_000L }

            // Doble salvaguarda: si este mismo texto ya está en el historial reciente, no agregarlo de nuevo
            val alreadyInHistory = history.any {
                it.text?.toString()?.trim() == trimmedMsg && Math.abs(now - it.timestamp) < 120_000L
            }
            if (alreadyInHistory) {
                Log.d("NotificationHelper", "Mensaje ya existente en historial de $senderKey. No se duplica línea.")
                return
            }

            history.add(NotificationCompat.MessagingStyle.Message(trimmedMsg, now, senderPerson))
            if (history.size > 7) {
                history.removeAt(0)
            }
        }

        // 5. Construir y publicar la notificación
        postChatNotification(
            context = context,
            cleanName = cleanName,
            senderKey = senderKey,
            chatId = chatId,
            senderId = senderId,
            senderPhoto = senderPhoto,
            avatarBitmap = avatar,
            shouldPlaySound = shouldPlaySound
        )

        // 6. Si se proporcionó foto de perfil y aún no está en caché, descargarla en segundo plano y refrescar
        if (!senderPhoto.isNullOrBlank() && !avatarCache.containsKey(senderKey)) {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val downloadedBitmap = Glide.with(context.applicationContext)
                        .asBitmap()
                        .load(senderPhoto)
                        .circleCrop()
                        .submit(128, 128)
                        .get()

                    if (downloadedBitmap != null) {
                        avatarCache[senderKey] = downloadedBitmap
                        withContext(Dispatchers.Main) {
                            postChatNotification(
                                context = context,
                                cleanName = cleanName,
                                senderKey = senderKey,
                                chatId = chatId,
                                senderId = senderId,
                                senderPhoto = senderPhoto,
                                avatarBitmap = downloadedBitmap,
                                shouldPlaySound = false
                            )
                        }
                    }
                } catch (e: Exception) {
                    Log.d("NotificationHelper", "Avatar remoto no disponible para $cleanName, usando avatar generado: ${e.message}")
                }
            }
        }
    }

    /**
     * Construye y despacha la notificación con MessagingStyle y acciones nativas.
     */
    private fun postChatNotification(
        context: Context,
        cleanName: String,
        senderKey: String,
        chatId: String?,
        senderId: String?,
        senderPhoto: String?,
        avatarBitmap: Bitmap,
        shouldPlaySound: Boolean
    ) {
        val notificationId = senderKey.hashCode()
        val history = activeChatMessagesMap[senderKey] ?: return

        // Avatar e identidad propia para "Yo"
        val selfAvatar = getSelfAvatar(context)
        val selfPerson = Person.Builder()
            .setName("Yo")
            .setKey("me")
            .setIcon(IconCompat.createWithBitmap(selfAvatar))
            .build()

        // Avatar e identidad para el remitente
        val senderDisplayName = "Mensaje de $cleanName"
        val senderPerson = Person.Builder()
            .setName(senderDisplayName)
            .setKey(senderKey)
            .setIcon(IconCompat.createWithBitmap(avatarBitmap))
            .build()

        // Para conversaciones 1 a 1, no se define conversationTitle para que Android active
        // el diseño nativo de Conversación de Persona (People API) con avatar grande
        val messagingStyle = NotificationCompat.MessagingStyle(selfPerson)
            .setGroupConversation(false)

        synchronized(history) {
            history.forEach { msg ->
                val person = if (msg.person?.key == "me") selfPerson else senderPerson
                messagingStyle.addMessage(
                    NotificationCompat.MessagingStyle.Message(msg.text, msg.timestamp, person)
                )
            }
        }

        // 1. Intent para abrir el chat al tocar la notificación
        val openIntent = Intent(context, SplashActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            if (chatId != null) putExtra("OPEN_CHAT_ID", chatId)
            if (senderId != null) putExtra("OPEN_SENDER_ID", senderId)
            com.gomezmart.app.GomezmartApplication.attachInternalIntentToken(context, this)
        }
        val openPendingIntent = PendingIntent.getActivity(
            context, notificationId, openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 2. Acción: Respuesta Rápida Directa (Inline Reply)
        val replyIntent = Intent(context, DirectReplyReceiver::class.java).apply {
            action = DirectReplyReceiver.ACTION_DIRECT_REPLY
            putExtra("CHAT_ID", chatId)
            putExtra("SENDER_ID", senderId)
            putExtra("SENDER_NAME", cleanName)
            putExtra("SENDER_PHOTO", senderPhoto)
            putExtra("NOTIFICATION_ID", notificationId)
        }
        val replyPendingIntentFlags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val replyPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId,
            replyIntent,
            replyPendingIntentFlags
        )

        val remoteInput = RemoteInput.Builder(KEY_TEXT_REPLY)
            .setLabel("Responder a $cleanName...")
            .build()

        val replyAction = NotificationCompat.Action.Builder(
            R.drawable.ic_notification_gomezmart,
            "Responder",
            replyPendingIntent
        )
            .addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(true)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .build()

        // 3. Acción: Marcar como leído
        val markReadIntent = Intent(context, DirectReplyReceiver::class.java).apply {
            action = DirectReplyReceiver.ACTION_MARK_AS_READ
            putExtra("CHAT_ID", chatId)
            putExtra("SENDER_ID", senderId)
            putExtra("SENDER_KEY", senderKey)
            putExtra("SENDER_NAME", cleanName)
            putExtra("NOTIFICATION_ID", notificationId)
        }
        val markReadPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId + 1000,
            markReadIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val markReadAction = NotificationCompat.Action.Builder(
            0,
            "Marcar como leído",
            markReadPendingIntent
        )
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .build()

        // 4. Acción: Abrir chat
        val openChatAction = NotificationCompat.Action.Builder(
            R.drawable.ic_notification_gomezmart,
            "Abrir chat",
            openPendingIntent
        ).build()

        // 5. Intent para cuando el usuario desliza / descarta la notificación
        val dismissIntent = Intent(context, DirectReplyReceiver::class.java).apply {
            action = DirectReplyReceiver.ACTION_DISMISS_NOTIFICATION
            putExtra("SENDER_KEY", senderKey)
            putExtra("SENDER_ID", senderId)
            putExtra("SENDER_NAME", cleanName)
            putExtra("NOTIFICATION_ID", notificationId)
        }
        val dismissPendingIntent = PendingIntent.getBroadcast(
            context,
            notificationId + 2000,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // 6. Construcción final de la notificación
        val builder = NotificationCompat.Builder(context, CHANNEL_CHATS_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setColor(Color.parseColor("#7C3AED"))
            .setLargeIcon(avatarBitmap)
            .setStyle(messagingStyle)
            .setContentIntent(openPendingIntent)
            .setDeleteIntent(dismissPendingIntent)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .addAction(replyAction)
            .addAction(markReadAction)
            .addAction(openChatAction)

        if (shouldPlaySound) {
            builder.setSilent(false)
            builder.setDefaults(NotificationCompat.DEFAULT_ALL)
        } else {
            builder.setSilent(true)
            builder.setOnlyAlertOnce(true)
        }

        getManager(context).notify(notificationId, builder.build())
    }

    /**
     * Registra la respuesta del usuario enviada directamente desde la barra de notificaciones
     * y actualiza la tarjeta para cerrar el spinner de envío de Android con el avatar propio de "Yo".
     */
    fun recordSelfReply(
        context: Context,
        senderId: String,
        senderName: String,
        replyText: String,
        chatId: String,
        senderPhoto: String? = null
    ) {
        val senderKey = senderId.takeIf { it.isNotBlank() } ?: senderName
        val now = System.currentTimeMillis()
        val selfAvatar = getSelfAvatar(context)
        val selfPerson = Person.Builder()
            .setName("Yo")
            .setKey("me")
            .setIcon(IconCompat.createWithBitmap(selfAvatar))
            .build()

        val history = activeChatMessagesMap.getOrPut(senderKey) { mutableListOf() }
        synchronized(history) {
            history.add(NotificationCompat.MessagingStyle.Message(replyText, now, selfPerson))
        }

        val avatar = avatarCache[senderKey] ?: createLetterAvatar(context, senderName)
        postChatNotification(
            context = context,
            cleanName = senderName,
            senderKey = senderKey,
            chatId = chatId,
            senderId = senderId,
            senderPhoto = senderPhoto,
            avatarBitmap = avatar,
            shouldPlaySound = false
        )
    }

    fun showSaleNotification(context: Context, total: String, businessName: String) {
        if (!isNotificationEnabled(context, "notify_orders")) return
        val builder = NotificationCompat.Builder(context, CHANNEL_SALES_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setColor(Color.parseColor("#16A34A"))
            .setContentTitle("¡Venta Realizada! 💰")
            .setContentText("Se registró una venta por $total en $businessName")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)

        getManager(context).notify((System.currentTimeMillis() % 1000000).toInt(), builder.build())
    }

    fun showOrderNotification(context: Context, name: String) {
        if (!isNotificationEnabled(context, "notify_orders")) return
        val builder = NotificationCompat.Builder(context, CHANNEL_ORDERS_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setColor(Color.parseColor("#2563EB"))
            .setContentTitle("¡Nuevo Pedido! 🛵")
            .setContentText("$name ha realizado un pedido en tu tienda.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)

        getManager(context).notify(3003, builder.build())
    }

    fun showRequestNotification(context: Context, name: String) {
        if (!isNotificationEnabled(context, "notify_system")) return
        val builder = NotificationCompat.Builder(context, CHANNEL_SYSTEM_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle("Nueva Solicitud 🤝")
            .setContentText("$name desea colaborar con tu negocio.")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)

        getManager(context).notify(2002, builder.build())
    }

    fun showUpdateNotification(context: Context, latestVersionName: String, releaseNotes: String) {
        if (!isNotificationEnabled(context, "notify_system")) return
        val intent = Intent(context, SplashActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
            putExtra("START_UPDATE", true)
            com.gomezmart.app.GomezmartApplication.attachInternalIntentToken(context, this)
        }
        
        val pendingIntent = PendingIntent.getActivity(
            context, 2024, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_SYSTEM_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle("¡Nueva actualización disponible! 🚀")
            .setContentText("Toca para descargar y actualizar ahora.")
            .setStyle(NotificationCompat.BigTextStyle().bigText("Novedades:\n$releaseNotes"))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        getManager(context).notify(2024, builder.build())
    }

    fun clearSystemAnnouncementNotifications(context: Context) {
        try {
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(SYSTEM_ANNOUNCEMENT_NOTIFICATION_TAG, 4004)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                manager.activeNotifications
                    ?.filter { it.tag == SYSTEM_ANNOUNCEMENT_NOTIFICATION_TAG }
                    ?.forEach { manager.cancel(it.tag, it.id) }
            }
        } catch (_: Exception) {}
    }

    fun showSystemAnnouncementNotification(
        context: Context,
        title: String,
        message: String,
        dedupKey: String? = null
    ) {
        if (!isNotificationEnabled(context, "notify_system")) return
        val cleanTitle = title.trim().ifBlank { "📢 Comunicado GoMezMart" }
        val cleanMessage = message.trim().ifBlank { "Tienes un nuevo comunicado oficial." }

        val now = System.currentTimeMillis()
        val key = dedupKey?.trim()?.takeIf { it.isNotBlank() } ?: "$cleanTitle|||$cleanMessage"
        val prev = recentSystemAnnouncements[key]
        if (prev != null && (now - prev) < 60_000L) {
            Log.d("NotificationHelper", "Comunicado duplicado omitido ($key)")
            return
        }
        recentSystemAnnouncements[key] = now
        // Limpiar entradas antiguas (> 5 min)
        recentSystemAnnouncements.entries.removeIf { (now - it.value) > 300_000L }

        val intent = Intent(context, com.gomezmart.app.ChatActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("ORDER_ID", "SYSTEM_ANNOUNCEMENTS_CHAT")
            putExtra("OTHER_USER_ID", "SYSTEM_NOTIFICATIONS")
            putExtra("OTHER_USER_NAME", "Sistema GoMezMart 📢")
            putExtra("OTHER_USER_TITLE", "📢 Comunicados del Sistema")
            putExtra("IS_DIRECT", true)
            putExtra("IS_READ_ONLY_SYSTEM", true)
        }

        val notifId = (key.hashCode() and 0x7FFFFFFF).coerceAtLeast(4005)
        val pendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ANNOUNCEMENTS_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setColor(Color.parseColor("#7C3AED"))
            .setContentTitle(cleanTitle)
            .setContentText(cleanMessage)
            .setStyle(NotificationCompat.BigTextStyle().bigText(cleanMessage))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setNumber(1)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        getManager(context).notify(SYSTEM_ANNOUNCEMENT_NOTIFICATION_TAG, notifId, builder.build())
    }

    fun showCourtesyGiftNotification(
        context: Context,
        title: String,
        message: String,
        dedupKey: String? = null
    ) {
        if (!isNotificationEnabled(context, "notify_system")) return
        val cleanTitle = title.trim().ifBlank { "🎁 ¡Tienes un Regalo Pro/VIP!" }
        val cleanMessage = message.trim().ifBlank { "Toca para abrir tu celebración con Nexi y descubrir tus beneficios." }

        val now = System.currentTimeMillis()
        val key = "courtesy::" + (dedupKey?.trim()?.takeIf { it.isNotBlank() } ?: "$cleanTitle|||$cleanMessage")
        val prev = recentSystemAnnouncements[key]
        if (prev != null && (now - prev) < 60_000L) {
            return
        }
        recentSystemAnnouncements[key] = now

        val intent = Intent(context, SplashActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("OPEN_COURTESY_CELEBRATION", true)
            com.gomezmart.app.GomezmartApplication.attachInternalIntentToken(context, this)
        }

        val notifId = (key.hashCode() and 0x7FFFFFFF).coerceAtLeast(5001)
        val pendingIntent = PendingIntent.getActivity(
            context,
            notifId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ANNOUNCEMENTS_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setColor(Color.parseColor("#7C3AED"))
            .setContentTitle(cleanTitle)
            .setContentText(cleanMessage)
            .setStyle(NotificationCompat.BigTextStyle().bigText(cleanMessage))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_PROMO)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setNumber(1)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        getManager(context).notify(SYSTEM_ANNOUNCEMENT_NOTIFICATION_TAG, notifId, builder.build())
    }

    /**
     * Aviso de amistad con su propia notificación (no se mezcla con los chats):
     * - RECEIVED: alguien te envió una solicitud → abre Mensajes en "Solicitudes".
     * - ACCEPTED: aceptaron tu solicitud → abre Mensajes en "Amigos".
     */
    fun showFriendRequestNotification(
        context: Context,
        title: String,
        message: String,
        kind: String?,
        otherUid: String?
    ) {
        if (!isNotificationEnabled(context, "notify_chats")) return
        if (!hasNotificationPermission(context)) return
        val accepted = kind.equals("ACCEPTED", ignoreCase = true)
        val notificationId = ("friend_" + (kind ?: "") + "_" + (otherUid ?: title)).hashCode()
        val target = Intent(context, com.gomezmart.app.MailboxActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("INITIAL_TAB", if (accepted) "FRIENDS" else "REQUESTS")
        }
        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            target,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, CHANNEL_CHATS_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setColor(Color.parseColor("#7C3AED"))
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
        try {
            getManager(context).notify(notificationId, builder.build())
        } catch (_: SecurityException) {}
    }

    fun cancelFriendRequestNotification(context: Context, otherUid: String) {
        if (otherUid.isBlank()) return
        try {
            val id = ("friend_RECEIVED_$otherUid").hashCode()
            getManager(context).cancel(id)
        } catch (_: Exception) {}
    }

    fun showStoreUpdateNotification(
        context: Context,
        title: String,
        message: String,
        storeId: String?,
        storeName: String?,
        storeType: String?
    ) {
        if (storeId.isNullOrBlank()) {
            showSystemAnnouncementNotification(context, title, message)
            return
        }
        if (!isNotificationEnabled(context, "notify_system")) return
        val notificationId = storeId.hashCode()

        val targetActivity = Intent(context, com.gomezmart.app.StoreProfileActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("STORE_ID", storeId)
            if (!storeName.isNullOrBlank()) putExtra("STORE_NAME", storeName)
            if (!storeType.isNullOrBlank()) putExtra("FORCE_RUBRO", storeType)
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            targetActivity,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_ANNOUNCEMENTS_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setColor(Color.parseColor("#7C3AED"))
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        getManager(context).notify(notificationId, builder.build())
    }

    /**
     * Aviso al dueño de una tienda/página cuando alguien nuevo empieza a seguirla.
     * Al tocar la notificación se abre su página con la lista de seguidores.
     */
    fun showNewFollowerNotification(
        context: Context,
        title: String,
        message: String,
        storeId: String?,
        storeName: String?,
        storeType: String?,
        followerUid: String?
    ) {
        if (!isNotificationEnabled(context, "notify_system")) return
        if (!hasNotificationPermission(context)) return
        val resolvedStoreId = storeId?.trim().orEmpty()
        if (resolvedStoreId.isBlank()) return

        val notificationId = ("new_follower_" + resolvedStoreId + "_" + (followerUid ?: title)).hashCode()
        val targetActivity = Intent(context, com.gomezmart.app.StoreProfileActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("STORE_ID", resolvedStoreId)
            putExtra("IS_OWNER", true)
            putExtra("OPEN_FOLLOWERS", true)
            if (!storeName.isNullOrBlank()) putExtra("STORE_NAME", storeName)
            if (!storeType.isNullOrBlank()) putExtra("FORCE_RUBRO", storeType)
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            notificationId,
            targetActivity,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(context, CHANNEL_SYSTEM_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setColor(Color.parseColor("#7C3AED"))
            .setContentTitle(title.ifBlank { "⭐ Nuevo seguidor en tu página" })
            .setContentText(message)
            .setStyle(NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_SOCIAL)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)

        try {
            getManager(context).notify(notificationId, builder.build())
        } catch (_: SecurityException) {}
    }
}
