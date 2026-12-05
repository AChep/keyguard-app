@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.artemchep.keyguard.nativecrypto

import kotlinx.serialization.protobuf.ProtoBuf

public enum class NativePemKeyFormat {
    UNSPECIFIED,
    PKCS8,
    PKCS1,
    SEC1,
    SPKI,
    OPENSSH,
}

public sealed interface NativePemBlockPayload {
    public data class Certificate(
        val subject: String,
        val subjectCommonName: String,
        val issuer: String,
        val issuerCommonName: String,
        val notBefore: Long,
        val notAfter: Long,
        val serialNumber: ByteArray,
        val sha256Fingerprint: ByteArray,
        val keyType: String,
        val signatureAlgorithm: String,
        val version: Int,
        val isCa: Boolean,
    ) : NativePemBlockPayload {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Certificate) return false
            return hasSameMetadata(other) &&
                serialNumber.contentEquals(other.serialNumber) &&
                sha256Fingerprint.contentEquals(other.sha256Fingerprint)
        }

        private fun hasSameMetadata(other: Certificate): Boolean =
            subject == other.subject &&
                subjectCommonName == other.subjectCommonName &&
                issuer == other.issuer &&
                issuerCommonName == other.issuerCommonName &&
                notBefore == other.notBefore &&
                notAfter == other.notAfter &&
                keyType == other.keyType &&
                signatureAlgorithm == other.signatureAlgorithm &&
                version == other.version &&
                isCa == other.isCa

        override fun hashCode(): Int {
            var result = subject.hashCode()
            result = 31 * result + subjectCommonName.hashCode()
            result = 31 * result + issuer.hashCode()
            result = 31 * result + issuerCommonName.hashCode()
            result = 31 * result + notBefore.hashCode()
            result = 31 * result + notAfter.hashCode()
            result = 31 * result + serialNumber.contentHashCode()
            result = 31 * result + sha256Fingerprint.contentHashCode()
            result = 31 * result + keyType.hashCode()
            result = 31 * result + signatureAlgorithm.hashCode()
            result = 31 * result + version
            result = 31 * result + isCa.hashCode()
            return result
        }
    }

    public data class PublicKey(
        val format: NativePemKeyFormat,
        val keyType: String,
        val sha256Fingerprint: ByteArray,
    ) : NativePemBlockPayload {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other == null || this::class != other::class) return false
            other as PublicKey
            return format == other.format &&
                keyType == other.keyType &&
                sha256Fingerprint.contentEquals(other.sha256Fingerprint)
        }

        override fun hashCode(): Int {
            var result = format.hashCode()
            result = 31 * result + keyType.hashCode()
            result = 31 * result + sha256Fingerprint.contentHashCode()
            return result
        }
    }

    public data class PrivateKey(
        val format: NativePemKeyFormat,
        val encrypted: Boolean,
        val keyType: String,
        val encryptionAlgorithm: String,
        val publicSha256Fingerprint: ByteArray,
        val comment: String,
    ) : NativePemBlockPayload {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other == null || this::class != other::class) return false
            other as PrivateKey
            return format == other.format &&
                encrypted == other.encrypted &&
                keyType == other.keyType &&
                encryptionAlgorithm == other.encryptionAlgorithm &&
                publicSha256Fingerprint.contentEquals(other.publicSha256Fingerprint) &&
                comment == other.comment
        }

        override fun hashCode(): Int {
            var result = format.hashCode()
            result = 31 * result + encrypted.hashCode()
            result = 31 * result + keyType.hashCode()
            result = 31 * result + encryptionAlgorithm.hashCode()
            result = 31 * result + publicSha256Fingerprint.contentHashCode()
            result = 31 * result + comment.hashCode()
            return result
        }
    }

    public data object Opaque : NativePemBlockPayload

    public data object Malformed : NativePemBlockPayload
}

public data class NativePemBlock(
    val label: String,
    val byteLength: Int,
    val payload: NativePemBlockPayload,
)

public data class NativePemInspectResult(
    val blocks: List<NativePemBlock>,
    val skippedBlocks: Int,
)

public object NativeCryptoPem {
    public const val MAX_INPUT_BYTES: Int = 8 * 1024 * 1024

    public fun inspect(
        data: ByteArray,
        maxBlocks: Int = 0,
    ): NativePemInspectResult {
        if (data.isEmpty()) {
            return NativePemInspectResult(blocks = emptyList(), skippedBlocks = 0)
        }
        require(data.size <= MAX_INPUT_BYTES) {
            "PEM input exceeds maximum size of $MAX_INPUT_BYTES bytes."
        }
        require(maxBlocks >= 0) {
            "maxBlocks must be non-negative."
        }
        NativeCrypto.requireCapability(NativeCryptoCapability.PEM_INSPECT, "pem_inspect")
        val encoded = NativeCrypto.call(
            operationName = "pem_inspect",
            operation = PemInspectOperationProto(
                PemInspectRequestProto(
                    data = data,
                    maxBlocks = maxBlocks,
                ),
            ),
        ).requireBytes("pem_inspect")
        val decoded = ProtoBuf.decodeFromByteArray(PemInspectResultProto.serializer(), encoded)
        return NativePemInspectResult(
            blocks = decoded.blocks.map { block -> block.toPublicModel() },
            skippedBlocks = decoded.skippedBlocks,
        )
    }
}

private fun PemBlockProto.toPublicModel(): NativePemBlock {
    val payload: NativePemBlockPayload = when {
        certificate != null -> NativePemBlockPayload.Certificate(
            subject = certificate.subject,
            subjectCommonName = certificate.subjectCommonName,
            issuer = certificate.issuer,
            issuerCommonName = certificate.issuerCommonName,
            notBefore = certificate.notBefore,
            notAfter = certificate.notAfter,
            serialNumber = certificate.serialNumber,
            sha256Fingerprint = certificate.sha256Fingerprint,
            keyType = certificate.keyType,
            signatureAlgorithm = certificate.signatureAlgorithm,
            version = certificate.version,
            isCa = certificate.isCa,
        )

        publicKey != null -> NativePemBlockPayload.PublicKey(
            format = publicKey.format.toKeyFormat(),
            keyType = publicKey.keyType,
            sha256Fingerprint = publicKey.sha256Fingerprint,
        )

        privateKey != null -> NativePemBlockPayload.PrivateKey(
            format = privateKey.format.toKeyFormat(),
            encrypted = privateKey.encrypted,
            keyType = privateKey.keyType,
            encryptionAlgorithm = privateKey.encryptionAlgorithm,
            publicSha256Fingerprint = privateKey.publicSha256Fingerprint,
            comment = privateKey.comment,
        )

        malformed != null -> NativePemBlockPayload.Malformed

        else -> NativePemBlockPayload.Opaque
    }
    return NativePemBlock(
        label = label,
        byteLength = byteLength,
        payload = payload,
    )
}

private const val PROTO_KEY_FORMAT_PKCS8 = 1
private const val PROTO_KEY_FORMAT_PKCS1 = 2
private const val PROTO_KEY_FORMAT_SEC1 = 3
private const val PROTO_KEY_FORMAT_SPKI = 4
private const val PROTO_KEY_FORMAT_OPENSSH = 5

private fun Int.toKeyFormat(): NativePemKeyFormat = when (this) {
    PROTO_KEY_FORMAT_PKCS8 -> NativePemKeyFormat.PKCS8
    PROTO_KEY_FORMAT_PKCS1 -> NativePemKeyFormat.PKCS1
    PROTO_KEY_FORMAT_SEC1 -> NativePemKeyFormat.SEC1
    PROTO_KEY_FORMAT_SPKI -> NativePemKeyFormat.SPKI
    PROTO_KEY_FORMAT_OPENSSH -> NativePemKeyFormat.OPENSSH
    else -> NativePemKeyFormat.UNSPECIFIED
}
