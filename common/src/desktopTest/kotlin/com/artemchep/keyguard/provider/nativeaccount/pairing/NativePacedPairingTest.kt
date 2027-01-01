package com.artemchep.keyguard.provider.nativeaccount.pairing

import com.artemchep.keyguard.crypto.staging.DefaultStagingSpoolFactory
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceJoiner
import com.artemchep.keyguard.feature.nativeaccount.pair.AddDeviceMember
import com.artemchep.keyguard.feature.nativeaccount.pair.InviteReader
import com.artemchep.keyguard.feature.nativeaccount.pair.InviteShower
import com.artemchep.keyguard.feature.nativeaccount.pair.JoiningDevice
import com.artemchep.keyguard.feature.nativeaccount.pair.JoiningPerson
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingAsk
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingInput
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingMachine
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.RecoverReader
import com.artemchep.keyguard.feature.nativeaccount.pair.RecoverShower
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeSigningKey
import com.artemchep.keyguard.provider.nativeaccount.share.hostCreate
import com.artemchep.keyguard.provider.nativeaccount.share.inviteGuest
import com.artemchep.keyguard.provider.nativeaccount.share.shareableHost
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** Both machines, starting after the handshake. Every frame travels over a virtual rate-limited link. */
class NativePacedPairingTest {
    @Test
    fun allThreeFlowsCompleteOnSlowLinks() = runTest {
        val host = shareableHost()
        lateinit var kit: ByteArray
        try {
            repeat(48) { host.hostCreate("Shared $it") }
            val guest = inviteGuest(host, "Guest", kit = { kit = it })
            try {
                for (kbps in listOf(128, 32, 16)) {
                    for (purpose in PairingPurpose.entries - PairingPurpose.Join) {
                        val helper = if (purpose == PairingPurpose.Recover) guest else host
                        NativePairingStages(DefaultStagingSpoolFactory()) {}.use { stages ->
                            exchange(helper, kit, purpose, kbps, stages)
                        }
                    }
                }
            } finally {
                kit.fill(0)
                guest.driver.close()
            }
        } finally {
            host.driver.close()
        }
    }

    private suspend fun TestScope.exchange(
        helper: SyncDevice,
        kit: ByteArray,
        purpose: PairingPurpose,
        kbps: Int,
        stages: NativePairingStages,
    ) {
        val start = checkNotNull(
            testEnrolment.showerInputs(helper.database, helper.accountId, history = stages::statements),
        )
        val p = testEnrolment.primitives
        fun nonce() = testNativeCrypto.randomBytes(32)
        val code = NativePairingCode(nonce(), start.handshakeKey, 1_900_000_000L, null, null, purpose)
        val hh = PublicBytes(nonce())
        val forward = Channel<ByteArray>()
        val reverse = Channel<ByteArray>()
        testEnrolment.newDeviceKeys("Test", "Test").use { keys ->
            testEnrolment.newJoiningPerson().use { person ->
                val a = PairingHandshake(hh, start.handshakeKey, keys.handshakeKey)
                val b = PairingHandshake(hh, keys.handshakeKey, start.handshakeKey)
                val shower = when (purpose) {
                    PairingPurpose.AddDevice -> AddDeviceMember(p, code, a, nonce(), start.statements, start.basis)
                    PairingPurpose.Invite -> InviteShower(p, code, a, nonce(), start.held, start.statements, "New")
                    PairingPurpose.Recover -> RecoverShower(p, code, a, nonce(), start.held, start.statements)
                    PairingPurpose.Join -> error("The new device shows this code")
                }
                val reader = reader(code, b, keys.joining, person.joining, kit, stages)
                val showing = async {
                    runSide(shower, Link(kbps, reverse, forward)) { ask ->
                        when {
                            ask == PairingAsk.HeldNow -> PairingInput.Held(
                                start.held,
                                start.statements,
                                stages.boxes(helper.database, helper.accountId),
                            )

                            purpose == PairingPurpose.Invite -> PairingInput.Signer(
                                helper.signer(),
                                start.held,
                                start.statements,
                            )

                            else -> helper.personKeys()
                        }
                    }
                }
                val result = runSide(reader, Link(kbps, forward, reverse)) { error("Unexpected input") }
                val end = assertIs<PairingEnd.Install>(result, "$purpose at $kbps kbit/s")
                val secrets = when (end) {
                    is PairingEnd.Joined -> end.secrets
                    is PairingEnd.Recovered -> end.secrets
                    is PairingEnd.JoinedAsGuest -> null
                }
                try {
                    val added = assertIs<PairingEnd.Added>(showing.await())
                    assertEquals(added.deviceAdd.statement.id, end.deviceAdd.statement.id)
                } finally {
                    secrets?.signingSeed?.fill(0)
                    secrets?.sealingSecret?.fill(0)
                }
            }
        }
    }

    private fun reader(
        code: NativePairingCode,
        handshake: PairingHandshake,
        device: JoiningDevice,
        person: JoiningPerson,
        kit: ByteArray,
        stages: NativePairingStages,
    ): PairingMachine {
        val storage = stages.create()
        val p = testEnrolment.primitives
        val nonce = testNativeCrypto.randomBytes(32)
        return when (code.purpose) {
            PairingPurpose.AddDevice -> AddDeviceJoiner(p, code, handshake, nonce, device, statementStorage = storage)

            PairingPurpose.Invite -> InviteReader(p, code, handshake, nonce, device, person, statementStorage = storage)

            PairingPurpose.Recover -> RecoverReader(
                p,
                code,
                handshake,
                nonce,
                device,
                kit.copyOf(),
                ::nativeSigningKey,
                statementStorage = storage,
                boxStorage = stages.create(),
            )

            PairingPurpose.Join -> error("The new device shows this code")
        }
    }

    private suspend fun TestScope.runSide(
        machine: PairingMachine,
        stream: ByteStream,
        input: (PairingAsk) -> PairingInput,
    ): PairingEnd {
        val idle = NativePairingTimings().idleMs
        val wire = NativePairingWire(stream, idle)
        val events = NativePairingEvents()
        val listener = wire.listen(this, events)
        try {
            var step = machine.start()
            while (true) {
                wire.send(step.send)
                step.end?.let { return it }
                val next = when (val ask = step.ask) {
                    null -> PairingInput.Arrived(
                        assertIs<NativePairingEvent.Arrived>(events.receiveTransfer(idle)).message,
                    )

                    is PairingAsk.ShowDigits -> PairingInput.DigitsConfirmed

                    else -> input(ask)
                }
                try {
                    step = machine.step(next)
                } finally {
                    if (next is PairingInput.PersonKeys) {
                        next.signingSeed.fill(0)
                        next.sealingSecret.fill(0)
                    }
                }
            }
        } finally {
            listener.cancel()
        }
    }

    private class Link(
        private val kbps: Int,
        private val incoming: Channel<ByteArray>,
        private val outgoing: Channel<ByteArray>,
    ) : ByteStream {
        override suspend fun write(bytes: ByteArray) {
            delay((bytes.size.toLong() * Byte.SIZE_BITS + kbps - 1) / kbps)
            outgoing.send(bytes)
        }

        override suspend fun read(): ByteArray = incoming.receive()
        override suspend fun awaitWritable() = Unit
        override suspend fun close() = Unit
    }
}
