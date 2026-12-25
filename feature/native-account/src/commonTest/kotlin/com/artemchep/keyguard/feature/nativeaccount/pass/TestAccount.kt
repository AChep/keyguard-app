package com.artemchep.keyguard.feature.nativeaccount.pass

import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Change
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionDelete
import com.artemchep.keyguard.feature.nativeaccount.model.Create
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceCut
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceRemove
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Genesis
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyDeclaration
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Keybox
import com.artemchep.keyguard.feature.nativeaccount.model.KeysPart
import com.artemchep.keyguard.feature.nativeaccount.model.PersonAdd
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Purge
import com.artemchep.keyguard.feature.nativeaccount.model.Revoke
import com.artemchep.keyguard.feature.nativeaccount.model.Settings
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.model.StatementBase

/** A collection a test made: its `create`, and the one key it declares. */
data class TestCollection(
    val create: Create,
    val key: Id,
) {
    val id: Id get() = create.id
}

/**
 * Builds the typed values of one account for tests, with valid signatures: the host's
 * `genesis` and the statements and entries a test asks for. Ids are drawn in order, so a later
 * one is higher.
 */
class TestAccount(
    type: AccountType = AccountType.Shareable,
    private val idSize: Int = ID_SIZE,
) {
    private var drawn = 0L

    /** A new id, higher than every one drawn before. */
    fun id(): Id {
        drawn += 1
        return Id.of(
            ByteArray(idSize) { index ->
                val shift = idSize - 1 - index
                if (shift >= Long.SIZE_BYTES) 0 else (drawn shr (Byte.SIZE_BITS * shift)).toByte()
            },
        )
    }

    val host: Id = id()
    val account = Account(host, type)
    val genesis = Genesis(base(host, by = host), type, version = 1uL)

    fun personAdd(): PersonAdd = PersonAdd(base(id()))

    /** The host's `settings` that names [version]. */
    fun settings(version: ULong): Settings = Settings(base(id()), version)

    fun deviceAdd(person: Id): DeviceAdd {
        val id = id()
        return DeviceAdd(base(id, by = person), true, null, null, null)
    }

    fun create(): TestCollection {
        val id = id()
        val key = id()
        val keys = KeysPart(listOf(KeyDeclaration(id, key, emptySet())), listOf(Keybox(host, setOf(key))))
        return TestCollection(Create(base(id), keys), key)
    }

    fun grant(
        collection: TestCollection,
        person: Id,
        level: GrantLevel,
    ): Grant = Grant(
        base = base(id()),
        collection = collection.id,
        person = person,
        level = level,
        keys = KeysPart(emptyList(), listOf(Keybox(person, setOf(collection.key)))),
    )

    fun revoke(
        grant: Grant,
        cuts: Map<ChainId, Set<Id>>,
    ): Revoke = Revoke(base(id()), grant.id, cuts.mapValues { listOf(it.value) }, KeysPart.Empty)

    /** A `revoke` of [grant] with every cut-off of [cuts], several for one chain where given. */
    fun revokeWithCuts(
        grant: Grant,
        cuts: Map<ChainId, List<Set<Id>>>,
    ): Revoke = Revoke(base(id()), grant.id, cuts, KeysPart.Empty)

    fun purge(
        collection: TestCollection,
        vararg items: Id,
    ): Purge = Purge(base(id()), collection.id, items.toSet())

    fun collectionDelete(collection: TestCollection): CollectionDelete = CollectionDelete(base(id()), collection.id)

    fun deviceRemove(
        device: DeviceAdd,
        lost: Boolean,
    ): DeviceRemove = DeviceRemove(base(id(), by = device.by), device.id, lost)

    /** The host's `deviceCut` of [device], with a cut-off of each chain of [cuts]. */
    fun deviceCut(
        device: DeviceAdd,
        cuts: Map<ChainId, Set<Id>> = emptyMap(),
    ): DeviceCut = DeviceCut(base(id()), device.id, cuts.mapValues { listOf(it.value) })

    /** The host's `personRemove` of [person], keeping the `deviceAdd` statements [last]. */
    fun personRemove(
        person: Id,
        last: Set<Id> = emptySet(),
        cuts: Map<ChainId, Set<Id>> = emptyMap(),
    ): PersonRemove = PersonRemove(base(id()), person, last, cuts.mapValues { listOf(it.value) }, KeysPart.Empty)

    /** An entry of [device]'s chain under [auth], under [key], that sets [set] of [item]. */
    fun entry(
        device: DeviceAdd,
        auth: Id,
        key: KeyRef,
        item: Id,
        prev: EntryHeader? = null,
        set: Set<String> = setOf(FIELD),
        replaces: Set<EntryHeader> = emptySet(),
    ): EntryHeader {
        val id = id()
        return EntryHeader(
            id = id,
            device = device.id,
            auth = auth,
            prev = prev?.id,
            key = key,
            signed = true,
            change = Change(
                item = item,
                time = drawn.toULong(),
                set = set.map(::FieldPath).toSet(),
                deleted = emptySet(),
                replaces = replaces.map { it.id }.toSet(),
            ),
        )
    }

    /** An entry of a [collection], under its key. */
    fun entry(
        device: DeviceAdd,
        collection: TestCollection,
        item: Id,
        prev: EntryHeader? = null,
        replaces: Set<EntryHeader> = emptySet(),
        auth: Id = collection.id,
    ): EntryHeader = entry(device, auth, KeyRef.OfCollection(collection.key), item, prev, replaces = replaces)

    /** What [device] of [person] holds: [statements] beside the `genesis`, [headers], and every payload of them. */
    fun holdings(
        person: Id,
        device: DeviceAdd,
        statements: List<Statement>,
        headers: List<EntryHeader>,
    ): Holdings = Holdings(
        account = account,
        person = person,
        device = device.id,
        statements = (listOf(genesis) + statements).associateBy { it.id },
        keptBeside = emptyMap(),
        headers = headers.associateBy { it.id },
        payloads = headers.map { it.id }.toSet(),
        erased = emptySet(),
        foundVoid = emptySet(),
    )

    fun base(
        id: Id,
        by: Id = host,
    ) = StatementBase(id, by, n = 1u, prev = emptySet(), personSigned = true)

    companion object {
        const val FIELD = "login.password"
        private const val ID_SIZE = 8
    }
}
