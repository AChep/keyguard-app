@file:Suppress("ReturnCount") // A reader stops at the first field it cannot read: the message is refused then.

package com.artemchep.keyguard.feature.nativeaccount.codec

import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.feature.nativeaccount.pair.SessionProfiles

// The messages of a session, transport version 1. Each is an encoded map.

/** The transport version of the frames and messages of a session. */
const val TRANSPORT_VERSION: ULong = 1uL

/** The transport versions this codec reads and writes: the only ones a build offers in its Hello. */
val TRANSPORT_VERSIONS: List<ULong> = listOf(TRANSPORT_VERSION)

/** The frame types of a session's messages. */
object SessionTypes {
    const val HELLO: Int = 0x01
    const val ENDS: Int = 0x02
    const val BUNDLE: Int = 0x03
    const val BLOB_ASK: Int = 0x04
    const val BLOB_DATA: Int = 0x05
    const val BLOB_NONE: Int = 0x06
    const val BYE: Int = 0x07
}

private const val HELLO_TRANSPORT = 1
private const val HELLO_FORMATS = 2
private const val HELLO_DIGEST = 3
private const val HELLO_PROFILES = 5
private const val ENDS_MORE = 3
private const val BUNDLE_MORE = 13
private const val ASK_BLOB = 1
private const val ASK_TRANSFER = 2
private const val ASK_FROM = 3
private const val ASK_LENGTH = 4
private const val DATA_TRANSFER = 1
private const val DATA_FROM = 2
private const val DATA_BYTES = 3
private const val NONE_TRANSFER = 1
private const val BYE_WHY = 1

/** A transfer's id in a Blob ask: 16 random bytes made for it. */
internal const val TRANSFER_SIZE = 16

/** A digest of ends. */
private const val DIGEST_SIZE = 32

/** A message of a session, as read and as written. */
sealed interface SessionMessage {
    /**
     * 0x01, each side's first message: the transport versions its build speaks, the format
     * versions it reads, each once, and the [digest] of its ends toward this peer.
     */
    data class Hello(
        val transports: List<ULong>,
        val formats: List<ULong>,
        val digest: PublicBytes,
        /** Optional authenticated offer for a subsequent connection. */
        val profiles: List<Int>? = null,
    ) : SessionMessage {
        init {
            require(profiles == null || SessionProfiles.valid(profiles))
        }

        /**
         * The highest transport version both [mine] and this Hello list; null where there is
         * none, and the device sends Bye and closes.
         */
        fun sharedTransport(mine: Collection<ULong>): ULong? = transports.filter { it in mine }.maxOrNull()
    }

    /** 0x02, a part of a device's ends; [more] on every part but the last. Not sent where the two digests are equal. */
    data class EndsPart(
        val ends: Ends,
        val more: Boolean,
    ) : SessionMessage

    /** 0x03, a part of a bundle; [more] on every part but the last. The session says who gives it. */
    data class BundlePart(
        val bundle: Bundle,
        val more: Boolean,
    ) : SessionMessage

    /** 0x04, an ask for the range of [length] bytes from [from] of [blob], in the transfer [transfer]. */
    data class BlobAsk(
        val blob: Id,
        val transfer: PublicBytes,
        val from: ULong,
        val length: ULong,
    ) : SessionMessage

    /** 0x05, the [bytes] from [from] of the blob of [transfer]. */
    data class BlobData(
        val transfer: PublicBytes,
        val from: ULong,
        val bytes: PublicBytes,
    ) : SessionMessage

    /** 0x06: the device does not hold the blob of [transfer], or may not give it. */
    data class BlobNone(val transfer: PublicBytes) : SessionMessage

    /** 0x07, the last message: [why] is for the log. */
    data class Bye(val why: ULong) : SessionMessage
}

/** What reading a message of a session gives. Reading never throws. */
sealed interface SessionRead {
    /** The message, read. */
    data class Ok(val message: SessionMessage) : SessionRead

    /**
     * A type this build does not know: the whole message is skipped,
     * and the session goes on.
     */
    data class Skipped(val type: Int) : SessionRead

    /**
     * A type this build knows, whose bytes are not its layout: a field of the wrong type, a
     * required field missing, an even key this build does not know, bytes that are not one
     * item of the subset. [reason] names the field, never a value.
     */
    data class Refused(val reason: String) : SessionRead
}

/**
 * Reads and writes the messages of a session. A Bundle message carries
 * each `deviceAdd` once: the [BundleNaming] a read or a write is given places them, the format's
 * ([BundleNaming.of]) but in a test whose objects are not the format's bytes.
 */
object SessionMessages {
    /** The message in [message]: what [Joined.Message] gave. */
    fun read(
        message: MessageBytes,
        naming: BundleNaming,
    ): SessionRead {
        val layout = LAYOUTS[message.type] ?: return SessionRead.Skipped(message.type)
        val name = layout.name
        val read = decoded(message.bytes, name, MESSAGE_LIMIT).then { item ->
            readLayout { findings ->
                findings.fields(item, name, layout.known)?.let { fields -> layout.read(findings, fields, naming) }
            }
        }
        return when (read) {
            is Read.Ok -> SessionRead.Ok(read.value)
            Read.Waits -> SessionRead.Refused("$name: an even key this build does not know")
            is Read.Malformed -> SessionRead.Refused(read.reason)
        }
    }

    /** The bytes of [message], to be cut into frames by a [FrameWriter]. */
    fun write(
        message: SessionMessage,
        naming: BundleNaming,
    ): MessageBytes = when (message) {
        is SessionMessage.Hello -> MessageBytes(
            SessionTypes.HELLO,
            map(
                HELLO_TRANSPORT to CborList(message.transports.distinct().map(::CborUInt)),
                HELLO_FORMATS to CborList(message.formats.distinct().map(::CborUInt)),
                HELLO_DIGEST to message.digest.cbor(),
                HELLO_PROFILES to message.profiles?.let { ids -> CborList(ids.map { CborUInt(it.toULong()) }) },
            ),
        )

        is SessionMessage.EndsPart -> MessageBytes(
            SessionTypes.ENDS,
            map(
                ENDS_STATEMENTS to message.ends.statementRows(),
                ENDS_CHAINS to message.ends.chainRows(),
                ENDS_MORE to CborBool(true).takeIf { message.more },
            ),
        )

        is SessionMessage.BundlePart -> MessageBytes(
            SessionTypes.BUNDLE,
            map(*message.bundle.toFields(naming).toTypedArray(), BUNDLE_MORE to CborBool(true).takeIf { message.more }),
        )

        is SessionMessage.BlobAsk -> MessageBytes(
            SessionTypes.BLOB_ASK,
            map(
                ASK_BLOB to message.blob.cbor(),
                ASK_TRANSFER to message.transfer.cbor(),
                ASK_FROM to CborUInt(message.from),
                ASK_LENGTH to CborUInt(message.length),
            ),
        )

        is SessionMessage.BlobData -> MessageBytes(
            SessionTypes.BLOB_DATA,
            map(
                DATA_TRANSFER to message.transfer.cbor(),
                DATA_FROM to CborUInt(message.from),
                DATA_BYTES to message.bytes.cbor(),
            ),
        )

        is SessionMessage.BlobNone -> MessageBytes(
            SessionTypes.BLOB_NONE,
            map(NONE_TRANSFER to message.transfer.cbor()),
        )

        is SessionMessage.Bye -> MessageBytes(SessionTypes.BYE, map(BYE_WHY to CborUInt(message.why)))
    }

    // An unusable odd key has no effect on Hello validity. Unknown well-formed IDs are retained.
    private fun profiles(value: CborItem?): List<Int>? {
        val items = (value as? CborList)?.items ?: return null
        if (items.size !in 1..SessionProfiles.MAX_PROFILES) return null
        return items.map { item ->
            val id = (item as? CborUInt)?.value ?: return null
            if (id > SessionProfiles.MAX_ID.toULong()) return null
            id.toInt()
        }.takeIf(SessionProfiles::valid)
    }

    private fun map(vararg fields: Pair<Int, CborItem?>): ByteArray = encodeCbor(cborMap(*fields))

    /** How one type is read: its name in a reason, its keys, and the message from its fields. */
    private class Layout(
        val name: String,
        val known: Set<Int>,
        val read: (Findings, Fields, BundleNaming) -> SessionMessage?,
    )

    private val LAYOUTS: Map<Int, Layout> = mapOf(
        SessionTypes.HELLO to Layout(
            name = "Hello",
            known = setOf(HELLO_TRANSPORT, HELLO_FORMATS, HELLO_DIGEST, HELLO_PROFILES),
        ) { findings, fields, _ ->
            SessionMessage.Hello(
                transports = findings.versions(fields, HELLO_TRANSPORT, "Hello: transport") ?: return@Layout null,
                formats = findings.versions(fields, HELLO_FORMATS, "Hello: formats") ?: return@Layout null,
                digest = fields.publicBytes(HELLO_DIGEST, DIGEST_SIZE) ?: return@Layout null,
                profiles = profiles(fields.optionalItem(HELLO_PROFILES)),
            )
        },
        SessionTypes.ENDS to Layout("Ends", setOf(ENDS_STATEMENTS, ENDS_CHAINS, ENDS_MORE)) { findings, fields, _ ->
            SessionMessage.EndsPart(
                ends = findings.readEnds(fields, "Ends") ?: return@Layout null,
                more = findings.more(fields, ENDS_MORE, "Ends") ?: return@Layout null,
            )
        },
        SessionTypes.BUNDLE to Layout("Bundle", BUNDLE_FIELDS + BUNDLE_MORE) { findings, fields, naming ->
            SessionMessage.BundlePart(
                bundle = findings.readBundle(fields, "Bundle", naming) ?: return@Layout null,
                more = findings.more(fields, BUNDLE_MORE, "Bundle") ?: return@Layout null,
            )
        },
        SessionTypes.BLOB_ASK to Layout(
            name = "Blob ask",
            known = setOf(ASK_BLOB, ASK_TRANSFER, ASK_FROM, ASK_LENGTH),
        ) { _, fields, _ ->
            SessionMessage.BlobAsk(
                blob = fields.id(ASK_BLOB) ?: return@Layout null,
                transfer = fields.publicBytes(ASK_TRANSFER, TRANSFER_SIZE) ?: return@Layout null,
                from = fields.uint(ASK_FROM) ?: return@Layout null,
                length = fields.uint(ASK_LENGTH) ?: return@Layout null,
            )
        },
        SessionTypes.BLOB_DATA to Layout("Blob data", setOf(DATA_TRANSFER, DATA_FROM, DATA_BYTES)) { _, fields, _ ->
            SessionMessage.BlobData(
                transfer = fields.publicBytes(DATA_TRANSFER, TRANSFER_SIZE) ?: return@Layout null,
                from = fields.uint(DATA_FROM) ?: return@Layout null,
                bytes = fields.bytes(DATA_BYTES)?.let(::PublicBytes) ?: return@Layout null,
            )
        },
        SessionTypes.BLOB_NONE to Layout("Blob none", setOf(NONE_TRANSFER)) { _, fields, _ ->
            SessionMessage.BlobNone(fields.publicBytes(NONE_TRANSFER, TRANSFER_SIZE) ?: return@Layout null)
        },
        SessionTypes.BYE to Layout("Bye", setOf(BYE_WHY)) { _, fields, _ ->
            SessionMessage.Bye(fields.uint(BYE_WHY) ?: return@Layout null)
        },
    )
}

/** A list of versions, each once: a version met again is skipped. Absent is empty. */
private fun Findings.versions(
    fields: Fields,
    key: Int,
    name: String,
): List<ULong>? = fields.list(key).map { uint(it, name) ?: return null }.distinct()

/** `more`: `true`, or left out on the last part. `false` is malformed: it is left out instead. */
private fun Findings.more(
    fields: Fields,
    key: Int,
    name: String,
): Boolean? = when (fields.optionalBool(key)) {
    null -> false
    true -> true
    false -> malformed("$name: more is false, which is left out instead")
}
