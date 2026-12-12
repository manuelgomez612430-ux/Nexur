package com.gomezmart.app.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

class PrivateStorageRoutingTest {

    @Test
    fun chatsBackupsAndReports_arePrivate() {
        assertTrue(PrivateStorageRouting.isPrivatePath("chat_backups/uid1/chats_text.json.gz"))
        assertTrue(PrivateStorageRouting.isPrivatePath("chat_images/uid1/order9/a.jpg"))
        assertTrue(PrivateStorageRouting.isPrivatePath("temp_chat_media/uid1/uid2/c_m.webp"))
        assertTrue(PrivateStorageRouting.isPrivatePath("reports/uid1/errors/1.jpg"))
    }

    @Test
    fun catalogPhotos_stayPublic() {
        assertFalse(PrivateStorageRouting.isPrivatePath("users/uid1/products/p.webp"))
        assertFalse(PrivateStorageRouting.isPrivatePath("logos/uid1/PRODUCTS.png"))
        assertFalse(PrivateStorageRouting.isPrivatePath("covers/uid1/HOTEL.png"))
        assertFalse(PrivateStorageRouting.isPrivatePath("profiles/uid1/me.jpg"))
        assertFalse(PrivateStorageRouting.isPrivatePath("sections/uid1/x.png"))
        // Un prefijo parecido no cuenta.
        assertFalse(PrivateStorageRouting.isPrivatePath("users/chat_images/x.jpg"))
    }

    @Test
    fun signedUrlLifetime_matchesUse() {
        assertEquals(30.days, PrivateStorageRouting.signedUrlLifetime("temp_chat_media/a/b/c.webp"))
        assertEquals(365.days, PrivateStorageRouting.signedUrlLifetime("chat_images/a/o/c.jpg"))
        assertEquals(365.days, PrivateStorageRouting.signedUrlLifetime("reports/a/errors/1.jpg"))
        assertEquals(1.hours, PrivateStorageRouting.signedUrlLifetime("chat_backups/a/chats_text.json.gz"))
    }

    @Test
    fun notReady_detectsMissingBucketAndMissingPolicies() {
        assertTrue(PrivateStorageRouting.isPrivateBucketNotReady(400, "Bucket not found"))
        assertTrue(PrivateStorageRouting.isPrivateBucketNotReady(404, "bucket gomezmart-privado"))
        assertTrue(PrivateStorageRouting.isPrivateBucketNotReady(403, "new row violates row-level security policy"))
        assertFalse(PrivateStorageRouting.isPrivateBucketNotReady(null, "timeout"))
        assertFalse(PrivateStorageRouting.isPrivateBucketNotReady(500, "Internal error"))
    }

}
