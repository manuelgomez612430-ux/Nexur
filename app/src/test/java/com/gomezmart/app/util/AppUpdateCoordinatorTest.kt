package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateCoordinatorTest {

    @Test
    fun offlineDevice_neverRunsAutoCheck() {
        val allowed = AppUpdatePolicy.shouldRunAutoCheck(
            isOnlineValidated = false,
            isBlockingRemoteDialogActive = false,
            isDismissedInCurrentSession = false,
            isPromptCurrentlyShowing = false,
            isCheckInFlight = false,
            lastCheckAttemptMs = 0L,
            nowMs = 100_000L
        )
        assertFalse(allowed)
    }

    @Test
    fun blockingMinVersionOrMaintenanceDialog_suppressesDuplicateUpdatePrompt() {
        val allowed = AppUpdatePolicy.shouldRunAutoCheck(
            isOnlineValidated = true,
            isBlockingRemoteDialogActive = true,
            isDismissedInCurrentSession = false,
            isPromptCurrentlyShowing = false,
            isCheckInFlight = false,
            lastCheckAttemptMs = 0L,
            nowMs = 100_000L
        )
        assertFalse(allowed)
    }

    @Test
    fun dismissedInSession_doesNotNagAcrossScreens() {
        val allowed = AppUpdatePolicy.shouldRunAutoCheck(
            isOnlineValidated = true,
            isBlockingRemoteDialogActive = false,
            isDismissedInCurrentSession = true,
            isPromptCurrentlyShowing = false,
            isCheckInFlight = false,
            lastCheckAttemptMs = 0L,
            nowMs = 100_000L
        )
        assertFalse(allowed)
    }

    @Test
    fun rapidCheckWithinRetryCooldown_isThrottled() {
        val allowed = AppUpdatePolicy.shouldRunAutoCheck(
            isOnlineValidated = true,
            isBlockingRemoteDialogActive = false,
            isDismissedInCurrentSession = false,
            isPromptCurrentlyShowing = false,
            isCheckInFlight = false,
            lastCheckAttemptMs = 95_000L,
            nowMs = 100_000L
        )
        assertFalse(allowed)
    }

    @Test
    fun onlineCleanSession_allowsAutoCheck() {
        val allowed = AppUpdatePolicy.shouldRunAutoCheck(
            isOnlineValidated = true,
            isBlockingRemoteDialogActive = false,
            isDismissedInCurrentSession = false,
            isPromptCurrentlyShowing = false,
            isCheckInFlight = false,
            lastCheckAttemptMs = 0L,
            nowMs = 100_000L
        )
        assertTrue(allowed)
    }

    @Test
    fun sessionReset_triggersAfterProlongedBackground() {
        val bgAt = 1_000_000L
        assertFalse(
            AppUpdatePolicy.shouldResetSessionOnForeground(
                lastBackgroundedAtMs = bgAt,
                nowMs = bgAt + 10L * 60L * 1000L
            )
        )
        assertTrue(
            AppUpdatePolicy.shouldResetSessionOnForeground(
                lastBackgroundedAtMs = bgAt,
                nowMs = bgAt + AppUpdatePolicy.SESSION_RESET_AFTER_BACKGROUND_MS
            )
        )
    }

    @Test
    fun resolveCandidate_prefersPlayStoreWhenAvailable() {
        val candidate = AppUpdatePolicy.resolveCandidate(
            currentVersionCode = 77,
            playStoreUpdateAvailable = true,
            playStoreAvailableVersionCode = 78,
            remoteRecommendedVersionCode = 0,
            remoteTitle = null,
            remoteMessage = null,
            remoteUrl = null
        )
        assertNotNull(candidate)
        assertEquals(AppUpdatePolicy.UpdateSource.PLAY_STORE, candidate?.source)
        assertEquals(78, candidate?.availableVersionCode)
    }

    @Test
    fun resolveCandidate_fallsBackToRemoteRecommendedVersion() {
        val candidate = AppUpdatePolicy.resolveCandidate(
            currentVersionCode = 77,
            playStoreUpdateAvailable = false,
            playStoreAvailableVersionCode = 0,
            remoteRecommendedVersionCode = 79,
            remoteTitle = "Actualización importante",
            remoteMessage = "Incluye mejoras de sincronización",
            remoteUrl = "https://play.google.com/store/apps/details?id=com.naxor.app"
        )
        assertNotNull(candidate)
        assertEquals(AppUpdatePolicy.UpdateSource.REMOTE_CONFIG, candidate?.source)
        assertEquals(79, candidate?.availableVersionCode)
        assertEquals("Actualización importante", candidate?.title)
    }

    @Test
    fun resolveCandidate_returnsNullWhenUpToDate() {
        val candidate = AppUpdatePolicy.resolveCandidate(
            currentVersionCode = 77,
            playStoreUpdateAvailable = false,
            playStoreAvailableVersionCode = 77,
            remoteRecommendedVersionCode = 77,
            remoteTitle = null,
            remoteMessage = null,
            remoteUrl = null
        )
        assertNull(candidate)
    }
}
