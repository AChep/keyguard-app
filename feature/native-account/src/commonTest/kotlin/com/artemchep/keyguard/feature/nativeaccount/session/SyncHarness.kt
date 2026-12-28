package com.artemchep.keyguard.feature.nativeaccount.session

import com.artemchep.keyguard.feature.nativeaccount.codec.Ask
import com.artemchep.keyguard.feature.nativeaccount.codec.AskKind
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleNaming
import com.artemchep.keyguard.feature.nativeaccount.codec.CodecFixture
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderNames
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedBundle
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedEntry
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedHeader
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedNamed
import com.artemchep.keyguard.feature.nativeaccount.give.ArrivedObject
import com.artemchep.keyguard.feature.nativeaccount.give.BundleTaken
import com.artemchep.keyguard.feature.nativeaccount.give.IntakeAnswer
import com.artemchep.keyguard.feature.nativeaccount.give.MemoryGiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.ObjectBytes
import com.artemchep.keyguard.feature.nativeaccount.give.PeerView
import com.artemchep.keyguard.feature.nativeaccount.give.StatementsTaken
import com.artemchep.keyguard.feature.nativeaccount.give.assembleSlices
import com.artemchep.keyguard.feature.nativeaccount.give.checkSliceRemovals
import com.artemchep.keyguard.feature.nativeaccount.give.endsToward
import com.artemchep.keyguard.feature.nativeaccount.give.handOver
import com.artemchep.keyguard.feature.nativeaccount.give.parts
import com.artemchep.keyguard.feature.nativeaccount.give.planHandOver
import com.artemchep.keyguard.feature.nativeaccount.give.takeBundle
import com.artemchep.keyguard.feature.nativeaccount.give.takeObjects
import com.artemchep.keyguard.feature.nativeaccount.give.takeStatements
import com.artemchep.keyguard.feature.nativeaccount.give.toBundles
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Change
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.ItemAnswer
import com.artemchep.keyguard.feature.nativeaccount.pass.MemoryQuestions
import com.artemchep.keyguard.feature.nativeaccount.pass.PassChange
import com.artemchep.keyguard.feature.nativeaccount.pass.StatementsHeld
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.pass.answerItem
import com.artemchep.keyguard.feature.nativeaccount.pass.pass
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import kotlin.random.Random

/** Every object the test made, by id: what a device's bytes stand for (an object's bytes are its id). */
class Registry {
    val statements = mutableMapOf<Id, Statement>()
    val headers = mutableMapOf<Id, EntryHeader>()

    fun add(statement: Statement) = statement.also { statements[it.id] = it }

    fun add(header: EntryHeader) = header.also { headers[it.id] = it }

    /**
     * How a session places each `deviceAdd` of a bundle once where an
     * object's bytes are its id: a `deviceAdd`'s id is its bytes, and a header names the
     * `deviceAdd` of its `dev`.
     */
    val naming: BundleNaming = object : BundleNaming {
        override fun deviceAddId(deviceAdd: PublicBytes): Id = Id.of(deviceAdd.toByteArray())

        override fun headerNames(header: PublicBytes): HeaderNames =
            headers[Id.of(header.toByteArray())]?.let { HeaderNames.DeviceAdd(it.device) } ?: HeaderNames.None
    }
}

/** What one device records of the things that wait: each object with its giver and the removals its bundle named. */
data class Waiting(
    val giver: Id,
    val removals: Map<Id, List<Id>>,
    val obj: ArrivedObject,
)

/**
 * One device as the app would keep it, in memory: what it holds, the facts and item answers its
 * passes and rebuilds kept, what waits, and the last entry it wrote of each chain. Everything a
 * session hands it goes through `give` and the codec's messages.
 */
class SyncNode(
    val name: String,
    var holdings: Holdings,
    private val registry: Registry,
) {
    var facts: Map<Id, HeaderFacts> = emptyMap()
    var items: Map<ItemKey, ItemAnswer> = emptyMap()
    val waiting = mutableListOf<Waiting>()
    private val waitingStatements = mutableListOf<Statement>()
    private val tips = mutableMapOf<ChainId, Id>()

    /** Every bundle object this device took, with the giver it took it from. */
    val takenFrom = mutableListOf<Pair<Id, Id>>()

    /** How many objects of the peers' bundles were refused. */
    var refused = 0

    init {
        rebuildAll()
    }

    val device: Id get() = checkNotNull(holdings.device)

    fun questions() = MemoryGiveQuestions(holdings, facts)

    fun statements(): StatementsHeld = StatementsHeld.of(holdings)

    fun view(
        peer: SyncNode,
        primitives: Primitives,
    ): SessionView {
        val ends = endsToward(questions(), peer.device)
        return SessionView(PeerView(statements(), peer.device).isActive, ends, ends.digest(primitives))
    }

    /** Takes [statement] as a statement it signed or was handed outside a session. */
    fun takeOwn(statement: Statement) {
        apply(takeStatements(questions(), listOf(statement)))
        judgeWaiting()
    }

    /** Writes [field] of [item] in [place] (a collection's `create`, or its person for the private part) at [time]. */
    fun write(
        registry: Registry,
        account: TestAccount,
        place: Id,
        key: KeyRef,
        item: Id,
        field: String,
        time: ULong,
    ): EntryHeader {
        val chain = ChainId(device, place)
        val itemKey = ItemKey(place, item)
        val names = answerItem(questions(), itemKey).fields[FieldPath(field)]?.field?.names.orEmpty()
        val header = registry.add(
            EntryHeader(
                id = account.id(),
                device = device,
                auth = place,
                prev = tips[chain],
                key = key,
                signed = true,
                change = Change(item, time, setOf(FieldPath(field)), emptySet(), names),
            ),
        )
        tips[chain] = header.id
        holdings = holdings.copy(
            headers = holdings.headers + (header.id to header),
            payloads = holdings.payloads + header.id,
        )
        passOver(PassChange(headers = setOf(header.id), payloads = setOf(header.id)))
        return header
    }

    /** Judges a whole [bundle] from [giver], which it [asked] for some headers; `true` if it took anything. */
    fun judge(
        bundle: Bundle,
        giver: Id,
        asked: Set<Ask>,
    ): Boolean {
        val before = holdings
        val statements = bundle.statements.map { registry.statements.getValue(Id.of(it.toByteArray())) }
        val rows = bundle.entries.map { row ->
            ArrivedEntry(
                header = ArrivedHeader.Opened(registry.headers.getValue(Id.of(row.header.toByteArray()))),
                withPayload = row.payload != null,
                deviceAdd = row.deviceAdd?.let { registry.statements.getValue(Id.of(it.toByteArray())) },
                named = row.named.map { named ->
                    ArrivedNamed(
                        ArrivedHeader.Opened(registry.headers.getValue(Id.of(named.header.toByteArray()))),
                        registry.statements.getValue(Id.of(checkNotNull(named.deviceAdd).toByteArray())),
                    )
                },
            )
        }
        val arrived = ArrivedBundle(
            removals = bundle.removals,
            statements = statements,
            entries = rows,
            payloads = bundle.payloads.map { Id.of(it.toByteArray()) },
        )
        apply(takeStatements(questions(), arrived.allStatements + waitingStatements))
        val askedHeaders = asked.filter { it.kind == AskKind.Header }.map { it.entry }.toSet()
        val objects = rows.flatMap { row ->
            listOf(ArrivedObject.entry(row.header, row.withPayload, row.header.id in askedHeaders)) +
                row.named.map { ArrivedObject.named(it.header) }
        } + arrived.payloads.map(ArrivedObject::payload)
        val taken = takeBundle(questions(), giver, arrived, asked = askedHeaders)
        refused += taken.objects.count { it.answer == IntakeAnswer.Refuse || it.answer == IntakeAnswer.NotOwn }
        apply(taken, giver, bundle.removals, objects)
        judgeWaiting()
        return holdings != before
    }

    private fun apply(taken: StatementsTaken) {
        val st = taken.statements
        waitingStatements.removeAll { it.id in taken.answers && it !in taken.waiting }
        waitingStatements += taken.waiting.filter { w -> waitingStatements.none { it.id == w.id } }
        val same = st.statements == holdings.statements && st.keptBeside == holdings.keptBeside
        if (same && st.foundVoid == holdings.foundVoid) return
        holdings = holdings.copy(statements = st.statements, keptBeside = st.keptBeside, foundVoid = st.foundVoid)
        rebuildAll()
    }

    private fun apply(
        taken: BundleTaken,
        giver: Id,
        removals: Map<Id, List<Id>>,
        objects: List<ArrivedObject>,
    ) {
        var held = holdings
        for ((obj, offered) in taken.objects.zip(objects)) {
            if (obj.heldAs != null) {
                val header = (offered.header as ArrivedHeader.Opened).header
                held = held.copy(headers = held.headers + (header.id to header))
                takenFrom += obj.id to giver
            }
            if (obj.payload) held = held.copy(payloads = held.payloads + obj.id, erased = held.erased - obj.id)
        }
        held = held.copy(keptBeside = held.keptBeside + taken.keptBeside.associateBy { it.id })
        holdings = held
        if (taken.rebuild) rebuildAll() else passOver(taken.change)
        val pairs = taken.objects.zip(objects)
        waiting.removeAll { w -> pairs.any { (_, offered) -> offered == w.obj } }
        pairs.filter { (t, _) -> t.waitsFor.isNotEmpty() }
            .forEach { (_, offered) -> waiting += Waiting(giver, removals, offered) }
    }

    /** What waits is judged again by the state now, from each giver, until nothing more is taken. */
    fun judgeWaiting() {
        var progress = true
        while (progress && waiting.isNotEmpty()) {
            progress = false
            val groups = waiting.groupBy { it.giver to it.removals }
            for ((key, group) in groups) {
                val before = holdings
                val objects = group.map { it.obj }
                val deviceAdds = objects.mapNotNull { (it.header as? ArrivedHeader.Opened)?.header?.device }
                    .mapNotNull { registry.statements[it] as? DeviceAdd }
                val taken = takeObjects(questions(), key.first, key.second, objects, deviceAdds)
                waiting.removeAll(group)
                apply(taken, key.first, key.second, objects)
                if (holdings != before) progress = true
            }
        }
    }

    private fun passOver(change: PassChange) {
        val outcome = pass(MemoryQuestions(holdings, facts - change.headers), change)
        facts = facts + outcome.headers
        items = items + outcome.items
    }

    private fun rebuildAll() {
        val outcome = rebuild(holdings)
        facts = outcome.headers
        items = outcome.items
    }

    /** The bytes of what it holds: an object's bytes are its id. */
    val bytes = object : ObjectBytes {
        override fun statement(id: Id): PublicBytes? =
            PublicBytes(id.toByteArray()).takeIf { holdings.holdsStatement(id) }

        override fun header(id: Id): PublicBytes? = PublicBytes(id.toByteArray()).takeIf { id in holdings.headers }

        override fun payload(id: Id): PublicBytes? = PublicBytes(id.toByteArray()).takeIf { id in holdings.payloads }
    }
}

/**
 * A stream between two devices: a session on each side and the frames on the way each way. The
 * sessions place each `deviceAdd` of a bundle by [naming]: the [Registry]'s.
 */
class Link(
    val a: SyncNode,
    val b: SyncNode,
    naming: BundleNaming,
    primitives: Primitives,
) {
    val sessionA = Session(primitives = primitives, naming = naming)
    val sessionB = Session(primitives = primitives, naming = naming)
    val toB = mutableListOf<ByteArray>()
    val toA = mutableListOf<ByteArray>()
    var closed = false

    /** What each side sent the other after it took a removal of the other: must stay empty. */
    val sentAfterRemoval = mutableListOf<String>()

    /** Every message sent on the link, with its sender. */
    val log = mutableListOf<Pair<SyncNode, SessionMessage>>()

    fun side(node: SyncNode): Session = if (node === a) sessionA else sessionB

    /** It is a link between [x] and [y]. */
    fun joins(
        x: SyncNode,
        y: SyncNode,
    ): Boolean = setOf(a, b) == setOf(x, y)

    fun peerOf(node: SyncNode): SyncNode = if (node === a) b else a

    fun outbox(node: SyncNode): MutableList<ByteArray> = if (node === a) toB else toA
}

/**
 * Devices that sync by sessions only, in memory, in an order a seeded [random] draws: frames
 * delayed, sessions cut, changes written in between.
 */
class SyncWorld(
    val registry: Registry,
    private val random: Random,
) {
    private val fixture = CodecFixture()
    val primitives = fixture.primitives
    val nodes = mutableListOf<SyncNode>()
    val links = mutableListOf<Link>()
    var now = 0L

    fun link(
        a: SyncNode,
        b: SyncNode,
    ): Link? {
        if (links.any { !it.closed && it.joins(a, b) }) return null
        val link = Link(a, b, registry.naming, primitives)
        links += link
        handle(link, a, link.sessionA.open(a.view(b, primitives), now))
        handle(link, b, link.sessionB.open(b.view(a, primitives), now))
        return link
    }

    /** Sessions cut, and frames on the way lost with them. */
    var cuts = 0
    var framesDropped = 0

    fun cut(link: Link) {
        if (!link.closed) cuts += 1
        framesDropped += link.toA.size + link.toB.size
        link.closed = true
        link.toA.clear()
        link.toB.clear()
    }

    /** Delivers the next frame toward [to] on [link]; `false` if none was waiting. */
    fun deliver(
        link: Link,
        to: SyncNode,
    ): Boolean {
        val queue = link.outbox(link.peerOf(to))
        val frame = queue.firstOrNull()?.takeUnless { link.closed } ?: return false
        queue.removeAt(0)
        now += 1
        handle(link, to, link.side(to).receiveFrame(frame, now))
        return true
    }

    /** Something changed on [node]: each of its sessions is told, but [except], told already. */
    fun changed(
        node: SyncNode,
        except: Link? = null,
    ) {
        for (link in links.filter { !it.closed && it !== except && (it.a === node || it.b === node) }) {
            val peer = link.peerOf(node)
            handle(link, node, link.side(node).stateChanged(node.view(peer, primitives)))
        }
    }

    private fun handle(
        link: Link,
        node: SyncNode,
        outs: List<SessionOut>,
    ) {
        val peer = link.peerOf(node)
        val session = link.side(node)
        for (out in outs) {
            if (link.closed) return
            when (out) {
                is SessionOut.Send -> {
                    if (!PeerView(node.statements(), peer.device).isActive) {
                        link.sentAfterRemoval += "${node.name} sent ${out.message::class.simpleName} to ${peer.name}"
                    }
                    link.log += node to out.message
                    link.outbox(node).addAll(out.frames)
                }

                is SessionOut.Judge -> {
                    val refusedBefore = node.refused
                    val changed = node.judge(out.bundle, peer.device, out.asked)
                    handle(link, node, session.judged(node.view(peer, primitives), node.refused - refusedBefore))
                    if (changed) changed(node, except = link)
                }

                is SessionOut.HandOver -> {
                    // Made whole, and planned and made in slices of a few rows: the slices put
                    // together are the whole. The whole goes: this world has no driver that
                    // keeps a plan and what the peer has between its turns.
                    val questions = node.questions()
                    val asked = session.asksSent
                    val waiting = session.waiting
                    val whole = handOver(questions, peer.device, out.peerEnds, out.peerAsks, asked, waiting)
                    check(whole.basis.isCurrent(node.statements()))
                    val plan = planHandOver(questions, peer.device, out.peerEnds, asked, waiting = waiting)
                    // Each slice's bundles, and the whole's, name the removals of their own objects.
                    val (assembled, _) = assembleSlices(plan, questions, SLICE_ROWS, out.peerAsks, bytes = node.bytes)
                    check(assembled.parts() == whole.parts()) { "The slices differ from the whole hand-over." }
                    checkSliceRemovals(listOf(whole), questions, out.peerEnds, node.bytes)
                    handle(link, node, session.send(whole.toBundles(node.bytes), whole.lacking, whole.peerShowsMore))
                }

                is SessionOut.Close -> {
                    cut(link)
                    return
                }

                is SessionOut.BlobAsked, is SessionOut.BlobPiece, is SessionOut.BlobUnavailable -> Unit
            }
        }
    }

    /** Every frame on every open link delivered, in a random order, until none is left. */
    fun drain() {
        var steps = 0
        while (true) {
            val open = links.filter { !it.closed && (it.toA.isNotEmpty() || it.toB.isNotEmpty()) }
            if (open.isEmpty()) return
            val link = open.random(random)
            val to = if (link.toB.isNotEmpty() && (link.toA.isEmpty() || random.nextBoolean())) link.b else link.a
            deliver(link, to)
            steps += 1
            check(steps < DRAIN_LIMIT) { "The sessions did not settle." }
        }
    }

    /** Links every pair of devices that hold each other as active, and drains, until nothing changes. */
    fun settle() {
        repeat(SETTLE_ROUNDS) {
            val before = nodes.map { it.holdings }
            links.filter { !it.closed }.forEach(::cut)
            for (i in nodes.indices) for (j in i + 1 until nodes.size) link(nodes[i], nodes[j])
            drain()
            if (nodes.map { it.holdings } == before) return
        }
    }

    private companion object {
        /** The planned rows of a slice: few, so that a hand-over goes in several. */
        const val SLICE_ROWS = 2

        const val DRAIN_LIMIT = 2_000_000
        const val SETTLE_ROUNDS = 12
    }
}
