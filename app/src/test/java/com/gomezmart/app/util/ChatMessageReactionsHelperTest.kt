package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMessageReactionsHelperTest {

    @Test
    fun toggleReaction_addsReplacesAndRemovesOwnReaction() {
        val (json1, applied1) = ChatMessageReactionsHelper.toggleReaction("", "u1", "❤️")
        assertEquals("❤️", applied1)
        assertEquals(mapOf("u1" to "❤️"), ChatMessageReactionsHelper.parseReactions(json1))

        // Cambiar reacción por otro emoji
        val (json2, applied2) = ChatMessageReactionsHelper.toggleReaction(json1, "u1", "😂")
        assertEquals("😂", applied2)
        assertEquals(mapOf("u1" to "😂"), ChatMessageReactionsHelper.parseReactions(json2))

        // Tocar el mismo emoji la quita
        val (json3, applied3) = ChatMessageReactionsHelper.toggleReaction(json2, "u1", "😂")
        assertEquals("", applied3)
        assertEquals("", json3)
        assertTrue(ChatMessageReactionsHelper.parseReactions(json3).isEmpty())
    }

    @Test
    fun applyRemoteReaction_preservesOtherUsersAndHandlesRemoval() {
        val initial = ChatMessageReactionsHelper.serializeReactions(mapOf("u1" to "❤️"))
        val afterAdd = ChatMessageReactionsHelper.applyRemoteReaction(initial, "u2", "👍")
        assertEquals(
            mapOf("u1" to "❤️", "u2" to "👍"),
            ChatMessageReactionsHelper.parseReactions(afterAdd)
        )

        val afterRemove = ChatMessageReactionsHelper.applyRemoteReaction(afterAdd, "u2", "")
        assertEquals(
            mapOf("u1" to "❤️"),
            ChatMessageReactionsHelper.parseReactions(afterRemove)
        )
    }

    @Test
    fun formatReactionPill_formatsSingleSameAndMultipleDistinct() {
        assertEquals("", ChatMessageReactionsHelper.formatReactionPill(emptyMap()))
        assertEquals("❤️", ChatMessageReactionsHelper.formatReactionPill(mapOf("u1" to "❤️")))
        assertEquals(
            "❤️ 😂",
            ChatMessageReactionsHelper.formatReactionPill(linkedMapOf("u1" to "❤️", "u2" to "😂"))
        )
        assertEquals(
            "❤️ 2",
            ChatMessageReactionsHelper.formatReactionPill(linkedMapOf("u1" to "❤️", "u2" to "❤️"))
        )
        assertEquals(
            "❤️ 😂 👍 3",
            ChatMessageReactionsHelper.formatReactionPill(
                linkedMapOf("u1" to "❤️", "u2" to "😂", "u3" to "👍")
            )
        )
    }

    @Test
    fun buildMessageSnippet_formatsAllTypesInSpanish() {
        assertEquals("📷 Foto", ChatMessageReactionsHelper.buildMessageSnippet("IMAGE", "ignored"))
        assertEquals("🛍️ Gaseosa", ChatMessageReactionsHelper.buildMessageSnippet("PRODUCT_CARD", "Gaseosa"))
        assertEquals("📦 Pedido #1", ChatMessageReactionsHelper.buildMessageSnippet("ORDER_ALERT", "Pedido #1"))
        assertEquals("Hola mundo", ChatMessageReactionsHelper.buildMessageSnippet("TEXT", "Hola\nmundo"))
    }
}
