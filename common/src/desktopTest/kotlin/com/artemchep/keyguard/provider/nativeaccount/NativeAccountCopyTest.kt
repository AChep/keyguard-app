package com.artemchep.keyguard.provider.nativeaccount

import com.artemchep.keyguard.common.exception.NativeItemChangedException
import com.artemchep.keyguard.common.io.IO
import com.artemchep.keyguard.common.io.bind
import com.artemchep.keyguard.common.io.ioEffect
import com.artemchep.keyguard.common.service.database.vault.VaultDatabaseManager
import com.artemchep.keyguard.core.store.bitwarden.BitwardenCipher
import com.artemchep.keyguard.data.Database
import com.artemchep.keyguard.feature.confirmation.organization.FolderInfo
import com.artemchep.keyguard.feature.nativeaccount.body.ItemIds
import com.artemchep.keyguard.feature.nativeaccount.model.Id
import com.artemchep.keyguard.provider.keyguard.session.SerializedTestDatabaseManager
import com.artemchep.keyguard.provider.nativeaccount.rows.NativeStrictJson
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `CopyCipherById` where a native account takes part:
 * inside the account from the values it holds, out of it without what only the original holds,
 * and into it as a new item. Each call ends with the fixture's check against a rebuild.
 */
class NativeAccountCopyTest {
    private val writers = NativeWritersHarness()
    private val harness = writers.harness
    private val account = harness.account
    private val ids = ItemIds(account.primitives)

    private fun rowsOf(accountId: String): List<BitwardenCipher> = account.database.cipherQueries
        .get()
        .executeAsList()
        .filter { it.accountId == accountId }
        .map { it.data_ }

    @Test
    fun `a copy inside the account has new ids, the order kept, and a copy's name and folder`() = runBlocking<Unit> {
        val folderId = writers.folder("Work")
        val source = harness.add(fullRow(ids, CLOCK))
        val signed = harness.signed {
            writers.copyCipher(mapOf(source.cipherId to writers.ownership(account.accountId, FolderInfo.Id(folderId))))
                .bind()
        }
        assertEquals(2, signed.size, "The copy's entry and its view's.")
        val copy = rowsOf(account.accountId).single { it.cipherId != source.cipherId }
        assertEquals("Copy of Bank", copy.name)
        assertEquals(folderId, copy.folderId)
        assertEquals(source.favorite, copy.favorite)
        assertEquals(source.login!!.uris.map { it.uri }, copy.login!!.uris.map { it.uri }, "The order goes along.")
        assertEquals(source.fields, copy.fields)
        assertEquals(source.login!!.password, copy.login!!.password)
        val sourceIds = drawnIds(source)
        val copyIds = drawnIds(copy)
        assertEquals(sourceIds.size, copyIds.size)
        assertTrue(copyIds.none { it.isEmpty() || it in sourceIds }, "Each element has an id of the copy.")
        assertEquals("Bank", harness.stored(source.cipherId).name, "The source stays.")
    }

    @Test
    fun `a copy into a KeePass account leaves without ids, links and earlier passwords`() = runBlocking<Unit> {
        harness.addKeePass("keepass", noteRow("Other"))
        val source = harness.add(fullRow(ids, CLOCK))
        val signed = harness.signed {
            writers.copyCipher(mapOf(source.cipherId to writers.ownership("keepass"))).bind()
        }
        assertEquals(emptyList(), signed, "The native account signs nothing.")
        val copy = rowsOf("keepass").single { it.name == "Bank" }
        val json = NativeStrictJson.encodeToString(BitwardenCipher.serializer(), copy)
        assertFalse("elementId" in json, "No element id leaves the account.")
        assertEquals(emptyList(), copy.links)
        assertEquals(emptyList(), copy.passwordHistory)
        assertEquals(source.login!!.uris.map { it.uri }, copy.login!!.uris.map { it.uri })
        assertEquals(source.fields, copy.fields)
        assertEquals(listOf(source.cipherId), rowsOf(account.accountId).map { it.cipherId }, "The source stays.")
    }

    @Test
    fun `a copy into another native account carries the parts a later build added`() = runBlocking<Unit> {
        val other = newTestNativeAccount(name = "Other", driver = account.driver, schema = false)
        val source = harness.add(noteRow("Note"))
        account.writtenByNewerBuild(source.cipherId, "/future/part", text("x"))
        account.writtenByNewerBuild(source.cipherId, "/fields/a/b", text("z"))
        writers.copyCipher(mapOf(source.cipherId to writers.ownership(other.accountId))).bind()

        assertEquals(listOf("Note"), rowsOf(other.accountId).map { it.name })
        val values = other.rows("SELECT lower(hex(entryId)) FROM nativeEntry WHERE accountId = ?", 1)
            .flatMap { other.payload(Id.parseHex(it)).entries }
            .associate { it.toPair() }
        assertEquals(text("x"), values["/future/part"])
        assertNull(values["/fields/a/b"], "Inside a list: no part a later build adds.")
        account.checkAgainstRebuild(account.now)
        other.checkAgainstRebuild(account.now)
    }

    @Test
    fun `a copy from a KeePass account is a new item of the native account`() = runBlocking<Unit> {
        val other = harness.addKeePass(
            "keepass",
            loginRow("From KeePass", uris = listOf(uri("https://k.example"), uri("https://l.example"))).copy(
                fields = listOf(BitwardenCipher.Field("F", "V", type = BitwardenCipher.Field.Type.Text)),
            ),
        )
        val signed = harness.signed {
            writers.copyCipher(mapOf(other.cipherId to writers.ownership(account.accountId))).bind()
        }
        assertEquals(1, signed.size)
        val copy = rowsOf(account.accountId).single()
        assertEquals("From KeePass", copy.name)
        assertEquals(listOf("https://k.example", "https://l.example"), copy.login!!.uris.map { it.uri })
        assertTrue(drawnIds(copy).none { it.isEmpty() }, "Each element has an id.")
        assertEquals("From KeePass", rowsOf("keepass").single { it.cipherId == other.cipherId }.name)
    }

    @Test
    fun `a copy out of the account whose item was replaced by another account's of the same id fails`() =
        runBlocking<Unit> {
            val own = newTestNativeAccount()
            val manager = HookedManager(SerializedTestDatabaseManager(own.database))
            val writers = NativeWritersHarness(NativeCommandsHarness(account = own, manager = manager))
            val harness = writers.harness
            harness.addKeePass("keepass", noteRow("Other"))
            val source = harness.add(noteRow("Of A"))
            // After the copy read its source, before its lock: A's row goes, and another
            // account's item of the same id is written.
            manager.beforeNextChange = {
                own.database.cipherQueries.deleteByCipherId(source.cipherId)
                harness.addKeePass("other", noteRow("Of another account").copy(cipherId = source.cipherId))
            }
            assertFailsWith<NativeItemChangedException> {
                writers.copyCipher(mapOf(source.cipherId to writers.ownership("keepass"))).bind()
            }
            assertNull(manager.beforeNextChange, "The row was replaced before the copy's lock.")
            val copied = own.database.cipherQueries.get().executeAsList().filter { it.accountId == "keepass" }
            assertEquals(listOf("Other"), copied.map { it.data_.name }, "Nothing of the other account was copied.")
        }

    /** A lock that runs [beforeNextChange] once, before the next change of the writers is made. */
    private class HookedManager(private val inner: VaultDatabaseManager) : VaultDatabaseManager by inner {
        @Volatile
        var beforeNextChange: (suspend () -> Unit)? = null

        override fun <T> mutate(
            tag: String,
            block: suspend (Database) -> T,
        ): IO<T> = ioEffect {
            if (tag == "ModifyDatabase") beforeNextChange?.also { beforeNextChange = null }?.invoke()
            inner.mutate(tag, block).bind()
        }
    }

    private companion object {
        const val CLOCK = 1_794_960_000_000uL
    }
}
