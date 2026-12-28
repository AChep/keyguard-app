package com.artemchep.keyguard.provider.bitwarden.usecase.benchmark

import com.artemchep.keyguard.common.usecase.CipherSnapshot
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.provider.bitwarden.sync.v2.UploadTestPasswordStrength
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.bitwarden.sync.v2.testCipher
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherSnapshotLoadResult
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherSnapshotLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.time.TimeSource

class CipherSnapshotBenchmarkTest {
    @Test
    fun `initial snapshot load benchmark`() = runBlocking {
        val state = createState()

        val result = benchmark("initial-load") {
            state.loader.load(
                db = state.db,
                previousSnapshotsByCipherId = emptyMap(),
            )
        }

        assertEquals(CIPHER_COUNT, result.stats.loadedPayloadCount)
        assertTrue(result.stats.isFullLoad)
    }

    @Test
    fun `single cipher snapshot update benchmark`() = runBlocking {
        val state = createState()
        var previous = state.initialLoad()
        var iteration = 0

        val result = benchmark(
            caseName = "single-change",
            beforeEach = {
                iteration += 1
                state.db.insert(
                    cipher = state.ciphers.first().copy(name = "Changed $iteration"),
                    updatedAt = T1,
                )
            },
        ) {
            state.loader.load(
                db = state.db,
                previousSnapshotsByCipherId = previous,
            ).also { load ->
                previous = load.snapshotsByCipherId
            }
        }

        assertEquals(1, result.stats.loadedPayloadCount)
        assertFalse(result.stats.isFullLoad)
    }

    @Test
    fun `bulk cipher snapshot update benchmark`() = runBlocking {
        val state = createState()
        var previous = state.initialLoad()
        var iteration = 0

        val result = benchmark(
            caseName = "bulk-change",
            beforeEach = {
                iteration += 1
                state.ciphers.take(BULK_CHANGE_COUNT).forEach { cipher ->
                    state.db.insert(
                        cipher = cipher.copy(name = "${cipher.name} $iteration"),
                        updatedAt = T1,
                    )
                }
            },
        ) {
            state.loader.load(
                db = state.db,
                previousSnapshotsByCipherId = previous,
            ).also { load ->
                previous = load.snapshotsByCipherId
            }
        }

        assertEquals(CIPHER_COUNT, result.stats.loadedPayloadCount)
        assertTrue(result.stats.isFullLoad)
    }

    private suspend fun benchmark(
        caseName: String,
        beforeEach: () -> Unit = {},
        block: suspend () -> CipherSnapshotLoadResult,
    ): CipherSnapshotLoadResult {
        val samplesNs = mutableListOf<Long>()
        var result: CipherSnapshotLoadResult? = null
        repeat(WARMUP_ITERATIONS + MEASUREMENT_ITERATIONS) { iteration ->
            beforeEach()
            val measurement = measure(block)
            result = measurement.result
            if (iteration >= WARMUP_ITERATIONS) {
                samplesNs += measurement.elapsedNs
            }
        }
        printBenchmarkSamples(
            caseName = caseName,
            samplesNs = samplesNs,
        )
        return requireNotNull(result)
    }

    private suspend fun measure(
        block: suspend () -> CipherSnapshotLoadResult,
    ): LoadMeasurement {
        val mark = TimeSource.Monotonic.markNow()
        val result = block()
        return LoadMeasurement(
            result = result,
            elapsedNs = mark.elapsedNow().inWholeNanoseconds,
        )
    }

    private fun printBenchmarkSamples(
        caseName: String,
        samplesNs: List<Long>,
    ) {
        val sortedSamples = samplesNs.sorted()
        val medianNs = sortedSamples[sortedSamples.size / 2]
        val p95Index = ceil(sortedSamples.lastIndex * 0.95).toInt()
        println(
            "cipher-snapshot/$caseName ciphers=$CIPHER_COUNT " +
                "medianMs=${formatMilliseconds(medianNs)} " +
                "p95Ms=${formatMilliseconds(sortedSamples[p95Index])}",
        )
    }

    private fun createState(): BenchmarkState {
        val db = createUploadTestDatabase().apply { insertUploadTestAccount() }
        val ciphers = (1..CIPHER_COUNT).map(::loginCipher)
        ciphers.forEach { cipher -> db.insert(cipher) }
        return BenchmarkState(
            db = db,
            ciphers = ciphers,
            loader = CipherSnapshotLoader(
                dbDispatcher = Dispatchers.IO,
                getPasswordStrength = UploadTestPasswordStrength,
            ),
        )
    }

    private fun loginCipher(index: Int) = testCipher(
        localId = "cipher-$index",
        remoteId = "remote-cipher-$index",
        localRevisionDate = T0,
        remoteRevisionDate = T0,
        attachments = emptyList(),
    ).copy(
        type = BitwardenCipher.Type.Login,
        secureNote = null,
        login = BitwardenCipher.Login(
            password = "password-$index",
            uris = emptyList(),
        ),
    )

    private fun Database.insert(
        cipher: BitwardenCipher,
        updatedAt: Instant = T0,
    ) {
        cipherQueries.insert(
            cipherId = cipher.cipherId,
            accountId = cipher.accountId,
            folderId = cipher.folderId,
            data = cipher,
            updatedAt = updatedAt,
        )
    }

    private fun formatMilliseconds(nanoseconds: Long): String =
        ((nanoseconds / 10_000L) / 100.0).toString()

    private data class BenchmarkState(
        val db: Database,
        val ciphers: List<BitwardenCipher>,
        val loader: CipherSnapshotLoader,
    ) {
        suspend fun initialLoad(): Map<String, CipherSnapshot> = loader.load(
            db = db,
            previousSnapshotsByCipherId = emptyMap(),
        ).snapshotsByCipherId
    }

    private data class LoadMeasurement(
        val result: CipherSnapshotLoadResult,
        val elapsedNs: Long,
    )

    private companion object {
        const val CIPHER_COUNT = 1_000
        const val BULK_CHANGE_COUNT = 300
        const val WARMUP_ITERATIONS = 2
        const val MEASUREMENT_ITERATIONS = 5

        val T0 = Instant.fromEpochMilliseconds(1_000L)
        val T1 = Instant.fromEpochMilliseconds(2_000L)
    }
}
