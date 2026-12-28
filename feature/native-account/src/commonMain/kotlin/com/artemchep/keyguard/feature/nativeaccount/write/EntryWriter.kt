package com.artemchep.keyguard.feature.nativeaccount.write

import com.artemchep.keyguard.feature.nativeaccount.body.JsonPointer
import com.artemchep.keyguard.feature.nativeaccount.codec.BlobRef
import com.artemchep.keyguard.feature.nativeaccount.codec.CollectionKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.Entries
import com.artemchep.keyguard.feature.nativeaccount.codec.EntryPlace
import com.artemchep.keyguard.feature.nativeaccount.codec.HeaderFields
import com.artemchep.keyguard.feature.nativeaccount.codec.ITEM_ID_SIZE
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadFields
import com.artemchep.keyguard.feature.nativeaccount.codec.PayloadValue
import com.artemchep.keyguard.feature.nativeaccount.codec.Primitives
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.Signatures
import com.artemchep.keyguard.feature.nativeaccount.codec.SigningKey
import com.artemchep.keyguard.feature.nativeaccount.codec.WhatFields
import com.artemchep.keyguard.feature.nativeaccount.codec.WorkingKeys
import com.artemchep.keyguard.feature.nativeaccount.codec.headerSize
import com.artemchep.keyguard.feature.nativeaccount.codec.matches
import com.artemchep.keyguard.feature.nativeaccount.codec.sealedPayloadSize
import com.artemchep.keyguard.feature.nativeaccount.codec.sealedWhatSize
import com.artemchep.keyguard.feature.nativeaccount.model.EntryHeader
import com.artemchep.keyguard.feature.nativeaccount.model.FieldPath
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.model.KeyRef

/** A blob's id: 32 bytes, the only size the codec reads in a payload. */
private const val BLOB_ID_SIZE = 32

/**
 * A value a change sets: the JSON text of what [path] points to,
 * and the [blobs] it points to, which the payload lists. The value may be a secret: nothing
 * prints it.
 */
class WriteValue(
    val path: FieldPath,
    val json: String,
    val blobs: List<BlobRef> = emptyList(),
) {
    override fun toString(): String = "WriteValue(${path.value})"
}

/** The secret a change is sealed under. Its bytes are the caller's, to keep and to wipe. */
sealed interface WriteKey {
    /** The secret of a collection's key, as its keybox held it. */
    class OfCollection(val secret: ByteArray) : WriteKey {
        override fun toString(): String = "WriteKey.OfCollection"
    }

    /** The person's sealing secret, from which their private part's key is derived. */
    class OfPrivatePart(val sealingSecret: ByteArray) : WriteKey {
        override fun toString(): String = "WriteKey.OfPrivatePart"
    }
}

/** Why finishing writes nothing. */
enum class FinishRefusal {
    /** The values are not exactly one for each path the change sets. */
    ValuesDoNotMatch,

    /** A path is not a JSON pointer whose segments are not empty. */
    NotAPath,

    /** The item's id is not 16 bytes. */
    ItemId,

    /** A value lists a blob whose id is not 32 bytes: the payload could never be read again. */
    BlobId,

    /** The secret is not that of the key the plan writes under. */
    KeyDoesNotMatch,

    /** One value does not fit one payload. */
    ValueTooLarge,

    /** One path does not fit one header with a single name beside it. */
    PathTooLarge,

    /**
     * A header the signing key made does not check under the public key of the plan's device,
     * from its `deviceAdd`, or that key is not known: no device would count the entry.
     */
    NotTheDevice,
}

/**
 * An entry, finished: its header's bytes, its payload's bytes, null where it sets nothing,
 * and its typed value, which carries its writer's signature: the device knows it signed.
 */
class FinishedEntry(
    val header: ByteArray,
    val payload: ByteArray?,
    val typed: EntryHeader,
)

/** What finishing gives. */
sealed interface Finished {
    /**
     * The [entries], in the order they must be stored: each names the one before it as
     * `prev`. The device records the last as the chain's last it wrote.
     */
    class Written(val entries: List<FinishedEntry>) : Finished {
        val last: Id get() = entries.last().typed.id
    }

    /** Nothing is written, for [reason]; at [path], where one path is the reason. */
    data class Refused(
        val reason: FinishRefusal,
        val path: FieldPath? = null,
    ) : Finished
}

/**
 * Finishes a planned change into entries, with bytes.
 */
class EntryWriter(private val primitives: Primitives) {
    private val entries = Entries(primitives)
    private val keys = CollectionKeys(primitives)
    private val signatures = Signatures(primitives)

    /**
     * Seals [change] with [values], a value for each path it sets, under the key [key]
     * holds, signed by [device], the device's key. Each entry's payload is padded and sealed,
     * its header takes the payload's hash, its `what` sealed, the device signs, and
     * its id is worked out, which the next entry names as `prev`.
     *
     * A change whose values or names do not fit one entry is split by path into several
     * entries of its chain, as [Splitting] says. One value that does not fit one payload is
     * refused. An entry that only deletes has no payload. Each header's signature is checked
     * against the plan's device's key before the entry is given back or the next one names it:
     * a [device] that is not that device's key writes nothing.
     *
     * It has no gate of its own for a build below the account's minimum version: [planChange]
     * refuses to plan for one, and the caller plans and finishes in one hold of the statements, so
     * no `settings` is taken between the two. The app does both in one transaction under the
     * vault's lock (`NativeSaver.Saving.sign`), and every statement an arrival takes is taken
     * under that lock too.
     */
    fun finish(
        change: PlannedChange,
        values: List<WriteValue>,
        key: WriteKey,
        device: SigningKey,
    ): Finished {
        val refused = refusalOf(change, values)
        val sealing = if (refused == null) sealingKeys(change, key) else null
        if (sealing == null) return refused ?: Finished.Refused(FinishRefusal.KeyDoesNotMatch)
        return try {
            when (val split = Splitting(change, values.associateBy { it.path }, sealing.gen).pieces()) {
                is Splitting.Split.Refused -> Finished.Refused(split.reason, split.path)

                is Splitting.Split.Pieces -> seal(change, split.pieces, sealing, device)
                    ?.let(Finished::Written)
                    ?: Finished.Refused(FinishRefusal.NotTheDevice)
            }
        } finally {
            sealing.working.wipe()
        }
    }

    private fun refusalOf(
        change: PlannedChange,
        values: List<WriteValue>,
    ): Finished.Refused? {
        val set = change.paths.filter { !it.deletes }.map { it.path }
        val notAPath = change.paths.firstOrNull { path ->
            JsonPointer.parse(path.path.value).let { it.isNullOrEmpty() || it.any(String::isEmpty) }
        }
        val blobId = values.firstOrNull { value -> value.blobs.any { it.id.toByteArray().size != BLOB_ID_SIZE } }
        return when {
            change.item.toByteArray().size != ITEM_ID_SIZE -> Finished.Refused(FinishRefusal.ItemId)

            notAPath != null -> Finished.Refused(FinishRefusal.NotAPath, notAPath.path)

            values.size != set.size || values.map { it.path }.toSet() != set.toSet() ->
                Finished.Refused(FinishRefusal.ValuesDoNotMatch)

            blobId != null -> Finished.Refused(FinishRefusal.BlobId, blobId.path)

            else -> null
        }
    }

    /**
     * The key named in `gen` and its working keys, where [key] is the secret of the key
     * [change] writes under: a collection's secret must give that key's id with its
     * collection and `after`, as a `create` declares it or as any other
     * statement does. Null where it does not.
     */
    private fun sealingKeys(
        change: PlannedChange,
        key: WriteKey,
    ): Sealing? {
        val planned = change.key
        return when {
            key is WriteKey.OfCollection && planned is KeyRef.OfCollection -> {
                if (!keys.matches(key.secret, change.collection, change.keyAfter, planned.key)) return null
                Sealing(planned.key, keys.workingKeys(key.secret, change.collection, planned.key))
            }

            key is WriteKey.OfPrivatePart && planned is KeyRef.OfPrivatePart && planned.person == change.auth ->
                Sealing(
                    gen = keys.privatePartKeyId(planned.person),
                    working = keys.privatePartKeys(key.sealingSecret, change.account, planned.person),
                )

            else -> null
        }
    }

    /** The entries of [pieces], sealed and signed; null where a signature does not check. */
    private fun seal(
        change: PlannedChange,
        pieces: List<Splitting.Piece>,
        sealing: Sealing,
        device: SigningKey,
    ): List<FinishedEntry>? {
        val signKey = change.deviceSignKey
        val written = mutableListOf<FinishedEntry>()
        var prev = change.prev
        for (piece in pieces) {
            val before = written.lastOrNull()?.typed?.id?.takeIf { piece.continues }
            val what = piece.what(change, before)
            val place = EntryPlace(change.account, change.device, change.auth, prev, sealing.gen)
            val sealed = entries.seal(place, what, piece.payload(), sealing.working, device)
            val header = entries.read(sealed.header)
            check(header is Read.Ok) { "An entry the writer made does not read." }
            if (signKey == null || !signatures.checkEntry(header.value, signKey)) return null
            val typed = header.value.toEntryHeader(what, signed = true)
            written += FinishedEntry(sealed.header, sealed.payload, typed)
            prev = typed.id
        }
        return written
    }

    private class Sealing(
        val gen: Id,
        val working: WorkingKeys,
    )
}

/**
 * How a change is split (no object is larger than 262,144 bytes, a header with its
 * signature and a payload as sealed).
 *
 * 1. The paths are taken in their order, and as many go into one entry as fit: its header,
 *    with the names of all its paths, and its payload, with all their values.
 * 2. A path that does not fit an entry of its own is refused where its value alone does not
 *    fit a payload.
 * 3. Otherwise its names do not fit one header. The same value is written in several entries
 *    of the chain, each the path alone: the first names as many of the path's names as fit,
 *    the winner first; each next one names the one before it and as many more as fit, until
 *    all of them are named. So the last has seen everything the change names for the path.
 *
 * The sizes are counted exactly, as the codec writes the objects; ids that are not known yet
 * stand as 32 bytes, which every id is.
 */
internal class Splitting(
    private val change: PlannedChange,
    private val valueOf: Map<FieldPath, WriteValue>,
    private val gen: Id,
) {
    /**
     * One entry of a split change: its [paths], its [names], and whether it [continues] the
     * one before it.
     */
    class Piece(
        val paths: List<PlannedPath>,
        val names: List<Id>,
        val continues: Boolean,
        private val valueOf: Map<FieldPath, WriteValue>,
    ) {
        /** Its `what`; [before] is the entry before it, which it names where it [continues] it. */
        fun what(
            change: PlannedChange,
            before: Id?,
        ): WhatFields = WhatFields(
            item = change.item,
            time = change.time,
            set = paths.filter { !it.deletes }.map { it.path.value },
            deleted = paths.filter { it.deletes }.map { it.path.value },
            replaces = (names + listOfNotNull(before)).distinct().sorted(),
        )

        /** Its payload, the values of the paths it sets in their order; null where it sets none. */
        fun payload(): PayloadFields? {
            val set = paths.filter { !it.deletes }.map { valueOf.getValue(it.path) }
            if (set.isEmpty()) return null
            val blobs = set.flatMap { it.blobs }.distinctBy { it.id }
            return PayloadFields(set.map { PayloadValue(it.path.value, it.json) }, blobs)
        }
    }

    sealed interface Split {
        class Pieces(val pieces: List<Piece>) : Split

        class Refused(
            val reason: FinishRefusal,
            val path: FieldPath,
        ) : Split
    }

    private enum class Fit { Fits, HeaderTooLarge, PayloadTooLarge }

    private val pieces = mutableListOf<Piece>()

    fun pieces(): Split {
        var current = emptyList<PlannedPath>()
        for (path in change.paths) {
            if (fit(current + path, continues = false) == Fit.Fits) {
                current = current + path
                continue
            }
            if (current.isNotEmpty()) pieces += piece(current, continues = false)
            current = emptyList()
            val alone = fit(listOf(path), continues = false)
            if (alone == Fit.Fits) current = listOf(path)
            val refusal = when {
                alone == Fit.Fits -> null
                alone == Fit.PayloadTooLarge -> FinishRefusal.ValueTooLarge
                splitNames(path) -> null
                else -> FinishRefusal.PathTooLarge
            }
            if (refusal != null) return Split.Refused(refusal, path.path)
        }
        if (current.isNotEmpty()) pieces += piece(current, continues = false)
        return Split.Pieces(pieces.toList())
    }

    /**
     * Step 3: the pieces of [path], whose names do not fit one header. False where it names
     * nothing, so that the path alone does not fit, or where no name fits beside it.
     */
    private fun splitNames(path: PlannedPath): Boolean {
        var rest = path.names
        var continues = false
        var fits = rest.isNotEmpty()
        while (fits && rest.isNotEmpty()) {
            val names = rest
            val count = largestFitting(names.size) { count ->
                fit(listOf(path.copy(names = names.take(count))), continues) == Fit.Fits
            }
            fits = count > 0
            if (fits) {
                pieces += piece(listOf(path.copy(names = names.take(count))), continues)
                rest = names.drop(count)
                continues = true
            }
        }
        return fits
    }

    private fun piece(
        paths: List<PlannedPath>,
        continues: Boolean,
    ): Piece = Piece(paths, paths.flatMap { it.names }.distinct(), continues, valueOf)

    /** Whether one entry of [paths], continuing the one before it or not, fits the limits. */
    private fun fit(
        paths: List<PlannedPath>,
        continues: Boolean,
    ): Fit {
        val piece = piece(paths, continues)
        val payloadSize = piece.payload()?.let(::sealedPayloadSize)
        if (payloadSize != null && payloadSize > OBJECT_LIMIT) return Fit.PayloadTooLarge
        val hasPrev = change.prev != null || pieces.isNotEmpty()
        val what = piece.what(change, PLACEHOLDER.takeIf { continues })
        val header = HeaderFields(
            place = EntryPlace(change.account, change.device, change.auth, PLACEHOLDER.takeIf { hasPrev }, gen),
            what = PublicBytes(ByteArray(sealedWhatSize(what))),
            payloadHash = payloadSize?.let { PublicBytes(ByteArray(PLACEHOLDER_SIZE)) },
        )
        return if (headerSize(header) > OBJECT_LIMIT) Fit.HeaderTooLarge else Fit.Fits
    }

    private companion object {
        /** An id or a hash that is not known yet: every one is 32 bytes. */
        const val PLACEHOLDER_SIZE = 32
        val PLACEHOLDER: Id = Id.of(ByteArray(PLACEHOLDER_SIZE))
    }
}

/**
 * The largest count from 0 to [size] for which [fits] holds, where it holds for a count only
 * if it holds for every smaller one; 0 where it holds for none.
 */
internal fun largestFitting(
    size: Int,
    fits: (Int) -> Boolean,
): Int {
    var low = 0
    var high = size
    while (low < high) {
        val middle = (low + high + 1) / 2
        if (fits(middle)) low = middle else high = middle - 1
    }
    return low
}
