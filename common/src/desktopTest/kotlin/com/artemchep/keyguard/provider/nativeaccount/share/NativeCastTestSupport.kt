@file:Suppress("TooManyFunctions") // The cast, the host's commands, the streams it records and what the tests compare.

package com.artemchep.keyguard.provider.nativeaccount.share

import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.FrameJoiner
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Joined
import com.artemchep.keyguard.feature.nativeaccount.codec.NameRecords
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonAddFields
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.RenameFields
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessages
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionRead
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementObject
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.Grant
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.RemovalTarget
import com.artemchep.keyguard.feature.p2psync.transport.ByteStream
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessChange
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessPreview
import com.artemchep.keyguard.provider.nativeaccount.host.NativeAccessPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCollectionDeletePreview
import com.artemchep.keyguard.provider.nativeaccount.host.NativeCollectionDeletePreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostAnswer
import com.artemchep.keyguard.provider.nativeaccount.host.NativeHostSigner
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalPreview
import com.artemchep.keyguard.provider.nativeaccount.host.NativeRemovalPreviewAnswer
import com.artemchep.keyguard.provider.nativeaccount.newTestNativeAccount
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.provider.nativeaccount.sync.MemoryLink
import com.artemchep.keyguard.provider.nativeaccount.sync.RunningLink
import com.artemchep.keyguard.provider.nativeaccount.sync.SyncDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.awaitQuiet
import com.artemchep.keyguard.provider.nativeaccount.sync.pairDevice
import com.artemchep.keyguard.provider.nativeaccount.sync.testNaming
import com.artemchep.keyguard.provider.nativeaccount.testNativeCrypto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant

// ---------------------------------------------------------------------------- the host's commands

/**
 * TEST ONLY: [block], a command of the host's signer, run as the app's command runs it after the
 * app password (`NativeHostStatements.signWithSeed`): under the lock, in the operation that may
 * take a statement, with what tells the sessions in its transaction; with a copy of the
 * person's seed, wiped after.
 */
internal fun SyncDevice.command(
    block: NativeHostSigner.(Database, ByteArray, Instant, (NativeAccountStore) -> Unit) -> NativeHostAnswer,
): NativeHostAnswer = runBlocking { commandNow(block) }.also { checkAgainstRebuild() }

/** TEST ONLY: [command], from a coroutine. */
internal suspend fun SyncDevice.commandNow(
    block: NativeHostSigner.(Database, ByteArray, Instant, (NativeAccountStore) -> Unit) -> NativeHostAnswer,
): NativeHostAnswer {
    val keys = personKeys()
    try {
        return host().signWithSeed(accountId) { database, now, after -> block(database, keys.signingSeed, now, after) }
    } finally {
        keys.signingSeed.fill(0)
        keys.sealingSecret.fill(0)
    }
}

/** TEST ONLY: [this] host makes a collection named [name] through the app's command; its id. */
internal fun SyncDevice.hostCreate(name: String): Id {
    val answer = command { database, seed, now, after -> createCollection(database, accountId, name, seed, now, after) }
    return assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements.first()
}

/** TEST ONLY: [this] host grants [level] on [collection] to [to] through the app's command; the grant's id. */
internal fun SyncDevice.hostGrant(
    collection: Id,
    to: Id,
    level: GrantLevel,
): Id {
    val answer = command { database, seed, now, after ->
        grant(database, accountId, collection, to, level, seed, now, after)
    }
    return assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements.first()
}

/** TEST ONLY: [this] host signs the `rekey` statements the module asks for, through the app's command. */
internal fun SyncDevice.hostRekey(): NativeHostAnswer =
    command { database, seed, now, after -> rekey(database, accountId, seed, now, after) }

/**
 * TEST ONLY: what a removal of [target] would be if [this] host's device signed it now, as the
 * app's preview reads it under the lock with no password; [signer] makes the plan, the app's by
 * default.
 */
internal fun SyncDevice.removalPreview(
    target: RemovalTarget,
    signer: NativeHostSigner = NativeHostSigner(testNativeCrypto),
): NativeRemovalPreview = runBlocking { removalPreviewNow(target, signer) }

/** TEST ONLY: [removalPreview], from a coroutine. */
internal suspend fun SyncDevice.removalPreviewNow(
    target: RemovalTarget,
    signer: NativeHostSigner = NativeHostSigner(testNativeCrypto),
): NativeRemovalPreview {
    val answer = removalPreviewAnswer(target, signer)
    return assertIs<NativeRemovalPreviewAnswer.Ready>(answer, "$this: $answer").preview
}

/** TEST ONLY: what asking [this] host's device for the preview of a removal of [target] answers, a refusal too. */
internal suspend fun SyncDevice.removalPreviewAnswer(
    target: RemovalTarget,
    signer: NativeHostSigner = NativeHostSigner(testNativeCrypto),
): NativeRemovalPreviewAnswer = manager.mutate("preview") { database ->
    database.transactionWithResult { signer.previewRemoval(database, accountId, target) }
}.bind()

/**
 * TEST ONLY: what reporting [device], one of the person's own, lost on [this] device would sign
 * now (`NativeHostSigner.previewLost`), read as the app reads it; [signer] makes the plan.
 */
internal fun SyncDevice.lostPreview(
    device: Id,
    signer: NativeHostSigner = NativeHostSigner(testNativeCrypto),
): NativeRemovalPreview {
    val answer = lostPreviewAnswer(device, signer)
    return assertIs<NativeRemovalPreviewAnswer.Ready>(answer, "$this: $answer").preview
}

/** TEST ONLY: what asking [this] device for the preview of a lost report of [device] answers, a refusal too. */
internal fun SyncDevice.lostPreviewAnswer(
    device: Id,
    signer: NativeHostSigner = NativeHostSigner(testNativeCrypto),
): NativeRemovalPreviewAnswer = runBlocking {
    manager.mutate("preview") { database ->
        database.transactionWithResult { signer.previewLost(database, accountId, device) }
    }.bind()
}

/**
 * TEST ONLY: [this] host removes [target] through the app's command, for the plan its preview
 * shows now: the removal, the `rekey` statements that follow it, the sessions told in its
 * transaction, and back once each writer that stopped is over. The removal's id.
 */
internal fun SyncDevice.hostRemove(target: RemovalTarget): Id = runBlocking { hostRemoveNow(target) }
    .also { checkAgainstRebuild() }

/** TEST ONLY: [hostRemove], from a coroutine. */
internal suspend fun SyncDevice.hostRemoveNow(target: RemovalTarget): Id {
    val mark = removalPreviewNow(target).mark
    val answer = commandNow { database, seed, now, after ->
        remove(database, accountId, target, mark, seed, now, after)
    }
    return assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements.first()
}

/**
 * TEST ONLY: what [change] of a guest's access would sign if [this] host's device signed it now,
 * a refusal too, as the app's preview reads it; [signer] plans it, the app's by default.
 */
internal fun SyncDevice.accessPreviewAnswer(
    change: NativeAccessChange,
    signer: NativeHostSigner = NativeHostSigner(testNativeCrypto),
): NativeAccessPreviewAnswer = runBlocking {
    manager.mutate("preview") { database ->
        database.transactionWithResult { signer.previewAccess(database, accountId, change) }
    }.bind()
}

/** TEST ONLY: [accessPreviewAnswer], which must not refuse. */
internal fun SyncDevice.accessPreview(
    change: NativeAccessChange,
    signer: NativeHostSigner = NativeHostSigner(testNativeCrypto),
): NativeAccessPreview {
    val answer = accessPreviewAnswer(change, signer)
    return assertIs<NativeAccessPreviewAnswer.Ready>(answer, "$this: $answer").preview
}

/** TEST ONLY: [this] host makes [change] through the app's command, for the plan its preview shows now. */
internal fun SyncDevice.hostChangeAccess(change: NativeAccessChange): List<Id> {
    val mark = accessPreview(change).mark
    val answer = command { database, seed, now, after ->
        changeAccess(database, accountId, change, mark, seed, now, after)
    }
    return assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements
}

/** TEST ONLY: what deleting [collection] would take away now, a refusal too, as the app's preview reads it. */
internal fun SyncDevice.deletePreviewAnswer(collection: Id): NativeCollectionDeletePreviewAnswer = runBlocking {
    host().previewDelete(accountId, collection).bind()
}

/** TEST ONLY: [deletePreviewAnswer], which must not refuse. */
internal fun SyncDevice.deletePreview(collection: Id): NativeCollectionDeletePreview {
    val answer = deletePreviewAnswer(collection)
    return assertIs<NativeCollectionDeletePreviewAnswer.Ready>(answer, "$this: $answer").preview
}

/** TEST ONLY: [this] host deletes [collection] as its preview shows it now, through the app's command. */
internal fun SyncDevice.hostDelete(collection: Id): Id {
    val mark = deletePreview(collection).mark
    val answer = command { database, seed, now, after ->
        deleteCollection(database, accountId, collection, mark, seed, now, after)
    }
    return assertIs<NativeHostAnswer.Signed>(answer, "$this: $answer").statements.single()
}

/** TEST ONLY: the grant of [collection] to [person] that [this] device holds; the last one signed. */
internal fun SyncDevice.grantOf(
    collection: Id,
    person: Id,
): Id = locked {
    store().statements().statements.values
        .filterIsInstance<Grant>()
        .filter { it.collection == collection && it.person == person }
        .maxBy { it.base.n }
        .id
}

/** TEST ONLY: the grants of [collection] to [person] that are not revoked by what [this] device holds. */
internal fun SyncDevice.liveGrants(
    collection: Id,
    person: Id,
): List<Grant> = state().let { state ->
    state.countingOf<Grant>()
        .filter { it.collection == collection && it.person == person && it.id !in state.revoked }
}

// ---------------------------------------------------------------------------- the cast

/**
 * A shareable test account with two host devices. Ann can edit Family on two devices, Ben can view
 * Family on one, and Cy can edit only Work on one. Setup uses app commands and in-memory
 * invitations. Only the pairing data has been exchanged.
 */
internal class Cast(
    val h1: SyncDevice,
    val h2: SyncDevice,
    val a1: SyncDevice,
    val a2: SyncDevice,
    val b1: SyncDevice,
    val c1: SyncDevice,
    val family: Id,
    val work: Id,
) {
    val devices: List<SyncDevice> = listOf(h1, h2, a1, a2, b1, c1)
    val host: Id get() = h1.person
    val ann: Id get() = a1.person
    val ben: Id get() = b1.person
    val cy: Id get() = c1.person

    /** The devices of the people who read [collection] now, by the cast's grants as made. */
    fun readersOf(collection: Id): List<SyncDevice> = when (collection) {
        family -> listOf(h1, h2, a1, a2, b1)
        work -> listOf(h1, h2, c1)
        else -> listOf(h1, h2)
    }

    fun devicesOf(person: Id): List<SyncDevice> = devices.filter { it.person == person }
}

/** TEST ONLY: the first device of a new shareable account whose seed is wrapped under [password]. */
internal fun passwordHost(password: String): SyncDevice {
    val account = newTestNativeAccount(password = password, type = AccountType.Shareable)
    return SyncDevice(
        name = "H1",
        driver = account.driver,
        database = account.database,
        token = account.token,
        personSeed = account.draft.secrets.personSigningSeed.copyOf(),
        sealingSecret = account.draft.secrets.sealingSecret.copyOf(),
        testAccount = account,
    )
}

/** TEST ONLY: the cast, made as [Cast] says, around [h1], the host's first device of a new shareable account. */
internal fun cast(h1: SyncDevice = shareableHost("H1")): Cast {
    val h2 = pairDevice(h1, "H2")
    val family = h1.hostCreate("Family")
    val work = h1.hostCreate("Work")
    val a1 = inviteGuest(h1, "Ann")
    val b1 = inviteGuest(h1, "Ben")
    val c1 = inviteGuest(h1, "Cy")
    h1.hostGrant(family, a1.person, GrantLevel.Edit)
    h1.hostGrant(family, b1.person, GrantLevel.View)
    h1.hostGrant(work, c1.person, GrantLevel.Edit)
    // Ann's first device hears of her grant before it adds her second.
    handOver(h1, a1)
    val a2 = pairDevice(a1, "A2")
    return Cast(h1, h2, a1, a2, b1, c1, family, work)
}

// ---------------------------------------------------------------------------- what goes on a stream

/** TEST ONLY: one message a device gave the stream toward [to], decoded. */
internal class Given(
    val from: SyncDevice,
    val to: SyncDevice,
    val message: SessionMessage,
)

/** Record messages on write by default, or only on delivery for interrupted exchanges. */
internal class Wire(val deliveredOnly: Boolean = false) {
    val given = ConcurrentLinkedQueue<Given>()

    /** What a device gave a stream that did not read as a message of a session: each fails the checks. */
    val unread = ConcurrentLinkedQueue<String>()

    fun clear() {
        given.clear()
        unread.clear()
    }

    /** What was given to the streams toward any of [to]; it fails where anything given did not read. */
    fun toward(to: Collection<SyncDevice>): List<Given> {
        assertEquals(emptyList(), unread.toList(), "A device gave a stream what does not read as a message.")
        return given.filter { it.to in to }
    }
}

/**
 * TEST ONLY: a stream that decodes each message its device writes, as the session's frames, into
 * [wire], and writes it through: what was given to the stream toward [to]. A message that does
 * not read, or frames that do not join, are kept in [Wire.unread]: the checks fail on them.
 */
internal class RecordingStream(
    private val inner: ByteStream,
    private val from: SyncDevice,
    private val to: SyncDevice,
    private val wire: Wire,
) : ByteStream by inner {
    private val joiner = FrameJoiner()

    override suspend fun read(): ByteArray? = inner.read()?.also { bytes ->
        if (wire.deliveredOnly) record(to, from, bytes)
    }

    override suspend fun write(bytes: ByteArray) {
        if (!wire.deliveredOnly) record(from, to, bytes)
        inner.write(bytes)
    }

    private fun record(
        from: SyncDevice,
        to: SyncDevice,
        bytes: ByteArray,
    ) {
        when (val joined = joiner.accept(bytes)) {
            Joined.More -> Unit

            is Joined.Refused -> wire.unread += "$from>$to: frames that do not join, ${joined.reason}"

            is Joined.Message -> joined.messages.forEach { message ->
                when (val read = SessionMessages.read(message, testNaming)) {
                    is SessionRead.Ok -> wire.given += Given(from, to, read.message)
                    else -> wire.unread += "$from>$to: a message of type ${message.type} that reads as $read"
                }
            }
        }
    }
}

/**
 * TEST ONLY: a stream whose device reads through [inner] until a whole message [holdBefore] says
 * yes, once: the read that would hand over that message's last frame waits ([waiting]) until
 * [release]d. What the peer sends after it waits in the stream; the reading device's driver goes
 * on with what it read before.
 */
internal class HoldingReads(
    private val inner: ByteStream,
    private val holdBefore: (SessionMessage) -> Boolean,
) : ByteStream by inner {
    private val joiner = FrameJoiner()
    private val open = kotlinx.coroutines.flow.MutableStateFlow(true)

    @Volatile
    private var armed = true

    /** `true` while a read waits to hand over the message it holds. */
    val waiting = kotlinx.coroutines.flow.MutableStateFlow(false)

    fun release() {
        open.value = true
    }

    override suspend fun read(): ByteArray? {
        val frame = inner.read() ?: return null
        val joined = joiner.accept(frame.copyOf())
        val hit = armed && joined is Joined.Message && joined.messages.any { message ->
            (SessionMessages.read(message, testNaming) as? SessionRead.Ok)?.message?.let(holdBefore) == true
        }
        if (hit) {
            armed = false
            open.value = false
            waiting.value = true
            open.first { it }
            waiting.value = false
        }
        return frame
    }
}

/** TEST ONLY: a session between [a] and [b] over a new stream, each side's writes recorded into [wire]. */
internal fun CoroutineScope.recordedLink(
    a: SyncDevice,
    b: SyncDevice,
    counter: AtomicLong,
    wire: Wire,
    writeDelayMillis: Long = 0,
): RunningLink {
    val link = MemoryLink(counter = counter, writeDelayMillis = writeDelayMillis)
    val running = RunningLink(a, b, link)
    val aEnd = RecordingStream(link.a, a, b, wire)
    val bEnd = RecordingStream(link.b, b, a, wire)
    running.jobs += launch { running.ends[a.name] = a.sessions.run(a.accountId, b.device, aEnd) }
    running.jobs += launch { running.ends[b.name] = b.sessions.run(b.accountId, a.device, bEnd) }
    return running
}

/**
 * TEST ONLY: as `settle` of the sync's tests: a session between every two of [devices] at once,
 * each recorded into [wire], until no frame moves, then cut; again, with each device's process
 * state thrown away in between, until a round changes nothing. A pair that keeps no room with
 * each other ends at once ([com.artemchep.keyguard.provider.nativeaccount.sync.NativeSessionEnd.NotKept]).
 * Returns how each session of each round ended, by "giver>peer".
 */
internal fun settleRecorded(
    devices: List<SyncDevice>,
    wire: Wire = Wire(),
    rounds: Int = 12,
): List<Map<String, Any>> = runBlocking {
    val pairs = devices.flatMapIndexed { i, a -> devices.drop(i + 1).map { b -> a to b } }
    val ends = mutableListOf<Map<String, Any>>()
    repeat(rounds) {
        val before = devices.map { it.synced() }
        val counter = AtomicLong()
        val links = pairs.map { (a, b) -> recordedLink(a, b, counter, wire) }
        awaitQuiet(counter, *links.toTypedArray())
        links.forEach { running -> running.link.cut() }
        links.flatMap { it.jobs }.forEach { it.cancelAndJoin() }
        ends += links.flatMap { running ->
            listOf(
                "${running.a.name}>${running.b.name}" to (running.ends[running.a.name] ?: "none"),
                "${running.b.name}>${running.a.name}" to (running.ends[running.b.name] ?: "none"),
            )
        }.toMap()
        devices.forEach { it.restart() }
        if (devices.map { it.synced() } == before) return@runBlocking ends
    }
    error("The devices did not settle in $rounds rounds.")
}

// ---------------------------------------------------------------------------- what of a collection is where

/**
 * TEST ONLY: what there is of one collection, read off a device that reads it (a host's): the
 * ids of its entries, the `auth` of its chains (its `create` and every `grant` of it), its
 * payloads' bytes, its blobs and its keys.
 */
internal class CollectionFacts(
    val collection: Id,
    val entries: Set<String>,
    val auths: Set<String>,
    val payloads: Set<String>,
    val blobs: Set<String>,
    val keys: Set<String>,
) {
    override fun toString(): String = "CollectionFacts(${entries.size} entries, ${payloads.size} payloads, " +
        "${blobs.size} blobs, ${keys.size} keys)"
}

private val Id.hex: String get() = toString().uppercase()

/** TEST ONLY: [CollectionFacts] of [collection], as [this] device holds it. */
internal fun SyncDevice.factsOf(collection: Id): CollectionFacts {
    val grants = locked {
        store().statements().statements.values.filterIsInstance<Grant>().filter { it.collection == collection }
    }
    val auths = (grants.map { it.id } + collection).mapTo(HashSet()) { it.hex }
    val inAuth = auths.joinToString { "x'$it'" }
    return CollectionFacts(
        collection = collection,
        entries = rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ? AND auth IN ($inAuth)", 1).toSet(),
        auths = auths,
        payloads = rows(
            "SELECT hex(p.bytes) FROM nativePayload p JOIN nativeEntry e " +
                "ON e.accountId = p.accountId AND e.entryId = p.entryId " +
                "WHERE p.accountId = ? AND e.auth IN ($inAuth) AND p.bytes IS NOT NULL",
            1,
        ).toSet(),
        blobs = rows(
            "SELECT hex(blobId) FROM nativeBlobItem WHERE accountId = ? AND collection = x'${collection.hex}'",
            1,
        ).toSet(),
        keys = rows(
            "SELECT hex(keyId) FROM nativeKey WHERE accountId = ? AND collection = x'${collection.hex}'",
            1,
        ).toSet(),
    )
}

/** TEST ONLY: the entries of the chains of [auths] [this] device holds, by id. */
internal fun SyncDevice.entriesOf(auths: Set<String>): Set<String> = rows(
    "SELECT hex(entryId) FROM nativeEntry WHERE accountId = ? AND auth IN (${auths.joinToString { "x'$it'" }})",
    1,
).toSet()

/**
 * TEST ONLY: [this] device holds nothing of the collection of [facts]: no header, no payload,
 * nothing waiting, no key, no blob row or file, no collection or cipher row of it.
 */
internal fun SyncDevice.assertHoldsNothingOf(facts: CollectionFacts) {
    val what = "$this holds something of ${facts.collection}"
    val inAuth = facts.auths.joinToString { "x'$it'" }
    assertEquals(
        listOf("0"),
        rows("SELECT count(*) FROM nativeEntry WHERE accountId = ? AND auth IN ($inAuth)", 1),
        "$what: a header",
    )
    val held = rows("SELECT hex(entryId) FROM nativeEntry WHERE accountId = ?", 1).toSet()
    assertEquals(emptySet(), held intersect facts.entries, "$what: a header by id")
    val payloads = rows("SELECT hex(bytes) FROM nativePayload WHERE accountId = ? AND bytes IS NOT NULL", 1).toSet()
    assertEquals(emptySet(), payloads intersect facts.payloads, "$what: a payload")
    val waiting = rows("SELECT hex(objectId) FROM nativeInbox WHERE accountId = ?", 1).toSet()
    assertEquals(emptySet(), waiting intersect facts.entries, "$what: something waiting")
    val waitingPayloads = rows("SELECT hex(payload) FROM nativeInbox WHERE accountId = ? AND payload IS NOT NULL", 1)
        .toSet()
    assertEquals(emptySet(), waitingPayloads intersect facts.payloads, "$what: a payload waiting")
    assertEquals(
        listOf("0"),
        rows("SELECT count(*) FROM nativeKey WHERE accountId = ? AND collection = x'${facts.collection.hex}'", 1),
        "$what: a key",
    )
    val blobs = rows("SELECT hex(blobId) FROM nativeBlob WHERE accountId = ?", 1).toSet()
    assertEquals(emptySet(), blobs intersect facts.blobs, "$what: a blob")
    val files = java.nio.file.Files.walk(blobRoot).use { paths ->
        paths.filter { java.nio.file.Files.isRegularFile(it) }.map { it.fileName.toString().uppercase() }.toList()
    }.toSet()
    assertTrue(facts.blobs.none { blob -> files.any { blob in it } }, "$what: a blob's file")
    assertEquals(
        emptyList(),
        rows("SELECT collectionId FROM collection WHERE accountId = ?", 1)
            .filter { Id.parseHex(it) == facts.collection },
        "$what: a collection row",
    )
    assertEquals(
        emptyList(),
        locked { database ->
            database.cipherQueries.getByAccountId(accountId).executeAsList()
                .filter { facts.collection.toString() in it.data_.collectionIds }
                .map { it.cipherId }
        },
        "$what: a cipher row",
    )
}

/** TEST ONLY: [this] device holds every header and payload of [facts], and its keys. */
internal fun SyncDevice.assertHoldsAllOf(facts: CollectionFacts) {
    val held = entriesOf(facts.auths)
    assertEquals(facts.entries, held, "$this lacks headers of ${facts.collection}")
    val payloads = rows("SELECT hex(bytes) FROM nativePayload WHERE accountId = ? AND bytes IS NOT NULL", 1).toSet()
    assertEquals(facts.payloads, facts.payloads intersect payloads, "$this lacks payloads of ${facts.collection}")
}

/**
 * TEST ONLY: of what [wire] holds toward any of [to], nothing names the collection of [facts]:
 * no entry, header or payload in a bundle, nor a header that names one of its entries or its
 * chains in the clear (`prev`, `auth`) or its keys (`gen`); no chain of it or id of its entries
 * in ends (a bundle's or an Ends message's), no ask of one of its entries, no ask of one of its
 * blobs, and no bytes of one of its blobs: a Blob data message is matched by its transfer to
 * the ask the receiver sent, and one that answers no ask fails too. Every kind of message is
 * checked here, or is one of those that carry nothing of a collection:
 *
 * - Hello: the versions, and a digest of the ends made toward this peer, which the Ends a
 *   session sends where the digests differ show, and which are checked;
 * - Blob none: the transfer of the receiver's own ask, nothing else;
 * - Bye: a code.
 */
internal fun Wire.assertNothingOf(
    facts: CollectionFacts,
    to: Collection<SyncDevice>,
) {
    val asked = given.mapNotNull { given ->
        (given.message as? SessionMessage.BlobAsk)?.let { (given.from to given.to) to it }
    }
    toward(to).forEach { given ->
        val where = "${given.from} gave ${given.to} something of ${facts.collection}"
        when (val message = given.message) {
            is SessionMessage.EndsPart -> assertNoEnds(message.ends, facts, where)

            is SessionMessage.BundlePart -> assertNoBundle(given.from, message.bundle, facts, where)

            is SessionMessage.BlobAsk -> assertTrue(message.blob.hex !in facts.blobs, "$where: a blob ask")

            is SessionMessage.BlobData -> {
                val ask = asked.singleOrNull { (pair, ask) ->
                    pair == (given.to to given.from) && ask.transfer == message.transfer
                }
                assertNotNull(ask, "$where: bytes of a blob that answer no ask of the receiver")
                assertTrue(ask.second.blob.hex !in facts.blobs, "$where: bytes of a blob")
            }

            // They carry nothing of a collection: see above.
            is SessionMessage.Hello, is SessionMessage.BlobNone, is SessionMessage.Bye -> Unit
        }
    }
}

/**
 * TEST ONLY: how many headers of the collection of [facts] went in [wire] toward any of [to], in
 * bundles: what shows that the recording sees what a reader is given.
 */
internal fun Wire.headersOf(
    facts: CollectionFacts,
    to: Collection<SyncDevice>,
): Int = toward(to).sumOf { given ->
    val bundle = (given.message as? SessionMessage.BundlePart)?.bundle ?: return@sumOf 0
    bundle.entries.count { headerOf(given.from, it.header.toByteArray()).id.hex in facts.entries }
}

/** TEST ONLY: of [bundles], items [giver] made, none names the collection of [facts] (see [assertNothingOf]). */
internal fun assertItemsHoldNothingOf(
    giver: SyncDevice,
    bundles: List<Bundle>,
    facts: CollectionFacts,
    where: String,
) = bundles.forEach { assertNoBundle(giver, it, facts, where) }

private fun assertNoEnds(
    ends: Ends,
    facts: CollectionFacts,
    where: String,
) {
    assertTrue(ends.chains.keys.none { it.auth.hex in facts.auths }, "$where: a chain in ends")
    assertTrue(ends.chains.values.flatten().none { it.hex in facts.entries }, "$where: an entry in ends")
}

private fun assertNoBundle(
    from: SyncDevice,
    bundle: Bundle,
    facts: CollectionFacts,
    where: String,
) {
    val headers = bundle.entries.flatMap { listOf(it.header) + it.named.map { named -> named.header } }
        .map { headerOf(from, it.toByteArray()) }
    assertTrue(headers.none { it.id.hex in facts.entries }, "$where: a header in a bundle")
    // What a header names in the clear: the entry before it, its chain, its key.
    val places = headers.map { it.fields.place }
    assertTrue(places.none { place -> place.prev?.hex in facts.entries }, "$where: a header's prev")
    assertTrue(places.none { place -> place.auth.hex in facts.auths }, "$where: a header's auth")
    assertTrue(places.none { place -> place.gen.hex in facts.keys }, "$where: a header's gen")
    val payloads = bundle.entries.mapNotNull { it.payload } + bundle.payloads
    assertTrue(payloads.none { it.toByteArray().toHexString().uppercase() in facts.payloads }, "$where: a payload")
    assertTrue(bundle.asks.none { it.entry.hex in facts.entries }, "$where: an ask")
    assertNoEnds(bundle.ends, facts, where)
}

private fun headerOf(
    device: SyncDevice,
    bytes: ByteArray,
): HeaderObject = assertIs<Read.Ok<HeaderObject>>(Entries(device.primitives).read(bytes)).value

/** TEST ONLY: the ids of the name records that went in [wire] toward [to]. */
internal fun Wire.namesToward(to: SyncDevice): Set<Id> = toward(listOf(to))
    .mapNotNull { (it.message as? SessionMessage.BundlePart)?.bundle }
    .flatMap { it.names }
    .mapNotNull { bytes -> (NameRecords(to.primitives).read(bytes.toByteArray()) as? Read.Ok)?.value?.id }
    .toSet()

/**
 * TEST ONLY: the person of each name record [this] device holds, by the record's id, as the
 * statement that names the record says it.
 */
internal fun SyncDevice.nameRecords(): Map<Id, Id> = locked {
    val store = store()
    store.statements().statements.keys
        .mapNotNull { id ->
            val bytes = checkNotNull(store.statementBytes(id))
            when (val kind = assertIs<Read.Ok<StatementObject>>(Statements(primitives).read(bytes)).value.fields.kind) {
                is GenesisFields -> kind.name to id
                is PersonAddFields -> kind.name to id
                is RenameFields -> kind.name to kind.person
                else -> null
            }
        }
        .filter { (record, _) -> store.holdsNameRecord(record) }
        .toMap()
}

/** TEST ONLY: the persons whose name record [this] device holds. */
internal fun SyncDevice.namesHeld(): Set<Id> = nameRecords().values.toSet()
