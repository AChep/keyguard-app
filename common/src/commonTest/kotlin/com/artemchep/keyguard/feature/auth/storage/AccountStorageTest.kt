package com.artemchep.keyguard.feature.auth.storage

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.DSend
import com.artemchep.keyguard.common.model.testCipherFilterContext
import com.artemchep.keyguard.common.usecase.filterHiddenProfiles
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.provider.bitwarden.usecase.AccountStorage
import com.artemchep.keyguard.provider.bitwarden.usecase.accountStorage
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createProfile
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.test.createSend
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AccountStorageTest {
    private val account = "account-id"
    private val attachment = DSecret.Attachment.Remote("file", null, "remote", "name", null, 100L)
    private val cipher = createSecret("item", attachments = listOf(attachment))
    private val send = createSend(
        accountId = account,
        type = DSend.Type.File,
        file = DSend.File("file", "document", 70L),
    ).copy(service = BitwardenService(remote = BitwardenService.Remote("remote", TEST_INSTANT, null)))

    @Test
    fun `personal storage includes archives and separates trash from shared and offline files`() {
        val ciphers = listOf(
            cipher.copy(archivedDate = TEST_INSTANT, collectionIds = setOf("one", "two")),
            cipher.copy(id = "trash", deletedDate = TEST_INSTANT),
            cipher.copy(id = "shared", organizationId = "org"),
            cipher.copy(id = "other", accountId = "other"),
            cipher.copy(id = "deleted", service = BitwardenService(deleted = true)),
            cipher.copy(id = "pending", attachments = listOf(DSecret.Attachment.Local("id", "url", "pending", 11L))),
        )
        val copies = AccountStorage.Files(2, 180L)
        val result = accountStorage(account, ciphers, listOf(send), copies, false, AccountType.BITWARDEN)
        assertEquals(AccountStorage.Files(3, 270L), result.total)
        assertEquals(AccountStorage.Files(1, 100L), result.attachments)
        assertEquals(result.attachments, result.trash)
        assertEquals(mapOf("org" to result.attachments), result.organizations)
        assertEquals(copies, result.offline)
        assertTrue(result.largest.isEmpty())
    }

    @Test
    fun `KeePass counts distinct binaries and gives live entries priority over Trash`() {
        val shared = attachment.copy(url = "hashref://shared")
        val deleted = attachment.copy(id = "deleted", url = "hashref://trash", size = 35L)
        val trash = cipher.copy(
            id = "trash",
            deletedDate = TEST_INSTANT,
            attachments = listOf(shared, deleted, deleted.copy(id = "other")),
        )
        val active = cipher.copy(attachments = listOf(shared, shared.copy(id = "second")))
        val ciphers = listOf(
            trash,
            active,
            active.copy(id = "copy"),
            cipher.copy(accountId = "other"),
            cipher.copy(service = BitwardenService(deleted = true)),
            cipher.copy(attachments = listOf(DSecret.Attachment.Local("id", "url", "pending", 99L))),
        )
        val copies = AccountStorage.Files(2, 200L)
        val result = accountStorage(account, ciphers, listOf(send), copies, true, AccountType.KEEPASS)
        assertEquals(AccountStorage.Files(2, 135L), result.total)
        assertEquals(AccountStorage.Files(1, 100L), result.attachments)
        assertEquals(AccountStorage.Files(1, 35L), result.trash)
        assertEquals(AccountStorage.Files(), result.sends)
        assertEquals(copies, result.offline)
        assertEquals(listOf(active.id, trash.id), result.largest.map { it.ownerId })
        val reversed = accountStorage(account, listOf(active, trash), emptyList(), copies, true, AccountType.KEEPASS)
        assertEquals(result, reversed)
    }

    @Test
    fun `KeePass never merges unrelated attachments just because their name and size match`() {
        val ciphers = listOf(cipher, cipher.copy(id = "second"))
        val result = accountStorage(account, ciphers, emptyList(), AccountStorage.Files(), false, AccountType.KEEPASS)
        assertEquals(AccountStorage.Files(2, 200L), result.total)
        assertTrue(result.largest.isEmpty())
    }

    @Test
    fun `expired Sends count while pending uploads are excluded and missing sizes stay unknown`() {
        val sends = listOf(
            send.copy(disabled = true, expirationDate = TEST_INSTANT, deletedDate = TEST_INSTANT),
            send.copy(id = "unknown", file = DSend.File("unknown", "unknown")),
            send.copy(id = "other", accountId = "other"),
            send.copy(id = "local", service = BitwardenService()),
            send.copy(id = "pending", file = DSend.File("pending", "file", 20L, pendingUpload = true)),
            send.copy(id = "deleted", service = send.service.copy(deleted = true)),
            send.copy(id = "text", type = DSend.Type.Text),
        )
        val result = accountStorage(account, emptyList(), sends, AccountStorage.Files(), true, AccountType.BITWARDEN)
        assertEquals(AccountStorage.Files(2, 70L, unknown = 1), result.total)
        assertEquals(send.id, result.largest.single().ownerId)
    }

    @Test
    fun `largest five files mix Sends and attachments without exposing protected filenames`() {
        val files = listOf(65L, 1L, 55L, 8L, 80L, 50L).map { attachment.copy(id = it.toString(), size = it) }
        val protected = cipher.copy(reprompt = true, attachments = files)
        val result = accountStorage(
            account, listOf(protected), listOf(send), AccountStorage.Files(), true, AccountType.BITWARDEN,
        )
        assertEquals(listOf(80L, 70L, 65L, 55L, 50L), result.largest.map { it.bytes })
        assertEquals(cipher.name, result.largest.first().name)
        assertEquals(AccountStorage.Kind.Send, result.largest[1].kind)
    }

    @Test
    fun `vault routes keep an explicitly opened hidden account and restrict attachment ownership`() = runTest {
        val shared = cipher.copy(id = "shared", organizationId = "org")
        val ciphers = listOf(cipher, shared, cipher.copy(accountId = "other"), createSecret("empty"))
        val personal = attachmentArgs(account, "Files", trash = false)
        val visible = filterHiddenProfiles(
            ciphersFlow = flowOf(ciphers),
            profilesFlow = flowOf(listOf(createProfile(account, hidden = true))),
            filter = personal.filter,
        ).first()
        val context = testCipherFilterContext()
        assertEquals(listOf(cipher), visible.filter(requireNotNull(personal.filter).prepare(context, visible)))
        assertNull(personal.archive)
        assertFalse(requireNotNull(personal.trash))
        assertTrue(requireNotNull(attachmentArgs(account, "Trash", true).trash))
        val org = attachmentArgs(account, "Shared", trash = null, organizationId = "org")
        assertEquals(listOf(shared), ciphers.filter(requireNotNull(org.filter).prepare(context, ciphers)))
    }

    @Test
    fun `file Send route excludes other accounts and text Sends`() = runTest {
        val sends = listOf(send, send.copy(accountId = "other"), send.copy(type = DSend.Type.Text))
        val filter = requireNotNull(fileSendArgs(account, "Files").filter)
        assertEquals(listOf(send), sends.filter(filter.prepare(sends)))
    }
}
