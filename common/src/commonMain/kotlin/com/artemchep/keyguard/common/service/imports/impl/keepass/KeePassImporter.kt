package com.artemchep.keyguard.common.service.imports.impl.keepass

import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.SshKeyImportService
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSink
import com.artemchep.keyguard.common.service.imports.ImportFormat
import com.artemchep.keyguard.common.service.imports.ImportFormatId
import com.artemchep.keyguard.common.service.imports.ImportInput
import com.artemchep.keyguard.common.service.imports.ImportResult
import com.artemchep.keyguard.common.service.imports.impl.IMPORT_EXTENSION_CSV
import com.artemchep.keyguard.common.service.imports.impl.ImportAttachmentExtractor
import com.artemchep.keyguard.common.service.imports.impl.ImportKeys
import com.artemchep.keyguard.common.service.imports.impl.Importer
import com.artemchep.keyguard.common.service.imports.impl.keepassxc.KeePassXcCsvImporter
import com.artemchep.keyguard.common.service.text.Base32Service
import com.artemchep.keyguard.common.service.text.Base64Service
import kotlin.time.Instant
import kotlinx.serialization.json.Json

private const val IMPORT_EXTENSION_KDBX = "kdbx"

/**
 * KeePass, in either of its files: the database itself, told apart by its
 * KDBX signature, or the CSV export of KeePassXC.
 */
internal class KeePassImporter(
    cryptoGenerator: CryptoGenerator,
    base32Service: Base32Service,
    base64Service: Base64Service,
    json: Json,
    sshKeyImportService: SshKeyImportService,
) : Importer, ImportAttachmentExtractor {
    override val format = ImportFormat(
        id = ImportFormatId.KeePass,
        title = "KeePass",
        aliases = listOf("KeePassXC", "KeePassDX", "Strongbox"),
        extensions = listOf(IMPORT_EXTENSION_KDBX, IMPORT_EXTENSION_CSV),
        unlocksWithKeyFile = true,
    )

    private val kdbx = KdbxImporter(
        format = format,
        cryptoGenerator = cryptoGenerator,
        base32Service = base32Service,
        base64Service = base64Service,
        json = json,
        sshKeyImportService = sshKeyImportService,
    )

    private val csv = KeePassXcCsvImporter(
        format = format,
    )

    override suspend fun parse(
        input: ImportInput,
        password: Password?,
        now: Instant,
    ): ImportResult = parse(input, password, ImportKeys(), now)

    override suspend fun parse(
        input: ImportInput,
        password: Password?,
        keys: ImportKeys,
        now: Instant,
    ): ImportResult = if (input.isKeePassFile()) {
        kdbx.parse(input, password, keys.keyFile, now)
    } else {
        csv.parse(input, password, now)
    }

    // Only a database plan has attachments.
    override suspend fun <T> extract(
        input: ImportInput,
        password: Password?,
        keys: ImportKeys,
        refs: Set<String>,
        sink: ImportAttachmentSink<T>,
    ): Map<String, T> = kdbx.extract(input, password, keys.keyFile, refs, sink)
}
