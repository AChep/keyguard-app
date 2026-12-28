package com.artemchep.keyguard.feature.auth

import androidx.compose.ui.text.AnnotatedString
import com.artemchep.keyguard.common.model.AccountId
import com.artemchep.keyguard.common.model.DMeta
import com.artemchep.keyguard.common.model.SyncFailureCause
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.localization.TextHolder
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.test.TEST_INSTANT
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.ui.FlatItemAction
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AccountOverviewTest {
    @Test
    fun `the owner gets people in the grid and storage once below security`() {
        val warning = VaultViewItem.Label("notice", text = AnnotatedString("Check pairing"))
        val devices = action(AccountItemIds.NATIVE_DEVICES)
        val overview = accountOverview(
            AccountType.NATIVE,
            listOf(
                warning,
                action(AccountItemIds.CIPHERS, 0),
                action(AccountItemIds.FOLDERS, 12),
                VaultViewItem.Section(AccountItemIds.WATCHTOWER_SECTION),
                action("watchtower"),
                VaultViewItem.Section(AccountItemIds.SECTION_NATIVE_SHARING),
                action(AccountItemIds.NATIVE_PEOPLE),
                VaultViewItem.Section(AccountItemIds.SECTION_NATIVE_DEVICES),
                devices,
                VaultViewItem.Section("section.security"),
                action("native_fingerprint"),
                VaultViewItem.Section(AccountItemIds.SECTION_NATIVE_STORAGE),
                action(AccountItemIds.NATIVE_STORAGE),
            ),
        )
        assertEquals(listOf(warning), overview.notices)
        assertEquals(
            listOf("ciphers", "folders", "native_devices", "native_people"),
            overview.cardRows.flatten().map { it.id },
        )
        assertEquals(listOf(0, 12), overview.cardRows.flatten().mapNotNull { it.counter })
        assertSame(devices, overview.cardRows.flatten()[2])
        assertEquals(
            listOf(
                "watchtower",
                "section.security",
                "native_fingerprint",
                "section.native.storage",
                "native_storage",
            ),
            overview.rows.map { it.id },
        )
    }

    @Test
    fun `storage fills the fourth card without people and keeps guest actions intact`() {
        val kept = listOf(VaultViewItem.Section("section.native.kept"), action("native_kept.1"))
        val overview = accountOverview(
            AccountType.NATIVE,
            listOf(
                action(AccountItemIds.CIPHERS, 3),
                action(AccountItemIds.FOLDERS, 1),
                action(AccountItemIds.NATIVE_DEVICES),
            ) +
                kept +
                listOf(
                    VaultViewItem.Section(AccountItemIds.SECTION_NATIVE_STORAGE),
                    action(AccountItemIds.NATIVE_STORAGE),
                ),
        )
        assertEquals(
            listOf("ciphers", "folders", "native_devices", "native_storage"),
            overview.cardRows.flatten().map { it.id },
        )
        assertEquals(kept, overview.rows)
    }

    @Test
    fun `exports stay in place even when a provider has no Security rows`() {
        val clicked = mutableListOf<String>()
        fun export(name: String) = FlatItemAction(title = TextHolder.Value(name), onClick = { clicked += name })
        val exports = VaultViewItem.QuickActions(
            AccountItemIds.EXPORTS,
            persistentListOf(export("individual"), export("vault")),
        )
        val security = listOf(VaultViewItem.Section("section.security"), action("fingerprint"))
        for (type in listOf(AccountType.NATIVE, AccountType.BITWARDEN, AccountType.KEEPASS)) {
            val suffix = if (type == AccountType.KEEPASS) emptyList() else security
            val expected = listOf(action("watchtower"), exports) + suffix
            val overview = accountOverview(type, listOf(action(AccountItemIds.FOLDERS, 0)) + expected)
            assertEquals(expected.map { it.id }, overview.rows.map { it.id })
            assertSame(exports, overview.rows[1])
        }
        exports.actions.filterIsInstance<FlatItemAction>().forEach { assertNotNull(it.onClick).invoke() }
        assertEquals(listOf("individual", "vault"), clicked)
    }

    @Test
    fun `export scopes follow active items in the selected account`() = runBlocking {
        val id = AccountId("selected")
        val own = createSecret("own", accountId = id.id)
        val shared = createSecret("shared", accountId = id.id, organizationId = "organization")
        val excluded = listOf(own.copy(deletedDate = own.revisionDate), shared.copy(accountId = "other"))
        val translator = TranslatorScope.of(LeContext())
        suspend fun AccountVaultCounts.buttons(): List<String>? {
            val actions = exports(translator, id) {} ?: return null
            return actions.actions.filterIsInstance<FlatItemAction>().mapNotNull { it.id }
        }

        val individual = "export.individualVault.selected"
        val vault = "export.vault.selected"
        assertEquals(null, accountVaultCounts(excluded, id).buttons())
        assertEquals(listOf(individual), accountVaultCounts(excluded + own, id).buttons())
        assertEquals(listOf(vault), accountVaultCounts(excluded + shared, id).buttons())
        val mixed = accountVaultCounts(excluded + own + shared, id)
        assertEquals(2, mixed.total)
        assertEquals(listOf(individual, vault), mixed.buttons())
    }

    @Test
    fun `the row of a failed sync shows unless the hero or the notice of the format says it`() {
        fun shows(
            cause: SyncFailureCause?,
            hero: Boolean = false,
            notice: Boolean = false,
        ) = showsSyncFailure(
            DMeta(AccountId("account"), lastSyncResult = DMeta.LastSyncResult.Failure(TEST_INSTANT, cause = cause)),
            nativeHeroShown = hero,
            nativeNoticeShown = notice,
        )
        assertTrue(shows(cause = null))
        assertTrue(shows(SyncFailureCause.SYNC))
        assertFalse(shows(SyncFailureCause.SYNC, hero = true))
        // Without the notice, as on a build that does not offer native accounts, the row says it.
        assertTrue(shows(SyncFailureCause.VAULT_FORMAT))
        assertFalse(shows(SyncFailureCause.VAULT_FORMAT, notice = true))
        assertTrue(shows(SyncFailureCause.VAULT_TOO_NEW))
        assertFalse(shows(SyncFailureCause.VAULT_TOO_NEW, notice = true))
        // The notice of an app that is too old says nothing of a sync that threw, nor of a removal.
        assertTrue(shows(SyncFailureCause.SYNC, notice = true))
        assertTrue(shows(SyncFailureCause.DEVICE_REMOVED, notice = true))
    }

    @Test
    fun `no cards leaves the original content alone`() {
        val items = listOf(VaultViewItem.Section("section.security"), action("native_fingerprint"))
        val overview = accountOverview(AccountType.NATIVE, items)
        assertTrue(overview.cardRows.flatten().isEmpty())
        assertSame(items, overview.rows)
    }

    @Test
    fun `bitwarden cards keep their count and destination even at zero`() {
        val opened = mutableListOf<String>()
        val counts = mapOf("ciphers" to 16, "folders" to 2, "sends" to 0, "collections" to 7, "organizations" to 2)
        val cards = counts.map { (id, count) -> action(id, count).copy(onClick = { opened += id }) }
        val storage = action(AccountItemIds.STORAGE).copy(onClick = { opened += "storage" })
        val overview = accountOverview(
            AccountType.BITWARDEN,
            cards + listOf(VaultViewItem.Section(AccountItemIds.SECTION_STORAGE), storage),
        )
        val pairs =
            listOf(listOf("ciphers", "folders"), listOf("sends", "storage"), listOf("organizations", "collections"))
        assertEquals(pairs, overview.cardRows.map { row -> row.map { it.id } })
        overview.cardRows.flatten().forEach { card ->
            assertEquals(counts[card.id], card.counter)
            assertNotNull(card.onClick).invoke()
        }
        assertEquals(pairs.flatten(), opened)
        assertTrue(overview.rows.isEmpty())
    }

    @Test
    fun `bitwarden keeps the sharing cards together before storage loads`() {
        val overview = accountOverview(
            AccountType.BITWARDEN,
            listOf(
                action(AccountItemIds.FOLDERS, 0),
                action(AccountItemIds.SENDS, 0),
                action(AccountItemIds.ORGANIZATIONS, 0),
                action(AccountItemIds.COLLECTIONS, 0),
            ),
        )
        assertEquals(listOf("organizations", "collections"), overview.cardRows.last().map { it.id })
    }

    @Test
    fun `email and pending requests stay visible outside sync details`() {
        val email = VaultViewItem.Value("email", title = "Email", value = "alex@example.com")
        val error = VaultViewItem.Error("error", name = "Error", message = "Try again", timestamp = "Today")
        val time = VaultViewItem.Label(AccountItemIds.SYNC_TIMESTAMP, text = AnnotatedString("Yesterday"))
        val overview = accountOverview(
            AccountType.BITWARDEN,
            listOf(
                error, email, VaultViewItem.InactiveTotp("inactive_tfa", onClick = {}),
                time, action(AccountItemIds.CIPHERS, 2), VaultViewItem.Section("section.security"),
                action(
                    AccountItemIds.AUTH_REQUESTS,
                    1,
                ),
                VaultViewItem.Section("section.info"), action("premium"),
                VaultViewItem.Label(
                    "version_server",
                    text = AnnotatedString("1"),
                ),
            ),
        )
        assertEquals(listOf("inactive_tfa", "auth_requests"), overview.notices.map { it.id })
        assertEquals(email, overview.email)
        assertEquals(listOf("error", "sync.timestamp"), overview.details.map { it.id })
        assertEquals(listOf("section.info", "premium", "version_server"), overview.rows.map { it.id })
    }

    @Test
    fun `keepass keeps storage full width and the version out of the remaining rows`() {
        val storage = action(AccountItemIds.STORAGE)
        val overview = accountOverview(
            AccountType.KEEPASS,
            listOf(
                action(AccountItemIds.CIPHERS, 1),
                action(AccountItemIds.FOLDERS, 0),
                action("watchtower"),
                VaultViewItem.Section(AccountItemIds.SECTION_STORAGE),
                storage,
                VaultViewItem.Label(AccountItemIds.VERSION_SERVER, text = AnnotatedString("4.1")),
            ),
        )
        assertSame(storage, overview.storage)
        assertEquals(listOf("ciphers", "folders"), overview.cardRows.single().map { it.id })
        assertEquals(listOf("watchtower"), overview.rows.map { it.id })
    }

    private fun action(
        id: String,
        count: Int? = null,
    ) = VaultViewItem.Action(id = id, title = id, counter = count)
}
