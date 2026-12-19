package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.FileResource
import com.artemchep.keyguard.common.model.Password
import com.artemchep.keyguard.common.service.crypto.GpgOpenPgpPrivateKey
import com.artemchep.keyguard.crypto.NativeSshKeyImportService
import com.artemchep.keyguard.res.Res
import com.artemchep.keyguard.util.io.toSource
import java.nio.file.Path
import kotlin.test.assertIs
import kotlinx.io.Source
import kotlinx.io.readString
import org.jetbrains.compose.resources.ExperimentalResourceApi

/**
 * The files of `resources/import-corpus`, written by real exporters, and what
 * its `manifest.tsv` says each must import as. The README there says how each
 * file was made and how to regenerate them.
 */
internal object ImportCorpus {
    const val NONE = "-"
    const val RESULT_SUCCESS = "SUCCESS"

    const val MANIFEST = "manifest.tsv"
    const val PROVENANCE = "provenance.tsv"
    const val CHECKSUMS = "checksums.sha256"
    val EXPORT_DIRECTORIES = listOf("bitwarden", "keepassxc", "keyguard", "pass")

    /** The private keys that decrypt the pass stores, by file name. */
    const val PASS_KEY_ED25519 = "ed25519.asc"
    const val PASS_KEY_RSA = "rsa3072.asc"

    private const val ROOT = "import-corpus"
    private const val PASS_KEYS = "pass-keys"

    private val service = importTestService(
        sshKeyImportService = NativeSshKeyImportService,
        tldService = importTestTldService(::bundledPublicSuffixList),
    )

    fun manifestRows(): List<Map<String, String>> = tsv(MANIFEST)

    fun manifestRow(id: String): Map<String, String> = manifestRows()
        .single { it.getValue("id") == id }

    fun tsv(path: String): List<Map<String, String>> {
        val lines = text(path).lines().filter { it.isNotBlank() }
        val header = lines.first().split('\t')
        return lines.drop(1).map { line ->
            val values = line.split('\t')
            require(values.size == header.size) { "Malformed $path line: $line" }
            header.zip(values).toMap()
        }
    }

    /**
     * Parses the file of the manifest [row] with its password, unless an
     * other [password] is given, and with every key of `pass-keys`, which
     * only a format that decrypts with GPG keys reads, unless other
     * [gpgPrivateKeys] are given.
     */
    suspend fun parse(
        row: Map<String, String>,
        password: String? = row.getValue("password").takeUnless { it == NONE },
        gpgPrivateKeys: List<GpgOpenPgpPrivateKey> = passKeys(PASS_KEY_ED25519, PASS_KEY_RSA),
    ): ImportResult = service.parse(
        format = ImportFormatId.valueOf(row.getValue("format")),
        input = BytesImportInput(bytes(row.getValue("resource"))),
        password = password?.let(::Password),
        gpgPrivateKeys = gpgPrivateKeys,
        now = IMPORT_TEST_NOW,
    )

    /** The private keys of `pass-keys` called [names]. */
    fun passKeys(vararg names: String): List<GpgOpenPgpPrivateKey> = names.map { name ->
        GpgOpenPgpPrivateKey(text("$PASS_KEYS/$name"))
    }

    suspend fun successPlan(id: String): ImportPlan {
        val result = parse(manifestRow(id))
        return assertIs<ImportResult.Success>(result, "$id: $result").plan
    }

    /**
     * The text of every one of the [refs] of the corpus file [id].
     */
    suspend fun extractAttachments(
        id: String,
        refs: Set<String>,
    ): Map<String, String> {
        val row = manifestRow(id)
        return service.extractAttachments(
            format = ImportFormatId.valueOf(row.getValue("format")),
            input = BytesImportInput(bytes(row.getValue("resource"))),
            password = row.getValue("password").takeUnless { it == NONE }?.let(::Password),
            refs = refs,
        ) { _, source -> source.readString() }
    }

    /** The directory of the corpus, for listing the files in it. */
    fun root(): Path = Path.of(
        requireNotNull(javaClass.classLoader.getResource("$ROOT/$MANIFEST")).toURI(),
    ).parent

    fun bytes(path: String): ByteArray = javaClass.classLoader
        .getResourceAsStream("$ROOT/$path")
        .let { requireNotNull(it) { "Missing corpus resource $path" } }
        .use { it.readBytes() }

    fun text(path: String): String = bytes(path).decodeToString()
}

/**
 * The bundled public suffix list, as the app reads it.
 */
@OptIn(ExperimentalResourceApi::class)
private suspend fun bundledPublicSuffixList(): Source =
    Res.readBytes(FileResource.publicSuffixList.name).toSource()
