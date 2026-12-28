package com.artemchep.keyguard.provider.bitwarden.usecase

import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.ioUnit
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.common.model.SyncRecovery
import com.artemchep.keyguard.common.usecase.WindowCoroutineScope
import com.artemchep.keyguard.core.store.bitwarden.BitwardenMeta
import com.artemchep.keyguard.provider.bitwarden.repository.BitwardenMetaRepository
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeSyncFailures
import com.artemchep.keyguard.test.TEST_INSTANT
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours

/** The metas are the rows, and over a row that says nothing of a failure, the failure known of its account. */
@OptIn(ExperimentalCoroutinesApi::class)
class GetMetasImplTest {
    private val syncedAt = TEST_INSTANT
    private val failedAt = TEST_INSTANT + 1.hours
    private val rows = MutableStateFlow(
        listOf(synced(NATIVE), synced(BITWARDEN)),
    )

    @Test
    fun `the rows come at once where no account has a failure`() = runTest {
        val expected = listOf(NATIVE, BITWARDEN).map { DMeta(AccountId(it), syncedAt, DMeta.LastSyncResult.Success) }
        // A vault without native accounts: nothing ever records a failure.
        assertEquals(listOf(expected), metas(NativeSyncFailures().byAccount))
        assertEquals(listOf(expected), metas(failures = null))
    }

    @Test
    fun `a failure shows on the row of its account until it goes and keeps when it last synced`() = runTest {
        val failures = NativeSyncFailures()
        val seen = metas(failures.byAccount)
        val before = seen.single()

        failures.recordRun(NATIVE, failure(SyncFailureCause.SYNC))
        runCurrent()
        val failed = DMeta(
            accountId = AccountId(NATIVE),
            lastSyncTimestamp = syncedAt,
            lastSyncResult = DMeta.LastSyncResult.Failure(
                timestamp = failedAt,
                recovery = SyncRecovery.RETRY,
                cause = SyncFailureCause.SYNC,
            ),
        )
        assertEquals(listOf(failed, before.last()), seen.last())

        // A local save writes the row again: the failure of the sync stays.
        rows.value = listOf(synced(NATIVE).copy(lastSyncTimestamp = failedAt), synced(BITWARDEN))
        runCurrent()
        assertEquals(failed.copy(lastSyncTimestamp = failedAt), seen.last().first())

        rows.value = listOf(synced(NATIVE), synced(BITWARDEN))
        failures.recordRun(NATIVE, null)
        runCurrent()
        assertEquals(before, seen.last())
    }

    @Test
    fun `an account without a row gets none from its failure`() = runTest {
        val failures = NativeSyncFailures()
        failures.recordRun("removed", failure(SyncFailureCause.SYNC))
        val metas = metas(failures.byAccount).single()
        assertEquals(listOf(NATIVE, BITWARDEN), metas.map { it.accountId.id })
        assertTrue(metas.all { it.lastSyncResult == DMeta.LastSyncResult.Success })
    }

    @Test
    fun `a relay out of reach shows once no failed sync does`() = runTest {
        val failures = NativeSyncFailures()
        val seen = metas(failures.byAccount)
        fun cause() = (seen.last().first().lastSyncResult as? DMeta.LastSyncResult.Failure)?.cause

        failures.recordRelay(NATIVE, failure(SyncFailureCause.RELAY_BUSY))
        runCurrent()
        assertEquals(SyncFailureCause.RELAY_BUSY, cause())
        failures.recordRun(NATIVE, failure(SyncFailureCause.SYNC))
        runCurrent()
        assertEquals(SyncFailureCause.SYNC, cause())
        // Each part goes on its own.
        failures.recordRun(NATIVE, null)
        runCurrent()
        assertEquals(SyncFailureCause.RELAY_BUSY, cause())
        failures.recordRelay(NATIVE, null)
        runCurrent()
        assertEquals(DMeta.LastSyncResult.Success, seen.last().first().lastSyncResult)
    }

    @Test
    fun `the failure a row has already wins`() = runTest {
        val stored = failure(SyncFailureCause.VAULT_FORMAT)
        rows.value = listOf(synced(NATIVE).copy(lastSyncResult = stored))
        val failures = NativeSyncFailures()
        failures.recordRun(NATIVE, failure(SyncFailureCause.SYNC))
        val result = metas(failures.byAccount).single().single().lastSyncResult
        assertEquals(SyncFailureCause.VAULT_FORMAT, (result as DMeta.LastSyncResult.Failure).cause)
    }

    /** Every list the use case gives, from the first on; [failures] null leaves its default. */
    private fun TestScope.metas(
        failures: Flow<Map<String, BitwardenMeta.LastSyncResult.Failure>>?,
    ): List<List<DMeta>> {
        val repository = object : BitwardenMetaRepository {
            override fun get(): Flow<List<BitwardenMeta>> = rows

            override fun put(model: BitwardenMeta): IO<Unit> = ioUnit()
        }
        val window = object : WindowCoroutineScope, CoroutineScope by backgroundScope {}
        val dispatcher = StandardTestDispatcher(testScheduler)
        val getMetas = if (failures != null) {
            GetMetasImpl(repository, window, driveAvailable = true, failures = failures, dispatcher = dispatcher)
        } else {
            GetMetasImpl(repository, window, driveAvailable = true, dispatcher = dispatcher)
        }
        val seen = mutableListOf<List<DMeta>>()
        backgroundScope.launch { getMetas().collect { seen += it } }
        runCurrent()
        return seen
    }

    private fun synced(accountId: String) = BitwardenMeta(
        accountId = accountId,
        lastSyncTimestamp = syncedAt,
        lastSyncResult = BitwardenMeta.LastSyncResult.Success,
    )

    private fun failure(cause: SyncFailureCause) = BitwardenMeta.LastSyncResult.Failure(
        timestamp = failedAt,
        causeCode = cause.code,
    )

    private companion object {
        const val NATIVE = "native"
        const val BITWARDEN = "bitwarden"
    }
}
