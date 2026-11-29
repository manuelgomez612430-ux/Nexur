package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountRoleResolverTest {

    @Test
    fun accountWithNoBusinessAndNoCollaborationsIsBuyer() {
        val role = AccountRoleResolver.resolveCanonicalRole(
            ownedBusinesses = emptyList(),
            collaborations = emptyList(),
            uid = "u1"
        )
        assertEquals(AccountRoleResolver.AccountRole.BUYER, role.accountRole)
        assertEquals("Comprador", role.roleLabel)
        assertEquals("COMPRADOR", role.roleShortLabel)
        assertFalse(role.isBusiness)
        assertFalse(role.hasPublishedStore)
        assertEquals(0, role.ownedBusinessCount)
        assertEquals(0, role.privateBusinessCount)
        assertEquals(0, role.publishedStoresCount)
    }

    @Test
    fun privateOrUnpublishedBusinessKeepsBuyerPublicRoleUntilPublished() {
        // Opción A: mientras el negocio se administra en privado o está en borrador/pausado
        // (isOnline = false), el rol público es Comprador y no expone tienda visitable.
        val offlineHotel = AccountRoleResolver.OwnedBusinessSummary(
            businessType = "HOTEL",
            name = "Hospedaje Ysabel I",
            logoUrl = "https://cdn.example/ysabel.png",
            isOnline = false
        )
        val role = AccountRoleResolver.resolveCanonicalRole(
            ownedBusinesses = listOf(offlineHotel),
            collaborations = emptyList(),
            uid = "u_hotel"
        )
        assertEquals(AccountRoleResolver.AccountRole.BUYER, role.accountRole)
        assertEquals("Comprador", role.roleLabel)
        assertEquals("", role.primaryBusinessType)
        assertEquals("", role.primaryBusinessOwnerUid)
        assertFalse(role.primaryBusinessOnline)
        assertFalse(role.hasPublishedStore)
        assertFalse(role.isBusiness)
        assertEquals(1, role.ownedBusinessCount)
        assertEquals(1, role.privateBusinessCount)
        assertEquals(0, role.publishedStoresCount)
    }

    @Test
    fun publishedBusinessPromotesToOwnerWithExactStoreRoutingMetadata() {
        val onlineHotel = AccountRoleResolver.OwnedBusinessSummary(
            businessType = "HOTEL",
            name = "Hospedaje Ysabel I",
            logoUrl = "https://cdn.example/ysabel.png",
            isOnline = true
        )
        val role = AccountRoleResolver.resolveCanonicalRole(
            ownedBusinesses = listOf(onlineHotel),
            collaborations = emptyList(),
            uid = "u_hotel"
        )
        assertEquals(AccountRoleResolver.AccountRole.BUSINESS_OWNER, role.accountRole)
        assertEquals("Dueño de Hospedaje Ysabel I", role.roleLabel)
        assertEquals("HOTEL", role.primaryBusinessType)
        assertEquals("Hospedaje Ysabel I", role.primaryBusinessName)
        assertEquals("u_hotel", role.primaryBusinessOwnerUid)
        assertTrue(role.primaryBusinessOnline)
        assertTrue(role.hasPublishedStore)
        assertTrue(role.isBusiness)
        assertEquals(1, role.publishedStoresCount)
        assertEquals(0, role.privateBusinessCount)
    }

    @Test
    fun bannedStoreDoesNotPromoteToPublicOwner() {
        val bannedStore = AccountRoleResolver.OwnedBusinessSummary(
            businessType = "PRODUCTS",
            name = "Comercial Gomez",
            isOnline = true,
            isBanned = true
        )
        val role = AccountRoleResolver.resolveCanonicalRole(
            ownedBusinesses = listOf(bannedStore),
            uid = "u_banned"
        )
        assertEquals(AccountRoleResolver.AccountRole.BUYER, role.accountRole)
        assertFalse(role.hasPublishedStore)
        assertEquals(0, role.publishedStoresCount)
    }

    @Test
    fun publishedBusinessOwnerTakesPriorityOverCollaboratorRole() {
        val owned = listOf(
            AccountRoleResolver.OwnedBusinessSummary("HOTEL", "Hospedaje Ysabel I", isOnline = true)
        )
        val collabs = listOf(
            AccountRoleResolver.CollabBusinessSummary("owner_2", "PRODUCTS", "Bodega Central", "CAJERO", isOnline = true)
        )
        val role = AccountRoleResolver.resolveCanonicalRole(owned, collabs, uid = "u_multi")
        assertEquals(AccountRoleResolver.AccountRole.BUSINESS_OWNER, role.accountRole)
        assertEquals("Dueño de Hospedaje Ysabel I", role.roleLabel)
        assertEquals("u_multi", role.primaryBusinessOwnerUid)
        assertEquals(1, role.ownedBusinessCount)
        assertEquals(1, role.activeCollabCount)
    }

    @Test
    fun multipleBusinessesOnlyConsiderPublishedStoresForPublicRole() {
        val hotelOffline = AccountRoleResolver.OwnedBusinessSummary("HOTEL", "Hotel Andino", isOnline = false)
        val storeOnline = AccountRoleResolver.OwnedBusinessSummary("PRODUCTS", "Bodega Norte", isOnline = true)

        // Aunque el usuario prefiera HOTEL, si HOTEL está privado/pausado y PRODUCTS sí está publicado,
        // el rol público refleja el negocio realmente publicado (Bodega Norte).
        val autoRole = AccountRoleResolver.resolveCanonicalRole(
            ownedBusinesses = listOf(hotelOffline, storeOnline),
            preferredBusinessType = "HOTEL",
            uid = "u_both"
        )
        assertEquals("Dueño de Bodega Norte", autoRole.roleLabel)
        assertEquals("PRODUCTS", autoRole.primaryBusinessType)
        assertEquals(1, autoRole.publishedStoresCount)
        assertEquals(1, autoRole.privateBusinessCount)
        assertEquals(2, autoRole.ownedBusinessCount)

        // Si ambos están publicados, respeta la preferencia explícita del usuario
        val bothOnline = AccountRoleResolver.resolveCanonicalRole(
            ownedBusinesses = listOf(hotelOffline.copy(isOnline = true), storeOnline),
            preferredBusinessType = "HOTEL",
            uid = "u_both"
        )
        assertEquals("Dueño de Hotel Andino", bothOnline.roleLabel)
        assertEquals("HOTEL", bothOnline.primaryBusinessType)
        assertEquals(2, bothOnline.publishedStoresCount)
    }

    @Test
    fun collaboratorStoreLinkOnlyEnabledWhenOwnersStoreIsPublished() {
        val offlineCollab = AccountRoleResolver.CollabBusinessSummary(
            ownerId = "owner_99",
            businessType = "LOANS",
            businessName = "Créditos Lima",
            role = "GESTOR",
            isOnline = false
        )
        val roleOffline = AccountRoleResolver.resolveCanonicalRole(
            ownedBusinesses = emptyList(),
            collaborations = listOf(offlineCollab)
        )
        assertEquals(AccountRoleResolver.AccountRole.COLLABORATOR, roleOffline.accountRole)
        assertEquals("Colaborador en Créditos Lima", roleOffline.roleLabel)
        assertFalse(roleOffline.hasPublishedStore)
        assertEquals("", roleOffline.primaryBusinessOwnerUid)

        val roleOnline = AccountRoleResolver.resolveCanonicalRole(
            ownedBusinesses = emptyList(),
            collaborations = listOf(offlineCollab.copy(isOnline = true))
        )
        assertEquals(AccountRoleResolver.AccountRole.COLLABORATOR, roleOnline.accountRole)
        assertTrue(roleOnline.hasPublishedStore)
        assertEquals("owner_99", roleOnline.primaryBusinessOwnerUid)
        assertEquals("LOANS", roleOnline.primaryBusinessType)
    }

    @Test
    fun genericSystemFallbackNamesAreRejectedEvenWhenOnline() {
        val genericLabels = listOf(
            "Sistema de Tienda",
            "Sistema de Préstamos",
            "Sistema de Prestamos",
            "Sistema de Hospedaje",
            "Tienda de Productos",
            "Hospedaje y Hotel",
            "Hospedaje y Turismo",
            "Servicios de Préstamos",
            "Mi Tienda",
            "Mi Negocio",
            "Nombre del negocio",
            "Tienda GoMezMart",
            "  "
        )
        for (label in genericLabels) {
            assertFalse(
                "El nombre genérico '$label' no debe considerarse negocio configurado",
                AccountRoleResolver.isMeaningfulBusinessName(label)
            )
        }

        assertTrue(AccountRoleResolver.isMeaningfulBusinessName("Hospedaje Ysabel - Requena, Perú"))
        assertTrue(AccountRoleResolver.isMeaningfulBusinessName("Comercial Gomez"))

        val unconfiguredSystems = listOf(
            AccountRoleResolver.OwnedBusinessSummary("LOANS", "Sistema de Préstamos", isOnline = true),
            AccountRoleResolver.OwnedBusinessSummary("PRODUCTS", "Sistema de Tienda", isOnline = true)
        )
        val role = AccountRoleResolver.resolveCanonicalRole(unconfiguredSystems, emptyList(), uid = "u_gen")
        assertEquals(AccountRoleResolver.AccountRole.BUYER, role.accountRole)
        assertEquals("Comprador", role.roleLabel)
        assertFalse(role.hasPublishedStore)
        assertEquals(0, role.ownedBusinessCount)
    }
}
