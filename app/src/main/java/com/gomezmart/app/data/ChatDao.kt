package com.gomezmart.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {

    @Query(
        "SELECT * FROM local_chats " +
        "WHERE ownerUid = :ownerUid AND isDeletedLocally = 0 AND requestStatus != 'REJECTED' " +
        "ORDER BY isPinned DESC, lastMessageTime DESC"
    )
    fun observeActiveChats(ownerUid: String): Flow<List<LocalChatEntity>>

    @Query(
        "SELECT * FROM local_chats " +
        "WHERE ownerUid = :ownerUid AND isDeletedLocally = 0 AND requestStatus != 'REJECTED' " +
        "ORDER BY isPinned DESC, lastMessageTime DESC"
    )
    suspend fun getAllActiveChats(ownerUid: String): List<LocalChatEntity>

    @Query("SELECT * FROM local_chats WHERE ownerUid = :ownerUid AND chatId = :chatId LIMIT 1")
    suspend fun getChat(ownerUid: String, chatId: String): LocalChatEntity?

    @Query("SELECT * FROM local_chats WHERE ownerUid = :ownerUid AND chatId = :chatId LIMIT 1")
    fun observeChat(ownerUid: String, chatId: String): Flow<LocalChatEntity?>

    @Query(
        "SELECT COALESCE(SUM(unreadCount), 0) FROM local_chats " +
        "WHERE ownerUid = :ownerUid AND isDeletedLocally = 0 AND isMuted = 0 AND requestStatus != 'REJECTED'"
    )
    fun observeTotalUnreadCount(ownerUid: String): Flow<Int>

    @Query(
        "SELECT COUNT(*) FROM local_chats " +
        "WHERE ownerUid = :ownerUid AND isDeletedLocally = 0"
    )
    suspend fun getChatsCount(ownerUid: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChat(chat: LocalChatEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChats(chats: List<LocalChatEntity>)

    @Query(
        "UPDATE local_chats SET unreadCount = :unreadCount, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId"
    )
    suspend fun updateUnreadCount(ownerUid: String, chatId: String, unreadCount: Int, now: Long = System.currentTimeMillis())

    @Query(
        "UPDATE local_chats SET isPinned = :pinned, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId"
    )
    suspend fun setPinned(ownerUid: String, chatId: String, pinned: Boolean, now: Long = System.currentTimeMillis())

    @Query(
        "UPDATE local_chats SET isMuted = :muted, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId"
    )
    suspend fun setMuted(ownerUid: String, chatId: String, muted: Boolean, now: Long = System.currentTimeMillis())

    @Query(
        "UPDATE local_chats SET requestStatus = :status, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId"
    )
    suspend fun updateRequestStatus(ownerUid: String, chatId: String, status: String, now: Long = System.currentTimeMillis())

    @Query(
        "UPDATE local_chats SET otherName = :name, otherPhotoUrl = :photo, otherTitle = :title, otherBizLogoUrl = :bizLogo, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND otherUid = :otherUid"
    )
    suspend fun updateOtherProfile(
        ownerUid: String,
        otherUid: String,
        name: String,
        photo: String,
        title: String,
        bizLogo: String,
        now: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE local_chats SET otherUsername = CASE WHEN :username != '' THEN :username ELSE otherUsername END, " +
        "otherAccountStatus = :accountStatus, mergedIntoUid = :mergedIntoUid, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND otherUid = :otherUid"
    )
    suspend fun updateOtherIdentityStatus(
        ownerUid: String,
        otherUid: String,
        username: String,
        accountStatus: String,
        mergedIntoUid: String = "",
        now: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE local_chats SET otherPlanTier = :planTier, otherPlanExpiresAt = :planExpiresAt, " +
        "otherIsVerified = :isVerified, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND otherUid = :otherUid"
    )
    suspend fun updateOtherPlanAndVerification(
        ownerUid: String,
        otherUid: String,
        planTier: String,
        planExpiresAt: Long,
        isVerified: Boolean,
        now: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE local_chats SET " +
        "otherName = CASE WHEN :name != '' THEN :name ELSE otherName END, " +
        "otherPhotoUrl = CASE WHEN :photo != '' THEN :photo ELSE otherPhotoUrl END, " +
        "otherTitle = CASE WHEN :title != '' THEN :title ELSE otherTitle END, " +
        "otherBizLogoUrl = :bizLogo, " +
        "otherUsername = CASE WHEN :username != '' THEN :username ELSE otherUsername END, " +
        "otherAccountStatus = :accountStatus, " +
        "mergedIntoUid = :mergedIntoUid, " +
        "otherPlanTier = :planTier, " +
        "otherPlanExpiresAt = :planExpiresAt, " +
        "otherIsVerified = :isVerified, " +
        "updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND otherUid = :otherUid"
    )
    suspend fun updateOtherCanonicalIdentity(
        ownerUid: String,
        otherUid: String,
        name: String,
        photo: String,
        title: String,
        bizLogo: String,
        username: String,
        accountStatus: String,
        mergedIntoUid: String,
        planTier: String,
        planExpiresAt: Long,
        isVerified: Boolean,
        now: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE local_chats SET lastMessageText = '', lastMessageTime = :now, clearedUntil = :now, unreadCount = 0, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId"
    )
    suspend fun markChatCleared(ownerUid: String, chatId: String, now: Long = System.currentTimeMillis())

    @Query(
        "UPDATE local_chats SET isDeletedLocally = 1, unreadCount = 0, clearedUntil = :now, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId"
    )
    suspend fun markChatDeleted(ownerUid: String, chatId: String, now: Long = System.currentTimeMillis())

    @Query("SELECT * FROM local_chats WHERE ownerUid = :ownerUid ORDER BY lastMessageTime DESC")
    suspend fun getAllChatsForOwner(ownerUid: String): List<LocalChatEntity>

    @Query("SELECT * FROM local_chats")
    suspend fun getAllChatsRaw(): List<LocalChatEntity>

    @Query("SELECT * FROM local_chat_messages")
    suspend fun getAllMessagesRaw(): List<LocalChatMessageEntity>

    @Query(
        "UPDATE local_chats SET lastReadByMeAt = MAX(lastReadByMeAt, :readAt), unreadCount = 0, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId"
    )
    suspend fun markReadByMe(
        ownerUid: String,
        chatId: String,
        readAt: Long,
        now: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE local_chats SET lastReadByMeAt = MAX(lastReadByMeAt, :readAt), updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId"
    )
    suspend fun updateLastReadByMeAtMonotonic(
        ownerUid: String,
        chatId: String,
        readAt: Long,
        now: Long = System.currentTimeMillis()
    )

    @Query(
        "SELECT COUNT(*) FROM local_chat_messages " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId AND isDeletedLocally = 0 " +
        "AND senderId != :ownerUid AND timestamp > :readAt"
    )
    suspend fun countUnreadMessagesSince(ownerUid: String, chatId: String, readAt: Long): Int

    @Query(
        "UPDATE local_chat_messages SET chatId = :toChatId " +
        "WHERE ownerUid = :ownerUid AND chatId = :fromChatId"
    )
    suspend fun reassignMessagesChatId(ownerUid: String, fromChatId: String, toChatId: String)

    @Query(
        "DELETE FROM local_chats " +
        "WHERE ownerUid = :ownerUid AND isDeletedLocally = 0 AND unreadCount = 0 " +
        "AND requestStatus != 'PENDING' AND lastMessageText = '' " +
        "AND NOT EXISTS (" +
        "  SELECT 1 FROM local_chat_messages m " +
        "  WHERE m.ownerUid = local_chats.ownerUid AND m.chatId = local_chats.chatId AND m.isDeletedLocally = 0" +
        ")"
    )
    suspend fun deleteEmptyGhostChats(ownerUid: String)

    // --- MENSAJES ---

    @Query(
        "SELECT * FROM local_chat_messages " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId AND isDeletedLocally = 0 " +
        "ORDER BY timestamp ASC, id ASC"
    )
    fun observeMessages(ownerUid: String, chatId: String): Flow<List<LocalChatMessageEntity>>

    @Query(
        "SELECT * FROM local_chat_messages " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId AND isDeletedLocally = 0 " +
        "ORDER BY timestamp ASC, id ASC"
    )
    suspend fun getMessagesForChat(ownerUid: String, chatId: String): List<LocalChatMessageEntity>

    @Query(
        "SELECT * FROM local_chat_messages " +
        "WHERE ownerUid = :ownerUid AND isDeletedLocally = 0 " +
        "ORDER BY timestamp ASC, id ASC"
    )
    suspend fun getAllMessages(ownerUid: String): List<LocalChatMessageEntity>

    @Query("SELECT * FROM local_chat_messages WHERE ownerUid = :ownerUid AND id = :messageId LIMIT 1")
    suspend fun getMessageById(ownerUid: String, messageId: String): LocalChatMessageEntity?

    @Query("SELECT COUNT(*) FROM local_chat_messages WHERE ownerUid = :ownerUid AND isDeletedLocally = 0")
    suspend fun getTotalMessagesCount(ownerUid: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessage(message: LocalChatMessageEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMessages(messages: List<LocalChatMessageEntity>)

    @Query(
        "UPDATE local_chat_messages SET deliveryStatus = :status, remoteMediaTempUrl = :remoteUrl, remoteMediaStoragePath = :remotePath " +
        "WHERE ownerUid = :ownerUid AND id = :messageId"
    )
    suspend fun updateMessageDeliveryAndMedia(
        ownerUid: String,
        messageId: String,
        status: String,
        remoteUrl: String?,
        remotePath: String?
    )

    @Query(
        "UPDATE local_chat_messages SET deliveryStatus = :status " +
        "WHERE ownerUid = :ownerUid AND id = :messageId"
    )
    suspend fun updateMessageStatus(ownerUid: String, messageId: String, status: String)

    @Query(
        "UPDATE local_chat_messages SET localMediaPath = :localPath " +
        "WHERE ownerUid = :ownerUid AND id = :messageId"
    )
    suspend fun updateLocalMediaPath(ownerUid: String, messageId: String, localPath: String)

    /** Foto recibida ya guardada en el teléfono: deja de depender de la copia temporal en la nube. */
    @Query(
        "UPDATE local_chat_messages SET localMediaPath = :localPath, remoteMediaTempUrl = NULL, remoteMediaStoragePath = NULL " +
        "WHERE ownerUid = :ownerUid AND id = :messageId"
    )
    suspend fun markIncomingMediaDownloaded(ownerUid: String, messageId: String, localPath: String)

    /** Fotos recibidas cuya descarga quedó pendiente (por ejemplo, si la app se cerró a mitad). */
    @Query(
        "SELECT * FROM local_chat_messages WHERE ownerUid = :ownerUid AND messageType = 'IMAGE' " +
        "AND senderId != :ownerUid AND localMediaPath IS NULL AND remoteMediaTempUrl IS NOT NULL " +
        "AND isDeletedLocally = 0 ORDER BY timestamp ASC LIMIT :limit"
    )
    suspend fun getIncomingImagesPendingDownload(ownerUid: String, limit: Int = 30): List<LocalChatMessageEntity>

    @Query(
        "UPDATE local_chat_messages SET deliveryStatus = 'DELIVERED' " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId AND senderId = :ownerUid " +
        "AND deliveryStatus = 'SENT' AND timestamp <= :untilTs"
    )
    suspend fun markSentAsDeliveredUntil(ownerUid: String, chatId: String, untilTs: Long)

    @Query(
        "UPDATE local_chat_messages SET deliveryStatus = 'READ' " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId AND senderId = :ownerUid " +
        "AND deliveryStatus IN ('SENT', 'DELIVERED') AND timestamp <= :untilTs"
    )
    suspend fun markAsReadUntil(ownerUid: String, chatId: String, untilTs: Long)

    @Query(
        "SELECT * FROM local_chat_messages " +
        "WHERE ownerUid = :ownerUid AND senderId = :ownerUid AND isDeletedLocally = 0 " +
        "AND deliveryStatus IN ('PENDING', 'UPLOADING') " +
        "ORDER BY timestamp ASC, id ASC"
    )
    suspend fun getPendingOutgoingMessages(ownerUid: String): List<LocalChatMessageEntity>

    /** Mis mensajes FALLIDOS recientes (para volver a ponerlos en cola al abrir la app). */
    @Query(
        "SELECT * FROM local_chat_messages " +
        "WHERE ownerUid = :ownerUid AND senderId = :ownerUid AND isDeletedLocally = 0 " +
        "AND deliveryStatus = 'FAILED' AND timestamp >= :sinceTs " +
        "ORDER BY timestamp ASC, id ASC"
    )
    suspend fun getRecentFailedOutgoingMessages(ownerUid: String, sinceTs: Long): List<LocalChatMessageEntity>

    @Query(
        "SELECT COALESCE(MAX(timestamp), 0) FROM local_chat_messages " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId AND senderId != :ownerUid AND isDeletedLocally = 0"
    )
    suspend fun getLatestReceivedTimestamp(ownerUid: String, chatId: String): Long

    @Query(
        "UPDATE local_chats SET lastMessageStatus = :status, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId AND lastMessageSenderId = :ownerUid " +
        "AND lastMessageTime <= :untilTs AND lastMessageStatus != 'READ'"
    )
    suspend fun updateChatLastMessageStatusMonotonic(
        ownerUid: String,
        chatId: String,
        status: String,
        untilTs: Long,
        now: Long = System.currentTimeMillis()
    )

    @Query(
        "UPDATE local_chat_messages SET reactionsJson = :reactionsJson " +
        "WHERE ownerUid = :ownerUid AND id = :messageId"
    )
    suspend fun updateMessageReactions(ownerUid: String, messageId: String, reactionsJson: String)

    @Query(
        "UPDATE local_chat_messages SET messageText = :newText, isEdited = 1, editedAt = :editedAt " +
        "WHERE ownerUid = :ownerUid AND id = :messageId"
    )
    suspend fun updateMessageEditedText(ownerUid: String, messageId: String, newText: String, editedAt: Long)

    @Query(
        "UPDATE local_chats SET lastMessageText = :newText, updatedAt = :now " +
        "WHERE ownerUid = :ownerUid AND chatId = :chatId AND lastMessageTime = :targetTimestamp"
    )
    suspend fun updateChatLastMessageTextIfMatches(
        ownerUid: String,
        chatId: String,
        targetTimestamp: Long,
        newText: String,
        now: Long = System.currentTimeMillis()
    )

    @Query("DELETE FROM local_chat_messages WHERE ownerUid = :ownerUid AND chatId = :chatId")
    suspend fun deleteMessagesForChat(ownerUid: String, chatId: String)

    @Query("DELETE FROM local_chats WHERE ownerUid = :ownerUid AND chatId = :chatId")
    suspend fun hardDeleteChat(ownerUid: String, chatId: String)

    @Query("DELETE FROM local_chat_messages WHERE ownerUid = :ownerUid")
    suspend fun deleteAllMessagesForOwner(ownerUid: String)

    @Query("DELETE FROM local_chats WHERE ownerUid = :ownerUid")
    suspend fun deleteAllChatsForOwner(ownerUid: String)
}
