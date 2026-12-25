@file:Suppress("ReturnCount") // A reader stops at the first field it cannot read: the object is malformed then.

package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef
import kotlin.concurrent.Volatile

// Entry encoding
//
//     header  = [ body, sig ]
//     body    = { 1 v, 2 acct, 3 dev, 4 auth, 5 prev, 6 gen, 7 what, 9 hash }
//     what    = { 1 item, 2 time, 3 set: [path], 4 del: [path], 5 replaces: [entry id] }
//     payload = { 1 values: [[path, value]], 2 blobs: [[blob id, size]] }

private const val ACCT = 2
private const val DEV = 3
private const val AUTH = 4
private const val PREV = 5
private const val GEN = 6
private const val WHAT = 7
private const val HASH = 9
private val HEADER_FIELDS = setOf(KEY_V, ACCT, DEV, AUTH, PREV, GEN, WHAT, HASH)

private const val WHAT_ITEM = 1
private const val WHAT_TIME = 2
private const val WHAT_SET = 3
private const val WHAT_DEL = 4
private const val WHAT_REPLACES = 5
private val WHAT_FIELDS = setOf(WHAT_ITEM, WHAT_TIME, WHAT_SET, WHAT_DEL, WHAT_REPLACES)

private const val PAYLOAD_VALUES = 1
private const val PAYLOAD_BLOBS = 2
private val PAYLOAD_FIELDS = setOf(PAYLOAD_VALUES, PAYLOAD_BLOBS)

/** A pair of a payload's lists: `[path, value]` or `[blob id, size]`. */
private const val PAIR = 2

/** The most `auth`s whose private part's key id [PrivatePartKeys] keeps. */
private const val PRIVATE_PART_KEYS = 256

/**
 * The ids of the private parts' keys of the `auth`s headers were read with, by `auth`
 * ([CollectionKeys.privatePartKeyId]): each depends on its `auth` alone, and the headers of one
 * chain share it. A new map takes the place of the old, so threads that read headers at once
 * see a whole one; past [PRIVATE_PART_KEYS] the map starts again.
 */
private class PrivatePartKeys(private val collectionKeys: CollectionKeys) {
    @Volatile
    private var ids: Map<Id, Id> = emptyMap()

    fun of(auth: Id): Id {
        val known = ids
        known[auth]?.let { return it }
        val id = collectionKeys.privatePartKeyId(auth)
        ids = (if (known.size < PRIVATE_PART_KEYS) known else emptyMap()) + (auth to id)
        return id
    }
}

/** Reads, opens and writes entries. */
class Entries(private val primitives: Primitives) {
    private val privatePartKeys = PrivatePartKeys(CollectionKeys(primitives))

    private val readers = SignedReaders(
        name = "header",
        v1 = { bytes ->
            readSignedV1(bytes, "header").then { signed ->
                readLayout { findings -> findings.readHeader(signed) }.then { fields ->
                    val auth = fields.place.auth
                    val key = if (fields.place.gen == privatePartKeys.of(auth)) {
                        KeyRef.OfPrivatePart(auth)
                    } else {
                        KeyRef.OfCollection(fields.place.gen)
                    }
                    val header = HeaderObject(
                        bytes = bytes,
                        format = FORMAT_VERSION,
                        id = idOf(bytes),
                        body = signed.body,
                        signature = (signed.signatures.single() as CborBytes).toPublicBytes(),
                        fields = fields,
                        key = key,
                    )
                    Read.Ok(header)
                }
            }
        },
    )

    /**
     * The id of the header of [bytes], `H("id/entry", bytes)`, whether or not
     * it reads: what an app names one that waits by ([Read.Waits]), for a session's `waiting`.
     */
    fun idOf(bytes: ByteArray): Id = Id.of(primitives.hash(Labels.ID_ENTRY, bytes))

    /** Reads [bytes] as a header. Its `what` stays sealed. */
    fun read(bytes: ByteArray): Read<HeaderObject> = readers.read(bytes)

    /**
     * Opens [header]'s `what` under the [keys] of its `gen`. A `what` that does not open, does
     * not decode, names a path both in `set` and in `del`, or whose `set` disagrees with the
     * header on whether there is a payload, is malformed: the header is not an entry.
     */
    fun openWhat(
        header: HeaderObject,
        keys: WorkingKeys,
    ): Read<WhatFields> {
        val sealed = header.fields.what.toByteArray()
        val plaintext = primitives.unbox(keys.header, Labels.WHAT, context(header.fields.place), sealed)
            ?: return Read.Malformed("what: does not open")
        return whatOf(plaintext, hasPayload = header.fields.payloadHash != null)
    }

    /** Reads [plaintext], an opened `what`, of a header that names a payload if [hasPayload]. */
    internal fun whatOf(
        plaintext: ByteArray,
        hasPayload: Boolean,
    ): Read<WhatFields> = decoded(plaintext, "what").then { item ->
        readLayout { findings -> findings.readWhat(item, hasPayload) }
    }

    /**
     * What [bytes], handed over as the payload of [header], are, given its opened [what] and
     * the [keys] of its `gen`.
     */
    fun openPayload(
        header: HeaderObject,
        what: WhatFields,
        keys: WorkingKeys,
        bytes: ByteArray,
    ): PayloadMatch {
        if (!namesPayload(header, bytes)) return PayloadMatch.NotThisPayload
        val message = primitives.unbox(keys.payload, Labels.PAYLOAD, context(header.fields.place), bytes)
            ?.let { padded -> unpad(padded).also { padded.fill(0) } }
            ?: return PayloadMatch.Unreadable("payload: does not open, or its padding is wrong")
        // The paths are part of the layout format 1 checks: a payload whose paths are not its
        // header's is malformed, also where it holds a key this build does not know.
        val read = payloadOf(message, what.setPaths)
        message.fill(0)
        return when (read) {
            is Read.Ok -> PayloadMatch.Payload(read.value)
            Read.Waits -> PayloadMatch.Waits
            is Read.Malformed -> PayloadMatch.Unreadable(read.reason)
        }
    }

    /**
     * `true` where [bytes] are the payload [header] names, by its `hash` alone: what the bytes
     * show without a key. Whether they open is [openPayload]'s.
     */
    fun namesPayload(
        header: HeaderObject,
        bytes: ByteArray,
    ): Boolean {
        val hash = header.fields.payloadHash ?: return false
        return bytes.size <= OBJECT_LIMIT && PublicBytes(payloadHash(bytes)) == hash
    }

    /**
     * Reads [message], an opened and unpadded payload; with [setPaths], the paths its header's
     * `what` sets, which its values must name exactly, in that order.
     */
    internal fun payloadOf(
        message: ByteArray,
        setPaths: List<String>? = null,
    ): Read<PayloadFields> = decoded(message, "payload").then { item ->
        readLayout { findings ->
            findings.readPayload(item)?.let { payload ->
                val paths = payload.values.map { it.path }
                if (setPaths != null && paths != setPaths) {
                    findings.malformed("payload: its paths are not exactly those of set")
                } else {
                    payload
                }
            }
        }
    }

    /**
     * `H("hash/payload", payload bytes)`: the `hash` a header that names [bytes] as its payload
     * carries in the clear, by which a payload is matched to its header.
     */
    fun payloadHash(bytes: ByteArray): ByteArray = primitives.hash(Labels.HASH_PAYLOAD, bytes)

    /** Writes a header from its [fields], signed by the [device]: `Sign(device, "sig/entry", body)`. */
    fun write(
        fields: HeaderFields,
        device: SigningKey,
    ): ByteArray {
        val body = headerBody(fields)
        val signature = primitives.sign(device, Labels.SIG_ENTRY, body)
        return signedObject(body, signature)
    }

    /**
     * Writes an entry at [place]: [what] sealed under the header key, `Box(header key, "what",
     * acct ‖ dev ‖ auth, …)`, and [payload], padded, under the payload key, `Box(payload key,
     * "payload", acct ‖ dev ‖ auth, pad(…))`, whose hash the header takes. An entry
     * with an empty `set` has no payload.
     */
    fun seal(
        place: EntryPlace,
        what: WhatFields,
        payload: PayloadFields?,
        keys: WorkingKeys,
        device: SigningKey,
    ): SealedEntry {
        require((payload != null) == what.set.isNotEmpty()) { "An entry has a payload exactly when it sets a path." }
        val context = context(place)
        val payloadBytes = payload?.let {
            val message = encodeCbor(it.toCbor())
            val padded = pad(message)
            message.fill(0)
            primitives.box(keys.payload, Labels.PAYLOAD, context, padded).also { padded.fill(0) }
        }
        val sealedWhat = primitives.box(keys.header, Labels.WHAT, context, encodeCbor(what.toCbor()))
        val header = HeaderFields(
            place = place,
            what = PublicBytes(sealedWhat),
            payloadHash = payloadBytes?.let { PublicBytes(payloadHash(it)) },
        )
        return SealedEntry(write(header, device), payloadBytes)
    }

    /** `acct ‖ dev ‖ auth`, the context of `what` and of the payload. */
    private fun context(place: EntryPlace): ByteArray =
        place.acct.toByteArray() + place.dev.toByteArray() + place.auth.toByteArray()
}

private val headerLayouts = SignedReaders("header", { bytes -> readSignedV1(bytes, "header") })

/**
 * What the header of [bytes] names in a bundle: the `deviceAdd` whose
 * id is its `dev`, where the header is of format 1 and its `dev` reads; none where its `v` is
 * above 1, since a build does not read the `dev` of a later format; none where its
 * `dev` does not read. Only `v` and `dev` are looked at: a header that is malformed elsewhere
 * still names its `deviceAdd`. The header reader rejects the malformed header.
 */
internal fun headerNames(bytes: ByteArray): HeaderNames = when (val read = headerLayouts.read(bytes)) {
    is Read.Ok -> (read.value.map.entries[DEV.toULong()] as? CborBytes)?.value
        ?.takeIf { it.size == ID_SIZE }
        ?.let { HeaderNames.DeviceAdd(Id.of(it)) }
        ?: HeaderNames.None

    Read.Waits -> HeaderNames.Later

    is Read.Malformed -> HeaderNames.None
}

private fun Findings.readHeader(signed: SignedObject): HeaderFields? {
    val body = Fields(this, signed.map, "header", HEADER_FIELDS)
    if (signed.signatures.size != 1) return malformed("header: not one signature")
    bytes(signed.signatures.single(), SIGNATURE_SIZE, "header: the signature") ?: return null
    val place = EntryPlace(
        acct = body.id(ACCT) ?: return null,
        dev = body.id(DEV) ?: return null,
        auth = body.id(AUTH) ?: return null,
        prev = body.optionalId(PREV),
        gen = body.id(GEN) ?: return null,
    )
    val what = body.publicBytes(WHAT) ?: return null
    val hash = body.optionalPublicBytes(HASH, KEY_SIZE)
    return HeaderFields(place, what, hash)
}

private fun Findings.readWhat(
    item: CborItem,
    hasPayload: Boolean,
): WhatFields? {
    val fields = fields(item, "what", WHAT_FIELDS) ?: return null
    val what = WhatFields(
        item = fields.bytes(WHAT_ITEM, ITEM_ID_SIZE)?.let(Id::of) ?: return null,
        time = fields.uint(WHAT_TIME) ?: return null,
        set = fields.texts(WHAT_SET),
        deleted = fields.texts(WHAT_DEL),
        replaces = fields.ids(WHAT_REPLACES),
    )
    return when {
        what.set.any { it in what.deleted } -> malformed("what: a path is both set and deleted")
        what.set.isNotEmpty() != hasPayload -> malformed("what: set and the payload of the header disagree")
        else -> what
    }
}

private fun Findings.readPayload(item: CborItem): PayloadFields? {
    val fields = fields(item, "payload", PAYLOAD_FIELDS) ?: return null
    val values = fields.list(PAYLOAD_VALUES).map { element ->
        val (path, value) = pair(element, "payload: a value") ?: return null
        PayloadValue(
            path = (path as? CborText)?.value ?: return malformed("payload: a path is not text"),
            value = (value as? CborText)?.value ?: return malformed("payload: a value is not text"),
        )
    }
    val blobs = fields.list(PAYLOAD_BLOBS).map { element ->
        val (id, size) = pair(element, "payload: a blob") ?: return null
        BlobRef(
            id = bytes(id, ID_SIZE, "payload: a blob's id")?.let(Id::of) ?: return null,
            size = uint(size, "payload: a blob's size") ?: return null,
        )
    }
    return PayloadFields(values, blobs)
}

private fun Findings.pair(
    item: CborItem,
    name: String,
): List<CborItem>? = (item as? CborList)?.items?.takeIf { it.size == PAIR } ?: malformed("$name is not a pair")

internal fun WhatFields.toCbor(): CborMap = cborMap(
    WHAT_ITEM to item.cbor(),
    WHAT_TIME to CborUInt(time),
    WHAT_SET to CborList(set.map(::CborText)),
    WHAT_DEL to CborList(deleted.map(::CborText)),
    WHAT_REPLACES to cborIds(replaces),
)

internal fun PayloadFields.toCbor(): CborMap = cborMap(
    PAYLOAD_VALUES to CborList(values.map { CborList(listOf(CborText(it.path), CborText(it.value))) }),
    PAYLOAD_BLOBS to CborList(blobs.map { CborList(listOf(it.id.cbor(), CborUInt(it.size))) }),
)

/**
 * The size of the header [Entries.write] makes of [fields], signature included, without signing:
 * what counts towards the object size limit. Only the lengths of `what` and of the
 * payload's hash in [fields] matter, not their bytes.
 */
internal fun headerSize(fields: HeaderFields): Int = signedObjectSize(headerBody(fields).size, SIGNATURE_SIZE)

/** The size of `what` sealed: `Box(header key, "what", …)` of the encoded map. */
internal fun sealedWhatSize(what: WhatFields): Int = BOX_OVERHEAD + encodeCbor(what.toCbor()).size

/**
 * The size of [payload] as [Entries.seal] writes it, padded and sealed, without sealing it. The
 * encoded values are wiped after they are measured.
 */
internal fun sealedPayloadSize(payload: PayloadFields): Int {
    val message = encodeCbor(payload.toCbor())
    return try {
        BOX_OVERHEAD + paddedSize(message.size)
    } finally {
        message.fill(0)
    }
}

private fun headerBody(fields: HeaderFields): ByteArray {
    val place = fields.place
    return encodeCbor(
        cborMap(
            KEY_V to CborUInt(FORMAT_VERSION),
            ACCT to place.acct.cbor(),
            DEV to place.dev.cbor(),
            AUTH to place.auth.cbor(),
            PREV to place.prev?.cbor(),
            GEN to place.gen.cbor(),
            WHAT to fields.what.cbor(),
            HASH to fields.payloadHash?.cbor(),
        ),
    )
}
