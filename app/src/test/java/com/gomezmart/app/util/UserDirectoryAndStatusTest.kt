package com.gomezmart.app.util

import com.gomezmart.app.data.LocalChatMessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserDirectoryAndStatusTest {

    @Test
    fun distinctUidsWithIdenticalOrPrefixNamesAreNeverMerged() {
        // Dos personas reales con exactamente el mismo nombre y apellido
        assertFalse(
            UserDeduplicationHelper.isSamePerson(
                uid1 = "uid_user_1",
                name1 = "Juan Pérez",
                email1 = "juan1@gmail.com",
                phone1 = "987654321",
                uid2 = "uid_user_2",
                name2 = "Juan Pérez",
                email2 = "juan2@gmail.com",
                phone2 = "912345678"
            )
        )

        // Dos cuentas distintas donde un nombre es prefijo del otro (antes causaba ocultamiento masivo)
        assertFalse(
            UserDeduplicationHelper.isSamePerson(
                uid1 = "uid_willyam_a",
                name1 = "Willyam",
                email1 = "w1@nexur.app",
                uid2 = "uid_willyam_b",
                name2 = "Willyam Gómez",
                email2 = "w2@nexur.app"
            )
        )

        // Mismo UID siempre representa la misma cuenta aunque haya cambiado de nombre
        assertTrue(
            UserDeduplicationHelper.isSamePerson(
                uid1 = "uid_same_001",
                name1 = "María",
                uid2 = "uid_same_001",
                name2 = "María López"
            )
        )

        // Registro legacy sin UID pero con el mismo correo sí se fusiona
        assertTrue(
            UserDeduplicationHelper.isSamePerson(
                uid1 = "",
                name1 = "Carlos",
                email1 = "Carlos@Example.com",
                uid2 = "uid_carlos",
                name2 = "Carlos Ruiz",
                email2 = "carlos@example.com"
            )
        )
    }

    @Test
    fun searchNormalizationAndPrefixesCoverAccentsWithoutLeakingEmail() {
        assertEquals("jose maria", UserProfileSyncHelper.normalizeForSearch("  José   María (Admin) "))

        val prefixes = UserProfileSyncHelper.buildSearchPrefixes("José María", "josem99@gmail.com")
        assertTrue(prefixes.contains("j"))
        assertTrue(prefixes.contains("jos"))
        assertTrue(prefixes.contains("jose"))
        assertTrue(prefixes.contains("mar"))
        assertTrue(prefixes.contains("maria"))
        assertTrue(prefixes.contains("jose m"))
        assertFalse(prefixes.contains("josem99"))
    }

    @Test
    fun nestedStatusPayloadUsesRealMapsWithoutDotNotationKeys() {
        val payload = ChatRelayManager.buildNestedStatusPayload(
            participants = listOf("uid_b", "uid_a"),
            deliveredByUid = "uid_b" to 1700000005000L,
            readByUid = "uid_b" to 1700000009000L,
            requestStatus = "ACCEPTED",
            lastMessageAt = 1700000001000L
        )

        // Ninguna clave con punto (el bug anterior de Firestore set(merge) que rompía los checks azules)
        assertTrue(payload.keys.none { it.contains(".") })

        assertEquals(listOf("uid_a", "uid_b"), payload["participants"])

        val deliveredMap = payload["lastDeliveredAt"] as? Map<*, *>
        assertNotNull(deliveredMap)
        assertEquals(1700000005000L, deliveredMap?.get("uid_b"))

        val readMap = payload["lastReadAt"] as? Map<*, *>
        assertNotNull(readMap)
        assertEquals(1700000009000L, readMap?.get("uid_b"))
    }

    @Test
    fun clockSkewCompensationPreventsMissedDeliveryOrReadTicks() {
        val senderMsgTimestamp = 1_750_000_600_000L
        // Reloj del receptor atrasado 5 minutos respecto al emisor
        val receiverLocalNow = senderMsgTimestamp - 300_000L

        val safeAck = ChatRelayManager.computeClockSkewSafeAckTimestamp(
            messageTimestamp = senderMsgTimestamp,
            localNowMs = receiverLocalNow
        )

        assertTrue(safeAck >= senderMsgTimestamp)
        assertEquals(senderMsgTimestamp, safeAck)

        // Con ese ACK seguro, el emisor siempre promociona el tick a DELIVERED y luego a READ
        val delivered = ChatRelayManager.resolveMonotonicStatus(
            currentStatus = "SENT",
            messageTimestamp = senderMsgTimestamp,
            otherDeliveredAt = safeAck,
            otherReadAt = 0L
        )
        assertEquals("DELIVERED", delivered)

        val read = ChatRelayManager.resolveMonotonicStatus(
            currentStatus = delivered,
            messageTimestamp = senderMsgTimestamp,
            otherDeliveredAt = safeAck,
            otherReadAt = safeAck
        )
        assertEquals("READ", read)
    }

    @Test
    fun deliveryStatusTransitionsAreStrictlyMonotonic() {
        val msgTs = 1_750_000_000_000L

        // PENDING -> SENT -> DELIVERED -> READ
        assertEquals("PENDING", LocalChatMessageEntity(ownerUid = "u1", id = "m1", chatId = "u1_u2", senderId = "u1").deliveryStatus)

        val afterDelivered = ChatRelayManager.resolveMonotonicStatus("SENT", msgTs, msgTs, 0L)
        assertEquals("DELIVERED", afterDelivered)

        val afterRead = ChatRelayManager.resolveMonotonicStatus(afterDelivered, msgTs, msgTs, msgTs)
        assertEquals("READ", afterRead)

        // Nunca retrocede de READ a DELIVERED ni a SENT aunque llegue un snapshot atrasado
        assertEquals("READ", ChatRelayManager.resolveMonotonicStatus("READ", msgTs, msgTs, 0L))
        assertEquals("READ", ChatRelayManager.resolveMonotonicStatus("READ", msgTs, 0L, 0L))
        assertEquals("DELIVERED", ChatRelayManager.resolveMonotonicStatus("DELIVERED", msgTs, 0L, 0L))
    }

    @Test
    fun identityGovernanceNormalizesPhonesToCanonicalE164() {
        // Perú 9 dígitos locales -> +51
        assertEquals("+51912345678", IdentityGovernanceClient.normalizePhoneE164("912 345 678"))
        assertEquals("+51912345678", IdentityGovernanceClient.normalizePhoneE164("912-345-678"))
        assertEquals("+51912345678", IdentityGovernanceClient.normalizePhoneE164("+51 912 345 678"))
        assertEquals("+51912345678", IdentityGovernanceClient.normalizePhoneE164("0051 912345678"))
        assertEquals("+51912345678", IdentityGovernanceClient.normalizePhoneE164("51912345678"))

        // Otros países con + explícito
        assertEquals("+14155550199", IdentityGovernanceClient.normalizePhoneE164("+1 (415) 555-0199"))

        // Entradas inválidas o vacías
        assertEquals("", IdentityGovernanceClient.normalizePhoneE164(""))
        assertEquals("", IdentityGovernanceClient.normalizePhoneE164("123"))
    }

    @Test
    fun identityGovernanceValidatesAndGeneratesHandlesDeterministically() {
        assertTrue(IdentityGovernanceClient.isValidUsername("manuel.gomez"))
        assertTrue(IdentityGovernanceClient.isValidUsername("@manuel.gomez.flores"))
        assertTrue(IdentityGovernanceClient.isValidUsername("willyam_2026"))

        assertFalse(IdentityGovernanceClient.isValidUsername("ab")) // demasiado corto
        assertFalse(IdentityGovernanceClient.isValidUsername(".manuel")) // inicia con punto
        assertFalse(IdentityGovernanceClient.isValidUsername("manuel..gomez")) // doble punto
        assertFalse(IdentityGovernanceClient.isValidUsername("manuel gomez")) // espacio

        assertEquals(
            "manuel.gomez.flores",
            IdentityGovernanceClient.generateBaseUsername("Manuel Gómez Flores", "mg@gmail.com", "uid123")
        )
        assertEquals(
            "jose.maria",
            IdentityGovernanceClient.generateBaseUsername("  José   María ", null, "uid123")
        )
    }

    @Test
    fun directoryAndChatEntitiesDefaultToActiveIdentityStatus() {
        val dirUser = com.gomezmart.app.data.DirectoryUserEntity(
            uid = "uid_real_28_chars_1234567890",
            displayName = "Manuel Gomez",
            nameNormalized = "manuel gomez",
            username = "manuel.gomez"
        )
        assertEquals("ACTIVE", dirUser.accountStatus)
        assertEquals("manuel.gomez", dirUser.username)
        assertEquals("", dirUser.mergedIntoUid)

        val localChat = com.gomezmart.app.data.LocalChatEntity(
            ownerUid = "me",
            chatId = "me_other",
            otherUid = "other"
        )
        assertEquals("ACTIVE", localChat.otherAccountStatus)
        assertEquals("", localChat.otherUsername)
        assertEquals("", localChat.mergedIntoUid)
    }

    @Test
    fun safePartialProfilePayloadNeverOverwritesWithBlankOrAuthorityFields() {
        val payload = UserProfileSyncHelper.buildSafePartialPayload(
            fullName = "Usuario GoMezMart", // placeholder -> debe omitirse
            email = "   ",                  // vacío -> debe omitirse
            phone = "",                     // vacío sin allowClearPhone -> debe omitirse
            photoUrl = "",                  // vacío -> debe omitirse
            businessTitle = "Dueño de Mi Tienda",
            extraFields = mapOf(
                "is_banned" to false,
                "accountStatus" to "DELETED",
                "username" to "hacked",
                "country_code" to "PE"
            ),
            now = 1_750_000_000_000L
        )

        assertFalse(payload.containsKey("name"))
        assertFalse(payload.containsKey("email"))
        assertFalse(payload.containsKey("phone"))
        assertFalse(payload.containsKey("photoUrl"))
        assertFalse(payload.containsKey("is_banned"))
        assertFalse(payload.containsKey("accountStatus"))
        assertFalse(payload.containsKey("username"))

        assertEquals("Dueño de Mi Tienda", payload["businessTitle"])
        assertEquals("PE", payload["country_code"])
        assertEquals(1_750_000_000_000L, payload["updatedAt"])
    }

    @Test
    fun safePartialProfilePayloadNormalizesPhoneAndHonorsExplicitClears() {
        val payloadWithPhone = UserProfileSyncHelper.buildSafePartialPayload(
            fullName = "Willyam Gómez",
            phone = "987 654 321",
            dni = "",
            address = "",
            allowClearDniAndAddress = true,
            now = 1_750_000_000_123L
        )
        assertEquals("Willyam Gómez", payloadWithPhone["name"])
        assertEquals("Willyam Gómez", payloadWithPhone["user_full_name"])
        assertEquals("+51987654321", payloadWithPhone["phone"])
        assertEquals("+51987654321", payloadWithPhone["user_phone"])
        assertEquals("+51987654321", payloadWithPhone["phoneE164"])
        assertEquals("", payloadWithPhone["dni"])
        assertEquals("", payloadWithPhone["address"])

        val payloadClearPhone = UserProfileSyncHelper.buildSafePartialPayload(
            phone = "",
            allowClearPhone = true,
            now = 1_750_000_000_456L
        )
        assertEquals("", payloadClearPhone["phone"])
        assertEquals("", payloadClearPhone["phoneE164"])
    }
}
