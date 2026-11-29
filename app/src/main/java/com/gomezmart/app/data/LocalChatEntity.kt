package com.gomezmart.app.data

import androidx.room.Entity

@Entity(
    tableName = "local_chats",
    primaryKeys = ["ownerUid", "chatId"]
)
data class LocalChatEntity(
    val ownerUid: String = "",
    val chatId: String = "",
    val otherUid: String = "",
    val otherName: String = "",
    val otherPhotoUrl: String = "",
    val otherTitle: String = "",
    val otherBizLogoUrl: String = "",
    val otherEmail: String = "",
    val otherPhone: String = "",
    val otherUsername: String = "",
    val otherAccountStatus: String = "ACTIVE", // ACTIVE, DELETED, MERGED
    val mergedIntoUid: String = "",
    val lastMessageText: String = "",
    val lastMessageType: String = "TEXT",
    val lastMessageSenderId: String = "",
    val lastMessageStatus: String = "SENT", // UPLOADING, SENT, DELIVERED, READ, FAILED
    val lastMessageTime: Long = 0L,
    val unreadCount: Int = 0,
    val isPinned: Boolean = false,
    val isMuted: Boolean = false,
    val isDeletedLocally: Boolean = false,
    val clearedUntil: Long = 0L,
    val requestStatus: String = "ACCEPTED", // ACCEPTED, PENDING, REJECTED
    val requestedBy: String = "",
    val lastReadByMeAt: Long = 0L,
    val lastSyncedAt: Long = 0L,
    val otherPlanTier: String = "FREE", // FREE, PRO_15, VIP_30
    val otherPlanExpiresAt: Long = 0L,
    val otherIsVerified: Boolean = false,
    val updatedAt: Long = System.currentTimeMillis()
)
