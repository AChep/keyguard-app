package com.artemchep.keyguard.common.service.imports

import com.artemchep.keyguard.common.model.DSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * The KeePassXC files of the [ImportCorpus], written by `keepassxc-cli` from
 * the seed database: the database itself and its CSV export.
 */
class KeePassXcImportCorpusTest {
    @Test
    fun `csv drops the root group and keeps the recycle bin as a folder`() = runTest {
        val plan = ImportCorpus.successPlan("keepassxc-csv")
        val folderByTitle = plan.folders.associateBy { it.title }
        assertEquals(setOf("Banking", "Cards", "Email", "Recycle Bin"), folderByTitle.keys)
        assertEquals(folderByTitle.getValue("Banking").key, folderByTitle.getValue("Cards").parentKey)
        assertNull(folderByTitle.getValue("Email").parentKey)
        val byUsername = plan.items.associateBy { it.request.login.username }

        assertNull(byUsername.getValue("top-user").folderKey)
        // KeePassXC lets a title be empty; the importer keeps it empty.
        assertNull(byUsername.getValue("untitled-user").request.title)
        // Custom attributes and the history are not in the CSV.
        with(byUsername.getValue("extras-user").request) {
            assertEquals("new-password", login.password)
            assertTrue(fields.isEmpty())
        }

        val bank = byUsername.getValue("bank-user")
        assertEquals(folderByTitle.getValue("Cards").key, bank.folderKey)
        assertEquals("Line one\nLine two", bank.request.note)
        assertEquals(
            "otpauth://totp/Bank:bank-user?secret=JBSWY3DPEHPK3PXP&period=30&digits=6&issuer=Bank",
            bank.request.login.totp,
        )

        with(byUsername.getValue("alice@exämple.com").request) {
            assertEquals("Mail, \"quoted\"", title)
            assertEquals(" spaced \"and\" quoted, ", login.password)
            assertEquals("Ünïcödé — 日本語", note)
        }
        // KeePassXC writes the recycle bin as an ordinary group.
        assertEquals(
            folderByTitle.getValue("Recycle Bin").key,
            byUsername.getValue("deleted-user").folderKey,
        )
    }

    @Test
    fun `kdbx drops the root group and trashes the recycle bin`() = runTest {
        val plan = ImportCorpus.successPlan("keepassxc-kdbx")
        val folderByTitle = plan.folders.associateBy { it.title }
        assertEquals(setOf("Banking", "Cards", "Email"), folderByTitle.keys)
        assertEquals(folderByTitle.getValue("Banking").key, folderByTitle.getValue("Cards").parentKey)
        val byUsername = plan.items.associateBy { it.request.login.username }

        assertNull(byUsername.getValue("top-user").folderKey)
        assertNull(byUsername.getValue("untitled-user").request.title)
        // The database keeps what its CSV export loses: custom attributes
        // and the history, which a new item can not carry.
        with(byUsername.getValue("extras-user").request) {
            assertEquals("new-password", login.password)
            val pin = fields.single()
            assertEquals("PIN", pin.name)
            assertEquals("1234", pin.value)
            assertEquals(DSecret.Field.Type.Hidden, pin.type)
        }

        val bank = byUsername.getValue("bank-user")
        assertEquals(folderByTitle.getValue("Cards").key, bank.folderKey)
        assertEquals("Line one\nLine two", bank.request.note)
        assertEquals(
            "otpauth://totp/Bank:bank-user?secret=JBSWY3DPEHPK3PXP&period=30&digits=6&issuer=Bank",
            bank.request.login.totp,
        )
        assertEquals(listOf("https://bank.example.com"), bank.request.uris.map { it.uri })
        val attachment = bank.attachments.single()
        assertEquals("receipt.txt", attachment.name)
        assertEquals(
            mapOf(attachment.ref to "Synthetic receipt of the import corpus.\n"),
            ImportCorpus.extractAttachments("keepassxc-kdbx", setOf(attachment.ref)),
        )

        with(byUsername.getValue("alice@exämple.com").request) {
            assertEquals("Mail, \"quoted\"", title)
            assertEquals(" spaced \"and\" quoted, ", login.password)
        }
        with(byUsername.getValue("deleted-user")) {
            assertTrue(trashed)
            assertNull(folderKey)
        }
        assertEquals(listOf("deleted-user"), plan.items.filter { it.trashed }.map { it.request.login.username })
    }
}
