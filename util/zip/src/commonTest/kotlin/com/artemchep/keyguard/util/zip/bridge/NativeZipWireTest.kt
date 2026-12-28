package com.artemchep.keyguard.util.zip.bridge

import com.artemchep.keyguard.util.zip.ZipException
import com.artemchep.keyguard.util.zip.ZipEncryptionRequiredException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * Golden wire vectors mirrored by the Rust `keyguard-zip-core` error tests;
 * changing any value is an ABI break.
 */
private object GoldenVectors {
    val BRIDGE_INVALID_ARGUMENT: Long = "8000000001030800".toULong(16).toLong()
    val BRIDGE_PANIC: Long = "8000000002030C00".toULong(16).toLong()
    val WRITE_PERMISSION_DENIED: Long = "800000000D010103".toULong(16).toLong()
    val FINISH_STORAGE_FULL: Long = "800000001C010505".toULong(16).toLong()
    val BRIDGE_WRONG_PASSWORD: Long = "8000000008030800".toULong(16).toLong()
    val BRIDGE_UNSUPPORTED_ENTRY: Long = "8000000009030A00".toULong(16).toLong()
    val BRIDGE_BUFFER_TOO_SMALL: Long = "800000000A030800".toULong(16).toLong()
    val BRIDGE_ENCRYPTION_REQUIRED: Long = "800000000B030800".toULong(16).toLong()
    val READER_OPEN_NOT_FOUND: Long = "8000000002010307".toULong(16).toLong()
    val READ_ARCHIVE: Long = "8000000007030809".toULong(16).toLong()
}

class NativeZipWireTest {
    @Test
    fun encryptionPolicyFailureRetainsItsTypeAcrossTheBridge() {
        assertEquals(11, NATIVE_ZIP_BRIDGE_CODE_ENCRYPTION_REQUIRED)
        assertIs<ZipEncryptionRequiredException>(
            nativeZipFailureException(GoldenVectors.BRIDGE_ENCRYPTION_REQUIRED),
        )
    }

    @Test
    fun operationCodesArePinned() {
        assertEquals(0, NATIVE_ZIP_OP_BRIDGE)
        assertEquals(1, NATIVE_ZIP_OP_OPEN)
        assertEquals(2, NATIVE_ZIP_OP_BEGIN_ENTRY)
        assertEquals(3, NATIVE_ZIP_OP_WRITE)
        assertEquals(4, NATIVE_ZIP_OP_END_ENTRY)
        assertEquals(5, NATIVE_ZIP_OP_FINISH)
        assertEquals(6, NATIVE_ZIP_OP_ABORT)
        assertEquals(7, NATIVE_ZIP_OP_READER_OPEN)
        assertEquals(8, NATIVE_ZIP_OP_NEXT_ENTRY)
        assertEquals(9, NATIVE_ZIP_OP_READ)
        assertEquals(10, NATIVE_ZIP_OP_CLOSE)
    }

    @Test
    fun endOfArchiveIsUnrepresentableAsAFailure() {
        assertEquals(-1L, NATIVE_ZIP_END_OF_ARCHIVE)
        assertFailsWith<ZipException> {
            decodeNativeZipFailure(NATIVE_ZIP_END_OF_ARCHIVE)
        }
    }

    @Test
    fun failureKindCodesArePinned() {
        assertEquals(0, NATIVE_ZIP_FAILURE_NONE)
        assertEquals(1, NATIVE_ZIP_FAILURE_PERMISSION_DENIED)
        assertEquals(2, NATIVE_ZIP_FAILURE_READ_ONLY_FILESYSTEM)
        assertEquals(3, NATIVE_ZIP_FAILURE_NOT_FOUND)
        assertEquals(4, NATIVE_ZIP_FAILURE_ALREADY_EXISTS)
        assertEquals(5, NATIVE_ZIP_FAILURE_STORAGE_FULL)
        assertEquals(6, NATIVE_ZIP_FAILURE_QUOTA_EXCEEDED)
        assertEquals(7, NATIVE_ZIP_FAILURE_RESOURCE_BUSY)
        assertEquals(8, NATIVE_ZIP_FAILURE_INVALID_INPUT)
        assertEquals(9, NATIVE_ZIP_FAILURE_INTERRUPTED)
        assertEquals(10, NATIVE_ZIP_FAILURE_UNSUPPORTED)
        assertEquals(11, NATIVE_ZIP_FAILURE_OTHER)
        assertEquals(12, NATIVE_ZIP_FAILURE_INTERNAL)
    }

    @Test
    fun errorDomainAndBridgeCodesArePinned() {
        assertEquals(0, NATIVE_ZIP_DOMAIN_NONE)
        assertEquals(1, NATIVE_ZIP_DOMAIN_POSIX_ERRNO)
        assertEquals(2, NATIVE_ZIP_DOMAIN_WIN32_LAST_ERROR)
        assertEquals(3, NATIVE_ZIP_DOMAIN_BRIDGE)
        assertEquals(1, NATIVE_ZIP_BRIDGE_CODE_INVALID_ARGUMENT)
        assertEquals(2, NATIVE_ZIP_BRIDGE_CODE_PANIC)
        assertEquals(3, NATIVE_ZIP_BRIDGE_CODE_INTERNAL)
        assertEquals(4, NATIVE_ZIP_BRIDGE_CODE_INVALID_HANDLE)
        assertEquals(5, NATIVE_ZIP_BRIDGE_CODE_INVALID_STATE)
        assertEquals(6, NATIVE_ZIP_BRIDGE_CODE_NAME_TOO_LONG)
        assertEquals(7, NATIVE_ZIP_BRIDGE_CODE_ARCHIVE)
        assertEquals(8, NATIVE_ZIP_BRIDGE_CODE_WRONG_PASSWORD)
        assertEquals(9, NATIVE_ZIP_BRIDGE_CODE_UNSUPPORTED_ENTRY)
        assertEquals(10, NATIVE_ZIP_BRIDGE_CODE_BUFFER_TOO_SMALL)
        assertEquals(4096, NATIVE_ZIP_MAX_ENTRY_NAME_BYTES)
        assertEquals(4096, NATIVE_ZIP_MAX_PATH_BYTES)
    }

    @Test
    fun bridgeFailureVectorsDecode() {
        assertEquals(
            NativeZipFailure(
                operation = NATIVE_ZIP_OP_BRIDGE,
                kind = NativeZipFailureKind.InvalidInput,
                domain = NATIVE_ZIP_DOMAIN_BRIDGE,
                rawCode = NATIVE_ZIP_BRIDGE_CODE_INVALID_ARGUMENT,
            ),
            decodeNativeZipFailure(GoldenVectors.BRIDGE_INVALID_ARGUMENT),
        )
        assertEquals(
            NativeZipFailure(
                operation = NATIVE_ZIP_OP_BRIDGE,
                kind = NativeZipFailureKind.Internal,
                domain = NATIVE_ZIP_DOMAIN_BRIDGE,
                rawCode = NATIVE_ZIP_BRIDGE_CODE_PANIC,
            ),
            decodeNativeZipFailure(GoldenVectors.BRIDGE_PANIC),
        )
    }

    @Test
    fun unknownKindsDecodeInsteadOfThrowing() {
        val packed = packNativeZipFailure(
            operation = NATIVE_ZIP_OP_ABORT,
            kind = 42,
            domain = NATIVE_ZIP_DOMAIN_NONE,
            rawCode = 0L,
        )
        assertEquals(
            NativeZipFailureKind.Unknown,
            decodeNativeZipFailure(packed).kind,
        )
    }

    @Test
    fun reservedBitsAreRejected() {
        val packed = GoldenVectors.BRIDGE_INVALID_ARGUMENT or (1L shl 56)
        assertFailsWith<ZipException> {
            decodeNativeZipFailure(packed)
        }
        val allReserved = GoldenVectors.BRIDGE_INVALID_ARGUMENT or (0x7fL shl 56)
        assertFailsWith<ZipException> {
            decodeNativeZipFailure(allReserved)
        }
    }

    @Test
    fun posixFailuresAreReportedWithTheirErrno() {
        assertEquals(
            "Native zip failed to write an entry: permission denied (errno 13)",
            nativeZipFailureException(GoldenVectors.WRITE_PERMISSION_DENIED).message,
        )
        assertEquals(
            "Native zip failed to finish the archive: no space left on the device (errno 28)",
            nativeZipFailureException(GoldenVectors.FINISH_STORAGE_FULL).message,
        )
        val phrases = mapOf(
            NATIVE_ZIP_FAILURE_QUOTA_EXCEEDED to "quota exceeded",
            NATIVE_ZIP_FAILURE_UNSUPPORTED to "unsupported operation",
        )
        for ((kind, phrase) in phrases) {
            val packed = packNativeZipFailure(
                operation = NATIVE_ZIP_OP_WRITE,
                kind = kind,
                domain = NATIVE_ZIP_DOMAIN_POSIX_ERRNO,
                rawCode = 45L,
            )
            assertEquals(
                "Native zip failed to write an entry: $phrase (errno 45)",
                nativeZipFailureException(packed).message,
            )
        }
    }

    @Test
    fun readerFailuresAreReportedByTheirCause() {
        assertEquals(
            "Native zip rejected the archive password",
            nativeZipFailureException(GoldenVectors.BRIDGE_WRONG_PASSWORD).message,
        )
        assertEquals(
            "Native zip cannot read an entry with an unsupported method",
            nativeZipFailureException(GoldenVectors.BRIDGE_UNSUPPORTED_ENTRY).message,
        )
        assertEquals(
            "Native zip rejected a buffer too small for an entry name",
            nativeZipFailureException(GoldenVectors.BRIDGE_BUFFER_TOO_SMALL).message,
        )
        assertEquals(
            "Native zip could not read the archive",
            nativeZipFailureException(GoldenVectors.READ_ARCHIVE).message,
        )
        assertEquals(
            "Native zip failed to open an archive for reading: not found (errno 2)",
            nativeZipFailureException(GoldenVectors.READER_OPEN_NOT_FOUND).message,
        )
    }
}

private fun packNativeZipFailure(
    operation: Int,
    kind: Int,
    domain: Int,
    rawCode: Long,
): Long = (1L shl 63) or
    (rawCode shl 24) or
    (domain.toLong() shl 16) or
    (kind.toLong() shl 8) or
    operation.toLong()
