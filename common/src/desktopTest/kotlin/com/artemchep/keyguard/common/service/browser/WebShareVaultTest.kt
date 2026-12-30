package com.artemchep.keyguard.common.service.browser

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.usecase.PrepareAttachmentContent
import com.artemchep.keyguard.feature.environments.EnvironmentDefinition
import com.artemchep.keyguard.feature.environments.EnvironmentFieldReference
import com.artemchep.keyguard.feature.environments.EnvironmentPayload
import com.artemchep.keyguard.feature.environments.EnvironmentValueSource
import com.artemchep.keyguard.feature.environments.EnvironmentVariable
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.sharing.ShareMessage
import com.artemchep.keyguard.feature.sharing.WebAttachment
import com.artemchep.keyguard.feature.sharing.WebLimits
import com.artemchep.keyguard.feature.sharing.WebTransfer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class WebShareVaultTest {
    @Test
    fun realIconsRespectBothPreferencesAndThePickerShowsOnlyTheAccount() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("app", uri = "androidapp://org.example", name = "App")
        fixture.login("web", name = "Web", reprompt = true)
        val apps = MutableStateFlow(false)
        val sites = MutableStateFlow(false)
        val vault = with(checkNotNull(fixture.vaultAccess.dependencies())) {
            val prepare = PrepareAttachmentContent { _, _ -> error("No attachment requests") }
            WebShareVault(getProfiles, getCiphers, getCollections, prepare, apps, sites)
        }
        val initial = vault.items()
        assertTrue(initial.all { it.avatar.icon is VaultItemIcon.TextIcon && it.account != "alice" })
        assertTrue(initial.last().avatar.reprompt)
        apps.value = true
        assertTrue(vault.items().first().avatar.icon is VaultItemIcon.AppIcon)
        assertTrue(vault.items().last().avatar.icon is VaultItemIcon.TextIcon)
        sites.value = true
        apps.value = false
        assertTrue(vault.items().last().avatar.icon is VaultItemIcon.WebsiteIcon)
        assertTrue(vault.items().first().avatar.icon is VaultItemIcon.TextIcon)
    }

    @Test
    fun directSendResolvesExactlyOneEligibleItemAndKeepsItsPresentation() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        fixture.login("other")
        val selected = fixture.login("selected", name = "Payroll", reprompt = true)
        val vault = with(checkNotNull(fixture.vaultAccess.dependencies())) {
            val prepare = PrepareAttachmentContent { _, _ -> error("No attachment requests") }
            WebShareVault(getProfiles, getCiphers, getCollections, prepare)
        }
        val item = vault.item(selected.id)
        val picked = vault.items().single { it.ref == item.ref }
        assertEquals(picked.name, item.name)
        assertEquals(picked.account, item.account)
        assertEquals(picked.type, item.type)
        assertEquals(picked.avatar.icon, item.avatar.icon)
        assertTrue(item.reprompt)
        assertTrue(item.avatar.reprompt)
        assertEquals(selected, vault.current(item))
        assertFailsWith<NoSuchElementException> { vault.item("missing") }

        val restricted = selected.copy(collectionIds = setOf("unknown"))
        fixture.ciphers.value = listOf(selected, restricted)
        assertEquals(item.ref, vault.item(selected.id).ref)
        fixture.ciphers.value = listOf(selected, selected.copy(name = "Duplicate"))
        assertFailsWith<IllegalArgumentException> { vault.item(selected.id) }
        fixture.ciphers.value = listOf(restricted)
        assertFailsWith<NoSuchElementException> { vault.item(selected.id) }
        fixture.ciphers.value = listOf(selected)
        fixture.profiles.value = fixture.profiles.value.map { it.copy(hidden = true) }
        assertFailsWith<NoSuchElementException> { vault.item(selected.id) }
    }

    @Test
    fun offersOnlyTheActiveTypeAndNeverResolvesReferences() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val data = fixture.login("entry").copy(
            notes = "note",
            keyBase64 = "key",
            login = DSecret.Login(username = "login", totpUnsupported = "otp"),
            identity = DSecret.Identity(firstName = "first"),
            passport = DSecret.Passport(passportNumber = "passport"),
            driversLicense = DSecret.DriversLicense(licenseNumber = "license"),
            bankAccount = DSecret.BankAccount(pin = "bank"),
            card = DSecret.Card(code = "card"),
            sshKey = DSecret.SshKey(privateKey = "private", publicKey = "ssh"),
            gpgKey = DSecret.GpgKey(privateKeyArmored = "private", publicKeyArmored = "gpg"),
            environment = environment(),
            uris = emptyList(),
            fields = listOf(
                DSecret.Field("repeat", "literal", type = DSecret.Field.Type.Text),
                DSecret.Field("repeat", "hidden", type = DSecret.Field.Type.Hidden),
                DSecret.Field("linked", "omit", type = DSecret.Field.Type.Linked),
            ),
        )
        val entries = mapOf(
            DSecret.Type.Login to "login",
            DSecret.Type.Identity to "first",
            DSecret.Type.Passport to "passport",
            DSecret.Type.DriversLicense to "license",
            DSecret.Type.BankAccount to "bank",
            DSecret.Type.Card to "card",
            DSecret.Type.SshKey to "ssh",
            DSecret.Type.GpgKey to "gpg",
            DSecret.Type.Environment to "env",
            DSecret.Type.SecureNote to null,
        )
        assertEquals(DSecret.Type.entries.toSet() - DSecret.Type.None, entries.keys)
        for ((type, value) in entries) {
            val fields = WebCatalog().build(data.copy(type = type))
            assertEquals(listOfNotNull(data.name, value, "note", "literal", "hidden"), fields.map { it.value })
            assertTrue(fields.last().concealed)
        }
        assertFailsWith<IllegalStateException> { WebCatalog().build(data.copy(type = DSecret.Type.None)) }
    }

    @Test
    fun unsentTypeAndTitleNeverLeakAndOversizedHintsAreOptional() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val source = fixture.login("entry").copy(
            fields = listOf(DSecret.Field("login.password", "text", type = DSecret.Field.Type.Hidden)),
        )
        fixture.ciphers.value = listOf(source)
        val prepare = PrepareAttachmentContent { _, _ -> error("Unexpected attachment") }
        val vault = with(checkNotNull(fixture.vaultAccess.dependencies())) {
            WebShareVault(getProfiles, getCiphers, getCollections, prepare)
        }
        val item = vault.items().single()
        val selected = WebCatalog().build(source).filter { it.value == "text" }
        val original = """{"fields":[{"label":"login.password","value":"text"}],"files":[]}"""
        val budget = WebLimits.local.copy(manifestBytes = original.encodeToByteArray().size)
        vault.withPayload(item, selected, {}, typedFields = true) { metadata, _ ->
            val expected = original.replace("\"text\"", """"text","kind":"custom.hidden"""")
            assertEquals(expected, metadata.decodeToString())
        }
        vault.withPayload(item, selected, {}, budget, typedFields = true) { metadata, _ ->
            assertEquals(original, metadata.decodeToString())
        }
    }

    @Test
    fun selectionIsBoundToTheVisibleItemAndRecheckedBeforeRelease() = browserTest { scope ->
        val fixture = BrowserFixture(scope)
        val entry = fixture.login("entry")
        val prepare = PrepareAttachmentContent { _, _ -> error("Fields do not need a download") }
        val vault = with(checkNotNull(fixture.vaultAccess.dependencies())) {
            WebShareVault(getProfiles, getCiphers, getCollections, prepare)
        }
        val item = vault.items().single()
        val parts = WebCatalog().build(entry)
        val selected = parts.filter { it.value == "alice" }
        vault.withPayload(item, selected, {}) { metadata, files ->
            val text = metadata.decodeToString()
            assertTrue(text.contains("alice"))
            assertFalse(text.contains("secret-entry"))
            assertFalse(text.contains(entry.name))
            assertFalse(text.contains("kind"))
            assertTrue(files.isEmpty())
        }
        vault.withPayload(item, selected, {}, typedFields = true) { metadata, _ ->
            val text = metadata.decodeToString()
            assertTrue(text.contains("login.username"))
            assertFalse(text.contains("password"))
            assertFalse(text.contains(entry.name))
        }
        fixture.ciphers.value = listOf(entry.copy(reprompt = true))
        assertFailsWith<NoSuchElementException> { vault.validate(item, parts) }
        fixture.ciphers.value = listOf(entry.copy(name = "new"))
        assertFailsWith<IllegalStateException> { vault.validate(item, parts) }
        fixture.ciphers.value = listOf(entry.copy(revisionDate = entry.revisionDate + 1.seconds))
        assertTrue(vault.items().none { it.ref == item.ref })
        fixture.ciphers.value = listOf(entry.copy(collectionIds = setOf("unknown")))
        assertTrue(vault.items().isEmpty())
        fixture.ciphers.value = listOf(entry)
        fixture.profiles.value = fixture.profiles.value.map { it.copy(hidden = true) }
        assertTrue(vault.items().isEmpty())
    }

    @Test
    fun offsetsAreThreeByteBigEndianAndResetForEachFile() = browserTest {
        val offsets = mutableListOf<String>()
        val acknowledgements = mutableListOf<ShareMessage>()
        WebTransfer().send(
            metadata = byteArrayOf(1),
            files = listOf(zeros(80_001), zeros(1)),
            write = { bytes, ack ->
                if (bytes.first().toInt() in 0..2) offsets += bytes.toHexString(0, 4)
                if (ack != null) acknowledgements += ack
            },
            progress = { _, _ -> },
        )
        assertEquals(
            listOf("00000000", "01000000", "01003c00", "01007800", "0100b400", "0100f000", "01012c00", "02000000"),
            offsets,
        )
        val expected = listOf(1, 61441, 80002, 80003).map { ShareMessage.Ack(it) } + ShareMessage.Received
        assertEquals(expected, acknowledgements)
    }

    @Test
    fun interruptedTransfersCannotResumeOrResend() = browserTest {
        val transfer = WebTransfer()
        val writes = mutableListOf<ShareMessage?>()
        suspend fun send() = transfer.send(
            metadata = byteArrayOf(1),
            files = listOf(zeros(1)),
            write = { _, ack ->
                writes += ack
                check(ack == null)
            },
            progress = { _, _ -> error("No acknowledgement") },
        )
        assertFailsWith<IllegalStateException> { send() }
        assertFailsWith<IllegalStateException> { send() }
        assertEquals(listOf<ShareMessage?>(null, ShareMessage.Ack(1)), writes)
    }

    private fun zeros(size: Int) = WebAttachment(size) {
        object : WebAttachment.Reader {
            override suspend fun readAt(
                offset: Int,
                data: ByteArray,
                startIndex: Int,
            ) = data.size - startIndex

            override fun close() = Unit
        }
    }

    private fun environment(): EnvironmentPayload {
        val variables = listOf(
            EnvironmentVariable("source", EnvironmentValueSource.Literal("env")),
            EnvironmentVariable("ref", EnvironmentValueSource.Reference("other", EnvironmentFieldReference.Password)),
        )
        return EnvironmentPayload.Decoded(EnvironmentDefinition(variables), "document", true)
    }
}
