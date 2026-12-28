package com.artemchep.keyguard.provider.nativeaccount.recovery

import app.cash.sqldelight.db.SqlDriver
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.pair.PAIRING_STATEMENTS_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.nativeaccount.history.encryptedHistoryDriver
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeWrapPurpose
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.network.NetworkTrial
import com.artemchep.keyguard.provider.nativeaccount.network.networkTest
import com.artemchep.keyguard.provider.nativeaccount.noteRow
import com.artemchep.keyguard.provider.nativeaccount.recovery.fixture.RecoveryFixture
import com.artemchep.keyguard.provider.nativeaccount.recovery.fixture.RecoveryManifest
import com.artemchep.keyguard.provider.nativeaccount.recovery.fixture.RecoverySize
import com.artemchep.keyguard.provider.nativeaccount.recovery.fixture.RecoveryTrial
import com.artemchep.keyguard.provider.nativeaccount.recovery.fixture.TEST_PASSWORD
import com.artemchep.keyguard.provider.nativeaccount.recovery.fixture.Target
import com.artemchep.keyguard.provider.nativeaccount.recovery.fixture.Workload
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.share.handOver
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.hostGrant
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import kotlinx.io.Sink
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.io.encoding.Base64
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull

internal const val RECOVERY_SEED = 407
private val manifestJson = Json { encodeDefaults = true }

/** The helper has two real boxes. Larger box batches repeat the nonmatching one for load only. */
internal class RecoveryHousehold(trial: NetworkTrial) : AutoCloseable {
    val host = trial.device(shareableHost())
    private lateinit var kit: ByteArray
    val guest = trial.device(inviteGuest(host, "Guest", kit = { kit = it }))
    private val helper = checkNotNull(testEnrolment.showerInputs(host.database, host.accountId))
    private val other = checkNotNull(host.store().recoveryBoxBytes(host.person))
    private val matching = checkNotNull(guest.store().recoveryBoxBytes(guest.person))
    val initial get() = helper.statements

    fun sharedHistory(): List<ByteArray> {
        val shared = host.hostCreate("Household")
        host.hostGrant(shared, guest.person, GrantLevel.Edit)
        return checkNotNull(testEnrolment.showerInputs(host.database, host.accountId)).statements
    }

    override fun close() = kit.fill(0)

    fun write(
        directory: File,
        revision: String,
        scenario: Workload,
        history: List<ByteArray> = initial,
    ): RecoveryManifest {
        val boxes = when {
            scenario.boxes != Target.Small -> {
                check(other.size == matching.size)
                val count = PAIRING_STATEMENTS_LIMIT / other.size + 1
                List(count) { other }
            }

            scenario == Workload.Missing -> listOf(other)

            scenario == Workload.Household -> listOf(matching, other)

            else -> listOf(other, matching)
        }
        val manifest = SystemFileSystem.sink(Path(directory.absolutePath, "$scenario.bin")).buffered().use { sink ->
            sink.write(helper.handshakeKey.toByteArray())
            sink.write(host.person.toByteArray())
            sink.write(guest.person.toByteArray())
            sink.write(kit)
            val statements = sink.group(history, scenario.history)
            val batch = sink.group(boxes, scenario.boxes, matchingLast = scenario.boxes != Target.Small)
            val position = when (scenario) {
                Workload.Missing -> null
                Workload.Household -> 1
                else -> batch.count
            }
            RecoveryManifest(
                revision,
                RECOVERY_SEED,
                scenario,
                statements,
                batch,
                position,
                expected = scenario.failure?.name ?: "Recovered",
                format = 1,
            )
        }
        val text = manifestJson.encodeToString(RecoveryManifest.serializer(), manifest)
        File(directory, "$scenario.json").writeText(text)
        return manifest
    }

    private fun Sink.group(
        records: List<ByteArray>,
        target: Target,
        matchingLast: Boolean = false,
    ): RecoverySize {
        var count = 0
        var bytes = 0
        val limit = PAIRING_STATEMENTS_LIMIT
        val threshold = when (target) {
            Target.Small -> Int.MAX_VALUE
            Target.Warning -> (limit * 4 + 4) / 5
            Target.Last, Target.Over -> limit + 1
        }
        while (count < records.size && bytes < threshold) {
            val next = bytes + records[count].size
            if (target == Target.Last && next > limit) break
            bytes = next
            count++
        }
        val size = RecoverySize(count, bytes, records.getOrNull(count)?.size ?: 0)
        size.checkTarget(target, records[count - 1].size)
        repeat(count) { index ->
            val record = if (matchingLast && index == count - 1) matching else records[index]
            writeInt(record.size)
            write(record)
        }
        writeInt(0)
        return size
    }
}

internal fun <T> File.openFixture(
    scenario: Workload,
    block: (RecoveryFixture) -> T,
): T = SystemFileSystem.source(Path(absolutePath, "$scenario.bin")).buffered().use { input ->
    RecoveryFixture(input).use(block)
}

internal fun File.manifest(scenario: Workload): RecoveryManifest =
    manifestJson.decodeFromString(RecoveryManifest.serializer(), File(this, "$scenario.json").readText())
        .also { require(it.scenario == scenario) }

internal fun File.checkFixture(manifest: RecoveryManifest) = openFixture(manifest.scenario) {
    it.preflight(manifest, RecoveryKit(testEnrolment.primitives))
}

class NativeRecoveryFixtureTest {
    @Test
    fun checkCountsAndBytesOnDisk() = networkTest {
        val dir = createTempDirectory("recovery").toFile()
        try {
            RecoveryHousehold(this).use { it.write(dir, "test", Workload.Household) }
            val manifest = dir.manifest(Workload.Household)
            dir.checkFixture(manifest)
            val wrongSize = manifest.statements.copy(bytes = manifest.statements.bytes + 1)
            val wrongCount = manifest.boxes.copy(count = manifest.boxes.count + 1)
            assertFailsWith<IllegalArgumentException> { dir.checkFixture(manifest.copy(statements = wrongSize)) }
            assertFailsWith<IllegalArgumentException> { dir.checkFixture(manifest.copy(boxes = wrongCount)) }
            assertFailsWith<IllegalArgumentException> { dir.checkFixture(manifest.copy(match = 2)) }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun reopenThenReceiveSharedChange() = networkTest {
        val dir = createTempDirectory("recovery").toFile()
        try {
            RecoveryHousehold(this).use { family ->
                family.write(dir, "test", Workload.Missing)
                check(restore(dir, Workload.Missing) == null)
                family.write(dir, "test", Workload.Household)
                val added = checkNotNull(restore(dir, Workload.Household))
                val host = family.host
                val answer = host.database.transactionWithResult {
                    testEnrolment.takeAdded(host.database, host.accountId, PairingEnd.Added(added), host.now)
                }
                check(answer == StatementAnswer.Take)
                val collection = host.hostCreate("Shared")
                host.hostGrant(collection, family.guest.person, GrantLevel.Edit)
                val note = noteRow("After recovery")
                host.saved(NativeChange.NewItem(note, collection.toString()))
                val reader = device(recovered(File(dir, "Household.db"), family))
                handOver(host, reader)
                assertNotNull(reader.cipher(note.cipherId))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun restore(
        dir: File,
        scenario: Workload,
    ): FinishedStatement? {
        dir.checkFixture(dir.manifest(scenario))
        val file = File(dir, "$scenario.db")
        lateinit var trial: RecoveryTrial
        var added: FinishedStatement? = null
        dir.openFixture(scenario) { fixture ->
            trial = RecoveryTrial(fixture, scenario)
            encryptedHistoryDriver(file).use { driver ->
                Database.Schema.create(driver)
                added = trial.restore(createUploadTestDatabase(driver))
            }
        }
        var reopened: SqlDriver? = null
        try {
            trial.reopen(added) {
                createUploadTestDatabase(encryptedHistoryDriver(file).also { reopened = it })
            }
        } finally {
            reopened?.close()
        }
        return added
    }

    private fun recovered(
        file: File,
        family: RecoveryHousehold,
    ): SyncDevice {
        val driver = encryptedHistoryDriver(file)
        val database = createUploadTestDatabase(driver)
        val token = database.accountQueries.get().executeAsOne().data_ as NativeAccountToken
        val seed = NativeKeyWrapping(NoNativeHardwareKey()).open(
            family.host.person,
            family.guest.person,
            NativeWrapPurpose.SigningSeed,
            TEST_PASSWORD,
            token.signingSeed,
        )
        return checkNotNull(seed).use {
            SyncDevice("Recovered", driver, database, token, it.secret.copyOf(), Base64.decode(token.sealingSecret))
        }
    }
}
