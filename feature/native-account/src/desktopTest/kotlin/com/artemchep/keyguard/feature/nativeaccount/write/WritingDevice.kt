package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.DeviceAnswers
import com.artemchep.keyguard.feature.nativeaccount.EntryOffer
import com.artemchep.keyguard.feature.nativeaccount.account.StatementAnswer
import com.artemchep.keyguard.feature.nativeaccount.account.takeStatement
import com.artemchep.keyguard.feature.nativeaccount.body.Bodies
import com.artemchep.keyguard.feature.nativeaccount.chain.EntryAnswer
import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.GenesisFields
import com.artemchep.keyguard.feature.nativeaccount.codec.NativeCryptoAdapter
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadMatch
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.codec.PersonPublicKey
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.WorkingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.ok
import com.artemchep.keyguard.feature.nativeaccount.item.Shown
import com.artemchep.keyguard.feature.nativeaccount.model.ChainId
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Holdings
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.ItemKey
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import com.artemchep.keyguard.feature.nativeaccount.pass.FieldAnswers
import com.artemchep.keyguard.feature.nativeaccount.pass.HeaderFacts
import com.artemchep.keyguard.feature.nativeaccount.pass.MemoryQuestions
import com.artemchep.keyguard.feature.nativeaccount.pass.PassChange
import com.artemchep.keyguard.feature.nativeaccount.pass.answerItem
import com.artemchep.keyguard.feature.nativeaccount.pass.pass
import com.artemchep.keyguard.feature.nativeaccount.pass.rebuild
import com.artemchep.keyguard.feature.nativeaccount.takeEntry
import kotlinx.serialization.json.JsonObject
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * One device of a private account, as the app's store would keep it: what it holds, the facts
 * its passes kept, the last entry it wrote of each chain, and the bytes it was handed. Every
 * object goes in through its bytes: read by the codec, its signatures checked, its seals
 * opened, and taken by the rules; each change to entries is judged by a pass, which must give
 * what a rebuild gives.
 */
class WritingDevice(
    private val primitives: Primitives,
    var holdings: Holdings,
    private val deviceSeed: ByteArray,
    private val sealingSecret: ByteArray,
) {
    private val statementCodec = Statements(primitives)
    private val entryCodec = Entries(primitives)
    private val keyCodec = CollectionKeys(primitives)
    private val signatures = Signatures(primitives)
    private val facts = mutableMapOf<Id, HeaderFacts>()
    private val lastWritten = mutableMapOf<ChainId, Id>()
    private val headerBytes = mutableMapOf<Id, ByteArray>()
    private val payloadBytes = mutableMapOf<Id, ByteArray>()
    private val collectionKeys = mutableMapOf<Id, ByteArray>()

    /** The person's public signing key, which the statements are checked against. */
    lateinit var personKey: PersonPublicKey

    /** Keeps the [secret] of the key of [collection] its keybox held. */
    fun keep(
        collection: Id,
        secret: ByteArray,
    ) {
        collectionKeys[collection] = secret
    }

    /** Reads [finished] back from its bytes, checks its signatures, and takes it. */
    fun take(finished: FinishedStatement) {
        val read = statementCodec.read(finished.bytes).ok()
        val genesis = read.fields.kind as? GenesisFields
        if (genesis != null) personKey = genesis.publicKey
        val checked = if (genesis != null) signatures.checkGenesis(read) else signatures.checkStatement(read, personKey)
        val statement = read.toStatement(checked)
        assertEquals(finished.statement, statement)
        val taken = takeStatement(holdings, statement)
        assertEquals(StatementAnswer.Take, taken.answer)
        holdings = taken.holdings
        // A statement taken is no change a pass handles: the app rebuilds.
        facts.clear()
        facts += rebuild(holdings).headers
    }

    /**
     * Plans and finishes a change, then takes each entry from its bytes alone and judges it by
     * a pass, which must agree with a rebuild.
     */
    fun write(
        place: WritePlace,
        item: Id,
        time: ULong,
        set: List<PayloadValue>,
        deleted: List<String>,
    ): List<EntryHeader> {
        val request = ChangeRequest(place, item, time, set.map { FieldPath(it.path) }, deleted.map(::FieldPath))
        val change = assertIs<WritePlan.Planned>(planChange(questions(), request, lastWritten::get)).change
        val values = set.map { WriteValue(FieldPath(it.path), it.value) }
        val key = when (place) {
            WritePlace.PrivatePart -> WriteKey.OfPrivatePart(sealingSecret)
            is WritePlace.Collection -> WriteKey.OfCollection(collectionKeys.getValue(place.collection))
        }
        val device = NativeCryptoAdapter.signingKey(deviceSeed)
        val written = assertIs<Finished.Written>(EntryWriter(primitives).finish(change, values, key, device)).entries
        lastWritten[change.chain] = written.last().typed.id
        val headers = written.map(::readBack)
        headers.forEach { header ->
            val offer = EntryOffer(header, withPayload = header.id in payloadBytes, byId = false)
            val taken = takeEntry(holdings, DeviceAnswers.of(holdings), offer)
            assertEquals(EntryAnswer.Take, taken.answer)
            holdings = taken.holdings
        }
        val ids = headers.map { it.id }.toSet()
        val payloads = ids.filterTo(mutableSetOf()) { it in payloadBytes }
        val outcome = pass(questions(), PassChange(headers = ids, payloads = payloads))
        facts += outcome.headers
        val whole = rebuild(holdings)
        assertEquals(whole.headers, facts.toMap())
        outcome.items.forEach { (key, answer) -> assertEquals(whole.items.getValue(key), answer) }
        return headers
    }

    /** What the device answers for [item]. */
    fun answer(item: ItemKey): FieldAnswers = answerItem(questions(), item)

    /** The body of [item] made by [bodies] from its winning values, opened from the payloads the device holds. */
    fun body(
        item: ItemKey,
        bodies: Bodies,
    ): JsonObject {
        val values = answer(item).fields.mapNotNull { (path, answer) ->
            (answer.shown as? Shown.Value)?.let { PayloadValue(path.value, valueOf(it.entry, path)) }
        }
        return bodies.shown(values, item.collection!!, item.item)
    }

    /** `true` if the device holds the payload of [entry]. */
    fun holdsPayload(entry: Id): Boolean = entry in payloadBytes

    /** The typed value of [entry] from its bytes alone, with its signature checked and its seals opened. */
    private fun readBack(entry: FinishedEntry): EntryHeader {
        val header = entryCodec.read(entry.header).ok()
        assertTrue(signatures.checkEntry(header, PublicBytes(NativeCryptoAdapter.ed25519PublicKey(deviceSeed))))
        val keys = workingKeys(header.key, header.fields.place.auth)
        val what = entryCodec.openWhat(header, keys).ok()
        val typed = header.toEntryHeader(what, signed = true)
        assertEquals(entry.typed, typed)
        headerBytes[typed.id] = entry.header
        entry.payload?.let { bytes ->
            assertIs<PayloadMatch.Payload>(entryCodec.openPayload(header, what, keys, bytes))
            payloadBytes[typed.id] = bytes
        }
        keys.wipe()
        return typed
    }

    private fun valueOf(
        entry: Id,
        path: FieldPath,
    ): String {
        val header = entryCodec.read(headerBytes.getValue(entry)).ok()
        val keys = workingKeys(header.key, header.fields.place.auth)
        val what = entryCodec.openWhat(header, keys).ok()
        val payload = entryCodec.openPayload(header, what, keys, payloadBytes.getValue(entry))
        keys.wipe()
        return assertIs<PayloadMatch.Payload>(payload).fields.values.single { it.path == path.value }.value
    }

    /** The working keys of [key]; a collection's is of its `create`, the `auth` of the host's chains. */
    private fun workingKeys(
        key: KeyRef,
        auth: Id,
    ): WorkingKeys = when (key) {
        is KeyRef.OfCollection -> keyCodec.workingKeys(collectionKeys.getValue(auth), auth, key.key)
        is KeyRef.OfPrivatePart -> keyCodec.privatePartKeys(sealingSecret, holdings.host, key.person)
    }

    private fun questions() = MemoryQuestions(holdings, facts.toMap())
}
