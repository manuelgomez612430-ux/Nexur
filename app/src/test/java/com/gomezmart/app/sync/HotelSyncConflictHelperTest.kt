package com.gomezmart.app.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HotelSyncConflictHelperTest {

    @Test
    fun nextLocalUpdatedAt_strictlyIncreasesEvenWithSameOrBehindClock() {
        assertEquals(2000L, HotelSyncConflictHelper.nextLocalUpdatedAt(previousUpdatedAt = 1000L, nowMs = 2000L))
        assertEquals(2001L, HotelSyncConflictHelper.nextLocalUpdatedAt(previousUpdatedAt = 2000L, nowMs = 2000L))
        assertEquals(2001L, HotelSyncConflictHelper.nextLocalUpdatedAt(previousUpdatedAt = 2000L, nowMs = 1500L))
        assertEquals(1L, HotelSyncConflictHelper.nextLocalUpdatedAt(previousUpdatedAt = 0L, nowMs = 0L))
    }

    @Test
    fun resolveLocalUpdatedAt_prefersRealUpdatedAtOverLegacyLastCleaned() {
        assertEquals(5000L, HotelSyncConflictHelper.resolveLocalUpdatedAt(updatedAt = 5000L, fallbackTimestamp = 9000L))
        assertEquals(9000L, HotelSyncConflictHelper.resolveLocalUpdatedAt(updatedAt = 0L, fallbackTimestamp = 9000L))
        assertEquals(0L, HotelSyncConflictHelper.resolveLocalUpdatedAt(updatedAt = 0L, fallbackTimestamp = 0L))
    }

    @Test
    fun resolveRemoteUpdatedAt_handlesNewAndLegacyAppsCompatibly() {
        assertEquals(
            8000L,
            HotelSyncConflictHelper.resolveRemoteUpdatedAt(syncUpdatedAtMs = 7000L, remoteUpdatedAt = 8000L, fallbackTimestamp = 1000L)
        )
        assertEquals(
            7000L,
            HotelSyncConflictHelper.resolveRemoteUpdatedAt(syncUpdatedAtMs = 7000L, remoteUpdatedAt = 0L, fallbackTimestamp = 1000L)
        )
        assertEquals(
            1000L,
            HotelSyncConflictHelper.resolveRemoteUpdatedAt(syncUpdatedAtMs = 0L, remoteUpdatedAt = 0L, fallbackTimestamp = 1000L)
        )
    }

    @Test
    fun hotelRoomConflict_ownerVsReception_usesUpdatedAtInsteadOfLastCleaned() {
        // Recepción edita offline a las 10:05 (updatedAt = 5000), lastCleaned viejo = 1000.
        // Dueño edita a las 10:02 (remoteUpdatedAt = 2000), pero lastCleaned = 9000.
        // Debe ganar la edición local más reciente (5000 > 2000), sin dejarse engañar por lastCleaned.
        val localUpdated = HotelSyncConflictHelper.resolveLocalUpdatedAt(updatedAt = 5000L, fallbackTimestamp = 1000L)
        val remoteUpdated = HotelSyncConflictHelper.resolveRemoteUpdatedAt(syncUpdatedAtMs = 2000L, remoteUpdatedAt = 2000L, fallbackTimestamp = 9000L)
        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
            localExists = true,
            localIsSynced = false,
            localIsDeleted = false,
            localUpdatedAtMs = localUpdated,
            remoteIsDeleted = false,
            remoteUpdatedAtMs = remoteUpdated
        )
        assertEquals(SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD, decision)
    }

    @Test
    fun hotelRoomConflict_remoteNewerThanSyncedLocal_appliesRemote() {
        val localUpdated = HotelSyncConflictHelper.resolveLocalUpdatedAt(updatedAt = 3000L, fallbackTimestamp = 1000L)
        val remoteUpdated = HotelSyncConflictHelper.resolveRemoteUpdatedAt(syncUpdatedAtMs = 6000L, remoteUpdatedAt = 6000L, fallbackTimestamp = 1000L)
        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
            localExists = true,
            localIsSynced = true,
            localIsDeleted = false,
            localUpdatedAtMs = localUpdated,
            remoteIsDeleted = false,
            remoteUpdatedAtMs = remoteUpdated
        )
        assertEquals(SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT, decision)
    }

    @Test
    fun conditionalSyncMark_schedulesRetryOnlyWhenConcurrentEditHappened() {
        assertTrue(HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updatedRows = 0))
        assertFalse(HotelSyncConflictHelper.shouldScheduleRetryAfterConditionalMark(updatedRows = 1))
    }
}
