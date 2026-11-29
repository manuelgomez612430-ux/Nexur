package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexiTourModeResolverTest {

    @Test
    fun `guest without installed systems gets BUYER_ONLY track and create account CTA`() {
        val result = NexiTourModeResolver.resolve(
            isGuest = true,
            installedSystems = emptyList(),
            fullName = "Modo Invitado"
        )
        assertEquals(NexiTourModeResolver.TourTrack.BUYER_ONLY, result.track)
        assertFalse(result.hasInstalledSystems)
        assertTrue(result.showCreateAccountCta)
        assertEquals("", result.userFirstName)
        assertFalse(NexiTourModeResolver.shouldShowInterfaceButton(emptyList()))
    }

    @Test
    fun `guest with previously installed systems gets WITH_SYSTEMS track and keeps create account CTA`() {
        val systems = listOf(NexiTourModeResolver.SystemKind.PRODUCTS, NexiTourModeResolver.SystemKind.HOTEL)
        val result = NexiTourModeResolver.resolve(
            isGuest = true,
            installedSystems = systems,
            fullName = "Modo Invitado"
        )
        assertEquals(NexiTourModeResolver.TourTrack.WITH_SYSTEMS, result.track)
        assertTrue(result.hasInstalledSystems)
        assertTrue(result.showCreateAccountCta)
        assertEquals("Tienda y Hotel", result.installedSystemsSummary)
        assertTrue(NexiTourModeResolver.shouldShowInterfaceButton(systems))
    }

    @Test
    fun `registered new user without systems gets BUYER_ONLY track with personalized first name`() {
        val result = NexiTourModeResolver.resolve(
            isGuest = false,
            installedSystems = emptyList(),
            fullName = "Manuel Gomez Flores"
        )
        assertEquals(NexiTourModeResolver.TourTrack.BUYER_ONLY, result.track)
        assertFalse(result.hasInstalledSystems)
        assertFalse(result.showCreateAccountCta)
        assertEquals("Manuel", result.userFirstName)
    }

    @Test
    fun `registered user with all three systems gets WITH_SYSTEMS track and clean Spanish list`() {
        val systems = listOf(
            NexiTourModeResolver.SystemKind.PRODUCTS,
            NexiTourModeResolver.SystemKind.HOTEL,
            NexiTourModeResolver.SystemKind.LOANS
        )
        val result = NexiTourModeResolver.resolve(
            isGuest = false,
            installedSystems = systems,
            fullName = "Nahir Culqui Murayari (Dueño)"
        )
        assertEquals(NexiTourModeResolver.TourTrack.WITH_SYSTEMS, result.track)
        assertTrue(result.hasInstalledSystems)
        assertFalse(result.showCreateAccountCta)
        assertEquals("Nahir", result.userFirstName)
        assertEquals("Tienda, Hotel y Préstamos", result.installedSystemsSummary)
    }

    @Test
    fun `extractFirstName ignores placeholders and guest labels`() {
        assertEquals("", NexiTourModeResolver.extractFirstName("Usuario"))
        assertEquals("", NexiTourModeResolver.extractFirstName("Modo Invitado"))
        assertEquals("", NexiTourModeResolver.extractFirstName("Amigo"))
        assertEquals("Luis", NexiTourModeResolver.extractFirstName("  Luis Manuel Gastelu "))
    }

    @Test
    fun `duplicate system entries are deduplicated`() {
        val systems = listOf(
            NexiTourModeResolver.SystemKind.HOTEL,
            NexiTourModeResolver.SystemKind.HOTEL
        )
        val result = NexiTourModeResolver.resolve(
            isGuest = false,
            installedSystems = systems,
            fullName = "Carlos"
        )
        assertEquals(1, result.installedSystems.size)
        assertEquals("Hotel", result.installedSystemsSummary)
    }
}
