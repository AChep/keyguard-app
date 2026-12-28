package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.common.service.staging.StagingPurpose
import com.artemchep.keyguard.common.service.staging.StagingSpoolBacking
import com.artemchep.keyguard.common.service.staging.StagingSpoolEvent
import com.artemchep.keyguard.common.service.staging.StagingSpoolObserver
import com.artemchep.keyguard.common.service.staging.StagingSpoolOutcome
import com.artemchep.keyguard.crypto.staging.DefaultStagingSpoolFactory
import com.artemchep.keyguard.util.io.InternalKeyguardIoApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NativePairingStorageTest {
    private val events = mutableListOf<StagingSpoolEvent>()
    private val factory = DefaultStagingSpoolFactory(StagingSpoolObserver { events += it })

    @Test
    fun encryptedSpillPreservesOrderAndEndsWithTheAttempt() {
        val original = List(5) { i -> ByteArray(111_111 + i) { (it + i).toByte() } }
        val snapshot = NativePairingStages(factory) {}.use { stages ->
            val writer = stages.create()
            original.forEach(writer::append)
            val sealed = writer.seal()
            assertEquals(original.size, sealed.size)
            for (i in listOf(3, 0, 4, 1, 2)) {
                assertEquals(original[i].size, sealed.length(i))
                assertContentEquals(original[i], sealed[i])
            }
            sealed[0].fill(0)
            assertContentEquals(original.first(), sealed[0])
            val spill = events.single()
            assertEquals(StagingPurpose.NativePairing, spill.purpose)
            assertEquals(StagingSpoolBacking.Spill, spill.backing)
            assertEquals(StagingSpoolOutcome.Sealed, spill.outcome)
            assertEquals(0, stages.create().seal().size)
            sealed
        }
        assertFailsWith<IllegalStateException> { snapshot[0] }
    }

    @Test
    fun cancellationAbandonsBothSets() {
        val job = Job()
        assertFailsWith<CancellationException> {
            NativePairingStages(factory, job::ensureActive).use { stages ->
                val first = stages.create()
                val second = stages.create()
                repeat(3) { first.append(ByteArray(100_000)) }
                second.append(ByteArray(10))
                job.cancel()
                second.append(ByteArray(1))
            }
        }
        assertEquals(List(2) { StagingSpoolOutcome.Abandoned }, events.map { it.outcome })
    }

    @OptIn(InternalKeyguardIoApi::class)
    @Test
    fun unavailableScratchSpaceFailsClosed() {
        val unavailable = DefaultStagingSpoolFactory.forTesting(
            scratchStorageFactory = { throw IOException("No temporary space") },
        )
        assertFailsWith<IOException> {
            NativePairingStages(unavailable) {}.use { stages ->
                val writer = stages.create()
                repeat(3) { writer.append(ByteArray(150_000)) }
                writer.seal()
            }
        }
    }
}
