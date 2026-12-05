package com.artemchep.keyguard.common.service.crypto

import kotlin.time.Instant

interface PemParser {
    fun parse(
        data: ByteArray,
        maxBlocks: Int = DEFAULT_MAX_BLOCKS,
    ): PemParseResult

    companion object {
        const val DEFAULT_MAX_BLOCKS: Int = 64
    }
}

sealed interface PemParseResult {
    data class Success(
        val blocks: List<PemBlock>,
        val skippedBlocks: Int = 0,
    ) : PemParseResult

    data object Empty : PemParseResult

    data object Unsupported : PemParseResult

    data object Invalid : PemParseResult
}

enum class PemKeyFormat {
    UNSPECIFIED,
    PKCS8,
    PKCS1,
    SEC1,
    SPKI,
    OPENSSH,
}

sealed interface PemBlock {
    val label: String
    val byteLength: Int

    data class Certificate(
        override val label: String,
        override val byteLength: Int,
        val subject: String,
        val subjectCommonName: String?,
        val issuer: String,
        val issuerCommonName: String?,
        val notBefore: Instant,
        val notAfter: Instant,
        val serialNumberHex: String?,
        val sha256FingerprintHex: String?,
        val keyType: String?,
        val signatureAlgorithm: String?,
        val version: Int?,
        val isCa: Boolean,
    ) : PemBlock

    data class PublicKey(
        override val label: String,
        override val byteLength: Int,
        val format: PemKeyFormat,
        val keyType: String?,
        val sha256FingerprintHex: String?,
    ) : PemBlock

    data class PrivateKey(
        override val label: String,
        override val byteLength: Int,
        val format: PemKeyFormat,
        val encrypted: Boolean,
        val keyType: String?,
        val encryptionAlgorithm: String?,
        val publicSha256FingerprintHex: String?,
        val comment: String?,
    ) : PemBlock

    data class Opaque(
        override val label: String,
        override val byteLength: Int,
    ) : PemBlock

    data class Malformed(
        override val label: String,
        override val byteLength: Int,
    ) : PemBlock
}

object PemParserUnsupported : PemParser {
    override fun parse(
        data: ByteArray,
        maxBlocks: Int,
    ): PemParseResult = PemParseResult.Unsupported
}
