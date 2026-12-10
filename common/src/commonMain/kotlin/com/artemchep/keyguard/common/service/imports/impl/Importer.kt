package com.artemchep.keyguard.common.service.imports.impl

import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSink
import com.artemchep.keyguard.common.service.imports.ImportFormat
import com.artemchep.keyguard.common.service.imports.ImportInput
import com.artemchep.keyguard.common.service.imports.ImportResult
import kotlin.time.Instant

/**
 * Reads one file format into an import plan. Implementations stay lenient per
 * record — a record that cannot be represented is a counted skip — and throw
 * only for a file that is not of their format at all.
 */
internal interface Importer {
    val format: ImportFormat

    suspend fun parse(
        input: ImportInput,
        password: Password?,
        now: Instant,
    ): ImportResult

    /**
     * [parse] with the [keys] that unlock a file besides its password. Only
     * a format that reads them overrides it; every other format ignores them.
     */
    suspend fun parse(
        input: ImportInput,
        password: Password?,
        keys: ImportKeys,
        now: Instant,
    ): ImportResult = parse(input, password, now)
}

/**
 * What unlocks a file besides its password. Each format reads at most one
 * of them.
 */
internal class ImportKeys(
    /**
     * The vault's OpenPGP private keys, for a format whose entries are
     * encrypted to them, see [ImportFormat.decryptsWithGpgKeys].
     */
    val gpgPrivateKeys: List<GpgOpenPgpPrivateKey> = emptyList(),
    /**
     * The key file of a KeePass database, see [ImportFormat.unlocksWithKeyFile].
     */
    val keyFile: ImportInput? = null,
)

/**
 * An [Importer] of an archive whose plan carries attachments.
 */
internal interface ImportAttachmentExtractor {
    suspend fun <T> extract(
        input: ImportInput,
        password: Password?,
        keys: ImportKeys,
        refs: Set<String>,
        sink: ImportAttachmentSink<T>,
    ): Map<String, T>
}
