package com.gomezmart.app.accountswitch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedAccountListTest {

    private fun account(
        uid: String,
        name: String = "Nombre $uid",
        email: String = "$uid@correo.test",
        keyId: String = "key-$uid",
        lastUsedAt: Long = 0L
    ) = SavedAccount(
        uid = uid,
        name = name,
        email = email,
        photoUrl = "",
        keyId = keyId,
        secretCipher = if (keyId.isBlank()) "" else "cipher-$uid",
        secretIv = if (keyId.isBlank()) "" else "iv-$uid",
        addedAt = 1L,
        lastUsedAt = lastUsedAt
    )

    @Test
    fun encodeDecode_roundTrip() {
        val list = listOf(account("a", lastUsedAt = 5), account("b", lastUsedAt = 9))
        assertEquals(list, SavedAccountList.decode(SavedAccountList.encode(list)))
    }

    @Test
    fun decode_badOrEmptyText_givesEmptyList() {
        assertTrue(SavedAccountList.decode(null).isEmpty())
        assertTrue(SavedAccountList.decode("").isEmpty())
        assertTrue(SavedAccountList.decode("esto no es json").isEmpty())
        assertTrue(SavedAccountList.decode("{\"uid\":\"a\"}").isEmpty())
    }

    @Test
    fun decode_skipsEntriesWithoutUidAndDuplicates() {
        val raw = "[{\"uid\":\"\"},{\"uid\":\"a\",\"name\":\"Uno\"},{\"uid\":\"a\",\"name\":\"Otro\"}]"
        val decoded = SavedAccountList.decode(raw)
        assertEquals(1, decoded.size)
        assertEquals("Uno", decoded[0].name)
    }

    @Test
    fun upsert_keepsSavedKeyWhenNewDataHasNone() {
        val list = listOf(account("a", name = "Tienda"))
        val updated = SavedAccountList.upsert(list, account("a", name = "", keyId = "", lastUsedAt = 50))
        val a = updated.single()
        assertEquals("Tienda", a.name)
        assertEquals("key-a", a.keyId)
        assertEquals("cipher-a", a.secretCipher)
        assertEquals("iv-a", a.secretIv)
        assertEquals(50L, a.lastUsedAt)
        assertTrue(a.hasKey)
    }

    @Test
    fun upsert_newKeyReplacesOldOne() {
        val list = listOf(account("a"))
        val fresh = account("a").copy(keyId = "key-nueva", secretCipher = "c2", secretIv = "i2")
        val a = SavedAccountList.upsert(list, fresh).single()
        assertEquals("key-nueva", a.keyId)
        assertEquals("c2", a.secretCipher)
    }

    @Test
    fun upsert_overLimit_dropsLeastRecentlyUsedButNeverTheKeptOne() {
        var list = emptyList<SavedAccount>()
        for (i in 1..SavedAccountList.MAX_ACCOUNTS) {
            list = SavedAccountList.upsert(list, account("u$i", lastUsedAt = i * 10L))
        }
        assertFalse(SavedAccountList.canAddMore(list))
        // La nueva cuenta tiene el uso más antiguo, pero es la que se está guardando: se queda.
        list = SavedAccountList.upsert(list, account("nueva", lastUsedAt = 0L))
        assertEquals(SavedAccountList.MAX_ACCOUNTS, list.size)
        assertTrue(list.any { it.uid == "nueva" })
        assertFalse(list.any { it.uid == "u1" })
    }

    @Test
    fun ordered_activeFirstThenMostRecent() {
        val list = listOf(account("a", lastUsedAt = 1), account("b", lastUsedAt = 30), account("c", lastUsedAt = 20))
        assertEquals(listOf("a", "b", "c"), SavedAccountList.ordered(list, activeUid = "a").map { it.uid })
        assertEquals(listOf("b", "c", "a"), SavedAccountList.ordered(list, activeUid = null).map { it.uid })
    }

    @Test
    fun remove_dropsOnlyThatAccount() {
        val list = listOf(account("a"), account("b"))
        assertEquals(listOf("b"), SavedAccountList.remove(list, "a").map { it.uid })
    }

    @Test
    fun displayName_fallsBackToEmail() {
        assertEquals("x@correo.test", account("x", name = "", email = "x@correo.test").displayName)
        assertEquals("Cuenta", account("x", name = "", email = "").displayName)
    }
}
