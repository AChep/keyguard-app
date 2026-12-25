package com.artemchep.keyguard.feature.nativeaccount.session

import com.artemchep.keyguard.feature.nativeaccount.account.AccountState
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.give.PeerView
import com.artemchep.keyguard.feature.nativeaccount.give.endsToward
import com.artemchep.keyguard.feature.nativeaccount.model.AccountType
import com.artemchep.keyguard.feature.nativeaccount.model.DeviceAdd
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.GrantLevel
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.model.Statement
import com.artemchep.keyguard.feature.nativeaccount.pass.TestAccount
import com.artemchep.keyguard.feature.nativeaccount.pass.TestCollection
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Devices that sync by the session machines alone:
 * holdings in memory, changes written in between, frames delayed and sessions cut at random
 * points from a fixed seed. At the end every active device holds and answers the same, and
 * what each kept by passes is what a rebuild gives.
 */
class SyncTest {
    @Test
    fun `three devices of one person end with the same account`() {
        repeat(SEEDS) { syncPrivateAccount(devices = 3, seed = it) }
    }

    @Test
    fun `five devices of one person end with the same account`() {
        repeat(SEEDS) { syncPrivateAccount(devices = 5, seed = 100 + it) }
    }

    @Test
    fun `once no frame is left every session between devices that took it all is settled`() {
        repeat(SEEDS) { seed ->
            val setup = PrivateSetup(devices = 3, seed = 200 + seed)
            setup.randomly(steps = 600)
            val world = setup.world
            world.links.filter { !it.closed }.forEach(world::cut)
            val nodes = world.nodes
            for (i in nodes.indices) for (j in i + 1 until nodes.size) world.link(nodes[i], nodes[j])
            world.drain()
            assertConverged(nodes, "seed $seed")
            val open = world.links.filter { !it.closed }
            assertEquals(3, open.size)
            open.forEach { link ->
                assertTrue(link.sessionA.settled, "seed $seed: ${link.a.name} toward ${link.b.name}")
                assertTrue(link.sessionB.settled, "seed $seed: ${link.b.name} toward ${link.a.name}")
            }
        }
    }

    private fun syncPrivateAccount(
        devices: Int,
        seed: Int,
    ) {
        val setup = PrivateSetup(devices, seed)
        setup.randomly(steps = 1_500)
        setup.world.settle()
        assertConverged(setup.world.nodes, "seed $seed")
        val world = setup.world
        val messages = world.links.flatMap { it.log }.groupingBy { it.second::class.simpleName }.eachCount()
        println(
            "sync of $devices devices, seed $seed: ${world.nodes.first().holdings.headers.size} headers, " +
                "${world.links.size} sessions, ${world.cuts} cut, ${world.framesDropped} frames dropped, $messages",
        )
        assertTrue(setup.world.links.all { it.sentAfterRemoval.isEmpty() })
    }

    @Test
    fun `a removed device is handed nothing more and what it wrote after is taken by nobody`() {
        val setup = PrivateSetup(devices = 3, seed = 7)
        val world = setup.world
        val (a, b, c) = world.nodes
        setup.randomly(steps = 400)
        world.settle()
        // C writes, and hands it to B alone.
        val before = setup.write(c, place = setup.collection.id)
        val beforeOwn = setup.write(c, place = setup.account.host)
        world.links.filter { !it.closed }.forEach(world::cut)
        world.link(b, c)
        world.drain()
        assertTrue(before.id in b.holdings.headers && beforeOwn.id in b.holdings.headers)
        // A removes C, then B hears of it while its session with C is open.
        val removal = setup.account.deviceRemove(setup.adds[2], lost = true).also(setup.registry::add)
        val bc = world.link(b, c) ?: world.links.single { !it.closed }
        a.takeOwn(removal)
        world.changed(a)
        assertTrue(!PeerView(a.statements(), c.device).isActive)
        world.link(a, b)
        world.drain()
        assertTrue(removal.id in b.holdings.statements)
        assertTrue(bc.closed, "B closed its session with C once it took the removal")
        // C writes after its removal; nobody who holds the removal keeps a session with it.
        val after = setup.write(c, place = setup.collection.id)
        val afterOwn = setup.write(c, place = setup.account.host)
        world.settle()
        for (node in listOf(a, b)) {
            assertTrue(before.id in node.holdings.headers && beforeOwn.id in node.holdings.headers, node.name)
            assertTrue(after.id !in node.holdings.headers && afterOwn.id !in node.holdings.headers, node.name)
        }
        val sent = world.links.flatMap { it.sentAfterRemoval }
        assertTrue(sent.isEmpty(), sent.toString())
        assertConverged(listOf(a, b), "after the removal")
    }

    @Test
    fun `nothing of a private part reaches another person's device`() {
        repeat(SEEDS) { seed ->
            val setup = SharedSetup(seed)
            setup.randomly(steps = 1_200)
            setup.world.settle()
            setup.check()
            assertConverged(setup.world.nodes.filter { it.holdings.person == setup.account.host }, "the host's devices")
        }
    }

    // ------------------------------------------------------------------------ checks

    private fun assertConverged(
        nodes: List<SyncNode>,
        what: String,
    ) {
        val active = nodes.filter { AccountState.of(it.holdings).isActive(it.holdings.device) }
        val first = active.first()
        for (node in active) {
            val statements = node.holdings.statements.keys
            assertEquals(first.holdings.statements.keys, statements, "$what: ${node.name}'s statements")
            assertEquals(first.holdings.headers.keys, node.holdings.headers.keys, "$what: ${node.name}'s headers")
            assertEquals(first.holdings.payloads, node.holdings.payloads, "$what: ${node.name}'s payloads")
            assertEquals(first.facts, node.facts, "$what: ${node.name}'s facts")
            assertEquals(first.items, node.items, "$what: ${node.name}'s answers")
            val whole = rebuild(node.holdings)
            assertEquals(whole.headers, node.facts, "$what: ${node.name}'s facts, against a rebuild")
            assertEquals(whole.items, node.items, "$what: ${node.name}'s answers, against a rebuild")
            assertTrue(node.waiting.isEmpty(), "$what: ${node.name} has ${node.waiting.size} objects waiting")
            assertEquals(0, node.refused, "$what: ${node.name} refused objects")
        }
    }

    private companion object {
        const val SEEDS = 4
    }
}

/** What both setups share: an account, its objects, the world, and the random steps. */
abstract class Setup(seed: Int) {
    val registry = Registry()
    val random = Random(seed)
    val world = SyncWorld(registry, random)
    private var time = 0uL

    abstract val account: TestAccount

    /** Where [node] writes, and with which key. */
    abstract fun places(node: SyncNode): List<Pair<Id, KeyRef>>

    fun write(
        node: SyncNode,
        place: Id,
    ): EntryHeader {
        val key = places(node).first { it.first == place }.second
        time += 1u
        val item = Id.of(ByteArray(16) { random.nextInt(ITEMS).toByte() })
        val field = FIELDS[random.nextInt(FIELDS.size)]
        return node.write(registry, account, place, key, item, field, time).also { world.changed(node) }
    }

    /** [steps] random steps: a frame delivered, a change written, a session opened or cut. */
    fun randomly(steps: Int) {
        repeat(steps) {
            val roll = random.nextInt(100)
            when {
                roll < DELIVER -> deliverOne()

                roll < WRITE -> {
                    val node = world.nodes.random(random)
                    if (AccountState.of(node.holdings).isActive(node.holdings.device)) {
                        write(node, places(node).random(random).first)
                    }
                }

                roll < OPEN -> {
                    val (x, y) = world.nodes.shuffled(random).take(2)
                    world.link(x, y)
                }

                else -> world.links.filter { !it.closed }.randomOrNull(random)?.let(world::cut)
            }
        }
    }

    private fun deliverOne() {
        val link = world.links
            .filter { !it.closed && (it.toA.isNotEmpty() || it.toB.isNotEmpty()) }
            .randomOrNull(random)
            ?: return
        val to = if (link.toB.isNotEmpty() && (link.toA.isEmpty() || random.nextBoolean())) link.b else link.a
        world.deliver(link, to)
    }

    fun holdings(
        person: Id,
        device: DeviceAdd,
        statements: List<Statement>,
    ) = Holdings(
        account = account.account,
        person = person,
        device = device.id,
        statements = statements.associateBy { it.id },
        keptBeside = emptyMap(),
        headers = emptyMap(),
        payloads = emptySet(),
        erased = emptySet(),
        foundVoid = emptySet(),
    )

    private companion object {
        const val ITEMS = 4
        val FIELDS = listOf("a", "b")
        const val DELIVER = 60
        const val WRITE = 75
        const val OPEN = 90
    }
}

/** A private account of [devices] devices: the first added every other one, so each knows the first. */
class PrivateSetup(
    devices: Int,
    seed: Int,
) : Setup(seed) {
    override val account = TestAccount(AccountType.Private, idSize = 32)
    val collection: TestCollection = account.create()
    val adds: List<DeviceAdd> = (0 until devices).map { account.deviceAdd(account.host) }

    init {
        registry.add(account.genesis)
        registry.add(collection.create)
        adds.forEach(registry::add)
        adds.forEachIndexed { index, add ->
            val known = if (index == 0) adds else adds.take(index + 1)
            val statements = listOf(account.genesis, collection.create) + known
            world.nodes += SyncNode("device $index", holdings(account.host, add, statements), registry)
        }
    }

    override fun places(node: SyncNode): List<Pair<Id, KeyRef>> = listOf(
        collection.id to KeyRef.OfCollection(collection.key),
        account.host to KeyRef.OfPrivatePart(account.host),
    )
}

/**
 * A shareable account: two devices of the host and one of a guest who may edit one collection.
 * Each person writes to the collection and to their own private part.
 */
class SharedSetup(seed: Int) : Setup(seed) {
    override val account = TestAccount(AccountType.Shareable, idSize = 32)
    private val collection: TestCollection = account.create()
    private val guest = account.personAdd()
    private val grant = account.grant(collection, guest.id, GrantLevel.Edit)
    private val hostAdds = listOf(account.deviceAdd(account.host), account.deviceAdd(account.host))
    private val guestAdd = account.deviceAdd(guest.id)

    init {
        val all = listOf(account.genesis, collection.create, guest, grant) + hostAdds + guestAdd
        all.forEach(registry::add)
        hostAdds.forEachIndexed { index, add ->
            world.nodes += SyncNode("host $index", holdings(account.host, add, all), registry)
        }
        world.nodes += SyncNode("guest", holdings(guest.id, guestAdd, all), registry)
    }

    override fun places(node: SyncNode): List<Pair<Id, KeyRef>> {
        val person = node.holdings.person
        val auth = if (person == account.host) collection.id else grant.id
        return listOf(auth to KeyRef.OfCollection(collection.key), person to KeyRef.OfPrivatePart(person))
    }

    /** Neither person's private part is on the other's device, in a header, an end, a digest or an ask. */
    fun check() {
        val guestNode = world.nodes.single { it.holdings.person == guest.id }
        val hostNodes = world.nodes.filter { it.holdings.person == account.host }
        val hostPart = registry.headers.values.filter { it.auth == account.host }.map { it.id }.toSet()
        val guestPart = registry.headers.values.filter { it.auth == guest.id }.map { it.id }.toSet()
        assertTrue(hostPart.isNotEmpty() && guestPart.isNotEmpty())
        val onGuest = guestNode.holdings.headers.keys
        assertTrue(onGuest.none { it in hostPart }, "a host's private header on the guest's device")
        assertTrue(hostNodes.all { node -> node.holdings.headers.keys.none { it in guestPart } })
        // Ends and digests toward the other person name no private chain.
        for (host in hostNodes) {
            val ends = endsToward(host.questions(), guestNode.device)
            val chains = ends.chains.keys
            assertTrue(chains.none { it.auth == account.host }, "a host's private chain in ends toward the guest")
            val own = endsToward(host.questions(), hostNodes.first { it !== host }.device)
            val withoutPart = own.chains.filterKeys { it.auth != account.host }
            assertEquals(withoutPart, ends.chains, "the ends toward the guest: those toward an own device but the part")
        }
        val guestEnds = endsToward(guestNode.questions(), hostNodes.first().device)
        assertTrue(guestEnds.chains.keys.none { it.auth == guest.id })
        // Nothing sent between the two persons named a private part's header.
        for (link in world.links) {
            val crossing = link.a.holdings.person != link.b.holdings.person
            if (!crossing) continue
            for ((_, message) in link.log) {
                val named = when (message) {
                    is SessionMessage.EndsPart -> message.ends.chains.values.flatten() +
                        message.ends.chains.keys.flatMap { listOf(it.auth) }

                    is SessionMessage.BundlePart -> message.bundle.entries.flatMap { row ->
                        listOf(row.header) + row.named.map { it.header }
                    }.map { Id.of(it.toByteArray()) } + message.bundle.asks.map { it.entry } +
                        message.bundle.payloads.map { Id.of(it.toByteArray()) }

                    else -> emptyList()
                }
                assertTrue(named.none { it in hostPart || it in guestPart || it == account.host || it == guest.id })
            }
        }
    }
}
