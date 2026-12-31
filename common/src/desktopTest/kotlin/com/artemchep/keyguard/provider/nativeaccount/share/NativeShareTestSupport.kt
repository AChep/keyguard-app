@file:Suppress("TooManyFunctions") // The host's commands and the guests of the tests.

package com.artemchep.keyguard.provider.nativeaccount.share

import app.cash.sqldelight.db.SqlDriver
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameJoiner
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameWriter
import com.artemchep.keyguard.feature.nativeaccount.codec.Joined
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.InviteReader
import com.artemchep.keyguard.feature.nativeaccount.pair.InviteShower
import com.artemchep.keyguard.feature.nativeaccount.pair.NativePairingCode
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingAsk
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingEnd
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingHandshake
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingInput
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingPurpose
import com.artemchep.keyguard.feature.nativeaccount.pair.PairingStep
import com.artemchep.keyguard.feature.nativeaccount.write.Named
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSealingSources
import com.artemchep.keyguard.provider.nativeaccount.host.NativeSigned
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.NativeDeviceEnrolment
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.firstDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.handOverByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.takeByHand
import com.artemchep.keyguard.provider.nativeaccount.sync.testEnrolment
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** TEST ONLY: a wrapping that is not made, so that no Argon2id runs. */
private val UNWRAPPED = NativeAccountToken.WrappedSecret(salt = "", memoryKib = 0, passes = 0, lanes = 0, wrapped = "")

/** TEST ONLY: the first device of a new shareable account, its host's. */
internal fun shareableHost(name: String = "Host"): SyncDevice = firstDevice(name = name, type = AccountType.Shareable)

/** TEST ONLY: this device's person, by id. */
internal val SyncDevice.person: Id get() = Id.parseHex(token.person)

/** TEST ONLY: [this] host makes a collection named [name]; its id. */
internal fun SyncDevice.createCollection(name: String): Id {
    val answer = signed { signer, database, seed, now -> signer.createCollection(database, accountId, name, seed, now) }
    return assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements.single()
}

/** TEST ONLY: [this] host grants [level] on [collection] to [to]. */
internal fun SyncDevice.grant(
    collection: Id,
    to: Id,
    level: GrantLevel,
): NativeHostAnswer = signed { signer, database, seed, now ->
    signer.grant(database, accountId, collection, to, level, seed, now)
}

/** TEST ONLY: [this] host signs the `rekey` statements the module asks for. */
internal fun SyncDevice.rekey(): NativeHostAnswer = signed { signer, database, seed, now ->
    signer.rekey(database, accountId, seed, now)
}

/** TEST ONLY: [this] host renames [of]. */
internal fun SyncDevice.rename(
    of: Id,
    name: String,
): NativeHostAnswer = signed { signer, database, seed, now -> signer.rename(database, accountId, of, name, seed, now) }

/**
 * TEST ONLY: signs what [make] makes with the module's writer and [this] host's key, under its
 * lock, and takes it as the host's signer takes what it signs, with a rebuild, in one
 * transaction; for a statement no command of this step makes, such as a removal.
 */
internal fun SyncDevice.signByModule(make: (NativeAccountStore, NativeSealingSources) -> NativeSigned): Id =
    locked { database ->
        database.transactionWithResult {
            val store = store()
            NativeSealingSources(store).use { sources ->
                val signed = make(store, sources)
                try {
                    check(NativeHostSigner(testNativeCrypto).takeAndRebuild(database, store, signed, now)) {
                        "The rules do not take the host's own statement."
                    }
                } finally {
                    signed.wipe()
                }
                signed.statement.statement.id
            }
        }
    }.also {
        sessions.changed(accountId)
        checkAgainstRebuild()
    }

/**
 * TEST ONLY: what [from] hands [to] now, through the arrival path of a session's bundles, as the
 * sync's tests hand them (`handOverByHand`, then `takeByHand`): the statements, name records and
 * recovery boxes [to] may be handed, and the entries.
 */
internal fun handOver(
    from: SyncDevice,
    to: SyncDevice,
) {
    handOverByHand(from, to).bundles.forEach { bundle -> takeByHand(to, from, bundle) }
}

/** TEST ONLY: the keys whose secret [this] device stores. */
internal fun SyncDevice.storedKeys(): Set<CollectionKey> = locked { store().storedKeys() }

/** TEST ONLY: the keys [this] device holds by the module's `KeyState`. */
internal fun SyncDevice.keyStateHeld(): Set<CollectionKey> = locked {
    val holdings = store().statementHoldings()
    KeyState.of(holdings, AccountState.of(holdings)).held
}

/** TEST ONLY: [this] device stores the secret of every key `KeyState` says it holds, and no other. */
internal fun SyncDevice.assertHoldsWhatKeyStateSays() {
    assertEquals(keyStateHeld(), storedKeys(), "$this: the keys stored are not those KeyState says it holds.")
}

/** TEST ONLY: the state of the account as [this] device holds it. */
internal fun SyncDevice.state(): AccountState = locked { AccountState.of(store().statementHoldings()) }

/**
 * TEST ONLY: [host] invites a person named [name], whose first device is a new one on a database
 * of its own, through the module's state machines of flow 2 run in memory:
 * the code, the digits both confirm, the `personAdd` signed for the state the host's device reads
 * again under its lock and taken through the host's signer before message 3 goes, the invitee's
 * first `deviceAdd` taken as the device that adds a device takes the new one's. Each side's app
 * does what the pairings do, but the wrappings, which are not made.
 */
@Suppress("LongMethod") // Both sides of the invitation, and what each app does with its end.
internal fun inviteGuest(
    host: SyncDevice,
    name: String,
    driver: SqlDriver = openDriver(),
    /** What the invitee's first `deviceAdd` calls its device, and its platform. */
    label: String? = null,
    platform: String? = null,
    /** Is handed a copy of the code of the kit the invitee's device drew. */
    kit: (ByteArray) -> Unit = {},
    installWith: NativeDeviceEnrolment = testEnrolment,
    /** What the invitee's device installs, from what its reader ended with. */
    installs: (PairingEnd.JoinedAsGuest) -> PairingEnd.JoinedAsGuest = { it },
): SyncDevice {
    val crypto = testNativeCrypto
    val primitives = testEnrolment.primitives
    val keys = testEnrolment.newDeviceKeys(label, platform)
    val person = testEnrolment.newJoiningPerson()
    val inputs = checkNotNull(host.locked { testEnrolment.showerInputs(it, host.accountId) })
    val code = NativePairingCode(
        crypto.randomBytes(32),
        inputs.handshakeKey,
        1_794_816_000L,
        null,
        null,
        PairingPurpose.Invite,
    )
    // The two sides of one Noise handshake share its hash.
    val hh = PublicBytes(crypto.randomBytes(32))
    val shower = InviteShower(
        primitives,
        code,
        PairingHandshake(hh, inputs.handshakeKey, keys.handshakeKey),
        crypto.randomBytes(32),
        inputs.held,
        inputs.statements,
        name,
    )
    val reader = InviteReader(
        primitives,
        code,
        PairingHandshake(hh, keys.handshakeKey, inputs.handshakeKey),
        crypto.randomBytes(32),
        keys.joining,
        person.joining,
    )
    val run = InMemoryPairing(
        steps = listOf(shower::step, reader::step),
        // Read again under the host's lock once the password was given.
        signer = {
            host.locked {
                val store = host.store()
                PairingInput.Signer(host.signer(), store.statements(), store.keptStatementBytes())
            }
        },
        store = { named ->
            host.signByModule { _, _ -> NativeSigned(named.statement, nameRecord = named.nameRecord) }
        },
    )
    val ends = run.run(shower.start(), reader.start())
    val invited = assertIs<PairingEnd.Added>(ends.first, "${ends.first}")
    val joined = installs(assertIs<PairingEnd.JoinedAsGuest>(ends.second, "${ends.second}"))
    host.locked { database ->
        database.transactionWithResult {
            testEnrolment.takeAdded(database, host.accountId, invited, host.now)
        }
    }
    host.sessions.changed(host.accountId)
    host.checkAgainstRebuild()

    Database.Schema.create(driver)
    val database = createUploadTestDatabase(driver)
    val token = testEnrolment.token(joined, keys, person) { _, _ -> UNWRAPPED }
    database.transaction { installWith.install(database, token, joined, host.now) }
    val device = SyncDevice(
        name = name,
        driver = driver,
        database = database,
        token = token,
        personSeed = person.joining.signingSeed.copyOf(),
        sealingSecret = person.joining.sealingSecret.copyOf(),
    )
    kit(person.joining.kitCode.copyOf())
    keys.close()
    person.close()
    device.now = host.now
    device.checkAgainstRebuild()
    return device
}

/**
 * TEST ONLY: two sides of a pairing run against each other in memory, every message cut into
 * frames and joined; the digits confirmed on both, the host's key handed in where it is asked
 * for ([signer]), and a statement a step hands out stored ([store]) before what it sends goes.
 */
private class InMemoryPairing(
    private val steps: List<(PairingInput) -> PairingStep>,
    private val signer: () -> PairingInput,
    private val store: (Named) -> Unit,
) {
    private val writers = listOf(FrameWriter(), FrameWriter())
    private val joiners = listOf(FrameJoiner(), FrameJoiner())
    private val queue = ArrayDeque<Pair<Int, PairingInput>>()
    private val ends = arrayOfNulls<PairingEnd>(2)

    fun run(
        first: PairingStep,
        second: PairingStep,
    ): Pair<PairingEnd?, PairingEnd?> {
        handle(0, first)
        handle(1, second)
        var count = 0
        while (queue.isNotEmpty() && count++ < STEPS) {
            val (side, input) = queue.removeFirst()
            handle(side, steps[side](input))
        }
        return ends[0] to ends[1]
    }

    private fun handle(
        side: Int,
        step: PairingStep,
    ) {
        step.store?.let(store)
        step.send.forEach { message -> writers[side].frames(message).forEach { deliver(1 - side, it) } }
        when (step.ask) {
            is PairingAsk.ShowDigits -> queue += side to PairingInput.DigitsConfirmed
            PairingAsk.AppPassword -> queue += side to signer()
            PairingAsk.HeldNow -> error("Flow 2 never asks for the holdings")
            is PairingAsk.AcceptAccount -> error("Flow 2 never asks to accept the account")
            null -> Unit
        }
        step.end?.let { ends[side] = it }
    }

    private fun deliver(
        side: Int,
        frame: ByteArray,
    ) {
        when (val joined = joiners[side].accept(frame)) {
            is Joined.Message -> joined.messages.forEach { queue += side to PairingInput.Arrived(it) }
            Joined.More -> Unit
            is Joined.Refused -> error("The frames broke: ${joined.reason}")
        }
    }

    private companion object {
        const val STEPS = 200
    }
}
