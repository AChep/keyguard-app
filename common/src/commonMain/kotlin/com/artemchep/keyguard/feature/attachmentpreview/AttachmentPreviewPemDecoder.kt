package com.artemchep.keyguard.feature.attachmentpreview

import androidx.compose.ui.unit.dp
import com.artemchep.keyguard.common.service.crypto.PemBlock
import com.artemchep.keyguard.common.service.crypto.PemKeyFormat
import com.artemchep.keyguard.common.service.crypto.PemParseResult
import com.artemchep.keyguard.common.service.crypto.PemParser
import com.artemchep.keyguard.common.usecase.CopyText
import com.artemchep.keyguard.common.usecase.DateFormatter
import com.artemchep.keyguard.feature.filepicker.humanReadableByteCountBin
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.res.Res
import org.jetbrains.compose.resources.StringResource
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Previews RFC 7468 / RFC 1421 PEM attachments by inspecting each encapsulated
 * block (X.509 certificates, public keys, encrypted/unencrypted private keys,
 * and opaque blocks). Encrypted private keys need no passphrase: only
 * unencrypted metadata is shown.
 *
 * Files that contain no valid PEM blocks fall back to plain text preview.
 */
internal class AttachmentPreviewPemDecoder(
    private val parser: PemParser,
    private val dateFormatter: DateFormatter,
    private val translator: TranslatorScope,
    private val clock: Clock = Clock.System,
) {
    suspend fun decode(
        fileName: String,
        bytes: ByteArray,
        copyText: CopyText,
    ): AttachmentPreviewContent {
        val text = decodeTextPreview(
            fileName = fileName,
            bytes = bytes,
            copyText = copyText,
        )
        val result = parser.parse(bytes) as? PemParseResult.Success
        if (result == null || result.blocks.isEmpty()) {
            return text
        }

        val source = text as? AttachmentPreviewContent.Text
        val items = translator.createPemPreviewItems(
            result = result,
            now = clock.now(),
        )
        return AttachmentPreviewContent.Pem(
            items = items,
            source = source?.code,
            onCopy = source?.onCopy,
        )
    }

    private suspend fun TranslatorScope.createPemPreviewItems(
        result: PemParseResult.Success,
        now: Instant,
    ): List<VaultViewItem> = buildList {
        if (result.skippedBlocks > 0) {
            this += VaultViewItem.Info(
                id = "pem.skipped",
                name = translate(
                    Res.plurals.attachment_preview_pem_skipped_blocks_plural,
                    result.skippedBlocks,
                    result.skippedBlocks,
                ),
            )
        }
        result.blocks.forEachIndexed { index, block ->
            val idPrefix = "pem.$index"
            this += when (block) {
                is PemBlock.Certificate -> createCertificateItems(
                    block = block,
                    idPrefix = idPrefix,
                    now = now,
                )

                is PemBlock.PublicKey -> createPublicKeyItems(
                    block = block,
                    idPrefix = idPrefix,
                )

                is PemBlock.PrivateKey -> createPrivateKeyItems(
                    block = block,
                    idPrefix = idPrefix,
                )

                is PemBlock.Opaque -> createOpaqueItems(
                    block = block,
                    idPrefix = idPrefix,
                )

                is PemBlock.Malformed -> createMalformedItems(
                    block = block,
                    idPrefix = idPrefix,
                )
            }
        }
    }

    private suspend fun TranslatorScope.createCertificateItems(
        block: PemBlock.Certificate,
        idPrefix: String,
        now: Instant,
    ): List<VaultViewItem> = buildList {
        addSection(idPrefix, Res.string.attachment_preview_pem_certificate, block.subjectCommonName)
        when {
            now > block.notAfter -> {
                this += VaultViewItem.Info(
                    id = "$idPrefix.expired",
                    name = translate(Res.string.expired),
                    message = translate(Res.string.attachment_preview_pem_status_expired_text),
                )
            }

            now < block.notBefore -> {
                this += VaultViewItem.Info(
                    id = "$idPrefix.notYetValid",
                    name = translate(Res.string.attachment_preview_pem_status_not_yet_valid_title),
                    message = translate(Res.string.attachment_preview_pem_status_not_yet_valid_text),
                )
            }
        }
        addDetails(idPrefix) {
            addRow(Res.string.client_certificate_subject, block.subject.takeIf { it.isNotBlank() })
            addRow(Res.string.addaccount_mutual_tls_issuer_label, block.issuer.takeIf { it.isNotBlank() })
            addRow(Res.string.valid_from, dateFormatter.formatDate(block.notBefore))
            addRow(Res.string.expires, dateFormatter.formatDate(block.notAfter))
            addRow(Res.string.key_type, block.keyType)
            addRow(Res.string.attachment_preview_pem_signature_algorithm, block.signatureAlgorithm)
            addRow(Res.string.client_certificate_serial_number, block.serialNumberHex?.chunkedColonHex())
            addRow(Res.string.client_certificate_fingerprint_sha256, block.sha256FingerprintHex?.chunkedColonHex())
            addRow(
                Res.string.attachment_preview_pem_version,
                block.version?.let { translate(Res.string.attachment_preview_pem_version_value, it) },
            )
            addRow(Res.string.attachment_preview_pem_ca, if (block.isCa) translate(Res.string.yes) else null)
        }
    }

    private suspend fun TranslatorScope.createPublicKeyItems(
        block: PemBlock.PublicKey,
        idPrefix: String,
    ): List<VaultViewItem> = buildList {
        addSection(idPrefix, Res.string.public_key, block.keyType)
        addDetails(idPrefix) {
            addRow(Res.string.attachment_preview_pem_format, block.format.displayNameOrNull())
            addRow(Res.string.key_type, block.keyType)
            addRow(
                Res.string.attachment_preview_pem_public_key_fingerprint_sha256,
                block.sha256FingerprintHex?.formatFingerprintForDisplay(),
            )
        }
    }

    private suspend fun TranslatorScope.createPrivateKeyItems(
        block: PemBlock.PrivateKey,
        idPrefix: String,
    ): List<VaultViewItem> = buildList {
        addSection(idPrefix, Res.string.private_key, block.keyType)
        if (!block.encrypted) {
            this += VaultViewItem.Info(
                id = "$idPrefix.unencrypted",
                name = translate(Res.string.attachment_preview_pem_status_unencrypted_private_key_title),
                message = translate(Res.string.attachment_preview_pem_status_unencrypted_private_key_text),
            )
        }
        val encryption = when {
            !block.encrypted -> translate(Res.string.attachment_preview_pem_unencrypted)
            block.encryptionAlgorithm != null -> translate(
                Res.string.attachment_preview_pem_encrypted_with_algorithm,
                block.encryptionAlgorithm,
            )

            else -> translate(Res.string.attachment_preview_pem_encrypted)
        }
        addDetails(idPrefix) {
            addRow(Res.string.attachment_preview_pem_format, block.format.displayNameOrNull())
            addRow(Res.string.key_type, block.keyType)
            addRow(Res.string.encryption, encryption)
            addRow(
                Res.string.attachment_preview_pem_public_key_fingerprint_sha256,
                block.publicSha256FingerprintHex?.formatFingerprintForDisplay(),
            )
            addRow(Res.string.attachment_preview_pem_comment, block.comment)
        }
    }

    private suspend fun TranslatorScope.createOpaqueItems(
        block: PemBlock.Opaque,
        idPrefix: String,
    ): List<VaultViewItem> = buildList {
        addSection(idPrefix, block.label)
        addDetails(idPrefix) {
            addRow(Res.string.attachment_preview_pem_size, humanReadableByteCountBin(block.byteLength.toLong()))
        }
    }

    private suspend fun TranslatorScope.createMalformedItems(
        block: PemBlock.Malformed,
        idPrefix: String,
    ): List<VaultViewItem> = buildList {
        addSection(idPrefix, block.label)
        this += VaultViewItem.Info(
            id = "$idPrefix.malformed",
            name = translate(Res.string.attachment_preview_pem_block_malformed_title),
            message = translate(Res.string.attachment_preview_pem_block_malformed_text),
        )
    }

    /** Adds a section titled `kind · detail`, or just `kind` without a detail. */
    private suspend fun MutableList<VaultViewItem>.addSection(
        idPrefix: String,
        kind: StringResource,
        detail: String?,
    ) {
        val kindTitle = translator.translate(kind)
        val text = detail
            ?.let { translator.translate(Res.string.attachment_preview_pem_block_title, kindTitle, it) }
            ?: kindTitle
        addSection(idPrefix, text)
    }

    private fun MutableList<VaultViewItem>.addSection(
        idPrefix: String,
        text: String,
    ) {
        this += VaultViewItem.Section(
            id = "$idPrefix.section",
            text = text,
        )
    }

    /** Adds a details table, unless it has no rows. */
    private suspend fun MutableList<VaultViewItem>.addDetails(
        idPrefix: String,
        block: suspend MutableList<VaultViewItem.Table.Row>.() -> Unit,
    ) {
        val rows = mutableListOf<VaultViewItem.Table.Row>().apply { block() }
        if (rows.isNotEmpty()) {
            this += VaultViewItem.Table(
                id = "$idPrefix.details",
                elevation = 1.dp,
                rows = rows,
            )
        }
    }

    /** Adds a row, unless its [value] is absent. */
    private suspend fun MutableList<VaultViewItem.Table.Row>.addRow(
        title: StringResource,
        value: String?,
    ) {
        if (value != null) {
            this += VaultViewItem.Table.Row(
                title = translator.translate(title),
                value = value,
            )
        }
    }
}

private fun PemKeyFormat.displayNameOrNull(): String? = when (this) {
    PemKeyFormat.UNSPECIFIED -> null
    PemKeyFormat.PKCS8 -> "PKCS#8"
    PemKeyFormat.PKCS1 -> "PKCS#1"
    PemKeyFormat.SEC1 -> "SEC1"
    PemKeyFormat.SPKI -> "SPKI"
    PemKeyFormat.OPENSSH -> "OpenSSH"
}

private const val COLON_HEX_GROUP_BYTES = 4

private fun String.formatFingerprintForDisplay(): String =
    if (startsWith("SHA256:")) this else chunkedColonHex()

private fun String.chunkedColonHex(): String = buildString(length) {
    var colons = 0
    for (ch in this@chunkedColonHex) {
        if (ch == ':') {
            colons++
            append(if (colons % COLON_HEX_GROUP_BYTES == 0) ' ' else ':')
        } else {
            append(ch)
        }
    }
}
