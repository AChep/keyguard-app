package com.artemchep.keyguard.feature.nativeaccount.pair

import com.artemchep.keyguard.feature.nativeaccount.codec.CborBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.CborItem
import com.artemchep.keyguard.feature.nativeaccount.codec.CborList
import com.artemchep.keyguard.feature.nativeaccount.codec.CborUInt
import com.artemchep.keyguard.feature.nativeaccount.codec.Decoded
import com.artemchep.keyguard.feature.nativeaccount.codec.MESSAGE_BYTES_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.MESSAGE_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.MessageBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.OBJECT_LIMIT
import com.artemchep.keyguard.feature.nativeaccount.codec.PublicBytes
import com.artemchep.keyguard.feature.nativeaccount.codec.Read
import com.artemchep.keyguard.feature.nativeaccount.codec.decodeCbor
import com.artemchep.keyguard.feature.nativeaccount.codec.encodeCbor

// After the handshake, pairing uses session framing and padding with its own frame types.
// It sends no Hello.

/** The frame types of a pairing. */
object PairingTypes {
    /** `H("sas-commit", the shower's nonce)`, 32 bytes. */
    const val COMMIT: Int = 0x40

    /** The reader's nonce, 32 random bytes. */
    const val NONCE: Int = 0x41

    /** The shower's nonce, 32 random bytes. */
    const val REVEAL: Int = 0x42

    /** Nothing. */
    const val CONFIRM: Int = 0x43

    /** An encoded list of statements. */
    const val STATEMENTS: Int = 0x44

    /** An encoded list of recovery boxes. */
    const val BOXES: Int = 0x45

    /** An encoded list whose first element is the message's number. */
    const val FLOW: Int = 0x46
}

/** A nonce, or a commitment to one. */
private const val NONCE_SIZE = 32

/** A list's head, at its largest, and a byte string's. */
private const val HEAD = 5
private const val PAGE_TARGET = 128 * 1024 - Int.SIZE_BYTES
private const val PAGE_COUNT = 128

/** A message of a pairing. */
sealed interface PairingMessage {
    data class Commit(val commitment: PublicBytes) : PairingMessage

    data class Nonce(val nonce: PublicBytes) : PairingMessage

    data class Reveal(val nonce: PublicBytes) : PairingMessage

    data object Confirm : PairingMessage

    /** Statements, each as its bytes, of 1 to 262,144 bytes; never none. */
    data class Statements(val statements: List<PublicBytes>) : PairingMessage

    /** Recovery boxes, each as its bytes, of 1 to 262,144 bytes; never none. */
    data class Boxes(val boxes: List<PublicBytes>) : PairingMessage

    /**
     * A Flow message: [number], then the [items] of its places, each filled, with an empty
     * list where there is nothing. Each flow reads its own items, for example
     * [AddDeviceReader] and [AddDeviceShower] for flow 1.
     */
    data class Flow(
        val number: ULong,
        val items: List<CborItem>,
    ) : PairingMessage
}

/** What reading a message of a pairing gives. Reading never throws. */
sealed interface PairingRead {
    data class Ok(val message: PairingMessage) : PairingRead

    /** A type that is not a pairing's: the code's version fixes a pairing's bytes, so this ends it. */
    data class Unknown(val type: Int) : PairingRead

    /** A type of a pairing whose bytes are not its layout. */
    data object Refused : PairingRead

    /**
     * A Statements or Boxes message of the layout, one of whose objects is larger than an
     * object, 262,144 bytes: told apart from [Refused], so that a flow can
     * say it is too large.
     */
    data object TooLarge : PairingRead
}

/** Reads and writes the messages of a pairing. */
object PairingMessages {
    /** The message in [message], as the stream's `FrameJoiner` gave it. */
    fun read(message: MessageBytes): PairingRead {
        val bytes = message.bytes
        return when (message.type) {
            PairingTypes.COMMIT -> nonce(bytes) { PairingMessage.Commit(it) }

            PairingTypes.NONCE -> nonce(bytes) { PairingMessage.Nonce(it) }

            PairingTypes.REVEAL -> nonce(bytes) { PairingMessage.Reveal(it) }

            PairingTypes.CONFIRM -> if (bytes.isEmpty()) {
                PairingRead.Ok(PairingMessage.Confirm)
            } else {
                PairingRead.Refused
            }

            PairingTypes.STATEMENTS -> objects(bytes) { PairingMessage.Statements(it) }

            PairingTypes.BOXES -> objects(bytes) { PairingMessage.Boxes(it) }

            PairingTypes.FLOW -> flow(bytes)

            else -> PairingRead.Unknown(message.type)
        }
    }

    /** The bytes of [message], to be cut into frames by the stream's `FrameWriter`. */
    fun write(message: PairingMessage): MessageBytes = when (message) {
        is PairingMessage.Commit -> MessageBytes(PairingTypes.COMMIT, message.commitment.toByteArray())

        is PairingMessage.Nonce -> MessageBytes(PairingTypes.NONCE, message.nonce.toByteArray())

        is PairingMessage.Reveal -> MessageBytes(PairingTypes.REVEAL, message.nonce.toByteArray())

        PairingMessage.Confirm -> MessageBytes(PairingTypes.CONFIRM, ByteArray(0))

        is PairingMessage.Statements -> MessageBytes(PairingTypes.STATEMENTS, list(message.statements))

        is PairingMessage.Boxes -> MessageBytes(PairingTypes.BOXES, list(message.boxes))

        is PairingMessage.Flow -> MessageBytes(
            PairingTypes.FLOW,
            encodeCbor(CborList(listOf(CborUInt(message.number)) + message.items)),
        )
    }

    /**
     * [objects] in as many Statements messages as they need, each at most [MESSAGE_BYTES_LIMIT] bytes, in
     * order (each at most 1 MiB). One object is at most 256 KiB, so each
     * fits.
     */
    fun statements(objects: List<PublicBytes>): List<PairingMessage.Statements> =
        chunks(objects).map { PairingMessage.Statements(it) }

    /** [objects] in as many Boxes messages as they need, as [statements] does. */
    fun boxes(objects: List<PublicBytes>): List<PairingMessage.Boxes> = chunks(objects).map { PairingMessage.Boxes(it) }

    // A larger object travels alone under the original hard limit. Plan ranges before signing.
    private fun chunks(objects: List<PublicBytes>): List<List<PublicBytes>> {
        val out = mutableListOf<List<PublicBytes>>()
        var start = 0
        var used = HEAD
        for (index in objects.indices) {
            val size = HEAD + objects.lengthAt(index)
            require(HEAD + size <= MESSAGE_BYTES_LIMIT)
            if (index > start && (used + size > PAGE_TARGET || index - start >= PAGE_COUNT)) {
                out += objects.subList(start, index)
                start = index
                used = HEAD
            }
            used += size
        }
        if (start < objects.size) out += objects.subList(start, objects.size)
        return out
    }

    /** Keep only the range plan between writes. The stream encodes one message at a time. */
    internal fun sending(
        pages: List<PairingMessage>,
        last: PairingMessage.Flow,
    ): List<MessageBytes> {
        val final = write(last)
        return indexed(pages.size + 1) { i -> if (i < pages.size) write(pages[i]) else final }
    }

    private fun list(objects: List<PublicBytes>): ByteArray {
        require(objects.isNotEmpty()) { "A Statements or Boxes message holds at least one object." }
        return encodeCbor(CborList(objects.map { CborBytes(it.toByteArray()) }))
    }

    private inline fun nonce(
        bytes: ByteArray,
        make: (PublicBytes) -> PairingMessage,
    ): PairingRead = if (bytes.size == NONCE_SIZE) {
        PairingRead.Ok(make(PublicBytes(bytes)))
    } else {
        PairingRead.Refused
    }

    /**
     * A Statements or Boxes message: a list that is not empty, each a byte
     * string that is not empty, else refused; each of at most 262,144 bytes, else too large.
     */
    private inline fun objects(
        bytes: ByteArray,
        make: (List<PublicBytes>) -> PairingMessage,
    ): PairingRead {
        val items = ((decodeCbor(bytes, MESSAGE_LIMIT) as? Decoded.Item)?.item as? CborList)?.items
        val objects = items?.map { item -> (item as? CborBytes)?.value?.takeIf { it.isNotEmpty() } }
            ?.takeIf { it.isNotEmpty() && null !in it }
            ?.filterNotNull()
        return when {
            objects == null -> PairingRead.Refused
            objects.any { it.size > OBJECT_LIMIT } -> PairingRead.TooLarge
            else -> PairingRead.Ok(make(objects.map(::PublicBytes)))
        }
    }

    private fun flow(bytes: ByteArray): PairingRead {
        val items = ((decodeCbor(bytes, MESSAGE_LIMIT) as? Decoded.Item)?.item as? CborList)?.items
        val number = (items?.firstOrNull() as? CborUInt)?.value
        return if (items == null || number == null) {
            PairingRead.Refused
        } else {
            PairingRead.Ok(PairingMessage.Flow(number, items.drop(1)))
        }
    }
}

/**
 * One reader budget per kind. [PairingMessages.read] has already checked each object's size.
 * Check the whole batch against the remaining budget before reading it. Keep later formats
 * for the flow to judge at the numbered message, and the original bytes for installation.
 */
internal class PairingBatch<T>(
    private val bytesLimit: Int,
    private val countLimit: Int,
    private val storage: PairingStorage? = null,
    private val read: (ByteArray) -> Read<T>,
) {
    private var size = 0L
    private var count = 0
    private var sealed: List<PublicBytes>? = null
    private val memory = mutableListOf<PublicBytes>()
    private val decoded = mutableListOf<Read<T>>()

    internal val held: Int get() = decoded.size
    val bytes: List<PublicBytes> get() = sealed ?: (storage?.seal()?.view() ?: memory.toList()).also { sealed = it }
    val reads: List<Read<T>>
        get() {
            if (storage == null) return decoded
            val source = bytes
            return indexed(source.size) { read(source[it].toByteArray()) }
        }

    fun releaseReads() = decoded.clear()

    fun take(
        objects: List<PublicBytes>,
        fail: (PairingFailure) -> PairingStep,
    ): PairingStep {
        size += objects.sumOf { it.size.toLong() }
        if (size > bytesLimit || count + objects.size > countLimit) return fail(PairingFailure.TooLarge)
        val batch = objects.map { read(it.toByteArray()) }
        return if (batch.any { it is Read.Malformed }) {
            fail(PairingFailure.Malformed)
        } else {
            if (storage == null) {
                memory += objects
                decoded += batch
            } else {
                objects.forEach(storage::append)
            }
            count += objects.size
            PairingStep()
        }
    }

    fun clear() {
        memory.clear()
        decoded.clear()
        sealed = null
        count = 0
        size = 0L
    }
}
