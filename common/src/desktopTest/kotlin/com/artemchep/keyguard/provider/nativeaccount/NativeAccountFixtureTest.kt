package com.artemchep.keyguard.provider.nativeaccount

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.core.store.bitwarden.BitwardenFolder
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.core.store.bitwarden.NativeAccountToken
import com.artemchep.keyguard.core.store.bitwarden.NativeAttachmentDownloads
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.keyguard.sync.openDriver
import com.artemchep.keyguard.provider.nativeaccount.blob.nativeBlobIdOf
import com.artemchep.keyguard.provider.nativeaccount.keys.NativeKeyWrapping
import com.artemchep.keyguard.provider.nativeaccount.keys.NoNativeHardwareKey
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeAccountRows
import com.artemchep.keyguard.provider.nativeaccount.save.NativeChange
import com.artemchep.keyguard.provider.nativeaccount.save.NativePartChange
import com.artemchep.keyguard.provider.nativeaccount.store.NativeAccountStore
import com.artemchep.keyguard.util.io.toKotlinxIoPath
import kotlinx.coroutines.runBlocking
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.long
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.encoding.Base64
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The format 1 fixture holds the protocol tables
 * of one small private account, the rows they gave and its blob
 * files. Loaded into an empty database, a rebuild must give exactly those rows, with the same
 * ids and facts, and each file must open to the bytes it was made from.
 * [NativeAccountFixtureDumpTool] made it, and makes it again only on purpose.
 */
class NativeAccountFixtureTest {
    @Test
    fun `the fixture loaded into an empty database rebuilds to the same rows and facts`() {
        val text = checkNotNull(javaClass.getResource(NATIVE_FIXTURE_RESOURCE)) { "The fixture is missing." }.readText()
        val dump = NativeFixtureJson.decodeFromString(NativeFixtureDump.serializer(), text)
        val token = NativeFixtureJson.decodeFromString(NativeAccountToken.serializer(), dump.token)

        assertEquals(1uL, token.format)
        assertEquals(NativeAttachmentDownloads.UpTo4MiB, token.attachmentDownloads)
        val driver = openDriver()
        Database.Schema.create(driver)
        val database = createUploadTestDatabase(driver)
        database.accountQueries.insert(accountId = token.id, data = token)
        loadNativeTables(driver, dump.tables)
        val primitives = testNativeFactory().primitives
        database.transaction {
            NativeAccountRows(database, NativeAccountStore(database, token, primitives), primitives)
                .rebuild(Instant.fromEpochMilliseconds(dump.now))
        }

        val rebuilt = nativeSnapshot(driver, token.id)
        assertEquals(dump.snapshot.keys, rebuilt.keys)
        dump.snapshot.forEach { (key, expected) ->
            assertEquals(expected, rebuilt[key], "The fixture's $key differ.")
        }
        // The keys at rest open with the fixture's password.
        val wrapping = NativeKeyWrapping(NoNativeHardwareKey())
        assertNotNull(wrapping.openSigningSeed(token, dump.password)).close()
        checkFiles(database, token.id, dump.blobs)
    }

    /**
     * The fixture's blob files, loaded into a blob directory: the rows list each of them, and
     * each file an item lists opens, under the key its row holds, to the bytes it was made from.
     */
    private fun checkFiles(
        database: Database,
        accountId: String,
        files: Map<String, String>,
    ) = runBlocking {
        val blobs = testNativeBlobStore(SerializedTestDatabaseManager(database))
        val directory = Path.of(blobs.blobDirectory(accountId).path.toKotlinxIoPath().toString())
        Files.createDirectories(directory)
        files.forEach { (name, base64) -> Files.write(directory.resolve(name), Base64.decode(base64)) }

        val rows = database.nativeBlobQueries.getByAccountId(accountId).executeAsList()
            .mapTo(mutableSetOf()) { Id.of(it.blobId).toString() }
        assertEquals(FIXTURE_FILES.size, files.size, "Each file sealed, the one taken out too.")
        assertEquals(files.keys, rows, "A row for each blob file.")
        val attachments = database.cipherQueries.get().executeAsList()
            .filter { it.accountId == accountId }
            .flatMap { it.data_.attachments }
            .map { assertIs<BitwardenCipher.Attachment.Remote>(it) }
        assertEquals(FIXTURE_FILES.keys - FIXTURE_TAKEN_OUT, attachments.mapTo(mutableSetOf()) { it.fileName })
        attachments.forEach { attachment ->
            val blobId = checkNotNull(nativeBlobIdOf(attachment.url))
            assertTrue(blobId.toString() in rows, "The rows list the blob of ${attachment.fileName}.")
            val key = Base64.decode(checkNotNull(attachment.keyBase64))
            val opened = Buffer()
            blobs.open(accountId, blobId, key).use { source ->
                while (source.readAtMostTo(opened, 8_192) != -1L) Unit
            }
            assertContentEquals(FIXTURE_FILES.getValue(attachment.fileName), opened.readByteArray())
        }
    }
}

/**
 * The `:common:nativeAccountFixture` task sets [OUTPUT_PROPERTY] to the output directory. Ordinary
 * tests leave the checked-in fixture untouched. Regeneration replaces every id.
 */
class NativeAccountFixtureDumpTool {
    @Test
    fun `make the fixture`() {
        val output = System.getProperty(OUTPUT_PROPERTY)
        if (output.isNullOrEmpty()) {
            println("Skipped: set $OUTPUT_PROPERTY to make the fixture again.")
            return
        }
        val account = newTestNativeAccount(name = "Fixture", password = FIXTURE_PASSWORD)
        build(account)
        val blobs = files(account)
        val token = account.database.accountQueries.getByAccountId(account.accountId).executeAsOne().data_
            as NativeAccountToken
        val dump = NativeFixtureDump(
            password = FIXTURE_PASSWORD,
            token = NativeFixtureJson.encodeToString(NativeAccountToken.serializer(), token),
            now = account.now.toEpochMilliseconds(),
            tables = dumpNativeTables(account.driver, account.accountId),
            snapshot = account.snapshot(),
            blobs = blobs,
        )
        val file = File(output, NATIVE_FIXTURE_RESOURCE.removePrefix("/"))
        file.parentFile.mkdirs()
        file.writeText(NativeFixtureJson.encodeToString(NativeFixtureDump.serializer(), dump) + "\n")
        println("Wrote ${file.absolutePath}: ${account.count("nativeEntry")} entries.")
    }

    /**
     * About twenty items of every kind, lists with orders, a folder, a favourite, a deleted
     * part, an entry that only deletes, a split change, a purged item and an erased payload;
     * then an item with files, see [files].
     */
    private fun build(account: NativeTestAccount) {
        val rows = items(account)
        changes(account, rows)
    }

    /**
     * One item with files sealed through the blob store, the large one of two pieces, and one
     * of them taken out again: its blob stays while its payload is held. Gives each blob file
     * as the fixture keeps it, by its name, in base64.
     */
    private fun files(account: NativeTestAccount): Map<String, String> = runBlocking {
        val blobs = testNativeBlobStore(SerializedTestDatabaseManager(account.database))
        val sealed = FIXTURE_FILES.map { (name, bytes) ->
            name to blobs.seal(account.accountId, Buffer().apply { write(bytes) })
        }
        val row = noteRow("Files").copy(
            attachments = sealed.map { (name, blob) ->
                BitwardenCipher.Attachment.Remote(
                    id = newCipherId(),
                    url = blob.url,
                    fileName = name,
                    keyBase64 = blob.keyBase64,
                    size = blob.fileSize,
                )
            },
        )
        account.add(row)
        blobs.release(sealed.map { it.second })
        sealed.forEach { (_, blob) -> blob.fileKey.fill(0) }
        val takenOut = checkNotNull(account.cipher(row.cipherId)).data_.attachments
            .filterIsInstance<BitwardenCipher.Attachment.Remote>()
            .single { it.fileName == FIXTURE_TAKEN_OUT }
        account.saved(
            NativeChange.Parts(row.cipherId, listOf(NativePartChange.Delete("/attachments/${takenOut.id}"))),
        )
        val directory = Path.of(blobs.blobDirectory(account.accountId).path.toKotlinxIoPath().toString())
        Files.list(directory).use { paths ->
            paths.toList().associate { it.fileName.toString() to Base64.encode(Files.readAllBytes(it)) }
        }.toSortedMap()
    }

    /** The folder, the collection's name and the items, of every kind, some in the folder. */
    private fun items(account: NativeTestAccount): List<BitwardenCipher> {
        val ids = ItemIds(account.primitives)
        val folderId = newCipherId()
        account.saved(
            NativeChange.NewFolder(
                BitwardenFolder(
                    accountId = "",
                    folderId = folderId,
                    revisionDate = TEST_NOW,
                    service = BitwardenService(),
                    name = "Work",
                ),
            ),
        )
        account.saved(NativeChange.CollectionName(account.collection.toString(), "Personal"))
        val clock = account.now.toEpochMilliseconds().toULong()
        val rows = listOf(fullRow(ids, clock, folderId = folderId)) +
            List(4) { index ->
                loginRow(
                    "Login $index",
                    uris = List(index + 1) { at -> uri("https://$at.example$index", ids.drawn(clock + at.toULong())) },
                )
            } +
            List(5) { noteRow("Note $it", notes = "Text $it").copy(folderId = folderId.takeIf { _ -> it % 2 == 0 }) } +
            List(3) { card(it) } +
            List(3) { identity(it) } +
            List(2) { sshKey(it) } +
            gpgKey() +
            environment()
        rows.forEach { account.add(it) }
        return rows
    }

    /** A deleted part, an order, a favourite, a split change, erased payloads and a purge. */
    private fun changes(
        account: NativeTestAccount,
        rows: List<BitwardenCipher>,
    ) {
        val logins = rows.filter { it.type == BitwardenCipher.Type.Login }
        val notes = rows.filter { it.type == BitwardenCipher.Type.SecureNote }
        // A deleted part, by an entry that only deletes.
        account.saved(NativeChange.Parts(logins[1].cipherId, listOf(NativePartChange.Delete("/login/password"))))
        // A list put in order.
        val before = checkNotNull(account.cipher(logins[4].cipherId)).data_
        val login = checkNotNull(before.login)
        val after = before.copy(login = login.copy(uris = login.uris.reversed()))
        val scope = setOf("/login/uris")
        account.saved(NativeChange.Rows(before, after, scope, ordered = scope))
        // A favourite.
        account.saved(NativeChange.View(notes[1].cipherId, listOf(NativePartChange.Set("/favorite", "true"))))
        // A change split in two entries: its values do not fit one payload together. Both are
        // written over again with small values, so that the rows the fixture keeps stay small.
        val large = "x".repeat(140_000)
        account.saved(
            NativeChange.Parts(
                notes[2].cipherId,
                listOf(
                    NativePartChange.Set("/notes", text(large)),
                    NativePartChange.Set(
                        "/fields/${ItemIds(account.primitives).drawn(1uL)}",
                        """{"name":"Large","value":${text(large)},"type":"Text"}""",
                        whole = true,
                    ),
                ),
            ),
        )
        val field = checkNotNull(account.cipher(notes[2].cipherId)).data_.fields.single().elementId.value
        account.saved(
            NativeChange.Parts(
                notes[2].cipherId,
                listOf(
                    NativePartChange.Set("/notes", text("small")),
                    NativePartChange.Set("/fields/$field", """{"name":"Small","value":"v","type":"Text"}"""),
                ),
            ),
        )
        // Erased payloads: values replaced, here and by the change above, and the clock run 30
        // days after on two days in a row.
        val note = notes[3].cipherId
        account.saved(NativeChange.Parts(note, listOf(NativePartChange.Set("/notes", text("first")))))
        val replacedAt = account.now
        account.saved(NativeChange.Parts(note, listOf(NativePartChange.Set("/notes", text("second")))))
        account.clock(replacedAt + 29.days + 23.hours)
        check(account.clock(replacedAt + 30.days + 1.minutes).isNotEmpty()) { "The fixture erased nothing." }
        // A purged item.
        account.purgeRows(listOf(account.read(notes[4].cipherId)))
    }

    private fun card(index: Int) = noteRow("Card $index").copy(
        type = BitwardenCipher.Type.Card,
        secureNote = null,
        card = BitwardenCipher.Card(
            cardholderName = "Me",
            number = "4111 0000 0000 000$index",
            expMonth = "1",
            expYear = "2030",
        ),
    )

    private fun identity(index: Int) = noteRow("Identity $index").copy(
        type = BitwardenCipher.Type.Identity,
        secureNote = null,
        identity = BitwardenCipher.Identity(
            firstName = "First $index",
            lastName = "Last",
            email = "me$index@example.com",
        ),
    )

    private fun sshKey(index: Int) = noteRow("SSH $index").copy(
        type = BitwardenCipher.Type.SshKey,
        secureNote = null,
        sshKey = BitwardenCipher.SshKey(
            privateKey = "private $index",
            publicKey = "ssh-ed25519 AAAA$index",
            fingerprint = "SHA256:$index",
            bookmarks = listOf(BitwardenCipher.SshKey.Bookmark(name = "Host", url = "ssh://host$index")),
        ),
    )

    private fun gpgKey() = noteRow("GPG").copy(
        type = BitwardenCipher.Type.GpgKey,
        secureNote = null,
        gpgKey = BitwardenCipher.GpgKey(
            privateKeyArmored = "private",
            publicKeyArmored = "public",
            fingerprint = "ABCD",
        ),
    )

    private fun environment() = noteRow("Environment").copy(
        type = BitwardenCipher.Type.Environment,
        secureNote = null,
        environment = BitwardenCipher.Environment(document = "A=1"),
    )

    private companion object {
        const val OUTPUT_PROPERTY = "keyguard.native-account.fixture.output"
        const val FIXTURE_PASSWORD = "fixture password"
    }
}

/** TEST ONLY: where the fixture is, among the test's resources. */
internal const val NATIVE_FIXTURE_RESOURCE = "/native-account/fixture.json"

/** TEST ONLY: the seed the fixture's large file is made from, so that a test makes it again. */
private const val FIXTURE_FILE_SEED = 20_261_118

/** TEST ONLY: the file of the fixture's item that is taken out again. */
private const val FIXTURE_TAKEN_OUT = "taken-out.txt"

/**
 * TEST ONLY: the files of the fixture's item, by name: one of a few bytes, one of more than one
 * piece of 65,536 bytes, made from a fixed seed, and the one taken out again.
 */
private val FIXTURE_FILES: Map<String, ByteArray> = linkedMapOf(
    "note.txt" to "A few bytes.".encodeToByteArray(),
    "photo.bin" to Random(FIXTURE_FILE_SEED).nextBytes(70_000),
    FIXTURE_TAKEN_OUT to "Taken out again.".encodeToByteArray(),
)

internal val NativeFixtureJson = Json {
    prettyPrint = true
    encodeDefaults = true
}

/**
 * TEST ONLY: one account as the fixture keeps it.
 *
 * @property token the account's token as JSON, its seed wrapped under [password].
 * @property now the time a rebuild of it runs at.
 * @property tables the protocol's tables, each a list of rows by column, blobs in base64.
 * @property snapshot the facts and rows they gave, see [nativeSnapshot].
 * @property blobs the account's blob files as stored, sealed, each by its name in base64.
 */
@Serializable
internal class NativeFixtureDump(
    val password: String,
    val token: String,
    val now: Long,
    val tables: Map<String, List<Map<String, JsonElement>>>,
    val snapshot: Map<String, List<String>>,
    val blobs: Map<String, String> = emptyMap(),
)

/**
 * The tables of the protocol that a rebuild reads, in the order they load: `nativeView` is
 * left out, a rebuild writes it.
 */
private val DUMPED_TABLES = listOf(
    "nativeAccountState",
    "nativeStatement",
    "nativeEntry",
    "nativeEntryNames",
    "nativeChainTip",
    "nativePayload",
    "nativeKey",
    "nativeName",
    "nativeVaultIcon",
    "nativeBox",
    "nativeBlob",
    "nativeBlobItem",
)

/** The facts of a header, which a rebuild works out: loaded empty. */
private val WORKED_OUT_COLUMNS = setOf("readable", "whole", "verdict")

private class Column(
    val name: String,
    val type: String,
)

private fun columns(
    driver: SqlDriver,
    table: String,
): List<Column> = driver.executeQuery(
    identifier = null,
    sql = "PRAGMA table_info($table)",
    mapper = { cursor ->
        val columns = mutableListOf<Column>()
        while (cursor.next().value) {
            columns += Column(checkNotNull(cursor.getString(1)), checkNotNull(cursor.getString(2)))
        }
        QueryResult.Value(columns)
    },
    parameters = 0,
).value

/** TEST ONLY: the protocol's tables of [accountId], each row by column. */
internal fun dumpNativeTables(
    driver: SqlDriver,
    accountId: String,
): Map<String, List<Map<String, JsonElement>>> = DUMPED_TABLES.associateWith { table ->
    val columns = columns(driver, table)
    driver.executeQuery(
        identifier = null,
        sql = "SELECT ${columns.joinToString { it.name }} FROM $table WHERE accountId = ? ORDER BY 2",
        mapper = { cursor ->
            val rows = mutableListOf<Map<String, JsonElement>>()
            while (cursor.next().value) {
                rows += columns.withIndex().associate { (index, column) ->
                    val value: JsonElement = when (column.type) {
                        "INTEGER" -> cursor.getLong(index)?.let(::JsonPrimitive)
                        "BLOB" -> cursor.getBytes(index)?.let { JsonPrimitive(Base64.encode(it)) }
                        else -> cursor.getString(index)?.let(::JsonPrimitive)
                    } ?: JsonNull
                    column.name to value
                }
            }
            QueryResult.Value(rows)
        },
        parameters = 1,
    ) { bindString(0, accountId) }.value
}

/** TEST ONLY: loads [tables] as [dumpNativeTables] gave them, the facts of each header left empty. */
internal fun loadNativeTables(
    driver: SqlDriver,
    tables: Map<String, List<Map<String, JsonElement>>>,
) {
    DUMPED_TABLES.forEach { table ->
        val columns = columns(driver, table)
        tables[table].orEmpty().forEach { row ->
            val sql = "INSERT INTO $table(${columns.joinToString { it.name }}) " +
                "VALUES (${columns.joinToString { "?" }})"
            driver.execute(null, sql, columns.size) {
                columns.forEachIndexed { index, column ->
                    val value = (row[column.name] as? JsonPrimitive)
                        ?.takeIf { it !is JsonNull }
                        ?.takeIf { table != "nativeEntry" || column.name !in WORKED_OUT_COLUMNS }
                    when (column.type) {
                        "INTEGER" -> bindLong(index, value?.long)
                        "BLOB" -> bindBytes(index, value?.content?.let { Base64.decode(it) })
                        else -> bindString(index, value?.content)
                    }
                }
            }
        }
    }
}
