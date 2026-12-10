package com.artemchep.keyguard.feature.imports.otp

import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.TotpToken
import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpMigrationBatch
import com.artemchep.keyguard.common.service.googleauthenticator.model.OtpMigrationEntry
import com.artemchep.keyguard.common.service.imports.impl.googleauthenticator.otpMigrationImportPlan
import com.artemchep.keyguard.core.store.bitwarden.BitwardenService
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createSecret
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class OtpMigrationModelTest {
    @Test
    fun `collection drops accounts it already has`() {
        val first = OtpMigrationCollection()
            .add(batch(entry("AAAA"), entry("BBBB")))
        val second = first.collection
            .add(batch(entry("BBBB"), entry("CCCC")))

        assertEquals(2, first.addedCount)
        assertEquals(1, second.addedCount)
        assertEquals(listOf("AAAA", "BBBB", "CCCC"), second.collection.entries.map { it.secret })
    }

    @Test
    fun `collection tracks the codes of a multi-code export`() {
        val collection = OtpMigrationCollection()
            .add(batch(entry("AAAA"), batchId = 7, batchIndex = 0, batchSize = 3))
            .collection
            .add(batch(entry("BBBB"), batchId = 7, batchIndex = 2, batchSize = 3))
            .collection

        val incomplete = collection.incompleteBatches.single()
        assertEquals(3, incomplete.size)
        assertEquals(setOf(0, 2), incomplete.indices)

        val complete = collection
            .add(batch(entry("CCCC"), batchId = 7, batchIndex = 1, batchSize = 3))
            .collection
        assertTrue(complete.incompleteBatches.isEmpty())
    }

    @Test
    fun `a code outside of its export does not count as scanned`() {
        val collection = OtpMigrationCollection()
            .add(batch(entry("AAAA"), batchId = 7, batchIndex = 0, batchSize = 2))
            .collection
            .add(batch(entry("BBBB"), batchId = 7, batchIndex = 2, batchSize = 2))
            .collection

        assertEquals(setOf(0), collection.incompleteBatches.single().indices)
    }

    @Test
    fun `a single code export is never incomplete`() {
        val collection = OtpMigrationCollection()
            .add(batch(entry("AAAA"), batchSize = 1))
            .collection

        assertTrue(collection.incompleteBatches.isEmpty())
    }

    @Test
    fun `collection removes imported accounts`() {
        val collection = OtpMigrationCollection()
            .add(batch(entry("AAAA"), entry("BBBB")))
            .collection
            .remove(setOf("AAAA"))

        assertEquals(listOf("BBBB"), collection.entries.map { it.secret })
    }

    @Test
    fun `without a choice an account becomes a new item`() {
        val vault = OtpMigrationVault.of(emptyList())

        val target = vault.resolve(null)

        assertEquals(OtpMigrationResolvedTarget.New, target)
    }

    @Test
    fun `without a choice an account the vault holds is left out`() {
        val vault = OtpMigrationVault.of(
            listOf(login("1", totpSecret = "aaaa")),
        )
        val choices = OtpMigrationChoices()

        assertFalse(vault.isIncluded(entry("AAAA"), choices))
        assertTrue(vault.isIncluded(entry("BBBB"), choices))
    }

    @Test
    fun `choosing a target includes the account`() {
        val vault = OtpMigrationVault.of(
            listOf(login("1", totpSecret = "AAAA")),
        )
        val choices = OtpMigrationChoices()
            .setTarget("AAAA", OtpMigrationTarget.New)

        assertTrue(vault.isIncluded(entry("AAAA"), choices))
    }

    @Test
    fun `a left out account keeps its target`() {
        val choices = OtpMigrationChoices()
            .setTarget("AAAA", OtpMigrationTarget.Existing("1"))
            .setIncluded("AAAA", false)
            .setIncluded("AAAA", true)

        assertEquals(OtpMigrationTarget.Existing("1"), choices.targets["AAAA"])
    }

    @Test
    fun `a chosen item that is gone falls back to a new item`() {
        val vault = OtpMigrationVault.of(emptyList())

        val target = vault.resolve(OtpMigrationTarget.Existing("missing"))

        assertEquals(OtpMigrationResolvedTarget.New, target)
    }

    @Test
    fun `only editable live logins can be chosen`() {
        val vault = OtpMigrationVault.of(
            listOf(
                login("login"),
                login("deleted", deleted = true),
                login("broken", service = brokenService()),
                createSecret(id = "note", type = DSecret.Type.SecureNote),
            ),
        )

        assertEquals(setOf("login"), vault.editableLoginsById.keys)
    }

    @Test
    fun `commit splits the accounts by target`() {
        val vault = OtpMigrationVault.of(
            listOf(
                login("1"),
                login("2", totpSecret = "ZZZZ"),
                login("3", totpSecret = "DDDD"),
            ),
        )
        val entries = listOf(entry("AAAA"), entry("BBBB"), entry("CCCC"), entry("DDDD"))
        val choices = OtpMigrationChoices()
            .setTarget("BBBB", OtpMigrationTarget.Existing("1"))
            .setTarget("CCCC", OtpMigrationTarget.Existing("2"))
            // The item already holds this account, so nothing is replaced.
            .setTarget("DDDD", OtpMigrationTarget.Existing("3"))

        val commit = OtpMigrationCommit.of(entries, choices, vault)

        assertEquals(listOf("AAAA"), commit.create.map { it.secret })
        assertEquals(
            mapOf("1" to "BBBB", "2" to "CCCC", "3" to "DDDD"),
            commit.update.mapValues { it.value.entry.secret },
        )
        assertEquals(1, commit.replaceCount)
        assertEquals(4, commit.count)
    }

    @Test
    fun `commit remembers what the item holds`() {
        val vault = OtpMigrationVault.of(
            listOf(login("1", totpSecret = "ZZZZ"), login("2")),
        )
        val choices = OtpMigrationChoices()
            .setTarget("AAAA", OtpMigrationTarget.Existing("1"))
            .setTarget("BBBB", OtpMigrationTarget.Existing("2"))

        val commit = OtpMigrationCommit.of(listOf(entry("AAAA"), entry("BBBB")), choices, vault)

        assertEquals("otpauth://totp/x?secret=ZZZZ", commit.update.getValue("1").expectedTotp)
        assertEquals(null, commit.update.getValue("2").expectedTotp)
    }

    @Test
    fun `the same secret with other settings is a replacement`() {
        val vault = OtpMigrationVault.of(
            listOf(
                login("same", totpSecret = "aaaa"),
                login("digits", totpSecret = "AAAA", totpParams = "&digits=8"),
            ),
        )

        val same = OtpMigrationResolvedTarget.Existing(vault.editableLoginsById.getValue("same"))
        val digits = OtpMigrationResolvedTarget.Existing(vault.editableLoginsById.getValue("digits"))

        assertFalse(same.replaces(entry("AAAA")))
        assertTrue(digits.replaces(entry("AAAA")))
    }

    @Test
    fun `commit adds one account to an item`() {
        val vault = OtpMigrationVault.of(listOf(login("1")))
        val entries = listOf(entry("AAAA"), entry("BBBB"))
        val choices = OtpMigrationChoices()
            .setTarget("AAAA", OtpMigrationTarget.Existing("1"))
            .setTarget("BBBB", OtpMigrationTarget.Existing("1"))

        val commit = OtpMigrationCommit.of(entries, choices, vault)

        assertEquals(mapOf("1" to "AAAA"), commit.update.mapValues { it.value.entry.secret })
        assertTrue(commit.create.isEmpty())
    }

    @Test
    fun `commit leaves unchecked accounts out`() {
        val vault = OtpMigrationVault.of(
            listOf(login("1"), login("2", totpSecret = "BBBB")),
        )
        val choices = OtpMigrationChoices()
            .setTarget("AAAA", OtpMigrationTarget.Existing("1"))
            .setIncluded("AAAA", false)
        val commit = OtpMigrationCommit.of(
            entries = listOf(entry("AAAA"), entry("BBBB")),
            choices = choices,
            vault = vault,
        )

        // BBBB is already in the vault, so it starts unchecked.
        assertEquals(0, commit.count)
    }

    @Test
    fun `targets that look like the account come first`() {
        val ciphers = listOf(
            login("other", name = "Bank"),
            login("site", name = "Example site"),
            login("user", name = "Mail", username = "alice"),
            login("both", name = "Example", username = "alice"),
        )

        val ranked = rankOtpMigrationTargets(
            ciphers = ciphers,
            issuer = "example",
            name = "alice",
        )

        assertEquals(listOf("both", "site", "user", "other"), ranked.map { it.id })
    }

    @Test
    fun `targets are filtered by the query`() {
        val ciphers = listOf(
            login("bank", name = "Bank"),
            login("mail", name = "Mail"),
        )

        val filtered = filterOtpMigrationTargets(
            ciphers = ciphers,
            query = " mai ",
        )

        assertEquals(listOf("mail"), filtered.map { it.id })
        assertEquals(ciphers, filterOtpMigrationTargets(ciphers, query = ""))
    }

    @Test
    fun `plan creates a login per account`() {
        val plan = otpMigrationImportPlan(
            entries = listOf(
                entry("AAAA", issuer = "Example", name = "alice"),
                entry("BBBB", issuer = null, name = "bob"),
            ),
            now = TEST_INSTANT,
        )

        assertEquals(2, plan.items.size)
        val (first, second) = plan.items.map { it.request }
        assertEquals("Example", first.title)
        assertEquals("alice", first.login.username)
        assertEquals("otpauth://totp/AAAA?secret=AAAA", first.login.totp)
        assertEquals("bob", second.title)
        assertEquals("bob", second.login.username)
    }

    private fun brokenService() = BitwardenService(
        error = BitwardenService.Error(
            code = BitwardenService.Error.CODE_DECODING_FAILED,
            revisionDate = TEST_INSTANT,
        ),
    )

    private fun entry(
        secret: String,
        issuer: String? = "Issuer",
        name: String? = "name",
    ): OtpMigrationEntry {
        val uri = "otpauth://totp/$secret?secret=$secret"
        val token = TotpToken.parse(uri).getOrNull()
        assertIs<TotpToken>(token)
        return OtpMigrationEntry(
            issuer = issuer,
            name = name,
            token = token,
            secret = secret,
        )
    }

    private fun batch(
        vararg entries: OtpMigrationEntry,
        batchId: Int = 0,
        batchIndex: Int = 0,
        batchSize: Int = 1,
    ) = OtpMigrationBatch(
        batchId = batchId,
        batchIndex = batchIndex,
        batchSize = batchSize,
        entries = entries.toList(),
    )

    private fun login(
        id: String,
        name: String = id,
        username: String? = null,
        totpSecret: String? = null,
        totpParams: String = "",
        deleted: Boolean = false,
        service: BitwardenService = BitwardenService(),
    ): DSecret {
        val totp = totpSecret?.let { secret ->
            val raw = "otpauth://totp/x?secret=$secret$totpParams"
            val token = TotpToken.parse(raw).getOrNull()
            assertIs<TotpToken>(token)
            DSecret.Login.Totp(
                raw = raw,
                token = token,
            )
        }
        return createSecret(
            id = id,
            name = name,
            service = service,
            deletedDate = TEST_INSTANT.takeIf { deleted },
            login = DSecret.Login(
                username = username,
                totp = totp,
            ),
        )
    }
}
