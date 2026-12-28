@file:Suppress("TooManyFunctions") // One function for each thing a trace's ids are padded in.

package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.codec.FORMAT_VERSION
import com.artemchep.keyguard.feature.nativeaccount.codec.FakeCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Labels
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeAccountCrypto
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Change
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.CutPage
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyDeclaration
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Rekey
import com.artemchep.keyguard.feature.nativeaccount.model.Rename
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.SealingSources

// The writer signs bytes, and the format's ids are 32 bytes where a trace's are four. So a
// device's holdings are written again with every id as 32 bytes, zeros first, which keeps
// their order (padding). A person's sealing key comes only from the bytes of the statement
// that made them, whose id is its hash: the cryptography here is the fake one, but for the
// hashes of the statements made here, which give the padded id of the person they stand for.

/** [this] trace id as 32 bytes, zeros first. */
fun Id.padded(): Id {
    val bytes = toByteArray()
    return Id.of(ByteArray(32 - bytes.size) + bytes)
}

/** [this] ids, padded. */
fun Set<Id>.padded(): Set<Id> = mapTo(LinkedHashSet()) { it.padded() }

private fun StatementBase.padded() = StatementBase(id.padded(), by.padded(), n, prev.padded(), personSigned)

/** [this] keys part with every id padded. */
fun KeysPart.padded() = KeysPart(
    declarations = declarations.map { KeyDeclaration(it.collection.padded(), it.key.padded(), it.after.padded()) },
    boxes = boxes.map { Keybox(it.person.padded(), it.keys.padded()) },
)

/** [this] cut-offs with every id padded. */
fun Map<ChainId, List<Set<Id>>>.padded(): Map<ChainId, List<Set<Id>>> =
    entries.associate { (chain, cuts) -> chain.padded() to cuts.map { it.padded() } }

private fun ChainId.padded() = ChainId(device.padded(), auth.padded())

/** [this] statement with every id padded. */
@Suppress("CyclomaticComplexMethod") // One branch for each kind.
fun Statement.padded(): Statement = when (this) {
    is Genesis -> copy(base = base.padded())

    is Settings -> copy(base = base.padded())

    is PersonAdd -> copy(base = base.padded())

    is PersonRemove -> copy(base.padded(), person.padded(), last.padded(), cuts.padded(), keys.padded())

    is Rename -> copy(base = base.padded())

    is Create -> copy(base.padded(), keys.padded())

    is Grant -> copy(base.padded(), collection.padded(), person.padded(), level, keys.padded())

    is Revoke -> copy(base.padded(), grant.padded(), cuts.padded(), keys.padded())

    is Rekey -> copy(base.padded(), keys.padded())

    is Purge -> copy(base.padded(), collection.padded(), items.padded())

    is CollectionDelete -> copy(base.padded(), collection.padded())

    is DeviceAdd -> copy(base = base.padded())

    is DeviceRemove -> copy(base.padded(), device.padded(), lost)

    is CutPage -> copy(
        base.padded(),
        scope,
        target.padded(),
        index,
        previous?.padded(),
        last.map { it.padded() },
        fragments.map { it.copy(chain = it.chain.padded(), ends = it.ends.map { end -> end.padded() }) },
    )

    is DeviceCut -> copy(base.padded(), device.padded(), cuts.padded())
}

private fun EntryHeader.padded() = EntryHeader(
    id = id.padded(),
    device = device.padded(),
    auth = auth.padded(),
    prev = prev?.padded(),
    key = when (key) {
        is KeyRef.OfCollection -> KeyRef.OfCollection(key.key.padded())
        is KeyRef.OfPrivatePart -> KeyRef.OfPrivatePart(key.person.padded())
    },
    signed = signed,
    change = Change(change.item.padded(), change.time, change.set, change.deleted, change.replaces.padded()),
)

/** [this] holdings with every id padded. */
fun Holdings.padded() = Holdings(
    account = Account(account.host.padded(), account.type),
    person = person.padded(),
    device = device?.padded(),
    statements = statements.values.associate { it.padded().let { s -> s.id to s } },
    keptBeside = keptBeside.values.associate { it.padded().let { s -> s.id to s } },
    headers = headers.values.associate { it.padded().let { h -> h.id to h } },
    payloads = payloads.padded(),
    erased = erased.padded(),
    foundVoid = foundVoid.padded(),
)

/** [this] removal's target with its id padded. */
fun RemovalTarget.padded(): RemovalTarget = when (this) {
    is RemovalTarget.Revoke -> RemovalTarget.Revoke(grant.padded())
    is RemovalTarget.PersonRemove -> RemovalTarget.PersonRemove(person.padded())
    is RemovalTarget.DeviceCut -> RemovalTarget.DeviceCut(device.padded())
}

/** [this] facts of headers, by padded id. */
fun Map<Id, HeaderFacts>.paddedFacts(): Map<Id, HeaderFacts> = mapKeys { it.key.padded() }

/**
 * What the host's writer is handed in a replay: the host's key, and the bytes of a `genesis`
 * and of a `personAdd` for each person, made here, whose ids are the padded ids of the
 * account and of the people (see the file's comment). No key secret: the removals a replay
 * signs seal new keys alone.
 */
class PaddedSigning {
    private val crypto = RegisteredCrypto(FakeCrypto())
    val primitives = Primitives(crypto)
    private val codec = Statements(primitives)
    private val hostSeed = ByteArray(32) { 1 }
    private val host = FakeCrypto().personKey(primitives, hostSeed)
    private val hostSignKey = PublicBytes(FakeCrypto().ed25519PublicKey(hostSeed))
    private val hostPqSignKey = pqSignKeyOf(primitives, hostSeed)
    private val bytes = HashMap<Id, ByteArray>()

    /** The host's key, as the `genesis` made here carries it. */
    val signer = PersonSigner(host, hostSignKey, sealKey(0), hostPqSignKey)

    /** The person statements of [holdings], padded: its `genesis` and every `personAdd` it holds. */
    fun sources(holdings: Holdings): SealingSources {
        val acct = holdings.account.host
        bytes.getOrPut(acct) { genesis(holdings) }
        holdings.statements.values.filterIsInstance<PersonAdd>().forEach { added ->
            bytes.getOrPut(added.id) { personAdd(acct, added.id) }
        }
        return object : SealingSources {
            override fun personStatement(person: Id): ByteArray? = bytes[person]

            override fun keysWithSecret(): Set<CollectionKey> = emptySet()

            override fun keySecret(key: CollectionKey): ByteArray? = null
        }
    }

    private fun genesis(holdings: Holdings): ByteArray {
        val fields = GenesisFields(
            type = holdings.account.type,
            signKey = hostSignKey,
            sealKey = signer.sealKey,
            name = Id.of(ByteArray(32) { 2 }),
            version = FORMAT_VERSION,
            kit = PublicBytes(ByteArray(32) { 3 }),
            pqSignKey = hostPqSignKey,
        )
        val common = StatementCommon(acct = null, by = null, n = 1uL, prev = emptyList())
        return stood(holdings.account.host, StatementFields(common, fields))
    }

    private fun personAdd(
        acct: Id,
        person: Id,
    ): ByteArray {
        val seed = person.toByteArray()
        val fields = PersonAddFields(
            signKey = PublicBytes(FakeCrypto().ed25519PublicKey(seed)),
            sealKey = sealKey(bytes.size),
            name = Id.of(ByteArray(32) { 4 }),
            kit = PublicBytes(ByteArray(32) { 5 }),
            pqSignKey = pqSignKeyOf(primitives, seed),
        )
        return stood(person, StatementFields(StatementCommon(acct, acct, 2uL, listOf(acct)), fields))
    }

    /** [fields], signed by the host's key, as the statement whose id is [id]. */
    private fun stood(
        id: Id,
        fields: StatementFields,
    ): ByteArray {
        val signed = codec.write(fields, host)
        crypto.known[Bytes(primitives.labelledBytes(Labels.ID_STATEMENT, signed))] = id.toByteArray()
        return signed
    }

    private fun sealKey(n: Int): PublicBytes = SealingKeys.of(primitives, ByteArray(32) { (n + 7).toByte() }).publicKey

    private class Bytes(val value: ByteArray) {
        override fun equals(other: Any?): Boolean = other is Bytes && value.contentEquals(other.value)

        override fun hashCode(): Int = value.contentHashCode()
    }

    /** The fake cryptography, whose hash of the inputs in [known] is what they map to. */
    private class RegisteredCrypto(private val inner: NativeAccountCrypto) : NativeAccountCrypto by inner {
        val known = HashMap<Bytes, ByteArray>()

        override fun sha256(data: ByteArray): ByteArray = known[Bytes(data)]?.copyOf() ?: inner.sha256(data)
    }
}
