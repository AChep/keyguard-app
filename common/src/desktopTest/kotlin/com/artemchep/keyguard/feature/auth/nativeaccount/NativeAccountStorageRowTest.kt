package com.artemchep.keyguard.feature.auth.nativeaccount

import com.artemchep.keyguard.feature.auth.nativeaccount.sync.NativeAccountSyncRoute
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountSI
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingSize
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorage
import com.artemchep.keyguard.provider.nativeaccount.people.NativeStorageUsage
import com.artemchep.keyguard.provider.nativeaccount.people.blobId
import com.artemchep.keyguard.provider.nativeaccount.people.storageAttachment
import com.artemchep.keyguard.provider.nativeaccount.people.storageBlob
import com.artemchep.keyguard.provider.nativeaccount.people.storageRow
import com.artemchep.keyguard.provider.nativeaccount.store.NativeBlobState
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * The storage row of a native account on the account's screen: what the account takes on this
 * device, its files and those only on other devices, each where there are any; it opens the sync
 * screen.
 */
class NativeAccountStorageRowTest {
    @Test
    fun `each budget warns at 80 percent and blocks only above the inclusive limits`() = runBlocking {
        withScreen { screen ->
            val scope = screen.create()
            val empty = NativeStorage(0, 0, 0, 0, 0, 0)
            for (count in listOf(true, false)) {
                fun size(n: Long) = if (count) PairingSize(n, n) else PairingSize(65, n)
                val limit = if (count) 16_384L else 16_777_216L
                val near = if (count) 13_108L else 13_421_773L
                for (n in listOf(near - 1, near, limit - 1, limit, limit + 1)) {
                    val statements = empty.copy(statements = size(n))
                    val boxes = empty.copy(recoveryBoxes = size(n))
                    val suffix = if (n > limit) "over" else "near"
                    for ((kind, warnings) in listOf(
                        "shared_history" to scope.nativePairingWarnings(statements, true),
                        "private_history" to scope.nativePairingWarnings(statements, false),
                        "recovery_data" to scope.nativePairingWarnings(boxes, true),
                    )) {
                        if (n < near) {
                            assertEquals(emptyList(), warnings)
                        } else {
                            assertEquals("native_pair_${kind}_${suffix}_limit_text", warnings.single().text.text)
                            assertEquals(n > limit, warnings.single().error)
                        }
                    }
                    assertEquals(emptyList(), scope.nativePairingWarnings(boxes, false))
                }
            }
        }
    }

    @Test
    fun `an over-limit helper does not affect another device with less history`() = runBlocking {
        val a = firstDevice("A", type = AccountType.Shareable)
        val b = pairDevice(a, "B")
        a.locked { database ->
            database.transaction {
                repeat(65) { i ->
                    database.nativeBoxQueries.insert(a.accountId, byteArrayOf(i.toByte()), ByteArray(262_144))
                }
            }
        }
        withScreen { screen ->
            val here = screen.items(a, awaitStorage = true)
            assertEquals("native_pair_recovery_data_over_limit_text", here.pairingWarnings.single().text.text)
            assertEquals(false, here.tooOld)
            assertEquals(emptyList(), screen.items(b, awaitStorage = true).pairingWarnings)
        }
    }

    @Test
    fun `an account of items alone shows its total, and leads to the sync screen`() = runBlocking {
        val a = firstDevice("A")
        withScreen { screen ->
            val row = screen.items(a, awaitStorage = true).storageRow()
            assertEquals("native_storage_on_device:${a.total()}", row.title)
            // No file here or elsewhere.
            assertNull(row.text)
            assertNotNull(row.leading)
            assertNotNull(row.trailing)

            assertNotNull(row.onClick).invoke()
            assertEquals(listOf<Any>(NativeAccountSyncRoute(a.accountId)), screen.routes.toList())
        }
    }

    @Test
    fun `the files here and those only on other devices are counted`() = runBlocking {
        val a = firstDevice("A")
        val one = byteArrayOf(1).blobId()
        val two = byteArrayOf(2).blobId()
        a.locked { database ->
            database.storageBlob(a.accountId, one, size = 116, state = NativeBlobState.HELD)
            database.storageBlob(a.accountId, two, size = 216, state = NativeBlobState.HELD)
            database.storageRow(
                a.accountId,
                storageAttachment(one, size = 100),
                storageAttachment(two, size = 200),
                storageAttachment(byteArrayOf(3).blobId(), size = 300),
            )
        }
        withScreen { screen ->
            val row = screen.items(a, awaitStorage = true).storageRow()
            assertEquals("native_storage_on_device:${a.total()}", row.title)
            assertEquals(
                "generic_detail_pair:storage_files_plural:2,native_storage_elsewhere_short_plural:1",
                row.text,
            )
        }
    }

    @Test
    fun `files only on other devices, with none here, say they are files`() = runBlocking {
        val a = firstDevice("A")
        a.locked { database ->
            database.storageRow(
                a.accountId,
                storageAttachment(byteArrayOf(1).blobId(), size = 100),
                storageAttachment(byteArrayOf(2).blobId(), size = 200),
            )
        }
        withScreen { screen ->
            assertEquals("native_storage_elsewhere_plural:2", screen.items(a, awaitStorage = true).storageRow().text)
        }
    }

    @Test
    fun `an unsupported account format hides the storage row`() = runBlocking {
        val a = firstDevice("A")
        val other = a.storedToken().copy(format = 2uL)
        a.locked { database -> database.accountQueries.insert(accountId = a.accountId, data = other) }
        withScreen { screen ->
            assertEquals(emptyList(), screen.items(a, other).storage)
        }
    }

    private fun NativeAccountItems.storageRow() = storage.single() as VaultViewItem.Action

    /** The account's total on this device, as the row says it. */
    private suspend fun SyncDevice.total(): String {
        val storage = assertNotNull(NativeStorageUsage(manager).usage(accountId).first())
        return humanReadableByteCountSI(storage.total)
    }

    private suspend fun withScreen(block: suspend (NativeFakeScreen) -> Unit) {
        val screen = NativeFakeScreen()
        try {
            block(screen)
            assertEquals(emptyList(), screen.errors.toList())
        } finally {
            screen.scope.cancel()
        }
    }
}
