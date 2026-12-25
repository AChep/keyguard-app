package com.artemchep.keyguard.provider.nativeaccount.recovery.fixture

import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.crypto.staging.DefaultStagingSpoolFactory
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.pair.Handshakes
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingAsk
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingInput
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMessage
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMessages
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.RecoverReader
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.provider.nativeaccount.crypto.NativeAccountCryptoImpl
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeSigningKey
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.pairing.NativePairingStages
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceEnrolment
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceKeys
import kotlin.time.Clock
import kotlin.time.TimeSource

internal const val TEST_PASSWORD = "synthetic recovery trial"

/** The measured path starts at the reader, after the transport handshake. */
internal class RecoveryTrial(
    private val fixture: RecoveryFixture,
    private val scenario: Workload,
    private val report: (String) -> Unit = {},
) {
    private val crypto = NativeAccountCryptoImpl()
    private val enrolment = NativeDeviceEnrolment(crypto, NativeKeyWrapping(NoNativeHardwareKey()))
    private val timings = mutableMapOf<String, Long>()

    fun result(): String = timings.entries.joinToString(" ") { (phase, elapsed) -> "${phase}Ms=$elapsed" }

    private inline fun <T> measure(
        phase: String,
        block: () -> T,
    ): T {
        report("phase=$phase")
        val start = TimeSource.Monotonic.markNow()
        return block().also { timings[phase] = start.elapsedNow().inWholeMilliseconds }
    }

    fun restore(database: Database): FinishedStatement? =
        NativePairingStages(DefaultStagingSpoolFactory()) {}.use { stages -> restore(database, stages) }

    private fun restore(
        database: Database,
        stages: NativePairingStages,
    ): FinishedStatement? {
        check(database.accountQueries.get().executeAsList().isEmpty())
        enrolment.newDeviceKeys("Synthetic", "Test").use { keys ->
            val end = read(keys, stages)
            if (end is PairingEnd.Failed) {
                check(end.failure == scenario.failure) { "Unexpected refusal ${end.failure}" }
                return null
            }
            check(end is PairingEnd.Recovered)
            try {
                check(scenario.failure == null)
                check(end.account == fixture.account && end.person == fixture.person)
                val token = measure("wrap") { enrolment.token(end, keys, null, TEST_PASSWORD) }
                measure("install") {
                    database.transaction { enrolment.install(database, token, end, Clock.System.now()) }
                }
                return end.deviceAdd
            } finally {
                end.secrets.signingSeed.fill(0)
                end.secrets.sealingSecret.fill(0)
            }
        }
    }

    private fun read(
        keys: NativeDeviceKeys,
        stages: NativePairingStages,
    ): PairingEnd {
        val code = NativePairingCode(
            crypto.randomBytes(32),
            fixture.helper,
            1_900_000_000L,
            null,
            null,
            PairingPurpose.Recover,
        )
        val handshake = PairingHandshake(PublicBytes(crypto.randomBytes(32)), keys.handshakeKey, fixture.helper)
        val reader = RecoverReader(
            enrolment.primitives,
            code,
            handshake,
            crypto.randomBytes(32),
            keys.joining,
            fixture.code,
            ::nativeSigningKey,
            statementStorage = stages.create(),
            boxStorage = stages.create(),
        )
        fun arrive(message: PairingMessage) = reader.step(PairingInput.Arrived(PairingMessages.write(message)))
        val nonce = crypto.randomBytes(32)
        check(reader.start().end == null)
        check(arrive(PairingMessage.Commit(Handshakes(enrolment.primitives).commitment(nonce))).send.size == 1)
        check(arrive(PairingMessage.Reveal(PublicBytes(nonce))).ask is PairingAsk.ShowDigits)
        check(reader.step(PairingInput.DigitsConfirmed).send.size == 1)
        var stopped: PairingEnd? = null
        measure("receive") {
            fixture.receive { message ->
                val step = arrive(message)
                check(step.send.isEmpty())
                stopped = step.end
                step.end == null
            }
        }
        return stopped ?: measure("verify") { checkNotNull(arrive(PairingMessage.Flow(1uL, emptyList())).end) }
    }

    /** Include opening SQLCipher and reconstructing the installed account from disk. */
    suspend fun reopen(
        added: FinishedStatement?,
        open: suspend () -> Database,
    ) = measure("reopen") {
        val accounts = open()
        val rows = accounts.accountQueries.get().executeAsList()
        if (added == null) {
            check(scenario.failure != null && rows.isEmpty())
        } else {
            val token = rows.single().data_ as NativeAccountToken
            val store = NativeAccountStore(accounts, token, enrolment.primitives)
            check(store.isEnrolled && store.account.host == fixture.account && store.person == fixture.person)
            check(store.device == added.statement.id)
            val state = AccountState.of(store.statementHoldings())
            check(state.people[fixture.person] == true && state.devices[added.statement.id]?.active == true)
        }
    }
}
