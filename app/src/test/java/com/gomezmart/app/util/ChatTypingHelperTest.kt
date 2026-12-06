package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTypingHelperTest {

    @Test
    fun remainingActiveMs_handlesZeroExpiredActiveAndClockSkew() {
        val now = 100_000L
        assertEquals(0L, ChatTypingHelper.remainingActiveMs(0L, now))
        assertEquals(0L, ChatTypingHelper.remainingActiveMs(now - ChatTypingHelper.TYPING_TTL_MS, now))
        assertEquals(0L, ChatTypingHelper.remainingActiveMs(now - 20_000L, now))
        assertEquals(4_500L, ChatTypingHelper.remainingActiveMs(now - 2_000L, now))
        // Reloj remoto ligeramente adelantado respecto al reloj local: mantiene TTL completo
        assertEquals(ChatTypingHelper.TYPING_TTL_MS, ChatTypingHelper.remainingActiveMs(now + 1_500L, now))
    }

    @Test
    fun shouldSendHeartbeat_throttlesContinuousTyping() {
        val start = 50_000L
        assertTrue(ChatTypingHelper.shouldSendHeartbeat(false, 0L, start))
        assertFalse(ChatTypingHelper.shouldSendHeartbeat(true, start, start + 1_000L))
        assertFalse(
            ChatTypingHelper.shouldSendHeartbeat(
                true,
                start,
                start + ChatTypingHelper.HEARTBEAT_INTERVAL_MS - 1L
            )
        )
        assertTrue(
            ChatTypingHelper.shouldSendHeartbeat(
                true,
                start,
                start + ChatTypingHelper.HEARTBEAT_INTERVAL_MS
            )
        )
    }
}
