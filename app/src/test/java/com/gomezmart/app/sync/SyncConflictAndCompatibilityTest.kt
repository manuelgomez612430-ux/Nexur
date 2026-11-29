package com.gomezmart.app.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class SyncConflictAndCompatibilityTest {

    @Test
    fun offlineUnsyncedEdit_isProtectedAgainstOlderRemoteSnapshot() {
        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
            localExists = true,
            localIsSynced = false,
            localIsDeleted = false,
            localUpdatedAtMs = 2_000L,
            remoteIsDeleted = false,
            remoteUpdatedAtMs = 1_500L
        )
        assertEquals(SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD, decision)
    }

    @Test
    fun offlineUnsyncedEdit_isProtectedAgainstLegacyRemoteWithoutTimestamp() {
        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
            localExists = true,
            localIsSynced = false,
            localIsDeleted = false,
            localUpdatedAtMs = 2_000L,
            remoteIsDeleted = false,
            remoteUpdatedAtMs = 0L
        )
        assertEquals(SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_UPLOAD, decision)
    }

    @Test
    fun offlineUnsyncedEdit_withStrictlyNewerRemoteTimestamp_appliesRemoteUpsert() {
        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
            localExists = true,
            localIsSynced = false,
            localIsDeleted = false,
            localUpdatedAtMs = 2_000L,
            remoteIsDeleted = false,
            remoteUpdatedAtMs = 5_000L
        )
        assertEquals(SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT, decision)
    }

    @Test
    fun localPendingDelete_isNeverResurrectedByRemoteSnapshot() {
        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
            localExists = true,
            localIsSynced = false,
            localIsDeleted = true,
            localUpdatedAtMs = 2_000L,
            remoteIsDeleted = false,
            remoteUpdatedAtMs = 9_999L
        )
        assertEquals(SyncCompatibilityPolicy.SyncDecision.KEEP_LOCAL_PENDING_DELETE, decision)
    }

    @Test
    fun syncedLocalRow_appliesRemoteUpdateInRealtime() {
        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
            localExists = true,
            localIsSynced = true,
            localIsDeleted = false,
            localUpdatedAtMs = 2_000L,
            remoteIsDeleted = false,
            remoteUpdatedAtMs = 2_100L
        )
        assertEquals(SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_UPSERT, decision)
    }

    @Test
    fun syncedLocalRow_appliesRemoteDeletionInRealtime() {
        val decision = SyncCompatibilityPolicy.resolveIncomingRemoteChange(
            localExists = true,
            localIsSynced = true,
            localIsDeleted = false,
            localUpdatedAtMs = 2_000L,
            remoteIsDeleted = true,
            remoteUpdatedAtMs = 2_500L
        )
        assertEquals(SyncCompatibilityPolicy.SyncDecision.APPLY_REMOTE_DELETE, decision)
    }

    @Test
    fun versionCompatibility_classifiesRangesCorrectly() {
        assertEquals(
            SyncCompatibilityPolicy.VersionCompatibilityTier.NATIVE_REALTIME,
            SyncCompatibilityPolicy.classifyAppVersionCompatibility(77, minRequiredVersionCode = 65)
        )
        assertEquals(
            SyncCompatibilityPolicy.VersionCompatibilityTier.BACKWARD_COMPATIBLE_BASIC,
            SyncCompatibilityPolicy.classifyAppVersionCompatibility(76, minRequiredVersionCode = 65)
        )
        assertEquals(
            SyncCompatibilityPolicy.VersionCompatibilityTier.INCOMPATIBLE_UPDATE_REQUIRED,
            SyncCompatibilityPolicy.classifyAppVersionCompatibility(64, minRequiredVersionCode = 0)
        )
        assertEquals(
            SyncCompatibilityPolicy.VersionCompatibilityTier.INCOMPATIBLE_UPDATE_REQUIRED,
            SyncCompatibilityPolicy.classifyAppVersionCompatibility(76, minRequiredVersionCode = 77)
        )
    }

    @Test
    fun extractRemoteSyncUpdatedAt_handlesMultipleTypesSafely() {
        assertEquals(1700000000000L, SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(1700000000000L))
        assertEquals(1700000000000L, SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt("1700000000000"))
        assertEquals(12345L, SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(12345))
        assertEquals(0L, SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt(null))
        assertEquals(0L, SyncCompatibilityPolicy.extractRemoteSyncUpdatedAt("invalid"))
    }
}
