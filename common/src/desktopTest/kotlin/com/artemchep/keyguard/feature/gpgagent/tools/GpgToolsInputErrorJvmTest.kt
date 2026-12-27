package com.artemchep.keyguard.feature.gpgagent.tools

import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpDecryptTextRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPublicKey
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpReadFileRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerifyDetachedTextRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerifyFileRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpVerifyTextRequest
import com.artemchep.keyguard.common.service.crypto.GpgTestKeyFixtures
import com.artemchep.keyguard.common.service.crypto.publicKeyArmoredOf
import com.artemchep.keyguard.crypto.NativeGpgOpenPgpService
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.res.gpg_tools_invalid_input
import kotlinx.io.Buffer
import kotlinx.io.writeString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Checks the operation names in `GpgToolsInputError.kt` against the failures of the native reader. */
class GpgToolsInputErrorJvmTest {
    private val service = NativeGpgOpenPgpService()
    private val privateKeys = listOf(GpgOpenPgpPrivateKey(GpgTestKeyFixtures.CV25519))
    private val publicKeys = listOf(GpgOpenPgpPublicKey(publicKeyArmoredOf(GpgTestKeyFixtures.CV25519)))

    @Test
    fun `malformed message is reported as an invalid input`() {
        assertInvalidInput(GpgToolsOperation.DECRYPT) {
            service.decryptText(
                GpgOpenPgpDecryptTextRequest(
                    encryptedText = MALFORMED,
                    privateKeys = privateKeys,
                ),
            )
        }
        assertInvalidInput(GpgToolsOperation.DECRYPT) {
            service.decryptFile(
                GpgOpenPgpReadFileRequest(
                    input = malformedFile(),
                    output = Buffer(),
                    privateKeys = privateKeys,
                ),
            )
        }
    }

    @Test
    fun `malformed signature is reported as an invalid input`() {
        assertInvalidInput(GpgToolsOperation.VERIFY) {
            service.verifyClearSignedText(
                GpgOpenPgpVerifyTextRequest(
                    signedText = MALFORMED,
                    publicKeys = publicKeys,
                ),
            )
        }
        assertInvalidInput(GpgToolsOperation.VERIFY) {
            service.verifyDetachedText(
                GpgOpenPgpVerifyDetachedTextRequest(
                    text = "text",
                    signature = MALFORMED,
                    publicKeys = publicKeys,
                ),
            )
        }
        assertInvalidInput(GpgToolsOperation.VERIFY) {
            service.verifyFile(
                GpgOpenPgpVerifyFileRequest(
                    input = Buffer().apply { writeString("text") },
                    signatureInput = malformedFile(),
                    publicKeys = publicKeys,
                ),
            )
        }
    }

    private fun malformedFile() = Buffer().apply { writeString(MALFORMED) }

    private fun assertInvalidInput(
        operation: GpgToolsOperation,
        block: () -> Unit,
    ) {
        val failure = assertFailsWith<NativeCryptoException> { block() }
        assertEquals(
            Res.string.gpg_tools_invalid_input,
            failure.gpgToolsInputErrorResource(operation),
            failure.operation,
        )
    }

    private companion object {
        const val MALFORMED = "This is not an OpenPGP document."
    }
}
