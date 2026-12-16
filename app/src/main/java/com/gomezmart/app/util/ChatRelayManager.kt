package com.gomezmart.app.util

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.data.ChatDatabase
import com.gomezmart.app.data.ChatMessage
import com.gomezmart.app.data.DirectChat
import com.gomezmart.app.data.LocalChatEntity
import com.gomezmart.app.data.LocalChatMessageEntity
import com.gomezmart.app.network.ChatBackupWorker
import com.gomezmart.app.network.ChatOutboxWorker
import com.gomezmart.app.network.FcmHelper
import com.gomezmart.app.network.SupabaseManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Motor de mensajería local-first estilo WhatsApp ("Store-and-Forward"):
 * - Todo el historial y multimedia vive en Room + `filesDir/chat_media`.
 * - Firebase (`chat_inbox/{uid}/pending`) y Supabase (`temp_chat_media/`) se usan SOLO
 *   como buzón temporal mientras el receptor recibe el mensaje.
 * - Estados determinísticos y monotónicos:
 *   PENDING (reloj) -> SENT (1 check gris) -> DELIVERED (2 checks grises) -> READ (2 checks azules).
 * - Usa mapas anidados reales en `chat_status/{chatId}` (sin bug de dot-notation) y compensación
 *   anti Clock-Skew para garantizar confirmaciones instantáneas entre dispositivos.
 */
object ChatRelayManager {

    private const val TAG = "ChatRelayManager"
    private const val BUCKET_USERS = com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET
    private const val TEMP_TTL_MS = 30L * 24L * 60L * 60L * 1000L
    // Listener global de chat_status: solo los 50 chats con mensajes más recientes (lastMessageAt se
    // escribe en cada envío). Índice participants CONTAINS + lastMessageAt DESC en firestore.indexes.json.
    // Un chat abierto tiene además su propio listener por documento, así que no pierde los ✓✓.
    internal const val CHAT_STATUS_LISTEN_LIMIT = 50L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val inFlightMessageIds: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    private val inFlightOutboxIds: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    // Caché en memoria de bloqueados por UID para evitar lecturas de red por cada mensaje entrante
    @Volatile
    private var blockedCacheUid: String? = null
    private val blockedUidsCache: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
    private var blockedListenerReg: ListenerRegistration? = null

    // Singleton de escucha global de estados (ticks ✓✓ en bandeja y chats)
    @Volatile
    private var globalStatusUid: String? = null
    private var globalStatusReg: ListenerRegistration? = null

    // Singleton de escucha del buzón entrante para evitar listeners duplicados por pantalla
    @Volatile
    private var activeInboxUid: String? = null
    private var activeInboxReg: ListenerRegistration? = null
    private var activeInboxRefCount: Int = 0
    private val listenerLock = Any()

    // Indicador en vivo de "escribiendo..." (chatIds donde el otro participante está tecleando)
    private val _typingChatIds = MutableStateFlow<Set<String>>(emptySet())
    val typingChatIds: StateFlow<Set<String>> = _typingChatIds.asStateFlow()
    private val typingExpiryJobs = ConcurrentHashMap<String, Job>()

    // Último latido de "escribiendo" visto por chat: un valor NUEVO significa que el otro acaba de
    // teclear, sin importar la diferencia de reloj entre teléfonos (antes, con el reloj de este
    // teléfono adelantado o atrasado unos segundos, el indicador nunca aparecía).
    private val lastSeenTypingTs = ConcurrentHashMap<String, Long>()

    private fun updateRemoteTypingState(chatId: String, typingTimestampMs: Long, serverNowMs: Long) {
        if (chatId.isBlank()) return
        val previous = lastSeenTypingTs.put(chatId, typingTimestampMs)
        if (typingTimestampMs > 0L && previous != null && previous == typingTimestampMs) {
            return // el documento cambió por otra cosa (entrega/lectura): no tocar el indicador
        }
        val remainingMs = when {
            typingTimestampMs <= 0L -> 0L
            // Latido nuevo recibido en vivo: vale el TTL completo desde que llegó.
            previous != null -> ChatTypingHelper.TYPING_TTL_MS
            // Primera lectura del documento: solo si el latido es reciente según el reloj.
            else -> ChatTypingHelper.remainingActiveMs(typingTimestampMs, serverNowMs)
        }
        typingExpiryJobs.remove(chatId)?.cancel()
        if (remainingMs > 0L) {
            if (chatId !in _typingChatIds.value) {
                _typingChatIds.value = _typingChatIds.value + chatId
            }
            typingExpiryJobs[chatId] = scope.launch {
                delay(remainingMs)
                typingExpiryJobs.remove(chatId)
                if (chatId in _typingChatIds.value) {
                    _typingChatIds.value = _typingChatIds.value - chatId
                }
            }
        } else {
            if (chatId in _typingChatIds.value) {
                _typingChatIds.value = _typingChatIds.value - chatId
            }
        }
    }

    private fun clearRemoteTypingState(chatId: String) {
        if (chatId.isBlank()) return
        typingExpiryJobs.remove(chatId)?.cancel()
        if (chatId in _typingChatIds.value) {
            _typingChatIds.value = _typingChatIds.value - chatId
        }
    }

    /**
     * Publica si el usuario actual está escribiendo en un chat directo usando `chat_status/{chatId}`.
     * Usa `FieldValue.serverTimestamp()` al activar para evitar desfase de reloj entre teléfonos.
     */
    fun setTypingStatus(context: Context, chatId: String, otherUid: String, isTyping: Boolean) {
        val myUid = getCurrentUid() ?: return
        val canonicalOther = canonicalizeOtherUid(otherUid)
        if (canonicalOther.isBlank() ||
            canonicalOther == "SYSTEM_NOTIFICATIONS" ||
            canonicalOther == "AI_ASSISTANT" ||
            chatId == "SYSTEM_ANNOUNCEMENTS_CHAT" ||
            chatId == "AI_ASSISTANT_CHAT"
        ) return
        if (!isNetworkConnected(context)) return

        val canonicalChatId = buildDirectChatId(myUid, canonicalOther)
        val typingValue: Any = if (isTyping) FieldValue.serverTimestamp() else 0L
        val payload = mapOf<String, Any>(
            "participants" to listOf(myUid, canonicalOther).distinct().sorted(),
            "typingAt" to mapOf(myUid to typingValue)
        )
        try {
            writeChatStatus(canonicalChatId, payload, "escribiendo")
        } catch (e: Exception) {
            reportStatusWriteFailure("escribiendo", e)
        }
    }

    // Un solo lote del buzón a la vez (listener, push y Worker comparten esta puerta).
    private val inboxProcessMutex = Mutex()
    // Fotos recibidas que se están descargando ahora mismo (evita bajar la misma dos veces).
    private val mediaDownloadsInFlight: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
    // Referencia del buzón que se mantiene mientras la app está en primer plano (cualquier pantalla).
    private var appForegroundInboxReg: ListenerRegistration? = null
    private var appForegroundInboxUid: String? = null

    /**
     * La app pasó a primer plano: el buzón se escucha en cualquier pantalla, no solo en las de chat,
     * así los mensajes entran (y el emisor ve ✓✓) mientras el usuario usa otra parte de la app.
     */
    fun onAppForegrounded(context: Context) {
        val uid = getCurrentUid()
        val stale = synchronized(listenerLock) {
            if (appForegroundInboxReg != null && appForegroundInboxUid == uid) return
            // Cambió la cuenta o se cerró sesión: soltar la referencia de la cuenta anterior.
            appForegroundInboxReg.also {
                appForegroundInboxReg = null
                appForegroundInboxUid = null
            }
        }
        stale?.remove()
        if (uid == null) return
        scope.launch { ServerClock.refreshIfStale(context.applicationContext) }
        val reg = startInboxRelayListener(context.applicationContext) ?: return
        synchronized(listenerLock) {
            if (appForegroundInboxReg == null) {
                appForegroundInboxReg = reg
                appForegroundInboxUid = uid
                return
            }
        }
        reg.remove() // otra llamada ganó la carrera
    }

    /** La app pasó a segundo plano: se suelta la referencia (los avisos push siguen trayendo mensajes). */
    fun onAppBackgrounded() {
        val reg = synchronized(listenerLock) {
            appForegroundInboxReg.also {
                appForegroundInboxReg = null
                appForegroundInboxUid = null
            }
        }
        reg?.remove()
    }

    /**
     * Descarga al teléfono las fotos recibidas que todavía se muestran desde la copia temporal en la nube,
     * y borra esa copia cuando ya está guardada. Corre fuera del candado del buzón.
     */
    fun downloadPendingIncomingMedia(context: Context, myUid: String) {
        val appCtx = context.applicationContext
        scope.launch {
            val dao = ChatDatabase.getInstance(appCtx).chatDao()
            val pending = try {
                dao.getIncomingImagesPendingDownload(myUid)
            } catch (_: Exception) {
                emptyList()
            }
            val touchedChats = mutableSetOf<String>()
            for (msg in pending) {
                val url = msg.remoteMediaTempUrl ?: continue
                if (!mediaDownloadsInFlight.add(msg.id)) continue
                try {
                    val saved = ChatMediaStorageHelper.downloadRemoteImageToLocal(
                        context = appCtx,
                        ownerUid = myUid,
                        chatId = msg.chatId,
                        messageId = msg.id,
                        remoteUrl = url
                    ) ?: continue
                    dao.markIncomingMediaDownloaded(myUid, msg.id, saved.absolutePath)
                    touchedChats.add(msg.chatId)
                    val tempPath = msg.remoteMediaStoragePath.orEmpty().trim()
                    if (tempPath.startsWith("temp_chat_media/") &&
                        !tempPath.contains("..") &&
                        !tempPath.contains("\\") &&
                        !tempPath.contains("%2e", ignoreCase = true)
                    ) {
                        runCatching { SupabaseManager.deleteImage(BUCKET_USERS, tempPath) }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "No se pudo descargar la foto ${msg.id}: ${e.message}")
                } finally {
                    mediaDownloadsInFlight.remove(msg.id)
                }
            }
            touchedChats.forEach { cid ->
                appCtx.sendBroadcast(Intent("com.gomezmart.app.NEW_CHAT_MESSAGE").apply {
                    putExtra("chatId", cid)
                    setPackage(appCtx.packageName)
                })
            }
        }
    }

    /**
     * Normaliza cualquier identificador de contacto/tienda al UID canónico de su dueño,
     * unificando chats abiertos desde una tienda/hotel/préstamo con el chat personal del dueño.
     */
    fun canonicalizeOtherUid(rawUid: String?): String {
        val trimmed = rawUid?.trim().orEmpty()
        if (trimmed.isBlank()) return ""
        if (trimmed == "SYSTEM_NOTIFICATIONS" || trimmed == "AI_ASSISTANT") return trimmed

        var cleaned = trimmed
        if (cleaned.startsWith("store_", ignoreCase = true) && cleaned.length > 6) {
            cleaned = cleaned.substring(6)
        }
        val knownSuffixes = listOf("_PRODUCTS", "_HOTEL", "_LOANS", "_STORE", "_BUSINESS")
        for (suffix in knownSuffixes) {
            if (cleaned.endsWith(suffix, ignoreCase = true) && cleaned.length > suffix.length + 4) {
                cleaned = cleaned.dropLast(suffix.length)
                break
            }
        }
        return cleaned.trim()
    }

    /**
     * Conserva el nombre real de la persona cuando se abre un chat desde su negocio
     * (evita que "Comercial Gómez" sobrescriba a "Manuel Gómez" cuando el rol ya dice "Dueño de ...").
     */
    fun resolvePreferredContactName(
        existingName: String?,
        incomingName: String?,
        incomingTitle: String?
    ): String {
        val cleanExisting = UserDeduplicationHelper.cleanDisplayName(existingName.orEmpty())
        val cleanIncoming = UserDeduplicationHelper.cleanDisplayName(incomingName.orEmpty())
        val cleanTitle = incomingTitle?.trim().orEmpty()

        val incomingLooksLikeStoreName = CanonicalUserIdentityResolver.looksLikeStoreNameForTitle(cleanIncoming, cleanTitle)
        if (incomingLooksLikeStoreName && CanonicalUserIdentityResolver.isUsablePersonName(cleanExisting)) {
            return cleanExisting
        }
        return CanonicalUserIdentityResolver.resolveBestPeerName(
            directoryName = null,
            userRootName = cleanIncoming,
            fallbackName = cleanExisting,
            title = cleanTitle,
            defaultFallback = "Usuario"
        )
    }

    fun buildDirectChatId(uidA: String, uidB: String): String {
        val a = canonicalizeOtherUid(uidA)
        val b = canonicalizeOtherUid(uidB)
        return if (a < b) "${a}_$b" else "${b}_$a"
    }

    /**
     * Construye el payload de `chat_status/{chatId}` usando MAPAS ANIDADOS reales.
     * Evita el bug de Firestore `set(merge)` donde `"lastDeliveredAt.$uid"` creaba una clave
     * literal con punto en lugar de un mapa anidado `{ lastDeliveredAt: { uid: ts } }`.
     */
    fun buildNestedStatusPayload(
        participants: List<String>,
        deliveredByUid: Pair<String, Long>? = null,
        readByUid: Pair<String, Long>? = null,
        requestStatus: String? = null,
        requestedBy: String? = null,
        lastMessageAt: Long? = null,
        senderProfile: MyProfileSummary? = null,
        clearTypingUid: String? = null
    ): Map<String, Any> {
        val payload = mutableMapOf<String, Any>(
            "participants" to participants.distinct().sorted()
        )
        if (deliveredByUid != null && deliveredByUid.first.isNotBlank() && deliveredByUid.second > 0L) {
            payload["lastDeliveredAt"] = mapOf(deliveredByUid.first to deliveredByUid.second)
        }
        if (readByUid != null && readByUid.first.isNotBlank() && readByUid.second > 0L) {
            payload["lastReadAt"] = mapOf(readByUid.first to readByUid.second)
        }
        if (!requestStatus.isNullOrBlank()) {
            payload["requestStatus"] = requestStatus
        }
        if (requestedBy != null) {
            payload["requestedBy"] = requestedBy
        }
        if (lastMessageAt != null && lastMessageAt > 0L) {
            payload["lastMessageAt"] = lastMessageAt
        }
        if (!clearTypingUid.isNullOrBlank()) {
            payload["typingAt"] = mapOf(clearTypingUid to 0L)
        }
        if (senderProfile != null && senderProfile.uid.isNotBlank()) {
            payload["participantNames"] = mapOf(senderProfile.uid to senderProfile.name)
            payload["participantTitles"] = mapOf(senderProfile.uid to senderProfile.title)
            if (senderProfile.photo.isNotBlank()) {
                payload["participantPhotos"] = mapOf(senderProfile.uid to senderProfile.photo)
            }
            if (senderProfile.bizLogo.isNotBlank()) {
                payload["participantBusinessLogos"] = mapOf(senderProfile.uid to senderProfile.bizLogo)
            }
        }
        return payload
    }

    /**
     * Lee el timestamp por usuario desde un documento `chat_status`, soportando tanto el formato
     * correcto de mapa anidado `{ lastReadAt: { uid: ts } }` como el formato legacy con punto.
     */
    fun extractPerUserTimestamp(snap: DocumentSnapshot, fieldName: String, uid: String): Long {
        if (uid.isBlank()) return 0L
        val nestedMap = snap.get(fieldName) as? Map<*, *>
        val nestedTs = extractMillis(nestedMap?.get(uid))
        val legacyFlatTs = try {
            extractMillis(snap.data?.get("$fieldName.$uid"))
        } catch (_: Exception) {
            0L
        }
        return maxOf(nestedTs, legacyFlatTs)
    }

    /**
     * Calcula el timestamp ACK compensando el Clock Skew entre emisor y receptor.
     */
    fun computeClockSkewSafeAckTimestamp(messageTimestamp: Long, localNowMs: Long = System.currentTimeMillis()): Long {
        return maxOf(localNowMs, messageTimestamp)
    }

    /**
     * Resuelve el estado monotónico de un mensaje (nunca retrocede de READ a DELIVERED ni de DELIVERED a SENT).
     */
    fun resolveMonotonicStatus(
        currentStatus: String,
        messageTimestamp: Long,
        otherDeliveredAt: Long,
        otherReadAt: Long
    ): String {
        val rankCurrent = statusRank(currentStatus)
        val candidate = when {
            otherReadAt >= messageTimestamp && otherReadAt > 0L -> "READ"
            otherDeliveredAt >= messageTimestamp && otherDeliveredAt > 0L -> "DELIVERED"
            else -> currentStatus
        }
        return if (statusRank(candidate) >= rankCurrent) candidate else currentStatus
    }

    private fun statusRank(status: String): Int = when (status.uppercase()) {
        "FAILED" -> 0
        "PENDING", "UPLOADING" -> 1
        "SENT" -> 2
        "DELIVERED" -> 3
        "READ" -> 4
        else -> 1
    }

    fun isNetworkConnected(context: Context): Boolean {
        return try {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
            val net = cm.activeNetwork ?: return false
            val cap = cm.getNetworkCapabilities(net) ?: return false
            cap.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun isTransientNetworkError(e: Throwable): Boolean {
        if (e is FirebaseNetworkException) return true
        if (e is FirebaseFirestoreException) {
            return e.code == FirebaseFirestoreException.Code.UNAVAILABLE ||
                e.code == FirebaseFirestoreException.Code.DEADLINE_EXCEEDED ||
                e.code == FirebaseFirestoreException.Code.ABORTED
        }
        val msg = (e.message ?: "").lowercase()
        return msg.contains("unavailable") ||
            msg.contains("unable to resolve host") ||
            msg.contains("network") ||
            msg.contains("timeout") ||
            msg.contains("failed to connect")
    }

    fun getCurrentUid(): String? {
        val user = try { FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        if (user == null || user.isAnonymous) return null
        return user.uid
    }

    fun getMySenderSummary(context: Context): MyProfileSummary {
        val prefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val user = try { FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        val myUid = user?.uid ?: ""
        val rawName = prefs.getString("user_full_name", user?.displayName)
        val myName = UserNameGenerator.getOrGenerateName(context, rawName, myUid)
        val myPhoto = prefs.getString("user_photo_url", user?.photoUrl?.toString()) ?: ""

        val roleSnapshot = AccountRoleResolver.readCachedRole(context)
        val myTitle = roleSnapshot.roleLabel
        val myBizLogo = roleSnapshot.primaryBusinessLogoUrl

        return MyProfileSummary(myUid, myName, myPhoto, myTitle, myBizLogo)
    }

    data class MyProfileSummary(
        val uid: String,
        val name: String,
        val photo: String,
        val title: String,
        val bizLogo: String
    )

    @Volatile private var authWatcherInstalled = false
    @Volatile private var lastAuthUid: String? = null
    @Volatile private var appContextForListeners: Context? = null

    /**
     * Cambio de sesión: al cerrar sesión los listeners recibían PERMISSION_DENIED y morían, pero sus
     * registros seguían "activos", así que al volver a entrar con la misma cuenta nunca se volvían a
     * crear (sin mensajes nuevos, ✓✓ ni colas hasta reiniciar la app). Ahora se desmontan al salir o
     * cambiar de cuenta y se vuelven a montar al entrar si alguna pantalla los sigue usando.
     */
    private fun ensureAuthWatcher() {
        if (authWatcherInstalled) return
        synchronized(listenerLock) {
            if (authWatcherInstalled) return
            authWatcherInstalled = true
            lastAuthUid = getCurrentUid()
        }
        try {
            FirebaseAuth.getInstance().addAuthStateListener { auth ->
                val user = auth.currentUser
                val uid = if (user == null || user.isAnonymous) null else user.uid
                if (!sessionChanged(lastAuthUid, uid)) return@addAuthStateListener
                lastAuthUid = uid
                synchronized(listenerLock) {
                    removeRealtimeListenersLocked()
                    inFlightMessageIds.clear()
                    inFlightOutboxIds.clear()
                    lastSendErrorCodes.clear()
                    statusSweepDoneFor = null
                    listenerAttempt = 0
                    val ctx = appContextForListeners
                    if (uid != null && ctx != null && activeInboxRefCount > 0) {
                        ensureRealtimeListenersLocked(ctx, uid)
                    }
                }
                val ctx = appContextForListeners
                if (uid != null && ctx != null) {
                    scope.launch {
                        requeueRecentFailedMessages(ctx, uid)
                        flushPendingOutbox(ctx)
                    }
                }
            }
        } catch (e: Exception) {
            ErrorReporter.report(TAG, e, "No se pudo vigilar el cambio de sesión del chat")
        }
    }

    private fun removeRealtimeListenersLocked() {
        activeInboxReg?.remove()
        activeInboxReg = null
        globalStatusReg?.remove()
        globalStatusReg = null
        blockedListenerReg?.remove()
        blockedListenerReg = null
        blockedUidsCache.clear()
        activeInboxUid = null
        globalStatusUid = null
        blockedCacheUid = null
    }

    @Volatile private var listenerRetryScheduled = false

    /**
     * Un listener de Firestore que recibe un error queda muerto para siempre. Antes el error se ignoraba
     * y ese teléfono dejaba de recibir mensajes o ✓✓ hasta reiniciar la app: ahora se registra y se
     * vuelve a montar con espera creciente mientras alguna pantalla lo necesite.
     */
    private fun onListenerFailed(which: String, error: Exception, attempt: Int) {
        ErrorReporter.report(TAG, error, "Listener de chat detenido ($which), se vuelve a conectar")
        synchronized(listenerLock) {
            when (which) {
                "buzón" -> { activeInboxReg?.remove(); activeInboxReg = null }
                "estado" -> { globalStatusReg?.remove(); globalStatusReg = null }
                "bloqueados" -> { blockedListenerReg?.remove(); blockedListenerReg = null }
            }
            if (listenerRetryScheduled) return
            listenerRetryScheduled = true
        }
        scope.launch {
            kotlinx.coroutines.delay(listenerRetryDelayMs(attempt))
            synchronized(listenerLock) {
                listenerRetryScheduled = false
                val uid = getCurrentUid()
                val ctx = appContextForListeners
                if (uid != null && ctx != null && activeInboxRefCount > 0) {
                    listenerAttempt = attempt + 1
                    ensureRealtimeListenersLocked(ctx, uid)
                }
            }
        }
    }

    @Volatile private var listenerAttempt = 0

    /** Espera antes de volver a montar un listener caído: 2 s, 4 s, 8 s... hasta 60 s. Puro, para tests. */
    fun listenerRetryDelayMs(attempt: Int): Long =
        (2_000L shl attempt.coerceIn(0, 5)).coerceAtMost(60_000L)

    /** Crea los listeners que falten (bloqueados, ✓✓ global y buzón). Llamar con [listenerLock]. */
    private fun ensureRealtimeListenersLocked(appCtx: Context, myUid: String) {
        appContextForListeners = appCtx
        val db = FirebaseFirestore.getInstance()

        // 1) Caché en vivo de bloqueados (elimina lectura de red por cada mensaje entrante)
        if (blockedCacheUid != myUid || blockedListenerReg == null) {
            blockedListenerReg?.remove()
            blockedCacheUid = myUid
            blockedUidsCache.clear()
            blockedListenerReg = db.collection("users").document(myUid)
                .collection("blocked_users")
                .addSnapshotListener { snap, error ->
                    if (error != null) {
                        onListenerFailed("bloqueados", error, listenerAttempt)
                        return@addSnapshotListener
                    }
                    if (snap == null) return@addSnapshotListener
                    blockedUidsCache.clear()
                    snap.documents.forEach { blockedUidsCache.add(it.id) }
                }
        }

        // 2) Listener global de chat_status para actualizar ✓✓ y ✓✓ azules en bandeja y chat abierto
        if (globalStatusUid != myUid || globalStatusReg == null) {
            globalStatusReg?.remove()
            globalStatusUid = myUid
            globalStatusReg = db.collection("chat_status")
                .whereArrayContains("participants", myUid)
                .orderBy("lastMessageAt", Query.Direction.DESCENDING)
                .limit(CHAT_STATUS_LISTEN_LIMIT)
                .addSnapshotListener { snap, error ->
                    if (error != null) {
                        onListenerFailed("estado", error, listenerAttempt)
                        return@addSnapshotListener
                    }
                    if (snap == null || snap.isEmpty) return@addSnapshotListener
                    listenerAttempt = 0
                    // Solo los chats que cambiaron (la primera vez llegan todos como ADDED).
                    val docs = snap.documentChanges
                        .filter { it.type != com.google.firebase.firestore.DocumentChange.Type.REMOVED }
                        .map { it.document }
                    if (docs.isEmpty()) return@addSnapshotListener
                    scope.launch {
                        applyChatStatusBatch(appCtx, myUid, docs)
                    }
                }
            // Documentos sin lastMessageAt no aparecen en esa consulta (orderBy los excluye) y sus ✓✓
            // solo se actualizaban con el chat abierto: se les pone la hora del último mensaje local.
            sweepChatStatusOnce(appCtx, myUid)
        }

        // 3) Listener único del buzón de entrada `chat_inbox/{myUid}/pending`
        if (activeInboxReg == null || activeInboxUid != myUid) {
            activeInboxReg?.remove()
            activeInboxUid = myUid
            // El buzón se vacía al procesar cada mensaje: la ventana de 100 avanza sola.
            activeInboxReg = db.collection("chat_inbox").document(myUid).collection("pending")
                .orderBy("timestamp", Query.Direction.ASCENDING)
                .limit(100)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        onListenerFailed("buzón", error, listenerAttempt)
                        return@addSnapshotListener
                    }
                    if (snapshot == null || snapshot.isEmpty) return@addSnapshotListener
                    listenerAttempt = 0
                    val docs = snapshot.documents
                    scope.launch {
                        processPendingDocuments(appCtx, myUid, docs)
                    }
                }
        }
    }

    private val lastMessageAtBackfilled = ConcurrentHashMap.newKeySet<String>()

    /**
     * Pone `lastMessageAt` (hora del último mensaje del chat local) en los documentos de estado de mis
     * chats que no lo tienen, una vez por chat y por proceso. Sin ese campo el listener global no los ve.
     */
    private suspend fun backfillMissingLastMessageAt(appCtx: Context, myUid: String) {
        try {
            val dao = ChatDatabase.getInstance(appCtx).chatDao()
            val snaps = FirebaseFirestore.getInstance().collection("chat_status")
                .whereArrayContains("participants", myUid)
                .limit(200)
                .get().await()
            for (snap in snaps.documents) {
                if (snap.contains("deletedParticipants")) continue
                // Al abrir la app se limpian también las claves heredadas de TODOS mis chats, no solo de
                // los que reciben un aviso (los chats inactivos quedaban bloqueados hasta usarse).
                healLegacyStatusKeysFromSnapshot(snap)
                if (snap.contains("lastMessageAt")) continue
                val participants = (snap.get("participants") as? List<*>)?.mapNotNull { it?.toString() }.orEmpty()
                val lastTs = dao.getChat(myUid, snap.id)?.lastMessageTime ?: 0L
                if (!needsLastMessageAtBackfill(false, false, participants.size, lastTs)) continue
                if (!lastMessageAtBackfilled.add(snap.id)) continue
                writeChatStatus(snap.id, mapOf("participants" to participants.sorted(), "lastMessageAt" to lastTs), "orden")
            }
        } catch (e: Exception) {
            // Sin red al abrir: se repite cuando el listener global se vuelva a montar.
            statusSweepDoneFor = null
            Log.w(TAG, "No se pudo completar lastMessageAt en chat_status: ${e.message}")
        }
    }

    @Volatile private var statusSweepDoneFor: String? = null

    /** Barrido de saneamiento una vez por cuenta y proceso (o de nuevo si el anterior falló). */
    private fun sweepChatStatusOnce(appCtx: Context, myUid: String) {
        if (statusSweepDoneFor == myUid) return
        statusSweepDoneFor = myUid
        scope.launch { backfillMissingLastMessageAt(appCtx, myUid) }
    }

    private val requeuedFailedIds = ConcurrentHashMap.newKeySet<String>()

    /**
     * Mensajes FALLIDOS de los últimos días vuelven a la cola UNA vez por proceso al abrir la app o
     * entrar a la cuenta: un fallo pasajero (pantalla cerrada, red que cambiaba) ya no deja el "!"
     * para siempre. Si vuelven a fallar se quedan con el "!" y su motivo.
     */
    private suspend fun requeueRecentFailedMessages(appCtx: Context, myUid: String) {
        try {
            val dao = ChatDatabase.getInstance(appCtx).chatDao()
            val since = System.currentTimeMillis() - REQUEUE_FAILED_WINDOW_MS
            val now = System.currentTimeMillis()
            dao.getRecentFailedOutgoingMessages(myUid, since)
                .filter { shouldRequeueFailed(it.timestamp, now, it.id in requeuedFailedIds) && requeuedFailedIds.add(it.id) }
                .forEach { msg ->
                    dao.updateMessageStatus(myUid, msg.id, if (msg.messageType == "IMAGE") "UPLOADING" else "PENDING")
                }
        } catch (e: Exception) {
            ErrorReporter.report(TAG, e, "No se pudieron volver a poner en cola los mensajes fallidos")
        }
    }

    internal const val REQUEUE_FAILED_WINDOW_MS = 3L * 24L * 60L * 60L * 1000L

    /** ¿Este mensaje fallido vuelve a la cola al abrir la app? Puro, para tests. */
    fun shouldRequeueFailed(messageTimestamp: Long, nowMs: Long, alreadyRequeuedThisProcess: Boolean): Boolean =
        !alreadyRequeuedThisProcess && messageTimestamp > 0L && nowMs - messageTimestamp <= REQUEUE_FAILED_WINDOW_MS

    /** ¿Hay que completar lastMessageAt en este chat_status? Puro, para tests. */
    fun needsLastMessageAtBackfill(
        hasLastMessageAt: Boolean,
        hasDeletedParticipants: Boolean,
        participantCount: Int,
        localLastMessageTime: Long
    ): Boolean = !hasLastMessageAt && !hasDeletedParticipants && participantCount == 2 && localLastMessageTime > 0L

    /** ¿El cambio de sesión obliga a desmontar los listeners? (salir, entrar o cambiar de cuenta). Puro. */
    fun sessionChanged(previousUid: String?, newUid: String?): Boolean = previousUid != newUid

    /**
     * Inicia escucha consolidada en tiempo real del buzón de entrada `chat_inbox/{myUid}/pending`,
     * caché de bloqueados, listener global de `chat_status` (ticks ✓✓) y vaciado del Outbox pendiente.
     * Utiliza conteo de referencias para evitar múltiples listeners Firestore duplicados.
     */
    fun startInboxRelayListener(context: Context): ListenerRegistration? {
        val myUid = getCurrentUid() ?: return null
        val appCtx = context.applicationContext
        val db = FirebaseFirestore.getInstance()

        // Lanzar migración suave de chats heredados y vaciado de Outbox pendiente
        scope.launch {
            migrateLegacyDirectChatsIfNeeded(appCtx)
            // Sin depender de "hay red" (algunos teléfonos informan "sin red" teniéndola): los envíos
            // tienen tiempo límite y lo que no salga queda en cola para el Worker.
            requeueRecentFailedMessages(appCtx, myUid)
            flushPendingOutbox(appCtx)
            // Fotos recibidas que quedaron sin bajar (la app se cerró a mitad de la descarga).
            downloadPendingIncomingMedia(appCtx, myUid)
        }

        ensureAuthWatcher()
        synchronized(listenerLock) {
            // Reiniciar si cambió de cuenta
            if (activeInboxUid != null && activeInboxUid != myUid) {
                removeRealtimeListenersLocked()
                activeInboxRefCount = 0
            }
            ensureRealtimeListenersLocked(appCtx, myUid)
            activeInboxRefCount++
        }

        var released = false
        return ListenerRegistration {
            synchronized(listenerLock) {
                if (released) return@synchronized
                released = true
                activeInboxRefCount = (activeInboxRefCount - 1).coerceAtLeast(0)
                if (activeInboxRefCount == 0) {
                    activeInboxReg?.remove()
                    activeInboxReg = null
                    globalStatusReg?.remove()
                    globalStatusReg = null
                    blockedListenerReg?.remove()
                    blockedListenerReg = null
                    activeInboxUid = null
                    globalStatusUid = null
                    blockedCacheUid = null
                }
            }
        }
    }

    /**
     * Aplica confirmaciones de entrega/lectura en lote desde el listener global `chat_status`.
     */
    private suspend fun applyChatStatusBatch(
        context: Context,
        myUid: String,
        docs: List<DocumentSnapshot>
    ) {
        val dao = ChatDatabase.getInstance(context).chatDao()
        for (snap in docs) {
            if (!snap.exists()) continue
            val rawChatId = snap.id
            if (rawChatId.isBlank() || rawChatId == "SYSTEM_ANNOUNCEMENTS_CHAT" || rawChatId == "AI_ASSISTANT_CHAT") continue
            val participants = (snap.get("participants") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
            val rawOther = participants.firstOrNull { it != myUid }
                ?: dao.getChat(myUid, rawChatId)?.otherUid
                ?: continue
            val canonicalOther = canonicalizeOtherUid(rawOther)
            val canonicalChatId = if (canonicalOther.isNotBlank()) buildDirectChatId(myUid, canonicalOther) else rawChatId
            applyChatStatusDocument(context.applicationContext, dao, myUid, canonicalChatId, canonicalOther, snap)
        }
    }

    private suspend fun applyChatStatusDocument(
        appCtx: Context,
        dao: com.gomezmart.app.data.ChatDao,
        myUid: String,
        chatId: String,
        otherUid: String,
        snap: DocumentSnapshot
    ) {
        val canonicalOther = canonicalizeOtherUid(otherUid)
        val canonicalChatId = if (canonicalOther.isNotBlank()) buildDirectChatId(myUid, canonicalOther) else chatId
        healLegacyStatusKeysFromSnapshot(snap)
        val reqStatus = snap.getString("requestStatus") ?: "ACCEPTED"
        val reqBy = snap.getString("requestedBy") ?: ""
        val otherDeliveredAt = extractPerUserTimestamp(snap, "lastDeliveredAt", canonicalOther)
        val otherReadAt = extractPerUserTimestamp(snap, "lastReadAt", canonicalOther)
        val myReadAt = extractPerUserTimestamp(snap, "lastReadAt", myUid)
        val otherDeletedAt = extractPerUserTimestamp(snap, "deletedParticipants", canonicalOther)
        val otherTypingAt = extractPerUserTimestamp(snap, "typingAt", canonicalOther)
        updateRemoteTypingState(canonicalChatId, otherTypingAt, ServerClock.now(appCtx))

        if (otherDeletedAt > 0L) {
            dao.updateOtherIdentityStatus(myUid, canonicalOther, "", "DELETED")
        }

        if (otherDeliveredAt > 0L) {
            dao.markSentAsDeliveredUntil(myUid, canonicalChatId, otherDeliveredAt)
        }
        if (otherReadAt > 0L) {
            dao.markAsReadUntil(myUid, canonicalChatId, otherReadAt)
        }
        dao.getChat(myUid, canonicalChatId)?.let { chat ->
            var updated = chat
            if (otherDeletedAt > 0L && chat.otherAccountStatus != "DELETED") {
                updated = updated.copy(otherAccountStatus = "DELETED")
            }
            if (chat.requestStatus != reqStatus || chat.requestedBy != reqBy) {
                updated = updated.copy(requestStatus = reqStatus, requestedBy = reqBy)
            }
            if (myReadAt > updated.lastReadByMeAt) {
                val exactUnread = dao.countUnreadMessagesSince(myUid, canonicalChatId, myReadAt)
                updated = updated.copy(
                    lastReadByMeAt = myReadAt,
                    unreadCount = exactUnread
                )
                // Leído en otro dispositivo con esta cuenta: quitar también la notificación de aquí
                if (exactUnread == 0) NotificationHelper.cancelChatNotification(appCtx, canonicalOther)
            }
            if (chat.lastMessageSenderId == myUid) {
                val newTick = resolveMonotonicStatus(
                    currentStatus = chat.lastMessageStatus,
                    messageTimestamp = chat.lastMessageTime,
                    otherDeliveredAt = otherDeliveredAt,
                    otherReadAt = otherReadAt
                )
                if (newTick != updated.lastMessageStatus) {
                    updated = updated.copy(lastMessageStatus = newTick)
                }
            }
            if (updated != chat) {
                dao.upsertChat(updated.copy(updatedAt = System.currentTimeMillis()))
            }
        }
    }

    /**
     * Drena el buzón solo si el listener en vivo NO está activo para el usuario actual.
     * Evita lecturas redundantes al abrir pantallas de chat cuando el relay global ya está escuchando.
     */
    suspend fun pullPendingInboxIfListenerInactive(context: Context): Int {
        val myUid = getCurrentUid() ?: return 0
        val alreadyListening = synchronized(listenerLock) {
            activeInboxReg != null && activeInboxUid == myUid
        }
        if (alreadyListening) return 0
        return pullPendingInboxNow(context)
    }

    /**
     * Descarga bajo demanda todos los mensajes pendientes (usado por FCM / WorkManager en segundo plano).
     */
    suspend fun pullPendingInboxNow(context: Context): Int {
        val myUid = getCurrentUid() ?: return 0
        val appCtx = context.applicationContext
        return try {
            val snap = FirebaseFirestore.getInstance()
                .collection("chat_inbox").document(myUid).collection("pending")
                .orderBy("timestamp", Query.Direction.ASCENDING)
                .limit(200)
                .get().await()
            if (snap.isEmpty) 0 else processPendingDocuments(appCtx, myUid, snap.documents)
        } catch (e: Exception) {
            Log.w(TAG, "Error en pullPendingInboxNow: ${e.message}")
            0
        }
    }

    /**
     * Puerta única de entrada del buzón. El listener, el aviso push y el Worker de respaldo pasan por aquí
     * y un lote espera a que termine el anterior: así nunca se pisan los contadores de no leídos ni la vista
     * previa del chat cuando llegan varios avisos a la vez.
     */
    private suspend fun processPendingDocuments(
        context: Context,
        myUid: String,
        docs: List<DocumentSnapshot>
    ): Int {
        if (docs.isEmpty()) return 0
        val processed = inboxProcessMutex.withLock {
            processPendingDocumentsLocked(context, myUid, docs)
        }
        // Las fotos se descargan después, fuera del candado: no frenan los mensajes de texto.
        downloadPendingIncomingMedia(context, myUid)
        return processed
    }

    private suspend fun processPendingDocumentsLocked(
        context: Context,
        myUid: String,
        docs: List<DocumentSnapshot>
    ): Int {
        com.gomezmart.app.data.ChatDatabaseMigrator.migrateFromLegacyAppDatabaseIfNeeded(context)
        val chatDao = ChatDatabase.getInstance(context).chatDao()
        val firestore = FirebaseFirestore.getInstance()

        // Usar caché en memoria si pertenece al usuario actual; solo consultar si no estaba inicializada
        val blockedUids = if (blockedCacheUid == myUid && blockedListenerReg != null) {
            blockedUidsCache.toSet()
        } else {
            try {
                firestore.collection("users").document(myUid).collection("blocked_users")
                    .get().await().documents.map { it.id }.toSet().also { fetched ->
                        blockedCacheUid = myUid
                        blockedUidsCache.clear()
                        blockedUidsCache.addAll(fetched)
                    }
            } catch (_: Exception) {
                emptySet()
            }
        }

        val currentChatId = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            .getString("current_chat_id", "") ?: ""

        var processedCount = 0
        val touchedChats = mutableSetOf<String>()

        for (doc in docs) {
            val msgId = doc.getString("id")?.takeIf { it.isNotBlank() } ?: doc.id
            if (!inFlightMessageIds.add(msgId)) continue

            try {
                val rawSenderId = doc.getString("senderId") ?: ""
                val senderId = canonicalizeOtherUid(rawSenderId)
                val tempMediaUrl = doc.getString("tempMediaUrl") ?: doc.getString("imageUrl") ?: ""
                val tempMediaPath = doc.getString("tempMediaPath") ?: ""

                if (senderId.isBlank() || blockedUids.contains(senderId) || blockedUids.contains(rawSenderId)) {
                    acknowledgeAndDeleteRelay(myUid, msgId, tempMediaPath)
                    continue
                }

                // Pedido o tarjeta de producto de un cliente para MI negocio: con el chat del negocio
                // encendido lo mueve el servidor a la bandeja del negocio (functions/businessChat.js).
                // No se guarda como chat personal ni se borra aquí. Si después de unos minutos sigue en el
                // buzón (el servidor no lo movió), se muestra como siempre: nunca se pierde un pedido.
                // Sin ningún sistema publicado en el Mercado el servidor no lo mueve: se muestra ya.
                val pendingAgeMs = System.currentTimeMillis() - extractMillis(doc.get("timestamp"))
                if (pendingAgeMs < com.gomezmart.app.businesschat.BusinessChat.SERVER_ROUTE_GRACE_MS &&
                    com.gomezmart.app.businesschat.BusinessChat.isEnabled(context) &&
                    com.gomezmart.app.businesschat.BusinessChat.ownerHasPublishedBusiness(context, myUid) != false &&
                    com.gomezmart.app.businesschat.BusinessChat.isBusinessBoundPending(
                        myUid = myUid,
                        senderId = senderId,
                        productStoreId = doc.getString("productStoreId").orEmpty(),
                        messageType = doc.getString("messageType") ?: doc.getString("type") ?: "TEXT",
                        channel = doc.getString("channel").orEmpty()
                    )
                ) {
                    continue
                }
                // Me respondió un negocio desde su chat de negocio: lo que yo le escriba va a esa bandeja.
                if (doc.getString("channel").equals("BUSINESS", ignoreCase = true)) {
                    com.gomezmart.app.businesschat.BusinessChatContext.mark(context, senderId)
                }

                // Unificar siempre por chatId canónico (evita chats duplicados negocio vs dueño)
                val chatId = buildDirectChatId(myUid, senderId)

                val messageType = doc.getString("messageType") ?: doc.getString("type") ?: "TEXT"
                val messageText = doc.getString("message") ?: ""
                val timestamp = extractMillis(doc.get("timestamp")).takeIf { it > 0L }
                    ?: System.currentTimeMillis()
                val reqStatus = doc.getString("requestStatus") ?: "ACCEPTED"
                val requestedBy = doc.getString("requestedBy") ?: ""

                // Eventos de control estilo WhatsApp (reacción o edición): actualizan el mensaje destino
                // sin crear burbujas nuevas ni alterar el contador de no leídos.
                if (messageType == "REACTION") {
                    val targetId = doc.getString("targetMessageId").orEmpty().trim()
                    val emoji = doc.getString("reactionEmoji").orEmpty().trim()
                    if (targetId.isNotEmpty()) {
                        val targetMsg = chatDao.getMessageById(myUid, targetId)
                        if (targetMsg != null) {
                            val nextJson = ChatMessageReactionsHelper.applyRemoteReaction(
                                currentJson = targetMsg.reactionsJson,
                                userId = senderId,
                                emoji = emoji
                            )
                            chatDao.updateMessageReactions(myUid, targetId, nextJson)
                            touchedChats.add(chatId)
                            processedCount++
                        }
                    }
                    acknowledgeAndDeleteRelay(myUid, msgId, "")
                    continue
                }

                if (messageType == "MESSAGE_EDIT") {
                    val targetId = doc.getString("targetMessageId").orEmpty().trim()
                    val editedAt = extractMillis(doc.get("editedAt")).takeIf { it > 0L } ?: timestamp
                    if (targetId.isNotEmpty() && messageText.isNotBlank()) {
                        val targetMsg = chatDao.getMessageById(myUid, targetId)
                        if (targetMsg != null && targetMsg.senderId == senderId) {
                            chatDao.updateMessageEditedText(myUid, targetId, messageText, editedAt)
                            chatDao.updateChatLastMessageTextIfMatches(
                                ownerUid = myUid,
                                chatId = chatId,
                                targetTimestamp = targetMsg.timestamp,
                                newText = messageText
                            )
                            touchedChats.add(chatId)
                            processedCount++
                        }
                    }
                    acknowledgeAndDeleteRelay(myUid, msgId, "")
                    continue
                }

                val existingChat = chatDao.getChat(myUid, chatId)
                val safeClearedUntil = ChatCloudRecoveryManager.sanitizeClearedUntil(existingChat?.clearedUntil ?: 0L)
                if (existingChat != null && safeClearedUntil > 0L && timestamp <= safeClearedUntil) {
                    acknowledgeAndDeleteRelay(myUid, msgId, tempMediaPath)
                    continue
                }

                // Ya guardado en un lote anterior (el buzón aún no reflejaba el borrado): solo confirmar.
                // Volver a guardarlo pisaría su estado (p. ej. READ -> DELIVERED) o la foto ya descargada.
                if (chatDao.getMessageById(myUid, msgId) != null) {
                    // Confirmar también la entrega: si el lote anterior falló a mitad, el emisor se
                    // quedaba para siempre con un solo ✓.
                    writeDeliveryAck(firestore, chatId, myUid, senderId, timestamp, currentChatId == chatId)
                    acknowledgeAndDeleteRelay(myUid, msgId, "")
                    continue
                }

                // La foto NO se descarga aquí: el mensaje se guarda ya con la dirección temporal (la burbuja
                // la muestra) y `downloadPendingIncomingMedia` la baja al teléfono después del lote.
                val localMediaPath: String? = null
                val alreadyExists = false
                val existingReadByMe = existingChat?.lastReadByMeAt ?: 0L
                val isCurrentlyOpen = currentChatId == chatId
                val incoming = incomingMessageReadState(isCurrentlyOpen, existingReadByMe, timestamp)

                val entity = LocalChatMessageEntity(
                    ownerUid = myUid,
                    id = msgId,
                    chatId = chatId,
                    senderId = senderId,
                    messageText = messageText,
                    messageType = messageType,
                    localMediaPath = localMediaPath,
                    remoteMediaTempUrl = tempMediaUrl.takeIf { it.isNotBlank() },
                    // Ruta de la copia temporal: se borra de la nube cuando la foto queda en el teléfono.
                    remoteMediaStoragePath = tempMediaPath.takeIf { it.isNotBlank() },
                    productId = doc.getString("productId") ?: "",
                    productPhoto = doc.getString("productPhoto") ?: "",
                    productPrice = (doc.get("productPrice") as? Number)?.toDouble() ?: 0.0,
                    productCategory = doc.getString("productCategory") ?: "",
                    productStoreId = doc.getString("productStoreId") ?: "",
                    productStoreName = doc.getString("productStoreName") ?: "",
                    productStoreType = doc.getString("productStoreType") ?: "PRODUCTS",
                    linkedOrderId = doc.getString("linkedOrderId") ?: "",
                    deliveryLat = (doc.get("deliveryLat") as? Number)?.toDouble() ?: 0.0,
                    deliveryLng = (doc.get("deliveryLng") as? Number)?.toDouble() ?: 0.0,
                    deliveryAddress = doc.getString("deliveryAddress") ?: "",
                    deliveryStatus = incoming.status,
                    timestamp = timestamp,
                    isDeletedLocally = false,
                    replyToMessageId = doc.getString("replyToMessageId") ?: "",
                    replyToSenderId = doc.getString("replyToSenderId") ?: "",
                    replyToSenderName = doc.getString("replyToSenderName") ?: "",
                    replyToMessageText = doc.getString("replyToMessageText") ?: "",
                    replyToMessageType = doc.getString("replyToMessageType") ?: "",
                    isForwarded = doc.getBoolean("isForwarded") ?: false,
                    isEdited = doc.getBoolean("isEdited") ?: false,
                    editedAt = extractMillis(doc.get("editedAt"))
                )
                chatDao.upsertMessage(entity)
                // Entregado (y leído si el chat está abierto) apenas el mensaje queda guardado: antes se
                // escribía al final del lote y cualquier fallo intermedio dejaba al emisor con un ✓.
                writeDeliveryAck(firestore, chatId, myUid, senderId, timestamp, isCurrentlyOpen)

                val senderTitle = doc.getString("senderTitle")?.takeIf { it.isNotBlank() }
                    ?: existingChat?.otherTitle?.takeIf { it.isNotBlank() } ?: "Comprador"
                val canonicalDirName = com.gomezmart.app.data.UserDirectoryRepository
                    .getCanonicalNameIfPresent(context, senderId)
                val senderName = if (!canonicalDirName.isNullOrBlank()) {
                    canonicalDirName
                } else {
                    resolvePreferredContactName(
                        existingName = existingChat?.otherName,
                        incomingName = doc.getString("senderName"),
                        incomingTitle = senderTitle
                    )
                }
                val senderPhoto = doc.getString("senderPhoto")?.takeIf { it.isNotBlank() }
                    ?: existingChat?.otherPhotoUrl ?: ""
                val senderBizLogo = doc.getString("senderBizLogo")?.takeIf { it.isNotBlank() }
                    ?: existingChat?.otherBizLogoUrl ?: ""

                val previewText = when (messageType) {
                    "IMAGE" -> "📷 Foto"
                    "PRODUCT_CARD" -> if (messageText.isNotBlank()) "🛍️ $messageText" else "🛍️ Producto"
                    "ORDER_ALERT" -> if (messageText.isNotBlank()) "📦 $messageText" else "📦 Pedido"
                    else -> messageText
                }

                val now = System.currentTimeMillis()
                val nextReadByMeAt = incoming.nextReadByMeAt
                val nextUnread = if (alreadyExists || !incoming.countsAsUnread) {
                    existingChat?.unreadCount ?: 0
                } else {
                    (existingChat?.unreadCount ?: 0) + 1
                }

                val resolvedReqStatus = when {
                    existingChat?.requestStatus == "ACCEPTED" -> "ACCEPTED"
                    existingChat?.requestStatus == "REJECTED" -> "REJECTED"
                    else -> reqStatus
                }

                val isNewerThanLast = timestamp >= (existingChat?.lastMessageTime ?: 0L)
                val updatedChat = LocalChatEntity(
                    ownerUid = myUid,
                    chatId = chatId,
                    otherUid = senderId,
                    otherName = senderName,
                    otherPhotoUrl = senderPhoto.ifBlank { existingChat?.otherPhotoUrl ?: "" },
                    otherTitle = senderTitle.ifBlank { existingChat?.otherTitle ?: "Comprador" },
                    otherBizLogoUrl = senderBizLogo.ifBlank { existingChat?.otherBizLogoUrl ?: "" },
                    otherEmail = existingChat?.otherEmail ?: "",
                    otherPhone = existingChat?.otherPhone ?: "",
                    otherUsername = existingChat?.otherUsername ?: "",
                    otherAccountStatus = existingChat?.otherAccountStatus?.ifBlank { "ACTIVE" } ?: "ACTIVE",
                    mergedIntoUid = existingChat?.mergedIntoUid ?: "",
                    lastMessageText = if (isNewerThanLast) previewText else (existingChat?.lastMessageText ?: previewText),
                    lastMessageType = if (isNewerThanLast) messageType else (existingChat?.lastMessageType ?: messageType),
                    lastMessageSenderId = if (isNewerThanLast) senderId else (existingChat?.lastMessageSenderId ?: senderId),
                    lastMessageStatus = if (isNewerThanLast) {
                        if (isCurrentlyOpen) "READ" else "DELIVERED"
                    } else {
                        existingChat?.lastMessageStatus ?: "DELIVERED"
                    },
                    lastMessageTime = maxOf(existingChat?.lastMessageTime ?: 0L, timestamp),
                    unreadCount = nextUnread,
                    isPinned = existingChat?.isPinned ?: false,
                    isMuted = existingChat?.isMuted ?: false,
                    isDeletedLocally = false,
                    clearedUntil = safeClearedUntil,
                    requestStatus = resolvedReqStatus,
                    requestedBy = existingChat?.requestedBy?.takeIf { it.isNotBlank() } ?: requestedBy,
                    lastReadByMeAt = nextReadByMeAt,
                    lastSyncedAt = existingChat?.lastSyncedAt ?: 0L,
                    updatedAt = now
                )
                chatDao.upsertChat(updatedChat)
                clearRemoteTypingState(chatId)

                // Aviso en cuanto el mensaje queda ENTREGADO (✓✓): antes dependía solo del push y, si este
                // llegaba tarde, se descartaba o lo recibía otro teléfono, el emisor veía ✓✓ sin aviso aquí.
                if (!isCurrentlyOpen && !updatedChat.isMuted && resolvedReqStatus != "REJECTED" &&
                    NotificationHelper.claimChatMessageNotification(msgId)
                ) {
                    val notifTitle = if (resolvedReqStatus == "PENDING") {
                        tr(com.gomezmart.app.R.string.c_solicitud_de_mensaje_de, senderName)
                    } else {
                        tr(com.gomezmart.app.R.string.c_nuevo_mensaje_de, senderName)
                    }
                    try {
                        NotificationHelper.showMessageNotification(
                            context.applicationContext, notifTitle, previewText, chatId, senderId, senderPhoto
                        )
                    } catch (e: Exception) {
                        ErrorReporter.report("ChatNotif", e, "No se pudo mostrar el aviso de chat")
                    }
                }

                // ACK: borrar del buzón de Firebase. La copia temporal de la foto se conserva hasta que
                // `downloadPendingIncomingMedia` la guarde en el teléfono.
                acknowledgeAndDeleteRelay(myUid = myUid, messageId = msgId, tempMediaPath = "")

                // Informar confirmación de entrega / lectura en `chat_status` con MAPAS ANIDADOS reales
                // y compensación anti Clock-Skew (`maxOf(now, timestamp)`).
                // Entregado/leído hasta la hora de ESTE mensaje (la del emisor), no la hora de este teléfono:
                // con el reloj adelantado se marcaban como entregados/leídos mensajes que aún no llegaban.
                // (La confirmación de entrega/lectura ya se escribió al guardar el mensaje.)

                touchedChats.add(chatId)
                processedCount++
            } catch (e: Exception) {
                ErrorReporter.report("ChatInbox", e, "Error procesando mensaje pendiente del buzón")
            } finally {
                inFlightMessageIds.remove(msgId)
            }
        }

        if (processedCount > 0) {
            ChatBackupWorker.enqueueDebouncedTextBackup(context)
            touchedChats.forEach { cid ->
                val intent = Intent("com.gomezmart.app.NEW_CHAT_MESSAGE").apply {
                    putExtra("chatId", cid)
                    setPackage(context.packageName)
                }
                context.sendBroadcast(intent)
            }
        }
        return processedCount
    }

    /**
     * Confirma entregado (y leído si el chat está abierto) en `chat_status` hasta la hora del mensaje
     * (reloj del emisor). Los errores se reportan: antes se perdían en silencio.
     */
    private fun writeDeliveryAck(
        firestore: FirebaseFirestore,
        chatId: String,
        myUid: String,
        senderId: String,
        messageTimestamp: Long,
        markRead: Boolean
    ) {
        if (chatId.isBlank() || senderId.isBlank() || messageTimestamp <= 0L) return
        val payload = buildNestedStatusPayload(
            participants = listOf(myUid, senderId),
            deliveredByUid = myUid to messageTimestamp,
            readByUid = if (markRead) (myUid to messageTimestamp) else null
        )
        writeChatStatusMonotonic(chatId, payload, myUid, "entrega")
    }

    /**
     * Campos de `chat_status` que admiten las reglas. Versiones antiguas escribían claves PLANAS con punto
     * (`"lastReadAt.uid"` como un solo campo): con una sola de ellas en el documento, las reglas
     * (`keys().hasOnly`) rechazan TODA escritura posterior y ese chat se queda para siempre sin
     * entregado, leído ni "escribiendo". Se borran desde la app (la regla deja quitarlas).
     */
    private val CHAT_STATUS_MAP_FIELDS = setOf(
        "lastDeliveredAt", "lastReadAt", "typingAt", "participantNames", "participantTitles",
        "participantPhotos", "participantBusinessLogos"
    )

    /** Claves planas heredadas ("campo.uid") que hay que quitar del documento. Puro, para tests. */
    fun legacyFlatStatusKeys(keys: Collection<String>): List<String> =
        keys.filter { key ->
            val dot = key.indexOf('.')
            dot > 0 && key.substring(0, dot) in CHAT_STATUS_MAP_FIELDS
        }.sorted()

    private val healedStatusDocs = ConcurrentHashMap.newKeySet<String>()

    private suspend fun removeLegacyStatusKeys(docId: String, keys: List<String>): Boolean {
        if (docId.isBlank() || keys.isEmpty()) return false
        return try {
            val ref = FirebaseFirestore.getInstance().collection("chat_status").document(docId)
            val rest = keys.drop(1).flatMap { listOf(com.google.firebase.firestore.FieldPath.of(it), FieldValue.delete()) }
            ref.update(com.google.firebase.firestore.FieldPath.of(keys.first()), FieldValue.delete(), *rest.toTypedArray())
                .await()
            Log.i(TAG, "chat_status/$docId: ${keys.size} claves heredadas eliminadas")
            true
        } catch (e: Exception) {
            ErrorReporter.report("ChatStatus", e, "No se pudieron limpiar claves heredadas de chat_status")
            false
        }
    }

    /** Limpia el documento en segundo plano la primera vez que se ve con claves heredadas. */
    private fun healLegacyStatusKeysFromSnapshot(snap: DocumentSnapshot) {
        val keys = legacyFlatStatusKeys(snap.data?.keys.orEmpty())
        if (keys.isEmpty() || snap.contains("deletedParticipants") || !healedStatusDocs.add(snap.id)) return
        scope.launch {
            // Si falla (sin red), se podrá intentar de nuevo en el próximo aviso del documento.
            if (!removeLegacyStatusKeys(snap.id, keys)) healedStatusDocs.remove(snap.id)
        }
    }

    /** Lee el documento y quita sus claves heredadas. true si quitó alguna. */
    private suspend fun healLegacyStatusKeys(docId: String): Boolean {
        val snap = try {
            FirebaseFirestore.getInstance().collection("chat_status").document(docId).get().await()
        } catch (_: Exception) {
            return false
        }
        return removeLegacyStatusKeys(docId, legacyFlatStatusKeys(snap.data?.keys.orEmpty()))
    }

    private fun isPermissionDenied(e: Throwable): Boolean =
        (e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED

    /**
     * Escribe en `chat_status` (merge). Si las reglas lo rechazan por claves heredadas, limpia el
     * documento y reintenta una vez; los demás fallos quedan en Crashlytics.
     */
    private fun writeChatStatus(docId: String, payload: Map<String, Any>, what: String) {
        val ref = FirebaseFirestore.getInstance().collection("chat_status").document(docId)
        ref.set(payload, SetOptions.merge()).addOnFailureListener { first ->
            if (!isPermissionDenied(first)) {
                reportStatusWriteFailure(what, first)
                return@addOnFailureListener
            }
            scope.launch {
                if (healLegacyStatusKeys(docId)) {
                    try {
                        ref.set(payload, SetOptions.merge()).await()
                    } catch (e: Exception) {
                        reportStatusWriteFailure(what, e)
                    }
                } else {
                    reportStatusWriteFailure(what, first)
                }
            }
        }
    }

    /**
     * Quita de [payload] mis marcas de entregado/leído que no avanzan respecto a las del servidor.
     * null = no queda nada que escribir. Puro, para tests.
     */
    fun monotonicStatusPayload(
        payload: Map<String, Any>,
        myUid: String,
        currentDeliveredAt: Long,
        currentReadAt: Long
    ): Map<String, Any>? {
        val out = payload.toMutableMap()
        fun keep(field: String, current: Long) {
            val value = ((out[field] as? Map<*, *>)?.get(myUid) as? Number)?.toLong() ?: return
            if (value <= current) out.remove(field)
        }
        keep("lastDeliveredAt", currentDeliveredAt)
        keep("lastReadAt", currentReadAt)
        val meaningful = out.keys - setOf("participants")
        return if (meaningful.isEmpty()) null else out
    }

    /** Mayor marca ya escrita por este proceso (sirve también sin red, cuando no hay transacción). */
    private val statusPointerHigh = ConcurrentHashMap<String, Long>()

    /**
     * Entregado/leído que NUNCA retrocede. Antes cada escritura pisaba el valor del servidor: un
     * segundo teléfono con la misma cuenta (con mensajes más viejos), o acuses que llegaban
     * desordenados, devolvían la marca a un mensaje anterior y el emisor se quedaba con un ✓
     * aunque el mensaje sí se hubiera recibido.
     */
    private fun writeChatStatusMonotonic(docId: String, payload: Map<String, Any>, myUid: String, what: String) {
        if (docId.isBlank() || myUid.isBlank()) return
        val local = monotonicStatusPayload(
            payload, myUid,
            statusPointerHigh["$docId|d"] ?: 0L,
            statusPointerHigh["$docId|r"] ?: 0L
        ) ?: return
        ((local["lastDeliveredAt"] as? Map<*, *>)?.get(myUid) as? Number)?.toLong()?.let {
            statusPointerHigh.merge("$docId|d", it) { a, b -> maxOf(a, b) }
        }
        ((local["lastReadAt"] as? Map<*, *>)?.get(myUid) as? Number)?.toLong()?.let {
            statusPointerHigh.merge("$docId|r", it) { a, b -> maxOf(a, b) }
        }
        scope.launch {
            val db = FirebaseFirestore.getInstance()
            val ref = db.collection("chat_status").document(docId)
            suspend fun runTx() {
                db.runTransaction { tx ->
                    val snap = tx.get(ref)
                    val filtered = monotonicStatusPayload(
                        local, myUid,
                        extractPerUserTimestamp(snap, "lastDeliveredAt", myUid),
                        extractPerUserTimestamp(snap, "lastReadAt", myUid)
                    )
                    if (filtered != null) tx.set(ref, filtered, SetOptions.merge())
                    null
                }.await()
            }
            try {
                runTx()
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                when {
                    isPermissionDenied(e) && healLegacyStatusKeys(docId) ->
                        try { runTx() } catch (e2: Exception) { reportStatusWriteFailure(what, e2) }
                    isTransientNetworkError(e) ->
                        // Sin red la transacción no se puede hacer: escritura normal en cola (ya filtrada
                        // contra lo que este teléfono sabe del servidor).
                        writeChatStatus(docId, filterAgainstCache(ref, local, myUid) ?: return@launch, what)
                    else -> reportStatusWriteFailure(what, e)
                }
            }
        }
    }

    private suspend fun filterAgainstCache(ref: DocumentReference, payload: Map<String, Any>, myUid: String): Map<String, Any>? {
        val cached = try { ref.get(com.google.firebase.firestore.Source.CACHE).await() } catch (_: Exception) { null }
            ?: return payload
        return monotonicStatusPayload(
            payload, myUid,
            extractPerUserTimestamp(cached, "lastDeliveredAt", myUid),
            extractPerUserTimestamp(cached, "lastReadAt", myUid)
        )
    }

    private suspend fun setChatStatusAwaitHealing(docId: String, payload: Map<String, Any>) {
        val ref = FirebaseFirestore.getInstance().collection("chat_status").document(docId)
        try {
            ref.set(payload, SetOptions.merge()).await()
        } catch (e: Exception) {
            if (isPermissionDenied(e) && healLegacyStatusKeys(docId)) {
                ref.set(payload, SetOptions.merge()).await()
            } else {
                throw e
            }
        }
    }

    @Volatile private var statusFailureReported = false

    /** Un solo reporte por sesión (Crashlytics) para no inundar; siempre queda en el log. */
    private fun reportStatusWriteFailure(what: String, e: Throwable) {
        Log.w(TAG, "chat_status ($what) rechazado: ${e.message}")
        if (!statusFailureReported) {
            statusFailureReported = true
            ErrorReporter.report("ChatStatus", e, "No se pudo escribir chat_status ($what)")
        }
    }

    private suspend fun acknowledgeAndDeleteRelay(myUid: String, messageId: String, tempMediaPath: String) {
        try {
            FirebaseFirestore.getInstance()
                .collection("chat_inbox").document(myUid)
                .collection("pending").document(messageId)
                .delete().await()
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo borrar pending/$messageId: ${e.message}")
        }
        if (tempMediaPath.isNotBlank()) {
            try {
                SupabaseManager.deleteImage(BUCKET_USERS, tempMediaPath)
            } catch (_: Exception) {}
        }
    }

    /**
     * Envía un mensaje directo:
     * 1. Lo guarda instantáneamente en Room local.
     * 2. Si lleva imagen, la guarda comprimida en `filesDir/chat_media` y sube copia temporal a Supabase.
     * 3. Deposita el mensaje en `chat_inbox/{otherUid}/pending/{msgId}` + actualiza `chat_status/{chatId}` + Push FCM.
     */
    suspend fun sendDirectMessage(
        context: Context,
        chatId: String,
        otherUid: String,
        otherName: String,
        otherPhoto: String = "",
        otherTitle: String = "Comprador",
        otherBizLogo: String = "",
        messageText: String,
        messageType: String = "TEXT",
        imageFile: File? = null,
        productId: String = "",
        productPhoto: String = "",
        productPrice: Double = 0.0,
        productCategory: String = "",
        productStoreId: String = "",
        productStoreName: String = "",
        productStoreType: String = "PRODUCTS",
        linkedOrderId: String = "",
        deliveryLat: Double = 0.0,
        deliveryLng: Double = 0.0,
        deliveryAddress: String = "",
        isMessageRequest: Boolean = false,
        customPushTitle: String? = null,
        customPushBody: String? = null,
        pushType: String = "chat",
        replyToMessageId: String = "",
        replyToSenderId: String = "",
        replyToSenderName: String = "",
        replyToMessageText: String = "",
        replyToMessageType: String = "",
        isForwarded: Boolean = false
    ): Result<String> {
        val me = getMySenderSummary(context)
        val canonicalOtherUid = canonicalizeOtherUid(otherUid)
        val authUser = try { FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        if (me.uid.isBlank() || canonicalOtherUid.isBlank() || authUser == null || authUser.isAnonymous) {
            // Antes el fallo no dejaba rastro: queda registrado para ver en qué teléfonos pasa.
            val why = when {
                authUser == null -> "sin sesión"
                authUser.isAnonymous -> "sesión anónima"
                me.uid.isBlank() -> "uid vacío"
                else -> "destinatario vacío"
            }
            ErrorReporter.report("ChatSend", IllegalStateException("Envío de chat bloqueado: $why"))
            return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_usuario_no_autenticado)))
        }

        // Unificar siempre por chatId canónico (negocio + dueño = 1 sola conversación)
        val resolvedChatId = buildDirectChatId(me.uid, canonicalOtherUid)
        val messageId = UUID.randomUUID().toString()
        val chatDao: com.gomezmart.app.data.ChatDao
        val now: Long
        try {
            com.gomezmart.app.data.ChatDatabaseMigrator.migrateFromLegacyAppDatabaseIfNeeded(context)
            chatDao = ChatDatabase.getInstance(context).chatDao()
            // Hora corregida con la del servidor y siempre posterior al último mensaje del chat:
            // así un teléfono con la hora mal no desordena la conversación.
            now = nextOutgoingTimestamp(
                serverNow = ServerClock.now(context),
                lastMessageTime = chatDao.getChat(me.uid, resolvedChatId)?.lastMessageTime ?: 0L
            )
        } catch (e: Exception) {
            // Base local que no abre (migración, disco lleno): antes cerraba la app o no hacía nada.
            ErrorReporter.report("ChatSend", e, "No se pudo preparar el envío en la base local")
            return Result.failure(e)
        }

        return try {
            val existingChat = chatDao.getChat(me.uid, resolvedChatId)

            var localMediaFile: File? = null
            if (messageType == "IMAGE" && imageFile != null && imageFile.exists()) {
                localMediaFile = ChatMediaStorageHelper.saveCompressedOutgoingImage(
                    context = context,
                    ownerUid = me.uid,
                    chatId = resolvedChatId,
                    messageId = messageId,
                    sourceFile = imageFile
                )
            }

            // Todo mensaje nace en estado PENDING (reloj) o UPLOADING (reloj) hasta que Firestore confirme
            val initialStatus = if (localMediaFile != null) "UPLOADING" else "PENDING"
            val previewText = when (messageType) {
                "IMAGE" -> "📷 Foto"
                "PRODUCT_CARD" -> if (messageText.isNotBlank()) "🛍️ $messageText" else "🛍️ Producto"
                "ORDER_ALERT" -> if (messageText.isNotBlank()) "📦 $messageText" else "📦 Pedido"
                else -> messageText
            }

            val localMsg = LocalChatMessageEntity(
                ownerUid = me.uid,
                id = messageId,
                chatId = resolvedChatId,
                senderId = me.uid,
                messageText = messageText,
                messageType = messageType,
                localMediaPath = localMediaFile?.absolutePath,
                remoteMediaTempUrl = null,
                remoteMediaStoragePath = null,
                productId = productId,
                productPhoto = productPhoto,
                productPrice = productPrice,
                productCategory = productCategory,
                productStoreId = productStoreId,
                productStoreName = productStoreName,
                productStoreType = productStoreType,
                linkedOrderId = linkedOrderId,
                deliveryLat = deliveryLat,
                deliveryLng = deliveryLng,
                deliveryAddress = deliveryAddress,
                deliveryStatus = initialStatus,
                timestamp = now,
                isDeletedLocally = false,
                replyToMessageId = replyToMessageId,
                replyToSenderId = replyToSenderId,
                replyToSenderName = replyToSenderName,
                replyToMessageText = replyToMessageText,
                replyToMessageType = replyToMessageType,
                isForwarded = isForwarded
            )
            chatDao.upsertMessage(localMsg)

            val resolvedReqStatus = when {
                existingChat?.requestStatus == "ACCEPTED" -> "ACCEPTED"
                isMessageRequest || existingChat?.requestStatus == "PENDING" -> "PENDING"
                else -> "ACCEPTED"
            }
            val resolvedReqBy = existingChat?.requestedBy?.takeIf { it.isNotBlank() }
                ?: if (resolvedReqStatus == "PENDING") me.uid else ""

            if (existingChat?.otherAccountStatus == "DELETED" || existingChat?.otherAccountStatus == "MERGED") {
                return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_esta_cuenta_ya_no_esta_disponible_2)))
            }

            val resolvedOtherTitle = otherTitle.ifBlank { existingChat?.otherTitle ?: "Comprador" }
            val resolvedOtherName = resolvePreferredContactName(
                existingName = existingChat?.otherName,
                incomingName = otherName,
                incomingTitle = resolvedOtherTitle
            )

            chatDao.upsertChat(
                LocalChatEntity(
                    ownerUid = me.uid,
                    chatId = resolvedChatId,
                    otherUid = canonicalOtherUid,
                    otherName = resolvedOtherName,
                    otherPhotoUrl = otherPhoto.ifBlank { existingChat?.otherPhotoUrl ?: "" },
                    otherTitle = resolvedOtherTitle,
                    otherBizLogoUrl = otherBizLogo.ifBlank { existingChat?.otherBizLogoUrl ?: "" },
                    otherEmail = existingChat?.otherEmail ?: "",
                    otherPhone = existingChat?.otherPhone ?: "",
                    otherUsername = existingChat?.otherUsername ?: "",
                    otherAccountStatus = existingChat?.otherAccountStatus?.ifBlank { "ACTIVE" } ?: "ACTIVE",
                    mergedIntoUid = existingChat?.mergedIntoUid ?: "",
                    lastMessageText = previewText,
                    lastMessageType = messageType,
                    lastMessageSenderId = me.uid,
                    lastMessageStatus = initialStatus,
                    lastMessageTime = now,
                    unreadCount = 0,
                    isPinned = existingChat?.isPinned ?: false,
                    isMuted = existingChat?.isMuted ?: false,
                    isDeletedLocally = false,
                    clearedUntil = existingChat?.clearedUntil ?: 0L,
                    requestStatus = resolvedReqStatus,
                    requestedBy = resolvedReqBy,
                    lastReadByMeAt = maxOf(existingChat?.lastReadByMeAt ?: 0L, now),
                    lastSyncedAt = existingChat?.lastSyncedAt ?: 0L,
                    updatedAt = now
                )
            )

            // Agendar respaldo ligero automático de texto en segundo plano
            ChatBackupWorker.enqueueDebouncedTextBackup(context)

            // Sin conexión aparente se agenda el OutboxWorker, pero se intenta igual (ver flushChatOutbox).
            if (!isNetworkConnected(context)) {
                ChatOutboxWorker.enqueueNow(context)
            }

            // Cola de salida del chat: se entregan los pendientes en orden, uno detrás de otro
            flushChatOutbox(
                context = context,
                me = me,
                chatId = resolvedChatId,
                pushOverride = PushOverride(messageId, customPushTitle, customPushBody, pushType)
            )
            when (chatDao.getMessageById(me.uid, messageId)?.deliveryStatus) {
                "FAILED" -> Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_no_se_pudo_enviar_el_mensaje_2)))
                else -> Result.success(messageId)
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) {
                // Se salió de la pantalla a mitad del envío: antes caía en el "else" y el mensaje quedaba
                // FALLIDO (!) sin registro. Queda en cola y el Worker lo termina.
                keepPendingAfterCancel(context, me.uid, messageId)
                throw e
            }
            Log.e(TAG, "Error enviando mensaje relay: ${e.message}")
            if (!isTransientNetworkError(e)) {
                ErrorReporter.report("ChatSend", e, "Error enviando mensaje de chat (tipo=$messageType)")
            }
            if (isTransientNetworkError(e)) {
                // Mantener PENDING (reloj) y delegar al OutboxWorker al recuperar red
                try {
                    chatDao.updateMessageStatus(me.uid, messageId, "PENDING")
                    chatDao.getChat(me.uid, resolvedChatId)?.let { current ->
                        if (current.lastMessageSenderId == me.uid && current.lastMessageTime <= now) {
                            chatDao.upsertChat(current.copy(lastMessageStatus = "PENDING", updatedAt = System.currentTimeMillis()))
                        }
                    }
                } catch (_: Exception) {}
                ChatOutboxWorker.enqueueNow(context)
                Result.success(messageId)
            } else {
                try {
                    chatDao.updateMessageStatus(me.uid, messageId, "FAILED")
                    chatDao.getChat(me.uid, resolvedChatId)?.let { current ->
                        if (current.lastMessageSenderId == me.uid && current.lastMessageTime <= now) {
                            chatDao.upsertChat(current.copy(lastMessageStatus = "FAILED", updatedAt = System.currentTimeMillis()))
                        }
                    }
                } catch (_: Exception) {}
                Result.failure(e)
            }
        }
    }

    /** Último motivo de fallo por mensaje, para explicar al usuario por qué no salió. */
    private val lastSendErrorCodes = ConcurrentHashMap<String, String>()

    /** Texto para el usuario según el motivo real (antes siempre decía "Verifica tu conexión"). */
    fun describeSendFailure(code: String?): String = when (code) {
        "PERMISSION_DENIED" -> tr(com.gomezmart.app.R.string.c_no_se_pudo_entregar_esta_persona)
        "UNAUTHENTICATED" -> tr(com.gomezmart.app.R.string.c_tu_sesion_vencio_cierra_sesion_y)
        "INVALID_ARGUMENT" -> tr(com.gomezmart.app.R.string.c_el_mensaje_no_es_valido_demasiado)
        "IMAGE_UPLOAD" -> tr(com.gomezmart.app.R.string.c_no_se_pudo_subir_la_foto)
        null, "" -> tr(com.gomezmart.app.R.string.c_no_se_pudo_reenviar_todavia_queda)
        else -> tr(com.gomezmart.app.R.string.c_no_se_pudo_reenviar_error_intentalo, code)
    }

    private const val RELAY_WRITE_TIMEOUT_MS = 15_000L
    private const val RELAY_OUTCOME_PREFS = "chat_relay_outcome"
    private const val RELAY_LANDED = 1
    private const val RELAY_REJECTED = 2
    private const val AUTO_RETRY_PREFS = "chat_send_auto_retries"
    const val MAX_AUTO_SEND_RETRIES = 5

    /** Códigos con los que reintentar no sirve (datos o permisos): se muestra el "!" de inmediato. */
    private val PERMANENT_SEND_CODES = setOf(
        "PERMISSION_DENIED", "INVALID_ARGUMENT", "NOT_FOUND", "ALREADY_EXISTS", "OUT_OF_RANGE", "UNIMPLEMENTED"
    )

    /** ¿Se reintenta solo este fallo de envío? Puro, para tests. */
    fun shouldAutoRetrySend(code: String?, autoAttemptsSoFar: Int): Boolean =
        code !in PERMANENT_SEND_CODES && autoAttemptsSoFar < MAX_AUTO_SEND_RETRIES

    /**
     * Deja el mensaje en cola (reloj) y agenda el Worker en vez de marcarlo FALLIDO, hasta
     * [MAX_AUTO_SEND_RETRIES] veces por mensaje. Devuelve false si ya no corresponde reintentar.
     */
    private suspend fun scheduleAutoRetry(context: Context, myUid: String, messageId: String, code: String?): Boolean {
        val prefs = context.getSharedPreferences(AUTO_RETRY_PREFS, Context.MODE_PRIVATE)
        val soFar = prefs.getInt(messageId, 0)
        if (!shouldAutoRetrySend(code, soFar)) return false
        prefs.edit().putInt(messageId, soFar + 1).apply()
        return try {
            ChatDatabase.getInstance(context).chatDao().updateMessageStatus(myUid, messageId, "PENDING")
            ChatOutboxWorker.enqueueNow(context)
            true
        } catch (e: Exception) {
            ErrorReporter.report(TAG, e, "No se pudo dejar el mensaje en cola para reintentar")
            false
        }
    }

    private fun resetAutoRetries(context: Context, messageId: String) {
        context.getSharedPreferences(AUTO_RETRY_PREFS, Context.MODE_PRIVATE).edit().remove(messageId).apply()
    }

    private fun recordRelayOutcome(context: Context, messageId: String, outcome: Int) {
        val prefs = context.getSharedPreferences(RELAY_OUTCOME_PREFS, Context.MODE_PRIVATE)
        // Lo que llegó al servidor no se "desconfirma" con un rechazo posterior (reescritura = update denegado).
        if (prefs.getInt(messageId, 0) == RELAY_LANDED) return
        val editor = prefs.edit().putInt(messageId, outcome)
        if (prefs.all.size > RELAY_ATTEMPTS_MAX) editor.clear().putInt(messageId, outcome)
        editor.apply()
    }

    private fun relayOutcome(context: Context, messageId: String): Int =
        context.getSharedPreferences(RELAY_OUTCOME_PREFS, Context.MODE_PRIVATE).getInt(messageId, 0)

    private const val RELAY_ATTEMPTS_PREFS = "chat_relay_attempts"
    private const val RELAY_ATTEMPTS_MAX = 300

    /** ¿Ya se intentó escribir este mensaje en el buzón del destinatario (en esta instalación)? */
    private fun wasRelayAttempted(context: Context, messageId: String): Boolean =
        context.getSharedPreferences(RELAY_ATTEMPTS_PREFS, Context.MODE_PRIVATE).contains(messageId)

    private fun markRelayAttempted(context: Context, messageId: String) {
        val prefs = context.getSharedPreferences(RELAY_ATTEMPTS_PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(messageId)) return
        val editor = prefs.edit().putLong(messageId, System.currentTimeMillis())
        val all = prefs.all
        if (all.size >= RELAY_ATTEMPTS_MAX) {
            all.entries.sortedBy { (it.value as? Long) ?: 0L }
                .take(all.size - RELAY_ATTEMPTS_MAX + 1)
                .forEach { editor.remove(it.key) }
        }
        editor.commit()
    }

    /** Título/cuerpo/tipo de push especiales para un mensaje concreto (pedidos, solicitudes). */
    private data class PushOverride(
        val messageId: String,
        val title: String?,
        val body: String?,
        val type: String
    )

    private val chatSendMutexes = java.util.concurrent.ConcurrentHashMap<String, Mutex>()

    /** Hora del mensaje saliente: la del servidor, pero nunca anterior o igual al último mensaje del chat. */
    fun nextOutgoingTimestamp(serverNow: Long, lastMessageTime: Long): Long =
        maxOf(serverNow, lastMessageTime + 1)

    /**
     * Cola de salida de un chat: entrega sus mensajes pendientes en orden de hora, uno detrás de otro
     * (un candado por chat). Si uno queda pendiente por falta de red, se detiene ahí para no adelantar
     * a los siguientes y deja el resto al OutboxWorker. Enviar varias veces seguidas es seguro: cada
     * llamada espera a la anterior y solo encuentra lo que aún falta.
     */
    private suspend fun flushChatOutbox(
        context: Context,
        me: MyProfileSummary,
        chatId: String,
        pushOverride: PushOverride? = null
    ) {
        val mutex = chatSendMutexes.getOrPut(chatId) { Mutex() }
        mutex.withLock {
            val chatDao = ChatDatabase.getInstance(context).chatDao()
            val chat = chatDao.getChat(me.uid, chatId)
            if (chat == null || chat.otherUid.isBlank()) {
                // Sin chat local (o sin destinatario) el envío nunca ocurría y el mensaje quedaba con
                // el reloj para siempre: se marca FALLIDO para que "Reintentar" lo vuelva a intentar.
                chatDao.getPendingOutgoingMessages(me.uid)
                    .filter { it.chatId == chatId }
                    .forEach { chatDao.updateMessageStatus(me.uid, it.id, "FAILED") }
                ErrorReporter.report("ChatSend", IllegalStateException("Chat local sin destinatario"),
                    tr(com.gomezmart.app.R.string.c_mensajes_marcados_como_fallidos_chat_sin))
                return
            }
            val pending = chatDao.getPendingOutgoingMessages(me.uid)
                .filter { it.chatId == chatId }
                .sortedWith(compareBy({ it.timestamp }, { it.id }))
            for (msg in pending) {
                if (chat.otherAccountStatus == "DELETED" || chat.otherAccountStatus == "MERGED") {
                    chatDao.updateMessageStatus(me.uid, msg.id, "FAILED")
                    continue
                }
                if (!isNetworkConnected(context)) {
                    // Algunos teléfonos (VPN, ahorro de datos, Android 7) informan "sin red" teniéndola: se
                    // agenda el Worker y se intenta igual; la escritura tiene tiempo límite.
                    ChatOutboxWorker.enqueueNow(context)
                }
                val override = pushOverride?.takeIf { it.messageId == msg.id }
                deliverMessageToRelay(
                    context = context,
                    me = me,
                    chatId = chatId,
                    otherUid = chat.otherUid,
                    msg = msg,
                    requestStatus = chat.requestStatus,
                    requestedBy = chat.requestedBy,
                    customPushTitle = override?.title,
                    customPushBody = override?.body,
                    pushType = override?.type ?: "chat"
                )
                val after = chatDao.getMessageById(me.uid, msg.id)?.deliveryStatus
                if (after == "PENDING" || after == "UPLOADING") return // sin red: los siguientes esperan
            }
        }
    }

    /**
     * Sube la media temporal (si aplica) y deposita el documento en `chat_inbox/{otherUid}/pending/{msgId}`.
     * Actualiza el estado a `SENT` (1 check) SOLO cuando Firestore confirma el write en servidor.
     */
    private suspend fun deliverMessageToRelay(
        context: Context,
        me: MyProfileSummary,
        chatId: String,
        otherUid: String,
        msg: LocalChatMessageEntity,
        requestStatus: String,
        requestedBy: String,
        customPushTitle: String? = null,
        customPushBody: String? = null,
        pushType: String = "chat"
    ): Result<String> {
        if (!inFlightOutboxIds.add(msg.id)) {
            return Result.success(msg.id)
        }
        val chatDao = ChatDatabase.getInstance(context).chatDao()
        return try {
            var tempUrl: String? = null
            var tempPath: String? = null
            if (msg.messageType == "IMAGE" && !msg.localMediaPath.isNullOrBlank()) {
                val localMediaFile = File(msg.localMediaPath)
                if (localMediaFile.exists()) {
                    // temp_chat_media/{remitente}/{destinatario}/...: el remitente escribe en su carpeta y
                    // el destinatario puede borrarla al descargarla (supabase/storage-policies.sql).
                    tempPath = "temp_chat_media/${me.uid}/$otherUid/${chatId}_${msg.id}.webp"
                    tempUrl = SupabaseManager.uploadTempRelayMedia(BUCKET_USERS, tempPath, localMediaFile)
                    if (tempUrl == null) {
                        if (!isNetworkConnected(context)) {
                            chatDao.updateMessageStatus(me.uid, msg.id, "PENDING")
                            ChatOutboxWorker.enqueueNow(context)
                            return Result.success(msg.id)
                        }
                        lastSendErrorCodes[msg.id] = "IMAGE_UPLOAD"
                        if (scheduleAutoRetry(context, me.uid, msg.id, "IMAGE_UPLOAD")) return Result.success(msg.id)
                        chatDao.updateMessageStatus(me.uid, msg.id, "FAILED")
                        ErrorReporter.report("ChatSend", IllegalStateException("Subida de foto temporal fallida"),
                            tr(com.gomezmart.app.R.string.c_foto_de_chat_no_enviada))
                        return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_no_se_pudo_subir_la_imagen_2)))
                    }
                }
            }

            val now = System.currentTimeMillis()
            val pendingPayload = mutableMapOf<String, Any>(
                "id" to msg.id,
                "chatId" to chatId,
                "senderId" to me.uid,
                "senderName" to me.name,
                "senderPhoto" to me.photo,
                "senderTitle" to me.title,
                "senderBizLogo" to me.bizLogo,
                "message" to msg.messageText,
                "messageType" to msg.messageType,
                "timestamp" to msg.timestamp,
                "expiresAt" to (now + TEMP_TTL_MS),
                "requestStatus" to requestStatus,
                "requestedBy" to requestedBy
            )
            if (!tempUrl.isNullOrBlank()) pendingPayload["tempMediaUrl"] = tempUrl
            if (!tempPath.isNullOrBlank()) pendingPayload["tempMediaPath"] = tempPath
            if (msg.productId.isNotBlank() || msg.productPhoto.isNotBlank()) {
                pendingPayload["productId"] = msg.productId
                pendingPayload["productPhoto"] = msg.productPhoto
                pendingPayload["productPrice"] = msg.productPrice
                pendingPayload["productCategory"] = msg.productCategory
                pendingPayload["productStoreId"] = msg.productStoreId
                pendingPayload["productStoreName"] = msg.productStoreName
                pendingPayload["productStoreType"] = msg.productStoreType
            }
            if (msg.linkedOrderId.isNotBlank()) {
                pendingPayload["linkedOrderId"] = msg.linkedOrderId
                pendingPayload["deliveryLat"] = msg.deliveryLat
                pendingPayload["deliveryLng"] = msg.deliveryLng
                pendingPayload["deliveryAddress"] = msg.deliveryAddress
            }
            if (msg.replyToMessageId.isNotBlank()) {
                pendingPayload["replyToMessageId"] = msg.replyToMessageId
                pendingPayload["replyToSenderId"] = msg.replyToSenderId
                pendingPayload["replyToSenderName"] = msg.replyToSenderName
                pendingPayload["replyToMessageText"] = msg.replyToMessageText
                pendingPayload["replyToMessageType"] = msg.replyToMessageType
            }
            if (msg.isForwarded) {
                pendingPayload["isForwarded"] = true
            }
            // Cliente escribiendo a un negocio: el servidor lo lleva a la bandeja del negocio
            // (functions/businessChat.js) y no al chat personal del dueño.
            if (!pendingPayload.containsKey("productStoreId") &&
                com.gomezmart.app.businesschat.BusinessChat.isEnabled(context) &&
                com.gomezmart.app.businesschat.BusinessChatContext.isBusiness(context, otherUid)
            ) {
                pendingPayload["productStoreId"] = otherUid
            }

            val firestore = FirebaseFirestore.getInstance()
            val attemptedBefore = wasRelayAttempted(context, msg.id)
            markRelayAttempted(context, msg.id)
            val relayCtx = context.applicationContext
            try {
                // Sin límite, con red inestable el await no terminaba nunca: el mensaje quedaba con el reloj,
                // la cola del chat bloqueada y "Reintentar" no hacía nada.
                val writeTask = firestore.collection("chat_inbox").document(otherUid)
                    .collection("pending").document(msg.id)
                    .set(pendingPayload)
                // Resultado REAL de esta escritura aunque el await se corte por tiempo: Firestore la sigue
                // enviando y al llegar se sabe si quedó en el servidor (antes un segundo intento que daba
                // PERMISSION_DENIED se tomaba siempre como "ya enviado", aunque nunca hubiera llegado).
                writeTask.addOnCompleteListener { t ->
                    recordRelayOutcome(relayCtx, msg.id, if (t.isSuccessful) RELAY_LANDED else RELAY_REJECTED)
                }
                kotlinx.coroutines.withTimeout(RELAY_WRITE_TIMEOUT_MS) { writeTask.await() }
            } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                // Firestore conserva la escritura en su cola y la enviará al volver la red.
                Log.w(TAG, "Envío ${msg.id}: sin respuesta en ${RELAY_WRITE_TIMEOUT_MS} ms, queda en cola")
                chatDao.updateMessageStatus(me.uid, msg.id, "PENDING")
                ChatOutboxWorker.enqueueNow(context)
                return Result.success(msg.id)
            } catch (e: FirebaseFirestoreException) {
                // El buzón no admite actualizar (reglas: update = false). Si un intento anterior ya dejó el
                // mensaje en el servidor (respuesta perdida), reescribirlo da PERMISSION_DENIED: está enviado.
                if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED && attemptedBefore &&
                    relayOutcome(context, msg.id) != RELAY_REJECTED
                ) {
                    Log.w(TAG, "Envío ${msg.id}: ya estaba en el buzón del destinatario")
                } else {
                    throw e
                }
            }

            // Actualizar estado ligero de conversación con MAPAS ANIDADOS reales
            val statusPayload = buildNestedStatusPayload(
                participants = listOf(me.uid, otherUid),
                requestStatus = requestStatus,
                requestedBy = requestedBy,
                lastMessageAt = msg.timestamp,
                senderProfile = me,
                clearTypingUid = me.uid
            )
            writeChatStatus(chatId, statusPayload, "envío")

            // Solo pasar a SENT si no fue ya marcado DELIVERED o READ mientras tanto
            val latestMsg = chatDao.getMessageById(me.uid, msg.id)
            if (latestMsg == null || latestMsg.deliveryStatus in setOf("PENDING", "UPLOADING", "FAILED")) {
                chatDao.updateMessageDeliveryAndMedia(me.uid, msg.id, "SENT", null, null)
            }
            chatDao.getChat(me.uid, chatId)?.let { current ->
                if (current.lastMessageSenderId == me.uid &&
                    current.lastMessageTime <= msg.timestamp &&
                    current.lastMessageStatus in setOf("PENDING", "UPLOADING", "FAILED")
                ) {
                    chatDao.upsertChat(current.copy(lastMessageStatus = "SENT", updatedAt = System.currentTimeMillis()))
                }
            }

            val previewText = when (msg.messageType) {
                "IMAGE" -> "📷 Foto"
                "PRODUCT_CARD" -> if (msg.messageText.isNotBlank()) "🛍️ ${msg.messageText}" else "🛍️ Producto"
                "ORDER_ALERT" -> if (msg.messageText.isNotBlank()) "📦 ${msg.messageText}" else "📦 Pedido"
                else -> msg.messageText
            }
            val notifTitle = customPushTitle ?: if (requestStatus == "PENDING") {
                tr(com.gomezmart.app.R.string.c_solicitud_de_mensaje_de, me.name)
            } else {
                tr(com.gomezmart.app.R.string.c_nuevo_mensaje_de, me.name)
            }
            val notifBody = customPushBody ?: previewText
            FcmHelper.sendPushNotification(
                targetUserId = otherUid,
                title = notifTitle,
                message = notifBody,
                type = pushType,
                chatId = chatId,
                senderId = me.uid,
                senderPhoto = me.photo
            )

            Result.success(msg.id)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) {
                keepPendingAfterCancel(context, me.uid, msg.id)
                throw e
            }
            Log.e(TAG, "Error en deliverMessageToRelay(${msg.id}): ${e.message}")
            if (isTransientNetworkError(e) || !isNetworkConnected(context)) {
                try {
                    chatDao.updateMessageStatus(me.uid, msg.id, "PENDING")
                } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("ChatRelay", e, "No se marcó el mensaje como PENDING") }
                ChatOutboxWorker.enqueueNow(context)
                Result.success(msg.id)
            } else {
                val code = (e as? FirebaseFirestoreException)?.code?.name ?: e.javaClass.simpleName
                lastSendErrorCodes[msg.id] = code
                // Fallo que puede ser pasajero: se reintenta solo (con espera creciente) antes de mostrar "!".
                if (scheduleAutoRetry(context, me.uid, msg.id, code)) return Result.success(msg.id)
                ErrorReporter.report("ChatSend", e, "Mensaje de chat no enviado (code=$code, tipo=${msg.messageType})")
                try {
                    chatDao.updateMessageStatus(me.uid, msg.id, "FAILED")
                } catch (e: Exception) { com.gomezmart.app.util.ErrorReporter.report("ChatRelay", e, "No se marcó el mensaje como FAILED") }
                Result.failure(e)
            }
        } finally {
            inFlightOutboxIds.remove(msg.id)
        }
    }

    /** Deja el mensaje en cola (reloj) tras cancelarse el envío y agenda el Worker. No suspende. */
    private fun keepPendingAfterCancel(context: Context, myUid: String, messageId: String) {
        val appCtx = context.applicationContext
        scope.launch {
            try {
                val dao = ChatDatabase.getInstance(appCtx).chatDao()
                if (dao.getMessageById(myUid, messageId)?.deliveryStatus in setOf("PENDING", "UPLOADING", "FAILED")) {
                    dao.updateMessageStatus(myUid, messageId, "PENDING")
                }
            } catch (_: Exception) {}
            ChatOutboxWorker.enqueueNow(appCtx)
        }
    }

    /**
     * Drena la bandeja de salida (Outbox) enviando en orden FIFO todos los mensajes en estado
     * PENDING o UPLOADING guardados mientras el dispositivo estuvo sin red.
     * Retorna cuántos mensajes siguen pendientes tras el intento.
     */
    suspend fun flushPendingOutbox(context: Context): Int {
        val me = getMySenderSummary(context)
        // Antes también salía si "no había red": el Worker (que ya exige red) terminaba sin enviar nada
        // en teléfonos que informan mal la conexión y la cola se quedaba trabada.
        if (me.uid.isBlank()) return 0
        val appCtx = context.applicationContext
        val chatDao = ChatDatabase.getInstance(appCtx).chatDao()
        val pending = try {
            chatDao.getPendingOutgoingMessages(me.uid)
        } catch (_: Exception) {
            emptyList()
        }
        if (pending.isEmpty()) return 0

        // Por chat y en orden, con el mismo candado que el envío normal
        pending.map { it.chatId }.distinct().forEach { chatId ->
            flushChatOutbox(appCtx, me, chatId)
        }
        return try {
            chatDao.getPendingOutgoingMessages(me.uid).size
        } catch (_: Exception) {
            0
        }
    }

    /**
     * Reintenta enviar un mensaje guardado localmente en estado FAILED (!) o PENDING.
     * Reutiliza el mismo messageId para no duplicar burbujas ni perder la posición.
     */
    suspend fun retryFailedMessage(
        context: Context,
        chatId: String,
        messageId: String
    ): Result<String> {
        val me = getMySenderSummary(context)
        if (me.uid.isBlank() || chatId.isBlank() || messageId.isBlank()) {
            return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_datos_invalidos_para_reintentar)))
        }

        val chatDao = ChatDatabase.getInstance(context).chatDao()
        val msg = chatDao.getMessageById(me.uid, messageId)
            ?: return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_mensaje_local_no_encontrado)))
        // Reintento manual: vuelve a tener sus reintentos automáticos.
        resetAutoRetries(context, messageId)
        // El mensaje sabe a qué chat pertenece: usar ese id (el de la pantalla podía no coincidir).
        val effectiveChatId = msg.chatId.ifBlank { chatId }
        var chat = chatDao.getChat(me.uid, effectiveChatId)
        if (chat == null || chat.otherUid.isBlank()) {
            // Chat local ausente o sin destinatario: se reconstruye desde el id canónico "uidA_uidB".
            val other = effectiveChatId.split("_").firstOrNull { it.isNotBlank() && it != me.uid }.orEmpty()
            if (other.isBlank() || buildDirectChatId(me.uid, other) != effectiveChatId) {
                return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_destinatario_no_encontrado)))
            }
            val now = System.currentTimeMillis()
            val rebuilt = (chat ?: LocalChatEntity(
                ownerUid = me.uid,
                chatId = effectiveChatId,
                otherUid = other,
                lastMessageText = msg.messageText,
                lastMessageType = msg.messageType,
                lastMessageSenderId = me.uid,
                lastMessageStatus = "PENDING",
                lastMessageTime = msg.timestamp,
                updatedAt = now
            )).copy(otherUid = other, updatedAt = now)
            chatDao.upsertChat(rebuilt)
            chat = rebuilt
        }
        val otherUid = chat.otherUid

        val nextStatus = if (msg.messageType == "IMAGE") "UPLOADING" else "PENDING"
        chatDao.updateMessageStatus(me.uid, messageId, nextStatus)
        // Se intenta siempre (antes, con "sin red" falso, Reintentar no hacía nada); si no sale queda en cola.
        if (!isNetworkConnected(context)) ChatOutboxWorker.enqueueNow(context)

        flushChatOutbox(context, me, effectiveChatId)
        return when (chatDao.getMessageById(me.uid, messageId)?.deliveryStatus) {
            "FAILED" -> Result.failure(IllegalStateException(describeSendFailure(lastSendErrorCodes[messageId])))
            else -> Result.success(messageId)
        }
    }

    /**
     * Reacciona a un mensaje (estilo WhatsApp: tocar el mismo emoji quita tu reacción).
     * Actualiza Room al instante y envía un evento ligero `REACTION` al buzón del otro usuario.
     */
    suspend fun sendMessageReaction(
        context: Context,
        chatId: String,
        otherUid: String,
        targetMessageId: String,
        emoji: String
    ): Result<String> {
        val me = getMySenderSummary(context)
        val canonicalOtherUid = canonicalizeOtherUid(otherUid)
        if (me.uid.isBlank() || canonicalOtherUid.isBlank() || targetMessageId.isBlank()) {
            return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_datos_invalidos_para_reaccionar)))
        }
        val resolvedChatId = buildDirectChatId(me.uid, canonicalOtherUid)
        val chatDao = ChatDatabase.getInstance(context).chatDao()
        val target = chatDao.getMessageById(me.uid, targetMessageId)
            ?: return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_mensaje_no_encontrado)))

        val (updatedJson, appliedEmoji) = ChatMessageReactionsHelper.toggleReaction(
            currentJson = target.reactionsJson,
            userId = me.uid,
            emoji = emoji
        )
        chatDao.updateMessageReactions(me.uid, targetMessageId, updatedJson)
        ChatBackupWorker.enqueueDebouncedTextBackup(context)

        val eventId = "react_${UUID.randomUUID()}"
        val now = ServerClock.now(context)
        val payload = mapOf<String, Any>(
            "id" to eventId,
            "chatId" to resolvedChatId,
            "senderId" to me.uid,
            "senderName" to me.name,
            "senderPhoto" to me.photo,
            "senderTitle" to me.title,
            "senderBizLogo" to me.bizLogo,
            "messageType" to "REACTION",
            "targetMessageId" to targetMessageId,
            "reactionEmoji" to appliedEmoji,
            "message" to if (appliedEmoji.isNotEmpty()) tr(com.gomezmart.app.R.string.c_reacciono_a_tu_mensaje, appliedEmoji) else "",
            "timestamp" to now,
            "expiresAt" to (now + TEMP_TTL_MS),
            "requestStatus" to "ACCEPTED",
            "requestedBy" to ""
        )
        return try {
            FirebaseFirestore.getInstance()
                .collection("chat_inbox").document(canonicalOtherUid)
                .collection("pending").document(eventId)
                .set(payload)
                .await()
            Result.success(appliedEmoji)
        } catch (e: Exception) {
            Log.w(TAG, "Error enviando reacción $targetMessageId: ${e.message}")
            Result.success(appliedEmoji)
        }
    }

    /**
     * Edita el texto de un mensaje propio, actualiza Room (y vista previa si es el último)
     * y envía un evento silencioso `MESSAGE_EDIT` al destinatario.
     */
    suspend fun sendMessageEdit(
        context: Context,
        chatId: String,
        otherUid: String,
        targetMessageId: String,
        newText: String
    ): Result<Unit> {
        val cleanText = newText.trim()
        val me = getMySenderSummary(context)
        val canonicalOtherUid = canonicalizeOtherUid(otherUid)
        if (me.uid.isBlank() || canonicalOtherUid.isBlank() || targetMessageId.isBlank() || cleanText.isEmpty()) {
            return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_datos_invalidos_para_editar)))
        }
        val resolvedChatId = buildDirectChatId(me.uid, canonicalOtherUid)
        val chatDao = ChatDatabase.getInstance(context).chatDao()
        val target = chatDao.getMessageById(me.uid, targetMessageId)
            ?: return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_mensaje_no_encontrado)))
        if (target.senderId != me.uid || target.messageType != "TEXT") {
            return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_solo_puedes_editar_tus_mensajes_de)))
        }

        val now = ServerClock.now(context)
        chatDao.updateMessageEditedText(me.uid, targetMessageId, cleanText, now)
        chatDao.updateChatLastMessageTextIfMatches(
            ownerUid = me.uid,
            chatId = resolvedChatId,
            targetTimestamp = target.timestamp,
            newText = cleanText,
            now = now
        )
        ChatBackupWorker.enqueueDebouncedTextBackup(context)

        val eventId = "edit_${UUID.randomUUID()}"
        val payload = mapOf<String, Any>(
            "id" to eventId,
            "chatId" to resolvedChatId,
            "senderId" to me.uid,
            "senderName" to me.name,
            "senderPhoto" to me.photo,
            "senderTitle" to me.title,
            "senderBizLogo" to me.bizLogo,
            "messageType" to "MESSAGE_EDIT",
            "targetMessageId" to targetMessageId,
            "message" to cleanText,
            "editedAt" to now,
            "timestamp" to now,
            "expiresAt" to (now + TEMP_TTL_MS),
            "requestStatus" to "ACCEPTED",
            "requestedBy" to ""
        )
        return try {
            FirebaseFirestore.getInstance()
                .collection("chat_inbox").document(canonicalOtherUid)
                .collection("pending").document(eventId)
                .set(payload)
                .await()
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(TAG, "Error enviando edición $targetMessageId: ${e.message}")
            Result.failure(e)
        }
    }

    /**
     * Reenvía un mensaje (texto, imagen, producto o alerta) a otro chat directo,
     * marcándolo con la etiqueta `Reenviado`.
     */
    suspend fun forwardDirectMessage(
        context: Context,
        targetChat: LocalChatEntity,
        sourceMessage: ChatMessage
    ): Result<String> {
        val me = getMySenderSummary(context)
        if (me.uid.isBlank() || targetChat.otherUid.isBlank()) {
            return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_chat_destino_invalido)))
        }
        val type = sourceMessage.type.uppercase()
        var imageFile: File? = null
        var forwardType = type
        if (type == "IMAGE") {
            val existingLocal = sourceMessage.localPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
            imageFile = existingLocal ?: if (sourceMessage.imageUrl.isNotBlank()) {
                ChatMediaStorageHelper.downloadRemoteImageToLocal(
                    context = context,
                    ownerUid = me.uid,
                    chatId = targetChat.chatId,
                    messageId = "fwd_${UUID.randomUUID()}",
                    remoteUrl = sourceMessage.imageUrl
                )
            } else null
            if (imageFile == null || !imageFile.exists()) {
                return Result.failure(IllegalStateException(tr(com.gomezmart.app.R.string.c_no_se_encontro_la_imagen_para)))
            }
        } else if (type == "ORDER_ALERT") {
            forwardType = "TEXT"
        }

        return sendDirectMessage(
            context = context,
            chatId = targetChat.chatId,
            otherUid = targetChat.otherUid,
            otherName = targetChat.otherName,
            otherPhoto = targetChat.otherPhotoUrl,
            otherTitle = targetChat.otherTitle,
            otherBizLogo = targetChat.otherBizLogoUrl,
            messageText = sourceMessage.message,
            messageType = forwardType,
            imageFile = imageFile,
            productId = if (forwardType == "PRODUCT_CARD") sourceMessage.productId else "",
            productPhoto = if (forwardType == "PRODUCT_CARD") sourceMessage.productPhoto else "",
            productPrice = if (forwardType == "PRODUCT_CARD") sourceMessage.productPrice else 0.0,
            productCategory = if (forwardType == "PRODUCT_CARD") sourceMessage.productCategory else "",
            productStoreId = if (forwardType == "PRODUCT_CARD") sourceMessage.productStoreId else "",
            productStoreName = if (forwardType == "PRODUCT_CARD") sourceMessage.productStoreName else "",
            productStoreType = if (forwardType == "PRODUCT_CARD") sourceMessage.productStoreType else "PRODUCTS",
            isForwarded = true
        )
    }

    /**
     * Marca un chat como leído en Room y notifica al emisor vía `chat_status/{chatId}`
     * usando mapas anidados reales y compensación anti Clock-Skew.
     */
    fun markChatAsRead(context: Context, chatId: String, otherUid: String = "") {
        val myUid = getCurrentUid() ?: return
        if (chatId.isBlank() || chatId == "SYSTEM_ANNOUNCEMENTS_CHAT" || chatId == "AI_ASSISTANT_CHAT") return
        val appCtx = context.applicationContext
        val now = System.currentTimeMillis()
        scope.launch {
            try {
                val dao = ChatDatabase.getInstance(appCtx).chatDao()
                val resolvedOther = canonicalizeOtherUid(
                    otherUid.ifBlank { dao.getChat(myUid, chatId)?.otherUid ?: "" }
                )
                val canonicalChatId = if (resolvedOther.isNotBlank()) buildDirectChatId(myUid, resolvedOther) else chatId
                val latestReceivedTs = dao.getLatestReceivedTimestamp(myUid, canonicalChatId)
                // Leído hasta el último mensaje recibido (hora del emisor), nunca "ahora" según este teléfono:
                // con su reloj adelantado, los mensajes que llegaban después quedaban como ya leídos
                // (sin notificación y con ✓✓ de leído para el emisor sin haberlos visto).
                val ackTs = readPointerAfterReading(latestReceivedTs)

                dao.markReadByMe(myUid, canonicalChatId, ackTs, now)
                // Leer el chat (desde la lista o al abrirlo) siempre quita su notificación
                if (resolvedOther.isNotBlank()) NotificationHelper.cancelChatNotification(appCtx, resolvedOther)

                val participants = if (resolvedOther.isNotBlank()) listOf(myUid, resolvedOther) else listOf(myUid)
                if (ackTs > 0L) {
                    val statusData = buildNestedStatusPayload(
                        participants = participants,
                        deliveredByUid = myUid to ackTs,
                        readByUid = myUid to ackTs
                    )
                    writeChatStatusMonotonic(canonicalChatId, statusData, myUid, "lectura")
                }
                // El historial antiguo `direct_chats` ya no se escribe: solo se lee como respaldo al recuperar.
            } catch (_: Exception) {}
        }
    }

    /**
     * Escucha confirmaciones de entrega/lectura y estado de solicitud en `chat_status/{chatId}`.
     */
    fun observeChatStatus(
        context: Context,
        chatId: String,
        otherUid: String,
        onStatusChanged: ((requestStatus: String, requestedBy: String) -> Unit)? = null
    ): ListenerRegistration? {
        val myUid = getCurrentUid() ?: return null
        if (chatId.isBlank() || chatId == "SYSTEM_ANNOUNCEMENTS_CHAT" || chatId == "AI_ASSISTANT_CHAT") return null
        val appCtx = context.applicationContext
        val canonicalOther = canonicalizeOtherUid(otherUid)
        val canonicalChatId = if (canonicalOther.isNotBlank()) buildDirectChatId(myUid, canonicalOther) else chatId

        return FirebaseFirestore.getInstance().collection("chat_status").document(canonicalChatId)
            .addSnapshotListener { snap, _ ->
                if (snap == null || !snap.exists()) return@addSnapshotListener
                healLegacyStatusKeysFromSnapshot(snap)
                val reqStatus = snap.getString("requestStatus") ?: "ACCEPTED"
                val reqBy = snap.getString("requestedBy") ?: ""
                scope.launch {
                    val dao = ChatDatabase.getInstance(appCtx).chatDao()
                    applyChatStatusDocument(appCtx, dao, myUid, canonicalChatId, canonicalOther, snap)
                }
                onStatusChanged?.invoke(reqStatus, reqBy)
            }
    }

    suspend fun acceptMessageRequest(context: Context, chatId: String) {
        val myUid = getCurrentUid() ?: return
        val dao = ChatDatabase.getInstance(context).chatDao()
        val otherUid = dao.getChat(myUid, chatId)?.otherUid ?: ""
        dao.updateRequestStatus(myUid, chatId, "ACCEPTED")
        try {
            val statusPayload = mutableMapOf<String, Any>("requestStatus" to "ACCEPTED")
            if (otherUid.isNotBlank()) {
                statusPayload["participants"] = listOf(myUid, otherUid).sorted()
            }
            setChatStatusAwaitHealing(chatId, statusPayload)
            FirebaseFirestore.getInstance().collection("direct_chats").document(chatId)
                .set(mapOf("requestStatus" to "ACCEPTED", "chatType" to "DIRECT"), SetOptions.merge())
        } catch (_: Exception) {}
    }

    suspend fun rejectMessageRequest(context: Context, chatId: String) {
        val myUid = getCurrentUid() ?: return
        val now = System.currentTimeMillis()
        val dao = ChatDatabase.getInstance(context).chatDao()
        val otherUid = dao.getChat(myUid, chatId)?.otherUid ?: ""
        dao.updateRequestStatus(myUid, chatId, "REJECTED")
        dao.markChatDeleted(myUid, chatId, now)
        try {
            val statusPayload = mutableMapOf<String, Any>("requestStatus" to "REJECTED")
            if (otherUid.isNotBlank()) {
                statusPayload["participants"] = listOf(myUid, otherUid).sorted()
            }
            setChatStatusAwaitHealing(chatId, statusPayload)
            FirebaseFirestore.getInstance().collection("direct_chats").document(chatId)
                .set(mapOf("requestStatus" to "REJECTED", "clearedUntil" to mapOf(myUid to now)), SetOptions.merge())
        } catch (_: Exception) {}
    }

    suspend fun clearChatHistoryLocally(context: Context, chatId: String) {
        val myUid = getCurrentUid() ?: return
        val now = System.currentTimeMillis()
        val dao = ChatDatabase.getInstance(context).chatDao()
        val otherUid = dao.getChat(myUid, chatId)?.otherUid ?: extractOtherUidFromChatId(chatId, myUid)
        dao.deleteMessagesForChat(myUid, chatId)
        dao.markChatCleared(myUid, chatId, now)
        ChatMediaStorageHelper.deleteMediaForChat(context, myUid, chatId)
        // Que lo vaciado no vuelva al reinstalar o restaurar (solo para este usuario)
        ChatDeletionTombstones.record(context, myUid, otherUid, now)
        NotificationHelper.cancelChatNotification(context, otherUid)
        purgeFromCloudBackupInBackground(context, chatId)
    }

    /**
     * Borra el chat de forma definitiva para este usuario: de este teléfono, de su copia de seguridad
     * personal en la nube y, con la marca en `users/{uid}/private/chat_deletions`, de cualquier
     * sincronización o restauración futura. La otra persona conserva su propia copia.
     */
    suspend fun deleteChatLocally(context: Context, chatId: String) {
        val myUid = getCurrentUid() ?: return
        val now = System.currentTimeMillis()
        val dao = ChatDatabase.getInstance(context).chatDao()
        val otherUid = dao.getChat(myUid, chatId)?.otherUid ?: extractOtherUidFromChatId(chatId, myUid)
        dao.deleteMessagesForChat(myUid, chatId)
        dao.markChatDeleted(myUid, chatId, now)
        ChatMediaStorageHelper.deleteMediaForChat(context, myUid, chatId)
        ChatDeletionTombstones.record(context, myUid, otherUid, now)
        NotificationHelper.cancelChatNotification(context, otherUid)
        purgeFromCloudBackupInBackground(context, chatId)
    }

    /**
     * Decide si un aviso push de chat debe mostrarse. No se muestra si:
     * - ese chat está abierto en pantalla (el mensaje ya se ve y queda leído),
     * - el chat está silenciado,
     * - el mensaje ya figura como leído (p. ej. se leyó en otro dispositivo),
     * - el remitente está bloqueado.
     * Se llama después de descargar el buzón, así Room ya tiene el estado real del mensaje.
     */
    suspend fun shouldShowChatNotification(context: Context, senderId: String?, messageId: String?): Boolean {
        val myUid = getCurrentUid() ?: return false
        val other = canonicalizeOtherUid(senderId.orEmpty())
        if (other.isBlank()) return true
        if (blockedUidsCache.contains(other) || blockedUidsCache.contains(senderId.orEmpty())) return false
        val chatId = buildDirectChatId(myUid, other)
        val openChatId = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            .getString("current_chat_id", "").orEmpty()
        val dao = ChatDatabase.getInstance(context.applicationContext).chatDao()
        val chat = dao.getChat(myUid, chatId)
        val msg = messageId?.takeIf { it.isNotBlank() }?.let { dao.getMessageById(myUid, it) }
        return shouldNotifyChat(
            isChatOpen = openChatId == chatId,
            isMuted = chat?.isMuted == true,
            messageStatus = msg?.deliveryStatus
        )
    }

    /**
     * Guarda en la nube personal (`users/{uid}/private/chat_prefs.muted`) si un chat está silenciado,
     * para que la función del push lo envíe sin prioridad ni notificación.
     */
    suspend fun syncChatMutedToCloud(myUid: String, otherUid: String, muted: Boolean) {
        val other = canonicalizeOtherUid(otherUid)
        if (myUid.isBlank() || other.isBlank()) return
        try {
            kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                FirebaseFirestore.getInstance()
                    .collection("users").document(myUid)
                    .collection("private").document("chat_prefs")
                    .set(mapOf("muted" to mapOf(other to muted)), SetOptions.merge())
                    .await()
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo guardar el silencio del chat en la nube: ${e.message}")
        }
    }

    /**
     * Regla pura (testeable) de [shouldShowChatNotification]: no se avisa si el chat está abierto, silenciado
     * o el mensaje ya figura leído. Ya NO se compara la hora del mensaje (reloj del emisor) con la última
     * lectura (reloj de este teléfono): con un reloj adelantado se descartaban los avisos.
     */
    fun shouldNotifyChat(
        isChatOpen: Boolean,
        isMuted: Boolean,
        messageStatus: String?
    ): Boolean {
        if (isChatOpen || isMuted) return false
        return messageStatus != "READ"
    }

    data class IncomingReadState(val status: String, val nextReadByMeAt: Long, val countsAsUnread: Boolean)

    /**
     * Estado con el que se guarda un mensaje que llega por el buzón. Solo cuenta como leído si su chat está
     * abierto ahora: todo lo que llega por el buzón es nuevo para la cuenta (el buzón se vacía al recibir).
     */
    fun incomingMessageReadState(isChatOpen: Boolean, existingReadByMe: Long, messageTimestamp: Long): IncomingReadState =
        if (isChatOpen) {
            IncomingReadState("READ", maxOf(existingReadByMe, messageTimestamp), countsAsUnread = false)
        } else {
            IncomingReadState("DELIVERED", existingReadByMe, countsAsUnread = true)
        }

    /** Puntero de lectura al leer un chat: la hora (del emisor) del último mensaje recibido. */
    fun readPointerAfterReading(latestReceivedTimestamp: Long): Long = maxOf(0L, latestReceivedTimestamp)

    /** Quita el chat de la copia en la nube sin hacer esperar a la pantalla (puede tardar o estar sin red). */
    private fun purgeFromCloudBackupInBackground(context: Context, chatId: String) {
        val appCtx = context.applicationContext
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO).launch {
            val ok = ChatBackupManager.purgeChatFromCloudBackup(appCtx, chatId)
            // Si falló (sin red), el respaldo automático lo reintenta; la marca de borrado ya evita que vuelva.
            if (!ok) ChatBackupWorker.enqueueDebouncedTextBackup(appCtx)
        }
    }

    private fun extractOtherUidFromChatId(chatId: String, myUid: String): String =
        chatId.split("_").firstOrNull { it.isNotBlank() && it != myUid }.orEmpty()

    /**
     * Garantiza migración segura desde `AppDatabase` -> `ChatDatabase` y ejecuta recuperación
     * silenciosa no destructiva si el dispositivo quedó sin historial local (NUNCA escribe
     * `clearedUntil` destructivo en Firestore `direct_chats`).
     */
    suspend fun migrateLegacyDirectChatsIfNeeded(context: Context) {
        try {
            com.gomezmart.app.data.ChatDatabaseMigrator.migrateFromLegacyAppDatabaseIfNeeded(context)
            ChatCloudRecoveryManager.runSilentRecoveryIfLocalEmpty(context)
        } catch (e: Exception) {
            Log.w(TAG, "Error en recuperación inicial silenciosa de chats: ${e.message}")
        }
    }

    fun extractMillis(raw: Any?): Long {
        return when (raw) {
            is Timestamp -> raw.toDate().time
            is Number -> raw.toLong()
            is String -> raw.toLongOrNull() ?: 0L
            else -> 0L
        }
    }

    /**
     * Convierte un LocalChatEntity de Room al modelo de vista usado por BuyerChatsFragment.
     */
    fun LocalChatEntity.toDirectChat(myUid: String): DirectChat {
        return DirectChat(
            id = chatId,
            participants = listOf(myUid, otherUid),
            participantNames = mapOf(otherUid to otherName),
            participantPhotos = mapOf(otherUid to otherPhotoUrl),
            participantBusinessLogos = mapOf(otherUid to otherBizLogoUrl),
            participantTitles = mapOf(otherUid to otherTitle),
            participantEmails = mapOf(otherUid to otherEmail),
            participantPhones = mapOf(otherUid to otherPhone),
            unreadCount = if (unreadCount > 0) mapOf(myUid to unreadCount) else emptyMap(),
            lastMessage = lastMessageText,
            lastMessageTime = lastMessageTime,
            clearedUntil = if (clearedUntil > 0L) mapOf(myUid to clearedUntil) else emptyMap(),
            requestStatus = requestStatus,
            requestedBy = requestedBy,
            chatType = if (requestStatus == "PENDING") "MESSAGE_REQUEST" else "DIRECT"
        )
    }
}
