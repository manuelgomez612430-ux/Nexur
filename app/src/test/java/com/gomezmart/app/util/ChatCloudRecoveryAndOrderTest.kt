package com.gomezmart.app.util

import com.gomezmart.app.data.LocalChatMessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatCloudRecoveryAndOrderTest {

    @Test
    fun canonicalizeOtherUid_unifiesStoreAndOwnerIntoSingleChatId() {
        val myUid = "WlSiyXAbNEMLJdynkywXDk7eRXi2"
        val ownerUid = "manuelGomezOwner123"

        assertEquals(ownerUid, ChatRelayManager.canonicalizeOtherUid(ownerUid))
        assertEquals(ownerUid, ChatRelayManager.canonicalizeOtherUid("${ownerUid}_PRODUCTS"))
        assertEquals(ownerUid, ChatRelayManager.canonicalizeOtherUid("${ownerUid}_HOTEL"))
        assertEquals(ownerUid, ChatRelayManager.canonicalizeOtherUid("${ownerUid}_LOANS"))
        assertEquals(ownerUid, ChatRelayManager.canonicalizeOtherUid("store_$ownerUid"))

        val expectedChatId = ChatRelayManager.buildDirectChatId(myUid, ownerUid)
        assertEquals(expectedChatId, ChatRelayManager.buildDirectChatId(myUid, "${ownerUid}_PRODUCTS"))
        assertEquals(expectedChatId, ChatRelayManager.buildDirectChatId("${ownerUid}_HOTEL", myUid))
        assertEquals(expectedChatId, ChatRelayManager.buildDirectChatId("store_$ownerUid", myUid))
    }

    @Test
    fun resolvePreferredContactName_preservesPersonNameOverStoreName() {
        val resolved = ChatRelayManager.resolvePreferredContactName(
            existingName = "Manuel Gómez Flores",
            incomingName = "Comercial Gomez",
            incomingTitle = "Dueño de Comercial Gomez"
        )
        assertEquals("Manuel Gómez Flores", resolved)

        val fallback = ChatRelayManager.resolvePreferredContactName(
            existingName = "Usuario",
            incomingName = "Comercial Gomez",
            incomingTitle = "Dueño de Comercial Gomez"
        )
        assertEquals("Comercial Gomez", fallback)
    }

    @Test
    fun mergeAndDeduplicateMessages_enforcesStrictChronologicalOrderAndMergesDuplicates() {
        val owner = "me_uid"
        val other = "other_uid"
        val chatId = ChatRelayManager.buildDirectChatId(owner, other)

        val raw = listOf(
            LocalChatMessageEntity(
                ownerUid = owner, id = "m3", chatId = "${other}_PRODUCTS",
                senderId = other, messageText = "Tercero", timestamp = 3000L, deliveryStatus = "DELIVERED"
            ),
            LocalChatMessageEntity(
                ownerUid = owner, id = "m1", chatId = chatId,
                senderId = owner, messageText = "Primero", timestamp = 1000L, deliveryStatus = "SENT"
            ),
            // Duplicado exacto del mismo ID con estado más avanzado (READ)
            LocalChatMessageEntity(
                ownerUid = owner, id = "m1", chatId = chatId,
                senderId = owner, messageText = "Primero", timestamp = 1000L, deliveryStatus = "READ"
            ),
            // Duplicado con distinto ID dentro de 2s (por ejemplo re-enviado/importado de 2 fuentes)
            LocalChatMessageEntity(
                ownerUid = owner, id = "m2_dup", chatId = chatId,
                senderId = other, messageText = "Segundo", timestamp = 2000L, deliveryStatus = "DELIVERED"
            ),
            LocalChatMessageEntity(
                ownerUid = owner, id = "m2", chatId = chatId,
                senderId = other, messageText = "Segundo", timestamp = 2000L, deliveryStatus = "READ"
            )
        )

        val merged = ChatCloudRecoveryManager.mergeAndDeduplicateMessages(chatId, owner, raw)

        assertEquals(3, merged.size)
        assertEquals(listOf("Primero", "Segundo", "Tercero"), merged.map { it.messageText })
        assertEquals("READ", merged[0].deliveryStatus)
        assertEquals("READ", merged[1].deliveryStatus)
        assertTrue(merged.all { it.chatId == chatId })
    }

    @Test
    fun computeEffectiveReadAndUnread_neverMarksOwnOrAlreadySeenMessagesAsUnread() {
        val me = "me_uid"
        val other = "other_uid"
        val chatId = ChatRelayManager.buildDirectChatId(me, other)

        val history = listOf(
            LocalChatMessageEntity(ownerUid = me, id = "1", chatId = chatId, senderId = other, messageText = "Hola", timestamp = 1000L),
            LocalChatMessageEntity(ownerUid = me, id = "2", chatId = chatId, senderId = me, messageText = "Hola, dime", timestamp = 2000L),
            LocalChatMessageEntity(ownerUid = me, id = "3", chatId = chatId, senderId = other, messageText = "Precio?", timestamp = 3000L),
            LocalChatMessageEntity(ownerUid = me, id = "4", chatId = chatId, senderId = other, messageText = "Aún disponible?", timestamp = 4000L)
        )

        // Caso 1: sin marca externa, mi último mensaje fue en 2000 -> solo cuentan 3000 y 4000 (2 no leídos)
        val (readAt1, unread1) = ChatCloudRecoveryManager.computeEffectiveReadAndUnread(
            myUid = me,
            messages = history,
            localLastReadByMeAt = 0L,
            statusLastReadByMeAt = 0L,
            backupLastReadByMeAt = 0L,
            legacyImpliedReadAt = 0L
        )
        assertEquals(2000L, readAt1)
        assertEquals(2, unread1)

        // Caso 2: chat_status confirma que ya leí hasta 4000 -> 0 no leídos
        val (readAt2, unread2) = ChatCloudRecoveryManager.computeEffectiveReadAndUnread(
            myUid = me,
            messages = history,
            localLastReadByMeAt = 0L,
            statusLastReadByMeAt = 4000L,
            backupLastReadByMeAt = 0L,
            legacyImpliedReadAt = 0L
        )
        assertEquals(4000L, readAt2)
        assertEquals(0, unread2)

        // Caso 3: legacy direct_chats indicaba unreadCount=0 hasta 4000 -> 0 no leídos
        val (_, unread3) = ChatCloudRecoveryManager.computeEffectiveReadAndUnread(
            myUid = me,
            messages = history,
            localLastReadByMeAt = 0L,
            statusLastReadByMeAt = 0L,
            backupLastReadByMeAt = 0L,
            legacyImpliedReadAt = 4000L
        )
        assertEquals(0, unread3)
    }

    @Test
    fun sanitizeClearedUntil_ignoresFutureClockSkewTimestamps() {
        val now = 1_700_000_000_000L
        val futureSkewed = now + 60L * 60L * 1000L // +1 hora en el futuro
        val validPast = now - 60_000L

        assertEquals(0L, ChatCloudRecoveryManager.sanitizeClearedUntil(futureSkewed, now))
        assertEquals(validPast, ChatCloudRecoveryManager.sanitizeClearedUntil(validPast, now))
        assertEquals(0L, ChatCloudRecoveryManager.sanitizeClearedUntil(0L, now))
    }
}
