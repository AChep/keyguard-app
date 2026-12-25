package com.artemchep.keyguard.provider.nativeaccount.sync

import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.codec.Bundle
import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborList
import com.artemchep.keyguard.feature.nativeaccount.codec.CborMap
import com.artemchep.keyguard.feature.nativeaccount.codec.CborText
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.Decoded
import com.artemchep.keyguard.feature.nativeaccount.codec.Ends
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderFields
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderObject
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.SessionMessage
import com.artemchep.keyguard.feature.nativeaccount.codec.SettingsFields
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementCommon
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementFields
import com.artemchep.keyguard.feature.nativeaccount.codec.StatementRow
import com.artemchep.keyguard.feature.nativeaccount.codec.Statements
import com.artemchep.keyguard.feature.nativeaccount.codec.decodeCbor
import com.artemchep.keyguard.feature.nativeaccount.codec.encodeCbor
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.write.ChangeRequest
import com.artemchep.keyguard.feature.nativeaccount.write.EntryWriter
import com.artemchep.keyguard.feature.nativeaccount.write.Finished
import com.artemchep.keyguard.feature.nativeaccount.write.WriteKey
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlace
import com.artemchep.keyguard.feature.nativeaccount.write.WritePlan
import com.artemchep.keyguard.feature.nativeaccount.write.WriteValue
import com.artemchep.keyguard.feature.nativeaccount.write.planChange
import com.artemchep.keyguard.feature.nativeaccount.write.statementBasis
import com.artemchep.keyguard.provider.nativeaccount.text
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import kotlin.test.assertIs

// How the tests of versions play a later build. The module's seam for it is
// internal to the module, so a test of the app makes the bytes a later build would send with the
// module's public codec and the test's own keys: a `settings` of format 1 that raises the minimum,
// signed with the host's person key; objects of a later format; a payload with a field this build
// does not know that is needed, sealed under the collection's key. A later build that hands them
// in a session is played by adding them to what a device of this build sends.

/**
 * TEST ONLY: the `settings` a later build of [this] host's device signs to raise the account's
 * minimum version to [version]: of format 1, the format of the minimum it raises from, with the
 * `n` and `prev` of the host's statements this device holds, signed with the person's key.
 */
internal fun SyncDevice.laterBuildSettings(version: ULong): PublicBytes {
    val held = locked { store().statements() }
    check(held.person == held.account.host) { "$this is not a device of the host." }
    val basis = statementBasis(held)
    val fields = StatementFields(StatementCommon(acct, basis.by, basis.n, basis.prev), SettingsFields(version))
    return PublicBytes(Statements(primitives).write(fields, signer().key))
}

/**
 * TEST ONLY: an object of format 2, as every later format starts one: a list
 * whose first element holds a map with `v` 2, of about [size] bytes. A statement or a header.
 */
internal fun laterFormatObject(
    size: Int,
    seed: Int = 0,
): PublicBytes {
    val body = CborMap(mapOf(1uL to CborUInt(2uL), 3uL to CborBytes(Random(seed).nextBytes(size))))
    return PublicBytes(encodeCbor(CborList(listOf(CborBytes(encodeCbor(body)), CborBytes(ByteArray(SIGNATURE))))))
}

/**
 * TEST ONLY: an entry of [this] device's, of format 1, that sets `/notes` of the item [cipherId] in
 * [collection], next on the device's chain, with its payload: well formed, sealed under the
 * collection's key, and holding a field this build does not know that is needed (an even key),
 * as a later format would write it, its value of about [size] characters. The device does not
 * store it. Header and payload.
 */
internal fun SyncDevice.entryWithWaitingPayload(
    collection: Id,
    cipherId: String,
    size: Int = 16,
): Pair<PublicBytes, PublicBytes> = locked {
    val later = text("L".repeat(size))
    val store = store()
    val item = checkNotNull(ItemIds.item(cipherId))
    val path = FieldPath(NOTES)
    val time = now.toEpochMilliseconds().toULong()
    val request = ChangeRequest(WritePlace.Collection(collection), item, time, listOf(path), emptyList())
    val change = assertIs<WritePlan.Planned>(planChange(store, request, store::lastWritten)).change
    val key = assertIs<WriteKey.OfCollection>(checkNotNull(store.writeKey(change)))
    try {
        val device = deviceSigner()
        val entries = Entries(primitives)
        val value = WriteValue(path, text("Of a later format"), emptyList())
        val written = assertIs<Finished.Written>(EntryWriter(primitives).finish(change, listOf(value), key, device))
        val header = assertIs<Read.Ok<HeaderObject>>(entries.read(written.entries.single().header)).value
        // `KDF(secret, "key/payload", collection ‖ key id, 32)`.
        val keyContext = collection.toByteArray() + header.fields.place.gen.toByteArray()
        val payloadKey = primitives.kdf(key.secret, "key/payload", keyContext, KEY)
        withWaitingPayload(header, payloadKey, later, device)
    } finally {
        key.secret.fill(0)
    }
}

/**
 * TEST ONLY: [header] written again by [device] with a payload sealed under [payloadKey] that
 * holds [later] and a needed field. Header and payload.
 */
internal fun SyncDevice.withWaitingPayload(
    header: HeaderObject,
    payloadKey: ByteArray,
    later: String,
    device: com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey,
): Pair<PublicBytes, PublicBytes> {
    val entries = Entries(primitives)
    val place = header.fields.place
    val values = CborList(listOf(CborList(listOf(CborText(NOTES), CborText(later)))))
    // Key 4 of a payload: no build of format 1 knows it, and it is even: needed.
    val message = encodeCbor(CborMap(mapOf(1uL to values, 4uL to CborUInt(1uL))))
    val context = place.acct.toByteArray() + place.dev.toByteArray() + place.auth.toByteArray()
    val payload = primitives.box(payloadKey, "payload", context, padded(message))
    val ref = PublicBytes(entries.payloadHash(payload))
    val bytes = entries.write(HeaderFields(place, header.fields.what, ref), device)
    return PublicBytes(bytes) to PublicBytes(payload)
}

/**
 * TEST ONLY: an entry of [this] device's, of format 1, that sets `/notes` of the item [cipherId]
 * in [collection], next on the device's chain, whose sealed `what` holds a field this build does
 * not know that is needed (an even key), as a later format would write it; its payload as this
 * build writes it. Well formed and signed; the device does not store it. Header and payload.
 */
internal fun SyncDevice.entryWithWaitingWhat(
    collection: Id,
    cipherId: String,
): Pair<PublicBytes, PublicBytes> = locked {
    val store = store()
    val item = checkNotNull(ItemIds.item(cipherId))
    val path = FieldPath(NOTES)
    val time = now.toEpochMilliseconds().toULong()
    val request = ChangeRequest(WritePlace.Collection(collection), item, time, listOf(path), emptyList())
    val change = assertIs<WritePlan.Planned>(planChange(store, request, store::lastWritten)).change
    val key = assertIs<WriteKey.OfCollection>(checkNotNull(store.writeKey(change)))
    try {
        val device = deviceSigner()
        val entries = Entries(primitives)
        val value = WriteValue(path, text("Of a later format"), emptyList())
        val written = assertIs<Finished.Written>(EntryWriter(primitives).finish(change, listOf(value), key, device))
        val finished = written.entries.single()
        val header = assertIs<Read.Ok<HeaderObject>>(entries.read(finished.header)).value
        val place = header.fields.place
        // `KDF(secret, "key/header", collection ‖ key id, 32)`.
        val keyContext = collection.toByteArray() + place.gen.toByteArray()
        val headerKey = primitives.kdf(key.secret, "key/header", keyContext, KEY)
        val context = place.acct.toByteArray() + place.dev.toByteArray() + place.auth.toByteArray()
        val opened = checkNotNull(primitives.unbox(headerKey, "what", context, header.fields.what.toByteArray()))
        val what = assertIs<CborMap>(assertIs<Decoded.Item>(decodeCbor(opened)).item)
        // Key 6 of a `what`: no build of format 1 knows it, and it is even: needed.
        val later = encodeCbor(CborMap(what.entries + (6uL to CborUInt(1uL))))
        val sealed = PublicBytes(primitives.box(headerKey, "what", context, later))
        val bytes = entries.write(HeaderFields(place, sealed, header.fields.payloadHash), device)
        PublicBytes(bytes) to PublicBytes(checkNotNull(finished.payload))
    } finally {
        key.secret.fill(0)
    }
}

/**
 * TEST ONLY: an entry of [this] device's, of format 1, that sets `/notes` of the item [cipherId] in
 * [collection], next on the device's chain, whose header names as its payload [payload], the
 * payload of another entry: well formed and signed, its `hash` that payload's. The device does not
 * store it. Its header.
 */
internal fun SyncDevice.entryNaming(
    collection: Id,
    cipherId: String,
    payload: PublicBytes,
): PublicBytes = locked {
    val store = store()
    val item = checkNotNull(ItemIds.item(cipherId))
    val path = FieldPath(NOTES)
    val time = now.toEpochMilliseconds().toULong()
    val request = ChangeRequest(WritePlace.Collection(collection), item, time, listOf(path), emptyList())
    val change = assertIs<WritePlan.Planned>(planChange(store, request, store::lastWritten)).change
    val key = assertIs<WriteKey.OfCollection>(checkNotNull(store.writeKey(change)))
    try {
        val device = deviceSigner()
        val entries = Entries(primitives)
        val value = WriteValue(path, text("Names another's payload"), emptyList())
        val written = assertIs<Finished.Written>(EntryWriter(primitives).finish(change, listOf(value), key, device))
        val header = assertIs<Read.Ok<HeaderObject>>(entries.read(written.entries.single().header)).value
        val bytes = payload.toByteArray()
        val ref = PublicBytes(entries.payloadHash(bytes))
        PublicBytes(entries.write(HeaderFields(header.fields.place, header.fields.what, ref), device))
    } finally {
        key.secret.fill(0)
    }
}

/** `pad(m)` of a payload: `u32(length) ‖ m ‖ zeros`, to the smallest size that holds it. */
private fun padded(message: ByteArray): ByteArray {
    val length = LENGTH + message.size
    var next = SMALLEST
    while (next < length) next *= 2
    val step = if (next <= FLOOR) SMALLEST else next / 2 / SIZES_PER_DOUBLING
    val size = maxOf(FLOOR, (length - 1) / step * step + step)
    val out = ByteArray(size)
    for (index in 0 until LENGTH) out[index] = (message.size shr (BITS * (LENGTH - 1 - index))).toByte()
    message.copyInto(out, destinationOffset = LENGTH)
    return out
}

/**
 * TEST ONLY: what a device sends, with [bundle] added once, right after its Hello: a later build
 * that hands what this build cannot make. Its ends name too the statements [shows] holds by
 * person, as a later build's ends name what it holds of a later format: each counted, under a
 * digest this build cannot check.
 */
internal fun handsAlso(
    bundle: Bundle,
    shows: Map<Id, List<Id>> = emptyMap(),
): (SessionMessage) -> List<SessionMessage> {
    var done = false
    return { message ->
        when {
            !done && message is SessionMessage.Hello -> {
                done = true
                listOf(message, SessionMessage.BundlePart(bundle, more = false))
            }

            message is SessionMessage.EndsPart && !message.more && shows.isNotEmpty() -> {
                val ends = message.ends
                val statements = (ends.statements.keys + shows.keys).associateWith {
                    val extra = shows[it].orEmpty()
                    val row = ends.statements[it] ?: StatementRow(emptyList(), 0uL, PublicBytes(ByteArray(32)))
                    row.copy(tips = row.tips + extra, count = row.count + extra.size.toULong())
                }
                listOf(message.copy(ends = Ends.of(statements, ends.chains)))
            }

            else -> listOf(message)
        }
    }
}

/** How one session of [sessionOf] went: how each side ended, by name, and which sides were settled before the cut. */
internal class SessionRun(
    val ends: Map<String, NativeSessionEnd>,
    val settled: Set<String>,
)

/**
 * TEST ONLY: one session between [a] and [b], what [a] sends changed by [tamper], until it is
 * quiet; then the stream is cut. Gives how each side ended before the cut, none where both went
 * on until then, and which were settled.
 */
internal fun sessionOf(
    a: SyncDevice,
    b: SyncDevice,
    tamper: ((SessionMessage) -> List<SessionMessage>)? = null,
): SessionRun = runBlocking {
    val counter = AtomicLong()
    val running = link(a, b, counter, tamper = tamper)
    awaitQuiet(counter, running)
    val settled = listOf(a to b, b to a)
        .filter { (me, peer) -> me.sessions.isSettled(me.accountId, peer.device) }
        .mapTo(HashSet()) { it.first.name }
    val ends = HashMap(running.ends)
    running.link.cut()
    running.jobs.forEach { it.cancelAndJoin() }
    SessionRun(ends, settled)
}

/** TEST ONLY: the `collection` row of [collection] on [this] device says read-only. */
internal fun SyncDevice.collectionReadOnly(collection: Id): Boolean {
    val row = database.collectionQueries.getByCollectionId(collection.toString()).executeAsOneOrNull()
    return checkNotNull(row).data_.readOnly
}

/** TEST ONLY: every byte the intake of [this] device counted, against anyone, of any kind. */
internal fun SyncDevice.intakeBytes(): Long =
    rows("SELECT coalesce(sum(bytes), 0) FROM nativeIntake WHERE accountId = ?", 1).single().toLong()

private const val NOTES = "/notes"
private const val SIGNATURE = 64
private const val KEY = 32
private const val LENGTH = 4
private const val FLOOR = 256
private const val SMALLEST = 32
private const val SIZES_PER_DOUBLING = 4
private const val BITS = 8
