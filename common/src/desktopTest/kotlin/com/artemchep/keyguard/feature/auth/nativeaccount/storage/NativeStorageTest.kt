package com.artemchep.keyguard.feature.auth.nativeaccount.storage

import com.artemchep.keyguard.common.service.attachment.offline.AttachmentOfflineKeptBy
import com.artemchep.keyguard.copy.DateFormatterJvm
import com.artemchep.keyguard.feature.auth.nativeaccount.NativeFakeScreen
import com.artemchep.keyguard.feature.confirmation.ConfirmationResult
import com.artemchep.keyguard.feature.confirmation.ConfirmationRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeCacheEntry
import com.artemchep.keyguard.provider.nativeaccount.blob.NativeStoredFile
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.provider.nativeaccount.people.blobId
import com.artemchep.keyguard.provider.nativeaccount.people.storageAttachment
import com.artemchep.keyguard.provider.nativeaccount.people.storageRow
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobKeptBy
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeStorageTest {
    @Test
    fun largestFilesFirstAndOnlyTemporaryFilesCanBeCleared() = runBlocking {
        val device = firstDevice()
        device.seedFiles()
        val details = assertNotNull(NativeStorageUsage(device.manager).details(device.accountId).first())
        assertEquals(3, details.files.size)
        assertEquals(600L, details.usage.files)
        val screen = NativeFakeScreen()
        try {
            val scope = screen.create()
            var selected = emptyList<NativeStoredFile>()
            var more = false
            val actions = NativeStorageActions(null, { selected = it }, { more = true })
            val dates = DateFormatterJvm(LeContext())
            val state = scope.nativeStorageContent(device.accountId, details, dates, actions, 2, false)
            assertEquals(listOf("3.bin", "2.bin"), state.files.map { it.title })
            assertNotNull(state.files.first().view)
            assertNull(state.files.first().clear)
            assertNotNull(state.files.last().view).invoke()
            assertNotNull(state.files.last().clear).invoke()
            assertEquals(200L, selected.single().size)
            val parent = assertNotNull(details.files.single { it.cacheEntry != null }.attachment)
            assertEquals(VaultViewRoute(parent.itemId, device.accountId), screen.routes.single())
            assertNotNull(state.clear).invoke()
            assertEquals(200L, selected.single().size)
            assertNotNull(state.more).invoke()
            assertTrue(more)
            screen.answers += { ConfirmationResult.Deny }
            scope.confirmCacheClear(selected, ConfirmationRouteFactoryDefault) { error("Cancelled") }
            screen.answers += { args ->
                assertEquals("2.bin", args.subtitle)
                ConfirmationResult.Confirm(emptyMap())
            }
            var cleared = emptySet<NativeCacheEntry>()
            scope.confirmCacheClear(selected, ConfirmationRouteFactoryDefault) {
                cleared = it
                it.size
            }
            assertEquals(setOf(assertNotNull(selected.single().cacheEntry)), cleared)
        } finally {
            screen.scope.cancel()
        }
    }

    @Test
    fun clearingRechecksOfflineRequestsAndRejectsOriginalsAndAutomaticFiles() = runBlocking {
        val device = firstDevice()
        device.seedFiles()
        val usage = NativeStorageUsage(device.manager)
        val details = assertNotNull(usage.details(device.accountId).first())
        val cached = details.files.single { it.cacheEntry != null }
        val requested = details.files.mapTo(mutableSetOf()) { NativeCacheEntry(it.id, it.usedAt) }
        device.locked { database ->
            database.attachmentOfflineQueries.insertNewIfAbsent(
                localCipherId = assertNotNull(cached.attachment).itemId,
                attachmentId = "2",
                accountId = device.accountId,
                pinId = "pin",
                keptBy = AttachmentOfflineKeptBy.PINNED,
                createdAt = device.now,
            )
        }
        assertEquals(0, device.blobs.clearCache(device.accountId, requested))
        val after = assertNotNull(usage.details(device.accountId).first())
        assertEquals(NativeStoredFile.Reason.Offline, after.files.single { it.id == cached.id }.reason)
        assertEquals(details.usage, after.usage)
    }

    @Test
    fun aKeptCopyProtectsAnAlreadyReviewedFile() = runBlocking {
        val device = firstDevice()
        device.seedFiles()
        val usage = NativeStorageUsage(device.manager)
        val files = assertNotNull(usage.details(device.accountId).first()).files
        val entry = files.mapNotNull { it.cacheEntry }.single()
        device.locked { db ->
            db.nativeCopyQueries.insertBlob(
                accountId = device.accountId,
                collection = byteArrayOf(4).blobId(),
                loss = byteArrayOf(5).blobId(),
                blobId = entry.id.toByteArray(),
            )
        }
        assertEquals(0, device.blobs.clearCache(device.accountId, setOf(entry)))
        val after = assertNotNull(usage.details(device.accountId).first())
        assertEquals(NativeStoredFile.Reason.Kept, after.files.single { it.id == entry.id }.reason)
    }

    private fun SyncDevice.seedFiles() = locked { db ->
        val reasons = listOf(NativeBlobKeptBy.PINNED, NativeBlobKeptBy.DEMAND, NativeBlobKeptBy.RULE)
        val files = reasons.mapIndexed { index, keptBy ->
            val n = index + 1
            val bytes = byteArrayOf(n.toByte()).blobId()
            val size = n * 100L
            db.nativeBlobQueries.insert(accountId, bytes, size, NativeBlobState.HELD, keptBy)
            storageAttachment(bytes, size).copy(id = n.toString(), fileName = "$n.bin")
        }
        db.storageRow(accountId, *files.toTypedArray())
        db.storageRow(accountId, files.last())
    }
}
