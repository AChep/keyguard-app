package com.artemchep.keyguard.feature.auth.storage

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.artemchep.keyguard.common.model.ToastMessage
import com.artemchep.keyguard.common.usecase.ShowMessage
import com.artemchep.keyguard.feature.home.settings.accounts.model.AccountType
import com.artemchep.keyguard.feature.home.vault.VaultRouteFactoryDefault
import com.artemchep.keyguard.feature.home.vault.model.VaultViewItem
import com.artemchep.keyguard.feature.home.vault.screen.VaultViewRoute
import com.artemchep.keyguard.feature.navigation.Route
import com.artemchep.keyguard.feature.navigation.state.TranslatorScope
import com.artemchep.keyguard.feature.send.SendRouteFactoryDefault
import com.artemchep.keyguard.feature.send.view.SendViewRoute
import com.artemchep.keyguard.platform.LeContext
import com.artemchep.keyguard.provider.bitwarden.usecase.AccountStorage
import com.artemchep.keyguard.res.*
import com.artemchep.keyguard.ui.texts
import com.artemchep.keyguard.ui.wizard.WizardPreview
import com.artemchep.keyguard.ui.wizard.renderScene
import kotlinx.coroutines.test.runTest
import org.koin.compose.KoinContext
import org.koin.core.Koin
import org.koin.dsl.module
import javax.swing.SwingUtilities
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AccountStorageScreenTest {
    private fun sampleStorage() = AccountStorage(
        type = AccountType.BITWARDEN,
        attachments = AccountStorage.Files(20, 896_000_000),
        trash = AccountStorage.Files(2, 128_000_000),
        sends = AccountStorage.Files(4, 256_000_000),
        organizations = mapOf("org" to AccountStorage.Files(3, 610_000_000)),
        offline = AccountStorage.Files(6, 84_000_000),
        largest = listOf(
            AccountStorage.File(AccountStorage.Kind.Attachment, "item", "a", "Archive.zip", 320_000_000),
            AccountStorage.File(AccountStorage.Kind.Send, "send", "b", "Photos.zip", 215_000_000),
            AccountStorage.File(AccountStorage.Kind.Attachment, "work", "c", "Project files.zip", 160_000_000),
            AccountStorage.File(AccountStorage.Kind.Trash, "old", "d", "Old backup.kdbx", 96_000_000),
            AccountStorage.File(AccountStorage.Kind.Attachment, "scans", "e", "Documents.pdf", 54_000_000),
        ),
    )

    @Test
    fun `inline storage keeps offline copies separate from visible organization files`() = runTest {
        val translator = TranslatorScope.of(LeContext())
        val storage = sampleStorage().copy(offline = AccountStorage.Files(1, 500))
        val state = translator.accountStorageState(
            "account", storage, mapOf("org" to "Family"), VaultRouteFactoryDefault, SendRouteFactoryDefault,
        ) {}
        val rows = translator.inlineStorageItems(translator.translate(state.type.storageTitle), state)
        val offline = rows.single { it.id == "storage.offline" } as VaultViewItem.Action
        val section = rows.filterIsInstance<VaultViewItem.Section>().single()
        val organization = rows.single { it.id == "storage.org.org" } as VaultViewItem.Action
        assertTrue(rows.indexOf(offline) < rows.indexOf(section))
        assertTrue(rows.indexOf(section) < rows.indexOf(organization))
        assertEquals(translator.translate(Res.string.file_status_available_offline), offline.title)
        assertTrue(translator.translate(Res.plurals.storage_files_plural, 1, 1) in offline.text.orEmpty())
        assertEquals(translator.translate(Res.string.account_storage_organization), section.text)
        val visibleCount = translator.translate(Res.plurals.account_storage_visible_files_plural, 3, 3)
        assertTrue(visibleCount in organization.text.orEmpty())
    }

    @Test
    fun `empty files have zero width even when all files are empty`() = runTest {
        val storage = sampleStorage()
        val empty = storage.copy(largest = storage.largest.map { it.copy(bytes = 0L) })
        val state = TranslatorScope.of(LeContext()).accountStorageState(
            "account", empty, emptyMap(), VaultRouteFactoryDefault, SendRouteFactoryDefault,
        ) {}
        assertTrue(state.largest.all { it.fraction == 0f })
    }

    @Test
    fun `storage breakdown renders and largest files open their owners`() = runTest {
        val storage = sampleStorage()
        val opened = mutableListOf<Route>()
        val state = TranslatorScope.of(LeContext()).accountStorageState(
            "account", storage, mapOf("org" to "Family"), VaultRouteFactoryDefault, SendRouteFactoryDefault,
        ) { opened += it }
        assertEquals(1f, state.largest.first().fraction)
        assertEquals(0.5f, state.largest[2].fraction)
        state.largest.take(2).forEach { it.onClick() }
        assertEquals(listOf(VaultViewRoute("item", "account"), SendViewRoute("send", "account")), opened)

        val kdbx = storage.copy(
            type = AccountType.KEEPASS,
            databaseBytes = 945_000_000,
            sends = AccountStorage.Files(),
            organizations = emptyMap(),
            largest = storage.largest.filterNot { it.kind == AccountStorage.Kind.Send },
        )
        val keePass = TranslatorScope.of(LeContext()).accountStorageState(
            "database", kdbx, emptyMap(), VaultRouteFactoryDefault, SendRouteFactoryDefault,
        ) { opened += it }
        keePass.largest.first().onClick()
        assertEquals(VaultViewRoute("item", "database"), opened.last())
        assertEquals(state.parts.take(2).map { it.title }, keePass.parts.map { it.title })
        assertEquals(state.offline, keePass.offline)
        for (sample in listOf(state, keePass)) {
            val labels = sample.parts.associate { it.kind to it.title }
            sample.largest.forEach { assertEquals(labels[it.kind], it.category) }
        }
        val smallDatabase = kdbx.copy(
            attachments = AccountStorage.Files(2, 799_700),
            trash = AccountStorage.Files(),
            offline = AccountStorage.Files(),
            databaseBytes = 808_000,
            largest = emptyList(),
        )
        val singleCategory = TranslatorScope.of(LeContext()).accountStorageState(
            "small", smallDatabase, emptyMap(), VaultRouteFactoryDefault, SendRouteFactoryDefault,
        ) {}
        assertEquals(1, singleCategory.parts.size)
        renderStorageSamples(state, keePass, singleCategory)
    }

    private fun samples(
        state: AccountStorageState,
        keePass: AccountStorageState,
        singleCategory: AccountStorageState,
    ): Map<String, AccountStorageState> {
        val family = state.organizations.single()
        return mapOf(
            "details" to state,
            "kdbx" to keePass,
            "kdbx-single" to singleCategory,
            "collapsed" to state,
            "rtl" to state,
            "single" to state.copy(offline = null),
            "long-names" to state.copy(
                organizations = emptyList(),
                offline = null,
                largest = state.largest.map { file ->
                    file.copy(title = "2026-06-18_135029_Project-exports_${file.title}")
                },
            ),
            "large" to state.copy(organizations = listOf(family.copy(title = "Family and extended relatives"))),
        )
    }

    private fun renderStorageSamples(
        state: AccountStorageState,
        keePass: AccountStorageState,
        singleCategory: AccountStorageState,
    ) {
        val preview = module {
            single<ShowMessage> {
                object : ShowMessage {
                    override fun copy(value: ToastMessage, target: String?) = Unit
                }
            }
        }
        val koin = Koin().apply { loadModules(listOf(preview)) }
        try {
            SwingUtilities.invokeAndWait {
                for ((name, sample) in samples(state, keePass, singleCategory)) {
                    val expanded = name != "collapsed"
                    val large = name == "large"
                    val dark = name in setOf("large", "kdbx", "kdbx-single", "long-names")
                    renderScene(
                        folder = "build/reports/account-storage",
                        name = name,
                        width = if (large) 320 else 390,
                        height = if (large) 1600 else if (expanded) 840 else 540,
                        fontScale = if (large) 1.5f else 1f,
                        rtl = name == "rtl",
                        content = {
                            KoinContext(koin) {
                                WizardPreview(dark = dark) {
                                    AccountStorageContent(sample, expanded) {}
                                }
                            }
                        },
                    ) { nodes ->
                        val texts = nodes.flatMap { it.texts() }
                        assertTrue(sample.total in texts)
                        sample.organizations.forEach { org -> assertTrue(texts.any { org.title in it }) }
                        sample.database?.let { assertTrue(it.title in texts && it.size in texts) }
                        assertEquals(sample.offline != null, state.offline?.size in texts)
                        assertTrue(texts.containsAll(sample.parts.map { it.size }))
                        val categories = nodes.filter { node ->
                            node.config.getOrNull(SemanticsProperties.Role) == Role.Button &&
                                sample.parts.any { part -> part.size in node.texts() }
                        }
                        assertEquals(sample.parts.size, categories.size)
                        assertTrue(categories.all { it.boundsInRoot.height >= 48f })
                        if (name != "rtl") assertTilePlacement(nodes, sample, stacked = large)
                        sample.largest.forEach { file ->
                            assertEquals(expanded, file.title in texts)
                            if (expanded) assertTrue(file.size in texts)
                        }
                    }
                }
            }
        } finally {
            koin.close()
        }
    }

    private fun assertTilePlacement(nodes: List<SemanticsNode>, state: AccountStorageState, stacked: Boolean) {
        val offline = state.offline ?: return
        val primary = state.database ?: state.organizations.single()
        val first = nodes.first { primary.size in it.texts() }.boundsInRoot
        val second = nodes.first { offline.size in it.texts() }.boundsInRoot
        if (stacked) {
            assertTrue(first.bottom < second.top)
        } else {
            assertEquals(first.top, second.top)
            assertTrue(first.right < second.left)
        }
    }
}
