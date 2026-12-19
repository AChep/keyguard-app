package com.artemchep.keyguard.common.service.autofill

import app.cash.sqldelight.db.QueryResult
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.service.database.exposed.TestExposedDatabaseManager
import com.artemchep.keyguard.common.service.database.exposed.createExposedTestDatabase
import com.artemchep.keyguard.common.service.database.exposed.createExposedTestDriver
import com.artemchep.keyguard.common.service.keyvalue.impl.JsonKeyValueStore
import com.artemchep.keyguard.common.service.settings.impl.SettingsRepositoryImpl
import com.artemchep.keyguard.common.service.text.impl.Base64ServiceImpl
import com.artemchep.keyguard.core.store.bitwarden.BitwardenProfile
import com.artemchep.keyguard.dataexposed.DatabaseExposed
import com.artemchep.keyguard.provider.bitwarden.sync.v2.createUploadTestDatabase
import com.artemchep.keyguard.provider.bitwarden.sync.v2.insertUploadTestAccount
import com.artemchep.keyguard.provider.keyguard.sync.assertMigratesToSchema
import java.sql.SQLException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.toByteString

internal abstract class AutofillIndexTestFixture {
    protected val driver = createExposedTestDriver()
    protected val database = TestExposedDatabaseManager(createExposedTestDatabase(driver))
    protected val settings = SettingsRepositoryImpl(JsonKeyValueStore(), Json, Base64ServiceImpl())
    protected val index = AutofillIndexRepository(database, settings)
    protected val stamp = autofillIndexStamp("suffix-list", DSecret.Uri.MatchType.Domain)
    protected val hash = ByteArray(32) { it.toByte() }.toByteString()
    protected val target = AutofillIndexItem.Target(hash, "")
    protected val item = AutofillIndexItem(
        accountId = "account",
        cipherId = "cipher",
        name = "Item",
        usernameHint = null,
        hasUsername = false,
        hasPassword = true,
        hasOtp = false,
        favorite = true,
        targets = setOf(target),
    )

    @AfterTest
    fun close() {
        driver.close()
    }

    protected suspend fun publish(items: List<AutofillIndexItem>) {
        index.publish(items, stamp, index.generations().first()).bind()
    }

    protected fun count(table: String): Long = driver.executeQuery(
        identifier = null,
        sql = "SELECT count(*) FROM $table",
        mapper = { cursor ->
            check(cursor.next().value)
            QueryResult.Value(checkNotNull(cursor.getLong(0)))
        },
        parameters = 0,
    ).value
}

internal class AutofillIndexRepositoryTest : AutofillIndexTestFixture() {
    @Test
    fun `migration creates the same autofill tables as a fresh database`() {
        for (table in listOf("autofillItem", "autofillTarget", "autofillIndexState")) {
            assertMigratesToSchema(
                table = table,
                version = 9,
                createEarlier = {},
                schema = DatabaseExposed.Schema,
            )
        }
    }

    @Test
    fun `the setting is local and disabling it clears both tables and prevents late writes`() = runTest {
        assertFalse(index.enabled.first())
        settings.restore(mapOf("autofill.locked_suggestions" to true)).bind()
        assertFalse(index.enabled.first())
        index.setEnabled(true).bind()
        assertFalse("autofill.locked_suggestions" in settings.backup().bind())
        publish(listOf(item))
        assertEquals(listOf(item), index.matching(listOf(hash), stamp).bind())
        index.setEnabled(false).bind()
        publish(listOf(item))
        assertEquals(0L, count("autofillItem"))
        assertEquals(0L, count("autofillTarget"))
        assertTrue(index.matching(listOf(hash), stamp).bind().isEmpty())
    }

    @Test
    fun `one item owns multiple binary targets and preserves signer alternatives`() = runTest {
        index.setEnabled(true).bind()
        val another = target.copy(hash = ByteArray(32) { 42 }.toByteString())
        val signed = target.copy(signatures = "ab".repeat(32))
        val multiple = item.copy(targets = setOf(target, signed, another))
        publish(listOf(multiple, multiple))
        assertEquals(1L, count("autofillItem"))
        assertEquals(3L, count("autofillTarget"))
        assertEquals(3L, count("autofillTarget WHERE typeof(targetHash) = 'blob' AND length(targetHash) = 32"))
        assertEquals(listOf(multiple), index.matching(listOf(hash, another.hash), stamp).bind())
        val subset = item.copy(targets = setOf(target, signed))
        assertEquals(listOf(subset), index.matching(listOf(hash), stamp).bind())

        database.database.autofillItemQueries.deleteAll()
        assertEquals(0L, count("autofillTarget"))
    }

    @Test
    fun `replacing a snapshot removes stale targets and keeps accounts separate`() = runTest {
        index.setEnabled(true).bind()
        val other = item.copy(accountId = "other")
        publish(listOf(item, other))
        assertEquals(listOf(item, other), index.matching(listOf(hash), stamp).bind())
        val moved = other.copy(targets = setOf(target.copy(hash = ByteArray(32) { 1 }.toByteString())))
        publish(listOf(moved))
        assertTrue(index.matching(listOf(hash), stamp).bind().isEmpty())
        assertEquals(listOf(moved), index.matching(moved.targets.map { it.hash }, stamp).bind())
        publish(emptyList())
        assertEquals(0L, count("autofillTarget"))
    }

    @Test
    fun `invalid target rolls back both tables to the previous snapshot`() = runTest {
        index.setEnabled(true).bind()
        publish(listOf(item))
        val invalid = target.copy(hash = byteArrayOf(1).toByteString())
        val changed = item.copy(name = "Changed", targets = setOf(target, invalid))
        assertFailsWith<SQLException> {
            publish(listOf(changed))
        }
        assertEquals(listOf(item), index.matching(listOf(hash), stamp).bind())
    }
}

internal class AutofillIndexLifecycleTest : AutofillIndexTestFixture() {
    @Test
    fun `incompatible versions and default modes are rejected before startup cleanup`() = runTest {
        index.setEnabled(true).bind()
        for (incompatible in listOf(
            "old-format",
            autofillIndexStamp("another-list", DSecret.Uri.MatchType.Domain),
            autofillIndexStamp("suffix-list", DSecret.Uri.MatchType.Host),
        )) {
            publish(listOf(item))
            assertTrue(index.matching(listOf(hash), incompatible).bind().isEmpty())
            index.reconcile(incompatible).bind()
            assertEquals(0L, count("autofillItem"))
            assertEquals(0L, count("autofillTarget"))
        }
    }

    @Test
    fun `startup retains a valid index and finishes an interrupted opt out`() = runTest {
        index.setEnabled(true).bind()
        publish(listOf(item))
        val restarted = AutofillIndexRepository(database, settings)
        restarted.reconcile(stamp).bind()
        assertEquals(listOf(item), restarted.matching(listOf(hash), stamp).bind())
        settings.setAutofillLockedSuggestions(false).bind()
        assertTrue(restarted.matching(listOf(hash), stamp).bind().isEmpty())
        restarted.reconcile(stamp).bind()
        assertEquals(0L, count("autofillItem"))
        assertEquals(0L, count("autofillTarget"))
    }

    @Test
    fun `a committed edit invalidates the index across process death and rejects old writers`() = runTest {
        index.setEnabled(true).bind()
        publish(listOf(item))
        val generation = index.generations().first()
        index.invalidate()
        assertFalse(index.publish(listOf(item), stamp, generation).bind())
        val restarted = AutofillIndexRepository(database, settings)
        assertTrue(restarted.matching(listOf(hash), stamp).bind().isEmpty())
        restarted.reconcile(stamp).bind()
        assertEquals(0L, count("autofillItem"))
        val changed = item.copy(name = "Current", favorite = false)
        assertTrue(restarted.publish(listOf(changed), stamp, restarted.generations().first()).bind())
        assertEquals(listOf(changed), restarted.matching(listOf(hash), stamp).bind())
    }

    @Test
    fun `vault edits profile hiding and account deletion invalidate synchronously at commit`() = runTest {
        val vault = createUploadTestDatabase()
        vault.insertUploadTestAccount(item.accountId)
        // The vault may already be open when the user opts in.
        index.observeChanges(vault) { throw it }.bind()
        index.setEnabled(true).bind()
        publish(listOf(item))
        val profile = BitwardenProfile(
            accountId = item.accountId,
            profileId = "profile",
            name = "Test",
            email = "",
            keyBase64 = "",
            privateKeyBase64 = "",
            masterPasswordHint = null,
            hidden = true,
        )
        vault.profileQueries.insert(data = profile, accountId = profile.accountId, profileId = profile.profileId)
        assertTrue(index.matching(listOf(hash), stamp).bind().isEmpty())
        publish(listOf(item))
        val generation = index.generations().first()
        vault.transaction {
            vault.cipherQueries.deleteByCipherId(item.cipherId)
            rollback()
        }
        assertEquals(generation, index.generations().first())
        vault.cipherQueries.deleteByCipherId(item.cipherId)
        assertTrue(index.matching(listOf(hash), stamp).bind().isEmpty())
        publish(listOf(item))
        vault.accountQueries.deleteByAccountId(item.accountId)
        assertTrue(index.matching(listOf(hash), stamp).bind().isEmpty())
    }

    @Test
    fun `retired sessions and work from an earlier opt in cannot publish`() = runTest {
        index.setEnabled(true).bind()
        val generation = index.generations().first()
        index.setEnabled(false).bind()
        index.setEnabled(true).bind()
        assertFalse(index.publish(listOf(item), stamp, generation).bind())
        val active = index.generations().first()
        var checks = 0
        val result = index.publish(listOf(item), stamp, active) { ++checks == 1 }.bind()
        assertFalse(result)
        assertEquals(0L, count("autofillItem"))
        assertEquals(0L, count("autofillTarget"))
    }

    @Test
    fun `an unchanged projection repopulates rows cleared during a rapid opt out and in`() = runTest {
        val snapshot = listOf(item)
        index.setEnabled(true).bind()
        publish(snapshot)
        index.setEnabled(false).bind()
        index.setEnabled(true).bind()
        val current = index.generations().first()
        assertTrue(index.publish(snapshot, stamp, current, previous = snapshot).bind())
        assertEquals(snapshot, index.matching(listOf(hash), stamp).bind())
    }

    @Test
    fun `a password-only edit can revalidate the same rows without replacing them`() = runTest {
        index.setEnabled(true).bind()
        val snapshot = listOf(item)
        publish(snapshot)
        driver.execute(
            identifier = null,
            sql = "CREATE TRIGGER no_delete BEFORE DELETE ON autofillItem BEGIN SELECT RAISE(ABORT, 'delete'); END",
            parameters = 0,
        )
        index.invalidate()
        assertTrue(index.matching(listOf(hash), stamp).bind().isEmpty())
        assertTrue(index.publish(snapshot, stamp, index.generations().first(), previous = snapshot).bind())
        assertEquals(snapshot, index.matching(listOf(hash), stamp).bind())
    }
}
