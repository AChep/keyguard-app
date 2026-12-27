package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.model.FileResource
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.test.FakeSshKeyImportService
import com.artemchep.keyguard.common.service.crypto.SshKeyImportService
import com.artemchep.keyguard.common.service.imports.impl.ImportServiceImpl
import com.artemchep.keyguard.common.service.logging.LogRepositoryBridge
import com.artemchep.keyguard.common.service.serialization.createApplicationJson
import com.artemchep.keyguard.common.service.text.TextService
import com.artemchep.keyguard.common.service.text.impl.Base32ServiceImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.common.service.tld.TldService
import com.artemchep.keyguard.common.service.tld.impl.TldServiceImpl
import com.artemchep.keyguard.crypto.NativeCipherEncryptor
import com.artemchep.keyguard.crypto.NativeCryptoGenerator
import com.artemchep.keyguard.crypto.NativeGpgOpenPgpService
import com.artemchep.keyguard.crypto.PrivateTemporaryDirProvider
import com.artemchep.keyguard.feature.environments.isWritable
import com.artemchep.keyguard.util.io.LocalPath
import com.artemchep.keyguard.util.io.toSource
import com.artemchep.keyguard.util.webauthn.crypto.NativePasskeyCrypto
import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.io.Buffer
import kotlinx.io.Source
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.files.SystemTemporaryDirectory

internal val IMPORT_TEST_NOW = Instant.fromEpochSeconds(1_700_000_000)

/**
 * An in-memory file to import.
 */
internal class BytesImportInput(
    private val bytes: ByteArray,
    override val name: String? = null,
) : ImportInput {
    constructor(text: String) : this(text.encodeToByteArray())

    override fun open(): Source = Buffer().apply {
        write(bytes)
    }
}

/**
 * A fresh temporary directory, created on first use, so tests do not
 * depend on the platform's private storage.
 */
internal fun importTestTemporaryDirProvider(): PrivateTemporaryDirProvider {
    val directory by lazy {
        Path(SystemTemporaryDirectory, "keyguard-import-test-${Random.nextLong()}")
            .also(SystemFileSystem::createDirectories)
    }
    return PrivateTemporaryDirProvider { LocalPath(directory.toString()) }
}

/**
 * A TLD service that reads its public suffix list from [publicSuffixList];
 * by default, a list of just the suffixes the import tests use, so that
 * they do not depend on the bundled one.
 */
internal fun importTestTldService(
    publicSuffixList: suspend () -> Source = {
        listOf("com", "net", "org").joinToString("\n", postfix = "\n").toSource()
    },
): TldService = TldServiceImpl(
    textService = object : TextService {
        override suspend fun readFromResources(
            fileResource: FileResource,
        ): Source {
            require(fileResource == FileResource.publicSuffixList)
            return publicSuffixList()
        }

        override fun readFromFile(uri: String): Source = error("Not used by the import tests.")
    },
    logRepository = LogRepositoryBridge(emptyList()),
)

internal fun importTestService(
    sshKeyImportService: SshKeyImportService = FakeSshKeyImportService(),
    tldService: TldService = importTestTldService(),
) = ImportServiceImpl(
    cryptoGenerator = NativeCryptoGenerator(),
    cipherEncryptor = NativeCipherEncryptor(
        cryptoGenerator = NativeCryptoGenerator(),
        base64Service = Base64ServiceImpl(),
    ),
    sshKeyImportService = sshKeyImportService,
    passkeyCrypto = NativePasskeyCrypto,
    temporaryDirProvider = importTestTemporaryDirProvider(),
    gpgOpenPgpService = NativeGpgOpenPgpService(),
    tldService = tldService,
    base32Service = Base32ServiceImpl(),
    base64Service = Base64ServiceImpl(),
    json = createApplicationJson(),
)

/**
 * Opens [input] as [format] and parses its only snapshot.
 */
internal suspend fun ImportService.parse(
    format: ImportFormatId,
    input: ImportInput,
    password: Password? = null,
    gpgPrivateKeys: List<GpgOpenPgpPrivateKey> = emptyList(),
    now: Instant,
): ImportResult = open(format, input, password, gpgPrivateKeys)
    .parse(snapshotId = null, now = now)

/**
 * Opens [input] as [format] and extracts the [refs] of its plan.
 */
internal suspend fun <T> ImportService.extractAttachments(
    format: ImportFormatId,
    input: ImportInput,
    password: Password?,
    refs: Set<String>,
    sink: ImportAttachmentSink<T>,
): Map<String, T> = open(format, input, password)
    .extract(refs, sink)

internal suspend fun parseImport(
    format: ImportFormatId,
    text: String,
    password: String? = null,
    sshKeyImportService: SshKeyImportService = FakeSshKeyImportService(),
): ImportResult = importTestService(sshKeyImportService).parse(
    format = format,
    input = BytesImportInput(text),
    password = password?.let(::Password),
    now = IMPORT_TEST_NOW,
)

internal suspend fun parseImportPlan(
    format: ImportFormatId,
    text: String,
    password: String? = null,
    sshKeyImportService: SshKeyImportService = FakeSshKeyImportService(),
): ImportPlan {
    val result = parseImport(format, text, password, sshKeyImportService)
    return assertIs<ImportResult.Success>(result).plan
}

/**
 * The rules the vault enforces on a create request, which a planned item must
 * already satisfy: no ownership (the commit fills it in), the flags the vault
 * rejects a request without, a concrete type, and an environment it writes.
 */
internal fun assertVaultStorable(
    request: CreateRequest,
) {
    assertNull(request.ownership)
    assertNull(request.ownership2)
    assertNotNull(request.favorite)
    assertNotNull(request.reprompt)
    assertNotNull(request.type)
    assertEquals(IMPORT_TEST_NOW, request.now)
    request.fields.forEach { field ->
        assertNotNull(field.name)
        // AddCipher builds every item before saving the batch. A single invalid
        // custom field would prevent all of the selected items from being saved.
        when (field.type) {
            DSecret.Field.Type.Text,
            DSecret.Field.Type.Hidden,
            -> assertNotNull(field.value)

            DSecret.Field.Type.Boolean -> assertNotNull(field.value?.toBooleanStrictOrNull())
            DSecret.Field.Type.Linked -> assertNotNull(field.linkedId)
        }
    }
    if (request.type == DSecret.Type.Environment) {
        assertTrue(assertNotNull(request.environment).isWritable())
    }
}

/** The path of each planned folder, from the root, in plan order. */
internal fun ImportPlan.folderPaths(): List<String> {
    val byKey = folders.associateBy { it.key }
    return folders.map { folder ->
        generateSequence(folder) { it.parentKey?.let(byKey::getValue) }
            .map { it.title }
            .toList()
            .asReversed()
            .joinToString(separator = "/")
    }
}

internal fun ImportPlan.assertVaultStorable() {
    items.forEach { item ->
        assertVaultStorable(item.request)
    }
    val keys = folders.map { it.key }.toSet()
    items.forEach { item ->
        item.folderKey?.let { key ->
            assertTrue(key in keys, "Unknown folder key $key")
        }
    }
    // Parents precede their children.
    val seen = mutableSetOf<String>()
    folders.forEach { folder ->
        folder.parentKey?.let { parent ->
            assertTrue(parent in seen, "Folder ${folder.key} precedes its parent")
        }
        seen += folder.key
    }
}
