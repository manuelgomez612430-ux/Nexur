package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalUserIdentityResolverTest {

    @Test
    fun `users doc with updated name and stale legacy displayName resolves updated name`() {
        // Caso exacto del bug: users/{uid} tenía name/user_full_name actualizados y displayName obsoleto
        val resolved = CanonicalUserIdentityResolver.resolveFromUserFields(
            name = "Manuel Gomez Flores",
            userFullName = "Manuel Gomez Flores",
            fullName = "Manuel Gomez",
            displayName = "Manuel Gomez"
        )
        assertEquals("Manuel Gomez Flores", resolved)
    }

    @Test
    fun `user_directory doc prioritizes canonical displayName projected by backend`() {
        val resolved = CanonicalUserIdentityResolver.resolveFromDirectoryFields(
            displayName = "Manuel Gomez Flores",
            name = "Manuel Gomez",
            userFullName = "Manuel Gomez",
            fullName = "Manuel Gomez"
        )
        assertEquals("Manuel Gomez Flores", resolved)
    }

    @Test
    fun `peer resolution prioritizes directory over user root and ignores stale fallback`() {
        val resolved = CanonicalUserIdentityResolver.resolveBestPeerName(
            directoryName = "Manuel Gomez Flores",
            userRootName = "Manuel Gomez",
            fallbackName = "Comercial Gomez",
            title = "Dueño de Comercial Gomez"
        )
        assertEquals("Manuel Gomez Flores", resolved)
    }

    @Test
    fun `peer resolution avoids store name overwriting real person name`() {
        val resolved = CanonicalUserIdentityResolver.resolveBestPeerName(
            directoryName = null,
            userRootName = "Comercial Gomez",
            fallbackName = "Manuel Gomez Flores",
            title = "Dueño de Comercial Gomez"
        )
        assertEquals("Manuel Gomez Flores", resolved)
    }

    @Test
    fun `placeholder names are skipped in favor of real name`() {
        val resolved = CanonicalUserIdentityResolver.resolveFromUserFields(
            name = "Usuario",
            userFullName = "Amigo",
            fullName = "Manuel Gomez Flores",
            displayName = "Chat"
        )
        assertEquals("Manuel Gomez Flores", resolved)
    }

    @Test
    fun `clean display name removes legacy role suffixes in parentheses`() {
        val resolved = CanonicalUserIdentityResolver.resolveFromUserFields(
            name = "Manuel Gomez Flores (Dueño)",
            displayName = "Manuel Gomez"
        )
        assertEquals("Manuel Gomez Flores", resolved)
    }

    @Test
    fun `buildCanonicalNameFields writes all four synchronized aliases`() {
        val fields = CanonicalUserIdentityResolver.buildCanonicalNameFields("  Manuel Gomez Flores (Admin) ")
        assertEquals(4, fields.size)
        assertEquals("Manuel Gomez Flores", fields["name"])
        assertEquals("Manuel Gomez Flores", fields["user_full_name"])
        assertEquals("Manuel Gomez Flores", fields["displayName"])
        assertEquals("Manuel Gomez Flores", fields["fullName"])
    }

    @Test
    fun `buildCanonicalNameFields returns empty map for placeholders`() {
        assertTrue(CanonicalUserIdentityResolver.buildCanonicalNameFields("Usuario").isEmpty())
        assertTrue(CanonicalUserIdentityResolver.buildCanonicalNameFields("Amigo").isEmpty())
        assertTrue(CanonicalUserIdentityResolver.buildCanonicalNameFields("   ").isEmpty())
        assertFalse(CanonicalUserIdentityResolver.isUsablePersonName("Chat"))
    }

    @Test
    fun `UserProfileSyncHelper buildSafePartialPayload emits all four canonical name fields`() {
        val payload = UserProfileSyncHelper.buildSafePartialPayload(
            fullName = "Manuel Gomez Flores",
            now = 123456L
        )
        assertEquals("Manuel Gomez Flores", payload["name"])
        assertEquals("Manuel Gomez Flores", payload["user_full_name"])
        assertEquals("Manuel Gomez Flores", payload["displayName"])
        assertEquals("Manuel Gomez Flores", payload["fullName"])
    }

    @Test
    fun `resolveFromMap respects directory vs user priority`() {
        val splitBrainMap = mapOf<String, Any?>(
            "name" to "Manuel Gomez Flores",
            "user_full_name" to "Manuel Gomez Flores",
            "displayName" to "Manuel Gomez"
        )
        assertEquals("Manuel Gomez Flores", CanonicalUserIdentityResolver.resolveFromMap(splitBrainMap, isDirectoryDoc = false))
        assertEquals("Manuel Gomez", CanonicalUserIdentityResolver.resolveFromMap(splitBrainMap, isDirectoryDoc = true))
    }
}
