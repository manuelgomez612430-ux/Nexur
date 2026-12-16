package com.gomezmart.app.businesschat

import android.content.Context
import com.gomezmart.app.team.TeamAccess
import com.gomezmart.app.team.TeamPermissions
import com.gomezmart.app.util.AppRemoteConfigGuard
import com.gomezmart.app.util.ChatRelayManager
import com.gomezmart.app.util.ServerClock
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import java.util.UUID
import com.gomezmart.app.util.tr

/**
 * Chat del NEGOCIO, separado del chat personal (servidor: functions/businessChat.js).
 *
 *   business_inbox/{dueño}/threads/{cliente}                  una conversación por cliente
 *   business_inbox/{dueño}/threads/{cliente}/messages/{msgId}  historial compartido por el equipo
 *
 * Lo atienden el dueño y los colaboradores con el permiso `chat.business`. El negocio responde
 * escribiendo aquí; el servidor lo entrega al cliente como si lo enviara el negocio.
 *
 * Se enciende con `app_config/global.feature_flags.business_chat` (apagado por defecto) para
 * publicar primero las funciones y reglas, y recién entonces mostrar la pestaña.
 *
 * Solo existe para negocios PUBLICADOS en el Mercado: la pestaña Negocio aparece en un sistema
 * (tienda, hospedaje, préstamos) solo si ese sistema tiene su ficha en
 * `marketplace_stores/{dueño}_{TIPO}`. Las reglas y el servidor aplican la misma condición.
 */
data class BizThread(
    val ownerUid: String,
    val customerUid: String,
    val customerName: String,
    val customerPhoto: String,
    val businessType: String,
    val lastMessage: String,
    val lastMessageAt: Long,
    val lastSenderSide: String,
    val unreadForBusiness: Int,
    val status: String,
    val assignedTo: String,
    val assignedName: String,
    val source: String,
    val lastOrderId: String
) {
    val isDone: Boolean get() = status == BusinessChat.STATUS_DONE
    val waitingReply: Boolean get() = !isDone && lastSenderSide == BusinessChat.SIDE_CUSTOMER
}

data class BizMessage(
    val id: String,
    val side: String,
    val senderUid: String,
    val senderName: String,
    val message: String,
    val messageType: String,
    val timestamp: Long,
    val linkedOrderId: String,
    val productPhoto: String,
    val productPrice: Double,
    val mediaUrl: String
) {
    val fromBusiness: Boolean get() = side == BusinessChat.SIDE_BUSINESS
}

object BusinessChat {

    const val FEATURE_FLAG = "business_chat"
    const val SIDE_CUSTOMER = "CUSTOMER"
    const val SIDE_BUSINESS = "BUSINESS"
    const val STATUS_OPEN = "OPEN"
    const val STATUS_DONE = "DONE"
    const val THREAD_LIMIT = 100L
    const val MESSAGE_LIMIT = 300L
    /** Tiempo que la app espera a que el servidor mueva un pedido al negocio antes de mostrarlo como personal. */
    const val SERVER_ROUTE_GRACE_MS = 3L * 60L * 1000L

    enum class Filter { UNANSWERED, MINE, DONE, ALL }

    /** ¿Está encendido el chat del negocio? (bandera remota, apagada por defecto). */
    fun isEnabled(context: Context): Boolean =
        AppRemoteConfigGuard.isFeatureEnabled(context, FEATURE_FLAG, defaultValue = false)

    val BUSINESS_TYPES = listOf("PRODUCTS", "HOTEL", "LOANS")
    private const val BIZ_PREFS = "BusinessPrefs"
    private const val PUBLISHED_PREFS = "BusinessChatPublished"
    private const val PUBLISHED_INDEX = "marketplace_stores"

    /** Sistema en el que está la app ahora (tienda, hospedaje o préstamos). "" si no hay. */
    fun activeBusinessType(context: Context): String =
        context.getSharedPreferences(BIZ_PREFS, Context.MODE_PRIVATE)
            .getString("business_type", "").orEmpty().trim().uppercase()

    /**
     * Bandeja que atendería esta cuenta en el sistema activo, sin mirar si está publicado: la del
     * dueño para el que trabaja (si tiene el permiso) o la suya propia si tiene un negocio.
     */
    fun inboxCandidateUid(context: Context): String? {
        val me = FirebaseAuth.getInstance().currentUser ?: return null
        if (me.isAnonymous) return null
        if (TeamAccess.isCollaboratorMode(context)) {
            return TeamAccess.ownerUid(context)?.takeIf { TeamAccess.can(context, TeamPermissions.CHAT_BUSINESS) }
        }
        return me.uid.takeIf { activeBusinessType(context).isNotBlank() }
    }

    /**
     * Bandeja que atiende esta cuenta. null = no ve la pestaña Negocio: no tiene negocio, no tiene
     * el permiso o el sistema activo no está publicado en el Mercado.
     */
    fun inboxOwnerUid(context: Context): String? {
        val owner = inboxCandidateUid(context) ?: return null
        return owner.takeIf { isActiveSystemPublished(context, owner) }
    }

    /** ¿El sistema activo de [ownerUid] está publicado en el Mercado? */
    fun isActiveSystemPublished(context: Context, ownerUid: String): Boolean {
        val type = activeBusinessType(context)
        if (type.isBlank()) return false
        val local = if (TeamAccess.isCollaboratorMode(context)) null else localPublishedFlag(context, type)
        return decidePublished(cachedPublished(context, ownerUid, type), local)
    }

    /**
     * Regla: si el dueño acaba de despublicar en este teléfono, manda eso; si no, lo último que dijo
     * el Mercado; sin dato del Mercado, el interruptor local del dueño. Pura.
     */
    fun decidePublished(fromMarket: Boolean?, localOwnerFlag: Boolean?): Boolean = when {
        localOwnerFlag == false -> false
        fromMarket != null -> fromMarket
        else -> localOwnerFlag == true
    }

    /**
     * Interruptor "publicar en el Mercado" de ESE sistema en este teléfono. No usa la marca general
     * `is_online_store` para préstamos u hospedaje, porque puede ser la de la tienda.
     */
    private fun localPublishedFlag(context: Context, type: String): Boolean? {
        val prefs = context.getSharedPreferences(BIZ_PREFS, Context.MODE_PRIVATE)
        val typedKey = "${type}_is_online"
        if (prefs.contains(typedKey)) return prefs.getBoolean(typedKey, false)
        if (type == "PRODUCTS" && prefs.contains("is_online_store")) return prefs.getBoolean("is_online_store", false)
        return null
    }

    private fun cachedPublished(context: Context, ownerUid: String, type: String): Boolean? {
        val prefs = context.getSharedPreferences(PUBLISHED_PREFS, Context.MODE_PRIVATE)
        val key = "${ownerUid}_$type"
        return if (prefs.contains(key)) prefs.getBoolean(key, false) else null
    }

    /**
     * ¿[ownerUid] tiene algún sistema publicado? null = aún no se sabe. Es la condición del servidor
     * para llevar los pedidos al chat del negocio.
     */
    fun ownerHasPublishedBusiness(context: Context, ownerUid: String): Boolean? {
        val cached = BUSINESS_TYPES.map { cachedPublished(context, ownerUid, it) }
        if (cached.any { it == true }) return true
        if (cached.all { it != null }) return false
        val myUid = FirebaseAuth.getInstance().currentUser?.uid
        if (ownerUid == myUid && !TeamAccess.isCollaboratorMode(context)) {
            val local = BUSINESS_TYPES.map { localPublishedFlag(context, it) }
            if (local.any { it == true }) return true
        }
        return null
    }

    /**
     * Pregunta al Mercado qué sistemas de [ownerUid] están publicados y lo guarda. [onDone] recibe
     * true si algo cambió respecto de lo guardado.
     */
    fun refreshPublished(context: Context, ownerUid: String, onDone: (changed: Boolean) -> Unit = {}) {
        if (ownerUid.isBlank()) { onDone(false); return }
        val app = context.applicationContext
        val tasks = BUSINESS_TYPES.map { type ->
            db().collection(PUBLISHED_INDEX).document("${ownerUid}_$type").get()
        }
        com.google.android.gms.tasks.Tasks.whenAllComplete(tasks).addOnCompleteListener {
            val prefs = app.getSharedPreferences(PUBLISHED_PREFS, Context.MODE_PRIVATE)
            val edit = prefs.edit()
            var changed = false
            BUSINESS_TYPES.forEachIndexed { i, type ->
                val task = tasks[i]
                if (!task.isSuccessful) return@forEachIndexed
                val published = task.result?.exists() == true
                val key = "${ownerUid}_$type"
                if (!prefs.contains(key) || prefs.getBoolean(key, false) != published) changed = true
                edit.putBoolean(key, published)
            }
            edit.apply()
            onDone(changed)
        }
    }

    /**
     * ¿Un mensaje del buzón personal es en realidad para el negocio? Misma regla que el servidor
     * (`isBusinessBoundPending`): el servidor lo mueve, así que la app no lo guarda como personal.
     */
    fun isBusinessBoundPending(
        myUid: String,
        senderId: String,
        productStoreId: String,
        messageType: String,
        channel: String
    ): Boolean {
        if (myUid.isBlank() || senderId.isBlank() || senderId == myUid) return false
        if (channel.equals("BUSINESS", ignoreCase = true)) return false
        val type = messageType.uppercase()
        if (type == "REACTION" || type == "MESSAGE_EDIT") return false
        return productStoreId == myUid
    }

    /** Conversaciones que se ven con cada filtro, las que esperan respuesta primero. Pura. */
    fun filterThreads(all: List<BizThread>, filter: Filter, myUid: String): List<BizThread> {
        val picked = when (filter) {
            Filter.UNANSWERED -> all.filter { it.waitingReply }
            Filter.MINE -> all.filter { !it.isDone && it.assignedTo == myUid }
            Filter.DONE -> all.filter { it.isDone }
            Filter.ALL -> all
        }
        return picked.sortedWith(
            compareByDescending<BizThread> { it.waitingReply }.thenByDescending { it.lastMessageAt }
        )
    }

    fun countUnanswered(all: List<BizThread>): Int = all.count { it.waitingReply }

    /** Texto corto de quién atiende. Pura. */
    fun assigneeLabel(thread: BizThread, myUid: String): String = when {
        thread.isDone -> if (thread.assignedName.isNotBlank()) "Terminado · ${thread.assignedName}" else "Terminado"
        thread.assignedTo.isBlank() -> "Sin asignar"
        thread.assignedTo == myUid -> tr(com.gomezmart.app.R.string.c_atiendes_tu)
        else -> "Atiende ${thread.assignedName.ifBlank { "otra persona" }}"
    }

    /** Etiqueta del origen: Pedido, Producto, Reserva o Pregunta. Pura. */
    fun sourceLabel(thread: BizThread): String = when {
        thread.lastOrderId.isNotBlank() || thread.source == "ORDER" ->
            if (thread.businessType == "HOTEL") "Reserva" else "Pedido"
        thread.source == "PRODUCT" -> "Producto"
        else -> "Pregunta"
    }

    // ------------------------------------------------------------------ Firestore

    private fun db() = FirebaseFirestore.getInstance()
    private fun threads(ownerUid: String) = db().collection("business_inbox").document(ownerUid).collection("threads")
    private fun messages(ownerUid: String, customerUid: String) =
        threads(ownerUid).document(customerUid).collection("messages")

    fun threadFrom(doc: DocumentSnapshot): BizThread = BizThread(
        ownerUid = doc.getString("ownerUid").orEmpty(),
        customerUid = doc.id,
        customerName = doc.getString("customerName").orEmpty().ifBlank { "Cliente" },
        customerPhoto = doc.getString("customerPhoto").orEmpty(),
        businessType = doc.getString("businessType").orEmpty(),
        lastMessage = doc.getString("lastMessage").orEmpty(),
        lastMessageAt = doc.getLong("lastMessageAt") ?: 0L,
        lastSenderSide = doc.getString("lastSenderSide").orEmpty(),
        unreadForBusiness = (doc.getLong("unreadForBusiness") ?: 0L).toInt(),
        status = doc.getString("status").orEmpty().ifBlank { STATUS_OPEN },
        assignedTo = doc.getString("assignedTo").orEmpty(),
        assignedName = doc.getString("assignedName").orEmpty(),
        source = doc.getString("source").orEmpty(),
        lastOrderId = doc.getString("lastOrderId").orEmpty()
    )

    private fun messageFrom(doc: DocumentSnapshot): BizMessage = BizMessage(
        id = doc.id,
        side = doc.getString("side").orEmpty(),
        senderUid = doc.getString("senderUid").orEmpty(),
        senderName = doc.getString("senderName").orEmpty(),
        message = doc.getString("message").orEmpty(),
        messageType = doc.getString("messageType").orEmpty().ifBlank { "TEXT" },
        timestamp = doc.getLong("timestamp") ?: 0L,
        linkedOrderId = doc.getString("linkedOrderId").orEmpty(),
        productPhoto = doc.getString("productPhoto").orEmpty(),
        productPrice = doc.getDouble("productPrice") ?: 0.0,
        mediaUrl = doc.getString("mediaUrl").orEmpty().ifBlank { doc.getString("tempMediaUrl").orEmpty() }
    )

    fun listenThreads(ownerUid: String, onChange: (List<BizThread>) -> Unit, onError: (Exception) -> Unit): ListenerRegistration =
        threads(ownerUid).orderBy("lastMessageAt", Query.Direction.DESCENDING).limit(THREAD_LIMIT)
            .addSnapshotListener { snap, e ->
                if (e != null) { onError(e); return@addSnapshotListener }
                onChange(snap?.documents?.map(::threadFrom).orEmpty())
            }

    fun listenThread(ownerUid: String, customerUid: String, onChange: (BizThread?) -> Unit): ListenerRegistration =
        threads(ownerUid).document(customerUid).addSnapshotListener { snap, _ ->
            onChange(snap?.takeIf { it.exists() }?.let(::threadFrom))
        }

    fun listenMessages(ownerUid: String, customerUid: String, onChange: (List<BizMessage>) -> Unit, onError: (Exception) -> Unit): ListenerRegistration =
        messages(ownerUid, customerUid).orderBy("timestamp", Query.Direction.ASCENDING).limitToLast(MESSAGE_LIMIT)
            .addSnapshotListener { snap, e ->
                if (e != null) { onError(e); return@addSnapshotListener }
                onChange(snap?.documents?.map(::messageFrom).orEmpty())
            }

    /**
     * Responde como el negocio. La escritura queda en la cola de Firestore si no hay red y el
     * servidor la entrega al cliente al llegar.
     */
    fun sendReply(context: Context, ownerUid: String, customerUid: String, text: String): String? {
        val clean = text.trim().take(4000)
        if (clean.isEmpty()) return null
        val me = ChatRelayManager.getMySenderSummary(context)
        if (me.uid.isBlank()) return null
        val id = UUID.randomUUID().toString()
        val payload = hashMapOf<String, Any>(
            "id" to id,
            "side" to SIDE_BUSINESS,
            "senderUid" to me.uid,
            "senderName" to me.name.take(120),
            "message" to clean,
            "messageType" to "TEXT",
            "timestamp" to ServerClock.now(context)
        )
        messages(ownerUid, customerUid).document(id).set(payload)
        return id
    }

    fun markRead(context: Context, ownerUid: String, customerUid: String) {
        val myUid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        threads(ownerUid).document(customerUid).update(
            mapOf(
                "businessReadAt" to ServerClock.now(context),
                "businessReadBy" to myUid,
                "unreadForBusiness" to 0
            )
        )
    }

    fun assignToMe(context: Context, ownerUid: String, customerUid: String) {
        val me = ChatRelayManager.getMySenderSummary(context)
        if (me.uid.isBlank()) return
        threads(ownerUid).document(customerUid).update(
            mapOf("assignedTo" to me.uid, "assignedName" to me.name.take(120), "status" to STATUS_OPEN)
        )
    }

    fun setDone(ownerUid: String, customerUid: String, done: Boolean) {
        threads(ownerUid).document(customerUid).update("status", if (done) STATUS_DONE else STATUS_OPEN)
    }
}

/**
 * Lado del CLIENTE: negocios con los que este teléfono conversa como cliente (abrió el chat desde
 * su página, un producto o un pedido, o el negocio le respondió por su chat de negocio). Lo que el
 * cliente escribe a esas cuentas lleva `productStoreId = negocio` y el servidor lo lleva a la
 * bandeja del negocio en vez del chat personal del dueño.
 */
object BusinessChatContext {
    private const val PREFS = "BusinessChatContext"
    private const val KEY = "owners"
    private const val MAX = 300

    fun mark(context: Context, ownerUid: String?) {
        val uid = ownerUid?.trim().orEmpty()
        if (uid.isBlank()) return
        if (uid == FirebaseAuth.getInstance().currentUser?.uid) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val set = prefs.getStringSet(KEY, emptySet()).orEmpty()
        if (uid in set) return
        val next = (set + uid).let { if (it.size > MAX) it.drop(it.size - MAX).toSet() else it }
        prefs.edit().putStringSet(KEY, next).apply()
    }

    fun isBusiness(context: Context, otherUid: String?): Boolean {
        val uid = otherUid?.trim().orEmpty()
        if (uid.isBlank()) return false
        return uid in context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY, emptySet()).orEmpty()
    }
}

/** Aviso "🏪 Ana · Bodega Sol": al tocarlo abre esa conversación del negocio. */
object BusinessChatNotifications {
    fun show(context: Context, data: Map<String, String>) {
        val recipient = data["recipientUid"].orEmpty()
        val current = FirebaseAuth.getInstance().currentUser?.uid
        if (current == null || (recipient.isNotBlank() && recipient != current)) return
        val owner = data["ownerUid"].orEmpty()
        val customer = data["customerUid"].orEmpty()
        if (owner.isBlank() || customer.isBlank()) return
        if (BusinessChatActivity.openCustomerUid == customer) return // ya lo está viendo
        val title = data["title"].orEmpty().ifBlank { tr(com.gomezmart.app.R.string.c_mensaje_de_un_cliente) }
        val message = data["message"].orEmpty()
        val intent = BusinessChatActivity.intent(context, owner, customer)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        val id = 3500 + (customer.hashCode() and 0x3FF)
        val pending = android.app.PendingIntent.getActivity(
            context, id, intent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
        )
        com.gomezmart.app.util.NotificationHelper.ensureChannels(context)
        val notification = androidx.core.app.NotificationCompat.Builder(context, com.gomezmart.app.util.NotificationHelper.CHANNEL_CHATS_ID)
            .setSmallIcon(com.gomezmart.app.R.drawable.ic_notification_gomezmart)
            .setContentTitle(title)
            .setContentText(message)
            .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(message))
            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
            .setCategory(androidx.core.app.NotificationCompat.CATEGORY_MESSAGE)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .also {
                com.gomezmart.app.util.NotificationSounds.applySound(
                    it, context, com.gomezmart.app.util.NotificationSounds.Kind.MENSAJE
                )
            }
            .build()
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // Sin permiso de notificaciones: lo verá en Mensajes › Negocio.
        }
    }
}
