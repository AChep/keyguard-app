package com.artemchep.keyguard.feature.nativeaccount.codec

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Cutting a message into frames, and joining them, with every refusal. */
class FramesTest {
    private fun message(
        size: Int,
        seed: Int = 1,
    ) = ByteArray(size) { (it * seed + 3).toByte() }

    private fun frame(
        type: Int,
        flags: Int,
        number: Long,
        bytes: ByteArray,
    ): ByteArray = byteArrayOf(type.toByte(), flags.toByte()) +
        ByteArray(4) { (number shr (8 * (3 - it))).toByte() } + bytes

    private fun FrameJoiner.acceptAll(frames: List<ByteArray>): List<Joined> = frames.map(::accept)

    @Test
    fun `a message is padded cut into frames of at most 32768 bytes and joined back`() {
        val writer = FrameWriter()
        val joiner = FrameJoiner()
        listOf(0, 1, 28, 29, 252, 253, 32_762, 100_000, MESSAGE_BYTES_LIMIT).forEachIndexed { index, size ->
            val bytes = message(size, index + 1)
            val frames = writer.frames(MessageBytes(SessionTypes.BUNDLE, bytes))
            assertTrue(frames.all { it.size <= FRAME_LIMIT }, "$size")
            assertEquals(messagePaddedSize(size), frames.sumOf { it.size - FRAME_HEADER_SIZE }, "$size")
            val flags = frames.map { it[1].toInt() }
            assertEquals(List(frames.size - 1) { 2 } + 1, flags, "the flags of $size")
            assertTrue(frames.all { it.copyOfRange(2, 6).contentEquals(byteArrayOf(0, 0, 0, (index + 1).toByte())) })
            val joined = joiner.acceptAll(frames)
            joined.dropLast(1).forEach { assertEquals(Joined.More, it) }
            val whole = assertIs<Joined.Message>(joined.last()).messages.single()
            assertEquals(SessionTypes.BUNDLE, whole.type)
            assertContentEquals(bytes, whole.bytes)
        }
    }

    @Test
    fun `the padding of a message has a floor of 32 and steps of 32 to 256`() {
        val lengths = listOf(0, 28, 29, 252, 253, MESSAGE_BYTES_LIMIT)
        assertEquals(listOf(32, 32, 64, 256, 320, 1_048_576), lengths.map(::messagePaddedSize))
    }

    @Test
    fun `frames of messages interleaved join into each handed on in the order of their numbers`() {
        val writer = FrameWriter()
        val one = writer.frames(MessageBytes(SessionTypes.BUNDLE, message(70_000)))
        val two = writer.frames(MessageBytes(SessionTypes.ENDS, message(40_000, 2)))
        val three = writer.frames(MessageBytes(SessionTypes.BYE, message(3, 3)))
        val order = listOf(one[0], two[0], one[1], three[0], two[1], one[2])
        val joined = FrameJoiner().acceptAll(order)
        // Three and two end before one: nothing is handed on until one is whole, and then all three.
        joined.dropLast(1).forEach { assertEquals(Joined.More, it) }
        val messages = assertIs<Joined.Message>(joined.last()).messages
        assertEquals(listOf(SessionTypes.BUNDLE, SessionTypes.ENDS, SessionTypes.BYE), messages.map { it.type })
        assertContentEquals(message(70_000), messages[0].bytes)
        assertContentEquals(message(40_000, 2), messages[1].bytes)
        assertContentEquals(message(3, 3), messages[2].bytes)
    }

    @Test
    fun `the joiner says it holds something while a message is in part or whole behind an earlier one`() {
        val writer = FrameWriter()
        val one = writer.frames(MessageBytes(SessionTypes.BUNDLE, message(70_000)))
        val two = writer.frames(MessageBytes(SessionTypes.BYE, message(3, 3)))
        val joiner = FrameJoiner()
        assertFalse(joiner.isHolding)
        assertEquals(Joined.More, joiner.accept(one[0]))
        assertTrue(joiner.isHolding, "A part of a message.")
        assertEquals(Joined.More, joiner.accept(two[0]))
        assertTrue(joiner.isHolding)
        assertEquals(Joined.More, joiner.accept(one[1]))
        assertTrue(joiner.isHolding, "A whole message behind one in part.")
        assertEquals(2, assertIs<Joined.Message>(joiner.accept(one[2])).messages.size)
        assertFalse(joiner.isHolding)
    }

    @Test
    fun `a message kept for an earlier one counts as under way`() {
        val padded = padMessage(message(100))
        val joiner = FrameJoiner()
        assertEquals(Joined.More, joiner.accept(frame(3, 2, 1, padded.copyOf(64))))
        // Messages 2 to 4 are whole, and kept until message 1 is.
        (2L..4L).forEach { assertEquals(Joined.More, joiner.accept(frame(3, 1, it, padMessage(message(1))))) }
        assertIs<Joined.Refused>(joiner.accept(frame(3, 1, 5, padMessage(message(1)))))
    }

    @Test
    fun `four messages may be under way and a fifth is refused`() {
        val padded = padMessage(message(100))
        val joiner = FrameJoiner()
        (1L..4L).forEach { assertEquals(Joined.More, joiner.accept(frame(3, 2, it, padded.copyOf(64)))) }
        assertIs<Joined.Refused>(joiner.accept(frame(3, 2, 5, padded.copyOf(64))))
        // A message of one frame that is next is never under way.
        val other = FrameJoiner()
        assertIs<Joined.Message>(other.accept(frame(3, 1, 1, padMessage(message(1)))))
        (2L..5L).forEach { assertEquals(Joined.More, other.accept(frame(3, 2, it, padded.copyOf(64)))) }
        assertIs<Joined.Refused>(other.accept(frame(3, 2, 6, padded.copyOf(64))))
    }

    @Test
    fun `a frame out of turn is refused`() {
        val padded = padMessage(message(5))
        val cases = mapOf(
            "the first message numbered 0" to listOf(frame(1, 1, 0, padded)),
            "the first message numbered 2" to listOf(frame(1, 1, 2, padded)),
            "a number met again" to listOf(frame(1, 1, 1, padded), frame(1, 1, 1, padded)),
            "a number skipped" to listOf(frame(1, 1, 1, padded), frame(1, 1, 3, padded)),
            "a message that changes its type" to
                listOf(frame(3, 2, 1, padded.copyOf(8)), frame(4, 1, 1, padded.copyOfRange(8, 32))),
        )
        cases.forEach { (why, frames) ->
            val answers = FrameJoiner().acceptAll(frames)
            assertIs<Joined.Refused>(answers.last(), why)
            answers.dropLast(1).forEach { assertTrue(it !is Joined.Refused, why) }
        }
    }

    @Test
    fun `a message above 1 MiB as padded is refused as soon as its frames pass it`() {
        val joiner = FrameJoiner()
        val full = ByteArray(FRAME_LIMIT - FRAME_HEADER_SIZE)
        var answer: Joined = Joined.More
        var count = 0
        while (answer == Joined.More) {
            answer = joiner.accept(frame(3, 2, 1, full))
            count++
        }
        assertIs<Joined.Refused>(answer)
        assertEquals(MESSAGE_LIMIT / full.size + 1, count)
    }

    @Test
    fun `padding that is not as it must be is refused`() {
        val padded = padMessage(message(5))
        val nonZero = padded.copyOf().also { it[it.lastIndex] = 1 }
        val longer = padded + ByteArray(32)
        val shorter = padded.copyOf(16)
        val wrongLength = padded.copyOf().also { it[3] = 40 }
        listOf(nonZero, longer, shorter, wrongLength).forEach {
            assertIs<Joined.Refused>(FrameJoiner().accept(frame(1, 1, 1, it)))
        }
    }

    @Test
    fun `a frame that breaks the framing is refused and so is everything after it`() {
        val padded = padMessage(message(5))
        val cases = mapOf(
            "shorter than its header" to byteArrayOf(1, 1, 0, 0, 0),
            "longer than 32,768 bytes" to frame(1, 2, 1, ByteArray(FRAME_LIMIT - FRAME_HEADER_SIZE + 1)),
            "flags 0" to frame(1, 0, 1, padded),
            "flags 3" to frame(1, 3, 1, padded),
            "not the last, and empty" to frame(1, 2, 1, ByteArray(0)),
        )
        cases.forEach { (why, bytes) ->
            val joiner = FrameJoiner()
            assertIs<Joined.Refused>(joiner.accept(bytes), why)
            assertIs<Joined.Refused>(joiner.accept(frame(1, 1, 1, padded)), "after $why")
        }
    }
}
