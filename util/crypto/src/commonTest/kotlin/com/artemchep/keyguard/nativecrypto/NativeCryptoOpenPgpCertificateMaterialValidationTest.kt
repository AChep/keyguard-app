@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.artemchep.keyguard.nativecrypto

import kotlinx.serialization.decodeFromByteArray
import kotlinx.serialization.protobuf.ProtoBuf
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NativeCryptoOpenPgpCertificateMaterialValidationTest {
    @Test
    fun certificateReconcileMapsConflictingSecretMaterial() {
        val response =
            OpenPgpCertificateMaterialReconcileV2ResultProto(
                OpenPgpCertificateMaterialReconcileV2ErrorOutcomeProto(
                    OpenPgpCertificateMaterialReconcileErrorProto(
                        pairError =
                            OpenPgpCertificateMaterialPairErrorReasonProto
                                .CONFLICTING_SECRET_MATERIAL,
                    ),
                ),
            )

        val result =
            response.toPublicCertificateMaterialReconcileV2Result(
                operation = RECONCILE_V2_OPERATION,
                expectedPrimaryFingerprint = FINGERPRINT,
                expectedInputPresence = listOf(true, false, false, false),
            )
        val failure =
            assertIs<NativeOpenPgpCertificateMaterialReconcileFailure.Pair>(
                assertIs<NativeOpenPgpCertificateMaterialReconcileV2Result.Error>(result).failure,
            )

        assertEquals(
            NativeOpenPgpCertificateMaterialPairError.CONFLICTING_SECRET_MATERIAL,
            failure.reason,
        )
    }

    @Test
    fun certificateReconcileMapsUnsupportedTskLayoutToExactSecretInput() {
        val response =
            OpenPgpCertificateMaterialReconcileV2ResultProto(
                OpenPgpCertificateMaterialReconcileV2ErrorOutcomeProto(
                    OpenPgpCertificateMaterialReconcileErrorProto(
                        incomingSecretInputError =
                            OpenPgpCertificateMaterialInputErrorReasonProto.UNSUPPORTED_TSK_LAYOUT,
                    ),
                ),
            )

        val result =
            response.toPublicCertificateMaterialReconcileV2Result(
                operation = RECONCILE_V2_OPERATION,
                expectedPrimaryFingerprint = FINGERPRINT,
                expectedInputPresence = listOf(true, true, false, true),
            )
        val failure =
            assertIs<NativeOpenPgpCertificateMaterialReconcileFailure.InvalidInputs>(
                assertIs<NativeOpenPgpCertificateMaterialReconcileV2Result.Error>(result).failure,
            )

        assertEquals(
            NativeOpenPgpCertificateMaterialInputError.UNSUPPORTED_TSK_LAYOUT,
            failure.incomingSecret,
        )
    }

    @Test
    fun certificateReconcileV2RequiresExactlyOneErrorCategory() {
        val errors = listOf(
            OpenPgpCertificateMaterialReconcileErrorProto(),
            OpenPgpCertificateMaterialReconcileErrorProto(
                existingPublicInputError = OpenPgpCertificateMaterialInputErrorReasonProto.MALFORMED_CERTIFICATE,
                pairError = OpenPgpCertificateMaterialPairErrorReasonProto.COMPONENT_COLLISION,
            ),
        )
        errors.forEach { error ->
            val response = OpenPgpCertificateMaterialReconcileV2ResultProto(
                OpenPgpCertificateMaterialReconcileV2ErrorOutcomeProto(error),
            )
            val failure = assertFailsWith<NativeCryptoException> {
                response.toPublicCertificateMaterialReconcileV2Result(
                    operation = RECONCILE_V2_OPERATION,
                    expectedPrimaryFingerprint = FINGERPRINT,
                    expectedInputPresence = listOf(true, true, false, false),
                )
            }
            assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, failure.code)
            assertEquals(RECONCILE_V2_OPERATION, failure.operation)
        }
    }

    @Test
    fun certificateReconcileV2TransfersSeparatedOutputsAndContributions() {
        val localPublic = byteArrayOf(1)
        val localSecret = byteArrayOf(2)
        val transferablePublic = byteArrayOf(1)
        val transferableSecret = byteArrayOf(2)
        val response =
            OpenPgpCertificateMaterialReconcileV2ResultProto(
                OpenPgpCertificateMaterialReconcileV2SuccessOutcomeProto(
                    OpenPgpCertificateMaterialReconcileV2SuccessProto(
                        localPublicMaterial = localPublic,
                        localSecretMaterial = localSecret,
                        transferablePublicCertificate = transferablePublic,
                        transferableSecretKey = transferableSecret,
                        primaryFingerprint = FINGERPRINT,
                        contributions =
                            OpenPgpCertificateMaterialContributionsProto(
                                existingPublic = contribution(present = true),
                                incomingPublic = contribution(present = false),
                                existingSecret =
                                    contribution(
                                        present = true,
                                        uniqueSecretCapability = true,
                                    ),
                                incomingSecret = contribution(present = false),
                            ),
                    ),
                ),
            )

        val success =
            assertIs<NativeOpenPgpCertificateMaterialReconcileV2Result.Success>(
                response.toPublicCertificateMaterialReconcileV2Result(
                    operation = RECONCILE_V2_OPERATION,
                    expectedPrimaryFingerprint = FINGERPRINT,
                    expectedInputPresence = listOf(true, false, true, false),
                ),
            )

        assertTrue(success.localPublicMaterial === localPublic)
        assertTrue(success.localSecretMaterial === localSecret)
        assertTrue(success.transferablePublicCertificate === transferablePublic)
        assertTrue(success.transferableSecretKey === transferableSecret)
        assertTrue(success.contributions.existingSecret.uniqueSecretCapability)
        assertTrue(success.withheldReasons.isEmpty())
    }

    @Test
    fun certificateReconcileV2DecodesPackedWithheldReasons() {
        val success = decodeReconcileV2Success(RESPONSE_WITH_REASONS_2_AND_3)
            .toPublicResult(existingSecret = true)

        assertEquals(
            setOf(
                NativeOpenPgpCertificateMaterialWithheldReason.LOCAL_PUBLIC_EVIDENCE,
                NativeOpenPgpCertificateMaterialWithheldReason.SECRET_MATERIAL_NOT_TRANSFERABLE,
            ),
            success.withheldReasons,
        )
        assertContentEquals(byteArrayOf(1), success.localPublicMaterial)
        assertContentEquals(byteArrayOf(2), success.localSecretMaterial)
        assertContentEquals(byteArrayOf(3), success.transferablePublicCertificate)
        assertContentEquals(byteArrayOf(4), success.transferableSecretKey)
    }

    @Test
    fun certificateReconcileV2DecodesPackedReasonOfPublicOnlyInput() {
        val success = decodeReconcileV2Success(
            reconcileV2Response(outputs = "0a0101", existingSecret = "", reasons = "01"),
        ).toPublicResult(existingSecret = false)

        assertEquals(
            setOf(NativeOpenPgpCertificateMaterialWithheldReason.NO_TRANSFERABLE_PUBLIC_CERTIFICATE),
            success.withheldReasons,
        )
        assertContentEquals(byteArrayOf(1), success.localPublicMaterial)
        assertNull(success.transferablePublicCertificate)
    }

    @Test
    fun certificateReconcileV2RejectsInvalidWithheldReasonsAndClearsEveryOutput() {
        val invalidReasons = mapOf(
            "unspecified" to "020300",
            "unknown" to "020304",
            "duplicate" to "020302",
        )
        invalidReasons.forEach { (name, reasons) ->
            val response = decodeReconcileV2Success(
                reconcileV2Response(
                    outputs = "0a0101" + "120102" + "1a0103" + "220104",
                    existingSecret = "0801",
                    reasons = reasons,
                ),
            )

            val failure = assertFailsWith<NativeCryptoException>(name) {
                response.toPublicResult(existingSecret = true)
            }

            assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, failure.code, name)
            assertEquals(RECONCILE_V2_OPERATION, failure.operation, name)
            val outputs = with(response) {
                listOf(
                    localPublicMaterial,
                    localSecretMaterial,
                    transferablePublicCertificate,
                    transferableSecretKey,
                )
            }
            outputs.forEach { output -> assertContentEquals(byteArrayOf(0), output, name) }
        }
    }

    @Test
    fun certificateReconcileV2RejectsInconsistentWithholdingAndClearsEveryOutput() {
        // One transferable output differs from the local one at a time. Omitting the
        // matching reason is a malformed native response.
        val transferableOutputs =
            listOf(
                byteArrayOf(3) to byteArrayOf(2),
                byteArrayOf(1) to byteArrayOf(4),
            )
        transferableOutputs.forEach { (transferablePublic, transferableSecret) ->
            val localPublic = byteArrayOf(1)
            val localSecret = byteArrayOf(2)
            val response =
                OpenPgpCertificateMaterialReconcileV2ResultProto(
                    OpenPgpCertificateMaterialReconcileV2SuccessOutcomeProto(
                        OpenPgpCertificateMaterialReconcileV2SuccessProto(
                            localPublicMaterial = localPublic,
                            localSecretMaterial = localSecret,
                            transferablePublicCertificate = transferablePublic,
                            transferableSecretKey = transferableSecret,
                            primaryFingerprint = FINGERPRINT,
                            contributions =
                                OpenPgpCertificateMaterialContributionsProto(
                                    existingPublic = contribution(present = true),
                                    incomingPublic = contribution(present = false),
                                    existingSecret = contribution(present = true),
                                    incomingSecret = contribution(present = false),
                                ),
                            withheldReasons = emptyList(),
                        ),
                    ),
                )

            val failure =
                assertFailsWith<NativeCryptoException> {
                    response.toPublicCertificateMaterialReconcileV2Result(
                        operation = RECONCILE_V2_OPERATION,
                        expectedPrimaryFingerprint = FINGERPRINT,
                        expectedInputPresence = listOf(true, false, true, false),
                    )
                }

            assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, failure.code)
            assertTrue(localPublic.all { it == 0.toByte() })
            assertTrue(localSecret.all { it == 0.toByte() })
            assertTrue(transferablePublic.all { it == 0.toByte() })
            assertTrue(transferableSecret.all { it == 0.toByte() })
        }
    }

    @Test
    fun certificateReconcileV2RejectsSecretOutputForPublicOnlyInputsAndClearsEveryOutput() {
        val localPublic = byteArrayOf(1)
        val localSecret = byteArrayOf(2)
        val transferablePublic = byteArrayOf(1)
        val transferableSecret = byteArrayOf(2)
        val response =
            OpenPgpCertificateMaterialReconcileV2ResultProto(
                OpenPgpCertificateMaterialReconcileV2SuccessOutcomeProto(
                    OpenPgpCertificateMaterialReconcileV2SuccessProto(
                        localPublicMaterial = localPublic,
                        localSecretMaterial = localSecret,
                        transferablePublicCertificate = transferablePublic,
                        transferableSecretKey = transferableSecret,
                        primaryFingerprint = FINGERPRINT,
                        contributions =
                            OpenPgpCertificateMaterialContributionsProto(
                                existingPublic = contribution(present = true),
                                incomingPublic = contribution(present = false),
                                existingSecret = contribution(present = false),
                                incomingSecret = contribution(present = false),
                            ),
                    ),
                ),
            )

        val failure =
            assertFailsWith<NativeCryptoException> {
                response.toPublicCertificateMaterialReconcileV2Result(
                    operation = RECONCILE_V2_OPERATION,
                    expectedPrimaryFingerprint = FINGERPRINT,
                    expectedInputPresence = listOf(true, false, false, false),
                )
            }

        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, failure.code)
        assertTrue(localPublic.all { it == 0.toByte() })
        assertTrue(localSecret.all { it == 0.toByte() })
        assertTrue(transferablePublic.all { it == 0.toByte() })
        assertTrue(transferableSecret.all { it == 0.toByte() })
    }

    @Test
    fun certificateReconcileV2RejectsMissingLocalSecretForSecretInputAndClearsEveryOutput() {
        val localPublic = byteArrayOf(1)
        val transferablePublic = byteArrayOf(1)
        val response =
            OpenPgpCertificateMaterialReconcileV2ResultProto(
                OpenPgpCertificateMaterialReconcileV2SuccessOutcomeProto(
                    OpenPgpCertificateMaterialReconcileV2SuccessProto(
                        localPublicMaterial = localPublic,
                        transferablePublicCertificate = transferablePublic,
                        primaryFingerprint = FINGERPRINT,
                        contributions =
                            OpenPgpCertificateMaterialContributionsProto(
                                existingPublic = contribution(present = true),
                                incomingPublic = contribution(present = false),
                                existingSecret = contribution(present = true),
                                incomingSecret = contribution(present = false),
                            ),
                    ),
                ),
            )

        val failure =
            assertFailsWith<NativeCryptoException> {
                response.toPublicCertificateMaterialReconcileV2Result(
                    operation = RECONCILE_V2_OPERATION,
                    expectedPrimaryFingerprint = FINGERPRINT,
                    expectedInputPresence = listOf(true, false, true, false),
                )
            }

        assertEquals(NativeCryptoErrorCode.MALFORMED_RESPONSE, failure.code)
        assertTrue(localPublic.all { it == 0.toByte() })
        assertTrue(transferablePublic.all { it == 0.toByte() })
    }

    private fun decodeReconcileV2Success(hex: String): OpenPgpCertificateMaterialReconcileV2SuccessProto {
        val response =
            ProtoBuf.decodeFromByteArray<OpenPgpCertificateMaterialReconcileV2ResultProto>(hex.hexToByteArray())
        return assertIs<OpenPgpCertificateMaterialReconcileV2SuccessOutcomeProto>(response.result).value
    }

    private fun OpenPgpCertificateMaterialReconcileV2SuccessProto.toPublicResult(existingSecret: Boolean) =
        assertIs<NativeOpenPgpCertificateMaterialReconcileV2Result.Success>(
            OpenPgpCertificateMaterialReconcileV2ResultProto(
                OpenPgpCertificateMaterialReconcileV2SuccessOutcomeProto(this),
            ).toPublicCertificateMaterialReconcileV2Result(
                operation = RECONCILE_V2_OPERATION,
                expectedPrimaryFingerprint = FINGERPRINT,
                expectedInputPresence = listOf(true, false, existingSecret, false),
            ),
        )

    /** Wire bytes put together by hand: our encoder can't show that the decoder reads what Rust sends. */
    private fun reconcileV2Response(
        outputs: String,
        existingSecret: String,
        reasons: String,
    ): String {
        val contributions = "0a020801" + "1200" + "1a" + withLength(existingSecret) + "2200"
        val success = outputs +
            "2a" + withLength(FINGERPRINT.encodeToByteArray().toHexString()) +
            "32" + withLength(contributions) +
            "3a" + withLength(reasons)
        return "0a" + withLength(success)
    }

    private fun withLength(hex: String): String = (hex.length / 2).toByte().toHexString() + hex

    private fun contribution(
        present: Boolean,
        uniquePublicEvidence: Boolean = false,
        uniqueSecretCapability: Boolean = false,
    ) = OpenPgpCertificateMaterialInputContributionProto(
        present = present,
        uniquePublicEvidence = uniquePublicEvidence,
        uniqueSecretCapability = uniqueSecretCapability,
    )

    private companion object {
        const val RECONCILE_V2_OPERATION = "open_pgp_certificate_material_reconcile_v2"
        const val FINGERPRINT = "0123456789ABCDEF0123456789ABCDEF01234567"
        const val RESPONSE_WITH_REASONS_2_AND_3 =
            "0a480a01011201021a01032201042a28" +
                "30313233343536373839414243444546" +
                "30313233343536373839414243444546" +
                "3031323334353637" +
                "320c0a02080112001a02080122003a020203"
    }
}
