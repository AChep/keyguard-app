package com.artemchep.keyguard.nativecrypto

import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class NativeCryptoStreamingTest {
    @Test
    fun rejectsCbcOutputSizeOverflow() {
        val largestOutput = Int.MAX_VALUE / 16 * 16
        assertEquals(largestOutput, NativeCryptoPrimitives.aesCbcEncryptedSize(largestOutput - 1))

        val failure = assertFailsWith<NativeCryptoException> {
            NativeCryptoPrimitives.aesCbcEncryptedSize(largestOutput)
        }

        assertEquals(NativeCryptoErrorCode.RESOURCE_LIMIT, failure.code)
    }

    @Test
    fun invalidChunkSizeLeavesSessionsUnopened() {
        val session = FakeSession()

        assertFailsWith<IllegalArgumentException> {
            collectNativeStream(ByteArray(1), chunkSize = 0, openSession = session::open)
        }
        assertFailsWith<IllegalArgumentException> {
            collectNativeStreamToExpectedSize(
                input = ByteArray(1),
                operation = "test.stream",
                destination = ByteArray(1),
                chunkSize = 0,
                openSession = session::open,
            )
        }

        assertEquals(0, session.openCalls)
    }

    @Test
    fun feedsArbitraryChunkBoundariesAndStagesOutput() {
        val returnedBuffers = mutableListOf<ByteArray>()
        val updateLengths = mutableListOf<Int>()
        val session = FakeSession(
            onUpdate = { data, offset, length ->
                updateLengths += length
                data.copyOfRange(offset, offset + length).also(returnedBuffers::add)
            },
            onFinish = {
                byteArrayOf(99).also(returnedBuffers::add)
            },
        )

        val actual = collectNativeStream(
            input = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7),
            chunkSize = 3,
            openSession = session::open,
        )

        assertContentEquals(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 99), actual)
        assertEquals(listOf(3, 3, 2), updateLengths)
        assertEquals(1, session.openCalls)
        assertEquals(1, session.finishCalls)
        assertEquals(1, session.closeCalls)
        assertTrue(returnedBuffers.all { buffer -> buffer.all { byte -> byte == 0.toByte() } })
    }

    @Test
    fun clearsTheChunkWhenStagingFails() {
        val chunk = byteArrayOf(1, 2, 3)
        val allocationFailure = Error("list growth failed")
        val outputs = object : MutableList<ByteArray> by mutableListOf<ByteArray>() {
            override fun add(element: ByteArray): Boolean = throw allocationFailure
        }

        val failure = assertFailsWith<Error> {
            stageOutput("test.stream", chunk, outputs, previousTotal = 0L)
        }

        assertSame(allocationFailure, failure)
        assertContentEquals(ByteArray(chunk.size), chunk)
    }

    @Test
    fun clearsStagedOutputWhenAuthenticationFinalizationFails() {
        val returnedBuffers = mutableListOf<ByteArray>()
        val session = FakeSession(
            onUpdate = { _, _, _ ->
                byteArrayOf(7, 8, 9).also(returnedBuffers::add)
            },
            onFinish = {
                throw NativeCryptoException(
                    operation = "stream.finish",
                    code = NativeCryptoErrorCode.AUTHENTICATION_FAILED,
                )
            },
        )

        val exception = assertFailsWith<NativeCryptoException> {
            collectNativeStream(ByteArray(4), chunkSize = 2) { session }
        }

        assertEquals(NativeCryptoErrorCode.AUTHENTICATION_FAILED, exception.code)
        assertEquals(1, session.finishCalls)
        assertEquals(1, session.closeCalls)
        assertTrue(returnedBuffers.all { buffer -> buffer.all { byte -> byte == 0.toByte() } })
    }

    @Test
    fun preservesPrimaryFailureWhenCleanupAlsoFails() {
        val session = FakeSession(
            onUpdate = { _, _, _ ->
                throw NativeCryptoException(
                    operation = "stream.update",
                    code = NativeCryptoErrorCode.INTERNAL,
                )
            },
            onClose = {
                throw NativeCryptoException(
                    operation = "stream.close",
                    code = NativeCryptoErrorCode.INVALID_SESSION,
                )
            },
        )

        val exception = assertFailsWith<NativeCryptoException> {
            collectNativeStream(ByteArray(1)) { session }
        }

        assertEquals(NativeCryptoErrorCode.INTERNAL, exception.code)
        assertEquals(1, exception.suppressedExceptions.size)
        assertEquals(
            NativeCryptoErrorCode.INVALID_SESSION,
            (exception.suppressedExceptions.single() as NativeCryptoException).code,
        )
    }

    @Test
    fun propagatesCleanupFailureAfterSuccessfulCollection() {
        val returnedBuffers = mutableListOf<ByteArray>()
        val closeFailure = NativeCryptoException(
            operation = "stream.close",
            code = NativeCryptoErrorCode.INVALID_SESSION,
        )
        val session = FakeSession(
            onUpdate = { _, _, _ ->
                byteArrayOf(7, 8, 9).also(returnedBuffers::add)
            },
            onClose = { throw closeFailure },
        )

        val actual = assertFailsWith<NativeCryptoException> {
            collectNativeStream(ByteArray(1)) { session }
        }

        assertSame(closeFailure, actual)
        assertEquals(1, session.finishCalls)
        assertEquals(1, session.closeCalls)
        assertTrue(returnedBuffers.all { buffer -> buffer.all { byte -> byte == 0.toByte() } })
    }

    @Test
    fun cancellationClosesSessionWithoutFinalizing() {
        val cancellation = CancellationException("cancelled")
        val session = FakeSession(
            onUpdate = { _, _, _ -> throw cancellation },
        )

        val actual = assertFailsWith<CancellationException> {
            collectNativeStream(ByteArray(1)) { session }
        }

        assertSame(cancellation, actual)
        assertEquals(0, session.finishCalls)
        assertEquals(1, session.closeCalls)
    }

    @Test
    fun collectsKnownSizeWithoutRetainingNativeChunks() {
        val returnedBuffers = mutableListOf<ByteArray>()
        val session = FakeSession(
            onUpdate = { data, offset, length ->
                data.copyOfRange(offset, offset + length).also(returnedBuffers::add)
            },
            onFinish = {
                byteArrayOf(9, 9).also(returnedBuffers::add)
            },
        )

        val actual = collectNativeStreamToExpectedSize(
            input = byteArrayOf(1, 2, 3, 4),
            operation = "test.stream",
            destination = ByteArray(6),
            chunkSize = 3,
            openSession = session::open,
        )

        assertContentEquals(byteArrayOf(1, 2, 3, 4, 9, 9), actual)
        assertEquals(1, session.openCalls)
        assertEquals(1, session.finishCalls)
        assertEquals(1, session.closeCalls)
        assertTrue(returnedBuffers.all { buffer -> buffer.all { byte -> byte == 0.toByte() } })
    }

    @Test
    fun cancellationClearsPartialFixedSizeOutputAndPreservesCloseFailure() {
        val destination = ByteArray(4)
        val chunk = byteArrayOf(1, 2)
        val cancellation = CancellationException("cancelled")
        val closeFailure = IllegalStateException("close failed")
        val session = FakeSession(
            onUpdate = { _, _, _ -> chunk },
            onFinish = { throw cancellation },
            onClose = { throw closeFailure },
        )

        val failure = assertFailsWith<CancellationException> {
            collectNativeStreamToExpectedSize(
                input = ByteArray(2),
                operation = "test.stream",
                destination = destination,
                openSession = session::open,
            )
        }

        assertSame(cancellation, failure)
        assertSame(closeFailure, failure.suppressedExceptions.single())
        assertEquals(1, session.closeCalls)
        assertContentEquals(ByteArray(chunk.size), chunk)
        assertContentEquals(ByteArray(destination.size), destination)
    }

    @Test
    fun rejectsAndClearsUnexpectedFixedSizeOutputs() {
        val oneShotOutput = byteArrayOf(1, 2, 3)
        val oneShotFailure = assertFailsWith<NativeCryptoException> {
            oneShotOutput.requireNativeCryptoOutputSize(
                operation = "test.one_shot",
                expectedSize = 4,
            )
        }
        assertEquals("test.one_shot", oneShotFailure.operation)
        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, oneShotFailure.code)
        assertTrue(oneShotOutput.all { byte -> byte == 0.toByte() })

        val finalOutput = byteArrayOf(4, 5, 6)
        val delegate = FakeSession(onFinish = { finalOutput })
        val session = ExpectedFinalOutputSizeSession(
            operation = "test.stream_finish",
            expectedSize = 4,
            openSession = delegate::open,
        )
        assertEquals(1, delegate.openCalls)
        val streamFailure = assertFailsWith<NativeCryptoException> { session.use { it.finish() } }
        assertEquals("test.stream_finish", streamFailure.operation)
        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, streamFailure.code)
        assertEquals(1, delegate.finishCalls)
        assertEquals(1, delegate.closeCalls)
        assertTrue(finalOutput.all { byte -> byte == 0.toByte() })
    }

    @Test
    fun rejectsAndClearsMalformedCbcOutputShapes() {
        val encryptedOutput = ByteArray(16) { 1 }
        val encryptionFailure = assertFailsWith<NativeCryptoException> {
            encryptedOutput.requireNativeCryptoCbcOutputShape(
                operation = "test.cbc.encrypt",
                direction = CipherDirectionProto.ENCRYPT,
                inputSize = 16,
                blockSize = 16,
            )
        }
        assertEquals("test.cbc.encrypt", encryptionFailure.operation)
        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, encryptionFailure.code)
        assertTrue(encryptedOutput.all { byte -> byte == 0.toByte() })

        val decryptedOutput = ByteArray(16) { 2 }
        val decryptionFailure = assertFailsWith<NativeCryptoException> {
            decryptedOutput.requireNativeCryptoCbcOutputShape(
                operation = "test.cbc.decrypt",
                direction = CipherDirectionProto.DECRYPT,
                inputSize = 16,
                blockSize = 16,
            )
        }
        assertEquals("test.cbc.decrypt", decryptionFailure.operation)
        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, decryptionFailure.code)
        assertTrue(decryptedOutput.all { byte -> byte == 0.toByte() })
    }

    private class FakeSession(
        private val onUpdate: (ByteArray, Int, Int) -> ByteArray = { _, _, _ -> ByteArray(0) },
        private val onFinish: () -> ByteArray = { ByteArray(0) },
        private val onClose: () -> Unit = {},
    ) : NativeCryptoSession {
        var openCalls: Int = 0
        var finishCalls: Int = 0
        var closeCalls: Int = 0

        fun open(): NativeCryptoSession {
            openCalls += 1
            return this
        }

        override fun update(
            data: ByteArray,
            offset: Int,
            length: Int,
        ): ByteArray = onUpdate(data, offset, length)

        override fun finish(): ByteArray {
            finishCalls += 1
            return onFinish()
        }

        override fun close() {
            closeCalls += 1
            onClose()
        }
    }
}
