package com.gomezmart.app.util

import android.content.Context
import android.util.Log
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.gomezmart.app.SyncManager
import com.gomezmart.app.data.ChatDatabase
import com.gomezmart.app.data.ChatMessage
import com.gomezmart.app.data.DirectChat
import com.gomezmart.app.data.LocalChatEntity
import com.gomezmart.app.data.LocalChatMessageEntity
import com.gomezmart.app.network.ChatBackupWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * Motor profesional de sincronización, recuperación y consolidación de chats en la nube.
 *
 * Garantías:
 * 1. Recupera TODOS los mensajes enviados y recibidos desde todas las fuentes válidas:
 *    - `chat_status` (confirmaciones de lectura/entrega monotónicas)
 *    - Copia de seguridad cifrada en Supabase (`ChatBackupManager`)
 *    - Historial heredado en Firestore (`direct_chats/{chatId}/messages`)
 *    - Buzón temporal pendiente (`chat_inbox/{uid}/pending`)
 * 2. Unifica chats duplicados del mismo contacto y unifica el chat del negocio con el del
 *    dueño en un único `chatId` canónico (`buildDirectChatId(myUid, canonicalOtherUid)`).
 * 3. Elimina conversaciones fantasma vacías (0 mensajes y sin solicitud pendiente).
 * 4. Ordena estrictamente por `(timestamp ASC, id ASC)` y deduplica mensajes idénticos.
 * 5. Calcula `unreadCount` con precisión matemática usando `lastReadByMeAt` monotónico,
 *    evitando que mensajes ya vistos o propios reaparezcan como "no leídos".
 * 6. Reporta progreso real 0% -> 100% con mensajes guía para la interfaz animada de Nexi.
 */
object ChatCloudRecoveryManager {

    private const val TAG = "ChatCloudRecovery"
    private const val CLOCK_SKEW_TOLERANCE_MS = 5L * 60L * 1000L
    private const val PREF_SYNC_META = "ChatSyncMetaPrefs"
    private val syncMutex = Mutex()

    enum class SyncStage {
        CHECKING_CONNECTION,
        SYNCING_READ_STATES,
        READING_CLOUD_BACKUP,
        RECOVERING_CLOUD_CHATS,
        DRAINING_PENDING_INBOX,
        CONSOLIDATING_AND_ORDERING,
        DONE,
        OFFLINE_OR_ERROR
    }

    data class SyncProgress(
        val percent: Int,
        val stage: SyncStage,
        val nexiMessage: String,
        val detailLabel: String,
        val chatsFound: Int = 0,
        val messagesRecovered: Int = 0,
        val photosRestored: Int = 0
    )

    data class SyncResult(
        val success: Boolean,
        val chatsTotal: Int,
        val messagesTotal: Int,
        val newMessagesRecovered: Int,
        val photosRestored: Int,
        val duplicatesUnified: Int,
        val errorMessage: String? = null
    )

    private data class RemoteProfileInfo(
        val uid: String,
        val name: String = "",
        val photoUrl: String = "",
        val title: String = "",
        val bizLogoUrl: String = "",
        val username: String = "",
        val accountStatus: String = "ACTIVE",
        val mergedIntoUid: String = ""
    )

    private data class ChatStatusSnapshot(
        val canonicalOtherUid: String,
        val myLastReadAt: Long = 0L,
        val otherDeliveredAt: Long = 0L,
        val otherReadAt: Long = 0L,
        val otherDeletedAt: Long = 0L,
        val requestStatus: String = "",
        val requestedBy: String = "",
        val otherName: String = "",
        val otherPhoto: String = "",
        val otherTitle: String = "",
        val otherBizLogo: String = ""
    )

    // =========================================================================
    // Funciones puras testeables (orden, deduplicación, unread, clock-skew)
    // =========================================================================

    fun sanitizeClearedUntil(rawClearedUntil: Long, nowMs: Long = System.currentTimeMillis()): Long {
        if (rawClearedUntil <= 0L) return 0L
        // Si el timestamp está en el futuro por desfase de reloj (ej. emulador/teléfono desajustado),
        // ignorarlo para no ocultar historial real.
        return if (rawClearedUntil > nowMs + CLOCK_SKEW_TOLERANCE_MS) 0L else rawClearedUntil
    }

    fun statusRank(status: String): Int = when (status.uppercase()) {
        "FAILED" -> 0
        "PENDING", "UPLOADING" -> 1
        "SENT" -> 2
        "DELIVERED" -> 3
        "READ" -> 4
        else -> 1
    }

    /**
     * Combina y deduplica listas de mensajes procedentes de múltiples fuentes,
     * normalizando su `chatId` al canónico y ordenándolos estrictamente por `(timestamp ASC, id ASC)`.
     */
    fun mergeAndDeduplicateMessages(
        canonicalChatId: String,
        ownerUid: String,
        allMessages: List<LocalChatMessageEntity>
    ): List<LocalChatMessageEntity> {
        if (allMessages.isEmpty()) return emptyList()

        // 1) Deduplicación exacta por `id`
        val byId = LinkedHashMap<String, LocalChatMessageEntity>()
        for (raw in allMessages) {
            if (raw.isDeletedLocally) continue
            val normalized = raw.copy(
                ownerUid = ownerUid,
                chatId = canonicalChatId,
                senderId = ChatRelayManager.canonicalizeOtherUid(raw.senderId)
            )
            val prev = byId[normalized.id]
            byId[normalized.id] = if (prev == null) normalized else pickRicherMessage(prev, normalized)
        }

        // 2) Orden estricto antes de la deduplicación cercana (por si un mensaje tuvo ID distinto en dos fuentes)
        val sorted = byId.values.sortedWith(compareBy<LocalChatMessageEntity>({ it.timestamp }, { it.id }))
        val deduped = ArrayList<LocalChatMessageEntity>(sorted.size)
        for (candidate in sorted) {
            val dupIdx = deduped.indexOfLast { existing ->
                abs(existing.timestamp - candidate.timestamp) <= 2_000L &&
                    existing.senderId == candidate.senderId &&
                    existing.messageType == candidate.messageType &&
                    existing.messageText.trim() == candidate.messageText.trim() &&
                    existing.productId == candidate.productId &&
                    existing.linkedOrderId == candidate.linkedOrderId
            }
            if (dupIdx >= 0) {
                deduped[dupIdx] = pickRicherMessage(deduped[dupIdx], candidate)
            } else {
                deduped.add(candidate)
            }
        }
        return deduped.sortedWith(compareBy<LocalChatMessageEntity>({ it.timestamp }, { it.id }))
    }

    private fun pickRicherMessage(
        a: LocalChatMessageEntity,
        b: LocalChatMessageEntity
    ): LocalChatMessageEntity {
        val bestLocalPath = a.localMediaPath?.takeIf { it.isNotBlank() } ?: b.localMediaPath
        val bestRemoteUrl = a.remoteMediaTempUrl?.takeIf { it.isNotBlank() } ?: b.remoteMediaTempUrl
        val bestStatus = if (statusRank(b.deliveryStatus) > statusRank(a.deliveryStatus)) {
            b.deliveryStatus
        } else {
            a.deliveryStatus
        }
        val bestTs = when {
            a.timestamp > 0L && b.timestamp > 0L -> minOf(a.timestamp, b.timestamp)
            a.timestamp > 0L -> a.timestamp
            else -> b.timestamp
        }
        val base = if (b.messageText.length > a.messageText.length) b else a
        return base.copy(
            localMediaPath = bestLocalPath,
            remoteMediaTempUrl = if (!bestLocalPath.isNullOrBlank()) null else bestRemoteUrl,
            deliveryStatus = bestStatus,
            timestamp = bestTs
        )
    }

    /**
     * Calcula el `lastReadByMeAt` efectivo y el conteo exacto de no leídos.
     * Regla de oro:
     * - Ningún mensaje enviado por mí (`senderId == myUid`) cuenta jamás como no leído.
     * - Si envié un mensaje en el instante `T`, cualquier mensaje entrante con `timestamp <= T`
     *   ya fue visto por mí.
     * - Se toma el máximo monotónico entre marca local, `chat_status.lastReadAt[myUid]`,
     *   respaldo en nube, mensajes legacy marcados como leídos y mi último mensaje enviado.
     */
    fun computeEffectiveReadAndUnread(
        myUid: String,
        messages: List<LocalChatMessageEntity>,
        localLastReadByMeAt: Long,
        statusLastReadByMeAt: Long,
        backupLastReadByMeAt: Long,
        legacyImpliedReadAt: Long
    ): Pair<Long, Int> {
        val lastMySentTs = messages
            .filter { it.senderId == myUid && !it.isDeletedLocally }
            .maxOfOrNull { it.timestamp } ?: 0L

        val effectiveReadAt = maxOf(
            localLastReadByMeAt,
            statusLastReadByMeAt,
            backupLastReadByMeAt,
            legacyImpliedReadAt,
            lastMySentTs
        )

        val unreadCount = messages.count { msg ->
            !msg.isDeletedLocally &&
                msg.senderId != myUid &&
                msg.timestamp > effectiveReadAt
        }
        return effectiveReadAt to unreadCount
    }

    fun formatMessagePreview(message: LocalChatMessageEntity): String = when (message.messageType) {
        "IMAGE" -> "📷 Foto"
        "PRODUCT_CARD" -> if (message.messageText.isNotBlank()) "🛍️ ${message.messageText}" else "🛍️ Producto"
        "ORDER_ALERT" -> if (message.messageText.isNotBlank()) "📦 ${message.messageText}" else "📦 Pedido"
        else -> message.messageText
    }

    // =========================================================================
    // Consolidación local de duplicados y eliminación de fantasmas vacíos
    // =========================================================================

    /**
     * Fusiona cualquier conversación duplicada existente en `ChatDatabase` para el mismo
     * contacto (por ejemplo, chat de tienda + chat personal del dueño, o IDs invertidos/legacy)
     * y purga filas fantasma sin mensajes.
     *
     * Retorna el número de conversaciones duplicadas unificadas.
     */
    suspend fun consolidateLocalDuplicateChats(context: Context, myUid: String): Int = withContext(Dispatchers.IO) {
        if (myUid.isBlank()) return@withContext 0
        val dao = ChatDatabase.getInstance(context).chatDao()
        val allChats = dao.getAllChatsForOwner(myUid)
        if (allChats.isEmpty()) return@withContext 0

        val groupedByOther = allChats
            .filter { !it.isDeletedLocally && it.chatId != "SYSTEM_ANNOUNCEMENTS_CHAT" && it.chatId != "AI_ASSISTANT_CHAT" }
            .groupBy { ChatRelayManager.canonicalizeOtherUid(it.otherUid).ifBlank { it.chatId } }

        var unifiedCount = 0
        val now = System.currentTimeMillis()

        for ((canonicalOtherUid, group) in groupedByOther) {
            if (canonicalOtherUid.isBlank()) continue
            val canonicalChatId = ChatRelayManager.buildDirectChatId(myUid, canonicalOtherUid)
            val needsConsolidation = group.size > 1 || group.any {
                it.chatId != canonicalChatId || it.otherUid != canonicalOtherUid
            }
            if (!needsConsolidation) continue

            val combinedMsgs = mutableListOf<LocalChatMessageEntity>()
            for (chat in group) {
                combinedMsgs.addAll(dao.getMessagesForChat(myUid, chat.chatId))
            }
            val mergedMsgs = mergeAndDeduplicateMessages(canonicalChatId, myUid, combinedMsgs)

            val hasPendingIncoming = group.any {
                it.requestStatus == "PENDING" && it.requestedBy.isNotBlank() && it.requestedBy != myUid
            }

            if (mergedMsgs.isEmpty() && !hasPendingIncoming) {
                // Todos los duplicados estaban vacíos -> limpiar fantasmas
                for (chat in group) {
                    dao.hardDeleteChat(myUid, chat.chatId)
                }
                unifiedCount += group.size
                continue
            }

            // Reasignar mensajes y borrar chats no canónicos
            if (mergedMsgs.isNotEmpty()) {
                dao.upsertMessages(mergedMsgs)
            }
            for (chat in group) {
                if (chat.chatId != canonicalChatId) {
                    dao.deleteMessagesForChat(myUid, chat.chatId)
                    dao.hardDeleteChat(myUid, chat.chatId)
                    unifiedCount++
                }
            }

            val preferredMeta = pickBestChatMetadata(group, canonicalChatId, canonicalOtherUid)
            val maxLocalReadAt = group.maxOfOrNull { it.lastReadByMeAt } ?: 0L
            val (effectiveReadAt, unread) = computeEffectiveReadAndUnread(
                myUid = myUid,
                messages = mergedMsgs,
                localLastReadByMeAt = maxLocalReadAt,
                statusLastReadByMeAt = 0L,
                backupLastReadByMeAt = 0L,
                legacyImpliedReadAt = 0L
            )
            val lastMsg = mergedMsgs.lastOrNull()
            val mergedChat = preferredMeta.copy(
                ownerUid = myUid,
                chatId = canonicalChatId,
                otherUid = canonicalOtherUid,
                lastMessageText = lastMsg?.let { formatMessagePreview(it) } ?: preferredMeta.lastMessageText,
                lastMessageType = lastMsg?.messageType ?: preferredMeta.lastMessageType,
                lastMessageSenderId = lastMsg?.senderId ?: preferredMeta.lastMessageSenderId,
                lastMessageStatus = lastMsg?.deliveryStatus ?: preferredMeta.lastMessageStatus,
                lastMessageTime = lastMsg?.timestamp ?: preferredMeta.lastMessageTime,
                unreadCount = unread,
                lastReadByMeAt = effectiveReadAt,
                isPinned = group.any { it.isPinned },
                isMuted = group.all { it.isMuted },
                isDeletedLocally = false,
                requestStatus = if (group.any { it.requestStatus == "ACCEPTED" }) "ACCEPTED" else preferredMeta.requestStatus,
                updatedAt = now
            )
            dao.upsertChat(mergedChat)
        }

        dao.deleteEmptyGhostChats(myUid)
        unifiedCount
    }

    private fun pickBestChatMetadata(
        group: List<LocalChatEntity>,
        canonicalChatId: String,
        canonicalOtherUid: String
    ): LocalChatEntity {
        val bestName = group
            .map { UserDeduplicationHelper.cleanDisplayName(it.otherName) }
            .firstOrNull { name ->
                name.isNotBlank() &&
                    !SessionManager.isPlaceholderName(name) &&
                    group.none { it.otherTitle.equals("Dueño de $name", ignoreCase = true) }
            }
            ?: group.map { UserDeduplicationHelper.cleanDisplayName(it.otherName) }
                .firstOrNull { it.isNotBlank() && !SessionManager.isPlaceholderName(it) }
            ?: "Usuario"

        val bestTitle = group.map { it.otherTitle }
            .firstOrNull { it.contains("Dueño", ignoreCase = true) || it.contains("Colaborador", ignoreCase = true) }
            ?: group.map { it.otherTitle }.firstOrNull { it.isNotBlank() }
            ?: "Comprador"

        val base = group.firstOrNull { it.chatId == canonicalChatId }
            ?: group.maxByOrNull { it.lastMessageTime }
            ?: group.first()

        return base.copy(
            chatId = canonicalChatId,
            otherUid = canonicalOtherUid,
            otherName = bestName,
            otherTitle = bestTitle,
            otherPhotoUrl = group.firstNotNullOfOrNull { it.otherPhotoUrl.takeIf(String::isNotBlank) } ?: "",
            otherBizLogoUrl = group.firstNotNullOfOrNull { it.otherBizLogoUrl.takeIf(String::isNotBlank) } ?: "",
            otherUsername = group.firstNotNullOfOrNull { it.otherUsername.takeIf(String::isNotBlank) } ?: "",
            otherEmail = group.firstNotNullOfOrNull { it.otherEmail.takeIf(String::isNotBlank) } ?: "",
            otherPhone = group.firstNotNullOfOrNull { it.otherPhone.takeIf(String::isNotBlank) } ?: ""
        )
    }

    // =========================================================================
    // Recuperación silenciosa automática al abrir en dispositivo vacío / actualizado
    // =========================================================================

    fun hasCompletedInitialCloudSync(context: Context, uid: String): Boolean {
        if (uid.isBlank()) return false
        return context.getSharedPreferences(PREF_SYNC_META, Context.MODE_PRIVATE)
            .getLong("last_full_sync_at_$uid", 0L) > 0L
    }

    fun getLastFullSyncTimestamp(context: Context, uid: String): Long {
        if (uid.isBlank()) return 0L
        return context.getSharedPreferences(PREF_SYNC_META, Context.MODE_PRIVATE)
            .getLong("last_full_sync_at_$uid", 0L)
    }

    /**
     * Si el usuario no tiene mensajes locales aún (por ejemplo tras la actualización previa que
     * recreó AppDatabase) y tiene internet, ejecuta una recuperación automática en segundo plano
     * sin destruir nada en Firestore.
     */
    suspend fun runSilentRecoveryIfLocalEmpty(context: Context): SyncResult? {
        val myUid = ChatRelayManager.getCurrentUid() ?: return null
        com.gomezmart.app.data.ChatDatabaseMigrator.migrateFromLegacyAppDatabaseIfNeeded(context)
        val dao = ChatDatabase.getInstance(context).chatDao()
        val localMsgCount = dao.getTotalMessagesCount(myUid)
        if (localMsgCount > 0) {
            // Solo consolidar posibles duplicados heredados si ya hay datos
            consolidateLocalDuplicateChats(context, myUid)
            return null
        }
        if (!ChatRelayManager.isNetworkConnected(context)) return null
        val alreadyAutoTried = context.getSharedPreferences(PREF_SYNC_META, Context.MODE_PRIVATE)
            .getBoolean("silent_auto_recovery_done_v2_$myUid", false)
        if (alreadyAutoTried) return null

        val res = syncFromCloud(context, forceFullRecovery = true, onProgress = null)
        if (res.success) {
            context.getSharedPreferences(PREF_SYNC_META, Context.MODE_PRIVATE)
                .edit()
                .putBoolean("silent_auto_recovery_done_v2_$myUid", true)
                .apply()
        }
        return res
    }

    // =========================================================================
    // Flujo principal de sincronización con progreso real 0% -> 100% para Nexi
    // =========================================================================

    suspend fun syncFromCloud(
        context: Context,
        forceFullRecovery: Boolean = true,
        onProgress: ((SyncProgress) -> Unit)? = null
    ): SyncResult = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            val appCtx = context.applicationContext
            val myUid = ChatRelayManager.getCurrentUid()
            if (myUid.isNullOrBlank()) {
                return@withLock SyncResult(
                    success = false,
                    chatsTotal = 0,
                    messagesTotal = 0,
                    newMessagesRecovered = 0,
                    photosRestored = 0,
                    duplicatesUnified = 0,
                    errorMessage = tr(com.gomezmart.app.R.string.c_inicia_sesion_para_sincronizar_tus_mensa)
                )
            }

            if (!ChatRelayManager.isNetworkConnected(appCtx)) {
                onProgress?.invoke(
                    SyncProgress(
                        percent = 0,
                        stage = SyncStage.OFFLINE_OR_ERROR,
                        nexiMessage = tr(com.gomezmart.app.R.string.c_parece_que_no_tienes_conexion_a),
                        detailLabel = tr(com.gomezmart.app.R.string.c_sin_conexion_a_internet_3)
                    )
                )
                return@withLock SyncResult(
                    success = false,
                    chatsTotal = 0,
                    messagesTotal = 0,
                    newMessagesRecovered = 0,
                    photosRestored = 0,
                    duplicatesUnified = 0,
                    errorMessage = tr(com.gomezmart.app.R.string.c_sin_conexion_a_internet_3)
                )
            }

            try {
                // ETAPA 1 (0 -> 10%): Preparar BD dedicada y sincronizar marca de lectura del sistema
                onProgress?.invoke(
                    SyncProgress(
                        percent = 5,
                        stage = SyncStage.CHECKING_CONNECTION,
                        nexiMessage = tr(com.gomezmart.app.R.string.c_hola_estoy_preparando_tu_espacio_local),
                        detailLabel = tr(com.gomezmart.app.R.string.c_verificando_sesion_y_base_local_segura)
                    )
                )
                com.gomezmart.app.data.ChatDatabaseMigrator.migrateFromLegacyAppDatabaseIfNeeded(appCtx)
                val dao = ChatDatabase.getInstance(appCtx).chatDao()
                val initialLocalMessagesCount = dao.getTotalMessagesCount(myUid)

                SyncManager.syncSystemChatReadTimeFromCloud(appCtx, myUid)

                val firestore = FirebaseFirestore.getInstance()
                val now = System.currentTimeMillis()

                // Cargar chats y mensajes ya presentes en ChatDatabase para combinarlos sin perder nada
                val existingLocalChats = dao.getAllChatsForOwner(myUid)
                val existingLocalMsgs = dao.getAllMessages(myUid)

                // ETAPA 2 (10 -> 25%): Leer `chat_status` para conocer estados de lectura/entrega reales
                onProgress?.invoke(
                    SyncProgress(
                        percent = 14,
                        stage = SyncStage.SYNCING_READ_STATES,
                        nexiMessage = tr(com.gomezmart.app.R.string.c_revisando_que_mensajes_ya_habias_leido),
                        detailLabel = tr(com.gomezmart.app.R.string.c_consultando_estados_de_lectura_y_entrega)
                    )
                )

                val statusByOtherUid = mutableMapOf<String, ChatStatusSnapshot>()
                try {
                    val statusSnap = firestore.collection("chat_status")
                        .whereArrayContains("participants", myUid)
                        .get().await()
                    for (doc in statusSnap.documents) {
                        if (doc.id == "SYSTEM_ANNOUNCEMENTS_CHAT" || doc.id == "AI_ASSISTANT_CHAT") continue
                        val participants = (doc.get("participants") as? List<*>)?.mapNotNull { it?.toString() } ?: emptyList()
                        val rawOther = participants.firstOrNull { it != myUid } ?: continue
                        val otherUid = ChatRelayManager.canonicalizeOtherUid(rawOther)
                        if (otherUid.isBlank() || otherUid == myUid) continue

                        val myReadAt = ChatRelayManager.extractPerUserTimestamp(doc, "lastReadAt", myUid)
                        val otherDeliveredAt = ChatRelayManager.extractPerUserTimestamp(doc, "lastDeliveredAt", rawOther)
                            .coerceAtLeast(ChatRelayManager.extractPerUserTimestamp(doc, "lastDeliveredAt", otherUid))
                        val otherReadAt = ChatRelayManager.extractPerUserTimestamp(doc, "lastReadAt", rawOther)
                            .coerceAtLeast(ChatRelayManager.extractPerUserTimestamp(doc, "lastReadAt", otherUid))
                        val otherDeletedAt = ChatRelayManager.extractPerUserTimestamp(doc, "deletedParticipants", rawOther)
                            .coerceAtLeast(ChatRelayManager.extractPerUserTimestamp(doc, "deletedParticipants", otherUid))

                        val pNames = doc.get("participantNames") as? Map<*, *>
                        val pPhotos = doc.get("participantPhotos") as? Map<*, *>
                        val pTitles = doc.get("participantTitles") as? Map<*, *>
                        val pLogos = doc.get("participantBusinessLogos") as? Map<*, *>

                        val prev = statusByOtherUid[otherUid]
                        statusByOtherUid[otherUid] = ChatStatusSnapshot(
                            canonicalOtherUid = otherUid,
                            myLastReadAt = maxOf(prev?.myLastReadAt ?: 0L, myReadAt),
                            otherDeliveredAt = maxOf(prev?.otherDeliveredAt ?: 0L, otherDeliveredAt),
                            otherReadAt = maxOf(prev?.otherReadAt ?: 0L, otherReadAt),
                            otherDeletedAt = maxOf(prev?.otherDeletedAt ?: 0L, otherDeletedAt),
                            requestStatus = (doc.getString("requestStatus") ?: "").ifBlank { prev?.requestStatus ?: "" },
                            requestedBy = (doc.getString("requestedBy") ?: "").ifBlank { prev?.requestedBy ?: "" },
                            otherName = (pNames?.get(rawOther) ?: pNames?.get(otherUid))?.toString().orEmpty().ifBlank { prev?.otherName ?: "" },
                            otherPhoto = (pPhotos?.get(rawOther) ?: pPhotos?.get(otherUid))?.toString().orEmpty().ifBlank { prev?.otherPhoto ?: "" },
                            otherTitle = (pTitles?.get(rawOther) ?: pTitles?.get(otherUid))?.toString().orEmpty().ifBlank { prev?.otherTitle ?: "" },
                            otherBizLogo = (pLogos?.get(rawOther) ?: pLogos?.get(otherUid))?.toString().orEmpty().ifBlank { prev?.otherBizLogo ?: "" }
                        )
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "No se pudo leer chat_status: ${e.message}")
                }

                // Acumuladores unificados por `canonicalOtherUid`
                val messagesByOther = mutableMapOf<String, MutableList<LocalChatMessageEntity>>()
                val metaCandidatesByOther = mutableMapOf<String, MutableList<LocalChatEntity>>()
                val legacyImpliedReadByOther = mutableMapOf<String, Long>()
                val backupLastReadByOther = mutableMapOf<String, Long>()
                val explicitlyDeletedChats = existingLocalChats
                    .filter { it.isDeletedLocally }
                    .map { ChatRelayManager.canonicalizeOtherUid(it.otherUid) }
                    .toSet()

                // Sembrar datos locales existentes (sin duplicar ni perder nada)
                val localChatOtherByChatId = mutableMapOf<String, String>()
                for (c in existingLocalChats) {
                    val other = ChatRelayManager.canonicalizeOtherUid(c.otherUid)
                    if (other.isBlank() || other == myUid) continue
                    localChatOtherByChatId[c.chatId] = other
                    if (!c.isDeletedLocally) {
                        metaCandidatesByOther.getOrPut(other) { mutableListOf() }.add(c)
                    }
                }
                for (m in existingLocalMsgs) {
                    if (m.isDeletedLocally) continue
                    val other = localChatOtherByChatId[m.chatId]
                        ?: extractOtherFromChatId(m.chatId, myUid)
                    if (other.isBlank() || other == myUid) continue
                    messagesByOther.getOrPut(other) { mutableListOf() }.add(m)
                }

                // ETAPA 3 (25 -> 42%): Leer copia de seguridad cifrada en Supabase
                onProgress?.invoke(
                    SyncProgress(
                        percent = 28,
                        stage = SyncStage.READING_CLOUD_BACKUP,
                        nexiMessage = tr(com.gomezmart.app.R.string.c_buscando_tu_copia_de_seguridad_cifrada),
                        detailLabel = tr(com.gomezmart.app.R.string.c_consultando_respaldo_cifrado_en_la_nube),
                        chatsFound = messagesByOther.size,
                        messagesRecovered = messagesByOther.values.sumOf { it.size }
                    )
                )

                var photosRestored = 0
                val backupSnapshot = ChatBackupManager.readCloudBackupSnapshot(
                    context = appCtx,
                    downloadMedia = true
                ) { stepText ->
                    onProgress?.invoke(
                        SyncProgress(
                            percent = 36,
                            stage = SyncStage.READING_CLOUD_BACKUP,
                            nexiMessage = tr(com.gomezmart.app.R.string.c_encontre_tu_respaldo_cifrado_estoy_desci),
                            detailLabel = stepText,
                            chatsFound = messagesByOther.size,
                            messagesRecovered = messagesByOther.values.sumOf { it.size },
                            photosRestored = photosRestored
                        )
                    )
                }

                if (backupSnapshot != null) {
                    val backupOtherByChatId = mutableMapOf<String, String>()
                    for (c in backupSnapshot.chats) {
                        val other = ChatRelayManager.canonicalizeOtherUid(c.otherUid)
                        if (other.isBlank() || other == myUid) continue
                        backupOtherByChatId[c.chatId] = other
                        metaCandidatesByOther.getOrPut(other) { mutableListOf() }.add(c)
                        backupLastReadByOther[other] = maxOf(backupLastReadByOther[other] ?: 0L, c.lastReadByMeAt)
                    }
                    for (m in backupSnapshot.messages) {
                        val other = backupOtherByChatId[m.chatId] ?: extractOtherFromChatId(m.chatId, myUid)
                        if (other.isBlank() || other == myUid) continue
                        if (!m.localMediaPath.isNullOrBlank()) photosRestored++
                        messagesByOther.getOrPut(other) { mutableListOf() }.add(m)
                    }
                }

                // ETAPA 4 (42 -> 80%): Recuperar TODOS los chats históricos de Firestore (`direct_chats`)
                onProgress?.invoke(
                    SyncProgress(
                        percent = 44,
                        stage = SyncStage.RECOVERING_CLOUD_CHATS,
                        nexiMessage = tr(com.gomezmart.app.R.string.c_revisando_tus_conversaciones_guardadas_e),
                        detailLabel = tr(com.gomezmart.app.R.string.c_escaneando_conversaciones_en_firestore),
                        chatsFound = messagesByOther.size,
                        messagesRecovered = messagesByOther.values.sumOf { it.size },
                        photosRestored = photosRestored
                    )
                )

                val directChatsDocs = try {
                    firestore.collection("direct_chats")
                        .whereArrayContains("participants", myUid)
                        .get().await().documents
                } catch (e: Exception) {
                    Log.w(TAG, "Error leyendo direct_chats: ${e.message}")
                    emptyList()
                }

                val validDirectDocs = directChatsDocs.filter {
                    it.id != "SYSTEM_ANNOUNCEMENTS_CHAT" && it.id != "AI_ASSISTANT_CHAT"
                }

                validDirectDocs.forEachIndexed { index, doc ->
                    val chat = try {
                        doc.toObject(DirectChat::class.java)?.copy(id = doc.id)
                    } catch (_: Exception) {
                        null
                    } ?: return@forEachIndexed

                    if (chat.requestStatus == "REJECTED") return@forEachIndexed

                    val rawOther = chat.participants.firstOrNull { it != myUid } ?: return@forEachIndexed
                    val canonicalOther = ChatRelayManager.canonicalizeOtherUid(rawOther)
                    if (canonicalOther.isBlank() || canonicalOther == myUid) return@forEachIndexed

                    // Respetar eliminación explícita local SOLO si no es una recuperación completa forzada
                    if (!forceFullRecovery && explicitlyDeletedChats.contains(canonicalOther)) {
                        return@forEachIndexed
                    }

                    val canonicalChatId = ChatRelayManager.buildDirectChatId(myUid, canonicalOther)
                    val lastTs = ChatRelayManager.extractMillis(chat.lastMessageTime)

                    // Si el chat legacy registraba unreadCount[myUid] == 0, todos los mensajes hasta lastTs ya fueron vistos
                    val legacyUnread = (chat.unreadCount[myUid] as? Number)?.toInt() ?: -1
                    if (legacyUnread == 0 && lastTs > 0L) {
                        legacyImpliedReadByOther[canonicalOther] = maxOf(
                            legacyImpliedReadByOther[canonicalOther] ?: 0L,
                            lastTs
                        )
                    }

                    val msgSnap = try {
                        firestore.collection("direct_chats").document(chat.id)
                            .collection("messages")
                            .orderBy("timestamp", Query.Direction.ASCENDING)
                            .get().await()
                    } catch (e: Exception) {
                        Log.w(TAG, "Error leyendo mensajes de direct_chats/${chat.id}: ${e.message}")
                        null
                    }

                    val localChatExisting = existingLocalChats.firstOrNull {
                        ChatRelayManager.canonicalizeOtherUid(it.otherUid) == canonicalOther && !it.isDeletedLocally
                    }
                    // Ignoramos el `clearedUntil` roto de la v1 de migración en Firestore; solo respetamos
                    // un vaciado local real y válido si no estamos forzando recuperación completa.
                    val localSafeCleared = if (forceFullRecovery) 0L else sanitizeClearedUntil(localChatExisting?.clearedUntil ?: 0L, now)

                    val msgList = messagesByOther.getOrPut(canonicalOther) { mutableListOf() }
                    var maxReadIncomingTs = 0L

                    msgSnap?.documents?.forEach { mDoc ->
                        val m = try {
                            mDoc.toObject(ChatMessage::class.java)?.copy(id = mDoc.id)
                        } catch (_: Exception) {
                            null
                        } ?: return@forEach

                        val mTs = ChatRelayManager.extractMillis(m.timestamp).takeIf { it > 0L } ?: lastTs
                        if (localSafeCleared > 0L && mTs <= localSafeCleared) return@forEach

                        val canonicalSender = ChatRelayManager.canonicalizeOtherUid(m.senderId)
                        if (canonicalSender != myUid && m.isRead && mTs > maxReadIncomingTs) {
                            maxReadIncomingTs = mTs
                        }

                        var localImgPath: String? = null
                        if (m.type == "IMAGE" && m.imageUrl.isNotBlank()) {
                            val existingFile = ChatMediaStorageHelper.getLocalMediaFile(appCtx, myUid, canonicalChatId, m.id)
                            if (existingFile.exists() && existingFile.length() > 0L) {
                                localImgPath = existingFile.absolutePath
                            } else {
                                val downloaded = ChatMediaStorageHelper.downloadRemoteImageToLocal(
                                    context = appCtx,
                                    ownerUid = myUid,
                                    chatId = canonicalChatId,
                                    messageId = m.id,
                                    remoteUrl = m.imageUrl
                                )
                                if (downloaded != null) {
                                    localImgPath = downloaded.absolutePath
                                    photosRestored++
                                }
                            }
                        }

                        val resolvedStatus = when {
                            canonicalSender == myUid && m.isRead -> "READ"
                            canonicalSender == myUid -> "DELIVERED"
                            m.isRead -> "READ"
                            else -> "DELIVERED"
                        }

                        msgList.add(
                            LocalChatMessageEntity(
                                ownerUid = myUid,
                                id = m.id,
                                chatId = canonicalChatId,
                                senderId = canonicalSender,
                                messageText = m.message,
                                messageType = m.type,
                                localMediaPath = localImgPath,
                                remoteMediaTempUrl = if (localImgPath == null) m.imageUrl.takeIf { it.isNotBlank() } else null,
                                remoteMediaStoragePath = null,
                                productId = m.productId,
                                productPhoto = m.productPhoto,
                                productPrice = m.productPrice,
                                productCategory = m.productCategory,
                                productStoreId = m.productStoreId,
                                productStoreName = m.productStoreName,
                                productStoreType = m.productStoreType,
                                linkedOrderId = m.linkedOrderId,
                                deliveryLat = m.deliveryLat,
                                deliveryLng = m.deliveryLng,
                                deliveryAddress = m.deliveryAddress,
                                deliveryStatus = resolvedStatus,
                                timestamp = mTs,
                                isDeletedLocally = false
                            )
                        )
                    }

                    if (maxReadIncomingTs > 0L) {
                        legacyImpliedReadByOther[canonicalOther] = maxOf(
                            legacyImpliedReadByOther[canonicalOther] ?: 0L,
                            maxReadIncomingTs
                        )
                    }

                    val rawName = chat.participantNames[rawOther]
                        ?: chat.participantNames[canonicalOther]
                        ?: ""
                    val rawPhoto = chat.participantPhotos[rawOther]
                        ?: chat.participantPhotos[canonicalOther]
                        ?: ""
                    val rawTitle = chat.participantTitles[rawOther]
                        ?: chat.participantTitles[canonicalOther]
                        ?: ""
                    val rawBizLogo = chat.participantBusinessLogos[rawOther]
                        ?: chat.participantBusinessLogos[canonicalOther]
                        ?: ""

                    metaCandidatesByOther.getOrPut(canonicalOther) { mutableListOf() }.add(
                        LocalChatEntity(
                            ownerUid = myUid,
                            chatId = canonicalChatId,
                            otherUid = canonicalOther,
                            otherName = UserDeduplicationHelper.cleanDisplayName(rawName),
                            otherPhotoUrl = rawPhoto,
                            otherTitle = rawTitle,
                            otherBizLogoUrl = rawBizLogo,
                            otherEmail = chat.participantEmails[rawOther] ?: chat.participantEmails[canonicalOther] ?: "",
                            otherPhone = chat.participantPhones[rawOther] ?: chat.participantPhones[canonicalOther] ?: "",
                            lastMessageText = chat.lastMessage,
                            lastMessageTime = lastTs,
                            requestStatus = chat.requestStatus,
                            requestedBy = chat.requestedBy,
                            updatedAt = now
                        )
                    )

                    val pct = 44 + (((index + 1).toFloat() / validDirectDocs.size.coerceAtLeast(1)) * 34f).toInt()
                    onProgress?.invoke(
                        SyncProgress(
                            percent = pct.coerceIn(45, 79),
                            stage = SyncStage.RECOVERING_CLOUD_CHATS,
                            nexiMessage = tr(com.gomezmart.app.R.string.c_recuperando_tus_chats_y_unificando_conve),
                            detailLabel = tr(com.gomezmart.app.R.string.c_procesando_conversacion_de, index + 1, validDirectDocs.size),
                            chatsFound = messagesByOther.count { it.value.isNotEmpty() },
                            messagesRecovered = messagesByOther.values.sumOf { it.size },
                            photosRestored = photosRestored
                        )
                    )
                }

                // ETAPA 5 (80 -> 90%): Drenar buzón pendiente `chat_inbox/{myUid}/pending` y Outbox
                onProgress?.invoke(
                    SyncProgress(
                        percent = 82,
                        stage = SyncStage.DRAINING_PENDING_INBOX,
                        nexiMessage = tr(com.gomezmart.app.R.string.c_revisando_si_tienes_mensajes_recien_lleg),
                        detailLabel = tr(com.gomezmart.app.R.string.c_descargando_mensajes_pendientes_del_buzo),
                        chatsFound = messagesByOther.count { it.value.isNotEmpty() },
                        messagesRecovered = messagesByOther.values.sumOf { it.size },
                        photosRestored = photosRestored
                    )
                )

                val pulledFromInbox = ChatRelayManager.pullPendingInboxNow(appCtx)
                if (pulledFromInbox > 0) {
                    // Incorporar mensajes recién llegados de `chat_inbox` al mapa en memoria
                    val freshMsgs = dao.getAllMessages(myUid)
                    val freshChats = dao.getAllChatsForOwner(myUid)
                    val freshOtherByChatId = freshChats.associate {
                        it.chatId to ChatRelayManager.canonicalizeOtherUid(it.otherUid)
                    }
                    for (c in freshChats) {
                        val other = ChatRelayManager.canonicalizeOtherUid(c.otherUid)
                        if (other.isNotBlank() && other != myUid && !c.isDeletedLocally) {
                            metaCandidatesByOther.getOrPut(other) { mutableListOf() }.add(c)
                        }
                    }
                    for (m in freshMsgs) {
                        if (m.isDeletedLocally) continue
                        val other = freshOtherByChatId[m.chatId] ?: extractOtherFromChatId(m.chatId, myUid)
                        if (other.isNotBlank() && other != myUid) {
                            messagesByOther.getOrPut(other) { mutableListOf() }.add(m)
                        }
                    }
                }
                ChatRelayManager.flushPendingOutbox(appCtx)

                // Chats borrados o vaciados por el usuario: no vuelven desde la copia ni desde Firestore
                // (aunque sea una recuperación completa). Si después llegaron mensajes nuevos, esos sí quedan.
                val tombstones = ChatDeletionTombstones.load(appCtx, myUid)
                if (tombstones.isNotEmpty()) {
                    val emptied = ChatDeletionTombstones.filterDeleted(messagesByOther, tombstones) { it.timestamp } +
                        tombstones.keys.filter { messagesByOther[it].isNullOrEmpty() }
                    emptied.forEach { other ->
                        messagesByOther.remove(other)
                        metaCandidatesByOther.remove(other)
                    }
                }

                // ETAPA 6 (90 -> 100%): Resolver perfiles canónicos (unificar negocio+dueño y cuentas fusionadas),
                // ordenar cronológicamente, calcular no leídos exactos y guardar atómicamente en ChatDatabase
                onProgress?.invoke(
                    SyncProgress(
                        percent = 91,
                        stage = SyncStage.CONSOLIDATING_AND_ORDERING,
                        nexiMessage = tr(com.gomezmart.app.R.string.c_ordenando_cada_mensaje_por_fecha_unifica),
                        detailLabel = tr(com.gomezmart.app.R.string.c_consolidando_y_verificando_orden_cronolo),
                        chatsFound = messagesByOther.count { it.value.isNotEmpty() },
                        messagesRecovered = messagesByOther.values.sumOf { it.size },
                        photosRestored = photosRestored
                    )
                )

                val allOtherUids = (messagesByOther.keys + metaCandidatesByOther.keys).distinct()
                val remoteProfiles = fetchRemoteProfiles(firestore, allOtherUids)

                // Si algún contacto tiene `mergedIntoUid`, unificarlo automáticamente con su cuenta destino
                val remappedMessagesByOther = mutableMapOf<String, MutableList<LocalChatMessageEntity>>()
                val remappedMetaByOther = mutableMapOf<String, MutableList<LocalChatEntity>>()
                val remappedLegacyRead = mutableMapOf<String, Long>()
                val remappedBackupRead = mutableMapOf<String, Long>()
                val remappedStatus = mutableMapOf<String, ChatStatusSnapshot>()
                var duplicatesUnified = 0

                for (otherUid in allOtherUids) {
                    val profile = remoteProfiles[otherUid]
                    val targetUid = profile?.mergedIntoUid?.takeIf {
                        it.isNotBlank() && it != myUid && profile.accountStatus == "MERGED"
                    }?.let { ChatRelayManager.canonicalizeOtherUid(it) } ?: otherUid

                    if (targetUid != otherUid) duplicatesUnified++

                    messagesByOther[otherUid]?.let { list ->
                        remappedMessagesByOther.getOrPut(targetUid) { mutableListOf() }.addAll(list)
                    }
                    metaCandidatesByOther[otherUid]?.let { list ->
                        remappedMetaByOther.getOrPut(targetUid) { mutableListOf() }.addAll(list)
                    }
                    legacyImpliedReadByOther[otherUid]?.let { ts ->
                        remappedLegacyRead[targetUid] = maxOf(remappedLegacyRead[targetUid] ?: 0L, ts)
                    }
                    backupLastReadByOther[otherUid]?.let { ts ->
                        remappedBackupRead[targetUid] = maxOf(remappedBackupRead[targetUid] ?: 0L, ts)
                    }
                    statusByOtherUid[otherUid]?.let { st ->
                        val prev = remappedStatus[targetUid]
                        remappedStatus[targetUid] = if (prev == null) st.copy(canonicalOtherUid = targetUid) else prev.copy(
                            myLastReadAt = maxOf(prev.myLastReadAt, st.myLastReadAt),
                            otherDeliveredAt = maxOf(prev.otherDeliveredAt, st.otherDeliveredAt),
                            otherReadAt = maxOf(prev.otherReadAt, st.otherReadAt),
                            otherDeletedAt = maxOf(prev.otherDeletedAt, st.otherDeletedAt),
                            requestStatus = prev.requestStatus.ifBlank { st.requestStatus },
                            requestedBy = prev.requestedBy.ifBlank { st.requestedBy }
                        )
                    }
                }

                val finalChats = mutableListOf<LocalChatEntity>()
                val finalMessages = mutableListOf<LocalChatMessageEntity>()

                for (canonicalOtherUid in (remappedMessagesByOther.keys + remappedMetaByOther.keys).distinct()) {
                    if (canonicalOtherUid.isBlank() || canonicalOtherUid == myUid) continue
                    val canonicalChatId = ChatRelayManager.buildDirectChatId(myUid, canonicalOtherUid)
                    val metaList = remappedMetaByOther[canonicalOtherUid].orEmpty()
                    val status = remappedStatus[canonicalOtherUid]
                    val profile = remoteProfiles[canonicalOtherUid]

                    val rawMsgs = remappedMessagesByOther[canonicalOtherUid].orEmpty()
                    val mergedMsgs = mergeAndDeduplicateMessages(canonicalChatId, myUid, rawMsgs).map { m ->
                        if (m.senderId == myUid && status != null) {
                            val updatedStatus = ChatRelayManager.resolveMonotonicStatus(
                                currentStatus = m.deliveryStatus,
                                messageTimestamp = m.timestamp,
                                otherDeliveredAt = status.otherDeliveredAt,
                                otherReadAt = status.otherReadAt
                            )
                            m.copy(deliveryStatus = updatedStatus)
                        } else {
                            m
                        }
                    }

                    val isIncomingPendingReq = (status?.requestStatus == "PENDING" ||
                        metaList.any { it.requestStatus == "PENDING" }) &&
                        (status?.requestedBy?.takeIf { it.isNotBlank() } ?: metaList.firstNotNullOfOrNull { it.requestedBy.takeIf(String::isNotBlank) } ?: "") != myUid

                    // Regla anti-fantasmas: si no hay NINGÚN mensaje y no es solicitud entrante pendiente, omitir
                    if (mergedMsgs.isEmpty() && !isIncomingPendingReq) {
                        continue
                    }

                    val localReadAt = metaList.maxOfOrNull { it.lastReadByMeAt } ?: 0L
                    val (effectiveReadAt, exactUnread) = computeEffectiveReadAndUnread(
                        myUid = myUid,
                        messages = mergedMsgs,
                        localLastReadByMeAt = localReadAt,
                        statusLastReadByMeAt = status?.myLastReadAt ?: 0L,
                        backupLastReadByMeAt = remappedBackupRead[canonicalOtherUid] ?: 0L,
                        legacyImpliedReadAt = remappedLegacyRead[canonicalOtherUid] ?: 0L
                    )

                    val baseMeta = if (metaList.isNotEmpty()) {
                        pickBestChatMetadata(metaList, canonicalChatId, canonicalOtherUid)
                    } else {
                        LocalChatEntity(ownerUid = myUid, chatId = canonicalChatId, otherUid = canonicalOtherUid)
                    }

                    // Priorizar el nombre real de la PERSONA (nunca reemplazarlo por el nombre del negocio)
                    val resolvedName = listOf(
                        profile?.name.orEmpty(),
                        status?.otherName.orEmpty(),
                        baseMeta.otherName
                    ).map { UserDeduplicationHelper.cleanDisplayName(it) }
                        .firstOrNull { candidate ->
                            candidate.isNotBlank() &&
                                !SessionManager.isPlaceholderName(candidate) &&
                                !candidate.equals("Chat", ignoreCase = true)
                        } ?: "Usuario"

                    val resolvedTitle = listOf(
                        profile?.title.orEmpty(),
                        status?.otherTitle.orEmpty(),
                        baseMeta.otherTitle
                    ).firstOrNull { it.isNotBlank() } ?: "Comprador"

                    val resolvedPhoto = listOf(
                        profile?.photoUrl.orEmpty(),
                        status?.otherPhoto.orEmpty(),
                        baseMeta.otherPhotoUrl
                    ).firstOrNull { it.isNotBlank() } ?: ""

                    val resolvedBizLogo = listOf(
                        profile?.bizLogoUrl.orEmpty(),
                        status?.otherBizLogo.orEmpty(),
                        baseMeta.otherBizLogoUrl
                    ).firstOrNull { it.isNotBlank() } ?: ""

                    val resolvedAccountStatus = when {
                        (status?.otherDeletedAt ?: 0L) > 0L -> "DELETED"
                        !profile?.accountStatus.isNullOrBlank() -> profile!!.accountStatus
                        else -> baseMeta.otherAccountStatus.ifBlank { "ACTIVE" }
                    }

                    val resolvedReqStatus = when {
                        status?.requestStatus == "ACCEPTED" || metaList.any { it.requestStatus == "ACCEPTED" } -> "ACCEPTED"
                        !status?.requestStatus.isNullOrBlank() -> status!!.requestStatus
                        else -> baseMeta.requestStatus.ifBlank { "ACCEPTED" }
                    }

                    val lastMsg = mergedMsgs.lastOrNull()
                    finalChats.add(
                        baseMeta.copy(
                            ownerUid = myUid,
                            chatId = canonicalChatId,
                            otherUid = canonicalOtherUid,
                            otherName = resolvedName,
                            otherPhotoUrl = resolvedPhoto,
                            otherTitle = resolvedTitle,
                            otherBizLogoUrl = resolvedBizLogo,
                            otherUsername = profile?.username?.ifBlank { baseMeta.otherUsername } ?: baseMeta.otherUsername,
                            otherAccountStatus = resolvedAccountStatus,
                            mergedIntoUid = profile?.mergedIntoUid ?: baseMeta.mergedIntoUid,
                            lastMessageText = lastMsg?.let { formatMessagePreview(it) } ?: baseMeta.lastMessageText,
                            lastMessageType = lastMsg?.messageType ?: "TEXT",
                            lastMessageSenderId = lastMsg?.senderId ?: baseMeta.lastMessageSenderId,
                            lastMessageStatus = lastMsg?.deliveryStatus ?: "DELIVERED",
                            lastMessageTime = lastMsg?.timestamp ?: baseMeta.lastMessageTime,
                            unreadCount = exactUnread,
                            isPinned = metaList.any { it.isPinned },
                            isMuted = metaList.isNotEmpty() && metaList.all { it.isMuted },
                            isDeletedLocally = false,
                            clearedUntil = 0L,
                            requestStatus = resolvedReqStatus,
                            requestedBy = status?.requestedBy?.ifBlank { baseMeta.requestedBy } ?: baseMeta.requestedBy,
                            lastReadByMeAt = effectiveReadAt,
                            lastSyncedAt = now,
                            updatedAt = now
                        )
                    )
                    finalMessages.addAll(mergedMsgs)
                }

                // Guardar todo atómicamente en ChatDatabase
                if (finalMessages.isNotEmpty()) {
                    dao.upsertMessages(finalMessages)
                }
                if (finalChats.isNotEmpty()) {
                    dao.upsertChats(finalChats)
                }

                // Purgar cualquier chat no-canónico o fantasma viejo que quedara en local
                duplicatesUnified += consolidateLocalDuplicateChats(appCtx, myUid)

                val finalTotalMessages = dao.getTotalMessagesCount(myUid)
                val finalTotalChats = dao.getAllActiveChats(myUid).count {
                    it.lastMessageText.isNotBlank() || it.unreadCount > 0 || it.requestStatus == "PENDING"
                }
                val newlyRecovered = (finalTotalMessages - initialLocalMessagesCount).coerceAtLeast(0)

                // Guardar timestamp de sincronización y agendar copia de seguridad automática de texto
                appCtx.getSharedPreferences(PREF_SYNC_META, Context.MODE_PRIVATE)
                    .edit()
                    .putLong("last_full_sync_at_$myUid", now)
                    .putBoolean("silent_auto_recovery_done_v2_$myUid", true)
                    .apply()

                if (finalTotalMessages > 0) {
                    ChatBackupWorker.enqueueDebouncedTextBackup(appCtx)
                }

                val completionBubble = when {
                    finalTotalChats == 0 ->
                        tr(com.gomezmart.app.R.string.c_revise_tu_nube_completa_y_no)
                    newlyRecovered > 0 && duplicatesUnified > 0 ->
                        tr(com.gomezmart.app.R.string.c_listo_recupere_mensajes_en_orden_exacto, newlyRecovered, finalTotalChats, duplicatesUnified)
                    newlyRecovered > 0 ->
                        tr(com.gomezmart.app.R.string.c_todo_listo_recupere_mensajes_en_conversa, newlyRecovered, finalTotalChats)
                    else ->
                        tr(com.gomezmart.app.R.string.c_tus_chats_mensajes_ya_estan_100, finalTotalChats, finalTotalMessages)
                }

                onProgress?.invoke(
                    SyncProgress(
                        percent = 100,
                        stage = SyncStage.DONE,
                        nexiMessage = completionBubble,
                        detailLabel = tr(com.gomezmart.app.R.string.c_sincronizacion_completada_al_100),
                        chatsFound = finalTotalChats,
                        messagesRecovered = finalTotalMessages,
                        photosRestored = photosRestored
                    )
                )

                SyncResult(
                    success = true,
                    chatsTotal = finalTotalChats,
                    messagesTotal = finalTotalMessages,
                    newMessagesRecovered = newlyRecovered,
                    photosRestored = photosRestored,
                    duplicatesUnified = duplicatesUnified
                )
            } catch (e: Exception) {
                Log.e(TAG, "Error en syncFromCloud: ${e.message}", e)
                onProgress?.invoke(
                    SyncProgress(
                        percent = 100,
                        stage = SyncStage.OFFLINE_OR_ERROR,
                        nexiMessage = tr(com.gomezmart.app.R.string.c_hubo_un_contratiempo_al_consultar_la, e.message ?: "error de red"),
                        detailLabel = tr(com.gomezmart.app.R.string.c_no_se_pudo_completar_la_sincronizacion)
                    )
                )
                SyncResult(
                    success = false,
                    chatsTotal = 0,
                    messagesTotal = 0,
                    newMessagesRecovered = 0,
                    photosRestored = 0,
                    duplicatesUnified = 0,
                    errorMessage = e.message ?: tr(com.gomezmart.app.R.string.c_error_al_sincronizar_con_la_nube)
                )
            }
        }
    }

    private fun extractOtherFromChatId(chatId: String, myUid: String): String {
        if (chatId.isBlank() || !chatId.contains("_")) return ""
        val parts = chatId.split("_").filter { it.isNotBlank() }
        val other = parts.firstOrNull { it != myUid } ?: return ""
        return ChatRelayManager.canonicalizeOtherUid(other)
    }

    private suspend fun fetchRemoteProfiles(
        firestore: FirebaseFirestore,
        uids: List<String>
    ): Map<String, RemoteProfileInfo> {
        val result = mutableMapOf<String, RemoteProfileInfo>()
        for (uid in uids.distinct()) {
            if (uid.isBlank() || uid == "SYSTEM_NOTIFICATIONS" || uid == "AI_ASSISTANT") continue
            try {
                val dirSnap: DocumentSnapshot = firestore.collection("user_directory").document(uid).get().await()
                if (dirSnap.exists()) {
                    result[uid] = RemoteProfileInfo(
                        uid = uid,
                        name = CanonicalUserIdentityResolver.resolveFromDirectoryDocument(dirSnap),
                        photoUrl = dirSnap.getString("photoUrl") ?: "",
                        title = dirSnap.getString("roleLabel") ?: dirSnap.getString("businessTitle") ?: "",
                        bizLogoUrl = dirSnap.getString("businessLogoUrl") ?: "",
                        username = dirSnap.getString("username")?.trim()?.lowercase()?.removePrefix("@").orEmpty(),
                        accountStatus = dirSnap.getString("accountStatus")?.uppercase()?.ifBlank { "ACTIVE" } ?: "ACTIVE",
                        mergedIntoUid = dirSnap.getString("mergedIntoUid").orEmpty()
                    )
                    continue
                }
                val userSnap: DocumentSnapshot = firestore.collection("users").document(uid).get().await()
                if (userSnap.exists()) {
                    result[uid] = RemoteProfileInfo(
                        uid = uid,
                        name = CanonicalUserIdentityResolver.resolveFromUserDocument(userSnap),
                        photoUrl = userSnap.getString("photoUrl")
                            ?: userSnap.getString("user_photo_url")
                            ?: userSnap.getString("profilePhoto")
                            ?: "",
                        title = userSnap.getString("roleLabel") ?: userSnap.getString("businessTitle") ?: "",
                        bizLogoUrl = userSnap.getString("businessLogoUrl") ?: userSnap.getString("logoUrl") ?: "",
                        username = userSnap.getString("username")?.trim()?.lowercase()?.removePrefix("@").orEmpty(),
                        accountStatus = userSnap.getString("accountStatus")?.uppercase()?.ifBlank { "ACTIVE" } ?: "ACTIVE",
                        mergedIntoUid = userSnap.getString("mergedIntoUid").orEmpty()
                    )
                }
            } catch (_: Exception) {}
        }
        return result
    }
}
