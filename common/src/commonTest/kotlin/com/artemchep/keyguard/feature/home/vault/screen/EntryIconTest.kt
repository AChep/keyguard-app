package com.artemchep.keyguard.feature.home.vault.screen

import app.keemobile.kotpass.constants.PredefinedIcon
import com.artemchep.keyguard.common.model.DSecret
import com.artemchep.keyguard.common.model.icon.EntryImage
import com.artemchep.keyguard.core.store.bitwarden.KeePassIcon
import com.artemchep.keyguard.feature.home.vault.model.VaultItemIcon
import com.artemchep.keyguard.feature.home.vault.model.iconKey
import com.artemchep.keyguard.test.createSecret
import com.artemchep.keyguard.ui.icons.EntryIconCategory
import com.artemchep.keyguard.ui.icons.presentation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class EntryIconTest {
    @Test
    fun `resolved image wins and missing catalog entry keeps its fallback`() {
        val secret = createSecret(id = "test").copy(customIcon = KeePassIcon.TerminalEncrypted)
        val image = EntryImage.fromKeePass(secret.accountId, kotlin.uuid.Uuid.random())
        fun icon(value: EntryImage) = secret.copy(iconImage = value)
            .toVaultItemIcon(appIcons = true, websiteIcons = true)
        val fallback = icon(image)
        assertEquals("symbol:lock.shield", fallback.iconKey())
        val resolved = assertIs<VaultItemIcon.CustomImage>(icon(image.copy(png = "preview")))
        assertEquals("png:preview", resolved.iconKey())
        assertEquals(fallback, resolved.fallback)
    }

    @Test
    fun `every predefined ID has distinct artwork and a label`() {
        val icons = KeePassIcon.entries
        assertEquals(PredefinedIcon.entries.map { it.name }, icons.map { it.name })
        val options = icons.map { it.presentation() }
        assertEquals(icons.size, options.distinctBy { it.label }.size)
        assertEquals(icons.size, options.distinctBy { it.vector().name }.size)
        assertEquals(icons.size, options.distinctBy { it.symbol }.size)
    }

    @Test
    fun `categories offer each manual icon exactly once and keep automatic separate`() {
        val manual = EntryIconCategory.entries.flatMap { it.icons }
        assertEquals(KeePassIcon.entries - KeePassIcon.Key, manual.sortedBy { it.ordinal })
    }

    @Test
    fun `chosen icon overrides website app and card artwork and reset restores automatic behavior`() {
        val secret = createSecret(
            id = "test",
            uris = listOf(DSecret.Uri("https://example.org"), DSecret.Uri("androidapp://org.example")),
            card = DSecret.Card(brand = "Visa"),
        )
        val selected = secret.copy(customIcon = KeePassIcon.TerminalEncrypted)
        for (enabled in listOf(true, false)) {
            val icon = selected.toVaultItemIcon(appIcons = enabled, websiteIcons = enabled)
            assertEquals(KeePassIcon.TerminalEncrypted, assertIs<VaultItemIcon.VectorIcon>(icon).predefined)
            assertEquals("symbol:lock.shield", icon.iconKey())
        }
        assertIs<VaultItemIcon.WebsiteIcon>(secret.toVaultItemIcon(appIcons = true, websiteIcons = true))
        assertIs<VaultItemIcon.AppIcon>(secret.toVaultItemIcon(appIcons = true, websiteIcons = false))
        assertIs<VaultItemIcon.ImageIcon>(secret.toVaultItemIcon(appIcons = false, websiteIcons = false))
    }
}
