package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.KeyState
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.FakeCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.KeySecret
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.bytes
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.codec.deviceSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.codec.personSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.give.MemoryGiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Change
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** A person of the account a test made: their id, their key, and their sealing secret. */
class TestPerson(
    val id: Id,
    val signer: PersonSigner,
    val sealingSecret: ByteArray,
)

/**
 * An account of [type] made through the writers, as bytes, with the fake cryptography: the
 * host's first device holds [holdings], into which every statement made here is taken by the
 * rules. Every statement's bytes are kept, so a test reads keyboxes back and opens them, and
 * every key secret the writers hand back is kept as the caller's store would keep it. Entries
 * are typed headers: the cut-offs read no bytes of them.
 */
class HostFixture(
    type: AccountType = AccountType.Shareable,
    val codec: HostCodec = HostCodec.fake(),
) {
    val primitives = codec.primitives
    val writer = StatementWriter(primitives)
    val hosts = HostStatementWriter(primitives)
    private val keyCodec = CollectionKeys(primitives)

    private var drawn = 100

    /** 32 bytes no other call gives. */
    fun fresh(): ByteArray = bytes(drawn++, 32)

    val made: NewAccount = assertIs<Signed.Done<NewAccount>>(
        writer.newAccount(
            type,
            "Host",
            NewAccountSecrets(codec.personSeed, codec.sealingSecret, fresh(), codec.deviceSeed, fresh()),
            codec.person,
            codec.deviceKey(codec.deviceSeed),
        ),
    ).value
    val acct: Id = made.account
    val host = TestPerson(
        acct,
        PersonSigner(codec.person, codec.personSignKey, codec.sealing.publicKey, codec.personPqSignKey),
        codec.sealingSecret,
    )

    /** Every statement's bytes, by id. */
    val bytes = mutableMapOf(made.genesis.statement.id to made.genesis.bytes, made.device to made.deviceAdd.bytes)

    /** Every statement made here, as the writer finished it. */
    private val signed = mutableMapOf<Id, FinishedStatement>()

    /** Every key secret handed back, as the caller's store keeps them. */
    val secrets = mutableMapOf<CollectionKey, ByteArray>()

    /** What the caller hands the writer: statements' bytes and key secrets. */
    val sources = object : SealingSources {
        override fun personStatement(person: Id): ByteArray? = bytes[person]

        override fun keysWithSecret(): Set<CollectionKey> = secrets.keys.toSet()

        override fun keySecret(key: CollectionKey): ByteArray? = secrets[key]
    }

    /** The bytes of the account's `genesis`, which `personAdd` and `rename` are handed. */
    val genesis: ByteArray get() = made.genesis.bytes

    var holdings: Holdings = empty(acct, made.device, type).let { take(take(it, made.genesis), made.deviceAdd) }

    val held: StatementsHeld get() = StatementsHeld.of(holdings)

    fun questions(of: Holdings = holdings): MemoryGiveQuestions = MemoryGiveQuestions.of(of)

    fun state(of: Holdings = holdings): AccountState = AccountState.of(of)

    fun keys(of: Holdings = holdings): KeyState = KeyState.of(of, AccountState.of(of))

    /** [holdings] after [finished] is taken, which must be. */
    fun take(
        holdings: Holdings,
        finished: FinishedStatement,
    ): Holdings {
        bytes[finished.statement.id] = finished.bytes
        signed[finished.statement.id] = finished
        val taken = takeStatement(holdings, finished.statement)
        assertEquals(StatementAnswer.Take, taken.answer, finished.statement::class.simpleName)
        return taken.holdings
    }

    /** The host's first device takes [finished]. */
    fun hostTakes(finished: FinishedStatement): FinishedStatement {
        holdings = take(holdings, finished)
        return finished
    }

    /** A guest named [name], added by the host and taken by its device. */
    fun guest(name: String = "Guest"): TestPerson {
        val seed = fresh()
        val sealing = fresh()
        val sealKey = SealingKeys.of(primitives, sealing).publicKey
        val signKey = PublicBytes(codec.crypto.ed25519PublicKey(seed))
        val added = assertIs<Signed.Done<Named>>(
            hosts.personAdd(
                held,
                Invitee(signKey, sealKey, PublicBytes(fresh()), pqSignKeyOf(primitives, seed)),
                name,
                host.signer,
                genesis,
            ),
        ).value
        hostTakes(added.statement)
        val signer = PersonSigner(codec.personKey(seed), signKey, sealKey, pqSignKeyOf(primitives, seed))
        return TestPerson(added.statement.statement.id, signer, sealing)
    }

    /** A new device of [person], its `deviceAdd` signed in two halves, taken by the host's first device. */
    fun device(person: TestPerson): DeviceAdd {
        val seed = fresh()
        val basis = statementBasis(held.copy(person = person.id))
        val half = checkNotNull(
            writer.deviceAddHalf(
                acct, basis.by, basis.n, basis.prev, PublicBytes(codec.crypto.ed25519PublicKey(seed)),
                SealingKeys.of(primitives, fresh()).publicKey, devicePqSignKeyOf(primitives, seed),
                codec.deviceKey(
                    seed,
                ),
                minimum = 1uL,
            ),
        )
        val finished = assertIs<FinishedStatement>(writer.finishDeviceAdd(half, person.signer, minimum = 1uL))
        hostTakes(finished)
        return finished.statement as DeviceAdd
    }

    /** A collection the host makes; its key's secret is kept. Its id. */
    fun create(): Id {
        val created = assertIs<Signed.Done<CreatedCollection>>(writer.create(held, host.signer, genesis)).value
        hostTakes(created.statement)
        keep(created.statement.statement.id, created.key)
        return created.statement.statement.id
    }

    fun keep(
        collection: Id,
        key: KeySecret,
    ) {
        secrets[CollectionKey(collection, key.id)] = key.secret
    }

    fun keep(keys: List<NewKey>) = keys.forEach { keep(it.collection, it.key) }

    /** A grant the host's first device signs from its state, not taken. */
    fun tryGrant(
        collection: Id,
        to: Id,
        level: GrantLevel = GrantLevel.View,
        from: SealingSources = sources,
    ): Signed<Granted> = hosts.grant(held, collection, to, level, host.signer, from)

    /** A rekey the host's first device signs from its state, not taken. */
    fun rekeyed(): Rekeyed = assertIs<Signed.Done<Rekeyed>>(hosts.rekey(held, host.signer, sources)).value

    /**
     * [target] planned from the first device's state leaving out what [leaving] says, as a
     * removal that did not fit would, and signed, through the signing a caller uses; not taken.
     */
    internal fun removeLeaving(
        target: RemovalTarget,
        leaving: Leaving,
    ): SignedRemoval {
        val signed = hosts.remove(questions(), target, host.signer, sources, forced = leaving)
        val removal = assertIs<Signed.Done<SignedRemoval>>(signed).value
        assertEquals(removal.plan.size, removal.statement.bytes.size, "the plan's size is the statement's")
        return removal
    }

    /** The kind's fields of the statement [bytes]. */
    fun kindOf(bytes: ByteArray) = codec.statements.read(bytes).ok().fields.kind

    /** A grant the host signs and takes. */
    fun grant(
        collection: Id,
        to: TestPerson,
        level: GrantLevel = GrantLevel.Edit,
    ): Granted {
        val granted = assertIs<Signed.Done<Granted>>(tryGrant(collection, to.id, level)).value
        hostTakes(granted.statement)
        return granted
    }

    /** Signs [target] from the host's first device's state and takes it; keeps its new keys. */
    fun remove(target: RemovalTarget): SignedRemoval {
        val removal = assertIs<Signed.Done<SignedRemoval>>(hosts.remove(questions(), target, host.signer, sources))
            .value
        assertEquals(removal.plan.size, removal.statement.bytes.size, "the plan's size is the statement's")
        assertEquals(removal.plan.prev.toSet(), removal.statement.statement.base.prev, "the plan's prev, signed")
        hostTakes(removal.statement)
        keep(removal.newKeys)
        return removal
    }

    /** A second device of the host, holding [statements] of the first's and its own `deviceAdd`. */
    fun secondHostDevice(statements: Collection<Id> = holdings.statements.keys): Holdings {
        val seed = fresh()
        val basis = statementBasis(held)
        val half = checkNotNull(
            writer.deviceAddHalf(
                acct, basis.by, basis.n, basis.prev, PublicBytes(codec.crypto.ed25519PublicKey(seed)),
                SealingKeys.of(primitives, fresh()).publicKey, devicePqSignKeyOf(primitives, seed),
                codec.deviceKey(
                    seed,
                ),
                minimum = 1uL,
            ),
        )
        val finished = assertIs<FinishedStatement>(writer.finishDeviceAdd(half, host.signer, minimum = 1uL))
        hostTakes(finished)
        val start = empty(acct, finished.statement.id, holdings.account.type)
        return (statements + finished.statement.id).fold(start) { held, id -> takeBytes(held, id) }
    }

    /** [holdings] after the statement [id], whose bytes this fixture keeps, is taken. */
    fun takeBytes(
        holdings: Holdings,
        id: Id,
    ): Holdings = if (holdings.holdsStatement(id)) holdings else take(holdings, finished(id))

    /** The statement [id] as the writer finished it. */
    fun finished(id: Id): FinishedStatement = signed.getValue(id)

    fun read(id: Id): StatementObject = codec.statements.read(bytes.getValue(id)).ok()

    /** The size of the statement [bytes] would be with no id in `prev`: what a plan is sized by. */
    fun sizeWithoutPrev(bytes: ByteArray): Int {
        val fields = codec.statements.read(bytes).ok().fields
        return codec.statements.size(fields.copy(common = fields.common.copy(prev = emptyList())))
    }

    /**
     * What [person]'s sealing secret opens of every keybox for them in [statement], checked
     * against the commitments [statements] declare.
     */
    fun opened(
        statement: Id,
        person: TestPerson,
        statements: Collection<Id> = bytes.keys,
    ): List<KeySecret> {
        val commits = statements.flatMap { read(it).declaredKeys }.associate { it.id to it.commit }
        val kind = read(statement).fields.kind
        val sealing = SealingKeys.of(primitives, person.sealingSecret)
        return kind.keysPart?.boxes.orEmpty()
            .filter { it.person == person.id }
            .flatMap { box -> keyCodec.openKeybox(acct, box, sealing, commits::get) }
    }

    /** Every keybox of [statement] opened with [person]'s sealing secret, whoever it is for. */
    fun openedByAnyone(
        statement: Id,
        person: TestPerson,
    ): List<KeySecret> {
        val commits = bytes.keys.flatMap { read(it).declaredKeys }.associate { it.id to it.commit }
        val sealing = SealingKeys.of(primitives, person.sealingSecret)
        return read(statement).fields.kind.keysPart?.boxes.orEmpty()
            .flatMap { box -> keyCodec.openKeybox(acct, box, sealing, commits::get) }
    }

    private var entries = 0

    /** An entry of [device]'s chain under [auth], written under [key], after [prev]. */
    fun entry(
        device: DeviceAdd,
        auth: Id,
        key: Id,
        prev: EntryHeader? = null,
    ): EntryHeader = entry(device, auth, KeyRef.OfCollection(key), prev)

    /** An entry of [device]'s chain under [auth], written under [key], after [prev]. */
    fun entry(
        device: DeviceAdd,
        auth: Id,
        key: KeyRef,
        prev: EntryHeader? = null,
    ): EntryHeader {
        entries += 1
        val id = Id.of(ByteArray(32) { if (it < 4) (entries shr (8 * (3 - it))).toByte() else 7 })
        return EntryHeader(
            id = id,
            device = device.id,
            auth = auth,
            prev = prev?.id,
            key = key,
            signed = true,
            change = Change(
                item = Id.of(bytes(entries, 16)),
                time = entries.toULong(),
                set = setOf(FieldPath("a")),
                deleted = emptySet(),
                replaces = emptySet(),
            ),
        )
    }

    /** [entries] in a row of one chain: each names the one before as `prev`. */
    fun chain(
        device: DeviceAdd,
        auth: Id,
        key: Id,
        count: Int,
        after: EntryHeader? = null,
    ): List<EntryHeader> = (1..count)
        .runningFold(after) { prev, _ -> entry(device, auth, key, prev) }
        .drop(1)
        .map { checkNotNull(it) }

    /** The host's first device holds [headers] too. */
    fun hold(headers: Collection<EntryHeader>) {
        holdings = holdings.copy(
            headers = holdings.headers + headers.associateBy { it.id },
            payloads = holdings.payloads + headers.map { it.id },
        )
    }

    /** The one open key of [collection] the host's first device holds. */
    fun openKey(
        collection: Id,
        of: Holdings = holdings,
    ): Id {
        val keys = keys(of)
        return keys.held.filter { it.collection == collection && it !in keys.closed }.minOf { it.key }
    }

    fun answers(of: Holdings = holdings): DeviceAnswers = DeviceAnswers.of(of)

    companion object {
        fun empty(
            acct: Id,
            device: Id,
            type: AccountType,
            person: Id = acct,
        ) = Holdings(
            account = Account(acct, type),
            person = person,
            device = device,
            statements = emptyMap(),
            keptBeside = emptyMap(),
            headers = emptyMap(),
            payloads = emptySet(),
            erased = emptySet(),
            foundVoid = emptySet(),
        )
    }
}

/** The plan of a ready answer. */
fun Planned<RemovalPlan>.ready(): RemovalPlan = assertIs<Planned.Ready<RemovalPlan>>(this).plan

/**
 * The cryptography a [HostFixture] runs on, and the host's own seeds and keys: the fake one
 * by default, the native library's in the desktop tests.
 */
class HostCodec(
    val crypto: NativeAccountCrypto,
    val signingKey: (ByteArray) -> SigningKey,
) {
    val primitives = Primitives(crypto)
    val statements = Statements(primitives)
    val personSeed = bytes(1, 32)
    val person = personKey(personSeed)
    val personSignKey = PublicBytes(crypto.ed25519PublicKey(personSeed))
    val personPqSignKey = pqSignKeyOf(primitives, personSeed)
    val personPublicKey = PersonPublicKey(personSignKey, personPqSignKey)
    val sealingSecret = bytes(2, 32)
    val sealing = SealingKeys.of(primitives, sealingSecret)
    val deviceSeed = bytes(3, 32)
    val device = signingKey(deviceSeed)

    /** A person's key of [seed]: [signingKey] and the ML-DSA-65 half. */
    fun personKey(seed: ByteArray): PersonSigningKey = personSigningKey(primitives, seed, signingKey(seed))

    /** A device's key of [seed] for its `deviceAdd`: [signingKey] and the device's ML-DSA-65 half. */
    fun deviceKey(seed: ByteArray): PersonSigningKey = deviceSigningKey(primitives, seed, signingKey(seed))

    /** An invitee with this codec's person's keys and the given [kit]. */
    fun invitee(kit: PublicBytes) = Invitee(personSignKey, sealing.publicKey, kit, personPqSignKey)

    companion object {
        fun fake(): HostCodec {
            val crypto = FakeCrypto()
            return HostCodec(crypto, crypto::signingKey)
        }
    }
}
