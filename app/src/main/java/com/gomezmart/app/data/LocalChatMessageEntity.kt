package com.gomezmart.app.data

import androidx.room.Entity
import androidx.room.Index

@Entity(
    tableName = "local_chat_messages",
    primaryKeys = ["ownerUid", "id"],
    indices = [
        Index(value = ["ownerUid", "chatId", "timestamp"]),
        Index(value = ["ownerUid", "chatId", "isDeletedLocally"])
    ]
)
data class LocalChatMessageEntity(
    val ownerUid: String = "",
    val id: String = "",
    val chatId: String = "",
    val senderId: String = "",
    val messageText: String = "",
    val messageType: String = "TEXT", // TEXT, IMAGE, PRODUCT_CARD, ORDER_ALERT
    val localMediaPath: String? = null,
    val remoteMediaTempUrl: String? = null,
    val remoteMediaStoragePath: String? = null,
    val productId: String = "",
    val productPhoto: String = "",
    val productPrice: Double = 0.0,
    val productCategory: String = "",
    val productStoreId: String = "",
    val productStoreName: String = "",
    val productStoreType: String = "PRODUCTS",
    val linkedOrderId: String = "",
    val deliveryLat: Double = 0.0,
    val deliveryLng: Double = 0.0,
    val deliveryAddress: String = "",
    val deliveryStatus: String = "PENDING", // PENDING, UPLOADING, SENT, DELIVERED, READ, FAILED
    val timestamp: Long = System.currentTimeMillis(),
    val isDeletedLocally: Boolean = false,
    val replyToMessageId: String = "",
    val replyToSenderId: String = "",
    val replyToSenderName: String = "",
    val replyToMessageText: String = "",
    val replyToMessageType: String = "",
    val isForwarded: Boolean = false,
    val isEdited: Boolean = false,
    val editedAt: Long = 0L,
    val reactionsJson: String = ""
) {
    fun toChatMessage(): ChatMessage {
        return ChatMessage(
            id = id,
            senderId = senderId,
            message = messageText,
            timestamp = timestamp,
            isRead = deliveryStatus == "READ",
            type = messageType,
            productId = productId,
            productPhoto = productPhoto,
            productPrice = productPrice,
            productCategory = productCategory,
            productStoreId = productStoreId,
            productStoreName = productStoreName,
            productStoreType = productStoreType,
            imageUrl = localMediaPath?.takeIf { java.io.File(it).exists() } ?: (remoteMediaTempUrl ?: ""),
            linkedOrderId = linkedOrderId,
            deliveryLat = deliveryLat,
            deliveryLng = deliveryLng,
            deliveryAddress = deliveryAddress,
            replyToMessageId = replyToMessageId,
            replyToSenderId = replyToSenderId,
            replyToSenderName = replyToSenderName,
            replyToMessageText = replyToMessageText,
            replyToMessageType = replyToMessageType,
            isForwarded = isForwarded,
            isEdited = isEdited,
            editedAt = editedAt,
            reactions = com.gomezmart.app.util.ChatMessageReactionsHelper.parseReactions(reactionsJson),
            localPath = localMediaPath,
            isUploading = deliveryStatus == "UPLOADING" || deliveryStatus == "PENDING",
            deliveryStatus = deliveryStatus
        )
    }
}
