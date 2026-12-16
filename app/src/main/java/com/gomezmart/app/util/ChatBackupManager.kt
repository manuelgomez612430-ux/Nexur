package com.gomezmart.app.util

import android.content.Context
import android.util.Log
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.data.ChatDatabase
import com.gomezmart.app.data.LocalChatEntity
import com.gomezmart.app.data.LocalChatMessageEntity
import com.gomezmart.app.network.ChatBackupWorker
import com.gomezmart.app.network.SupabaseManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Gestor de Copia de Seguridad Opcional para Chats (estilo WhatsApp):
 * - Empaqueta chats y mensajes de Room en un único bundle comprimido (.json.gz) cifrado con AES-GCM.
 * - Opcionalmente respalda fotos locales en `chat_backups/{uid}/media/...`.
 * - Se integra por delta a la cuota compartida del plan del usuario:
 *   Gratis (15 MB), Profesional (250 MB) y Empresarial VIP (1.5 GB).
 */
object ChatBackupManager {

    private const val TAG = "ChatBackupManager"
    private const val BUCKET_USERS = com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET
    private const val PREFS_NAME = "ChatBackupPrefs"
    private val MAGIC_HEADER = byteArrayOf('G'.code.toByte(), 'M'.code.toByte(), 'B'.code.toByte(), '1'.code.toByte())
    private val MAGIC_HEADER_V2 = byteArrayOf('G'.code.toByte(), 'M'.code.toByte(), 'B'.code.toByte(), '2'.code.toByte())
    private const val HEADER_SIZE = 4
    private const val IV_SIZE = 12

    const val FREQ_MANUAL = "MANUAL"
    const val FREQ_DAILY = "DAILY"
    const val FREQ_WEEKLY = "WEEKLY"

    data class BackupEstimate(
        val chatsCount: Int,
        val messagesCount: Int,
        val mediaFilesCount: Int,
        val localTextBytes: Long,
        val localMediaBytes: Long,
        val compressedTextBytes: Long,
        val backedUpTotalBytes: Long,
        val previousCloudBackupBytes: Long,
        val deltaBytes: Long,
        val usedCloudBytes: Long,
        val limitCloudBytes: Long,
        val tier: String,
        val fitsInQuota: Boolean,
        val textOnlyFitsInQuota: Boolean
    )

    sealed class BackupOutcome {
        data class Success(
            val chatsCount: Int,
            val messagesCount: Int,
            val mediaCount: Int,
            val totalBackupBytes: Long,
            val updatedAt: Long
        ) : BackupOutcome()

        data class QuotaExceeded(
            val neededDeltaBytes: Long,
            val remainingBytes: Long,
            val limitBytes: Long,
            val textOnlyFits: Boolean,
            val textBundleBytes: Long
        ) : BackupOutcome()

        object NothingToBackup : BackupOutcome()
        data class Error(val message: String) : BackupOutcome()
    }

    sealed class RestoreOutcome {
        data class Success(val chatsCount: Int, val messagesCount: Int, val mediaCount: Int) : RestoreOutcome()
        object NoBackupFound : RestoreOutcome()
        data class Error(val message: String) : RestoreOutcome()
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun uidOrNull(): String? {
        val u = try { FirebaseAuth.getInstance().currentUser } catch (_: Exception) { null }
        if (u == null || u.isAnonymous) return null
        return u.uid
    }

    data class CloudBackupSnapshot(
        val chats: List<LocalChatEntity>,
        val messages: List<LocalChatMessageEntity>,
        val mediaPathByMsgId: Map<String, String>
    )

    fun isBackupEnabled(context: Context, uid: String): Boolean =
        prefs(context).getBoolean("enabled_$uid", true)

    fun getFrequency(context: Context, uid: String): String =
        prefs(context).getString("freq_$uid", FREQ_DAILY) ?: FREQ_DAILY

    fun isWifiOnly(context: Context, uid: String): Boolean =
        prefs(context).getBoolean("wifi_only_$uid", false)

    fun isIncludeMedia(context: Context, uid: String): Boolean =
        prefs(context).getBoolean("include_media_$uid", false)

    fun saveSettings(
        context: Context,
        uid: String,
        enabled: Boolean,
        frequency: String,
        wifiOnly: Boolean,
        includeMedia: Boolean
    ) {
        prefs(context).edit()
            .putBoolean("enabled_$uid", enabled)
            .putString("freq_$uid", frequency)
            .putBoolean("wifi_only_$uid", wifiOnly)
            .putBoolean("include_media_$uid", includeMedia)
            .apply()

        ChatBackupWorker.syncSchedule(context, enabled, frequency, wifiOnly)
    }

    private fun getBackedUpMediaIndex(context: Context, uid: String): MutableMap<String, Pair<String, Long>> {
        val raw = prefs(context).getString("media_index_$uid", null) ?: return mutableMapOf()
        val result = mutableMapOf<String, Pair<String, Long>>()
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val msgId = keys.next()
                val item = obj.optJSONObject(msgId) ?: continue
                val path = item.optString("path", "")
                val size = item.optLong("size", 0L)
                if (path.isNotBlank()) result[msgId] = path to size
            }
        } catch (_: Exception) {}
        return result
    }

    private fun saveBackedUpMediaIndex(
        context: Context,
        uid: String,
        index: Map<String, Pair<String, Long>>
    ) {
        val root = JSONObject()
        index.forEach { (msgId, pair) ->
            root.put(msgId, JSONObject().apply {
                put("path", pair.first)
                put("size", pair.second)
            })
        }
        prefs(context).edit().putString("media_index_$uid", root.toString()).apply()
    }

    private fun isOwnedBackupPath(uid: String, path: String): Boolean {
        val clean = path.trim()
        return clean.startsWith("chat_backups/$uid/") &&
            !clean.contains("..") &&
            !clean.contains("\\") &&
            !clean.contains("%2e", ignoreCase = true)
    }

    private fun textBundlePath(uid: String) = "chat_backups/$uid/chats_text.json.gz"

    private fun mediaItemPath(uid: String, chatId: String, msgId: String): String {
        val safeChat = chatId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val safeMsg = msgId.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        // ".enc": foto cifrada (AES-GCM, secreto v2). El cambio de nombre hace que las fotos que
        // se subieron sin cifrar se vuelvan a subir cifradas y las viejas se borren como huérfanas.
        return "chat_backups/$uid/media/${safeChat}_$safeMsg.webp.enc"
    }

    suspend fun syncRemoteBackupMetadata(context: Context) = withContext(Dispatchers.IO) {
        val uid = uidOrNull() ?: return@withContext
        try {
            val snap = FirebaseFirestore.getInstance().collection("users").document(uid).get().await()
            if (snap.exists()) {
                BillingManager.syncFromUserDocument(context, snap)
                val cloudBytes = snap.getLong("cloud_storage_commercial_bytes") ?: 0L
                val backupBytes = snap.getLong("chat_backup_bytes") ?: 0L
                val backupUpdatedAt = snap.getLong("chat_backup_updated_at") ?: 0L
                val includesMedia = snap.getBoolean("chat_backup_includes_media") ?: false
                val chatsCount = (snap.getLong("chat_backup_chats_count") ?: 0L).toInt()
                val msgsCount = (snap.getLong("chat_backup_messages_count") ?: 0L).toInt()

                context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE).edit()
                    .putLong("cloud_storage_commercial_bytes", cloudBytes)
                    .putLong("chat_backup_bytes", backupBytes)
                    .putLong("chat_backup_updated_at", backupUpdatedAt)
                    .putBoolean("chat_backup_includes_media", includesMedia)
                    .putInt("chat_backup_chats_count", chatsCount)
                    .putInt("chat_backup_messages_count", msgsCount)
                    .apply()
            }
        } catch (_: Exception) {}
    }

    suspend fun estimateBackup(
        context: Context,
        includeMediaOverride: Boolean? = null
    ): BackupEstimate = withContext(Dispatchers.IO) {
        val uid = uidOrNull() ?: ""
        syncRemoteBackupMetadata(context)

        val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val tier = BillingManager.getActiveTier(context)
        val limitBytes = BillingManager.getCloudLimitBytes(tier)
        val usedCloudBytes = appPrefs.getLong("cloud_storage_commercial_bytes", 0L).coerceAtLeast(0L)
        val prevBackupBytes = appPrefs.getLong("chat_backup_bytes", 0L).coerceAtLeast(0L)

        if (uid.isBlank()) {
            return@withContext BackupEstimate(
                0, 0, 0, 0L, 0L, 0L, 0L, prevBackupBytes, 0L,
                usedCloudBytes, limitBytes, tier, fitsInQuota = true, textOnlyFitsInQuota = true
            )
        }

        val dao = ChatDatabase.getInstance(context).chatDao()
        val chats = dao.getAllActiveChats(uid)
        val messages = dao.getAllMessages(uid)

        val mediaFiles = messages.mapNotNull { msg ->
            val p = msg.localMediaPath
            if (!p.isNullOrBlank()) File(p).takeIf { it.exists() && it.length() > 0L } else null
        }
        val localMediaBytes = mediaFiles.sumOf { it.length() }

        val includeMedia = includeMediaOverride ?: isIncludeMedia(context, uid)
        val manifest = if (includeMedia) {
            messages.mapNotNull { msg ->
                val p = msg.localMediaPath
                val f = if (!p.isNullOrBlank()) File(p).takeIf { it.exists() && it.length() > 0L } else null
                if (f != null) Triple(msg.id, mediaItemPath(uid, msg.chatId, msg.id), f.length()) else null
            }
        } else emptyList()

        val rawJsonBytes = buildBackupJson(uid, chats, messages, manifest).toByteArray(Charsets.UTF_8)
        val compressedTextBytes = encryptAndCompress(uid, rawJsonBytes).size.toLong()

        val totalMediaBackupBytes = if (includeMedia) localMediaBytes else 0L
        val targetBackupBytes = if (chats.isEmpty() && messages.isEmpty()) 0L else (compressedTextBytes + totalMediaBackupBytes)

        val deltaTotal = targetBackupBytes - prevBackupBytes
        val deltaTextOnly = compressedTextBytes - prevBackupBytes

        BackupEstimate(
            chatsCount = chats.size,
            messagesCount = messages.size,
            mediaFilesCount = mediaFiles.size,
            localTextBytes = rawJsonBytes.size.toLong(),
            localMediaBytes = localMediaBytes,
            compressedTextBytes = compressedTextBytes,
            backedUpTotalBytes = targetBackupBytes,
            previousCloudBackupBytes = prevBackupBytes,
            deltaBytes = deltaTotal,
            usedCloudBytes = usedCloudBytes,
            limitCloudBytes = limitBytes,
            tier = tier,
            fitsInQuota = (usedCloudBytes + deltaTotal.coerceAtLeast(0L)) <= limitBytes,
            textOnlyFitsInQuota = (usedCloudBytes + deltaTextOnly.coerceAtLeast(0L)) <= limitBytes
        )
    }

    suspend fun performBackup(
        context: Context,
        forceTextOnly: Boolean = false,
        onProgress: ((String) -> Unit)? = null
    ): BackupOutcome = withContext(Dispatchers.IO) {
        val uid = uidOrNull() ?: return@withContext BackupOutcome.Error(tr(com.gomezmart.app.R.string.c_inicia_sesion_para_respaldar_en_la))
        syncRemoteBackupMetadata(context)

        val dao = ChatDatabase.getInstance(context).chatDao()
        val chats = dao.getAllActiveChats(uid)
        val messages = dao.getAllMessages(uid)
        if (chats.isEmpty() && messages.isEmpty()) {
            return@withContext BackupOutcome.NothingToBackup
        }

        val includeMedia = !forceTextOnly && isIncludeMedia(context, uid)
        val appPrefs = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val tier = BillingManager.getActiveTier(context)
        val limitBytes = BillingManager.getCloudLimitBytes(tier)
        val usedCloudBytes = appPrefs.getLong("cloud_storage_commercial_bytes", 0L).coerceAtLeast(0L)
        val prevBackupBytes = appPrefs.getLong("chat_backup_bytes", 0L).coerceAtLeast(0L)

        val prevMediaIndex = getBackedUpMediaIndex(context, uid)
        val desiredMediaEntries = if (includeMedia) {
            messages.mapNotNull { msg ->
                val p = msg.localMediaPath
                val f = if (!p.isNullOrBlank()) File(p).takeIf { it.exists() && it.length() > 0L } else null
                if (f != null) Triple(msg, mediaItemPath(uid, msg.chatId, msg.id), f) else null
            }
        } else {
            emptyList()
        }

        val manifestForBundle = desiredMediaEntries.map { (msg, path, file) ->
            Triple(msg.id, path, file.length())
        }
        val rawJsonBytes = buildBackupJson(uid, chats, messages, manifestForBundle).toByteArray(Charsets.UTF_8)
        val backupSecret = ChatBackupKeyStore.getOrCreate(uid)
            ?: return@withContext BackupOutcome.Error(tr(com.gomezmart.app.R.string.c_no_se_pudo_preparar_el_cifrado))
        val textBundleBytes = encryptAndCompress(uid, rawJsonBytes, backupSecret)
        val newMediaBytes = desiredMediaEntries.sumOf { it.third.length() }
        val newTotalBytes = textBundleBytes.size.toLong() + newMediaBytes
        val deltaBytes = newTotalBytes - prevBackupBytes

        if ((usedCloudBytes + deltaBytes.coerceAtLeast(0L)) > limitBytes) {
            val remaining = (limitBytes - usedCloudBytes).coerceAtLeast(0L)
            val textOnlyDelta = (textBundleBytes.size.toLong() - prevBackupBytes).coerceAtLeast(0L)
            val textOnlyFits = (usedCloudBytes + textOnlyDelta) <= limitBytes
            return@withContext BackupOutcome.QuotaExceeded(
                neededDeltaBytes = deltaBytes.coerceAtLeast(0L),
                remainingBytes = remaining,
                limitBytes = limitBytes,
                textOnlyFits = textOnlyFits,
                textBundleBytes = textBundleBytes.size.toLong()
            )
        }

        try {
            onProgress?.invoke(tr(com.gomezmart.app.R.string.c_comprimiendo_y_cifrando_mensajes))
            val uploadedBundleUrl = SupabaseManager.uploadBackupBytes(
                BUCKET_USERS,
                textBundlePath(uid),
                textBundleBytes
            )
            if (uploadedBundleUrl == null) {
                return@withContext BackupOutcome.Error(tr(com.gomezmart.app.R.string.c_no_se_pudo_subir_el_respaldo))
            }

            // Subir solo fotos nuevas no respaldadas todavía
            val nextMediaIndex = mutableMapOf<String, Pair<String, Long>>()
            val toUpload = desiredMediaEntries.filter { (msg, path, file) ->
                val prev = prevMediaIndex[msg.id]
                prev == null || prev.first != path || prev.second != file.length()
            }

            toUpload.forEachIndexed { idx, (msg, path, file) ->
                onProgress?.invoke("Subiendo fotos (${idx + 1}/${toUpload.size})...")
                val bytes = encryptMedia(uid, file.readBytes(), backupSecret)
                val res = SupabaseManager.uploadBackupBytes(BUCKET_USERS, path, bytes)
                if (res != null) {
                    nextMediaIndex[msg.id] = path to file.length()
                }
            }

            // Preservar las que ya existían y siguen activas
            desiredMediaEntries.forEach { (msg, path, file) ->
                if (!nextMediaIndex.containsKey(msg.id) && prevMediaIndex.containsKey(msg.id)) {
                    nextMediaIndex[msg.id] = path to file.length()
                }
            }

            // Eliminar de Supabase fotos que ya no están en el respaldo (ej: si se desactivó multimedia o se borró chat)
            val desiredIds = desiredMediaEntries.map { it.first.id }.toSet()
            val orphanedPaths = prevMediaIndex
                .filterKeys { !desiredIds.contains(it) }
                .values.map { it.first }
            if (orphanedPaths.isNotEmpty()) {
                onProgress?.invoke("Liberando espacio antiguo...")
                SupabaseManager.deleteFiles(BUCKET_USERS, orphanedPaths)
            }

            saveBackedUpMediaIndex(context, uid, nextMediaIndex)
            val actualMediaBytes = nextMediaIndex.values.sumOf { it.second }
            val actualTotalBytes = textBundleBytes.size.toLong() + actualMediaBytes
            val now = System.currentTimeMillis()

            SupabaseManager.recordChatBackupQuotaDelta(
                context = context,
                newBackupCommercialBytes = actualTotalBytes,
                newBackupRealBytes = actualTotalBytes,
                includesMedia = includeMedia && nextMediaIndex.isNotEmpty(),
                chatsCount = chats.size,
                messagesCount = messages.size,
                updatedAt = now
            )

            BackupOutcome.Success(
                chatsCount = chats.size,
                messagesCount = messages.size,
                mediaCount = nextMediaIndex.size,
                totalBackupBytes = actualTotalBytes,
                updatedAt = now
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error ejecutando respaldo: ${e.message}")
            BackupOutcome.Error(e.message ?: tr(com.gomezmart.app.R.string.c_error_desconocido_al_respaldar))
        }
    }

    /**
     * Descarga y descifra el snapshot de la copia de seguridad en la nube SIN escribir todavía en Room,
     * permitiendo a `ChatCloudRecoveryManager` combinarlo de forma atómica con Firestore y Room local.
     */
    suspend fun readCloudBackupSnapshot(
        context: Context,
        downloadMedia: Boolean = true,
        onProgress: ((String) -> Unit)? = null
    ): CloudBackupSnapshot? = withContext(Dispatchers.IO) {
        val uid = uidOrNull() ?: return@withContext null
        try {
            val encrypted = SupabaseManager.downloadBackupBytes(BUCKET_USERS, textBundlePath(uid))
                ?: return@withContext null

            onProgress?.invoke(tr(com.gomezmart.app.R.string.c_descifrando_copia_de_seguridad))
            val mediaSecret = ChatBackupKeyStore.getExisting(uid)
            val jsonBytes = decryptAndDecompress(uid, encrypted, mediaSecret)
            val root = JSONObject(String(jsonBytes, Charsets.UTF_8))

            val chatsJson = root.optJSONArray("chats") ?: JSONArray()
            val messagesJson = root.optJSONArray("messages") ?: JSONArray()
            val mediaJson = root.optJSONArray("backedUpMedia") ?: JSONArray()

            val mediaPathMap = mutableMapOf<String, String>()
            for (i in 0 until mediaJson.length()) {
                val mObj = mediaJson.optJSONObject(i) ?: continue
                val msgId = mObj.optString("msgId", "")
                val remotePath = mObj.optString("remotePath", "")
                if (msgId.isNotBlank() && remotePath.isNotBlank()) {
                    mediaPathMap[msgId] = remotePath
                }
            }

            // Chats que el usuario borró o vació: lo anterior a ese momento no se restaura (ni sus fotos)
            val tombstones = ChatDeletionTombstones.load(context, uid)
            val untilByChatId = mutableMapOf<String, Long>()

            val restoredChats = mutableListOf<LocalChatEntity>()
            val rawToCanonicalChatId = mutableMapOf<String, String>()
            for (i in 0 until chatsJson.length()) {
                val c = chatsJson.optJSONObject(i) ?: continue
                val rawOtherUid = c.optString("otherUid")
                val canonicalOtherUid = ChatRelayManager.canonicalizeOtherUid(rawOtherUid)
                val rawChatId = c.optString("chatId")
                val canonicalChatId = if (canonicalOtherUid.isNotBlank()) {
                    ChatRelayManager.buildDirectChatId(uid, canonicalOtherUid)
                } else {
                    rawChatId
                }
                if (rawChatId.isNotBlank()) {
                    rawToCanonicalChatId[rawChatId] = canonicalChatId
                }
                val deletedUntil = tombstones[canonicalOtherUid] ?: 0L
                if (deletedUntil > 0L) {
                    untilByChatId[canonicalChatId] = deletedUntil
                    if (rawChatId.isNotBlank()) untilByChatId[rawChatId] = deletedUntil
                    if (c.optLong("lastMessageTime", 0L) <= deletedUntil) continue
                }
                restoredChats.add(
                    LocalChatEntity(
                        ownerUid = uid,
                        chatId = canonicalChatId,
                        otherUid = canonicalOtherUid,
                        otherName = c.optString("otherName"),
                        otherPhotoUrl = c.optString("otherPhotoUrl"),
                        otherTitle = c.optString("otherTitle"),
                        otherBizLogoUrl = c.optString("otherBizLogoUrl"),
                        otherEmail = c.optString("otherEmail"),
                        otherPhone = c.optString("otherPhone"),
                        otherUsername = c.optString("otherUsername", ""),
                        otherAccountStatus = c.optString("otherAccountStatus", "ACTIVE").ifBlank { "ACTIVE" },
                        mergedIntoUid = c.optString("mergedIntoUid", ""),
                        lastMessageText = c.optString("lastMessageText"),
                        lastMessageType = c.optString("lastMessageType", "TEXT"),
                        lastMessageSenderId = c.optString("lastMessageSenderId"),
                        lastMessageStatus = c.optString("lastMessageStatus", "DELIVERED"),
                        lastMessageTime = c.optLong("lastMessageTime", 0L),
                        unreadCount = c.optInt("unreadCount", 0),
                        isPinned = c.optBoolean("isPinned", false),
                        isMuted = c.optBoolean("isMuted", false),
                        isDeletedLocally = false,
                        clearedUntil = c.optLong("clearedUntil", 0L),
                        requestStatus = c.optString("requestStatus", "ACCEPTED"),
                        requestedBy = c.optString("requestedBy", ""),
                        lastReadByMeAt = c.optLong("lastReadByMeAt", 0L),
                        lastSyncedAt = System.currentTimeMillis(),
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }

            val restoredMsgs = mutableListOf<LocalChatMessageEntity>()
            val restoredMediaIndex = mutableMapOf<String, Pair<String, Long>>()
            var restoredMediaCount = 0

            for (i in 0 until messagesJson.length()) {
                val m = messagesJson.optJSONObject(i) ?: continue
                val msgId = m.optString("id")
                val rawChatId = m.optString("chatId")
                val canonicalChatId = rawToCanonicalChatId[rawChatId] ?: rawChatId
                val msgType = m.optString("messageType", "TEXT")
                val deletedUntil = untilByChatId[canonicalChatId] ?: untilByChatId[rawChatId] ?: 0L
                if (deletedUntil > 0L && m.optLong("timestamp", 0L) <= deletedUntil) continue

                var localPath: String? = null
                val remoteMediaPath = mediaPathMap[msgId]
                if (downloadMedia && msgType == "IMAGE" && !remoteMediaPath.isNullOrBlank()) {
                    val dest = ChatMediaStorageHelper.getLocalMediaFile(context, uid, canonicalChatId, msgId)
                    if (dest.exists() && dest.length() > 0L) {
                        localPath = dest.absolutePath
                        restoredMediaIndex[msgId] = remoteMediaPath to dest.length()
                    } else {
                        onProgress?.invoke("Restaurando fotos (${restoredMediaCount + 1}/${mediaPathMap.size})...")
                        val downloaded = SupabaseManager.downloadBackupBytes(BUCKET_USERS, remoteMediaPath)
                        // Fotos cifradas (v2) o antiguas sin cifrar.
                        val bytes = downloaded?.let {
                            runCatching { decryptMedia(uid, it, mediaSecret) }
                                .onFailure { e -> Log.w(TAG, "No se pudo descifrar la foto $msgId: ${e.message}") }
                                .getOrNull()
                        }
                        if (bytes != null && bytes.isNotEmpty()) {
                            FileOutputStream(dest).use { it.write(bytes) }
                            localPath = dest.absolutePath
                            restoredMediaCount++
                            restoredMediaIndex[msgId] = remoteMediaPath to bytes.size.toLong()
                        }
                    }
                }

                restoredMsgs.add(
                    LocalChatMessageEntity(
                        ownerUid = uid,
                        id = msgId,
                        chatId = canonicalChatId,
                        senderId = ChatRelayManager.canonicalizeOtherUid(m.optString("senderId")),
                        messageText = m.optString("messageText"),
                        messageType = msgType,
                        localMediaPath = localPath,
                        remoteMediaTempUrl = null,
                        remoteMediaStoragePath = null,
                        productId = m.optString("productId"),
                        productPhoto = m.optString("productPhoto"),
                        productPrice = m.optDouble("productPrice", 0.0),
                        productCategory = m.optString("productCategory"),
                        productStoreId = m.optString("productStoreId"),
                        productStoreName = m.optString("productStoreName"),
                        productStoreType = m.optString("productStoreType", "PRODUCTS"),
                        linkedOrderId = m.optString("linkedOrderId"),
                        deliveryLat = m.optDouble("deliveryLat", 0.0),
                        deliveryLng = m.optDouble("deliveryLng", 0.0),
                        deliveryAddress = m.optString("deliveryAddress"),
                        deliveryStatus = m.optString("deliveryStatus", "DELIVERED"),
                        timestamp = m.optLong("timestamp", 0L),
                        isDeletedLocally = false,
                        replyToMessageId = m.optString("replyToMessageId", ""),
                        replyToSenderId = m.optString("replyToSenderId", ""),
                        replyToSenderName = m.optString("replyToSenderName", ""),
                        replyToMessageText = m.optString("replyToMessageText", ""),
                        replyToMessageType = m.optString("replyToMessageType", ""),
                        isForwarded = m.optBoolean("isForwarded", false),
                        isEdited = m.optBoolean("isEdited", false),
                        editedAt = m.optLong("editedAt", 0L),
                        reactionsJson = m.optString("reactionsJson", "")
                    )
                )
            }

            if (restoredMediaIndex.isNotEmpty()) {
                saveBackedUpMediaIndex(context, uid, restoredMediaIndex)
            }
            CloudBackupSnapshot(restoredChats, restoredMsgs, mediaPathMap)
        } catch (e: Exception) {
            Log.w(TAG, "Error leyendo snapshot de respaldo en la nube: ${e.message}")
            null
        }
    }

    suspend fun restoreFromCloud(
        context: Context,
        onProgress: ((String) -> Unit)? = null
    ): RestoreOutcome = withContext(Dispatchers.IO) {
        val uid = uidOrNull() ?: return@withContext RestoreOutcome.Error(tr(com.gomezmart.app.R.string.c_inicia_sesion_para_restaurar))
        try {
            onProgress?.invoke(tr(com.gomezmart.app.R.string.c_descargando_copia_de_seguridad))
            val snapshot = readCloudBackupSnapshot(context, downloadMedia = true, onProgress = onProgress)
                ?: return@withContext RestoreOutcome.NoBackupFound

            val dao = ChatDatabase.getInstance(context).chatDao()
            if (snapshot.messages.isNotEmpty()) dao.upsertMessages(snapshot.messages)
            if (snapshot.chats.isNotEmpty()) {
                val mergedChats = snapshot.chats.map { incoming ->
                    val existing = dao.getChat(uid, incoming.chatId)
                    val mergedReadAt = maxOf(existing?.lastReadByMeAt ?: 0L, incoming.lastReadByMeAt)
                    incoming.copy(
                        lastReadByMeAt = mergedReadAt,
                        isPinned = existing?.isPinned ?: incoming.isPinned,
                        isMuted = existing?.isMuted ?: incoming.isMuted
                    )
                }
                dao.upsertChats(mergedChats)
            }
            ChatCloudRecoveryManager.consolidateLocalDuplicateChats(context, uid)

            val restoredMediaCount = snapshot.messages.count { !it.localMediaPath.isNullOrBlank() }
            RestoreOutcome.Success(
                chatsCount = snapshot.chats.size,
                messagesCount = snapshot.messages.size,
                mediaCount = restoredMediaCount
            )
        } catch (e: Exception) {
            Log.e(TAG, "Error restaurando respaldo: ${e.message}")
            RestoreOutcome.Error(e.message ?: tr(com.gomezmart.app.R.string.c_no_se_pudo_restaurar_la_copia))
        }
    }

    /**
     * Quita un chat borrado de la copia de seguridad personal en la nube: borra sus fotos respaldadas y,
     * si existe una copia, la vuelve a subir ya sin ese chat. Devuelve true si la copia quedó actualizada
     * (o si no había copia que actualizar).
     */
    suspend fun purgeChatFromCloudBackup(context: Context, chatId: String): Boolean = withContext(Dispatchers.IO) {
        val uid = uidOrNull() ?: return@withContext false
        try {
            val safeChat = chatId.replace(Regex("[^a-zA-Z0-9._-]"), "_") // mismo formato que mediaItemPath
            val index = getBackedUpMediaIndex(context, uid)
            val chatMedia = index.filterValues { (remotePath, _) -> remotePath.substringAfterLast('/').startsWith("${safeChat}_") }
            if (chatMedia.isNotEmpty()) {
                val safePaths = chatMedia.values.map { it.first }.filter { isOwnedBackupPath(uid, it) }
                if (safePaths.isNotEmpty()) {
                    SupabaseManager.deleteFiles(BUCKET_USERS, safePaths)
                }
                saveBackedUpMediaIndex(context, uid, index - chatMedia.keys)
            }
            syncRemoteBackupMetadata(context)
            val hasCloudCopy = context.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                .getLong("chat_backup_bytes", 0L) > 0L
            if (!hasCloudCopy) return@withContext true
            when (performBackup(context, forceTextOnly = !isIncludeMedia(context, uid))) {
                is BackupOutcome.Success, is BackupOutcome.NothingToBackup -> true
                else -> false
            }
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo quitar el chat de la copia en la nube: ${e.message}")
            false
        }
    }

    suspend fun deleteCloudBackup(context: Context): Boolean = withContext(Dispatchers.IO) {
        val uid = uidOrNull() ?: return@withContext false
        try {
            val paths = mutableListOf(textBundlePath(uid))
            val mediaIndex = getBackedUpMediaIndex(context, uid)
            paths.addAll(mediaIndex.values.map { it.first })

            // También intentar leer el manifiesto remoto por si se respaldó desde otro dispositivo
            try {
                val remoteEncrypted = SupabaseManager.downloadBackupBytes(BUCKET_USERS, textBundlePath(uid))
                if (remoteEncrypted != null) {
                    val jsonBytes = decryptAndDecompress(uid, remoteEncrypted, ChatBackupKeyStore.getExisting(uid))
                    val root = JSONObject(String(jsonBytes, Charsets.UTF_8))
                    val mediaArr = root.optJSONArray("backedUpMedia") ?: JSONArray()
                    for (i in 0 until mediaArr.length()) {
                        val p = mediaArr.optJSONObject(i)?.optString("remotePath", "") ?: ""
                        if (isOwnedBackupPath(uid, p)) paths.add(p)
                    }
                }
            } catch (_: Exception) {}

            val safeDeletePaths = paths.distinct().filter { isOwnedBackupPath(uid, it) }
            SupabaseManager.deleteFiles(BUCKET_USERS, safeDeletePaths)
            saveBackedUpMediaIndex(context, uid, emptyMap())
            SupabaseManager.recordChatBackupQuotaDelta(
                context = context,
                newBackupCommercialBytes = 0L,
                newBackupRealBytes = 0L,
                includesMedia = false,
                chatsCount = 0,
                messagesCount = 0,
                updatedAt = 0L
            )
            true
        } catch (e: Exception) {
            Log.e(TAG, "Error eliminando copia de seguridad en la nube: ${e.message}")
            false
        }
    }

    /**
     * Detecta al iniciar sesión en un teléfono nuevo/limpio si existe una copia de seguridad en la nube
     * y ofrece restaurarla automáticamente (una sola vez por sesión).
     */
    fun checkAndOfferRestoreIfNeeded(activity: FragmentActivity, onRestored: (() -> Unit)? = null) {
        val uid = uidOrNull() ?: return
        val sessionFlag = "restore_prompted_$uid"
        val appPrefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        if (appPrefs.getBoolean(sessionFlag, false)) return

        activity.lifecycleScope.launch(Dispatchers.IO) {
            try {
                val localCount = ChatDatabase.getInstance(activity).chatDao().getChatsCount(uid)
                if (localCount > 0) return@launch

                syncRemoteBackupMetadata(activity)
                val backupBytes = appPrefs.getLong("chat_backup_bytes", 0L)
                val backupUpdatedAt = appPrefs.getLong("chat_backup_updated_at", 0L)
                val chatsCount = appPrefs.getInt("chat_backup_chats_count", 0)
                if (backupBytes <= 0L || backupUpdatedAt <= 0L) return@launch

                appPrefs.edit().putBoolean(sessionFlag, true).apply()
                val dateLabel = SimpleDateFormat("d MMM yyyy, h:mm a", Locale("es", "PE")).format(Date(backupUpdatedAt))
                val sizeLabel = ChatMediaStorageHelper.formatSize(backupBytes)

                withContext(Dispatchers.Main) {
                    if (activity.isFinishing || activity.isDestroyed) return@withContext
                    AlertDialog.Builder(activity)
                        .setTitle(tr(com.gomezmart.app.R.string.c_copia_de_seguridad_encontrada))
                        .setMessage(
                            tr(com.gomezmart.app.R.string.c_encontramos_un_respaldo_de_tus_chats, dateLabel) +
                            tr(com.gomezmart.app.R.string.c_conversaciones_deseas_restaurar_tus_mens, chatsCount, sizeLabel)
                        )
                        .setPositiveButton(tr(com.gomezmart.app.R.string.c_restaurar_ahora)) { _, _ ->
                            val loading = AlertDialog.Builder(activity)
                                .setTitle(tr(com.gomezmart.app.R.string.c_restaurando_chats))
                                .setMessage(tr(com.gomezmart.app.R.string.c_descargando_copia_de_seguridad))
                                .setCancelable(false)
                                .show()
                            activity.lifecycleScope.launch {
                                val res = restoreFromCloud(activity)
                                loading.dismiss()
                                when (res) {
                                    is RestoreOutcome.Success -> {
                                        android.widget.Toast.makeText(
                                            activity,
                                            tr(com.gomezmart.app.R.string.c_restaurados_chats_y_mensajes, res.chatsCount, res.messagesCount),
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                        onRestored?.invoke()
                                    }
                                    is RestoreOutcome.NoBackupFound -> {
                                        android.widget.Toast.makeText(activity, tr(com.gomezmart.app.R.string.c_no_se_encontro_el_archivo_de), android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                    is RestoreOutcome.Error -> {
                                        android.widget.Toast.makeText(activity, tr(com.gomezmart.app.R.string.c_error, res.message), android.widget.Toast.LENGTH_SHORT).show()
                                    }
                                }
                            }
                        }
                        .setNegativeButton(tr(com.gomezmart.app.R.string.c_mas_tarde), null)
                        .show()
                }
            } catch (_: Exception) {}
        }
    }

    private fun buildBackupJson(
        uid: String,
        chats: List<LocalChatEntity>,
        messages: List<LocalChatMessageEntity>,
        mediaManifest: List<Triple<String, String, Long>>
    ): String {
        val root = JSONObject()
        root.put("version", 2)
        root.put("uid", uid)
        root.put("createdAt", System.currentTimeMillis())

        val chatsArr = JSONArray()
        chats.forEach { c ->
            chatsArr.put(JSONObject().apply {
                put("chatId", c.chatId)
                put("otherUid", c.otherUid)
                put("otherName", c.otherName)
                put("otherPhotoUrl", c.otherPhotoUrl)
                put("otherTitle", c.otherTitle)
                put("otherBizLogoUrl", c.otherBizLogoUrl)
                put("otherEmail", c.otherEmail)
                put("otherPhone", c.otherPhone)
                put("otherUsername", c.otherUsername)
                put("otherAccountStatus", c.otherAccountStatus)
                put("mergedIntoUid", c.mergedIntoUid)
                put("lastMessageText", c.lastMessageText)
                put("lastMessageType", c.lastMessageType)
                put("lastMessageSenderId", c.lastMessageSenderId)
                put("lastMessageStatus", c.lastMessageStatus)
                put("lastMessageTime", c.lastMessageTime)
                put("unreadCount", c.unreadCount)
                put("isPinned", c.isPinned)
                put("isMuted", c.isMuted)
                put("clearedUntil", c.clearedUntil)
                put("requestStatus", c.requestStatus)
                put("requestedBy", c.requestedBy)
                put("lastReadByMeAt", c.lastReadByMeAt)
            })
        }
        root.put("chats", chatsArr)

        val msgsArr = JSONArray()
        messages.forEach { m ->
            msgsArr.put(JSONObject().apply {
                put("id", m.id)
                put("chatId", m.chatId)
                put("senderId", m.senderId)
                put("messageText", m.messageText)
                put("messageType", m.messageType)
                put("productId", m.productId)
                put("productPhoto", m.productPhoto)
                put("productPrice", m.productPrice)
                put("productCategory", m.productCategory)
                put("productStoreId", m.productStoreId)
                put("productStoreName", m.productStoreName)
                put("productStoreType", m.productStoreType)
                put("linkedOrderId", m.linkedOrderId)
                put("deliveryLat", m.deliveryLat)
                put("deliveryLng", m.deliveryLng)
                put("deliveryAddress", m.deliveryAddress)
                put("deliveryStatus", m.deliveryStatus)
                put("timestamp", m.timestamp)
                if (m.replyToMessageId.isNotEmpty()) {
                    put("replyToMessageId", m.replyToMessageId)
                    put("replyToSenderId", m.replyToSenderId)
                    put("replyToSenderName", m.replyToSenderName)
                    put("replyToMessageText", m.replyToMessageText)
                    put("replyToMessageType", m.replyToMessageType)
                }
                if (m.isForwarded) put("isForwarded", true)
                if (m.isEdited) {
                    put("isEdited", true)
                    put("editedAt", m.editedAt)
                }
                if (m.reactionsJson.isNotEmpty()) put("reactionsJson", m.reactionsJson)
            })
        }
        root.put("messages", msgsArr)

        val mediaArr = JSONArray()
        mediaManifest.forEach { (msgId, remotePath, size) ->
            mediaArr.put(JSONObject().apply {
                put("msgId", msgId)
                put("remotePath", remotePath)
                put("sizeBytes", size)
            })
        }
        root.put("backedUpMedia", mediaArr)
        return root.toString()
    }

    /** Clave v1 (heredada): solo depende del uid. Se mantiene únicamente para leer copias antiguas. */
    private fun deriveLegacyAesKey(uid: String): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("GoMezMart_ChatBackup_AES_V1:$uid".toByteArray(Charsets.UTF_8))
        return SecretKeySpec(digest, "AES")
    }

    /** Clave v2: secreto aleatorio por usuario (ver [ChatBackupKeyStore]) ligado a su uid. */
    private fun deriveAesKeyV2(uid: String, secret: ByteArray): SecretKeySpec {
        val digest = MessageDigest.getInstance("SHA-256").apply {
            update("GoMezMart_ChatBackup_AES_V2:".toByteArray(Charsets.UTF_8))
            update(secret)
            update(uid.toByteArray(Charsets.UTF_8))
        }.digest()
        return SecretKeySpec(digest, "AES")
    }

    private fun ByteArray.startsWith(header: ByteArray): Boolean =
        size > HEADER_SIZE + IV_SIZE && header.indices.all { this[it] == header[it] }

    /**
     * Comprime y cifra con AES-GCM. Con [secret] usa el formato v2 (recomendado); sin él,
     * el formato v1 heredado (solo para compatibilidad y estimaciones de tamaño).
     */
    internal fun encryptAndCompress(uid: String, rawJsonBytes: ByteArray, secret: ByteArray? = null): ByteArray {
        val gzipOut = ByteArrayOutputStream()
        GZIPOutputStream(gzipOut).use { it.write(rawJsonBytes) }
        val compressed = gzipOut.toByteArray()

        val iv = ByteArray(IV_SIZE)
        SecureRandom().nextBytes(iv)
        val key = if (secret != null) deriveAesKeyV2(uid, secret) else deriveLegacyAesKey(uid)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(compressed)

        return ByteArrayOutputStream().apply {
            write(if (secret != null) MAGIC_HEADER_V2 else MAGIC_HEADER)
            write(iv)
            write(encrypted)
        }.toByteArray()
    }

    /** Cabecera de las fotos del respaldo cifradas con el secreto v2 (sin gzip: la foto ya va comprimida). */
    private val MEDIA_HEADER_V2 = byteArrayOf('G'.code.toByte(), 'M'.code.toByte(), 'M'.code.toByte(), '2'.code.toByte())

    /** Cifra una foto del respaldo con AES-GCM y la misma clave v2 que el texto. */
    internal fun encryptMedia(uid: String, plainBytes: ByteArray, secret: ByteArray): ByteArray {
        val iv = ByteArray(IV_SIZE)
        SecureRandom().nextBytes(iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveAesKeyV2(uid, secret), GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plainBytes)
        return ByteArrayOutputStream().apply {
            write(MEDIA_HEADER_V2)
            write(iv)
            write(encrypted)
        }.toByteArray()
    }

    /**
     * Descifra una foto del respaldo cifrada con la cabecera `GMM2`.
     * Rechaza payloads sin cabecera válida salvo que [allowLegacyPlaintext] sea explícitamente true
     * (solo para migración controlada de respaldos heredados `.webp` sin `.enc`).
     * Una foto cifrada sin [secret] lanza [IllegalStateException].
     */
    internal fun decryptMedia(
        uid: String,
        payload: ByteArray,
        secret: ByteArray?,
        allowLegacyPlaintext: Boolean = false
    ): ByteArray {
        if (!payload.startsWith(MEDIA_HEADER_V2)) {
            if (allowLegacyPlaintext) return payload
            throw IllegalArgumentException(tr(com.gomezmart.app.R.string.c_foto_de_respaldo_sin_cifrado_valido))
        }
        val key = deriveAesKeyV2(
            uid,
            secret ?: throw IllegalStateException(tr(com.gomezmart.app.R.string.c_la_foto_esta_cifrada_con_el))
        )
        val iv = payload.copyOfRange(HEADER_SIZE, HEADER_SIZE + IV_SIZE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        return cipher.doFinal(payload.copyOfRange(HEADER_SIZE + IV_SIZE, payload.size))
    }

    /**
     * Descifra y descomprime una copia v2 (`GMB2`) o v1 heredada (`GMB1`).
     * Rechaza payloads sin cifrar o con cabecera desconocida.
     * Una copia v2 sin [secret] lanza [IllegalStateException].
     */
    internal fun decryptAndDecompress(uid: String, payload: ByteArray, secret: ByteArray? = null): ByteArray {
        val key = when {
            payload.startsWith(MAGIC_HEADER_V2) -> deriveAesKeyV2(
                uid,
                secret ?: throw IllegalStateException(tr(com.gomezmart.app.R.string.c_la_copia_esta_cifrada_con_el))
            )
            payload.startsWith(MAGIC_HEADER) -> deriveLegacyAesKey(uid)
            else -> throw IllegalArgumentException(tr(com.gomezmart.app.R.string.c_respaldo_en_formato_no_cifrado_o))
        }
        val iv = payload.copyOfRange(HEADER_SIZE, HEADER_SIZE + IV_SIZE)
        val ciphertext = payload.copyOfRange(HEADER_SIZE + IV_SIZE, payload.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
        val compressed = cipher.doFinal(ciphertext)

        return GZIPInputStream(ByteArrayInputStream(compressed)).use { it.readBytes() }
    }
}
