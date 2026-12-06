package com.gomezmart.app.util

import com.gomezmart.app.network.SupabaseManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityHardeningTest {

    @Test
    fun securityPinStore_hashesWithRandomSaltAndVerifiesCorrectly() {
        val hash1 = SecurityPinStore.hashPin("4829")
        val hash2 = SecurityPinStore.hashPin("4829")

        assertTrue(hash1.startsWith("pbkdf2v1:"))
        assertNotEquals(hash1, hash2)
        assertFalse(hash1.contains("4829"))

        assertTrue(SecurityPinStore.verifyHash("4829", hash1))
        assertTrue(SecurityPinStore.verifyHash("4829", hash2))
        assertFalse(SecurityPinStore.verifyHash("0000", hash1))
        assertFalse(SecurityPinStore.verifyHash("4829", "4829"))
    }

    @Test
    fun supabaseManager_rejectsUnsafeStoragePaths() {
        assertTrue(SupabaseManager.isSafeStoragePath("chat_backups/uid123/chats_text.json.gz"))
        assertTrue(SupabaseManager.isSafeStoragePath("temp_chat_media/uid123/img.jpg"))

        assertFalse(SupabaseManager.isSafeStoragePath(""))
        assertFalse(SupabaseManager.isSafeStoragePath("/chat_backups/uid123/a.gz"))
        assertFalse(SupabaseManager.isSafeStoragePath("chat_backups/../other/a.gz"))
        assertFalse(SupabaseManager.isSafeStoragePath("chat_backups/%2e%2e/other/a.gz"))
        assertFalse(SupabaseManager.isSafeStoragePath("chat_backups\\uid123\\a.gz"))
    }

    @Test
    fun nexiAiAgent_masksGuestPiiTail() {
        assertEquals("-", NexiAiAgent.maskPiiTail(""))
        assertEquals("-", NexiAiAgent.maskPiiTail(null))
        assertEquals("***", NexiAiAgent.maskPiiTail("123"))
        assertEquals("***678", NexiAiAgent.maskPiiTail("12345678"))
        assertEquals("***321", NexiAiAgent.maskPiiTail("987654321"))
    }

    @Test
    fun billingManager_dropsToFreeWhenPlaySubscriptionExpiresAndNoCourtesyOrVerified() {
        val now = 2_000_000L
        val tier = BillingManager.resolveEffectiveTier(
            revoked = false,
            courtesyTier = null,
            courtesyExpiresAt = 0L,
            verifiedTier = BillingManager.TIER_PRO_15,
            verifiedExpiresAt = now - 10_000L,
            hasPlaySub = false,
            localSubTier = BillingManager.TIER_PRO_15,
            nowMs = now
        )
        assertEquals(BillingManager.TIER_FREE, tier)
    }

    @Test
    fun pinCifradoConSha1ParaAndroid7SeVerifica() {
        val hash = SecurityPinStore.hashPinWith("4829", useSha256 = false)
        assertTrue(hash.startsWith("pbkdf2s1v1:"))
        assertTrue(SecurityPinStore.verifyHash("4829", hash))
        assertFalse(SecurityPinStore.verifyHash("1111", hash))
    }
}
