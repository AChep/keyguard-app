package com.artemchep.keyguard.common.usecase.impl

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.io
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.model.AccountTask
import com.artemchep.keyguard.common.model.CheckPasswordSetLeakRequest
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DWatchtowerAlertType
import com.artemchep.keyguard.common.model.P2pGroupId
import com.artemchep.keyguard.common.model.PasswordPwnage
import com.artemchep.keyguard.common.service.watchtower.WatchtowerSyncToken
import com.artemchep.keyguard.common.usecase.CheckPasswordSetLeak
import com.artemchep.keyguard.common.usecase.GetBreachesLatestDate
import com.artemchep.keyguard.common.usecase.GetCheckPwnedPasswords
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.provider.bitwarden.usecase.CipherExpiringCheckImpl
import com.artemchep.keyguard.provider.keyguard.applink.AppLinkTestDevice
import com.artemchep.keyguard.provider.keyguard.applink.saveAppLinkMembership
import com.artemchep.keyguard.test.TestGetCheckPinPasswords
import com.artemchep.keyguard.test.withTempDirectory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import org.junit.Assume.assumeTrue
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime

/** Three evaluation batches, two read batches and ten write batches of a scan. */
private const val FOREGROUND_LOGINS = 300

@OptIn(ExperimentalCoroutinesApi::class)
class WatchtowerFileBackedIntegrationTest {
    @Test
    fun `both scan modes honor earlier peer reads and ignore later read-only changes`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        withTempDirectory("linked-watchtower") { path ->
            AppLinkTestDevice("peer").use { peer ->
                peer.link()
                val file = path.resolve("vault.db").toFile()
                val fixture = WatchtowerFileBackedFixture(file, this, dispatcher, dispatcher)
                try {
                    fixture.seed(logins = 2)
                    val db = fixture.database()
                    db.saveAppLinkMembership(peer.membership())
                    val tokens = requireNotNull(WatchtowerSyncToken.forLink(db, peer.crypto))
                    var evaluations = 0
                    val processors = WatchtowerClientMode.entries.map { scanMode ->
                        object : WatchtowerClientTyped {
                            override val type = scanMode.ordinal.toLong() + 1
                            override val mode = scanMode
                            override fun version() = flowOf("1")
                            override suspend fun process(ciphers: List<DSecret>): List<WatchtowerClientResult> {
                                evaluations += ciphers.size
                                return ciphers.map {
                                    WatchtowerClientResult(value = it.name, threat = true, cipher = it)
                                }
                            }
                        }
                    }
                    val first = watchtowerLogin(0)
                    processors.forEach { processor ->
                        db.watchtowerThreatReadQueries.insert(
                            entryId = "entry",
                            deviceId = "peer",
                            groupId = P2pGroupId.APP_LINK_ID,
                            token = tokens.of(first.service.remote?.id, processor.type, first.name),
                        )
                    }
                    fixture.start(processors)
                    advanceUntilIdle()
                    val alerts = db.watchtowerThreatQueries.getThreats().executeAsList()
                    assertEquals(4, alerts.size)
                    assertEquals(2, alerts.count { it.read && it.cipherId == first.cipherId })
                    assertEquals(2, alerts.count { !it.read })
                    val before = evaluations
                    db.watchtowerThreatQueries.markAllAsRead()
                    advanceUntilIdle()
                    assertEquals(before, evaluations)
                    fixture.rename(first.cipherId, "New value")
                    advanceUntilIdle()
                    val unread = db.watchtowerThreatQueries.getThreats().executeAsList().filterNot { it.read }
                    assertEquals(listOf(first.cipherId, first.cipherId), unread.map { it.cipherId })
                } finally {
                    fixture.close()
                }
            }
        }
    }

    @Test
    fun `foreground reads and history writes complete during a multi-batch scan`() =
        exerciseForegroundDuringScan(WatchtowerPasswordStrength(TestGetCheckPinPasswords(true)))

    @Test
    fun `a whole-vault scan publishes many alerts in one transaction`() =
        exerciseForegroundDuringScan(wholeVaultCheck(threat = true))

    @Test
    fun `a clean whole-vault scan leaves the alert rows untouched`() =
        exerciseForegroundDuringScan(wholeVaultCheck(threat = false), expectRows = false)

    private fun exerciseForegroundDuringScan(
        processor: WatchtowerClientTyped,
        expectRows: Boolean = true,
    ) = runBlocking {
        withTempDirectory("watchtower-contention") { path ->
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
                val held = HeldWatchtowerWrite(holdAtAlertRead = !expectRows)
                val fixture = WatchtowerFileBackedFixture(
                    file = path.resolve("vault.db").toFile(),
                    parent = this,
                    workerDispatcher = worker,
                    heldWrite = held,
                )
                try {
                    fixture.seed(logins = FOREGROUND_LOGINS)
                    // This test runs in real time, and nothing edits the vault before the scan.
                    fixture.start(listOf(processor), debounceMs = 0L)
                    withTimeout(10.seconds) { held.watchtowerReachedSql.await() }

                    val history = async { measureTime { fixture.openCipher(0) } }
                    try {
                        withTimeout(10.seconds) { held.historyQueued.await() }
                        val wordlist = withTimeout(10.seconds) { fixture.wordlists.get().first().single() }
                        assertEquals("Test wordlist", wordlist.name)
                        assertFalse(history.isCompleted, "The history write completed before Watchtower unlocked")
                    } finally {
                        held.release()
                    }

                    val historyWait = withTimeout(10.seconds) { history.await() }
                    val ids = fixture.snapshots().first().map { it.key.cipherId }
                    assertEquals(FOREGROUND_LOGINS, ids.size)
                    if (expectRows) {
                        fixture.awaitReports(processor, ids)
                        fixture.assertHistoryWriteOrder(processor.mode)
                    } else {
                        fixture.assertNoScanRows(processor.type, ids)
                        assertEquals(0, fixture.writeStatements)
                    }
                    assertFalse(held.timedOut)
                    val historyRows = fixture.database().cipherUsageHistoryQueries.get(2).executeAsList()
                    assertEquals(listOf("login-0"), historyRows.map { it.cipherId })
                    println("Watchtower mode=${processor.mode}, expectRows=$expectRows, history latency=$historyWait")
                } finally {
                    fixture.close()
                }
            }
        }
    }

    @Test
    fun `sync cancels a stale evaluation and the worker evaluates the new revision`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        withTempDirectory("watchtower-sync") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            val started = CompletableDeferred<Unit>()
            val cancelled = CompletableDeferred<Unit>()
            val edited = CompletableDeferred<Unit>()
            val resumeSync = CompletableDeferred<Unit>()
            val evaluatedNames = mutableListOf<String>()
            val processor = object : WatchtowerClientTyped {
                override val type = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true)).type
                override fun version() = flowOf("1")

                override suspend fun process(ciphers: List<DSecret>): List<WatchtowerClientResult> {
                    val cipher = ciphers.single()
                    evaluatedNames += cipher.name
                    if (started.complete(Unit)) {
                        try {
                            awaitCancellation()
                        } finally {
                            cancelled.complete(Unit)
                        }
                    }
                    return listOf(WatchtowerClientResult(value = cipher.name, threat = true, cipher = cipher))
                }
            }
            try {
                fixture.seed(logins = 1)
                fixture.start(listOf(processor))
                started.await()
                val sync = async {
                    fixture.watchdog.track(WATCHTOWER_TEST_ACCOUNT, AccountTask.SYNC, ioEffect {
                        cancelled.await()
                        fixture.edit(watchtowerLogin(0).copy(name = "Synced revision"))
                        edited.complete(Unit)
                        resumeSync.await()
                    }).bind()
                }
                edited.await()
                advanceUntilIdle()
                assertTrue(cancelled.isCompleted)
                assertEquals(0, fixture.writeStatements)
                assertEquals(listOf("Cipher"), evaluatedNames)
                resumeSync.complete(Unit)
                sync.await()
                advanceUntilIdle()

                val report = fixture.database().watchtowerThreatQueries
                    .getScanRows(listOf("login-0"), listOf(processor.type)).executeAsOne()
                assertEquals(listOf("Cipher", "Synced revision"), evaluatedNames)
                assertEquals("Synced revision", fixture.alertValue("login-0", processor.type))
                assertEquals(1L, report.cipherDataRevCounter)
            } finally {
                resumeSync.complete(Unit)
                fixture.close()
            }
        }
    }

    @Test
    fun `a version change cancels an evaluation while the scan dispatcher is occupied`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val started = CompletableDeferred<Job>()
        val finish = CountDownLatch(1)
        val version = MutableStateFlow("1")
        val processor = object : WatchtowerClientTyped {
            override val type = DWatchtowerAlertType.BROAD_URIS.value
            override val mode = WatchtowerClientMode.ALL
            override fun version() = version

            override suspend fun process(ciphers: List<DSecret>): List<WatchtowerClientResult> {
                started.complete(checkNotNull(currentCoroutineContext()[Job]))
                // Model a CPU-bound loop by keeping the only scan thread busy without suspending.
                check(finish.await(10, TimeUnit.SECONDS))
                return emptyList()
            }
        }
        withTempDirectory("watchtower-cancel-busy-check") { path ->
            Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { worker ->
                val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, worker, dispatcher)
                try {
                    fixture.seed(logins = 1)
                    fixture.start(listOf(processor))
                    val evaluation = started.await()
                    version.value = "2"
                    runCurrent()
                    assertTrue(evaluation.isCancelled)
                } finally {
                    finish.countDown()
                    fixture.close()
                }
            }
        }
    }

    @Test
    fun `whole-vault checks recheck surviving entries after a peer is deleted`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val processor = object : WatchtowerClientTyped {
            override val type = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true)).type
            override val mode = WatchtowerClientMode.ALL
            override fun version() = flowOf("1")

            override suspend fun process(ciphers: List<DSecret>) = ciphers.map { cipher ->
                WatchtowerClientResult(threat = ciphers.size > 1, cipher = cipher)
            }
        }
        withTempDirectory("watchtower-peer-deletion") { path ->
            val fixture = WatchtowerFileBackedFixture(path.resolve("vault.db").toFile(), this, dispatcher, dispatcher)
            try {
                fixture.seed(logins = 2)
                fixture.start(listOf(processor))
                advanceUntilIdle()
                val queries = fixture.database().watchtowerThreatQueries
                assertEquals(2, queries.getThreats().executeAsList().size)

                fixture.delete("login-1")
                advanceUntilIdle()
                assertTrue(queries.getThreats().executeAsList().isEmpty())
            } finally {
                fixture.close()
            }
        }
    }

    @Test
    fun `repeated edits complete and Watchtower progresses on a 5000 item file backed vault`() = runBlocking {
        assumeTrue(System.getenv("KEYGUARD_WATCHTOWER_STRESS") == "1")
        withTempDirectory("watchtower-stress") { path ->
            for (scan in listOf(false, true)) {
                val file = path.resolve("vault-$scan.db").toFile()
                val fixture = WatchtowerFileBackedFixture(file, this, Dispatchers.Default.limitedParallelism(1))
                val strength = WatchtowerPasswordStrength(TestGetCheckPinPasswords(true))
                val broad = wholeVaultCheck(threat = false)
                val breach = watchtowerStressBreachCheck()
                val expiry = WatchtowerExpiring(CipherExpiringCheckImpl())
                val expiredCard = watchtowerCipher("expired-card").copy(
                    type = BitwardenCipher.Type.Card,
                    secureNote = null,
                    card = BitwardenCipher.Card(expMonth = "1", expYear = "2000"),
                )
                val alertTypes = MutableStateFlow<Set<Long>?>(null)
                var observer: Job? = null
                try {
                    fixture.seed(logins = 5_000, card = expiredCard)
                    observer = fixture.alerts()
                        .onEach { alerts -> alertTypes.value = alerts.map { it.type }.toSet() }
                        .launchIn(this)
                    assertEquals(emptySet(), withTimeout(10.seconds) { alertTypes.first { it != null } })
                    if (scan) {
                        fixture.start(listOf(expiry, strength, broad, breach))
                        withTimeout(10.seconds) { fixture.awaitFirstWatchtowerWrite() }
                    }
                    val itemTypes = if (scan) listOf(strength.type, breach.type) else emptyList()
                    val workload = fixture.exerciseEditBursts(itemTypes)
                    assertEquals(20, workload.editSamples.size)
                    if (scan) {
                        assertTrue(workload.writesDuringSamples > 0, "The edits must overlap the scan")
                        val ids = fixture.snapshots().first().map { it.key.cipherId }
                        val loginIds = ids - expiredCard.cipherId
                        for (processor in listOf(strength, breach)) {
                            fixture.awaitReports(processor, loginIds)
                            fixture.assertNoScanRows(processor.type, listOf(expiredCard.cipherId))
                        }
                        fixture.assertNoScanRows(broad.type, ids)
                        withTimeout(10.seconds) {
                            alertTypes.first { it?.containsAll(listOf(breach.type, expiry.type)) == true }
                        }
                        assertTrue(fixture.writeBatchSizes.max() <= 64)
                        val maxWrites = (ids.size * 2 + workload.editSamples.size * 2 + 1) * 2
                        assertTrue(
                            fixture.writeStatements <= maxWrites,
                            "Watchtower rewrote checked item revisions",
                        )
                    }
                    fixture.printStressSamples(scan, workload)
                } finally {
                    observer?.cancelAndJoin()
                    fixture.close()
                }
            }
        }
    }

    private suspend fun WatchtowerFileBackedFixture.awaitReports(
        processor: WatchtowerClientTyped,
        ids: List<String>,
    ) = withTimeout(30.seconds) {
        val version = processor.version().first()
        val db = database()
        val queries = db.watchtowerThreatQueries
        val types = listOf(processor.type)
        queries.getScanRows(listOf(ids.last()), types)
            .asFlow().mapToList(Dispatchers.IO)
            .first { rows -> rows.any { it.version == version } }
        val saved = withContext(Dispatchers.IO) {
            ids.chunked(256).sumOf { batch ->
                queries.getScanRows(batch, types).executeAsList().count { it.version == version }
            }
        }
        assertEquals(ids.size, saved)
    }

    private suspend fun WatchtowerFileBackedFixture.assertNoScanRows(type: Long, ids: List<String>) {
        val queries = database().watchtowerThreatQueries
        assertTrue(ids.chunked(256).all { queries.getScanRows(it, listOf(type)).executeAsList().isEmpty() })
    }
}

private fun WatchtowerFileBackedFixture.assertHistoryWriteOrder(mode: WatchtowerClientMode) {
    val batches = writeBatchSizes
    if (mode == WatchtowerClientMode.ALL) {
        assertEquals(1, batches.size)
        assertEquals(1, historyWriteAfterBatch)
    } else {
        assertTrue(historyWriteAfterBatch in 1 until batches.size, "History should finish between Watchtower batches")
        assertTrue(batches.max() <= 64, "Watchtower exceeded a 32-result write budget: $batches")
    }
}

private fun watchtowerStressBreachCheck() = WatchtowerPasswordPwned(
    checkPasswordSetLeak = object : CheckPasswordSetLeak {
        override fun invoke(request: CheckPasswordSetLeakRequest) = io(
            request.passwords.associateWith { PasswordPwnage(if (it == "fixture-password-0") 1 else 0) },
        )
    },
    getBreachesLatestDate = object : GetBreachesLatestDate {
        override fun invoke() = flowOf(null)
    },
    getCheckPwnedPasswords = object : GetCheckPwnedPasswords {
        override fun invoke() = flowOf(true)
    },
    getCheckPinPasswords = TestGetCheckPinPasswords(true),
)

private fun wholeVaultCheck(threat: Boolean) = object : WatchtowerClientTyped {
    override val type = DWatchtowerAlertType.BROAD_URIS.value
    override val mode = WatchtowerClientMode.ALL
    override fun version() = flowOf("1")
    override suspend fun process(ciphers: List<DSecret>) =
        ciphers.map { WatchtowerClientResult(threat = threat, cipher = it) }
}

private suspend fun WatchtowerFileBackedFixture.exerciseEditBursts(itemTypes: List<Long>) = withTimeout(60.seconds) {
    val db = database()
    val samples = mutableListOf<Long>()
    val editSamples = mutableListOf<Long>()
    var writesDuringSamples = 0
    repeat(5) { round ->
        val previousWrites = writeStatements
        val roundEdits = mutableListOf<String>()
        repeat(40) { sample ->
            val index = round * 40 + sample
            val id = "login-$index"
            samples += measureTime {
                db.cipherQueries.getByCipherId(id).executeAsOne()
                wordlists.get().first().single()
                openCipher(index)
                if (sample % 10 == 5) {
                    editSamples += measureTime { rename(id, "Edited $id") }.inWholeMicroseconds
                    roundEdits += id
                }
            }.inWholeMicroseconds
            delay(10L)
        }
        writesDuringSamples += writeStatements - previousWrites
        if (itemTypes.isNotEmpty()) {
            // Each burst must be followed by progress on both item checks.
            db.watchtowerThreatQueries.getScanRows(roundEdits, itemTypes).asFlow()
                .mapToList(Dispatchers.IO)
                .first { rows -> rows.count { it.cipherDataRevCounter == 1L } == roundEdits.size * itemTypes.size }
        }
    }
    WatchtowerEditStressSamples(samples, editSamples, writesDuringSamples)
}

private data class WatchtowerEditStressSamples(
    val samples: List<Long>,
    val editSamples: List<Long>,
    val writesDuringSamples: Int,
)

private fun WatchtowerFileBackedFixture.printStressSamples(scan: Boolean, workload: WatchtowerEditStressSamples) {
    val sorted = workload.samples.sorted()
    val sortedEdits = workload.editSamples.sorted()
    println(
        "Watchtower active=$scan p95=${sorted.percentile(0.95)}µs " +
                "p99=${sorted.percentile(0.99)}µs " +
                "editP95=${sortedEdits.percentile(0.95)}µs " +
                "editP99=${sortedEdits.percentile(0.99)}µs " +
                "scanDmlDuringSamples=${workload.writesDuringSamples} " +
                "scanDmlTotal=$writeStatements pendingReads=$pendingSelects",
    )
}

private fun List<Long>.percentile(fraction: Double) = this[ceil(size * fraction).toInt() - 1]
