package com.artemchep.keyguard.crypto

import com.artemchep.keyguard.common.io.throwIfFatalOrCancellation
import com.artemchep.keyguard.common.service.crypto.PemBlock
import com.artemchep.keyguard.common.service.crypto.PemKeyFormat
import com.artemchep.keyguard.common.service.crypto.PemParseResult
import com.artemchep.keyguard.common.service.crypto.PemParser
import com.artemchep.keyguard.nativecrypto.NativeCrypto
import com.artemchep.keyguard.nativecrypto.NativeCryptoErrorCode
import com.artemchep.keyguard.nativecrypto.NativeCryptoException
import com.artemchep.keyguard.nativecrypto.NativePemBlock
import com.artemchep.keyguard.nativecrypto.NativePemBlockPayload
import com.artemchep.keyguard.nativecrypto.NativePemKeyFormat
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlin.time.Instant

object NativePemParser : PemParser {
    @Suppress("TooGenericExceptionCaught") // Degrades cleanly to plain-text fallback on unexpected decode errors.
    override fun parse(
        data: ByteArray,
        maxBlocks: Int,
    ): PemParseResult {
        if (data.isEmpty()) {
            return PemParseResult.Empty
        }
        return try {
            val result = NativeCrypto.pem.inspect(
                data = data,
                maxBlocks = maxBlocks,
            )
            if (result.blocks.isEmpty()) {
                PemParseResult.Empty
            } else {
                PemParseResult.Success(
                    blocks = result.blocks.map { it.toDomain() },
                    skippedBlocks = result.skippedBlocks,
                )
            }
        } catch (e: NativeCryptoException) {
            when (e.code) {
                NativeCryptoErrorCode.UNSUPPORTED_OPERATION,
                NativeCryptoErrorCode.MISSING_CAPABILITY -> PemParseResult.Unsupported
                else -> PemParseResult.Invalid
            }
        } catch (e: Throwable) {
            e.throwIfFatalOrCancellation()
            PemParseResult.Invalid
        }
    }
}

private fun NativePemBlock.toDomain(): PemBlock = when (val payload = payload) {
    is NativePemBlockPayload.Certificate -> PemBlock.Certificate(
        label = label,
        byteLength = byteLength,
        subject = payload.subject,
        subjectCommonName = payload.subjectCommonName.takeIf { it.isNotBlank() },
        issuer = payload.issuer,
        issuerCommonName = payload.issuerCommonName.takeIf { it.isNotBlank() },
        notBefore = Instant.fromEpochSeconds(payload.notBefore),
        notAfter = Instant.fromEpochSeconds(payload.notAfter),
        serialNumberHex = payload.serialNumber.toColonHexOrNull(),
        sha256FingerprintHex = payload.sha256Fingerprint.toColonHexOrNull(),
        keyType = payload.keyType.takeIf { it.isNotBlank() },
        signatureAlgorithm = payload.signatureAlgorithm.takeIf { it.isNotBlank() },
        version = payload.version.takeIf { it > 0 },
        isCa = payload.isCa,
    )

    is NativePemBlockPayload.PublicKey -> PemBlock.PublicKey(
        label = label,
        byteLength = byteLength,
        format = payload.format.toDomain(),
        keyType = payload.keyType.takeIf { it.isNotBlank() },
        sha256FingerprintHex = payload.sha256Fingerprint.toColonHexOrNull(),
    )

    is NativePemBlockPayload.PrivateKey -> {
        val format = payload.format.toDomain()
        val fingerprint = if (format == PemKeyFormat.OPENSSH) {
            payload.publicSha256Fingerprint.toOpenSshSha256OrNull()
        } else {
            payload.publicSha256Fingerprint.toColonHexOrNull()
        }
        PemBlock.PrivateKey(
            label = label,
            byteLength = byteLength,
            format = format,
            encrypted = payload.encrypted,
            keyType = payload.keyType.takeIf { it.isNotBlank() },
            encryptionAlgorithm = payload.encryptionAlgorithm.takeIf { it.isNotBlank() },
            publicSha256FingerprintHex = fingerprint,
            comment = payload.comment.takeIf { it.isNotBlank() },
        )
    }

    NativePemBlockPayload.Opaque -> PemBlock.Opaque(
        label = label,
        byteLength = byteLength,
    )

    NativePemBlockPayload.Malformed -> PemBlock.Malformed(
        label = label,
        byteLength = byteLength,
    )
}

private fun NativePemKeyFormat.toDomain(): PemKeyFormat = when (this) {
    NativePemKeyFormat.UNSPECIFIED -> PemKeyFormat.UNSPECIFIED
    NativePemKeyFormat.PKCS8 -> PemKeyFormat.PKCS8
    NativePemKeyFormat.PKCS1 -> PemKeyFormat.PKCS1
    NativePemKeyFormat.SEC1 -> PemKeyFormat.SEC1
    NativePemKeyFormat.SPKI -> PemKeyFormat.SPKI
    NativePemKeyFormat.OPENSSH -> PemKeyFormat.OPENSSH
}

private const val HEX_DIGITS = "0123456789ABCDEF"
private const val COLON_HEX_CHARS_PER_BYTE = 3
private const val BYTE_MASK = 0xFF
private const val NIBBLE_BITS = 4
private const val NIBBLE_MASK = 0x0F

private fun ByteArray.toColonHexOrNull(): String? {
    if (isEmpty()) return null
    return buildString(size * COLON_HEX_CHARS_PER_BYTE - 1) {
        for (i in indices) {
            if (i > 0) append(':')
            val byte = this@toColonHexOrNull[i].toInt() and BYTE_MASK
            append(HEX_DIGITS[byte ushr NIBBLE_BITS])
            append(HEX_DIGITS[byte and NIBBLE_MASK])
        }
    }
}

@OptIn(ExperimentalEncodingApi::class)
private fun ByteArray.toOpenSshSha256OrNull(): String? {
    if (isEmpty()) return null
    return "SHA256:${Base64.withPadding(Base64.PaddingOption.ABSENT).encode(this)}"
}
