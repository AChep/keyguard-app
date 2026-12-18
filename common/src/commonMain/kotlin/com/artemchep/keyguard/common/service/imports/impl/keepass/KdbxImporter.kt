package com.artemchep.keyguard.common.service.imports.impl.keepass

import app.keemobile.kotpass.database.KeePassDatabase
import app.keemobile.kotpass.database.decode
import app.keemobile.kotpass.database.header.Signature
import app.keemobile.kotpass.database.modifiers.binaries
import app.keemobile.kotpass.errors.CryptoError
import app.keemobile.kotpass.errors.FormatError
import app.keemobile.kotpass.errors.KeyfileError
import app.keemobile.kotpass.models.Group
import com.artemchep.keyguard.common.io.ioRaise
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.model.PasswordStrength
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.common.service.crypto.CryptoGenerator
import com.artemchep.keyguard.common.service.crypto.SshKeyImportService
import com.artemchep.keyguard.common.service.imports.ImportAttachmentSink
import com.artemchep.keyguard.common.service.imports.ImportError
import com.artemchep.keyguard.common.service.imports.ImportFormat
import com.artemchep.keyguard.common.service.imports.ImportInput
import com.artemchep.keyguard.common.service.imports.ImportResult
import com.artemchep.keyguard.common.service.imports.impl.ImportPlanBuilder
import com.artemchep.keyguard.common.service.imports.impl.readBytes
import com.artemchep.keyguard.common.service.imports.impl.startsWith
import com.artemchep.keyguard.common.service.keepass.KeePassUtil
import com.artemchep.keyguard.common.service.keepass.createKeePassCredentials
import com.artemchep.keyguard.common.service.keepass.generateAttachmentUrl
import com.artemchep.keyguard.common.service.keepass.keePassCipherProviders
import com.artemchep.keyguard.common.service.keepass.toPassphraseOrNull
import com.artemchep.keyguard.common.service.text.Base32Service
import com.artemchep.keyguard.common.service.text.Base64Service
import com.artemchep.keyguard.common.usecase.GetPasswordStrength
import com.artemchep.keyguard.platform.icon.normalizeIcon
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.KeePassCipherCodec
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.readRecycleBinUuid
import com.artemchep.keyguard.provider.bitwarden.sync.v2.keepass.codec.readRevisionDate
import kotlin.time.Instant
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.serialization.json.Json

/**
 * `true` if the file starts like a KeePass file of any version.
 */
internal fun ImportInput.isKeePassFile(): Boolean =
    startsWith(Signature.Base.toByteArray())

/**
 * `true` if the file starts like a KDBX file. KeePass 1 files, `.kdb`, share
 * only the first half of its signature.
 */
private fun ImportInput.isKdbxFile(): Boolean =
    startsWith(Signature.Base.toByteArray() + Signature.Secondary.toByteArray())

/**
 * A KeePass database, read the way a KeePass account reads it: the entries
 * go through the account's [KeePassCipherCodec], so an import keeps whatever
 * the account would show, down to the fields Keyguard itself writes.
 *
 * Groups become folders; the root group is the database itself, not a folder
 * in it. The recycle bin is not a folder either: its entries go to the trash.
 * The attachments are read again, and only for the selected items, when the
 * import is committed.
 */
internal class KdbxImporter(
    private val format: ImportFormat,
    private val cryptoGenerator: CryptoGenerator,
    private val base32Service: Base32Service,
    base64Service: Base64Service,
    json: Json,
    private val sshKeyImportService: SshKeyImportService,
) {
    private val cipherCodec = KeePassCipherCodec(
        cryptoGenerator = cryptoGenerator,
        base32Service = base32Service,
        base64Service = base64Service,
        fileService = null,
        pendingUploadCoordinator = null,
        // A planned item carries no strength; the vault rates the password
        // as it writes the item.
        getPasswordStrength = NoPasswordStrength,
        json = json,
    )

    suspend fun parse(
        input: ImportInput,
        password: Password?,
        keyFile: ImportInput?,
        now: Instant,
    ): ImportResult {
        val database = when (val result = decode(input, password, keyFile)) {
            is DecodeResult.Success -> result.database
            is DecodeResult.Failure -> return ImportResult.Failure(result.error)
        }
        val plan = ImportPlanBuilder(format)
        plan(database, plan, now)
        return ImportResult.Success(plan.build())
    }

    suspend fun <T> extract(
        input: ImportInput,
        password: Password?,
        keyFile: ImportInput?,
        refs: Set<String>,
        sink: ImportAttachmentSink<T>,
    ): Map<String, T> {
        val database = when (val result = decode(input, password, keyFile)) {
            is DecodeResult.Success -> result.database
            // The file has changed since the review.
            is DecodeResult.Failure -> throw IOException("The KeePass database can no longer be read.")
        }
        val files = mutableMapOf<String, T>()
        for (binary in database.binaries.values) {
            if (files.size == refs.size) break
            val data = binary.getContent()
            val ref = attachmentRef(data)
            // A binary is stored once, however many entries share it.
            if (ref in refs && ref !in files) {
                files[ref] = sink.write(
                    ref = ref,
                    source = Buffer().apply { write(data) },
                )
            }
        }
        // The commit must fail before it writes anything rather than
        // halfway through.
        check(files.size == refs.size) {
            "${refs.size - files.size} attachments are missing from the database."
        }
        return files
    }

    private suspend fun plan(
        database: KeePassDatabase,
        plan: ImportPlanBuilder,
        now: Instant,
    ) {
        val recycleBinUuid = readRecycleBinUuid(database)
        val binaries = database.binaries
        val previews = mutableMapOf<kotlin.uuid.Uuid, EntryImage>()

        // Iterative rather than recursive: the nesting is the file's to choose.
        val stack = ArrayDeque<Visit>()
        stack += Visit(
            group = database.content.group,
            path = emptyList(),
        )
        while (stack.isNotEmpty()) {
            val visit = stack.removeLast()
            val folderKey = visit.path
                ?.takeIf { it.isNotEmpty() }
                ?.let(plan::folder)
            visit.group.entries.forEach { entry ->
                plan.record(entry.fields.title?.content) {
                    val cipher = cipherCodec.decode(
                        accountId = "",
                        folderId = null,
                        cipherId = entry.uuid.toString(),
                        remote = entry,
                        local = null,
                        revisionDate = readRevisionDate(entry, now),
                        binaries = binaries,
                    )
                    val image = entry.customIconUuid?.let { id ->
                        previews.getOrPut(id) {
                            EntryImage(png = database.content.meta.customIcons[id]?.data?.let(::normalizeIcon))
                        }
                    }
                    plan.keePassItem(
                        cipher = cipher.copy(iconImage = image),
                        now = now,
                        folderKey = folderKey,
                        trashed = visit.path == null,
                        sshKeyImportService = sshKeyImportService,
                    )
                }
            }
            // Reversed, so that the groups are planned in the file's order.
            visit.group.groups.asReversed().forEach { child ->
                stack += Visit(
                    group = child,
                    path = visit.path
                        ?.takeUnless { child.uuid == recycleBinUuid }
                        ?.plus(child.name),
                )
            }
        }
    }

    private class Visit(
        val group: Group,
        /**
         * The folder path of the group, or `null` for the recycle bin and
         * the groups in it: no folders, their entries go to the trash.
         */
        val path: List<String>?,
    )

    private fun decode(
        input: ImportInput,
        password: Password?,
        keyFile: ImportInput?,
    ): DecodeResult {
        val passphrase = password?.value?.toPassphraseOrNull()
        val unopenable = when {
            // A KeePass 1 database.
            !input.isKdbxFile() -> ImportError.UnsupportedVersion
            passphrase == null && keyFile == null -> ImportError.PasswordRequired
            else -> null
        }
        if (unopenable != null) {
            return DecodeResult.Failure(unopenable)
        }
        return try {
            val keyData = keyFile?.readBytes()
            val credentials = try {
                createKeePassCredentials(
                    passphrase = passphrase,
                    keyData = keyData,
                )
            } finally {
                keyData?.fill(0)
            }
            val database = input.open().use { source ->
                KeePassDatabase.decode(
                    source = source,
                    credentials = credentials,
                    cipherProviders = keePassCipherProviders,
                )
            }
            DecodeResult.Success(database)
        } catch (_: CryptoError.InvalidKey) {
            DecodeResult.Failure(ImportError.WrongPassword)
        } catch (_: KeyfileError) {
            // A key file that is not one KeePass reads, rather than the wrong one.
            DecodeResult.Failure(ImportError.WrongPassword)
        } catch (_: CryptoError.AlgorithmUnavailable) {
            DecodeResult.Failure(ImportError.UnsupportedEncryption)
        } catch (_: FormatError.UnsupportedVersion) {
            DecodeResult.Failure(ImportError.UnsupportedVersion)
        }
    }

    private sealed interface DecodeResult {
        class Success(val database: KeePassDatabase) : DecodeResult

        class Failure(val error: ImportError) : DecodeResult
    }

    /**
     * The ref of an attachment, the same URL the [cipherCodec] gives it, so
     * that a plan and its extraction agree.
     */
    private suspend fun attachmentRef(data: ByteArray): String =
        KeePassUtil.generateAttachmentUrl(
            data = data,
            cryptoGenerator = cryptoGenerator,
            base32Service = base32Service,
        )
}

private object NoPasswordStrength : GetPasswordStrength {
    override fun invoke(password: String) = ioRaise<PasswordStrength>(
        UnsupportedOperationException("An import does not rate passwords."),
    )
}
