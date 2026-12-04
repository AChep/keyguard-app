package com.artemchep.keyguard.apple.model

import com.artemchep.keyguard.common.service.attachment.offline.OfflineAttachmentStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AttachmentOfflineSnapshotTest {
    @Test
    fun notPinnedHasNoSnapshot() {
        assertNull(OfflineAttachmentStatus.None.toSnapshotOrNull())
    }

    @Test
    fun savingCarriesTheSavedFraction() {
        assertEquals(
            AttachmentOfflineSnapshot(AttachmentOfflineStatusKind.SAVING, progress = 0.25f),
            OfflineAttachmentStatus.Saving(downloaded = 1L, total = 4L).toSnapshotOrNull(),
        )
    }

    @Test
    fun savingWithoutTotalIsIndeterminate() {
        assertEquals(
            AttachmentOfflineSnapshot(AttachmentOfflineStatusKind.SAVING, progress = -1f),
            OfflineAttachmentStatus.Saving().toSnapshotOrNull(),
        )
        assertEquals(
            AttachmentOfflineSnapshot(AttachmentOfflineStatusKind.SAVING, progress = -1f),
            OfflineAttachmentStatus.Saving(downloaded = 1L, total = 0L).toSnapshotOrNull(),
        )
    }

    @Test
    fun waitingForNetworkIsAStatusWithoutProgress() {
        assertEquals(
            AttachmentOfflineSnapshot(AttachmentOfflineStatusKind.WAITING, progress = 0f),
            OfflineAttachmentStatus.WaitingForNetwork.toSnapshotOrNull(),
        )
    }

    @Test
    fun availableAndFailedMapToTheirKind() {
        assertEquals(
            AttachmentOfflineStatusKind.AVAILABLE,
            OfflineAttachmentStatus.Available.toSnapshotOrNull()?.status,
        )
        assertEquals(
            AttachmentOfflineStatusKind.FAILED,
            OfflineAttachmentStatus.Failed.toSnapshotOrNull()?.status,
        )
    }
}
