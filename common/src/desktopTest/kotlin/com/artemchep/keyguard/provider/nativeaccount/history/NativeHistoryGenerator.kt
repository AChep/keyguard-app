package com.artemchep.keyguard.provider.nativeaccount.history

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.account.RemovalLists
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.RecoveryKit
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.codec.pqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.give.GiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.GiverState
import com.artemchep.keyguard.feature.nativeaccount.model.Account
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.CollectionKey
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.PersonRemove
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.HeldHeader
import com.artemchep.keyguard.feature.nativeaccount.pass.PayloadState
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.write.FinishedStatement
import com.artemchep.keyguard.feature.nativeaccount.write.HostStatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Invitee
import com.artemchep.keyguard.feature.nativeaccount.write.NewKey
import com.artemchep.keyguard.feature.nativeaccount.write.PersonSigner
import com.artemchep.keyguard.feature.nativeaccount.write.REMOVAL_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.nativeaccount.write.SealingSources
import com.artemchep.keyguard.feature.nativeaccount.write.Signed
import com.artemchep.keyguard.feature.nativeaccount.write.StatementWriter
import com.artemchep.keyguard.feature.nativeaccount.write.isRekeyNeeded
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativeDeviceSigningKey
import com.artemchep.keyguard.provider.nativeaccount.crypto.nativePersonSigningKey
import com.artemchep.keyguard.provider.nativeaccount.share.person
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlin.random.Random
import kotlin.time.TimeSource

/**
 * A synthetic history has up to [people] participants including the host, up to
 * [devicesPerPerson] devices each and [collections] collections. Each guest receives
 * [grantsPerPerson] grants. The benchmark keeps one guest with [guestDevices] devices
 * and [guestGrants] grants throughout the run.
 */
internal data class NativeHistoryMix(
    val people: Int = 64,
    val devicesPerPerson: Int = 16,
    val collections: Int = 256,
    val grantsPerPerson: IntRange = 4..48,
    val guestDevices: Int = 16,
    val guestGrants: Int = 32,
    /** Of the people, how many stay at least: a removal is drawn only above it. */
    val keptPeople: Int = 8,
    /**
     * The most bytes of a removal, the app's by default; a smaller account has its removals
     * leave out the other readers' keyboxes with less, so that `rekey` statements follow.
     */
    val removalLimit: Int = REMOVAL_LIMIT,
)

/** TEST ONLY: how many statements of one kind were signed, and their bytes. */
internal class NativeKindTally(
    var count: Int = 0,
    var bytes: Long = 0L,
) {
    fun add(size: Int) {
        count++
        bytes += size
    }
}

/** TEST ONLY: a device the generator added for the benchmark's guest, with its keys, to be a peer. */
internal class NativeGeneratedDevice(
    val device: Id,
    val signingSeed: ByteArray,
    val sessionSecret: ByteArray,
)

/** TEST ONLY: what the account is once the history is signed. */
internal data class NativeHistoryShape(
    val people: Int,
    val removedPeople: Int,
    val activeDevices: Int,
    val removedDevices: Int,
    val collections: Int,
    val liveGrants: Int,
    val keys: Int,
)

/**
 * TEST ONLY: the statements a [NativeHistoryGenerator] signed after the account's first ones, in
 * the order signed, each as the writer finished it; the ids of those a later `personRemove`
 * made void; the name records of each `personAdd`, with its person; and the guest's devices.
 *
 * @property heldBytes the bytes of every statement a device of the account holds once it holds
 * these: the first ones too, the void ones not.
 */
internal class NativeHistory(
    val statements: List<FinishedStatement>,
    val void: Set<Id>,
    val nameRecords: List<Pair<ByteArray, Id>>,
    val guestDevices: List<NativeGeneratedDevice>,
    val tally: Map<String, NativeKindTally>,
    val shape: NativeHistoryShape,
    val heldBytes: Long,
    val heldCount: Int,
)

/**
 * TEST ONLY: signs a large history of a shareable account with the protocol module's own writers
 * (`StatementWriter`, `HostStatementWriter`) and the real keys, ML-DSA-65 by the native library:
 * the host's statements with the host's seed, each guest's own `deviceAdd` and `deviceRemove`
 * with that guest's seed, every `deviceAdd` signed by its device as a pairing has it signed.
 *
 * It starts from what [host] holds, the account with [guest] invited, and signs, one event after
 * another drawn by [random], until the device holds the bytes asked for: people added and
 * removed, devices added and replaced, collections made, grants given and revoked, items
 * deleted for good, and the `rekey` statements the module asks for after each removal. Each
 * statement is taken as the module's taking rule takes it (rule 4 of a `personRemove` made
 * void what it makes void): with [verify], checked against `takeStatement` at each step, which
 * is quadratic and only for small histories.
 *
 * Every writer reads the whole state at each statement, so signing is quadratic in the
 * statements: the reason the benchmark keeps what it made on disk.
 */
@Suppress("TooManyFunctions", "LargeClass") // One function for each event of the history, and their bookkeeping.
internal class NativeHistoryGenerator(
    private val host: SyncDevice,
    private val guest: SyncDevice,
    private val random: Random,
    private val mix: NativeHistoryMix = NativeHistoryMix(),
    private val verify: Boolean = false,
    private val log: (String) -> Unit = {},
) {
    private val primitives = host.primitives
    private val crypto = testNativeCrypto
    private val writer = StatementWriter(primitives)
    private val hosts = if (mix.removalLimit == REMOVAL_LIMIT) {
        HostStatementWriter(primitives)
    } else {
        HostStatementWriter(primitives, mix.removalLimit)
    }
    private val kit = RecoveryKit(primitives)

    /** A person of the account as the generator plays them. */
    private inner class Person(
        val id: Id,
        val signer: PersonSigner,
        /** How many devices they keep at most. */
        val deviceTarget: Int,
        /** How many grants they get at most. */
        val grantTarget: Int,
        /** Never removed, nor any of their devices: the benchmark's host and guest. */
        val kept: Boolean,
    ) {
        val devices = mutableListOf<Id>()
        val grants = LinkedHashMap<Id, Id>()
        var removed = false
    }

    private val account: Account
    private val held = LinkedHashMap<Id, Statement>()
    private val void = LinkedHashSet<Id>()
    private val sizes = HashMap<Id, Int>()
    private val personBytes = HashMap<Id, ByteArray>()
    private val hostKeys = LinkedHashMap<CollectionKey, ByteArray>()
    private val minimum: ULong

    private val people = mutableListOf<Person>()
    private val collections = mutableListOf<Id>()
    private val signed = mutableListOf<FinishedStatement>()
    private val nameRecords = mutableListOf<Pair<ByteArray, Id>>()
    private val guestDevices = mutableListOf<NativeGeneratedDevice>()
    private val tally = LinkedHashMap<String, NativeKindTally>()
    private var heldBytes = 0L
    private var removedDevices = 0
    private var removedPeople = 0
    private var named = 0

    private val hostPerson: Person
    private val guestPerson: Person
    private val hostDevice: Id = host.device

    init {
        val first = host.locked {
            val store = host.store()
            val statements = store.statements()
            statements to statements.statements.keys.associateWith { checkNotNull(store.statementBytes(it)) }
        }
        account = first.first.account
        first.first.statements.forEach { (id, statement) -> held[id] = statement }
        void += first.first.foundVoid
        first.second.forEach { (id, bytes) ->
            sizes[id] = bytes.size
            heldBytes += bytes.size
        }
        personBytes[account.host] = checkNotNull(first.second[account.host])
        personBytes[guest.person] = checkNotNull(first.second[guest.person]) {
            "The host holds no personAdd of the guest."
        }
        minimum = AccountState.of(holdings()).minimumVersion
        hostPerson = Person(account.host, host.signer(), deviceTarget = HOST_DEVICES, grantTarget = 0, kept = true)
            .also { it.devices += hostDevice }
        guestPerson = Person(guest.person, guest.signer(), mix.guestDevices, mix.guestGrants, kept = true)
            .also { it.devices += guest.device }
        people += hostPerson
        people += guestPerson
    }

    /**
     * Signs until the device holds at least [targetBytes] bytes of statements; the history signed.
     * The guest's devices come first, so that a benchmark has its peers at any size.
     */
    fun generate(targetBytes: Long): NativeHistory {
        val started = TimeSource.Monotonic.markNow()
        var reported = 0L
        while (guestPerson.devices.size < guestPerson.deviceTarget) addDevice(guestPerson)
        while (heldBytes < targetBytes) {
            step()
            if (heldBytes - reported >= LOG_EVERY_BYTES) {
                reported = heldBytes
                log(
                    "  ${heldBytes / MIB} MiB held, ${held.size} statements held, ${signed.size} signed, " +
                        "after ${started.elapsedNow().inWholeSeconds} s",
                )
            }
        }
        return NativeHistory(
            statements = signed.toList(),
            void = void.toSet(),
            nameRecords = nameRecords.toList(),
            guestDevices = guestDevices.toList(),
            tally = tally.mapValues { (_, value) -> NativeKindTally(value.count, value.bytes) },
            shape = shape(),
            heldBytes = heldBytes,
            heldCount = held.size,
        )
    }

    private fun shape() = NativeHistoryShape(
        people = people.count { !it.removed },
        removedPeople = removedPeople,
        activeDevices = people.filter { !it.removed }.sumOf { it.devices.size },
        removedDevices = removedDevices,
        collections = collections.size,
        liveGrants = people.filter { !it.removed }.sumOf { it.grants.size },
        keys = hostKeys.size,
    )

    // ---------------------------------------------------------------- the events

    private class Event(
        val weight: Double,
        val run: () -> Unit,
    )

    /** Draws one event among those that may happen now, by weight, and runs it. */
    private fun step() {
        val active = people.filter { !it.removed }
        val guests = active.filter { it.id != account.host }
        val events = buildList {
            if (active.size < mix.people) add(Event(WEIGHT_PERSON) { addPerson() })
            active.filter { it.devices.size < it.deviceTarget }.takeIf { it.isNotEmpty() }?.let { below ->
                add(Event(WEIGHT_DEVICE) { addDevice(below.random(random)) })
            }
            if (collections.size < mix.collections) add(Event(WEIGHT_CREATE) { create() })
            guests.filter { it.grants.size < minOf(it.grantTarget, collections.size) }.takeIf { it.isNotEmpty() }
                ?.let { below -> add(Event(WEIGHT_GRANT) { grant(below.random(random)) }) }
            active.filter { !it.kept || it === hostPerson }.filter { it.devices.size >= 2 }.takeIf { it.isNotEmpty() }
                ?.let { many -> add(Event(WEIGHT_REPLACE) { replaceDevice(many.random(random)) }) }
            if (collections.isNotEmpty()) add(Event(WEIGHT_PURGE) { purge() })
            guests.filter { !it.kept && it.grants.isNotEmpty() }.takeIf { it.isNotEmpty() }
                ?.let { granted -> add(Event(WEIGHT_REVOKE) { revoke(granted.random(random)) }) }
            guests.filter { !it.kept }.takeIf { active.size > mix.keptPeople && it.isNotEmpty() }
                ?.let { removable -> add(Event(WEIGHT_REMOVE_PERSON) { removePerson(removable.random(random)) }) }
        }
        var draw = random.nextDouble() * events.sumOf { it.weight }
        val event = events.firstOrNull { event -> (draw - event.weight).also { draw = it } < 0 } ?: events.last()
        event.run()
    }

    /** A new person, the host's `personAdd` of their keys, and their first device. */
    private fun addPerson() {
        val seed = crypto.randomBytes(SECRET_SIZE)
        val sealing = crypto.randomBytes(SECRET_SIZE)
        val kitCode = crypto.randomBytes(SECRET_SIZE)
        val signKey = PublicBytes(crypto.ed25519PublicKey(seed))
        val pqSignKey = pqSignKeyOf(primitives, seed)
        val sealKey = SealingKeys.of(primitives, sealing).let { keys -> keys.publicKey.also { keys.wipe() } }
        val invitee = Invitee(signKey, sealKey, kit.commitment(kitCode), pqSignKey)
        val made = done(hosts.personAdd(hostView(), invitee, "Person ${++named}", hostPerson.signer, genesis()))
        take(made.statement)
        val id = made.statement.statement.id
        personBytes[id] = made.statement.bytes
        nameRecords += made.nameRecord to id
        val person = Person(
            id = id,
            signer = PersonSigner(nativePersonSigningKey(primitives, seed), signKey, sealKey, pqSignKey),
            deviceTarget = deviceTarget(),
            grantTarget = random.nextInt(mix.grantsPerPerson.first, mix.grantsPerPerson.last + 1),
            kept = false,
        )
        people += person
        addDevice(person)
    }

    /** Most people keep a few devices, some many, up to [NativeHistoryMix.devicesPerPerson]. */
    private fun deviceTarget(): Int {
        val few = 1 + random.nextInt(FEW_DEVICES)
        val many = if (random.nextInt(MANY_DEVICES_ONE_IN) == 0) random.nextInt(mix.devicesPerPerson) else 0
        return (few + many).coerceAtMost(mix.devicesPerPerson)
    }

    /**
     * A new device of [person], as flow 1 adds it: its `deviceAdd` with the basis of the person's
     * own statements, signed by the device's two keys and then by the person.
     */
    private fun addDevice(person: Person) {
        val seed = crypto.randomBytes(SECRET_SIZE)
        val session = crypto.randomBytes(SECRET_SIZE)
        val sessionKey = SealingKeys.of(primitives, session).let { keys -> keys.publicKey.also { keys.wipe() } }
        val basis = statementBasis(viewOf(person, device = null))
        val prev = writer.deviceAddPrev(account.host, person.id, basis.n, basis.prev)
        val number = signed.size
        val half = checkNotNull(
            writer.deviceAddHalf(
                acct = account.host,
                by = person.id,
                n = basis.n,
                prev = prev,
                signKey = PublicBytes(crypto.ed25519PublicKey(seed)),
                sessionKey = sessionKey,
                pqSignKey = devicePqSignKeyOf(primitives, seed),
                device = nativeDeviceSigningKey(primitives, seed),
                minimum = minimum,
                label = "Device $number",
                platform = PLATFORMS[number % PLATFORMS.size],
            ),
        ) { "The device refused to sign its deviceAdd." }
        val finished = checkNotNull(writer.finishDeviceAdd(half, person.signer, minimum)) {
            "The person did not sign the deviceAdd."
        }
        take(finished)
        val device = finished.statement.id
        person.devices += device
        if (person === guestPerson) guestDevices += NativeGeneratedDevice(device, seed, session)
    }

    /** A collection, the host's `create`, whose first key the host keeps. */
    private fun create() {
        val created = done(writer.create(hostView(), hostPerson.signer, genesis()))
        take(created.statement)
        val collection = created.statement.statement.id
        collections += collection
        hostKeys[CollectionKey(collection, created.key.id)] = created.key.secret
    }

    /** A grant of a collection [person] has none of, sealing its keys; a `rekey` where they did not fit. */
    private fun grant(person: Person) {
        val collection = collections.filter { it !in person.grants }.random(random)
        val level = if (random.nextInt(LEVEL_VIEW_ONE_IN) == 0) GrantLevel.View else GrantLevel.Edit
        val granted = done(hosts.grant(hostView(), collection, person.id, level, hostPerson.signer, sources))
        take(granted.statement)
        person.grants[collection] = granted.statement.statement.id
        if (granted.leftToRekey.isNotEmpty()) rekeys()
    }

    /** One of a guest's grants revoked, a new key for its collection, and the `rekey` statements after. */
    private fun revoke(person: Person) {
        val collection = person.grants.keys.random(random)
        val grant = checkNotNull(person.grants.remove(collection))
        val removal = done(hosts.remove(questions, RemovalTarget.Revoke(grant), hostPerson.signer, sources))
        take(removal.statement)
        keep(removal.newKeys)
        rekeys()
    }

    /** A guest removed, a new key for every collection, the `rekey` statements after. */
    private fun removePerson(person: Person) {
        val removal = done(hosts.remove(questions, RemovalTarget.PersonRemove(person.id), hostPerson.signer, sources))
        take(removal.statement)
        keep(removal.newKeys)
        person.removed = true
        removedPeople++
        removedDevices += person.devices.size
        rekeys()
    }

    /**
     * One of [person]'s devices replaced: removed by another of their devices, and a new one
     * added. The host's own device and the guest's are never removed.
     */
    private fun replaceDevice(person: Person) {
        val removable = person.devices.filter { it != hostDevice }
        val removed = removable.random(random)
        val signing = if (person === hostPerson) hostDevice else person.devices.filter { it != removed }.random(random)
        val lost = person !== hostPerson && random.nextInt(LOST_ONE_IN) == 0
        take(done(writer.deviceRemove(viewOf(person, signing), removed, lost, person.signer)))
        person.devices -= removed
        removedDevices++
        addDevice(person)
    }

    /** A few items of a collection deleted for good by the host's `purge`. */
    private fun purge() {
        val items = List(1 + random.nextInt(PURGE_ITEMS)) { Id.of(crypto.randomBytes(ITEM_SIZE)) }
        take(done(writer.purge(hostView(), collections.random(random), items, hostPerson.signer, genesis())))
    }

    /** The `rekey` statements the module asks for, each signed for the state the one before left. */
    private fun rekeys() {
        var count = 0
        while (isRekeyNeeded(hostView(), hostKeys.keys)) {
            check(count++ < REKEY_LIMIT) { "The rekey statements do not end." }
            val rekeyed = done(hosts.rekey(hostView(), hostPerson.signer, sources))
            val statement = rekeyed.statement ?: break
            take(statement)
            keep(rekeyed.newKeys)
        }
    }

    private fun keep(keys: List<NewKey>) {
        keys.forEach { hostKeys[CollectionKey(it.collection, it.key.id)] = it.key.secret }
    }

    // ---------------------------------------------------------------- taking

    /**
     * Takes [finished] as a device that holds every statement takes it: held; and, where it is a
     * `personRemove`, the removed person's statements it makes void by rule 4 let go.
     */
    private fun take(finished: FinishedStatement) {
        val statement = finished.statement
        val expected = if (verify) takeStatement(holdings(), statement) else null
        held[statement.id] = statement
        sizes[statement.id] = finished.bytes.size
        heldBytes += finished.bytes.size
        signed += finished
        tally.getOrPut(kindOf(statement)) { NativeKindTally() }.add(finished.bytes.size)
        if (statement is PersonRemove) {
            val lists = RemovalLists(held.values, account.host)
            held.values.filter { it.by == statement.person && lists.voids(it) }.forEach { made ->
                held.remove(made.id)
                void += made.id
                heldBytes -= sizes.getValue(made.id)
            }
        }
        if (expected != null) {
            check(expected.answer == StatementAnswer.Take) { "The rules answer ${expected.answer} for $statement." }
            check(expected.holdings.statements.keys == held.keys) { "The rules hold other statements." }
            check(expected.holdings.foundVoid == void) { "The rules find other statements void." }
        }
    }

    private fun holdings() = Holdings(
        account = account,
        person = account.host,
        device = hostDevice,
        statements = HashMap(held),
        keptBeside = emptyMap(),
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = HashSet(void),
    )

    /** What the host's device holds now, its own view: the writers read it and keep nothing of it. */
    private fun hostView(): StatementsHeld = viewOf(hostPerson, hostDevice)

    private fun viewOf(
        person: Person,
        device: Id?,
    ) = StatementsHeld(account, person.id, device, held, emptyMap(), void)

    private fun genesis(): ByteArray = checkNotNull(personBytes[account.host])

    private fun <T> done(signed: Signed<T>): T = when (signed) {
        is Signed.Done -> signed.value
        is Signed.Refused -> error("The writer refused: ${signed.reason}.")
    }

    /** What the host's device hands its writer for what it seals: the statements and the keys it keeps. */
    private val sources = object : SealingSources {
        override fun personStatement(person: Id): ByteArray? = personBytes[person]

        override fun keysWithSecret(): Set<CollectionKey> = hostKeys.keys.toSet()

        override fun keySecret(key: CollectionKey): ByteArray? = hostKeys[key]?.copyOf()
    }

    /** The host's device's questions, which hold no entry: a removal's plan cuts no chain. */
    private val questions = object : GiveQuestions {
        override fun statements(): StatementsHeld = hostView()

        override fun giverState(): GiverState = GiverState.of(statements(), primitives)

        override fun header(id: Id): HeldHeader? = null

        override fun following(id: Id): List<HeldHeader> = emptyList()

        override fun naming(id: Id): List<HeldHeader> = emptyList()

        override fun chain(chain: ChainId): List<HeldHeader> = emptyList()

        override fun item(item: ItemKey): List<HeldHeader> = emptyList()

        override fun payload(entry: Id): PayloadState = PayloadState.Absent

        override fun links(chain: ChainId): Map<Id, Id?> = emptyMap()

        override fun namedInPrivatePart(): Map<ItemKey, Set<Id>> = emptyMap()

        override fun chains(): List<ChainId> = emptyList()

        override fun countingEnds(chain: ChainId): List<Id> = emptyList()

        override fun anyHeaderOf(device: Id): HeldHeader? = null

        override fun lacking(): Map<ItemKey, Set<Id>> = emptyMap()

        override fun notReceived(): List<Id> = emptyList()

        override fun listing(
            blob: Id,
            size: ULong?,
        ): List<HeldHeader> = emptyList()
    }

    private companion object {
        const val SECRET_SIZE = 32
        const val ITEM_SIZE = 16
        const val HOST_DEVICES = 4
        const val FEW_DEVICES = 4
        const val MANY_DEVICES_ONE_IN = 8
        const val LEVEL_VIEW_ONE_IN = 3
        const val LOST_ONE_IN = 4
        const val PURGE_ITEMS = 6
        const val REKEY_LIMIT = 64
        const val MIB = 1_048_576L
        const val LOG_EVERY_BYTES = 8 * MIB

        const val WEIGHT_PERSON = 4.0
        const val WEIGHT_DEVICE = 6.0
        const val WEIGHT_CREATE = 4.0
        const val WEIGHT_GRANT = 20.0
        const val WEIGHT_REPLACE = 14.0
        const val WEIGHT_PURGE = 12.0
        const val WEIGHT_REVOKE = 5.0
        const val WEIGHT_REMOVE_PERSON = 0.6

        val PLATFORMS = listOf("android", "ios", "macos", "windows", "linux")
    }
}

/** TEST ONLY: the kind of [statement] as the format names it: `grant`, `deviceAdd`, … */
internal fun kindOf(statement: Statement): String =
    checkNotNull(statement::class.simpleName).replaceFirstChar { it.lowercase() }
