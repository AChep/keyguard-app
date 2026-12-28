package com.artemchep.keyguard.provider.nativeaccount.durability

import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeBlobFetchReason
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobStoredSize
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.addItemWithFiles
import com.artemchep.keyguard.provider.nativeaccount.share.createCollection
import com.artemchep.keyguard.provider.nativeaccount.share.discardCopy
import com.artemchep.keyguard.provider.nativeaccount.share.grant
import com.artemchep.keyguard.provider.nativeaccount.share.grantOf
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostRemove
import com.artemchep.keyguard.provider.nativeaccount.share.keptRows
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.util.io.toKotlinxIoPath
import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.readByteArray
import java.nio.file.Path
import kotlin.io.encoding.Base64
import kotlin.io.path.copyTo
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.readBytes
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NativeSealCrashTest {
    @Test
    fun `a sweep removes files left by an interrupted seal`() = local(CrashPoint.MID_SEAL)

    @Test
    fun `a sweep removes a moved blob with no row`() = local(CrashPoint.SEALED_MOVED)

    @Test
    fun `a sweep removes held blobs left before the item save`() = local(CrashPoint.SEALED_RECORDED)

    @Test
    fun `a rolled back item cannot keep the sealed files`() = local(CrashPoint.FILE_BEFORE_COMMIT)

    @Test
    fun `committed files survive death before release and two sweeps`() = local(CrashPoint.FILE_COMMITTED)

    private fun local(point: CrashPoint) = withCrashProcess {
        val control = noteRow("Unrelated")
        val original = seed { it.saved(NativeChange.NewItem(control)) }
        interrupt(point)
        repeat(2) { pass ->
            open().use { driver ->
                driver.checkIntegrity()
                val device = original.reopened(driver)
                assertEquals(control.name, device.cipher(control.cipherId)?.data_?.name)
                if (pass == 0) device.checkInterruptedSeal(point)
                runBlocking { device.blobs.sweep(device.accountId) }
                assertTrue(device.staging().isEmpty())
                val items = device.database.cipherQueries.get().executeAsList().filter { it.data_.name == "Files" }
                if (point == CrashPoint.FILE_COMMITTED) {
                    val files = items.single().data_.attachments.map { it as BitwardenCipher.Attachment.Remote }
                    assertEquals((FOUR_MIB - 1..FOUR_MIB + 1).toList(), files.map { it.size.toInt() }.sorted())
                    assertEquals(3, device.files().size)
                    files.forEach { device.verify(it, "pinned") }
                } else {
                    assertTrue(items.isEmpty())
                    assertTrue(device.files().isEmpty())
                    assertTrue(
                        device.database.nativeBlobQueries.getByAccountId(device.accountId).executeAsList().isEmpty(),
                    )
                }
                device.checkAgainstRebuild()
            }
        }
    }

    private fun SyncDevice.checkInterruptedSeal(point: CrashPoint) {
        val rows = database.nativeBlobQueries.getByAccountId(accountId).executeAsList()
        when (point) {
            CrashPoint.MID_SEAL -> {
                assertTrue(staging().isNotEmpty())
                assertTrue(files().isEmpty())
                assertTrue(rows.isEmpty())
            }

            CrashPoint.SEALED_MOVED -> {
                assertEquals(1, files().size)
                assertTrue(rows.isEmpty())
            }

            else -> {
                assertEquals(3, files().size)
                assertEquals(3, rows.size)
                assertTrue(rows.all { it.state == "held" })
            }
        }
    }
}

class NativeFetchCrashTest {
    @Test
    fun `a fetch interrupted below four MiB of stored bytes resumes`() = incoming(CrashPoint.FETCH_BELOW_LIMIT)

    @Test
    fun `a fetch interrupted above four MiB of stored bytes resumes`() = incoming(CrashPoint.FETCH_ABOVE_LIMIT)

    @Test
    fun `a complete staged download recovers offline`() = incoming(CrashPoint.FETCH_STAGED)

    @Test
    fun `a moved download recovers before its held row commits`() = incoming(CrashPoint.FETCH_MOVED)

    @Test
    fun `a committed download opens after immediate death`() = incoming(CrashPoint.FETCH_HELD)

    private fun incoming(point: CrashPoint) = withCrashProcess {
        val original = seed { it.saved(NativeChange.NewItem(noteRow("Unrelated"))) }
        val source = root.resolve("incoming")
        // Transfer signed metadata first. The worker receives only the encrypted file.
        withPairedDevice(original) { peer ->
            val collection = checkNotNull(original.testAccount).collection
            val item = peer.addItemWithFiles("Incoming", collection, "file.bin" to attachmentBytes(FOUR_MIB + 1))
            val file = item.attachments.single() as BitwardenCipher.Attachment.Remote
            peer.files().single { it.fileName.toString() == blobId(file).toString() }.copyTo(source)
            open().use { driver -> handOver(peer, original.reopened(driver)) }
        }
        interrupt(point)
        repeat(2) { pass ->
            open().use { driver ->
                driver.checkIntegrity()
                val device = original.reopened(driver)
                val row = device.database.cipherQueries.get().executeAsList().single { it.data_.name == "Incoming" }
                val file = row.data_.attachments.single() as BitwardenCipher.Attachment.Remote
                if (pass == 0) device.recover(point, blobId(file), source)
                runBlocking { device.blobs.sweep(device.accountId) }
                assertTrue(device.staging().isEmpty())
                assertEquals(1, device.files().size)
                device.verify(file, "demand")
                device.checkAgainstRebuild()
            }
        }
    }

    private fun SyncDevice.recover(
        point: CrashPoint,
        id: Id,
        source: Path,
    ) = runBlocking {
        assertEquals(point == CrashPoint.FETCH_HELD, blobs.isHeld(accountId, id))
        if (point == CrashPoint.FETCH_BELOW_LIMIT || point == CrashPoint.FETCH_ABOVE_LIMIT) {
            val prefix = staging().single().readBytes()
            val bytes = source.readBytes()
            val limit = if (point == CrashPoint.FETCH_BELOW_LIMIT) FOUR_MIB - 1 else FOUR_MIB + 1
            assertTrue(prefix.size in 1..limit)
            assertContentEquals(bytes.copyOf(prefix.size), prefix)
            assertFalse(blobs.recoverWhole(accountId, id))
            assertFalse(blobs.isHeld(accountId, id))
            val fetch = checkNotNull(blobs.beginFetch(accountId, id, reason = NativeBlobFetchReason.Manual))
            assertEquals(prefix.size.toLong(), fetch.received)
            fetch.write(bytes.copyOfRange(fetch.received.toInt(), bytes.size))
            assertTrue(blobs.finishFetch(fetch))
        } else {
            val files = if (point == CrashPoint.FETCH_STAGED) staging() else files()
            assertEquals(source.fileSize(), files.single().fileSize())
            assertTrue(blobs.recoverWhole(accountId, id))
        }
    }
}

class NativeRevocationCrashTest {
    @Test
    fun `revoking access before the last range leaves the file out of the copy`() = finishLate(lastRange = false)

    @Test
    fun `revoking access after the last range excludes the late completion`() = finishLate(lastRange = true)

    @Test
    fun `a staged download cannot enter a copy after revocation`() = revoke(CrashPoint.FETCH_STAGED)

    @Test
    fun `revoking access before recovery excludes a moved but uncommitted file`() = revoke(CrashPoint.FETCH_MOVED)

    @Test
    fun `a file held at revocation survives in the copy until discard`() = revoke(CrashPoint.FETCH_HELD)

    private fun finishLate(lastRange: Boolean) = withSharedVault { host, guest ->
        val family = host.createCollection("Family")
        host.grant(family, guest.person, GrantLevel.View)
        val item = host.addItemWithFiles("Incoming", family, "file.bin" to attachmentBytes(FOUR_MIB + 1))
        val id = blobId(item.attachments.single() as BitwardenCipher.Attachment.Remote)
        val bytes = host.files().single().readBytes()
        withGuest(guest) { device ->
            handOver(host, device)
            runBlocking {
                device.blobs.wantOnDemand(device.accountId, id)
                val fetch = checkNotNull(
                    device.blobs.beginFetch(device.accountId, id, reason = NativeBlobFetchReason.Manual),
                )
                val split = if (lastRange) bytes.size else FOUR_MIB
                fetch.write(bytes.copyOfRange(0, split))
                host.hostRemove(RemovalTarget.Revoke(host.grantOf(family, guest.person)))
                handOver(host, device)
                assertEquals("Incoming", device.keptRows(family).values.single().name)
                if (!lastRange) fetch.write(bytes.copyOfRange(split, bytes.size))
                assertFalse(device.blobs.finishFetch(fetch))
                assertFalse(device.blobs.isHeld(device.accountId, id))
                assertTrue(device.files().isEmpty())
            }
        }
        repeat(2) {
            withGuest(guest) { device ->
                assertTrue(device.rows("SELECT hex(blobId) FROM nativeCopyBlob WHERE accountId = ?", 1).isEmpty())
                runBlocking {
                    device.blobs.sweep(device.accountId)
                    assertFalse(device.blobs.isHeld(device.accountId, id))
                    assertFalse(device.blobs.recoverWhole(device.accountId, id))
                }
                assertTrue(device.files().isEmpty())
                assertTrue(device.staging().isEmpty())
                assertEquals("Incoming", device.keptRows(family).values.single().name)
                device.checkAgainstRebuild()
            }
        }
    }

    private fun revoke(point: CrashPoint) = withSharedVault { host, guest ->
        val collection = host.createCollection("Family")
        host.grant(collection, guest.person, GrantLevel.View)
        val item = host.addItemWithFiles("Incoming", collection, "file.bin" to attachmentBytes(FOUR_MIB - 1))
        val file = item.attachments.single() as BitwardenCipher.Attachment.Remote
        val id = blobId(file)
        host.files().single().copyTo(root.resolve("incoming"))
        withGuest(guest) { handOver(host, it) }
        interrupt(point)
        host.hostRemove(RemovalTarget.Revoke(host.grantOf(collection, guest.person)))
        repeat(2) { pass ->
            withGuest(guest) { device ->
                if (pass == 0) handOver(host, device)
                val held = point == CrashPoint.FETCH_HELD
                val copied = device.rows("SELECT hex(blobId) FROM nativeCopyBlob WHERE accountId = ?", 1)
                assertEquals(if (held) listOf(id.toString().uppercase()) else emptyList(), copied)
                assertEquals("Incoming", device.keptRows(collection).values.single().name)
                runBlocking { device.blobs.sweep(device.accountId) }
                if (held) {
                    device.verify(file, "rule")
                } else {
                    assertFalse(runBlocking { device.blobs.recoverWhole(device.accountId, id) })
                    assertTrue(device.files().isEmpty())
                }
                device.checkAgainstRebuild()
                if (pass == 1) {
                    assertTrue(device.discardCopy(collection))
                    assertFalse(device.discardCopy(collection))
                    assertTrue(device.files().isEmpty())
                }
            }
        }
    }
}

internal fun SyncDevice.verify(
    file: BitwardenCipher.Attachment.Remote,
    keptBy: String,
) = runBlocking {
    val id = blobId(file)
    val row = database.nativeBlobQueries.getByBlobId(accountId, id.toByteArray()).executeAsOne()
    assertEquals(keptBy, row.keptBy)
    assertEquals(nativeBlobStoredSize(file.size), row.size)
    assertTrue(blobs.isHeld(accountId, id))
    val key = Base64.decode(checkNotNull(file.keyBase64))
    try {
        val bytes = blobs.open(accountId, id, key).buffered().use { it.readByteArray() }
        assertContentEquals(attachmentBytes(file.size.toInt()), bytes)
    } finally {
        key.fill(0)
    }
}

internal fun blobId(file: BitwardenCipher.Attachment.Remote) = checkNotNull(nativeBlobIdOf(file.url))

internal fun SyncDevice.files() = runBlocking {
    Path.of(blobs.blobDirectory(accountId).path.toKotlinxIoPath().toString()).entries()
}

private fun SyncDevice.staging() = runBlocking {
    Path.of(blobs.sealingDirectory(accountId).path.toKotlinxIoPath().toString()).entries()
}

private fun Path.entries() = if (exists()) listDirectoryEntries() else emptyList()
