package com.artemchep.keyguard.feature.nativeaccount.replay

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.BundleNaming
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderNames
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemMade
import com.artemchep.keyguard.feature.nativeaccount.codec.ItemRead
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItem
import com.artemchep.keyguard.feature.nativeaccount.codec.MailboxItems
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeCryptoAdapter
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonSigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.SealingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.devicePqSignKeyOf
import com.artemchep.keyguard.feature.nativeaccount.give.Leaving
import com.artemchep.keyguard.feature.nativeaccount.give.MemoryGiveQuestions
import com.artemchep.keyguard.feature.nativeaccount.give.ObjectBytes
import com.artemchep.keyguard.feature.nativeaccount.give.leaveItems
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.security.MessageDigest

/**
 * Judges each `leave` of a trace again as an item the module makes: `give.leaveItems` of what
 * the item holds must make one item that holds the same (a statement; or the entries, the
 * headers that come with them, the `deviceAdd` of each, the removals named and the payloads; or
 * the giver's ends alone), and the item, made as bytes with the native library's seal and
 * signature, must open to the same bundle. The trace's ids are four bytes: in the item they are
 * written as 32, with zeros first, and each object's bytes are its id and a byte for its kind.
 */
class MailboxJudge(
    private val world: TraceWorld,
    private val tally: Tally,
    private val fail: (String) -> Nothing,
) {
    private val primitives = Primitives(NativeCryptoAdapter)

    /**
     * How an item carries each `deviceAdd` once where each object's bytes are its id and a byte
     * for its kind ([TraceBytes]): a `deviceAdd`'s id is its id as 32 bytes, and a header names
     * the `deviceAdd` of its `dev`, as the world's header of that id has it.
     */
    private val naming = object : BundleNaming {
        override fun deviceAddId(deviceAdd: PublicBytes): Id = Id.of(deviceAdd.toByteArray().copyOf(WIDE))

        override fun headerNames(header: PublicBytes): HeaderNames =
            world.entries[header.traceId()]?.let { HeaderNames.DeviceAdd(wide(it.device)) } ?: HeaderNames.None
    }
    private val items = MailboxItems(primitives, naming)
    private val signers = HashMap<Id, PersonSigningKey>()
    private val signKeys = HashMap<Id, PersonPublicKey>()
    private val sessions = HashMap<Id, SealingKeys>()

    fun leave(event: JsonObject) {
        val giver = world.device(event.int("G"))
        val receiver = world.device(event.int("X"))
        val to = receiver.holdings.device
        val from = giver.holdings.device
        if (giver.modified || to == null || from == null) return
        val answers = if (giver.stale) DeviceAnswers.of(giver.holdings) else giver.answers
        val questions = MemoryGiveQuestions.of(giver.holdings, answers)
        val person = receiver.holdings.person
        val statement = event.idOrNull("s")
        val es = event.getValue("es").jsonArray.map { traceId(it.jsonPrimitive.content) }
        val kind = when {
            statement != null -> "leave s"
            es.isNotEmpty() -> "leave es"
            else -> "leave, ends alone"
        }
        val leaving = leaveItems(
            questions = questions,
            bytes = TraceBytes,
            receiver = to,
            statements = listOfNotNull(statement),
            entries = es,
            withEnds = statement == null && es.isEmpty(),
            receiverPerson = person,
        )
        if (leaving.notLeft.isNotEmpty() || leaving.bySession.isNotEmpty()) {
            fail("$kind: leaveItems leaves out ${leaving.notLeft}, by session ${leaving.bySession}")
        }
        if (kind == "leave, ends alone" && leaving.items.isEmpty()) {
            tally.applied("leave, ends alone: no ends toward the receiver")
            return
        }
        holds(kind, event, giver, leaving, statement, es)
        roundTrip(kind, leaving, from, to)
    }

    /** The one item [leaving] makes holds what the trace's does. */
    @Suppress("LongParameterList") // The event, the giver, what was made, and what the trace's item holds.
    private fun holds(
        kind: String,
        event: JsonObject,
        giver: ReplayedDevice,
        leaving: Leaving,
        statement: Id?,
        es: List<Id>,
    ) {
        val item = leaving.items.singleOrNull() ?: fail("$kind: leaveItems made ${leaving.items.size} items")
        when (kind) {
            "leave s" -> if (item.statements != listOf(statement)) fail("leave s: the item holds ${item.statements}")

            "leave es" -> entries(event, giver, item.bundle, es, item.entries)

            else -> if (item.bundle.ends.isEmpty || item.bundle != Bundle(ends = item.bundle.ends)) {
                fail("leave, ends alone: the item holds more than ends")
            }
        }
    }

    /** The entries' item holds what the trace's does. */
    private fun entries(
        event: JsonObject,
        giver: ReplayedDevice,
        bundle: Bundle,
        es: List<Id>,
        held: List<Id>,
    ) {
        if (held != es) fail("leave es: the item holds $held, the trace's $es")
        val rows = bundle.entries
        val named = rows.flatMap { it.named }.map { it.header.traceId() }.toSet()
        // A header whose `dev` has no `deviceAdd` on the giver is left out.
        val hs = event.ids("hs").filter { header ->
            giver.holdings.headers[header]?.device?.let(giver.holdings::holdsStatement) == true
        }.toSet()
        if (named != hs) fail("leave es: the headers that come are $named, the trace's $hs")
        if (hs.size != event.ids("hs").size) {
            tally.judged("leave es: a header whose deviceAdd the giver lacks, left out")
        }
        val kv = (rows.mapNotNull { it.deviceAdd } + rows.flatMap { it.named }.mapNotNull { it.deviceAdd })
            .map { it.traceId() }
            .toSet()
        if (kv != event.ids("kv")) fail("leave es: the deviceAdd statements are $kv, the trace's ${event.ids("kv")}")
        val names = bundle.removals.flatMap { (signer, ids) -> ids.map { signer to it } }.toSet()
        val expected = event.getValue("names").jsonArray.map { pair ->
            val (signer, id) = pair.jsonArray.map { traceId(it.jsonPrimitive.content) }
            signer to id
        }.toSet()
        if (names != expected) fail("leave es: the removals named are $names, the trace's $expected")
        val pl = rows.filter { it.payload != null }.map { it.header.traceId() }.toSet()
        if (pl != event.ids("pl")) fail("leave es: the payloads are $pl, the trace's ${event.ids("pl")}")
    }

    /** Each item made as bytes, sealed and signed, and opened again to the same bundle. */
    private fun roundTrip(
        kind: String,
        leaving: Leaving,
        from: Id,
        to: Id,
    ) {
        val acct = wide(world.asHolder.account.host)
        leaving.items.forEach { left ->
            val bundle = widened(left.bundle)
            val made = items.make(acct, wide(from), wide(to), bundle, signer(from), session(to).publicKey)
            val bytes = (made as? ItemMade.Made)?.bytes ?: fail("$kind: no item made: $made")
            val opened = items.openItem(bytes, session(to), acct, wide(from), wide(to), signKey(from))
            val item = (opened as? ItemRead.Ok<MailboxItem>)?.value ?: fail("$kind: the item does not open: $opened")
            if (item.bundle != bundle) fail("$kind: the item opens to another bundle")
        }
        tally.judged("$kind: an item by give.leaveItems, made as bytes and opened to the same bundle")
    }

    private fun signer(device: Id): PersonSigningKey =
        signers.getOrPut(device) { NativeCryptoAdapter.deviceKey(primitives, seed("sign", device)) }

    private fun signKey(device: Id): PersonPublicKey = signKeys.getOrPut(device) {
        val seed = seed("sign", device)
        PersonPublicKey(
            PublicBytes(NativeCryptoAdapter.ed25519PublicKey(seed)),
            devicePqSignKeyOf(primitives, seed),
        )
    }

    private fun session(device: Id): SealingKeys =
        sessions.getOrPut(device) { SealingKeys.of(primitives, seed("session", device)) }

    private fun seed(
        purpose: String,
        device: Id,
    ): ByteArray = MessageDigest.getInstance("SHA-256").digest(purpose.encodeToByteArray() + device.toByteArray())

    private fun widened(bundle: Bundle): Bundle = bundle.copy(
        removals = bundle.removals.entries.associate { (signer, ids) -> wide(signer) to ids.map(::wide) },
        ends = Ends.of(
            statements = bundle.ends.statements.entries.associate { (person, row) ->
                wide(person) to row.copy(tips = row.tips.map(::wide))
            },
            chains = bundle.ends.chains.entries.associate { (chain, ids) ->
                ChainId(wide(chain.device), wide(chain.auth)) to ids.map(::wide)
            },
        ),
    )

    /** Each object's bytes: its id as 32 bytes and a byte for its kind. */
    private object TraceBytes : ObjectBytes {
        override fun statement(id: Id) = PublicBytes(wide(id).toByteArray() + 1)

        override fun header(id: Id) = PublicBytes(wide(id).toByteArray() + 2)

        override fun payload(id: Id) = PublicBytes(wide(id).toByteArray() + 3)
    }
}

private const val WIDE = 32

/** A trace's id written as 32 bytes, with zeros first. */
private fun wide(id: Id): Id = Id.of(ByteArray(WIDE - id.toByteArray().size) + id.toByteArray())

/** A trace's id: eight hexadecimal digits. */
private const val TRACE_ID = 4

/** The trace's id an object's bytes begin with ([MailboxJudge]'s objects). */
private fun PublicBytes.traceId(): Id = Id.of(toByteArray().copyOfRange(WIDE - TRACE_ID, WIDE))
