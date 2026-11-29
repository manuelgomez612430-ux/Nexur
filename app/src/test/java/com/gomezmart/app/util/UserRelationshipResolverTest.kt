package com.gomezmart.app.util

import com.gomezmart.app.data.FriendRelationStatus
import com.gomezmart.app.data.MessagePrivacy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserRelationshipResolverTest {

    @Test
    fun historicalActiveChatWithPendingFriendRequest_opensDirectChatAndShowsSubtleFriendshipHint() {
        val chat = UserRelationshipResolver.ExistingChatSummary(
            exists = true,
            requestStatus = "ACCEPTED",
            requestedBy = "",
            hasMessageHistory = true
        )

        val profileAction = UserRelationshipResolver.resolveProfileMessageAction(
            myUid = "me",
            relation = FriendRelationStatus.REQUEST_SENT,
            isOwnerOrCollaborator = false,
            messagePrivacy = MessagePrivacy.EVERYONE_WITH_REQUEST,
            existingChat = chat
        )
        assertEquals(UserRelationshipResolver.ConversationState.ACTIVE_CHAT, profileAction.conversationState)
        assertTrue(profileAction.showButton)
        assertEquals("Abrir chat", profileAction.buttonText)
        assertFalse(profileAction.openAsMessageRequest)
        assertEquals("", profileAction.helperNotice)

        val row = UserRelationshipResolver.resolveDirectoryRowPresentation(
            myUid = "me",
            relation = FriendRelationStatus.REQUEST_SENT,
            hasPublishedStore = false,
            isOwnerOrCollaborator = false,
            messagePrivacy = MessagePrivacy.EVERYONE_WITH_REQUEST,
            existingChat = chat
        )
        assertEquals(UserRelationshipResolver.RowQuickAction.OPEN_CHAT, row.quickAction)
        assertEquals("💬 Chat", row.badgeText)
        assertEquals("⏳ Amistad enviada", row.secondaryStatusHint)
        assertFalse(row.openAsMessageRequest)
    }

    @Test
    fun noPriorChatWithPendingFriendRequest_showsUnambiguousFriendshipBadgeAndMessageRequestCopy() {
        val profileAction = UserRelationshipResolver.resolveProfileMessageAction(
            myUid = "me",
            relation = FriendRelationStatus.REQUEST_SENT,
            isOwnerOrCollaborator = false,
            messagePrivacy = MessagePrivacy.EVERYONE_WITH_REQUEST,
            existingChat = null
        )
        assertEquals(UserRelationshipResolver.ConversationState.CAN_SEND_MESSAGE_REQUEST, profileAction.conversationState)
        assertTrue(profileAction.showButton)
        assertEquals("Escribir", profileAction.buttonText)
        assertTrue(profileAction.openAsMessageRequest)
        assertTrue(profileAction.helperNotice.contains("solicitudes de chat", ignoreCase = true))

        val row = UserRelationshipResolver.resolveDirectoryRowPresentation(
            myUid = "me",
            relation = FriendRelationStatus.REQUEST_SENT,
            hasPublishedStore = false,
            isOwnerOrCollaborator = false,
            messagePrivacy = MessagePrivacy.EVERYONE_WITH_REQUEST,
            existingChat = null
        )
        assertEquals(UserRelationshipResolver.RowQuickAction.CANCEL_FRIEND_REQUEST, row.quickAction)
        assertEquals("⏳ Amistad", row.badgeText)
    }

    @Test
    fun historicalChatOverridesFriendsOnlyPrivacy() {
        val chat = UserRelationshipResolver.ExistingChatSummary(
            exists = true,
            requestStatus = "ACCEPTED",
            hasMessageHistory = true
        )

        val profileAction = UserRelationshipResolver.resolveProfileMessageAction(
            myUid = "me",
            relation = FriendRelationStatus.NONE,
            isOwnerOrCollaborator = false,
            messagePrivacy = MessagePrivacy.FRIENDS_ONLY,
            existingChat = chat
        )
        assertEquals(UserRelationshipResolver.ConversationState.ACTIVE_CHAT, profileAction.conversationState)
        assertTrue(profileAction.showButton)
        assertFalse(profileAction.openAsMessageRequest)
    }

    @Test
    fun noPriorChatWithFriendsOnlyPrivacy_hidesMessageButtonAndExplainsClearly() {
        val profileAction = UserRelationshipResolver.resolveProfileMessageAction(
            myUid = "me",
            relation = FriendRelationStatus.NONE,
            isOwnerOrCollaborator = false,
            messagePrivacy = MessagePrivacy.FRIENDS_ONLY,
            existingChat = null
        )
        assertEquals(UserRelationshipResolver.ConversationState.BLOCKED_BY_PRIVACY, profileAction.conversationState)
        assertFalse(profileAction.showButton)
        assertTrue(profileAction.helperNotice.contains("amigo", ignoreCase = true))
    }

    @Test
    fun incomingFriendRequestAlwaysPrioritizesAcceptRejectInDirectoryRow() {
        val chat = UserRelationshipResolver.ExistingChatSummary(
            exists = true,
            requestStatus = "ACCEPTED",
            hasMessageHistory = true
        )
        val row = UserRelationshipResolver.resolveDirectoryRowPresentation(
            myUid = "me",
            relation = FriendRelationStatus.REQUEST_RECEIVED,
            hasPublishedStore = false,
            isOwnerOrCollaborator = false,
            messagePrivacy = MessagePrivacy.EVERYONE_WITH_REQUEST,
            existingChat = chat
        )
        assertEquals(UserRelationshipResolver.RowQuickAction.ACCEPT_OR_REJECT_INCOMING_FRIEND, row.quickAction)
    }

    @Test
    fun pendingOutgoingMessageRequest_reportsMessageRequestSentState() {
        val chat = UserRelationshipResolver.ExistingChatSummary(
            exists = true,
            requestStatus = "PENDING",
            requestedBy = "me",
            hasMessageHistory = true
        )
        val action = UserRelationshipResolver.resolveProfileMessageAction(
            myUid = "me",
            relation = FriendRelationStatus.NONE,
            isOwnerOrCollaborator = false,
            messagePrivacy = MessagePrivacy.EVERYONE_WITH_REQUEST,
            existingChat = chat
        )
        assertEquals(UserRelationshipResolver.ConversationState.MESSAGE_REQUEST_SENT, action.conversationState)
        assertEquals("Ver solicitud", action.buttonText)
        assertTrue(action.openAsMessageRequest)
    }

    @Test
    fun shouldForceAcceptedConversation_detectsLegacyTwoWayMessages() {
        assertTrue(
            UserRelationshipResolver.shouldForceAcceptedConversation(
                myUid = "me",
                localRequestStatus = "PENDING",
                messageSenderIds = listOf("me", "nahir", "me")
            )
        )
        assertFalse(
            UserRelationshipResolver.shouldForceAcceptedConversation(
                myUid = "me",
                localRequestStatus = "PENDING",
                messageSenderIds = listOf("me")
            )
        )
        assertTrue(
            UserRelationshipResolver.shouldForceAcceptedConversation(
                myUid = "me",
                localRequestStatus = "ACCEPTED",
                messageSenderIds = emptyList()
            )
        )
    }

    @Test
    fun normalizeWhatsAppPhone_handlesPeruAndInternationalFormats() {
        assertEquals("51930902969", UserRelationshipResolver.normalizeWhatsAppPhone("930 902 969"))
        assertEquals("51930902969", UserRelationshipResolver.normalizeWhatsAppPhone("+51 930-902-969"))
        assertEquals("14155550199", UserRelationshipResolver.normalizeWhatsAppPhone("+1 (415) 555-0199"))
        assertEquals("", UserRelationshipResolver.normalizeWhatsAppPhone("123"))
    }
}
