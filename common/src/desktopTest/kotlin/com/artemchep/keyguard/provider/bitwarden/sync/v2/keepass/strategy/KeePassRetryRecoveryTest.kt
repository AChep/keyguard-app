package com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.strategy

import app.keemobile.kotpass.models.Group
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.provider.bitwarden.sync.v2.core.SyncAction
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.buildEntry
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.entity.KeePassCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.entity.KeePassFolder
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.testBitwardenFolder
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.toKeePassDiffKey
import com.artemchep.keyguard.provider.bitwarden.sync.v2.pipeline.EntitySyncPlanBuilder
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadFile
import com.artemchep.keyguard.provider.bitwarden.upload.PendingUploadRef
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid

@Suppress("FunctionNaming")
class KeePassRetryRecoveryTest {
    @Test
    fun `cipher with no merge base refreshes when dates match`() {
        val remote = remoteCipher(revisionDate = REVISION_DATE)
        val local = syncedCipher(remoteEntity = null)
        val strategy = KeePassCipherSyncStrategy(
            remoteFolderIdToLocalId = { null },
        )

        val plan = EntitySyncPlanBuilder(strategy).buildPlan(
            localEntities = listOf(local),
            serverEntities = listOf(remote),
        )

        assertEquals(
            listOf(
                SyncAction.UpdateLocally(
                    localId = ITEM_ID,
                    serverId = ITEM_ID,
                ),
            ),
            plan.actions,
        )
    }

    @Test
    fun `cipher with a pending attachment pushes when dates match`() {
        val remote = remoteCipher(revisionDate = REVISION_DATE)
        val snapshot = syncedCipher(remoteEntity = null)
        val local = snapshot.copy(
            remoteEntity = snapshot,
            attachments = listOf(
                BitwardenCipher.Attachment.Local(
                    id = "local-attachment",
                    url = "content://attachment",
                    fileName = "attachment.txt",
                    pendingUpload = PendingUploadFile(
                        ref = PendingUploadRef("/pending/attachment"),
                        plainSize = 10L,
                        encryptedSize = 59L,
                    ),
                ),
            ),
        )
        val strategy = KeePassCipherSyncStrategy(
            remoteFolderIdToLocalId = { null },
        )

        val plan = EntitySyncPlanBuilder(strategy).buildPlan(
            localEntities = listOf(local),
            serverEntities = listOf(remote),
        )

        assertEquals(
            listOf(
                SyncAction.PushToServer(
                    localId = ITEM_ID,
                    serverId = ITEM_ID,
                ),
            ),
            plan.actions,
        )
    }

    @Test
    fun `cipher with a pending attachment deletion pushes when dates match`() {
        val remote = remoteCipher(revisionDate = REVISION_DATE)
        val snapshot = syncedCipher(remoteEntity = null).copy(
            attachments = listOf(
                BitwardenCipher.Attachment.Remote(
                    id = "remote-attachment",
                    url = "keepass://attachment",
                    fileName = "attachment.txt",
                    size = 10L,
                ),
            ),
        )
        val local = snapshot.copy(
            remoteEntity = snapshot,
            attachments = emptyList(),
        )
        val strategy = KeePassCipherSyncStrategy(
            remoteFolderIdToLocalId = { null },
        )

        val plan = EntitySyncPlanBuilder(strategy).buildPlan(
            localEntities = listOf(local),
            serverEntities = listOf(remote),
        )

        assertEquals(
            listOf(
                SyncAction.PushToServer(
                    localId = ITEM_ID,
                    serverId = ITEM_ID,
                ),
            ),
            plan.actions,
        )
    }

    @Test
    fun `cipher retry adopts an already published entry`() {
        val remote = remoteCipher(revisionDate = REVISION_DATE)
        val strategy = KeePassCipherSyncStrategy(
            remoteFolderIdToLocalId = { null },
            remoteItemsById = mapOf(remote.id to remote),
        )

        val plan = EntitySyncPlanBuilder(strategy).buildPlan(
            localEntities = listOf(testBitwardenCipher(cipherId = ITEM_ID)),
            serverEntities = listOf(remote),
        )

        assertEquals(
            listOf(
                SyncAction.UpdateLocally(
                    localId = ITEM_ID,
                    serverId = ITEM_ID,
                ),
            ),
            plan.actions,
        )
    }

    @Test
    fun `cipher edited after interrupted write updates the published entry`() {
        val remote = remoteCipher(revisionDate = REVISION_DATE)
        val strategy = KeePassCipherSyncStrategy(
            remoteFolderIdToLocalId = { null },
            remoteItemsById = mapOf(remote.id to remote),
        )
        val local = testBitwardenCipher(cipherId = ITEM_ID).copy(
            revisionDate = LATER_REVISION_DATE,
        )

        val plan = EntitySyncPlanBuilder(strategy).buildPlan(
            localEntities = listOf(local),
            serverEntities = listOf(remote),
        )

        assertEquals(
            listOf(
                SyncAction.PushToServer(
                    localId = ITEM_ID,
                    serverId = ITEM_ID,
                ),
            ),
            plan.actions,
        )
    }

    @Test
    fun `cipher edit shortly after a published second pushes with KeePass precision`() {
        val remote = remoteCipher(revisionDate = REVISION_DATE)
        val strategy = KeePassCipherSyncStrategy(
            remoteFolderIdToLocalId = { null },
        )
        val local = testBitwardenCipher(cipherId = ITEM_ID).copy(
            revisionDate = SAME_SECOND_LOCAL_EDIT,
            service = BitwardenService(
                remote = BitwardenService.Remote(
                    id = ITEM_ID,
                    revisionDate = REVISION_DATE,
                    deletedDate = null,
                ),
                version = BitwardenService.VERSION,
            ),
        )

        val plan = EntitySyncPlanBuilder(
            strategy = strategy,
            dateNormalizer = { it.toKeePassDiffKey() },
        ).buildPlan(
            localEntities = listOf(local),
            serverEntities = listOf(remote),
        )

        assertEquals(
            listOf(
                SyncAction.PushToServer(
                    localId = ITEM_ID,
                    serverId = ITEM_ID,
                ),
            ),
            plan.actions,
        )
    }

    @Test
    fun `folder retry adopts an already published group`() {
        val remote = KeePassFolder(
            group = Group(
                uuid = Uuid.parse(ITEM_ID),
                name = "Folder",
            ),
            name = "Folder",
            revisionDate = REVISION_DATE,
        )
        val strategy = KeePassFolderSyncStrategy(
            remoteFolderIdToLocalId = { null },
            remoteItemsById = mapOf(remote.id to remote),
        )

        val plan = EntitySyncPlanBuilder(strategy).buildPlan(
            localEntities = listOf(testBitwardenFolder(folderId = ITEM_ID)),
            serverEntities = listOf(remote),
        )

        assertEquals(
            listOf(
                SyncAction.UpdateLocally(
                    localId = ITEM_ID,
                    serverId = ITEM_ID,
                ),
            ),
            plan.actions,
        )
    }

    private fun remoteCipher(revisionDate: Instant): KeePassCipher =
        KeePassCipher(
            group = Group(
                uuid = Uuid.parse(GROUP_ID),
                name = "Root",
            ),
            cipher = buildEntry(
                uuid = Uuid.parse(ITEM_ID),
                title = "Cipher",
            ),
            revisionDate = revisionDate,
        )

    private fun syncedCipher(
        remoteEntity: BitwardenCipher?,
    ): BitwardenCipher = testBitwardenCipher(cipherId = ITEM_ID).copy(
        service = BitwardenService(
            remote = BitwardenService.Remote(
                id = ITEM_ID,
                revisionDate = REVISION_DATE,
                deletedDate = null,
            ),
            version = BitwardenService.VERSION,
        ),
        remoteEntity = remoteEntity,
    )
}

private const val ITEM_ID = "b0eebc99-9c0b-4ef8-bb6d-6bb9bd380a12"
private const val GROUP_ID = "94c40f7c-e6e1-4ec3-b3a0-eb8d54c19c5a"
private val REVISION_DATE = Instant.parse("2024-01-01T00:00:00Z")
private val SAME_SECOND_LOCAL_EDIT = Instant.parse("2024-01-01T00:00:00.000040Z")
private val LATER_REVISION_DATE = Instant.parse("2024-01-02T00:00:00Z")
