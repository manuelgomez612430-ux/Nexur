package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HandlePrivacyTest {

    @Test
    fun `un no amigo no ve el arroba usuario`() {
        assertNull(IdentityGovernanceClient.visibleHandleFor("jelmer.hugo", "Jelmer Hugo", isFriend = false))
    }

    @Test
    fun `un amigo o uno mismo si lo ven`() {
        assertEquals("jelmer.hugo", IdentityGovernanceClient.visibleHandleFor("@jelmer.hugo", "Jelmer Hugo", isFriend = true))
        assertEquals("jelmer.hugo", IdentityGovernanceClient.visibleHandleFor("jelmer.hugo", "Jelmer Hugo", isFriend = false, isSelf = true))
    }

    @Test
    fun `aun entre amigos se oculta si parece un correo`() {
        assertNull(IdentityGovernanceClient.visibleHandleFor("juan.perez123@gmail", "Juan Pérez", isFriend = true))
        assertNull(IdentityGovernanceClient.visibleHandleFor("", "Juan Pérez", isFriend = true))
    }
}
