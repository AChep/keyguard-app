package com.artemchep.keyguard.provider.nativeaccount

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.artemchep.keyguard.common.exception.NativeSaveRefusedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.create.CipherVersion
import com.artemchep.keyguard.common.model.create.CreateRequest
import com.artemchep.keyguard.common.model.create.EditSource
import com.artemchep.keyguard.common.model.create.StaleEditException
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.common.usecase.createCiphers
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.crypto.CryptoGeneratorJvm
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import com.artemchep.keyguard.provider.nativeaccount.save.NativeRefusal
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * Several requests of one call of `AddCipher` into a native account, as an import and a merge
 * make them: one save, whose entries share one time. Each call ends with the fixture's check
 * against a rebuild.
 */
class NativeAccountImportTest {
    private val writers = NativeWritersHarness()
    private val harness = writers.harness
    private val account = harness.account

    private fun DSecret.source() = EditSource(this, CipherVersion(accountId, id, revision))

    @Test
    fun `an import of several items is one save`() = runBlocking<Unit> {
        val requests = List(3) { writers.created(loginRow("Imported $it")) }
        val signed = harness.signed {
            writers.addCipher.createCiphers(requests, CryptoGeneratorJvm()).bind()
        }
        assertEquals(3, account.count("cipher"))
        assertEquals(1, signed.map { it.time }.toSet().size, "One save has one time.")
    }

    @Test
    fun `a refused item in a fileless batch identifies its request and rolls back every row`() = runBlocking<Unit> {
        val item = writers.created(loginRow("Duplicate"))
        val requests = listOf(item, item.copy(note = "x".repeat(300_000)), item)
        val failures = mutableListOf<Int>()
        val error = assertFailsWith<NativeSaveRefusedException> {
            writers.addCipher.createCiphers(requests, CryptoGeneratorJvm()) { failures += it }.bind()
        }
        assertEquals(NativeRefusal.ValueTooLarge, error.reason)
        assertEquals(listOf(1), failures)
        assertEquals(0, account.count("cipher"))
    }

    @Test
    fun `a merge makes the new item and puts its sources in the trash in one save`() = runBlocking<Unit> {
        val first = harness.add(loginRow("First"))
        val second = harness.add(loginRow("Second"))
        val merge = CreateRequest.Merge(
            sources = listOf(writers.secretOf(first.cipherId).source(), writers.secretOf(second.cipherId).source()),
            postAction = CreateRequest.Merge.PostAction.TRASH,
        )
        lateinit var merged: String
        val signed = harness.signed {
            merged = writers.save(null, writers.created(loginRow("Merged")).copy(merge = merge))
        }
        assertEquals(1, signed.map { it.time }.toSet().size, "One save has one time.")
        assertEquals("Merged", harness.stored(merged).name)
        assertNotNull(harness.stored(first.cipherId).deletedDate)
        assertNotNull(harness.stored(second.cipherId).deletedDate)
    }

    @Test
    fun `a merge into a KeePass account takes no element ids and no earlier passwords of a native source`() =
        runBlocking<Unit> {
            val other = harness.addKeePass("keepass", noteRow("Other"))
            val source = harness.add(fullRow(ItemIds(account.primitives), CLOCK))
            assertEquals(listOf("old"), source.passwordHistory.map { it.password })
            // The merge form: the source's values, its elements with their ids, and a new password.
            val request = writers.edited(writers.secretOf(source.cipherId)) {
                copy(
                    login = login.copy(password = "merged"),
                    ownership2 = writers.ownership("keepass"),
                    expectedVersion = null,
                    merge = CreateRequest.Merge(
                        sources = listOf(
                            writers.secretOf(source.cipherId).source(),
                            writers.secretOf(other.cipherId).source(),
                        ),
                        postAction = null,
                    ),
                )
            }
            val signed = harness.signed { writers.save(null, request) }
            assertEquals(emptyList(), signed, "The native account signs nothing.")
            val merged = account.database.cipherQueries.get().executeAsList()
                .single { it.accountId == "keepass" && it.data_.name == "Bank" }
                .data_
            val json = NativeStrictJson.encodeToString(BitwardenCipher.serializer(), merged)
            assertFalse("elementId" in json, "No element id leaves the account.")
            // The password the merge replaced goes into the history, as the form showed it; the
            // earlier passwords of the source stay behind.
            assertEquals(listOf("pw"), merged.passwordHistory.map { it.password })
        }

    @Test
    fun `a merge inside one native account keeps its sources' earlier passwords`() = runBlocking<Unit> {
        val source = harness.add(fullRow(ItemIds(account.primitives), CLOCK))
        val other = harness.add(noteRow("Other"))
        val request = writers.edited(writers.secretOf(source.cipherId)) {
            copy(
                login = login.copy(password = "merged"),
                expectedVersion = null,
                merge = CreateRequest.Merge(
                    sources = listOf(
                        writers.secretOf(source.cipherId).source(),
                        writers.secretOf(other.cipherId).source(),
                    ),
                    postAction = null,
                ),
            )
        }
        lateinit var merged: String
        harness.signed { merged = writers.save(null, request) }
        assertEquals(listOf("old", "pw"), harness.stored(merged).passwordHistory.map { it.password }.sorted())
    }

    @Test
    fun `a merge whose source changed since it was read writes nothing`() = runBlocking<Unit> {
        val first = harness.add(loginRow("First"))
        val second = harness.add(noteRow("Other"))
        val read = writers.secretOf(first.cipherId)
        writers.save(first.cipherId, writers.edited(read) { copy(title = "Changed") })
        val merge = CreateRequest.Merge(
            sources = listOf(read.source(), writers.secretOf(second.cipherId).source()),
            postAction = CreateRequest.Merge.PostAction.TRASH,
        )
        val signed = harness.signed {
            assertFailsWith<StaleEditException> {
                writers.save(null, writers.created(loginRow("Merged")).copy(merge = merge))
            }
        }
        assertEquals(emptyList(), signed)
        assertEquals(2, account.count("cipher"))
        assertNull(harness.stored(first.cipherId).deletedDate)
    }

    @Test
    fun `an import of 500 logins on a database file`() = runBlocking<Unit> {
        val file = File.createTempFile("native-account-import", ".sqlite").apply { deleteOnExit() }
        val driver = JdbcSqliteDriver(
            url = "jdbc:sqlite:${file.absolutePath}",
            properties = Properties().apply { setProperty("foreign_keys", "true") },
        )
        val nativeAccount = newTestNativeAccount(driver = driver)
        val serialized = SerializedTestDatabaseManager(nativeAccount.database)
        var longest = Duration.ZERO
        // The time under the lock: each change's block, run while the lock is held.
        val timed = object : VaultDatabaseManager by serialized {
            override fun <T> mutate(
                tag: String,
                block: suspend (Database) -> T,
            ): IO<T> = serialized.mutate(tag) { database ->
                val mark = TimeSource.Monotonic.markNow()
                try {
                    block(database)
                } finally {
                    longest = maxOf(longest, mark.elapsedNow())
                }
            }
        }
        val fileWriters = NativeWritersHarness(NativeCommandsHarness(nativeAccount, timed))
        val requests = List(IMPORT) { index ->
            fileWriters.created(
                loginRow(
                    "Login $index",
                    uris = listOf(uri("https://$index.example")),
                ),
            )
        }
        fileWriters.addCipher.createCiphers(requests, CryptoGeneratorJvm()).bind()
        assertEquals(IMPORT.toLong(), fileWriters.account.count("cipher"))
        println("An import of $IMPORT logins held the lock for $longest.")
        fileWriters.account.checkAgainstRebuild(fileWriters.account.now)
        driver.close()
    }

    private companion object {
        const val IMPORT = 500
        const val CLOCK = 1_794_960_000_000uL
    }
}
