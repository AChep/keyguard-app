@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.artemchep.keyguard.nativecrypto

import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val allNativeCryptoCapabilitiesMask: Long = NativeCryptoCapability.entries
    .fold(0L) { mask, capability -> mask or capability.bit }

class NativeCryptoClientTest {
    @Test
    fun protocolV3RejectsOlderResponses() {
        assertEquals(3, NativeCrypto.PROTOCOL_VERSION)
        for (protocolVersion in listOf(1, 2)) {
            val bridge = FakeBridge(callResponse = response(protocolVersion = protocolVersion))

            val exception = assertFailsWith<NativeCryptoException> {
                NativeCryptoClient(bridge).call("digest", digestOperation())
            }

            assertEquals(NativeCryptoErrorCode.UNSUPPORTED_PROTOCOL, exception.code)
            assertEquals("digest", exception.operation)
        }
    }

    @Test
    fun rejectsAbiMismatch() {
        val bridge = FakeBridge(abiVersion = NativeCrypto.EXPECTED_ABI_VERSION + 1)
        val exception = assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(bridge).ensureReady()
        }

        assertEquals(NativeCryptoErrorCode.ABI_MISMATCH, exception.code)
        assertEquals("bootstrap.abi", exception.operation)
    }

    @Test
    fun rejectsMissingCapabilities() {
        // The client does without the direct digest only.
        val required = NativeCryptoCapability.entries - NativeCryptoCapability.SHA256_PREFIXED_FAST_PATH
        val masks = listOf(0L) + required.map { missing -> allNativeCryptoCapabilitiesMask and missing.bit.inv() }
        masks.forEach { capabilities ->
            val bridge = FakeBridge(capabilities = capabilities)
            val exception = assertFailsWith<NativeCryptoException>("capabilities ${capabilities.toString(16)}") {
                NativeCryptoClient(bridge).ensureReady()
            }

            assertEquals(NativeCryptoErrorCode.MISSING_CAPABILITY, exception.code)
            assertEquals("bootstrap.capabilities", exception.operation)
        }
    }

    @Test
    fun rejectsLegacyMlDsa87LibraryBeforeDispatch() {
        // ABI 1, protocol 3, with all capabilities through bit 55.
        val bridge = FakeBridge(capabilities = 0xFF_FFFF_7FFF_FFFFL)
        val failure = assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(bridge).ensureReady()
        }
        assertEquals(NativeCryptoErrorCode.MISSING_CAPABILITY, failure.code)
        assertEquals("bootstrap.capabilities", failure.operation)
        assertNull(bridge.lastCallRequest)
    }

    @Test
    fun webProfileAcceptsOnlyItsDeclaredCapabilities() {
        val bridge = FakeBridge(
            capabilities = webCryptoCapabilitiesMask,
            requiredCapabilitiesMask = webCryptoCapabilitiesMask,
        )
        val client = NativeCryptoClient(bridge)
        client.ensureReady()
        assertEquals(
            NativeCryptoCapability.entries.filter { it.bit and webCryptoCapabilitiesMask != 0L }.toSet(),
            client.capabilities,
        )
        val missingDigest = FakeBridge(
            capabilities = webCryptoCapabilitiesMask and NativeCryptoCapability.DIGEST.bit.inv(),
            requiredCapabilitiesMask = webCryptoCapabilitiesMask,
        )
        val failure = assertFailsWith<NativeCryptoException> { NativeCryptoClient(missingDigest).ensureReady() }
        assertEquals(NativeCryptoErrorCode.MISSING_CAPABILITY, failure.code)
    }

    @Test
    fun ignoresUnknownFutureCapabilityBits() {
        val client = NativeCryptoClient(
            FakeBridge(capabilities = allNativeCryptoCapabilitiesMask or (1L shl 62)),
        )

        client.ensureReady()

        assertEquals(NativeCryptoCapability.entries.toSet(), client.capabilities)
    }

    @Test
    fun rejectsMalformedResponse() {
        val bridge = FakeBridge(callResponse = byteArrayOf(0x80.toByte()))
        val exception = assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(bridge).call("digest", digestOperation())
        }

        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, exception.code)
        assertEquals("digest", exception.operation)
    }

    @Test
    fun publicExceptionDoesNotRetainPlatformDiagnostics() {
        val sensitiveDiagnostic = "/private/secret/native/library/path"
        val bridge = FakeBridge(
            callFailure = NativeCryptoPlatformException(
                NativeCryptoErrorCode.LIBRARY_UNAVAILABLE,
                IllegalStateException(sensitiveDiagnostic),
            ),
        )

        val exception = assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(bridge).call("digest", digestOperation())
        }

        assertEquals(NativeCryptoErrorCode.LIBRARY_UNAVAILABLE, exception.code)
        assertEquals(
            "Native crypto failed: operation=digest, code=LIBRARY_UNAVAILABLE",
            exception.message,
        )
        assertNull(exception.cause)
        assertFalse(exception.toString().contains(sensitiveDiagnostic))
    }

    @Test
    fun clearsCallRequestAndResponseEnvelopesAfterSuccess() {
        val bridge = FakeBridge(
            callResponse = response(BytesResultProto(byteArrayOf(7, 8))),
        )

        val result = NativeCryptoClient(bridge).call("digest", digestOperation())

        assertContentEquals(byteArrayOf(7, 8), (result as BytesResultProto).value)
        assertTrue(assertNotNull(bridge.lastCallRequest).all { byte -> byte == 0.toByte() })
        assertTrue(assertNotNull(bridge.lastCallResponse).all { byte -> byte == 0.toByte() })
    }

    @Test
    fun clearsCallRequestEnvelopeAfterBridgeFailure() {
        val bridge = FakeBridge(callFailure = IllegalStateException("sensitive diagnostic"))

        assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(bridge).call("digest", digestOperation())
        }

        assertTrue(assertNotNull(bridge.lastCallRequest).all { byte -> byte == 0.toByte() })
    }

    @Test
    fun clearsDecodedByteResultAfterNativeError() {
        var discardedOutput: ByteArray? = null
        val bridge = FakeBridge(
            callResponse = response(
                result = BytesResultProto(byteArrayOf(7, 8, 9)),
                code = NativeErrorCodeProto.CRYPTO_FAILURE,
            ),
        )
        val client = NativeCryptoClient(
            bridge = bridge,
            onDiscardedOutputCleared = { output -> discardedOutput = output },
        )

        val exception = assertFailsWith<NativeCryptoException> {
            client.call("digest", digestOperation())
        }

        assertEquals(NativeCryptoErrorCode.CRYPTO_FAILURE, exception.code)
        assertContentEquals(ByteArray(3), discardedOutput)
        assertTrue(assertNotNull(bridge.lastCallResponse).all { byte -> byte == 0.toByte() })
    }

    @Test
    fun clearsByteResultReturnedForNonByteResultType() {
        var discardedOutput: ByteArray? = null
        val bridge = FakeBridge(
            callResponse = response(BytesResultProto(byteArrayOf(7, 8, 9))),
        )
        val client = NativeCryptoClient(
            bridge = bridge,
            onDiscardedOutputCleared = { output -> discardedOutput = output },
        )

        val exception = assertFailsWith<NativeCryptoException> {
            client.callInt32("ssh_private_key_rsa_bits", digestOperation())
        }

        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, exception.code)
        assertContentEquals(ByteArray(3), discardedOutput)
    }

    @Test
    fun decodesDirectRandomIntWithoutAProtobufEnvelope() {
        val bridge = FakeBridge(
            fastRandomInt = { exclusiveUpperBound ->
                assertEquals(0, exclusiveUpperBound)
                packNativeCryptoIntResult(0, Int.MIN_VALUE)
            },
        )

        assertEquals(Int.MIN_VALUE, NativeCryptoClient(bridge).randomInt(0))
    }

    @Test
    fun mapsDirectRandomIntErrorsAndRejectsOutOfRangeValues() {
        val failureBridge = FakeBridge(
            fastRandomInt = {
                packNativeCryptoIntResult(
                    NativeCryptoErrorCode.CRYPTO_FAILURE.wireValue!!,
                    0,
                )
            },
        )
        val failure = assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(failureBridge).randomInt(10)
        }
        assertEquals(NativeCryptoErrorCode.CRYPTO_FAILURE, failure.code)
        assertEquals("random_int", failure.operation)

        val malformedBridge = FakeBridge(
            fastRandomInt = { packNativeCryptoIntResult(0, 10) },
        )
        val malformed = assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(malformedBridge).randomInt(10)
        }
        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, malformed.code)
        assertEquals("random_int", malformed.operation)
    }

    @Test
    fun mapsFastErrorsAndMalformedLengthsAndClearsCallerOutputs() {
        val authenticationBridge = FakeBridge(
            fastDecrypt = { plaintext ->
                plaintext.fill(0x73.toByte())
                packNativeCryptoFastResult(
                    NativeCryptoErrorCode.AUTHENTICATION_FAILED.wireValue!!,
                    0,
                )
            },
        )
        val plaintext = ByteArray(16) { 0x44.toByte() }
        val authenticationFailure = assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(authenticationBridge).aesCbcPkcs7HmacSha256DecryptFast(
                encryptionKey = ByteArray(32),
                macKey = ByteArray(32),
                iv = ByteArray(16),
                ciphertext = ByteArray(16),
                expectedMac = ByteArray(32),
                plaintextOutput = plaintext,
            )
        }
        assertEquals(NativeCryptoErrorCode.AUTHENTICATION_FAILED, authenticationFailure.code)
        assertTrue(plaintext.all { byte -> byte == 0.toByte() })

        val malformedBridge = FakeBridge(
            fastEncrypt = { ciphertext, mac ->
                ciphertext.fill(0x31.toByte())
                mac.fill(0x52.toByte())
                packNativeCryptoFastResult(0, ciphertext.size + 1)
            },
        )
        val ciphertext = ByteArray(16) { 0x44.toByte() }
        val mac = ByteArray(32) { 0x55.toByte() }
        val malformed = assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(malformedBridge).aesCbcPkcs7HmacSha256EncryptFast(
                encryptionKey = ByteArray(32),
                macKey = ByteArray(32),
                iv = ByteArray(16),
                plaintext = ByteArray(0),
                ciphertextOutput = ciphertext,
                macOutput = mac,
            )
        }
        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, malformed.code)
        assertTrue(ciphertext.all { byte -> byte == 0.toByte() })
        assertTrue(mac.all { byte -> byte == 0.toByte() })
    }

    @Test
    fun prefixedSha256AnswersNullWhereUnsupportedAndClearsAMalformedDigest() {
        assertNull(NativeCryptoClient(FakeBridge()).sha256PrefixedFast(ByteArray(1), ByteArray(1)))

        val digest = NativeCryptoClient(
            FakeBridge(
                fastSha256Prefixed = { output ->
                    output.fill(0x21.toByte())
                    packNativeCryptoFastResult(0, output.size)
                },
            ),
        ).sha256PrefixedFast(ByteArray(1), ByteArray(1))
        assertContentEquals(ByteArray(32) { 0x21.toByte() }, digest)

        var handedOut: ByteArray? = null
        val malformed = assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(
                FakeBridge(
                    fastSha256Prefixed = { output ->
                        handedOut = output
                        output.fill(0x21.toByte())
                        packNativeCryptoFastResult(0, output.size - 1)
                    },
                ),
            ).sha256PrefixedFast(ByteArray(1), ByteArray(1))
        }
        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, malformed.code)
        assertEquals("sha256_prefixed", malformed.operation)
        assertTrue(assertNotNull(handedOut).all { byte -> byte == 0.toByte() })

        // An unsupported answer after the output was written: the digest discarded is cleared.
        var discarded: ByteArray? = null
        val unsupported = NativeCryptoClient(
            FakeBridge(
                fastSha256Prefixed = { output ->
                    discarded = output
                    output.fill(0x21.toByte())
                    packNativeCryptoFastResult(NativeCryptoErrorCode.UNSUPPORTED_OPERATION.wireValue!!, 0)
                },
            ),
        ).sha256PrefixedFast(ByteArray(1), ByteArray(1))
        assertNull(unsupported)
        assertTrue(assertNotNull(discarded).all { byte -> byte == 0.toByte() })
    }

    @Test
    fun prefixedSha256IsNotAskedOfALibraryBuiltBeforeIt() {
        // ABI 1, protocol 3, every capability but bit 58: the mask of a library without the
        // direct digest, whose JNI call is missing.
        val bit = NativeCryptoCapability.SHA256_PREFIXED_FAST_PATH.bit
        var dispatched = 0
        val client = NativeCryptoClient(
            FakeBridge(
                capabilities = allNativeCryptoCapabilitiesMask and bit.inv(),
                fastSha256Prefixed = {
                    dispatched += 1
                    throw NativeCryptoPlatformException(NativeCryptoErrorCode.LIBRARY_UNAVAILABLE)
                },
            ),
        )
        client.ensureReady()
        assertNull(client.sha256PrefixedFast(ByteArray(1), ByteArray(1)))
        assertEquals(0, dispatched)
        assertFalse(NativeCryptoCapability.SHA256_PREFIXED_FAST_PATH in client.capabilities)
        // No platform requires the bit: an older library loads everywhere.
        assertEquals(0L, nativeCryptoCapabilitiesMask and bit)
        assertEquals(0L, webCryptoCapabilitiesMask and bit)
    }

    @Test
    fun clearsStreamOpenRequestEnvelopeAfterSuccessAndFailure() {
        val successBridge = FakeBridge(streamOpenResponse = response(UInt64ResultProto(42L)))
        val session = NativeCryptoClient(successBridge).openTestHmacSession()
        assertTrue(assertNotNull(successBridge.lastStreamOpenRequest).all { byte -> byte == 0.toByte() })
        assertTrue(assertNotNull(successBridge.lastStreamOpenResponse).all { byte -> byte == 0.toByte() })
        session.close()

        val failureBridge = FakeBridge(
            streamOpenFailure = IllegalStateException("sensitive diagnostic"),
        )
        assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(failureBridge).openTestHmacSession()
        }
        assertTrue(assertNotNull(failureBridge.lastStreamOpenRequest).all { byte -> byte == 0.toByte() })
    }

    @Test
    fun mapsNativeErrorWithoutTrustingResponseOperation() {
        val bridge = FakeBridge(
            callResponse = response(
                code = NativeErrorCodeProto.INVALID_ARGUMENT,
                operation = "untrusted-response-operation",
            ),
        )
        val exception = assertFailsWith<NativeCryptoException> {
            NativeCryptoClient(bridge).call("digest", digestOperation())
        }

        assertEquals(NativeCryptoErrorCode.INVALID_ARGUMENT, exception.code)
        assertEquals("digest", exception.operation)
    }

    @Test
    fun finishClosesSessionAndPreventsDoubleUse() {
        val bridge = FakeBridge(
            streamOpenResponse = response(UInt64ResultProto(42L)),
            streamFinishResponse = response(BytesResultProto(byteArrayOf(1, 2, 3))),
        )
        val session = NativeCryptoClient(bridge).openTestHmacSession()

        assertContentEquals(byteArrayOf(1, 2, 3), session.finish())
        assertEquals(1, bridge.streamFinishCalls)
        assertEquals(1, bridge.streamCloseCalls)
        val finishReuse = assertFailsWith<NativeCryptoException> { session.finish() }
        assertEquals("stream.finish", finishReuse.operation)
        assertEquals(NativeCryptoErrorCode.INVALID_SESSION, finishReuse.code)
        val updateReuse = assertFailsWith<NativeCryptoException> { session.update(byteArrayOf(1)) }
        assertEquals("stream.update", updateReuse.operation)
        assertEquals(NativeCryptoErrorCode.INVALID_SESSION, updateReuse.code)
        session.close()
        assertEquals(1, bridge.streamCloseCalls)
    }

    @Test
    fun closeIsIdempotent() {
        val bridge = FakeBridge(streamOpenResponse = response(UInt64ResultProto(42L)))
        val session = NativeCryptoClient(bridge).openTestHmacSession()

        session.close()
        session.close()

        assertEquals(1, bridge.streamCloseCalls)
        val finishReuse = assertFailsWith<NativeCryptoException> { session.finish() }
        assertEquals("stream.finish", finishReuse.operation)
        assertEquals(NativeCryptoErrorCode.INVALID_SESSION, finishReuse.code)
        val updateReuse = assertFailsWith<NativeCryptoException> { session.update(byteArrayOf(1)) }
        assertEquals("stream.update", updateReuse.operation)
        assertEquals(NativeCryptoErrorCode.INVALID_SESSION, updateReuse.code)
    }

    @Test
    fun failedCloseCanBeRetriedWithoutPermittingSessionReuse() {
        val bridge = FakeBridge(
            streamOpenResponse = response(UInt64ResultProto(42L)),
            streamCloseResponses = listOf(
                response(code = NativeErrorCodeProto.INTERNAL),
                response(BytesResultProto(ByteArray(0))),
            ),
        )
        val session = NativeCryptoClient(bridge).openTestHmacSession()

        val failure = assertFailsWith<NativeCryptoException> { session.close() }
        assertEquals(NativeCryptoErrorCode.INTERNAL, failure.code)
        val updateReuse = assertFailsWith<NativeCryptoException> {
            session.update(byteArrayOf(1))
        }
        assertEquals(NativeCryptoErrorCode.INVALID_SESSION, updateReuse.code)

        session.close()
        session.close()
        assertEquals(2, bridge.streamCloseCalls)
    }

    @Test
    fun rejectsUnexpectedSuccessfulClosePayloadAndAllowsCleanupRetry() {
        val bridge = FakeBridge(
            streamOpenResponse = response(UInt64ResultProto(42L)),
            streamCloseResponses = listOf(
                response(BytesResultProto(byteArrayOf(1, 2, 3))),
                response(BytesResultProto(ByteArray(0))),
            ),
        )
        val session = NativeCryptoClient(bridge).openTestHmacSession()

        val failure = assertFailsWith<NativeCryptoException> { session.close() }
        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, failure.code)
        assertTrue(assertNotNull(bridge.lastStreamCloseResponse).all { byte -> byte == 0.toByte() })

        session.close()
        assertEquals(2, bridge.streamCloseCalls)
    }

    @Test
    fun finishPreservesPrimaryFailureWhenCloseAlsoFails() {
        val bridge = FakeBridge(
            streamOpenResponse = response(UInt64ResultProto(42L)),
            streamFinishResponse = response(code = NativeErrorCodeProto.CRYPTO_FAILURE),
            streamCloseResponse = response(code = NativeErrorCodeProto.INVALID_SESSION),
        )
        val session = NativeCryptoClient(bridge).openTestHmacSession()

        val exception = assertFailsWith<NativeCryptoException> { session.finish() }

        assertEquals(NativeCryptoErrorCode.CRYPTO_FAILURE, exception.code)
        assertEquals(1, bridge.streamCloseCalls)
        assertEquals(1, exception.suppressedExceptions.size)
        assertEquals(
            NativeCryptoErrorCode.INVALID_SESSION,
            (exception.suppressedExceptions.single() as NativeCryptoException).code,
        )
    }

    @Test
    fun finishPropagatesCloseFailureAfterSuccessfulFinalization() {
        var discardedOutput: ByteArray? = null
        val bridge = FakeBridge(
            streamOpenResponse = response(UInt64ResultProto(42L)),
            streamFinishResponse = response(BytesResultProto(byteArrayOf(1, 2, 3))),
            streamCloseResponses = listOf(
                response(code = NativeErrorCodeProto.INVALID_SESSION),
                response(BytesResultProto(ByteArray(0))),
            ),
        )
        val session = NativeCryptoClient(
            bridge = bridge,
            onDiscardedOutputCleared = { output -> discardedOutput = output },
        ).openTestHmacSession()

        val exception = assertFailsWith<NativeCryptoException> { session.finish() }

        assertEquals("stream.close", exception.operation)
        assertEquals(NativeCryptoErrorCode.INVALID_SESSION, exception.code)
        assertEquals(1, bridge.streamFinishCalls)
        assertEquals(1, bridge.streamCloseCalls)
        assertContentEquals(ByteArray(3), discardedOutput)
        assertTrue(assertNotNull(bridge.lastStreamFinishResponse).all { byte -> byte == 0.toByte() })

        session.close()
        assertEquals(2, bridge.streamCloseCalls)
        val finishReuse = assertFailsWith<NativeCryptoException> { session.finish() }
        assertEquals(NativeCryptoErrorCode.INVALID_SESSION, finishReuse.code)
    }

    @Test
    fun clearsOwnedSliceAfterUpdate() {
        val bridge = FakeBridge(streamOpenResponse = response(UInt64ResultProto(42L)))
        val session = NativeCryptoClient(bridge).openTestHmacSession()

        session.update(byteArrayOf(9, 8, 7, 6), offset = 1, length = 2)

        assertContentEquals(byteArrayOf(0, 0), bridge.lastStreamInput)
        session.close()
    }

    @Test
    fun rejectsStreamChunksLargerThan64KiB() {
        val bridge = FakeBridge(streamOpenResponse = response(UInt64ResultProto(42L)))
        val session = NativeCryptoClient(bridge).openTestHmacSession()

        val exception = assertFailsWith<NativeCryptoException> {
            session.update(ByteArray(64 * 1024 + 1))
        }

        assertEquals(NativeCryptoErrorCode.RESOURCE_LIMIT, exception.code)
        assertEquals(0, bridge.streamUpdateCalls)
        session.close()
    }

    @Test
    fun openPgpVerificationWarningsUsePackedWireNumbers() {
        val verification = OpenPgpVerificationProto(
            status = OpenPgpVerificationStatusProto.VALID,
            keyId = "A".repeat(16),
            fingerprint = "B".repeat(40),
            userIds = listOf("Alice <alice@example.invalid>"),
            createdAtEpochSeconds = 1_700_000_000L,
            warnings = listOf(
                OpenPgpVerificationWarningProto.KEY_REVOKED.wireValue,
                OpenPgpVerificationWarningProto.KEY_EXPIRED.wireValue,
                OpenPgpVerificationWarningProto.SIGNATURE_EXPIRED.wireValue,
                OpenPgpVerificationWarningProto.POLICY_CONFLICT.wireValue,
                OpenPgpVerificationWarningProto.WEAK_DIGEST.wireValue,
            ),
        )
        val verificationBytes = ProtoBuf.encodeToByteArray(verification)
        assertTrue(
            verificationBytes
                .asList()
                .windowed(7)
                .contains(listOf(0x32, 0x05, 0x01, 0x02, 0x03, 0x04, 0x05).map(Int::toByte)),
            "proto3 repeated verification warnings must use packed enum encoding",
        )
        assertEquals(
            OpenPgpVerificationWarningProto.WEAK_DIGEST,
            OpenPgpVerificationWarningProto.fromWireValue(5),
        )
    }

    @Test
    fun openPgpDecryptionDrainsWithoutConsumingHandle() {
        val bridge = FakeBridge(
            streamOpenResponse = response(UInt64ResultProto(42L)),
            callResponse = response(BytesResultProto(byteArrayOf(5, 6))),
            streamFinishResponse = response(BytesResultProto(byteArrayOf(7))),
        )
        val session = NativeCryptoClient(bridge).openSession(
            operationName = "open_pgp_decrypt.stream_open",
            operation = OpenPgpDecryptStreamOpenOperationProto(
                OpenPgpDecryptStreamOpenRequestProto(
                    privateKeys = listOf(byteArrayOf(1)),
                    verificationPublicKeys = emptyList(),
                    referenceTimeEpochSeconds = null,
                    allowSignedOnly = false,
                ),
            ),
        )
        assertContentEquals(byteArrayOf(5, 6), session.drain())
        assertContentEquals(byteArrayOf(5, 6), session.drain())
        assertEquals(0, bridge.streamFinishCalls)
        assertContentEquals(byteArrayOf(7), session.finish())
        assertEquals(1, bridge.streamCloseCalls)
        assertEquals(
            NativeCryptoErrorCode.INVALID_SESSION,
            assertFailsWith<NativeCryptoException> { session.drain() }.code,
        )
    }

    @Test
    fun candidateRevocationKeysUseTheSchemaFieldsForEveryWritePath() {
        val candidate = byteArrayOf(0x5a)
        candidateRevocationKeyRequests(candidate).forEach { (encoded, fieldNumber) ->
            assertContainsLengthDelimitedTag(encoded, fieldNumber)
            assertTrue(
                encoded.asList().windowed(3).contains(
                    listOf(
                        ((fieldNumber shl 3) or 2).toByte(),
                        1.toByte(),
                        candidate.single(),
                    ),
                ),
            )
        }
    }

    private fun candidateRevocationKeyRequests(candidate: ByteArray): List<Pair<ByteArray, Int>> =
        listOf(
            ProtoBuf.encodeToByteArray(
                OpenPgpSignRequestProto(
                    kind = OpenPgpSignKindProto.DETACHED,
                    content = byteArrayOf(1),
                    privateKey = byteArrayOf(2),
                    armored = true,
                    candidateRevocationKeys = listOf(candidate),
                ),
            ) to 8,
            ProtoBuf.encodeToByteArray(
                OpenPgpDetachedSignStreamOpenRequestProto(
                    privateKey = byteArrayOf(1),
                    armored = true,
                    candidateRevocationKeys = listOf(candidate),
                ),
            ) to 6,
            ProtoBuf.encodeToByteArray(
                OpenPgpClearSignStreamOpenRequestProto(
                    privateKey = byteArrayOf(1),
                    candidateRevocationKeys = listOf(candidate),
                ),
            ) to 5,
            ProtoBuf.encodeToByteArray(
                OpenPgpEncryptRequestProto(
                    content = byteArrayOf(1),
                    publicKeys = listOf(byteArrayOf(2)),
                    fileName = "message.txt",
                    armored = true,
                    candidateRevocationKeys = listOf(candidate),
                ),
            ) to 10,
            ProtoBuf.encodeToByteArray(
                OpenPgpEncryptStreamOpenRequestProto(
                    publicKeys = listOf(byteArrayOf(2)),
                    fileName = "message.txt",
                    armored = true,
                    candidateRevocationKeys = listOf(candidate),
                ),
            ) to 9,
            ProtoBuf.encodeToByteArray(
                OpenPgpAgentSignRequestProto(
                    privateKey = byteArrayOf(1),
                    preferredFingerprint = "A".repeat(40),
                    hashAlgorithm = "sha256",
                    hash = byteArrayOf(2),
                    candidateRevocationKeys = listOf(candidate),
                ),
            ) to 5,
        )

    @Test
    fun openPgpProtocolExtensionsUseLockstepCapabilityBitsAndOperationTags() {
        openPgpProtocolExtensions().forEach { (capability, operation, fieldNumber) ->
            // Extensions advance the capability bit and the request tag together. Bit 31 and
            // tag 56 belonged to the retired V1 certificate material reconciliation.
            assertEquals(1L shl (fieldNumber - 25), capability.bit)
            val encoded = ProtoBuf.encodeToByteArray(
                NativeRequestProto(
                    protocolVersion = NativeCrypto.PROTOCOL_VERSION,
                    operation = operation,
                ),
            )
            assertContainsLengthDelimitedTag(encoded, fieldNumber)
            assertEquals(
                operation::class,
                ProtoBuf.decodeFromByteArray<NativeRequestProto>(encoded).operation::class,
            )
        }
        assertEquals(1L shl 35, NativeCryptoCapability.OPENPGP_V6_GENERATION_MUTATION.bit)
        assertEquals(1L shl 53, NativeCryptoCapability.ML_DSA_87.bit)
        assertEquals(1L shl 56, NativeCryptoCapability.ML_DSA_65.bit)
        assertEquals(1L shl 57, NativeCryptoCapability.BROWSER_IDENTITY.bit)
        assertEquals(1L shl 58, NativeCryptoCapability.SHA256_PREFIXED_FAST_PATH.bit)
        assertEquals(1L shl 59, NativeCryptoCapability.PASSKEYS_EDDSA_RS256.bit)
        assertEquals(1L shl 60, NativeCryptoCapability.PASSKEYS_ES512_ML_DSA_87.bit)
        assertEquals(0x1FFF_FFFF_7FFF_FFFFL, allNativeCryptoCapabilitiesMask)
    }

    private fun openPgpProtocolExtensions(): List<
        Triple<NativeCryptoCapability, NativeRequestOperationProto, Int>,
        > =
        listOf(
            Triple(
                NativeCryptoCapability.OPENPGP_SIGNED_REVOCATION,
                OpenPgpUserIdRevocationOperationProto(
                    OpenPgpUserIdRevocationRequestProto(
                        privateKey = byteArrayOf(1),
                        publicKey = byteArrayOf(2),
                        expectedPrimaryFingerprint = "A".repeat(40),
                        identityId = "v1:${"B".repeat(64)}",
                        referenceTimeEpochSeconds = 1L,
                    ),
                ),
                54,
            ),
            userIdReplacementProtocolExtension(),
            Triple(
                NativeCryptoCapability.OPENPGP_CERTIFICATE_MATERIAL_RECONCILE_V2,
                OpenPgpCertificateMaterialReconcileV2OperationProto(
                    OpenPgpCertificateMaterialReconcileV2RequestProto(
                        expectedPrimaryFingerprint = "A".repeat(40),
                        existingPublicCertificate = byteArrayOf(1),
                    ),
                ),
                57,
            ),
            Triple(
                NativeCryptoCapability.OPENPGP_USER_ID_CERTIFICATION,
                OpenPgpUserIdCertificationEvaluateOperationProto(
                    OpenPgpUserIdCertificationEvaluateRequestProto(
                        publicKey = byteArrayOf(1),
                        authorities = emptyList(),
                    ),
                ),
                58,
            ),
            Triple(
                NativeCryptoCapability.OPENPGP_STREAM_DRAIN,
                OpenPgpStreamDrainOperationProto(OpenPgpStreamDrainRequestProto(42L)),
                59,
            ),
        )

    private fun userIdReplacementProtocolExtension() =
        Triple(
            NativeCryptoCapability.OPENPGP_USER_ID_REPLACEMENT,
            OpenPgpUserIdReplacementOperationProto(
                OpenPgpUserIdReplacementRequestProto(
                    privateKey = byteArrayOf(1),
                    publicKey = byteArrayOf(2),
                    expectedPrimaryFingerprint = "A".repeat(40),
                    oldIdentityId = "v1:${"B".repeat(64)}",
                    newUserId = "Alice <alice@example.invalid>",
                    referenceTimeEpochSeconds = 1L,
                ),
            ),
            55,
        )

    @Test
    fun replacesAUserIdThroughTheNativeLibrary() {
        val created = 1_700_000_000L
        val replacedAt = created + 60
        val newUserId = "New <new@example.test>"
        val material = NativeCrypto.openPgp.generateKey(
            kind = NativeOpenPgpKeyKind.LEGACY_ED25519_X25519,
            userId = "Old <old@example.test>",
            creationTimeEpochSeconds = created,
        )
        try {
            val oldIdentity = activeUserId(material.publicKeyArmored, replacedAt)
            val result = assertIs<NativeOpenPgpUserIdReplacementResult.Success>(
                NativeCrypto.openPgp.replaceUserId(
                    privateKey = material.privateKeyArmored,
                    publicKey = material.publicKeyArmored,
                    expectedPrimaryFingerprint = material.fingerprint,
                    oldIdentityId = oldIdentity.identityId,
                    newUserId = newUserId,
                    candidateRevocationKeys = emptyList(),
                    referenceTimeEpochSeconds = replacedAt,
                ),
            )
            try {
                assertTrue(result.changed)
                assertEquals(replacedAt, result.effectiveAtEpochSeconds)
                assertEquals(oldIdentity.identityId, result.oldIdentityId)
                assertEquals(newUserId, result.primaryUserId)
                assertTrue(result.replacementCertificateArmored.isNotEmpty())
                // The certificate itself now names the new user ID only.
                val newIdentity = activeUserId(result.keyMaterial.publicKeyArmored, replacedAt)
                assertEquals(newUserId, newIdentity.userId)
                assertEquals(newIdentity.identityId, result.newIdentityId)
            } finally {
                result.keyMaterial.privateKeyArmored.fill(0)
                result.keyMaterial.publicKeyArmored.fill(0)
            }
        } finally {
            material.privateKeyArmored.fill(0)
            material.publicKeyArmored.fill(0)
        }
    }

    private fun activeUserId(
        publicKey: ByteArray,
        referenceTimeEpochSeconds: Long,
    ): NativeOpenPgpUserIdInfo = assertIs<NativeOpenPgpPublicKeyParseResult.Success>(
        NativeCrypto.openPgp.parsePublicKeys(publicKey, referenceTimeEpochSeconds),
    ).keys.single().userIdDetails.single()

    private fun NativeCryptoClient.openTestHmacSession(): NativeCryptoSession = openSession(
        operationName = "hmac.stream_open",
        operation = HmacStreamOpenOperationProto(
            HmacStreamOpenRequestProto(HashAlgorithmProto.SHA256, byteArrayOf(7)),
        ),
    )

    private fun digestOperation(): NativeRequestOperationProto = DigestOperationProto(
        DigestRequestProto(
            algorithm = HashAlgorithmProto.SHA256,
            data = byteArrayOf(1),
        ),
    )

    private fun assertContainsLengthDelimitedTag(encoded: ByteArray, fieldNumber: Int) {
        var tag = (fieldNumber shl 3) or 2
        val expected = buildList {
            while (tag >= 0x80) {
                add(((tag and 0x7f) or 0x80).toByte())
                tag = tag ushr 7
            }
            add(tag.toByte())
        }
        assertTrue(
            encoded.asList().windowed(expected.size).any { bytes -> bytes == expected },
            "missing protobuf field $fieldNumber tag",
        )
    }

    private class FakeBridge(
        private val abiVersion: Int = NativeCrypto.EXPECTED_ABI_VERSION,
        private val capabilities: Long = allNativeCryptoCapabilitiesMask,
        override val requiredCapabilitiesMask: Long = nativeCryptoCapabilitiesMask,
        private val callResponse: ByteArray = response(BytesResultProto(ByteArray(0))),
        private val callFailure: Throwable? = null,
        private val streamOpenResponse: ByteArray = response(UInt64ResultProto(1L)),
        private val streamOpenFailure: Throwable? = null,
        private val streamFinishResponse: ByteArray = response(BytesResultProto(ByteArray(0))),
        private val streamCloseResponse: ByteArray = response(),
        private val streamCloseResponses: List<ByteArray>? = null,
        private val fastRandomInt: ((Int) -> Long)? = null,
        private val fastEncrypt: ((ByteArray, ByteArray) -> Long)? = null,
        private val fastDecrypt: ((ByteArray) -> Long)? = null,
        private val fastSha256Prefixed: ((ByteArray) -> Long)? = null,
    ) : NativeCryptoBridge {
        var streamUpdateCalls: Int = 0
        var streamFinishCalls: Int = 0
        var streamCloseCalls: Int = 0
        var lastStreamInput: ByteArray? = null
        var lastCallRequest: ByteArray? = null
        var lastCallResponse: ByteArray? = null
        var lastStreamOpenRequest: ByteArray? = null
        var lastStreamOpenResponse: ByteArray? = null
        var lastStreamFinishResponse: ByteArray? = null
        var lastStreamCloseResponse: ByteArray? = null

        override fun abiVersion(): Int = abiVersion

        override fun capabilities(): Long = capabilities

        override fun randomInt(exclusiveUpperBound: Int): Long = fastRandomInt
            ?.invoke(exclusiveUpperBound)
            ?: packNativeCryptoIntResult(NativeCryptoErrorCode.INTERNAL.wireValue!!, 0)

        override fun call(request: ByteArray): ByteArray {
            lastCallRequest = request
            callFailure?.let { failure -> throw failure }
            return callResponse.copyOf().also { response -> lastCallResponse = response }
        }

        override fun streamOpen(request: ByteArray): ByteArray {
            lastStreamOpenRequest = request
            streamOpenFailure?.let { failure -> throw failure }
            return streamOpenResponse.copyOf().also { response -> lastStreamOpenResponse = response }
        }

        override fun streamUpdate(handle: Long, input: ByteArray): ByteArray {
            streamUpdateCalls += 1
            lastStreamInput = input
            return response()
        }

        override fun streamFinish(handle: Long): ByteArray {
            streamFinishCalls += 1
            return streamFinishResponse.copyOf().also { response ->
                lastStreamFinishResponse = response
            }
        }

        override fun streamClose(handle: Long): ByteArray {
            streamCloseCalls += 1
            val configured = streamCloseResponses
                ?.getOrNull(streamCloseCalls - 1)
                ?: streamCloseResponse
            return configured.copyOf().also { response ->
                lastStreamCloseResponse = response
            }
        }

        override fun aesCbcPkcs7HmacSha256Encrypt(
            encryptionKey: ByteArray,
            macKey: ByteArray,
            iv: ByteArray,
            plaintext: ByteArray,
            ciphertextOutput: ByteArray,
            macOutput: ByteArray,
        ): Long {
            fastEncrypt?.let { operation -> return operation(ciphertextOutput, macOutput) }
            ciphertextOutput.fill(0)
            macOutput.fill(0)
            return packNativeCryptoFastResult(NativeCryptoErrorCode.INTERNAL.wireValue!!, 0)
        }

        override fun aesCbcPkcs7HmacSha256Decrypt(
            encryptionKey: ByteArray,
            macKey: ByteArray,
            iv: ByteArray,
            ciphertext: ByteArray,
            expectedMac: ByteArray,
            plaintextOutput: ByteArray,
        ): Long {
            fastDecrypt?.let { operation -> return operation(plaintextOutput) }
            plaintextOutput.fill(0)
            return packNativeCryptoFastResult(NativeCryptoErrorCode.INTERNAL.wireValue!!, 0)
        }

        override fun sha256Prefixed(
            prefix: ByteArray,
            data: ByteArray,
            digestOutput: ByteArray,
        ): Long = fastSha256Prefixed
            ?.invoke(digestOutput)
            ?: super.sha256Prefixed(prefix, data, digestOutput)
    }
}

private fun response(
    result: NativeResponseResultProto? = null,
    code: NativeErrorCodeProto = NativeErrorCodeProto.OK,
    operation: String = "test",
    protocolVersion: Int = NativeCrypto.PROTOCOL_VERSION,
): ByteArray = ProtoBuf.encodeToByteArray(
    NativeResponseProto(
        protocolVersion = protocolVersion,
        status = NativeStatusProto(code = code, operation = operation),
        result = result,
    ),
)
