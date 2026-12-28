package com.artemchep.keyguard.provider.nativeaccount.durability

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.give.mayHandBlob
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobFetchReason
import com.artemchep.keyguard.provider.nativeaccount.keep.NativeKeptCopyDiscard
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativeSaveAnswer
import com.artemchep.keyguard.provider.nativeaccount.share.addItemWithFiles
import com.artemchep.keyguard.provider.nativeaccount.share.assertHoldsWhatKeyStateSays
import com.artemchep.keyguard.provider.nativeaccount.share.copyCount
import com.artemchep.keyguard.provider.nativeaccount.share.discardCopy
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.intakeRows
import com.artemchep.keyguard.provider.nativeaccount.share.keptRows
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.readRows
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.makeItem
import com.artemchep.keyguard.provider.nativeaccount.testNativeBlobStore
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock

internal fun discardKeptCopy(
    database: Database,
    root: Path,
    point: CrashPoint,
) = runBlocking {
    val accountId = database.accountQueries.getIds().executeAsOne()
    val collection = Id.of(database.nativeCopyQueries.getCollections(accountId).executeAsOne())
    val manager = SerializedTestDatabaseManager(database)
    val blobs = testNativeBlobStore(manager, root, onDirectory = { point.reached(CrashPoint.DISCARD_COMMITTED) })
    NativeKeptCopyDiscard(manager, testNativeCrypto, Clock.System, blobs)(accountId, collection).bind()
}

internal fun SyncDevice.statementMail(
    receiver: SyncDevice,
    statement: Id,
): ByteArray {
    val bytes = locked { checkNotNull(store().statementBytes(statement)) }
    return makeItem(this, receiver, Bundle(statements = listOf(PublicBytes(bytes))))
}

class NativeKeptCopyCrashTest {
    @Test
    fun `a crash rolls back the revoke and copy together`() = freeze(CrashPoint.COPY_BLOB_INSERTED)

    @Test
    fun `a committed revoke keeps exactly one copy when the letter returns`() = freeze(CrashPoint.BEFORE_MAIL_DELETION)

    @Test
    fun `a crash during discard leaves the copy and its file readable`() = discard(CrashPoint.COPY_BLOB_DELETED)

    @Test
    fun `a committed discard finishes file cleanup after restart`() = discard(CrashPoint.DISCARD_COMMITTED)

    private fun freeze(point: CrashPoint) = withRevocation { host, guest, family, removal ->
        val committed = point == CrashPoint.BEFORE_MAIL_DELETION
        val mail = withGuest(guest) { queueMail(host, it, host.statementMail(it, removal)) }
        interrupt(point)
        withGuest(guest) { device ->
            device.checkAccess(family, removal, revoked = committed)
            assertEquals(1, mail.slot(host, device).size)
            val intake = device.intakeRows()
            assertEquals(!committed, device.fetchMail(mail).changed)
            assertTrue(mail.slot(host, device).isEmpty())
            if (committed) assertEquals(intake, device.intakeRows())
            device.checkAccess(family, removal, revoked = true)
        }
        host.saved(NativeChange.NewItem(noteRow("Private after loss"), family.toString()))
        withGuest(guest) { device ->
            handOver(host, device)
            device.checkAccess(family, removal, revoked = true)
            val edit = NativeChange.NewItem(noteRow("Too late"), family.toString())
            assertIs<NativeSaveAnswer.Refused>(device.save(edit))
        }
    }

    private fun discard(point: CrashPoint) = withRevocation { host, guest, family, removal ->
        withGuest(guest) { device ->
            handOver(host, device)
            device.checkAccess(family, removal, revoked = true)
        }
        interrupt(point)
        withGuest(guest) { device ->
            val pending = device.database.nativeCleanupQueries.getAll().executeAsList()
            assertEquals(1, device.files().size)
            if (point == CrashPoint.COPY_BLOB_DELETED) {
                assertTrue(pending.isEmpty())
                device.checkAccess(family, removal, revoked = true)
                assertTrue(device.discardCopy(family))
            } else {
                assertEquals(device.files().single().fileName.toString(), pending.single().target)
                assertEquals(0, device.copyCount())
                assertTrue(device.keptRows(family).isEmpty())
            }
            runBlocking { device.blobs.sweep(device.accountId) }
            assertTrue(device.files().isEmpty())
        }
        withGuest(guest) { device ->
            val replay = queueMail(host, device, host.statementMail(device, removal))
            assertFalse(device.fetchMail(replay).changed)
            assertTrue(replay.slot(host, device).isEmpty())
            assertFalse(device.discardCopy(family))
            assertEquals(0, device.copyCount())
            assertTrue(device.readRows(family).isEmpty())
            assertTrue(device.keptRows(family).isEmpty())
            assertTrue(device.database.nativeCleanupQueries.getAll().executeAsList().isEmpty())
            assertTrue(device.files().isEmpty())
            device.checkAgainstRebuild()
        }
    }

    private fun withRevocation(block: NativeCrashProcess.(SyncDevice, SyncDevice, Id, Id) -> Unit) =
        withSharedVault { host, guest ->
            val family = host.hostCreate("Family")
            val grant = host.hostGrant(family, guest.person, GrantLevel.Edit)
            val item = host.addItemWithFiles("Before", family, "kept.bin" to attachmentBytes(65_537))
            val file = item.attachments.single() as BitwardenCipher.Attachment.Remote
            withGuest(guest) { device ->
                handOver(host, device)
                runBlocking {
                    val id = blobId(file)
                    device.blobs.wantOnDemand(device.accountId, id)
                    val fetch = checkNotNull(
                        device.blobs.beginFetch(device.accountId, id, reason = NativeBlobFetchReason.Manual),
                    )
                    fetch.write(host.files().single().readBytes())
                    assertTrue(device.blobs.finishFetch(fetch))
                }
                device.verify(file, "rule")
            }
            fun mayServe() = host.locked { mayHandBlob(host.store(), guest.device, blobId(file)) }
            assertTrue(mayServe())
            val removal = host.hostRemove(RemovalTarget.Revoke(grant))
            assertFalse(mayServe())
            block(host, guest, family, removal)
        }

    private fun SyncDevice.checkAccess(
        family: Id,
        removal: Id,
        revoked: Boolean,
    ) {
        assertEquals(revoked, locked { store().statementBytes(removal) != null })
        assertEquals(if (revoked) 1 else 0, copyCount())
        val live = readRows(family)
        val copies = keptRows(family)
        assertTrue(if (revoked) live.isEmpty() else copies.isEmpty())
        val row = (if (revoked) copies else live).values.single()
        assertEquals("Before", row.name)
        verify(row.attachments.single() as BitwardenCipher.Attachment.Remote, "rule")
        assertHoldsWhatKeyStateSays()
        checkAgainstRebuild()
    }
}
