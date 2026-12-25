package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeMailboxFetch
import com.artemchep.keyguard.provider.nativeaccount.sync.TestMail
import com.artemchep.keyguard.provider.nativeaccount.sync.leftItems
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.settle
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.measureTimedValue

/**
 * What a device that stops costs: a device of the host with 1,000 items in four
 * collections, and in 64, hears of its own `deviceRemove` from the mailbox, and fixes a copy of
 * each in the transaction that takes it. The time of that round and the bytes `nativeCopy` and the
 * tables beside it store are printed.
 */
class NativeKeptCopyCostTest {
    @Test
    fun `a device that stops with 1,000 items in four collections`() = stops(collectionCount = 4)

    @Test
    fun `a device that stops with 1,000 items in 64 collections`() = stops(collectionCount = 64)

    private fun stops(collectionCount: Int) {
        val h1 = shareableHost("H1")
        val h2 = pairDevice(h1, "H2")
        val collections = (1..collectionCount).map { h1.hostCreate("C$it") }
        h1.checkArrivals = false
        h2.checkArrivals = false
        val changes = (0 until ITEMS).map { i ->
            NativeChange.NewItem(
                noteRow("Item $i", notes = "notes of item $i"),
                collections[i % collectionCount].toString(),
            )
        }
        h1.saved(*changes.toTypedArray())
        settle(listOf(h1, h2))
        assertEquals(ITEMS, collections.sumOf { h2.readRows(it).size })

        assertIs<NativeHostAnswer.Signed>(runBlocking { h1.removeDevice(h2.device) })
        val mail = TestMail()
        mail.put(h1, h2, leftItems(h1, h2))
        val (round, time) = measureTimedValue {
            runBlocking {
                NativeMailboxFetch(h2.manager, h2.primitives, h2.sessions, h2.clock)
                    .round(h2.accountId, mail.mailbox, mail.ticket, mail.limits)
            }
        }
        println("A device that stops with $ITEMS items in $collectionCount collections: the round took $time; $round")
        assertEquals(collectionCount, h2.copyCount())
        assertEquals(ITEMS, collections.sumOf { h2.keptRows(it).size })
        val bytes = TABLES.associateWith { (table, columns) ->
            h2.rows("SELECT coalesce(sum($columns), 0), count(*) FROM $table WHERE accountId = ?", 2).single()
        }
        bytes.forEach { (table, sum) -> println("  ${table.first}: bytes|rows = $sum") }
        h2.checkAgainstRebuild()
    }

    private companion object {
        const val ITEMS = 1_000

        /** Each table beside the copies, and what its rows hold, as SQL. */
        val TABLES = listOf(
            "nativeCopy" to "length(collection) + length(loss) + coalesce(length(device), 0) + 8",
            "nativeCopyStatement" to "length(loss) + length(statementId) + 24",
            "nativeCopyBytes" to "length(statementId) + length(bytes)",
            "nativeCopyEntry" to "length(collection) + length(loss) + length(entryId) + 16",
            "nativeCopyBlob" to "length(collection) + length(loss) + length(blobId)",
            "nativeCopyRow" to "length(rowId) + length(collection) + coalesce(length(item), 0)",
        )
    }
}
