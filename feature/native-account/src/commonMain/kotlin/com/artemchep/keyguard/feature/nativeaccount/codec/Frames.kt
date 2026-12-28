package com.artemchep.keyguard.feature.nativeaccount.codec

// A message is padded, then cut into frames of at most 32,768
// bytes, each `type (1 byte) ‖ flags (1 byte) ‖ message number (4 bytes) ‖ bytes`, one to a
// transport message. The flags are 1 on the last frame of a message and 2 on every other. A
// message is at most 1 MiB as padded, and a device has at most four of them under way. A
// pairing uses the same frames, with types of its own.

/** The largest frame, its header included. */
const val FRAME_LIMIT: Int = 32_768

/** A frame's header: type, flags and the message number. */
const val FRAME_HEADER_SIZE: Int = 6

/** The largest message, as padded. */
const val MESSAGE_LIMIT: Int = 1_048_576

/** The largest message before padding: 1 MiB is a padded size, and the padding adds four bytes. */
const val MESSAGE_BYTES_LIMIT: Int = MESSAGE_LIMIT - 4

/** The most messages of one stream under way at once: some of their frames arrived, not the last. */
const val MESSAGES_UNDER_WAY: Int = 4

/** The number of the first message of a stream. */
const val FIRST_MESSAGE_NUMBER: Long = 1L

/** The highest message number: four bytes, unsigned. */
private const val LAST_MESSAGE_NUMBER: Long = 0xFFFF_FFFFL

private const val FLAG_LAST = 1
private const val FLAG_MORE = 2
private const val TYPE_LIMIT = 0xff
private const val BYTE_MASK = 0xff
private const val BITS_PER_BYTE = 8
private const val NUMBER_SIZE = 4
private const val NUMBER_AT = 2

/**
 * A whole message of a session or a pairing: its frame [type] and its [bytes], without the
 * padding. The bytes are the caller's, and are not copied.
 */
class MessageBytes(
    val type: Int,
    val bytes: ByteArray,
) {
    init {
        require(type in 0..TYPE_LIMIT) { "A frame's type is one byte." }
    }

    override fun toString(): String = "MessageBytes(type=$type, ${bytes.size} bytes)"
}

/**
 * Cuts the messages of one stream into frames. It numbers them from
 * [FIRST_MESSAGE_NUMBER], one more for each message, which is what [FrameJoiner] expects: the
 * caller keeps one writer for each stream it sends on.
 */
class FrameWriter {
    private var next = FIRST_MESSAGE_NUMBER

    /**
     * The frames of [message], in order: the message padded, then cut into frames of
     * [FRAME_LIMIT] bytes, the last one shorter. A message above [MESSAGE_BYTES_LIMIT] bytes is
     * the caller's error.
     */
    fun frames(message: MessageBytes): List<ByteArray> {
        require(message.bytes.size <= MESSAGE_BYTES_LIMIT) { "A message is at most $MESSAGE_LIMIT bytes as padded." }
        check(next <= LAST_MESSAGE_NUMBER) { "The stream has no message number left." }
        val number = next++
        val padded = padMessage(message.bytes)
        val room = FRAME_LIMIT - FRAME_HEADER_SIZE
        return (padded.indices step room).map { start ->
            val end = minOf(start + room, padded.size)
            val frame = ByteArray(FRAME_HEADER_SIZE + end - start)
            frame[0] = message.type.toByte()
            frame[1] = (if (end == padded.size) FLAG_LAST else FLAG_MORE).toByte()
            for (index in 0 until NUMBER_SIZE) {
                frame[NUMBER_AT + index] = (number shr (BITS_PER_BYTE * (NUMBER_SIZE - 1 - index))).toByte()
            }
            padded.copyInto(frame, FRAME_HEADER_SIZE, start, end)
            frame
        }
    }
}

/** What [FrameJoiner.accept] gives for one frame. */
sealed interface Joined {
    /** The frame is kept; its message is not whole yet. */
    data object More : Joined

    /**
     * The frame was the last of a message, and [messages] are whole and unpadded, in the order
     * of their numbers: that message, where every one before it is whole, and each later one
     * that waited for it. Never empty.
     */
    class Message(val messages: List<MessageBytes>) : Joined {
        init {
            require(messages.isNotEmpty()) { "A frame that ends a message hands on at least one." }
        }
    }

    /**
     * The stream breaks the framing, and ends: every later frame is refused too. [reason] is
     * for the log and holds nothing of the bytes.
     */
    data class Refused(val reason: String) : Joined
}

/**
 * Joins the frames of one stream into messages. The caller keeps one for
 * each stream it reads, and hands it every frame in the order they came.
 *
 * Messages are handed on in the order of their numbers: one whose last frame came before an
 * earlier message is whole is kept until every message before it is whole (the parts of a
 * bundle are judged once it is whole, its `removals` first). A message kept so counts as one
 * under way.
 *
 * It refuses, and from then on refuses everything:
 * - a frame shorter than its header, longer than [FRAME_LIMIT], or with flags other than 1
 *   and 2; a frame that is not a message's last and carries no bytes;
 * - a frame out of turn: one that starts a message whose number is not one more than the
 *   number of the last message started (the first is [FIRST_MESSAGE_NUMBER]), or a frame of a
 *   message under way with another type;
 * - a message above [MESSAGE_LIMIT] bytes as padded, as soon as its frames pass it;
 * - a fifth message under way, or kept for an earlier one;
 * - a message whose padding is not as `pad` makes it: the size for its length, and zeros.
 *
 * Memory grows only with the bytes that arrived, and never past four messages of the limit.
 */
class FrameJoiner {
    private class Partial(val type: Int) {
        var buffer = ByteArray(0)
        var size = 0
    }

    private val underWay = LinkedHashMap<Long, Partial>()
    private val finished = HashMap<Long, MessageBytes>()
    private var lastStarted = FIRST_MESSAGE_NUMBER - 1
    private var nextOut = FIRST_MESSAGE_NUMBER
    private var refused: Joined.Refused? = null

    /**
     * `true` while it holds a part of a message, or a whole message that waits behind an earlier
     * one: the stream is in the middle of something, whatever the messages handed on say.
     */
    val isHolding: Boolean get() = underWay.isNotEmpty() || finished.isNotEmpty()

    /** Takes the next [frame] of the stream. */
    fun accept(frame: ByteArray): Joined {
        refused?.let { return it }
        val answer = join(frame)
        if (answer is Joined.Refused) {
            refused = answer
            underWay.values.forEach { it.buffer.fill(0) }
            underWay.clear()
            finished.values.forEach { it.bytes.fill(0) }
            finished.clear()
        }
        return answer
    }

    @Suppress("ReturnCount") // A frame that is refused, or not a message's last, stops here.
    private fun join(frame: ByteArray): Joined {
        val header = header(frame) ?: return Joined.Refused("a frame shorter than its header, or longer than the limit")
        val partial = underWay[header.number]
        val refusal = refusal(header, partial)
        if (refusal != null) return Joined.Refused(refusal)
        val type = header.type
        val number = header.number
        val last = header.last
        val target = partial ?: Partial(type).also {
            lastStarted = number
            underWay[number] = it
        }
        append(target, frame)
        if (!last) return Joined.More
        underWay.remove(number)
        val message = unpadMessage(target.buffer, target.size)
        target.buffer.fill(0)
        if (message == null) return Joined.Refused("a message whose padding is not as it must be")
        finished[number] = MessageBytes(type, message)
        val out = mutableListOf<MessageBytes>()
        while (true) {
            out += finished.remove(nextOut) ?: break
            nextOut += 1
        }
        return if (out.isEmpty()) Joined.More else Joined.Message(out)
    }

    /** The header of [frame], or null where it is shorter than its header or longer than [FRAME_LIMIT]. */
    private fun header(frame: ByteArray): Header? = if (frame.size < FRAME_HEADER_SIZE || frame.size > FRAME_LIMIT) {
        null
    } else {
        Header(
            type = frame[0].toInt() and BYTE_MASK,
            flags = frame[1].toInt() and BYTE_MASK,
            number = (0 until NUMBER_SIZE).fold(0L) { value, index ->
                (value shl BITS_PER_BYTE) or (frame[NUMBER_AT + index].toLong() and BYTE_MASK.toLong())
            },
            bytes = frame.size - FRAME_HEADER_SIZE,
        )
    }

    /** Why the frame of [header] cannot join its message, of which [partial] arrived; null where it can. */
    @Suppress("CyclomaticComplexMethod") // One refusal for each rule of the framing.
    private fun refusal(
        header: Header,
        partial: Partial?,
    ): String? = when {
        header.flags != FLAG_LAST && header.flags != FLAG_MORE -> "a frame whose flags are neither 1 nor 2"

        !header.last && header.bytes == 0 -> "a frame that is not the last of its message and carries no bytes"

        partial == null && header.number != lastStarted + 1 -> "a frame out of turn: it starts message ${header.number}"

        partial != null && partial.type != header.type -> "a frame out of turn: its message changed its type"

        partial == null && (!header.last || header.number != nextOut) &&
            underWay.size + finished.size >= MESSAGES_UNDER_WAY ->
            "more than $MESSAGES_UNDER_WAY messages under way"

        (partial?.size ?: 0).toLong() + header.bytes > MESSAGE_LIMIT -> "a message above $MESSAGE_LIMIT bytes"

        else -> null
    }

    private class Header(
        val type: Int,
        val flags: Int,
        val number: Long,
        val bytes: Int,
    ) {
        val last: Boolean get() = flags == FLAG_LAST
    }

    private fun append(
        target: Partial,
        frame: ByteArray,
    ) {
        val size = target.size + frame.size - FRAME_HEADER_SIZE
        if (size > target.buffer.size) {
            // Doubles, so that the copies cost as much as the bytes, and never past the limit.
            val grown = target.buffer.copyOf(maxOf(size, minOf(target.buffer.size * 2, MESSAGE_LIMIT)))
            target.buffer.fill(0)
            target.buffer = grown
        }
        frame.copyInto(target.buffer, target.size, FRAME_HEADER_SIZE, frame.size)
        target.size = size
    }
}
