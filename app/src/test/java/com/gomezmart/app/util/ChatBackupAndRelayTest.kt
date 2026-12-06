package com.gomezmart.app.util

import com.gomezmart.app.data.LocalChatMessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.crypto.AEADBadTagException

class ChatBackupAndRelayTest {

    @Test
    fun backupEncryptionAndCompressionRoundtripWorksAndRejectsWrongUid() {
        val uid = "user_abc_123"
        val repeatedText = "Hola, necesito consultar por un pedido en GoMezMart. ".repeat(40)
        val raw = repeatedText.toByteArray(Charsets.UTF_8)

        val encrypted = ChatBackupManager.encryptAndCompress(uid, raw)
        assertTrue(encrypted.size < raw.size)
        assertEquals('G'.code.toByte(), encrypted[0])
        assertEquals('M'.code.toByte(), encrypted[1])
        assertEquals('B'.code.toByte(), encrypted[2])
        assertEquals('1'.code.toByte(), encrypted[3])

        val restored = ChatBackupManager.decryptAndDecompress(uid, encrypted)
        assertEquals(repeatedText, String(restored, Charsets.UTF_8))

        var failedForWrongUid = false
        try {
            ChatBackupManager.decryptAndDecompress("other_user_999", encrypted)
        } catch (_: AEADBadTagException) {
            failedForWrongUid = true
        }
        assertTrue(failedForWrongUid)
    }

    @Test
    fun backupMediaIsEncryptedWithV2SecretAndOldPlainPhotosStillRestore() {
        val uid = "user_abc_123"
        val secret = ByteArray(32) { it.toByte() }
        val photo = ByteArray(2048) { (it * 7).toByte() } // bytes de una foto cualquiera

        val encrypted = ChatBackupManager.encryptMedia(uid, photo, secret)
        assertEquals('G'.code.toByte(), encrypted[0])
        assertEquals('M'.code.toByte(), encrypted[2])
        assertEquals('2'.code.toByte(), encrypted[3])
        assertTrue(!encrypted.copyOfRange(16, encrypted.size).contentEquals(photo))
        assertTrue(ChatBackupManager.decryptMedia(uid, encrypted, secret).contentEquals(photo))

        // Por defecto se rechazan payloads sin cabecera cifrada GMM2 (previene degradación a texto plano).
        var rejectedPlain = false
        try { ChatBackupManager.decryptMedia(uid, photo, secret) } catch (_: IllegalArgumentException) { rejectedPlain = true }
        assertTrue(rejectedPlain)

        // Foto antigua sin cifrar solo se acepta con bandera explícita de migración heredada.
        assertTrue(ChatBackupManager.decryptMedia(uid, photo, null, allowLegacyPlaintext = true).contentEquals(photo))

        // Respaldo de texto sin cabecera cifrada GMB1/GMB2 también se rechaza.
        var rejectedPlainText = false
        try {
            ChatBackupManager.decryptAndDecompress(uid, "texto sin cifrar".toByteArray(Charsets.UTF_8), secret)
        } catch (_: IllegalArgumentException) {
            rejectedPlainText = true
        }
        assertTrue(rejectedPlainText)

        // Sin secreto o con otro uid/secreto no se abre.
        var noSecret = false
        try { ChatBackupManager.decryptMedia(uid, encrypted, null) } catch (_: IllegalStateException) { noSecret = true }
        assertTrue(noSecret)
        var wrongUid = false
        try { ChatBackupManager.decryptMedia("otro_uid", encrypted, secret) } catch (_: AEADBadTagException) { wrongUid = true }
        assertTrue(wrongUid)
    }

    @Test
    fun backupV2RequiresUserSecretAndCannotBeOpenedWithUidAlone() {
        val uid = "user_abc_123"
        val secret = ByteArray(32) { it.toByte() }
        val otherSecret = ByteArray(32) { (it + 1).toByte() }
        val raw = "Mensaje privado de prueba. ".repeat(20).toByteArray(Charsets.UTF_8)

        val encrypted = ChatBackupManager.encryptAndCompress(uid, raw, secret)
        assertEquals('2'.code.toByte(), encrypted[3])
        assertEquals(String(raw, Charsets.UTF_8), String(ChatBackupManager.decryptAndDecompress(uid, encrypted, secret), Charsets.UTF_8))

        // Sin secreto (lo único que tendría un tercero que conoce el uid) no se puede abrir.
        var failedWithoutSecret = false
        try {
            ChatBackupManager.decryptAndDecompress(uid, encrypted)
        } catch (_: IllegalStateException) {
            failedWithoutSecret = true
        }
        assertTrue(failedWithoutSecret)

        var failedWithWrongSecret = false
        try {
            ChatBackupManager.decryptAndDecompress(uid, encrypted, otherSecret)
        } catch (_: AEADBadTagException) {
            failedWithWrongSecret = true
        }
        assertTrue(failedWithWrongSecret)
    }

    @Test
    fun legacyV1BackupStillRestoresWhenUserHasSecret() {
        val uid = "user_abc_123"
        val raw = "copia antigua".toByteArray(Charsets.UTF_8)
        val legacy = ChatBackupManager.encryptAndCompress(uid, raw)
        val restored = ChatBackupManager.decryptAndDecompress(uid, legacy, ByteArray(32))
        assertEquals("copia antigua", String(restored, Charsets.UTF_8))
    }

    @Test
    fun billingManagerCloudLimitsMatchSubscriptionTiers() {
        assertEquals(15L * 1024L * 1024L, BillingManager.getCloudLimitBytes(BillingManager.TIER_FREE))
        assertEquals(250L * 1024L * 1024L, BillingManager.getCloudLimitBytes(BillingManager.TIER_PRO_15))
        assertEquals(1500L * 1024L * 1024L, BillingManager.getCloudLimitBytes(BillingManager.TIER_VIP_30))
    }

    @Test
    fun directChatIdIsDeterministicAcrossParticipants() {
        val ab = ChatRelayManager.buildDirectChatId("uid_alpha", "uid_zeta")
        val ba = ChatRelayManager.buildDirectChatId("uid_zeta", "uid_alpha")
        assertEquals("uid_alpha_uid_zeta", ab)
        assertEquals(ab, ba)
        assertNotEquals("", ab)
    }

    @Test
    fun localMessageMapsDeliveryStatusCorrectly() {
        val msg = LocalChatMessageEntity(
            ownerUid = "u1",
            id = "m1",
            chatId = "u1_u2",
            senderId = "u1",
            messageText = "Listo",
            deliveryStatus = "READ"
        ).toChatMessage()
        assertTrue(msg.isRead)
        assertEquals("READ", msg.deliveryStatus)
    }
}
